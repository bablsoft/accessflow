# Frontend page

**When to use:** A new route, page, or tab; or any new server data appearing in the UI.
**Canonical example:** `frontend/src/api/discovery.ts:19` (the `discoveryKeys` factory) consumed at `frontend/src/components/datasources/DiscoveryTab.tsx:68`
**Tests:** `frontend/src/pages/dashboard/DashboardPage.test.tsx`, `frontend/src/api/reviewPlans.test.ts`
**Related:** [frontend-form.md](frontend-form.md), [frontend-a11y.md](frontend-a11y.md), [e2e-spec.md](e2e-spec.md), `docs/06-frontend.md`

## Shape

Every domain owns a key factory in `src/api/<domain>.ts`. Components never inline a key array:

```ts
// src/api/discovery.ts:19
export const discoveryKeys = {
  all: ['discovery'] as const,
  config: (datasourceId: string) => ['discovery', 'config', datasourceId] as const,
  findings: (datasourceId: string, filters: DiscoveryFindingFilters = {}) =>
    ['discovery', 'findings', datasourceId, filters] as const,
};
```

Reads go through TanStack Query; mutations invalidate the keys they affect — **including other
domains** when the server-side effect crosses one:

```tsx
// src/components/datasources/DiscoveryTab.tsx:68
const configQuery = useQuery({ queryKey: discoveryKeys.config(dsId), queryFn: ... });

const saveConfig = useMutation({
  mutationFn: (input: UpdateDiscoveryConfigInput) => updateDiscoveryConfig(dsId, input),
  onSuccess: (config) => {
    queryClient.setQueryData(discoveryKeys.config(dsId), config);
    message.success(t('datasources.settings.discovery.config_save_success'));
  },
  onError: (err) => {
    showApiError(message, err, (e) =>                       // never discards `err`
      apiErrorMessage(e, () => t('datasources.settings.discovery.config_save_error')),
    );
  },
});

// :137 — confirming a finding also mutates data-classification state
void queryClient.invalidateQueries({ queryKey: dataClassificationKeys.list(dsId) });
```

## Page structure

Pages are assembled from `src/components/layout` — never from inline flex/padding objects:

```tsx
// src/pages/queries/QueryListPage.tsx
<Page>
  <PageHeader title={…} actions={…} />
  <FilterBar>
    <FilterBar.Search … />
    <Select … />
    <FilterBar.Count>{…}</FilterBar.Count>
  </FilterBar>
  <PageBody flush>
    <DataTable rowKey="id" skeleton={query.isPending} failure={useLoadFailure(query)}
               filtered={isFiltered} onClearFilters={reset}
               emptyTitle={…} emptyDescription={…} emptyAction={canSubmit && <Button … />}
               page={page} total={…}
               onPageChange={setPage} onRowActivate={(r) => navigate(`/queries/${r.id}`)} />
  </PageBody>
</Page>
```

- `PageBody width`: `full` (tables, dashboards; add `flush` for a table), `reading` (detail
  pages), `form` (settings forms). It is the page's only scroll container.
- Boxes are `SurfaceCard`; form groups are `Section`; status labels are a `*Pill` or `StatusTag`
  (never `Tag color=`).
- **A list tells three states apart** (`QueryListPage.tsx`), and `DataTable` draws all of them:
  - *Could not load* — `failure` takes the result of `useLoadFailure(query)`: the server's `detail`
    and **Retry**. It wins over `skeleton`; rows already loaded stay below it. `errorTitle` names
    the list.
  - *No match* — `filtered` is true while any filter differs from its default, and `onClearFilters`
    resets every filter and the page. Count a filter that narrows only the loaded rows too. On a list
    that opens on *pending*, neither that nor *All* counts (`RollbackReviewsTab`).
  - *Nothing here yet* — `emptyTitle`, `emptyDescription` and `emptyAction`, the next step. Repeat
    the page's primary button, with the same label and handler, and pass it only to a user who may
    use it. Without such a step, the description says how rows get here.
  A card grid wraps its cards in `ListState` (`src/components/common/ListState.tsx`,
  `DatasourceListPage.tsx`), which takes the same props for these states, but `loading` and `empty`
  for what `DataTable` reads from `skeleton` and `dataSource`. Do not write these branches in a page.
- **Small screens** (`QueryListPage.tsx`; `docs/06-frontend.md` → Theming → Small screens): a list passes
  `activeCount` to `FilterBar`, which folds the filters on a phone, and gives the columns a phone can do
  without `responsive: ['md']`; `useCompactTable` frees the widths of the others. Check at 375px that the page does not scroll sideways.
- Every table is a `DataTable` — never Ant Design's `Table` directly. It accepts every `Table`
  prop; `skeleton` replaces the table while the first page loads (`loading` stays Ant Design's
  overlay spinner, for refetches), `onRowActivate` makes rows open on click **and Enter**, and
  `page` / `total` / `onPageChange` give zero-based server paging. It does not default
  `scroll={{ x }}`: that makes Ant Design render a second header, so opt in per table.
- **Drawer** for create/edit and read-only detail; **Modal** only for short confirmations and
  decisions. Destructive confirmation goes through `useConfirm()`. Tab state lives in the URL.
- Sizes, spacing, durations and colours come from the tokens in `src/styles/tokens.css`
  (`--text-*`, `--sp-*`, `--dur-*`). ESLint fails on a hand-rolled page gutter or an off-scale
  font size.
- A multi-step flow uses `WizardLayout` / `WizardSteps` / `WizardStep` / `WizardFooter` and
  `useWizardStep` — Back and Cancel left, one primary action right, Enter submits, earlier steps
  clickable. See `docs/06-frontend.md` → Wizards.
- Prefer the token-backed utility classes in `src/styles/utilities.css` (`u-text-xs`, `u-flex`,
  `u-gap-2`, `u-mb-4`, `u-fg-muted`, `u-w-full`, …) over an inline `style={{ … }}`. Inline styles are
  for values computed at runtime or genuinely one-off dimensions.

## Required (acceptance checklist)

- [ ] A `<domain>Keys` factory in `src/api/<domain>.ts`; hierarchical, `as const`, domain-prefixed.
- [ ] **TanStack Query for all server data.** No `useEffect` fetching. **No server data in
      Zustand** — the only legitimate stores are `authStore`, `preferencesStore`,
      `setupStore`.
- [ ] Mutations invalidate the record key *and* the list key, plus any derived domain the server
      touched.
- [ ] Every user-visible string via `t()`. Enum labels via `src/utils/enumLabels.ts` helpers
      (`queryStatusLabel`, `dbTypeLabel`, …) and `enumOptions(VALUES, label, t)` for `<Select>`
      arrays — never `{ value: 'EMAIL', label: 'EMAIL' }`.
- [ ] Error toasts go through `showApiError(message, err, builder)`
      (`src/utils/showApiError.tsx:5`), where the builder is the domain handler from
      `src/utils/apiErrors.ts` or `apiErrorMessage(e, () => t('…'))`. A new handler ends in
      `problemFallback(err, generic)` and gets a row in
      `src/utils/__tests__/apiErrorFallback.test.ts`.
- [ ] An error the user must act on in a form or an editor is an `ApiErrorNotice`
      (`src/components/common/ApiErrorNotice.tsx`), not a toast: stored with the request it is about
      (the variable of `mutate`) and shown while that equals what would be sent now. A toast when the
      notice is not visible as the answer arrives: the input was edited meanwhile, or the screen is
      gone (`useMountedRef`). See `submitMutation` in `src/pages/editor/EditorTabPane.tsx`.
- [ ] The page is built on `PageHeader` (signed out: `AuthLayout`), which renders its `h1` and sets the
      document title. A title that is not a plain string needs `documentTitle`; a page that can render
      without its header calls `useDocumentTitle` itself, ahead of its first `return`.
- [ ] An interactive element is a `<button>` or an `<a href>`, never a bare `<div onClick>`. Markup that
      cannot be one needs a role, a tab stop, a key handler and a name
      ([frontend-a11y.md](frontend-a11y.md)).
- [ ] `Skeleton` while loading (not a centred spinner). Route groups lazy-loaded via `React.lazy`.
- [ ] A list passes `failure`, `emptyTitle` and, if it has filters, `filtered` + `onClearFilters` to
      `DataTable` or `ListState`. Take the failure from `useLoadFailure(query)`
      (`src/hooks/useLoadFailure.ts`), never from `isError`. A list page has a row in
      `src/pages/__tests__/listPageStates.test.tsx`, a settings
      tab one in `src/components/__tests__/settingsTabStates.test.tsx`.
- [ ] A detail page passes the `useLoadFailure` of its main query to `DetailLoadError`
      (`src/components/common/DetailLoadError.tsx`; see `RequestGroupDetailPage.tsx`), or to
      `DetailLoadErrorPage` when its header needs the item: a 404 is the shared "does not exist, or
      you do not have access to it", anything else is `LoadError`. Never word a 500 as "not found",
      and never return `null`. When a later read fails, keep the item and show `DetailRefreshError`
      above it.
- [ ] Config only via `getApiBaseUrl()` / `getWsUrl()` from `src/config/runtimeConfig.ts:15`.
- [ ] All requests through `src/api/client.ts` — never a bare `fetch`.
- [ ] New user-facing flow → an `e2e/tests/` spec in the same PR ([e2e-spec.md](e2e-spec.md)).
- [ ] New route or dialog → a row in `e2e/tests/a11y.spec.ts` ([frontend-a11y.md](frontend-a11y.md)).
- [ ] A page under `src/pages/admin/` passes `docsAnchor` to its `PageHeader` — the *View docs*
      link (`ScimConfigPage.tsx:208`). A new anchor needs the `id` in its `website/docs/` chapter,
      `DOCS_ANCHOR_PAGES` and `LEGACY_DOCS_ANCHORS` ([website-drift.md](website-drift.md)), and the
      page's e2e spec asserts the href. `config/__tests__/docs.test.ts` fails on an admin page
      without it; its `PAGES_WITHOUT_DOCS` list is for pages with no website section yet, and
      only shrinks.

## Anti-patterns

- **`onError: () => message.error(t('...'))`** → discards `err`, throwing away the server's
  `detail`, which is already localized by the backend's request-locale resolution. The static
  fallback should only appear when the envelope carries no detail. Passing a *static* builder to
  `showApiError` is the same bug wearing a helper.
- **`message.error(handler(err))`** → shows the text but drops the trace id. Use `showApiError`.
- **Showing `err.message`** → axios's English "Network Error" or "Request failed with status code
  500" in every language. `problemFallback` covers both cases.
- **Offering *Request access* because the user holds some permission** → a request that cannot lift
  the refusal. Only the server's `requestable` flag knows; use `errorNextSteps`.
- **A list that reads only `data` and `isLoading`** → a 500 renders as "No data" or "All caught
  up", which tells the user there is nothing to do.
- **One empty text for "no rows" and "no match"** → "No datasources yet" after a mistyped search
  tells the user that their datasources are gone.
- **Server data in Zustand** → two sources of truth, and no cache invalidation. If a non-React
  caller needs it, use `useQueryClient().getQueryData(...)`.
- **`useEffect` + `useState` to fetch** → no dedupe, no retry, no invalidation, and a race on
  unmount.
- **Inlining a query key** (`useQuery({ queryKey: ['discovery', 'config', id] })`) → the mutation
  that should invalidate it now has a second, subtly different literal, and the cache goes stale.
- **`import.meta.env` in a component** → bypasses the runtime-config precedence chain, so a
  container that overrides `runtime-config.js` at deploy time has no effect.
- **JWT in `localStorage`/`sessionStorage`** → XSS-exfiltratable. The access token lives in memory
  (Zustand); the refresh token is an `HttpOnly` cookie the frontend never reads.
- **Catching 401 in a component** → the Axios interceptor owns refresh-and-retry.
- **`as any` to silence a type error** → `strict: true` is load-bearing; fix the type.
- **A raw hex colour** → use the tokens in `src/styles/tokens.css` (`--bg`, `--fg-*`, `--accent`,
  `--danger` — unprefixed; a `var(--af-…)` colour resolves to nothing); status/risk colours live in
  `src/utils/statusColors.ts` and `riskColors.ts`.

## Extending

WebSocket events map to invalidations, never to direct state writes — a WS payload is a hint that
something changed, not authoritative data. Re-fetch via REST after invalidating:
`query.status_changed` → `['queries', id]` + `['queries','list']`;
`review.new_request` → `['reviews','queue']`; `ai.analysis_complete` → `['queries', id]`.

Global `QueryClient` defaults live in `src/api/queryClient.ts` (`staleTime: 30_000`,
`refetchOnWindowFocus: false`). Overriding one per-call needs a comment saying why. Each signed-in
user has their own client (`SessionQueryProvider`), so take it from `useQueryClient()` only.

Adding a pure-logic module under `src/utils/` means adding it to the coverage `include` list in
`vite.config.ts` and shipping tests with it.
