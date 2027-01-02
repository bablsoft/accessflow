# 11 — Development Guidelines

## Repository Structure

```
accessflow/                         # Monorepo root
├── backend/                        # Java / Spring Boot — a SINGLE Maven module.
│   │                               # Boundaries are enforced by Spring Modulith
│   │                               # package conventions, not by Maven modules.
│   ├── pom.xml
│   ├── docker-compose-dev.yml      # Postgres + Redis + Mailcrab (infra only)
│   └── src/main/java/com/bablsoft/accessflow/{core,proxy,workflow,ai,security,
│       notifications,audit,compliance,dashboard,attestation,apigov,
│       requestgroups,discovery,lifecycle,access,scheduling,mcp,realtime,
│       bootstrap}/
├── engines/                        # Engine plugins — standalone Maven projects
│   └── {mongodb,couchbase,redis,cassandra,elasticsearch,dynamodb,neo4j,
│        snowflake,bigquery,databricks}/
├── connectors/                     # Connector catalog (manifest + logo per engine)
├── help-corpus/                    # Generated help-agent documentation bundle (never hand-edited)
├── frontend/                       # React / Vite / TypeScript
├── e2e/                            # Playwright suite + the three compose stacks
├── terraform-provider/             # Terraform/OpenTofu provider (Go module)
├── charts/accessflow/              # Helm chart
├── ci-templates/                   # Reusable GitLab CI template + examples
├── deploy/                         # Postgres init scripts
├── docs/                           # Markdown documentation (this folder)
├── website/                        # Public marketing site (static, no build step)
├── docker-compose.yml              # Zero-config demo stack (root, not docker/)
├── .github/
│   ├── actions/                    # Composite actions (provision-datasource, run-query)
│   ├── scripts/                    # check-engine-pins.mjs, validate-connectors.mjs,
│   │                                 publish-engine-releases.mjs and build-help-corpus.mjs
│   └── workflows/
│       ├── ci.yml                  # Build + test on every PR (one required check: CI Gate)
│       ├── release.yml             # Manual workflow_dispatch, semver input
│       ├── pages.yml               # Deploys the GitHub Pages site
│       └── release-terraform-provider.yml
└── README.md
```

There is no root `scripts/` or `docker/` directory, and no Maven wrapper — see
**Build Commands** below.

---

## Local Development Setup

### Prerequisites

| Tool | Version | Install |
|------|---------|---------|
| Java JDK | 25 | `sdk install java 25-tem` (SDKMAN) |
| Maven | 3.9+ | `sdk install maven` — there is no `mvnw` wrapper in this repo |
| Node.js | 20 LTS | `nvm install 20` |
| Docker Desktop | Latest | docker.com |

### Steps

```bash
# 1. Clone
git clone https://github.com/accessflow/accessflow.git
cd accessflow

# 2. Start infrastructure only (Postgres + Redis + Mailcrab on :1080)
docker compose -f backend/docker-compose-dev.yml up -d

# 3. Export the required env vars (DB_PASSWORD, ENCRYPTION_KEY, JWT_PRIVATE_KEY, …).
#    There is no secret-generation script — the full reference is docs/09-deployment.md.
#    For a zero-config look at the product instead, `docker compose up` at the repo
#    root boots the whole demo stack with deliberately insecure committed keys.

# 4. Start backend
cd backend
mvn spring-boot:run
# API available at http://localhost:8080

# 5. Start frontend (new terminal)
cd frontend
npm install
npm run dev
# UI available at http://localhost:5173
```

Demo users are not seeded by a script. Seed them declaratively with the `bootstrap`
module (`ACCESSFLOW_BOOTSTRAP_ENABLED=true` plus the `accessflow.bootstrap.*` tree —
see [09-deployment.md](09-deployment.md#bootstrap-configuration)), which is the same
mechanism the e2e stacks use.

---

## Testing Strategy

### Backend

| Layer | Framework | What to Test |
|-------|-----------|-------------|
| Unit | JUnit 5 + Mockito | Service classes, domain logic, state machine transitions, AI prompt building |
| Integration | Spring Boot Test + Testcontainers | Repository queries, proxy engine with real PostgreSQL / MySQL / SQL Server, workflow end-to-end |
| API | RestAssured + Spring Boot Test | All REST endpoints, auth enforcement, permission checks, error responses |
| Security | Custom tests | JWT forgery, permission boundary violations, SQL injection attempts |

**Arch-gated tests.** `DefaultQueryExecutorMssqlIntegrationTest` is `@EnabledIfSystemProperty`-gated on `os.arch` because `mcr.microsoft.com/mssql/server` publishes an amd64-only manifest: it runs on CI's `ubuntu-latest` and is **skipped on Apple Silicon**, where a green local `mvn verify` therefore proves nothing about it. Its class Javadoc carries the `DOCKER_DEFAULT_PLATFORM=linux/amd64` + `-Dos.arch=amd64` incantation for running it under emulation. Check the CI test report shows it *run*, not skipped, before trusting a change to the SQL Server proxy path.

**Scheduling is off for the whole suite.** `backend/src/test/resources/application.properties` sets `accessflow.scheduling.enabled=false`, so [`SchedulingConfiguration`](../backend/src/main/java/com/bablsoft/accessflow/scheduling/internal/SchedulingConfiguration.java) is never registered and no `@Scheduled` job fires. Without it, the ~90 test classes that share one long-lived Spring context would have every job scanning and mutating the one shared Postgres for the length of the run, underneath other tests' assertions ([#765](https://github.com/bablsoft/accessflow/issues/765)). See [05-backend.md → Scheduled jobs and clustering](05-backend.md#scheduled-jobs-and-clustering) for the jobs themselves and the ShedLock split.

Two consequences for a test author. **Never wait for a job to tick** — drive the work yourself. **Prefer driving the service the job delegates to**, not the job bean: `@SchedulerLock` sits on the job's `run()`, so the service path carries no lock and needs no special wiring. `AuditSinkDrainJobIntegrationTest` (calls `AuditSinkDrainService.drainAll`) and `RecurringQueryIntegrationTest` (calls `QueryLifecycleService.executeRecurringOccurrence`) are the pattern.

Only if you must autowire the **job bean** itself, override the `lockProvider` bean with a no-op. `SchedulerLockConfiguration` is deliberately *not* gated, so the advice stays live, and the lock is keyed by job name alone against one Redis shared by the whole run — so invocations of the same job collide *across* test classes, not just within one, and `lockAtLeastFor` turns the next call into a silent no-op that leaves the test asserting stale state. Weigh it against the cost: the override needs a `@TestConfiguration` plus `spring.main.allow-bean-definition-overriding=true`, both context-cache-key components, so it buys the class a private Spring context (see the `maxSize` ceiling in [`backend/pom.xml`](../backend/pom.xml)). [`QueryTimeoutJobIntegrationTest`](../backend/src/test/java/com/bablsoft/accessflow/workflow/internal/scheduled/QueryTimeoutJobIntegrationTest.java) is the only test in the suite that needs it.

**Coverage target:** ≥90% line coverage (≥80% branches) across the single backend module. JaCoCo measures it under `-Pcoverage` and CI posts the figure on the pull request, but the build has no JaCoCo `check` goal — falling below the target does not fail it, so the target is held in review. See CLAUDE.md → Testing for the coverage-parity rule.

```bash
# Run all backend tests
cd backend && mvn verify

# Run with coverage report
cd backend && mvn verify -Pcoverage
# Report: backend/target/site/jacoco/index.html
```

### Frontend

| Layer | Framework | What to Test |
|-------|-----------|-------------|
| Unit | Vitest | Utility functions, store logic, API client helpers |
| Component | React Testing Library | Key components (SqlEditor, ReviewCard, PermissionMatrix) |
| E2E | Playwright (see `e2e/`) | Login flow, submit query, review queue approval flow |
| Accessibility | axe in Playwright (`e2e/tests/a11y.spec.ts`, `a11y-keyboard.spec.ts`), ESLint selectors | The WCAG 2.2 AA rules axe can check, on the main screens in both themes; the main flows with the keyboard alone; no click handler on a plain element without a `role`, no link without `href`, no image without `alt` |

```bash
cd frontend
npm run test          # Vitest unit + component tests
npm run test:coverage # Coverage report
```

### End-to-End (`e2e/`)

Playwright lives at the top-level [`e2e/`](../e2e/) directory — separate from `frontend/`
so the frontend unit-test loop stays fast and the E2E suite can own its own dependencies,
TypeScript config, and docker-compose stack.

`e2e/docker-compose.e2e.yml` brings up Postgres + Redis + the AccessFlow backend
(built from [`backend/Dockerfile`](../backend/Dockerfile)) + the frontend (built from
[`frontend/Dockerfile`](../frontend/Dockerfile)) with healthchecks on every service.
The backend boots with `ACCESSFLOW_BOOTSTRAP_ENABLED=true`, which makes the `bootstrap`
module's reconciler create the deterministic E2E admin on `ApplicationReadyEvent`:

| Setting | Value |
|---------|-------|
| Organization | `E2E Test Org` |
| Email | `e2e@accessflow.test` |
| Password | `E2ePassword!123` |
| Role | `ADMIN` |

Local run:

```bash
cd e2e
npm ci
npx playwright install --with-deps chromium

npm run stack:up       # builds + starts the four services, waits on healthchecks
npm test               # runs the Playwright suite against http://localhost:5173
npm run stack:down     # tears the stack down and drops volumes
```

The published 8080 port is the backend; the published 5173 port is the frontend.
Playwright runs on the host (not inside a container) and the browser talks to both.

`tests/auth.spec.ts` covers the full FE-01 auth flow: login → `/editor` → protected
endpoint returns 200; intentionally corrupt the access token and confirm the response
interceptor transparently refreshes via the HttpOnly cookie; logout clears state and
redirects to `/login`.

**Adding new specs:** drop a new `*.spec.ts` under `e2e/tests/`. The main suite is
split into a `parallel` project (files run concurrently; each spec must isolate
itself with run-unique names) and a `serial` project for specs that mutate
stack-shared state — see [`e2e/README.md`](../e2e/README.md) → "Adding new specs"
for the membership rules. If a spec needs a fresh database, tear down and re-up
the stack.

**Setup-wizard variant stack.** [`e2e/docker-compose.e2e.setup.yml`](../e2e/docker-compose.e2e.setup.yml)
is a second compose file that boots the same images on ports 5174 / 8081 with
`ACCESSFLOW_BOOTSTRAP_ENABLED=false` — no admin pre-seeded. It exists so
[`e2e/tests/auth-setup-wizard.spec.ts`](../e2e/tests/auth-setup-wizard.spec.ts)
can drive the first-run setup wizard (`/setup`) against a backend that actually
reports `setup_required: true`. The stack has no AI configuration either, so
[`e2e/tests/no-ai-lifecycle.spec.ts`](../e2e/tests/no-ai-lifecycle.spec.ts) (#580)
runs there too. Both share a Playwright config
([`e2e/playwright.setup.config.ts`](../e2e/playwright.setup.config.ts)) with
`globalSetup`/`globalTeardown` that manage that stack, so a single command runs
the whole thing:

```bash
cd e2e
npm run test:setup
```

The main suite (`playwright.config.ts`) excludes the setup spec via
`testIgnore`.

**SAML SSO variant stack.** [`e2e/docker-compose.e2e.sso.yml`](../e2e/docker-compose.e2e.sso.yml)
is a third compose file that boots the same images on ports 5175 / 8082 plus
a [`kristophjunge/test-saml-idp`](https://github.com/kristophjunge/docker-test-saml-idp)
SimpleSAMLphp container on 8085. The backend's
`ACCESSFLOW_BOOTSTRAP_SAML_*` env vars point at the mock IdP so the
[`SamlReconciler`](../backend/src/main/java/com/bablsoft/accessflow/bootstrap/internal/reconcile/SamlReconciler.java)
upserts the `saml_config` row on startup and the LoginPage renders the
**Continue with SAML SSO** button. [`e2e/tests/auth-saml-login.spec.ts`](../e2e/tests/auth-saml-login.spec.ts)
drives the full IdP roundtrip (login as `user1@example.com`, JIT-provision,
land on `/editor`) plus the two failure modes (wrong IdP password; direct
visit to `/auth/saml/callback?error=…`). Has its own Playwright config
([`e2e/playwright.sso.config.ts`](../e2e/playwright.sso.config.ts)) and is
excluded from the main suite via the same `testIgnore` pattern:

```bash
cd e2e
npm run test:sso
```

The CI `e2e` job is a three-leg matrix — one runner per stack, in parallel:
`npm test` against the main stack (which itself chains the `parallel` project
on `E2E_WORKERS` workers, then the `serial` project — see
[`e2e/README.md`](../e2e/README.md) → "Adding new specs"), `npm run test:setup`
against the setup-wizard variant, and `npm run test:sso` against the SSO
variant.

CI: the `e2e` job in [`.github/workflows/ci.yml`](../.github/workflows/ci.yml) runs
whenever a PR touches `e2e/**`, `frontend/**`, or `backend/**`. It's part of the
`CI Gate` aggregate, so a failing run blocks the merge.

### Helm chart

```bash
helm dependency update charts/accessflow
helm lint charts/accessflow
helm template accessflow charts/accessflow > /dev/null
```

CI runs the same checks in the `helm` job of [`.github/workflows/ci.yml`](../.github/workflows/ci.yml).
The chart is published to the helm repo at `https://bablsoft.github.io/accessflow` by
[`release.yml`](../.github/workflows/release.yml) on every tagged release — see
[`docs/09-deployment.md` → "Chart development" / "Releasing the chart"](09-deployment.md#chart-development).

### Testcontainers Setup

```java
@SpringBootTest
@Testcontainers
class QueryProxyServiceTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15")
        .withDatabaseName("testdb")
        .withUsername("test")
        .withPassword("test");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }
}
```

---

## Coding Standards

### Java

- **Style guide:** the codebase is hand-formatted — 4-space indent, no hard column limit.
  There is deliberately **no** auto-formatter profile: google-java-format's default (2-space)
  and its 4-space AOSP profile both rewrite ~2,350 of the ~2,650 backend sources, because
  they also reorder imports and re-wrap lines. Match the surrounding file.
- **Formatting hygiene:** Spotless (`mvn spotless:apply`) — style-neutral steps only:
  remove unused imports, trim trailing whitespace, end with a newline.
- **Rule enforcement:** Checkstyle (`mvn checkstyle:check`) against `src/main/java`, using
  [`backend/checkstyle.xml`](../backend/checkstyle.xml). It encodes the CLAUDE.md rules with
  real consequences — no `@Autowired` field injection, no `System.out`/`printStackTrace`,
  no legacy `com.fasterxml.jackson.databind` imports, no unused/redundant imports — not
  formatting. Tests are excluded (`@Autowired` fields are idiomatic in Spring tests).
- Both run automatically in the `validate` phase, so any `mvn compile`/`test`/`verify` enforces
  them. Adding a Checkstyle rule: verify it has **zero** existing violations first, or it is a
  warning rather than a gate.
- **No** `@Autowired` field injection — use constructor injection only
- **No** `@Transactional` on controllers — only on service methods
- Service interfaces in each module's `api/` package; implementations under that module's `internal/`
- All API responses use explicit DTO classes — never return JPA entities directly

### TypeScript / Frontend

- **Linting:** ESLint with `@typescript-eslint` strict rules
- **Formatting:** Prettier (runs on save via VS Code config)
- `strict: true` in `tsconfig.json` — no implicit `any`
- All API response shapes defined in `src/types/api.ts`
- React Query for all server state — no `useEffect` for data fetching
- Zustand stores for UI/auth state only (not server data)

### Database / Migrations

- All schema changes via Flyway: `V{n}__{Snake_case_description}.sql`
- **Never** modify an existing migration file
- **Never** use `spring.jpa.hibernate.ddl-auto=create` or `update` in any environment except local tests with Testcontainers
- All new columns must have a default value or be nullable (for zero-downtime deploys)

### Git Workflow

```
main                → production-ready, tagged releases
develop             → integration branch
feature/AF-{n}-description   → feature branches (from develop)
fix/AF-{n}-description       → bug fix branches (from develop)
hotfix/AF-{n}-description    → critical fixes (from main, merge back to both)
```

**PR requirements:**
- Passing CI (build + tests + linting)
- At least 1 reviewer approval
- No merge without passing Checkstyle and Spotless checks
- PR description must reference the issue number

---

## CI/CD Pipelines

The main GitHub Actions workflows:

| Workflow | Trigger | Purpose |
|----------|---------|---------|
| [`.github/workflows/ci.yml`](../.github/workflows/ci.yml) | Push / PR to `main` | Single CI workflow with conditional area jobs (`backend`, `frontend`, `helm`) gated by `dorny/paths-filter@v4` and aggregated into one `CI Gate` check — see "Branch-protection-friendly CI" below |
| [`.github/workflows/release.yml`](../.github/workflows/release.yml) | `workflow_dispatch` (manual, with `version` input) | Tags `vX.Y.Z`, builds & pushes multi-arch Docker images to GHCR, publishes new engine plugin versions as GitHub Releases of their own, publishes the Helm chart to `gh-pages`, and creates a GitHub Release with auto-generated notes |
| [`.github/workflows/pages.yml`](../.github/workflows/pages.yml) | Called by `release.yml`, or `workflow_dispatch` | Deploys the GitHub Pages site: the `gh-pages` branch plus the engine JARs v2.11.0-beta.1 and older still download from it |

### Keeping the actions current

[`.github/dependabot.yml`](../.github/dependabot.yml) watches three ecosystems weekly: `maven` (`/backend`), `npm` (`/frontend`), and `github-actions` (`/`). Action bumps are **grouped into a single PR** — they tend to move together (the Node 20 → 24 runner deprecation majored most of them at once) and are cheaper to review as one batch than as a dozen separate PRs.

The `maven` and `npm` entries may hold up to 15 open PRs each (10 for actions) and group related updates. Libraries released as a family share a group that takes every update type — `spring-ai`, `spring-modulith`, `aws-sdk`, `testcontainers`, `jdbc-drivers` and `build-plugins` on the backend; `react`, `antd`, `codemirror`, `charts` (keeps the pinned `@visx` alpha line together), `vite`, `test-tooling`, `lint-and-types` and others on the frontend. Anything else lands in a trailing minor/patch catch-all, so an unrelated **major** still arrives as its own PR. `spring-boot` is deliberately its own group: a Boot bump is the one most likely to need code changes, and bundling it would hold every other update hostage to it.

Two blind spots to know about, both consequences of Dependabot scanning only `/.github/workflows` plus a root-level `action.yml` for this ecosystem:

- The composite actions in [`.github/actions/`](../.github/actions/) are pure `run:` steps with no `uses:` pins, so there is nothing there to update.
- [`terraform-provider/.github/workflows/release.yml`](../terraform-provider/.github/workflows/release.yml) is **not covered**. It is the mirror repo's GoReleaser workflow — subtree-split on a `terraform-provider-vX.Y.Z` tag and never executed from this repo — so its pins have to be bumped by hand alongside the root ones.

### Branch-protection-friendly CI (`ci.yml`)

GitHub branch protection doesn't support "conditional required status checks" — a required check that doesn't run on a given PR blocks merge indefinitely. To get the effect users want ("frontend-only PRs only need the frontend job to pass"), `ci.yml` collapses what used to be three separate workflows into one job per area, plus a `changes` detector and a `gate` aggregator:

| Job | Runs when | What it does |
|-----|-----------|--------------|
| `changes` | always | Runs `dorny/paths-filter@v4` once, exporting one output per area based on the PR diff (and on the workflow file itself, so CI-config-only changes still exercise every area). |
| `backend` | `needs.changes.outputs.backend == 'true'` | Java 25 + Maven `verify -Pcoverage`, JaCoCo coverage report (posted on the PR, not a gate), JUnit reporter. |
| `frontend` | `needs.changes.outputs.frontend == 'true'` | Node 24 + `npm run lint && npm run typecheck && npm run test:coverage && npm run build`. |
| `helm` | `needs.changes.outputs.helm == 'true'` | `helm dependency update` + `helm lint charts/accessflow` + three `helm template` renders (defaults, external Postgres/Redis, bootstrap fixture). |
| `help-corpus` | `needs.changes.outputs.help-corpus == 'true'` | Re-runs `node .github/scripts/build-help-corpus.mjs` and fails when `help-corpus/` no longer matches the documentation it is generated from. Its paths filter also watches `frontend/src/App.tsx`, `frontend/src/locales/en.json`, `frontend/src/components/common/Sidebar.tsx` and `frontend/src/utils/reviewHubTabs.ts`, because the bundle's menu labels and control names are derived from them (#925) — renaming a menu entry fails this job until the bundle is regenerated. |
| `e2e` | `needs.changes.outputs.e2e == 'true'` | Playwright, across the three compose stacks (main, setup, SSO). |
| `connectors` | `needs.changes.outputs.connectors == 'true'` | `node .github/scripts/validate-connectors.mjs` over the connector catalog, plus the tests of the engine release script. |
| `engines` | `needs.changes.outputs.engines == 'true'` | Ten-engine matrix: builds each plugin and fails on connector SHA-256 pin drift. |
| `engines-cache` | the engine Maven cache was missing | Merges the dependencies the engine jobs downloaded into one cache. Not part of the gate. |
| `terraform` | `needs.changes.outputs.terraform == 'true'` | Go build/vet/test plus the provider acceptance stack. |
| `actions` | `needs.changes.outputs.actions == 'true'` | `actionlint` over every workflow, plus the composite-action and CI-template smoke tests. |
| `gate` | `if: always()` after every area job | Walks `needs.<area>.result` and exits non-zero unless every area job is `success` or `skipped`. |

**Branch protection**: in **Repo Settings → Branches → Branch protection rules → main → Require status checks**, add **only `CI / CI Gate`** to the required-checks list. Do not add the area jobs directly — when a PR doesn't touch their path, their `result` is `skipped`, which GitHub treats as "did not pass" and would block the merge. The gate job collapses skipped + successful into a single green check.

**Maven caches**: two caches cover every Maven job in `ci.yml`.

- `Linux-maven-<hash>` holds the backend's dependencies. Only the `backend` job writes it.
- `Linux-engine-plugins-maven-<hash>` holds what the ten engine plugins need on top of it. The engine jobs restore both and run Maven with `maven.repo.local` set to `~/.m2/engine-repository` and `maven.repo.local.tail` set to `~/.m2/repository` (Maven 3.9 or later). Maven then reads the backend cache but writes every new download to the first directory. `maven.repo.local.head` looks equivalent but is not: Maven 3.9 keeps writing imported BOMs to `~/.m2/repository`, which the engine jobs do not save. When the cache is missing, each engine job uploads that directory as an artifact and the `engines-cache` job merges the ten parts and saves them once. That job is not part of the gate.

An engine job must never save the cache itself: the first one to finish would store only its own dependencies, and GitHub never overwrites an existing key. Artifacts under `com.bablsoft` are removed before the upload, so a cached backend jar can never be used. After a change to `backend/pom.xml`, the engine cache is saved from the second run on, once the backend cache for that POM exists. Old versions stay in the cache when a POM changes, because the new one starts from the previous one; to start clean, delete the `Linux-engine-plugins-maven-` caches with `gh cache delete`.

The engine jobs print Maven's download lines. With a working cache there are next to none, so a long list of `Downloaded from` lines means that the cache is incomplete. They also wait longer than Maven's default when Maven Central answers 429 or 503 (`aether.connector.http.retryHandler.count` and `.interval`).

**Re-running**: GitHub's "Re-run failed jobs" re-runs only the failing area job and then automatically re-fires `gate`, so you don't pay for a full re-run.

### Release pipeline (`release.yml`)

Triggered manually from the Actions tab. The maintainer provides a semver `version` input (e.g. `1.2.3`, without the leading `v`).

The workflow is split into jobs — `prepare` → `engine-releases` → (`backend-image` ‖ `frontend-image`) → `publish` → `pages` — so the two multi-arch image builds, which are the longest steps and independent of each other, run concurrently on separate runners instead of back to back. `prepare` pushes the `vX.Y.Z` tag, so the downstream jobs simply check that tag out and see the bumped `pom.xml` / `package.json`; the engine plugin jars built (and pin-verified) in `prepare` travel to `engine-releases` as an `engine-jars` upload/download artifact rather than being rebuilt. That job publishes each new engine version as its own GitHub Release before any image is built, because the backend image bundles the manifests that point at them. End to end the workflow:

1. **Validates** the version against `^[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.-]+)?$`.
2. Checks out `main`.
3. **Bumps the Maven version** in `backend/pom.xml` via `mvn versions:set -DnewVersion=${INPUT}`.
4. **Bumps the frontend version** in `frontend/package.json` via `npm version ${INPUT} --no-git-tag-version`.
5. **Detaches HEAD**, commits the two bumps as `chore(release): v${VERSION}`, and pushes the commit *as a tag* (`git push origin HEAD:refs/tags/v${VERSION}`) — `main` is **never modified**. Checking out the tag shows pom.xml / package.json at the bumped version; checking out `main` keeps the SNAPSHOT.
6. **Publishes the engine plugins** — each engine version that is not out yet becomes the asset of its own immutable GitHub Release, `engine-<engine>-<version>` (see [15-engine-sdk.md](15-engine-sdk.md)).
7. Builds and pushes **multi-arch** (`linux/amd64`, `linux/arm64`) Docker images via `docker/build-push-action@v7`, in two parallel jobs:
   - `ghcr.io/<owner>/accessflow-backend:${VERSION}` + the moving tag
   - `ghcr.io/<owner>/accessflow-frontend:${VERSION}` + the moving tag
   The moving tag is computed by the `Classify release` step — `latest` for a GA `X.Y.Z`, `beta` for a `-suffix` pre-release — so a beta never moves `:latest`. The frontend image receives `APP_VERSION` as a `--build-arg`, which Vite injects as `__APP_VERSION__` into the bundle (see `frontend/vite.config.ts`).
8. **Publishes a GitHub Release** via `softprops/action-gh-release@v3` with `generate_release_notes: true` and `prerelease:` set from the classify step (a `-suffix` version gets the "Pre-release" badge and is never marked "Latest"). The `Compute previous tag` step resolves the baseline handed to `previous_tag`, and the rule depends on what is being released: a GA `X.Y.Z` compares against the previous **stable** tag, so its changelog covers everything since the last GA rather than only what landed after the final beta, while a `-suffix` pre-release compares against the tag immediately before it, keeping per-beta notes incremental. Tags are listed with `git -c versionsort.suffix=- tag -l 'v*' --sort=-v:refname` — `versionsort.suffix=-` is what sorts `v2.4.0-beta.2` *below* `v2.4.0` instead of above it — and the baseline is the entry directly after `v${VERSION}` in that list, so a patch backport released after a newer minor also resolves correctly. When nothing qualifies (first release) the changelog covers every PR.
9. **Publishes the Helm chart** — rewrites `charts/accessflow/Chart.yaml` so `version` and `appVersion` both equal `${VERSION}`, runs `helm dependency update` + `helm package`, then pushes the `.tgz`, a regenerated `index.yaml` and `artifacthub-repo.yml` (the Artifact Hub verified-publisher ID, from `charts/`) to the `gh-pages` branch (served at `https://<owner>.github.io/accessflow`). The push is a plain `helm repo index` + `git push` from a worktree rather than `helm/chart-releaser-action`, because chart-releaser couples the chart publish with adding an **asset** to an already published GitHub Release, which the repo's immutable-releases policy rejects. The `pages` job then deploys the site; that needs **Repo Settings → Pages → Source = GitHub Actions** and `main` in place of `gh-pages` as the allowed branch of the `github-pages` environment, both set once.
10. **Publishes the catalog artifacts on the same `gh-pages` commit** — the versioned connectors bundle (`connectors/connectors-bundle-${VERSION}.tar.gz`), and the stable `connectors/connectors-index.json` (GA only — a pre-release leaves the pointer on the last GA). The help-agent documentation bundle follows the identical split: `help-corpus/help-corpus-${VERSION}.tar.gz` every release, and `help-corpus/help-corpus-index.json` — `{version, corpusVersion, url, sha256}` — on GA only, so a pre-release never points a running install at a corpus describing an unreleased UI (#907). These stay on the branch because their index files are stable URLs that move with every GA release, which an immutable release asset cannot do. Engine plugin JARs never go on the branch: every clone would download them (#1880).

### Pre-release (beta) builds

To cut a beta for internal testing, trigger **Release** with a pre-release semver — append a `-suffix` such as `1.2.0-beta.1`, `1.2.0-beta.2`, or `1.0.0-rc.1`. The workflow auto-detects the `-` (no extra input, no separate workflow) and a beta run differs from a GA run in exactly three ways:

- The moving Docker tag is **`:beta`**, not `:latest` — so `:latest`, `docker compose up`, and the GA Helm chart all stay on the last stable release. Testers pull `ghcr.io/<owner>/accessflow-{backend,frontend}:beta` (newest beta) or pin the exact `:1.2.0-beta.1`.
- The **GitHub Release is flagged pre-release** (badge shown, never "Latest").
- The **stable connectors index** (`gh-pages` `connectors/connectors-index.json`) and the **stable help-corpus index** (`help-corpus/help-corpus-index.json`) are both left pointed at the last GA; only the versioned bundles upload. New engine plugin versions are published either way.

Everything else is identical: the version is bumped, a detached `vX.Y.Z-beta.N` tag is pushed, `main` stays at SNAPSHOT, and the beta chart is added to the Helm index (Helm excludes pre-release versions from default resolution, so it surfaces only with `--devel`). Betas **bypass** the `prep-gh-release` skill's GA gates (all-roadmap-items-closed, screenshot refresh, etc.) — trigger the Release workflow directly from the Actions tab. See [docs/09-deployment.md → "Installing a pre-release / beta build"](09-deployment.md) for the consumer side.

### Version surfacing

- **Backend**: the `spring-boot-maven-plugin` `build-info` goal generates `META-INF/build-info.properties` at build time. Spring Boot's actuator auto-publishes this as `info.build.*` on `/actuator/info` (which is `permitAll()` in `SecurityConfiguration`, alongside `/actuator/health/**`).
- **Frontend**: `vite.config.ts` reads `process.env.VITE_APP_VERSION` (set by the release workflow as a build-arg) and falls back to `package.json#version` for local `npm run dev`. The value is exposed as `APP_VERSION` from `src/config/version.ts` and rendered under the brand mark in the Sidebar by `components/common/VersionBadge.tsx`.
- **Update hint (#836)**: `VersionBadge` also queries `GET /api/v1/system/update-status` (readable by every signed-in user) and, when the backend reports a newer stable release, turns the version into a warn-toned chip linking to that release's entry on `https://accessflow.io/changelog/`. The backend compares its `BuildProperties` version against `website/version.json` (see [docs/05-backend.md → Release update check](05-backend.md)); a `1.0.0-SNAPSHOT` or `-beta.N` build never nags.
- **Release ordering caveat**: `prep-gh-release` runs *before* the tag. Its PR appends the release entry to `website/changelog/index.html` and bumps `website/version.json`, and merging it deploys the website — so `version.json` announces vX.Y during the window before the Release workflow is dispatched. The worst case is a user seeing the hint a few hours early and landing on a changelog entry that already exists. Keep that window short: **dispatch Release immediately after the prep PR merges.**
- **Patch releases** (`vX.Y.Z`, Z > 0 — typically a security fix) have no roadmap milestone and bypass `prep-gh-release`, so nothing writes `version.json` for them automatically. Before dispatching Release for a patch, open a small `chore/` PR that sets `website/version.json` to the patch version (keep `changelog_url` on the `#vX-Y-0` anchor), adds the tag to that section's `Patch release:` line, and bumps the page's `dateModified` + `sitemap.xml` `<lastmod>`. Skipping it leaves every install reporting "up to date" — exactly the failure #836 exists to prevent.

---

## Dockerfiles

The actual Dockerfiles live at [`backend/Dockerfile`](../backend/Dockerfile) and [`frontend/Dockerfile`](../frontend/Dockerfile). Highlights:

### Backend ([`backend/Dockerfile`](../backend/Dockerfile))

Multi-stage build using the official Maven image for compilation and the Temurin JRE for the runtime layer:

```dockerfile
FROM maven:3-eclipse-temurin-25-alpine AS build
WORKDIR /workspace
COPY backend/pom.xml ./
RUN mvn -B -q -DskipTests dependency:go-offline dependency:resolve
COPY backend/src src
RUN mvn -B -o -DskipTests package && mv target/*-exec.jar target/app.jar

FROM eclipse-temurin:25-jre-alpine
WORKDIR /app
RUN addgroup -S app && adduser -S app -G app
COPY --from=build --chown=app:app /workspace/target/app.jar /app/app.jar
USER app
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
```

The dependency layer must hold everything `package` needs, because `package` runs offline (`-o`): with that layer cached, the build makes no request to Maven Central. `dependency:resolve` is there because `dependency:go-offline` shuffles the POM's dependencies on every run, and Maven breaks same-depth version ties by their order, so on its own it can cache other versions than the build uses. If `package` fails with *Cannot access central … in offline mode*, make the dependency layer fetch the artifact it names; do not remove `-o`.

### Frontend ([`frontend/Dockerfile`](../frontend/Dockerfile))

Multi-stage Node 24 build → nginx:alpine runtime. The `APP_VERSION` build-arg is forwarded to Vite via `VITE_APP_VERSION`:

```dockerfile
FROM node:24-alpine AS build
WORKDIR /app
ARG APP_VERSION=0.0.0
ENV VITE_APP_VERSION=$APP_VERSION
COPY package.json package-lock.json ./
RUN npm ci
COPY . .
RUN npm run build

FROM nginx:alpine
COPY --from=build /app/dist /usr/share/nginx/html
COPY nginx.conf /etc/nginx/conf.d/default.conf
EXPOSE 80
```

The companion [`frontend/nginx.conf`](../frontend/nginx.conf) sets `Cache-Control: no-store` on `runtime-config.js` and `index.html`, caches hashed asset bundles for 7 days, and falls back to `index.html` for client-side routes.

---

## IDE Setup

### VS Code Extensions (recommended)

```json
{
  "recommendations": [
    "vscjava.vscode-java-pack",
    "pivotal.vscode-spring-boot",
    "dbaeumer.vscode-eslint",
    "esbenp.prettier-vscode",
    "bradlc.vscode-tailwindcss",
    "ms-azuretools.vscode-docker",
    "redhat.vscode-yaml"
  ]
}
```

### IntelliJ IDEA

- Import as Maven project (root `pom.xml`)
- Enable annotation processing (for Lombok if used)
- Install `google-java-format` plugin and enable auto-format on save
- Run configuration: `AccessFlowApplication` main class with env vars from `.env`
