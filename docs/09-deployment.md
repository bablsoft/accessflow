# 09 — Deployment

## Deployment Options

| Option | Best For | Effort |
|--------|---------|--------|
| Docker Compose | Local dev, small teams, evaluation | Low |
| Kubernetes / Helm | Production, enterprise, high availability | Medium |

---

## Docker Compose

The repository ships [`docker-compose.yml`](../docker-compose.yml) as a **zero-config demo
stack**: a fresh `docker compose up -d` against a clean clone pulls the published GHCR
images for the backend and frontend, boots Postgres + Redis alongside them, and gets
you to a working `http://localhost:5173` where the in-app onboarding wizard creates
the first organization + admin user.

Use the demo stack to try AccessFlow locally. For anything beyond evaluation, follow
the **production-style configuration** below — generate your own secrets, lock down
ports, and bring your own AI provider config.

### Quick start (demo)

```bash
git clone https://github.com/bablsoft/accessflow.git
cd accessflow
docker compose up -d            # pulls 4 images, starts everything
open http://localhost:5173      # SPA → /setup wizard creates first admin
```

Four containers come up: `accessflow-postgres`, `accessflow-redis`, `accessflow-backend`
(`ghcr.io/bablsoft/accessflow-backend:latest`, exposed on host port `8080`), and
`accessflow-frontend` (`ghcr.io/bablsoft/accessflow-frontend:latest`, host port `5173`).
No `.env` is required — the `JWT_PRIVATE_KEY` and `ENCRYPTION_KEY` are embedded with
demo defaults inside the compose file.

> ⚠️ **Demo only.** The embedded JWT private key and encryption key are committed
> in plaintext for the zero-config experience. They are not safe for any deployment
> that handles real data. Before pointing the demo at a real customer database or
> exposing it to other users, follow the production-style configuration below.

### Production-style configuration

Override the demo defaults with your own secrets and tighten the surface area. Drop
the file below at the repo root (or anywhere else — it is independent of the demo
compose) and use a real `.env`:

```yaml
services:
  postgres:
    image: postgres:18
    environment:
      POSTGRES_DB: accessflow
      POSTGRES_USER: accessflow
      POSTGRES_PASSWORD: ${DB_PASSWORD}
    volumes:
      - postgres_data:/var/lib/postgresql/data
      # Provisions the accessflow_audit role used by V38 (audit_log role separation).
      - ./deploy/postgres-init:/docker-entrypoint-initdb.d:ro
    healthcheck:
      test: ['CMD-SHELL', 'pg_isready -U accessflow']
      interval: 10s
      timeout: 5s
      retries: 5
    restart: unless-stopped

  redis:
    image: redis:8-alpine
    volumes:
      - redis_data:/data
    restart: unless-stopped

  backend:
    image: ghcr.io/bablsoft/accessflow-backend:latest
    depends_on:
      postgres:
        condition: service_healthy
      redis:
        condition: service_started
    environment:
      DB_URL: jdbc:postgresql://postgres:5432/accessflow
      DB_USER: accessflow
      DB_PASSWORD: ${DB_PASSWORD}
      # Dedicated audit-writer role — see "audit_log role separation" below.
      AUDIT_DB_USER: accessflow_audit
      AUDIT_DB_PASSWORD: ${AUDIT_DB_PASSWORD}
      ENCRYPTION_KEY: ${ENCRYPTION_KEY}
      JWT_PRIVATE_KEY: ${JWT_PRIVATE_KEY}
      REDIS_URL: redis://redis:6379
      CORS_ALLOWED_ORIGIN: https://accessflow.example.com
    ports:
      - '8080:8080'
    restart: unless-stopped

  frontend:
    image: ghcr.io/bablsoft/accessflow-frontend:latest
    # The frontend bundle is built with Vite — env vars are *not* read at container
    # runtime. To point the same image at a different backend, mount your own
    # runtime-config.js over the one shipped in the image:
    volumes:
      - ./runtime-config.js:/usr/share/nginx/html/runtime-config.js:ro
    ports:
      - '5173:80'
    depends_on:
      - backend
    restart: unless-stopped

  # Optional: self-hosted AI. Provider selection lives in the per-org `ai_config`
  # table (admin UI → AI configs), not in env vars. Run this if you want Ollama
  # available on the same Docker network, then configure an org's AI provider
  # against `http://ollama:11434`.
  ollama:
    image: ollama/ollama:latest
    profiles: ['ollama']
    volumes:
      - ollama_data:/root/.ollama
    ports:
      - '11434:11434'

volumes:
  postgres_data:
  redis_data:
  ollama_data:
```

#### `.env` for the production-style stack

```env
DB_PASSWORD=change_me_strong_password
# Password for the dedicated audit-writer role provisioned by
# deploy/postgres-init/01-audit-role.sql (see "audit_log role separation" below).
AUDIT_DB_PASSWORD=change_me_audit_password
# 64 hex characters = 32 bytes. Generate with: openssl rand -hex 32
ENCRYPTION_KEY=0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef
# RSA-2048 PEM. Both PKCS#8 (`-----BEGIN PRIVATE KEY-----`) and the legacy
# PKCS#1 (`-----BEGIN RSA PRIVATE KEY-----`) form are accepted. Generate with:
#   openssl genpkey -algorithm RSA -outform PEM -pkeyopt rsa_keygen_bits:2048
JWT_PRIVATE_KEY="-----BEGIN PRIVATE KEY-----\n...\n-----END PRIVATE KEY-----"
```

The `.env` file controls only what is *missing* from the compose file's inline values
— Docker Compose `${VAR:-default}` lookups fall back to the embedded demo defaults
when an env var is unset. To rotate keys, set them in `.env` (or your secret store)
and `docker compose up -d` will restart the backend with the new values.

#### With self-hosted Ollama

```bash
docker compose --profile ollama up -d
# Pull a model into the container:
docker exec -it accessflow-ollama-1 ollama pull llama3.2
# Then in the admin UI: AI configs → New → Provider: Ollama, Base URL: http://ollama:11434
```

---

## Kubernetes / Helm

### Install

```bash
helm repo add accessflow https://bablsoft.github.io/accessflow
helm repo update

helm install accessflow accessflow/accessflow \
  --namespace accessflow \
  --create-namespace
```

With the defaults the chart needs **no pre-created Secrets**:

- The AES-256-GCM encryption key and the JWT RS256 private key are generated on
  first install and stored in a chart-managed Secret `{release}-accessflow-secrets`.
- The PostgreSQL password (and the bundled-Postgres admin password) are generated
  on first install and stored in a chart-managed Secret `{release}-accessflow-db`
  (keys `password` + `postgres-password`). The bitnami subchart points at this
  Secret via its `auth.existingSecret` setting instead of generating its own.

Both Secrets carry `helm.sh/resource-policy: keep` and the values are preserved
across upgrades via Helm's `lookup` function. That's particularly important for
the database password: the postgresql PVC also survives `helm uninstall`, so a
fresh random password generated against an existing data dir would otherwise
produce `FATAL: password authentication failed for user "accessflow"`
(historically [#228](https://github.com/bablsoft/accessflow/issues/228)). On
upgrade from the pre-AF-228 chart layout (where bitnami managed its own
`{release}-postgresql` Secret), the new Secret's `lookup` falls back to that
legacy Secret so the password stays in sync with the data dir during the cut-
over.

For production deployments you'll typically want to supply your own
`my-values.yaml` to set the ingress host, CORS origin, TLS, and (optionally)
externally-managed Secrets:

```bash
helm install accessflow accessflow/accessflow \
  --namespace accessflow \
  --create-namespace \
  --values my-values.yaml
```

The chart lives in this repo at [`charts/accessflow/`](../charts/accessflow/) and is published to the
`gh-pages` branch of `bablsoft/accessflow` (helm repo URL above) on every tagged release.
Chart `version` and `appVersion` track the app version 1:1 — `--version X.Y.Z` always installs
the `X.Y.Z` container images.

### Example values files

Self-contained starting points live under
[`charts/accessflow/examples/`](../charts/accessflow/examples/) — see the
[index README](../charts/accessflow/examples/README.md) for the full list.
They split into **deployment shapes** (cluster-level: replicas, ingress,
secrets model) and **bootstrap slices** (declarative admin config). The
intended pattern is one of each, plus your own site-specific overrides:

```bash
helm install accessflow accessflow/accessflow \
  --namespace accessflow --create-namespace \
  -f charts/accessflow/examples/values-production.yaml \
  -f charts/accessflow/examples/values-bootstrap-oauth2-sso.yaml \
  -f my-site-overrides.yaml
```

**Deployment shapes:**

| File | Scenario |
|---|---|
| [`values-minimal.yaml`](../charts/accessflow/examples/values-minimal.yaml) | Single-replica demo over plain HTTP. |
| [`values-production.yaml`](../charts/accessflow/examples/values-production.yaml) | HA backend (HPA + PDB + pod anti-affinity), cert-manager-issued TLS, persistent driver cache. |
| [`values-external-services.yaml`](../charts/accessflow/examples/values-external-services.yaml) | Managed Postgres + Redis (RDS / ElastiCache / …), every secret managed outside the chart. |
| [`values-airgapped.yaml`](../charts/accessflow/examples/values-airgapped.yaml) | Air-gapped: internal registry mirror, offline JDBC drivers, release update check off, help corpus pinned to the bundle, manual TLS Secret. |

**Bootstrap slices** (each declares organization + first admin and layers on
top of a deployment shape — see [Bootstrap configuration](#bootstrap-configuration)
for the semantics):

| File | Adds |
|---|---|
| [`values-bootstrap-minimal.yaml`](../charts/accessflow/examples/values-bootstrap-minimal.yaml) | Just organization + first admin user. Skip the first-run signup screen. |
| [`values-bootstrap-oauth2-sso.yaml`](../charts/accessflow/examples/values-bootstrap-oauth2-sso.yaml) | OAuth2 providers (Google, Microsoft Entra ID, GitHub). |
| [`values-bootstrap-saml-sso.yaml`](../charts/accessflow/examples/values-bootstrap-saml-sso.yaml) | SAML 2.0 SP wired to a corporate IdP. |
| [`values-bootstrap-datasources.yaml`](../charts/accessflow/examples/values-bootstrap-datasources.yaml) | AI provider + tiered review plans + multi-dialect datasources (Postgres, MySQL, MSSQL). |
| [`values-bootstrap-notifications.yaml`](../charts/accessflow/examples/values-bootstrap-notifications.yaml) | System SMTP relay + Slack / email / webhook channels + a fan-out review plan. |
| [`values-bootstrap.yaml`](../charts/accessflow/examples/values-bootstrap.yaml) | Kitchen-sink reference covering every `bootstrap.*` field at once. |

Each example is a **minimal override on top of the chart's `values.yaml`** —
not a full dump — so you can read it end-to-end and see exactly what's
being changed. Anything not listed inherits the chart default. The example
files are sourced from GitHub; they're excluded from the packaged chart via
`.helmignore` so the published `.tgz` stays lean.

### The public demo environment

[`values-demo.yaml`](../charts/accessflow/values-demo.yaml) is the override behind the public
demo at `https://demo.accessflow.bablsoft.com` — one replica per tier, Traefik ingress with a
cert-manager certificate behind the Cloudflare proxy, and the public base URL. The demo runs on a k3s
cluster it shares with other products, in the namespace `accessflow`, which that cluster's admin owns
together with its quota and the deployer account.

Its infrastructure is in [`deploy/demo/`](../deploy/demo/), applied by hand with
`kubectl apply -k deploy/demo` (or `deploy/demo/base` until the backup secret is sealed):

- **PostgreSQL** is the CloudNativePG cluster `accessflow-db`, not the bundled subchart
  (`postgresql.enabled: false`, `externalDatabase.host: accessflow-db-rw`). Its `initdb` creates the
  `vector` extension, and `managed.roles` creates the audit writer `accessflow_audit`. Both passwords
  are sealed Secrets (`accessflow-db`, `accessflow-audit-db`).
- **The `accessflow-postgresql` Service** points at the primary, because the demo's own "Postgres"
  datasource still connects to that name.
- **Backups.** WAL is archived and a base backup is taken every night to the R2 bucket
  `accessflow-demo-db-backups`.
- **Middlewares and network policies** that the Ingress and the pods rely on.
- **The sample MongoDB** that the "MongoDb" datasource queries. It is its own Helm release, `mongodb`,
  installed from [`mongodb-values.yaml`](../deploy/demo/mongodb-values.yaml).

The Secret `accessflow-secrets` (`ENCRYPTION_KEY`, `JWT_PRIVATE_KEY`) is the chart's own and is never
regenerated. Moving the demo to another cluster means copying it as-is, Helm labels included, before the
first install. Without it, every stored datasource password is unreadable.

The application is deployed by the manually-dispatched
[`deploy-demo.yml`](../.github/workflows/deploy-demo.yml) workflow into release `accessflow`,
namespace `accessflow`:

```bash
helm upgrade --install accessflow charts/accessflow \
  --namespace accessflow \
  --values charts/accessflow/values-demo.yaml \
  --set image.backend.tag="$VERSION" --set image.frontend.tag="$VERSION" \
  --atomic --wait --timeout 15m
```

Both `--set` flags are required: `values-demo.yaml` overrides no image tag, and the in-tree
`Chart.appVersion` is the `0.1.0` placeholder (the release workflow rewrites `appVersion` only in
the *packaged* chart). The workflow resolves `$VERSION` from the newest GitHub release on the
chosen channel — `stable` (non-prerelease) or `beta` — or from an explicit `version` input.

**The demo governs its own deployment.** The workflow opens a real deployment request against the
demo instance through [`.github/actions/deployment-gate`](../.github/actions/deployment-gate) and
blocks until a human approves it there; only then does helm run. See
[18-deployment-governance.md](18-deployment-governance.md). The gate is **fail-closed**: if the
demo is unreachable, nothing deploys. Recovery from a fully-down demo is running the command above
by hand on the host — there is deliberately no break-glass or skip-gate input on the workflow.

#### One-time setup

Everything below is state inside the demo instance and in GitHub settings; none of it is committed.

1. **Create the CI service account.** The API key's owning user *is* the submitter, and a submitter
   can never approve their own deployment — so this must not be the account that approves.
   Sidebar → *Identity & access* → *Identity* → **Service accounts** → **Create service account**.
   Fill **Email** (an identifier only — nothing is mailed) and **Display name**, and leave **Role**
   on **Read-only** — the trigger right comes from the per-pipeline grant in step 3, not from the
   role. A service account has no password and can never sign in interactively
   ([22-service-accounts.md](22-service-accounts.md)).
2. **Issue its API key.** Creation lands on the account's settings page: **API keys** tab →
   **Issue key**, name it `github-actions`. The raw `af_…` value is shown once, in a copy dialog;
   copy it then. The optional **Expires** field takes a date and time; leave it empty and the key
   never expires. To replace it later use **Rotate** — the old key keeps working for a grace window
   (default 24 h) so an in-flight run is not cut off.
3. **Create the pipeline, environment and grant.** As an admin: sidebar → *Connections* →
   *Deployments* → **Deployment Pipelines** → **Add pipeline**, provider **GitHub Actions**. Creation lands on
   the pipeline's settings page, where the UUID sits under the pipeline name with a copy button
   beside it — **that UUID is the pipeline id**. The pipeline list carries the same id, shortened,
   in its **ID** column; either copy control puts the whole UUID on the clipboard. Then
   **Environments** → **Add environment** named `demo` with **Requires review** on and **Required
   approvals** `1`; then **Permissions** → type the service account's email into the **User**
   select (it will not be on the first page), leave **Can trigger** on, click **Grant**.
4. **Restrict who may approve.** `DEPLOYMENT_REVIEW` is held by **ADMIN and REVIEWER**, so without
   this step any reviewer on the demo could approve a deploy of the demo. Sidebar → *Security &
   Access* → **Review plans** → **Add review plan**, set **Minimum approvals** `1`, and give it one
   approver row with **Role** = `Admin` and **Stage** `1`. Attach it on the pipeline's **General**
   tab → **Review plan**. Two caveats: an attached plan with *no* approver rows restricts nothing,
   and deployment review is single-stage — approver rows with stage ≥ 2 are ignored. To pin
   approval to one specific person instead of all admins, put their user UUID in the row's **User**
   box (it is a raw text input, and user ids are not displayed in the Users UI — read one from
   `GET /api/v1/admin/users`). `REVIEW_OVERRIDE` is ADMIN-only and bypasses the approver list by
   design, so the rule that ultimately protects the demo is: never grant ADMIN to a visitor.
5. **Store the credentials** on a GitHub `demo` environment, so only jobs declaring
   `environment: demo` can read the kubeconfig:

   | Name | Kind | Value |
   |---|---|---|
   | `DEMO_KUBECONFIG` | secret | kubeconfig of the cluster's `accessflow-deployer` account, base64-encoded or pasted raw, with `server:` set to the host's **tailnet** address (`https://<100.x.y.z or MagicDNS name>:6443`); RBAC limited to the `accessflow` namespace (so the workflow never passes `--create-namespace`) |
   | `TS_OAUTH_CLIENT_ID` | secret | Tailscale OAuth client id (scope `auth_keys`, tag `tag:ci`) |
   | `TS_OAUTH_SECRET` | secret | that OAuth client's secret |
   | `ACCESSFLOW_DEMO_API_KEY` | secret | the `af_…` key from step 2 |
   | `ACCESSFLOW_DEMO_URL` | variable | `https://demo.accessflow.bablsoft.com` |
   | `ACCESSFLOW_DEMO_PIPELINE_ID` | variable | the pipeline UUID from step 3 |
   | `DEMO_K3S_TAILNET_HOST` | variable | optional — the k3s host's tailnet IP or MagicDNS name; the workflow `tailscale ping`s it right after joining, so an unreachable host fails fast |

   The k3s API port is **not** exposed to the internet. The runner joins the tailnet for the length
   of the job as an ephemeral `tag:ci` node (`tailscale/github-action`), so the tailnet policy must
   grant `tag:ci` → the k3s host on `tcp:6443` (e.g. `{"src":["tag:ci"],"dst":["tag:k3s"],"ip":["tcp:6443"]}`
   under `grants`, with both tags in `tagOwners`), and the k3s serving certificate must cover the
   tailnet address — add it under `tls-san:` in `/etc/rancher/k3s/config.yaml` and restart k3s.
   The demo URL itself stays public; only the cluster API goes over the tailnet. The workflow joins
   the tailnet, validates the kubeconfig and reaches the cluster **before** it opens a deployment
   request, so a bad or expired credential, or a tailnet/policy problem, fails the job without
   consuming anyone's approval.

Steps 1–2 can instead be provisioned declaratively through `bootstrap.serviceAccounts[]`
(see [Bootstrap configuration](#bootstrap-configuration)), which creates the same kind of
API-key-only account and imports a key you generate. **Set `role` explicitly** — the declarative
default is `ADMIN` — and note that a declared key cannot be revoked or rotated from the UI (the next
changed reconcile would re-import it); rotate it in the Secret instead
([22-service-accounts.md](22-service-accounts.md) §8).

### Full `values.yaml`

```yaml
# Replicas. Honored when `autoscaling.*.enabled=false` (the default); when an
# HPA is enabled, `autoscaling.*.minReplicas` becomes the effective floor.
replicaCount:
  backend: 2
  frontend: 2

image:
  backend:
    repository: ghcr.io/bablsoft/accessflow-backend
    tag: "1.0.0"
    pullPolicy: IfNotPresent
  frontend:
    repository: ghcr.io/bablsoft/accessflow-frontend
    tag: "1.0.0"
    pullPolicy: IfNotPresent

# Internal PostgreSQL (set enabled: false to use external).
# `auth.existingSecret` defaults to a Helm template string `'{{ .Release.Name }}-accessflow-db'`
# (bitnami runs it through `tpl`), which resolves to a chart-managed Secret
# preserved across uninstall via `helm.sh/resource-policy: keep`. To manage
# the password externally, override `existingSecret` with the name of your
# own Secret (must expose keys `password` and `postgres-password`).
postgresql:
  enabled: true
  auth:
    database: accessflow
    username: accessflow
    existingSecret: '{{ .Release.Name }}-accessflow-db'
  primary:
    persistence:
      size: 20Gi

# Internal Redis
redis:
  enabled: true
  architecture: standalone

# Application config.
#
# When `existingSecret` is empty, the chart auto-generates the value into a
# chart-managed Secret `{release}-accessflow-secrets` and preserves it across
# upgrades. Set `existingSecret` to override with a Secret you manage yourself.
config:
  encryptionKey:
    existingSecret: ""
    key: value
  jwtPrivateKey:
    existingSecret: ""
    key: value
  corsAllowedOrigin: https://accessflow.company.com
  # Frontend runtime config — rendered into a ConfigMap, mounted as
  # /usr/share/nginx/html/runtime-config.js inside the frontend pod.
  frontend:
    apiBaseUrl: https://accessflow.company.com
    wsUrl: wss://accessflow.company.com/ws

# External DB (when postgresql.enabled=false)
externalDatabase:
  host: ""
  port: 5432
  database: accessflow
  username: accessflow
  existingSecret: ""

# Ingress. TLS is off by default — set ingress.tls.enabled=true and provide
# a secretName (cert-manager-issued or pre-loaded with kubectl) to terminate
# HTTPS at the Ingress.
ingress:
  enabled: true
  className: nginx
  annotations: {}
  # # To have cert-manager auto-provision the TLS cert, uncomment:
  # annotations:
  #   cert-manager.io/cluster-issuer: letsencrypt-prod
  hosts:
    # `paths` is optional. Omit it (e.g. `hosts: [{ host: my-host }]`) to
    # inherit the standard 3-path routing (`/api/` + `/ws` → backend, `/` →
    # frontend) wired into the chart.
    - host: accessflow.company.com
      paths:
        # Trailing slash is deliberate — Traefik / ingress-nginx match Prefix
        # paths literally, and SPA routes like /api-requests and /api-editor
        # must fall through to the frontend.
        - path: /api/
          pathType: Prefix
          service: backend
        - path: /ws
          pathType: Prefix
          service: backend
        - path: /
          pathType: Prefix
          service: frontend
  tls:
    enabled: false
    secretName: accessflow-tls

# Gateway API alternative. On a cluster running Gateway API (gateway.networking.k8s.io/v1
# CRDs + a Gateway controller), render an HTTPRoute attached to an existing Gateway
# instead of an Ingress. Set ingress.enabled=false above when you do — the two are
# independent switches, so leaving both on publishes the app twice.
#
# TLS is NOT set here: an HTTPRoute does not terminate TLS. HTTPS belongs to the parent
# Gateway's listener, which the chart does not own — attach to an HTTPS listener, since
# /ws?token=<JWT> carries an access token in the request line.
# route:
#   enabled: true
#   parentRefs:
#     - name: main-gateway
#       namespace: gateway-system   # optional
#       sectionName: https          # optional — pin a specific listener
#   # Optional, but recommended: when omitted the route matches every hostname on every
#   # listener of the parent Gateway.
#   hostnames:
#     - accessflow.company.com
#   # `matches` is optional — omit it to inherit the standard 3-path routing
#   # (`/api/` + `/ws` → backend, `/` → frontend). Note pathType is "PathPrefix"
#   # here, not the Ingress API's "Prefix".
#   matches: []

# Resource limits
resources:
  backend:
    requests:
      cpu: 500m
      memory: 512Mi
    limits:
      cpu: 2000m
      memory: 2Gi
  frontend:
    requests:
      cpu: 100m
      memory: 128Mi
    limits:
      cpu: 500m
      memory: 256Mi

# Horizontal Pod Autoscaler.
# Off by default — `replicaCount.backend` stays the single source of truth on
# first install. Flip to `enabled: true` for production, at which point the
# HPA's `minReplicas` floor takes precedence over `replicaCount.backend`.
autoscaling:
  backend:
    enabled: false
    minReplicas: 2
    maxReplicas: 10
    targetCPUUtilizationPercentage: 70

# Pod disruption budget (ensure HA during rolling updates).
# Off by default — enabling on a single-replica deployment blocks voluntary
# evictions (node drains, cluster upgrades) forever. Enable for production
# deployments running ≥ 2 replicas.
podDisruptionBudget:
  backend:
    enabled: false
    minAvailable: 1

# External Redis (used when redis.enabled=false)
externalRedis:
  url: ""                            # e.g. redis://host:6379
  existingSecret: ""                 # optional — pull the URL from a Secret
  existingSecretUrlKey: REDIS_URL

# Frontend HPA (off by default)
autoscaling:
  frontend:
    enabled: false
    minReplicas: 2
    maxReplicas: 6
    targetCPUUtilizationPercentage: 70

# Driver / engine-plugin cache (matches ACCESSFLOW_DRIVER_CACHE). A writable volume is
# ALWAYS mounted at mountPath — a PVC when persistence.enabled, else an ephemeral
# emptyDir — because the default ~/.accessflow/drivers is not writable under
# runAsUser 1000, which would leave every non-bundled connector UNAVAILABLE. Enable
# persistence in production so drivers download once instead of on every restart.
driverCache:
  persistence:
    enabled: false
    size: 5Gi
    storageClass: ""
    accessMode: ReadWriteOnce
    mountPath: /var/lib/accessflow/drivers
  emptyDir:
    sizeLimit: ""   # optional cap (e.g. "1Gi") for the ephemeral cache

# SAML 2.0 SSO (optional)
saml:
  enabled: false
  spEntityId: ""
  idpMetadataUrl: ""
  keystoreSecret: ""
```

### Chart development

The chart sources live alongside the application code:

```bash
helm dependency update charts/accessflow
helm lint charts/accessflow
helm template accessflow charts/accessflow              # default (bundled Postgres + Redis, auto-generated secrets)
helm template accessflow charts/accessflow \
  --set postgresql.enabled=false --set redis.enabled=false \
  --set externalDatabase.host=db.example.com \
  --set externalDatabase.existingSecret=db-secret \
  --set externalRedis.url=redis://r.example.com:6379    # external services
```

The same lint + render pair runs in the `helm` job of [`.github/workflows/ci.yml`](../.github/workflows/ci.yml)
on every PR that touches `charts/**`, so chart regressions are caught before merge.

### Releasing the chart

[`.github/workflows/release.yml`](../.github/workflows/release.yml) repackages the chart on every
tagged release, in its `publish` job. It overwrites `Chart.yaml#version` and `appVersion` with
the release semver, runs `helm dependency update` + `helm package`, then pushes the packaged
`.tgz` and a regenerated `index.yaml` to the `gh-pages` branch with a plain `helm repo index` +
`git push` from a worktree. (Not [`helm/chart-releaser-action`](https://github.com/helm/chart-releaser-action):
it couples the chart publish with adding an **asset** to an already published GitHub Release, which
this repo's immutable-releases policy rejects.)

The site is deployed by [`.github/workflows/pages.yml`](../.github/workflows/pages.yml), which the
release calls after its push. It serves the `gh-pages` branch plus the engine JARs that v2.11.0-beta.1
and older still download from it, which it takes from the `engines-archive` release
(see [14-connectors.md → Engine URLs of older versions](./14-connectors.md#engine-urls-of-older-versions)).
Two settings are needed once: **Repo Settings → Pages → Source = "GitHub Actions"**, and `main` in
place of `gh-pages` as the allowed branch of the `github-pages` environment.

The same release also publishes the **connector catalog** (issue #334) to `gh-pages` under
`connectors/`: a versioned `connectors-bundle-<version>.tar.gz` and a stable `connectors-index.json`
(served at `https://<owner>.github.io/accessflow/connectors/`), the **help-agent documentation
bundle** under `help-corpus/` (used only by the opt-in refresh above). The catalog is also bundled
inside the backend image, so the published bundle is a convenience.

**Engine plugins** are published separately, each version as the asset of its own GitHub Release
(#1880). That is where a backend downloads them from, so a network that filters outbound traffic must
allow `github.com` and `release-assets.githubusercontent.com` (v2.11.0-beta.1 and older use
`bablsoft.github.io` instead). Downloaded drivers land in the driver-cache
volume (`ACCESSFLOW_DRIVER_CACHE`), which the Helm chart **always** mounts — a durable PVC when
`driverCache.persistence.enabled`, otherwise an ephemeral `emptyDir` that re-downloads on restart.
See [14-connectors.md](./14-connectors.md).

### Kubernetes Secrets Setup

The chart auto-generates the encryption key, JWT private key, and PostgreSQL
password on first install — you only need to create Secrets when you want to
manage them externally (sealed-secrets, External Secrets, Vault, …). Each
external Secret then takes precedence over the chart-managed default:

```bash
# PostgreSQL password — the Secret MUST expose BOTH keys: `password` (the
# AccessFlow custom-user password) and `postgres-password` (the admin password).
kubectl -n accessflow create secret generic accessflow-pg-secret \
  --from-literal=password="$(openssl rand -base64 24)" \
  --from-literal=postgres-password="$(openssl rand -base64 24)"

# Encryption key — 64 hex chars = 32 bytes. The default `key` is "value".
kubectl -n accessflow create secret generic accessflow-encryption-key \
  --from-literal=value="$(openssl rand -hex 32)"

# JWT RSA private key (PEM). The default `key` is "value".
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out jwt_private_key.pem
kubectl -n accessflow create secret generic accessflow-jwt-key \
  --from-file=value=./jwt_private_key.pem
```

Then wire them into `values.yaml`:

```yaml
postgresql:
  auth:
    existingSecret: accessflow-pg-secret

config:
  encryptionKey:
    existingSecret: accessflow-encryption-key
    key: value
  jwtPrivateKey:
    existingSecret: accessflow-jwt-key
    key: value
```

> The chart-managed Secret `{release}-accessflow-secrets` is annotated with
> `helm.sh/resource-policy: keep` so it survives `helm uninstall`. **Do not delete
> it while encrypted datasource credentials exist in the database** — they will
> become unreadable.

> AI provider keys are **not** chart inputs — they're stored per-organization in the
> `ai_config` table and managed from the admin UI. See
> [docs/05-backend.md → "AI Query Analyzer Service"](05-backend.md#ai-query-analyzer-service).

---

## Bootstrap configuration

AccessFlow can seed the **organization, first admin user, CI/IaC service accounts, review plans, AI configs, datasources, SAML, OAuth2 providers, notification channels, and system SMTP** from environment variables at startup. This unlocks fully declarative GitOps deployments — `helm upgrade -f values.yaml` reconciles the database to match what's checked in.

**Authoritative semantics.** When `ACCESSFLOW_BOOTSTRAP_ENABLED=true`, the backend checks every declared resource on each restart, and writes it only when its declared values have changed since they were last applied (see *Auditability* below) or when it does not exist yet. An admin-UI edit to a declared resource is therefore **not** reverted by a restart alone — it is **overwritten** the next time the declared values of that resource change. Rows not declared are untouched. Operators should still treat the env-driven set as the source of truth, since a later change to a resource's declared values silently discards the UI edit. Two resources are narrower: an existing admin user is not rewritten, only made a platform admin if it is not one, and an existing organization only takes a changed `governs-*` / `offers-*` flag.

Each section also carries its own enable flag: `ACCESSFLOW_BOOTSTRAP_ENABLED=true` alone is not sufficient. A section whose flag is unset (for example `ACCESSFLOW_BOOTSTRAP_SYSTEM_SMTP_ENABLED`) is skipped with a debug-level log and no error.

**Auditability.** Every bootstrap upsert is audited. The backend caches a SHA-256 fingerprint of each declared spec in `bootstrap_state` and, on subsequent restarts, short-circuits resources whose spec has not changed — so restarting with unchanged env vars writes **zero** new `audit_log` rows. When a spec genuinely differs from the persisted state (or runs for the first time), the corresponding row appears in `audit_log` with `actor_id = NULL` and `metadata.source = "BOOTSTRAP"`, participating in the same per-org HMAC chain as user-driven audits. See [docs/05-backend.md → "Bootstrap audit semantics"](05-backend.md#bootstrap-audit-semantics).

### When to use it

| Install path | Use bootstrap? |
|---|---|
| Helm / Kubernetes deployment with secrets in `Secret` objects | **Yes** — primary intended use case |
| Docker Compose dev environment | Optional — `ACCESSFLOW_BOOTSTRAP_*` env vars in the compose file work the same way |
| Bare-metal / VM install with admin doing one-off setup via the wizard | **No** — leave `ACCESSFLOW_BOOTSTRAP_ENABLED=false` (the default) |

### How env vars map to properties

The backend exposes a single `@ConfigurationProperties("accessflow.bootstrap")` record. Spring Boot's relaxed binding maps each property path to an upper-snake env-var name. Lists use `_<INDEX>_`:

```
accessflow.bootstrap.enabled                              → ACCESSFLOW_BOOTSTRAP_ENABLED
accessflow.bootstrap.organization.name                    → ACCESSFLOW_BOOTSTRAP_ORGANIZATION_NAME
accessflow.bootstrap.organization.governs-apis            → ACCESSFLOW_BOOTSTRAP_ORGANIZATION_GOVERNS_APIS
accessflow.bootstrap.organization.governs-deployments     → ACCESSFLOW_BOOTSTRAP_ORGANIZATION_GOVERNS_DEPLOYMENTS
accessflow.bootstrap.organization.offers-access-requests  → ACCESSFLOW_BOOTSTRAP_ORGANIZATION_OFFERS_ACCESS_REQUESTS
accessflow.bootstrap.organization.offers-erasure-requests → ACCESSFLOW_BOOTSTRAP_ORGANIZATION_OFFERS_ERASURE_REQUESTS
accessflow.bootstrap.admin.display-name                   → ACCESSFLOW_BOOTSTRAP_ADMIN_DISPLAY_NAME
accessflow.bootstrap.service-accounts[0].email            → ACCESSFLOW_BOOTSTRAP_SERVICE_ACCOUNTS_0_EMAIL
accessflow.bootstrap.service-accounts[0].api-key          → ACCESSFLOW_BOOTSTRAP_SERVICE_ACCOUNTS_0_API_KEY
accessflow.bootstrap.service-accounts[0].role             → ACCESSFLOW_BOOTSTRAP_SERVICE_ACCOUNTS_0_ROLE   (defaults to ADMIN — always set it; re-applied to an existing account when the spec changes)
accessflow.bootstrap.review-plans[0].name                 → ACCESSFLOW_BOOTSTRAP_REVIEW_PLANS_0_NAME
accessflow.bootstrap.review-plans[0].approver-emails[1]   → ACCESSFLOW_BOOTSTRAP_REVIEW_PLANS_0_APPROVER_EMAILS_1
accessflow.bootstrap.datasources[2].password              → ACCESSFLOW_BOOTSTRAP_DATASOURCES_2_PASSWORD
```

The canonical property tree lives in [BootstrapProperties.java](../backend/src/main/java/com/bablsoft/accessflow/bootstrap/internal/BootstrapProperties.java) and its `spec/` sub-records.

`ACCESSFLOW_BOOTSTRAP_ORGANIZATION_GOVERNS_APIS` / `..._GOVERNS_DEPLOYMENTS` (#926) declare which
optional governance domains the bootstrapped organization uses. Database access governance is
always on and has no flag. A bootstrapped install never runs the first-run wizard, so without these
the organization keeps the provisioning default — **both off**, which since #926 means the SPA does
not offer the API or Deployments navigation, review-hub tabs or dashboard widgets. Both are boxed
booleans: unset leaves the stored value; a set one applies on create and when the declared spec
changes. `ACCESSFLOW_BOOTSTRAP_ORGANIZATION_OFFERS_ACCESS_REQUESTS` /
`..._OFFERS_ERASURE_REQUESTS` (default on) follow the same rules and decide whether the SPA offers
**Request access** / **Request erasure**. All are visibility hints only; an org admin can change
them at `/admin/governance-domains`.

### Reconcile order

`BootstrapRunner` runs once on `ApplicationReadyEvent` in this fixed order:

```
organization → admin user → service accounts (+ API keys) → notification channels → AI configs →
review plans (resolve approvers + channels) →
datasources (resolve review plan + AI config) →
SAML → OAuth2 → Langfuse → system SMTP
```

If the organization reconciler fails, bootstrap aborts immediately. For every subsequent step, failures are logged at ERROR and collected; at the end the runner throws `BootstrapException` so the pod fails readiness — the operator sees the message in `kubectl describe pod` / `kubectl logs`.

### Multi-replica safety

In a Helm release with `replicaCount.backend > 1` (the chart defaults to `2`; `values-production.yaml` ships `3`), every pod fires `ApplicationReadyEvent` concurrently. Bootstrap wraps the reconcile body in a Redis-backed distributed lock named `bootstrapReconcile` (`lockAtMostFor=10m`), so exactly one pod per startup wave performs the upserts. The other pods log `Bootstrap: another node holds the 'bootstrapReconcile' lock; skipping reconciliation on this replica` at INFO and continue serving traffic — they do not fail readiness.

The lock reuses the same Redis instance that powers ShedLock (`@SchedulerLock`) and the JWT refresh-token store; lock keys live under the existing `accessflow:shedlock:` prefix. **No new env vars** — if `REDIS_URL` is set, the lock works. If Redis is unreachable at startup, the lock acquisition throws and the pod fails readiness, the same loud-failure model as `BootstrapException`.

Operational notes:
- If the winning replica crashes mid-reconcile, the Redis key expires after `lockAtMostFor` and the next pod to restart re-runs every reconciler from scratch (all upserts are idempotent — admin user lookup-by-email, datasource lookup-by-name, etc.).
- The lock is held only for the duration of the reconcile call. Once it returns, the key is released immediately so a pod that starts a few minutes later can re-bootstrap if needed.
- Operators with multiple Helm releases pointing at the same Redis instance should keep the chart-level `redis.fullnameOverride` per-release or use distinct Redis databases — the lock prefix is shared across releases that share Redis.

### Secret hygiene

Sensitive env vars **must** come from Kubernetes `Secret` objects, never from `ConfigMap` or inline `values.yaml`. The chart enforces this via the structured `*SecretRef` shape — see the Helm walkthrough below. The complete list of fields the chart routes through Secrets:

| Spec path | Env var | Kind |
|---|---|---|
| `bootstrap.admin.passwordSecretRef` | `ACCESSFLOW_BOOTSTRAP_ADMIN_PASSWORD` | BCrypt-hashed at first start; never rotated |
| `bootstrap.serviceAccounts[N].apiKeySecretRef` | `ACCESSFLOW_BOOTSTRAP_SERVICE_ACCOUNTS_<N>_API_KEY` | SHA-256-hashed; the raw `af_`-prefixed token a pipeline/Terraform sends |
| `bootstrap.datasources[N].passwordSecretRef` | `ACCESSFLOW_BOOTSTRAP_DATASOURCES_<N>_PASSWORD` | Encrypted (AES-256-GCM) before persist |
| `bootstrap.aiConfigs[N].apiKeySecretRef` | `ACCESSFLOW_BOOTSTRAP_AI_CONFIGS_<N>_API_KEY` | Encrypted before persist |
| `bootstrap.notificationChannels[N].sensitiveSecretRefs.<field>` | `ACCESSFLOW_BOOTSTRAP_NOTIFICATION_CHANNELS_<N>_CONFIG_<FIELD>` | Encrypted before persist |
| `bootstrap.oauth2[N].clientSecretRef` | `ACCESSFLOW_BOOTSTRAP_OAUTH2_<N>_CLIENT_SECRET` | Encrypted before persist |
| `bootstrap.langfuse.secretKeySecretRef` | `ACCESSFLOW_BOOTSTRAP_LANGFUSE_SECRET_KEY` | Encrypted before persist |
| `bootstrap.systemSmtp.passwordSecretRef` | `ACCESSFLOW_BOOTSTRAP_SYSTEM_SMTP_PASSWORD` | Encrypted before persist |

### Helm walkthrough

#### 1. Pre-create the Secrets

`accessflow-bootstrap-secrets` holds the admin password and any shared secrets (AI keys, Slack webhooks, OAuth2 client secrets, SMTP password):

```bash
kubectl create secret generic accessflow-bootstrap-secrets \
  --from-literal=admin-password="$(openssl rand -base64 24)" \
  --from-literal=anthropic-key="sk-…" \
  --from-literal=slack-webhook="https://hooks.slack.com/services/…" \
  --from-literal=google-client-secret="…" \
  --from-literal=smtp-password="…"
```

Per-datasource credentials live in their own Secrets:

```bash
kubectl create secret generic prod-pg-creds \
  --from-literal=password="…"
```

#### 2. Populate `values.yaml`

```yaml
bootstrap:
  enabled: true
  organization:
    name: Acme
    governsApis: true          # optional (#926) — omit to leave the stored value alone
    governsDeployments: true
    offersErasureRequests: false   # optional — self-service surfaces default to on
  admin:
    email: admin@acme.com
    displayName: Initial Admin
    passwordSecretRef: { name: accessflow-bootstrap-secrets, key: admin-password }
  reviewPlans:
    - name: standard
      requiresAiReview: true
      requiresHumanApproval: true
      minApprovalsRequired: 1
      approvalTimeoutHours: 24
      autoApproveReads: false
      notifyChannelNames: [ops-slack]
      approverEmails: [admin@acme.com]
  aiConfigs:
    - name: claude
      provider: ANTHROPIC
      model: claude-sonnet-4-20250514
      apiKeySecretRef: { name: accessflow-bootstrap-secrets, key: anthropic-key }
    # Optional org-wide fallback (AF-458): tried in ascending priority order when the
    # config bound to a request fails. Maps to ACCESSFLOW_BOOTSTRAP_AI_CONFIGS_<N>_FALLBACK_PRIORITY.
    - name: local-ollama
      provider: OLLAMA
      model: llama3.1:70b
      endpoint: http://ollama:11434
      fallbackPriority: 0
  datasources:
    - name: prod-postgres
      dbType: POSTGRESQL
      host: postgres.prod.svc
      port: 5432
      databaseName: app
      username: af_reader
      passwordSecretRef: { name: prod-pg-creds, key: password }
      sslMode: REQUIRE
      reviewPlanName: standard
      aiAnalysisEnabled: true
      textToSqlEnabled: false   # optional; when true users can draft SQL from natural language (reuses aiConfigName)
      aiConfigName: claude
  notificationChannels:
    - name: ops-slack
      channelType: SLACK
      active: true
      config:
        channel: "#ops"
      sensitiveSecretRefs:
        webhookUrl: { name: accessflow-bootstrap-secrets, key: slack-webhook }
  oauth2:
    - provider: GOOGLE
      clientId: "1234.apps.googleusercontent.com"
      clientSecretRef: { name: accessflow-bootstrap-secrets, key: google-client-secret }
      # Optional: restrict sign-in to specific email domains (Google Workspace lock-down).
      allowedEmailDomains:
        - acme.com
      defaultRole: REVIEWER
      active: true
    - provider: GITHUB
      clientId: "Iv1.abc123"
      clientSecretRef: { name: accessflow-bootstrap-secrets, key: github-client-secret }
      # GitHub allowed-organizations require the `read:org` scope.
      scopesOverride: "read:user user:email read:org"
      allowedOrganizations:
        - bablsoft
      defaultRole: ANALYST
      active: true
    - provider: GITHUB_ENTERPRISE
      # Self-hosted GitHub Enterprise Server. URLs are not OIDC; only the origin
      # is operator-editable — AccessFlow appends /login/oauth/authorize,
      # /login/oauth/access_token, and /api/v3/* automatically. Must be https.
      baseUrl: https://github.acme.corp
      clientId: "Iv1.ghes123"
      clientSecretRef: { name: accessflow-bootstrap-secrets, key: ghes-client-secret }
      scopesOverride: "read:user user:email read:org"
      allowedOrganizations:
        - platform-team
      defaultRole: ANALYST
      active: true
    - provider: GITLAB_ENTERPRISE
      # Self-managed GitLab. OIDC-compliant — AccessFlow appends /oauth/authorize,
      # /oauth/token, /oauth/userinfo, and /oauth/discovery/keys automatically.
      # Must be https.
      baseUrl: https://gitlab.acme.corp
      clientId: "gl-app-id"
      clientSecretRef: { name: accessflow-bootstrap-secrets, key: gle-client-secret }
      allowedOrganizations:
        - acme/team
      defaultRole: ANALYST
      active: true
    - provider: OIDC
      # Generic OAuth 2.0 / OIDC — works with Keycloak, Auth0, Okta, Authentik,
      # Zitadel, etc. The displayName is rendered as "Continue with {displayName}"
      # on the login page. Most IdPs publish the five URLs below at
      # /.well-known/openid-configuration.
      displayName: Keycloak
      clientId: accessflow
      clientSecretRef: { name: accessflow-bootstrap-secrets, key: oidc-client-secret }
      authorizationUri: https://keycloak.example.com/realms/acme/protocol/openid-connect/auth
      tokenUri: https://keycloak.example.com/realms/acme/protocol/openid-connect/token
      userInfoUri: https://keycloak.example.com/realms/acme/protocol/openid-connect/userinfo
      jwkSetUri: https://keycloak.example.com/realms/acme/protocol/openid-connect/certs
      issuerUri: https://keycloak.example.com/realms/acme
      # Optional. Override these only if your IdP uses non-standard claim names.
      # userNameAttribute: sub
      # emailAttribute: email
      # emailVerifiedAttribute: email_verified
      # displayNameAttribute: name
      # Optional. Required if you want to restrict sign-in via allowedOrganizations.
      # groupsAttribute: groups
      scopesOverride: "openid email profile"
      defaultRole: ANALYST
      active: true
  langfuse:
    # Langfuse tracing + prompt management. Per-org singleton. host blank ⇒
    # ACCESSFLOW_LANGFUSE_DEFAULT_HOST (https://cloud.langfuse.com).
    enabled: true
    host: https://cloud.langfuse.com
    publicKey: pk-lf-...
    secretKeyRef: { name: accessflow-bootstrap-secrets, key: langfuse-secret-key }
    tracingEnabled: true
    promptManagementEnabled: false
  systemSmtp:
    enabled: true
    host: smtp.acme.com
    port: 587
    username: noreply
    passwordSecretRef: { name: accessflow-bootstrap-secrets, key: smtp-password }
    tls: true
    fromAddress: noreply@acme.com
    fromName: AccessFlow
```

A complete fixture that exercises every render path lives at [charts/accessflow/ci/bootstrap-values.yaml](../charts/accessflow/ci/bootstrap-values.yaml) and is wired into the `helm` job of [`.github/workflows/ci.yml`](../.github/workflows/ci.yml).

> **Self-hosted CAs (GitHub Enterprise / GitLab self-managed).** AccessFlow's `WebClient` /
> `RestClient` calls the IdP's userinfo, JWK, emails, and orgs endpoints. If your
> Enterprise instance terminates TLS with a certificate issued by an internal CA, mount the
> CA into the backend pod's JVM truststore (set `JAVA_TOOL_OPTIONS=-Djavax.net.ssl.trustStore=…
> -Djavax.net.ssl.trustStorePassword=…` and project the trust store via a Kubernetes
> Secret/ConfigMap). Without this, Spring AI's HTTP client rejects the TLS handshake and the
> OAuth login fails with `OAUTH2_LOGIN_FAILED`.

#### 3. `helm upgrade`

```bash
helm upgrade --install accessflow charts/accessflow -f values.yaml
```

`helm template` validates the inputs eagerly — if a required field is missing or a `*SecretRef` is incomplete, the install fails with a clear message (e.g. `bootstrap.enabled=true requires bootstrap.admin.passwordSecretRef.name`). The chart never templates a `Secret` object — pre-create them with `kubectl` per the snippets above.

#### 4. Verify

```bash
# Confirm the ConfigMap contains the non-secret bootstrap keys
kubectl get configmap accessflow-backend-env -o yaml | grep ACCESSFLOW_BOOTSTRAP

# Confirm the Deployment has the secret-ref env vars
kubectl describe pod -l app.kubernetes.io/name=accessflow,app.kubernetes.io/component=backend \
  | grep -A2 ACCESSFLOW_BOOTSTRAP

# Tail the backend log on first start; look for "Bootstrap: reconciliation completed"
kubectl logs -l app.kubernetes.io/component=backend --tail=200 | grep Bootstrap
```

### Troubleshooting

| Symptom | Cause | Fix |
|---|---|---|
| `helm install` fails with `bootstrap.enabled=true requires bootstrap.organization.name` | Required field empty in `values.yaml` | Set the field; required keys are listed in the validation block in [_bootstrap-env.tpl](../charts/accessflow/templates/_bootstrap-env.tpl) |
| Pod CrashLoopBackOff after `helm upgrade`, log shows `BootstrapException: datasources: …references unknown review plan 'X'` | Spec references a review plan that isn't in the same `bootstrap.reviewPlans` list | Add the review plan above the datasource list, or reference an existing plan |
| Datasource entry has `dbType: CUSTOM` and helm fails with `upload CUSTOM JDBC drivers via the admin API` | CUSTOM datasources are not supported via bootstrap | Upload the JAR via `POST /api/v1/admin/jdbc-drivers` and create the datasource from the admin UI |
| Admin user's password from `accessflow-bootstrap-secrets` no longer logs in | Bootstrap creates the admin once and never rotates the password on subsequent restarts | Use the admin API to rotate the password, then update the K8s Secret to keep them in sync |

### Out of scope (for now)

- **CUSTOM JDBC driver upload** — driver JARs must be uploaded through the admin API.
- **Deletion of un-declared rows** — bootstrap never deletes; remove rows through the admin API.
- **Audit-log entries for bootstrap writes** — bootstrap is a system actor; entries are silent today. Tracked in [#196](https://github.com/bablsoft/accessflow/issues/196).

---

## Infrastructure as Code (Terraform / OpenTofu & CI Actions)

Beyond env-driven bootstrap, AccessFlow ships a **Terraform / OpenTofu provider** and reusable
**GitHub / GitLab CI Actions** (AF-452) for managing governance resources declaratively over the
REST API from a Terraform/GitOps pipeline. Both authenticate with an API key issued to a
**service account** — created on the *Service accounts* admin page (or
`POST /api/v1/admin/service-accounts`), or declared through `bootstrap.serviceAccounts[]` (above)
when it must exist before anyone signs in. See [22-service-accounts.md](22-service-accounts.md)
for role choice, rotation and the declarative-vs-UI ownership split.

```hcl
provider "accessflow" {
  endpoint = "https://accessflow.example.com" # or ACCESSFLOW_ENDPOINT
  api_key  = var.accessflow_api_key           # or ACCESSFLOW_API_KEY
}

resource "accessflow_datasource" "prod" {
  name     = "prod-postgres"
  db_type  = "POSTGRESQL"
  host     = "postgres.prod.internal"
  port     = 5432
  ssl_mode = "REQUIRE"
}
```

The full provider reference (all resources, write-only-secret behaviour, the registry-publishing
runbook) and the CI Actions / GitLab template live in
[docs/16-iac.md](16-iac.md).

---

## Configuration Reference

AccessFlow follows the [12-factor](https://12factor.net/config) approach: every config value
is overrideable via an environment variable, with safe defaults baked into the application so
a fresh container starts on `localhost` without additional config.

Two layers exist:

- **Backend** (`backend/src/main/resources/application.yml`) — Spring Boot reads YAML and
  resolves `${ENV:default}` placeholders against the process environment at startup. Any
  property below is also overrideable via its UPPER_SNAKE_CASE env-var name thanks to Spring
  Boot's [relaxed binding](https://docs.spring.io/spring-boot/reference/features/external-config.html#features.external-config.typesafe-configuration-properties.relaxed-binding.environment-variables),
  even if it isn't in the explicit table below. The table lists the values we expect
  operators to tune; everything else stays internal.
- **Frontend** (`frontend/public/runtime-config.js`) — read at page load, *not* at build
  time. See [Frontend Runtime Configuration](#frontend-runtime-configuration) below.

### Backend Environment Variables

#### Server

| Variable | Required | Default | Description |
|----------|---------|---------|-------------|
| `SERVER_PORT` | Optional | `8080` | Backend HTTP port |
| `SERVER_FORWARD_HEADERS_STRATEGY` | Optional | unset | Spring Boot's own setting, left unset by AccessFlow. On a detected cloud platform (Kubernetes included) Boot then applies `X-Forwarded-Proto` / `-Host` / `-For` through Tomcat's `RemoteIpValve`, so URLs built from the request — the OAuth2 redirect URI, the default SAML ACS, SCIM `Location` headers — carry the public scheme and host. Network zones (#1423) never use the rewritten client address: on Tomcat they read the socket peer and `X-Forwarded-For` as received, ahead of the valve, and believe the header only from the proxies an administrator listed as trusted, whatever this is set to. On a server other than Tomcat with `native` or `framework`, zones cannot read the socket peer and every zone-restricted request is denied. |

> **Network zones behind a reverse proxy (#1423).** Zones classify a request by its client
> address. Behind a reverse proxy or load balancer, list every proxy hop as a *trusted proxy* on
> `/admin/network-zones` and make the proxy append the client address to `X-Forwarded-For`;
> otherwise every request carries the proxy's own address and lands in one zone (or none). List
> only proxies that set the header: a listed proxy that names no client (no `X-Forwarded-For`, or
> only other trusted proxies in it) is denied everything, because the proxy is never the client. The
> page's *Your current connection* panel shows the address a request was classified by, and warns
> when a forwarded address was ignored because the peer is not trusted. A settings change is
> cached per organization for up to 30 seconds on other replicas.
>
> **Upgrading.** Network zones do not change how forwarded headers are handled:
> `SERVER_FORWARD_HEADERS_STRATEGY` keeps its meaning (above), so a deployment behind a
> TLS-terminating proxy builds the same public URLs as before. After upgrading, check that the
> OAuth2 redirect URI, the SAML ACS URL and SCIM `Location` headers still show the public scheme
> and host, as they did. On Tomcat, zones read the socket peer ahead of any header processing, so
> no value of the strategy lets a client spoof its zone; only the trusted-proxy list decides whose
> `X-Forwarded-For` is believed. On another servlet container, zones read `getRemoteAddr()` only
> with the strategy set to `none` (or unset outside a cloud platform); with `native` or
> `framework` they deny every zone-restricted request rather than trust a rewritten address.

#### Database

| Variable | Required | Default | Description |
|----------|---------|---------|-------------|
| `DB_URL` | ✓ | `jdbc:postgresql://localhost:5432/accessflow` | JDBC URL for AccessFlow internal PostgreSQL |
| `DB_USER` | ✓ | `accessflow` | PostgreSQL username for the general application connection pool. UPDATE/DELETE/TRUNCATE on `audit_log` are revoked by `V38__audit_log_role_separation.sql`; SELECT is retained for the admin read endpoint. |
| `DB_PASSWORD` | ✓ | `accessflow` | Password for `DB_USER`. |
| `AUDIT_DB_USER` | Optional | `accessflow_audit` | PostgreSQL username for the dedicated audit-writer role used by the audit module's `auditDataSource` bean to INSERT into `audit_log`. The role must exist before Flyway runs — see ["audit_log role separation"](#audit_log-role-separation) below. |
| `AUDIT_DB_PASSWORD` | Optional | `accessflow_audit` | Password for `AUDIT_DB_USER`. |
| `REDIS_URL` | Optional | `redis://localhost:6379` | Redis URL for token revocation, async events, ShedLock scheduler locks, and the rate limiters — the AI limits fail closed on a Redis outage (submissions go to human review), the service-account and API-connector limits fail open |

#### Security & Auth

| Variable | Required | Default | Description |
|----------|---------|---------|-------------|
| `ENCRYPTION_KEY` | ✓ | — | 32-byte hex AES-256-GCM key for datasource credential encryption |
| `JWT_PRIVATE_KEY` | ✓ | — | RSA-2048 PEM private key for JWT RS256 signing. Both PKCS#8 (`-----BEGIN PRIVATE KEY-----`) and the legacy PKCS#1 (`-----BEGIN RSA PRIVATE KEY-----`) form are accepted. |
| `ACCESSFLOW_JWT_ACCESS_TOKEN_EXPIRY` | Optional | `PT15M` | ISO-8601 duration for the access-token TTL |
| `ACCESSFLOW_JWT_REFRESH_TOKEN_EXPIRY` | Optional | `P7D` | ISO-8601 duration for the refresh-token TTL (`HttpOnly` cookie) |
| `AUDIT_HMAC_KEY` | Optional | derived | Hex-encoded HMAC-SHA256 key (≥ 32 bytes) used to chain `audit_log` rows. When unset, the audit module derives a per-deployment key from `ENCRYPTION_KEY` via HKDF-SHA256 and logs a single WARN. Rotating this key starts a new logical chain — historical rows continue to verify under the old key only. |
| `ACCESSFLOW_AUDIT_VERIFY_CHAIN_ON_STARTUP` | Optional | `false` | Post-restore integrity sweep (AF-458): when `true`, every organization's `audit_log` HMAC chain is verified on `ApplicationReadyEvent` and the outcome logged per org (INFO when intact, ERROR with the first bad row when broken). Never fails startup. Enable for the first boot after a database restore — see [Disaster Recovery](#disaster-recovery). |
| `ACCESSFLOW_COMPLIANCE_MAX_REPORT_PERIOD` | Optional | `P366D` | ISO-8601 duration. Largest period a single compliance report (AF-459) may span; a longer `from`/`to` window is rejected with `400 INVALID_REPORT_PERIOD`. The `DEPLOYMENT_METRICS` report (#986) is additionally bounded by the deployment-metrics service's fixed 366-day window, so raising this above `P366D` does not lengthen it. |
| `ACCESSFLOW_COMPLIANCE_MAX_ROWS` | Optional | `50000` | Hard cap on the number of executed-query snapshots a single compliance report or signed export scans — for `DEPLOYMENT_METRICS` (#986), the number of (pipeline, environment) rows computed; beyond it the report sets `truncated=true`. Compliance-export signing reuses the `JWT_PRIVATE_KEY` RS256 key pair — no separate signing key. |
| `ACCESSFLOW_COMPLIANCE_RESULT_EXPORT_MAX_ROWS` | Optional | `50000` | Hard cap on rows in a result-set CSV export (`GET /queries/{id}/results/export`, #626); a smaller policy `row_cap` wins. Beyond it the export sets `X-AccessFlow-Export-Truncated: true`. |
| `ACCESSFLOW_COMPLIANCE_RESULT_EXPORT_MAX_PDF_ROWS` | Optional | `5000` | Hard cap on rows in a result-set PDF export (#626) — PDF table rendering of huge result sets is expensive; the CSV cap governs everything else. |
| `ACCESSFLOW_POLICY_SIMULATION_MAX_ROWS` | Optional | `5000` | Hard cap on historical `query_requests` rows one policy simulation (AF-630) replays, newest first; beyond it the result sets `truncated=true` and every count is over the evaluated subset only. Far below the compliance cap because each row is re-parsed and evaluated **twice** — once against the current policy set, once with the draft applied. |
| `ACCESSFLOW_POLICY_SIMULATION_MAX_SAMPLES` | Optional | `100` | Hard cap on drill-down sample rows a policy simulation returns. The counts are the answer; the samples are the detail (and carry no SQL text). |
| `ACCESSFLOW_POLICY_SIMULATION_MAX_USER_IMPACTS` | Optional | `100` | Hard cap on entries in a policy simulation's per-user impact list, ordered by changed-query count descending. |
| `ACCESSFLOW_POLICY_SIMULATION_MAX_WINDOW` | Optional | `P90D` | ISO-8601 duration. Longest period a single policy simulation may span; a longer `from`/`to` window is rejected with `400 INVALID_SIMULATION_PERIOD`. |
| `CORS_ALLOWED_ORIGIN` | Optional | `http://localhost:5173` | Frontend origin for CORS policy |
| `ACCESSFLOW_OAUTH2_FRONTEND_CALLBACK_URL` | Optional | `${CORS_ALLOWED_ORIGIN}/auth/oauth/callback` | Where the OAuth2 success/failure handler redirects after the provider roundtrip. The frontend `OAuthCallbackPage` parses `?code=` or `?error=` from the query string. |
| `ACCESSFLOW_OAUTH2_EXCHANGE_CODE_TTL` | Optional | `PT1M` | ISO-8601 duration — TTL of the one-time exchange code in Redis. Codes are single-use; keep short. |
| `ACCESSFLOW_SAML_FRONTEND_CALLBACK_URL` | Optional | `${CORS_ALLOWED_ORIGIN}/auth/saml/callback` | Where the SAML success / failure handler redirects after the IdP roundtrip. The frontend `SamlCallbackPage` parses `?code=` or `?error=` from the query string. |
| `ACCESSFLOW_SAML_EXCHANGE_CODE_TTL` | Optional | `PT1M` | ISO-8601 duration — TTL of the one-time SAML exchange code in Redis (separate `saml:exchange:` namespace from OAuth2). |
| `ACCESSFLOW_SAML_SP_SIGNING_KEY_PEM` | Optional | — | PEM-encoded RSA private key for the SP. When set together with `ACCESSFLOW_SAML_SP_SIGNING_CERT_PEM`, takes precedence over the auto-generated keypair persisted in `saml_config`. The operator owns rotation. |
| `ACCESSFLOW_SAML_SP_SIGNING_CERT_PEM` | Optional | — | PEM-encoded SP X.509 certificate (paired with `ACCESSFLOW_SAML_SP_SIGNING_KEY_PEM`). When unset, AccessFlow auto-generates a self-signed RSA-2048 keypair on first SAML flow and persists the encrypted private key + cleartext cert into `saml_config` so it survives restarts. |

#### External Audit Sinks (SIEM & WORM, #628)

External audit sinks stream `audit_log` rows to SIEM / WORM destinations (Splunk HEC, syslog/CEF,
HMAC-signed HTTPS, S3 Object Lock). Sinks themselves are per-organization rows managed at
`/admin/audit-sinks`, not env config — these variables only tune the clustered-safe drain job.

| Variable | Required | Default | Description |
|----------|---------|---------|-------------|
| `ACCESSFLOW_AUDIT_SINKS_DRAIN_INTERVAL` | Optional | `PT30S` | ISO-8601 duration (`accessflow.audit.sinks.drain-interval`) — cadence of `AuditSinkDrainJob`, which drains pending audit rows to every enabled, due sink. |
| `ACCESSFLOW_AUDIT_SINKS_BATCH_SIZE` | Optional | `500` | Rows per delivery batch (`accessflow.audit.sinks.batch-size`); also the maximum row count of an S3 Object Lock segment. |
| `ACCESSFLOW_AUDIT_SINKS_MAX_BATCHES_PER_TICK` | Optional | `5` | Per-sink cap on batches drained in one tick (`accessflow.audit.sinks.max-batches-per-tick`), bounding how long one tick can spend on a sink with a large backlog. |

**S3 Object Lock prerequisite.** An `S3_OBJECT_LOCK` sink requires a bucket created with
versioning **and** Object Lock enabled — Object Lock cannot be switched on for an existing plain
bucket (`aws s3api create-bucket --object-lock-enabled-for-bucket ...`). The IAM principal behind
the sink's credentials needs `s3:PutObject` and `s3:PutObjectRetention`. Retention mode
`GOVERNANCE` allows privileged principals (`s3:BypassGovernanceRetention`) to override the lock;
`COMPLIANCE` (the default) is immutable for everyone — including the bucket owner and AWS — until
the retention period expires, so size `retention_days` deliberately.

#### Secrets Manager (AF-448)

Optional external secret stores for datasource credentials. All providers are **off by default**
— when a provider is enabled, a datasource credential field (`password`,
each `read_replicas[].password`, `api_key`, `private_key_passphrase`) may hold a secret reference
(`vault:<mount>/<path>#<field>` / `aws:<name-or-arn>[#jsonField]` / `azure:<secret-name>`)
that is stored verbatim and resolved through the store at credential-use time instead of the
local `ENCRYPTION_KEY` AES layer. Enabling a provider with missing required settings aborts
startup with an explicit message. See [docs/07-security.md → External secret
stores](07-security.md) for reference syntax, audit, and rotation semantics.

| Variable | Required | Default | Description |
|----------|---------|---------|-------------|
| `ACCESSFLOW_SECRETS_VAULT_ENABLED` | Optional | `false` | Enable the HashiCorp Vault store. |
| `ACCESSFLOW_SECRETS_VAULT_URI` | With Vault | — | Vault base URI, e.g. `https://vault.internal:8200`. Custom CAs go into the JVM truststore. |
| `ACCESSFLOW_SECRETS_VAULT_AUTH_METHOD` | Optional | `TOKEN` | `TOKEN`, `APPROLE`, or `KUBERNETES`. AppRole and Kubernetes login tokens are renewed / re-acquired automatically. |
| `ACCESSFLOW_SECRETS_VAULT_TOKEN` | With `TOKEN` | — | Static Vault token. |
| `ACCESSFLOW_SECRETS_VAULT_APP_ROLE_ID` / `ACCESSFLOW_SECRETS_VAULT_APP_ROLE_SECRET_ID` | With `APPROLE` | — | AppRole role id + secret id. |
| `ACCESSFLOW_SECRETS_VAULT_KUBERNETES_ROLE` | With `KUBERNETES` | — | Vault Kubernetes-auth role bound to the pod's service account (JWT read from the standard token file). |
| `ACCESSFLOW_SECRETS_VAULT_KUBERNETES_AUTH_PATH` | Optional | `kubernetes` | Mount path of the Kubernetes auth method. |
| `ACCESSFLOW_SECRETS_VAULT_KV_VERSION` | Optional | `2` | KV secrets-engine version used to build read paths (`2` inserts `/data/` after the mount). |
| `ACCESSFLOW_SECRETS_VAULT_NAMESPACE` | Optional | — | Vault Enterprise namespace (`X-Vault-Namespace` header). |
| `ACCESSFLOW_SECRETS_AWS_ENABLED` | Optional | `false` | Enable the AWS Secrets Manager store. |
| `ACCESSFLOW_SECRETS_AWS_REGION` | Optional | SDK chain | AWS region; when unset the SDK default chain applies (env vars, IRSA, instance profile). |
| `ACCESSFLOW_SECRETS_AWS_ACCESS_KEY_ID` / `ACCESSFLOW_SECRETS_AWS_SECRET_ACCESS_KEY` | Optional | SDK chain | Explicit static credentials; leave unset to use the ambient identity (recommended on EKS/EC2). |
| `ACCESSFLOW_SECRETS_AWS_ENDPOINT_OVERRIDE` | Optional | — | Custom endpoint (LocalStack, VPC endpoint). |
| `ACCESSFLOW_SECRETS_AZURE_ENABLED` | Optional | `false` | Enable the Azure Key Vault store. |
| `ACCESSFLOW_SECRETS_AZURE_VAULT_URL` | With Azure | — | Key Vault URL, e.g. `https://myvault.vault.azure.net`. |
| `ACCESSFLOW_SECRETS_AZURE_TENANT_ID` / `ACCESSFLOW_SECRETS_AZURE_CLIENT_ID` / `ACCESSFLOW_SECRETS_AZURE_CLIENT_SECRET` | Optional | `DefaultAzureCredential` | Explicit client-secret credential; leave unset to use workload identity / managed identity (recommended on AKS). |

#### Langfuse Integration

Per-organization Langfuse credentials and toggles live in the `langfuse_config` table (managed from `/admin/langfuse`), not in env. These variables only set deployment-wide defaults for the outbound Langfuse client.

| Variable | Required | Default | Description |
|----------|---------|---------|-------------|
| `ACCESSFLOW_LANGFUSE_DEFAULT_HOST` | Optional | `https://cloud.langfuse.com` | Default Langfuse host pre-filled when a per-org config omits its own host. Point at a self-hosted Langfuse for on-prem. |
| `ACCESSFLOW_LANGFUSE_PROMPT_CACHE_TTL` | Optional | `PT60S` | ISO-8601 duration a Langfuse-managed analyzer prompt is cached before re-fetch. |
| `ACCESSFLOW_LANGFUSE_CONNECT_TIMEOUT` | Optional | `PT5S` | Connect timeout for the Langfuse ingestion / prompt API client. |
| `ACCESSFLOW_LANGFUSE_REQUEST_TIMEOUT` | Optional | `PT10S` | Read timeout for the Langfuse ingestion / prompt API client. |

#### Release Update Check (#836)

A self-hosted install can learn that a newer **stable** release exists. The backend fetches the static manifest `https://accessflow.io/version.json` (`{"version","released_at","changelog_url"}`) lazily and off the request path, at most once per `ACCESSFLOW_UPDATES_TTL`, and every signed-in user sees the result as a version chip under the sidebar logo that links to the changelog. **What leaves the network:** a single unauthenticated `GET` for that JSON file — no install identifier, no telemetry, no request body; nothing about the install is sent. Any network or parse failure degrades silently to "unknown". Set `ACCESSFLOW_UPDATES_ENABLED=false` on air-gapped installs to guarantee no outbound call at all.

| Variable | Required | Default | Description |
|----------|---------|---------|-------------|
| `ACCESSFLOW_UPDATES_ENABLED` | Optional | `true` | `false` disables the check entirely: `GET /api/v1/system/update-status` answers `UNKNOWN` and no request leaves the process. |
| `ACCESSFLOW_UPDATES_URL` | Optional | `https://accessflow.io/version.json` | The manifest URL. A fork or an internal mirror points this at its own `version.json`; the `changelog_url` inside it is what the UI links to. |
| `ACCESSFLOW_UPDATES_TTL` | Optional | `PT24H` | ISO-8601 duration a fetched (or failed) result is served from memory before the next background refresh. Per replica — each backend keeps its own snapshot. |
| `ACCESSFLOW_UPDATES_TIMEOUT` | Optional | `PT5S` | Connect and read timeout for that single `GET`. |

#### RAG Knowledge Base (AF-336)

Per-`ai_config` RAG settings (store type, top-K, threshold, embedding model, knowledge documents) are managed from `/admin/ai-configs`, not in env. These variables are deployment-wide.

| Variable | Required | Default | Description |
|----------|---------|---------|-------------|
| `ACCESSFLOW_RAG_PGVECTOR_ENABLED` | Optional | `true` | When `false`, the deployment opts out of the in-app pgvector store entirely: no extension provisioning is attempted, the `vector_store` migration (V69) is skipped, and PGVECTOR RAG is disabled. External Qdrant RAG is unaffected. The application always starts regardless of this flag. |
| `ACCESSFLOW_RAG_PGVECTOR_AUTO_PROVISION` | Optional | `true` | Best-effort `CREATE EXTENSION IF NOT EXISTS vector` before migrating, so a DB role that may create extensions needs no separate superuser init step. Set `false` to leave provisioning to the operator (an already-installed extension is still detected and used). |
| `ACCESSFLOW_RAG_PGVECTOR_DIMENSIONS` | Optional | `1536` | Embedding dimension of the in-app pgvector `vector_store` column. **Set before the first migration** — it fixes the `vector(N)` column type (Flyway V69 placeholder). Must match the embedding model's output dimension (e.g. 1536 for OpenAI `text-embedding-3-small`, 768 for Ollama `nomic-embed-text`). **Voyage AI cannot use the default:** its models emit 256 / 512 / 1024 / 2048 and never 1536, so an install that intends to embed with Voyage must either set this to one of those widths before its first migration, or pair Voyage with an external Qdrant store. AccessFlow refuses the impossible combination when the AI configuration is saved rather than when ingestion first runs. |
| `ACCESSFLOW_RAG_CHUNK_SIZE` | Optional | `800` | Token chunk size used when splitting a knowledge document for embedding. |
| `ACCESSFLOW_RAG_MAX_DOCUMENT_CHARS` | Optional | `100000` | Maximum character length of a single knowledge document accepted for ingestion. |

#### In-app Help Agent (AF-899)

Whether the help agent is on, which `ai_config` answers with it, and its retrieval tunables are
per-organization settings managed from `/admin/help-agent`, not in env. These eight are
deployment-wide: three about *indexing* the bundled documentation corpus, one about how often stored
conversations are swept for expiry, and four about the optional remote corpus refresh.

| Variable | Required | Default | Description |
|----------|---------|---------|-------------|
| `ACCESSFLOW_HELP_AGENT_INDEX_ON_STARTUP` | Optional | `true` | Index the bundled documentation corpus for every organization with the help agent enabled, once the application is ready — this is what makes an upgrade re-embed the documentation the new build ships. The pass runs off the startup thread, and an install with the agent switched off does nothing at all (the work list is "organizations with the agent enabled", which is empty). Set `false` to keep a slow local embedding backend from doing minutes of work on every restart; `POST /api/v1/admin/help-agent/reindex` still works. |
| `ACCESSFLOW_HELP_AGENT_INDEX_BATCH_SIZE` | Optional | `64` | Documentation chunks sent per embedding call while indexing. The bundled corpus is ~510 chunks in total; sending them in one call exceeds the request size OpenAI accepts and exhausts memory on a local Ollama, hence the default of 64 per call. Lower it for a memory-constrained embedding backend. |
| `ACCESSFLOW_HELP_AGENT_INDEX_LOCK_AT_MOST_FOR` | Optional | `PT30M` | ISO-8601 duration one replica may hold the indexing lock for one organization, so a multi-replica deployment indexes each organization once rather than once per replica. Set it well above the expected pass duration: the Redis key expires after it even if the JVM dies mid-pass, and a CPU-only Ollama embeds the corpus in minutes, not seconds. |
| `ACCESSFLOW_HELP_AGENT_RETENTION_POLL_INTERVAL` | Optional | `PT6H` | ISO-8601 duration between passes of `HelpChatRetentionJob`, which deletes help conversations past their organization's `help_agent_config.retention_days` (default 90 days). This is only how *often* expiry is checked — how long transcripts are kept is the per-organization admin setting. The sweep covers every organization that has configured the agent, enabled or not, so switching the agent off does not freeze already-stored transcripts. |
| `ACCESSFLOW_HELP_CORPUS_REMOTE_REFRESH_ENABLED` | Optional | `false` | Fetch a newer documentation corpus published between application releases, instead of only using the one bundled in the jar. **Off by default, and leaving it off is a defensible choice** — see the rationale below. |
| `ACCESSFLOW_HELP_CORPUS_INDEX_URL` | Optional | `https://bablsoft.github.io/accessflow/help-corpus/help-corpus-index.json` | The pointer file naming the newest published corpus: `{version, corpusVersion, url, sha256}`. Only GA releases move it — a pre-release publishes its versioned bundle and leaves the pointer on the last stable one. Point it at an internal mirror to serve the bundle yourself; the pinned `sha256` is verified either way. Read only when the refresh is switched on. |
| `ACCESSFLOW_HELP_CORPUS_CACHE_DIR` | Optional | `${user.home}/.accessflow/help-corpus` | Where verified corpus archives are kept, so a restart does not re-download one. The Helm chart sets this to a `help-corpus/` sub-directory of the driver-cache volume rather than mounting a second one, for the same reason `ACCESSFLOW_DRIVER_CACHE` exists at all: `~/.accessflow` is not writable under `runAsUser 1000`. A cached archive is re-hashed against the pinned value on every pass, not only when it was first written. |
| `ACCESSFLOW_HELP_CORPUS_OFFLINE` | Optional | `false` | When `true`, nothing leaves the process for a corpus whatever `ACCESSFLOW_HELP_CORPUS_REMOTE_REFRESH_ENABLED` says — the air-gap switch, matching `ACCESSFLOW_DRIVERS_OFFLINE`. |

The lock is keyed per organization (`helpCorpusIndex:<help_agent_config id>`), so organizations index
independently — one tenant's slow pass never delays another's. Two passes for the **same**
organization do contend, and the loser is dropped rather than queued: it is logged at `INFO`, and
nothing is written to `index_error`, because the winner is doing exactly the same work. The only case
where that is visible is pressing Re-index twice in quick succession; the first press is the one that
runs.

**Budget the tokens before you enable it.** A turn's prompt is the system preamble (~470 tokens),
the retrieved excerpts — `top_k` × ~340 tokens, so ~2,000 at the default 6, or the ~2,600-token
quick-reference block instead when retrieval is unavailable — and the replayed conversation, which
dominates: `max_history_turns` 8 means up to 16 messages, each truncated at `max_question_chars`
(2,000 characters, ~500 tokens). A **busy** conversation at the defaults therefore reaches roughly
**8,300 prompt tokens**, plus the answer itself; a short one costs a third of that. On GPT-4o
(pricing as of September 2026: $2.50 per million input tokens, $10 per million output) a busy turn is
around **$0.03, or about $30 per 1,000 turns** — re-check current pricing before you budget on it.
A local Ollama costs only the hardware. These tokens count against
`ACCESSFLOW_AI_RATE_LIMIT_TOKENS_PER_MONTH` alongside query analysis (see below), so a monthly budget
sized for SQL analysis alone will be reached sooner. Lower `top_k`, `max_history_turns` and
`max_question_chars` on the `help_agent_config` row to reduce the per-turn cost.

##### Remote corpus refresh, and why it is off

The corpus is bundled in the backend jar, so an install always answers from the documentation for the
version it is actually running, air-gapped, with no outbound call. The refresh exists for exactly one
case: a **documentation correction** published between application releases, reaching an install that
is not being upgraded.

It is off by default because the failure mode of the alternative is worse than the problem it solves.
A corpus published after your version describes a UI you do not have — and the agent will describe it
confidently, with citations. Staleness is visible ("that section is from the last release"); a
confident wrong answer is not. Turn it on when documentation accuracy between upgrades matters more
than that risk, and leave it off otherwise.

What it does when switched on, once per replica at startup, before the indexing pass — and
independently of `ACCESSFLOW_HELP_AGENT_INDEX_ON_STARTUP`, since turning startup indexing off is
about not embedding on every restart, and the admin re-index button should still find a current
corpus. An install that opts into the refresh therefore makes this call at every startup, whether or
not indexing follows it:

1. Fetches the index at `ACCESSFLOW_HELP_CORPUS_INDEX_URL` and compares its `corpusVersion` with the
   one already active. Equal means no download at all.
2. Downloads the archive it names into `ACCESSFLOW_HELP_CORPUS_CACHE_DIR` — streamed to a `.part`
   sibling under a hard size cap, hashed as a complete file, deleted on any mismatch, and moved
   atomically into place only once it matches the pinned `sha256`.
3. Verifies the corpus *inside* the archive exactly as the bundled one is verified: manifest digests,
   the content-derived `corpusVersion`, the chunk count, and a refusal of any bundle whose
   `schemaVersion` this build does not understand.
4. Activates it, at which point the ordinary re-ingestion path sees a changed `corpusVersion` and
   re-embeds — the same mechanism an upgrade uses, not a second one.

**No failure here can cost an install its help agent.** An unreachable host, a non-2xx answer, an
oversized or truncated body, a checksum mismatch, an unwritable cache directory or a corpus from a
newer AccessFlow all log at `WARN` and leave the bundled corpus in use.

Refresh is per replica, not per cluster: each JVM holds its own corpus, so there is nothing to share.
A replica whose refresh fails keeps the bundled corpus and may re-index a scope a refreshed replica
already indexed — the same transient churn a rolling upgrade produces, converging once every replica
holds the same corpus. It is one more reason the default is off.

**Air-gapped installs** should set `ACCESSFLOW_HELP_CORPUS_OFFLINE=true` alongside the existing
`ACCESSFLOW_DRIVERS_OFFLINE=true` and `ACCESSFLOW_UPDATES_ENABLED=false`. Those three cover every
request AccessFlow starts on its own initiative; they say nothing about the integrations *you*
configure, which keep calling out as configured — an AI provider (including the one answering help
questions, unless it is a self-hosted model), an IdP, an external secrets manager, a notification
channel, a ticketing system. The help agent's corpus keeps working from the bundle either way. See
[14-connectors.md → Persistence and air-gap](./14-connectors.md#persistence-and-air-gap).

##### pgvector for RAG

The in-app `PGVECTOR` store needs the PostgreSQL `vector` extension. Because `vector` is not a trusted extension and the application DB role is not a superuser, the extension is provisioned by a **superuser init step**, not by Flyway (which creates only the `vector_store` table, V69):

- **Docker Compose** — the Postgres image is `pgvector/pgvector:pg18` and [`deploy/postgres-init/02-pgvector.sql`](../deploy/postgres-init/02-pgvector.sql) (`CREATE EXTENSION IF NOT EXISTS vector;`) runs once on first volume init (mounted into `/docker-entrypoint-initdb.d`).
- **Helm** — the backend's `audit-role-provisioner` initContainer runs `CREATE EXTENSION IF NOT EXISTS vector;` as the postgres admin before Flyway. The bundled bitnami/postgresql image ships pgvector. Its `vector.so` is compiled with AVX-512, though — see [pgvector on CPUs without AVX-512](#pgvector-on-cpus-without-avx-512) below.
- **External / managed Postgres** — install the `vector` extension on the AccessFlow database yourself before the backend boots, or rely on auto-provisioning if the AccessFlow DB role may create extensions.

##### pgvector on CPUs without AVX-512

The bitnami/postgresql image bundled by the Helm chart ships a `vector.so` compiled with AVX-512 instructions. On hosts without AVX-512 (e.g. AMD EPYC Rome, older Intel Xeons) every HNSW index build or vector operation kills the PostgreSQL backend with `terminated by signal 4: Illegal instruction` — Flyway's `vector_store` index (and a `pg_restore` that rebuilds it) fails, and the in-app RAG and help assistant break.

The chart avoids this by default with `postgresql.pgvectorPortable.enabled=true`: a `pgvector-portable` initContainer copies the portable `vector.so` from the official `docker.io/pgvector/pgvector:0.8.7-pg18` image (`postgresql.pgvectorPortable.image.*`) into an `emptyDir`, which is mounted over `/opt/bitnami/postgresql/lib/vector.so`. The extension's SQL scripts stay the ones shipped in the bitnami image.

- Keep `postgresql.pgvectorPortable.image.tag` on the same pgvector version and PostgreSQL major as the bitnami image; `postgresql.pgvectorPortable.sourcePath` is the library's path inside that image.
- Air-gapped installs must mirror the pgvector image as well and set `postgresql.pgvectorPortable.image.repository`.
- The overlay lives in `postgresql.primary.initContainers`, `postgresql.primary.extraVolumes` and `postgresql.primary.extraVolumeMounts`. Overriding any of those lists replaces the chart's entries — copy them from `values.yaml` into your override, or disable the toggle.
- Setting `postgresql.pgvectorPortable.enabled=false` restores the stock library; do so only on AVX-512 hardware. Docker Compose already uses the portable `pgvector/pgvector` image, and external PostgreSQL is unaffected.

The extension exists regardless of whether any org actually enables RAG (the empty `vector_store` table is negligible overhead). The external `QDRANT` backend needs no Postgres extension — vectors live in Qdrant.

**Graceful degradation when pgvector is unavailable.** The application no longer fails to start when the `vector` extension is missing (AF-336). At startup, before Flyway runs, a migration strategy best-effort runs `CREATE EXTENSION IF NOT EXISTS vector` (unless `ACCESSFLOW_RAG_PGVECTOR_AUTO_PROVISION=false`) and then detects whether the type is usable:

- **Available** → migrations run normally; the `vector_store` table is additionally created if it is missing (self-healing the case where pgvector is installed only *after* a degraded first boot).
- **Unavailable** (or `ACCESSFLOW_RAG_PGVECTOR_ENABLED=false`) → V69 is recorded as applied without executing it, `knowledge_document` is created by the idempotent `V73` migration, the `vector_store` table is omitted, and the in-app PGVECTOR store is disabled. A `WARN` is logged, `GET /admin/ai-configs/rag/capabilities` reports `pgvector_available: false`, the admin UI shows a banner on the RAG settings, and PGVECTOR ingestion / connection tests return `400 RAG_CONFIG_INVALID`. Enabling the in-app help agent with retrieval on a PGVECTOR configuration is refused the same way (`400 HELP_AGENT_CONFIG_INVALID`) — and it names *which* of the two cases you are in, since installing the extension and clearing `ACCESSFLOW_RAG_PGVECTOR_ENABLED=false` are different fixes. External Qdrant RAG continues to work. Install the extension (or use a pgvector-enabled image) and restart to enable PGVECTOR.

#### AI Rate Limit & Cost Budget (AF-55)

Per-organization guardrails enforced before **every** AI provider call — every `AiAnalyzerStrategy` call (editor preview analysis, text-to-SQL, and the async submitted-query analysis) and every in-app help-chat turn — so a runaway editor or compromised account cannot drain the provider API key / monthly budget. The per-minute limit uses a Redis fixed-window counter (reusing the JWT/ShedLock Redis); the monthly budget sums `prompt_tokens + completion_tokens` from the org's `ai_analyses` rows in the current calendar month. When a limit is exceeded the synchronous preview / text-to-SQL paths return **HTTP 429**, while the async path records a sentinel `CRITICAL` analysis row (`summary = "AI budget exhausted"` / `"AI rate limit exceeded"`). Both bind under `accessflow.ai.rate-limit.*`.

**When Redis is unreachable the AI rate limits fail closed.** The AI call is refused rather than made unmetered. While the per-minute limit is on, every query, API request and deployment that would get an AI analysis goes to human review instead — a query records a `CRITICAL` `"AI rate limiter unavailable"` analysis row — so it loses its automatic decision (routing policies, auto-approval) and a deployment that normally releases on its own waits for a reviewer. Hard rejects decided before the analysis (a bytes-scanned cap or data budget) still reject. Editor preview and text-to-SQL answer **HTTP 503**. Help chat answers **HTTP 503** during any Redis outage, whatever this setting, because its per-user limit cannot be switched off. The choice for an operator: run Redis highly available, accept a review backlog for the length of an outage, or set `ACCESSFLOW_AI_RATE_LIMIT_REQUESTS_PER_MINUTE` to `0` so analysis no longer depends on Redis and runs unmetered.

| Variable | Required | Default | Description |
|----------|---------|---------|-------------|
| `ACCESSFLOW_AI_RATE_LIMIT_REQUESTS_PER_MINUTE` | Optional | `30` | Per-organization request cap per minute across all AI paths, in-app help chat included. A value `<= 0` disables the per-minute limit. Help chat additionally applies its own per-user cap on top, so one user cannot spend this whole allowance — see `help_agent_config.per_user_requests_per_minute`. **Fails closed:** while this is on and Redis is unreachable, AI analysis is refused and submissions go to human review (see above). |
| `ACCESSFLOW_AI_RATE_LIMIT_TOKENS_PER_MONTH` | Optional | `0` | Per-organization monthly token budget (summed `prompt_tokens + completion_tokens` over the current calendar month). Counts query analysis **and** in-app help chat, which spend the same provider key — help turns are summed from `help_chat_messages` rather than `ai_analyses`, so they never appear in the admin AI-analyses history. **Caveat:** the help half sums rows that still exist, and `HelpChatRetentionJob` deletes them, so a `help_agent_config.retention_days` below ~31 leaves the budget seeing only the retained window (at 7 days an organization can spend roughly four times the ceiling on help chat). The 90-day default is clear of this; keep `retention_days` at 31 or more if the budget must be binding. `0` (the default) = unlimited / opt-in; a value `<= 0` disables the budget. |

#### Behavioural Anomaly Detection (UBA, AF-383)

Deployment-wide tuning for the `ai` module's `BehaviorAnomalyDetectionJob`, which builds rolling per-`(user, datasource)` behavioural baselines from `audit_log` metadata and flags out-of-pattern activity. All bind under `accessflow.ai.anomaly.*`.

| Variable | Required | Default | Description |
|----------|---------|---------|-------------|
| `ACCESSFLOW_AI_ANOMALY_DETECTION_POLL_INTERVAL` | Optional | `PT15M` | ISO-8601 duration. Cadence at which `BehaviorAnomalyDetectionJob` rebuilds baselines and runs detection. ShedLock makes it safe under horizontal scaling. |
| `ACCESSFLOW_AI_ANOMALY_LOOKBACK_WINDOW` | Optional | `PT1H` | ISO-8601 duration. The aggregation window the baseline advances over each cycle (one observation per window). |
| `ACCESSFLOW_AI_ANOMALY_Z_SCORE_THRESHOLD` | Optional | `3.0` | Z-score above which a scalar feature (query count, distinct tables, rows returned, error rate) is flagged. |
| `ACCESSFLOW_AI_ANOMALY_IQR_MULTIPLIER` | Optional | `1.5` | IQR multiplier for the robust fallback used when the baseline standard deviation is degenerate. |
| `ACCESSFLOW_AI_ANOMALY_MIN_SAMPLE_SIZE` | Optional | `7` | Cold-start guard: number of baseline windows required before detection activates for a `(user, datasource)`. |
| `ACCESSFLOW_AI_ANOMALY_MAX_BASELINE_SAMPLES` | Optional | `90` | Cap on the rolling per-feature observation series retained in each baseline. |
| `ACCESSFLOW_AI_ANOMALY_OFF_HOURS_THRESHOLD` | Optional | `0.02` | Minimum baseline frequency for an active-hour bucket below which a query landing in it is flagged as off-hours. |
| `ACCESSFLOW_AI_ANOMALY_SUMMARY_ENABLED` | Optional | `true` | When `true`, the bound `ai_config` analyzer generates a natural-language explanation per anomaly (fully fail-safe — a failed or disabled summary never blocks detection). |

#### Approval Prediction (AF-645)

Tuning for approval-outcome prediction: a per-organization logistic model retrained over the org's decided-query history, serving advisory approval-likelihood predictions only when a holdout quality gate passes. Retraining is driven by the clustered-safe `ApprovalPredictionTrainingJob`, so only one replica retrains per tick. All bind under `accessflow.ai.approval-prediction.*`.

| Variable | Required | Default | Description |
|----------|---------|---------|-------------|
| `ACCESSFLOW_AI_APPROVAL_PREDICTION_ENABLED` | Optional | `true` | Master switch for the whole feature (training and serving). Advisory and cheap, hence on by default. Note that `false` does not make the feature inert: no model is trained and no query is scored, but each query entering review still gets one `approval_predictions` row with `skipped_reason=DISABLED`, so the UI can say why rather than showing nothing. |
| `ACCESSFLOW_AI_APPROVAL_PREDICTION_RETRAIN_POLL_INTERVAL` | Optional | `P1D` | ISO-8601 duration. Cadence at which `ApprovalPredictionTrainingJob` retrains every non-disabled organization's model. ShedLock makes it safe under horizontal scaling — one replica per run. The timer is per-replica and starts at context refresh, so a multi-replica cluster may retrain more than once per period; retraining is deterministic, so the extra passes reproduce the same model. |
| `ACCESSFLOW_AI_APPROVAL_PREDICTION_MIN_TRAINING_SAMPLES` | Optional | `50` | Cold-start guard: decided queries an org must have inside the lookback before a model is trained. |
| `ACCESSFLOW_AI_APPROVAL_PREDICTION_TRAINING_LOOKBACK` | Optional | `P180D` | ISO-8601 duration. How far back the training data reaches. |
| `ACCESSFLOW_AI_APPROVAL_PREDICTION_HOLDOUT_FRACTION` | Optional | `0.2` | Fraction of samples held out for evaluation (exclusive `0..1` range; out-of-range values fall back to the default). |
| `ACCESSFLOW_AI_APPROVAL_PREDICTION_MIN_AUC_TO_SERVE` | Optional | `0.65` | Quality gate: holdout AUC below which the trained model never serves predictions. |
| `ACCESSFLOW_AI_APPROVAL_PREDICTION_L2_LAMBDA` | Optional | `0.01` | L2 regularization strength for the logistic-regression training. `0` disables regularization. |
| `ACCESSFLOW_AI_APPROVAL_PREDICTION_MAX_ITERATIONS` | Optional | `500` | Gradient-descent iteration cap per training run. |

#### Customer-DB Proxy (HikariCP + Execution)

| Variable | Required | Default | Description |
|----------|---------|---------|-------------|
| `ACCESSFLOW_PROXY_CONNECTION_TIMEOUT` | Optional | `30s` | HikariCP `connectionTimeout` for customer-DB pools |
| `ACCESSFLOW_PROXY_IDLE_TIMEOUT` | Optional | `10m` | HikariCP `idleTimeout` |
| `ACCESSFLOW_PROXY_MAX_LIFETIME` | Optional | `30m` | HikariCP `maxLifetime` |
| `ACCESSFLOW_PROXY_LEAK_DETECTION_THRESHOLD` | Optional | `0s` | HikariCP leak-detection threshold (`0s` disables) |
| `ACCESSFLOW_PROXY_SESSION_RESET_ON_BORROW` | Optional | `true` | Clears a pooled customer-database session before each governed statement, so a session setting one statement changed (`search_path`, the session role) never reaches the next. PostgreSQL only: one `DISCARD ALL` round trip per statement. If the reset fails the statement is not run. Set to `false` only for a server that speaks the PostgreSQL protocol but has no `DISCARD ALL`; see [07-security.md](07-security.md#sql-injection-prevention) |
| `ACCESSFLOW_PROXY_EXECUTION_MAX_ROWS` | Optional | `10000` | Hard cap on rows returned by a single query execution |
| `ACCESSFLOW_PROXY_EXECUTION_STATEMENT_TIMEOUT` | Optional | `30s` | Statement-level timeout applied to customer-DB JDBC statements |
| `ACCESSFLOW_PROXY_ESTIMATE_TIMEOUT` | Optional | `PT5S` | Statement timeout for the automatic pre-flight cost estimate (AF-624) — the async EXPLAIN + affected-row COUNT run after each submission, and the EXPLAIN behind the editor's AI analysis preview, use this tighter bound instead of the full execution statement timeout |
| `ACCESSFLOW_PROXY_EXECUTION_DEFAULT_FETCH_SIZE` | Optional | `1000` | Default JDBC fetch size. Not used for a `SELECT` with a MySQL or MariaDB driver, which hands over one row at a time |
| `ACCESSFLOW_PROXY_EXECUTION_INSERT_BATCH_CHUNK_SIZE` | Optional | `1000` | Rows per JDBC `executeBatch()` flush when a `BEGIN…COMMIT` envelope's homogeneous single-row INSERTs are batched (AF-457) |
| `ACCESSFLOW_PROXY_EXECUTION_MAX_RESULT_BYTES` | Optional | `52428800` | Per-result byte cap enforced while materializing SELECT rows (#49); when exceeded the result is truncated with `truncated_reason=BYTE_LIMIT`. Relational JDBC path only |
| `ACCESSFLOW_PROXY_EXECUTION_MAX_CONCURRENT` | Optional | `32` | Global budget of in-flight query executions across all datasources (#49); per-datasource concurrency stays bounded by the HikariCP pool size |
| `ACCESSFLOW_PROXY_EXECUTION_ACQUIRE_TIMEOUT` | Optional | `5s` | How long an overflow execution waits for a concurrency permit before being rejected with `503 QUERY_CONCURRENCY_LIMIT` (#49) |
| `ACCESSFLOW_PROXY_CACHE_ENABLED` | Optional | `true` | Deployment-wide kill-switch for the opt-in SELECT result cache (AF-457); the real gate is each datasource's `result_cache_enabled` flag |
| `ACCESSFLOW_PROXY_CACHE_DEFAULT_TTL` | Optional | `PT60S` | Result-cache TTL used when a datasource opts in without its own `result_cache_ttl_seconds` |
| `ACCESSFLOW_PROXY_CACHE_MAX_ENTRY_BYTES` | Optional | `1000000` | Serialized-size cap per cached SELECT result; larger results are never cached |
| `ACCESSFLOW_PROXY_REPLICA_PROBE_INTERVAL` | Optional | `PT30S` | Cadence of the per-node read-replica health prober (AF-457) |
| `ACCESSFLOW_PROXY_REPLICA_PROBE_TIMEOUT` | Optional | `PT5S` | JDBC `isValid` timeout per replica endpoint probe |
| `ACCESSFLOW_PROXY_REPLICA_COOLDOWN` | Optional | `PT30S` | How long a failed replica endpoint sits out of the read rotation before a half-open retry |
| `ACCESSFLOW_PROXY_ENGINES_<ID>_<KEY>` | Optional | — | Generic per-engine plugin tuning (AF-418): binds `accessflow.proxy.engines.<connector-id>.*` and is passed verbatim into the engine's `QueryEngineContext` config map. Key names are each engine's own contract (`_`/`.` in `<KEY>` normalize to `-`, e.g. `ACCESSFLOW_PROXY_ENGINES_MONGODB_CONNECT_TIMEOUT` → `connect-timeout`); generic env vars override the `application.yml` defaults |
| `ACCESSFLOW_PROXY_MONGO_CONNECT_TIMEOUT` | Optional | `PT10S` | Connect timeout for the per-MongoDB-datasource native `MongoClient` (MongoDB-only; relational pools use `ACCESSFLOW_PROXY_CONNECTION_TIMEOUT`). Legacy alias for `accessflow.proxy.engines.mongodb.connect-timeout` — still fully supported |
| `ACCESSFLOW_PROXY_MONGO_SERVER_SELECTION_TIMEOUT` | Optional | `PT10S` | MongoDB server-selection timeout. Legacy alias for `accessflow.proxy.engines.mongodb.server-selection-timeout` |
| `ACCESSFLOW_PROXY_MONGO_MAX_POOL_SIZE` | Optional | `10` | Max connections in the native MongoDB driver's internal pool. Legacy alias for `accessflow.proxy.engines.mongodb.max-pool-size` |
| `ACCESSFLOW_PROXY_ENGINES_COUCHBASE_CONNECT_TIMEOUT` | Optional | `PT10S` | Connect timeout for the per-Couchbase-datasource native `Cluster` (Couchbase-only; relational pools use `ACCESSFLOW_PROXY_CONNECTION_TIMEOUT`). Generic AF-418 lane — no legacy alias |
| `ACCESSFLOW_PROXY_ENGINES_COUCHBASE_WAIT_UNTIL_READY_TIMEOUT` | Optional | `PT10S` | How long a freshly opened Couchbase cluster waits for the datasource bucket to be ready before the first query |
| `ACCESSFLOW_PROXY_ENGINES_COUCHBASE_SCAN_CONSISTENCY` | Optional | `request-plus` | SQL++ scan consistency: `request-plus` (reads observe mutations submitted before the query — the predictable default for a governance proxy) or `not-bounded` (Couchbase's own default, faster under load) |
| `ACCESSFLOW_PROXY_ENGINES_REDIS_CONNECT_TIMEOUT` | Optional | `PT5S` | Connect timeout for the per-Redis-datasource native Jedis client (Redis-only; relational pools use `ACCESSFLOW_PROXY_CONNECTION_TIMEOUT`). Generic AF-418 lane — no legacy alias |
| `ACCESSFLOW_PROXY_ENGINES_REDIS_SOCKET_TIMEOUT` | Optional | `PT5S` | Socket-read timeout for Redis commands; bounds per-command latency (the key-value engine has no per-query statement timeout) |
| `ACCESSFLOW_PROXY_ENGINES_REDIS_MAX_POOL_SIZE` | Optional | `10` | Max connections in the native Jedis pool for a Redis datasource |
| `ACCESSFLOW_PROXY_ENGINES_CASSANDRA_CONNECT_TIMEOUT` | Optional | `PT10S` | Connect timeout for the per-Cassandra-datasource native `CqlSession` (Cassandra-only; relational pools use `ACCESSFLOW_PROXY_CONNECTION_TIMEOUT`). Generic AF-418 lane — no legacy alias |
| `ACCESSFLOW_PROXY_ENGINES_CASSANDRA_REQUEST_TIMEOUT` | Optional | `PT10S` | Default CQL request timeout for Cassandra datasources; the host overrides it per statement with the computed statement timeout |
| `ACCESSFLOW_PROXY_ENGINES_SCYLLADB_CONNECT_TIMEOUT` | Optional | `PT10S` | Connect timeout for the per-ScyllaDB-datasource native `CqlSession` (ScyllaDB-only; separate config lane from Cassandra, same defaults). Generic AF-418 lane — no legacy alias |
| `ACCESSFLOW_PROXY_ENGINES_SCYLLADB_REQUEST_TIMEOUT` | Optional | `PT10S` | Default CQL request timeout for ScyllaDB datasources; the host overrides it per statement with the computed statement timeout |
| `ACCESSFLOW_PROXY_ENGINES_ELASTICSEARCH_CONNECT_TIMEOUT` | Optional | `PT10S` | Connect timeout for the per-Elasticsearch-datasource low-level REST client (Elasticsearch-only; relational pools use `ACCESSFLOW_PROXY_CONNECTION_TIMEOUT`). Generic AF-418 lane — no legacy alias |
| `ACCESSFLOW_PROXY_ENGINES_ELASTICSEARCH_SOCKET_TIMEOUT` | Optional | `PT30S` | Socket-read timeout for Elasticsearch requests; bounds per-request latency |
| `ACCESSFLOW_PROXY_ENGINES_OPENSEARCH_CONNECT_TIMEOUT` | Optional | `PT10S` | Connect timeout for the per-OpenSearch-datasource low-level REST client (served by the same Elasticsearch plugin; separate config lane, same defaults) |
| `ACCESSFLOW_PROXY_ENGINES_OPENSEARCH_SOCKET_TIMEOUT` | Optional | `PT30S` | Socket-read timeout for OpenSearch requests |
| `ACCESSFLOW_PROXY_ENGINES_DYNAMODB_CONNECT_TIMEOUT` | Optional | `PT10S` | TCP connect timeout for the per-DynamoDB-datasource url-connection HTTP client |
| `ACCESSFLOW_PROXY_ENGINES_DYNAMODB_API_CALL_TIMEOUT` | Optional | `PT30S` | Default per-request timeout for DynamoDB API calls; the host overrides it per statement with the computed statement timeout |
| `ACCESSFLOW_PROXY_ENGINES_NEO4J_CONNECT_TIMEOUT` | Optional | `PT10S` | Connect timeout for the per-Neo4j-datasource native Bolt driver |
| `ACCESSFLOW_PROXY_ENGINES_NEO4J_MAX_CONNECTION_POOL_SIZE` | Optional | `100` | Max connections in the native Neo4j driver's internal Bolt connection pool for a datasource |
| `ACCESSFLOW_PROXY_ENGINES_SNOWFLAKE_LOGIN_TIMEOUT` | Optional | `PT30S` | Login timeout for the per-request Snowflake JDBC connection (warehouse sessions are opened per request, never pooled) |
| `ACCESSFLOW_PROXY_ENGINES_SNOWFLAKE_NETWORK_TIMEOUT` | Optional | `PT60S` | Network (socket) timeout for Snowflake JDBC requests |
| `ACCESSFLOW_PROXY_ENGINES_BIGQUERY_CONNECT_TIMEOUT` | Optional | `PT10S` | HTTP connect timeout for the per-BigQuery-datasource native client |
| `ACCESSFLOW_PROXY_ENGINES_BIGQUERY_READ_TIMEOUT` | Optional | `PT30S` | HTTP read timeout for BigQuery API requests |
| `ACCESSFLOW_PROXY_ENGINES_DATABRICKS_CONNECT_TIMEOUT` | Optional | `PT10S` | TCP connect timeout for the Databricks SQL Statement Execution API HTTP client |
| `ACCESSFLOW_PROXY_ENGINES_DATABRICKS_WAIT_TIMEOUT` | Optional | `PT10S` | Server-side `wait_timeout` sent with each statement submission (clamped to the API's 5–50 s window) |
| `ACCESSFLOW_PROXY_ENGINES_DATABRICKS_POLL_INTERVAL` | Optional | `PT1S` | Poll cadence while a submitted statement is PENDING/RUNNING (the host-computed statement timeout bounds the loop) |
| `ACCESSFLOW_PROXY_ENGINES_DATABRICKS_RESULT_DISPOSITION` | Optional | `auto` | Statement Execution API result disposition (#633). `auto` submits `INLINE` and falls back once to `EXTERNAL_LINKS` when the API's ~25 MiB inline ceiling is hit, for side-effect-free statements only; `inline` or `external-links` force a single mode. Unrecognised values fall back to `auto` |
| `ACCESSFLOW_PROXY_ENGINES_DATABRICKS_MAX_RESULT_BYTES` | Optional | `52428800` | Engine-side byte backstop while streaming `EXTERNAL_LINKS` result chunks (#633); on exceed the result is truncated with `truncated_reason=BYTE_LIMIT`. Clamped to 1 MiB–1 GiB. Independent of `ACCESSFLOW_PROXY_EXECUTION_MAX_RESULT_BYTES`, which governs the relational JDBC path |
| `ACCESSFLOW_PROXY_HEALTH_CACHE_TTL` | Optional | `PT30S` | Caffeine TTL for the admin datasource-health snapshot, cached per `(organizationId, datasourceId)` so the dashboard's 30s auto-refresh doesn't re-run the aggregate every poll. MongoDB, Redis, Cassandra, and ScyllaDB datasources report query stats but no JDBC pool counters |

> **Read-replica routing & load balancing** (multi-endpoint since v2.2/AF-457 — see [docs/05-backend.md → "Read-replica routing & load balancing"](05-backend.md#read-replica-routing--load-balancing-af-457)) reuses the same `ACCESSFLOW_PROXY_*` HikariCP tunables above for every replica pool; the `ACCESSFLOW_PROXY_REPLICA_*` vars tune only the health checks. Configure endpoints per-datasource via the settings UI or `PUT /api/v1/datasources/{id}` with the `read_replicas` array (the pre-2.2 flat `read_replica_*` fields were removed; migration `V115` auto-converts existing config).

#### Custom JDBC Driver Cache

| Variable | Required | Default | Description |
|----------|---------|---------|-------------|
| `ACCESSFLOW_DRIVER_CACHE` | Optional | `${user.home}/.accessflow/drivers` | Filesystem path for cached customer-DB driver JARs **and** NoSQL engine-plugin JARs (e.g. the MongoDB engine, AF-414). Set to a system path (e.g. `/var/lib/accessflow/drivers`) and mount as a persistent volume in production. |
| `ACCESSFLOW_DRIVERS_REPOSITORY_URL` | Optional | `https://repo1.maven.org/maven2` | Maven repository base URL for on-demand JDBC driver downloads. Override for internal Nexus / Artifactory mirrors. It does not apply to engine plugins, which come from GitHub Releases (`github.com`, redirecting to `release-assets.githubusercontent.com`; v2.11.0-beta.1 and older use `bablsoft.github.io`) unless they are already in the cache. |
| `ACCESSFLOW_DRIVERS_OFFLINE` | Optional | `false` | When `true`, disables network resolution and serves only from the cache (JDBC drivers and engine plugins alike). Required for air-gapped installs — pre-seed the cache, including `accessflow-engine-mongodb-<v>-all.jar` if MongoDB datasources are used and `accessflow-engine-cassandra-<v>-all.jar` if Cassandra or ScyllaDB datasources are used (the same JAR serves both); see [14-connectors.md → Persistence and air-gap](./14-connectors.md#persistence-and-air-gap). |

#### Workflow & Notifications

| Variable | Required | Default | Description |
|----------|---------|---------|-------------|
| `ACCESSFLOW_CORE_REVIEW_DELEGATION_MAX_OPEN_PER_DELEGATOR` | Optional | `10` | Maximum out-of-office review delegations one user may have open at once (#622). Creating another returns HTTP 422 `ILLEGAL_REVIEW_DELEGATION`. Bounds the per-identity OR-tree the API-review queue builds, so a pathological delegation set cannot produce an unbounded query. |
| `ACCESSFLOW_CORE_MANUAL_NUDGE_COOLDOWN` | Optional | `PT4H` | ISO-8601 duration. How long a submitter must wait after submitting, or after the last reminder, before they can remind the reviewers of their own query, API request or deployment (#1455). Scheduled reminders count too. A zero or negative value stops the application from starting. |
| `ACCESSFLOW_CORE_DATA_BUDGET_PRUNE_INTERVAL` | Optional | `PT1H` | ISO-8601 duration. Cadence of `DataBudgetUsagePruneJob` (#942), which deletes data-budget usage-ledger rows older than the retention below. Clustered-safe via ShedLock (`dataBudgetUsagePruneJob`). |
| `ACCESSFLOW_CORE_DATA_BUDGET_USAGE_RETENTION` | Optional | `P32D` | ISO-8601 duration. How long per-user data-budget usage rows (#942) are kept. Must outlive the longest budget window (31 days), so a shorter value is raised to 31 days + 1 hour; otherwise a budget would under-count. Budgets themselves are configured per datasource, not by env var. |
| `ACCESSFLOW_WORKFLOW_ESCALATION_POLL_INTERVAL` | Optional | `PT5M` | ISO-8601 duration. Cadence at which `ReviewEscalationJob` (#622) escalates `PENDING_REVIEW` queries past their plan's `escalation_after_hours` and re-nudges undecided reviewers on `nudge_interval_hours`. Notify-only — it never changes who may approve. ShedLock makes this safe under horizontal scaling. |
| `ACCESSFLOW_SCHEDULING_ENABLED` | Optional | `true` | Master switch for Spring's `@EnableScheduling`. When `false`, **no `@Scheduled` job in any module runs** — timeouts, escalations, scheduled and recurring query runs, retention, erasure, attestation and deployment jobs all stop. ShedLock's `@SchedulerLock` advice stays wired either way (`SchedulerLockConfiguration` is separate and unconditional). Spring Modulith Moments is disabled in `application.yml` (`spring.modulith.moments.enabled: false`) because its auto-configuration carries its own `@EnableScheduling` that would otherwise override this switch — do not re-enable it. Leave it `true` in every real deployment; it exists so the integration suite, which shares one long-lived Spring context across ~90 test classes, does not have those jobs mutating the shared test database underneath assertions. |
| `ACCESSFLOW_SCHEDULING_EXECUTIONS_ENABLED` | Optional | `true` | Record every `@Scheduled` run that actually held its ShedLock lock in `job_executions` (#923), shown on the platform-admin **Scheduled jobs** page. Lock-skipped ticks are never written, and recording is fail-soft — it never changes a job's outcome. `false` stops recording; the job registry still works. |
| `ACCESSFLOW_SCHEDULING_EXECUTIONS_RETENTION` | Optional | `P14D` | ISO-8601 age after which `JobExecutionRetentionJob` deletes execution rows. A non-positive value skips age pruning. |
| `ACCESSFLOW_SCHEDULING_EXECUTIONS_MAX_PER_JOB` | Optional | `500` | Each job keeps at most this many newest execution rows, so a `PT30S` job cannot crowd out a daily job's history. A non-positive value skips the cap. |
| `ACCESSFLOW_SCHEDULING_EXECUTIONS_RETENTION_POLL_INTERVAL` | Optional | `PT6H` | ISO-8601 cadence of `JobExecutionRetentionJob`. |
| `ACCESSFLOW_SCHEDULING_EXECUTIONS_SUMMARY_WINDOW` | Optional | `PT24H` | ISO-8601 window the per-job success/failure counts and mean duration on the **Scheduled jobs** page cover. A non-positive value falls back to `PT24H`. |
| `ACCESSFLOW_APIGOV_ESCALATION_POLL_INTERVAL` | Optional | `PT5M` | ISO-8601 duration. As above for `ApiReviewEscalationJob`, scanning `api_requests` against their connector's review plan. |
| `ACCESSFLOW_APIGOV_SCHEMA_REFRESH_POLL_INTERVAL` | Optional | `PT15M` | ISO-8601 duration. Tick of `ApiSchemaRefreshJob` (#893), which re-fetches API connector schemas uploaded by `sourceUrl` that opted into a refresh interval and records drift. The tick only checks which schemas are due — each schema's own `refreshIntervalMinutes` sets how often it is fetched. It writes revisions and findings, never the governed catalog. ShedLock-guarded. |
| `ACCESSFLOW_DEPLOYGOV_TIMEOUT_CHECK` | Optional | `PT5M` | ISO-8601 duration. Cadence at which `DeploymentTimeoutJob` (the `deploygov` module, #692) auto-rejects `PENDING_REVIEW` deployment requests older than their resolved review plan's `approval_timeout_hours` to `TIMED_OUT` (environment plan override wins over the pipeline's; a request whose pipeline/environment resolves no plan never times out). ShedLock-guarded. |
| `ACCESSFLOW_DEPLOYGOV_RELEASE_CHECK` | Optional | `PT1M` | ISO-8601 duration. Cadence at which `ScheduledDeploymentReleaseJob` (the `deploygov` module, #693) scans `APPROVED` deployment requests that became releasable — a `HOLD` freeze window ended or `scheduled_for` arrived — and announces each one exactly once (`release_notified_at` latch) via `DeploymentReleasableEvent`, so push-style integrations need not tight-poll the gate. The gate endpoint stays the source of truth. ShedLock-guarded. |
| `ACCESSFLOW_DEPLOYGOV_ESCALATION_POLL_INTERVAL` | Optional | `PT5M` | ISO-8601 duration. Cadence at which `DeploymentReviewEscalationJob` (the `deploygov` module, #985) escalates idle deployment reviews and re-nudges undecided reviewers, scanning `PENDING_REVIEW` deployment requests against their resolved review plan (environment override, else the pipeline's) for `escalation_after_hours` and `nudge_interval_hours`. Notify-only. ShedLock-guarded. |
| `ACCESSFLOW_DEPLOYGOV_VERIFICATION_CHECK` | Optional | `PT30S` | ISO-8601 duration. Cadence of `DeploymentVerificationJob` (the `deploygov` module, epic #1022, #1025), which samples every running post-deployment verification. Each request is still sampled at most once per its own configured sample interval, so this only bounds how late a sample can be. |
| `ACCESSFLOW_DEPLOYGOV_VERIFICATION_REQUEST_TIMEOUT` | Optional | `PT10S` | ISO-8601 duration. Timeout of one post-deployment verification check's fetch — DNS lookup, connect, headers and body together (epic #1022, #1024). Zero or negative falls back to the default. Read by the check fetcher on every sample `DeploymentVerificationJob` takes (#1025). |
| `ACCESSFLOW_DEPLOYGOV_CONFIRM_LOCK_TTL` | Optional | `PT30M` | ISO-8601 duration. Ceiling of the per-request cluster lock a `confirm-execution` with `execute_linked_queries=true` holds while it runs the deployment's linked query requests (#1032). A second such confirmation of the same request meanwhile answers `409 DEPLOYMENT_CONFIRMATION_IN_PROGRESS`. It covers the whole linked sequence and only expires the lock — it never stops a run — so set it above the slowest full set of migrations you link; zero or negative falls back to the default. |
| `ACCESSFLOW_DEPLOYGOV_STRANDED_ANALYSIS_AFTER` | Optional | `PT1H` | ISO-8601 duration. How long a deployment request may wait in `PENDING_AI` before `StrandedDeploymentAnalysisJob` treats its AI analysis as lost, for example because the process stopped during it (#580). It then goes to human review, or is decided without a risk level when AI is off for the target. No model is called. Keep it above the longest analysis: one model call may take ten minutes. |
| `ACCESSFLOW_DEPLOYGOV_STRANDED_ANALYSIS_POLL_INTERVAL` | Optional | `PT5M` | ISO-8601 duration. Cadence at which `StrandedDeploymentAnalysisJob` looks for them. ShedLock-guarded. |
| `ACCESSFLOW_DEPLOYGOV_VERIFICATION_ALLOWED_HOSTS` | Optional | _(empty)_ | Comma-separated hosts post-deployment verification checks may reach — each entry matches itself and its subdomains (epic #1022, #1024). **Empty = no pin**: any resolvable host is allowed, private ranges included. `localhost`, loopback, unspecified (`0.0.0.0`, `::`), link-local and cloud metadata endpoints are always refused. Enforced when an environment's verification config is saved (`422 DEPLOYMENT_VERIFICATION_INVALID`) and again before every sample. |
| `ACCESSFLOW_SQLREVIEW_CUSTOM_RULE_CACHE_TTL` | Optional | `PT1M` | How long an organization's custom SQL review rules (#1009) are cached before they are re-read (ISO-8601 duration). An edit evicts the cache at once on the replica that made it; this bounds how long the other replicas keep evaluating the previous rules. Zero or negative falls back to the default. |
| `ACCESSFLOW_SCHEMACHANGE_MAX_STATEMENTS` | Optional | `50` | Hard cap on statements per schema change set (the `schemachange` module, #879); a create or statement replacement beyond it returns HTTP 400 `SCHEMA_CHANGE_SET_STATEMENT_LIMIT`. A cost control rather than a style rule: promotion (#880) submits every statement as a request-group member that is AI-analysed and re-introspects the datasource, so the cap bounds AI-provider calls and customer-database round-trips per change set and per environment. `0` or a negative value falls back to the default. The web UI's statement editor mirrors the default (it stops offering *Add statement* at 50); a raised cap still applies to API and Terraform clients, and a lowered one surfaces as the server's 400 in the UI (#883). |
| `ACCESSFLOW_SCHEMACHANGE_DRIFT_POLL_INTERVAL` | Optional | `PT6H` | ISO-8601 duration. Cadence at which `SchemaDriftJob` (the `schemachange` module, #881) checks for pipelines whose schema drift scan is due (`enabled` rows in `schema_drift_configs` past their own `scan_interval_hours`). ShedLock-guarded. Drift is **opt-in per pipeline and off by default**, so this job does nothing until an admin enables it — see [20-schema-change-governance.md](20-schema-change-governance.md#7-schema-drift-881). A pipeline's own `scan_interval_hours` shorter than this poll behaves like the poll. |
| `ACCESSFLOW_SCHEMACHANGE_DRIFT_SCAN_TIME_BUDGET` | Optional | `PT5M` | ISO-8601 duration. Wall-clock budget for one environment's diff loop. Tables past the deadline are skipped and the scan is flagged `partial` — and because a skipped table resolves nothing, a scan that runs out of time is incomplete rather than wrong. Both schema introspections are charged against the same deadline, so two slow databases simply leave the loop less budget. `0` or a negative value falls back to the default. |
| `ACCESSFLOW_SCHEMACHANGE_DRIFT_MAX_TABLES_PER_SCAN` | Optional | `500` | Hard cap on tables compared in one drift scan, applied to the **union** of the baseline's and the scanned environment's tables; beyond it the scan is flagged `partial`. Tables under a schema that is missing entirely do not count, since a missing schema is reported once and never descended into. `0` or a negative value falls back to the default. |
| `ACCESSFLOW_SCHEMACHANGE_DRIFT_MAX_FINDINGS_PER_SCAN` | Optional | `500` | Hard cap on findings recorded by one drift scan; beyond it the scan is flagged `partial`. Bounds the damage a genuinely divergent pair of databases can do to the worklist. `0` or a negative value falls back to the default. |
| `ACCESSFLOW_SCHEMACHANGE_DRIFT_SCAN_LOCK_AT_MOST_FOR` | Optional | `PT30M` | ISO-8601 duration. How long the cluster-wide `schemaDriftScan:<environmentId>` lock may be held, which is what stops an on-demand *Scan now* on one replica and `SchemaDriftJob` on another from scanning the same environment at once. A crash ceiling rather than a timeout — the lock is released as soon as the scan ends, so this only bounds how long a dead node keeps an environment locked out. Always raised to at least `2 × ACCESSFLOW_SCHEMACHANGE_DRIFT_SCAN_TIME_BUDGET + 10m`, since a lock that lapses under a still-running scan admits the second scanner it exists to keep out — the budget bounds the table loop, not the whole run, so the additive term is what covers the two introspections and the reconciliation around it. It also bounds the API's in-flight check, so a scan row orphaned by a crashed replica stops answering `409 SCHEMA_DRIFT_SCAN_IN_PROGRESS` once its lock could no longer be held. To clear a claim left behind by a crashed replica instead of waiting it out, delete the Redis key `job-lock:accessflow:shedlock:schemaDriftScan:<environmentId>`. |
| `ACCESSFLOW_REQUESTGROUPS_ESCALATION_POLL_INTERVAL` | Optional | `PT5M` | ISO-8601 duration. As above for `GroupReviewEscalationJob`. A bundle's window is the **minimum** non-null `escalation_after_hours` across its members' plans. Records `escalated_at` on the bundle and nothing more: no notification (the `requestgroups` module has no notification path yet) and no queue flag. There is no group nudge half at all, for the same reason — `request_groups` has no `last_nudged_at`. |
| `ACCESSFLOW_WORKFLOW_TIMEOUT_POLL_INTERVAL` | Optional | `PT5M` | ISO-8601 duration. Cadence at which `QueryTimeoutJob` scans for `PENDING_REVIEW` queries past their plan's `approval_timeout_hours`. ShedLock makes this safe under horizontal scaling. |
| `ACCESSFLOW_WORKFLOW_DEFAULT_APPROVAL_TIMEOUT` | Optional | `PT24H` | ISO-8601 duration. How long a query on a datasource with **no review plan** may wait in `PENDING_REVIEW` before `QueryTimeoutJob` times it out (#1517). Only administrators with the review-override permission can decide such a query. A datasource with a plan uses the plan's `approval_timeout_hours`. After an upgrade, plan-less queries that were already waiting longer than this time out on the job's next run. |
| `ACCESSFLOW_WORKFLOW_SCHEDULED_RUN_POLL_INTERVAL` | Optional | `PT1M` | ISO-8601 duration. Cadence at which `ScheduledQueryRunJob` scans for `APPROVED` queries whose `scheduled_for` timestamp has been reached and triggers their execution via the workflow's lifecycle service. ShedLock makes this safe under horizontal scaling. |
| `ACCESSFLOW_WORKFLOW_RECURRING_RUN_POLL_INTERVAL` | Optional | `PT1M` | ISO-8601 duration. Cadence at which `RecurringQueryRunJob` (#627) scans for `APPROVED` recurring-series parents whose `recurrence_next_run_at` cursor has been reached and executes the next occurrence. ShedLock makes this safe under horizontal scaling. |
| `ACCESSFLOW_WORKFLOW_RECURRENCE_MIN_INTERVAL` | Optional | `PT5M` | ISO-8601 duration. Minimum gap between two occurrences of a recurring query series (#627); submissions with a shorter cadence are rejected with HTTP 400. |
| `ACCESSFLOW_WORKFLOW_STRANDED_EXECUTION_POLL_INTERVAL` | Optional | `PT1M` | ISO-8601 duration. Cadence at which `StrandedQueryExecutionJob` looks for `APPROVED` queries that were sent to the target but whose outcome could not be recorded (for example during an AccessFlow database outage), and records them `FAILED` with an "outcome unknown" message and an audit row (#1398). It never runs them again. ShedLock-guarded. |
| `ACCESSFLOW_WORKFLOW_EXECUTION_LOCK_TTL` | Optional | `PT1H` | ISO-8601 duration. How long one query execution may hold the cluster-wide claim that stops two overlapping calls from running the same approved statement twice. The claim is released as soon as the run ends; raise this only if a single execution can run longer than an hour (for example with a raised `ACCESSFLOW_PROXY_EXECUTION_STATEMENT_TIMEOUT` or a slow warehouse engine). Keep it above the longest execution: once a run outlives it, `StrandedQueryExecutionJob` can take the claim and record the still-running query `FAILED` with an unknown outcome (#1398). |
| `ACCESSFLOW_AI_STRANDED_ANALYSIS_AFTER` | Optional | `PT1H` | ISO-8601 duration. How long a query may wait in `PENDING_AI` before `StrandedQueryAnalysisJob` treats its AI analysis as lost, for example because the process stopped during it (#580). It then goes to human review, or is decided without a risk level when AI is off for the target. No model is called. Keep it above the longest analysis: one model call may take ten minutes. |
| `ACCESSFLOW_AI_STRANDED_ANALYSIS_POLL_INTERVAL` | Optional | `PT5M` | ISO-8601 duration. Cadence at which `StrandedQueryAnalysisJob` looks for them. ShedLock-guarded. |
| `ACCESSFLOW_WORKFLOW_DECISION_HOOK_ALLOW_PRIVATE_NETWORK` | Optional | `false` | External policy decision hook (#945). When `true`, a hook endpoint may use plain `http://` and may be, or resolve to, any address except a link-local one or a cloud metadata endpoint — loopback and private ranges included, the setting an in-cluster OPA sidecar needs. Those two categories stay refused (#1332; before that the switch skipped every address check). Off by default: the endpoint is admin-supplied and called from inside the network. See [docs/07-security.md](07-security.md#external-decision-hook-trust-model-945). |
| `ACCESSFLOW_WORKFLOW_DECISION_HOOK_CIRCUIT_FAILURE_THRESHOLD` | Optional | `5` | Consecutive failed decision-hook calls that open that hook's circuit breaker; while open, every consult fails closed to human review without a call (#945). Per replica. |
| `ACCESSFLOW_WORKFLOW_DECISION_HOOK_CIRCUIT_OPEN_DURATION` | Optional | `PT30S` | ISO-8601 duration an open decision-hook circuit stays open before one trial call is let through (#945). |
| `ACCESSFLOW_WORKFLOW_QUERY_SUGGESTIONS_ENABLED` | Optional | `true` | Master switch for automatic query suggestions (#776). Advisory and provider-free, hence on by default. When `false` the aggregation job no-ops and the rail returns an empty list — an unknown datasource still answers 404, so a disabled install does not leak the difference between "off" and "not yours". |
| `ACCESSFLOW_WORKFLOW_QUERY_SUGGESTIONS_AGGREGATION_POLL_INTERVAL` | Optional | `PT6H` | ISO-8601 duration. Cadence at which `QuerySuggestionAggregationJob` re-mines each organisation's approved query history. The job's `lockAtLeastFor` is 5 minutes, so a value below that is effectively rounded up to it. ShedLock makes it safe under horizontal scaling. The timer is per-replica and starts at context refresh, so a multi-replica cluster may rebuild more than once per period; the aggregation is deterministic, so extra passes rewrite the same rows. |
| `ACCESSFLOW_WORKFLOW_QUERY_SUGGESTIONS_LOOKBACK` | Optional | `P90D` | ISO-8601 duration. How far back the approved-query corpus reaches. A query shape whose last approval falls outside the window is swept on the next pass. |
| `ACCESSFLOW_WORKFLOW_QUERY_SUGGESTIONS_MAX_CORPUS_ROWS_PER_DATASOURCE` | Optional | `2000` | Newest approved rows read per datasource in one pass. Per datasource rather than per organisation: an org-wide cap would be spent almost entirely on the busiest datasource. |
| `ACCESSFLOW_WORKFLOW_QUERY_SUGGESTIONS_MAX_SUGGESTIONS_PER_DATASOURCE` | Optional | `50` | Suggestions retained per datasource, kept by frequency then recency. |
| `ACCESSFLOW_WORKFLOW_QUERY_SUGGESTIONS_MAX_TRACKED_SUBMITTERS` | Optional | `50` | Submitter ids recorded per suggestion, bounding the stored array. Used only to compute a viewer's table affinity; the reported distinct-submitter count is unaffected by the cap. |
| `ACCESSFLOW_WORKFLOW_QUERY_SUGGESTIONS_MIN_APPROVED_COUNT` | Optional | `2` | Approvals a query shape needs before it is offered, so a one-off query cannot fill the rail. |
| `ACCESSFLOW_WORKFLOW_QUERY_SUGGESTIONS_MAX_SQL_LENGTH` | Optional | `4000` | Characters. Longer approved queries are skipped rather than parsed and stored. |
| `ACCESSFLOW_WORKFLOW_QUERY_SUGGESTIONS_RECENCY_HALF_LIFE` | Optional | `P14D` | ISO-8601 duration. Age at which the ranking's recency term halves. |
| `ACCESSFLOW_WORKFLOW_QUERY_SUGGESTIONS_WEIGHT_FREQUENCY` | Optional | `1.0` | Weight on `ln(1 + approved_count)`. `0` switches the term off. |
| `ACCESSFLOW_WORKFLOW_QUERY_SUGGESTIONS_WEIGHT_RECENCY` | Optional | `1.0` | Weight on the recency decay. `0` switches the term off. |
| `ACCESSFLOW_WORKFLOW_QUERY_SUGGESTIONS_WEIGHT_TABLE_OVERLAP` | Optional | `0.5` | Weight on the Jaccard overlap between a suggestion's tables and the viewer's own recent tables. `0` makes the rail identical for every viewer who can see it. |
| `ACCESSFLOW_WORKFLOW_QUERY_SUGGESTIONS_DEFAULT_LIMIT` | Optional | `10` | Suggestions returned when the request sends no `limit`. Clamped to the max below. |
| `ACCESSFLOW_WORKFLOW_QUERY_SUGGESTIONS_MAX_LIMIT` | Optional | `50` | Upper bound the endpoint clamps `limit` to. Note the endpoint's own Bean Validation caps `limit` at 50, so raising this alone does not widen the API. |
| `ACCESSFLOW_WORKFLOW_QUERY_SUGGESTIONS_RECOMPUTE_LOCK_AT_MOST_FOR` | Optional | `PT10M` | ISO-8601 duration. Cluster-wide per-datasource rebuild lock. Despite the name it governs **both** writers — the on-demand recompute and each datasource of the scheduled pass, which share one lock so they cannot interleave. Must exceed the worst-case rebuild for a single datasource; a lock that expires mid-run lets a second writer start a concurrent rebuild. |
| `ACCESSFLOW_ACCESS_GRANT_EXPIRY_POLL_INTERVAL` | Optional | `PT5M` | ISO-8601 duration. Cadence at which `AccessGrantExpiryJob` (the `access` module) scans for `APPROVED` JIT access grants past their `expires_at` and revokes the materialised permission. ShedLock makes this safe under horizontal scaling. |
| `ACCESSFLOW_DASHBOARD_WEEKLY_DIGEST_POLL_INTERVAL` | Optional | `P1D` | ISO-8601 duration. Cadence at which `WeeklyDigestJob` (the `dashboard` module, AF-498) wakes to scan for users opted into the weekly digest. ShedLock makes this safe under horizontal scaling. |
| `ACCESSFLOW_DASHBOARD_WEEKLY_DIGEST_PERIOD` | Optional | `P7D` | ISO-8601 duration. Minimum gap between digests for a given user — the job sends at most once per period regardless of poll cadence or restarts. |
| `ACCESSFLOW_ATTESTATION_OPEN_POLL_INTERVAL` | Optional | `PT5M` | ISO-8601 duration. Cadence at which `AttestationCampaignOpenJob` (the `attestation` module, AF-384) opens `SCHEDULED` campaigns past their `scheduled_open_at`, snapshotting current grants into items. ShedLock makes this safe under horizontal scaling. |
| `ACCESSFLOW_ATTESTATION_CLOSE_POLL_INTERVAL` | Optional | `PT5M` | ISO-8601 duration. Cadence at which `AttestationCampaignCloseJob` closes `OPEN` campaigns past their `due_at`, applying each campaign's pending-default to still-PENDING items. ShedLock makes this safe under horizontal scaling. |
| `ACCESSFLOW_ATTESTATION_MAX_EVIDENCE_ROWS` | Optional | `50000` | Hard cap on item rows written into a single attestation evidence CSV export; beyond it the export is flagged truncated. |
| `ACCESSFLOW_APIGOV_SCHEDULED_RUN_POLL_INTERVAL` | Optional | `PT1M` | ISO-8601 duration. Cadence at which `ApiRequestRunJob` (the `apigov` module, AF-500) fires `APPROVED` API requests whose `scheduled_for` has passed, and retries rate-limited ones whose `throttled_until` has passed (#972). ShedLock-guarded. |
| `ACCESSFLOW_APIGOV_RECURRING_RUN_POLL_INTERVAL` | Optional | `PT1M` | ISO-8601 duration. Cadence at which `RecurringApiRequestRunJob` (#979) runs the due occurrence of approved recurring API requests. ShedLock makes this safe under horizontal scaling. |
| `ACCESSFLOW_APIGOV_RECURRENCE_MIN_INTERVAL` | Optional | `PT5M` | ISO-8601 duration. Minimum gap between two occurrences of a recurring API request (#979); a shorter rule is refused at submission with HTTP 400. Series already approved keep their rule. |
| `ACCESSFLOW_APIGOV_STRANDED_EXECUTION_POLL_INTERVAL` | Optional | `PT1M` | ISO-8601 duration. Cadence at which `StrandedApiExecutionJob` looks for API requests whose run died after they were sent (or just before), and records them `FAILED` with an "outcome unknown" message and an audit row. It never sends them again. ShedLock-guarded. |
| `ACCESSFLOW_APIGOV_STRANDED_EXECUTION_AFTER` | Optional | `PT15M` | ISO-8601 duration. How old a run must be before `StrandedApiExecutionJob` treats it as dead. Twice the connector's timeout is added on top, and a value below `ACCESSFLOW_APIGOV_PAGINATION_MAX_DURATION` plus 5 minutes is raised to that, so a slow run is not ended while it is still working. |
| `ACCESSFLOW_APIGOV_STRANDED_ANALYSIS_AFTER` | Optional | `PT1H` | ISO-8601 duration. How long an API request may wait in `PENDING_AI` before `StrandedApiAnalysisJob` treats its AI analysis as lost, for example because the process stopped during it (#580). It then goes to human review, or is decided without a risk level when AI is off for the target. No model is called. Keep it above the longest analysis: one model call may take ten minutes. |
| `ACCESSFLOW_APIGOV_STRANDED_ANALYSIS_POLL_INTERVAL` | Optional | `PT5M` | ISO-8601 duration. Cadence at which `StrandedApiAnalysisJob` looks for them. ShedLock-guarded. |
| `ACCESSFLOW_APIGOV_PAGINATION_MAX_PAGES` | Optional | `50` | Most upstream pages one paginated API request fetches and merges (#980). A pagination config's own `max_pages` can lower it, never raise it; lowering this value also caps configs saved earlier. |
| `ACCESSFLOW_APIGOV_PAGINATION_MAX_DURATION` | Optional | `PT5M` | ISO-8601 duration. How long one paginated API request may keep asking for further pages (#980). A page already in flight finishes, then the request ends with what it has (`TIME_LIMIT`). Keep it below 8 minutes: the scheduled run job starts no request it could not finish inside its 10-minute lock. |
| `ACCESSFLOW_APIGOV_TIMEOUT_POLL_INTERVAL` | Optional | `PT5M` | ISO-8601 duration. Cadence at which `ApiRequestTimeoutJob` auto-rejects API requests stuck in `PENDING_REVIEW` past the review timeout. |
| `ACCESSFLOW_APIGOV_REVIEW_TIMEOUT` | Optional | `PT24H` | ISO-8601 duration. How long an API request may await review before `ApiRequestTimeoutJob` marks it `TIMED_OUT`. |
| `ACCESSFLOW_APIGOV_MAX_REQUEST_BODY_BYTES` | Optional | `5242880` | Cap on the total encoded size of a submitted API request body (#517) — raw text, x-www-form-urlencoded, or the base64-decoded size of form-data / binary file parts. Files ride inline as bounded base64 (no object storage). Exceeding it rejects the submission with HTTP 422. |
| `ACCESSFLOW_APIGOV_MAX_RESPONSE_BYTES` | Optional | `10485760` | System-wide hard ceiling (#521) on a stored — and therefore downloadable — API response body; the absolute backstop above any per-connector `max_response_bytes` (effective cap = min of the two). The body lives in a Postgres `text` column and is read fully into JVM memory during the call. |
| `ACCESSFLOW_APIGOV_MAX_VARIABLE_VALUE_BYTES` | Optional | `8192` | Cap on a single resolved connector dynamic-variable value (AF-613) — request signatures, nonces, timestamps. A digest is tens of bytes, so a larger value means a runaway expression or an abusive per-request override. Exceeding it fails the execution; a submitted override over the cap is rejected with 422 at submit time. |
| `ACCESSFLOW_APIGOV_RESPONSE_PREVIEW_BYTES` | Optional | `65536` | How much of the stored response snapshot is embedded inline in the API-request detail view (#521); beyond it the full body is fetched via `GET /api-requests/{id}/response`. |
| `ACCESSFLOW_APIGOV_MAX_DIFF_ENTRIES` | Optional | `500` | Cap on the entries returned by the API response diff (`GET /api-requests/{id}/diff`, #887). Beyond it the diff is cut and flagged `truncated`. |
| `ACCESSFLOW_LIFECYCLE_POLICY_SCAN_INTERVAL` | Optional | `PT1H` | ISO-8601 duration. Cadence at which `RetentionPolicyScanJob` (the `lifecycle` module, AF-499) scans enabled retention policies and stages eligible `lifecycle_runs`. ShedLock-guarded. |
| `ACCESSFLOW_LIFECYCLE_POLICY_EXECUTION_INTERVAL` | Optional | `PT5M` | ISO-8601 duration. Cadence at which `RetentionPolicyExecutionJob` (the `lifecycle` module, AF-519) drains STAGED `RETENTION_POLICY` runs and applies the action through the proxy. ShedLock-guarded. |
| `ACCESSFLOW_LIFECYCLE_ERASURE_EXECUTION_INTERVAL` | Optional | `PT1M` | ISO-8601 duration. Cadence at which `ErasureExecutionJob` (the `lifecycle` module, AF-499) executes `APPROVED` right-to-erasure requests (`APPROVED → EXECUTED`/`FAILED`). ShedLock-guarded. |
| `ACCESSFLOW_CHANGELEDGER_RETENTION_POLL_INTERVAL` | Optional | `PT6H` | ISO-8601 duration. Cadence at which `DataChangeRetentionJob` (the `changeledger` module, #1656) deletes recorded data changes past their expiry. How long a record is kept is the per-datasource `retention_days` setting. ShedLock-guarded. |
| `ACCESSFLOW_LIFECYCLE_REVIEW_TIMEOUT_POLL_INTERVAL` | Optional | `PT5M` | ISO-8601 duration. Cadence at which `ErasureReviewTimeoutJob` (the `lifecycle` module, AF-519) scans for erasure requests stuck in `PENDING_REVIEW` past the review timeout and auto-rejects them. ShedLock-guarded. |
| `ACCESSFLOW_LIFECYCLE_REVIEW_TIMEOUT` | Optional | `PT168H` | ISO-8601 duration. How long an erasure request may sit in `PENDING_REVIEW` before `ErasureReviewTimeoutJob` auto-rejects it (AF-519). |
| `ACCESSFLOW_REQUESTGROUPS_RUN_POLL_INTERVAL` | Optional | `PT1M` | ISO-8601 duration. Cadence at which `ScheduledGroupRunJob` (the `requestgroups` module, AF-501) executes `APPROVED` grouped requests whose `scheduled_for ≤ now()`, running their ordered member sequence. ShedLock-guarded. |
| `ACCESSFLOW_REQUESTGROUPS_TIMEOUT_POLL_INTERVAL` | Optional | `PT5M` | ISO-8601 duration. Cadence at which `GroupTimeoutJob` (the `requestgroups` module, AF-501) auto-rejects grouped requests stuck in `PENDING_REVIEW` past the review timeout (`TIMED_OUT`). ShedLock-guarded. |
| `ACCESSFLOW_REQUESTGROUPS_STRANDED_ANALYSIS_AFTER` | Optional | `PT1H` | ISO-8601 duration. How long a grouped request may wait in `PENDING_AI` before `StrandedGroupAnalysisJob` treats its AI analysis as lost, for example because the process stopped during it (#580). It then goes to human review, or is decided without a risk level when AI is off for the target. No model is called. Keep it above the longest analysis: one model call may take ten minutes, and a group is analyzed member by member. |
| `ACCESSFLOW_REQUESTGROUPS_STRANDED_ANALYSIS_POLL_INTERVAL` | Optional | `PT5M` | ISO-8601 duration. Cadence at which `StrandedGroupAnalysisJob` looks for them. ShedLock-guarded. |
| `ACCESSFLOW_DISCOVERY_SCAN_POLL_INTERVAL` | Optional | `PT15M` | ISO-8601 duration. Cadence at which `DiscoveryScanJob` (the `discovery` module, AF-623) checks for datasources whose sensitive-data discovery scan is due (`enabled` config rows past their own `scan_interval_hours`). ShedLock-guarded. |
| `ACCESSFLOW_DISCOVERY_SCAN_TIME_BUDGET` | Optional | `PT10M` | ISO-8601 duration. Wall-clock budget for a single discovery scan; tables past the deadline are skipped and the run is flagged partial. |
| `ACCESSFLOW_DISCOVERY_SCAN_LOCK_AT_MOST_FOR` | Optional | `PT30M` | ISO-8601 duration. How long the cluster-wide `discoveryScan:<datasourceId>` lock may be held (AF-660), which is what stops an on-demand *Scan now* on one replica and `DiscoveryScanJob` on another from sampling the same datasource at once. A crash ceiling rather than a timeout — the lock is released as soon as the scan ends, so this only bounds how long a dead node keeps a datasource locked out. Always raised to at least `2 × ACCESSFLOW_DISCOVERY_SCAN_TIME_BUDGET + 10m`, since a lock that lapses under a still-running scan admits the second scanner it exists to keep out — the budget bounds the table loop, not the whole run, so the additive term is what covers introspection, the overrunning last table and the stale sweep. To clear a claim left behind by a crashed replica instead of waiting it out, delete the Redis key `job-lock:accessflow:shedlock:discoveryScan:<datasourceId>`. |
| `ACCESSFLOW_DISCOVERY_SAMPLE_STATEMENT_TIMEOUT` | Optional | `PT10S` | ISO-8601 duration. Per-table statement timeout for the discovery scan's bounded sample read (tighter than the general execution timeout, like the AF-624 estimate bound). |
| `ACCESSFLOW_DISCOVERY_MAX_TABLES_PER_SCAN` | Optional | `200` | Hard cap on tables sampled in one discovery scan; beyond it the run is flagged partial. |
| `ACCESSFLOW_DISCOVERY_MAX_AI_TABLES_PER_SCAN` | Optional | `25` | Hard cap on tables sent through the optional discovery AI pass per scan, bounding AI-provider spend. |
| `ACCESSFLOW_DISCOVERY_MAX_NESTED_DEPTH` | Optional | `5` | How far the discovery scan walks into a nested document/map cell when flattening it to dot-path pseudo-columns (AF-658). Map keys consume a level; lists fan out without adding a path segment but still cost a level. |
| `ACCESSFLOW_DISCOVERY_MAX_NESTED_LEAVES_PER_ROW` | Optional | `100` | Per-row allowance of *nested* nodes the discovery scan visits while flattening. Charged for every nested node touched (not only values kept), so a pathological document cannot turn a bounded sample into an unbounded scan. A top-level scalar cell is free whatever its type, so wide relational tables are unaffected. |
| `ACCESSFLOW_DISCOVERY_STALE_SCANS_BEFORE_EXPIRY` | Optional | `3` | How many consecutive discovery scans may sample a finding's table without re-proposing the column before the finding is retired as `STALE` and leaves the active worklist (AF-659). Re-detection resets the counter and revives the finding. Not 1 by default because the scan's sample has no `ORDER BY`, so a column near the match-ratio threshold can legitimately be missed by one run. |
| `ACCESSFLOW_APIGOV_OAUTH2_TOKEN_CACHE_SKEW` | Optional | `PT30S` | ISO-8601 duration (#506). Safety skew subtracted from a fetched OAuth2 token's `expires_in` before caching it in Redis (`apigov:oauth2:token:<connectorId>`), so it refreshes a little before the upstream actually expires it. |
| `ACCESSFLOW_APIGOV_OAUTH2_TOKEN_REQUEST_TIMEOUT` | Optional | `PT10S` | ISO-8601 duration (#506). Connect/read timeout for the `apigovOAuth2RestClient` that posts to a connector's OAuth2 token endpoint. |
| `ACCESSFLOW_APIGOV_OAUTH2_TOKEN_FALLBACK_TTL` | Optional | `PT60S` | ISO-8601 duration (#506). Cache TTL used when a token response omits `expires_in`. |
| `ACCESSFLOW_APIGOV_OAUTH2_TOKEN_FAILURE_ALERT_THRESHOLD` | Optional | `3` | Consecutive token-fetch failures for a connector before an `API_CONNECTOR_OAUTH2_TOKEN_FAILED` admin alert fires (#506). |
| `ACCESSFLOW_APIGOV_MTLS_CONTEXT_TTL` | Optional | `PT15M` | Longest an API connector's cached mTLS `SSLContext` (#1017) is reused before it is rebuilt from the stored certificate and key. The cache is per replica and revalidated against the stored certificate, key and `tls_verify` on every call, so an edit takes effect on the next call on every replica; the TTL bounds reuse while the stored values are unchanged. |
| `ACCESSFLOW_APIGOV_SECRET_AGE_CHECK_INTERVAL` | Optional | `PT24H` | ISO-8601 duration. Tick of `ApiConnectorSecretAgeJob` (#1019), which looks for API connectors whose stored secrets are older than `ACCESSFLOW_APIGOV_SECRET_MAX_AGE` and warns all org admins once per stale episode (`API_CONNECTOR_SECRET_STALE`; never pages). |
| `ACCESSFLOW_APIGOV_SECRET_MAX_AGE` | Optional | `P90D` | ISO-8601 duration. Age after which an API connector's secrets count as stale (#1019): the read view's `credentials_stale` turns `true` and the next `ApiConnectorSecretAgeJob` tick sends one warning. Measured from `credentials_rotated_at`; connectors whose secrets are all secret-store references are never stale. |
| `ACCESSFLOW_APIGOV_HEALTH_POLL_INTERVAL` | Optional | `PT1M` | ISO-8601 duration. Tick of `ApiConnectorHealthJob` (#894), which probes API connectors that opted into scheduled health. The tick only checks which connectors are due — each connector's own `healthCheckIntervalMinutes` sets how often it is probed. The probe only checks reachability — any HTTP response, even a `5xx`, counts as up (a TCP connect for gRPC) — and never fetches an OAuth2 token. ShedLock-guarded. |
| `ACCESSFLOW_APIGOV_HEALTH_FAILURE_THRESHOLD` | Optional | `3` | Consecutive failed scheduled probes before a connector is marked `UNHEALTHY` (#894). The flip is audited once (`API_CONNECTOR_UNHEALTHY`) and notifies org admins once as `API_CONNECTOR_UNHEALTHY` (#895; pages PagerDuty only on the opt-in `CONNECTOR_DOWN` trigger); later failing probes do not repeat it, and recovery is audited but not notified. |
| `ACCESSFLOW_APIGOV_HEALTH_HISTORY_RETENTION` | Optional | `P7D` | ISO-8601 duration. How long scheduled-probe history rows (`api_connector_health_checks`) are kept; older rows are deleted at the end of each health tick (#894). |
| `ACCESSFLOW_ACCESS_MIN_DURATION` | Optional | `PT15M` | ISO-8601 duration. Smallest requestable JIT access-grant duration; enforced server-side on submit. |
| `ACCESSFLOW_ACCESS_MAX_DURATION` | Optional | `P30D` | ISO-8601 duration. Largest requestable JIT access-grant duration. |
| `ACCESSFLOW_ACCESS_USAGE_AGGREGATION_POLL_INTERVAL` | Optional | `PT1H` | ISO-8601 duration. Cadence at which `GrantUsageAggregationJob` (the `access` module, #625) reconciles the per-grant usage summaries, folds new `audit_log` execution events into them, recomputes each recommendation, and emits due staleness nudges. ShedLock makes this safe under horizontal scaling — without it every replica would fold the same window and multiply every usage count. |
| `ACCESSFLOW_ACCESS_USAGE_BACKFILL_WINDOW` | Optional | `P90D` | ISO-8601 duration (#625). How far back a newly-summarised grant starts observing. Bounds the one-time backfill read and caps how far into the past "never used" can see — a grant unused only before this window looks unused, which is the intent. |
| `ACCESSFLOW_ACCESS_USAGE_STALENESS_THRESHOLD` | Optional | `P60D` | ISO-8601 duration (#625). A grant unused for longer than this is recommended `STALE` (or `NEVER_USED` if it never was used) and becomes eligible for the `GRANT_STALE` nudge. |
| `ACCESSFLOW_ACCESS_USAGE_MIN_OBSERVATION_WINDOW` | Optional | `P14D` | ISO-8601 duration (#625). Below this the verdict is `INSUFFICIENT_DATA` rather than `NEVER_USED`, so a freshly-created grant is never recommended for revocation just for being new. Recent use still wins: a grant used today is `ACTIVE` regardless of its age. |
| `ACCESSFLOW_ACCESS_USAGE_OVER_SCOPED_THRESHOLD` | Optional | `0.5` | Exercised/granted target ratio below which an actively-used, scope-limited grant is flagged `OVER_SCOPED`. Clamped to (0, 1]. Unrestricted grants (empty allow-list) are never flagged — there is no granted scope to under-use. |
| `ACCESSFLOW_ACCESS_USAGE_MAX_ROWS_PER_TICK` | Optional | `50000` | Cap on audit events folded per organization per tick (#625). On a full page the cursor advances to the last event rather than the window end, so the undrained tail is picked up next tick instead of being skipped. |
| `ACCESSFLOW_ACCESS_USAGE_MAX_PAGES_PER_TICK` | Optional | `20` | Keyset pages read per organization per tick by `GrantUsageAggregationJob`. The read drains until a short page arrives; this bounds the work one very busy tenant can do in a single tick. Hitting it is logged and the cursor stops at the last applied event, so the remainder is picked up next tick rather than skipped. |
| `ACCESSFLOW_ACCESS_USAGE_MAX_TRACKED_TARGETS` | Optional | `200` | Cap on the distinct exercised tables/operations retained per grant (#625). A cap hit is logged, never silently truncated. |
| `ACCESSFLOW_ACCESS_USAGE_MAX_REPORT_ROWS` | Optional | `50000` | Hard cap on rows in a single over-provisioned access CSV export; beyond it the export is flagged truncated rather than shipping a partial inventory silently. |
| `ACCESSFLOW_ACCESS_USAGE_NUDGE_ENABLED` | Optional | `true` | Master switch for the `GRANT_STALE` staleness notification to org admins (#625). Set `false` to keep the report and the attestation evidence without any outbound nudge. |
| `ACCESSFLOW_ACCESS_USAGE_NUDGE_COOLDOWN` | Optional | `P30D` | ISO-8601 duration (#625). Minimum time between nudges for the same grant (tracked in `grant_usage_summary.nudged_at`), so the notification stays a nudge rather than an hourly drip. |
| `ACCESSFLOW_PUBLIC_BASE_URL` | Optional | `http://localhost:5173` | Public base URL used in notification email links and webhook payloads |
| `ACCESSFLOW_NOTIFICATIONS_RETRY_FIRST` | Optional | `PT30S` | ISO-8601 duration — delay before the first webhook retry |
| `ACCESSFLOW_NOTIFICATIONS_RETRY_SECOND` | Optional | `PT2M` | ISO-8601 duration — delay before the second webhook retry |
| `ACCESSFLOW_NOTIFICATIONS_RETRY_THIRD` | Optional | `PT10M` | ISO-8601 duration — delay before the third (final) webhook retry |
| `ACCESSFLOW_NOTIFICATIONS_DIGEST_POLL_INTERVAL` | Optional | `PT5M` | ISO-8601 duration (#1485). How often held emails (daily digest, quiet hours) are checked and sent. A summary can arrive this much later than the hour the user chose |
| `ACCESSFLOW_NOTIFICATIONS_DIGEST_MAX_AGE` | Optional | `P7D` | ISO-8601 duration (#1485). How long after it was due a held email is still retried when it cannot be sent. After that it is dropped, with a warning in the log. Zero or a negative value means the default |
| `ACCESSFLOW_NOTIFICATIONS_TELEGRAM_API_BASE_URL` | Optional | `https://api.telegram.org/` | Telegram Bot API base URL used by `TELEGRAM` notification channels. Override for air-gapped installs that route through an internal proxy. Trailing slash is added automatically when missing. |
| `ACCESSFLOW_NOTIFICATIONS_PAGERDUTY_API_BASE_URL` | Optional | `https://events.pagerduty.com/` | PagerDuty Events API v2 base URL used by `PAGERDUTY` notification channels. Override for air-gapped installs that route through an internal proxy. Trailing slash is added automatically when missing. |
| `ACCESSFLOW_NOTIFICATIONS_SLACK_LINK_CODE_TTL` | Optional | `PT10M` | ISO-8601 duration — TTL of the one-time Slack account-link code generated for `/accessflow link <code>` (stored single-use in Redis). |
| `ACCESSFLOW_NOTIFICATIONS_SLACK_SIGNATURE_TOLERANCE` | Optional | `PT5M` | ISO-8601 duration — acceptance window for the inbound Slack `X-Slack-Request-Timestamp` HMAC signature; also the replay-dedup window. Stale or replayed Slack callbacks outside this window are rejected with `401`. |
| `ACCESSFLOW_NOTIFICATIONS_TICKETING_SIGNATURE_TOLERANCE` | Optional | `PT5M` | ISO-8601 duration — acceptance window for the `X-AccessFlow-Timestamp` HMAC signature on inbound ServiceNow / Jira ticket-status webhooks (`/api/v1/integrations/{servicenow,jira}/webhook/{channelId}`, AF-453); also the replay-dedup window. |
| `ACCESSFLOW_SECURITY_INVITATION_TTL` | Optional | `P7D` | ISO-8601 duration. TTL of user-invitation tokens issued by `POST /admin/users/invitations`. A pending invitation past this duration is reported as expired and can no longer be accepted; an admin can resend it, or invite the same email again, to issue a fresh token. |
| `ACCESSFLOW_SECURITY_PASSWORD_RESET_TTL` | Optional | `PT1H` | ISO-8601 duration. TTL of password-reset tokens issued by `POST /api/v1/auth/password/forgot`. Tokens are single-use; users must request a new one if the link expires. |
| `ACCESSFLOW_SECURITY_PASSWORD_RESET_RESET_BASE_URL` | Optional | `http://localhost:5173` | Base URL embedded in password-reset emails. Set this to your production frontend origin (e.g. `https://accessflow.example.com`); the emailed link is `{base}/reset-password/{token}`. |
| `ACCESSFLOW_SECURITY_STEP_UP_TTL` | Optional | `PT5M` | ISO-8601 duration (AF-444). TTL of the single-use step-up token minted by `POST /auth/step-up` and consumed by the one-tap push decision endpoint. Keep short. |
| `ACCESSFLOW_SERVICEACCOUNTS_ROTATION_GRACE` | Optional | `PT24H` | ISO-8601 duration (#871). Default grace window when an admin rotates a service account's API key (`POST /admin/service-accounts/{id}/api-keys/{keyId}/rotate`): the replacement is issued immediately and the old key's `expires_at` is set to `now + grace` (or kept as is when its existing expiry is sooner), so a running agent or CI job keeps authenticating while the secret is swapped. A per-request `grace_period` overrides it. Rotation never revokes — a leaked key is handled by the revoke endpoint. |
| `ACCESSFLOW_SERVICEACCOUNTS_RATE_LIMIT_REQUESTS_PER_MINUTE` | Optional | `120` | Per-identity request cap per minute for **every API-key-authenticated request** — `/api/v1/**` and `/mcp/**` alike, never a JWT browser session (#873). A `service_accounts` row's own `rate_limit_per_minute` overrides it; a human's personal API key always gets this default. Redis fixed window; over the cap the API answers `429 SERVICE_ACCOUNT_RATE_LIMIT_EXCEEDED` with a `Retry-After` header, which the deployment CI wrappers honour. A value `<= 0` disables the per-minute limit. **Fails open:** when Redis is unreachable requests are served unmetered and a throttled WARN is logged — a rate limiter is a resource guardrail, not an authorization check. |
| `ACCESSFLOW_SERVICEACCOUNTS_RATE_LIMIT_REQUESTS_PER_DAY` | Optional | `0` | Per-identity daily cap on the same traffic (24 h fixed window); `0` (the default) = unlimited, a value `<= 0` disables it. Overridden per account by `service_accounts.rate_limit_per_day`. |
| `ACCESSFLOW_PUSH_VAPID_PUBLIC_KEY` | Optional | _(auto-generated)_ | Web Push VAPID public key (raw base64url, e.g. from `web-push generate-vapid-keys`) (AF-444). When set together with the private key it takes precedence; otherwise a keypair is auto-generated on first use and persisted (private key encrypted with `ENCRYPTION_KEY`) in `push_vapid_config`. |
| `ACCESSFLOW_PUSH_VAPID_PRIVATE_KEY` | Optional | _(auto-generated)_ | Web Push VAPID private key (raw base64url, paired with the public key) (AF-444). When unset, AccessFlow auto-generates and persists the keypair so push survives restarts and works across replicas. |
| `ACCESSFLOW_PUSH_VAPID_SUBJECT` | Optional | `mailto:accessflow@localhost` | VAPID `sub` claim — a `mailto:` or `https:` contact URL identifying this application server to push services (AF-444). |

#### Observability

| Variable | Required | Default | Description |
|----------|---------|---------|-------------|
| `ACCESSFLOW_TRACING_SAMPLING_PROBABILITY` | Optional | `1.0` | Micrometer Tracing sampling probability (`0.0` – `1.0`). Lower this in high-traffic deployments to reduce export volume; MDC trace ids and `ProblemDetail.traceId` are populated regardless. See [docs/05-backend.md](05-backend.md). |
| `OTEL_EXPORTER_OTLP_ENDPOINT` | Optional | — | Enables OTLP trace export (AF-454) when set. The **full OTLP/HTTP traces URL** of your collector — e.g. `http://tempo:4318/v1/traces`, `http://jaeger-collector:4318/v1/traces`, or `https://api.honeycomb.io/v1/traces` (the value is posted verbatim, so include the `/v1/traces` path). Unset = no export (default). `OtlpTracingEnvironmentPostProcessor` bridges it onto Spring Boot's `management.opentelemetry.tracing.export.otlp.endpoint`. See [docs/05-backend.md → "Observability and tracing"](05-backend.md#observability-and-tracing). |
| `OTEL_EXPORTER_OTLP_HEADERS` | Optional | — | Comma-separated OTLP request headers (`k1=v1,k2=v2`) — e.g. `x-honeycomb-team=YOUR_KEY` for Honeycomb, or a tenant header for Grafana Cloud. Only applied alongside `OTEL_EXPORTER_OTLP_ENDPOINT`. |
| `ACCESSFLOW_LOGGING_STRUCTURED_FORMAT` | Optional | — | When set, console logs are emitted as one JSON object per line in the named schema. Accepted values: `logstash` (recommended for ELK / OpenSearch), `ecs` (Elastic Common Schema, for Elastic SIEM), `gelf` (Graylog). When unset (default), AccessFlow emits the plain-text format with the `[accessflow-app,<traceId>,<spanId>]` prefix. The MDC `traceId` / `spanId` populated by the Micrometer tracing bridge are top-level fields in every JSON variant — no extra wiring needed. See [docs/05-backend.md → "Observability and tracing"](05-backend.md#observability-and-tracing). |

> **Spring Boot banner.** AccessFlow disables the ASCII banner at startup (`spring.main.banner-mode=off`) so it does not pollute JSON log streams or ELK pipelines. Operators who want it back can re-enable it via `SPRING_MAIN_BANNER_MODE=console` (Spring relaxed binding).

> **Overriding any other property.** Spring Boot's relaxed binding lets you override any
> `application.yml` key via its UPPER_SNAKE_CASE env-var equivalent — e.g.
> `spring.jpa.show-sql` → `SPRING_JPA_SHOW_SQL=true`. The tables above list the values we
> expect operators to tune; advanced framework knobs (`spring.flyway.*`, `spring.jpa.*`,
> `spring.servlet.multipart.*`, etc.) remain reachable via this mechanism.

> **AI provider config is not an environment variable.** Provider, model, API key, endpoint
> (Ollama only) and timeouts live in the per-organization `ai_config` table and are managed via
> `PUT /api/v1/admin/ai-config` at runtime (see [docs/05-backend.md → "AI Query Analyzer Service"](05-backend.md#ai-query-analyzer-service)). For OpenAI and Anthropic, Spring AI's built-in
> default base URLs are used; the `endpoint` column is read only when `provider = OLLAMA`. A
> fresh install has no AI configured until an ADMIN sets it; `POST /api/v1/admin/ai-config/test`
> returns `{"status":"ERROR", "detail":"AI is not configured…"}` until then. No `AI_PROVIDER` /
> `AI_API_KEY` / `AI_MODEL` env var is read.

---

### Prometheus metrics & Grafana dashboards (AF-454)

The backend exposes Prometheus metrics at **`/actuator/prometheus`** (bundled
`micrometer-registry-prometheus`). The endpoint is `permitAll` so an in-cluster Prometheus can
scrape it without a JWT — it carries no secrets, but it is operational data, so **keep `/actuator`
off the public ingress and restrict the endpoint with a NetworkPolicy.** Alongside the
auto-bound JVM / HTTP / HikariCP (`hikaricp_connections_*`) meters, AccessFlow emits proxy-pipeline
timers (`accessflow_query_execute_seconds_*`, `…_parse_…`, `accessflow_datasource_acquire_…`,
`accessflow_ai_analyze_…`) and workflow business meters (`accessflow_query_{submitted,approved,rejected,executed}_total`,
`accessflow_query_approval_latency_seconds_*`, `accessflow_ai_tokens_*`).

The Helm chart ships two pre-built Grafana dashboards (`charts/accessflow/dashboards/`) covering
query volume, approval SLAs, AI usage/cost, rejection rates, and pool stats. Enable them — and the
OTLP export + scrape annotations — with [`examples/values-observability.yaml`](../charts/accessflow/examples/values-observability.yaml):

```yaml
observability:
  tracing:
    otlp:
      enabled: true
      endpoint: http://tempo.observability.svc:4318/v1/traces   # → OTEL_EXPORTER_OTLP_ENDPOINT
    samplingProbability: "0.1"
  metrics:
    podAnnotations:
      prometheus.io/scrape: "true"
      prometheus.io/path: /actuator/prometheus
      prometheus.io/port: "8080"
dashboards:
  enabled: true            # ConfigMap labelled grafana_dashboard=1 for the Grafana sidecar
  annotations:
    grafana_folder: AccessFlow
```

`dashboards.enabled=true` renders a `grafana_dashboard`-labelled ConfigMap that the
kube-prometheus-stack Grafana sidecar auto-imports (override the discovery label via
`dashboards.labelKey` / `dashboards.labelValue`). OTLP export stays off until
`observability.tracing.otlp.endpoint` is set.

---

### Frontend Runtime Configuration

The React frontend is built once by Vite — `import.meta.env.VITE_*` values are *baked into
the bundle at build time* and cannot be changed by setting env vars on the running container.
To keep "build once, deploy many" possible, the frontend reads its config at page load from
`/runtime-config.js`, a tiny script that sets `window.__APP_CONFIG__`. Replacing that one
file is sufficient to retarget the bundle.

**Default file** (`frontend/public/runtime-config.js`, shipped in the image at
`/usr/share/nginx/html/runtime-config.js`):

```js
window.__APP_CONFIG__ = {
  apiBaseUrl: "http://localhost:8080",
  wsUrl: "ws://localhost:8080/ws",
};
```

**Resolution precedence** (in `src/config/runtimeConfig.ts`):

1. `window.__APP_CONFIG__.{apiBaseUrl,wsUrl}` from `runtime-config.js` — production override.
2. `import.meta.env.VITE_API_BASE_URL` / `VITE_WS_URL` — build-time, only relevant for
   `npm run dev`.
3. Hard-coded `http://localhost:8080` / `ws://localhost:8080/ws`.

#### Config keys

| Key | Default | Description |
|-----|---------|-------------|
| `apiBaseUrl` | `http://localhost:8080` | Base URL for `axios` REST calls and OAuth2 redirects |
| `wsUrl` | `ws://localhost:8080/ws` | WebSocket URL — the JWT is appended as `?token=` automatically |

#### Docker Compose — bind-mount the file

```yaml
frontend:
  image: ghcr.io/bablsoft/accessflow-frontend:latest
  volumes:
    - ./runtime-config.js:/usr/share/nginx/html/runtime-config.js:ro
  ports:
    - '3000:80'
```

Where `./runtime-config.js` on the host contains your environment's URLs.

#### Kubernetes — mount from a ConfigMap

```yaml
apiVersion: v1
kind: ConfigMap
metadata:
  name: accessflow-frontend-config
data:
  runtime-config.js: |
    window.__APP_CONFIG__ = {
      apiBaseUrl: "https://accessflow.company.com",
      wsUrl: "wss://accessflow.company.com/ws",
    };
---
# In the frontend Deployment:
spec:
  template:
    spec:
      containers:
        - name: frontend
          volumeMounts:
            - name: runtime-config
              mountPath: /usr/share/nginx/html/runtime-config.js
              subPath: runtime-config.js
      volumes:
        - name: runtime-config
          configMap:
            name: accessflow-frontend-config
```

The Helm chart renders this ConfigMap automatically from
`config.frontend.{apiBaseUrl,wsUrl}` (see [Full `values.yaml`](#full-valuesyaml) above).

> **Cache.** The default nginx image serves `runtime-config.js` with the same caching
> headers as other static assets. For zero-restart updates, configure your reverse proxy to
> serve this single file with `Cache-Control: no-store` (or version it with a query string
> on the `<script>` tag).

---

## Database Hardening

### audit_log role separation

The application **never** issues `UPDATE`, `DELETE`, or `TRUNCATE` against `audit_log` —
writes go through `AuditLogService.record(...)` which only `INSERT`s, and reads through
`AuditLogService.query(...)` which only `SELECT`s (see [docs/07-security.md → "Audit log
integrity"](07-security.md)).

Five pieces enforce that contract at the database layer:

1. **Two Postgres roles**, not one. The general `DB_USER` (default `accessflow`) handles
   every connection except audit writes. A dedicated `AUDIT_DB_USER` (default
   `accessflow_audit`) owns `audit_log` and is the only principal that INSERTs rows.
2. **Flyway migration `V38__audit_log_role_separation.sql`** runs automatically on backend
   startup. It transfers ownership of `audit_log` to `AUDIT_DB_USER`, revokes all privileges
   from `DB_USER`, and re-grants only `SELECT` (for the admin read endpoint).
3. **Flyway migration `V217__release_audit_role_membership.sql`** ends `DB_USER`'s
   membership in `AUDIT_DB_USER` (issue #1420). A non-superuser can only run V38's
   `ALTER TABLE … OWNER TO` while it is a member of the new owner — but a member holds
   every privilege of that role and can `SET ROLE` to it, so for as long as the membership
   exists the REVOKE in V38 does not bite. A role cannot revoke its own membership, so
   provisioning also installs `accessflow_provisioning.release_audit_membership()`, a
   `SECURITY DEFINER` function owned by the administrator that granted the membership. It
   does nothing but revoke it (and the audit role's `CREATE` on the schema, needed only
   for the transfer), and V217 calls it.
4. **The `public` schema belongs to an administrator, not to `DB_USER`.** PostgreSQL lets
   the owner of a schema `DROP` any table in it, whoever owns the table, and a role that
   owns the database owns `public` by default. Provisioning therefore hands the schema to
   the administrator and leaves `DB_USER` the `CREATE` privilege Flyway needs.
5. **`DB_USER` cannot create a schema.** Application code names the table `audit_log`, and
   PostgreSQL looks a bare name up along the connection's `search_path`, where a schema
   named after the connecting role comes before `public`. A role that may create a schema
   could put another relation of that name there. `DB_USER` needs no schema of its own, so
   provisioning gives it neither ownership of the database, which carries that right, nor
   `CREATE` on it. The backend does not rely on this alone: it writes to the table by its
   schema-qualified name and the verifier refuses a read that reached another relation (see
   [07-security.md → Audit Log Integrity](07-security.md#audit-log-integrity)).

The application wires the second role into a separate Hikari pool. `DefaultAuditLogService`
INSERTs through it; everything else (including reads on `audit_log`) goes through the
primary `DataSource`.

**The audit role must exist before Flyway runs.** The migration aborts startup with a
clear error if it does not.

> **`DB_USER` must not be a superuser, and must not own or administer the audit role.**
> PostgreSQL does not check privileges for a superuser, so no grant, revoke or ownership
> change restricts one. The separation described here holds only when `DB_USER` is an
> ordinary role — as in the Helm chart, or an external Postgres provisioned as below.

#### Docker Compose

The bundled [`docker-compose.yml`](../docker-compose.yml) bind-mounts
[`deploy/postgres-init/`](../deploy/postgres-init/) into
`/docker-entrypoint-initdb.d` on the `postgres` service. The script
[`01-audit-role.sql`](../deploy/postgres-init/01-audit-role.sql) runs once on first init
of the Postgres data volume — it creates `accessflow_audit`, takes over the `public`
schema, grants the `accessflow` role the temporary membership V38 needs, and installs the
release function V217 calls.

**What the compose stacks do not guarantee.** In the zero-config demo stack and in the
production-style compose file above, `DB_USER` is the image's `POSTGRES_USER` — the
cluster's bootstrap superuser. The application still routes every audit INSERT through
the `accessflow_audit` pool and never issues `UPDATE`/`DELETE`/`TRUNCATE`, and the HMAC
chain still makes tampering detectable, but the database itself will **not** refuse a
write to `audit_log` on the general connection: the "Verifying the grants" check below
does not print *permission denied* there. To get the database-layer guarantee with
Compose, keep `POSTGRES_USER` as an administrative account the backend never uses and
give the backend its own role, created before the first backend start:

```sql
-- As POSTGRES_USER, before the backend first starts.
CREATE ROLE accessflow_app LOGIN PASSWORD '<strong password>';
GRANT CONNECT, TEMPORARY ON DATABASE accessflow TO accessflow_app;
```

Then set `DB_USER=accessflow_app` (and its password), and run the SQL from
[External Postgres](#external-postgres-or-managed-dbaas) below with `accessflow_app` in
place of `accessflow` — minus its `CREATE ROLE accessflow_audit` line, which the init
script has already run.

For the demo, `AUDIT_DB_PASSWORD` defaults to `accessflow_audit` (override via the env
var when running in production).

#### Helm

With the bundled PostgreSQL subchart (`postgresql.enabled=true`), the backend Deployment
runs an `audit-role-provisioner` initContainer (see
[`templates/backend-deployment.yaml`](../charts/accessflow/templates/backend-deployment.yaml))
that connects as the `postgres` admin before every backend start. It creates or updates
the audit role with the password from the chart-managed Secret
`{release}-accessflow-audit-db`, takes over the `public` schema, installs the release
function, and manages the membership by state: it is granted only until V38 has handed
`audit_log` to the audit role, and revoked on every start after that. The application role
(`postgresql.auth.username`) is an ordinary role, so the separation is enforced. The
Secret carries `helm.sh/resource-policy: keep` so its value survives `helm uninstall` in
lock-step with the postgresql PVC (the same pattern used by the main DB Secret in
[`templates/db-secret.yaml`](../charts/accessflow/templates/db-secret.yaml)).

The backend Deployment exposes the same Secret to the application as `AUDIT_DB_PASSWORD`
and emits `AUDIT_DB_USER` from the ConfigMap so the audit `DataSource` bean can
authenticate.

To bring your own audit Secret (sealed-secrets, External Secrets Operator, Vault…),
override `audit.db.existingSecret` in your values. This path is fully supported only
when `postgresql.enabled=false` (external Postgres) — when the bundled subchart is in
use, the chart always manages the audit-db Secret to keep the provisioner and the
backend pointing at the same value.

#### External Postgres (or managed DBaaS)

When `postgresql.enabled=false`, run the role provisioning manually against your managed
database, as an administrator, before the first `helm install`:

```sql
-- Replace the role and database names to match your deployment.
CREATE ROLE accessflow_audit LOGIN PASSWORD '<strong password>';
GRANT CONNECT ON DATABASE accessflow TO accessflow_audit;
-- The schema owner can drop any table in it: keep `public` away from the app role.
ALTER SCHEMA public OWNER TO CURRENT_USER;
GRANT USAGE, CREATE ON SCHEMA public TO accessflow;
-- A role that may create a schema can put a relation named audit_log ahead of the table.
ALTER DATABASE accessflow OWNER TO CURRENT_USER;
REVOKE CREATE ON DATABASE accessflow FROM accessflow;
-- Temporary: V38's ALTER TABLE … OWNER TO needs the app role to be a member of the new
-- owner, and the new owner to hold CREATE on the schema. V217 ends both through the
-- function below.
GRANT USAGE, CREATE ON SCHEMA public TO accessflow_audit;
GRANT accessflow_audit TO accessflow;

CREATE SCHEMA IF NOT EXISTS accessflow_provisioning;
GRANT USAGE ON SCHEMA accessflow_provisioning TO accessflow;
CREATE OR REPLACE FUNCTION accessflow_provisioning.release_audit_membership() RETURNS void
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
BEGIN
    REVOKE accessflow_audit FROM accessflow;
    REVOKE CREATE ON SCHEMA public FROM accessflow_audit;
END $$;
REVOKE ALL ON FUNCTION accessflow_provisioning.release_audit_membership() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION accessflow_provisioning.release_audit_membership() TO accessflow;
```

The function must be created by the same administrator that ran the `GRANT`, and in a
schema other than `public` — Flyway refuses to initialise a `public` schema that already
contains objects. If you would rather not install it, skip the last block and run
`REVOKE accessflow_audit FROM accessflow;` yourself once the backend has started for the
first time. V217 logs a warning on that first start — once, since a migration runs once —
and until you revoke, the separation is not in effect.

If your provider does not let an administrator take over `public`, leave out the
`ALTER SCHEMA` line (and, if it will not let you take over the database either, the
`ALTER DATABASE` line, in which case `DB_USER` keeps the right to create schemas and only the
backend's own checks stand in the way). Everything else still holds, with one limit: `DB_USER` can then
`DROP TABLE audit_log`. It still cannot change or delete rows, and a dropped table is
not a silent edit — the backend fails on its next audit write.

Then store the password under a Kubernetes Secret and point the chart at it:

```yaml
audit:
  db:
    username: accessflow_audit
    existingSecret: accessflow-pg-audit-secret
    existingSecretPasswordKey: password
```

See [`charts/accessflow/examples/values-external-services.yaml`](../charts/accessflow/examples/values-external-services.yaml)
for the full external-services template.

#### Upgrading an existing deployment

Deployments provisioned before issue #1420 still carry the membership, so their general
role can write `audit_log`. Releases before the fix for issue #1418 also *relied* on it —
they sent audit INSERTs over the general connection — so a backend from such a release
fails every audited action once the membership is gone. Stop the old backend before the
membership is removed (`kubectl scale deployment <release>-accessflow-backend
--replicas=0`, or `docker compose stop backend`) rather than rolling over it.

| Deployment | What to do |
|---|---|
| Helm, bundled PostgreSQL | Scale the backend to 0, then `helm upgrade`. No SQL to run: the new `audit-role-provisioner` revokes the membership and takes over the schema before the upgraded backend starts. |
| External Postgres / DBaaS | With the backend stopped, run as the administrator that granted the membership: `REVOKE accessflow_audit FROM accessflow; REVOKE CREATE ON SCHEMA public FROM accessflow_audit; ALTER SCHEMA public OWNER TO CURRENT_USER; GRANT USAGE, CREATE ON SCHEMA public TO accessflow; ALTER DATABASE accessflow OWNER TO CURRENT_USER; REVOKE CREATE ON DATABASE accessflow FROM accessflow;`. V217 cannot do this for you; it logs `Role "accessflow" is still a member of "accessflow_audit"` once, on the first start after the upgrade, and nothing re-checks afterwards — run the verification below. |
| Any, from a release before the table was found by its owner | `AUDIT_DB_USER` must be the role that owns `audit_log` (V38 made it so). If it was later pointed at another role that only holds `INSERT`, the backend now refuses to start, with `Expected one audit_log table owned by the audit role (AUDIT_DB_USER)` in the log: give the table to that role, or point `AUDIT_DB_USER` back. |
| Docker Compose, `DB_USER` = `POSTGRES_USER` | Nothing to do, and nothing gained: V217 removes the membership, but a superuser is not restricted by it (see above). |
| Docker Compose, separate non-superuser `DB_USER` | With the backend stopped, re-run [`01-audit-role.sql`](../deploy/postgres-init/01-audit-role.sql) as `POSTGRES_USER` (it is idempotent and revokes the membership once V38 has run), adjusting the role names if yours differ. |

#### Verifying the grants

After deployment, confirm at the database layer that the general role can no longer
mutate `audit_log`, and cannot become its owner:

```bash
# Connect as the general DB_USER (NOT the audit role or an administrator).
psql "$DB_URL" -c "DELETE FROM audit_log WHERE id IS NULL"
# Expected: ERROR:  permission denied for table audit_log
psql "$DB_URL" -c "SET ROLE accessflow_audit"
# Expected: ERROR:  permission denied to set role "accessflow_audit"
psql "$DB_URL" -Atc "SELECT pg_get_userbyid(nspowner) = current_user FROM pg_namespace WHERE nspname = 'public'"
# Expected: f   (t means DB_USER owns the schema and could DROP TABLE audit_log)
psql "$DB_URL" -Atc "SELECT has_database_privilege(current_user, current_database(), 'CREATE')"
# Expected: f   (t means DB_USER can create a schema, and with it a second audit_log)
psql "$DB_URL" -Atc "SELECT nspname FROM pg_namespace WHERE nspname !~ '^pg_' AND nspname <> 'information_schema' AND (has_schema_privilege(current_user, oid, 'CREATE') OR pg_get_userbyid(nspowner) = current_user)"
# Expected: public   (any other schema is one DB_USER could already put an audit_log in)
psql "$DB_URL" -Atc "SELECT n.nspname, c.relkind, pg_get_userbyid(c.relowner) FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace WHERE c.oid = to_regclass('audit_log')"
# Expected: public|r|accessflow_audit   (the schema the migrations ran in, an ordinary table, the audit role)
psql "$DB_URL" -Atc "SELECT rolsuper FROM pg_roles WHERE rolname = current_user"
# Expected: f
```

If either of the first two statements succeeds, the membership is still in place (or
`DB_USER` is a superuser) — see "Upgrading an existing deployment" above.

`AuditRoleProvisioningIntegrationTest` asserts the same properties on every backend build:
it provisions a non-superuser role with the shipped `01-audit-role.sql`, runs every
migration as that role, and checks that `INSERT`, `UPDATE`, `DELETE`, `TRUNCATE`,
`DROP TABLE`, `SET ROLE` and `CREATE SCHEMA` are all refused.

---

## Disaster Recovery

AccessFlow's own state — organizations, users, datasource configs (with AES-encrypted
credentials), review plans, query history, and the tamper-evident `audit_log` — lives
entirely in its internal PostgreSQL. Disaster recovery therefore reduces to three
concerns: **backing up that database**, **restoring it correctly** (the `audit_log`
ownership split makes a naive restore subtly wrong), and **proving the audit chain
survived intact**.

### Backup strategy (Helm)

The chart ships an opt-in backup CronJob (AF-458):

```yaml
backup:
  enabled: true
  schedule: "0 2 * * *"        # cron, UTC
  retention:
    keepLast: 14               # prune to the newest N dumps after each run
  persistence:
    size: 50Gi
    # storageClass: nfs-client       # NFS destination — no upload step needed
    # existingClaim: my-backups-pvc  # or bring your own PVC
```

Each run executes `pg_dump -Fc` of the AccessFlow database into
`accessflow-<UTC timestamp>.dump` on a dedicated backups PVC (annotated
`helm.sh/resource-policy: keep`, so it survives `helm uninstall`), then prunes to the
newest `retention.keepLast` dumps. Against the bundled subchart the dump runs as the
`postgres` admin; against `externalDatabase` it defaults to the app credentials (the
app role retains SELECT on `audit_log` per V38), overridable via `backup.db.*`.

To ship dumps off-cluster (S3, GCS, Azure Blob, SFTP, …) enable the rclone upload
step — one mechanism for every backend rclone supports:

```bash
kubectl create secret generic accessflow-rclone \
  --from-file=rclone.conf=$HOME/.config/rclone/rclone.conf
```

```yaml
backup:
  upload:
    enabled: true
    remote: "s3backup:my-bucket/accessflow"
    existingSecret: accessflow-rclone
```

For Docker Compose deployments, run the equivalent by hand or on a host cron:
`docker compose exec postgres pg_dump -Fc -U postgres accessflow > accessflow-$(date -u +%Y%m%dT%H%M%SZ).dump`.

> **What else to back up:** the chart-managed Secrets (`ENCRYPTION_KEY`,
> `JWT_PRIVATE_KEY`, the audit-role password — all `helm.sh/resource-policy: keep`).
> Encrypted datasource credentials in a restored database are **unreadable without the
> original `ENCRYPTION_KEY`**, and the audit-chain verification below needs the original
> `AUDIT_HMAC_KEY` (or `ENCRYPTION_KEY`, from which it is HKDF-derived when unset).
> Export them once and store them with your backups:
> `kubectl get secret <release>-accessflow-secrets -o yaml > secrets-backup.yaml`.

### Restore runbook (Helm)

1. **Stop writes** — scale the backend to zero:
   ```bash
   kubectl scale deployment <release>-accessflow-backend --replicas=0
   ```
2. **Run the restore Job** (a `post-upgrade` helm hook, rendered only while
   `restore.enabled=true` and a dump file is named):
   ```bash
   helm upgrade <release> accessflow/accessflow --reuse-values \
     --set restore.enabled=true \
     --set restore.dumpFile=accessflow-20260717T020000Z.dump
   ```
   The Job waits for Postgres, provisions the `accessflow_audit` role idempotently
   (without the temporary membership — `pg_restore` runs as an admin), then runs
   `pg_restore --clean --if-exists --exit-on-error` **as an admin role** — deliberately
   *without* `--no-owner`/`--no-acl`, so `audit_log` comes back owned by the audit role
   with the V38 REVOKE/GRANT ACLs intact. For `postgresql.enabled=false` provide admin
   credentials via `restore.db.existingSecret`. A dump does not carry the database's
   owner or its privileges: after restoring into a new database outside the bundled
   Helm path, run the two `ALTER DATABASE … OWNER TO` / `REVOKE CREATE ON DATABASE`
   statements from "audit_log role separation" again. Restoring into a cluster whose role
   names differ from the dump's is out of scope — that requires a manual
   `--no-owner --no-acl` restore plus re-owning `audit_log` by hand.
3. **Verify the audit chain on first boot** — scale the backend back up with the
   startup verifier enabled:
   ```yaml
   backend:
     env:
       ACCESSFLOW_AUDIT_VERIFY_CHAIN_ON_STARTUP: "true"
   ```
   ```bash
   helm upgrade <release> accessflow/accessflow --reuse-values \
     --set restore.enabled=false \
     --set backend.env.ACCESSFLOW_AUDIT_VERIFY_CHAIN_ON_STARTUP=true
   kubectl logs deployment/<release>-accessflow-backend | grep "Audit chain"
   ```
   The verifier walks **every organization's** `audit_log` HMAC chain on
   `ApplicationReadyEvent` and logs `Audit chain OK for organization … (N rows checked)`
   per org, or `Audit chain BROKEN …` with the first bad row id and reason. It never
   fails startup. Disable the flag again after a clean run — it re-walks the full table
   on every boot. The same sweep is available per-organization at
   `GET /api/v1/admin/audit-log/verify`.
4. **Key caveat** — verification recomputes HMACs with the *running* deployment's key
   material. A restored database paired with a rotated `AUDIT_HMAC_KEY` (or a different
   `ENCRYPTION_KEY` when the HMAC key is derived) reports every chain as broken even
   though the data is fine — restore the original Secrets from step "What else to back
   up" first, then re-verify before suspecting tampering.

### Failover runbook (external database)

For `postgresql.enabled=false` deployments on managed Postgres (RDS, Cloud SQL, …),
prefer the platform's replication + PITR over dump-based recovery, and keep the chart's
CronJob as the portable, offline-restorable layer. To fail over:

1. Promote the replica / restore the PITR target per your platform's procedure.
2. Repoint the chart: `--set externalDatabase.host=<new-endpoint>` (credentials
   unchanged when the replica carries the same roles — including `accessflow_audit`).
3. Roll the backend and run the audit-chain verification boot (step 3 above).

AccessFlow's proxy holds no durable state outside Postgres — Redis carries only token
revocations, scheduler locks, and caches, all safe to lose on failover.

### Offline / air-gapped AI fallback

Related resilience knob: mark a local Ollama AI configuration as an organization-wide
**fallback** (`fallback_priority`, AF-458) so query analysis degrades to the in-cluster
model when the primary cloud provider is unreachable — see
[docs/05-backend.md → AI provider fallback pool](05-backend.md) and
[`charts/accessflow/examples/values-airgapped.yaml`](../charts/accessflow/examples/values-airgapped.yaml).
Ollama verifies pulled model blobs by SHA-256 digest natively, so pre-pulling from an
internal mirror keeps the model integrity-checked without extra tooling.

---

## Health Checks

| Endpoint | Purpose |
|----------|---------|
| `GET /actuator/health` | Spring Boot health (DB, Redis connectivity) |
| `GET /actuator/health/liveness` | Kubernetes liveness probe |
| `GET /actuator/health/readiness` | Kubernetes readiness probe |
| `GET /actuator/info` | Version and build info |

Kubernetes probe config:
```yaml
livenessProbe:
  httpGet:
    path: /actuator/health/liveness
    port: 8080
  initialDelaySeconds: 30
  periodSeconds: 10

readinessProbe:
  httpGet:
    path: /actuator/health/readiness
    port: 8080
  initialDelaySeconds: 10
  periodSeconds: 5
```

---

## Releases

Releases are published to **GitHub Container Registry** at
[`ghcr.io/bablsoft/accessflow-backend`](https://github.com/bablsoft/accessflow/pkgs/container/accessflow-backend)
and
[`ghcr.io/bablsoft/accessflow-frontend`](https://github.com/bablsoft/accessflow/pkgs/container/accessflow-frontend),
tagged with the semver release version (e.g. `1.2.3`) and a moving tag — `latest` for a
stable release, `beta` for a pre-release (see [Installing a pre-release / beta build](#installing-a-pre-release--beta-build)).
Both images are multi-arch (`linux/amd64`, `linux/arm64`).

### Cutting a release

Maintainers run the **Release** workflow from the Actions tab
(`.github/workflows/release.yml`) and supply a `version` input (without the leading
`v`, e.g. `1.2.3`). The workflow:

1. Bumps `backend/pom.xml` (`mvn versions:set`) and `frontend/package.json`
   (`npm version`).
2. Creates a detached commit `chore(release): vX.Y.Z`, tags it as `vX.Y.Z`, and
   pushes only the tag — `main` is never modified, so `main` always reflects
   `1.0.0-SNAPSHOT` for the next development cycle.
3. Publishes each engine plugin version that is not out yet as a GitHub Release of its
   own (`engine-<engine>-<version>`).
4. Builds and pushes the two Docker images — in two parallel jobs, since they are
   independent and each multi-arch build is slow — under `:X.Y.Z` plus a moving tag
   (`:latest` for a GA release, `:beta` for a pre-release).
5. Publishes a **GitHub Release** with auto-generated changelog notes (PRs and
   commits between the previous tag and this one), flagged pre-release when the
   version carries a `-suffix`.
6. Publishes the Helm chart and the connector catalog to `gh-pages`, then deploys the
   GitHub Pages site.

**Order matters for GA releases.** The `prep-gh-release` skill writes the release's
entry onto the public changelog (`website/changelog/index.html`) and bumps
`website/version.json`, and merging that prep PR deploys the website. From that moment
every self-hosted install announces the new version and links to its changelog entry —
so dispatch **Release** immediately after the prep PR merges, not days later. Betas
never touch `version.json`, so they need no such care.

### Installing a pre-release / beta build

Maintainers cut a beta by running the same **Release** workflow with a pre-release
semver — append a `-suffix`, e.g. `1.2.0-beta.1` or `1.0.0-rc.1`. The workflow
auto-detects the `-` and publishes the images under `:1.2.0-beta.1` **and** a moving
`:beta` tag, **without** touching `:latest`. The GitHub Release is flagged "Pre-release"
and the beta chart is added to the Helm index but excluded from default resolution. This
keeps every production consumer — `docker compose up`, a plain `helm install` — on the
last stable release until you opt in.

**Docker Compose.** The demo [`docker-compose.yml`](../docker-compose.yml) pins `:latest`.
To test a beta, drop a `docker-compose.override.yml` next to it (Compose merges it
automatically) pinning the moving `beta` tag or an exact build:

```yaml
# docker-compose.override.yml — internal beta testing only
services:
  backend:
    image: ghcr.io/bablsoft/accessflow-backend:beta    # or :1.2.0-beta.1
  frontend:
    image: ghcr.io/bablsoft/accessflow-frontend:beta   # or :1.2.0-beta.1
```

Then `docker compose pull && docker compose up -d`. Delete the override file to return to
the stable `:latest` images.

**Helm.** Helm excludes pre-release chart versions from default resolution, so you must
opt in with `--devel` and pin the exact version:

```bash
helm repo update
helm search repo accessflow/accessflow --devel --versions   # lists betas too
helm install accessflow accessflow/accessflow \
  --version 1.2.0-beta.1 --devel \
  --namespace accessflow --create-namespace
```

Alternatively, install the stable chart but override just the image tags to the moving
`beta` tag — useful when the chart templates haven't changed between GA and the beta:

```bash
helm install accessflow accessflow/accessflow \
  --set image.backend.tag=beta --set image.frontend.tag=beta \
  --namespace accessflow --create-namespace
```

> Betas are for internal testing only — no upgrade-path guarantees between a beta and the
> GA it precedes. Treat their databases as disposable.

### Version surfacing

The released version is observable end-to-end:

| Source | Where to read it |
|--------|------------------|
| Backend | `GET /actuator/info` → `build.version` (populated by Spring Boot's `build-info` Maven goal, exposed unauthenticated alongside `/actuator/health`). |
| Frontend | Sidebar brand mark (`v1.2.3` under the AccessFlow name). Injected by Vite via `__APP_VERSION__` from the `APP_VERSION` build-arg. |
| Git tag | `git ls-remote --tags origin` → `refs/tags/vX.Y.Z`. Checking out the tag shows pom.xml and package.json at the bumped version. |

The three are guaranteed to agree because the release workflow uses the same
single `version` input as build-arg, version-bump target, and tag name.

---

## Upgrading

1. Pull the new image tag.
2. Flyway runs automatically on startup and applies any new migration scripts.
3. For Kubernetes: `helm upgrade accessflow accessflow/accessflow --values my-values.yaml`
4. Rolling update strategy ensures zero downtime (multiple replicas + PDB).

### Upgrade notes

- **Datasources: the "Require review for reads" and "Require review for writes" switches are gone —
  check that your review plans say what you meant.** The two switches were saved but never used: no
  query ever waited for a person because of them, and that has not changed. An admin may have
  believed that every `SELECT`, or every write and schema change, waits for a person when it did
  not. Find the datasources where a switch was on and the plan does not require the same:

  ```sql
  SELECT o.name AS organization, d.name AS datasource, p.name AS review_plan,
         d.require_review_reads, d.require_review_writes,
         p.requires_human_approval, p.auto_approve_reads
  FROM datasources d
  JOIN organizations o ON o.id = d.organization_id
  JOIN review_plans p ON p.id = d.review_plan_id
  WHERE (d.require_review_reads AND (NOT p.requires_human_approval OR p.auto_approve_reads))
     OR (d.require_review_writes AND NOT p.requires_human_approval);
  ```

  Where `requires_human_approval` is false, the plan approves **writes and schema changes** as well
  as reads without a person. The writes switch was on by default, so such a row does not prove that
  anyone chose it; check that the plan is what you want. To make writes wait, use a plan with
  **Require human approval** on; to make reads wait too, also turn **Auto-approve reads** off. A
  datasource with no plan is not listed: without a plan, queries wait for a reviewer. Also check
  routing policies with the `AUTO_APPROVE` action and access grants that pre-approve queries: both approve
  without the plan. The REST fields `require_review_reads` / `require_review_writes`, the bootstrap
  keys `requireReviewReads` / `requireReviewWrites` and the Terraform attributes are still accepted
  and still have no effect. Bootstrap logs a warning for each datasource that sets one, and the
  Terraform provider shows a deprecation warning; remove them, because a later release drops them.
  The MCP tool `list_datasources` no longer returns the two values. API connectors are not
  affected: their own review switches work.
- **SCIM: a user your identity provider creates as disabled is now created deactivated.** A
  `POST /scim/v2/Users` with `active: false` used to create an active user and answer
  `"active": true`. It now creates the user deactivated and takes no seat of the user quota. This
  matters where the provider sends disabled accounts (Entra ID with `accountEnabled` mapped to
  `active`). Users created before the upgrade are not changed: compare the accounts your provider
  holds as disabled with the active users on the **Users** page and deactivate the ones that
  should not be active, at the provider or here.
- **SCIM: only the work or primary email changes a user's email.** With the email mapping set to
  `emails.primary`, a PATCH on any `emails` path used to replace the user's email with the value
  sent — also for a second address (`emails[type eq "home"].value`), and for a flag
  (`emails[…].primary`), which stored the text `true` as the email. Such a user can no longer be
  matched at SSO sign-in. A PATCH now changes the email only through the work entry, the primary
  entry, the entry holding the current address, or a whole `emails` list; other `emails` paths are
  ignored, and a value that is not a non-empty string is refused with **400**. If you use that
  mapping with a provider that sends several email types, check **Users** for emails that are not
  the work address and correct them at the provider (a later sync of the work address fixes the
  row). The default mapping (`userName`) is unaffected.
- **Cassandra / ScyllaDB, BigQuery, Databricks: four refusals of statements that should run.**
  None of them changes which rows a policy allows.
  - *Cassandra / ScyllaDB — a policy on an `inet` or `blob` key column.* The policy value was sent
    as text and the server refused every statement on the table. It is now sent as an address or
    as bytes. Write an address in full (`10.0.0.1`, `2001:db8::1`; a host name, `127.1` and
    `010.0.0.1` and an IPv4 address inside an IPv6 one, `::ffff:10.0.0.1`, are refused) and
    bytes as `0x` followed by hexadecimal digits (`0xCAFE`). A
    stored value in any other form is now refused with a message that names the column and its
    type, where before the server refused it.
  - *Cassandra / ScyllaDB — a range of your own under a range policy.* With a policy `ts < 5`, a
    statement with `WHERE … AND ts < 3` was refused, because the database takes one condition per
    bound. It now runs: a bound at least as tight as the policy's needs nothing added. A looser
    bound (`ts < 9`) is still refused. Decided for whole-number and text key columns.
  - *BigQuery — a policy on a `BYTES` column.* The value was sent as text and BigQuery refused the
    comparison. It is now compared with the UTF-8 bytes of the text, as `CAST(value AS BYTES)`
    reads it. Bytes that are not text cannot be written as a policy value, and a value written
    like `0xCAFE` is refused, because it may be meant as those two bytes.
  - *Databricks — `column:field`.* A field read out of a JSON string or `VARIANT`
    (`raw:store.owner`) was refused as a parameter marker; only `` raw:`store` `` and
    `raw:['store']` ran. It now runs. `:name` markers are still refused.

  Needs Cassandra / ScyllaDB engine `1.0.10`, BigQuery engine `1.0.14` and Databricks engine
  `1.0.15`.
- **Databricks, BigQuery: a masked value could come back under the wrong column.** A statement
  that cast to a `STRUCT` type with quoted field names (``STRUCT<`p` INT, `q` INT>``) in one
  branch of a `UNION` had its columns counted wrongly, and a masked column selected in a later
  branch was returned unmasked. Such types are now read whole. On all three warehouses a nested
  field whose name has a character outside ASCII is also masked whenever its column holds a
  masked field. Needs Databricks engine `1.0.15`, BigQuery engine `1.0.14` and Snowflake engine
  `1.0.17`.
- **Retention: a policy that was switched off could still run once — check soft-delete policies
  switched off through the API.** A retention run is staged while its policy is enabled and
  executed at the next execution tick (`ACCESSFLOW_LIFECYCLE_POLICY_EXECUTION_INTERVAL`, 5 minutes
  by default). The policy was not read again, so a run staged before its policy was switched off
  was still executed once. A `HARD_DELETE` policy deleted its expired rows, and a `SOFT_DELETE`
  policy **removed the rows for good** instead of marking them — unless another enabled soft-delete
  policy covered the same table — while the run and its audit row still say `SOFT_DELETE`. A saved
  policy is switched off only by `PUT /api/v1/lifecycle/policies/{id}` with `enabled: false`; the
  web app does not edit a saved policy, so an organization that never sent that request is not
  affected. To find such a run, export the `RETENTION_POLICY_UPDATED` audit rows
  (`GET /api/v1/admin/audit-log/export.csv?action=RETENTION_POLICY_UPDATED`) and keep those whose
  `metadata_json` has `enabled` false. Use the export and not the audit-log query: the query is
  paged and returns the newest 20 rows unless asked for more. The audit page makes the same export:
  choose the action in its filter, then **Export CSV**. For each row kept, look in the same export
  for `action=RETENTION_POLICY_EXECUTED` for a row of the same policy (`resource_id`) written after it
  and before the policy was switched on again — normally one, within one execution interval. Its
  `table` and `affected_rows` say what was removed. An export stops at 50,000 rows and then
  answers with the header `X-AccessFlow-Export-Truncated: true`; narrow it with `from` and `to`.
  Rows removed before the upgrade are not restored, and neither that audit row nor the run's
  `lifecycle_runs` row, which the retention-adherence report is built from, is rewritten. The
  `RETENTION_POLICY_UPDATED` row is written best-effort, so its absence proves nothing. A staged
  run of a policy that has been switched off or deleted now ends `FAILED` without acting. See
  [05-backend.md → A staged retention run and its policy](05-backend.md#staged-retention-run).
- **Retention: a run of a policy edited after staging was recorded with its old action.** A run is
  executed from the policy as it is stored when the run is picked up, and its `lifecycle_runs` row
  kept the action it was staged with. For a policy whose action was changed in between
  (`PUT /api/v1/lifecycle/policies/{id}`; the web app does not edit a saved policy) the rows were
  handled as the new action says, while the run row, the retention-adherence report built from it
  and the audit row's `method` kept the old one — a physical delete could be recorded as
  `SOFT_DELETE`. The run row now takes the stored policy's action and method when it is picked up.
  To find a past run, export the `RETENTION_POLICY_EXECUTED` audit rows
  (`GET /api/v1/admin/audit-log/export.csv?action=RETENTION_POLICY_EXECUTED`) and look for a
  `metadata_json` whose `action` and `method` disagree, such as `action` `HARD_DELETE` with
  `method` `SOFT_DELETE(deleted_at)`. Those audit rows and their run rows are not rewritten.
- **Retention: a failed run now leaves an audit row.** Only a completed retention run wrote an
  audit row (`RETENTION_POLICY_EXECUTED`); a failed one was in `lifecycle_runs` and the server log
  alone. A run that ends `FAILED` now writes `RETENTION_POLICY_FAILED`, with `reason`
  `policy_missing`, `policy_disabled` or `execution_failed`, and audit sinks receive it like any
  other row. If you alert on retention from a SIEM, this is the action to watch: until now the
  only sign was that no `RETENTION_POLICY_EXECUTED` row came. No migration.
- **Custom SQL review rules now fire for a statement that names no table.** A statement that calls
  a function which runs SQL text (`query_to_xml`, `dblink`, `OPENQUERY`, …) writes no table or
  column name, so a custom rule with a *referenced table* or *referenced column* condition never
  matched it, whatever the function read. Such a condition is now treated as possibly true for
  these statements, and the rule produces its finding unless another part of its condition rules
  the statement out (a rule that also requires `UPDATE` still ignores a `SELECT`). The built-in
  `protected_table` rule already behaved this way. Expect new findings from custom rules on these
  statements; at `BLOCK` they go to review, as any `BLOCK` finding does. Nothing is rejected.
- **Snowflake, Databricks: a mask on a field inside a semi-structured column is now applied.** A
  masking policy or restricted column written as `users.profile.ssn`, where `profile` is a
  `VARIANT`, `OBJECT`, `STRUCT` or `MAP` column, was read as schema `users`, table `profile`,
  column `ssn`. It saved without complaint and masked only a result column called `ssn`, so
  `SELECT profile`, `SELECT *`, `GET(profile, 'ssn')` and `OBJECT_CONSTRUCT(*)` returned the field
  as stored. The engines now also read such a reference as a path into the column: the field is
  masked inside the returned document and the rest of the document is left as it was, a value
  computed from the column is returned as `***`, and a whole row of the table is `***`. A
  document that cannot be read as JSON is returned as `***`. Three things to know. Existing
  references need no change, but **write the table in a field reference** (`users.profile.ssn`,
  not `profile.ssn`): only then is the field masked where a statement reaches the column without
  writing its name — in a whole row of that table, by position (`$3`) or through a column list.
  Only JSON is followed. A result column whose name
  equals an earlier part of any reference is now looked into as well; it changes only when it
  holds a JSON document with the named field. And a masked document comes back in compact JSON,
  without the line breaks Snowflake adds. Needs Snowflake engine `1.0.16` and Databricks engine
  `1.0.14`.
- **BigQuery: two nested-mask references that were not applied.** With a mask on
  `orders.profile.ssn`, a statement that also read a table called `profile` returned a value
  computed from the column (`TO_JSON_STRING(o.profile)`) unmasked, and so did a quoted field name
  with a dot in it under a deeper mask. Both are now `***`. Needs BigQuery engine `1.0.13`.
- **Snowflake, Databricks, BigQuery: a whole row is masked under any table alias.** A table alias
  spelled like a word of the `FROM` clause — `seed`, `version`, `percent`, `block`, `system`,
  `timestamp`, `offset` and a few more — was not recognised as an alias. A statement that used it
  as a value (`SELECT OBJECT_CONSTRUCT(seed.*) FROM users AS seed`,
  `SELECT to_json(struct(version.*)) FROM users version`) returned the whole row with its masked
  columns as stored. Such an alias is now read as the row it names and the value is `***`. Needs
  Snowflake engine `1.0.16`, Databricks engine `1.0.14` and BigQuery engine `1.0.13`.
- **Erasure: a request with no table in scope now fails — check past requests.** An approved
  erasure request deletes from the tables in its scope: the table it names (`target_table`) or,
  when it names none, the tables named by the retention policies that were enabled on its
  datasource when it was submitted. A request left with no table — it named none and no enabled
  policy did, or working out its scope failed — was still run: it erased nothing, yet it ended
  `EXECUTED` with zero rows and the audit row `DATA_ERASURE_COMPLETED`. It now ends `FAILED`
  (`failure_reason` `No table in scope`), and its audit row is `DATA_ERASURE_FAILED` with
  `reason` `no_table_in_scope`. It can still be approved; it fails when it is run. To find the
  past ones, export the completed rows
  (`GET /api/v1/admin/audit-log/export.csv?action=DATA_ERASURE_COMPLETED`, or **Export CSV** on
  the audit page with that action chosen in the filter; up to 50,000 rows, while the list call
  returns 20 rows a page) and keep those whose `metadata_json` has an empty `tables` list.
  `resource_id` is the request and `subject_identifier`, in the metadata, the subject; the
  `DATA_ERASURE_REQUESTED` row with the same `resource_id` names the datasource and who asked. An
  audit row is written best-effort, so a missing one proves nothing: in the database, the
  `lifecycle_runs` row of such a request is `COMPLETED` with `matched_tables = '[]'`. Past requests
  and rows are not rewritten, and no request is run again. To erase the subject's data, submit a new request for
  each table that holds it, naming the table as `target_table`. No migration. See
  [05-backend.md → A request with no table in scope fails](05-backend.md#erasure-no-table-in-scope).
- **Erasure: a run with a failed delete is no longer audited as completed.** Every run of an
  approved erasure request wrote the audit row `DATA_ERASURE_COMPLETED`. When a delete failed, the
  request and its run ended `FAILED`, but the audit row still said completed and listed every
  table in scope, the failed ones included, so nothing in the log showed the failure. Such a run
  now writes `DATA_ERASURE_FAILED` with `reason` `delete_failed`; `tables` lists only the tables
  whose delete ran and `failed_tables` the ones whose delete failed. `DATA_ERASURE_COMPLETED` is
  written only for a run that had a table in scope and no failed delete. Audit sinks forward the
  new action like any other; a rule in your SIEM that watches erasure needs it added. Rows
  already in the log are not rewritten, so a `DATA_ERASURE_COMPLETED` row from before the upgrade
  may belong to a failed run. To find those runs, read the retention-adherence report for the
  time before the upgrade
  (`GET /api/v1/admin/compliance/reports/retention-adherence?from=…&to=…`; at most 366 days a
  call by default, and `truncated` says when a call stopped at its row cap). A run with `kind`
  `ERASURE_REQUEST` and `status` `FAILED` is one, and its `deletion_request_id` is the
  `resource_id` of the audit rows about that request. No migration. See
  [05-backend.md → The audit row of an erasure run](05-backend.md#erasure-run-audit-row).
- **Queries that reach a table without naming it now count against every tag, cap and protected
  table.** A statement that calls a function which runs SQL text (`query_to_xml`, `dblink`, …), or
  an engine query with no table name (a Neo4j pattern with no label), names no table. Four things
  that look a table up therefore saw nothing: an export policy in `DENY_CLASSIFIED` mode, the
  classified-access report, a per-table row limit and the `protected_table` SQL review rule. Each
  now treats such a statement as touching every table: its export is refused where any
  classification on the datasource is denied, it is listed in the report against every tag, it
  takes the lowest row limit that applies to the submitter, and it gets a `protected_table`
  finding. Expect refused exports and `protected_table` findings for these statements where there
  were none.
- **AI risk scores rise for tagged data on engine datasources.** The score added for a query that
  touches a classified table was worked out with the SQL parser only, so a query in an engine's own
  language (MongoDB, Redis, Elasticsearch, DynamoDB, Neo4j, and any Cassandra, Couchbase or
  warehouse statement that is not plain SQL) never received it. It is now read with the
  datasource's own parser. A query on a tagged collection gets the same addition
  as a SQL query on a tagged table (PCI/PHI +30, FINANCIAL +20, PII/GDPR +15, SENSITIVE +10), so
  routing policies keyed on risk may send more of them to review.
- **BigQuery: a row-security policy on a nested field can no longer be sidestepped with a table
  alias.** A policy on a field of a `STRUCT` column (`profile.tenant`) was added to the statement
  without the table's name. BigQuery reads the first name of such a path as a table alias before
  it reads it as a column, so a statement that aliased the table to the column's name
  (`FROM users AS profile`), or that read a table called like its own column, was filtered on the
  top-level column of the same name (`tenant`) instead — for reads, updates and deletes. It needed
  the table to have such a top-level column; otherwise the statement failed. The engine now writes
  the field behind the table's alias or name. Policies on top-level columns are written as
  before. Two shapes that ran before are refused with **422** when a policy on a nested field
  applies: a table written as one backticked path
  (`` `project.dataset.profile` ``) whose last part is the first part of the policy column, and a
  table followed by a hint. If you have a policy on a nested field, review what was read and
  written through it. Needs BigQuery engine `1.0.12`, which this release's connector catalog
  pins.
- **BigQuery, Snowflake, Databricks: `PIVOT` and `UNPIVOT` are refused on a table with a
  row-security policy.** The policy is added as a `WHERE` condition, and after `PIVOT` that
  condition is read against the pivoted columns, which the statement names itself: a pivot that
  produced a column called like the policy column returned rows of every tenant (reproduced on
  the BigQuery emulator; the other two engines add the condition the same way). Such a statement
  now fails with **422** when a policy applies to the table; write the pivot as a `GROUP BY`
  with conditional aggregates (`SUM(IF(kind = 'a', total, 0))`) instead. On BigQuery
  `UPDATE … FROM` is refused for the same reason: its `FROM` clause can bring in such a name.
  Tables without a policy are unaffected. If you rely on row security on a warehouse, review
  earlier `PIVOT` queries on policied tables. Needs BigQuery engine `1.0.12`, Snowflake engine
  `1.0.15` and Databricks engine `1.0.13`.
- **BigQuery: a mask on a field inside a `JSON` column now holds when the column is returned
  whole.** A masking policy on `payload.ssn` was applied when a statement selected `payload.ssn`
  but not when it selected `payload` or `*`: BigQuery returns a `JSON` column as text, and the
  engine followed a nested reference only through `STRUCT` and array values. The same held for a
  `STRING` column that stores a JSON document. The engine now reads such a value as JSON, masks
  what the reference addresses and returns the rest as it was. A value that starts like a JSON
  object or array but is not valid JSON is returned as `***` under such a mask. Columns with no
  nested mask reference are returned unchanged. Needs BigQuery engine `1.0.12`.
- **Snowflake, Databricks: `IDENTIFIER('…')` no longer returns a masked column unmasked.** A
  select item written as `IDENTIFIER` with a string was masked only when the text after the last
  dot of a single-quoted string named the masked column. `IDENTIFIER('profile.ssn')` (a field of
  a masked `profile` column), a raw or double-quoted string on Databricks and a `$$…$$` string on
  Snowflake came back raw. Every part of the name is now checked however the string is quoted,
  and a string that is not a plain name is treated as any column of the row, so it is masked
  whenever the statement reads a masked table. Needs Snowflake engine `1.0.15` and Databricks
  engine `1.0.13`.
- **Regulatory audit trail: a delete inside a batch is now listed.** The report selected executed
  queries by their one stored type, so it left out a `BEGIN … COMMIT` batch stored as an `INSERT`
  or `UPDATE` that also deleted rows, a `MERGE` with a `DELETE` branch, MySQL / MariaDB
  `REPLACE INTO`, and Snowflake / Databricks `INSERT OVERWRITE`. Every kind of statement a query makes is now recorded when it executes, and
  the report lists the query when one of them is `DELETE` or `DDL`. **Only queries executed after
  the upgrade are covered**: for an earlier period the report still selects by the stored type,
  so review such batches from the audit log if they matter for that period. A report over the
  same period can list more rows than before. Migration `V227` adds a nullable column and
  rewrites no rows.
- **BigQuery: a row-security policy on a number or boolean column now works.** A policy value is
  text, and BigQuery does not compare a text parameter with an `INT64`, `FLOAT64`, `NUMERIC`,
  `BIGNUMERIC` or `BOOL` column, so every statement that needed such a policy added failed. The
  engine now reads the table's schema and sends the value as the column's type. A value that
  cannot be one of that type (`acme` for an `INT64` column) is refused with **422**, naming the
  table, the column and its type. Queries that failed under such a policy start to run, filtered;
  check that the policy is the one you mean. The lookup is one extra metadata call per filtered
  statement and needs `bigquery.tables.get` on the table, the permission the schema browser
  already uses; without it the value stays text and policies on text, date and time columns work
  as before. Needs BigQuery engine `1.0.11`, which this release's connector catalog pins.
- **Couchbase, DynamoDB, Neo4j, Elasticsearch / OpenSearch: a "not equal" policy no longer shows
  rows it cannot compare.** A policy value is text. Under a `NOT_EQUALS` or `NOT_IN` policy these
  engines also returned every row whose policy field was not text — the number `5` under
  `level ≠ "5"` — and DynamoDB and Elasticsearch / OpenSearch every row that had no such field at
  all. On Couchbase the same held for the four range operators, where every number counts as
  smaller than any text. Such rows are now hidden, as they already were on MongoDB and on the
  SQL engines. Queries under a negated policy can return fewer rows after the upgrade; a row
  that should stay visible needs a text value in the policy field. `EQUALS` and `IN` policies are
  unchanged.
- **Cassandra / ScyllaDB: a row-security policy on a key column that is not text now works.** A
  policy value is text, and it was sent to the database as text whatever the column's type, so
  under a policy on an `int`, `bigint`, `uuid`, `timestamp` or other non-text key column every
  statement that needed the policy added failed. The value is now converted to the column's type
  first. A value that cannot be one of that type (`acme` for an `int` column) is refused with
  **422**, naming the column and its type. Queries that failed under such a policy start to run,
  filtered; check that the policy is the one you mean.
- **Cassandra / ScyllaDB: writes by full key work under a range policy.** Under a policy such as
  `id < 1000` on a key column, a statement that names the column with `=` or `IN`
  (`WHERE tenant = 'acme' AND id = 7`) was rejected by the database, because CQL takes a single
  condition on a column once an equality is involved — so no `UPDATE` or `DELETE` could run. When
  the column is a whole-number or a text type, the values the statement names are now compared
  with the policy: inside the range the statement runs as written, outside it is refused with
  **422**. For any other column type the database still rejects the statement, and that rejection
  is now reported as a row-security refusal (**422**) that names the column, not as a failed query.
- **Couchbase: a call to a function defined on the cluster is now governed — may refuse queries.**
  A user-defined function that already exists on the cluster could be called in an expression and
  read any collection, outside the table allow-list and row security. A statement that calls one
  is now treated as reading a collection it does not name: it is refused for a user whose grant
  lists tables, and refused with **422** for a user under any row-security policy. A user with an
  unrestricted grant and no policy is unaffected. A function is taken for user-defined when its
  name is not in the SQL++ function reference; if a built-in function is refused this way, report
  it — the catalogue in the plugin is missing it.
- **Engine masks: four narrow gaps closed.** On Snowflake, BigQuery and Databricks, membership over
  a query used as a result value (`'x' IN (SELECT ssn …) AS hit`) is now `***`. On Snowflake, a
  dynamic `PIVOT` fed a masked column returns its columns as `COLUMN_1 … COLUMN_n`, because their
  labels were the masked values. On Couchbase, a masked field that holds an object or an array is
  `***` under any strategy (a partial one used to run over the object's text), and the result of a
  function defined on the cluster is `***` for a user with any mask, since such a function can read
  any collection. None of this affects a user without masks or restricted columns.
- **Soft delete is for relational datasources only — check existing policies.** Only the JDBC path
  turns a `DELETE` into a marker update. On every other datasource (Snowflake, BigQuery,
  Databricks, MongoDB, Couchbase, Redis, DynamoDB, Cassandra / ScyllaDB, Elasticsearch /
  OpenSearch, Neo4j) a soft-delete retention policy was accepted, and a `DELETE` on its table then
  removed the rows for good. Such a policy can no longer be saved (**400**
  `SOFT_DELETE_UNSUPPORTED_DATASOURCE`). One that already exists now makes every `DELETE` that may
  touch its table fail with **422** — a user's query, a request-group member, a retention run, an
  erasure request — until the policy is deleted or changed to another action. Rows a delete removed
  before the upgrade are not restored. See
  [05-backend.md → Data Lifecycle Manager](05-backend.md#data-lifecycle-manager-af-499).
- **Elasticsearch / OpenSearch: a row-security policy on an analysed field is refused — breaking.**
  A policy is compared with `term`, which on a `text` field matches tokens: a policy for tenant
  `acme` also showed the rows of `Acme West`. A search, count, update-by-query or delete-by-query
  under a policy whose field is not a `keyword`, a number, a boolean, a date or an IP address is now
  refused with **422**, naming the field and its type. A string indexed without an explicit mapping
  is `text` with a `.keyword` sub-field: point the policy at `tenant.keyword`. Such a query reads
  the index mapping once, so the datasource account needs to be allowed to. See
  [05-backend.md → Elasticsearch engine](05-backend.md#elasticsearch-engine).
- **Warehouses: `MATCH_RECOGNIZE` is refused under a row-security policy.** On Snowflake, BigQuery
  and Databricks the pattern is matched before a trailing `WHERE` filters, so the policy would not
  confine it; the statement is refused with **422**.
- **Cassandra / ScyllaDB: writes by full key work under a policy.** A statement that restricts the
  policy column itself to a value the policy allows (`WHERE tenant = 'acme' AND id = 1`) is no
  longer given a second relation the server rejects, so `UPDATE` and `DELETE` under a policy on a
  key column run. One that names another value is refused.
- **PostgreSQL sessions are reset before every governed statement.** AccessFlow now runs
  `DISCARD ALL` on a pooled PostgreSQL connection before each query it proxies, so nothing one
  statement left in the session — a changed `search_path`, a session role, a temporary table, an
  advisory lock — is there for the next. This costs one extra round trip per statement. A server
  that speaks the PostgreSQL protocol but rejects `DISCARD ALL` fails every query until
  `ACCESSFLOW_PROXY_SESSION_RESET_ON_BORROW=false` is set; that also turns the protection off.
- **An auto-approve routing policy no longer matches on a missing signal.** A condition that
  negates a signal the query does not have — `not(estimated_rows > 1000)` with no cost estimate,
  `not(source_ip(...))` with no recorded address, `not(referenced_table(payroll.*))` for a
  statement that could not be re-read or reads a table its engine cannot name — used to be true,
  and so could approve. An `AUTO_APPROVE` policy now matches only when its condition holds whatever
  the missing signal would have been; such queries fall through to the next policy or the review
  plan. `AUTO_REJECT`, `ESCALATE` and `REQUIRE_APPROVALS` policies are unchanged, and so is the AI
  risk rating: `not(risk_level(HIGH))` still matches on a datasource with AI analysis switched off.
  Review auto-approve policies that negate an estimate, a data-budget share, a query shape, a
  source address, a user agent or the time since the last approval. See
  [05-backend.md](05-backend.md) → "A missing signal".
- **Engine plugins mask a column by what the statement reads.** On Snowflake, BigQuery,
  Databricks, Couchbase, Cassandra / ScyllaDB, DynamoDB and Neo4j a masked or restricted column
  returned under an alias keeps its policy, a value computed from it (a function, an aggregate, a
  whole-row rendering such as `TO_JSON(u)` or `SELECT JSON *`) is `***`, and a result that cannot
  be lined up is masked whole. Such values came back unmasked before. Reports that relied on a
  computed value over a masked column — `count(ssn)`, `max(salary)` — now show `***`; grant the
  reveal on the policy, or drop the mask, for the people who need them. On Elasticsearch /
  OpenSearch the relevance `_score` is `***` when a scoring clause reads a masked field (a clause
  under `bool.filter` does not count), and such a search reads the index mapping once, so the
  datasource account should be allowed to. See [05-backend.md](05-backend.md) →
  "Column-level masking".
- **SAML metadata URL must be http(s) — breaking.** A stored `idp_metadata_url` that is not an
  `http` or `https` URL with a host (`file:`, `classpath:`, a bare path) is no longer loaded: SAML
  sign-in is off, with a `WARN` in the log, until the URL is changed. Saving such a URL — in the UI,
  the REST API or a `bootstrap` spec — is refused with **422** `SAML_CONFIG_INVALID`.
- **A stored secret stays with its address — breaking.** A secret AccessFlow sends to an
  admin-chosen address is reused only for the address it was saved for. Changing the scheme, host
  or port of that address without sending the secret again is refused with **422**:
  - notification channels — `smtp_host` / `smtp_port`, the ServiceNow `instance_url`, the Jira
    `base_url` (`NOTIFICATION_CHANNEL_SECRET_REQUIRED`);
  - AI configs — `endpoint` (or `provider` while it is empty), `rag_endpoint`, the embedding
    endpoint or provider, and each `models[]` entry (`AI_CONFIG_SECRET_REQUIRED`);
  - the Splunk HEC audit sink's `url` (`AUDIT_SINK_SECRET_REQUIRED`);
  - API connectors — `base_url` and `oauth2_token_uri`, where the stored secrets may also be
    cleared instead of replaced (`API_CONNECTOR_SECRET_REQUIRED`);
  - the read-replica connection test — a `jdbc_url` other than the endpoint's stored one needs
    `password` in the same request (`DATASOURCE_REPLICA_PASSWORD_REQUIRED`);
  - system SMTP — `host` and `port`, on a save and on a test with unsaved settings, when a
    `username` is set (`SYSTEM_SMTP_SECRET_REQUIRED`). A save to another host with no `username`
    drops the stored password;
  - datasources — `host`, `port`, `database_name` and `jdbc_url_override` need `password` (and
    `api_key`, which may be cleared instead) in the same request. A read replica whose `jdbc_url`
    changes needs its own password again; one with no password of its own, which connects with the
    datasource's, needs the datasource `password` when it is added, moved, or has its own password
    cleared (`DATASOURCE_SECRET_REQUIRED`). The `provision-datasource` action is affected when it
    changes one of those fields with no `password` input.

  A change of path only keeps the stored secret, and secrets that only sign or verify (webhook
  secrets, the HTTPS-batch and S3 sink secrets) are not affected. A Terraform configuration or a
  `bootstrap` spec that changes the address and leaves the secret out fails with the 422 until the
  secret is supplied with it; one that sends the secret on every update is unaffected. Details:
  [07-security.md](07-security.md) → "The same rule for other write-only secrets" and
  [17-api-governance.md → A stored secret stays with its host](17-api-governance.md#a-stored-secret-stays-with-its-host).
- **API responses: a format the masks cannot read is redacted.** A response that is neither JSON
  nor XML (CSV, YAML, plain text) used to be stored as received even when a `JSON_PATH`,
  `SCHEMA_FIELD` or `XML_PATH` masking policy, or a legacy restricted field, applied to the
  caller — so a caller who could ask the API for another format got the masked fields back. It is
  now replaced with `***`, as a response in the wrong one of the two formats already was. Callers
  the policy reveals to, and connectors with `REGEX` masks only, are unaffected. If an operation
  legitimately answers in text, scope the structural policies to the operations they are for.
  Details: [17-api-governance.md](17-api-governance.md) → "Masking & classification".
- **DynamoDB: a table-management command with an unmapped field is refused.** The JSON
  `CreateTable` / `UpdateTable` / `DeleteTable` command used to drop every field the engine does
  not send (`SSESpecification`, `StreamSpecification`, `Tags`, `DeletionProtectionEnabled`,
  `LocalSecondaryIndexes`, `GlobalSecondaryIndexUpdates`, …) and run the rest. It now answers
  **422** naming the field, at submission and again at execution, so a scheduled or approved
  command that carries one fails instead of running without it; submit it again with the
  mapped fields only and make the other change in AWS. Needs DynamoDB engine `1.0.10`, which
  the connector catalog installs. Details: [05-backend.md](05-backend.md) → "DynamoDB engine".
- **Routing policies read every kind of write in a batch.** A `query_type` condition used to see
  one type per request: the first statement of a `BEGIN … COMMIT` batch, the strongest write of a
  MongoDB batch or a Cypher statement. It now sees them all. A policy that rejects, escalates or
  requires approvals matches when any kind of write in the batch matches; an `AUTO_APPROVE`
  policy only when every kind does. Review `AUTO_APPROVE` policies on `INSERT` or `UPDATE` if
  mixed batches relied on them: a batch that also deletes now goes to the next matching policy
  or to the review plan. Needs MongoDB engine `1.0.17` and Neo4j engine `1.0.11`, which the
  connector catalog installs. The decision hook payload gains `query.statement_types`. Details:
  [05-backend.md → A batch that mixes kinds of write](05-backend.md#routing-a-batch-that-mixes-kinds-of-write).
  The same holds for one statement that makes several kinds of write: an upsert
  (`INSERT … ON CONFLICT DO UPDATE`, `ON DUPLICATE KEY UPDATE`, Couchbase `UPSERT`) is an insert
  and an update, `INSERT OVERWRITE` and `REPLACE INTO` also delete, and a `MERGE` is each kind
  its branches name. A policy on `UPDATE` or `DELETE` now applies to them, and an
  `AUTO_APPROVE` policy on `INSERT` no longer approves an upsert. The update of an upsert and
  the matched branches of a relational `MERGE` count as filtered although the statement has no
  `WHERE`, because they reach only the rows its keys or its `ON` condition single out: a policy
  on "an `UPDATE` or `DELETE` without a `WHERE`", the quick-start preset included, does not
  reject them. `INSERT OVERWRITE` is a delete without a `WHERE`, and so is a
  `MERGE … WHEN NOT MATCHED BY SOURCE THEN DELETE` with no predicate of its own. Needs Snowflake
  engine `1.0.14`, BigQuery `1.0.10`, Databricks `1.0.12` and Couchbase `1.0.19`. The decision
  hook payload gains `query.filtered_write_types` for the same purpose. Details:
  [05-backend.md → `has_where` for the extra kind](05-backend.md#routing-filtered-write-kinds).
  Three engines whose ordinary writes are upserts report both kinds as well: a MongoDB update
  with `upsert: true` is also an insert (engine `1.0.18`), an Elasticsearch or OpenSearch
  `index` with a document id is also an update (`1.0.15`), and on Cassandra and ScyllaDB
  (`1.0.9`) an `INSERT` without `IF NOT EXISTS` is also an update and an `UPDATE` without
  `IF EXISTS` is also an insert. **Review `AUTO_APPROVE` policies on these datasources:** one
  that names only `INSERT` or only `UPDATE` no longer approves such a write, which goes to the
  next matching policy or to the review plan; name both kinds to keep the old behaviour.
  Details: [05-backend.md → Writes that are upserts by nature](05-backend.md#routing-engine-upserts).
- **Relational: built-in functions that run SQL text are refused for restricted users.** A
  statement that calls `query_to_xml`, `table_to_xml`, `dblink`, `lo_get`, `load_file`,
  `OPENROWSET` / `OPENQUERY`, an Oracle `DBMS_XMLGEN` / `UTL_HTTP` routine or another function
  on the list reaches data it does not name. It is now refused for a user with a table
  allow-list, a table or column deny-list, or any row-security or soft-delete policy on the
  datasource, and its whole result is masked for a user under a column mask. Users with none
  of those are unaffected. A user-defined function that shares one of the names is treated the
  same way. Views and user-defined functions are still not seen, so keep database-side grants
  where a table must be unreachable. Details:
  [05-backend.md → Functions that reach data without naming it](05-backend.md#sql-text-functions).
- **Elasticsearch / OpenSearch: row policies need index-name resolution.** When a row-security
  policy or a soft-delete filter applies to the user, each query first asks the cluster what its
  target stands for (`GET /_resolve/index/<target>`), so a policy on an index also covers its
  aliases and data streams. The datasource account must be allowed to resolve index names — the
  `indices:admin/resolve/index` action, part of `view_index_metadata` on Elasticsearch — or those
  queries fail. An index pattern (`orders-*`) is refused only when it covers an index that has a
  policy for that user — by name, or through an alias or data stream it expands to; name the index,
  alias or data stream instead. A pattern over indices without a policy runs as before. For every
  user, an index name must now be lowercase ASCII letters, digits and
  `-` `_` `.` `+` (with `*` where a pattern is allowed): a percent sign, an uppercase alias name or
  date math is refused. See
  [05-backend.md → Elasticsearch engine](05-backend.md#elasticsearch-engine).
- **SQL text read differently by the server is refused on more forms — breaking.** On every
  relational engine a statement containing `//` outside a string or comment, or a `q'…'` /
  `nq'…'` literal, is now refused with **422** (`q'…'` was refused on Oracle only); on PostgreSQL so
  is a string whose closing or doubled quote directly follows an odd run of backslashes
  (`'C:\dir\'`). Statements already stored are checked again when they run: a scheduled run ends
  `FAILED` and a recurring series is halted. Rewrite them as ordinary single-quoted literals. See
  [07-security.md → SQL Injection Prevention](07-security.md#sql-injection-prevention).
- **API governance: a request must send the operation it names — breaking.** A request with an
  `operation_id` is compared with that operation's verb and path (REST), root field (GraphQL) or
  body element (SOAP) at submission and again when it runs
  ([17-api-governance.md §4](17-api-governance.md#4-governed-call-pipeline), step 2). A request
  approved before this release that does not match ends `FAILED` when it runs, and a recurring
  series that does not match is halted with `OPERATION_MISMATCH`. A call that names no operation is
  refused for a user whose grant lists `allowed_operations`, and on a connector that has a schema it
  now always goes to review, whatever the connector's review settings, the review plan or an
  `AUTO_APPROVE` routing policy say.
- **Engine behaviour changes for queries already stored.** Scheduled and recurring queries are
  parsed again when they run, so each of these can fail a stored query or halt a recurring series
  (details in the Redis, MongoDB and Neo4j engine sections of
  [05-backend.md](05-backend.md#redis-engine)):
  - **Redis** — a key listing that does not stay inside one key prefix (`KEYS *`, a `SCAN` without
    `MATCH`, a pattern with a wildcard before its first `:`), a command that names a key whose
    prefix is empty or holds a wildcard character (`GET :1`), and `FLUSHDB` are refused for a user
    with an allow-list or a deny-list (`DBSIZE`, which returns a count only, still runs); and a key
    listing that crosses prefixes (`KEYS *`, `SCAN 0`, `KEYS user*`) is refused for a user any
    row-security policy on the datasource applies to.
  - **MongoDB** — `distinct` returns its column under the key's name instead of `value`; an
    aggregation is checked for every collection it joins with `$lookup`, `$graphLookup` or
    `$unionWith`, so it is refused when one of them is outside the allow-list or on the deny-list,
    and fails when one carries a row-security policy. A `NOT_EQUALS` / `NOT_IN` row-security policy
    now hides a document whose field is missing or holds another type than the policy value (a
    number where the value is text); it used to show such documents.
  - **Neo4j** — a `USE` clause is refused, and so is a function that runs query text of its own
    (`apoc.cypher.runFirstColumnSingle(…)`). Any other plugin function still works for a user with
    no label allow-list, deny-list or row policy, and is refused for a user who has one.
- **Credentials in connection URLs: more forms recognised — breaking.** The check described in the
  two notes below missed a parameter value that begins with `(` or `)` (`?password=(Secret123)`),
  and the parameter names `passphrase`, `passcode`, `pvtkey` (BigQuery's `OAuthPvtKey`) and SQL
  Server's `keyVaultProviderClientKey`. Such a URL was accepted and returned unmasked; it is now
  refused with the same **422** and masked on read. Everything in the #1520 note applies: existing
  rows keep working and can be saved unchanged, but a Terraform configuration or a changed
  `bootstrap` spec with such a URL fails until the secret moves to the `password` field. A BigQuery
  `OAuthPvtKey` that holds a file path is refused too: use `OAuthPvtKeyPath`. Run the updated query
  in
  [07-security.md → Credentials in connection URLs](07-security.md#credentials-in-connection-urls-1520)
  again, even if you ran it for an earlier release, and rotate every secret it finds.
- **More credentials recognised in datasource connection URLs — breaking.** The check described in
  the next note missed a password that follows a `,`, a `:` or a `/`, the way Teradata
  (`…/DATABASE=d,USER=svc,PASSWORD=…`), DB2 (`…/SAMPLE:password=…;`) and MySQL's
  `//(host=…,password=…)/db` form write it. Such a URL was accepted and returned unmasked; it is now
  refused with the same **422** and masked on read. Everything in the next note applies: existing
  rows keep working and can be saved unchanged, but a Terraform configuration or a changed
  `bootstrap` spec with such a URL fails until the password moves to the `password` field. Run the
  updated query in
  [07-security.md → Credentials in connection URLs](07-security.md#credentials-in-connection-urls-1520)
  again, even if you ran it for v2.10, and rotate every password it finds.
- **Credentials in datasource connection URLs (#1520) — breaking.** Creating or updating a
  datasource whose `jdbc_url_override` or read-replica `jdbc_url` carries a credential
  (`user:password@host`, `?password=…`, `;pwd=…`, `token=…`, …) is now refused with **422**
  `DATASOURCE_URL_CONTAINS_CREDENTIALS`. This applies to the UI, the REST API, the Terraform
  provider and a `bootstrap` spec. A bootstrap datasource that is unchanged since its last reconcile
  is skipped and keeps working; but creating one, or changing its spec, with a credential in the
  URL fails the bootstrap run, and the pod does not become ready until the password is moved to the
  `password` field. The same holds for a MongoDB override (`mongodb+srv://user:pass@…` or a
  replica-set URI): drop the `user:pass@` from the override and set `username` / `password`; the
  MongoDB engine **1.0.14** or later (pinned by this release's connector catalog) merges them
  back into the URI. Reads now mask such a credential as
  `<redacted>`, and return connection URLs only to `DATASOURCE_MANAGE` holders. Existing rows keep
  working, and saving them unchanged keeps the stored URL. Before or after upgrading, find affected
  rows with the query in
  [07-security.md → Credentials in connection URLs](07-security.md#credentials-in-connection-urls-1520),
  move each password into the password field, and **rotate it on the target database**: until this
  release it was stored unencrypted and readable by every user with a grant on the datasource. A
  Terraform-managed datasource with a credential in `jdbc_url_override` reads back as
  `<redacted>`, so every plan shows a diff and `terraform apply` fails with the 422 until the
  configuration moves the password into `password`.
- **API connector TLS (#1017).** Two stored connector settings that used to be ignored now take
  effect. Before upgrading, review your API connectors:
  - A connector with `tls_verify = false` stops verifying the upstream server certificate and
    hostname. Set it back to `true` unless you mean that.
  - A connector with `auth_method = MTLS` used to call without a client certificate. It now refuses
    to call until a certificate and key are supplied (`mtls_client_cert_pem` / `mtls_client_key` on
    `PUT /api/v1/api-connectors/{id}`). Until then its requests end `FAILED` and a monitored connector
    turns `UNHEALTHY`.

> **Never** run `spring.jpa.hibernate.ddl-auto=create-drop` in production. Flyway is the sole schema manager.
