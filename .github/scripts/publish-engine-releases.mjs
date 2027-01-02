#!/usr/bin/env node
// Publishes each engine plugin jar as the asset of its own GitHub Release (issue #1880), which is
// where connectors/<id>/connector.json -> driver.url points. Jars are release assets, not files on
// gh-pages, so a clone never downloads them. Usage:
//
//   node .github/scripts/publish-engine-releases.mjs --jars <dir> [--target <commit>] [--dry-run]
//
// Safe to re-run: an engine version that is already published with the same bytes is skipped. The
// repository uses immutable releases, so a published version can never be replaced — different bytes
// under the same version fail here, and the fix is to bump the plugin version. `gh release create`
// uploads to a draft and then publishes, so a run that died in between leaves a draft; it is
// deleted and created again. Every jar is checked before the first release is created.
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import path from 'node:path';
import { parseArgs } from 'node:util';
import { engineReleaseProblem, parseEngineReleaseUrl } from './engine-release-url.mjs';

const { values: args } = parseArgs({
  options: {
    jars: { type: 'string' },
    target: { type: 'string' },
    'dry-run': { type: 'boolean', default: false },
  },
});

if (!args.jars) {
  console.error('Usage: publish-engine-releases.mjs --jars <dir> [--target <commit>] [--dry-run]');
  process.exit(1);
}

const CONNECTORS = path.resolve(process.cwd(), 'connectors');

function gh(...ghArgs) {
  return execFileSync('gh', ghArgs, { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] });
}

// null only when GitHub says there is no such release. Any other failure (network, auth) throws:
// reading it as "not published" would try to create a release that may already exist.
function findRelease(repo, tag) {
  try {
    return JSON.parse(gh('release', 'view', tag, '--repo', repo, '--json', 'isDraft,assets'));
  } catch (e) {
    if (String(e.stderr ?? '').includes('release not found')) return null;
    throw new Error(`could not look up release ${tag}: ${e.stderr || e.message}`);
  }
}

function assetProblem(release, tag, fileName, sha256) {
  const asset = release?.assets?.find((a) => a.name === fileName);
  if (!asset) return `release ${tag} is published without ${fileName}`;
  if (asset.digest !== `sha256:${sha256}`) {
    return `release ${tag} already holds different bytes (${asset.digest ?? 'no digest'}, built sha256:${sha256}) — bump the plugin version`;
  }
  return null;
}

function loadManifests() {
  return readdirSync(CONNECTORS, { withFileTypes: true })
    .filter((d) => d.isDirectory() && existsSync(path.join(CONNECTORS, d.name, 'connector.json')))
    .map((d) => JSON.parse(readFileSync(path.join(CONNECTORS, d.name, 'connector.json'), 'utf8')));
}

function plan(jarDir) {
  const jars = readdirSync(jarDir).filter((f) => f.endsWith('-all.jar')).sort();
  if (jars.length === 0) throw new Error(`no *-all.jar files in ${jarDir}`);
  const manifests = loadManifests();
  const problems = [];
  const entries = [];
  for (const fileName of jars) {
    const file = path.join(jarDir, fileName);
    const sha256 = createHash('sha256').update(readFileSync(file)).digest('hex');
    // Two connectors can share one jar (Cassandra/ScyllaDB, Elasticsearch/OpenSearch).
    const owners = manifests.filter((m) => m.driver?.fileName === fileName);
    if (owners.length === 0) problems.push(`${fileName}: no connector manifest names this jar`);
    for (const { id, driver } of owners) {
      const urlProblem = engineReleaseProblem(driver);
      if (urlProblem) problems.push(`[${id}] ${urlProblem}`);
      if (driver.sha256 !== sha256) {
        problems.push(`[${id}] ${fileName} is ${sha256}, the manifest pins ${driver.sha256}`);
      }
    }
    const release = owners.length > 0 ? parseEngineReleaseUrl(owners[0].driver.url) : null;
    if (release) entries.push({ file, fileName, sha256, ...release });
  }
  if (problems.length > 0) throw new Error(problems.join('\n  - '));
  return entries;
}

function publish({ file, fileName, sha256, repo, tag, engine, version }) {
  const existing = findRelease(repo, tag);
  if (existing && !existing.isDraft) {
    const problem = assetProblem(existing, tag, fileName, sha256);
    if (problem) throw new Error(problem);
    console.log(`${tag}: already published, skipped`);
    return;
  }
  if (args['dry-run']) {
    console.log(`${tag}: would ${existing ? 'replace the leftover draft and ' : ''}publish ${fileName}`);
    return;
  }
  if (existing) gh('release', 'delete', tag, '--repo', repo, '--yes');
  // --latest=false: the "Latest" release must stay the application's.
  gh('release', 'create', tag, file, '--repo', repo, '--latest=false',
    '--title', `Engine plugin: ${engine} ${version}`,
    '--notes', `AccessFlow downloads this engine plugin on demand; there is nothing to install by hand.\n\nSHA-256: \`${sha256}\``,
    ...(args.target ? ['--target', args.target] : []));
  const problem = assetProblem(findRelease(repo, tag), tag, fileName, sha256);
  if (problem) throw new Error(problem);
  console.log(`${tag}: published ${fileName}`);
}

try {
  for (const entry of plan(path.resolve(args.jars))) publish(entry);
} catch (e) {
  console.error(`Publishing engine releases failed:\n  - ${e.message}`);
  process.exit(1);
}
