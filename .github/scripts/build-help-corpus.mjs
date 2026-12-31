#!/usr/bin/env node
// Builds the versioned in-app help documentation corpus (issue #900, epic #899).
// Dependency-free by design, like validate-connectors.mjs and check-engine-pins.mjs.
//
// Reads the hand-authored public documentation (website/**) plus the operator env-var
// reference (docs/09-deployment.md), derives the app's own UI vocabulary from the frontend's
// sidebar and English locale, chunks it all on heading boundaries, and writes:
//   help-corpus/corpus.jsonl        one JSON chunk per line, embedded by the app at runtime
//   help-corpus/manifest.json       schema/corpus version, chunk count, per-source digests
//   help-corpus/quick-reference.txt orientation block used when retrieval is unavailable
//
// The artifact is chunked TEXT, never precomputed embeddings: each install embeds it with its
// own configured embedding model (epic decision 1). `corpusVersion` is content-derived —
// sha256(corpus.jsonl)[0..12] — so a typo fix re-embeds one chunk, not the whole corpus
// (decision 7).
//
// Output is deterministic: no wall-clock timestamps reach corpus.jsonl or quick-reference.txt,
// and manifest.json's `generatedAt` / `sourceCommit` are carried over verbatim from the existing
// manifest whenever the content is unchanged. Re-running the script therefore produces
// byte-identical files, which is what the CI drift guard (`git diff --exit-code help-corpus/`)
// relies on.
//
// Run from the repository root:  node .github/scripts/build-help-corpus.mjs
import { readdirSync, readFileSync, writeFileSync, existsSync, mkdirSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import path from 'node:path';

const ROOT = process.cwd();
const OUT_DIR = path.join(ROOT, 'help-corpus');
const SCHEMA_VERSION = 1;

// Matches RagProperties.chunkSize (ai/internal/config/RagProperties.java) — the same budget the
// runtime TokenTextSplitter uses, so a chunk that fits here fits there.
const MAX_CHUNK_TOKENS = 800;
// Guard rails: a broken selector must fail loudly rather than silently emit three chunks.
// Raised from 700 when the docs reached 699 and the self-service bootstrap variables (#1849)
// would have hit the ceiling exactly; it guards against a runaway selector, not a size budget.
const MIN_CHUNKS = 350;
const MAX_CHUNKS = 800;
// Below this a "section" is a label and a date stamp, not an answer.
const MIN_SECTION_TOKENS = 40;
const MIN_QUICK_REF_TOKENS = 1500;
// Raised from 4000 with the derived UI vocabulary (#925), which is the largest single block in the
// file. `HelpChatPromptRenderer` plain-truncates this block's tail to whatever the conversation
// leaves of the character budget, so growth costs the *end* of the file first — which is why the
// menu and the control labels are rendered above the off-menu route list rather than below it.
// Raised from 6000 for the privileged-access menu entry (#968), whose any-of gate renders two
// permission names on its line, and again for the product-facts block, which sits above the menu
// for the same reason: what the product is not is the one thing no retrieved page says. The
// ceiling is a broken-selector guard, not the prompt budget. Raised from 7000 for the Schema
// changes menu section (#883), and from 7500 for the governance presets entry (#1436), whose all-of
// gate renders three permission names.
const MAX_QUICK_REF_TOKENS = 8000;

const SHA256_RE = /^[0-9a-f]{64}$/;
const GITHUB_BLOB = 'https://github.com/bablsoft/accessflow/blob/main/';

// ---------------------------------------------------------------------------------------------
// Sources
// ---------------------------------------------------------------------------------------------

// Every .html file under website/ is ingested unless it is explicitly excluded below, and every
// ingested file must match a section rule. The script FAILS on a page that is neither, so a new
// documentation area cannot be silently dropped from the corpus — the failure mode this design is
// most exposed to, because the agent would then answer "I have no documentation on that" about a
// chapter that exists.
//
// Longest matching prefix wins; the label becomes the page's breadcrumb section.
const SECTION_RULES = [
  ['website/docs/guides/', 'Guides'],
  ['website/docs/configuration/', 'Reference'],
  ['website/docs/workflows/', 'Reference'],
  ['website/docs/iac/', 'Reference'],
  ['website/docs/integrations/', 'Reference'],
  ['website/docs/', 'Documentation'],
  ['website/features/', 'Features'],
  ['website/connectors/', 'Connectors'],
  ['website/security/', 'Security'],
  ['website/use-cases/', 'Use cases'],
  ['website/ai-agents/', 'AI agents'],
  ['website/index.html', 'Overview'],
];

// Deliberate exclusions, each with the reason it is not documentation to answer from.
const EXCLUDED_PREFIXES = [
  // Describes unbuilt work; an agent that retrieves it will confidently explain features the user
  // does not have.
  'website/roadmap/',
  // Version-specific; the corpus already ships with the version it documents.
  'website/changelog/',
  // Competitor comparisons (/compare/): claims about other vendors' products, dated and sourced
  // from their documentation. Not documentation of this application — an in-app help answer
  // must never restate them — and five ~1,200-word pages would push the chunk count past MAX_CHUNKS.
  'website/compare/',
];
const EXCLUDED_FILES = [
  'website/404.html',                    // error page, no prose
  'website/googlef4908e4bf779aae8.html', // search-console verification stub
];

// The ~168 operator env vars, which nothing on the website covers.
// `title` overrides the file's own h1, which is a chapter number rather than a readable name.
const MARKDOWN_FILES = [
  { file: 'docs/09-deployment.md', section: 'Deployment', title: 'Deploying and configuring AccessFlow' },
];

// The frontend's own sources of truth for what the interface calls things (#925). Parsed, never
// paraphrased: the corpus quotes the labels a user actually sees, and a rename in either file
// fails the drift guard until the bundle is regenerated.
const SIDEBAR_FILE = 'frontend/src/components/common/Sidebar.tsx';
const LOCALES_FILE = 'frontend/src/locales/en.json';
const REVIEW_HUB_FILE = 'frontend/src/utils/reviewHubTabs.ts';

// The product-boundary chapter and the connector catalog it must agree with. The chapter marks
// its engine list as complete — wording the help prompt keys on to answer "not supported" rather
// than "I don't know" — so a connector the catalog knows and the chapter omits would turn that
// rule into a confident falsehood. The generator reads the catalog and fails on the gap.
const INTEGRATIONS_PAGE = 'website/docs/integrations/index.html';
const CONNECTORS_DIR = 'connectors';

const UI_VOCABULARY_SECTION = 'Navigation';
const UI_VOCABULARY_URL = 'https://accessflow.io/docs/';

// ---------------------------------------------------------------------------------------------
// Small helpers
// ---------------------------------------------------------------------------------------------

const sha256 = (s) => createHash('sha256').update(s, 'utf8').digest('hex');

const problems = [];
const fail = (msg) => problems.push(msg);

/** Rough cl100k-style token estimate: ~4 characters per word-piece, one token per punctuation mark. */
function estimateTokens(text) {
  let n = 0;
  for (const m of text.matchAll(/[A-Za-z0-9_]+|[^\sA-Za-z0-9_]/g)) {
    n += Math.max(1, Math.ceil(m[0].length / 4));
  }
  return n;
}

const NAMED_ENTITIES = {
  amp: '&', lt: '<', gt: '>', quot: '"', apos: "'", nbsp: ' ', ensp: ' ', emsp: ' ',
  mdash: '—', ndash: '–', hellip: '…', rarr: '→', larr: '←', times: '×', copy: '©',
  lsquo: '‘', rsquo: '’', ldquo: '“', rdquo: '”',
};

function decodeEntities(s) {
  return s.replace(/&(#x?[0-9a-fA-F]+|[a-zA-Z]+);/g, (whole, body) => {
    if (body.startsWith('#')) {
      const code = body[1] === 'x' || body[1] === 'X'
        ? Number.parseInt(body.slice(2), 16)
        : Number.parseInt(body.slice(1), 10);
      return Number.isFinite(code) ? String.fromCodePoint(code) : whole;
    }
    const named = NAMED_ENTITIES[body];
    return named === undefined ? whole : named;
  });
}

/** Collapses runs of spaces but keeps paragraph structure, so lists and tables stay readable. */
function normaliseWhitespace(s) {
  return s
    .replace(/[^\S\n]+/g, ' ')
    .replace(/ ?\n ?/g, '\n')
    .replace(/\n{3,}/g, '\n\n')
    .trim();
}

/** Strips markup from an already block-delimited fragment and decodes entities. */
function stripTags(html) {
  return normaliseWhitespace(decodeEntities(html.replace(/<[^>]+>/g, '')));
}

/** A heading or page title, collapsed onto one line — several carry a <br /> for hero layout. */
function titleText(html) {
  return stripTags(html.replace(/<br\s*\/?>/gi, ' ')).replace(/\s+/g, ' ').replace(/\.$/, '');
}

// The site's two markers for decorative, non-prose content: the accessibility attribute, and the
// `mock` class it names its animated product demos with.
const DECORATIVE_OPEN =
  /<([a-z]+)\b[^>]*(?:\baria-hidden="true"|\bclass="(?:[^"]*\s)?mock(?:\s[^"]*)?")[^>]*>/i;

/**
 * Removes every decorative element, contents included, by matching its opening tag to its own
 * closing tag. Regex alone cannot do this — the containers nest.
 *
 * This is not cosmetic. The homepage's animated editor demo flattens to ~685 tokens of invented
 * query ids, users and row counts, and the use-cases mock-ups add two more; dense with `audit`,
 * `QUERY_EXECUTED` and `HMAC-SHA256`, they rank near the top for "what does the audit log
 * record?" — and the agent would then recite `alice@co` and `q_42081` back to a user as if they
 * were documentation. Epic decision 3 makes the agent a documentation reader, not a data surface;
 * fabricated data dressed as documentation is the same failure by another route.
 */
function stripDecorative(html) {
  const openRe = DECORATIVE_OPEN;
  let out = html;
  for (;;) {
    const match = openRe.exec(out);
    if (!match) return out;
    const tag = match[1].toLowerCase();
    if (/\/>\s*$/.test(match[0])) {
      out = out.slice(0, match.index) + out.slice(match.index + match[0].length);
      continue;
    }
    const scanner = new RegExp(`<(/?)${tag}\\b[^>]*>`, 'gi');
    scanner.lastIndex = match.index + match[0].length;
    let depth = 1;
    let end = -1;
    let step;
    while ((step = scanner.exec(out)) !== null) {
      depth += step[1] === '/' ? -1 : 1;
      if (depth === 0) {
        end = scanner.lastIndex;
        break;
      }
    }
    // Unbalanced markup: drop to the end rather than loop forever.
    out = out.slice(0, match.index) + (end === -1 ? '' : out.slice(end));
  }
}

/** HTML → plain text, preserving list items, table cells and block boundaries. */
function htmlToText(html) {
  const withBreaks = html
    .replace(/<br\s*\/?>/gi, '\n')
    .replace(/<li[^>]*>/gi, '\n- ')
    .replace(/<\/(p|div|li|ul|ol|section|pre|table|tr|h4|h5|h6|blockquote|details|summary|figure|figcaption)>/gi, '\n')
    .replace(/<\/(td|th)>/gi, ' | ');
  return stripTags(withBreaks);
}

/** GitHub-flavoured heading slug, so the manifest URL resolves on github.com. */
function slugify(text) {
  return text
    .toLowerCase()
    .replace(/[^\p{L}\p{N} _-]/gu, '')
    .trim()
    .replace(/\s+/g, '-');
}

function listHtmlFiles(dir) {
  const abs = path.join(ROOT, dir);
  const out = [];
  for (const entry of readdirSync(abs, { withFileTypes: true }).sort((a, b) => a.name.localeCompare(b.name))) {
    const rel = `${dir}/${entry.name}`;
    if (entry.isDirectory()) out.push(...listHtmlFiles(rel));
    else if (entry.name.endsWith('.html')) out.push(rel);
  }
  return out;
}

// ---------------------------------------------------------------------------------------------
// Section extraction
// ---------------------------------------------------------------------------------------------

/**
 * Splits a page into `{ anchor, title, body }` sections on h2/h3 boundaries. The `id` attribute is
 * captured as the anchor when present — most guide chapters carry one, hub and marketing pages do
 * not, and those still chunk correctly with an empty anchor.
 */
function splitHtmlSections(mainHtml) {
  const headingRe = /<h([23])\b([^>]*)>([\s\S]*?)<\/h\1>/gi;
  const sections = [];
  let cursor = 0;
  let pending = null;
  let match;
  while ((match = headingRe.exec(mainHtml)) !== null) {
    const bodyHtml = mainHtml.slice(cursor, match.index);
    if (pending) {
      pending.body = htmlToText(bodyHtml);
      sections.push(pending);
    } else {
      const intro = htmlToText(bodyHtml);
      if (intro) sections.push({ anchor: '', title: null, body: intro });
    }
    const idAttr = /\bid="([^"]+)"/.exec(match[2]);
    pending = { anchor: idAttr ? idAttr[1] : '', title: titleText(match[3]), body: '' };
    cursor = headingRe.lastIndex;
  }
  if (pending) {
    pending.body = htmlToText(mainHtml.slice(cursor));
    sections.push(pending);
  } else {
    const only = htmlToText(mainHtml.slice(cursor));
    if (only) sections.push({ anchor: '', title: null, body: only });
  }
  return sections;
}

function splitMarkdownSections(md) {
  const lines = md.split('\n');
  const sections = [];
  let current = { anchor: '', title: null, lines: [] };
  let inFence = false;
  for (const line of lines) {
    if (/^\s*```/.test(line)) inFence = !inFence;
    const heading = inFence ? null : /^(#{2,3})\s+(.*)$/.exec(line);
    if (heading) {
      sections.push(current);
      const title = titleText(heading[2]).replace(/`/g, '');
      current = { anchor: slugify(title), title, lines: [] };
    } else {
      current.lines.push(line);
    }
  }
  sections.push(current);
  return sections
    .map((s) => ({ anchor: s.anchor, title: s.title, body: s.lines.join('\n').replace(/\n{3,}/g, '\n\n').trim() }))
    .filter((s) => s.title !== null || s.body);
}

/**
 * Splits an over-budget section body into pieces that each fit `budget` tokens, preferring the
 * coarsest boundary that works: paragraphs, then lines, then words. The word fallback is not
 * theoretical — a single `<li>` in the datasources chapter is ~800 tokens on its own.
 */
function splitByTokens(body, budget) {
  const SEPARATORS = ['\n\n', '\n', ' '];

  const segment = (text, level) => {
    if (estimateTokens(text) <= budget) return [text];
    if (level >= SEPARATORS.length) return [text];
    const separator = SEPARATORS[level];
    const blocks = text.split(separator);
    const pieces = [];
    let buffer = '';
    for (const block of blocks) {
      const candidate = buffer ? buffer + separator + block : block;
      if (estimateTokens(candidate) <= budget) {
        buffer = candidate;
        continue;
      }
      if (buffer) pieces.push(buffer);
      buffer = '';
      const deeper = segment(block, level + 1);
      // All but the last piece are final; the last one keeps accumulating.
      pieces.push(...deeper.slice(0, -1));
      buffer = deeper[deeper.length - 1] ?? '';
    }
    if (buffer) pieces.push(buffer);
    return pieces;
  };

  const pieces = segment(body, 0).map((p) => p.trim()).filter(Boolean);
  return pieces.length > 0 ? pieces : [''];
}

// ---------------------------------------------------------------------------------------------
// Chunk building
// ---------------------------------------------------------------------------------------------

const chunks = [];
const sources = [];

function addPage({ relPath, section, pageTitle, baseUrl, sections }) {
  const before = chunks.length;
  for (const raw of sections) {
    const body = raw.body.trim();
    // A floor, not just a non-empty check: ~23 sections are a chapter label plus a "Last updated"
    // stamp and no prose. They carry no answer, they are near-identical across pages (exactly the
    // duplicate text similarity search must not be dominated by), and each one churns on every
    // dateModified bump.
    if (estimateTokens(body) < MIN_SECTION_TOKENS) continue;
    const headingTitle = raw.title ?? pageTitle;
    const crumbs = ['AccessFlow Docs', section, pageTitle];
    if (raw.title && raw.title !== pageTitle) crumbs.push(raw.title);
    // The breadcrumb prefix is embedded with the chunk, so it has to come out of the budget.
    // 12 tokens covers the widest " (part n of m)" suffix a split can add.
    const budget = MAX_CHUNK_TOKENS - estimateTokens(crumbs.join(' > ')) - 12;
    const parts = splitByTokens(body, budget);
    // `order` restarts per section, so `id` depends only on that section's own anchor and part
    // index. With a page-global counter, inserting a section renumbers every later one and
    // re-embeds the whole page; this way an edit re-embeds the sections it actually touched.
    // The anchor falls back to a slug of the heading for the pages that ship no heading ids.
    const anchorKey = raw.anchor || slugify(raw.title ?? '') || 'intro';
    parts.forEach((part, order) => {
      const suffix = parts.length > 1 ? ` (part ${order + 1} of ${parts.length})` : '';
      const text = `${crumbs.join(' > ')}${suffix}\n\n${part}`;
      const id = sha256(`${relPath}#${anchorKey}:${order}`).slice(0, 16);
      chunks.push({
        id,
        path: relPath,
        url: raw.anchor ? `${baseUrl}#${raw.anchor}` : baseUrl,
        anchor: raw.anchor,
        title: headingTitle,
        section,
        order,
        tokens: estimateTokens(text),
        text,
      });
    });
  }
  return chunks.length - before;
}

function ingestHtml(relPath, section) {
  const html = readFileSync(path.join(ROOT, relPath), 'utf8');
  const canonical = /<link rel="canonical" href="([^"]+)"/.exec(html);
  if (!canonical) {
    fail(`${relPath}: no <link rel="canonical"> to derive the chunk URL from`);
    return;
  }
  const main = /<main\b[^>]*>([\s\S]*?)<\/main>/i.exec(html);
  if (!main) {
    fail(`${relPath}: no <main> element — the shared nav/footer cannot be separated from the content`);
    return;
  }
  // Drop the shared boilerplate: the sidebar table of contents, the breadcrumb trail and every
  // other in-page nav. Left in, ~10k words of near-duplicate link text would dominate similarity
  // search across all 49 pages.
  const withoutChrome = main[1]
    .replace(/<aside\b[^>]*>[\s\S]*?<\/aside>/gi, '')
    .replace(/<nav\b[^>]*>[\s\S]*?<\/nav>/gi, '')
    .replace(/<script\b[^>]*>[\s\S]*?<\/script>/gi, '')
    .replace(/<style\b[^>]*>[\s\S]*?<\/style>/gi, '')
    .replace(/<svg\b[^>]*>[\s\S]*?<\/svg>/gi, '')
    .replace(/<button\b[^>]*>[\s\S]*?<\/button>/gi, '')
    .replace(/<!--[\s\S]*?-->/g, '');
  const body = stripDecorative(withoutChrome);
  const h1 = /<h1[^>]*>([\s\S]*?)<\/h1>/i.exec(body);
  if (!h1) {
    fail(`${relPath}: no <h1> to title the page with`);
    return;
  }
  const pageTitle = titleText(h1[1]);
  const count = addPage({
    relPath,
    section,
    pageTitle,
    baseUrl: canonical[1],
    sections: splitHtmlSections(body.replace(/<h1[^>]*>[\s\S]*?<\/h1>/i, '')),
  });
  sources.push({ path: relPath, title: pageTitle, url: canonical[1], section, chunks: count, sha256: sha256(html) });
}

function ingestMarkdown(relPath, section, titleOverride) {
  const md = readFileSync(path.join(ROOT, relPath), 'utf8');
  const h1 = /^#\s+(.*)$/m.exec(md);
  const pageTitle = titleOverride ?? (h1 ? titleText(h1[1]) : path.basename(relPath));
  const baseUrl = `${GITHUB_BLOB}${relPath}`;
  const count = addPage({
    relPath,
    section,
    pageTitle,
    baseUrl,
    sections: splitMarkdownSections(md.replace(/^#\s+.*$/m, '')),
  });
  sources.push({ path: relPath, title: pageTitle, url: baseUrl, section, chunks: count, sha256: sha256(md) });
}

const isExcluded = (rel) =>
  EXCLUDED_FILES.includes(rel) || EXCLUDED_PREFIXES.some((prefix) => rel.startsWith(prefix));

/** Longest matching prefix wins, so website/docs/guides/ beats website/docs/. */
const sectionFor = (rel) =>
  SECTION_RULES.filter(([prefix]) => rel === prefix || rel.startsWith(prefix))
    .sort((a, b) => b[0].length - a[0].length)
    .map(([, label]) => label)[0];

for (const rel of listHtmlFiles('website')) {
  if (isExcluded(rel)) continue;
  const section = sectionFor(rel);
  if (!section) {
    fail(`${rel} matches no SECTION_RULES entry — add it to a section, or to EXCLUDED_FILES /`
      + ' EXCLUDED_PREFIXES with the reason it is not documentation the help agent answers from');
    continue;
  }
  ingestHtml(rel, section);
}
for (const entry of MARKDOWN_FILES) ingestMarkdown(entry.file, entry.section, entry.title);

const sidebarSource = readFileSync(path.join(ROOT, SIDEBAR_FILE), 'utf8');
const localesSource = readFileSync(path.join(ROOT, LOCALES_FILE), 'utf8');
const reviewHubSource = readFileSync(path.join(ROOT, REVIEW_HUB_FILE), 'utf8');
let messages = {};
try {
  messages = JSON.parse(localesSource);
} catch (error) {
  fail(`${LOCALES_FILE} is not parseable JSON: ${error.message}`);
}

// ---------------------------------------------------------------------------------------------
// Quick reference (epic decision 9): substituted for retrieved context when retrieval is
// unavailable — no pgvector, no embedding provider, or an Anthropic-only install. Generated here
// rather than hand-maintained in Java so it ships and versions with the corpus.
// ---------------------------------------------------------------------------------------------

// Routes with no place in an orientation block: the catch-all, the two SSO callbacks the browser
// only passes through, and the tab URLs of the unified review hub (which ROUTES names directly,
// because the pre-#772 paths they replaced are redirect stubs).
const ROUTES_NOT_LISTED = ['*', '/auth/oauth/callback', '/auth/saml/callback', '/api-reviews', '/deployment-reviews'];

// The screens the application serves. `purpose` is what the screen is for; `reachedBy` says how a
// user gets there and is present exactly when the sidebar has no entry for the route (#925) — the
// menu path of everything else is derived from Sidebar.tsx rather than retyped here, and the two
// are cross-checked both ways below.
const ROUTES = [
  ['/', 'Lands on the dashboard once signed in.', 'the application root; signing in lands here'],
  ['/dashboard', 'Personalized home: summary tiles, query trends, AI suggestions, weekly digest.'],
  ['/editor', 'Pick a datasource, write a query, and submit it for review.'],
  ['/queries', 'Queries the signed-in user submitted, with status and AI risk. A query admin sees the whole organization here.'],
  ['/queries/:id', 'One query: SQL, AI analysis, approval chain, results, audit trail.', 'open a row in Query history, or follow the link in a notification'],
  ['/reviews', 'Everything waiting on your decision, in tabs for queries, API calls, deployments and rollbacks.'],
  ['/reviews/:id/decide', 'Approve or reject one request, re-authenticating with your password or TOTP code. There is no comment field on this screen — the review queue is where a decision takes a comment.', 'follow the decision link in a review notification or push message'],
  ['/reviews/attestations', 'Access recertification worklist: certify or revoke standing grants.'],
  ['/request-groups', 'Grouped requests that bundle ordered query and API-call members.'],
  ['/request-groups/:id', 'One grouped request: its members, their order, and the aggregated approval.', 'open a row in Request Groups'],
  ['/request-groups/new', 'Build a grouped request and order its members.', 'the create action on Request Groups'],
  ['/request-groups/:id/edit', 'Change a grouped request before it is submitted.', 'the edit action on a grouped request that has not been submitted yet'],
  ['/request-groups/reviews', 'Review queue for grouped requests.'],
  ['/schema-change-sets', 'Author schema changes and promote them along a pipeline.'],
  ['/schema-change-sets/:id', 'One change set: statements, promotion ladder, history.', 'open a row in Change sets'],
  ['/schema-drift', 'Schema differences per environment against its baseline.'],
  ['/datasources', 'The registered databases: engine, connection settings and health. This is the administrator\'s registry, not a list of what you personally may query.'],
  ['/datasources/new', 'Register a database: engine, host, credentials, SSL mode.', 'the add action on Datasources'],
  ['/datasources/:id/settings', 'Per-datasource schema, masking, row security and ER diagram.', 'open a datasource from Datasources'],
  ['/api-connectors', 'Governed outbound REST, SOAP, GraphQL and gRPC connectors.'],
  ['/api-connectors/:id/settings', 'Per-connector schema, permissions, masking, classification tags, routing policies, pagination, rate limits and budget.', 'open a connector from API Connectors'],
  ['/api-editor', 'Compose a governed API call and submit it for review.'],
  ['/api-call-templates', 'Saved API calls to load into the API editor, with version history.'],
  ['/api-requests', 'API calls the user submitted, with status and AI risk.'],
  ['/api-requests/:id', 'One API call: request, AI analysis, approval chain, response.', 'open a row in API Requests'],
  ['/reviews?tab=api', 'The API requests queue.', 'the API requests tab of the Review queue — the older /api-reviews URL redirects here'],
  ['/deployments', 'Deployment requests raised by CI/CD pipelines.'],
  ['/deployments/:id', 'One deployment request: what it releases, its analysis and its decisions.', 'open a row in Deployments'],
  ['/reviews?tab=deployments', 'The deployment queue; ?tab=rollbacks is the rollback worklist.', 'the Deployments tab of the Review queue — the older /deployment-reviews URL redirects here'],
  ['/deployment-versions', 'What version each environment is running, and where it has drifted.'],
  ['/deployment-versions/:pipelineId', 'The same matrix for one pipeline, plus per-environment history.', 'open a pipeline from Version Matrix'],
  ['/deployment-metrics', 'DORA metrics and approval SLA per environment: deployment frequency, lead time, change failure rate, time to restore, approval latency, timeouts, break-glass.'],
  ['/deployment-metrics/:pipelineId', 'The same metrics for one pipeline.', 'the Metrics button on Deployments, or the Metrics tab of a pipeline'],
  ['/my-requests', 'All of the user\'s own queries, API requests, deployments, request groups and access requests in one newest-first list, with status. Shows who a request in review is waiting on, except for access requests.'],
  ['/my-access', 'Own access: what the user can do on each datasource, where it comes from, when it ends, and which other datasources they can request.'],
  ['/access-requests', 'Ask for access to a datasource, or track a request already made.'],
  ['/lifecycle/erasure', 'Right-to-erasure requests over personal data.'],
  ['/lifecycle/erasure-reviews', 'Review queue for erasure requests.'],
  ['/profile', 'Own account: display name, password, two-factor (TOTP), review delegation while you are away, API keys, Slack account link, notifications.', 'the user menu behind your avatar, top right'],
  ['/setup', 'First-run wizard.', 'shown automatically on a fresh install, until an active administrator exists; there is no menu entry for it'],
  ['/login', 'Sign in with password, OAuth 2.0 / OIDC or SAML 2.0 SSO.', 'where anyone who is not signed in is sent'],
  ['/forgot-password', 'Ask for a password-reset email.', 'the forgotten-password link on the sign-in screen'],
  ['/reset-password/:token', 'Set a new password from the link in that email.', 'the link in the password-reset email'],
  ['/invite/:token', 'Accept an invitation and choose a password.', 'the link in the invitation email'],
  ['/admin', 'Settings: every configuration page you may open, as searchable cards. Admins also see which areas are configured and which need attention.', 'the Settings link in the sidebar, or the command palette'],
  ['/admin/checkup', 'Configuration checkup: what is broken or risky in the configuration, why it matters and where to fix it.'],
  ['/admin/users', 'Create, deactivate and re-invite users; assign roles and permissions.'],
  ['/admin/groups', 'User groups and the grants attached to them.'],
  ['/admin/groups/:id', 'One group: its members and the permissions it grants them.', 'open a row in Groups'],
  ['/admin/roles', 'Roles and the permissions each one carries.'],
  ['/admin/service-accounts', 'Non-human identities for CI pipelines, AI agents and integrations, with their API keys.'],
  ['/admin/service-accounts/:id', 'One service account: overview, API keys (issue, rotate, revoke), MCP tool allow-list, rate limits, on-behalf-of principals and activity.', 'open an account from Service accounts'],
  ['/admin/organizations', 'Organizations (tenants) and their settings.'],
  ['/admin/organizations/:id', 'One organization and its settings.', 'open a row in Organizations'],
  ['/admin/jobs', 'Scheduled background jobs: their health and execution history (platform admins, read-only).'],
  ['/admin/languages', 'Which of the eight interface languages are offered.'],
  ['/admin/governance-domains', 'Whether this organization governs outbound API calls and CI/CD deployments, and whether it offers self-service access and erasure requests — which navigation, review tabs and dashboard widgets are shown.'],
  ['/admin/governance-presets', 'Preview a quick-start preset, then create its review plan, routing policies and SQL review ruleset.'],
  ['/admin/access-requests', 'Approve or reject incoming access requests.'],
  ['/admin/break-glass', 'Break-glass grants and the mandatory retro-review of each use.'],
  ['/admin/review-plans', 'Approval stages, approvers, timeouts, escalation.'],
  ['/admin/routing-policies', 'Typed conditions that auto-approve, auto-reject or route a request.'],
  ['/admin/decision-hooks', 'An external policy service asked about requests no routing policy matched; it can escalate or reject, never approve.'],
  ['/admin/sql-review', 'Deterministic SQL review rulesets: each rule\'s severity (off, warn, block), per environment or as the organization default. The Custom rules tab composes your own rules and tests them against sample SQL.'],
  ['/admin/attestation', 'Scheduled attestation campaigns over standing grants.'],
  ['/admin/attestation/:id', 'One campaign: its scope, progress and evidence export.', 'open a campaign from Attestation'],
  ['/admin/ai-configs', 'AI providers: OpenAI, Anthropic, Ollama, OpenAI-compatible and Hugging Face for analysis; Voyage AI for embeddings only.'],
  ['/admin/ai-configs/new', 'Add an AI provider configuration.', 'the add action on AI configurations'],
  ['/admin/ai-configs/:id', 'Edit one AI provider configuration, its prompt and its knowledge base.', 'open a row in AI configurations'],
  ['/admin/ai-analyses', 'History of every AI analysis, with tokens and latency.'],
  ['/admin/anomalies', 'User-behaviour anomalies the AI flagged.'],
  ['/admin/langfuse', 'Langfuse tracing for AI calls.'],
  ['/admin/help-agent', 'In-app help assistant: bind it to an AI provider, tune retrieval and retention, and re-index the bundled documentation.'],
  ['/admin/connectors', 'Connector catalog: engines available and their driver pins.'],
  ['/admin/drivers', 'Uploaded JDBC driver JARs for custom engines.'],
  ['/admin/datasource-health', 'Connection health across every registered datasource.'],
  ['/admin/data-classifications', 'Classification tags and the masking they derive.'],
  ['/admin/deployment-pipelines', 'CI/CD pipelines, environments, freeze windows and permissions.'],
  ['/admin/deployment-pipelines/:id', 'One pipeline: environments, permissions, freeze windows, routing policies and the CI snippet.', 'open a pipeline from Deployment Pipelines'],
  ['/admin/notifications', 'Notification channels: email, Slack, webhooks, Discord, Telegram, Microsoft Teams, PagerDuty, ServiceNow and Jira.'],
  ['/admin/slack', 'Slack workspace connection.'],
  ['/admin/oauth2', 'OAuth 2.0 / OIDC sign-in providers.'],
  ['/admin/saml', 'SAML 2.0 single sign-on.'],
  ['/admin/scim', 'SCIM 2.0 provisioning tokens and attribute mapping.'],
  ['/admin/network-zones', 'Limit datasources by client network (IP range).'],
  ['/admin/audit-log', 'The tamper-evident audit log, filterable and exportable.'],
  ['/admin/audit-sinks', 'Where audit rows are streamed for long-term retention.'],
  ['/admin/auditor', 'Compliance reports and signed PDF / CSV exports.'],
  ['/admin/over-provisioned-access', 'Grants nobody has used, suggested for revocation.'],
  ['/admin/privileged-access', 'Who can bypass the permission gate — query admins and break-glass holders — and how often they have.'],
  ['/admin/access-simulations', 'Trace why a query would be approved, held or refused, and look up who can read, write or run DDL on a table.'],
  ['/admin/lifecycle/policies', 'Data retention and erasure policies.'],
];

/** Drops a trailing "— what it does" clause, which every connector page repeats verbatim. */
const shortTitle = (title) => {
  const head = title.split(' — ')[0];
  return head.length >= 12 ? head : title;
};

const LIFECYCLE = [
  '1. Submit — a user picks a datasource and writes a query. AccessFlow parses it before anything runs, and rejects what it cannot parse or what reads a table that user is not allowed to read.',
  '2. Analyse — if the datasource has AI analysis enabled, a model scores the query for risk and explains what it does. Status: PENDING_AI.',
  '3. Route — the query can be approved without a human: by a routing policy, or because the user already holds a standing time-bound grant that pre-approves it. Otherwise the datasource review plan decides who must approve. Status: PENDING_REVIEW.',
  '4. Approve — every stage of the approval chain must clear. Nobody can approve their own query, not even an admin. Status: APPROVED, REJECTED or TIMED_OUT.',
  '5. Execute — the proxy runs the query under masking, row-level security and row caps, and records the result. Status: EXECUTED or FAILED.',
];

const RULES = [
  'A user can never approve their own request, regardless of role.',
  'Break-glass bypasses AI and review, but only for someone holding the break-glass permission on that datasource; it pages every admin and opens a mandatory retro-review.',
  'The audit log is insert-only — the application database role has no UPDATE or DELETE on it.',
  'Datasource credentials are AES-256-GCM encrypted at rest and are never returned by any endpoint.',
  'The help agent reads documentation only. It cannot see queries, results, audit rows, schemas or datasources, and it cannot act on your behalf.',
];

// What the product is, and — the half the documentation otherwise never states — what it is not.
// Hand-written like LIFECYCLE and RULES, and kept short: it lands near the top of the quick
// reference, ahead of the navigation block, because the renderer truncates the tail first.
// "Complete" is load-bearing: `HelpChatPromptRenderer` lets the model say "AccessFlow does not
// offer it" only from a list the documentation marks complete. The engine line is derived from
// the connector catalog, not retyped — see connectorNames() below.
const PRODUCT_FACTS_HEADING = 'What AccessFlow is, and what it is not';
const PRODUCT_FACTS = [
  'AccessFlow is an application-layer proxy: a person or a tool submits a request to AccessFlow, and after approval AccessFlow runs it against the datasource with the credential it holds. Nobody receives the database password.',
  'Every way in (complete list): the web UI; the REST API under /api/v1 with a JWT session or an API key (personal keys under Profile → API keys, service-account keys for automation); the MCP server for AI agents; the Terraform / OpenTofu provider; the GitHub Actions, GitLab CI and Azure Pipelines templates; SCIM 2.0 provisioning; SSO over SAML 2.0 or OAuth 2.0 / OIDC.',
  'It is not a driver or a database endpoint: no database wire protocol, no ODBC, JDBC or ADO.NET driver, no connection string, no host and port for psql, DBeaver, Tableau or C#, Java or Python code to point at. An application runs a governed query through the REST API (POST /api/v1/queries, then GET /api/v1/queries/{id}/results once executed); an AI agent through the MCP server.',
  'It is not a database, does not manage the grants inside one, and is not a hosted service: self-hosted only, with Docker Compose or Helm, on its own PostgreSQL (pgvector) and Redis, under Apache 2.0.',
  'Sign-in methods (complete list): email and password, optionally with TOTP; OAuth 2.0 / OIDC (Google, GitHub, GitHub Enterprise Server, Microsoft, GitLab, any other OIDC provider); SAML 2.0; API keys for programs and agents.',
  'AI providers (complete list): Anthropic, OpenAI, Ollama, any OpenAI-compatible endpoint and Hugging Face for analysis and help; for embeddings the same minus Anthropic, plus Voyage AI.',
  'It stores the query or call text, AI analyses, decisions, the audit log, masked result snapshots and encrypted credentials — never a copy of your database.',
  'Three governance surfaces share one approval pipeline and one audit trail: database queries, outbound REST / SOAP / GraphQL / gRPC calls, and CI/CD deployments.',
];

/**
 * Every engine the connector catalog ships, by display name, plus the open JDBC slot. The quick
 * reference quotes this as the complete engine list, and the integrations chapter must name each
 * one too — a catalog entry the chapter omits fails the build rather than making the chapter lie.
 */
function connectorNames() {
  const dir = path.join(ROOT, CONNECTORS_DIR);
  const names = [];
  for (const entry of readdirSync(dir, { withFileTypes: true }).sort((a, b) => a.name.localeCompare(b.name))) {
    const manifest = path.join(dir, entry.name, 'connector.json');
    if (!entry.isDirectory() || !existsSync(manifest)) continue;
    const { name } = JSON.parse(readFileSync(manifest, 'utf8'));
    if (typeof name !== 'string' || name.trim() === '') {
      fail(`${CONNECTORS_DIR}/${entry.name}/connector.json has no "name"`);
      continue;
    }
    names.push(name);
  }
  if (names.length === 0) fail(`${CONNECTORS_DIR}/ has no connector.json manifests`);
  return names;
}

const engineNames = connectorNames();
{
  const page = readFileSync(path.join(ROOT, INTEGRATIONS_PAGE), 'utf8').replace(/&amp;/g, '&');
  for (const name of engineNames) {
    if (!page.includes(name)) {
      fail(`${INTEGRATIONS_PAGE} does not name "${name}" — its engine list claims to be complete,`
        + ` and ${CONNECTORS_DIR}/ ships that connector. Add it under #supported-engines`);
    }
  }
}
const ENGINE_LINE = `Supported engines (complete list): ${engineNames.join(', ')}; and any other JDBC-compatible engine via an admin-uploaded driver JAR. Outbound REST, SOAP, GraphQL and gRPC APIs are governed too.`;

// The route table above is hand-written prose, but it must not drift from the router. Cross-check
// it against App.tsx and fail both ways: a route the application serves but nobody described, and
// a description of a route that no longer exists. Without this the quick reference rots silently —
// the generator's inputs would not change, so the CI drift guard would stay green.
const APP_ROUTES_FILE = 'frontend/src/App.tsx';
const appRoutes = new Set(
  [...readFileSync(path.join(ROOT, APP_ROUTES_FILE), 'utf8').matchAll(/path="([^"]+)"/g)]
    .map((m) => m[1])
    .filter((route) => !ROUTES_NOT_LISTED.includes(route)),
);
const describedRoutes = new Set(ROUTES.map(([route]) => route.split('?')[0]));
for (const route of appRoutes) {
  if (!describedRoutes.has(route)) {
    fail(`${APP_ROUTES_FILE} serves ${route} but ROUTES in this script does not describe it —`
      + ' add a line saying what the screen is for, or add it to ROUTES_NOT_LISTED');
  }
}
for (const route of describedRoutes) {
  if (!appRoutes.has(route)) {
    fail(`ROUTES describes ${route}, which ${APP_ROUTES_FILE} no longer serves — remove or update it`);
  }
}

// ---------------------------------------------------------------------------------------------
// UI vocabulary (#925): the app's own names for its screens and controls
// ---------------------------------------------------------------------------------------------
//
// Everything above describes the product in the documentation's words. That is not what a user
// clicks. The corpus called /editor the "SQL editor" while the sidebar says "Query editor", and
// the agent — having no menu path to offer — answered with a URL instead. An instruction naming a
// menu item that is not there reads authoritative and sends the reader looking for nothing.
//
// So the vocabulary is derived, never retyped: the group/sub-section/item tree out of Sidebar.tsx
// and every label out of en.json. A rename in either file changes this output, the committed
// bundle no longer matches, and the `help-corpus` CI job fails until it is regenerated. Where the
// two sources stop agreeing with each other, or with ROUTES, the build fails with a message
// rather than emitting stale text.

/** Resolves a dotted i18n key to its English string, failing loudly on a key that no longer exists. */
function uiLabel(key) {
  let node = messages;
  for (const part of key.split('.')) {
    node = node !== null && typeof node === 'object' ? node[part] : undefined;
  }
  if (typeof node !== 'string' || node.trim() === '') {
    fail(`${LOCALES_FILE} has no string at "${key}" — the label it names was renamed or removed.`
      + ` A nav.* key is referenced from ${SIDEBAR_FILE}; anything else is named by`
      + ' CONTROL_VOCABULARY in this script. Follow the rename so the corpus keeps quoting what the'
      + ' interface actually says');
    return `«${key}»`;
  }
  // A placeholder would reach the reader as a literal "{{count}}". Curate a key without one.
  if (node.includes('{{')) {
    fail(`${LOCALES_FILE} value at "${key}" interpolates ("${node}") — name a placeholder-free key instead`);
    return `«${key}»`;
  }
  return node;
}

/**
 * The any-of permission set the sidebar gates the review queue on, read from its own declaration
 * rather than hardcoded — it is derived there from the per-tab map, and a new queue tab changes it.
 */
function reviewHubPermissions() {
  const literal = /REVIEW_HUB_TAB_PERMISSION[^=]*=\s*\{([\s\S]*?)\n\};/.exec(reviewHubSource);
  if (!literal) {
    fail(`${REVIEW_HUB_FILE}: no REVIEW_HUB_TAB_PERMISSION literal — ${SIDEBAR_FILE} gates the`
      + ' review queue on the set derived from it, so this script cannot say who sees that entry');
    return [];
  }
  const permissions = [...literal[1].matchAll(/:\s*'([A-Z_]+)'/g)].map((m) => m[1]);
  if (permissions.length === 0) {
    fail(`${REVIEW_HUB_FILE}: REVIEW_HUB_TAB_PERMISSION names no permissions`);
  }
  return [...new Set(permissions)];
}

const GROUPS_DECLARATION = 'const GROUPS: NavGroup[] = [';

/**
 * Reads the `GROUPS` literal out of Sidebar.tsx as data.
 *
 * The generator is dependency-free by design, so this is a regex pass in the same spirit as the
 * `path="…"` scan of App.tsx: strip the JSX icons, turn `t('nav.x')` into the key it resolves,
 * inline the one imported permission constant, and quote the keys — then let `JSON.parse` be the
 * validator. When the literal's shape stops matching, parsing fails and so does the build; it never
 * degrades to a partial nav tree, which would silently drop destinations from the corpus.
 */
function parseNavGroups() {
  const declaration = sidebarSource.indexOf(GROUPS_DECLARATION);
  if (declaration < 0) {
    fail(`${SIDEBAR_FILE}: no "${GROUPS_DECLARATION}" declaration — the nav tree moved or was renamed`);
    return [];
  }
  const open = declaration + GROUPS_DECLARATION.length - 1;
  let depth = 0;
  let end = -1;
  for (let i = open; i < sidebarSource.length; i += 1) {
    const ch = sidebarSource[i];
    if (ch === '[' || ch === '{') depth += 1;
    else if (ch === ']' || ch === '}') {
      depth -= 1;
      if (depth === 0) {
        end = i + 1;
        break;
      }
    }
  }
  if (end < 0) {
    fail(`${SIDEBAR_FILE}: the GROUPS literal never closes — brackets are unbalanced`);
    return [];
  }
  const asJson = sidebarSource.slice(open, end)
    .split('\n').filter((line) => !line.trim().startsWith('//')).join('\n')
    .replace(/icon:\s*<[A-Za-z]+\s*\/>\s*,?/g, '')
    .replace(/\bREVIEW_HUB_PERMISSIONS\b/g, JSON.stringify(reviewHubPermissions()))
    .replace(/\bt\('([^']*)'\)/g, '"$1"')
    .replace(/'([^'"\\]*)'/g, '"$1"')
    .replace(/([{,]\s*)([A-Za-z_][A-Za-z0-9_]*)\s*:/g, '$1"$2":')
    .replace(/,(\s*[}\]])/g, '$1');
  try {
    return JSON.parse(asJson);
  } catch (error) {
    fail(`${SIDEBAR_FILE}: the GROUPS literal no longer reads as data (${error.message}) — its shape`
      + ' changed; teach parseNavGroups() the new shape rather than letting the corpus go stale');
    return [];
  }
}

/**
 * Sentence naming who sees a destination, from the `permissions` array the sidebar filters on:
 * any-of, unless the entry sets `requireAllPermissions`.
 */
function visibilityOf(item) {
  const permissions = Array.isArray(item.permissions) ? item.permissions : [];
  if (permissions.length === 0) {
    if (item.platformAdmin === true) {
      return 'platform administrators only';
    }
    // `canSee` is `hasAnyPermission(user, it.permissions) || (platformAdmin && …)`, and
    // `hasAnyPermission` is `permissions.some(...)` — an empty array is false for *everyone*. So an
    // entry like this is visible to nobody, and any sentence this function could write about it
    // would send a reader after a menu item that is not on their screen.
    fail(`${SIDEBAR_FILE}: "${item.to}" has an empty permissions array and no platformAdmin flag,`
      + ' so hasAnyPermission() hides it from every user — give it the permissions that reveal it');
    return 'visible to nobody as declared';
  }
  const conjunction = item.requireAllPermissions === true ? 'and' : 'or';
  const named = permissions.length === 1
    ? permissions[0]
    : `${permissions.slice(0, -1).join(', ')} ${conjunction} ${permissions[permissions.length - 1]}`;
  return `needs ${named}${item.platformAdmin === true ? ', or platform administrator' : ''}`;
}

/** The nav tree flattened to one entry per destination, in the order the sidebar renders them. */
function flattenNavGroups(groups) {
  const destinations = [];
  for (const group of groups) {
    const groupLabel = group.label ? uiLabel(group.label) : null;
    const collect = (items, subgroupLabel) => {
      for (const item of items ?? []) {
        const itemLabel = uiLabel(item.label);
        destinations.push({
          route: item.to,
          label: itemLabel,
          group: groupLabel,
          subgroup: subgroupLabel,
          menuPath: [groupLabel, subgroupLabel, itemLabel].filter(Boolean).join(' → '),
          visibility: visibilityOf(item),
        });
      }
    };
    collect(group.items, null);
    for (const subgroup of group.subgroups ?? []) collect(subgroup.items, uiLabel(subgroup.label));
  }
  return destinations;
}

const navDestinations = flattenNavGroups(parseNavGroups());
const navByRoute = new Map(navDestinations.map((destination) => [destination.route, destination]));
const routePurpose = new Map(ROUTES.map(([route, purpose]) => [route, purpose]));

// Cross-check the nav tree against ROUTES in both directions, the way ROUTES is already
// cross-checked against the router. Every route is reached either from a menu entry or by some
// other means, never both and never neither — so a destination that leaves the menu has to be
// given the prose saying how it is reached now, and one that joins it has to be described.
// Only meaningful once the nav tree actually parsed. Skipping it on an empty tree keeps a single
// "GROUPS no longer reads as data" failure from being buried under one line per described route.
for (const destination of navDestinations) {
  if (!routePurpose.has(destination.route)) {
    fail(`${SIDEBAR_FILE} puts "${destination.menuPath}" at ${destination.route}, which ROUTES in`
      + ' this script does not describe — add a line saying what the screen is for');
  }
}
for (const [route, , reachedBy] of navDestinations.length === 0 ? [] : ROUTES) {
  const destination = navByRoute.get(route);
  if (destination && reachedBy) {
    fail(`ROUTES says ${route} is reached by "${reachedBy}", but ${SIDEBAR_FILE} lists it as`
      + ` "${destination.menuPath}" — drop the third element and let the menu path be derived`);
  }
  if (!destination && !reachedBy) {
    fail(`ROUTES describes ${route}, which has no sidebar entry — add a third element saying how a`
      + ' user reaches it, or add the entry to Sidebar.tsx');
  }
}

// The primary-action vocabulary for the submit, review and execute path. Curated by hand
// and deliberately short: en.json holds thousands of strings, and a blanket dump of the tooltips
// and toasts among them would drown retrieval. Only the reference is hand-written — every label is
// resolved from en.json, so what the corpus quotes is what the control actually says, and a rename
// fails the build instead of leaving the agent quoting a button nobody can find.
// `screen` names the screen for routes the sidebar does not list; for the rest it is derived.
const CONTROL_VOCABULARY = [
  {
    route: '/editor',
    controls: [
      ['editor.title', 'page heading', 'The heading at the top of this screen. It differs from the menu entry that opens it, which is the label in the sidebar block above — this is the one screen where the two names disagree.'],
      ['editor.datasource_label', 'field', 'Which database the query runs against.'],
      ['editor.text_to_sql.label', 'field', 'Optional plain-language description the AI turns into SQL. Present only on a datasource whose engine supports text-to-SQL.'],
      ['editor.text_to_sql.generate_button', 'button', 'Writes a draft query from that description. Shown with the field above.'],
      ['editor.format_button', 'button', 'Reformats the SQL. Shown only for engines whose syntax can be formatted.'],
      ['editor.templates_button', 'button', 'Opens the saved query templates.'],
      ['editor.save_template_button', 'button', 'Saves the current query as a template.'],
      ['editor.justification_label', 'field', 'Why the query is being run. Not enforced: a normal submission is accepted without one.'],
      ['editor.justification_required_note', 'note', 'The advisory qualifier beside the Justification label. It marks what a reviewer expects, not a validation rule — the same note on the Emergency access modal marks a field that is enforced.'],
      ['editor.justification_placeholder', 'placeholder', 'The prompt inside the empty Justification field.'],
      ['editor.analyze_button', 'button', 'Runs the AI risk analysis. Shown only on a datasource with AI analysis enabled, where it is a precondition rather than a side-trip: Submit for review stays disabled until a fresh analysis exists.'],
      ['editor.submit_disabled_needs_analysis_tooltip', 'tooltip', 'Why Submit for review is greyed out before the analysis has run.'],
      ['editor.dry_run_button', 'button', 'Asks the database for an execution plan without running the query.'],
      ['editor.schedule_label', 'field', 'Optional date and time for the approved query to run automatically. Mutually exclusive with Recurring execution.'],
      ['editor.recurrence_label', 'field', 'Optional repeating schedule. Mutually exclusive with Scheduled execution.'],
      ['editor.submit_button', 'button', 'Sends the query into the review workflow. Disabled until the SQL is non-empty and, where AI analysis is enabled, a fresh analysis exists.'],
      ['editor.break_glass_button', 'button', 'Runs immediately, bypassing review — only for someone holding the break-glass permission on that datasource.'],
      ['editor.break_glass_justification_placeholder', 'placeholder', 'The justification field inside that modal, which unlike the ordinary one is enforced.'],
      ['editor.history_button', 'button', 'Opens Query history — every query you have submitted, not only the ones written here.'],
    ],
  },
  {
    route: '/queries',
    controls: [
      ['queries.list.search_placeholder', 'placeholder', 'Filters the list by SQL, id or submitter.'],
      ['queries.list.col_status', 'column', 'Where the query stands in the workflow.'],
      ['queries.list.col_risk', 'column', 'The risk rating the AI analysis gave it.'],
    ],
  },
  {
    route: '/queries/:id',
    screen: 'Query detail',
    controls: [
      ['queries.detail.card_justification', 'section', 'The justification the submitter gave.'],
      ['queries.detail.card_ai', 'section', 'The AI risk score and its explanation.'],
      ['queries.detail.card_execution', 'section', 'For a write or a failed run: rows affected, duration, any database error.'],
      ['queries.detail.execute_button', 'button', 'Runs an approved query now.'],
      ['queries.detail.cancel_query', 'button', 'Withdraws a query the submitter no longer wants reviewed.'],
      ['queries.detail.replay_button', 'button', 'Re-submits the same SQL against a test datasource; it re-enters review.'],
      ['queries.detail.export_csv', 'button', 'Exports the result rows as CSV, subject to the export policy.'],
      ['queries.detail.export_pdf', 'button', 'Exports the result rows as PDF, subject to the export policy.'],
    ],
  },
  {
    route: '/reviews',
    controls: [
      ['reviews.empty_title', 'empty state', 'Shown when nothing is waiting on you.'],
      ['common.approve', 'row action', 'Approves that one query, from its row in the queue.'],
      ['common.reject', 'row action', 'Opens the rejection modal for that one query.'],
      ['reviews.reject_modal_confirm', 'button', 'Confirms the rejection inside that modal; it stays disabled until a comment is entered.'],
      ['reviews.bulk.approve_selected', 'button', 'Approves every selected row with one shared comment.'],
      ['reviews.bulk.reject_selected', 'button', 'Rejects every selected row with one shared comment.'],
      ['reviews.bulk.request_changes_selected', 'button', 'Sends every selected row back to its submitter.'],
    ],
  },
  {
    route: '/reviews/:id/decide',
    screen: 'Approve or reject',
    controls: [
      ['reviews.decide.approve', 'button', 'Records an approval and forwards the query to execution.'],
      ['reviews.decide.reject', 'button', 'Records a rejection and notifies the submitter.'],
      ['reviews.decide.password_label', 'field', 'Re-authentication before the decision is committed.'],
      ['reviews.decide.totp_label', 'field', 'The one-time code instead, when two-factor is on.'],
      ['reviews.decide.own_query', 'message', 'Shown when the signed-in user submitted the query themselves — nobody reviews their own.'],
    ],
  },
  {
    route: '/profile',
    screen: 'Profile',
    controls: [
      ['user_menu.profile', 'menu entry', 'Opens the profile screen, from the avatar menu at the top right.'],
      ['user_menu.sign_out', 'menu entry', 'Ends the session, from that same menu.'],
      ['profile.notifications.title', 'card', 'Per category: in-app, email, push or Slack message. Security alerts always arrive in-app and by email, at once.'],
      ['profile.notifications.label_quiet_hours', 'switch', 'Between two times: no push or Slack, and emails wait. Not for security alerts.'],
    ],
  },
];

const NAV_PREAMBLE = [
  'Screens are reached from the left sidebar, a two-level menu: a group heading, an optional',
  'collapsible sub-section, then the destination. Name a screen by the label below and give its',
  'menu path — "Workflow → Database → Query editor" — rather than its URL.',
  '',
  'The menu is filtered by permission. An entry appears only for someone holding one of the',
  'permissions listed with it, and a sub-section or group left with nothing visible is hidden',
  'entirely. Say which permission a destination needs rather than asserting it is in every',
  "reader's sidebar.",
].join('\n');

/** Heading for a group of destinations: the menu path down to, but not including, the item. */
const TOP_OF_SIDEBAR = 'Top of the sidebar (above the first group heading)';

function renderNavLines() {
  const lines = [];
  let heading = null;
  for (const destination of navDestinations) {
    const path = [destination.group ?? TOP_OF_SIDEBAR, destination.subgroup].filter(Boolean).join(' → ');
    if (path !== heading) {
      if (heading !== null) lines.push('');
      lines.push(`  ${path}`);
      heading = path;
    }
    lines.push(`    ${destination.label} · ${destination.route} · ${destination.visibility}`
      + ` — ${routePurpose.get(destination.route) ?? ''}`);
  }
  return lines;
}

function renderOffMenuLines() {
  return ROUTES.filter(([route, , reachedBy]) => reachedBy && !navByRoute.has(route))
    .map(([route, purpose, reachedBy]) => `  ${route} — ${purpose} How you get there: ${reachedBy}.`);
}

function renderControlLines() {
  const lines = [];
  for (const entry of navDestinations.length === 0 ? [] : CONTROL_VOCABULARY) {
    if (!routePurpose.has(entry.route)) {
      fail(`CONTROL_VOCABULARY names ${entry.route}, which ROUTES does not describe`);
    }
    const destination = navByRoute.get(entry.route);
    if (!destination && !entry.screen) {
      fail(`CONTROL_VOCABULARY names ${entry.route}, which has no sidebar entry to take a name from`
        + ' — give the entry a `screen` name');
    }
    if (lines.length > 0) lines.push('');
    // The top group has no heading, so its items' menu path is the label itself; saying
    // "Review queue (Review queue)" would read as a mistake.
    const where = destination && destination.menuPath !== destination.label
      ? destination.menuPath
      : 'at the top of the sidebar';
    lines.push(destination
      ? `  ${destination.label} (${where})`
      : `  ${entry.screen ?? entry.route} (${entry.route})`);
    for (const [key, kind, note] of entry.controls) {
      lines.push(`    "${uiLabel(key)}" — ${kind}. ${note}`);
    }
  }
  return lines;
}

const navLines = renderNavLines();
const offMenuLines = renderOffMenuLines();
const controlLines = renderControlLines();

// Emitted as one synthetic page so the retrieval path carries the same vocabulary the
// quick-reference block does. It cites the documentation hub: the derived vocabulary has no page of
// its own on the website, and a citation the reader can open beats one pointing at a source file
// they cannot. Each section is left whole for `addPage` to split on its own token budget — carving
// it up per menu group here would leave the one-item groups under MIN_SECTION_TOKENS and drop them
// silently, which is the failure this whole change exists to remove.
const UI_VOCABULARY_TITLE = 'Finding your way around the AccessFlow interface';
const uiVocabularyChunks = addPage({
  relPath: SIDEBAR_FILE,
  section: UI_VOCABULARY_SECTION,
  pageTitle: UI_VOCABULARY_TITLE,
  baseUrl: UI_VOCABULARY_URL,
  sections: [
    { anchor: '', title: 'The sidebar menu', body: `${NAV_PREAMBLE}\n\n${navLines.join('\n')}` },
    {
      anchor: '',
      title: 'Buttons and fields on the main screens',
      body: 'The exact control labels on the submit, review and execute path. Quote them verbatim'
        + ` in step-by-step instructions, with any condition noted beside them.\n${controlLines.join('\n')}`,
    },
    {
      anchor: '',
      title: 'Screens outside the menu sections',
      body: 'These screens are real but sit in no section of the sidebar menu, so say how each one'
        + ` is reached, as given beside it, rather than giving a menu path.\n${offMenuLines.join('\n')}`,
    },
  ],
});
sources.push({
  path: SIDEBAR_FILE,
  title: UI_VOCABULARY_TITLE,
  url: UI_VOCABULARY_URL,
  section: UI_VOCABULARY_SECTION,
  chunks: uiVocabularyChunks,
  // All three inputs, so the manifest records everything the derived vocabulary was derived from.
  sha256: sha256([sidebarSource, localesSource, reviewHubSource].join('\u0000')),
});

const quickReference = [
  'AccessFlow — quick reference',
  '',
  'AccessFlow is an open-source database access governance platform. It sits as a full query',
  'proxy between people and the databases, warehouses, outbound APIs and CI/CD pipelines they',
  'need, and enforces configurable AI analysis and human approval before anything runs. Every',
  'decision and execution lands in a tamper-evident audit log.',
  '',
  'The query lifecycle',
  ...LIFECYCLE.map((line) => `  ${line}`),
  '',
  'Rules that never bend',
  ...RULES.map((line) => `  - ${line}`),
  '',
  PRODUCT_FACTS_HEADING,
  ...[...PRODUCT_FACTS, ENGINE_LINE].map((line) => `  - ${line}`),
  '',
  'Where things are in the app',
  ...NAV_PREAMBLE.split('\n').map((line) => (line ? `  ${line}` : '')),
  '',
  ...navLines,
  '',
  'Buttons and fields on the main screens (quote these labels verbatim)',
  ...controlLines,
  '',
  'Screens outside the menu sections',
  ...offMenuLines,
  '',
  // Titles only, no URLs: the model emits [n] citation indices and the server resolves them to
  // {title, url} (epic decision 6). Feeding it link targets would invite it to write its own.
  'What the documentation covers',
  ...[...new Set(sources.map((s) => s.section))].map(
    (section) => `  ${section}: ${sources.filter((s) => s.section === section).map((s) => shortTitle(s.title)).join('; ')}`,
  ),
  '',
].join('\n');

// ---------------------------------------------------------------------------------------------
// Assertions
// ---------------------------------------------------------------------------------------------

if (chunks.length < MIN_CHUNKS || chunks.length > MAX_CHUNKS) {
  fail(`chunkCount ${chunks.length} is outside the expected ${MIN_CHUNKS}-${MAX_CHUNKS} range.`
    + ' A large drop means a selector broke; steady growth past the ceiling as documentation is'
    + ' added is legitimate — widen MAX_CHUNKS in this script.');
}
const seen = new Map();
for (const chunk of chunks) {
  if (chunk.tokens > MAX_CHUNK_TOKENS) {
    fail(`chunk ${chunk.id} (${chunk.path}#${chunk.anchor} "${chunk.title}") is ${chunk.tokens} tokens, over the ${MAX_CHUNK_TOKENS} budget`);
  }
  if (seen.has(chunk.id)) {
    fail(`chunk id ${chunk.id} collides: ${seen.get(chunk.id)} and ${chunk.path}#${chunk.anchor}:${chunk.order}`
      + ' — two sections on one page share a heading slug; give one of them an explicit id');
  }
  seen.set(chunk.id, `${chunk.path}#${chunk.anchor}:${chunk.order}`);
  for (const prefix of EXCLUDED_PREFIXES) {
    if (chunk.path.startsWith(prefix)) fail(`chunk ${chunk.id} came from excluded source ${chunk.path}`);
  }
}
const quickReferenceTokens = estimateTokens(quickReference);
if (quickReferenceTokens < MIN_QUICK_REF_TOKENS || quickReferenceTokens > MAX_QUICK_REF_TOKENS) {
  fail(`quick-reference.txt is ${quickReferenceTokens} tokens, outside the ${MIN_QUICK_REF_TOKENS}-${MAX_QUICK_REF_TOKENS} range`);
}

if (problems.length > 0) {
  console.error('Help corpus build failed:');
  for (const p of problems) console.error(`  - ${p}`);
  process.exit(1);
}

// ---------------------------------------------------------------------------------------------
// Write
// ---------------------------------------------------------------------------------------------

const corpus = `${chunks.map((c) => JSON.stringify(c)).join('\n')}\n`;
const corpusSha = sha256(corpus);
if (!SHA256_RE.test(corpusSha)) {
  console.error(`Refusing to write a manifest with a malformed sha256: ${corpusSha}`);
  process.exit(1);
}
const corpusVersion = corpusSha.slice(0, 12);

let sourceCommit = 'unknown';
try {
  sourceCommit = execFileSync('git', ['rev-parse', 'HEAD'], { cwd: ROOT, encoding: 'utf8' }).trim();
} catch {
  // Not a git checkout (a source tarball, say) — the corpus itself is unaffected.
}

const manifestPath = path.join(OUT_DIR, 'manifest.json');
const manifest = {
  schemaVersion: SCHEMA_VERSION,
  corpusVersion,
  generatedAt: new Date().toISOString(),
  sourceCommit,
  chunkCount: chunks.length,
  sha256: corpusSha,
  quickReferenceSha256: sha256(quickReference),
  sources,
};

// Carry `generatedAt` / `sourceCommit` over when nothing about the content changed, so a
// regeneration of unchanged sources is byte-identical and the CI drift guard stays a pure
// content check.
if (existsSync(manifestPath)) {
  try {
    const previous = JSON.parse(readFileSync(manifestPath, 'utf8'));
    const unchanged = previous.schemaVersion === manifest.schemaVersion
      && previous.sha256 === manifest.sha256
      && previous.quickReferenceSha256 === manifest.quickReferenceSha256
      && previous.chunkCount === manifest.chunkCount
      && JSON.stringify(previous.sources) === JSON.stringify(manifest.sources);
    if (unchanged) {
      manifest.generatedAt = previous.generatedAt;
      manifest.sourceCommit = previous.sourceCommit;
    }
  } catch {
    // Unreadable previous manifest — write a fresh one.
  }
}

mkdirSync(OUT_DIR, { recursive: true });
writeFileSync(path.join(OUT_DIR, 'corpus.jsonl'), corpus);
writeFileSync(path.join(OUT_DIR, 'quick-reference.txt'), quickReference);
writeFileSync(manifestPath, `${JSON.stringify(manifest, null, 2)}\n`);

console.log(
  `Help corpus built: ${chunks.length} chunks from ${sources.length} sources, `
  + `corpusVersion ${corpusVersion}, quick reference ${quickReferenceTokens} tokens.`,
);
