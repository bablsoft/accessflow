# website/

Public marketing site for AccessFlow. Static HTML / CSS / vanilla JavaScript — no build
step, no Node, no package.json. Deployable to any static host (GitHub Pages, S3, Netlify,
Cloudflare Pages, plain Nginx).

All copy is sourced from the application itself and the `docs/` chapters; no claims are
invented here. When the underlying code or docs change, the website must be updated in
the same change set — see the **"Do not let `website/` drift"** rule in
[`CLAUDE.md`](../CLAUDE.md).

---

## Local preview

```bash
cd website
python3 -m http.server 4173
```

Then open <http://localhost:4173>.

Any HTTP server that can serve a directory works equally well (`npx http-server`,
`caddy file-server`, etc.).

---

## Content-source map

When you change one of the source files on the left, check the corresponding section on
the right.

> **Since [#789](https://github.com/bablsoft/accessflow/issues/789) the homepage is a hub of
> teasers**: `/` keeps the hero, one real product screenshot (`#proof`, the framed shot under the hero headline, filled by
> [#790](https://github.com/bablsoft/accessflow/issues/790)), the request-flow tablist, five
> cards under `#features` (the three pillars plus *AI review first* and *A tamper-evident audit trail*, both drawn from the root [`README.md`](../README.md) feature list), the connector logo grid, one-command install tabs, seven
> persona tiles, four FAQ answers, and a `#roadmap` stub — everything else lives on the
> spoke pages, and [#792](https://github.com/bablsoft/accessflow/issues/792) re-pointed every
> row below at wherever the copy actually landed.
>
> **How to read the right-hand column.** A bare `/features/#database` is a live URL on the
> site; the page that owns it has its own row further down. Where a claim survives in two
> places — a short hub card and the spoke section carrying the mechanism — both are named,
> because both have to change together. The wording is literal and was checked against the
> markup: **sentence** or **paragraph** means real prose you can grep, **chip** means the
> claim appears only as a `.tag` in a card's chip line and there is no sentence to edit, and
> a named anchor means the copy is in that section and nowhere else. Several capabilities are
> chip-only on `/features/` — the sentence lives on the spoke, and editing the hub would do
> nothing.

| Source of truth | Website section |
|---|---|
| [`README.md`](../README.md) (pitch, quick start) | Hero, Install tabs, terminal preview (beside the tabs in `#install`). The `#why` section's three cards are the `## Why AccessFlow` two-extremes / missing-middle framing — change both together |
| [`README.md`](../README.md), [`docs/01-overview.md`](../docs/01-overview.md), [`docs/07-security.md`](../docs/07-security.md), [`LICENSE.md`](../LICENSE.md) | **"Common questions" section** (homepage, `#questions`) — four question-form headings with short, self-contained answers (what a database access proxy is, VPN/bastion contrast, licence). The other three moved with [#789](https://github.com/bablsoft/accessflow/issues/789): supported engines to `/connectors/`, data handling to `/security/`, AI-agent/MCP access to `/ai-agents/`. Question-form headings and standalone answers are what AI-search surfaces extract, so keep each answer readable with **no surrounding context**. Deliberately **no `FAQPage` schema** — Google retired FAQ rich results for all sites in May 2026. Also linked from [`llms.txt`](llms.txt) |
| (no upstream — derived from the chapter it opens) | The question-form `<h3>` + answer block at the top of each [`docs/`](docs/) chapter, and the `Last updated <time>` line under every docs `<h1>`. The `datetime` attribute must stay equal to that page's JSON-LD `dateModified` **and** its [`sitemap.xml`](sitemap.xml) `<lastmod>` — move all three together, which `frontend/src/config/__tests__/websitePages.test.ts` now enforces |
| [`docs/02-architecture.md`](../docs/02-architecture.md), [`docs/07-security.md`](../docs/07-security.md), [`docs/09-deployment.md`](../docs/09-deployment.md) (`ENCRYPTION_KEY` / `JWT_PRIVATE_KEY` / `AUDIT_DB_USER`, observability vars) | **`/security/` page** ([`security/index.html`](security/index.html)) — the buying-question security answer: architecture canvas + Encryption / Runtime / Observability callouts, credential storage (AES-256-GCM at rest vs. Vault / AWS Secrets Manager / Azure Key Vault secret references), the "Workforce-ready auth" tile (`#auth`), the "Tamper-evident audit &amp; compliance reports" tile (`#audit`), and the data-handling answers (`#data-handling` — what is stored, whether it is encrypted and when it is deleted; [`docs/03-data-model.md`](../docs/03-data-model.md) `query_request_results`, `api_requests.response_snapshot` and `data_change_row_chunks` are its source). Note the `/features/` hub carries **shortened rewrites** of those same two tiles. `docs/02-architecture.md` still owns the *design* question — this page answers the *buying* one. Since [#789](https://github.com/bablsoft/accessflow/issues/789) cut the homepage `#architecture` section, feature tiles and data-handling FAQ entry, this page holds the **only** copy of the architecture canvas and the data-handling answer — no homepage twin to keep in sync |
| [`docs/14-connectors.md`](../docs/14-connectors.md), the [`connectors/`](../connectors/) manifests (`connector.json` — `category`, `bundled`, `driver.type`), [`CLAUDE.md`](../CLAUDE.md) *Project at a Glance* engine table, [`docs/05-backend.md`](../docs/05-backend.md) per-engine sections (the warehouse auth models), [`docs/15-engine-sdk.md`](../docs/15-engine-sdk.md) (the engine SDK claims), [`charts/accessflow/values.yaml`](../charts/accessflow/values.yaml) `driverCache.persistence` + [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_DRIVER_CACHE` / `ACCESSFLOW_DRIVERS_OFFLINE` (the cache-persistence and air-gap claims) | **`/connectors/` page** ([`connectors/index.html`](connectors/index.html)) — the "does it support my database?" answer: the full logo catalog split **SQL / cloud data warehouses / NoSQL**, a per-engine reference table (engine · `category` · *Connects via* database driver vs. AccessFlow engine · install path), the manifest / SHA-256-pin / on-demand download catalog internals, uploaded-driver `CUSTOM` datasources, and the "Which databases does AccessFlow support?" answer. Since [#789](https://github.com/bablsoft/accessflow/issues/789), `/`'s `#connectors` block keeps only the logo grid under a retargeted h2 ("Eighteen engines, one governed checkpoint") — the catalog-internals prose and the "Which databases…" answer live **only** here, and the phrase "database connectors" belongs to this page's `h1` (plus `/`'s exact-match anchor text into it). The **logo grid** is still duplicated on `/` — change both copies together. Note `/` still groups the three warehouse engines under its **NoSQL** eyebrow — this page corrects that, and `/` is left alone because a third eyebrow there needs a fourth inline `style=""` |
| [`docs/02-architecture.md`](../docs/02-architecture.md), [`docs/05-backend.md`](../docs/05-backend.md) (JIT access, break-glass AF-385, routing policies AF-379, masking, lifecycle AF-499, attestation AF-384, compliance AF-459, discovery AF-623, apigov AF-500/AF-518), [`docs/07-security.md`](../docs/07-security.md) (credential resolution, the hash-chained audit log), [`docs/17-api-governance.md`](../docs/17-api-governance.md) (the `#api` block), [`docs/18-deployment-governance.md`](../docs/18-deployment-governance.md) (the `#deploy` block) | **`/use-cases/` page** ([`use-cases/index.html`](use-cases/index.html)) — the "is this my problem?" answer: seven persona sections, each an anchor (`#platform`, `#sre`, `#dba`, `#compliance`, `#privacy`, `#api`, `#deploy`), carrying the prose, the benefit list and the mock UI panel from the homepage `#use-cases` row — except `#sre`, whose mock [#790](https://github.com/bablsoft/accessflow/issues/790) replaced with the real `access-requests-queue` screenshot — expanded with a second paragraph of mechanism and sideways links into `/security/`, `/connectors/`, `/ai-agents/` and `/docs/**`. Since [#789](https://github.com/bablsoft/accessflow/issues/789) cut the homepage `#use-cases` rows to one-line persona tiles linking these anchors, this page holds the only full copy of each persona story — a tile's one-liner is its section's h2 phrasing, so rename both together. The `#api` block is the canonical copy, and `/features/api-access-governance/#pipeline` now links to it rather than duplicating it. `#deploy` (epic [#682](https://github.com/bablsoft/accessflow/issues/682)) is derived from [`docs/18-deployment-governance.md`](../docs/18-deployment-governance.md) and mirrors `/features/deployment-governance/`'s "how far behind it has fallen" phrasing rather than the word *drift*. The `#api` block's "All AccessFlow capabilities" link was the last `/#features` link on the site after [#791](https://github.com/bablsoft/accessflow/issues/791) took the rest out of the chrome; [#792](https://github.com/bablsoft/accessflow/issues/792) retargeted it at `/features/`, which is what its anchor text promises — `/`'s `#features` block is three pillar cards, not all twelve |
| [`backend/pom.xml`](../backend/pom.xml), [`frontend/package.json`](../frontend/package.json) | From-source toolchain versions — the Install-tab comment on `/` and the from-source steps in [`docs/install/index.html`](docs/install/index.html); `/security/` owns the architecture callouts since [#789](https://github.com/bablsoft/accessflow/issues/789) |
| (no upstream — copy lives in the website) | System requirements &amp; sizing tiers (Evaluation / Production) — `#run-sizing` in [`docs/install/index.html`](docs/install/index.html), moved off `/` by [#789](https://github.com/bablsoft/accessflow/issues/789) |
| [`docs/06-frontend.md`](../docs/06-frontend.md) "Setup wizard" + "SetupProgressWidget", [`docs/04-api-spec.md`](../docs/04-api-spec.md) `POST /auth/setup` and `GET /admin/setup-progress` | "First-time setup → Option A — Browser setup wizard" (`#first-run`) in [`docs/install/index.html`](docs/install/index.html) — the four wizard steps (the governance-preset step since [#1437](https://github.com/bablsoft/accessflow/issues/1437)) and the post-login onboarding checklist — **and** the step-by-step twin at `#guide-first-query-setup` in [`docs/guides/first-query/index.html`](docs/guides/first-query/index.html), which enumerates the same steps and drifts silently when only the install page is updated. Since [#898](https://github.com/bablsoft/accessflow/issues/898) the wizard asks which governance domains the org will use (`organizations.governs_apis` / `.governs_deployments`), and since [#926](https://github.com/bablsoft/accessflow/issues/926) the answer also decides which sidebar sections, review-queue tabs and dashboard widgets the app offers; both copies must keep saying that it shapes what is *shown*, not what is *allowed*, since that is the only thing a reader could mistake for an access control. The change-it-later half lives at `#cfg-organizations` in [`docs/configuration/users-roles/index.html`](docs/configuration/users-roles/index.html), which since #926 must also point an org admin at `/admin/governance-domains` rather than only at the platform-admin screen. Because #926 lets those sidebar entries disappear, the two guides that open by telling the reader to click them — [`docs/guides/api-governance/index.html`](docs/guides/api-governance/index.html) and [`docs/guides/deployment-approval/index.html`](docs/guides/deployment-approval/index.html) — each carry a "no such section in your sidebar?" prerequisite naming `/admin/governance-domains`; drop it and both guides dead-end on step one for a default install |
| [`docs/07-security.md`](../docs/07-security.md) | "Workforce-ready auth" hub card (`/features/#platform`) — a shortened rewrite of the canonical copy, the sign-in section at `/security/#auth` |
| [`docs/07-security.md`](../docs/07-security.md) "SCIM 2.0 provisioning" | SCIM operator guide (`#cfg-scim`) in [`docs/configuration/auth/index.html`](docs/configuration/auth/index.html) + the SCIM sentence in the "Workforce-ready auth" hub card (`/features/#platform`) and in `/security/#auth` |
| [`docs/08-notifications.md`](../docs/08-notifications.md), [`docs/05-backend.md`](../docs/05-backend.md) "JIT time-bound access requests" + [`docs/07-security.md`](../docs/07-security.md) | "Configurable review workflows" hub card (`/features/#database`, incl. the JIT access-request sentence) + the review mechanism at `/features/database-access-governance/#review` |
| [`docs/08-notifications.md`](../docs/08-notifications.md) "ServiceNow" / "Jira" / "Ticketing inbound webhooks & bi-directional sync" (AF-453), [`docs/03-data-model.md`](../docs/03-data-model.md) `query_tickets`, [`docs/04-api-spec.md`](../docs/04-api-spec.md) "Ticketing Integration Endpoints", [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_NOTIFICATIONS_TICKETING_SIGNATURE_TOLERANCE` | the `ServiceNow` / `Jira` chips on the "Configurable review workflows" hub card (`/features/#database`) — chips only + the "Humans approve" pane of `/#how` — the one place on `/` that still names them + `/features/database-access-governance/#review` + the "ServiceNow &amp; Jira ticketing" item in `/roadmap/`'s available-now **Security &amp; ops** group + ServiceNow / Jira bullets, bi-directional-sync step, and encrypted-fields list under "Notification channels" in [`docs/configuration/notifications/index.html`](docs/configuration/notifications/index.html) |
| [`docs/22-service-accounts.md`](../docs/22-service-accounts.md) (the feature chapter), [`docs/06-frontend.md`](../docs/06-frontend.md) "Service accounts admin pages (#875)", [`docs/07-security.md`](../docs/07-security.md) "Service accounts (#868, epic #867)" + "API-key authentication" (allow-list, rate limits, on-behalf-of), [`docs/13-mcp.md`](../docs/13-mcp.md) §1 + §4, [`docs/04-api-spec.md`](../docs/04-api-spec.md) `/admin/service-accounts`, [`docs/16-iac.md`](../docs/16-iac.md) bootstrap service accounts | "Service accounts" section (`#cfg-service-accounts`) in [`docs/configuration/users-roles/index.html`](docs/configuration/users-roles/index.html) — the `/admin/service-accounts` walkthrough (create → issue → rotate → tools → limits → principals → activity), the bootstrap read-only rule (incl. the declarative `ADMIN` role default) and where robots are badged; the "Service accounts for pipelines and agents" card in [`security/index.html`](security/index.html) (`#auth`) and the service-account sentence + `Service accounts` tag on the "Workforce-ready auth" hub card (`/features/#platform`) — folded into that card rather than a 13th, so the "12 capabilities" count stands; the service-account framing of steps 1–2 in [`docs/guides/deployment-approval/index.html`](docs/guides/deployment-approval/index.html), §1 of [`docs/guides/terraform/index.html`](docs/guides/terraform/index.html), the REST API bullet in [`docs/integrations/index.html`](docs/integrations/index.html), `#connect` on [`ai-agents/index.html`](ai-agents/index.html) and the gate paragraph on `/features/deployment-governance/#gate` — **nobody signs in as a service account**, keys are issued by an admin on the account's *API keys* tab, and every surface says so; the three qa-items on [`ai-agents/index.html`](ai-agents/index.html) (`#guarantees`) point at the tabs by name and must keep matching them |
| [`docs/06-frontend.md`](../docs/06-frontend.md) "SettingsHubPage", [`docs/04-api-spec.md`](../docs/04-api-spec.md) `GET /admin/configuration-checkup` | "Settings page" section (`#cfg-settings-hub`) in [`docs/configuration/users-roles/index.html`](docs/configuration/users-roles/index.html) — the `/admin` cards, the search and the three status labels (#1465) |
| [`docs/06-frontend.md`](../docs/06-frontend.md) "ConfigurationCheckupPage", [`docs/04-api-spec.md`](../docs/04-api-spec.md) `GET /admin/configuration-checkup` | "Configuration checkup" section (`#cfg-configuration-checkup`) in [`docs/configuration/users-roles/index.html`](docs/configuration/users-roles/index.html) — the `/admin/checkup` page, the severities, the dashboard widget and who sees it (#1466) |
| [`docs/07-security.md`](../docs/07-security.md) "Network zones (#1423)", [`docs/05-backend.md`](../docs/05-backend.md) "Network zones (#1423)", [`docs/09-deployment.md`](../docs/09-deployment.md) reverse-proxy callout, [`docs/04-api-spec.md`](../docs/04-api-spec.md) `/admin/network-zones` | "Network zones" section (`#cfg-network-zones`) + the "Manage network zones" RBAC row in [`docs/configuration/users-roles/index.html`](docs/configuration/users-roles/index.html) — the `/admin/network-zones` walkthrough (current connection → trusted proxies → zones → unmatched networks → restrict admins → enable), what zones leave alone and their limits, deep-linking the canonical *Not covered* list in docs/07 rather than copying it; the "Network zones for separated networks" card in [`security/index.html`](security/index.html) (`#auth`); the network-zones sentence in the *Environment* bullet of [`docs/configuration/datasources/index.html`](docs/configuration/datasources/index.html). Every copy must keep saying zones follow the environment **label** and are a guard against mistakes, not a wall an administrator cannot cross |
| [`docs/05-backend.md`](../docs/05-backend.md) "JIT time-bound access requests", [`docs/07-security.md`](../docs/07-security.md) JIT section, [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_ACCESS_*` env vars, [`docs/06-frontend.md`](../docs/06-frontend.md) "RequestAccessPage" + "QueryEditorPage" (the in-context **Request access** paragraph, #1450) + "MyAccessPage" (the **My access** paragraph, #1451) | "Just-in-time (JIT) access requests" subsection (`#cfg-access-requests`) + RBAC rows under "User roles &amp; RBAC" in [`docs/configuration/users-roles/index.html`](docs/configuration/users-roles/index.html); the in-context and **My access** paragraphs are repeated in short form in §5 (`#guide-team-jit`) of [`docs/guides/team/index.html`](docs/guides/team/index.html) |
| [`docs/05-backend.md`](../docs/05-backend.md) "Dynamic data masking policies", [`docs/07-security.md`](../docs/07-security.md) masking section, [`docs/03-data-model.md`](../docs/03-data-model.md) `masking_policy` | "Dynamic data masking" sentence in the "Full query proxy — SQL and NoSQL" hub card (`/features/#database`) + the masking paragraph at `/features/database-access-governance/#proxy` + "Masking policies" paragraph under "Datasources" in [`docs/configuration/datasources/index.html`](docs/configuration/datasources/index.html) |
| [`docs/05-backend.md`](../docs/05-backend.md) "Row-level security policies", [`docs/07-security.md`](../docs/07-security.md) row-security section, [`docs/03-data-model.md`](../docs/03-data-model.md) `row_security_policy` / `users.attributes`, [`docs/04-api-spec.md`](../docs/04-api-spec.md) `/datasources/{id}/row-security-policies` | "Row-level security" sentence in the "Full query proxy — SQL and NoSQL" hub card (`/features/#database`) + the row-security paragraph at `/features/database-access-governance/#proxy` + "Row security policies" paragraph under "Datasources" in [`docs/configuration/datasources/index.html`](docs/configuration/datasources/index.html) |
| [`docs/05-backend.md`](../docs/05-backend.md) `DefaultQueryExecutor` row-cap resolution (#934), [`docs/07-security.md`](../docs/07-security.md) "Per-table row-limit policies", [`docs/03-data-model.md`](../docs/03-data-model.md) `row_limit_policy`, [`docs/04-api-spec.md`](../docs/04-api-spec.md) `/datasources/{id}/row-limit-policies` | The "Per-table row limits" item in "What the proxy enforces at execution" at `/features/database-access-governance/#proxy` + the "Row limits" paragraph under "Datasources" in [`docs/configuration/datasources/index.html`](docs/configuration/datasources/index.html) + the row-limits paragraph closing section 5 of [`docs/guides/datasource/index.html`](docs/guides/datasource/index.html) |
| [`docs/05-backend.md`](../docs/05-backend.md) "Per-user data-volume budgets (#942)", [`docs/07-security.md`](../docs/07-security.md) "Per-user data-volume budgets", [`docs/03-data-model.md`](../docs/03-data-model.md) `data_budgets` / `data_budget_usage`, [`docs/04-api-spec.md`](../docs/04-api-spec.md) `/datasources/{id}/data-budgets`, [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_CORE_DATA_BUDGET_*` | The "Data budgets" subsection (`#cfg-data-budgets`) + the data-budget bullet of "Tune it" under "Datasources" in [`docs/configuration/datasources/index.html`](docs/configuration/datasources/index.html), the *data budget used (%)* operand under "Routing policies" in [`docs/configuration/review-workflows/index.html`](docs/configuration/review-workflows/index.html), and the *Data usage* item + "Manage data budgets" RBAC row in [`docs/configuration/users-roles/index.html`](docs/configuration/users-roles/index.html) |
| [`docs/05-backend.md`](../docs/05-backend.md) "Result-export governance &amp; DLP" (#626), [`docs/07-security.md`](../docs/07-security.md) result-export governance section, [`docs/03-data-model.md`](../docs/03-data-model.md) `export_policy`, [`docs/04-api-spec.md`](../docs/04-api-spec.md) `/datasources/{id}/export-policies` + `/queries/{id}/results/export` | Result-export governance sentences at `/security/#audit` — the only marketing copy; the "Tamper-evident audit &amp; compliance reports" hub card says "searchable, exportable", which is compliance-report export, a different claim + the "Result-export governance &amp; DLP" item in `/roadmap/`'s available-now **Compliance** group + the `SoftwareApplication.featureList` entry, which stays on `/` + the export-policies mention in the "Datasources" chapter card on the [`/docs/` hub](docs/index.html) + the "Export policies" paragraph under "Datasources" in [`docs/configuration/datasources/index.html`](docs/configuration/datasources/index.html) |
| [`docs/05-backend.md`](../docs/05-backend.md) data-classification tags &amp; auto-derived masking (AF-518), [`docs/03-data-model.md`](../docs/03-data-model.md) `data_classification`, [`frontend/src/pages/admin/DataClassificationsPage.tsx`](../frontend/src/pages/admin/DataClassificationsPage.tsx) | "Data classification" subsection (`#cfg-data-classifications`) under "Datasources" in [`docs/configuration/datasources/index.html`](docs/configuration/datasources/index.html) |
| [`docs/05-backend.md`](../docs/05-backend.md) "Automated sensitive-data discovery" (AF-623, AF-659), [`docs/03-data-model.md`](../docs/03-data-model.md) `discovery_scan_config` / `discovery_finding`, [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_DISCOVERY_*` env vars | the "Automated sensitive-data discovery" paragraph at `/features/database-access-governance/#proxy` — the hub card stops at "data classification tags", so discovery copy exists only on the spoke + the "Automated sensitive-data discovery" item in `/roadmap/`'s available-now **Security &amp; ops** group + "Automated discovery" paragraph under "Data classification" in [`docs/configuration/datasources/index.html`](docs/configuration/datasources/index.html) |
| [`frontend/src/i18n.ts`](../frontend/src/i18n.ts) `SUPPORTED_LANGUAGES` / `LANGUAGE_DISPLAY_NAMES`, [`frontend/src/pages/admin/LanguagesConfigPage.tsx`](../frontend/src/pages/admin/LanguagesConfigPage.tsx), [`docs/06-frontend.md`](../docs/06-frontend.md) i18n section, [`docs/04-api-spec.md`](../docs/04-api-spec.md) `/admin/localization-config` | "Languages &amp; localization" section (`#cfg-languages`) under Configuration in [`docs/configuration/users-roles/index.html`](docs/configuration/users-roles/index.html) |
| [`frontend/src/config/docs.ts`](../frontend/src/config/docs.ts) (`DOCS_BASE_URL` / `DOCS_ANCHORS`), [`frontend/src/components/common/PageHeader.tsx`](../frontend/src/components/common/PageHeader.tsx) `docsAnchor` prop, [`docs/06-frontend.md`](../docs/06-frontend.md) "Contextual docs links" | The anchor `id`s in the [`docs/configuration/`](docs/configuration/) chapters, plus `#iac` in [`docs/iac/index.html`](docs/iac/index.html) — every one is the target of an in-app **View docs** link, so **renaming or removing an anchor breaks that link**. `frontend/src/config/__tests__/docs.test.ts` fails when a declared anchor has no matching `id` |
| [`docs/05-backend.md`](../docs/05-backend.md) "Review escalation and nudges", [`docs/03-data-model.md`](../docs/03-data-model.md) `review_plans` escalation columns, [`docs/08-notifications.md`](../docs/08-notifications.md) `REVIEW_ESCALATED` / `REVIEW_NUDGE` | the escalation-and-nudge paragraph at `/features/database-access-governance/#review` — the hub card names escalation only in its outbound link label, and its "escalate" is the routing action, a different feature + "Escalation &amp; reminders" section (`#cfg-review-escalation`) under Configuration &rarr; Review workflows |
| [`docs/05-backend.md`](../docs/05-backend.md) "Reviewer delegation", [`docs/03-data-model.md`](../docs/03-data-model.md) `review_delegations`, [`docs/07-security.md`](../docs/07-security.md) "Reviewer delegation", [`docs/04-api-spec.md`](../docs/04-api-spec.md) `/me/review-delegations` | the out-of-office delegation paragraph at `/features/database-access-governance/#review` — the hub card names delegation only in its outbound link label + "Out-of-office delegation" section (`#cfg-review-delegation`) under Configuration &rarr; Review workflows |
| [`docs/05-backend.md`](../docs/05-backend.md) "Governance presets", [`docs/04-api-spec.md`](../docs/04-api-spec.md) `/admin/governance-presets`, [`docs/06-frontend.md`](../docs/06-frontend.md) GovernancePresetsPage; the source of truth for what each preset contains is `GovernancePresetCatalog.java` | "Governance presets" (`#cfg-governance-presets`) at `/docs/configuration/review-workflows/`, linked from the *View docs* link on `/admin/governance-presets` |
| [`docs/05-backend.md`](../docs/05-backend.md) "Policy-as-code routing engine", [`docs/03-data-model.md`](../docs/03-data-model.md) `routing_policy` / `routing_decision`, [`docs/04-api-spec.md`](../docs/04-api-spec.md) `/admin/routing-policies` | "Policy-as-code routing" sentence in the "Configurable review workflows" hub card (`/features/#database`) + the routing paragraph at `/features/database-access-governance/#review` + "Routing policies" section under Configuration in [`docs/configuration/review-workflows/index.html`](docs/configuration/review-workflows/index.html) |
| [`docs/05-backend.md`](../docs/05-backend.md) "External decision hook (#945)", [`docs/07-security.md`](../docs/07-security.md) "External decision hook trust model", [`docs/03-data-model.md`](../docs/03-data-model.md) `decision_hooks` / `decision_hook_results` / `routing_decision.source`, [`docs/04-api-spec.md`](../docs/04-api-spec.md) `/admin/decision-hooks`, [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_WORKFLOW_DECISION_HOOK_*`, [`frontend/src/pages/admin/DecisionHooksPage.tsx`](../frontend/src/pages/admin/DecisionHooksPage.tsx) | the "External decision hook" section (`#cfg-decision-hooks`) under Review workflows in [`docs/configuration/review-workflows/index.html`](docs/configuration/review-workflows/index.html) — the target of the app's *View docs* link on `/admin/decision-hooks`; the policy-service paragraph after the routing paragraph at `/features/database-access-governance/#review`; the `accessflow_decision_hook` row of the resource table in [`docs/iac/index.html`](docs/iac/index.html). Plain-language rule: the hook *can add checks, never remove them* and *a failure sends the query to a person* — state both wherever the feature is described |
| [`docs/05-backend.md`](../docs/05-backend.md) "Policy simulator (AF-630)", [`docs/04-api-spec.md`](../docs/04-api-spec.md) "Policy simulator" (the three `/simulate` endpoints), [`docs/07-security.md`](../docs/07-security.md) "Policy simulator", [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_POLICY_SIMULATION_*` env vars | the "Simulate it before you save it" paragraph + "What a simulation is, and is not" callout under "Routing policies" (`/docs/configuration/review-workflows/#cfg-routing-policies`), the matching pair under "Datasources" (`/docs/configuration/datasources/#cfg-datasources`, after the masking and row-security paragraphs), the "See what a rule would do before you save it" pair at `/features/database-access-governance/#review`, and the closing sentence + `Policy simulator` tag in the "Configurable review workflows" hub card (`/features/#database`). Plain-language rule: say *dry run against your own past queries*, never *A/B replay* or *corpus*; always keep the two honest caveats — nothing is saved and no database is touched, and queries an engine cannot classify offline are *unclassifiable*, never *unaffected* |
| [`docs/19-sql-review.md`](../docs/19-sql-review.md) (the feature chapter), [`docs/05-backend.md`](../docs/05-backend.md) "Deterministic SQL review rules", [`docs/03-data-model.md`](../docs/03-data-model.md) `sql_review_*` tables + `datasources.environment`, [`docs/04-api-spec.md`](../docs/04-api-spec.md) `/sql-review/*` + `/admin/sql-review-rulesets` + `/admin/sql-review-rules`, [`docs/06-frontend.md`](../docs/06-frontend.md) "Live SQL review" + "SQL review rulesets", [`frontend/src/pages/admin/SqlReviewRulesetsPage.tsx`](../frontend/src/pages/admin/SqlReviewRulesetsPage.tsx), and for custom rules (epic [#1008](https://github.com/bablsoft/accessflow/issues/1008)) [`docs/19-sql-review.md`](../docs/19-sql-review.md) "Custom rules" + [`frontend/src/pages/admin/SqlReviewCustomRuleDrawer.tsx`](../frontend/src/pages/admin/SqlReviewCustomRuleDrawer.tsx) / [`frontend/src/locales/en.json`](../frontend/src/locales/en.json) `admin.sql_review.custom_rules.*` + `sql_rule_operand` (the UI labels the how-to quotes) | the "SQL review rules" section (`#cfg-sql-review`) under Review workflows in [`docs/configuration/review-workflows/index.html`](docs/configuration/review-workflows/index.html) — the target of the app's *View docs* link on `/admin/sql-review`; the *Environment* sentence in the datasource wizard's "Configuration" step in [`docs/configuration/datasources/index.html`](docs/configuration/datasources/index.html); the editor-lint sentence under "Submitting a query" in [`docs/workflows/index.html`](docs/workflows/index.html); the "Rules that are written down" paragraphs at `/features/database-access-governance/#review`; the `SQL review rules` sentence + chip on the "Configurable review workflows" hub card (`/features/#database`); the "checked against your own SQL review rules" clause in the Databases pillar card on `/` (`#features`); the v2.6 sentence in `/roadmap/`'s milestone context; the "Custom rules" subsection (`#cfg-sql-review-custom-rules`) of the review-workflows section, the write-your-own sentence closing the first "Rules that are written down" paragraph, the custom-rules clause on the hub card, the v2.8 sentence of `/roadmap/`'s `#milestones` paragraph and the custom-rules item in its available-now grid under **Review &amp; access**; the `19 · SQL review rules` further-reading entry in [`docs/index.html`](docs/index.html) and the matching [`llms.txt`](llms.txt) line. **`BLOCK` escalates and never rejects** is stated on every surface that carries a sentence about severities (the review-workflows section, the workflows editor sentence, both `/features/` pages, `/roadmap/`) — change them together; the datasources sentence and the homepage clause only name the feature |
| [`docs/05-backend.md`](../docs/05-backend.md) "Langfuse integration", [`docs/03-data-model.md`](../docs/03-data-model.md) `langfuse_config` / `ai_config.langfuse_prompt_*`, [`docs/04-api-spec.md`](../docs/04-api-spec.md) `/admin/langfuse-config`, [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_LANGFUSE_*` | the `Langfuse` chip on the "AI query analysis" hub card (`/features/#database`) — a chip only, there is no Langfuse prose anywhere on the marketing pages + "Langfuse integration" subsection (`#cfg-langfuse`) + `langfuse-config` (light + dark) figure under "AI configurations" in [`docs/configuration/ai/index.html`](docs/configuration/ai/index.html) |
| [`docs/05-backend.md`](../docs/05-backend.md) "RAG knowledge base", [`docs/03-data-model.md`](../docs/03-data-model.md) `ai_config.rag_*`/`embedding_*` + `knowledge_document` + `vector_store`, [`docs/04-api-spec.md`](../docs/04-api-spec.md) `/admin/ai-configs/{id}/knowledge-documents` + `/rag/test`, [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_RAG_*` + "pgvector for RAG" | "RAG knowledge base" sentence + `RAG` chip in the "AI query analysis" hub card (`/features/#database`) + the analyzer section at `/features/database-access-governance/#ai` + "RAG knowledge base" paragraph, `ai-configs-rag` (light + dark) figure, the "Voyage AI for an Anthropic install" callout (embedding-only provider, its own API key, the 256/512/1024/2048 widths vs `ACCESSFLOW_RAG_PGVECTOR_DIMENSIONS`), and the pgvector callout under "AI configurations" in [`docs/configuration/ai/index.html`](docs/configuration/ai/index.html), plus the embeddings-vs-analysis callout under the provider table in [`docs/guides/ai-analysis/index.html`](docs/guides/ai-analysis/index.html). The embedding-provider list also reaches two marketing surfaces: the `Voyage AI embeddings` item in the hero meta strip of [`index.html`](index.html) and both the embeddings sentence and the `Voyage AI embeddings` chip in the "AI query analysis" hub card of [`features/index.html`](features/index.html) — those two enumerate *analysis* providers everywhere else, so keep the embedding-only framing explicit or the page starts implying Voyage can analyze queries |
| [`docs/05-backend.md`](../docs/05-backend.md) "System Prompt Template" (`optimizations`), [`docs/03-data-model.md`](../docs/03-data-model.md) `ai_analyses.optimizations` + `query_requests.submission_reason`, [`docs/04-api-spec.md`](../docs/04-api-spec.md) `/queries/analyze` + `/queries` `submission_reason` (AF-451) | the "missing-index detection, and anti-pattern flags, plus concrete fixes offered as a draft edit" sentence + `Optimization suggestions` chip in the "AI query analysis" hub card (`/features/#database`) + the analyzer section at `/features/database-access-governance/#ai` |
| [`docs/05-backend.md`](../docs/05-backend.md) "Multi-model orchestration, voting & guardrails" (AF-450), [`docs/03-data-model.md`](../docs/03-data-model.md) `ai_config.orchestration_*`/`voting_*`/`guardrail_patterns` + `ai_config_model` + `ai_analysis_model_result`, [`docs/04-api-spec.md`](../docs/04-api-spec.md) `/admin/ai-configs` orchestration/guardrail fields + `/admin/ai-analyses/stats` `per_model_stats` | "Run several models at once … voting … guardrails" sentence + `Multi-model voting` / `Guardrails` / `Per-model cost & latency` chips in the "AI query analysis" hub card (`/features/#database`) + the analyzer section at `/features/database-access-governance/#ai` + "Multi-model orchestration & voting" / "Guardrails" paragraphs under "AI configurations" and the per-model cost/latency note under "AI analyses dashboard" in [`docs/configuration/ai/index.html`](docs/configuration/ai/index.html) |
| [`docs/05-backend.md`](../docs/05-backend.md) "Observability and tracing" (OTLP export, instrumented spans, metrics &amp; Grafana dashboards — AF-454), [`docs/09-deployment.md`](../docs/09-deployment.md) Observability env-var table (`OTEL_EXPORTER_OTLP_*`) + "Prometheus metrics &amp; Grafana dashboards", [`charts/accessflow/examples/values-observability.yaml`](../charts/accessflow/examples/values-observability.yaml) | the "Observability" callout in the architecture canvas at `/security/#architecture` — the only copy since [#789](https://github.com/bablsoft/accessflow/issues/789) cut `/`'s `#architecture` section + structured-logs and "Tracing &amp; metrics" notes under "Docker Compose" in [`docs/install/index.html`](docs/install/index.html) |
| [`docs/14-connectors.md`](../docs/14-connectors.md), [`connectors/`](../connectors/) catalog (incl. `connectors/mongodb/`, `connectors/couchbase/`, `connectors/redis/`, `connectors/cassandra/`, `connectors/scylladb/`, `connectors/elasticsearch/`, `connectors/opensearch/`, `connectors/dynamodb/`, `connectors/neo4j/`, `connectors/snowflake/`, `connectors/bigquery/`, `connectors/databricks/`), [`docs/04-api-spec.md`](../docs/04-api-spec.md) Connector endpoints + `category`, [`docs/03-data-model.md`](../docs/03-data-model.md) `datasources.connector_id`/`db_type` | Dedicated **"Connectors" section** (homepage, `#connectors`) — **SQL / cloud-data-warehouse / NoSQL grouped** logo grid of the catalog (logos in [`db-icons/`](db-icons/), copied from `connectors/<id>/logo.svg`, incl. `mongodb.svg`, `couchbase.svg`, `redis.svg`, `cassandra.svg`, `scylladb.svg`, `elasticsearch.svg`, `opensearch.svg`, `dynamodb.svg`, `neo4j.svg`, `snowflake.svg`, `bigquery.svg`, `databricks.svg`); the `connector catalog` chip and engine strip on the "Full query proxy — SQL and NoSQL" hub card (`/features/#database`) — there is no "Connector catalog" card any more, and the catalog prose lives only at `/connectors/`; the "Declarative connector catalog" item in `/roadmap/`'s available-now **Proxy &amp; data access** group; the "Connectors" section (built-in SQL + cloud-data-warehouse + NoSQL connector lists + install how-to) under Configuration in [`docs/configuration/connectors/index.html`](docs/configuration/connectors/index.html) |
| [`docs/05-backend.md`](../docs/05-backend.md) "MongoDB engine" + "Couchbase engine" + "Redis engine" + "Cassandra engine" + "Elasticsearch engine" + "DynamoDB engine" + "Neo4j engine" + "Snowflake engine" + "BigQuery engine" + "Databricks engine", [`docs/14-connectors.md`](../docs/14-connectors.md), [`docs/06-frontend.md`](../docs/06-frontend.md) editor/results, [`connectors/mongodb/`](../connectors/mongodb/), [`connectors/couchbase/`](../connectors/couchbase/), [`connectors/redis/`](../connectors/redis/), [`connectors/cassandra/`](../connectors/cassandra/), [`connectors/scylladb/`](../connectors/scylladb/), [`connectors/elasticsearch/`](../connectors/elasticsearch/), [`connectors/opensearch/`](../connectors/opensearch/), [`connectors/dynamodb/`](../connectors/dynamodb/), [`connectors/neo4j/`](../connectors/neo4j/), [`connectors/snowflake/`](../connectors/snowflake/), [`connectors/bigquery/`](../connectors/bigquery/), [`connectors/databricks/`](../connectors/databricks/) | **MongoDB + Couchbase + Redis + Cassandra + ScyllaDB + Elasticsearch + OpenSearch + Amazon DynamoDB + Neo4j (NoSQL) + Snowflake + BigQuery + Databricks (cloud data warehouses)** copy — the logo grid on `/` (`#connectors`) and its fuller twin at `/connectors/#catalog`, the "Full query proxy — SQL and NoSQL" hub card (`/features/#database`) and its engine chip strip, `/`'s OG/Twitter descriptions, JSON-LD `description` and `keywords` meta, and the "Built-in connectors — NoSQL" / "— Cloud data warehouses" subsections under "Connectors" in [`docs/configuration/connectors/index.html`](docs/configuration/connectors/index.html) |
| [`docs/03-data-model.md`](../docs/03-data-model.md) `organizations` (`disabled`/`max_*`) + `users.platform_admin`, [`docs/04-api-spec.md`](../docs/04-api-spec.md) "Platform Organizations" + `platform_admin` on the login/`/me` user object, [`docs/07-security.md`](../docs/07-security.md) "Platform admin" + "Multi-tenant isolation", [`docs/05-backend.md`](../docs/05-backend.md) "Multi-tenant isolation hardening" (AF-456) | the multi-tenancy paragraph at `/security/#auth` + the `Multi-tenant orgs` chip on the "Workforce-ready auth" hub card (`/features/#platform`), which carries no multi-tenancy prose of its own + the "Multi-tenant orgs &amp; per-org quotas" item in `/roadmap/`'s available-now **Review &amp; access** group + the "Organizations &amp; quotas" section and the platform-admin note under "User roles &amp; RBAC" in [`docs/configuration/users-roles/index.html`](docs/configuration/users-roles/index.html) |
| [`docs/05-backend.md`](../docs/05-backend.md) "Job execution monitoring (#923)", [`docs/04-api-spec.md`](../docs/04-api-spec.md) "Platform Jobs", [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_SCHEDULING_EXECUTIONS_*` | "Scheduled jobs" section (`#cfg-job-monitoring`) in [`docs/configuration/users-roles/index.html`](docs/configuration/users-roles/index.html) — the platform-admin `/admin/jobs` page: the table, the history drawer, the Running / Abandoned / Not run yet states, lock-skipped ticks not being recorded, the read-only rule and the retention defaults (14 days, 500 runs per job) |
| [`docs/05-backend.md`](../docs/05-backend.md) "Query snapshots &amp; replay" (AF-449), [`docs/03-data-model.md`](../docs/03-data-model.md) `query_snapshots`, [`docs/04-api-spec.md`](../docs/04-api-spec.md) `POST /queries/{id}/replay` | the snapshot-and-replay sentence at `/features/database-access-governance/#proxy` ("kept as an exact snapshot that can be replayed in a test environment") — not on the `/features/` hub, which has no snapshot copy + the "Version history &amp; diff · dry-run sandbox · replay" item in `/roadmap/`'s available-now **Review &amp; access** group |
| [`docs/05-backend.md`](../docs/05-backend.md) "Compliance reporting" (AF-459), [`docs/07-security.md`](../docs/07-security.md) "Compliance reporting &amp; signed exports" + AUDITOR role matrix, [`docs/04-api-spec.md`](../docs/04-api-spec.md) "Compliance Reporting", [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_COMPLIANCE_*` env vars | "Tamper-evident audit &amp; compliance reports" hub card (`/features/#platform`), a shortened rewrite of the canonical copy at `/security/#audit`, + the "Compliance reports &amp; signed exports" item in `/roadmap/`'s available-now **Compliance** group + the "Compliance reports &amp; signed exports" section in [`docs/configuration/audit-compliance/index.html`](docs/configuration/audit-compliance/index.html) and the AUDITOR row under "User roles &amp; RBAC" in [`docs/configuration/users-roles/index.html`](docs/configuration/users-roles/index.html) |
| [`docs/05-backend.md`](../docs/05-backend.md) "SIEM &amp; WORM audit streaming" (#628), [`docs/03-data-model.md`](../docs/03-data-model.md) `audit_sinks` + `AUDIT_SINK_*` actions, [`docs/04-api-spec.md`](../docs/04-api-spec.md) "Audit Sinks", [`docs/07-security.md`](../docs/07-security.md) "SIEM &amp; WORM audit streaming" + `AUDIT_SINK_MANAGE` matrix row, [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_AUDIT_SINKS_*` env vars + "S3 Object Lock prerequisite" | SIEM/WORM sentence + `SIEM streaming` / `WORM archival` chips in the "Tamper-evident audit &amp; compliance reports" hub card (`/features/#platform`) and at `/security/#audit` + the "SIEM audit streaming &amp; WORM archival" item in `/roadmap/`'s available-now **Auth &amp; audit** group + the `featureList` entry, which stays on `/`, + the "Audit sinks (SIEM &amp; WORM streaming)" section (`#cfg-audit-sinks`) in [`docs/configuration/audit-compliance/index.html`](docs/configuration/audit-compliance/index.html) |
| [`docs/07-security.md`](../docs/07-security.md) "Calling application (#938)", [`docs/05-backend.md`](../docs/05-backend.md) "Calling application (#938)", [`docs/04-api-spec.md`](../docs/04-api-spec.md) "Calling application" under query submission + `application_name` on `/me/api-keys` and the service-account key endpoints + `applicationName` on `/admin/audit-log`, [`docs/03-data-model.md`](../docs/03-data-model.md) `api_keys.application_name` + `query_requests.application_name[_source]` | "Which application made a request?" subsection (`#cfg-audit-application`) under "Audit log" in [`docs/configuration/audit-compliance/index.html`](docs/configuration/audit-compliance/index.html) — the trusted-key vs untrusted-header split, where the name is shown and filtered, and that it never grants access; plus the *Application name* hints on the issue / rotate steps of `#cfg-service-accounts` in [`docs/configuration/users-roles/index.html`](docs/configuration/users-roles/index.html) and the `cs5` / `cs6` sentence in `#cfg-audit-sinks`. Must keep calling the header source *Untrusted* — the one word the UI shows |
| [`docs/05-backend.md`](../docs/05-backend.md) "Running without AI (#580)", [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_*_STRANDED_ANALYSIS_*` | [`docs/configuration/ai/index.html`](docs/configuration/ai/index.html) "Running without AI" (`#cfg-no-ai`) |
| [`docs/05-backend.md`](../docs/05-backend.md) "Behavioural anomaly detection (UBA)" (AF-383), [`docs/03-data-model.md`](../docs/03-data-model.md) `behavior_baseline` / `behavior_anomaly`, [`docs/04-api-spec.md`](../docs/04-api-spec.md) "Behavioural Anomaly Detection (UBA)", [`docs/08-notifications.md`](../docs/08-notifications.md) `ANOMALY_DETECTED`, [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_AI_ANOMALY_*` env vars | the `Anomaly detection (UBA)` chip on the "AI query analysis" hub card (`/features/#database`) — chip only — plus the anomaly paragraphs at `/features/database-access-governance/#ai` and `#review`, and the "your own anomaly alerts" clause in the "Personalized dashboard" hub card + the "Behavioral anomaly detection (UBA)" item in `/roadmap/`'s available-now **AI &amp; monitoring** group + the "Behavioural anomaly detection (UBA)" section in [`docs/configuration/ai/index.html`](docs/configuration/ai/index.html) and the anomaly RBAC rows under "User roles &amp; RBAC" in [`docs/configuration/users-roles/index.html`](docs/configuration/users-roles/index.html) |
| [`docs/05-backend.md`](../docs/05-backend.md) "Approval-outcome prediction" (AF-645), [`docs/03-data-model.md`](../docs/03-data-model.md) `approval_prediction_model` / `approval_predictions`, [`docs/04-api-spec.md`](../docs/04-api-spec.md) `approval_prediction` block + `approval_probability` + `query.prediction_complete`, [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_AI_APPROVAL_PREDICTION_*` env vars | "historical approval likelihood" sentence + `Approval likelihood (advisory)` chip in the "AI query analysis" hub card (`/features/#database`) + the analyzer section at `/features/database-access-governance/#ai` + the approval-likelihood bullet in the "Review at scale without a ticket queue" persona at `/use-cases/#dba` + the "Approval-likelihood prediction" item in `/roadmap/`'s available-now **AI &amp; monitoring** group + the "Approval-likelihood prediction" subsection (`#cfg-approval-prediction`) in [`docs/configuration/ai/index.html`](docs/configuration/ai/index.html) and the queue paragraph under "Reviewing &amp; bulk approval" in [`docs/workflows/index.html`](docs/workflows/index.html). Keep the advisory-only framing — it is a triage signal, never auto-approval |
| [`docs/05-backend.md`](../docs/05-backend.md) "Break-glass / emergency access" (AF-385), [`docs/03-data-model.md`](../docs/03-data-model.md) `break_glass_events` / `can_break_glass`, [`docs/04-api-spec.md`](../docs/04-api-spec.md) `/queries/break-glass` + `/admin/break-glass`, [`docs/07-security.md`](../docs/07-security.md) "Break-glass / emergency access", [`docs/08-notifications.md`](../docs/08-notifications.md) `BREAK_GLASS_EXECUTED` | "break-glass / emergency access" sentence + `Break-glass emergency access` chip in the "Configurable review workflows" hub card (`/features/#database`) + `/features/database-access-governance/#review` + the on-call persona at `/use-cases/#sre` + the "Break-glass emergency access" item in `/roadmap/`'s available-now **Review &amp; access** group + the "Break-glass / emergency access" subsection (`#cfg-break-glass`) and break-glass RBAC rows under "User roles &amp; RBAC" in [`docs/configuration/users-roles/index.html`](docs/configuration/users-roles/index.html) |
| [`docs/05-backend.md`](../docs/05-backend.md) "Personalized dashboard" (AF-498), [`docs/06-frontend.md`](../docs/06-frontend.md) DashboardPage, [`docs/03-data-model.md`](../docs/03-data-model.md) `dashboard_suggestion_state` / `dashboard_digest_subscription`, [`docs/04-api-spec.md`](../docs/04-api-spec.md) "Personalized Dashboard", [`docs/08-notifications.md`](../docs/08-notifications.md) `WEEKLY_DIGEST`, [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_DASHBOARD_WEEKLY_DIGEST_*` env vars | "Personalized dashboard" hub card (`/features/#platform`) + the `dashboard` screenshot in `/`'s `#proof` band + the "Personalized dashboard &amp; weekly digest" item in `/roadmap/`'s available-now **Review &amp; access** group + the "Personalized dashboard &amp; weekly digest" section in [`docs/configuration/audit-compliance/index.html`](docs/configuration/audit-compliance/index.html) |
| [`docs/06-frontend.md`](../docs/06-frontend.md) "Progressive Web App & Web Push" (AF-444), [`docs/08-notifications.md`](../docs/08-notifications.md) "Web Push", [`docs/05-backend.md`](../docs/05-backend.md) "Step-up auth and the one-tap push decide path", [`docs/04-api-spec.md`](../docs/04-api-spec.md) `/auth/step-up` + `/reviews/{id}/decide` + Web Push endpoints, [`docs/03-data-model.md`](../docs/03-data-model.md) `push_subscriptions` / `push_vapid_config`, [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_PUSH_VAPID_*` + `ACCESSFLOW_SECURITY_STEP_UP_TTL` | the `Mobile PWA` / `One-tap push approvals` chips on the "Configurable review workflows" hub card (`/features/#database`) — chips only — plus the one-tap push paragraph at `/features/database-access-governance/#review` + the "Mobile PWA + one-tap push" item in `/roadmap/`'s available-now **Review &amp; access** group + the "Mobile approvals &amp; one-tap push" subsection (incl. VAPID / step-up env vars) under "End-user workflows" in [`docs/workflows/index.html`](docs/workflows/index.html) |
| [`docs/06-frontend.md`](../docs/06-frontend.md) "Accessibility" (#1516), [`e2e/tests/a11y.spec.ts`](../e2e/tests/a11y.spec.ts) (the screens the statement names), [`a11y-keyboard.spec.ts`](../e2e/tests/a11y-keyboard.spec.ts) (the keyboard flows), [`small-screen.spec.ts`](../e2e/tests/small-screen.spec.ts) (what works on a phone) | the "Keyboard and accessibility" subsection (`#flow-accessibility`) under "End-user workflows" in [`docs/workflows/index.html`](docs/workflows/index.html) — a self-assessment: never write "compliant" or "certified", and keep its known gaps current |
| [`docs/16-iac.md`](../docs/16-iac.md), [`terraform-provider/`](../terraform-provider/), [`.github/actions/`](../.github/actions/), [`ci-templates/`](../ci-templates/), [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_BOOTSTRAP_SERVICE_ACCOUNTS_*` (AF-452) | "Infrastructure as Code" hub card (`/features/#platform`) + `/roadmap/`'s available-now **Automation &amp; IaC** group — the homepage `#docs` grid card was deleted, not moved, by [#789](https://github.com/bablsoft/accessflow/issues/789) + the "Infrastructure as Code (Terraform / OpenTofu &amp; CI Actions)" section (`#iac`, incl. `#iac-service-account` — admin-screen issuance vs declared-in-bootstrap, the env vars, the `ADMIN` role default and the declared-key re-import rule — and the HCL example) in [`docs/iac/index.html`](docs/iac/index.html) and the further-reading link on the [`/docs/` hub](docs/index.html) |
| [`docs/17-api-governance.md`](../docs/17-api-governance.md), [`docs/03-data-model.md`](../docs/03-data-model.md) `api_connectors` / `api_schemas` / `api_connector_user_permissions`, [`docs/04-api-spec.md`](../docs/04-api-spec.md) "API Access Governance", [`docs/05-backend.md`](../docs/05-backend.md) "API Access Governance (apigov module)" (AF-500) | "Governed outbound API calls" hub card (`/features/#api`) — renamed from "API Access Governance" by [#787](https://github.com/bablsoft/accessflow/issues/787), the phrase now being the `/features/api-access-governance/` spoke's own head term — plus that spoke and the `/use-cases/#api` persona. The homepage `#docs` grid card was deleted, not moved |
| [`docs/17-api-governance.md`](../docs/17-api-governance.md) "Dynamic variables" (AF-613), [`docs/03-data-model.md`](../docs/03-data-model.md) `api_connector_variables` / `api_requests.variable_overrides` / `can_override_variables`, [`docs/04-api-spec.md`](../docs/04-api-spec.md) "Connector variables", [`docs/05-backend.md`](../docs/05-backend.md) "Dynamic variables", [`docs/07-security.md`](../docs/07-security.md) dynamic-variable secret bullets, [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_APIGOV_MAX_VARIABLE_VALUE_BYTES` | the "Values computed per call" block at `/features/api-access-governance/#masking` — the only marketing copy, and note it sits under that section, not `#connectors`; the "Governed outbound API calls" hub card stops at the auth methods + the "Dynamic variables (request signing)" and "Per-request overrides" paragraphs under "API connectors" (`#cfg-api-connectors`) in [`docs/configuration/connectors/index.html`](docs/configuration/connectors/index.html) |
| [`docs/17-api-governance.md`](../docs/17-api-governance.md) §10 "Rate limits, quotas &amp; call budgets" (epic #970), [`docs/03-data-model.md`](../docs/03-data-model.md) `api_connectors` limit columns / `api_requests.throttled_until` / `api_connector_usage_daily`, [`docs/04-api-spec.md`](../docs/04-api-spec.md) "Rate limits and budgets" + `GET /api-connectors/{id}/usage` + `429 API_CONNECTOR_QUOTA_EXCEEDED`, [`docs/07-security.md`](../docs/07-security.md) "Connector rate limits and budgets are resource controls" bullet, [`docs/08-notifications.md`](../docs/08-notifications.md) `API_CONNECTOR_BUDGET_EXCEEDED`, [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_APIGOV_SCHEDULED_RUN_POLL_INTERVAL` (paces throttled retries) | the call-limits paragraph in `/features/api-access-governance/#connectors` (plain language: queued not failed, the budget informs and never blocks a one-off call — no "token bucket" / "micros"); one sentence on the "Governed outbound API calls" hub card; the "Limit calls and track cost", "Repeat a call on a schedule" (§4 "Recurring requests", #979 — how to set one up, who can stop it, and the operator settings), "Fetch a long list in one request" (§4 "Paginated fetch", #980 — where to set it and the operator settings, plus one paragraph in `/features/api-access-governance/#connectors`), "Use it" (its call-template sentences: §4 "Saved call templates", #978) and "Read the usage panel" paragraphs under "API connectors" (`#cfg-api-connectors`) in [`docs/configuration/connectors/index.html`](docs/configuration/connectors/index.html); `#guide-api-connector` (one clause) plus the `#guide-api-limits` / `#guide-api-budget` items in [`docs/guides/api-governance/index.html`](docs/guides/api-governance/index.html). Not yet in the [`roadmap/index.html`](roadmap/index.html) "Available now" grid — that grid is the released version only, so the API governance cell gains it when 2.9 ships (`prep-gh-release`) |
| [`docs/17-api-governance.md`](../docs/17-api-governance.md) §1 "Connectors + authentication" incl. "Secret-store references (#1018)" and "Credential age and rotation (#1019)" (epic #1016), [`docs/07-security.md`](../docs/07-security.md) "API Access Governance security" (mTLS, credential age) and "External secret stores" → API connectors, [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_APIGOV_MTLS_CONTEXT_TTL` / `ACCESSFLOW_APIGOV_SECRET_MAX_AGE` / `ACCESSFLOW_APIGOV_SECRET_AGE_CHECK_INTERVAL`, [`docs/08-notifications.md`](../docs/08-notifications.md) `API_CONNECTOR_SECRET_STALE` | the "Configure it (admin)" and "Secrets from your vault" paragraphs under "API connectors" in [`docs/configuration/connectors/index.html`](docs/configuration/connectors/index.html); the mTLS, vault and rotation callouts in [`docs/guides/api-governance/index.html`](docs/guides/api-governance/index.html); the connector paragraph of [`features/api-access-governance/index.html`](features/api-access-governance/index.html) and the API-governance card in [`features/index.html`](features/index.html). Plain-language rule: no class names; always state the limits as shipped — the certificate is not sent to the OAuth2 token endpoint or on the gRPC check, a connector without its certificate refuses to call, the stale warning never pages and never blocks a call, and certificate expiry is shown but not notified |
| [`docs/17-api-governance.md`](../docs/17-api-governance.md) §4 "Routing policies (#1330)", [`docs/04-api-spec.md`](../docs/04-api-spec.md) "API routing policies (#1330)", [`docs/07-security.md`](../docs/07-security.md) "Routing policies (#1330)" bullet, [`frontend/src/components/apigov/ApiConnectorRoutingPoliciesTab.tsx`](../frontend/src/components/apigov/ApiConnectorRoutingPoliciesTab.tsx) | the "Route calls with policies" paragraph (`#cfg-api-routing-policies`) under "API connectors" in [`docs/configuration/connectors/index.html`](docs/configuration/connectors/index.html); the `#guide-api-routing` item and the hard-stop sentence of `#guide-api-budget` in [`docs/guides/api-governance/index.html`](docs/guides/api-governance/index.html). Plain-language rule: say *rule* / *routing policy*, name the tab labels as the app shows them (*Monthly budget: Used up*, *Auto-reject*), and always state that an approving rule removes human review and that a budget rule rejects new submissions only |
| [`docs/18-deployment-governance.md`](../docs/18-deployment-governance.md), [`docs/03-data-model.md`](../docs/03-data-model.md) `deployment_pipelines` / `deployment_environments` / `deployment_freeze_windows` / `deployment_requests`, [`docs/04-api-spec.md`](../docs/04-api-spec.md) "Deployment Governance", [`docs/05-backend.md`](../docs/05-backend.md) "Deployment Governance (deploygov module)", [`docs/07-security.md`](../docs/07-security.md) "Deployment governance security" (epic AF-682) | "Gated CI/CD releases" hub card (`/features/#deployment`) — renamed from "Deployment approval governance" by [#787](https://github.com/bablsoft/accessflow/issues/787), which moved that phrase to the `/features/deployment-governance/` spoke as its head term — plus that spoke, `/`'s "Deployments" pillar card and the `/use-cases/#deploy` persona; the homepage `#docs` grid card was deleted, not moved, **"Deployment pipelines"** section (`/docs/configuration/review-workflows/#cfg-deployment-pipelines`), incl. the environment-labels and version-matrix paragraphs derived from [`docs/18-deployment-governance.md`](../docs/18-deployment-governance.md) §10 and [`docs/06-frontend.md`](../docs/06-frontend.md) `DeploymentVersionsPage` (#743), and the environment **Order** / **Database** fields (#877, [`docs/18-deployment-governance.md`](../docs/18-deployment-governance.md) §1) described in step 4 of the [deployment-approval guide](docs/guides/deployment-approval/index.html); linked database changes (epic [#1029](https://github.com/bablsoft/accessflow/issues/1029), [`docs/18-deployment-governance.md`](../docs/18-deployment-governance.md) §8b) on `/features/deployment-governance/#migrations`, the `#guide-deployment-migrations` recipe (mirrors `ci-templates/examples/github-migrations-workflow.yml`) and the gate paragraph on `/docs/iac/#iac-deployment-gate` + matching WebP under [`images/docs/`](images/docs/) (`deployments-list`, `deployment-detail`, `deployment-linked-changes`, `deployment-reviews-queue`, `deployment-rollback-reviews`, `deployment-pipelines-list`, `deployment-pipeline-environments`, `deployment-pipeline-freeze-windows`, `deployment-pipeline-ci`, light + dark) |
| [`docs/13-mcp.md`](../docs/13-mcp.md) (§1 API keys and service accounts, §3 the thirteen tools, §4 limits, errors, the #872 tool allow-list and the unfiltered `tools/list`), [`docs/07-security.md`](../docs/07-security.md) "API-key authentication", [`docs/05-backend.md`](../docs/05-backend.md) "MCP server (mcp module)", [`README.md`](../README.md) MCP bullet, [`docs/06-frontend.md`](../docs/06-frontend.md) "Service accounts admin pages (#875)" | **"AI agents"** topic page ([`ai-agents/index.html`](ai-agents/index.html)) — `#how` (the five-step flow), `#guarantees` (the qa-grid; every item names its enforcement point, and the tool allow-list is the one that runs in the tool wrapper rather than the service layer), `#connect` (Claude Code snippets). Says "thirteen tools" and "sees thirteen tools" deliberately: the allow-list narrows what a service account may *call*, never what `tools/list` advertises |
| [`CLAUDE.md`](../CLAUDE.md) "Project at a Glance", [`docs/02-architecture.md`](../docs/02-architecture.md), [`docs/04-api-spec.md`](../docs/04-api-spec.md) (API-key auth, `/queries` lifecycle), [`docs/13-mcp.md`](../docs/13-mcp.md), [`docs/16-iac.md`](../docs/16-iac.md), [`docs/12-roadmap.md`](../docs/12-roadmap.md) (the wire-protocol gateway is **roadmap**, not product), [`connectors/*/connector.json`](../connectors/) `name` (the help-corpus generator fails when a connector is missing from the engine list) | **"Integrations &amp; boundaries"** chapter ([`docs/integrations/index.html`](docs/integrations/index.html)) — `#fit`, `#ways-in`, `#not-a-driver` (incl. the ODBC / ADO.NET Q&amp;A), `#supported`, `#deployment-shape`, `#data`, `#governs`. Written for the in-app help agent as much as for visitors: it is the one page that states what AccessFlow is **not** (no ODBC/JDBC/ADO.NET driver, no database wire protocol, no SaaS) and marks its engine / sign-in / AI-provider lists as **complete**, which is the wording the help prompt keys on to answer "not supported" instead of "I don't know". Never say "connect to AccessFlow" on this page without saying how |
| [`docs/16-iac.md`](../docs/16-iac.md) "Deployment gate (AF-694)", [`.github/actions/deployment-gate`](../.github/actions/deployment-gate) + [`deployment-outcome`](../.github/actions/deployment-outcome), [`ci-templates/gitlab/accessflow-deployment.gitlab-ci.yml`](../ci-templates/gitlab/accessflow-deployment.gitlab-ci.yml), [`ci-templates/azure/`](../ci-templates/azure) | **"Deployment gate in CI"** section (`/docs/iac/#iac-deployment-gate`) |
| [`docs/07-security.md`](../docs/07-security.md) + [`docs/05-backend.md`](../docs/05-backend.md) "Data change ledger (#1656)", incl. purging early (#1680) and the submission check (#1683), [`docs/03-data-model.md`](../docs/03-data-model.md) `change_ledger_settings` (defaults and bounds), [`docs/06-frontend.md`](../docs/06-frontend.md) **Change ledger** tab, [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_CHANGELEDGER_*` | "Data change ledger" (`#cfg-change-ledger`, with `-limits`, `-access` and `-purge`) in [`docs/configuration/audit-compliance/index.html`](docs/configuration/audit-compliance/index.html), which the right-to-erasure text under `#cfg-lifecycle` links to for purging + pointers in [`docs/configuration/datasources/index.html`](docs/configuration/datasources/index.html) (Change ledger tab, data budgets, duplicating) and in [`docs/configuration/review-workflows/index.html`](docs/configuration/review-workflows/index.html) (access explainer) + the RBAC row in [`docs/configuration/users-roles/index.html`](docs/configuration/users-roles/index.html) + "What a change replaced" at `/features/database-access-governance/#proxy` and a sentence in the "Full query proxy" hub card (`/features/#database`) |
| [`docs/05-backend.md`](../docs/05-backend.md) "Data Lifecycle Manager" (AF-499), [`docs/03-data-model.md`](../docs/03-data-model.md) `retention_policies` / `deletion_requests` / `lifecycle_runs`, [`docs/04-api-spec.md`](../docs/04-api-spec.md) "Data Lifecycle Manager", [`docs/06-frontend.md`](../docs/06-frontend.md) lifecycle pages, [`docs/07-security.md`](../docs/07-security.md) "Lifecycle pseudonymization & salt rotation", [`docs/08-notifications.md`](../docs/08-notifications.md) `ERASURE_APPROVED`, [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_LIFECYCLE_*` env vars | "Data lifecycle &amp; right-to-erasure" hub card (`/features/#database`) + the retirement section at `/features/database-access-governance/#lifecycle` + the privacy persona at `/use-cases/#privacy` + the "Data lifecycle &amp; right-to-erasure" subsection (`#cfg-lifecycle`, incl. scan/erasure env vars) under "Configuration" in [`docs/configuration/audit-compliance/index.html`](docs/configuration/audit-compliance/index.html) |
| [`docs/05-backend.md`](../docs/05-backend.md) "Request chaining & grouping" (AF-501), [`docs/03-data-model.md`](../docs/03-data-model.md) `request_groups` / `request_group_items` / `group_review_decisions`, [`docs/04-api-spec.md`](../docs/04-api-spec.md) "Request chaining & grouping", [`docs/06-frontend.md`](../docs/06-frontend.md) "Request chaining & grouping pages", [`docs/07-security.md`](../docs/07-security.md) "Request chaining & grouping security", [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_REQUESTGROUPS_*` env vars | "Request chaining &amp; grouping" hub card (`/features/#database`) + the bundling section at `/features/database-access-governance/#grouping` + the "Request chaining &amp; grouping" item in `/roadmap/`'s available-now **Review &amp; access** group + the "Request chaining &amp; grouping" subsection (`#flow-request-groups`, incl. run/timeout env vars) under "End-user workflows" in [`docs/workflows/index.html`](docs/workflows/index.html) |
| [`docs/05-backend.md`](../docs/05-backend.md) "Access recertification / attestation campaigns" (AF-384), [`docs/03-data-model.md`](../docs/03-data-model.md) `attestation_campaigns` / `attestation_items`, [`docs/04-api-spec.md`](../docs/04-api-spec.md) "Attestation", [`docs/06-frontend.md`](../docs/06-frontend.md) CampaignListPage / AttestationWorklistPage, [`docs/07-security.md`](../docs/07-security.md) attestation self-review, [`docs/08-notifications.md`](../docs/08-notifications.md) `ATTESTATION_*`, [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_ATTESTATION_*` env vars | the "Access recertification campaigns" item in `/roadmap/`'s available-now **Compliance** group + the compliance persona at `/use-cases/#compliance` + the "Access recertification campaigns" subsection (`#cfg-attestation`, incl. open/close/evidence env vars) and `attestation-campaigns` (light + dark) figure under "Configuration" in [`docs/configuration/review-workflows/index.html`](docs/configuration/review-workflows/index.html) |
| [`docs/02-architecture.md`](../docs/02-architecture.md), [`docs/05-backend.md`](../docs/05-backend.md) (JIT access, break-glass AF-385, routing policies AF-379, masking, lifecycle AF-499, attestation AF-384, compliance AF-459, apigov AF-500/AF-518), [`docs/07-security.md`](../docs/07-security.md), [`docs/17-api-governance.md`](../docs/17-api-governance.md) | **"Use cases" section** (homepage, `#use-cases`) — one-line persona tiles since [#789](https://github.com/bablsoft/accessflow/issues/789), seven of them since epic [#682](https://github.com/bablsoft/accessflow/issues/682) added `#deploy`, each linking a `/use-cases/` anchor (`#platform`, `#sre`, `#dba`, `#compliance`, `#privacy`, `#api`, `#deploy`); the full persona stories live on `/use-cases/` |
| [`docs/07-security.md`](../docs/07-security.md) "External secret stores" (AF-448), [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_SECRETS_*` env vars, [`docs/04-api-spec.md`](../docs/04-api-spec.md) `/datasources/secret-providers` | the "Encryption" callout and the credential-storage section at `/security/#architecture` and `/security/#credentials` + the "External secrets managers" item in `/roadmap/`'s available-now **Security &amp; ops** group + the "External secrets managers" note under "Docker Compose" in [`docs/install/index.html`](docs/install/index.html) and the secret-reference sentence under "Datasources → Connection details" in [`docs/configuration/datasources/index.html`](docs/configuration/datasources/index.html) |
| [`docs/09-deployment.md`](../docs/09-deployment.md) "Disaster Recovery" (AF-458), [`charts/accessflow/README.md`](../charts/accessflow/README.md) "Backup & restore", [`charts/accessflow/examples/values-backup.yaml`](../charts/accessflow/examples/values-backup.yaml), `ACCESSFLOW_AUDIT_VERIFY_CHAIN_ON_STARTUP` env var | the "Backup / restore &amp; DR tooling" item in `/roadmap/`'s available-now **Security &amp; ops** group + the `values-backup.yaml` example bullet and "Backup, restore &amp; disaster recovery" paragraph under "Kubernetes &amp; Helm" in [`docs/install/index.html`](docs/install/index.html) |
| [`docs/05-backend.md`](../docs/05-backend.md) "AI provider fallback pool" (AF-458), [`docs/03-data-model.md`](../docs/03-data-model.md) `ai_config.fallback_priority`, [`docs/04-api-spec.md`](../docs/04-api-spec.md) AI Configurations `fallback_priority` | the `Fallback pool` chip on the "AI query analysis" hub card (`/features/#database`) — chip only — plus the fallback-pool sentence at `/features/database-access-governance/#ai` + the "Offline AI fallback" item in `/roadmap/`'s available-now **AI &amp; monitoring** group + the "Fallback pool" paragraph under "AI configurations" in [`docs/configuration/ai/index.html`](docs/configuration/ai/index.html) |
| [`docs/05-backend.md`](../docs/05-backend.md) "Automatic query suggestions" (#776), [`docs/03-data-model.md`](../docs/03-data-model.md) `query_suggestions`, [`docs/04-api-spec.md`](../docs/04-api-spec.md) "Automatic query suggestions", [`docs/06-frontend.md`](../docs/06-frontend.md) QueryEditorPage suggestions rail, [`docs/07-security.md`](../docs/07-security.md) "Automatic query suggestion visibility", [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_WORKFLOW_QUERY_SUGGESTIONS_*` env vars | the "Suggested queries" subsection (`#flow-suggestions`) under "End-user workflows" in [`docs/workflows/index.html`](docs/workflows/index.html). the "Suggested queries" line in the **AI &amp; monitoring** group of `/roadmap/`'s available-now grid (joined at the v2.6 release prep, which is the lifecycle the `/roadmap/` page describes in its own words) |
| [`docs/05-backend.md`](../docs/05-backend.md) "Access explainer" (AF-859), [`docs/04-api-spec.md`](../docs/04-api-spec.md) `/admin/access-simulations`, `/admin/effective-access`, `/admin/api-call-simulations`, `/admin/deployment-simulations`, [`docs/07-security.md`](../docs/07-security.md) "Access explainer" (permission gates), [`docs/17-api-governance.md`](../docs/17-api-governance.md) "Decision trace" + [`docs/18-deployment-governance.md`](../docs/18-deployment-governance.md) "Decision trace" (AF-967), [`docs/06-frontend.md`](../docs/06-frontend.md) "Access simulation and decision traces" (#1066 — the `/admin/access-simulations` page and the two **Simulate** tabs) | the "Effective-access explainer" section (`#cfg-access-explainer`) under Review workflows in [`docs/configuration/review-workflows/index.html`](docs/configuration/review-workflows/index.html); the `#guide-api-simulation` item under "Worth knowing" in [`docs/guides/api-governance/index.html`](docs/guides/api-governance/index.html); the `#guide-deployment-simulation` subsection at the end of [`docs/guides/deployment-approval/index.html`](docs/guides/deployment-approval/index.html); the "Ask why, instead of probing production" paragraphs at `/features/database-access-governance/#review`; the `Decision traces` chip on the review-workflows card of [`features/index.html`](features/index.html); the "Who can write to this table?" benefit on the compliance use case in [`use-cases/index.html`](use-cases/index.html); the two matrix rows in [`docs/configuration/users-roles/index.html`](docs/configuration/users-roles/index.html); the explainer lines in the **Review &amp; access**, **API governance** and **Deployment governance** groups of [`roadmap/index.html`](roadmap/index.html) |
| [`README.md`](../README.md), [`LICENSE.md`](../LICENSE.md), [`docs/05-backend.md`](../docs/05-backend.md), [`docs/07-security.md`](../docs/07-security.md) (masking, row security, the HMAC-SHA256 audit chain, SSO/SCIM), [`docs/13-mcp.md`](../docs/13-mcp.md), [`docs/16-iac.md`](../docs/16-iac.md), [`docs/17-api-governance.md`](../docs/17-api-governance.md), [`docs/18-deployment-governance.md`](../docs/18-deployment-governance.md), [`docs/19-sql-review.md`](../docs/19-sql-review.md), [`docs/12-roadmap.md`](../docs/12-roadmap.md) (the wire-protocol gateway is **backlog**), `website/features/**`, `website/connectors/**`, `website/security/`, [`docs/integrations/index.html`](docs/integrations/index.html) — for the **AccessFlow** column; the vendor pages listed in each page's `#sources` section — for the **competitor** column | **`/compare/` hub and the four comparison pages** ([`compare/`](compare/)) — the "how does it compare" answer. The AccessFlow column of every matrix and every AccessFlow sentence must trace to one of the sources on the left; a capability added or removed in the product changes all four matrices together. The competitor column changes only when the vendor's documentation does, and moving it moves the page's three dates. See "The comparison pages" under SEO for the rules the tests pin |
| [`docs/12-roadmap.md`](../docs/12-roadmap.md) | **Roadmap stub** (homepage, `#roadmap`) — since [#789](https://github.com/bablsoft/accessflow/issues/789) a two-line stub that keeps the `#roadmap` id alive and links the `/roadmap/` page. [#791](https://github.com/bablsoft/accessflow/issues/791) took `#roadmap` out of the nav, which does **not** retire the id: it is still in the nav of every already-deployed page and in the wild, and a fragment can never be redirect-repaired. The `/roadmap/` page owns the capability map |
| [`docs/12-roadmap.md`](../docs/12-roadmap.md) (milestone grouping, `✅ released` / `🚧 in progress` status markers, Backlog list, Contribution Path), the [GitHub milestones](https://github.com/bablsoft/accessflow/milestones) (live status of the release in progress — note the doc grouping runs about one release offset from the GitHub milestones, so reconcile against both) | **`/roadmap/` page** ([`roadmap/index.html`](roadmap/index.html)) — the status answer: the **Available now** capability grid (ten groups: Proxy &amp; data access · AI &amp; monitoring · Review &amp; access · API governance · Deployment governance · Compliance · Auth &amp; audit · Security &amp; ops · Automation &amp; IaC · Deploy) above a compact **Planned** band — the **only** copy since [#789](https://github.com/bablsoft/accessflow/issues/789) cut the homepage `#roadmap` section to a stub. Grouped by capability, never by release; a feature moving out of the doc's Backlog into a released milestone must move out of the Planned band into the matching available-now group. Plus what the homepage cannot afford: per-milestone context for the recent releases, the in-progress milestone's scope, and links to the GitHub milestones. Never name website work as a roadmap item — the page describes the product |
| [`docs/12-roadmap.md`](../docs/12-roadmap.md) (the `✅ released` milestone sections — theme + scope bullets), the [GitHub releases](https://github.com/bablsoft/accessflow/releases) (publish dates and patch tags) | **`/changelog/` page** ([`changelog/index.html`](changelog/index.html)) — one `<section id="vX-Y-0">` per stable release, newest first, each with a `Released <time>` line, the GitHub release link and the milestone's scope rewritten as release-note prose. Seeded with v1.0 → v2.4 by [#836](https://github.com/bablsoft/accessflow/issues/836); from then on the `prep-gh-release` skill (step 4a′) appends the entry when a milestone ships, so a hand-edit here is a sign the skill was bypassed. Pre-releases are never listed. The anchor is what the app's update hint deep-links to, so **never rename one** |
| The latest **stable** GitHub release (tag, publish date) | **`version.json`** ([`version.json`](version.json)) — `{"version", "released_at", "changelog_url"}`. Read by every self-hosted backend at most once a day (`GET /api/v1/system/update-status` → the sidebar version chip); a `-beta.N` tag must **not** be written here. Also updated by `prep-gh-release` step 4a′ |
| [`CLAUDE.md`](../CLAUDE.md) *Project at a Glance*, [`docs/05-backend.md`](../docs/05-backend.md), [`docs/07-security.md`](../docs/07-security.md) — the sources the twelve capability cards draw on | **`/features/` hub** ([`features/index.html`](features/index.html)) — the "what can it actually do?" answer: all twelve capabilities at ~90 words each, grouped into `#database`, `#api`, `#deployment` and `#platform`, with each card linking to its deep dive. Since [#789](https://github.com/bablsoft/accessflow/issues/789) cut the homepage's twelve `.feat` cards to three pillar cards, the hub cards (and their `.tag` chip lines) are the canonical capability-by-capability copy — a capability change lands here first, and on `/` only if a pillar card states the changed claim. The sidebar is #782's deliberate replacement for a JS nav dropdown: unlike a dropdown, it is rankable. The head term **database access control** lives here and nowhere else — [#787](https://github.com/bablsoft/accessflow/issues/787) lifted it off `/`. `/` links the hub and — since [#789](https://github.com/bablsoft/accessflow/issues/789) rebuilt its `#features` section as three pillar cards — each spoke directly, with exact-match anchor text |
| [`docs/05-backend.md`](../docs/05-backend.md) (proxy pipeline, AI analyzer, routing policies AF-379, JIT access, break-glass AF-385, masking AF-381, row security, discovery AF-623, cost estimate AF-624, request groups AF-501, lifecycle AF-499), [`docs/07-security.md`](../docs/07-security.md), [`docs/08-notifications.md`](../docs/08-notifications.md) (delegation, escalation, ticketing) | **`/features/database-access-governance/` spoke** ([`features/database-access-governance/index.html`](features/database-access-governance/index.html)) — the mechanism the hub summarises, following one query end to end: `#proxy`, `#ai`, `#review`, `#grouping`, `#lifecycle`, plus a closing `#teams` band that hands off to the personas. Primary keyword **database access governance**, which is why `/`'s `#architecture` and `#use-cases` h2s no longer carry that phrase ([#787](https://github.com/bablsoft/accessflow/issues/787)). Keep the honest caveats: approval likelihood is advisory only, and a grouped request has no distributed rollback |
| [`docs/17-api-governance.md`](../docs/17-api-governance.md) (connectors + OAuth2 token sourcing §1, schema ingestion §2, the governed-call pipeline §4, masking &amp; classification §5, dynamic variables §6, schema drift &amp; connector health §9 — scheduled health in `#connectors`, drift in `#catalog`; rate limits, quotas &amp; call budgets §10 — in `#connectors`) | **`/features/api-access-governance/` spoke** ([`features/api-access-governance/index.html`](features/api-access-governance/index.html)) — `#connectors`, `#catalog`, `#pipeline`, `#masking`. Primary keyword **API access governance**. Its `#pipeline` section **links** [`use-cases/index.html`](use-cases/index.html) `#api` rather than restating the persona story — that block stays the canonical copy, which is the arrangement [#788](https://github.com/bablsoft/accessflow/issues/788) asked for |
| [`docs/18-deployment-governance.md`](../docs/18-deployment-governance.md) (pipelines &amp; grants §1, the CI trigger §2, review and break-glass §4, the gate §5, freeze windows §6, change tickets §7, outcome reporting §8, the version matrix and drift §10), [`docs/16-iac.md`](../docs/16-iac.md) + [`ci-templates/`](../ci-templates/) for the CI wrappers | **`/features/deployment-governance/` spoke** ([`features/deployment-governance/index.html`](features/deployment-governance/index.html)) — `#pipelines`, `#gate`, `#freeze`, `#outcome`, `#versions`, `#ci`. Primary keyword **deployment approval governance**. Two claims are easy to get wrong: triggering is a per-pipeline `can_trigger` **grant**, not the `DEPLOYMENT_PIPELINE_MANAGE` permission, and the CI wrappers address a pipeline by id because a trigger-only key may not resolve names |
| [`docs/18-deployment-governance.md`](../docs/18-deployment-governance.md) §8a "Post-deployment verification" (epic #1022), [`docs/03-data-model.md`](../docs/03-data-model.md) `deployment_environments.verification` / `deployment_requests.verification_*` / the `deployment_verifications` samples table, [`docs/04-api-spec.md`](../docs/04-api-spec.md) `verification` on environments + `GET /deployment-requests/{id}/verification-samples` + `422 DEPLOYMENT_VERIFICATION_INVALID`, [`docs/07-security.md`](../docs/07-security.md) outbound target policy, [`docs/08-notifications.md`](../docs/08-notifications.md) `DEPLOYMENT_VERIFICATION_FAILED`, [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_DEPLOYGOV_VERIFICATION_*`, [`docs/16-iac.md`](../docs/16-iac.md) `wait-for-verification` | `/features/deployment-governance/#verification`; the "Verify after release" paragraph and the two `ACCESSFLOW_DEPLOYGOV_VERIFICATION_*` tuning knobs in `#cfg-deployment-pipelines` of [`docs/configuration/review-workflows/index.html`](docs/configuration/review-workflows/index.html) (the allow-list knob sits in the paragraph — it is a security control, not tuning); the verification step and the `deployment-verification-{light,dark}.webp` figure in [`docs/guides/deployment-approval/index.html`](docs/guides/deployment-approval/index.html); `wait-for-verification` in [`docs/iac/index.html`](docs/iac/index.html); the "post-release verification" mention on the "Gated CI/CD releases" hub card; the verification line in the **Deployment governance** group of [`roadmap/index.html`](roadmap/index.html). Two claims are easy to get wrong: a breach marks the deployment failed but AccessFlow never rolls back, and a pipeline that never reports its outcome is never verified. Pipeline-pushed samples ([#1331](https://github.com/bablsoft/accessflow/issues/1331); `docs/18` §8a "Pipeline-pushed samples", `docs/04-api-spec.md` `POST /deployment-requests/{id}/verification-samples`, `docs/16-iac.md`) add the "Report canary steps and smoke tests" subsection (`#guide-deployment-pipeline-samples`) and the *Pipeline failures to breach* paragraph of step 4 in the deployment guide, the last paragraph of `/features/deployment-governance/#verification`, the "Reporting canary steps and smoke tests" paragraph in `docs/iac/index.html` and one sentence in `#cfg-deployment-pipelines`; three claims to keep straight there — results are only accepted after the success report, the pipeline's failures are counted apart from AccessFlow's own checks, and a passing result never ends the watch early |
| [`docs/20-schema-change-governance.md`](../docs/20-schema-change-governance.md) (authoring §1, the statement gate §2, freeze §3, promotion §6, drift §7, the web UI §8), [`docs/12-roadmap.md`](../docs/12-roadmap.md) `## v2.7` | **Schema change sets** ([#870](https://github.com/bablsoft/accessflow/issues/870), closed out by [#884](https://github.com/bablsoft/accessflow/issues/884)) — the `#schema-changes` section of [`features/deployment-governance/index.html`](features/deployment-governance/index.html), the `#cfg-schema-changes` section of [`docs/configuration/review-workflows/index.html`](docs/configuration/review-workflows/index.html) (the in-app *View docs* target of `/schema-change-sets` and `/schema-drift`, wired on both sides of the `docs.ts` ↔ `app.js` contract), the closing sentence of the homepage `#features` **Deployments** card, and the v2.7 sentence of the [`roadmap/index.html`](roadmap/index.html) `#milestones` paragraph, and two items in the roadmap's available-now grid under **Deployment governance**. Three claims are easy to overstate and must stay plain: there is **no rollback** (a failure part-way leaves the earlier statements applied), promotion needs the DDL grant **for admins too**, and drift cannot see indexes, constraints, defaults or views. Drift configuration is API-only (`PUT /api/v1/schema-drift/configs/{pipelineId}`) — the UI has *Scan now* but no settings form — so the config page says so rather than pointing at a screen that does not exist |
| The app itself (real UI labels, routes and error codes, read out of [`frontend/src/locales/en.json`](../frontend/src/locales/en.json) and the pages that use them), plus [`docs/09-deployment.md`](../docs/09-deployment.md) *One-time setup*, [`docs/18-deployment-governance.md`](../docs/18-deployment-governance.md), [`docs/16-iac.md`](../docs/16-iac.md), [`docs/08-notifications.md`](../docs/08-notifications.md), [`docs/07-security.md`](../docs/07-security.md), [`docs/14-connectors.md`](../docs/14-connectors.md) [`docs/17-api-governance.md`](../docs/17-api-governance.md), [`docs/13-mcp.md`](../docs/13-mcp.md), [`docs/20-schema-change-governance.md`](../docs/20-schema-change-governance.md) and [`docs/22-service-accounts.md`](../docs/22-service-accounts.md) (AF-773) | The **Guides** section ([`docs/guides/`](docs/guides/)) — a hub plus thirteen task-oriented manuals, each anchored `guide-*`. These are **verified against code, not against the reference chapters**: where the two disagreed, AF-773 fixed the chapter. Every guide links to the chapter it operationalises, and each of those chapters carries a reciprocal *There is a guide for this* callout under its first `h2` — the pair moves together. Sidebar labels are deliberately verb-first ("Add a datasource") so they never collide with the noun-labelled reference chapters ("Datasources") in the shared sidebar |
| [`docs/`](../docs/) chapter filenames + H1s (01–19, incl. [`docs/14-connectors.md`](../docs/14-connectors.md), the [`docs/15-engine-sdk.md`](../docs/15-engine-sdk.md) engine-author guide, the [`docs/16-iac.md`](../docs/16-iac.md) IaC guide, the [`docs/17-api-governance.md`](../docs/17-api-governance.md) API-governance guide, and the [`docs/18-deployment-governance.md`](../docs/18-deployment-governance.md) deployment-governance guide, and the [`docs/19-sql-review.md`](../docs/19-sql-review.md) SQL-review chapter, and the [`docs/22-service-accounts.md`](../docs/22-service-accounts.md) service-accounts chapter, and the [`docs/20-schema-change-governance.md`](../docs/20-schema-change-governance.md) schema-change chapter) | The further-reading links inside [`docs/index.html`](docs/index.html), and the footer "Docs" column — which [#791](https://github.com/bablsoft/accessflow/issues/791) repointed at the on-site chapters. Note the four footer labels are copied verbatim from the **docs sidebar TOC**, not from these markdown H1s and not from the chapters' own on-page `h1`s (all three differ): rename a sidebar label and all 22 footers move with it. The targets are `/docs/`, `/docs/install/`, `/docs/configuration/auth/`, `/docs/workflows/` and `/docs/iac/`, leaving exactly one engineering-reference link to `github.com/blob` — [`docs/04-api-spec.md`](../docs/04-api-spec.md), the one of the four with no on-site equivalent, labelled `REST API (GitHub)` so the off-site jump is legible and the name still matches the further-reading list. The homepage `#docs` grid of raw `github.com/blob` cards was **deleted** (not moved) by [#789](https://github.com/bablsoft/accessflow/issues/789); `/docs/` is the docs hub |
| [`CLAUDE.md`](../CLAUDE.md) (supported db list, env-var defaults) | The hero's engine logo marquee — one `<li>` per engine in **both** `.marquee-track` lists (the second is the `aria-hidden` duplicate that makes the loop seamless) — and the `.hero-facts` list beneath it (CI/CD gates, sign-in methods, AI providers); the features `.tag` chips moved to the `/features/` hub with [#789](https://github.com/bablsoft/accessflow/issues/789)) |
| [`charts/accessflow/`](../charts/accessflow/) | Helm install tab |
| [`README.md`](../README.md) quick start + [`docs/05-backend.md`](../docs/05-backend.md), [`docs/07-security.md`](../docs/07-security.md), [`docs/08-notifications.md`](../docs/08-notifications.md), [`docs/09-deployment.md`](../docs/09-deployment.md) | The [`/docs/` hub](docs/index.html) and its twelve chapter pages — user documentation (run + configure) |
| [`.github/workflows/release.yml`](../.github/workflows/release.yml) pre-release handling, [`docs/09-deployment.md`](../docs/09-deployment.md) "Installing a pre-release / beta build", [`docs/11-development.md`](../docs/11-development.md) "Pre-release (beta) builds" | "Beta / pre-release channel" subsection (`#run-beta`) under "Running AccessFlow" in [`docs/install/index.html`](docs/install/index.html) |
| [`docs/09-deployment.md`](../docs/09-deployment.md) "Remote corpus refresh, and why it is off" (`ACCESSFLOW_HELP_CORPUS_*`) + [`docs/14-connectors.md`](../docs/14-connectors.md) "Persistence and air-gap", [`charts/accessflow/examples/values-airgapped.yaml`](../charts/accessflow/examples/values-airgapped.yaml) | the "What else calls out on its own" paragraph under "Running AccessFlow" in [`docs/install/index.html`](docs/install/index.html) — the page's egress answer, and the page's egress answer for the in-app help assistant (the feature itself is the guide row below). It names three switches; adding a fourth self-initiated outbound call means editing this paragraph, the two docs sources and the air-gapped values example together, or the site's egress claim silently becomes wrong |
| [`docs/05-backend.md`](../docs/05-backend.md) "Help agent configuration" / "Help corpus loading, indexing and re-ingestion" / "Help chat runtime" (epic [#899](https://github.com/bablsoft/accessflow/issues/899)), [`docs/04-api-spec.md`](../docs/04-api-spec.md) `/admin/help-agent` + `/help-chat/*`, [`docs/06-frontend.md`](../docs/06-frontend.md) "In-app help chat", [`docs/09-deployment.md`](../docs/09-deployment.md) `ACCESSFLOW_HELP_AGENT_*` + `ACCESSFLOW_HELP_CORPUS_*` and "Budget the tokens before you enable it", [`help-corpus/README.md`](../help-corpus/README.md), plus the real UI labels in [`frontend/src/locales/en.json`](../frontend/src/locales/en.json) `admin.help_agent.*` / `help_chat.*` / `help_menu.*` | The **Ask the help assistant** guide ([`docs/guides/help-assistant/`](docs/guides/help-assistant/), anchored `guide-help-assistant*` — the `docsAnchor` of `/admin/help-agent`), the reciprocal "In-app help assistant" reference section (`#cfg-help-assistant`) in [`docs/configuration/ai/index.html`](docs/configuration/ai/index.html), the "Who do I ask?" entry under `#questions` on the homepage, the help-assistant sentence and chip on the "AI query analysis" hub card (`/features/`), and the v2.6 in-development paragraph on [`roadmap/index.html`](roadmap/index.html). The guide is the page that says *start it locally, bind an AI provider, ask* — the pitch for new users, admins and evaluators alike — and it is itself a corpus source, so the assistant can explain the assistant |
| [`frontend/src/pages/admin/`](../frontend/src/pages/admin/), [`frontend/src/pages/datasources/`](../frontend/src/pages/datasources/) — admin SPA pages | The [`docs/configuration/`](docs/configuration/) chapter walkthroughs (Users, User groups, Datasources + Schema explorer (searchable object tree + RLS/masking-aware sample-data previews, AF-443; see [`docs/05-backend.md`](../docs/05-backend.md) "Sample data path" + [`docs/04-api-spec.md`](../docs/04-api-spec.md) `/datasources/{id}/sample-rows`) + ER diagram + Masking + Row security tabs, Connectors, Custom JDBC drivers, Review plans + templates, Routing policies, Access requests queue, AI configs + Langfuse + RAG, AI analyses dashboard, Datasource health, Organizations (multi-tenant management + quotas), Auditor dashboard, Anomalies (UBA), Break-glass log, Notifications, System SMTP, OAuth, SAML, Slack app, Audit log) + matching PNGs under [`images/docs/`](images/docs/) (incl. `routing-policies`, `access-requests-queue`, `datasources-masking`, `datasources-row-security`, `langfuse-config`, `ai-configs-rag`, `organizations-list`, `auditor-dashboard`, `anomalies-dashboard`, `break-glass-log`, `dashboard`, `attestation-campaigns`, `api-connectors-list`, `lifecycle-policies`, `deployments-list`, `deployment-detail`, `deployment-reviews-queue`, `deployment-rollback-reviews`, `deployment-pipelines-list`, `deployment-pipeline-environments`, `deployment-pipeline-freeze-windows`, `deployment-pipeline-ci`, light + dark) |
| [`frontend/src/pages/editor/QueryEditorPage.tsx`](../frontend/src/pages/editor/QueryEditorPage.tsx) with [`EditorTabStrip.tsx`](../frontend/src/pages/editor/EditorTabStrip.tsx), [`EditorTabPane.tsx`](../frontend/src/pages/editor/EditorTabPane.tsx) and [`editorTabs.ts`](../frontend/src/pages/editor/editorTabs.ts), [`frontend/src/pages/reviews/ReviewHubPage.tsx`](../frontend/src/pages/reviews/ReviewHubPage.tsx) (the unified review queue, #772), [`frontend/src/pages/queries/QueryDetailPage.tsx`](../frontend/src/pages/queries/QueryDetailPage.tsx) (incl. the *Why this outcome* card, #1452) — end-user SPA pages | [`docs/workflows/index.html`](docs/workflows/index.html) — the "End-user workflows" chapter (Submitting / Scheduling a query, Tracking submitted queries, Drafting queries from natural language, Suggested queries, Query templates library, Reviewing &amp; bulk approval) + matching screenshots under [`images/docs/`](images/docs/) (`editor`, `editor-text-to-sql`, `editor-schedule`, `editor-query-templates`, `queries-list`, `reviews-queue`, `reviews-queue-bulk`, light + dark) |
| Existing on-page copy (hero, features, supported DBs, license) | SEO meta block (canonical, OG, Twitter, JSON-LD) on every page — [`index.html`](index.html), the eight topic pages and the twelve docs chapters |
| Homepage meta description + the eight topic pages' own descriptions + [`docs/`](../docs/) chapter list | [`llms.txt`](llms.txt) — llmstxt.org index for LLM agents. The `>` summary blockquote is the text LLM crawlers quote — change it only when the pitch changes, and never reword it incidentally. `## Product` carries one line per topic page (the homepage `#docs` grid it used to mirror was deleted by [#789](https://github.com/bablsoft/accessflow/issues/789)), `## Docs` the on-site chapters plus `/ai-agents/`, `## Engineering reference` the raw-markdown URLs. `/#install` and `/#questions` under `## Optional` depend on those two ids staying alive on `/`. Update in the same change set as the pitch, supported-DB list, docs chapters, or any new page |

---

## File layout

```
website/
├── index.html       # Landing page — a hub of teasers linking to the topic pages
├── styles.css       # Ink + cobalt theme, dark-first — Space Grotesk display, Geist body, Geist Mono code; every colour token defined once with light-dark()
├── app.js           # Vanilla JS: install tabs, copy buttons, how-it-works stepper, theme toggle, AI chat bubble injection
├── motion.js        # Motion layer — scroll reveals, hero-shot tilt, card glow, reading progress (see "Design system & motion")
├── vendor/          # Vendored third-party JS — motion-<version>.min.js (motion.dev, MIT)
├── favicon.svg      # Brand mark — same shape as frontend/public/favicon.svg, in the site's cobalt (the app still uses its own green)
├── favicon.ico      # 32+16 px raster fallback — browsers and crawlers request it unprompted
├── apple-touch-icon.png # 180 px, from logo.png — iOS ignores an SVG touch icon
├── og-image.png     # 1200×630 social-share image (Open Graph / Twitter Card)
├── robots.txt       # Crawler directives + sitemap pointer
├── sitemap.xml      # XML sitemap (homepage + topic pages + docs pages)
├── version.json     # Release manifest — latest stable version + changelog anchor; polled daily by self-hosted installs (#836)
├── llms.txt         # llms.txt (llmstxt.org) — curated product overview + doc links for LLM agents
├── _headers         # Cloudflare asset headers — Cache-Control + security headers (see SEO)
├── .assetsignore    # Files in this folder that must NOT be published
├── wrangler.jsonc   # Cloudflare Workers static-assets deploy config
├── googlef4908e4bf779aae8.html  # Google Search Console site-verification token
├── db-icons/        # Connector logos, copied from connectors/<id>/logo.svg
├── ai-agents/       # Topic page — governed database access for AI agents
├── security/        # Topic page — credential storage, auth, audit (AF-783)
├── connectors/      # Topic page — the engine catalog, per-engine reference (AF-784)
│   └── <engine>/    # 18 leaf pages, one per connector manifest — postgresql, mysql,
│                    #   mariadb, oracle, mssql, clickhouse, snowflake, bigquery,
│                    #   databricks, mongodb, couchbase, redis, dynamodb, cassandra,
│                    #   scylladb, elasticsearch, opensearch, neo4j
├── use-cases/       # Topic page — the seven persona use cases and their mocks (AF-785)
├── roadmap/         # Topic page — available-now grid, milestone context, planned band (AF-786)
├── changelog/       # Topic page — one anchored section per stable release, newest first (#836)
├── features/        # Topic hub — all 12 capabilities, grouped by governance area (AF-787)
│   ├── database-access-governance/  # Deep dive — proxy, AI, review, grouping, lifecycle (AF-788)
│   ├── api-access-governance/       # Deep dive — connectors, catalog, masking (AF-788)
│   └── deployment-governance/       # Deep dive — pipelines, gate, freeze windows (AF-788)
├── compare/         # Competitor comparisons — hub + four sourced, dated pages (see "The comparison pages")
│   ├── accessflow-vs-bytebase/
│   ├── accessflow-vs-hoop-dev/
│   ├── open-source-strongdm-alternative/
│   └── open-source-teleport-database-access-alternative/
├── docs/            # Public user documentation — one page per chapter
│   ├── index.html   #   hub: read-this-first, chapter index, legacy-anchor forwarder
│   ├── install/     #   Docker Compose / Helm / from source + first-run setup
│   ├── guides/      #   Task-oriented setup manuals (AF-773) — hub + 13 guides:
│   │                #   first-query, datasource, notifications, team, sso,
│   │                #   temporary-access, ai-analysis, ai-agents, api-governance,
│   │                #   deployment-approval, schema-changes, terraform,
│   │                #   help-assistant (#908)
│   ├── configuration/  # users-roles, datasources, connectors, review-workflows,
│   │                   # ai, auth, notifications, audit-compliance
│   ├── workflows/   #   end-user: submit, track, review, approve
│   ├── iac/         #   Terraform / OpenTofu provider + CI Actions
│   └── integrations/ #  every way in, what AccessFlow is not, complete engine / sign-in / AI lists
├── images/
│   └── docs/        # Lossless WebP screenshots of SPA pages, light + dark per screen
├── videos/          # Homepage walkthrough: H.264 MP4, WebP poster, WebVTT captions
└── README.md        # this file
```

`assets.directory` in `wrangler.jsonc` is `"."`, so **everything in this folder is served
publicly unless listed in `.assetsignore`.** `README.md` and `wrangler.jsonc` are excluded
there; add any future maintainer-only file to that list when you create it.

The marketing site at the root targets visitors evaluating AccessFlow. The `docs/` pages
target operators and admins who need step-by-step instructions for running and configuring
a deployment. Everything reuses `styles.css` and `app.js`.

### The docs are one page per chapter

They used to be a single 17,000-word `docs/index.html`. Google ranks URLs, not fragments, so
that one page could only ever compete for one query — and AI engines citing a source cite a
URL. Each chapter is now its own indexable page, with the cross-chapter sidebar built into
every file.

Since [#773](https://github.com/bablsoft/accessflow/issues/773) the sidebar carries three groups
rather than one flat list — **Documentation** (overview and install), **Guides** (the hub and the
ten task-oriented manuals), and **Reference** (the eight configuration chapters, end-user
workflows and IaC). Every page still links every other page, which is what
`websiteDocs.test.ts` enforces; the groups only decide how that list reads.

**Two rules when editing them:**

1. **Every in-app deep link is a contract.** `frontend/src/config/docs.ts` maps each anchor
   to the chapter that owns it, and `frontend/src/config/__tests__/docs.test.ts` fails if an
   anchor is missing from the chapter that claims it. Moving a section between chapters means
   updating that map in the same commit.
2. **`app.js` holds a PERMANENT legacy-anchor forwarder.** AccessFlow is self-hosted, so every
   already-released frontend links to the old `/docs/#cfg-<x>` form forever; those installs
   never update. `LEGACY_DOCS_ANCHORS` forwards all 56 anchors to their owning chapter, and
   the test asserts it agrees with `docs.ts`. Never delete it as "migration cruft".

Because there is no build step, the nav, `<head>`, and footer are duplicated across the
chapter files — a nav change is a whole-site edit (~170 KB of duplicated shell). That is the
deliberate trade for keeping this folder buildless.

Nothing can remove that edit cost without a build step, but the *risk* it creates — editing
every page but one — is guarded.
[`frontend/src/config/__tests__/websitePages.test.ts`](../frontend/src/config/__tests__/websitePages.test.ts)
runs over **every** page, `index.html` and `ai-agents/` included, and fails CI unless each
shares a byte-identical nav (normalized for the active-link markers, which are asserted
separately) and footer, carries a self-referencing canonical with a matching `og:url`, keeps
one `<h1>` with no skipped levels, holds its description under 160 characters, has no
duplicate ids, no dead fragments and no unresolvable internal links, ships every asset it
references, declares no retired `FAQPage`/`HowTo` schema, and agrees with `sitemap.xml` in
both directions.
[`websiteDocs.test.ts`](../frontend/src/config/__tests__/websiteDocs.test.ts) keeps only what
is meaningless outside `docs/`: every chapter linked from every chapter sidebar, and
cross-chapter links resolving.

So: editing every one of them is on you; forgetting one is on CI.

### The header nav is six page links

Since [#791](https://github.com/bablsoft/accessflow/issues/791) the header nav is **six real
page links** — `/features/`, `/connectors/`, `/use-cases/`, `/security/`, `/roadmap/`, `/docs/`
— not homepage fragments, so each one is a URL a crawler can follow and rank. `How it works`
and `Questions` moved to the footer.

There is deliberately **no dropdown**. Six items do not need one, and the version worth having
opens on click — which means new behaviour in `app.js` (click-outside, Escape, roving focus,
`aria-expanded`) shipped to every page on the site, on a site whose CSP forbids inline script and which
has no build step to tree-shake it. The `/features/` sidebar is the discoverability affordance
instead, and unlike a click-driven menu it is plain markup a crawler already sees.

**Install access is breakpoint-sensitive — read the collapse ladder before touching either
half.** `styles.css` hides `.nav-right`'s ghost CTA below 1280px, the GitHub chip below 1140px
and the primary CTA below 520px, and folds `.nav-links` into the hamburger below 1024px. So on
a phone the mobile panel *is* the header nav, which is why it carries its own `Quick start`
entry to `/#install` below the divider, alongside the theme toggle. Removing that entry without
un-hiding a `.nav-right` CTA leaves phones with no route to the install command from the header
at all; `websitePages.test.ts` fails if it goes missing.

Each page marks its own nav item with `aria-current="page"` and `nav-link-active`, resolved by
**longest URL prefix**, so the three `/features/*` spokes light up `Features` and every
`/docs/**` chapter lights up `Docs`. `/` and `/ai-agents/` are not nav items and mark nothing.

No frameworks, no bundlers, no CDN runtime — **the only thing fetched from a third-party
origin at runtime is the AI chat bubble below**, from `chat.accessflow.io`, and it is loaded
after `DOMContentLoaded` so it never sits on the critical path.

### The AI chat bubble

Every page carries a floating chat bubble (bottom-right) backed by a **Cloudflare AI Search**
instance that has been fed the sitemap plus the design docs, exposed on the custom domain
`https://chat.accessflow.io`. It is Cloudflare's own
[`<chat-bubble-snippet>`](https://github.com/cloudflare/ai-search-snippet) web component —
nothing in this repo renders a chat UI.

It is **injected by `initChatBubble()` in `app.js`, not authored into the markup**, for the
same reason the nav has no dropdown: the site has no build step, every page hand-copies its
`<head>` and footer, and `websitePages.test.ts` pins the footer byte-identical across all of
them. One function holds the version pin (`/assets/v<x.y.z>/search-snippet.chat.es.js` — the
unversioned root path the upstream README shows answers 401 on the custom domain), the
`api-url`, `hide-branding="true"`, the placeholder and the `translations` copy. The element's
`theme` attribute mirrors the resolved site theme and the toggle keeps it in sync.

The colours are not the widget's. The component renders in a shadow DOM and only reads its
own `--search-snippet-*` / `--chat-bubble-*` custom properties, so the
`chat-bubble-snippet { … }` block in `styles.css` maps every one of them onto the site tokens
(`--accent`, `--bg-1`, `--fg`, `--sans`, `--radius-lg`, …). That block is the whole bridge:
because the values are `var()` references they re-resolve on the theme toggle for free, and it
overrides the widget's built-in dark palette outright — which matters, since the widget only
ever applies that palette from the OS `prefers-color-scheme`, never from its `theme`
attribute. Restyle the site and the bubble follows; restyle the bubble in that block only.

The conversation survives navigation. The widget keeps its messages in memory only, and this
is a multi-page site — every link, including the docs citations the assistant itself emits,
would otherwise wipe the chat and close the window. So `app.js` snapshots the messages and the
open/closed state into **`sessionStorage`** (`accessflow.chat`) on `pagehide` and after each
reply, and restores them once the element is defined on the next page. Per tab, gone when the
tab closes, never sent anywhere. The restore leans on three members v0.0.43 does not document
— `toggleChat()`, `isExpanded` and `chatView.setMessages()` — behind guards that degrade to a
fresh chat, never to a broken page.

Visitor privacy, stated plainly: **a question typed into the bubble is sent to Cloudflare AI
Search** (the streamed `POST /snippet-chat-completions` on `chat.accessflow.io`) and answered
from the indexed docs. Nothing else leaves the page — the widget fetches no images or fonts,
and its "Powered by" footer is hidden.

To bump the widget, change the `/assets/vX.Y.Z/` segment of `CHAT_SCRIPT` in `app.js`,
`curl -I` the new URL to confirm the custom domain serves it (the `@cloudflare/ai-search-snippet`
npm version is the one to look for), and run the frontend website tests:
`websiteCsp.test.ts` checks that the origin `app.js` loads from and posts to is the one the
CSP in `_headers` allows, that the path is version-pinned, that branding stays hidden and that
the `styles.css` token bridge is still there. Then check the one thing no test can: open a
chat, ask something, click a citation link in the answer, and confirm the window reopens with
the same turns — that is the undocumented-member restore above, and a rename upstream turns
it silently into a fresh chat.

Geist, Geist Mono and Space Grotesk (all SIL OFL 1.1) are vendored in `fonts/` rather than loaded from Google
Fonts, which removes two DNS+TLS handshakes from the critical path before first paint and
lets the CSP stay `default-src 'self'`. All three are *variable* fonts, so one file covers the
whole weight range — hence six files, not one per weight:

| File | Subset |
|---|---|
| `geist-latin.woff2`, `geist-latin-ext.woff2` | Geist, weights 300–700 |
| `geist-mono-latin.woff2`, `geist-mono-latin-ext.woff2` | Geist Mono, weights 400–600 |
| `space-grotesk-latin.woff2`, `space-grotesk-latin-ext.woff2` | Space Grotesk (display face, h1–h3), weights 300–700 — from `@fontsource-variable/space-grotesk` 5.3.1 |

Cyrillic, Vietnamese, and symbol subsets are deliberately not shipped (this site is
English-only). `@font-face` rules with matching `unicode-range` values live at the top of
`styles.css`; every page preloads `geist-latin.woff2` and `space-grotesk-latin.woff2`, and only those. To
refresh or add a subset, pull the CSS from `fonts.googleapis.com/css2?family=Geist:...`
with a modern browser User-Agent, and download the `.woff2` URLs it returns.

### Design system & motion

`styles.css` opens with the token block — the one place colours, radii, the type scale and
layer order are defined. Every colour is written once as `light-dark(<light>, <dark>)`;
`color-scheme` (set from `<html data-theme>` by the toggle, else the OS preference) picks
the side, so there is no second light-theme block to keep in step. Cobalt (`--accent`,
`--accent-solid` for filled buttons) is the brand colour, cyan (`--accent-2`) appears only
in the headline / glow gradient, and green (`--ok`) means *approved / passed* and nothing
else. Do not write a colour literal in a rule — add or reuse a token.

Motion comes in two layers, and both are progressive enhancement:

- **CSS** owns everything above the fold — the hero entrance, the logo marquee, the stepper
  progress bar — under `@media (prefers-reduced-motion: no-preference)`, so nothing is ever
  hidden waiting on a script.
- **`motion.js`** adds what CSS cannot: scroll reveals (only for blocks below the fold at
  load), the hero screenshot settling flat on scroll, the cursor-follow card glow, the
  reading-progress bar on docs-layout pages, count-up figures, and the ease-in of a stepper
  or install pane (`app.js` dispatches `accessflow:pane`). It selects by the classes the
  pages already use, so no page carries motion-specific markup, and it exits immediately
  under `prefers-reduced-motion` or when the library is missing.

It is built on [Motion](https://motion.dev) (MIT), **vendored** because the CSP allows no
CDN: `vendor/motion-15.0.2.min.js` is `dist/motion.js` from the `motion@15.0.2` npm tarball,
unmodified (SHA-256 `e336d2b1d398ebd0255fe3ec26eb2fceac9bae15bd3dd4b9193801e1bd2145a3`). To
upgrade: `npm pack motion@<version>`, copy `package/dist/motion.js` to
`vendor/motion-<version>.min.js`, delete the old file, update the `<script>` tag on every
page in one mechanical edit, and record the new hash here.

---

## SEO

Every HTML page ships a full SEO meta block — canonical URL, Open Graph, Twitter Card,
`theme-color`, and a JSON-LD `@graph`. The page-specific node is `WebPage` on the homepage;
`TechArticle` on each docs chapter, on `/security/`, on `/ai-agents/` and on the three
`/features/` spokes; `CollectionPage` + `ItemList` on the `/connectors/`, `/use-cases/`, `/features/` and
`/compare/` catalog pages; plain `WebPage` on `/roadmap/`, `/changelog/` and the four
`/compare/` comparison pages (they are not tutorials). Every page except the homepage
also carries a `BreadcrumbList`.

**Every graph is self-contained.** `Organization`, `SoftwareApplication` and `WebSite` are
repeated on every page — in full on the homepage, as a minimal typed stub (`@type` + `@id` +
`name` + `url`) elsewhere. They used to be defined only on the homepage and referenced as bare
`{"@id": ".../#software"}` stubs, which resolved to a typeless nothing on the other 21 pages:
schema consumers parse per-document, and cross-document `@id` merging is not guaranteed. The
guard in [`websitePages.test.ts`](../frontend/src/config/__tests__/websitePages.test.ts) fails
on any `@id` reference a page cannot resolve within itself.

**The organization entity is anchored on `accessflow.io`, never on GitHub.** `@id` is
`https://accessflow.io/#org` and `url` is `https://accessflow.io/`; the GitHub org and repo
live in `sameAs`. "AccessFlow" is also an Alcor IGA product and an accessiBe product, so the
publishing entity has to bind to the domain being ranked or it competes with two incumbents
for its own name. `logo` must be raster (`logo.png`, 512×512, rasterized from `favicon.svg`) —
Google's logo guidelines reject SVG, so the earlier `favicon.svg` was silently ineligible.
Both facts are tested.

**Both entities carry an `alternateName` that names the other.** The domain has history:
until late 2024 `accessflow.io` hosted an unrelated "on-demand access management" waitlist
site, and some indexes still show that title. Anchoring alone does not tell a knowledge graph
*which* AccessFlow this is, so `Organization` says `bablsoft (maker of AccessFlow)`,
`SoftwareApplication` says `AccessFlow by bablsoft` / `bablsoft AccessFlow` and points its own
`sameAs` at the repo, and the homepage adds a `screenshot`. Every page carries the pair — also
tested. Add real profiles to `sameAs` when they exist; never invent one. The one social
profile so far is the X account, `https://x.com/AccessFlowIO` — it sits in the
`Organization` `sameAs` on every page and is the single icon in the footer bar
(`.footer-social`, between the copyright and the version status). A second network goes in
both places: another `<a>` inside `.footer-social` on all 59 footers (the byte-identical footer
guard means one mechanical edit), and another `sameAs` entry on the `Organization` block only —
the `SoftwareApplication` entity keeps pointing at the repo. A shared footer link is a
site-wide mechanical edit, so it bumps no page dates.

`BreadcrumbList` depth follows URL depth: two levels for a
top-level page, three for anything nested — the eleven `docs/` chapters
(AccessFlow → Documentation → the chapter), the three `/features/` spokes
(AccessFlow → Features → the spoke) and the four `/compare/` pages
(AccessFlow → Compare → the comparison).

**Every `BreadcrumbList` has a visible counterpart.** The trail renders as
`<nav class="breadcrumb">` at the top of `<header class="docs-hero">`, and the page node
carries `"breadcrumb": {"@id": "…#breadcrumb"}` so the list is attached to the graph rather
than floating in it. Google expects breadcrumb markup to describe a trail the reader can
actually see; it also gives every deep page a real link back up its own hierarchy. The
visible trail, its link targets and the JSON-LD are asserted to match item for item, so the
two cannot drift. Breadcrumb links are deliberately excluded from the `.docs-hero a` /
`.docs-content a` prose link style — they are chrome, not prose.

`datePublished` is each page's own first-commit date and is guarded: it must be a real ISO
date, never before the project's first commit (2026-04-30), never after `dateModified`. It sat
at a `2026-04-01` placeholder on 13 pages until the guard was added.

### The per-engine connector pages

`/connectors/<engine>/` is one page per entry in the repo-root [`connectors/`](../connectors/)
catalog — eighteen of them, and the set is **1:1 with the manifests**. Adding a connector to the
catalog without adding its page (or vice versa) breaks the sitemap-parity and llms.txt guards, which
is the intended coupling: the catalog is the source of truth for which engines exist.

The slug is the manifest id verbatim, including `mssql` rather than `sql-server`. That trades a
slightly better keyword slug for a mechanical invariant a test can check, which is the right trade
when the page title and `h1` already carry the full product name.

**These pages exist because each engine genuinely differs**, and they must keep earning that. The
shared pipeline — parse, risk-score, route, approve, execute, audit — is deliberately *not* restated
on eighteen pages; each links to
[`/features/database-access-governance/`](features/database-access-governance/) for it and spends
its own words on what is specific: the database driver or AccessFlow engine it loads, the query forms it parses, the
constructs it refuses, the exact shape of the row-security rewrite and where that rewrite fails
closed, and its dry-run behaviour. Every page carries a worked example showing a real statement
before and after the rewrite.

When you add or edit one, check the numbers rather than trusting the prose: at the time of writing
each page is **79–100% unique at sentence level** against the other seventeen, 611–905 words. An
earlier draft of the five relational pages sat at 34–50% unique because they restated the shared
mechanics — that is the failure mode this tier is prone to, and the fix was to cut the restatement
and link out, not to add words. `scylladb` and `opensearch` are the other trap: they share an AccessFlow
engine with `cassandra` and `elasticsearch`, so they are written to answer "is it the same?" directly
rather than to paraphrase their sibling.

### The comparison pages

`/compare/` is a hub plus four pages — `accessflow-vs-bytebase`, `accessflow-vs-hoop-dev`,
`open-source-strongdm-alternative`, `open-source-teleport-database-access-alternative` — that
compete for the "X vs Y" and "open-source X alternative" queries. They are trust pages, not ads,
and `websitePages.test.ts` pins the editorial rules under `describe('comparison pages')`:

- **Every claim about another product is verifiable from that vendor's public documentation**
  on the day the page was checked. Each page ends with `<section id="sources">` listing the
  URLs relied on and a `<time datetime>` for the check date, which must equal the page's
  `dateModified` and `<lastmod>` — re-checking the sources *is* a content change. Competitor
  links carry `rel="nofollow noopener"`.
- **A cell we could not verify says `Not documented`, never `No`.** The AccessFlow column is
  written from the repo (`README.md`, `docs/`, `website/features/**`, `website/connectors/**`,
  `website/security/`, `website/docs/integrations/`) and may say `No` where that is the truth:
  no wire protocol, no SSH/Kubernetes access, no session recording, no migration lifecycle.
- **Each page has a "Where <competitor> is the better fit" section** with at least three
  concrete cases, and an AccessFlow counterpart. A page that only flatters AccessFlow fails.
- **≥ 900 words of narrative per comparison, ≥ 400 on the hub**, counted with the sidebar,
  the matrix, the disclaimer and the sources stripped out; and no two comparisons may share
  more than 20% of their sentences — the matrix may share row labels, the prose may not.
- **`WebPage` on the comparisons, `CollectionPage` + `ItemList` on the hub; never
  `Product`, `Review` or `AggregateRating`** — there are no ratings.
- A shared `docs-callout` disclaimer under every hero: names are their owners' property,
  AccessFlow is not affiliated, and (hub only) this AccessFlow is unrelated to Alcor's
  AccessFlow for ServiceNow. No competitor logos — the CSP is `img-src 'self'` anyway.

Every non-descriptive matrix cell opens with a status mark the assembler derives from the cell text — green check (included), amber half-circle (with caveats or in a paid edition), red cross (not available), grey question mark (Not documented) — and the two "better fit" lists use check bullets (`ul.compare-fit`). A competitor cell that reads "Not documented" can only ever carry the grey mark, which the test pins.

The matrix uses `table.docs-table.compare-table`; the modifier exists because the default
`.docs-table` non-first column is an 80px centred accent-mono tick column, which would wrap
"Not documented" and colour it like a "yes". The pages reach the 10-inbound-links floor
through the **Compare** footer column, which is the only way a five-page family can — that
column is a mechanical chrome edit and never moves another page's dates. `/compare/` is
excluded from the help corpus (`EXCLUDED_PREFIXES` in `build-help-corpus.mjs`): claims about
other vendors are not documentation the in-app assistant should restate.

### Regenerating og-image.png

`og:image` / `twitter:image` is `og-image.png` (1200×630, PNG, ~72 KB). **It is a
hand-built card, not a screenshot of the site, so nothing regenerates it automatically —
it will silently go stale.** It sat at "v1.0 · Open-source SQL proxy" long after the
product covered NoSQL, warehouses and API governance. Re-cut it whenever the version
badge, the hero headline, or the supported-engine list changes.

Build a throwaway `_og-template.html` in this folder (dark `#080A11` background with the two
hero glows, `/styles.css` linked for the fonts and tokens, the wordmark + version pill + hero headline +
subtitle + a single non-wrapping row of connector chips), serve the folder so `/fonts/`
resolves, then:

```bash
python3 -m http.server 4173 &
"/Applications/Google Chrome.app/Contents/MacOS/Google Chrome" \
  --headless --disable-gpu --hide-scrollbars --force-device-scale-factor=1 \
  --window-size=1200,630 --screenshot=/tmp/og-raw.png \
  http://localhost:4173/_og-template.html
pngquant --quality=90-100 --speed 1 --force --output og-image.png /tmp/og-raw.png
rm _og-template.html
```

`pngquant` roughly halves the file at an RMSE of ~0.25 (imperceptible on flat design art)
and keeps it PNG — do not switch the card to WebP or JPEG, since social crawlers are least
surprising with PNG and JPEG rings around the headline text. Keep the output exactly
1200×630: the `og:image:width` / `og:image:height` meta tags assert those numbers.

All canonical / `og:url` values are hard-coded to `https://accessflow.io` — if
the deployed origin ever changes, search every HTML file plus `sitemap.xml`,
`robots.txt`, `llms.txt` and `.well-known/security.txt` and update in lockstep —
along with `frontend/src/config/docs.ts` and the tests that assert those literals.

### Provenance strip

The `#provenance` section above the footer is the site's E-E-A-T Trust signal: it answers
"who builds this and can we trust it" with facts a prospect can check, each linked to the
GitHub page that proves it.

**The counts are deliberately floors — keep them that way.** `900+ commits` and
`20+ tagged releases` stay true as the repo grows, so they cannot rot into a false claim
the way a hardcoded exact number would. Raise a floor only when it is comfortably passed.

`20+` counts **GA releases only** — at the time of writing 22 of the 36 `v*` tags were
pre-releases (`-beta.N`, `-rc.N`). Do not quote the raw tag count; it overstates by ~60%:

```bash
git tag --list 'v*' | grep -v '\-' | wc -l   # GA releases
```

No personal names are published here by choice. If that changes, an `About` with a named
maintainer is the strongest version of this signal — security reviewers look for a human.

### security.txt

`.well-known/security.txt` (RFC 9116) points researchers at GitHub private vulnerability
reporting.

Cloudflare Workers assets **does** upload dot-directories — verified in production, the file
returns 200 with `content-type: text/plain`. No workaround needed.

### Renewing it

`Expires` is mandatory under RFC 9116, and once that date passes the file is *invalid*, not
merely old: it keeps serving 200 while scanners and researcher tooling treat it as unusable.
That failure is completely silent, which makes an expired security.txt a worse signal than
none at all.

Nothing here renews it automatically, so
[`frontend/src/config/__tests__/websiteSecurityTxt.test.ts`](../frontend/src/config/__tests__/websiteSecurityTxt.test.ts)
is the alarm:

| Time to expiry | Behaviour |
|---|---|
| > 90 days | passes silently |
| 90 → 30 days | passes, prints a renewal warning in CI output |
| < 30 days | **fails CI** with the file path and what to change |
| expired | **fails CI**, reporting how many days ago |
| set > 1 year out | **fails CI** — RFC 9116 §2.5.5 recommends under a year, and this blocks "fixing" it by setting a date in 2099 |

To renew: set `Expires` to one year from today **and** confirm the `Contact` URL still
accepts reports — the date is a claim that the contact information is current, so bumping it
without checking is the thing this guard exists to discourage.

**Residual gap:** the guard only fires when CI runs. That is often enough for an active
repo, but if development goes quiet for months the date could pass unnoticed. A scheduled
workflow that opens an issue would close that gap; the repo has no cron workflows today, so
this was left as a deliberate trade rather than new machinery.

`robots.txt` allows all crawlers and points to `sitemap.xml`. `sitemap.xml` lists every
HTML page — the homepage, each topic page, the docs hub, and one entry per docs chapter — so
a new page of any kind needs a new `<url>` block. `websitePages.test.ts` checks that mapping
in both directions, so a page without an entry (or an entry without a page) fails CI.

`<priority>` is pinned per URL by the same test, because a flat sitemap is the one SEO
regression nothing on the page would show you. The tiers: `/` alone at 1.0; the three hubs a
visitor starts from (`/features/`, `/ai-agents/`, `/docs/`) at 0.9; the six topic pages, plus
`/docs/install/` and `/docs/workflows/` — the two chapters every reader opens — at 0.8, joined
by the `/docs/guides/` hub, which is an entry point a visitor browses rather than a leaf they
arrive at; the remaining ten chapters, the eight under `/docs/configuration/`, `/docs/iac/` and
`/docs/integrations/`, at 0.7 alongside the thirteen individual guides, since each answers a question only some deployments
ask; `/roadmap/` and `/changelog/` at 0.6, since they report
status rather than competing for a query. A new page fails CI until someone picks its tier in
`SITEMAP_PRIORITY`.

Meta descriptions must stay **≤ 160 rendered characters** — past that Google truncates the
tag and usually substitutes its own snippet. Whenever you edit content, bump all three
published dates together — `<lastmod>` in `sitemap.xml`, `dateModified` in the page's
JSON-LD, and on a docs chapter the visible `<time datetime>` — because all three are
hand-maintained in a folder with no build step. `websitePages.test.ts` fails when they
disagree, but nothing can tell you an agreed date is stale. **"Content" is the operative
word:** a site-wide mechanical edit that changes nothing a reader came for — the footer
`vX.Y generally available` status, the hero version badge, a shared nav or footer link, head
boilerplate such as icon links or JSON-LD entity fields — does *not* move the dates. The v2.6
release prep moved all 53 `<lastmod>` values to one day (`729c8c67`); when every URL's
`lastmod` changes together on every release, Google stops trusting the field for the pages
whose content really did change. Do not add `HowTo` schema
(deprecated 2023) or `FAQPage` (Google retired FAQ rich results for all sites in May 2026).

### Response headers

Cloudflare's default for static assets is `Cache-Control: public, max-age=0,
must-revalidate` on *everything*, which makes repeat visitors revalidate every asset on
every navigation. `_headers` overrides that:

| Path | Cache-Control | Why |
|---|---|---|
| `/db-icons/*`, `/favicon.svg`, `/favicon.ico`, `/apple-touch-icon.png`, `/logo.png` | 1 year, `immutable` | Vendor logos, the favicon and its raster fallbacks, and the raster Organization logo for JSON-LD — effectively static |
| `/fonts/*`, `/vendor/*` | 1 year, `immutable` | Subsetted Geist and Space Grotesk woff2 (content-stable; the two `-latin.woff2` files a page needs first are preloaded) and the version-named Motion build — a new version is a new filename |
| `/videos/*` | 7 days | The homepage walkthrough, its poster and captions, replaced **under the same filenames** |
| `/images/*`, `/og-image.png` | 7 days | Screenshots are regenerated **under the same filenames** at release time, so `immutable` would strand viewers on a stale image |
| `/version.json` | 1 hour, `must-revalidate` | The release manifest self-hosted installs poll for the update hint — edited in place at release time, so it gets the same short window as `/styles.css` and `/app.js` |
| `/styles.css`, `/app.js`, `/motion.js` | 1 hour, `must-revalidate` | Unhashed filenames; any site edit changes them in place |

`_headers` also sets HSTS, `X-Content-Type-Options`, `X-Frame-Options`, `Referrer-Policy`,
`Permissions-Policy`, and a `Content-Security-Policy` on `/*`. The file is parsed as config
by the assets runtime and is never served — **do not add it to `.assetsignore`**, which
would stop it uploading and silently disable every rule.

### The walkthrough video

The homepage section `#video` plays `videos/accessflow-walkthrough.mp4`, hosted here rather than
embedded from YouTube so that no visitor's browser contacts Google. Cloudflare's static assets
answer a `Range` request with a `200` and the whole file. Chrome and Firefox cannot skip ahead in a
video served like that, and Apple requires byte ranges for media on iOS, so `initWalkthrough()` in `app.js` downloads the
file on the first click and plays it from a `blob:` URL, which is why the CSP has
`media-src 'self' blob:`. Nothing is downloaded before the click except the poster.

When you replace the video, replace the captions with it, and update the length in `index.html` and
`app.js`, and the `VideoObject` in the JSON-LD (`duration`, `uploadDate`, `transcript`).
Keep the MP4 small (6 MB now): the visitor waits for the full download, and Cloudflare refuses
an asset over 25 MiB. `websiteVideo.test.ts` checks these.

### Third parties in the CSP

The site talks to exactly **three** third-party origins. Two are Cloudflare Web Analytics:
`https://static.cloudflareinsights.com` in `script-src` and `https://cloudflareinsights.com`
in `connect-src`. The third is the AI chat bubble's Cloudflare AI Search instance,
`https://chat.accessflow.io`, in `script-src` (the version-pinned component bundle) and
`connect-src` (the streamed chat completions) — see "The AI chat bubble" above. Everything
else — fonts, images, styles — is first-party, which is why `default-src` is `'self'`.

Web Analytics is enabled in the Cloudflare dashboard with **automatic injection**: the beacon
`<script src>` is added at the edge and appears in no file in this repo. It is also only
injected for requests carrying a browser `Accept` header, so a plain `curl` of any page shows
no trace of it and looks byte-identical to the source here. That combination hid a real bug —
`script-src` did not list the origin, so the browser blocked the beacon on every page load and
Web Analytics had never once received a hit. `curl` of the beacon URL returns 200; the same
URL inside the page recorded as a blocked request.

If you ever disable Web Analytics, remove both origins from `_headers` and from the `ALLOWED`
list in [`websiteCsp.test.ts`](../frontend/src/config/__tests__/websiteCsp.test.ts) — which
pins the permitted origin list precisely so a third party cannot drift in unnoticed the way
this one drifted out. Removing the chat bubble is the same edit plus deleting
`initChatBubble()` from `app.js` and the `chat-bubble-snippet` block from `styles.css`; the
`website chat bubble` tests in that file will point at whichever half was forgotten.

### Regenerating the CSP script hash

`script-src` carries a `sha256-` hash of the inline theme-bootstrap script (the one that
reads `localStorage` before first paint so the page doesn't flash the wrong theme). It is
byte-identical across every page, so one hash covers them all. Editing that script by even
one character invalidates the hash, and the browser then silently blocks it.

**You do not have to remember this.**
[`frontend/src/config/__tests__/websiteCsp.test.ts`](../frontend/src/config/__tests__/websiteCsp.test.ts)
hashes every inline script in this folder and fails if `_headers` does not allow it — so
CI catches the drift even though `website/` has no build step or test runner of its own.
The failure message prints the replacement hash; paste it into the
`Content-Security-Policy` line in `_headers`.

That test also asserts the policy never regains `'unsafe-inline'` / `'unsafe-eval'` on
`script-src` and never reintroduces a third-party font origin.

`<script type=\"application/ld+json\">` blocks need no hash — browsers never execute
non-JavaScript MIME types, so `script-src` does not apply to them.

#### Why style-src keeps 'unsafe-inline'

3 inline `style=""` attributes remain site-wide, all on `/ai-agents/` (the homepage's 33 moved
into `styles.css` classes with the redesign; earlier the single-declaration colour and
`margin-left` ones were replaced by the `.t-*` / `.ml-auto` utilities, and the sidebar-less
prose column by `.wrap-narrow`).
`websitePages.test.ts` pins that number and ratchets it down — it is the one place to read it. Dropping the
directive is **all-or-nothing** — one leftover inline style and it has to stay — so the
partial cleanup bought readability, not a tighter policy. The motion layer does not depend on
it: `motion.js` and the Motion library set styles through the CSSOM, which `style-src` does
not govern.

Leaving it is a considered call, not an oversight. CSS injection needs an injection vector,
and this site has no forms, no query-param rendering, no user content and no CMS: it is
static HTML served from git. Anyone able to inject markup here already has repo or deploy
access, at which point CSP is not the control that matters.

**Revisit if that stops being true** — if the site ever renders user input, a URL parameter,
or third-party content, finish the sweep and tighten to `style-src 'self'`. The other reason
to finish it is cosmetic-but-real: scanners such as Mozilla Observatory dock points for
`'unsafe-inline'`, and this is a security product's own site.

Fonts are self-hosted in `fonts/` precisely so this policy can stay `'self'` — see below.

### Product screenshots

`images/docs/` holds **lossless WebP**, not PNG — pixel-identical to a PNG screenshot but
~70% smaller — 4.5 MB across 106 files. They are written by
[`e2e/screenshots/capture.ts`](../e2e/screenshots/capture.ts), which encodes through `sharp`
because Playwright can only emit PNG/JPEG. **That script is the only writer** — do not add
PNGs alongside, or the two formats will drift and the site will serve stale screenshots.

The script shows an invented company, "Acme Shop", with its own small shop database — the same one
as in the walkthrough video. How to run it, and how to get a released version number into the
corner of the images, is in [`e2e/README.md`](../e2e/README.md) → "Website screenshots". After a
run, **compare each `alt` text and caption with its new image**: numbers and names change with the
seeded data, and nothing tests that they still agree. `node e2e/screenshots/list-alt-texts.mjs` prints
them all, grouped by image.

The directory is named `docs/` for historical reasons; since
[#790](https://github.com/bablsoft/accessflow/issues/790) the marketing pages draw from it too,
one figure each:

| Page | Section | Base name |
|---|---|---|
| `/` | `#proof` | `dashboard` |
| `/features/` | `#database` | `review-plans-create` |
| `/features/database-access-governance/` | `#review` | `routing-policies` |
| `/features/api-access-governance/` | `#connectors` | `api-connectors-list` |
| `/features/deployment-governance/` | `#gate` | `deployment-detail` |
| `/security/` | `#audit` | `audit-log` |
| `/use-cases/` | `#sre` | `access-requests-queue` |

Each screen has a `-light` and `-dark` variant wrapped in a `<picture>`, referenced by
root-absolute path so the same markup works from any directory depth:

```html
<figure class="docs-figure">
  <picture>
    <source srcset="/images/docs/foo-light.webp" media="(prefers-color-scheme: light)" />
    <img src="/images/docs/foo-dark.webp" alt="…" loading="lazy" width="1440" height="900" />
  </picture>
  <figcaption><code>/route</code> — what the reader is looking at.</figcaption>
</figure>
```

`prefers-color-scheme` covers the default case; the site's own theme toggle is handled by
`swapDocsImages()` in `app.js`. That function must rewrite **both** the `<source srcset>`
and the `<img src>` — when a `<source>` media query matches, it wins over `img.src`, so
rewriting `img.src` alone leaves the toggle silently broken for visitors on a light-themed
OS. Keep every image inside a `<picture>` with that exact `-light` / `-dark` naming, or the
swap will not find it.

**Every screen ships both variants.** `capture()` in `capture.ts` writes a `-light` and a
`-dark` file for every target; since [#798](https://github.com/bablsoft/accessflow/issues/798)
there is no per-target opt-out, so there are no light-only figures left on the site.

`swapDocsImages()` runs on page *load*, not only on click, and the default theme is dark, so
if that rule is ever broken an unconditional `-light` → `-dark` rewrite would make the offending
screenshot a 404 for most visitors, not a toggle-only glitch. `hasBothThemeVariants()` in
`app.js` is the runtime safety net for exactly that. It decides once, from the authored
attributes: a `<picture>` whose `<source srcset>` and `<img src>` name **different** files is
claiming a `-light`/`-dark` pair and gets swapped; one that names the **same** file is treated
as light-only and left alone, rendering light on a dark page — visually inconsistent, never
broken. The verdict is cached in `data-theme-pair` because after a swap the two attributes can
legitimately match.

The build-time counterpart is the assertion in
[`websitePages.test.ts`](../frontend/src/config/__tests__/websitePages.test.ts), which fails if
a `<picture>` declares a pair whose other half is not on disk.

---

## Deployment

Live at <https://accessflow.io/>, served as **Cloudflare Workers static assets**
per `wrangler.jsonc` (`assets.directory: "."`, no Worker `main` — pure static). Deploy with
`wrangler deploy` from this folder. The repo's `gh-pages` branch is unrelated and stays
reserved for the Helm chart index.

Because there is no Worker script, `_headers` governs every response header; if a Worker
`main` is ever added, note that Cloudflare does **not** apply `_headers` to Worker-generated
responses — those must set headers in code.

`assets.not_found_handling` is `"404-page"`, so an unknown path serves `404.html` with a 404
status. The default (`"none"`) returns the right status with a **zero-byte body** — no nav, no
branding, no way back. `404.html` reuses the same nav, footer and theme-bootstrap script as
every other page (so the existing CSP hash covers it) and is `noindex, follow` with no
canonical, which is why the helper in
[`websiteHtml.ts`](../frontend/src/config/__tests__/helpers/websiteHtml.ts) excludes it from the
per-page canonical and sitemap-parity guards. It has its own test instead.

Any other static host works too (Netlify, Vercel, S3 + CloudFront — no build command), but
`_headers` and `.assetsignore` are Cloudflare-specific and would need porting.
- **Nginx / Caddy** — serve the directory directly.

Whichever target you pick, the only runtime requirement is a static-file server.
