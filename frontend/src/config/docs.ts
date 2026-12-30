// Public docs site: https://accessflow.io/ is the site root, /docs/ the docs hub.
// Deliberately a hardcoded constant rather than runtime-overridable: the docs deploy with the
// marketing site, not per-install, so there is nothing an operator would repoint.
export const DOCS_BASE_URL = 'https://accessflow.io/docs/';

/**
 * Public changelog, one anchored section per release. Fallback only: the sidebar version chip
 * links to the `changelog_url` the backend read from `version.json`, so a fork that repoints
 * `ACCESSFLOW_UPDATES_URL` lands on its own changelog. Not a docs chapter — it must not go
 * through `docsUrl()` / `DOCS_ANCHOR_PAGES`, which is a `/docs/`-only contract.
 */
export const CHANGELOG_URL = 'https://accessflow.io/changelog/';

/**
 * Every anchor in the public docs an admin page may deep-link to, mapped to the
 * chapter page that owns it.
 *
 * The docs used to be one long page, so every anchor lived at `/docs/#<anchor>`.
 * They are now split across per-chapter URLs (`/docs/configuration/auth/#cfg-saml`).
 * `website/app.js` keeps a permanent forwarder for the old one-page form — already
 * released self-hosted frontends still emit it and never update — but new links
 * should point straight at the chapter so they cost no redirect.
 *
 * Adding a section? Add its anchor here AND ship the matching `id` in that chapter
 * or guide file under website/docs/ — config/__tests__/docs.test.ts enforces both
 * halves, and website/app.js needs the same forwarder entry.
 */
export const DOCS_ANCHOR_PAGES = {
  'guide-deployment-approval': 'guides/deployment-approval/',
  'guide-help-assistant': 'guides/help-assistant/',
  'cfg-organizations': 'configuration/users-roles/',
  'cfg-job-monitoring': 'configuration/users-roles/',
  'cfg-languages': 'configuration/users-roles/',
  'cfg-users': 'configuration/users-roles/',
  'cfg-roles': 'configuration/users-roles/',
  'cfg-service-accounts': 'configuration/users-roles/',
  'cfg-network-zones': 'configuration/users-roles/',
  'cfg-settings-hub': 'configuration/users-roles/',
  'cfg-configuration-checkup': 'configuration/users-roles/',
  'cfg-access-requests': 'configuration/users-roles/',
  'cfg-break-glass': 'configuration/users-roles/',
  'cfg-groups': 'configuration/users-roles/',
  'cfg-datasources': 'configuration/datasources/',
  'cfg-data-classifications': 'configuration/datasources/',
  'cfg-drivers': 'configuration/datasources/',
  'cfg-datasource-health': 'configuration/datasources/',
  'cfg-connectors': 'configuration/connectors/',
  'cfg-api-connectors': 'configuration/connectors/',
  'cfg-governance-presets': 'configuration/review-workflows/',
  'cfg-review-plans': 'configuration/review-workflows/',
  'cfg-review-delegation': 'configuration/review-workflows/',
  'cfg-review-escalation': 'configuration/review-workflows/',
  'cfg-routing-policies': 'configuration/review-workflows/',
  'cfg-decision-hooks': 'configuration/review-workflows/',
  'cfg-sql-review': 'configuration/review-workflows/',
  'cfg-attestation': 'configuration/review-workflows/',
  'cfg-deployment-pipelines': 'configuration/review-workflows/',
  'cfg-schema-changes': 'configuration/review-workflows/',
  'cfg-ai': 'configuration/ai/',
  'cfg-ai-analyses': 'configuration/ai/',
  'cfg-anomalies': 'configuration/ai/',
  'cfg-langfuse': 'configuration/ai/',
  'cfg-oauth': 'configuration/auth/',
  'cfg-saml': 'configuration/auth/',
  'cfg-scim': 'configuration/auth/',
  'cfg-notification-channels': 'configuration/notifications/',
  'cfg-slack': 'configuration/notifications/',
  'cfg-smtp': 'configuration/notifications/',
  'cfg-audit-log': 'configuration/audit-compliance/',
  'cfg-audit-sinks': 'configuration/audit-compliance/',
  'compliance-reports': 'configuration/audit-compliance/',
  'cfg-lifecycle': 'configuration/audit-compliance/',
} as const;

export type DocsAnchor = keyof typeof DOCS_ANCHOR_PAGES;

export const DOCS_ANCHORS = Object.keys(DOCS_ANCHOR_PAGES) as readonly DocsAnchor[];

export const docsUrl = (anchor: DocsAnchor): string =>
  `${DOCS_BASE_URL}${DOCS_ANCHOR_PAGES[anchor]}#${anchor}`;
