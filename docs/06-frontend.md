# 06 — Frontend Architecture

## Tech Stack

Frontend dependencies follow a **latest-stable** policy: pin every package to the most recent stable major published on npm at the time of `npm install`. Verify with `npm view <pkg> version` before adding or upgrading; if a newer major has shipped since the last check, prefer it unless a specific incompatibility is documented in the same change. The table below names the role each library plays — the version column captures the latest-stable snapshot at the time the row was last touched, not a pin.

| Technology | Version snapshot | Purpose |
|-----------|------------------|---------|
| React + ReactDOM | latest stable (19.x at 2026-05-06) | UI framework |
| Vite + @vitejs/plugin-react | latest stable (8.x at 2026-05-06) | Build tool and dev server |
| TypeScript | latest stable (6.x at 2026-05-06) | Type safety (`strict: true`) |
| Ant Design | latest stable (6.x at 2026-05-06) | UI component library |
| CodeMirror + @codemirror/lang-sql | latest stable (6.x at 2026-05-06) | SQL editor engine (PostgreSQL/MySQL dialects) |
| @codemirror/lang-javascript + @codemirror/lang-json | latest stable (6.x) | MongoDB query highlighting — shell (JavaScript) and JSON-command modes |
| yjs + y-codemirror.next + y-protocols | latest stable (13.x / 0.3.x / 1.x at 2026-06-17) | CRDT collaborative editing of a query in review — shared document, remote cursors, awareness (AF-441) |
| Zustand | latest stable (5.x at 2026-05-06) | Global state management |
| TanStack Query | latest stable (5.x at 2026-05-06) | Server state, caching, refetching |
| Axios | latest stable (1.x at 2026-05-06) | HTTP client |
| React Router | latest stable (7.x at 2026-05-06, data router with one catch-all route) | Client-side routing |
| sql-formatter | latest stable (15.x at 2026-05-06) | SQL formatting (Ctrl+Shift+F) |
| @xyflow/react | latest stable (12.x at 2026-05-27) | ER diagram rendering on `DatasourceSettingsPage` |
| dagre | latest stable (0.8.x at 2026-05-27) | Auto-layout for the ER diagram graph |
| Vitest + @testing-library/react | latest stable | Unit/component tests |
| Playwright (lives in [`e2e/`](../e2e/)) | latest stable | End-to-end tests — separate npm project, own docker-compose stack. See [docs/11-development.md → End-to-End](11-development.md#end-to-end-e2e) |

When upgrading the codebase to a new major, update this snapshot column in the same change so the doc stays in sync.

---

## Project Directory Structure

```
accessflow-ui/
├── public/
│   ├── favicon.svg
│   └── db-icons/                   # SVG logos shown in DatasourceTypeSelector
│       ├── LICENSE                 # Devicon MIT licence + attribution preamble
│       ├── postgresql.svg          # Devicon (MIT)
│       ├── mysql.svg               # Devicon (MIT)
│       ├── mariadb.svg             # Devicon (MIT)
│       ├── oracle.svg              # Devicon (MIT)
│       ├── mssql.svg               # Devicon (MIT)
│       └── generic.svg             # AccessFlow original — fallback for UNAVAILABLE / unknown type
├── src/
│   ├── api/                        # Axios client instances, one per domain
│   │   ├── client.ts               # Base Axios instance with JWT + blob-error-body interceptors
│   │   ├── queryClient.ts          # createQueryClient — the TanStack Query defaults
│   │   ├── queries.ts              # Query request API calls
│   │   ├── datasources.ts          # Datasource API calls
│   │   ├── reviews.ts              # Review workflow API calls
│   │   ├── admin.ts                # Admin API calls
│   │   └── auth.ts                 # Auth API calls
│   │
│   ├── components/
│   │   ├── common/
│   │   │   ├── StatusPill.tsx      # Query status: a dot and its translated label
│   │   │   ├── RiskPill.tsx        # AI risk level, with its score
│   │   │   ├── AnomalyBadge.tsx    # Caller's open-anomaly count for a datasource (UBA — AF-383)
│   │   │   ├── Popconfirm.tsx      # Ant Design's confirmation popup, usable from the keyboard
│   │   │   ├── CheckboxGroup.tsx   # Checkboxes in a Form.Item, without the aria-required that ARIA forbids on a group (#1514)
│   │   │   ├── EmptyState.tsx      # Icon, title, description and next step; ListState and RouteStatus build on it
│   │   │   ├── ListState.tsx       # Empty, no-match and failed states of a card grid (#1511)
│   │   │   ├── LoadError.tsx       # A failed read: the server's detail and Retry
│   │   │   ├── DetailLoadError.tsx # A detail page that could not load or refresh (#1510)
│   │   │   ├── RouteStatus.tsx     # NotFoundPage, ForbiddenPage, ResourceNotFound (#1510)
│   │   │   ├── ApiErrorNotice.tsx  # An error that stays, with its next step (#1512)
│   │   │   ├── LogoMark.tsx        # Two-tone brand mark (mirrors website logo)
│   │   │   └── PageHeader.tsx      # Consistent page header with breadcrumbs + docs deep-link
│   │   │
│   │   ├── editor/
│   │   │   ├── SqlEditor.tsx       # CodeMirror 6 SQL editor component
│   │   │   ├── AiHintPanel.tsx     # Inline AI analysis results panel
│   │   │   ├── SchemaTree.tsx      # Sidebar schema/table browser
│   │   │   ├── QueryAuthoringPanel.tsx # Shared /editor authoring surface (page + group drawer — #559)
│   │   │   ├── useQueryAuthoring.ts    # Transient authoring state: analyze/dry-run staleness, syntax, templates, live SQL review (#865)
│   │   │   ├── sqlReviewDiagnostics.ts # Pure mapper: SQL review findings + AI issues → CodeMirror Diagnostics (#865)
│   │   │   ├── tabKey.ts           # Tab indents; Esc, then Tab, leaves the editor (#1513)
│   │   │   ├── EditorTabHint.tsx   # The line under an editor that says so
│   │   │   └── SqlReviewFindingsStrip.tsx # Live rule findings under the editor (#865)
│   │   │
│   │   ├── queries/
│   │   │   ├── QueryResultsTable.tsx # Results card: page fetch, export button, Table / JSON toggle
│   │   │   ├── ResultGrid.tsx      # The table view: sort, filter, pin, resize, copy (#1500)
│   │   │   ├── ResultGridTable.tsx # Its memoised Ant Design table
│   │   │   ├── gridWidths.ts       # Column widths as CSS variables, and the context for the header
│   │   │   ├── ResultGridHeader.tsx # A column's title, filter, menu and resize handle
│   │   │   ├── useRovingCells.ts   # One tab stop for all cells, moved with the arrow keys
│   │   │   └── ShipsInDeploymentCallout.tsx # Deployments that link the query (#1035)
│   │   │
│   │   ├── review/
│   │   │   ├── ApprovalTimeline.tsx # Visual timeline of review stages
│   │   │   ├── SqlReviewFindingList.tsx # One row per SQL review finding — shared by the editor strip and the detail card (#865)
│   │   │   ├── RejectModal.tsx     # Modal w/ required-comment textarea for /reviews reject
│   │   │   ├── BulkDecisionModal.tsx # Shared-comment modal for /reviews bulk approve/reject/request-changes
│   │   │   ├── CostEstimatePanel.tsx # Pre-flight cost / blast-radius block on the detail page (AF-624)
│   │   │   ├── ApprovalPredictionPanel.tsx # Advisory approval-likelihood block on the detail page (AF-645)
│   │   │   ├── ApprovalPredictionBadge.tsx # Neutral percentage badge, shared by the panel and the queue column
│   │   │   ├── NudgeReviewersButton.tsx # Submitter's reminder with its cooldown — detail pages and My requests (#1458)
│   │   │   ├── ResubmissionBanner.tsx # Notice above an editor filled in from a declined request, and why nothing was loaded (#1458)
│   │   │   ├── ResubmissionLinks.tsx # "Resubmission of …" / "Resubmitted as …" on the detail pages (#1458)
│   │   │   ├── ReviewProgressCell.tsx # "N of M approvals" + who approved, on queue rows and the split-view preview (#1363)
│   │   │   └── PushApprovalsToggle.tsx # Opt-in to push notifications, on the review queue and the profile page
│   │   │
│   │   ├── datasources/
│   │   │   ├── DatasourceTypeSelector.tsx # Visual grid of supported db types (wizard step 1)
│   │   │   ├── access/             # PermissionMatrix (user and group grants), GrantAccessModal, useDatasourceGrants; shared by the settings page and the wizard
│   │   │   ├── wizard/             # Create-wizard steps, connection-string input, duplicate picker and notice, payload and failure helpers
│   │   │   ├── JdbcUrlPreview.tsx  # Live-rendered JDBC URL from selected type + form state
│   │   │   ├── DriverStatusBadge.tsx # READY / AVAILABLE / UNAVAILABLE indicator
│   │   │   ├── ConnectionTester.tsx # Live connection test widget
│   │   │   ├── ConnectionFailureAlert.tsx # Why a connection test failed: cause, detail, trace id, action
│   │   │   ├── MaskingTab.tsx       # Dynamic data masking policies tab + create/edit modal (AF-381)
│   │   │   ├── RowSecurityTab.tsx    # Row-level security policies tab + create/edit modal (AF-380)
│   │   │   ├── DatasourceSelect.tsx  # The editor's datasource picker: favourites, recents, the rest (#1499)
│   │   │   ├── DatasourceFavoriteButton.tsx # The star beside the picker and on a datasource card (#1499)
│   │   │   ├── SchemaObjectTree.tsx  # Searchable schema→table→column tree (AF-443)
│   │   │   ├── SampleDataPreview.tsx # Read-only RLS/masking-aware sample-row table (AF-443)
│   │   │   └── SampleDataDrawer.tsx  # Drawer hosting SampleDataPreview (AF-443)
│   │   │
│   │   ├── serviceaccounts/      # Settings-page tabs (overview, keys, MCP tools, limits, attributes, principals, activity), IssuedKeyModal, RoleField — #875
│   │   │
│   │   ├── layout/                  # Page, PageBody, FilterBar, FilterInput, ColumnChooser (#1506), SavedViewsPicker (#1507), DataTable, SurfaceCard, Section, StatusTag, useConfirm, ErrorBoundary, RouteFallback
│   │   ├── auth/                    # AuthLayout — the frame every signed-out page shares; SessionQueryProvider — one query cache per signed-in user; SessionConfirmCloser — closes open confirms when that user changes
│   │   ├── command/                 # CommandPalette (cmdk) — Ctrl/Cmd+K search over the nav tree and the entities behind it
│   │   │
│   │   ├── onboarding/
│   │   │   ├── GettingStartedCard.tsx # Welcome card and first steps on the dashboard (#1470)
│   │   │   ├── WhatsNewCard.tsx      # Announces a release in the welcome card's place (#1473)
│   │   │   ├── WhatsNewProvider.tsx  # Holds the news and the drawer; mounted once by AppLayout
│   │   │   └── whatsNewContext.ts    # unseen, releases, markSeen, openWhatsNew
│   │   │
│   │   ├── tour/                    # Guided tours (#1471)
│   │   │   ├── tourRegistry.ts       # The tours, as data, and who is offered which
│   │   │   ├── tourAnchor.ts         # The data-tour attribute of an element a step points at
│   │   │   ├── tourContext.ts        # activeTourId, startTour, closeTour
│   │   │   ├── useTour.ts            # useTour, useTourOpen, useAvailableTours
│   │   │   └── TourProvider.tsx      # Runs a tour; mounted once by AppLayout
│   │   │
│   │   └── help/                    # In-app documentation help chat (AF-906)
│   │       ├── HelpMenu.tsx          # Top-bar Help menu (#1469); its entries come from helpMenuItems.tsx
│   │       ├── HelpChatLauncher.tsx  # Fixed launcher; renders null unless availability.enabled
│   │       ├── HelpChatPanel.tsx     # Drawer shell (placement=right, mask={false})
│   │       ├── HelpChatMessageList.tsx # Transcript — safe markdown subset, no auto-linking
│   │       ├── HelpChatMarkdown.tsx  # Renders the subset; no anchor/img case exists (#919)
│   │       ├── helpMarkdown.ts       # Pure, bounded parser; its node union cannot carry a URL (#919)
│   │       ├── HelpChatCitations.tsx # [n] chips; the only anchors on the panel
│   │       ├── HelpChatComposer.tsx  # Question box, maxLength mirrors the backend @Size
│   │       ├── routeLabel.ts         # pathname → nav.* label key (never a path or an id)
│   │       └── help-chat.css
│   │
│   ├── realtime/
│   │   ├── websocketManager.ts     # Framework-free singleton: connect/reconnect/dispatch
│   │   └── RealtimeBridge.tsx      # Mounted by AppLayout (under AuthGuard) so /login does not connect
│   │
│   ├── hooks/
│   │   ├── useWebSocket.ts         # Typed `subscribe` wrapper for components
│   │   ├── useSchemaIntrospect.ts  # Fetch and cache datasource schema
│   │   ├── useConfigurationCheckup.ts # Configuration checkup, sent only with SETUP_PROGRESS_VIEW (#1465, #1466)
│   │   ├── useDebouncedValue.ts    # Trailing-edge debounce of a value (#865)
│   │   ├── useSqlReviewLint.ts     # Debounced live SQL review evaluation for the editor (#865)
│   │   ├── useHelpChat.ts          # Help chat availability + conversation + ask (AF-906)
│   │   ├── useListUrlState.ts      # A list's filters, sort and page in the URL (#1506)
│   │   ├── useDocumentTitle.ts     # Names the browser tab after the page (#1513)
│   │   ├── useLastPageFallback.ts  # Moves a page past the end to the last one (#1506)
│   │   ├── usePresetKey.ts         # Tells a page that a link to itself brought a new preset (#1479)
│   │   ├── useColumnVisibility.ts  # A list's visible columns + the chooser's options (#1506)
│   │   ├── useSavedViews.ts        # A list's saved views, applying one, and the default view (#1507)
│   │   ├── usePreferenceValue.ts   # One server-owned key of the preference document: read, write, roll back (#1469, #1499)
│   │   ├── useDatasourceShortcuts.ts # Favourite and recently used datasources (#1499)
│   │   ├── useOnboardingState.ts   # What the user has seen of the welcome, tours and release notes (#1469)
│   │   ├── useGettingStarted.ts    # Steps of the welcome card, and whether to show it (#1470)
│   │   ├── useWhatsNew.ts          # What changed since the version the user last saw (#1473)
│   │   ├── usePreferencesSync.ts   # Replicates the synced preferences to /me/preferences (#1504)
│   │   ├── useGovernanceDomains.ts # The org's governance-domain visibility flags (#926)
│   │   ├── useMyRequests.ts        # The caller's requests of all five kinds, merged newest first (#1457)
│   │   ├── useLoadFailure.ts       # Why a read failed, and its retry, for DataTable / ListState / DetailLoadError
│   │   ├── useMediaQuery.ts        # Whether a media query matches, where CSS is not enough
│   │   ├── useCompactTable.ts      # True where Ant Design drops the `responsive: ['md']` columns (#1515)
│   │   ├── useMountedRef.ts        # Whether the screen is still there when an answer arrives (#1512)
│   │   └── useMyRequestReviews.ts  # Who each visible in-review row is waiting on (#1457)
│   │
│   ├── theme/
│   │   ├── palette.ts              # The colours Ant Design needs as literals; mirrored by styles/tokens.css
│   │   └── antdTheme.ts            # Light and dark Ant Design themes built from palette.ts
│   │
│   ├── motion/
│   │   ├── MotionProvider.tsx      # LazyMotion (domMax, loaded on demand) + reduced motion from the OS
│   │   ├── transitions.ts          # Presets mirroring the --dur-* / --ease-* tokens
│   │   └── useEnterAnimation.ts    # Fade-and-rise on a ref without remounting its children
│   │
│   ├── layouts/
│   │   ├── AppLayout.tsx           # Main app shell with sidebar nav (the signed-in layout — admin
│   │   │                           # pages and the auth pages style themselves)
│   │   └── RouteAnnouncer.tsx      # Focus and announcement after a navigation (#1513)
│   │
│   ├── pages/
│   │   ├── auth/
│   │   │   ├── LoginPage.tsx
│   │   │   └── SamlCallbackPage.tsx  # SAML SSO callback handler
│   │   │
│   │   ├── editor/
│   │   │   ├── QueryEditorPage.tsx   # Open queries, their datasources, and queries arriving from a link (#1498)
│   │   │   ├── EditorTabStrip.tsx    # The tabs: add, close, rename
│   │   │   ├── EditorTabPane.tsx     # One query, from its text to its submission
│   │   │   ├── editorTabs.ts         # The tab model and its sessionStorage copy (#1497)
│   │   │   └── editorTabMemory.ts    # What a tab keeps in memory while another one is on screen
│   │   │
│   │   ├── queries/
│   │   │   ├── QueryListPage.tsx     # Paginated query history (with CSV export)
│   │   │   └── QueryDetailPage.tsx   # Full detail view for a single query
│   │   │
│   │   ├── requests/
│   │   │   └── MyRequestsPage.tsx    # Everything the caller submitted, across the five request kinds (#1457)
│   │   │
│   │   ├── reviews/
│   │   │   ├── ReviewHubPage.tsx     # Unified review queue — one tab per request kind (#772)
│   │   │   ├── QueryReviewsTab.tsx   # Queries tab: pending query reviews for current reviewer
│   │   │   └── legacyReviewRedirects.tsx # /api-reviews and /deployment-reviews → the hub
│   │   │
│   │   ├── requestGroups/            # Grouped requests (chaining — AF-501)
│   │   │   ├── GroupBuilderPage.tsx        # Build + reorder + submit a bundle (also mounts /request-groups/:id/edit — #559)
│   │   │   ├── GroupMemberCard.tsx         # Compact step summary (seq, kind, target, preview, risk)
│   │   │   ├── GroupMemberEditDrawer.tsx   # Full-parity per-step authoring drawer (#559)
│   │   │   ├── RequestGroupListPage.tsx    # Grouped-request history
│   │   │   └── RequestGroupDetailPage.tsx  # Review timeline + ordered step progress (live)
│   │   │
│   │   ├── schemaChange/             # Schema change governance (#883, epic #870)
│   │   │   ├── SchemaChangeSetListPage.tsx   # Change sets + ladder strip + create modal
│   │   │   ├── SchemaChangeSetDetailPage.tsx # Statement editor, promotion ladder, history
│   │   │   └── SchemaDriftPage.tsx           # Drift findings grouped by environment
│   │   │
│   │   ├── datasources/
│   │   │   ├── DatasourceListPage.tsx
│   │   │   ├── DatasourceCreateWizardPage.tsx  # Multi-step create flow with type selection
│   │   │   └── DatasourceSettingsPage.tsx
│   │   │
│   │   └── admin/
│   │       ├── UsersPage.tsx         # Header, tabs and create / invite modals; the lists are in users/
│   │       ├── users/                # UsersTab, InvitationsTab, InviteByEmailModal, useInvitationBulkAction (#1493); BulkInviteDrawer + Preview / Result, bulkInviteParse (#1494)
│   │       ├── AuditLogPage.tsx
│   │       ├── AuditSinksPage.tsx    # External SIEM/WORM audit sinks (#628)
│   │       ├── AnomaliesPage.tsx     # Behavioural anomaly detection (UBA — AF-383)
│   │       ├── BreakGlassLogPage.tsx # Break-glass / emergency-access log (AF-385)
│   │       ├── ai-configs/           # AiConfigListPage, AiConfigCreateWizardPage, AiConfigEditPage
│   │       ├── NotificationsPage.tsx
│   │       ├── SamlConfigPage.tsx    # SAML 2.0 SSO configuration
│   │       ├── ScimConfigPage.tsx    # SCIM 2.0 provisioning config + bearer tokens (#621)
│   │       ├── hub/                  # SettingsHubPage at /admin + settingsHub.ts (descriptions, status, search) — #1465
│   │       ├── checkup/              # ConfigurationCheckupPage at /admin/checkup + configurationCheckup.ts (texts, details, fixes) — #1466
│   │       ├── service-accounts/     # ServiceAccountsPage (list + create) and ServiceAccountSettingsPage (six tabs) — #875
│   │       ├── LangfuseConfigPage.tsx # Langfuse tracing + prompt management
│   │       ├── HelpAgentConfigPage.tsx # In-app help chat agent settings + corpus status (AF-906)
│   │       └── helpAgentRetrieval.ts   # Pure: why retrieval cannot be enabled, from the bound config
│   │
│   ├── shortcuts/                   # Keyboard-shortcut registry: definitions, ShortcutProvider, useShortcut, ShortcutCheatSheet (#1478)
│   │
│   ├── store/
│   │   ├── authStore.ts             # Current user, JWT, login/logout actions
│   │   ├── preferencesSync.ts       # Pure: which preference keys sync, their codecs, and the merge with the server's document (#1504)
│   │   └── preferencesStore.ts      # Theme, sidebar collapse, collapsed nav sub-sections (AF-837), language, dashboard widget layout + trends range (AF-498; hidden[]/order[]/collapsed{}/size{}), help chat drawer open + active session id (AF-906), hidden list columns (#1506), sync bookkeeping (#1504); persist v3
│   │
│   ├── types/
│   │   ├── api.ts                   # All API response/request types
│   │   └── ws.ts                    # WebSocket events
│   │
│   ├── utils/
│   │   ├── apiErrors.ts             # The text of a failed request, per domain (#1512)
│   │   ├── showApiError.tsx         # That text as a toast, with the trace id
│   │   ├── errorNextSteps.ts        # Which next steps help after an error (#1512)
│   │   ├── loadState.ts             # isNotFoundError: only a 404 is "not found" (#1510)
│   │   ├── resultGrid.ts            # Results grid logic: compare, filter, cell text, copied text (#1500)
│   │   ├── clipboard.ts             # copyText — resolves false when the browser refuses or has no clipboard (plain HTTP)
│   │   ├── datasourceOrder.ts       # Groups datasources: favourites, recents, the rest (#1499)
│   │   ├── riskColors.ts            # Risk level → Ant Design color token map
│   │   ├── statusColors.ts          # Query status → color map
│   │   ├── dateFormat.ts            # Consistent date/time formatting
│   │   ├── listUrlParams.ts         # Pure: parsers and writer behind useListUrlState (#1506)
│   │   ├── savedViewState.ts        # Pure: writes, reads and compares a saved view's state (#1507)
│   │   ├── personas.ts              # Who a user is for onboarding, and which sidebar entries they have (#1469)
│   │   ├── semver.ts                # Pure: reads and compares release versions (#1473)
│   │   ├── createdSort.ts           # Newest / oldest sorter for a Created column (#1506)
│   │   ├── focus.ts                 # Where the focus goes when its control is removed; held-Enter guard
│   │   ├── downloadBlob.ts          # Saves an export blob to disk (shared by every CSV/PDF export)
│   │   └── sqlFormat.ts             # sql-formatter wrapper
│   │
│   ├── App.tsx                      # Route definitions
│   └── main.tsx                     # App entry point
│
├── vite.config.ts
├── tsconfig.json
└── package.json
```

---

## Key Pages

### QueryEditorPage

The primary user-facing page. Since #559 its authoring surface is extracted into the shared
`components/editor/QueryAuthoringPanel.tsx` + `useQueryAuthoring.ts` pair — the panel renders the
schema tree, toolbar (syntax toggle / format), text-to-SQL bar, CodeMirror editor, AI/dry-run right
rail, and the template drawer/modals; the hook owns the transient authoring state (analysis + dry-run
staleness, syntax, template choreography). A host may own the
analysis, dry run, syntax and selected rail panel instead, through the optional `host` argument (`{ state, update(patch) }`); the editor does, so
that an analysis is kept while another tab is on screen and one still running reaches the tab that
asked for it. It stays in memory and is never written to storage, because an analysis is server data.
`EditorTabPane` keeps the page concerns (datasource
selection, justification, schedule, `submission_reason`, submit + break-glass) and the group
builder's `GroupMemberEditDrawer` mounts the very same panel, so the two surfaces never drift.
The `data-tour` attributes on the page and the panel are what the [editor tour](#guided-tours-componentstour-1471)
points at; a refactor keeps them.
Features:

- **Datasource selector** — dropdown of datasources the user has access to, loads schema tree on selection
- **CodeMirror SQL editor** — see SQL Editor section below. `SqlEditor` picks its CodeMirror language from the **engine-mode registry** (`src/utils/engineModes.ts`, AF-418), keyed by `db_type`: relational datasources get the SQL language with a PostgreSQL/MySQL dialect; a `MONGODB` datasource highlights as **JavaScript** (shell syntax) or **JSON** (JSON-command syntax), driven by the generic `syntax` prop. New engines register their syntaxes/highlighting in the registry — no `SqlEditor` edits.
- **Query tabs** (#1498) — up to ten queries are open at once (`EDITOR_TABS_MAX`). `EditorTabStrip` renders AntD `Tabs` (`editable-card`) with labels only, and the page mounts one `EditorTabPane` below, keyed by the tab's id. Never put the editor in `items[].children`: AntD keeps inactive panels mounted, and a shortcut goes to the editor mounted last, which may be a hidden one.
  - **Per tab:** datasource, SQL, justification and the resubmission link are in `EditorTab`; the analysis, dry run, syntax, rail, schedule, recurrence, `submission_reason` and the failures of a submission, an analysis and a dry run are in `EditorTabMemory`, held by the page. Whether it is being submitted is read from the mutation cache by the tab's id, so it also survives leaving the editor. Nothing is analysed again on a switch. A pane patches its own tab by id, so an answer that arrives after a switch never lands in another tab. Only text-to-query is dropped by a switch: its late answer would replace what was typed since.
  - **Strip:** arrow keys move, Enter or Space opens, Delete or Backspace closes, `F2` or a double click renames (`RenameInput` keeps its key events from AntD, which would take Space and Backspace as tab commands). Closing asks only when the tab has content. Closing the last tab leaves an empty one on the same datasource. AntD has one name for all close buttons and adds an English position text, so `nameTabParts` names each button after its tab and gives the position as `aria-posinset` / `aria-setsize`; `EditorTabStrip.test.tsx` fails when an upgrade changes those nodes.
  - **Kept in `sessionStorage`** (`editorTabs.ts`, #1497) under `af-editor-tabs:<userId>` on every change, as `{ version, activeId, tabs }`, and restored on the next visit or a reload with a dismissible notice. Not `localStorage`, and not on the server: SQL can carry literal data, and the tabs end with the browser tab. A draft left by an older build under `af-editor-draft:<userId>` is taken over once as a tab. `EditorTabMemory` is not stored: a schedule, a recurrence and an analysis are lost on a reload and also when the user leaves the editor and comes back.
  - **A query from elsewhere** (dashboard suggestion, **Duplicate**, search, `?resubmit=`) opens in the active tab when that is blank, else in a new one. With ten tabs open it takes another blank tab, and only without one the page asks before it replaces the active one. The preset is then removed from the history entry, so a reload does not open it again. A preset without a datasource takes the active tab's. `replaceTab` gives the tab a new id, because `SqlEditor` ignores an outside change while it has the focus.
  - **After a submission** or a break-glass run only that tab closes. The page then opens the query, unless the user has gone on to another tab or page: that one stays on screen.
  - **A datasource that is gone** is shown as the first listed one, with a warning. The tab keeps its own until the user picks another. A tab's datasource beyond the first page of the list is read by id.
- **Edit and resubmit** (#1458) — `/editor?resubmit=<id>` opens one of the caller's own `REJECTED`, `TIMED_OUT`, `FAILED` or `CANCELLED` queries in a tab, as above, or goes to the tab that already has it. Datasource, SQL and justification are carried over; a schedule or recurrence is not. The tab stores the original's id (`resubmissionOf`), so edits, banner and link survive a reload. `ResubmissionBanner` (`components/review/`) shows the status, the latest rejection or change request (`latestFeedback`) with its comment, and a link to the original, which opens in a new browser tab. While the banner is open the submission carries `resubmission_of`; closing it drops the link and keeps the text. A successful submission invalidates the original's detail, which now names its replacement. A datasource that is no longer listed is named in the banner.
  - **Ownership is checked in the page**, because `GET /queries/{id}` also answers reviewers and administrators. Someone else's query, a query in any other status and one run of a recurring series (`isOwnResubmittable`, `utils/resubmission.ts`) are not loaded and never send `resubmission_of`. The active tab then stays as it is, under the `ResubmissionUnavailable` notice. A failed read shows the server's message there. The same check runs on a restored tab, which keeps its text but is submitted without the link. Break-glass never sends the link.
  - **`staleTime: 0` and `isFetchedAfterMount`, not `refetchOnMount: 'always'`.** After *Cancel and edit* the cached detail still says `PENDING_REVIEW`, so the page waits for a fresh read. The page stays mounted when only the search parameter changes, and there `refetchOnMount` does nothing: with the app's 30 s `staleTime` it would wait for ever.
- **Keyboard shortcuts** — `⌘↵` / `Ctrl+↵` submits, `⌘⇧↵` / `Ctrl+⇧+↵` runs the AI analysis, `⌥↵` / `Alt+↵` runs the dry run; each is a no-op while its button is disabled or a modal is open, and each is shown as a `kbd` hint on its button. They are entries of the [shortcut registry](#keyboard-shortcuts), which listens for chords in the **capture** phase because CodeMirror binds `Mod-Enter` itself. The guards are inside the handlers, not in `enabled`: a gated chord must still be taken, or CodeMirror would add a blank line to the statement. (`⌘⇧A` / `⌘⇧D` were not used: browsers reserve them.)
- **Leaving the editor with the keyboard** (#1513) — `Tab` indents, so `Esc` then `Tab` moves on to the next control (`tabKey.ts`). The first `Esc` stays in the editor, so it does not close a drawer around it; the second one does. Another key or a click in the editor makes `Tab` indent again. `EditorTabHint` says so under every editor, and is its description for a screen reader; a read-only editor has none. `ariaLabel` is required on both components: a CodeMirror field has no `<label>`.
- **Datasource picker** (#1499) — `components/datasources/DatasourceSelect.tsx`, a searchable select with a star for the selected datasource. Favourites come first, then the last five datasources the user submitted to, then the rest; a datasource is listed once. See [Favourite and recent datasources](#favourite-and-recent-datasources-1499). `SchemaTree` renders it above the tree. Below 900px, where the schema column is hidden, `QueryAuthoringPanel` renders it in the centre toolbar instead. The group-member drawer uses it too.
- **Why Submit is disabled** — when the AI analysis gate holds Submit back, the reason is shown inline above the justification (`.af-editor-submit-hint`, `role="status"`), not only in the button's tooltip.
- **Query-syntax selector** — when the engine mode declares more than one syntax (MongoDB: Shell / JSON), the toolbar shows an Ant Design `Segmented` control; the SQL **Format** button renders only when the mode's `canFormat` is true (SQL engines). The submitted text still goes in the `sql` field; the backend auto-detects the form. **Text-to-query** is gated on the mode's `supportsTextToSql`, which is now `true` for every shipped engine including NoSQL (AF-439); it is still additionally gated per-datasource on `text_to_sql_enabled` + a bound `ai_config_id`. On a successful generation `TextToSqlBar` returns a `syntax` hint that `useQueryAuthoring` applies (e.g. switching a MongoDB draft to Shell or JSON) before inserting the draft. The registry also supplies `defaultResultView`, which `QueryDetailPage` passes to `QueryResultsTable` (MongoDB results open in the JSON document view).
- **Suggestions rail** (#776) — the right rail's third `Segmented` tab, beside AI analysis and Dry run. Lists draft queries mined from the organisation's own approved history on the selected datasource (`GET /datasources/{id}/query-suggestions`), each with the evidence behind it — how often it was approved, by how many people, how recently. **Apply as draft** fills the editor through `applyHistorySuggestion`, which tags the change `history_suggestion` so the submission carries `submission_reason=HISTORY_SUGGESTION`; Submit re-gates on a fresh analysis exactly as it does for an applied AI suggestion. The backend has already filtered the list to what the viewer may run, so the panel contains no permission logic of its own, and its subtitle says explicitly that an applied draft is still analysed and reviewed.
- **AI Hint Panel** — displays AI analysis after the user clicks the **Analyze** button. When the SQL is edited (including via **Apply as draft**) the analysis is **kept on screen but marked stale** — a "stale" badge plus a warning banner with a **Re-run analysis** button — so the user can still read the risks and apply the remaining optimization suggestions; Submit re-gates until the query is re-analyzed (staleness is derived by comparing the live SQL against the snapshot the analysis ran against).
- **Analyze button** — explicit user action that calls `POST /queries/analyze`. Rendered only when the selected datasource has `ai_analysis_enabled=true` and a non-null `ai_config_id`.
- **Live SQL review** (#865, epic #860) — no button: `hooks/useSqlReviewLint.ts` evaluates the draft the author has paused on (400 ms trailing debounce via `useDebouncedValue`) through the read-only `POST /sql-review/evaluate`, a TanStack `useQuery` keyed `['sqlReview', 'evaluation', datasourceId, sql]` (`sqlReviewKeys.evaluation`) and `enabled` only for a selected datasource, a non-blank draft under the 100 000-character limit, and a relational engine (`utils/sqlReview.ts` → `isSqlReviewSupported`; the server's `applicable:false` also turns the surface off). `placeholderData: keepPreviousData` keeps the previous findings on screen while the next evaluation is in flight — CodeMirror maps them through the author's edits. A 422 `INVALID_SQL` is an expected mid-keystroke state rendered as a quiet "Can't parse this yet" hint (`isInvalidSqlError`), never a toast; any other failure yields no findings, silently. Results render twice: as CodeMirror **diagnostics** in `SqlEditor` (see the SQL Editor section) and in the **findings strip** under the editor (`components/editor/SqlReviewFindingsStrip.tsx` → shared `components/review/SqlReviewFindingList.tsx`: severity pill via `riskColors.sqlReviewSeverityColor`, `L{n}` or "Statement N" for envelope members the parser gave no position, and the backend-localized message). The group builder's member drawer inherits both through the shared panel. **Submit stays enabled on a BLOCK** — blocking escalates to a human, it never rejects — and the Submit tooltip states how many blocking findings will require human approval.
- **Data-budget indicator** (#942, `components/editor/DataBudgetIndicator.tsx`) — above the review-plan preview, a compact card fed by `GET /datasources/{id}/data-budgets/me` (`dataBudgetKeys.mine`): one progress bar per applying budget with the remaining rows / bytes (`formatBytes`) and the window (`formatWindow`), a warning alert once a budget passes its warning threshold (`budgetNearlyUsed`), and an error alert when one is used up that says whether new reads are refused (`REJECT`) or need a reviewer (`REQUIRE_REVIEW`). It renders nothing when no budget applies, so an unbudgeted datasource looks exactly as before.
- **Justification field** — required text area for the reason behind the query
- **Scheduled execution picker** (AF-345) — optional Ant Design `DatePicker` with `showTime` that records `scheduled_for` on the submission payload. Past dates are disabled and a "scheduled time must be in the future" hint disables Submit when the user picks an already-elapsed instant. Leave empty for the default immediate-review flow.
- **Recurrence picker** (#627, `components/editor/RecurrencePicker.tsx`) — a mode `Select` (Does not repeat / Fixed interval / Cron schedule (UTC)) plus the rule input for the chosen mode (interval presets 15m–7d composing ISO-8601 durations, or a free-text 6-field Spring cron with a UTC hint) and a mandatory series-end `DatePicker`. Mutually exclusive with the scheduled-execution picker (setting one clears the other); Submit is gated until the rule is present, the cron has 6 fields, and the end time is in the future — mirroring the backend validation. Records `recurrence_rule` + `recurrence_until` on the submission payload.
- **Failed submission** (#1450, #1512) — an `ApiErrorNotice` in the footer beside the restored notice (`data-testid="submit-error-notice"`); see [API errors](#api-errors-apierrorsts-showapierror-apierrornotice). `EditorTabMemory` keeps the failure with the request that was sent, so the notice goes away on any edit of it, without an effect, and is still there after a switch to another tab and back.
  - **Refused:** a `403 DATASOURCE_ACCESS_DENIED` (#1447) is the same notice under `data-testid="access-denied-alert"`, with a **Request access** button to the prefilled form **only when the server says `requestable`**. Otherwise it says to ask an administrator. Never decide this client-side. `datasourceAccessDenial` (`utils/apiErrors.ts`) reads the body.
  - **The prefill** (`prefillFromDenial` → `buildRequestAccessUrl`) is the datasource, the missing capability, and the refused tables for `TABLE_NOT_ALLOWED`. It leaves out `*`, which is not a table: it marks a statement that reaches data it does not name — see [05-backend.md](05-backend.md) → "Functions that reach data without naming it". The query survives the navigation because `editorTabs.ts` already saved it.
  - **Break-glass:** the notice is inside the dialog, which stays open. It has no **Retry**, because the confirm button is right below it.
- **Failed analysis or dry run** (#1512) — `useQueryAuthoring` keeps the failure with its SQL and datasource (`analyzeFailure`, `dryRunFailure`) and brings the *AI analysis* or *Dry run* tab of the right rail forward, where the panel shows the `ApiErrorNotice`. When the answer is a `429` that carries a wait, the notice counts down to the moment **Retry** is allowed.
- **Schema-tree link** (#1450) — under the tree, *Missing a table? Request access* links to `/access-requests?datasource_id=…&reason=browse`: the tree lists only what the caller's grant covers, so a table outside it is simply absent. `SchemaTree` renders it only when `showRequestAccess` is set, which `QueryAuthoringPanel` does for the `page` variant — the group builder's drawer holds an unsaved draft the link would abandon.
- **No datasource** — the early `!ds` return renders `EmptyState` with an action. Both variants share the title *No datasource to query*. A `DATASOURCE_MANAGE` holder sees *No datasources yet — add one to get started.* and an **Add datasource** button to `/datasources/new`; everyone else sees `editor.no_datasource_description` and a **Request access** button to `/access-requests` (#1450). A datasource list that **failed to load** is a separate state (*Failed to load datasources* with **Retry**), so a transient error is never shown as "you have no access".
- **Submit button** — sends `POST /queries`, transitions to status tracking view. When the datasource has AI configured, Submit is disabled until a fresh AI analysis exists for the current SQL. A BLOCK-severity SQL review finding never disables it (#865); the tooltip explains that the query will require human approval.
- **Status tracker** — real-time status updates via WebSocket (`PENDING_AI` → `PENDING_REVIEW` → `APPROVED` → `EXECUTED`)

### ReviewHubPage — the unified review queue (#772)

`/reviews` is one page for every request kind the viewer may review. It is guarded any-of
`QUERY_REVIEW` / `API_REQUEST_REVIEW` / `DEPLOYMENT_REVIEW` and renders one AntD tab per queue,
**only for the permissions the viewer holds** — a reviewer with `API_REQUEST_REVIEW` and no
`DEPLOYMENT_REVIEW` sees no Deployments tab, not an empty one:

| `?tab=` | Permission | Governance domain (#926) | Body | Formerly |
|---|---|---|---|---|
| `queries` | `QUERY_REVIEW` | — (always on) | `QueryReviewsTab` (`pages/reviews/`) | the whole `/reviews` page |
| `api` | `API_REQUEST_REVIEW` | `apis` | `ApiReviewsTab` (`pages/apigov/`) | `/api-reviews` |
| `deployments` | `DEPLOYMENT_REVIEW` | `deployments` | `PendingDeploymentsTab` (`pages/deployments/DeploymentReviewTabs.tsx`) | `/deployment-reviews` |
| `rollbacks` | `DEPLOYMENT_REVIEW` | `deployments` | `RollbackReviewsTab` (same file) | `/deployment-reviews?tab=rollbacks` |

The `data-tour` attributes on the tab bar, the lists, the previews and the *Shortcuts* and *Push approvals* buttons
are what the [review tour](#guided-tours-componentstour-1471) points at; a refactor keeps them.

- The tab registry (`TABS` in `ReviewHubPage.tsx`) plus `REVIEW_HUB_TAB_PERMISSION` and
  `REVIEW_HUB_TAB_DOMAIN` in the pure `utils/reviewHubTabs.ts` are the places a new queue is added;
  `reviewHubPath(tab)` is the single owner of the `/reviews?tab=` URL shape (used by
  `NotificationBell`, the dashboard tiles and the redirects). Erasure, attestation and request-group
  reviews are still separate pages.
- A tab needs **permission AND an enabled governance domain** (#926) to be offered:
  `visibleReviewHubTabs(user, domains)` is the tab bar, `permittedReviewHubTabs(user)` is
  permission alone. `REVIEW_HUB_PERMISSIONS` — the `/reviews` route guard and the sidebar entry —
  stays permission-only, so hiding a domain never turns a reachable page into a 403.
- The tab is synced to `?tab=` (`replace`, like the old deployment page). A bare `/reviews` is
  left alone and shows the first visible tab; a `?tab=` the viewer may not see, or that does not
  exist, is replaced by the first visible tab so the URL never lies about what is on screen. An
  **explicit `?tab=` the viewer holds the permission for wins even when its domain is off**, and
  the tab bar keeps that tab, so notification and dashboard deep links into a de-emphasised queue
  never dead-end. A reviewer whose only queue is in a switched-off domain still lands on it
  (`resolveReviewHubTab` falls through visible → permitted → `null`).
- **Only the active tab is mounted** (rendered beside the `Tabs`, never as `items[].children`),
  so inactive queues are never fetched and never leak hidden rows into the DOM.
- Each tab label carries its pending count (`Queries · 3`) from `hooks/usePendingReviewCounts.ts`:
  one `size=1` probe per queue the viewer may work, keyed through the existing `reviewKeys` /
  `apiRequestKeys.reviewQueue` / `deploymentReviewKeys` / `deploymentRollbackReviewKeys` factories so
  the WebSocket invalidations still hit them, 30 s polling as a backstop. `AppLayout` reads the same
  hook's `total` for the sidebar badge, so the badge and the tabs share one set of cache entries.
- Opening the hub ticks *Open your review queue* on the [welcome card](#gettingstartedcard-componentsonboardinggettingstartedcardtsx-1470).
  The effect waits for `ready`: on a direct visit the page renders before the onboarding state is read,
  and until then `markStep` records nothing. It writes once per user.
- The header actions — the **Enable push approvals** toggle (AF-444) and Refresh — render only
  while the Queries tab is active; push decisions cover query reviews only.
- `/api-reviews` and `/deployment-reviews[?tab=rollbacks]` are kept as `<Navigate replace>`
  redirects (`pages/reviews/legacyReviewRedirects.tsx`) so notification and docs deep links keep
  resolving.
- The Queries tab keeps its `sort` and `page` in the same URL (#1506), and `sort` and the hidden
  columns can be kept as a [saved view](#saved-views-1507). The redirect above fires only
  for a wrong `tab`, so a link with list parameters is left alone; switching tabs drops them.

#### Queries tab (`QueryReviewsTab`)

Available to users holding `QUERY_REVIEW`:

- Server-paginated list of the queries in `PENDING_REVIEW` status this reviewer can act on: 20 per page, newest first. `sort` and `page` live in the URL (#1506), and the **Created** header switches between newest and oldest. For newest the tab sends no `sort`: the endpoint's default is newest first with `id` as the tie-breaker, so no row repeats or goes missing between pages. A `sort` in the request replaces that whole default, so oldest is sent as `createdAt,id,asc` while the URL says `createdAt,asc`. The pager's total is the response's `total_elements`, which is an upper bound (the server filters each page after loading it), so a page can hold fewer than 20 rows or none. An empty page with others remaining keeps the table and pager and says *Nothing to decide on this page*; *All caught up* appears only when no further page exists, and never after a failed read, which shows `LoadError` (see [List state](#list-state-and-column-chooser-1506)). A page left past the end by a decision falls back to the new last page. While the next page loads, the previous page's rows are not shown. The bulk selection is the ticked rows still on the visible page — a page or sort change clears it, and a row a refetch moves off the page drops out. Rendered as an Ant Design `<Table>` with `rowSelection` so the reviewer can drive both single-row and batch flows from the same page.
- Columns: ID (short hash + full UUID + tooltip), query type, AI risk badge, approval likelihood, approvals, datasource, submitter (avatar + email), time elapsed, *Delegated* tag (see below), optional per-row status badge for failed bulk rows, and a row-actions column with per-row approve/reject buttons. The column chooser beside the shortcuts button hides any of them except ID, status and actions.
- The **AI risk** cell also carries a "N block" pill (#865, `data-testid="sql-review-blocking"`, `--risk-high` tokens) when `sql_review_blocking_count > 0` on the queue row — the deterministic-rule reason the query could not auto-approve and is in front of a human. The tooltip spells it out; the findings themselves are on the detail page.
- The **approval-likelihood** column (AF-645) renders `approval_probability` as a neutral percentage badge (`components/review/ApprovalPredictionBadge.tsx`, tooltip explaining it is an advisory statistical estimate) and a muted `—` when the row is unscored or its persisted prediction is a skipped / failed sentinel. The queue payload carries only `approval_probability` and no skip reason, so that dash's tooltip points at the detail page ("No approval likelihood for this query. Open it to see why.") rather than guessing which of the sentinels applies.
- The **Approvals** column (#1363) renders the row's `review_progress` through `components/review/ReviewProgressCell.tsx` (`data-testid="review-progress"`): "N of M approvals" — prefixed "Stage X of Y ·" on a multi-stage plan, built from `stage_position` rather than the plan stage number — and, once anyone has approved, a muted "Approved by …" line (`data-testid="review-progress-approvers"`) naming each approver by display name or email, a delegated approval as "A (on behalf of B)". The wording comes from `queueProgressLabel` / `queueApproverNames` in `utils/reviewApprovers.ts`, which reuse the detail timeline's `queries.detail.timeline_*` keys so a row and its detail page read the same. A row without `review_progress` shows a muted `—`. The split-view preview carries the same cell as an **Approvals** meta row.
- A **Delegated** tag column (#622) appears when `delegated_for` is set on the row — the caller is eligible only through a colleague's out-of-office delegation. It is null when they are eligible in their own right, even if a delegation would also have covered it.
- Quick approve inline on the row. Reject opens `RejectModal` ([components/review/RejectModal.tsx](../frontend/src/components/review/RejectModal.tsx)) — a comment is required (the confirm button stays disabled until the textarea is non-whitespace), mirroring the backend `@NotBlank` constraint on `POST /reviews/{id}/reject`.
- Selecting one or more rows reveals a **sticky action bar** above the table with "Approve selected", "Reject selected", "Request changes", and "Clear selection". Each button opens the shared `BulkDecisionModal` ([components/review/BulkDecisionModal.tsx](../frontend/src/components/review/BulkDecisionModal.tsx)), which collects one comment to apply to every selected query and submits to `POST /api/v1/reviews/bulk`. After submit, successful rows leave the queue; failed rows stay selected with a per-row status tag (Forbidden / Not pending review / Not found) so the reviewer can retry.
- Row click opens the full detail page (`/queries/:id`) below 1440px; the row-actions column buttons stop propagation so they don't trigger navigation. At ≥ 1440px the queue is a **split view**: a click selects the row and `QueryReviewPreview` (`components/review/triage/`) shows its SQL, justification, AI summary and blocking-rule count beside the list, with Approve / Reject and an *Open full details* link; double-click or `Enter` opens the detail page. The preview is built from the queue payload — no extra request.
- **Keyboard triage** (`useTriageKeys`, shared with the API and Deployments tabs): `J`/`↓` and `K`/`↑` move the selection (highlighted with `af-triage-row-active`), `Enter` opens, `A` approves, `R` rejects (opening the comment modal), `?` or the `TriageShortcuts` button opens the cheat sheet. The keys are entries of the [shortcut registry](#keyboard-shortcuts), which decides when they are left alone; every caller also turns them off while a [guided tour](#guided-tours-componentstour-1471) is open. The hook itself leaves `Enter` to a sortable header and to a focused button or link, so *Reject* in a row can be pressed from the keyboard (#1514). With no request selected, `Enter`, `A` and `R` do nothing. On the API and Deployments tabs `A` and `R` open the existing comment modal rather than deciding at once. The request-group review queue (`RequestGroupReviewQueuePage`) uses the same hook. On the Deployments tab the decision keys do nothing on the reviewer's own submission, matching the disabled row buttons.
- **Preview and optimistic decisions on every hub tab.** The API requests and Deployments tabs share the query tab's split view through the generic `ReviewPreview` (`components/review/triage/`), fed from the queue payload, and remove a decided row through `useOptimisticRemoval` (snapshot in `onMutate`, restored in `onError`). Their decisions still go through the comment modal; the comment travels in the mutation variables, not component state.
- **Optimistic decisions.** Approve and reject remove the row from the cached queue in `onMutate` and move the selection to its neighbour (`nextActiveId`); `onError` restores the snapshot and shows the server's reason; `onSettled` invalidates. A completed rejection is announced with `message.success` — it is a successful action, not an error.
- There is no sub-filter. The *Assigned to you* / *All pending* switch was removed (#1364): the endpoint already returns only what the caller can act on, and *Assigned to you* was merely the first eight rows of the same list. *Recently decided* went earlier, as no endpoint backs it.
- The ID column renders a small clock icon (with a "Scheduled to run at …" tooltip) when the row carries a non-null `scheduled_for`, so users can spot scheduled queries at a glance from `/queries` without opening the detail page. A sync/repeat icon renders the same way when the row is a recurring-series parent (#627, `recurring=true` on the list row).
- `ApprovalTimeline` shows which reviewers in the plan have already decided and which approver rules are still pending (#1312)
- `QueryDetailPage` builds one `notices` list for everything about how the request was scheduled, routed and decided. A notice is a **banner** above the SQL when it reports a problem (`warning` / `error` severity: AI analysis failed, timed out, escalated, series halted, decision hook failed, bytes cap enforced or missing an estimate) or needs the viewer to act (`banner: true` — changes requested). Every other notice (scheduled run, active or ended series, occurrence of a series, matched routing policy, decision-hook result, bytes cap within limit, approved by grant) is a row of the **How this request was handled** card in the side column. Each keeps its `data-testid` in either place.
- On `QueryDetailPage` the review decision panel is the first card of the side column (`.qd-decision`), so it is on screen without scrolling past the SQL, analysis and results.
- `QueryDetailPage` is **results-first**: once a query has run (`EXECUTED` or `FAILED`) its outcome is the card directly under the SQL, and the cards that led up to the run — Justification, AI analysis, Cost estimate, SQL review findings — start collapsed below it. Before that they render open, in the same order, because a reviewer still needs them. See [QueryDetailPage](#querydetailpage) → *Layout*.

### MyRequestsPage (`/my-requests`)

One newest-first table of the signed-in user's own queries, API requests, deployments, request groups and access requests, with status, age since creation and, for a request in review, who it is waiting on (#1457). Lazy-loaded, no route guard; the sidebar entry sits after *Dashboard* and needs `QUERY_SUBMIT_SELECT`. The full list page of each governed kind is linked under the table.

- **No endpoint of its own.** `hooks/useMyRequests.ts` runs one `useInfiniteQuery` (pages of 50) per kind over the existing readers. Its keys (`infiniteList(filters)`, `accessRequestKeys.infiniteMine(filters)`) sit under each domain's existing list prefix, so every invalidation of those lists refreshes this page too. Infinite data has another shape than a single page, so it must never share the `list(filters)` key.
- **`submitted_by` is always sent** on the four lists that some roles (admins, and reviewers for deployments) may read organization-wide; `GET /access-requests` is the caller's own by definition. A kind whose governance domain is off is neither fetched nor offered as a filter. The `access` kind is the exception: it is always fetched, and with the Request access surface off it is offered as a filter only while the user has access requests (see *Governance domains* below).
- **`exclude_occurrences=true` is sent to `GET /queries`** (#1836). That list holds every run of a recurring series otherwise, and a series that runs every few minutes would fill the page of 50 within hours. The series itself stays; its runs are on its detail page. `GET /api-requests` always leaves the runs out.
- **No `sort` is sent.** All five endpoints already return `created_at` descending with `id` as the tie-breaker. A `sort` on `GET /queries` would replace that order and drop the tie-breaker, so rows could repeat or go missing between pages.
- **Watermark.** The kinds are paged separately, so below the oldest loaded row of a kind with more pages there may be rows not fetched yet. `mergeMyRequests` (`utils/myRequests.ts`) shows nothing older than the newest such point; **Load older requests** fetches the next page of every kind that has one. Without the watermark, loading more would insert rows above ones already read. Timestamps are compared as instants, because the server's fractional seconds vary in length.
- **Recent rows.** The hook also returns `recentRows`: the newest page of each kind, not cut at the watermark and unchanged by *Load older*. The dashboard's *Needs your attention* widget reads these. An error says through `affectsRecentRows` whether they are missing or may be out of date; a failed *Load older* does not affect them.
- **Waiting on.** `review_progress` is on the detail reads only, so `hooks/useMyRequestReviews.ts` reads the detail of each `PENDING_REVIEW` row **on the visible table page** (20 rows) and of no other row, under the detail page's own keys. It shows the progress (`pendingWho`) and the approvers of the stage now open (`currentApproverNames`), or a *Changes requested* tag for a query whose latest decision asks for changes (`isChangesRequested`, shared with `QueryDetailPage`). The same read supplies `nudge_available_at` for the row's action. A row whose detail shows it was decided in the meantime, access requests and all other rows show a dash.
- **Row actions** (#1458). A query, API request or deployment in review gets `NudgeReviewersButton`; a query or API request that was rejected, timed out, failed or was cancelled gets *Edit and resubmit* (`canResubmit` on the row). The cell stops the click from reaching the row, also when the button is disabled. A request that another loaded row names in `resubmission_of_id` carries a *Resubmitted* tag beside its status, computed over all loaded rows so that a filter cannot hide it. The newer request may be on a page not loaded yet, in which case the tag is missing.
- **Filters are in the URL**: `?kind=query,api&status=in_review`. The status filter is by group (`in_review`, `approved`, `done`, `declined`, `cancelled`, `draft`), since the kinds use three status enums; the mapping switches in `utils/myRequests.ts` have no `default`, so a new status fails the typecheck. Unknown values are ignored. Filters apply to the loaded rows, so *Load older requests* stays available when nothing loaded matches.
- **Failures are per kind.** A kind that fails shows the server's message with **Retry** (`components/common/LoadError.tsx`, shared with My access) and the others still render. The error stays, with a busy button, while the kind is read again. The *nothing submitted yet* and *no matches* texts are not shown while a kind they speak for has failed.
- **Refresh** is a button because the server pushes no event for API requests.

### RequestAccessPage (`/access-requests`)

Available to any authenticated user (AF-378, AF-567). A form (`api/accessRequests.ts` + TanStack Query) to request temporary, scoped access to a datasource **or an API connection**:
- A resource-type `Segmented` control (Datasource | API Connection, default Datasource — AF-567) switches the form branch and resets resource-specific fields.
- Datasource branch: datasource `Select` populated from `GET /api/v1/access-requests/datasources` (active org datasources — not scoped to existing permissions), capability checkboxes (Read / Write / DDL, validated as at-least-one to mirror the backend `@AtLeastOneCapability`), schema/table `Select`s (`mode="tags"`), and the query pre-approval checkbox (#582).
- Connector branch (AF-567): connector `Select` populated from `GET /api/v1/access-requests/connectors` (label `name (protocol)`), capability checkboxes **without DDL** (not meaningful for connectors; break-glass is never self-requestable), and an optional allowed-operations multi-select populated from `GET /api/v1/access-requests/connectors/{id}/operations` (empty = all operations) — mirroring the backend `@ExactlyOneResource` shape rules.
- Shared: a duration `Select` (preset ISO-8601 periods 1h–7d) and a justification textarea (max 4,000, mirroring the backend `@Size`).
- The schema/table dropdowns are populated by `GET /api/v1/access-requests/datasources/{id}/schema` (AF-389) — a JIT-scoped, non-permission-gated introspection so even a requester with no grant can scope the request; tables are filtered to the selected schemas. Tag mode still allows free-text entry when introspection is unavailable, and the selections clear when the datasource changes. The page is a full-height flex column with its own scroll region (header fixed, body scrolls).
- **URL prefill** (#1450) — every in-context entry point (the editor's refusal alert, its schema-tree link and its empty state, the buttons on [My access](#myaccesspage-my-access), and the command palette) links here through `buildRequestAccessUrl` in the pure `pages/access-requests/accessRequestPrefill.ts`, and the page reads each link once with `parsePrefill` (lazy `useState` initialiser; a new link mounts the form again), so builder and parser cannot drift. Parameters: `datasource_id` **or** `connector_id` (UUIDs; the datasource wins if both are sent), `capabilities` (`read` / `write` / `ddl`), `schemas`, `tables`, `operations`, and `reason` (`denied` | `browse`). Lists are comma-separated with each item percent-encoded on its own, so a name may contain a comma. Unknown values are dropped and the lists are capped at the backend `@Size` limits (50 schemas, 200 tables, 200 operations); a connector link drops `ddl`, schemas and tables. **The URL carries identifiers and names only — never SQL or other free text**; the justification starts from a `t()` template (`access.request.stub_denied` / `stub_denied_tables` / `stub_browse`) that the user edits. A prefilled id that is not in the requestable list is ignored silently and the form opens with its defaults; a requestable list that could not be loaded is not silent — the form shows `access.request.resources_load_failed` with **Retry** (the prefill is not re-applied after a retry). While a prefill is being resolved the form is a `Skeleton`, because Ant Design reads `initialValues` only at mount; `initialValues` do not fire `onValuesChange`, so an untouched prefill never trips `UnsavedChangesGuard`. After a successful submit the form is reset to blank explicitly and the query string is removed. The form is named `access-request` (field ids `access-request_<field>`).
- **Current grant** (#1450) — for the selected datasource the page loads `GET /me/access/datasources/{id}` (`api/myAccess.ts`, `myAccessKeys.datasource(id)`, `retry: false` — a 404 means "no grant" and shows nothing). An approved request **replaces** the caller's time-boxed direct grant, so `mergeWithCurrentGrant` unions that grant's capabilities and its own allow-list entries (the entries whose `source_indexes` include the `DIRECT` source) into the request, and an info `Alert` (`access.request.replaces_current`, `role="status"`) says so; if that grant contributes no entry to either list the request stays unrestricted and the notice switches to `access.request.replaces_current_all_tables`, which tells the user to leave Schemas and Tables empty — naming a table there would trade "every table" for that one. The response cannot say whether the direct grant itself is open or another grant opens the lists (enforcement empties a list for every grant once one grant leaves it open), so both cases are treated as open: the caller already reaches every table either way. So an **untouched** merged request never narrows the table scope; a user can still narrow it by editing, which is their call. The replacing grant expires at *now + the requested duration*, so `durationCovering` raises the form's duration to the shortest option that outlasts the replaced grant (the longest option, 7 days, when none does — the notice says the new access may end sooner). The replacing grant never carries `can_break_glass`; that is `AccessGrantMaterializer`'s rule and the form cannot change it. Group grants are not consulted and not touched. Picking another datasource takes back what the merge filled in for the previous one — the capabilities it ticked (`carriedCapabilities`) and an unedited refusal stub — and keeps what the user ticked or wrote. A connector prefill has no such merge or notice, although a connector approval also replaces a time-boxed connector permission: no entry point builds a connector link yet. The merge runs for a URL prefill and again when the user picks a datasource by hand (`queryClient.query` in the `Select`'s `onChange`, not an effect). When `jit_requestable` is `false` — a direct grant with no expiry — a warning `Alert` (`access.request.standing_grant`) explains that a reviewer cannot approve the request; Submit stays enabled, because the backend accepts the request and a client-only block would break validation parity. Any other failure of the lookup shows `access.request.current_access_unknown`.
- The page surfaces the requester's status first, then the form. At the top, an active-request highlight card shows the single most relevant request — the newest one still `PENDING` (an "Awaiting approval" note) or an `APPROVED` grant that hasn't expired (with a remaining-TTL chip refreshed on a 1-minute tick). Below it, a "My access requests" table lists all of the caller's access requests with a resource cell (kind tag + datasource/connector name), an `AccessStatusPill`, a remaining-TTL chip for active grants (via `utils/accessTtl.ts`), an operations-count tag on operation-scoped connector requests, and a Cancel action on `PENDING` rows (`DELETE /api/v1/access-requests/{id}`). The new-request form sits below the table under a "New access request" heading. On a phone (≤ 720px) the form comes before the table (#1515), still below the active-request card; both are keyed, so turning the phone keeps what was typed. Below 768px *Duration* and *Expires* move under the resource name.

### MyAccessPage (`/my-access`)

What the signed-in user can do on each datasource, where that access comes from, when it ends, and what else they can request (#1451). Lazy-loaded, no route guard (like `/access-requests`); the sidebar entry needs `QUERY_SUBMIT_SELECT`. The request page links here from its header (*See my access*).

- **Reads nothing admin-scoped.** Three queries on load: `GET /me/access` (`myAccessKeys.overview()`), `GET /access-requests/datasources` and `GET /access-requests?status=PENDING&size=50`; `GET /me/access/datasources/{id}` only when a row's **Details** is opened. It does not reuse `EffectivePermissionExplorer` or the `EffectivePermission` type: those model policy ids, masking strategies and predicates, which the self-service response never contains. Keep it that way.
- **Your access** — one `DataTable` row per datasource held: engine, Read / Write / DDL tags, sources (`myAccessSourceLabel`: *Direct*, *Temporary* when an approved access request created the grant, *Group: name*) and time left. The row's `expires_at` is the **latest** expiry of any source, so `someAccessEndsSooner` (`utils/myAccess.ts`) adds *Some access ends sooner* when any source ends before it — even one whose capabilities a longer grant repeats, because the overview carries no table scope and the two may cover different tables. `can_break_glass` is in the response but is not shown. **Request more** appears only when `jit_requestable` is true. When `query_admin` is true an info `Alert` explains that the role is not bound by the grants listed; it is repeated in the drawer, and the empty state then says *You have no grants of your own* instead of *You have no datasource access yet*.
- **Available to request** — the requestable list minus the datasources already held: names only, with a client-side name filter, a *Request pending* tag and **Request access**. Both request buttons go through `buildRequestAccessUrl({ datasource_id, reason: 'browse' })`. A pending row keeps its button, because the backend accepts another request.
- **`MyAccessDetailDrawer`** (`components/access/`) — sources with their own capabilities and expiry, table scope, denials, restricted / masked columns, row-filtered tables and limits; every section except the first two is hidden when empty. Masked columns and row-filtered tables are names with one explanatory line. The two allow-lists are read **together** (`tableScope`): `unrestricted` on one list means only that this list is empty, so *Every table* is shown only when both are (*Every table except those denied below* when a schema or table is denied). A `404` means the grant ended after the list was loaded: the drawer shows the server's message, closes and refreshes the list. Any other failure stays in the drawer with **Retry**.
- **Failures are shown per list.** A list that fails to load shows the server's message and **Retry**. If `/me/access` fails, the second section is not rendered at all, since datasources already held could not be left out of it. If only the pending list fails, a notice says that pending requests may not be marked.

### AccessRequestsQueuePage (`/admin/access-requests`)

Available to `REVIEWER` / `ADMIN` (AF-378, AF-567). Mirrors the review hub's `QueryReviewsTab`: a TanStack Query list of pending access requests (`GET /api/v1/admin/access-requests`) — both datasource and connector kinds in one queue, each row carrying a kind tag plus the resource name and (for connector requests) an operations-count tag with the allow-list in its tooltip — per-row Approve and Reject (the reject modal requires a comment, mirroring the backend `@NotBlank`), with optimistic cache invalidation on decision. Status/colour go through `accessGrantStatusColor` / `accessGrantStatusLabel` (single source of truth in `utils/`).

### QueryDetailPage

Full detail view for any query.

**Layout.** A summary strip (`.qd-summary`, `data-testid="query-summary"`) spans both columns above the cards: the `QueryTypePill`, the `RiskPill` when an analysis exists, and — for an executed `SELECT` only — rows returned, duration and completion time. The main column then runs in this order:

1. Banners — every notice that is a banner (see the `notices` rule above).
2. The **SQL** card.
3. The **outcome**: the **Results** card for an executed `SELECT` (the three-stat card is not repeated — the summary strip carries those numbers), the **Execution result** stat card for any other executed statement, and the execution-failure card for `FAILED`.
4. The *Changed data* card (`DataChangesCard`, #1656) for an `EXECUTED` or `FAILED` query other than a `SELECT` or DDL (a batch has the type of its first statement), absent when the data change ledger has nothing for it. It lists the recorded statements; their rows load on request, 20 at a time, with the changed columns next to the primary key and a switch for the rest. A page with a row that was not found again shows every column, and says so under that row. `NULL`, an empty string and a value of blanks only are shown as tags, so none looks like text or like nothing; other text keeps its spaces, and a long value is cut with an ellipsis and has all of it in its `title`. Before and after are in `<del>` / `<ins>` with visually hidden labels (`u-sr-only`). A loaded page is not fetched again while it is cached, because each fetch spends the submitter's data budget: `staleTime` is infinite and `gcTime` is one hour, so a page is kept for an hour after it was last shown, and a reload of the browser tab drops it. The list and a page of rows that fail to load show `LoadError` with **Retry** (#1688), which reads only what failed. When a later page fails, the loaded one stays with the error above it, and choosing the page again retries too. A page that ended early because the data budget covers no more says so. When their row limit is lower than the row count, the pages end there and a line says so. A statement that was not recorded is tagged *Not recorded*, with the reason and no rows. A caller who may not read the values sees the list and a line saying who may. A record whose commit was not confirmed is tagged *Not confirmed*. A statement whose values were purged early (#1680) shows when, and no *Show rows* button.
5. The *Compare to previous run* card (`EXECUTED`).
6. The *Occurrences* card (recurring parent).
7. The four pre-run cards: Justification, AI analysis, Cost estimate, SQL review findings.
8. *Ships in deployment*.
9. *Approval likelihood* (a reviewer looking at someone else's query only).

The side column holds the decision panel, *Why this outcome* and the timeline, then the context card, linked tickets and metadata. At ≤ 900px the columns stack and it splits (#1515): the banners and the first three come before the rest of the main column, the others after it.

The four pre-run cards are collapsible `DetailCard`s. They start collapsed when `status` is `EXECUTED` or `FAILED` and open in every other status. Each is keyed on the query id and on that flag, so a page left open collapses them when the query executes, and a card opened on one query does not arrive open on the next query the same page instance renders. A collapsed card says what it holds where it can: Justification shows a one-line excerpt (nothing when none was given), AI analysis keeps its `RiskPill`, SQL review findings shows the count (`queries.detail.sql_review_count`); Cost estimate shows its title only.

**Long SQL.** In the read-only SQL card, once the query has run, a statement is capped at 270px when its submitted text runs to more than 12 lines or more than 1,500 characters (the block wraps, so a statement on one line can still be long). The capped block scrolls, and a *Show full SQL* / *Show less* button carrying `aria-expanded` lifts the cap for that query. The cap and its button apply to the Submitted and Effective views — `QuerySqlView` takes the button as its `footer` and hides it on the diff, which is never capped — and never to the live co-editing editor.

- SQL text in a read-only, syntax-highlighted block (`components/common/SqlBlock.tsx`). When the executed query's snapshot recorded an `effective_sql` (#937 — the statement as it actually ran, row-security / soft-delete rewrite spliced in, bound values shown as `?`), `pages/queries/QuerySqlView.tsx` adds a `Segmented` **Submitted / Effective / Diff** toggle over the card body (defaulting to Submitted) with a one-line note that bound values are never stored; **Diff** reuses `SqlDiffView` (submitted on the left, effective on the right). With no `effective_sql` the card is the plain SQL block, unchanged
- **AI analysis card** — a collapsible `DetailCard` showing the risk score, the summary, and every issue with its suggestion
- **Why this outcome** (#1452) — `pages/queries/QueryOutcomeCard.tsx` (`data-testid="query-outcome"`) sits in the side column directly above `ApprovalTimeline`, below the review decision panel. It gives one plain sentence for why the query is in review, was rejected, timed out or got approved, then the matched routing policy's own reason when a policy approved it, rejected it or sent it to review. While the query is `PENDING_REVIEW`, one line per contributing factor follows; a decided query lists none.
  - It reads `decision_explanation` (#1449) plus fields already on `QueryDetail` and **sends no request of its own**. The existing notices and banners stay as they are.
  - The rules live in the pure `pages/queries/queryOutcome.ts` (`deriveQueryOutcome`), which returns `null` — and the card renders nothing — for `PENDING_AI`, `CANCELLED`, and any query with nothing true to say (a break-glass query, a recurring occurrence). `APPROVED`, `EXECUTED` and `FAILED` share one rule: the card explains the approval, and the Execution result card reports a failure. A query with no `decision_explanation` (decided before #1449) falls back to what its status and `review_decisions` prove — "approved by review", "a reviewer rejected", "rejected automatically", the timeout sentence — and renders nothing while still in review. A query that went to review and was then rejected by an external ticket, which leaves no `review_decisions` row, shows no card either. A recorded reviewer rejection or approval wins over a stored cause that only says why the query went to review.
  - The review plan is named only when it is the known reason: with a factor that may have held an automatic approval back (`SQL_REVIEW_BLOCK`, `BYTES_ESTIMATE_MISSING`, `DATA_BUDGET_EXHAUSTED`, `DECISION_HOOK_FAILED`), or `NO_REVIEW_PLAN`, the sentence is the neutral "needs a reviewer's approval". `ROUTING_POLICY_REQUIRED_REVIEW` with such a factor means the policy would have approved, and the card says so.
  - Every reader gets the same card, so the copy says "the submitter's", never "your". It may quote the review plan's name and approval window and the matched policy's name and reason, nothing more: no reviewer, grant approver or decision hook is named, and no policy condition is shown.
  - The sentences are `queries.detail.outcome.*`. `queryDecisionCauseLabel` / `queryDecisionFactorLabel` (`utils/enumLabels.ts`) are `switch`es without a `default`, so a new value in the union does not compile until it has a sentence.
  - Two factors link on: a blocking SQL review finding scrolls and moves focus to the findings card (only when the response carries findings), and a pre-approval that does not cover the query opens `/my-access`, which always shows the reader's own access.
- `ApprovalTimeline` — visual timeline of review stages and decisions with reviewer comments. A decision taken under an out-of-office delegation (#622) is attributed as "Bob (on behalf of Alice)", so the timeline never implies the delegator acted themselves. The **Human review** stage carries an approver list (`TimelineStage.approvers`, built by `pages/queries/buildTimelineStages.ts`), one row per person as "Name (Role) — Status" (#1312): every recorded decision — approved, rejected or changes requested — with the reviewer's display name (email fallback via `userDisplay`) and the role they held when deciding (stored with the decision since #1368; their current role for an older decision), and, while the query is `PENDING_REVIEW`, a *Pending* row for each plan rule `review_progress` still reports — a named approver, or "Any <role>" for a role rule (never the role's members). The stage's summary line is "N of M approvals" (prefixed "Stage X of Y" on a multi-stage plan) while pending, "Approvals: N" once the review is over (`APPROVED` / `EXECUTED`, and `TIMED_OUT` — which shows "—" with no approvals); later stages' rules are listed as "Awaiting stage N". "awaiting reviewer" is only the fallback when there is no `review_progress` and no decision. The `REJECTED` stage still surfaces the last rejecter's name + comment and lists the decisions only when there were earlier ones. A decided row also says when the decision was made — `TimelineApprover.time`, rendered as a relative time in a `<time>` element whose `title` is the exact time — and shows the comment left with it (`TimelineApprover.comment`) on its own line underneath, so a row without a comment stays one line (#1367). A comment is clamped to three lines by CSS; a **Show more** / **Show less** toggle appears only when the text actually overflows that clamp at the current width (measured with a `ResizeObserver`, so the wide API-request and request-group timelines never show a toggle that does nothing). The full text is always in the DOM. A pending row has neither. Both fields come from `decidedApprover` in `utils/reviewApprovers.ts`, so the API-request, deployment and request-group timelines get them too. On a `REJECTED` stage the last rejection's comment stays the stage's own line and is left off that reviewer's row (`withoutComment`), so it is not printed twice. Rows update on every decision because `review.decision_made` invalidates the detail query. All wording `buildTimelineStages` emits is a `queries.detail.timeline_*` locale key (#1369) — the stage labels (*Submitted*, *AI analysis*, *Execute* / *Execution failed* / *Cancelled*), the status words, the risk line and the rows-and-duration line. The risk level in the risk line goes through `riskLevelLabel` and the provider in the `provider / model` line through `aiProviderLabel` — as it does in the *AI analysis* card header here and on the request-group member panel — so they read "High · score 72" and "Hugging Face / …" rather than the raw enum values. What stays literal is data, not wording: the model name, server error messages, a reviewer's comment, the recurrence rule and the `—` placeholder.
- **Execution result card** (an executed statement other than `SELECT`): rows affected, duration, timestamp.
- **Results card** (an executed `SELECT`): `QueryResultsTable` reads `column.restricted` from each `QueryResultColumn` returned by `GET /queries/{id}/results`; restricted columns render a lock icon + tooltip in the header and muted styling on cells (the value is already `"***"` from the backend — the frontend never has the raw value). A `Segmented` **Table / JSON** toggle switches between the results grid (below) and a read-only pretty-printed JSON document view (documents reconstructed from `columns`+`rows` by `src/utils/resultDocuments.ts`); the JSON view is the natural fit for MongoDB results but is available for every engine. Beside the toggle, a policy-driven **Export** control (#626): the server-computed decision (`GET /queries/{id}/results/export-decision` via `src/api/resultExport.ts`) drives a CSV/PDF `Dropdown` when allowed, or a disabled button whose tooltip + `aria-label` carry the denial reason (naming the matched classifications) when denied; the button hides entirely while the decision is unavailable. Downloads stream the signed export through `utils/downloadBlob.ts` and surface a warning toast when `X-AccessFlow-Export-Truncated` was set.
- **Results grid** (#1500) — the table view is `components/queries/ResultGrid.tsx` over the pure functions of `utils/resultGrid.ts`. It sorts, filters, pins, resizes and copies **the page on screen only**: it never sends a request, and a masked column sorts, filters and copies its masked values.
  - **One list of rows.** `visibleRows(rows, view)` filters and sorts; the table and every copy read its result, so copied text is what the screen shows (NULL copies as an empty string; in a copied row or column, a tab or line break inside a value becomes a space). Columns pass `sorter: true` only for Ant Design's sortable header. NULL sorts last in both directions.
  - **No `filterDropdown`.** Confirming Ant Design's filter calls `pagination.onChange(1)`, which would fetch another page, and its trigger cannot be reached from the keyboard. Each header has its own button and `Popover` instead.
  - **Page scope is stated.** While a sort or a filter is active, a `role="status"` line gives the shown and the total rows *of this page* and offers **Clear**.
  - **Copy.** A cell can always be copied (`Ctrl/⌘+C` on a focused cell, or right-click). *Copy row* and *Copy column* appear only when the export decision is loaded, allowed, in `ALLOW` mode and without a watermark. A copy writes no audit row. See [docs/07-security.md](07-security.md) → "Result-export governance (#626)".
  - **Keyboard.** `useRovingCells` gives all cells one tab stop, moved with the arrow keys, Home and End. It moves `tabindex` on the elements, so nothing renders again; a cell must keep a constant `tabIndex={-1}` in JSX. Columns resize with `ResizeHandle`, 60 to 800px; a double-click or *Reset width* returns a column to its automatic width.
  - **Widths are CSS variables.** A page can hold thousands of cells, so a width never reaches `ResultGridTable` as a prop: the cells point at `--af-grid-col-<index>`, set on an element around the table, and only the header reads the numbers (`GridWidthsContext`). The table is memoised, so every prop it gets must be stable, `pagination` and `footer` included. Once a width is set, the table stops filling its container: the browser would otherwise spread the spare space over every column and override it. The other columns keep the width they had at that moment (`heldWidths`).
  - **View state** (sort, filters, pins, widths) lives in `QueryResultsTable`, because the grid unmounts while a page loads and in the JSON view. It is never stored, and `key={queryId}` resets it for another query.
- **Execution-failure card** (AF-408) — when `status === 'FAILED'`, an "Execution result" card renders in the main column showing the database/driver error from the top-level `error_message` in a monospace box (labelled "Error detail"), plus the duration and completion time. Falls back to "No error detail was captured." when `error_message` is null. The same cause is mirrored into the `ApprovalTimeline` **Execution failed** stage `detail`. This mirrors the AF-249 AI-failure surface — it gives the submitter the actual reason a query failed instead of just a red "Failed" pill.
- Cancel button (if query is in `PENDING_*` status and viewer is the submitter, or `APPROVED` with a non-null `scheduled_for` — see AF-345 below)
- **Nudge reviewers** (#1458) — `components/review/NudgeReviewersButton`, shared by the query, API request and deployment detail pages and by *My requests*. It renders only while the response carries `nudge_available_at`, which the server sends to the submitter of a request in review and to nobody else. Until that instant it is disabled, with "Available in …" as its tooltip, and a timer enables it without a reload. It owns its mutation and invalidates the request's detail key whether the call succeeded or not, so a `409 REVIEW_NUDGE_NOT_PENDING` or `429 REVIEW_NUDGE_TOO_SOON` also brings the button up to date; the button stays busy until that read is back.
- **Edit and resubmit** (#1458) — for the submitter of a `REJECTED`, `TIMED_OUT`, `FAILED` or `CANCELLED` query that is not one run of a recurring series; opens `/editor?resubmit=<id>` (see [QueryEditorPage](#queryeditorpage)). `ResubmissionLinks` in the summary strip shows "Resubmission of …" and "Resubmitted as …".
- **Scheduled execution banner, timeline stage & metadata row** (AF-345, AF-354) — when the query carries a `scheduled_for` timestamp the metadata sidebar renders a "scheduled" row with the formatted instant. The top-of-main info `Alert` now renders for any non-terminal status (`PENDING_AI`, `PENDING_REVIEW`, `APPROVED`) — for the pending statuses it reads "If approved, this query will run automatically at …", and for `APPROVED` it keeps the original "Scheduled to run later" copy. The `ApprovalTimeline` inserts a dedicated **Scheduled run** stage between Human review and Execute (skipped on `REJECTED` / `TIMED_OUT`); the stage is `active` while the query is `APPROVED` waiting for `ScheduledQueryRunJob` to fire, `done` once `EXECUTED`, `cancelled` when the submitter cancels before the trigger, and `failed` when the eventual execution errors. The **Cancel query** button still switches its label/copy to **Cancel schedule** while `APPROVED` with `scheduled_for` (the underlying `POST /queries/{id}/cancel` call is unchanged — backend extends the allowed states to include `APPROVED` with `scheduled_for`).
- **Recurring series surfaces** (#627) — a parent query (non-null `recurrence_rule`) renders: a series banner whose title/body derive the state (Active with rule + next run + until; Completed once `recurrence_next_run_at` is null past `recurrence_until`; Halted with the fail-closed `recurrence_halted_reason`; Cancelled), an **Occurrences** card (paginated `Table` over `GET /queries/{id}/occurrences` — id link to the child detail page, status pill, rows, duration, executed-at, error), metadata rows (`recurrence` / `ends` / `next run`), and a **Cancel series** action — visible to the submitter *and* to `QUERY_REVIEW` holders (the reviewer kill-switch). The Execute button is hidden for recurring parents (the backend 409s — manual execution would consume the parent's `APPROVED` status). An occurrence row (non-null `recurring_parent_id`) renders a banner linking back to its series parent. `buildTimelineStages` replaces the Execute stage with a **Recurring** stage (active / completed / halted / cancelled) for parents.
- **Ships in deployment** (#1035) — `components/queries/ShipsInDeploymentCallout` lists the deployment requests that link the query (`GET /deployment-requests?query_request_id=`, `deploymentKeys.forQuery(id)`): pipeline · environment · version linking to `/deployments/:id`, with a `StatusPill`; the first 20, while the title counts `total_elements`. Enabled only when the organization governs deployments and the viewer holds `QUERY_SUBMIT_SELECT` (the sidebar's `/deployments` gate); an empty page, a load in progress or an error renders nothing — the list's own visibility rule decides what a viewer sees. Placed after the SQL review findings.
- When `status === 'TIMED_OUT'`, a warning callout above the SQL block names the review plan, the configured `approval_timeout_hours`, and how long ago the timeout fired. The metadata sidebar surfaces `plan` / `timeout.hours` for any query whose datasource has a review plan, regardless of status. Status-pill colour and label come from `statusColors.ts` (`TIMED_OUT` → warn-amber palette, label "TIMED OUT").
- When `ai_analysis.failed === true` (AF-249), a warning `Alert` at the top of the main column tells the reviewer that AI analysis didn't complete and that review is proceeding without an AI recommendation; the analyzer's reason is shown both in the banner detail and in a dedicated failure variant of the AI analysis card. The `RiskPill` in the card header switches to a neutral grey "AI N/A" variant (`failed` prop on `RiskPill`). For `REVIEWER` / `ADMIN` callers a primary "Re-analyze" button (in both the banner and the card) calls `POST /queries/{id}/reanalyze`; the page invalidates its TanStack Query entries on success and picks up the new analysis via the existing `ai.analysis_complete` WebSocket event. The list page (`QueryListPage`) renders the same "AI N/A" pill in the risk column when `ai_failed=true` on the list row, so a CRITICAL-looking sentinel is never mistaken for a real risk verdict.
- When the latest entry in `review_decisions[]` has `decision: REQUESTED_CHANGES` AND the query is still `PENDING_REVIEW` (AF-269), an info `Alert` at the top of the main column tells the submitter that the reviewer asked for changes — body interpolates `{{reviewer}}`, `{{when}}`, and `{{comment}}`. The reviewer decision panel itself requires a non-empty comment for both **Reject** (disabled until typed) and **Request changes** (already disabled); approving still allows an empty comment. The rejected stage of `ApprovalTimeline` carries the last `REJECTED` decision's comment (wrapped in `"…"` so the existing italic style in [ApprovalTimeline.tsx](../frontend/src/components/review/ApprovalTimeline.tsx) applies). Since #1458 the notice carries **Cancel and edit** for the submitter: a `Popconfirm`, then the normal cancel call, and only once that succeeded `/editor?resubmit=<id>`.
- **Cost-estimate card** (AF-624) — a "Cost estimate" `DetailCard` (`components/review/CostEstimatePanel.tsx`) renders the query's persisted pre-flight blast-radius estimate from `cost_estimate` on `GET /queries/{id}`: the exact affected-row count for UPDATE/DELETE ("Affected rows (exact)"), the plan's estimated rows / scan type / cost, the warehouse's **estimated bytes scanned** when the engine reports one (#941), and the execution-plan tree (reusing the editor's `PlanTree` + `utils/queryPlan.ts`), falling back to the raw plan text. State machine mirrors the AI card: while `status === 'PENDING_AI'` and `cost_estimate` is null it shows "Computing the cost estimate…"; a null estimate past that shows "No cost estimate is available for this query."; `supported=false` renders the localized `unsupported_reason` (still showing the exact count when one was computed); `failed=true` renders a warning with `error_message`. The `query.estimate_complete` WebSocket event invalidates `['queries','detail',id]` so the panel fills in without polling.
- **SQL review findings card** (#865) — a "SQL review findings" `DetailCard` renders `sql_review_findings` from `GET /queries/{id}` through the shared `components/review/SqlReviewFindingList.tsx`, **only when at least one rule fired** (a clean query keeps its page short). When any finding is `BLOCK` a note above the list explains that the blocking rule(s) fired at submission, so the query could not auto-approve and was sent to human review — a BLOCK never rejects. Messages arrive localized from the backend; the frontend never formats a rule message.
- **Approval-likelihood card** (AF-645) — rendered **only for viewers holding `QUERY_REVIEW` who are not the query's submitter** (`canSeeApprovalPrediction = isReviewer && submitterId !== user.id` — deliberately *not* the decision panel's `canDecide`, which additionally requires `PENDING_REVIEW`; the card stays useful after a decision lands): the prediction is a triage aid for whoever decides, and showing a submitter how their peers are likely to vote on their own open request would invite cancel-and-resubmit gaming. The backend applies the same predicate in `QueryReadController` and omits `approval_prediction` from the response entirely for those callers, so this gate is defence in depth rather than the only thing standing between a submitter and their own number. An "Approval likelihood" `DetailCard` (`components/review/ApprovalPredictionPanel.tsx`) renders the advisory approval-outcome prediction from `approval_prediction` on `GET /queries/{id}`: the label "Historical approval likelihood" next to the probability as a rounded percentage (`components/review/ApprovalPredictionBadge.tsx`), plus a permanent note — "Statistical estimate based on this organization's past review decisions. Advisory only — it never approves or rejects anything." States: with no row yet it shows "Computing the approval likelihood…" while `status === 'PENDING_AI'`, or while `PENDING_REVIEW` and the query's `updated_at` is inside a five-minute grace window — scoring fires off the transition into review and takes seconds, so past that the row is never coming (a query that predates the feature, or a listener that never ran) and the copy switches to "No approval likelihood is available for this query."; `failed=true` renders a warning; `skipped=true` — or any row that carries no probability — renders an info notice with the **client-localized** `skipped_reason` machine token (`DISABLED` → "…switched off for this organization.", `MODEL_NOT_SERVING` → "Not enough review history yet.", any other/unknown token → the generic unavailable copy, never the raw token; the token set is modelled as the `ApprovalPredictionSkipReason` union in `types/api.ts` so a new backend token breaks the lookup map at compile time). The badge deliberately uses the neutral `--fg-muted` / `--bg-sunken` / `--border` tokens rather than the `--risk-*` palette, and all copy is strictly non-directive — the number is a triage signal, never a recommendation to approve or reject. The `query.prediction_complete` WebSocket event invalidates `['queries','detail',id]` and `['reviews','pending']` so both the card and the queue column fill in without polling.
- When `ai_analysis === null` and the query has already advanced out of `PENDING_AI` (AF-307), the AI step is rendered as **bypassed** rather than waiting. The card title becomes "AI analysis (skipped)" with a muted body — "AI analysis was skipped — this datasource has AI analysis disabled." — and the `ApprovalTimeline` shows a gray stage labeled "AI analysis skipped" (dot uses `--fg-muted`). The skipped state is derived on the frontend (`!ai_analysis && status !== 'PENDING_AI'`); the backend persists no `ai_analyses` row on the skip path. While the query is still in `PENDING_AI`, the original "Awaiting analysis…" fallback continues to render.

### DatasourceCreateWizardPage *(ADMIN)*

Five-step flow at `/datasources/new` for adding a new datasource. Replaces a flat form so the user picks a database type first — and so the backend's on-demand JDBC driver loader (see `docs/05-backend.md` → Dynamic JDBC Driver Loading) can resolve the right driver before any connection is attempted.

1. **Type selection** — fetches `GET /datasources/types` and renders a grid of cards via `DatasourceTypeSelector`. Each card shows the logo (`icon_url`), display name, a one-line description, and a `DriverStatusBadge` (`READY` / `AVAILABLE` / `UNAVAILABLE`). Cards with `UNAVAILABLE` are disabled with a tooltip pointing the admin at the driver-cache configuration. Selecting a card advances to step 2 and seeds the form with `default_port` and `default_ssl_mode`. Above the grid, the connection-string input (below) picks the type from a pasted string instead, and `StartFromExisting` starts from a copy of an existing datasource (**Duplicate** below).
2. **Connection details** — two sections, **Endpoint** (name, host, port, database, engine-specific fields, SSL mode, the live `JdbcUrlPreview`) and **Credentials**, pre-filled from the type's defaults. The connection-string input is also at the top of **Endpoint**, except for the types no string can be read for (`acceptsConnectionString`): DynamoDB, BigQuery, Databricks, Cassandra and ScyllaDB. Bean-Validation errors surface inline; a `409 DATASOURCE_NAME_ALREADY_EXISTS` is set on the Name field and any other save failure shows as an inline `Alert` above the form (with the trace id). The first submit `POST`s `/datasources`. After that the step stays reachable: unchanged, its primary button is **Next**; once a field is edited it becomes **Save changes and re-test** and `PUT`s the same record (`toUpdateInput` in `components/datasources/wizard/connectionPayload.ts`) — never a second `POST`.
3. **Connection test** *(optional)* — calls `POST /datasources/{id}/test` against the persisted datasource and surfaces the latency. **Next** advances to step 4 and is enabled only after a successful test; **Skip** lets admins proceed without a green test (e.g. air-gapped configuration). The first connection of a never-yet-resolved type may take 1–5 s due to driver download — show an explicit "Resolving driver…" state on the test button. A failed test renders `ConnectionFailureAlert` with the trace id, when the response carried one, and a button back to step 2. `connectionTestFailure` in `utils/apiErrors.ts` turns the error into the `ConnectionTestFailure` it reads:
   - **Classified** (`DATASOURCE_CONNECTION_TEST_FAILED`) — a title per `reason` (SSL, credentials, unknown host name, unreachable host, timeout, missing database, or not determined; `connectionFailureReasonLabel`) with the backend's localized `detail` below it. When the cause points at one field, the button reads **Fix {field name}** and focuses that field; otherwise it reads **Edit connection**.
   - **Missing driver or engine plugin** (`DATASOURCE_DRIVER_UNAVAILABLE`) — the generic title, the `errors.driver_unavailable.*` copy, and a link to `/admin/connectors` next to **Edit connection**. When the datasource uses an uploaded driver (`custom_driver_id`), the body is the server's own sentence and the link goes to `/admin/drivers`, where the driver is uploaded again.
   - **Anything else** — the generic title, the server's message and **Edit connection**.

   `failureField` in `components/datasources/wizard/connectionFailure.ts` picks the field from the reason, the engine and the entered values, and only ever names a field `ConnectionStep` shows for that engine. `connectionFieldLabel` in the same file supplies the label to both the form and the button.
4. **Configuration** — limits, environment and AI: `connection_pool_size` (1–200), `max_rows_per_query` (1–1,000,000), the optional `environment` select (#865 — see DatasourceSettingsPage below), plus the AI analysis toggle and AI config selector (from `GET /ai-configs`). On a BigQuery, Snowflake or Databricks datasource (`supportsBytesCap` in `src/utils/bytesCap.ts`) the step also offers the optional **Max bytes scanned per query** (`BytesInput`, rule mirroring the backend `@Min(1)`) and the **When no bytes estimate is available** select (`REQUIRE_REVIEW` / `REJECT`, #941); neither is ever sent for another engine. **Save and continue** issues `PUT /datasources/{id}` and opens step 5. The step can be saved again after **Back**, so an environment set to *not set* or an emptied bytes cap is sent with its `clear_*` flag (`toEnvironmentUpdate`, `toBytesCapUpdate`), as on the settings page.
5. **Access** (#1443) — who approves queries and who can send them. The step opens only while the configuration has no unsaved edits, because finishing here would drop them. For the same reason, unsaved edits on the connection step close every later step until they are saved.
   - **Review** — `review_plan_id` (Select populated from `GET /review-plans`, read again when the window regains focus). Holders of `REVIEW_PLAN_MANAGE` get a link that opens `/admin/review-plans` in a new tab. While no plan is selected, a warning says what that means: queries wait for approval, only holders of `REVIEW_OVERRIDE` can approve them, and undecided queries time out (`docs/05-backend.md` → "Requests on a datasource with no review plan"). Neither the warning nor an empty grant list blocks finishing.
   - **Who can query it** — the settings page's `PermissionMatrix` and `GrantAccessModal`. Each grant is saved at once, not with the step. When both grant lists have loaded and are empty, a warning says that nobody has access yet; when one fails to load, an error with **Retry** shows instead. Without `DATASOURCE_PERMISSION_MANAGE` the section is a note that names the settings page's **Permissions** tab, and no permissions request is made.

   **Save and finish** `PUT`s only `review_plan_id`, then navigates to `DatasourceSettingsPage` with a success toast.

The page is built on the shared wizard frame (`WizardLayout`, `WizardSteps`, `WizardStep`, `WizardFooter` from `components/layout`, see Conventions → Wizards). **Back** and **Cancel** sit at the left of the footer, the primary action at the right, and completed steps in the indicator are clickable. The database type is fixed once the record exists, so the type step closes behind the first save. The step lives in `?step=` (`hooks/useWizardStep`); wizard state is in memory, so a reload returns to the first step it can still show. **Cancel** confirms when something was typed, and once the datasource exists it says the record is kept. `UnsavedChangesGuard` covers unsaved edits. The step forms are `ConnectionStep.tsx`, `SettingsStep.tsx` (sections **Limits**, **Environment** and **AI**) and `AccessStep.tsx` in `components/datasources/wizard/`. The Access step uses the frame's `full` width, so the grants table has the same room as on the settings page.

**Connection string (#1442).** `ConnectionStringInput` takes a whole string (`postgres://…`, `jdbc:sqlserver://…;user=…`, `mongodb://…`) and fills the form from it.

- **The string stays in the browser.** No endpoint receives the pasted text; the wizard saves only what it filled in. A paste is intercepted (`preventDefault`), so it never becomes the input's value; a typed string is held in component state and dropped on **Apply**. It is never put in the URL, a query cache, a store, a log or a message. The password goes only into the form's `password` field, and the summary (`ConnectionStringOutcome`) holds field and parameter **names**, never values.
- **Parsing** — `utils/connectionString.ts`, pure. The engine comes from the prefix of `jdbc_url_template`, or from small tables of bare schemes and of the JDBC prefixes of engine plugins. The SSL mapping is the inverse of the backend's `DefaultJdbcCoordinatesFactory` and of the engine plugins' connection factories; change them together. A setting with no exact `SslMode`, such as `sslmode=prefer`, leaves the SSL mode alone and is named as not used. `http(s)://` is read only once Elasticsearch or OpenSearch is chosen, and an uploaded driver's own URL only once that driver is chosen. Without a port the scheme's default applies (`couchbases://` 11207, `https://` 443, `http://` 80), otherwise the engine's.
- **Refused, with nothing filled** — `mongodb+srv://`, several hosts, Oracle descriptors and aliases, a SQL Server instance without a port, Databricks and BigQuery strings, and a string whose credentials cannot be separated safely (`CREDENTIAL_NOT_REMOVED`). A password with an unencoded delimiter is either read whole or refused, never split over other fields; `connectionString.test.ts` checks this with random passwords. The one case it cannot detect is `password=a&b=c`, which is also a valid string with the password `a`.
- **Applied in part, with a note** — an Oracle SID (the database stays empty), a path after an Elasticsearch or OpenSearch address, and a MongoDB string that signs in against another database than `admin`, which is the only one the engine plugin uses.
- **Applying** — `resolveConnectionString` in `components/datasources/wizard/connectionStringFill.ts` returns the form values and the outcome. On the type step a match selects the type and opens step 2, unless its driver is `UNAVAILABLE`. On step 2 a string for another engine is refused. Parts the string does not name keep what was typed, but what an **earlier string** filled is cleared, also when another type is picked by hand, so its password or disabled TLS never reaches the next server. Saving the connection removes the summary. Snowflake and Neo4j (every scheme except plain `bolt://`, which clears the field) also get the string itself, without its credentials, in their URL field. An uploaded driver in dynamic mode gets only that URL and the credentials. On Elasticsearch and OpenSearch a string with credentials switches the authentication method to basic.

**Duplicate (#1444).** `/datasources/new?from=<datasource id>` opens the same wizard filled in from `GET /datasources/{id}`. There is no server-side clone: the copy is created by the usual `POST /datasources` from what the form holds, so it cannot be saved without a password or key and no request carries the source's. The later steps save the copied settings with their usual `PUT`s; leaving before that keeps a datasource with default settings.

- **Entry points** — the **Duplicate** button in the settings page header, and the **Copy an existing datasource** select on the type step (`StartFromExisting`; the first 100 datasources, inactive ones marked, hidden when there are none). Changing `from` remounts the wizard, so its guard is `<UnsavedChangesGuard when={dirty} param="from" />`: picking a source after something was typed asks first, and so does the browser's Back from a copy to the empty wizard.
- **Loading** — `DuplicateLoader` fetches the source and the types, then mounts the wizard with both as its starting state. The source is always read again, because a cached row may be outdated or deleted; after that first answer it is kept, so a later refetch cannot take the form away. A `404` (or a `400` for a malformed id), a source whose driver or connector is gone (`findTypeOption` returns `null`; it never falls back to another option), and any other failure (with **Retry**) each show a message with **Start with an empty wizard**, which drops `from`.
- **Copied** — the connection fields, the username included (`fromDatasource`, the inverse of `toCreateInput`), the connection pool size and **Max rows per query**, the environment, AI and bytes-cap settings, the result-cache settings (the wizard has no field for them; they go with the configuration save), and the review plan. The name gets a "(copy)" suffix (`duplicateName` shortens a long name to keep it). The type is the source's, so the type step is closed.
- **Not copied** — passwords, keys and passphrases, read replicas, access grants, reviewers, masking, row security, classification tags, discovery settings, export policies, row limit policies, data budgets, and the routing policies, decision hooks and retention policies bound to the source. `DuplicateNotice` on the connection step says so, before anything is saved, and links to the source's settings.
- **Unsaved from the start** — the connection, configuration and access values count as unsaved edits until each step is saved. So leaving asks for confirmation, and the Access step stays closed until the copied configuration is saved.

The wizard is the only entry point that materializes a datasource; `DatasourceListPage` links to it via an **Add datasource** button.

**Custom drivers + dynamic mode.** The type-selection step groups results into two sections: a
**Bundled drivers** group (the five canonical engines) and a **Custom drivers** group (entries
where `source==="uploaded"` in `GET /datasources/types`). Each uploaded entry shows vendor +
driver class instead of the generic description. Selecting an uploaded entry passes the option
into the connection step, which:

- Sets `custom_driver_id` from `option.custom_driver_id` on submit so the backend resolves the
  per-driver classloader instead of the bundled registry.
- If the entry's `code` is `CUSTOM`, switches the connection form into **dynamic mode**: the
  host / port / database fields are replaced with a single `JDBC URL` textarea bound to
  `jdbc_url_override`. `JdbcUrlPreview` is suppressed (the URL is the URL).
- Every URL-carrying field (the dynamic-mode JDBC URL, the Snowflake URL override, the Neo4j Bolt
  URI, the DynamoDB / BigQuery endpoints, the Databricks warehouse path, and the settings page's
  replica URLs) carries
  `noUrlCredentialsRule` from `src/utils/jdbcUrlCredentials.ts`, the client mirror of the backend's
  credential detector (#1520). A replica URL equal to the value it was loaded with — the server's
  `<redacted>` form of a stored URL — passes, because the server keeps the stored value on that echo.
- Under the dynamic-mode JDBC URL, **Move to the credential fields** (`movableCredentials` in
  `src/utils/connectionString.ts`) takes a typed username and password out of the URL. It is offered
  only when the URL holds a password and moving it leaves no other secret behind.

When no uploaded drivers exist, the Custom drivers group renders a single help row with a deep
link to `/admin/drivers` so admins can upload one without abandoning the wizard. The selector
exposes a stable `optionKey(option)` helper so two uploaded drivers with the same target
`db_type` stay independently selectable.

### CustomDriversPage *(ADMIN — `/admin/drivers`)*

Lazy-loaded admin page listing the organization's uploaded JDBC drivers. Implemented in
`src/pages/admin/drivers/CustomDriversPage.tsx` with the upload flow in
`CustomDriverUploadModal.tsx`. Data source: `GET /datasources/drivers` via TanStack Query (key
`customDriverKeys.lists()`).

The table shows vendor, target `db_type`, fully-qualified driver class, JAR filename and size,
truncated SHA-256 (with copy button), uploader, and upload timestamp. The row action is a
single delete button gated by a `Popconfirm`; 409 `CUSTOM_DRIVER_IN_USE` errors surface via
`customDriverErrorMessage` with a count of referencing datasources.

The upload modal collects the JAR through Ant Design's `Upload.Dragger` (`.jar` extension and
50 MB size enforced client-side as a first line of defence), plus vendor name, target
`db_type` (including a "Custom / Dynamic JDBC" option), fully-qualified driver class, and the
admin-computed SHA-256. Form-level Bean-Validation mirrors the backend regexes:
`^[A-Za-z_$][A-Za-z0-9_$]*(\.[A-Za-z_$][A-Za-z0-9_$]*)+$` for the driver class and
`^[a-fA-F0-9]{64}$` for the SHA-256. On success the modal invalidates both
`customDriverKeys.lists()` and `['datasources', 'types']` so the wizard picks up the new entry
immediately.

**Logo asset licensing.** All five database type icons (`postgresql.svg`, `mysql.svg`, `mariadb.svg`, `oracle.svg`, `mssql.svg`) are sourced verbatim from [Devicon](https://devicon.dev/) pinned to release [v2.17.0](https://github.com/devicons/devicon/releases/tag/v2.17.0) and redistributed under the MIT licence. The licence text and attribution preamble live in `frontend/public/db-icons/LICENSE` — keep them next to the SVGs and update the preamble when the pinned tag is bumped. `generic.svg` is original AccessFlow artwork and remains as the fallback for any future `DbType` added before its icon has been vendored.

### DatasourceSettingsPage *(ADMIN)*

- **Duplicate** in the page header opens the create wizard filled in from this datasource (`/datasources/new?from={id}`; see DatasourceCreateWizardPage → Duplicate)
- **Navigation** — the fifteen tabs are a grouped vertical list beside the content (`GroupedTabs` from `components/layout`), not a single tab strip: **General** (Configuration, Schema, ER diagram, Activity), **Access** (Permissions, Reviewers, Effective access), **Data protection** (Masking, Row security, Classification, Discovery, Change ledger) and **Limits and exports** (Row limits, Data budgets, Exports). Every tab stays visible and keeps `role="tab"` and its `?tab=` key; arrow keys, Home and End move across groups. Below 900px the list becomes a horizontally scrolling strip that scrolls the active tab into view
- Connection config form with live test button (`POST /datasources/{id}/test`). A success is a toast; a failure stays under the page header as a closable `ConnectionFailureAlert` until it is closed, the configuration is saved or the next test runs. The replica tester uses the same component inline, beside its own button and without a close control
- **Bytes-scanned cap** (#941) — on BigQuery, Snowflake and Databricks only (`supportsBytesCap`), the limits section adds **Max bytes scanned per query** (`BytesInput`, optional, `@Min(1)` parity) and **When no bytes estimate is available** (`REQUIRE_REVIEW` / `REJECT`). Emptying a stored cap sends `clear_max_bytes_scanned_per_query: true` (`toBytesCapUpdate`), since a null cap means "unchanged" to the API
- **Schema** tab (AF-443) — a searchable, hierarchical object tree (`components/datasources/SchemaObjectTree.tsx`) over the introspected schema: schemas → tables → columns, with a single filter that matches across **all three levels** (a column-name query surfaces its table and schema). The pure filter logic lives in `src/utils/schemaFilter.ts` (`filterSchema`). Each table row has a **"Preview data"** action that opens `components/datasources/SampleDataDrawer.tsx` → `SampleDataPreview.tsx`, a read-only AntD `Table` of a bounded, **RLS- and masking-aware** sample fetched via `useTableSample` (`GET /datasources/{id}/sample-rows`). Masked columns are badged with a lock icon and only ever render the masked value; a banner notes that row-level security and masking are applied, and the footer shows the row count / cap. The same `SchemaObjectTree` + `SampleDataDrawer` power the editor sidebar (`components/editor/SchemaTree.tsx`), so the cross-hierarchy search and sample preview are available while writing queries too.
- **ER diagram** tab (`components/datasources/ErDiagramTab.tsx` → `ErDiagram.tsx`) — renders the introspected schema as a `@xyflow/react` graph, one node per table (showing columns + PK markers) and one edge per foreign key (label `from → to`). Auto-layout via `dagre` (LR rank direction); read-only — `nodesDraggable={false}`. Clicking a node highlights all edges touching it (others fade to opacity 0.18); clicking it again, or the canvas background, clears the selection. The table name is a `<button aria-pressed>`, so Tab walks the tables, centring each one, and Enter or Space selects it (#1513). Loading state is a same-size `Skeleton.Node` to avoid CLS; databases without FKs (denormalized warehouses, custom drivers without `getImportedKeys`) render an `EmptyState`. The CSS in `src/styles/globals.css` already honours `prefers-reduced-motion` for all transitions.
- `PermissionMatrix` — table of all users × (can_read, can_write, can_ddl, can_break_glass, row_limit, allowed_schemas, restricted columns count, denied columns count, denied tables count, denied shapes count, expires_at). Restricted columns render as `"N columns"` with a hover tooltip listing the fully-qualified names; `"—"` when none. The break-glass column uses the shared `PermCell` check/dash renderer (colour + icon, never colour alone).
- `GrantAccessModal` includes a `can_break_glass` switch (after the read/write/DDL trio, default off, AF-385) and a `restricted_columns` multi-select populated from the datasource's introspected schema (`flattenSchemaToColumns` in `src/utils/schemaColumns.ts`). The break-glass help text explains it is an **additional** emergency capability that bypasses review but still requires the underlying read/write/DDL capability at submission time; the existing "at least one of read/write/DDL" rule is preserved and is **not** satisfied by break-glass alone. The restricted-columns help text explains that values are masked in results and the AI reviewer is informed but does not auto-reject. A `denied_columns` multi-select (#935), fed by the same column options, is shown only for the JSqlParser engines (`supportsDeniedColumns` in `src/utils/deniedColumns.ts`, which reuses `SQL_REVIEW_DB_TYPES`). Its `Form.Item` validator mirrors the backend `@Pattern`/`@Size`: each entry must be `table.column` or `schema.table.column`, at most 200 entries. Both the user and the group permission tables gain a "Denied columns" column: a red "N columns" tag with the columns in a tooltip, or "—". Two `mode="tags"` selects, **Denied schemas** and **Denied tables** (#939), follow; their options come from the introspected schema, and table options are schema-qualified (`schema.table`, narrowed to the selected allowed schemas when any are chosen) because a bare name would deny that table in every schema. Free-typed entries are accepted. Validators in `src/utils/deniedTables.ts` mirror the backend `@Size`/`@NotBlank` (at most 50 schemas and 200 tables, no blank entry). Both permission tables render a "Denied tables" column: a red count tag whose tooltip lists the denied schemas as `schema.*` and then the denied tables (`deniedTableEntries`), or "—". A **Denied query shapes** multi-select (#940) follows, offering the eight `QueryShape` values labelled through `queryShapeLabel` (`enums.query_shape.*`); like denied columns it is shown only for the JSqlParser engines (`supportsDeniedShapes` in `src/utils/deniedShapes.ts`), and its `Form.Item` rule mirrors the backend `@Size(max = 8)`. An empty selection is sent as `null`. Both permission tables render a "Denied shapes" column: a red "N shapes" tag whose tooltip lists the labelled shapes, or "—". On a BigQuery, Snowflake or Databricks datasource (`supportsBytesCap`) the modal also offers a **Bytes-scanned cap** (`bytes_scanned_limit_override`, `BytesInput`, rule mirroring `@Min(1)`, #941), and both permission tables gain a "Bytes cap" column; neither appears for another engine, where the backend would answer 422 `BYTES_SCANNED_CAP_NOT_SUPPORTED`. Permissions are create-only (revoke + re-grant); there is no edit flow.
- **Reviewers** tab (`components/datasources/ReviewersTab.tsx`, AF-353) — labelled "Reviewers · N", between *Permissions* and *Effective access*. Both this tab and *Effective access* are shown only with `DATASOURCE_PERMISSION_MANAGE`, the permission the endpoints require. A table of the assigned users and groups (name, type, date added); a group links to its page when the viewer has `GROUP_MANAGE`. **Add reviewer** opens a modal with a *User* / *Group* switch and one `Select`, which leaves out inactive users and anyone already assigned. An assignment cannot be edited, only added or removed. The tab says what an assignment does: for a single query it narrows the review plan's approvers and never adds one, while in a grouped request the reviewers assigned to a member datasource that has a plan can approve in addition to them (`GroupReviewPlanResolver`). It also says that assignments decide who handles the datasource's attestation items and limit its access and erasure requests. On a datasource with no review plan (`hasReviewPlan`), where assignments leave query review alone, an info alert says so and the plan-based texts are replaced. Removing the last assignment gets its own confirmation text, because every approver in the plan can then review again. A list that fails to load shows `LoadError`, never the empty state, which would claim that nobody is assigned. Calls go through `src/api/datasourceReviewers.ts` (`datasourceReviewerKeys`); both mutations also invalidate `reviewKeys.all`, since the caller's own review queue may change.
- **Masking** tab (`components/datasources/MaskingTab.tsx`, AF-381) — a table of dynamic data masking policies (column, strategy, reveal-to summary, enabled) with a create/edit modal. The modal picks a column via an `AutoComplete` from the introspected schema, a strategy `Select` driven by `enumOptions(MASKING_STRATEGIES, maskingStrategyLabel, t)`, the strategy's parameter inputs rendered by the shared `components/masking/MaskingStrategyParamsFields.tsx` (#944 — `visible_suffix` / `visible_prefix`, the `CONSTANT` replacement, the `REGEX_REPLACE` pattern + template, `NUMERIC_BUCKET` size-or-boundaries, the `DATE_GENERALIZE` precision; `src/utils/maskingStrategyParams.ts` maps form values to the wire `strategy_params` and back, sending only the keys the strategy accepts), and reveal-to multi-selects for roles (`enumOptions`), groups, and users. A **live preview** (`components/masking/MaskingPreviewPanel.tsx`, shared with the API-connector masking modal) renders the masked output of an editable sample value through `src/utils/maskingPreview.ts` (a pure client-side mirror of the backend `ColumnMasker` strategies and their fail-closed fallbacks; `HASH` shows an illustrative fixed digest since the real SHA-256 is computed server-side, `REGEX_REPLACE` runs on the browser engine and only for samples of ≤ 20 characters because that engine cannot be interrupted, `NULLIFY` shows `NULL`). CRUD calls `src/api/maskingPolicies.ts`; validation parity matches the backend DTO and `MaskingStrategyParamsValidator` (required column ≤ 512 chars, required strategy, visible lengths 1–256, replacement ≤ 256 and required for `CONSTANT`, pattern required ≤ 512, positive bucket size or 1–50 ascending boundaries, required precision); regex syntax and empty-match checks are left to the server, whose Java engine is authoritative.
- **Row security** tab (`components/datasources/RowSecurityTab.tsx`, AF-380) — a table of row-level security policies (table, `column operator value` predicate, applies-to summary, enabled) with a create/edit modal. The structured form picks a table and column via `AutoComplete`s from the introspected schema, an operator `Select` (`enumOptions(ROW_SECURITY_OPERATORS, rowSecurityOperatorLabel, t)`), a value-source `Select` (`VARIABLE` | `LITERAL`), and a value field that switches to a `:user.*` variable `AutoComplete` (offering the `:user.id` / `:user.email` / `:user.role` / `:user.groups` built-ins) when the source is `VARIABLE`. Applies-to multi-selects target roles, groups, and users (empty = everyone). CRUD calls `src/api/rowSecurityPolicies.ts`; validation parity matches the backend DTO (required table/column/value ≤ 512 chars, required operator, required value source).
- **Row limits** tab (`components/datasources/RowLimitTab.tsx`, #934) — a table of per-table row-limit policies (`schema.table`, max rows, applies-to summary, enabled) with a create/edit modal. The modal picks an optional schema and a table through `AutoComplete`s fed by the introspected schema (the table list narrows to the chosen schema; an empty schema means "any schema"), a `max_rows` `InputNumber` (1–1,000,000) and applies-to multi-selects for roles, groups and users (empty = everyone, admins included). CRUD calls `src/api/rowLimitPolicies.ts`; validation parity matches the backend DTO (required table ≤ 255 chars, optional schema ≤ 255 chars, required `max_rows` 1–1,000,000).
- **Data budgets** tab (`components/datasources/DataBudgetTab.tsx`, #942) — labelled "Data budgets · N", right after *Row limits*. A table of per-user data-volume budgets (name, limits, window, breach action, applies-to summary, enabled) with a create/edit modal: `name` (required, ≤ 120), a row limit (`InputNumber`, ≥ 1) and a result-size limit (the shared `components/common/BytesInput.tsx`, ≥ 1 byte) with a form-level rule that at least one is set, a rolling window entered as an amount plus an hours/days unit (`splitWindow` / `joinWindow` in `src/utils/dataBudget.ts`, 60–44,640 minutes), a breach-action `Select` (`REQUIRE_REVIEW` / `REJECT`), an optional warning threshold (1–99 %), and applies-to multi-selects for roles, groups and users (empty = every user of the datasource). CRUD calls `src/api/dataBudgets.ts` (`dataBudgetKeys`); validation parity matches the backend `DataBudgetRequest` bounds (`DATA_BUDGET_*` constants in `src/utils/dataBudget.ts`).
- **Exports** tab (`components/datasources/ExportPolicyTab.tsx`, #626) — a table of result-export governance policies (mode, details — row cap / deny classifications, applies-to summary, enabled) with a create/edit modal. The modal picks a mode `Select` (`enumOptions(EXPORT_POLICY_MODES, exportPolicyModeLabel, t)`), a conditional `row_cap` field shown only for `ROW_CAP` (1–1,000,000), a conditional deny-classifications multi-select shown only for `DENY_CLASSIFIED` (empty = any classification), and applies-to multi-selects for roles, groups, and users (empty = everyone, no admin bypass). A **live watermark preview** renders the exact header/footer stamp through `src/utils/watermarkPreview.ts` (a pure client-side mirror of the backend `ResultExportWatermark` templates) for the `WATERMARK`/`ROW_CAP` modes. CRUD calls `src/api/exportPolicies.ts`; validation parity matches the backend DTO (required mode, `row_cap` 1–1,000,000).
- **Discovery** tab (`components/datasources/DiscoveryTab.tsx`, AF-623) — the sensitive-data discovery worklist. A settings card edits the per-datasource config (`GET`/`PUT /datasources/{id}/discovery/config`: enable switch, sample size 10–1000, interval 1–720 h, AI-pass toggle — validation parity with the backend DTO) with a **Scan now** button (`POST …/discovery/scan`, 202) and the last-scan time / error. Below, a paginated findings table (`GET …/discovery/findings`, status `Segmented` filter defaulting to `PENDING`, including the AF-659 `Stale` segment whose tag carries a hover hint explaining why the proposal aged out) shows column, proposed classification, detector (AI rationale as tooltip), confidence with match ratio, redacted sample, and status. `STALE` rows stay selectable alongside `PENDING` ones, since bulk-dismissing aged proposals is the point of retiring them. Row selection surfaces a sticky bulk bar (the `AttestationWorklistPage` pattern) whose **Confirm/Dismiss selected** call `POST …/discovery/findings/bulk-decision` with partial-success handling — failed rows stay selected with a per-row status tag. Confirming invalidates the classification + masking query keys so the sibling tabs refresh (the tag + derived policy appear there). API module `src/api/discovery.ts` (`discoveryKeys`); the tab badge on `DatasourceSettingsPage` shows the PENDING-findings count.
- **Change ledger** tab (`components/datasources/ChangeLedgerTab.tsx`, #1656) — shown to `RETENTION_POLICY_MANAGE` holders. The page around it needs `DATASOURCE_MANAGE`, as for every tab, so using the tab takes both permissions; the API takes only the first. `GET`/`PUT /datasources/{id}/change-ledger` through `src/api/changeLedger.ts` (`changeLedgerKeys`). Two switches (record changed values, refuse changes that cannot be recorded) and two numbers with the server's bounds (row limit 1–100,000, retention 1–3,650 days). Turning recording on or off asks first. A `409` shows the server's message, then replaces the form with the version saved by the other administrator and says so. If that reload fails (#1688), the form keeps what was typed, still unsaved, with `LoadError` above it; its **Retry** repeats the reload. An engine the ledger does not support gets a note and nothing else. Below the form, also while recording is off, `ChangeLedgerPurgeSection` (#1680, *Delete recorded values early*) purges recorded values: table multi-select filled from `GET …/change-ledger/recorded-values`, a range of whole days, a query ID and a required reason (≤ 500, parity with `PurgeRecordedValuesRequest`), with a live count of what matches. The button is off while nothing matches. Pressing it counts again for exactly the filter that will be sent, then a confirmation names every filter and that count. What a date field shows must be what is sent: a typed date goes into the form as it is typed (AntD applies it later, and not always), and submitting is refused while a field shows anything else. The form is a `div` (`component="div"`), so that Enter in a date field only confirms the date. On success it drops the cached row pages (`changeLedgerKeys.allChanges`), which the query page keeps for an hour
- Review plan assignment and row limit configuration
- **Environment** select (#865, also on the wizard's configuration step) — optional `DEVELOPMENT` / `TEST` / `STAGING` / `PRODUCTION` with an explicit "Not set (organization default rules)" first option (`utils/datasourceEnvironment.ts`; AntD `Select` cannot hold `null` as a real option). It picks which SQL review ruleset applies to the datasource's queries. Because the API treats an omitted/null `environment` as "unchanged", saving "not set" sends `environment: null, clear_environment: true`, in the wizard too. The backend has no Bean Validation on the enum, so the form carries no rule.

### AuditLogPage *(ADMIN)*

- Filterable table of all audit events, newest first; the **When** header switches to oldest first
- Filters, sort and page live in the URL (#1506, see [List state](#list-state-and-column-chooser-1506)): `action`, `resource_type`, `actor_id`, `on_behalf_of_user_id`, `application_name`, `resource_id`, `from`, `to`, `sort`, `page`. Text that is not a UUID in one of the id filters is flagged on the input and not applied
- The column chooser hides any column except **When**
- `SavedViewsPicker` saves the filters, sort and hidden columns under a name (#1507, see [Saved views](#saved-views-1507)). A link such as `?actor_id=…` wins over the default view
- Row click opens a drawer with full metadata JSON
- The action and resource type filters offer every value of the backend's `AuditAction` and `AuditResourceType`, in alphabetical order, from `utils/auditCatalog.ts`. `auditCatalog.test.ts` reads the two Java enums and fails when a list differs, and CI runs the frontend job when either enum changes, so add a new value to both sides. A link with a value that is not listed opens unfiltered
- **Verify chain** button in the page header calls `GET /api/v1/admin/audit-log/verify` and renders an inline dismissible alert with the outcome (`Chain valid` + rows-checked count on success; `Chain invalid` with `first_bad_row_id` / `first_bad_reason` when tampering is detected)

### AuditorDashboardPage *(AUDITOR or ADMIN)* — AF-459

The compliance-reporting dashboard at `/admin/auditor` (lazy-loaded). A `Segmented` control switches between the **Classified data access**, **Regulatory audit trail** and **Deployment metrics (DORA)** (#986) reports; an AntD `RangePicker` sets the period (defaults to the last 90 days). Data is fetched with TanStack Query (`api/compliance.ts`, key `complianceKeys.report(type, params)`); results render in a `Table` with a `Skeleton` while loading and an `EmptyState` when no rows match. The regulatory audit trail has an **Effective SQL** column (#937) beside **SQL**, showing `—` when no rewrite occurred. The deployment-metrics table has one row per pipeline × environment (deployments, lead time / time to restore / approval latency as compact `p50 / p95` durations, change failure and timeout rates as percentages, open incidents, break-glass count), `—` for a missing sample; `api/compliance.ts`'s `fetchComplianceReport` dispatches by an exhaustive `switch` and sends no `datasourceId` for it. Two header buttons export the current report as a **signed PDF** or **CSV** (`exportComplianceReport`) — the download is triggered from the response blob, and the returned signature / SHA-256 are surfaced via a success toast (with a truncation warning when the row cap was hit).

### Over-provisioned access (#625)

`/admin/over-provisioned-access` (lazy, `ACCESS_USAGE_REPORT_VIEW` — ADMIN and AUDITOR) lists every
standing grant with the usage evidence folded out of the audit log, worst first. Server-side paging
and filters (resource kind, a multi-select of recommendations, user id) on the `AuditLogPage` shell;
`api/grantUsage.ts` with `grantUsageKeys.report(filters)`; the CSV export reuses the same filters
object minus page/size and warns on the `X-AccessFlow-Export-Truncated` header.

The nullable figures carry meaning and must never be coerced for display: a null
`granted_target_count` means the grant is **unrestricted** (no allow-list to under-use, so it is
never `OVER_SCOPED`), and a null `days_since_last_use` means **never used** — rendering it as "0
days ago" would say the opposite. `INSUFFICIENT_DATA` shares that null timestamp but means only
"too new to judge", so it renders muted as "Not enough history yet" rather than critical-red.

The same evidence appears on `AttestationWorklistPage` and `CampaignDetailPage` through
`components/attestation/AttestationUsageCell.tsx`, which additionally distinguishes *no usage data*
(the grant was not summarised when the campaign opened) from *never used* — a missing measurement
must not read as an argument for revoking. `AttestationCapabilities` was extracted from the two
pages at the same time, and the worklist gained server-side paging (it previously rendered a fixed
50-row slab, which would have silently truncated the new staleness-first ordering); changing page
clears the bulk selection so a decision can never apply to rows that scrolled out of view.

### Privileged access (#968)

`/admin/privileged-access` (lazy, `DATASOURCE_PERMISSION_MANAGE` **or** `ACCESS_USAGE_REPORT_VIEW`
— the `AuthGuard` array form is any-of, as is the sidebar's `permissions`) is the org-wide
counterpart of the over-provisioned report: every identity that can reach data *without* a
permission row — `QUERY_ADMIN` holders and break-glass grantees — one row each. `api/privilegedAccess.ts`
with `privilegedAccessKeys.report(filters)`; server-side paging and two filters (bypass kind, user
id) on the same shell as the over-provisioned page. Columns: identity, role (name plus a *System
role* / *Custom role* line), one `Pill` per bypass kind (`standingBypassKindColor` — `QUERY_ADMIN`
critical, `BREAK_GLASS` high), the break-glass datasources (each with *Direct grant* or *via
<group>* and its expiry or *never expires*), and two evidence cells — queries submitted and
break-glass runs, each a count with when it last happened. A null `last_*_at` renders as **Never**,
never as a date, and an empty grant list as a dash. The subtitle states the advisory posture; there
is no action on the page. `AuditLogPage`'s filter list gained `PRIVILEGED_ACCESS_REPORT_VIEWED`.

### Access simulation and decision traces (#1066)

`/admin/access-simulations` (lazy, `DATASOURCE_PERMISSION_MANAGE` **or** `ACCESS_USAGE_REPORT_VIEW`)
is the UI over the four read-only endpoints of #859 and #967. `AccessSimulationPage` has two tabs,
filtered by permission: **Query trace** (`DATASOURCE_PERMISSION_MANAGE` — the endpoint's own gate)
and **Who has access** (either permission, so an auditor lands on the reverse index alone).

- **One renderer, three call sites.** `components/policies/DecisionTraceView.tsx` renders the shared
  `{ resulting_status?, steps[], caveats[] }` envelope for all three kinds. The step enums stay
  separate in `types/api.ts` (`QueryDecisionStepKind` — 12 values, `ApiDecisionStepKind`,
  `DeploymentDecisionStepKind`) and each call site passes its own label function
  (`queryDecisionStepLabel` / `apiDecisionStepLabel` / `deploymentDecisionStepLabel`). Every step is
  rendered, a `SKIP` included (dashed border, *Skipped* pill, the reason line). Outcome colours come
  from `decisionStepOutcomeColor`; an absent `resulting_status` reads *Refused — no request would be
  created*.
- **Details formatting is pure.** `components/policies/decisionTraceDetails.ts` turns a step's
  `details` map into labelled rows in the backend's insertion order. Known keys have a label under
  `decisionTrace.detail.*`, and an unknown key is humanised rather than dropped. The `reason` of the
  `CHANGE_LEDGER` step (#1683) reads like the reason on the *Changed data* card. Lists render one
  line each: contributing grants (*Direct grant* / *via group X* plus expiry), reviewers and plan
  approvers.
- **Routing policies render as a table.** The `ROUTING_POLICIES` step renders its `policies[]` as a
  table via `RoutingPoliciesTraceTable`, with columns priority, name, action, required approvals,
  matched and decisive. The decisive row is highlighted, so a near-miss is visible. The backend
  omits the list on refusal paths and when the assumed AI outcome is `FAILED`; the UI then says
  *Policy list not evaluated on this path* rather than showing an empty table.
- **Read-only by construction.** Simulations are POSTs run through `useMutation`, with no
  query-key factory (`api/accessSimulations.ts`, `api/apiCallSimulations.ts`,
  `api/deploymentSimulations.ts`). The primary button says *Trace* / *Simulate*, and a success
  raises no toast. Failures render `apiErrorMessage` in an `EmptyState`.
- **Risk pair.** The query form enforces the risk pair client-side: `risk_level` and `risk_score`
  are each required once the other is set. The backend accepts a level alone, scores it -1 and
  silently skips every risk policy.
- **Reverse index.** `components/access/EffectiveAccessPanel.tsx` takes a datasource, a table
  (`AutoComplete` fed by the datasource schema; free text allowed) and a capability (a `Select`),
  and reads `effectiveAccessKeys.list(filters)` with server paging. Its columns:
  - identity
  - granted
  - table scope
  - sources — kind, group, allow-list entry, expiry
  - the `QUERY_ADMIN` bypass (derived from a `QUERY_ADMIN_BYPASS` source)
  - **can break glass**, a column of its own — "can write anyway" is not "can write"
  - effective expiry
- **Settings-page tabs.** The same renderer backs a **Simulate** tab on
  `ApiConnectorSettingsPage` (after *Routing policies*, which follows *Classification*; `ApiConnectorSimulateTab` — user, operation or
  free verb, AI outcome, risk level) and on `DeploymentPipelineSettingsPage` (`?tab=simulate`,
  before *CI setup*; `PipelineSimulateTab` — environment, user, version, AI outcome, risk level,
  optional `scheduled_for` and the hypothetical instant `at`). The deployment tab puts the
  top-level `releasable` verdict in a banner above the trace, because it is the same function the
  CI gate blocks on.
- **Simulated-user picker.** `SimulationUserSelect` offers active users *and* service accounts: an
  agent's request is traced exactly like a person's.
- **Pasted ids.** Both pickers accept a pasted id, and the pure `typedIdOption.ts` turns a whole
  UUID typed into the search box into an option. The lists they read are scoped to the caller:
  `GET /admin/users` needs `USER_MANAGE`, so the user list is skipped without it, and
  `GET /datasources` returns only the caller's own datasources unless they hold `QUERY_ADMIN` or
  `DATASOURCE_MANAGE`. The seeded `AUDITOR` holds neither. When the datasource list is scoped, the
  field says so (`access.simulation.datasource_scoped_hint`), so an auditor on the reverse index
  is never stuck with an empty dropdown.
- **Effective-permission explorer (#946).** `components/access/EffectivePermissionExplorer.tsx`
  reads `GET /admin/effective-access/users/{userId}/datasources/{datasourceId}` through
  `effectiveAccessKeys.explanation(userId, datasourceId)` (`getEffectivePermission`). It takes a fixed
  `userId` *or* `datasourceId` and picks the other side with `SimulationUserSelect` /
  `SimulationDatasourceSelect`. It renders, read-only: a **row-cap card** (the number, the
  `rowCapSourceLabel` tag, the grant or group that set it, a clamped note when the configured override
  exceeds the cap, every contributing override when they differ, and the datasource/global bounds);
  capabilities with source tags (*Direct grant* / *Group: X* plus expiry); scopes and deny-lists;
  masked and revealed columns; row-security predicates rendered as SQL-like text by the pure
  `components/access/effectivePermission.ts` (`region = 'EU'`, `tenant_id IN ('a', 'b')`) with their
  value source and targeting reasons; the lifecycle retention masks and soft-delete filters that apply to
  everyone; table row limits; and the contributing grants, with a caveat that a data budget can cut a
  result shorter at run time. Nothing is merged or clamped client-side. `AuditLogPage`'s filter list
  gained `EFFECTIVE_PERMISSION_VIEWED`. Mounted in two places, both gated on `DATASOURCE_PERMISSION_MANAGE`: an
  **Effective access** tab on `DatasourceSettingsPage`, and an **Effective access** row action on
  `users/UsersTab` opening `components/admin/UserEffectiveAccessDrawer.tsx` (there is no user detail page).
- **Enum values in details.** Enum-valued detail keys (`query_type`, `action`, `status`,
  `risk_level`, `row_cap_source`) go through `enumLabels`. Each contributing grant line also names
  its row limit when it sets one (#946). Masking entries (the MASKING step's `policies`, the API
  step's `masks`) render as *field → strategy*. Only the routing step omits its `policies` key from
  the generic rows.

Home routing is permission-driven since AF-522: `homePathForUser` (`utils/homePath.ts`) sends an auditor-shaped user (holds `COMPLIANCE_REPORT_VIEW`, lacks `QUERY_SUBMIT_SELECT`) to `/admin/auditor`; everyone else lands on `/dashboard` (AF-498). `AuthGuard` does not redirect there: a page the user's role does not include shows [the no-access screen](#unknown-pages-no-access-and-missing-items-1510).

### SettingsHubPage *(any authenticated user)* — #1465

`/admin` (`pages/admin/hub/SettingsHubPage.tsx`, lazy-loaded): every configuration page the user may
open, as cards. It has no route guard of its own and **grants nothing** — every card links to a route
that keeps its own `AuthGuard`.

- **Derived, never listed.** The cards are `hubGroups(visibleNavGroups(buildNavGroups(t), user, switchedOffWork))`:
  the sidebar's own tree minus the `general` and `workflow` groups, so permission and
  governance-domain filtering are exactly the sidebar's, and a new group joins the hub by itself.
- **Descriptions** live in `HUB_DESCRIPTION_KEYS` (`pages/admin/hub/settingsHub.ts`), keyed by nav
  item id, and not in the `GROUPS` literal, which the help-corpus generator parses as data. **A new
  sidebar entry in a covered group needs a line there** plus `admin.hub.descriptions.*` in all eight
  locales; `settingsHub.test.ts` fails without it.
- **Status pills** come from `GET /admin/configuration-checkup` through
  `hooks/useConfigurationCheckup.ts` (`configurationCheckupKeys.current()`, `staleTime` 60 s). The
  query is disabled without `SETUP_PROGRESS_VIEW`, so nobody else sends the request. `AREA_NAV_ID`
  maps a checkup area to its card; `cardStatus` shows *Needs attention* for a `FAILED` critical or
  warning check, otherwise the area's `configured` flag, and no pill where the checkup reports no
  area (most cards, and an area whose reporter failed). A check that ended in `ERROR` changes
  nothing by itself, so a reported area keeps its state. The cards render at once; only the pills
  wait. Opening the page always asks again (`refetchOnMount: 'always'`) and shows the previous
  answer meanwhile, so an admin returning from the page they just fixed sees the new state. A failed request keeps the cards and shows `LoadError` above them.
- **Checkup strip** (#1466): above the cards, the counts of the same answer (`CheckupCounts`) and a link
  to `/admin/checkup`. It is hidden while there is no finding and every check ran.
- **Search** (`filterHub`) matches label, description, group and sub-section label; a heading match
  keeps everything under it.

### ConfigurationCheckupPage *(SETUP_PROGRESS_VIEW)* — #1466

`/admin/checkup` (`pages/admin/checkup/ConfigurationCheckupPage.tsx`, lazy-loaded; **System** group,
*Configuration checkup*): every check of `GET /admin/configuration-checkup`, what a problem means, and
where to fix it. It has three sections: the failed checks, most severe first, one card each; the checks that
ended in `ERROR`, about which nothing is known; and the passed checks, folded.

- **Texts** live under `admin.checkup.*`. `CHECK_TEXT` in the pure `configurationCheckup.ts` is a
  `Record` over `ConfigurationCheckCode`, so a new backend check is a type error until it has a title
  and an explanation; `FIX` in the same file does the same for its fix. A code the app does not know,
  which a cached app can meet during an upgrade, shows as is.
- **One explanation per check, one line per finding.** `findingDetail` builds that line from the
  finding's `args`. The server lists at most 25 findings per check; the rest are counted from
  `finding_count`.
- **Fix links.** `fixTarget` returns the settings of the affected datasource (one link per finding), a
  page (one link per card), the release notes (a new tab), or nothing for the two demo keys, which are
  environment variables. An internal link is shown only when `activeNavEntry` finds its page in the
  user's own menu, so a reader without the permission sees the problem but no link to a page they cannot open.
- **Counts are findings**, taken from the response's `summary`, plus the number of `ERROR` checks.
  `summarise` is `clear` only when there is no finding **and** every check ran; only then does a
  surface say *No problems found*.
- **Run again** invalidates `configurationCheckupKeys.all`. A failed run keeps the last result and shows
  `LoadError` above it.

The page and the settings hub ask again every time they open. The dashboard widget passes
`useConfigurationCheckup({ reuseRecent: true })` and accepts an answer up to 60 s old, because every
visit to the dashboard would otherwise run all checks on the server.

### DashboardPage *(any authenticated user)* — AF-498

The personalized home at `/dashboard` (lazy-loaded; nav entry in the unlabelled group at the very top
of the sidebar, above **Workflow**; the
default post-login landing for non-auditor roles). A user with first steps left to take sees the
[welcome card](#gettingstartedcard-componentsonboardinggettingstartedcardtsx-1470) above the tiles and widgets, until they dismiss it.
In the same place, and never together with it, [what's new](#whats-new-1473) shows after an upgrade until it is read. The header shows **clickable** headline stat tiles
(`StatTile` — whole surface navigates to the matching list page: pending approvals → `/reviews`, open
queries → `/queries`, anomalies → `/admin/anomalies`, API requests → `/api-requests`, API approvals →
`/reviews?tab=api`, open deployments → `/deployments`, deployment approvals → `/reviews?tab=deployments`;
the suggestions tile scrolls to and expands the suggestions widget since no dedicated
page exists). The tiles sit on the same 12-track grid as the widgets, ordered by intent — what is
waiting on the viewer first (the three approval queues and anomalies, accent-marked while non-zero),
then the viewer's own activity — and `tileSpans` (`utils/dashboardLayout.ts`) shares them evenly
between as few rows as fit (8 → 4 + 4, 7 → 4 + 3, 5 → 3 + 2), so a role that sees fewer tiles never
gets an orphan or an empty cell. Every tile has the same three rows: icon + label (+ `DeltaBadge`),
the value (+ a **Bklit sparkline** on the open-queries / open-API-requests tiles, second-half vs
first-half of the trends window, sharing the trends query cache), and a footer — a one-line hint, or
on the open-queries tile `StatusBreakdown`, a proportional per-status bar of the summary's
`status_counts` with a legend for the largest three.

**`@ant-design/charts`.** These charts do not follow the app theme: pass `theme={useChartTheme()}`
(`src/hooks/useChartTheme.ts`) to every one, or its labels are unreadable in dark mode. A `Bar` is a
transposed `Column`, so `xField` is the category and `yField` the value.

**Bklit charts (vendored).** The dashboard's charts are Bklit UI components vendored via the shadcn
registry into `src/components/charts/` (see the CLAUDE.md tech-stack rows for the Tailwind scoping and
the `@visx` alpha-pin exception): app code imports them only through the
`src/components/charts/index.ts` barrel; theming is a pure CSS-variable bridge
(`src/styles/bklit.css`) mapping the app tokens onto Bklit's `--chart-*` variables, so light/dark
follows `[data-theme]` with no JS. Data shaping (sparse day buckets → dense Date-keyed rows, daily
totals, half-window deltas, weekly heatmap columns) lives in `src/utils/trendSeries.ts`; unit tests
stub the barrel via `components/dashboard/chartsTestMocks.tsx` because jsdom cannot lay out
visx/motion SVG. Below, widgets live on a **12-track grid** (`.af-dashboard-grid`,
`pages/dashboard/dashboard.css`). Each widget has one of four widths — `third` (4 tracks), `half`
(6), `wide` (8) or `full` (12); defaults in `DEFAULT_WIDGET_SIZE`, stepped per widget by the resize
button in the card header — and the rows are **packed in JS, not CSS**: `packWidgetRows` walks the
visible widgets in order and widens the last widget of any row that came up short, so hiding a
widget, a role or governance domain that lacks one, or any mix of widths never leaves a hole. Every
expanded card has the same body height (`--af-widget-body-h`; lists pin their **View all** link to
the bottom, charts fill the body instead of keeping an aspect ratio), so the cards of a row always
line up. `useDashboardTier` re-packs for narrower viewports: two columns at ≤ 1180 px (`third` /
`half` → 6, `wide` / `full` → 12; stat tiles two per row) and one column at ≤ 760 px, where the
resize button is not rendered. The button only ever steps to a width that changes the card on the
current tier (`nextWidgetSize(size, tier)` — on a tablet, where a third and a half are the same
column, it alternates half ↔ full) and is labelled with the width it will actually render at. Drag-and-drop reorder uses `@dnd-kit` with `rectSortingStrategy`.

Widgets (and their matching stat tiles) are **role-gated** to what the current user can actually use,
mirroring the sidebar nav model (`WIDGET_PERMISSIONS`), and since #926 additionally **domain-gated**
through `WIDGET_DOMAIN` — `availableIds` keeps a widget only when the permission check passes *and*
its governance domain is enabled (a widget with no entry, i.e. the database domain, is always on): **Needs
your attention** (`QUERY_SUBMIT_SELECT`, described below), **Pending approvals** (`QUERY_REVIEW`),
**Attestations due** (`ATTESTATION_REVIEW`, from `/reviews/attestations/items`), **My recent queries**
/ **My access requests** / **My request groups** / trends (any query-submitting role), **AI
optimization suggestions** (`QUERY_SUBMIT_DML`), **Anomaly alerts** (`ANOMALY_MANAGE`), **My recent
API requests** / **API request trends** (AF-500), **Pending API approvals**
(`API_REQUEST_REVIEW`), and — for deployment approval governance (#926) — **Pending deployment
approvals** (`DEPLOYMENT_REVIEW`, deep-links to `reviewHubPath('deployments')`), **My recent
deployments** (any query-submitting role, rows link to `/deployments/:id`) and **Environment
versions** (`DEPLOYMENT_PIPELINE_MANAGE` / `DEPLOYMENT_REVIEW` / `QUERY_ADMIN`, matching the
`deployment-versions` nav item). The first two read the summary's `recent_pending_deployment_approvals`
/ `recent_deployments`; **Environment versions** is the only deployment widget with its own query —
it asks the #742 org-wide inventory for the **drifted** rows only (`drifted: true, size: 5`), so an
up-to-date fleet is its empty state and the full matrix is one **View all** click away on
`/deployment-versions`. **Configuration health** (`ConfigurationHealthWidget`,
`SETUP_PROGRESS_VIEW`, #1466) shows the counts of the configuration checkup and its three most severe
problems, all linking to `/admin/checkup`. Row lists share `components/dashboard/ActivityList` (aligned pill/primary/meta
columns, single-line truncation with tooltip, ≤5 rows, a **View all** footer link to the full page,
pinned to the bottom of the card);
every widget has a `Skeleton` (or the Bklit loading chrome) while loading, a compact
`EmptyState size="sm"` when empty (centred in the fixed-height body, so an empty widget is no
taller or shorter than a full one), and a `WidgetError` block (surfacing the server `detail`, with
retry) on failure — including the stat row when `/dashboard/summary` fails. The two trend widgets are
one `TrendsWidget` (`kind: 'queries'|'apiRequests'`): a Bklit **gradient `AreaChart`** (one `Area` per
status/risk series, colored by the status/risk tokens, with a custom legend row) plus a status/risk
metric toggle and a 7d/30d/90d range control feeding `?from&to` (range persisted as
`preferencesStore.dashboardTrendsRange`; window anchored at UTC day granularity —
`trendsFiltersForRange`). Two further Bklit widgets share that range/cache: **Risk mix**
(`RiskRingWidget`, one ring per risk level with a centered total) and **Activity heatmap**
(`ActivityHeatmapWidget`, GitHub-style weekly columns over a fixed 90-day horizon), both gated on
`QUERY_SUBMIT_SELECT`.

**Needs your attention** (`NeedsAttentionWidget`, #1459) is the submitter's to-do list and the first
widget of the default layout; a user whose browser already stores a layout gets it last. It is
composed from the `recentRows` of `useMyRequests` — the newest 50 requests of each kind, under the
query keys of `/my-requests`, so the two share one cache — and it never issues a detail read; `GET /dashboard/summary` knows nothing about it. The pure
`attentionItems(rows, now)` (`utils/myRequests.ts`) sorts the rows into three buckets:

- **Declined or failed** — status group `declined`, created within `DECLINED_WINDOW_DAYS` (7), and
  not named by another row's `resubmission_of_id`. The list rows carry no decision time, so a request
  declined more than seven days after it was created is not listed. The failed runs of a recurring
  series are not listed either, because the hook does not load them.
- **Ready to run** — an approved query, API request or request group that waits for somebody to press
  *Execute* (`readyToRun` on the row). Scheduled requests and API requests held back by a rate limit
  run by themselves, a recurring series and its occurrences can never be executed by hand, and an
  approved deployment waits on its pipeline. A series that has halted is not reported here.
- **Waiting more than a day** — a query, API request or deployment in `PENDING_REVIEW` for longer than
  `WAITING_LONG_HOURS` (24). This is an age test on the list row; whether *Nudge reviewers* is
  available is the server's answer on the detail page, and the two may differ. A review plan's
  `approval_timeout_hours` defaults to 24 as well, so such a request times out and moves to
  *Declined or failed* instead; this bucket fills only under plans that allow a longer review.

Only those 50 newest requests of each kind are looked at. The runs of a recurring series do not count
toward them. API requests have no WebSocket event, so their rows change on *Refresh* or on the next
visit.

Each bucket shows its count and its three newest rows; an empty bucket is not rendered. When a kind
cannot be read, the widget shows the error instead of *Nothing needs you right now*, or above the
buckets when there are any.

Widget hide/show, collapse, size, and order persist in `preferencesStore.dashboardWidgets`
(`{ hidden[], order[], collapsed{}, size{} }`, `af-preferences`, persist **version 3**) and follow the
user to other browsers (see [Preference sync](#preference-sync-1504)): visibility is
a deny-list (`hidden`), so a widget shipped after prefs were persisted appears — and can be hidden —
without migration; `migratePreferences` converts the v0 `visible[]` allow-list and, for v3, moves a
layout the user never reordered or resized onto the regrouped default order (a customised layout is
kept exactly as it was). The **Customize**
dropdown stays open across toggles (whole row is the hit target; the checkbox is presentational) and
carries a **Reset layout** action. The header **Refresh** invalidates every dashboard-related query key
(dashboard, anomalies-mine, attestation worklist, access requests, the query, API request, deployment
and request group lists, deployment versions, configuration checkup, datasource lists), and the page
subscribes to `anomaly.detected` / `query.status_changed` / `review.new_request` WebSocket events as
invalidation hints. A header `Switch` toggles the opt-in weekly email digest (server-persisted via
`GET`/`PUT /dashboard/digest-subscription`; its tooltip surfaces `last_sent_at`), and an **Export this
week** dropdown downloads the signed PDF/CSV weekly summary. "Open in editor" navigates to `/editor`
with the suggestion's SQL via router `location.state.presetSql`, which the editor opens in a tab (see
[QueryEditorPage](#queryeditorpage)). A notifications widget is deliberately absent — the Topbar `NotificationBell` already owns that
feed and duplicating it on the dashboard would add a second interaction surface for no navigation win.

### AnomaliesPage *(AUDITOR or ADMIN)* — AF-383

The behavioural-anomaly-detection (UBA) dashboard at `/admin/anomalies` (lazy-loaded; nav entry in the **System** group, ADMIN). The header carries summary charts (via `@ant-design/charts` — anomalies over time and by feature) above a filterable `Table` of `behavior_anomaly` rows. Filters mirror the backend query params (status, user, datasource, feature, date range); data is fetched with TanStack Query (`api/anomalies.ts`, key `anomalyKeys.list(params)`) and renders a `Skeleton` while loading / an `EmptyState` when nothing matches. Each row shows the flagged user, datasource, feature, score, observed-vs-baseline values, and the optional `ai_summary`. Per-row **Acknowledge** / **Dismiss** actions (ADMIN only — hidden for AUDITOR) call `POST /admin/anomalies/{id}/{acknowledge,dismiss}` with optimistic cache invalidation. The page subscribes to the `anomaly.detected` WebSocket event and invalidates `anomalyKeys` so a freshly-flagged anomaly appears without a manual refresh. An `ANOMALY_DETECTED` entry in the `NotificationBell` names the flagged user (display name, else email) and the datasource and opens this page; its payload carries no anomaly id, so it cannot open a single anomaly.

### BreakGlassLogPage *(AUDITOR or ADMIN)* — AF-385

The break-glass / emergency-access log at `/admin/break-glass` (lazy-loaded; nav entry in Security → **Access control**, AUDITOR/ADMIN). A filterable `Table` of `break_glass_events` (default filter `PENDING_REVIEW` — unreconciled), fetched with TanStack Query (`api/breakGlass.ts`, key `breakGlassKeys.list(params)`); filters mirror the backend params (status, datasource, user, date range). Each row shows the executing user, datasource, justification, and a `BreakGlassStatusPill`; a row click opens a `Drawer` with the executed query link, full justification, SQL, and review fields. The per-row **Acknowledge** action (ADMIN only) opens a modal with an optional reconciliation comment and calls `POST /admin/break-glass/{id}/acknowledge`, invalidating `breakGlassKeys`. The **Emergency access** flow itself lives on the editor: `QueryEditorPage` queries `GET /me/break-glass` (`meKeys.breakGlass`) and renders a danger **"Emergency access"** button — only when the selected datasource is eligible — that opens a justification-forcing confirmation modal (`breakGlassSubmit`, `POST /queries/break-glass`) and navigates to the executed query on success. A new `BreakGlassStatusPill` (`components/common/`) and `breakGlassStatusColor` / `breakGlassStatusLabel` helpers back the status rendering. A `BREAK_GLASS_EXECUTED` entry in the `NotificationBell` names the user who took the emergency path and the datasource, and opens this page rather than the query: the retro-review is acknowledged here, and the drawer links on to the query.

### DetailCard (`components/common/DetailCard.tsx`) — AF-531

The shared **detail-section chrome**: a bordered `--bg-elev` card with a compact header (optional icon, bold 13px title, optional right-aligned `extra` slot) over an unpadded body. Extracted from `QueryDetailPage`'s inline `Card` helper and reused verbatim across `QueryDetailPage`, `ApiRequestDetailPage`, and the request-group `RequestGroupMemberPanel`, so the query/API/group detail views render literally identical section cards. Callers own the body padding (usually `14px`).

`collapsible` (with `defaultCollapsed` and `collapsedSummary`) passes straight through to `SurfaceCard`, which turns the title into a disclosure `<button>` with `aria-expanded` / `aria-controls`: the icon is hidden from assistive technology so the button's name is the title alone, the body stays mounted and is hidden with the `hidden` attribute (child state survives collapsing), `extra` stays outside the button, and `collapsedSummary` is one ellipsised line shown only while collapsed. (`SurfaceCard` ignores the flag when it has no `title`; `DetailCard` always has one.) `QueryDetailPage` is the only caller today.

### AnomalyBadge (`components/common/AnomalyBadge.tsx`) — AF-383

A reusable badge that surfaces the **current user's own** open-anomaly count for a datasource (e.g. in the editor's datasource selector). It reads `GET /anomalies/badge?datasourceId=` via TanStack Query and renders an AntD `Badge` with the `openCount` and a tooltip carrying `maxScore`; it renders nothing when `openCount` is `0`. Status/colour go through the shared risk-colour helpers — never an inline hex.

### VersionBadge (`components/common/VersionBadge.tsx`, #836)

The version under the brand mark in the sidebar. Queries `GET /api/v1/system/update-status` through `api/updates.ts` (`updateKeys.status()`, `fetchUpdateStatus`) with a one-hour `staleTime` and `retry: false` — the backend already caches the answer for a day, it must never poll, and a failed check has to stay silent. Rendered for **every** signed-in user (no permission gate). When `update_available` is true it becomes a warn-toned `Pill` (`driftColor(true)` from `utils/statusColors.ts` — being behind a release is an operational fact, not a failure) wrapped in a link that opens `changelog_url` from the response in a new tab (`rel="noopener noreferrer"`), falling back to `CHANGELOG_URL` from `config/docs.ts` when the manifest carries none. `CHANGELOG_URL` is deliberately **not** routed through `docsUrl()` / `DOCS_ANCHOR_PAGES`, which is a `/docs/`-only contract; `config/__tests__/docs.test.ts` pins it to the changelog page's canonical URL. Otherwise it renders the plain `v{APP_VERSION}` text. The login page keeps the plain version (no request before sign-in).

### Popconfirm (`components/common/Popconfirm.tsx`) <a id="popconfirm"></a>

The app's confirmation popup. It takes Ant Design's `Popconfirm` props except `showCancel`, `defaultOpen`,
`motion` and a function as `title` or `description`. ESLint refuses the import
from `antd`: that one mounts its popup at the end of `<body>` and leaves the focus on the trigger, so
the confirm button was many Tabs away, or out of reach past a SQL editor.

- **Opening** moves the focus to **Cancel**, whose accessible description is the title and the
  description. Cancel is always shown.
- **Escape, Cancel and confirming** give the focus back to the trigger, unless `onConfirm` has moved it
  somewhere else.
- **Tab** past the last button, or Shift+Tab past the first, closes the popup and goes on as if the
  popup came right after its trigger. The popup closes without a fade: during
  one its buttons stay Tab stops, and it swallows an Escape meant for the drawer under it.
- **A trigger that goes away** (its row was deleted, its action is no longer possible) hands the focus to
  what took its place: the next row, card or button of the same kind, else the previous one, else the
  nearest area around it that can take the focus, such as the tab panel, the drawer or `#main-content`.
  "Same kind" means a shared class name. This is `rememberFocusPlace` in `utils/focus.ts`.
- **A held Enter** repeats onto whatever the focus moved to. Those repeats are ignored until the key is
  released (`ignoreHeldEnter`, same file).

The child must be one element that takes a ref and can be focused. A new call site needs nothing else.

### What's new (#1473)

After an upgrade, a card on `/dashboard` tells the user once what changed for them: the first three items of the
newest unread release. *What's new* in the Help menu opens a drawer with every listed release at any time, and a
dot on the Help button says there is something unread. The card gives way to the welcome card; the dot does not.
This is about the version that is running; a newer one that could be installed is `VersionBadge`'s subject.

**The data** is `WHATS_NEW` in `src/config/whatsNew.ts`: three releases at most, newest first, with one to five
items each. The texts are `whats_new.releases.<version with underscores>.<id>.title` and `.body` in every locale
file. It ships with the app: the browser never fetches the changelog, and the drawer only links to it. An item
with a `navId` is listed only for a user whose sidebar has that entry, and gets a button that opens the page; an
item without one is listed for everyone. A release with no item left is dropped.

`hooks/useWhatsNew.ts` compares the running version, the listed ones and `whats_new_seen`, read by `utils/semver.ts` (a suffix such as `-beta.1` is ignored):

| Situation | What happens |
|---|---|
| The build is older than every listed release (`0.1.0` on `main`, `0.0.0` in the e2e stacks), or its version cannot be read | Nothing is listed, announced or written |
| The [onboarding state](#onboarding-state-1469) is not read | The same |
| `whats_new_seen` is older than the running version | The releases after it are announced: the dot, and the card for the newest |
| It is older or missing, but no newer release has an item for this user | The running version is stored silently |
| It is the running version or a newer one, as after a rollback | Nothing is announced, and the value is never lowered |
| Nothing is stored, and the welcome card is due | Taken for a new user: the running version is stored silently. The welcome card is their introduction |
| Nothing is stored, and the welcome card is dismissed, brought back from the Help menu, or has nothing left to do (a tour not taken does not count) | Taken for an established user: every listed release is announced |

- **No request of its own.** Whether the welcome card is due depends on what the dashboard reads, so the hook calls
  `useGettingStarted({ fetch: false })`, which only looks at the cache. Until `checked` says that answer is final,
  a user with nothing stored gets no card and no dot, unless they have dismissed the welcome card. Someone who
  opens another page first gets both once they visit the dashboard.
- **New or established is a guess**, made from the welcome card alone. A reviewer or admin who has not opened the
  review queue since 2.11.0 has an open step and is taken for new, however long they have worked here. A new user
  with nothing to do, such as an auditor or someone who has a datasource and whose role has no query editor, is
  taken for established. The drawer lists everything for both.
- **One owner.** `WhatsNewProvider`, mounted by `AppLayout`, is the only caller of the hook. `WhatsNewCard` and
  `HelpMenu` read `useWhatsNewPanel()`.
- **Seen** means *Got it* on the card, or opening the drawer. Both mark every release as seen. A drawer opened
  before the preferences are read counts once they are; until then it says nothing about there being no news. A silent write is tried once per session: a failed
  one makes itself due again, and would otherwise repeat forever.
- **The drawer opens from a click, and from nothing else**, as a tour does. Going to another page closes it.
- **At every release**, `prep-gh-release` (step 4a″) adds the entry and its texts and drops the fourth-newest
  release. Without that step a release announces nothing.

### SetupProgressWidget (`components/common/SetupProgressWidget.tsx`)

A collapsible banner mounted in `AppLayout` directly above the route `<Outlet />`. It self-gates: it renders only for a user holding `SETUP_PROGRESS_VIEW` who still has at least one step neither configured server-side nor skipped client-side. Users without the permission, and tenants that have finished onboarding, never see it. Data comes from `GET /api/v1/admin/setup-progress` via TanStack Query (key `['setupProgress','current']`, `staleTime: 30s`).

The step list is **built from the response**, not fixed. Three rows are always present, in this order:

1. **Create a review plan** → `/admin/review-plans`
2. **Configure the AI provider** → `/admin/ai-configs`
3. **Add your first datasource** → `/datasources/new`

Review plan is first because every datasource references a plan; the AI provider comes before datasources so admins land on the datasource wizard with an AI config available to pick (AI is still skippable per datasource).

One further row is appended, last, per governance domain the organization opted into — so zero, one or two extra rows (AF-898):

- **Create your first API connector** → `/api-connectors` — only when `governs_apis` **and** the caller holds `API_CONNECTOR_MANAGE`.
- **Create your first deployment pipeline** → `/admin/deployment-pipelines` — only when `governs_deployments` **and** the caller holds `DEPLOYMENT_PIPELINE_MANAGE`.

Rows are numbered by rendered position, so with only `governs_deployments` on, the pipeline step is row 4.

The permission half of each condition is the widget's own: the payload is identical for every `SETUP_PROGRESS_VIEW` holder, and a step that links to a 403 is worse than no step. The domain half is the same visibility signal the sidebar, review-hub tabs and dashboard widgets read since #926 (see [§ Governance domains](#governance-domains--the-discovery-model-926)) — it decides what is *offered*, and never gates the `/api-connectors` or `/admin/deployment-pipelines` routes themselves, which stay registered and reachable.

The header links to the configuration checkup (**Check configuration** → `/admin/checkup`, #1466), also while the checklist is collapsed. Both need `SETUP_PROGRESS_VIEW`.

The pending review-plan step also offers **Use a preset** → `/admin/governance-presets` as its primary action when `canManageGovernancePresets(user)` holds (#1436); "Set up" then becomes the secondary button. Applying a preset creates a review plan, which completes the step.

Each pending step renders a primary "Set up" button plus a quieter "Skip" affordance — admins who don't want to configure that step (e.g. running without AI) can mark it skipped and see it stop nagging. Skipped steps render a "Skipped" tag with an "Undo skip" link so the decision is reversible. The progress bar counts skipped + configured equally; once every rendered step is accounted for, the widget hides entirely.

State lives in `preferencesStore`:

- `setupProgressCollapsed` — collapse/expand state of the checklist body.
- `setupProgressSkipped: SetupStepId[]` — the IDs the admin marked skipped (`review_plans`, `datasources`, `ai_provider`, `api_connectors`, `deployment_pipelines`).

Both follow the admin to other browsers (see [Preference sync](#preference-sync-1504)). They are per user, not per organization, since skipping is a UX nudge, not a policy.

The relevant mutations (create datasource, create review plan, save AI config, create API connector, create deployment pipeline) invalidate `setupProgressKeys.current()` on success so the widget reacts immediately when an admin completes a step the real way.

### GettingStartedCard (`components/onboarding/GettingStartedCard.tsx`, #1470)

The welcome card at the top of `/dashboard`: a greeting, one sentence for each persona that applies
(`resolvePersonas`, see [Onboarding state](#onboarding-state-1469)), and the user's first steps. It is
part of the page, never a modal, drawer or popover, and it is on no other page. `useGettingStarted`
decides what it shows:

| Step | Offered when the sidebar shows | Done when | Leads to |
|---|---|---|---|
| Get access to a datasource | `request-access`, and the user holds neither `QUERY_ADMIN` nor `DATASOURCE_MANAGE` | `GET /datasources?size=1` reports at least one | `/access-requests` |
| Submit your first query | `editor` | the `status_counts` of the dashboard summary add up to more than zero | `/editor` |
| Take a tour of the query editor (#1472) | `editor`, above 720px, and the user is not still waiting for a first datasource | `tours_seen` holds `editor` | the `editor` [tour](#guided-tours-componentstour-1471) |
| Open your review queue | `reviews` | `steps` holds `review_queue`, which `ReviewHubPage` records | `/reviews` |
| Take a tour of the review queue (#1472) | `reviews`, above 720px | `tours_seen` holds `reviews` | the `reviews` tour |

The administrator persona adds a sentence and no step, because `SetupProgressWidget` owns its steps. An
administrator who also queries or reviews, as the built-in Admin role does, gets those steps. The first one
is not among them: the holders of the two permissions above are listed every datasource, so when that list is
empty there is nothing to ask for.

- **Visibility.** Nothing shows until the onboarding state is read and every step has its answer, so a page
  load does not flash the card. Then `welcome_dismissed` decides: `true` hides it, `false` (brought back with
  *Getting started* in the Help menu) shows it even with every step done, and absent shows it while a step
  other than a tour is open. A tour the user has not taken does not keep the card on the page: its step is listed
  while the card shows for another reason, and ticks once the tour is seen. A user to whom no persona applies
  never gets the card.
- **Requests.** At most two are added to a dashboard load: the datasource count and, only when that is zero,
  the user's pending access requests (`status=PENDING`), for the hint under the first step. The summary
  comes from the page's own cache entry. Once the card is dismissed, neither is sent.
- **Staying current.** `access_request.status_changed` invalidates the datasource lists, so the first step
  ticks when access is granted while the page is open. A submission from the editor refetches the summary at
  once, so the card is right when the user returns.
- **Failures are silent.** A step that could not be checked is left out.
- The number of waiting reviews is a component of its own (`ReviewQueueHint`), because every
  `usePendingReviewCounts` observer polls. It is mounted only while that step is open.
- The step actions are buttons, not links: e2e specs find the sidebar's links by a part of their name.
- ***Take the tour*** starts the [dashboard tour](#guided-tours-componentstour-1471). It shows until
  `tours_seen` holds `dashboard`, and not at ≤ 720px.

### AI configuration system prompt

Both `AiConfigCreateWizardPage` (connection step) and `AiConfigEditPage` expose an optional
**System prompt** `Input.TextArea`. Left blank, the configuration uses the built-in default
analyzer prompt; a custom value is validated client-side to contain the `{{sql}}` placeholder
(mirroring the backend `AI_CONFIG_INVALID_PROMPT` guard) and capped at 20,000 chars. A **Load /
reset to default** button fetches the built-in template from `GET /admin/ai-configs/prompt-default`
(`getDefaultAiPrompt`, query key `aiConfigKeys.promptDefault()`) and fills the editor so admins can
tweak from the default. The help text lists the available placeholders (`{{sql}}`,
`{{schema_context}}`, `{{db_type}}`, `{{language}}`).

Both pages also expose optional **Langfuse prompt name** / **Langfuse prompt label** inputs
(≤ 255 chars each). When set — and the org's Langfuse config has prompt management enabled — the
analyzer fetches its system prompt from Langfuse by that name+label instead of the system prompt
above (the label defaults to `production`).

### AI configuration RAG knowledge base (AF-336)

`RagFormSection` (shared by the create wizard's connection step and `AiConfigEditPage`) renders an
**Enable RAG** `Switch`; when on it reveals the vector-store fields (`rag_store_type` select —
**In-app (pgvector)** / **Qdrant**, `rag_top_k` 1–20, `rag_similarity_threshold` 0–1, plus
`rag_endpoint` / `rag_collection` / `rag_api_key` only for Qdrant) and a dedicated **Embeddings**
block (`embedding_provider` select — Anthropic excluded as it has no embeddings API, Voyage AI
included as an embedding-only provider, `embedding_model`, optional `embedding_endpoint` /
`embedding_api_key`, and `embedding_dimensions`). Required rules fire only when the dependent field is
mounted, and the form mirrors the backend `RAG_CONFIG_INVALID` constraints. API keys round-trip
masked as `********`.

Three details of that block exist for AF-918. Choosing **Voyage AI** pre-fills its endpoint
(`https://api.voyageai.com/v1`), model (`voyage-4`) and default width, and the API-key help text says
a *Voyage* key — the footgun this feature exists to signpost is assuming an Anthropic key works;
switching away again clears any of those three values the section itself wrote, so a Voyage model name
is never saved against another provider. `embedding_dimensions` renders for every provider in
`DIMENSION_CAPABLE_PROVIDERS` (mirroring `AiProviderCapabilities.supportsConfigurableDimensions`) — a
`Select` of Voyage's four widths, a free `InputNumber` otherwise, and nothing for Ollama. It is
deliberately *not* Voyage-only: an unmounted `Form.Item` is absent from `onFinish`'s values, so a
Voyage-only field would make a blank value ambiguous and `AiConfigEditPage` would clear a width set
over the API on any unrelated save — see `pages/admin/ai-configs/embeddingDimensions.ts`, which owns
the `0`-means-clear decision. Finally, pairing Voyage with the in-app store shows a warning before
submission, since the `vector(N)` width is frozen at the deployment's first migration.

`KnowledgeDocumentsSection` (edit page only — the config must already be saved with RAG enabled)
lists the documents in an AntD `Table` (title / chars / chunks / status / created), with an **Add
document** modal (title + content), per-row delete, and a **Test RAG connection** button
(`testRag`). It uses TanStack Query (`aiConfigKeys.knowledge(id)`) with mutations that invalidate the
list. Ingestion embeds immediately, so the section is gated on the *persisted* `rag_enabled` flag.

### Langfuse configuration (`pages/admin/LangfuseConfigPage.tsx`)

`LangfuseConfigPage` (`/admin/langfuse`, lazy, admin-only — nav entry in System → **AI**) is the
single-org form for the [Langfuse](https://langfuse.com) integration. It mirrors `SamlConfigPage`:
TanStack Query loads the config (`getLangfuseConfig`, key `langfuseConfigKeys.current()`), a
`useMutation` saves it (`updateLangfuseConfig`), and the secret key round-trips masked as `********`
(unchanged values are stripped from the payload). Fields: **Enabled**, **Host URL** (validated as a
URL, ≤ 500), **Public key**, **Secret key** (`Input.Password`), **Send analysis traces**, and **Use
Langfuse-managed prompts**. A **Test connection** button calls `testLangfuseConfig` and surfaces the
server's status message as a toast.

### In-app help chat (`components/help/`, AF-906)

`HelpChatLauncher` is mounted by `AppLayout`, so it exists only for a signed-in user and never
appears on `/login` or `/setup`. It reads `GET /help-chat/availability` (TanStack Query, key
`helpChatKeys.availability()`, `staleTime` 5 min) and **renders nothing at all** — no button and no
drawer — unless `enabled` is true, which is how an organization that has not configured the agent
sees no trace of it. Opening it lazy-loads `HelpChatPanel`, an Ant Design `Drawer` with
`placement="right"` and `mask={false}` so the page underneath (including `SetupProgressWidget`)
stays usable while a question is in flight.

`useHelpChat` owns the server state: availability, the active conversation
(`helpChatKeys.session(id)`), and an ask `useMutation` that appends the user's question optimistically
and rolls it back if the call fails. The conversation *id* is UI state and lives in
`preferencesStore` (`activeHelpSessionId`, alongside `helpChatOpen`; both reset when the signed-in
user changes) — never the messages themselves.
A session is opened lazily on the first question, so browsing the panel leaves no empty transcript
behind, and errors surface the server's own localized `detail` through `showApiError`.

Two rules are load-bearing rather than cosmetic (epic AF-899 decisions 3 and 6):

- **An answer renders through a closed markdown subset, and links remain citations-only** (#919).
  `helpMarkdown.ts` is a dependency-free parser whose node union covers headings, bold, italic,
  inline code, fenced code blocks, ordered and unordered lists, blockquotes, paragraphs and line
  breaks — and nothing else. No node can carry a URL, so `HelpChatMarkdown` has no code path that
  emits an `<a>`, an `<img>`, an `href`, a `src` or a `dangerouslySetInnerHTML`. The guarantee is
  structural rather than an allow-list that has to be configured correctly — which is why the
  parser is hand-rolled rather than a library configured closed.
  - Raw HTML, autolinks and tables are unrecognised and stay literal text.
  - Two constructs are actively neutralised, because leaving them literal would print a
    model-authored URL: `[label](url)` keeps only its label, and `![alt](url)` renders nothing at
    all — so an image can never fire an on-render beacon that leaks the viewer's IP. A
    link-reference definition whose target is a URI (`[1]: https://…`) is dropped whole; a legend
    line like `[1]: Review plans` carries no URL and stays as text.
  - `[n]` markers survive as literal text beside their chips — a bare `[1]` or `[2, 3]` is not link
    syntax.
  - Nesting past a fixed depth cap, and an over-long link scan, degrade to literal text rather than
    recursing or rescanning. The answer's shape is model-authored and the app has no error boundary,
    so a throw during render would blank the whole SPA on every reopen of that conversation.
  - A question the *user* typed is still a plain text node with `white-space: pre-wrap`.

  The **only** anchors on the panel come from `HelpChatCitations`, built from the server-resolved
  `citations` array, each an `<a target="_blank" rel="noopener noreferrer">`. A URL the model wrote
  is text; a jailbroken model cannot make the help panel a phishing surface.
  `HelpChatPromptRenderer.TEMPLATE` states the same subset back to the model and forbids images,
  tables and raw HTML, so the model does not emit constructs the reader would see as raw syntax —
  or, for an image, would not see at all.
- **The panel sends a route *label*, never a pathname.** `routeLabel.ts` maps the current route to
  the sidebar's own `nav.*` key — `/queries/<uuid>` becomes "Query history" — and returns nothing for
  an unmapped route. The pathname is never interpolated into the result, so no request id,
  datasource id or search term reaches the AI provider. The server sanitizes the field again on
  arrival.

`HelpChatComposer`'s `maxLength` is 10 000, mirroring `AskHelpChatRequest.question`'s
`@Size(max = 10000)` — the ceiling on what is *stored*, not the organization's
`max_question_chars`, which only truncates what reaches the model.

### Help agent configuration (`pages/admin/HelpAgentConfigPage.tsx`, AF-906)

`/admin/help-agent` (lazy, `AI_MANAGE` — nav entry in System → **AI**) is the single-org settings
form for the help chat agent, in the shape of `LangfuseConfigPage`: `getHelpAgentConfig`
(key `helpAgentKeys.config()`) loads it, a `useMutation` saves it, and the row never 404s — an
organization that has never saved one is served the defaults with a `null` `id`. Unbinding sends
`clear_ai_config: true`, because a `null` `ai_config_id` means "unchanged" on a partial update.

Three switches carry no numeric constraint — **Enable the help assistant**, **AI configuration**
(a `Select` over `listAiConfigs`) and **Send screen and permission context** — and the rest are
bounded.

**Validation parity** — every `Form.Item` rule mirrors a constraint on
[`UpdateHelpAgentConfigRequest`](../backend/src/main/java/com/bablsoft/accessflow/ai/internal/web/UpdateHelpAgentConfigRequest.java)
per the CLAUDE.md parity rule:

| Field | Backend constraint | Frontend rule |
|---|---|---|
| `retrieval_enabled` | — (`Boolean`, partial update) | `Switch` |
| `top_k` | `@Min(1) @Max(20)` | `required` + `type: 'number', min: 1, max: 20` |
| `similarity_threshold` | `@DecimalMin("0.0") @DecimalMax("1.0")` | `required` + `type: 'number', min: 0, max: 1` |
| `max_history_turns` | `@Min(1) @Max(50)` | `required` + `type: 'number', min: 1, max: 50` |
| `max_question_chars` | `@Min(100) @Max(10000)` | `required` + `type: 'number', min: 100, max: 10000` |
| `retention_days` | `@Min(1) @Max(3650)` | `required` + `type: 'number', min: 1, max: 3650` |
| `per_user_requests_per_minute` | `@Min(1) @Max(120)` | `required` + `type: 'number', min: 1, max: 120` |

The corpus panel shows the read-only ingestion state the indexer writes — indexed revision, last
indexed, and whether the last pass failed — plus a **Re-index documentation** button
(`POST /admin/help-agent/reindex`, accepted asynchronously, nothing to poll). **Test retrieval** sits
in the form's action row next to **Save changes**, not in that panel, and surfaces the server's
`detail` verbatim as a toast.

When retrieval cannot be enabled the page says *why* rather than leaving the admin to discover it on
save. `helpAgentRetrieval.ts` derives the reason from the bound `ai_config` and
`GET /admin/ai-configs/rag/capabilities`: no configuration selected, RAG switched off, no embedding
provider, `ANTHROPIC` (which ships no embeddings API), or pgvector unavailable. Every one of those is
paired with the reassurance that the agent still works — with retrieval off it answers from the
bundled quick reference, it simply cannot cite a section.

Three states are reported as the backend's own localized `detail` instead — on **Test retrieval**, on
a rejected save, or in `index_error` — because nothing in the payloads this page reads separates
them: a missing `vector` extension, `ACCESSFLOW_RAG_PGVECTOR_ENABLED=false` having skipped the
`vector_store` migration, and an embedding dimension that does not match the pgvector column.

### Topbar (`components/common/Topbar.tsx`)

The app shell topbar contains: a mobile-nav menu button, a breadcrumb trail, the command-palette
trigger, a realtime connection indicator, a light/dark theme toggle, the
[language switcher](#language-switcher), the notification bell, the Help menu, and the user menu.

- **Breadcrumb.** Derived from the nav tree (`navModel.ts`): group › sub-section › destination, for
  the most specific destination matching the current path. On the destination itself the last
  crumb is plain text with `aria-current="page"`; on a page below it (a detail or settings page)
  it is a link back. Routes the menu does not list show no trail. The group and sub-section crumbs
  are hidden at ≤ 900px.
  On the settings hub (`/admin`), which is not in the tree, the page title is the only crumb.
- **Command palette** (`components/command/CommandPalette.tsx`, `cmdk`). Opened by its
  trigger, by `⌘K` (`Ctrl+K`), by the `/` key ([shortcut registry](#keyboard-shortcuts)), or from the not-found page. It searches every destination the user can see —
  the same permission- and domain-filtered tree the sidebar renders, plus the settings hub when it
  has cards for them — and lists recently visited
  destinations (`preferencesStore.navRecent`, newest first, capped at six), a few actions (new
  query, open review queue, switch theme, profile) and, while nothing is typed, the five most recent
  queries (fetched only while open, and only with *Query history* in the menu). It replaces the
  earlier decision to ship no global search.
  - **Entity search** (#1479). From two typed characters, `useEntitySearch` asks the list endpoints
    for datasources, query templates, API connectors, deployment pipelines, users and groups
    (`q`, five rows each, 250 ms after the typing pauses), and `EntityResults` renders them. Queries
    need three characters and look back 90 days, because the SQL text has no index. *Request access*
    matches `GET /access-requests/datasources` in the browser.
  - A list is asked only when a page that uses it is in the user's menu, so a role never sends a
    request it would get a 403 for. The query editor is enough for datasources and templates, the API
    editor for connectors. What a row shows is what the server returned to that user. Results stay in
    the TanStack Query cache; nothing goes to Zustand or browser storage.
  - Choosing an entity runs its main action, and the rows below it name its actions one by one, the
    main one included. A datasource opens its settings, or the editor on it for a user without them;
    a connector does the same with the API editor. *New query on* is left out for an inactive
    datasource. A query template with `:placeholders` asks for the values first (`LoadTemplateModal`).
    A service account opens its own page if the user has it, a person the filtered users list.
  - *Request access* lists every active datasource of the organization whose name matches, like the
    request form itself, also those the user can already query: they may need more access.
  - `paletteFilter` replaces cmdk's own filter: entity rows (`value` starts with `entity:`) always
    count, because the server matched them, and a page whose letters are only scattered over the text
    does not. Do not use `forceMount` for server rows: cmdk leaves them out of its count and shows
    *No results* above them.
  - If one list fails, the others still show and a line at the bottom says that some results are
    missing. While a new search runs, only earlier rows that still match stay, so `Enter` never opens
    a row the text no longer describes. `ResultTracker` keeps the first row selected while lists
    arrive, until the user moves the selection, and announces the number of results.
  - The query editor (`location.state.datasourceId` / `presetSql`), the API editor
    (`location.state.connectorId`) and *Request access* (its URL parameters) can be opened with a
    preset, and `usePresetKey` tells them when a navigation brings a new one, so an action also works
    from the page it leads to. The query editor opens it in a tab (see
    [QueryEditorPage](#queryeditorpage)). The API editor changes only what the preset names and keeps
    the rest of the draft. The request form starts again, and `UnsavedChangesGuard` asks first (`replacedBy`, the
    same rule).
  - A preset datasource that the user cannot use (a shared template may name one) leaves the first
    datasource selected, and the editor says so above **Submit**.
- <a id="keyboard-shortcuts"></a>**Keyboard shortcuts** (`src/shortcuts/`). `definitions.ts` lists every shortcut of the app.
  `ShortcutProvider`, mounted by `AppLayout`, is the only code that listens for keys on `window`. A
  component puts a shortcut to use with `useShortcut(id, handler, { enabled, listed })`, and the
  handler mounted last wins. `enabled: false` leaves the keys their ordinary meaning; `listed: false`
  still takes them but keeps the shortcut off the cheat sheet. A handler that returns `false` leaves
  the key alone; `editor.format` always does, because CodeMirror binds that key itself.
  - **Plain keys** are handled in the bubble phase, so an open menu or a tab list that used the key
    comes first. They are ignored while typing, inside any menu (`role="menu"`), in the column chooser
    and the saved-views picker, and while an Ant Design modal is open.
  - **Chords** are handled in the capture phase, ahead of CodeMirror, and work while typing. Only
    `⌘K` works over a modal.
  - **`g`, then a letter within a second**, opens a main destination: `d` dashboard, `r` review
    queue, `e` query editor, `q` query history, `a` request access, `s` datasources. Only
    destinations in the user's menu are registered. Within that second the letter is always spent,
    so `g` `a` does not approve the selected request; after it, `a` is an ordinary key again.
  - **`?`**, or *Keyboard shortcuts* in the Help menu, opens `ShortcutCheatSheet`: every registered
    shortcut that is listed. The Help menu shows the `?`, so it handles that key itself while open,
    unless single-character keys are off.
  - **Single-character keys can be turned off** (#1513, WCAG 2.1.4) with the switch at the bottom of the
    cheat sheet: `J`, `K`, `A`, `R`, `?`, `/` and every `g` sequence. Arrows, `Enter` and chords keep working, and
    the sheet lists only what still works. `ShortcutProvider` applies it to every plain key, so a new
    shortcut needs nothing of its own. The Help menu then offers the sheet at ≤ 720px too, as `?` no longer opens it. The choice is `characterShortcuts` in `preferencesStore` and
    [follows the user](#preference-sync-1504).
  - **To add one**, define it, register a handler, and add its label to every locale file. Never add
    a page-level `keydown` listener.
- **Help menu** (`components/help/HelpMenu.tsx`, #1469): the question-mark button, named *Help and
  tours*. *Getting started* comes first, for a user
  who lands on the dashboard and to whom a persona applies: it brings back the
  [welcome card](#gettingstartedcard-componentsonboardinggettingstartedcardtsx-1470) and opens the dashboard. It is offered once
  the onboarding state is read. *Guided tours* follows (hidden at ≤ 720px), with the [tours](#guided-tours-componentstour-1471)
  of the user's pages; the one of the current page comes first, as *Tour this page*. Then, for every signed-in
  user, [*What's new*](#whats-new-1473), *Documentation* (`DOCS_BASE_URL`, in a new tab), *Keyboard shortcuts* (hidden at ≤ 720px) and, only while
  the organization has the [help assistant](#in-app-help-chat-componentshelp-af-906) on, *Ask the help
  assistant*, which opens the same panel as the floating launcher. The menu reads the launcher's
  availability query, so it adds no request. To add an entry, extend `buildHelpMenuItems`
  (`helpMenuItems.tsx`). An entry that is a link also needs an `onClick` for the keyboard: the focus is
  on the menu item, so Enter does not reach the link inside it.
  While a release is unread the button has a dot, and its name says so; that name must contain the usual one,
  because e2e specs find the button by it.
  Opening it moves the focus into the menu, and closing it gives the focus back to the button unless
  the focus has already moved elsewhere.
- **Connection indicator.** `useConnectionStatus()` reads `websocketManager`'s status
  (`idle` / `connecting` / `open` / `reconnecting`); the dot is hidden while idle and pulses amber
  while reconnecting.

**Pinned pages.** Every sidebar entry outside the top group, except the Settings link, has a pin button; pinned destinations
(`preferencesStore.navPinned`, in pin order) render as a *Pinned* group under the top group and as
their own block on the icon rail. Between 721px and 1024px the sidebar is always the icon rail.
The active entry's highlight is a shared-layout element (`layoutId`), so it slides between entries;
the routed page fades in on navigation through `useEnterAnimation`, which does not remount it.

### Guided tours (`components/tour/`, #1471)

A tour is a series of short texts, each pointing at one element of a page. `TOURS` in
`tourRegistry.ts` holds the tours as data; `TourProvider`, mounted by `AppLayout` around the shell, runs
them with Ant Design's `Tour`. There are three:

| Tour | Page | Anchors, in order |
|---|---|---|
| `dashboard` | `/dashboard` | `dashboard-tiles`, `dashboard-widgets`, `dashboard-customize`, `nav-sidebar`, `topbar-search`, `topbar-notifications`, `topbar-help` |
| `editor` (#1472) | `/editor` | `editor-schema`, `editor-sql`, `editor-rail`, `editor-analyze`, `editor-justification`, `editor-submit` |
| `reviews` (#1472) | `/reviews` | `reviews-tabs`, `reviews-list`, `reviews-preview`, `reviews-shortcuts`, `reviews-push` |

Not everyone gets every step, because an anchor that is not there is left out. The editor has no schema column at
≤ 900px, and no *Analyze* button on a datasource without AI. In the review queue the preview needs 1440px and a
queue that is not empty, the push button is on *Queries* only, and *Rollbacks* has the tabs and the list alone.

The *Break glass* button is deliberately not a step: emergency access is not something to teach in passing.

**A tour opens from a click, and from nothing else.** It covers the page and takes every click, so nobody,
and no e2e spec, may find one they did not ask for. Call `startTour` from a click handler only. Which tour
is open is React state that starts empty: there is no URL parameter, nothing is stored to start one later,
and a first visit starts none. `tours_seen` ([onboarding state](#onboarding-state-1469)) decides whether the
welcome card still offers the tour. It never opens one.

- **Anchors.** `<div {...tourAnchor('dashboard-tiles')}>` puts `data-tour="dashboard-tiles"` on the element a
  step points at. When the tour starts, a step whose anchor is missing or has no size is left out, so a
  control the user's permissions hide costs them one step and the numbering has no gap. An anchor is part of
  the page: whoever moves or removes the element updates the registry. `tourAnchor` has a file of its own to
  avoid an import cycle: the sidebar uses it, and the registry reads the sidebar's entries.
- **Who is offered a tour.** `useAvailableTours()` answers for every entry point: the tours of the pages in the
  user's sidebar and of the page they land on, and none at ≤ 720px, where the sidebar is a drawer.
- **Starting.** `startTour(id, returnFocusTo)` opens the tour's page if needed. Once there, it waits up to three
  seconds for the page to be ready (`pageReady`): the anchor named in the tour's `waitFor`, or else the first
  one, is on the page and holds no loading skeleton. The editor waits for `editor-sql`, because a narrow window
  hides its first anchor. The review queue waits for `reviews-list`: its tabs are there before the queue is
  loaded, and until then there is no preview to point at. With fewer than two steps left it shows
  `tour.unavailable` and opens nothing. Going on to another page ends the wait. A page with unsaved changes asks
  before it is left, so the request travels in the state of that one navigation: *Discard changes* starts the
  tour, and after *Keep editing* no later visit does.
- **Closing.** Finish, the close button and Escape record the tour as seen. Leaving the page, narrowing the
  window and `closeTour()` only take it off the screen. In every case the focus goes to `returnFocusTo`, or to
  `#main-content` when that is no longer on the page, unless something else has it. When the page was left, `RouteAnnouncer` then moves it to `#main-content`. `AppLayout` calls
  `closeTour()` before it opens the command palette, which would open behind the mask, and closes the help
  assistant when a tour opens.
- **Keyboard.** Ant Design handles Escape and the left and right arrow keys, but its mask stops only the mouse.
  So `AppLayout` makes the shell `inert` while a tour is open, and the provider makes the panel a modal dialog
  and puts the focus on *Next*: when the tour opens, and when the focused button disappears. The other keyboard
  shortcuts rest, except ⌘K. The text is a live region, so each step is read out.
- **Review keys.** A single `A` approves the selected request on the *Queries* tab, so two things stop it.
  `ShortcutProvider` ignores the shortcuts while it finds a tour panel in the document, and every caller of
  `useTriageKeys` passes `enabled: !tourOpen` from `useTourOpen()`, which does not depend on how the panel is
  rendered. A new page with decision keys does the same.
- **Position.** Ant Design scrolls to a target only when it is outside the window, and measures it when the
  window scrolls or changes size. A page scrolls inside the shell, so a target can be inside the window and
  hidden by the page header. The provider therefore scrolls to every target itself, and has it measured again
  when the page scrolls or grows, for example when the welcome card appears above the tiles. The jump is never
  smooth: the target would be measured before the page has moved.
- **To add a step**, put a `tourAnchor` on the element, add the step to `TOURS`, and add its `title` and `body`
  to every locale file: two sentences at most, and only about what the anchor shows to everyone who gets the
  step. A target taller than the screen needs a `scroll-margin-top` that leaves room for the panel, as
  `.af-dashboard-grid` has. **To add a tour**, add its entry to `TOURS`, plus `tour.<id>.name`. A new id also goes
  into `TourId` and into `TOUR_IDS` (`hooks/useOnboardingState.ts`). The Help menu lists the tour by itself.

### Language switcher

`components/common/LanguageSwitcher.tsx` is a dropdown next to the theme toggle. In the top bar it shows only its icon at ≤ 480px. It takes a `mode?: 'authenticated' | 'public'` prop (default `'authenticated'`):

- **`'authenticated'` (Topbar)** calls `GET /me/localization` (TanStack Query, key `['localization', 'me']`) to discover the org-admin's allow-list, and its menu lists only those languages by display name. On select it optimistically updates `preferencesStore.language` (which is what i18next, dayjs, and the Ant Design `ConfigProvider locale` all subscribe to in `main.tsx`) and fires `PUT /me/localization` to persist the choice on the server. On 4xx the mutation surfaces a toast via `errors.languages_save_error` but does not roll back the optimistic update — i18next has already switched and rolling back would be jarring; the user can re-select.
- **`'public'` (LoginPage)** calls the unauthenticated `GET /auth/localization-config` (TanStack Query, key `['localization', 'public']`) for the union of allowed languages across every persisted org. On select it only updates `preferencesStore.language` (and via the store, i18next) — no per-user write happens, since no user is signed in yet. After login the choice survives because the store persists to `localStorage`; the authenticated `LanguageSwitcher` then takes over and starts writing to `me/localization`.

The eight supported locales (`en`, `es`, `de`, `fr`, `zh-CN`, `ru`, `hy`, `ko`) are bundled at build time in `src/locales/*.json`. Adding a new language is a single new JSON file plus an entry in `SUPPORTED_LANGUAGES`/`LANGUAGE_DISPLAY_NAMES` in `src/i18n.ts`. Translations missing from a non-English locale fall back to English at runtime via i18next's `fallbackLng`.

#### Enum labels

Backend enums (`QueryStatus`, `QueryType`, `RiskLevel`, `Role`, `DbType`, `SslMode`, `ChannelType`, `AiProvider`, `AuthProvider`, `OAuth2Provider`) are never rendered as raw `UPPER_SNAKE_CASE` to users. Instead, every value has a translation key under `enums.<enum_name>.<VALUE>` in `src/locales/en.json` (mirrored in every other locale to keep `locales.parity.test.ts` green). Use the pure helpers in [`src/utils/enumLabels.ts`](../frontend/src/utils/enumLabels.ts) — `queryStatusLabel`, `roleLabel`, `dbTypeLabel`, etc. — which take the `t` function from `useTranslation()` and a typed enum value, and return the translated label. For `<Select>` option arrays use `enumOptions(VALUES, label, t)` to map a list of enum values to `{ value, label }` pairs in one call. The value sent over the wire stays the raw enum string; only the label changes.

Add new enums by extending `frontend/src/types/api.ts` with the union, adding an `enums.<enum_name>` block to every locale JSON, exporting a helper from `enumLabels.ts`, and shipping a matching test case in `enumLabels.test.ts` — the parity test and type-safe `i18n.d.ts` will fail CI if any of these steps is skipped.

`/admin/languages` is the admin counterpart: `LanguagesConfigPage` renders three controls — multi-select for `available_languages`, single-select for `default_language` (filtered to that allow-list), single-select for `ai_review_language` (full seven-language list, independent of user choice). On save it `PUT`s `/admin/localization-config` and invalidates both `['localization', 'admin']` and `['localization', 'me']` so the topbar switcher picks up the new allow-list immediately.

`NotificationBell` (in the same folder) wraps an Ant Design `<Badge>` + `<Dropdown>`
around the bell icon. It uses TanStack Query for the unread count
(`['notifications','unread-count']`, polled every 60 s) and lazy-loads the inbox list
(`['notifications','list',{page,size}]`) when the dropdown opens. Mutations for mark-read,
mark-all-read, delete, and delete-all invalidate both keys on success. The dropdown header
carries the two bulk actions: **Mark all read** (shown while the unread count is non-zero)
and **Delete all** (shown while the list is non-empty), the latter guarded by a
`<Popconfirm>` because clearing the inbox is destructive and irreversible. Clicking a row marks it
read and navigates to the page `routeForNotification` (exported from the same file) returns for
it; that function is the source of truth. Most of its branches go by the event type alone — a
review queue for an event that asks the recipient for a decision, the request's own page or the
recipient's own list for an outcome, an admin page for most admin-targeted events — and a few also
read the row's target id or a payload field (which queue an escalation belongs to, a `ROLLED_BACK`
outcome, a connector id). A query-backed event with no branch of its own opens
`/queries/{query_request_id}`, and a row with neither opens nothing. The text comes from the
`renderMessage` switch, which has one `case` per `UserNotificationEventType`. An event type with no
case renders the contentless `notifications.events.fallback` ("New notification"), so a new
backend `NotificationEventType` needs a case and a route here
(`.claude/patterns/notification-fanout.md`). A `BREAK_GLASS_EXECUTED` row names who used the
emergency path and the datasource, and opens the break-glass log instead of the query it is on. A
`WEEKLY_DIGEST` row prints the digest's four counts and opens `/dashboard`. An
`ATTESTATION_CAMPAIGN_OPENED` row names the campaign and when it is due and opens
`/reviews/attestations`. A digest or campaign row recorded before the backend sent those fields
gets a shorter sentence without them. An `ERASURE_APPROVED` row names the datasource the request was
filed on and opens `/lifecycle/erasure`, the submitter's own list of erasure requests; the same
notification's WebSocket push invalidates `['lifecycle','erasures']`, so a copy of that page already
on screen shows the new status too.
The `notification.created` WebSocket event triggers default invalidations (see the WS
default-invalidations table) so the badge and list update in near-real-time without
polling.

The panel is a disclosure, not a menu: the bell button carries `aria-expanded` and
`aria-controls`, its name includes the unread count the badge shows (`notifications.title_unread`), and the panel has no `menu` role. The inbox is a `<ul>` in which every row holds
two sibling buttons, the row's main area (message and relative time) and its delete button. The
main button's hit area is stretched over the row, so a click anywhere on the row but the delete
button opens it. Activating a row marks it read if it was unread, closes the panel and navigates
to the page `routeForNotification` returns. A row whose event has no page to open (the function
returns `null`) is still a button: activating it marks it read and closes the panel, and nothing
else. An unread row carries a visually hidden, translated "Unread" (`notifications.unread`)
beside its dot, so the state is part of the button's accessible name and not only a dot and a
background.

Keyboard: Enter or Space on the bell opens the panel and leaves the focus on the bell. Tab and
Shift+Tab then walk the header actions and, row by row, the main button and the delete button;
Enter or Space activates the focused one, and Escape closes the panel. The panel also closes when
the focus moves to a control outside the bell and the panel, and the **Delete all** confirmation
closes with it. A control that goes away under the focus hands it on instead of letting it fall
to the page:

- an opened row, **Mark all read**, a confirmed **Delete all**, and whatever holds the focus when
  Escape closes the panel hand it to the bell; a row that opens another page then passes it on to
  that page, as every navigation does (#1513);
- a deleted row hands it to the row that takes its place, or to the bell after the last one;
- the confirmation takes it to its **Cancel** button, and Cancel hands it back to **Delete all**.

Because the focus moves on the first keydown, a held Enter would repeat onto the control that
just received it; repeated Enter keydowns are ignored inside the bell and the panel. The panel
is hidden at once when it closes (`styles.root`), so it offers no Tab stop while Ant Design fades it
out; the confirmation closes without a fade.

Two things make this work on top of Ant Design's `Dropdown`, which is built for menus: its
window-level key handler reads Tab as leaving the menu, moves the focus onto the popup once, and
on the next Tab closes it and refocuses the trigger. The panel is mounted right after the bell
(`getPopupContainer`), so the document order is the Tab order; the **Delete all**
[`Popconfirm`](#popconfirm) is mounted inside the panel too, because the panel closes when the focus
leaves it. And the wrapper around both keeps Tab key
events from reaching that handler. A new control in the panel must be a real `<button>`; one that
disappears or is disabled when used must hand its focus on as above, and one that opens a popup
must mount it beside itself. Do not let the panel render into `document.body` again: that puts
every control in it out of reach of Tab.

---

## API Access Governance pages (AF-500)

The `apigov` UI lives under `src/pages/apigov/` with API modules `src/api/apiConnectors.ts` and
`src/api/apiRequests.ts`, plus `src/api/apiCallTemplates.ts` for call templates (#981) (TanStack Query key factories mirroring `queries.ts`/`datasources.ts`),
types in `src/types/api.ts`, and protocol/auth/schema-type enum labels in `src/utils/enumLabels.ts`
(`apiProtocolLabel` / `apiAuthMethodLabel` / `apiSchemaTypeLabel`). All visible strings are `t()`-keyed
under `apiGov.*` in every registered locale.

| Route | Page | Notes |
|-------|------|-------|
| `/api-connectors` | `ApiConnectorsListPage` | Admin list of connectors (protocol / auth — with a warning *Stale* `CredentialsStaleTag` when `credentials_stale` (#1020; tooltip gives `credentials_rotated_at` and the age in days) / schema / **health** (#896 — the `last_probe_status` pill via `apiConnectorHealthColor`, `—` while unmonitored or `UNKNOWN`) / active, plus a *Limits* column — `ApiConnectorLimitsBadge`, #974, see the settings row) with Skeleton + EmptyState; "New connector" CTA. Its form starts with AI analysis on, or off with a hint when the organization has no AI configuration (#580); a switch the admin already touched is left alone. |
| `/api-connectors/:id/settings` | `ApiConnectorSettingsPage` | Create/edit form (protocol, base URL, auth method + credential fields, a `default_headers` key-value editor and a `trace_header_mapping` editor (#517), governance toggles incl. AI analysis / text-to-API switches and an **AI-config `Select`** — required when either AI feature is on, mirroring the datasource wizard — plus a **Review-plan `Select`** (AF-579; options from `GET /review-plans`, `allowClear`, same UX as the datasource wizard — clearing it sends `clear_review_plan: true` on save so the assignment is unset, and the hint notes that a connector without a plan defaults to a single approval), schema ingestion with three modes — paste / file upload / `sourceUrl` (#517) — plus a collapsible **import-filter** section (AF-614: exclude/include path globs, exclude verbs, exclude operation-id globs, exclude tags, and an "exclude deprecated" checkbox, all mirroring the backend's 100-entry / 200-character caps) with a **Preview** button (`POST .../schemas/preview`) that reports "Keeps K of N operations" and lists what would be dropped before committing, an "N of M operations imported" result line after upload, and a per-row **Edit filter** modal (`PUT .../schemas/{schemaId}/filter`) that re-edits the filter without re-uploading the document — + parsed-operation explorer, a **Variables** tab (AF-613: `ApiConnectorVariablesTab` — per-connector dynamic variables for request signing / nonces / timestamps, with a kind-driven form that shows only the fields the kind uses, an MD5 warning, up/down reorder because evaluation order is observable, a write-only secret field that is never round-tripped, and an `overridable` switch disabled for secret-bearing kinds to mirror the server rule), and the per-user "Share with team" permission grants (`can_read`/`can_write`/`can_break_glass`/`can_override_variables`/`expires_at`/`allowed_operations`/`restricted_response_fields`), a **Routing policies** tab (#1330, `?tab=routing`: `ApiConnectorRoutingPoliciesTab` + the pure `apiRoutingPolicyForm.ts`, API module `src/api/apiRoutingPolicies.ts` — a table of the connector's policies plus the organization-wide ones tagged *Global*, and a named modal form `api_routing_policy` whose six condition fields map 1:1 onto the wire shape; `PUT` sends the `version` last read, a refused save keeps the modal open and refetches the list, and a policy carrying `unknown_condition_keys` is flagged in the table and in the modal; a link jumps to *Simulate*), and a **Simulate** tab (#1066: `ApiConnectorSimulateTab` — the API-call decision trace through the shared `DecisionTraceView`; see "Access simulation and decision traces"). The active tab lives in `?tab=` (`TAB_KEYS`, unknown values fall back to *Configuration*) so the drift notification lands on `?tab=drift` (#896). **Schema refresh, drift and health (#896):** a **Drift** tab after *Operations* (`ApiConnectorDriftTab` — findings `Table` with a status `Select` (OPEN / ACCEPTED / DISMISSED; a `Select`, not `Segmented`, so Playwright can drive it), kind pill via `apiDriftFindingKindColor`, a before → after summary built from the finding's `before` / `after` operations, an advisory affected-grants link that switches to *Permissions*, and *Dismiss* behind a `Popconfirm`; then one card per URL-sourced schema with *Refresh now* (reports "unchanged", "N findings", or that new read operations were auto-accepted — #1329) and its revisions, *Accept revision* behind `modal.confirm` naming the operation delta, offered on every revision but `current_revision_id`). Mutations invalidate `apiConnectorKeys.findings` / `.schemas` (the prefix of `.revisions`) / `.operations` / `.detail`, so the Operations tab re-reads only after an accept. `ApiConnectorHealthBadge` sits in the `PageHeader` actions (`apiConnectorKeys.health`; "Not monitored" when `health_check_interval_minutes` is unset, else status + last probe, a `Drawer` with the 20 recent checks). The config form gains `health_check_interval_minutes` (`min: 1`, empty sends `clear_health_check: true`); the URL schema source gains `refresh_interval_minutes` (`min: 1`, sent only for a URL upload), the schemas table an *Auto-refresh* column (`last_refresh_error` in danger text) and an *Auto-refresh* modal (`PUT …/refresh-policy`; its *Auto-accept added read operations* checkbox shows a grant-widening `Alert` while ticked, and the row's summary adds "· auto-accepts additions" — #1329; revisions the opt-in accepted carry an *Auto-accepted* tag on the Drift tab). **Limits & budget (#974):** a last tab, `ApiConnectorLimitsTab` (`?tab=limits`) — a named `connector-limits` form for `calls_per_minute`, `calls_per_day` (integers, `min: 0`), `per_user_share_percent` (`min: 0, max: 100`) and `cost_per_call` / `monthly_budget` edited in unlabelled *units* (`precision={6}`, converted through `utils/micros.ts` `toMicros`/`fromMicros`); it always submits all five, an empty field as `0` (clears → unlimited), never `null`, and invalidates `apiConnectorKeys.detail` + `.lists()` and the connector's usage queries. Under it a usage panel reads `GET /api-connectors/{id}/usage` through `api/apiConnectorUsage.ts` (`apiConnectorUsageKeys`) with a *This month / 7 / 30 / 90 days* `Segmented` (`utils/connectorUsage.ts` builds the inclusive UTC date window and the zero-filled rows): a Bklit area chart of calls / failed / throttled coloured from `statusColor`, and a ring for `budget_used_percent` with a *Budget exceeded* tag at ≥ 100 % (plain month-to-date spend when the connector has no budget or price, an *empty* state only when every zero-filled day has no activity) — copy says the budget never blocks calls. The connector list gains a *Limits* column (`ApiConnectorLimitsBadge`: "N / min · N / day" with share/price/budget in a tooltip, `—` when all five are unset), rendered from the list row only — no per-row usage call. On `/api-requests/:id` an `APPROVED` request with `throttled_until` shows a *Rate limit* item ("Queued — retries at …", plus the throttle count above 1) — never a new status or colour — and its submitter gets *Cancel* (as for a scheduled `APPROVED` request); an execute answered `429 API_CONNECTOR_QUOTA_EXCEEDED` (`apiQuotaExceededBody`) shows the server `detail` plus the limit kind (`apiQuotaWarning`) as a `message.warning` and refetches the request — on the detail page and the `/api-requests` row's *Execute* alike. `/api-requests` marks such a row with an `HourglassOutlined` (`aria-label` "Queued by a connector rate limit"). AntD `Form`; validation parity with the backend DTOs. The "New connector" modal on `/api-connectors` carries the same AI-analysis/text-to-API/AI-config and review-plan fields plus a `default_headers` editor. **Credentials (#1020):** both the modal and the *Configuration* tab mount `components/apigov/ConnectorCredentialFields.tsx` beside `Oauth2ConnectorFields`. Static methods bind `credentials.<key>` with exactly the keys `ApiConnectorAuthApplier` reads (`header-name` + `api-key`, `token`, `username` + `password`, `header-name` + `header-value`; the server's header-name default is the placeholder). `MTLS` binds `mtls_client_cert_pem` / `mtls_client_key` as PEM textareas — never `Input.Password`, which strips a pasted PEM's line breaks — with both-or-neither and `-----BEGIN` rules (the key may instead be a secret reference) and, once stored, a read-only summary of subject, SHA-256 fingerprint and `not_after` tagged *Expires soon* within 30 days or *Expired* (`certExpiryTone`). Secrets are write-only: a "Configured" tag or the leave-blank hint, plus the reference syntax of each enabled store and `secretReferenceRule` — the shared `datasources.secret_ref.*` strings via `utils/secretReference.ts`, fed by `hooks/useApiConnectorSecretProviders.ts` (`GET /api-connectors/secret-providers`, `apiConnectorKeys.secretProviders()`, 10-minute `staleTime`); the three OAuth2 secrets get the same rule. Because the server replaces the credential map wholesale and clears an mTLS pair sent blank, `utils/connectorCredentials.ts` (`buildCredentialsPayload` / `buildMtlsPayload`) **omits** both unless a secret was typed, and a static credential is all-or-nothing client-side: once any of its fields is typed (always, in rotate mode) every field is required — the plain `header-name` / `username` is never returned, so a secret sent alone would store a map without it (a reset header name, a Basic login with no username). After an auth-method switch the fields show neither *Configured* nor the keep hint, since the stored map belongs to the old method. Under the fields a *Credentials* line shows "Last rotated" from `credentials_rotated_at` and a **Rotate credentials** button (hidden for `NONE`) that opens `RotateCredentialsModal` — its own named form (`name="rotate-credentials"`, so field ids never collide with the settings form) with the stored method's credential fields — every field of a static credential, both mTLS boxes, or only the OAuth2 secrets for the stored grant type (`mode="rotate"`, all required), posting `POST /api-connectors/{id}/rotate-credentials` and invalidating `apiConnectorKeys.detail(id)` + `.lists()`; errors go through `showApiError`. The `PageHeader` repeats the *Stale* tag. **Pagination (#981):** REST connectors get a *Default pagination* section in the config form (`ApiPaginationFields`, form values under the `pagination` prefix). `paginationDefaultsPatch` sends it only when it changed, and as `{}` to clear it, so an unrelated save leaves it alone. The *Operations* tab has a *Pagination* column with the strategy and its source (own setting / connector default), and a button that opens `ApiOperationPaginationModal` (`name="api-operation-pagination"`), prefilled with the config in effect. *Remove* shows only for an operation's own setting. A write operation gets a warning, because its own config applies whatever the call sends, so each page repeats the write. The pure mapping is in `components/apigov/apiPaginationForm.ts`. The page limit has no upper bound in the form, because the operator sets it: the server's `422` detail is shown instead. |
| `/api-editor` | `ApiEditorPage` | Connector picker → the shared **`ApiAuthoringPanel`** (`components/apigov/ApiAuthoringPanel.tsx` + `useApiAuthoring.ts`, #559): searchable+sorted operation `Select` from the parsed catalog auto-filling verb/path (or free-form verb + path) → a Postman-style request composer (`ApiRequestComposer`: Params / Headers / Body tabs — plus a **Variables** tab (AF-613) shown only when the connector declares dynamic variables, listing the available `{{name}}` placeholders and offering per-request overrides for the ones marked overridable; body modes none/raw/x-www-form-urlencoded/form-data/binary with file uploads read to bounded base64; the connector's default headers shown read-only) → AI risk preview (`POST /api-requests/analyze`; a tag with the risk level and score) and the "describe the call in plain English" text-to-API box (`POST /api-requests/generate`, shown only when the connector has a schema, `text_to_api_enabled` and an `ai_config_id`). *Analyze* needs `ai_analysis_enabled` and an `ai_config_id`; otherwise it is disabled and the card says why (#580). The page keeps the connector select, optional scheduled-run `DatePicker` (#517), justification, and submit; the group builder's `GroupMemberEditDrawer` mounts the same panel for API steps — without the Variables tab, since the group-item wire shape carries no overrides (AF-613). `?resubmit=<id>` fills the page in from one of the caller's own declined requests (#1458, [below](#resubmitting-an-api-request-1458)) and wins over `?template=`. `?template=<id>` prefills the page from a call template; *Call templates* sits in the header, *Save as template* beside *Submit for review*, and `RecurrencePicker` next to the `DatePicker` (each clears the other) — see [API call templates and recurring requests](#api-call-templates-and-recurring-requests-981). |
| `/api-call-templates` | `ApiCallTemplatesPage` | Saved API calls (#981), `QUERY_SUBMIT_DML`: debounced search, visibility `Segmented` and connector `Select`, all filtered and paged on the server. Row actions: *Use template* → `/api-editor?template=<id>`, *History*, and *Delete* when `editable`. A row click opens `ApiCallTemplateDetailDrawer`. |
| `/api-requests` | `ApiRequestsListPage` | API requests aligned with the Query History page: a filter bar (search, status, connector, verb, risk, submitter, trace id, span id, date range; #517), a **Submitter** column, `StatusPill`/`RiskPill`, server-side pagination + filtering (`status`/`connector_id`/`verb`/`trace_id`/`span_id`/`from`/`to`; risk + free-text incl. submitter email filtered client-side), an hourglass icon on an `APPROVED` request queued by a connector rate limit (#974), and row click → detail. A recurring icon marks a series, and *Execute* is hidden on a series or an occurrence, which only the scheduler runs (`canExecuteManually`, #981). |
| `/api-requests/:id` | `ApiRequestDetailPage` | Responsive card layout: status (`StatusPill`) + AI risk (`RiskPill`), connection/response metadata in a reflowing `Descriptions` (incl. submitter, trace id, span id; #517), justification / **variable-overrides** (AF-613; the signing inputs the submitter supplied, never the resolved outputs) / AI analysis (always shown: the summary, *awaiting* while `PENDING_AI`, or that none was performed — #580) / error cards, the size-capped field-masked response snapshot with a **Download full response** button (`GET /api-requests/{id}/response`, #517), and the review-decisions table with a **Reviewer** column (name, role, on-behalf-of tag). While the response carries `review_progress` (#1360) an `ApprovalTimeline` above the table shows one *Human review* step — "N of M approvals" plus a row per decided and awaited approver — built with the helpers in `utils/reviewApprovers.ts` that the query timeline (`buildTimelineStages`) also uses. A reviewer/admin viewing a `PENDING_REVIEW` request they didn't submit gets inline **Approve / Reject** actions via a shared comment modal (#567, self-approval blocked server-side), mirroring the API tab of the review hub (`ApiReviewsTab`) so the request is actionable from where the reviewer lands. **Replay (#888):** the submitter of a terminal request (`EXECUTED` / `FAILED` / `REJECTED` / `TIMED_OUT` / `CANCELLED`) gets a **Replay** header action and a confirm modal; `POST /api-requests/{id}/replay` creates a new governed submission, a second toast reports `dropped_variable_override_count` when non-zero, and the page navigates to the new id. The button is hidden for everyone else because the endpoint is submitter-only (a non-submitter would always get `404`); grant and catalog checks stay server-side, errors through `apiReplayErrorMessage`. **Edit and resubmit (#1458):** the submitter of a declined request (`REJECTED` / `TIMED_OUT` / `FAILED` / `CANCELLED`, and not one run of a series) also gets a button to `/api-editor?resubmit=<id>`, and `ResubmissionLinks` under the header card names the request this one replaces and the one that replaces it. `NudgeReviewersButton` sits in the action row while the response carries `nudge_available_at`. **Compare to previous run (#888):** an `EXECUTED` request with a stored snapshot renders `ApiResponseDiffCard` — `GET /api-requests/{id}/diff` keyed on `apiRequestKeys.diff(id, against)` (nested under the detail key, so the page's refresh invalidates it), `retry: false`, `404` → empty state, `422` → unsupported / incompatible note with the server `detail`. It shows the status-code pair, `DeltaBadge` duration and size deltas, added / removed / changed counts, an entries table (kind via `apiResponseDiffKindLabel` + `apiResponseDiffKindColor`), truncation alerts, a caption that the diff covers the full stored masked bodies (so a masking-policy change shows as `CHANGED`), a link to the previous run, and a side-by-side `MergeDiffView` of the two bounded previews (`json()` for JSON, plain text for XML). An `Input.Search` sets `against` to another request id — it only changes the query key. A throttled `APPROVED` request shows a *Rate limit* item (*Queued — retries at …*), and a `429 API_CONNECTOR_QUOTA_EXCEEDED` from *Execute* is a `message.warning`, not an error (#974 — detail in the `/api-connectors/:id/settings` row). A recurring series shows its state, its occurrences and *Cancel series*; a paginated fetch shows *Pages fetched* with the stop reason (#981). |
| `/api-reviews` | *redirect* → `/reviews?tab=api` | Since #772 the API review queue is the **API requests** tab of the unified review hub (`ApiReviewsTab`, `pages/apigov/`): the same filter bar (search, connector, verb, risk) + pagination, the **Overrides** badge column (AF-613) flagging requests that override connector variables, and approve/reject via a comment modal (self-approval blocked server-side). The legacy URL redirects into the tab. A recurring request carries a *Recurring* tag with its rule and end time, and the approve dialog says that one approval covers every run (#981). |

Navigation entries are added to `components/common/Sidebar.tsx` (Connections → **API**: connectors;
Workflow → **API**: API editor / requests), role-gated like the rest of the nav; API reviews live in
the unified `/reviews` hub since #772.

## Request chaining & grouping pages (AF-501)

The grouped-request UI lives under `src/pages/requestGroups/` with the API module
`src/api/requestGroups.ts` (TanStack Query key factories mirroring `queries.ts`/`apiRequests.ts`),
types (`RequestGroup`, `RequestGroupItem`, the three enums) in `src/types/api.ts`, and enum labels
`requestGroupStatusLabel` / `requestGroupItemStatusLabel` / `targetKindLabel` in
`src/utils/enumLabels.ts`. All visible strings are `t()`-keyed under `requestGroups.*` in every
registered locale.

| Route | Page | Notes |
|-------|------|-------|
| `/request-groups/new` | `GroupBuilderPage` | Build a bundle: add steps rendered as **compact summary cards** (`GroupMemberCard` — sequence, kind, target, one-line preview, risk, incomplete warning) whose **Edit** action opens `GroupMemberEditDrawer` — the full-parity authoring surface (#559). QUERY steps mount the shared `QueryAuthoringPanel` (the `/editor` surface: `SchemaTree` + schema autocomplete, syntax toggle, format, AI analyze + `AiHintPanel`, dry-run + `DryRunPanel`, text-to-SQL, query templates); API steps mount the shared `ApiAuthoringPanel` (the `/api-editor` surface: operation picker auto-filling verb/path, the full `ApiRequestComposer` — params / headers / body types / form-data / file — AI analyze risk preview, text-to-API). Drag-reorder the steps with `@dnd-kit` (already used for dashboard widgets), an **aggregate risk badge** (max of members), a `continueOnError` toggle, an optional scheduled-run `DatePicker`, then submit the whole bundle. Only **active** datasources / permitted connectors are selectable; validation parity with the backend DTOs. |
| `/request-groups/:id/edit` | `GroupBuilderPage` | Re-open an **own `DRAFT`** group in the builder (#559): hydrates name/description/steps — including each API step's full saved composition (headers, params, body, form fields) from the detail response — and saves via `PUT`. Non-DRAFT or foreign groups redirect back to the detail page with a warning. Reached via the detail page's **Edit** button (own DRAFT only). |
| `/request-groups` | `RequestGroupListPage` | The caller's grouped-request history (admins see all) — filter bar (status), `StatusPill`, server-side pagination, row click → detail. |
| `/request-groups/:id` | `RequestGroupDetailPage` | Status (`StatusPill`) + aggregate `RiskPill`, and the **ordered step-by-step progress** (running / done / failed / skipped) updating live via the `request_group.status_changed` / `request_group.item_executed` WebSocket events. Each step is an **expandable panel** (`RequestGroupMemberPanel`, AF-531): collapsed = one-line header (sequence, kind, status/risk pills, duration, inline SQL/path preview); expanded = `DetailCard` sections mirroring the individual detail views — the request (`SqlBlock` for queries, verb + path for API calls), the **full embedded AI analysis** (summary + `IssueCard`/`OptimizationCard` lists, provider/model, failed state), and the error block. An API step whose stored response is incomplete (`response_truncated`) carries the same *Truncated* tag as `ApiRequestDetailPage`, in its header; expanded, a *Response* card says so and, for a paginated call, gives the page count and stop reason. Above the steps an `ApprovalTimeline` shows the group's single *Human review* step (#1362), built by `buildGroupTimelineStages.ts` with the shared `utils/reviewApprovers.ts` helpers: a row per recorded decision — "Name (Role) — Status" — and, while `PENDING_REVIEW`, "N of M approvals" plus a row per approver `review_progress` still awaits (a named user, or "Any <role>"). The decided rows stay after review ends; a group nobody reviewed shows no timeline. An approval that leaves the group in review pushes no realtime event, so those rows update on reload. Eligible reviewers can open the page too; **Cancel** is offered to the submitter only and **Execute** to the submitter or a `QUERY_ADMIN` holder. |

The **review queue** shows a group as **one expandable element** — the members and their per-member
risk inside; the reviewer acts once per stage on the bundle (optimistic approve/reject like the existing
queue). `useWebSocket` maps `request_group.status_changed` / `request_group.item_executed` to
`queryClient.invalidateQueries`. Navigation entries are added to `components/common/Sidebar.tsx`
(Workflow → **Request groups**), role-gated like the rest of the nav.

## Schema change governance pages (#883, epic #870)

The UI for [20-schema-change-governance.md](20-schema-change-governance.md) lives under
`src/pages/schemaChange/` with its shared pieces in `src/components/schemaChange/`
(`PromotionLadder`, `LadderStrip`, `StatementListEditor`). One API module, `src/api/schemaChange.ts`,
owns the `schemaChangeKeys` factory; the ladder and promotions keys nest under a set's detail key,
so invalidating `detail(id)` refreshes all three after a promote or cancel. Pure helpers — the
freeze predicate, the 422 → per-statement problem mapping, drift reason-code parsing and grouping,
and the blocked-rung sentence — are in `src/utils/schemaChange.ts`; enum labels and colour triples
in `enumLabels.ts` / `statusColors.ts`. Strings are keyed under `schemaChange.*` (enum values under
`enums.schema_*`) in every locale.

| Route | Page | Notes |
|-------|------|-------|
| `/schema-change-sets` | `SchemaChangeSetListPage` | Filter by pipeline and status; each row shows the statement count and a `LadderStrip` (one chip per environment, coloured by rung state, reason on hover — one ladder read per row, cached under the set's key). *New change set* modal: pipeline + name (3–255) + description (≤ 2000), mirroring `CreateSchemaChangeSetRequest`. Skeleton, error, empty and filtered-empty states. |
| `/schema-change-sets/:id` | `SchemaChangeSetDetailPage` | `StatementListEditor` — an AntD `Form.List` of SQL editors with `@dnd-kit` drag-to-reorder; rules mirror `SchemaChangeSetStatementRequest` (required, ≤ 100 000 chars) plus the statement cap (the default of `ACCESSFLOW_SCHEMACHANGE_MAX_STATEMENTS`, 50 — the server enforces the configured value). A refused save maps `statementIndex` / blocking `findings` onto the statements they name; the `WARN` findings of a successful save stay on their statements until the list changes. A frozen (any non-`FAILED`/`CANCELLED` promotion) or archived set renders read-only with an `Alert` naming the reason — and so does a set whose promotions failed to load, since the freeze cannot be known. The ladder polls every 10 s while a rung is `IN_PROGRESS`, and a refused promote/cancel/save re-reads the set. `PromotionLadder` renders `GET /schema-change-sets/{id}/ladder`: the `PROMOTABLE` rung gets a confirmed *Promote*, an open `PENDING`/`IN_REVIEW` promotion a *Cancel*, an `APPROVED` one a note that it can no longer be cancelled, and every `BLOCKED` rung its reason. Edit details / archive / delete (delete hidden once frozen). |
| `/schema-drift` | `SchemaDriftPage` | Filters pipeline / environment / status (default `OPEN`). One card per bound environment: the newest scan's summary, *Scan now* (the scan list polls every 5 s while a scan is unfinished), the findings table (object path, kind, expected vs actual, status, first/last seen, *Acknowledge*). A `applicable = false` scan renders "Not supported for this engine" with its localized reason — never the "no drift" text — and a scan that recorded a baseline reason renders "Nothing was compared". Findings of an environment no longer on any ladder stay visible. One page (100) of findings and of scans is read; a larger result says so. When polling sees a scan finish, the findings are re-read. |

Pipelines and environment names come from `GET /schema-change-pipelines`, not
`/deployment-pipelines` — the latter needs `DEPLOYMENT_PIPELINE_MANAGE`. Navigation: Workflow →
**Schema changes** → `Change sets` and `Schema drift`, both on `SCHEMA_CHANGE_MANAGE`; the routes
carry the same `AuthGuard`. A `SCHEMA_DRIFT_DETECTED` notification opens `/schema-drift`, and
`websocketManager` maps `schema_change_promotion.status_changed` (pushed to the promoter) onto the
set's detail key and the list. All three page headers carry `docsAnchor="cfg-schema-changes"` (#884).

## Deployment governance pages (#696, epic AF-682)

The deploygov UI lives under `src/pages/deployments/` (user surface) and
`src/pages/admin/deployments/` (admin surface), with heavy settings tabs extracted to
`src/components/deployments/`. API modules: `src/api/deploymentPipelines.ts`,
`deploymentRequests.ts`, `deploymentReviews.ts`, `deploymentFreezeWindows.ts`,
`deploymentRoutingPolicies.ts`, `deploymentVersions.ts`, `deploymentMetrics.ts` (TanStack Query key factories mirroring
`apiConnectors.ts`; `deploymentVersionKeys` is its own root rather than a leaf on
`deploymentPipelineKeys`, because the org-wide matrix is a top-level org resource with no pipeline
id; `deploymentMetricKeys` follows the same rule for the metrics reads). Types in `src/types/api.ts` (`DeploymentPipeline`, `DeploymentRequest`,
`DeploymentFreezeWindow`, `DeploymentRoutingPolicy`, `DeploymentEnvironmentVersion`,
`DeploymentVersionHistoryEntry`, `DeploymentMetrics`, `DeploymentEnvironmentMetrics`, …; request status reuses `QueryStatus`, risk reuses `RiskLevel`,
so `StatusPill`/`RiskPill` are reused unchanged). Enum labels `pipelineProviderLabel` /
`freezeBehaviorLabel` / `deploymentOutcomeLabel` / `verificationStatusLabel` / `verificationCheckKindLabel` / `verificationSampleSourceLabel` (#1331) / `verificationComparatorLabel` / `leadTimeSourceLabel` / `deploymentRollbackReviewStatusLabel` /
`isoWeekdayLabel` in `src/utils/enumLabels.ts`; outcome/rollback/verification colors and `driftColor` in
`src/utils/statusColors.ts`. All visible strings are `t()`-keyed under `deploygov.*` in every
registered locale.

| Route | Page | Notes |
|-------|------|-------|
| `/deployments` | `DeploymentListPage` | Deployment requests (non-reviewers are server-scoped to their own submissions). Filter bar: status, pipeline, environment name, exact version; server pagination, forced `created_at DESC` (no sortable columns). The pipeline filter is built from the loaded rows unless the caller holds `DEPLOYMENT_PIPELINE_MANAGE` — a `DEPLOYMENT_REVIEW`-only user cannot call `GET /deployment-pipelines`. Row click → detail. A **Drift** column (#743) reads the per-pipeline matrix through one `useQueries` fan-out over the distinct `pipeline_id`s on the page (keys shared with the detail page, so revisits are cache hits; a 404 leaves those rows unbadged) and badges **only** the request that is currently live on its environment (`current_request_id === row.id`) — drift describes the environment now, so badging a superseded historical request would mislead. A **Ticket** column (#994) shows the linked change ticket through `ChangeTicketLink` (its key, linked to the ticket URL in a new tab when one is stored, plain text otherwise) with an approved / rejected decision tag, and `—` when the row has none. The **Outcome** cell (#1027) adds a `verification <status>` tag once `verification_status` leaves `PENDING`, because a breach leaves `outcome = SUCCEEDED` — except `SKIPPED`, which would tag every deploy to an environment without checks. |
| `/deployments/:id` | `DeploymentDetailPage` | Metadata `Descriptions` (version, commit, artifact, CI-run link, external run id, submitter, reason, schedule), AI risk card (`RiskPill` + summary), approvals progress + decisions table, request `metadata` JSON block, and an `ApprovalTimeline` fed by the pure `buildDeploymentTimelineStages.ts` (submitted → AI → review → scheduled → release → outcome, incl. the `EXECUTED → FAILED` outcome flip). The review step lists approver rows — "Name (Role) — Status" — built with the shared `utils/reviewApprovers.ts` helpers (#1361): every recorded decision, plus, while `PENDING_REVIEW`, the approvers `review_progress` still awaits (a named user, or "Any <role>"); the decisions table's Reviewer column shows the role too. An approval that leaves the request in review pushes no realtime event, and reviewers get none at all, so those rows update on reload. While `APPROVED`, the page calls `GET /deployment-gate?request_id=` for the **releasability banner** (releasable / held-by-freeze with reason / scheduled); a gate 404 hides the banner silently. The submitter can cancel via `Popconfirm` while cancellable, and nudge the reviewers (#1458, `NudgeReviewersButton`) while the response carries `nudge_available_at`. **Approve / Reject (#770)** sit in the same action row, driven solely by the response's `can_review` flag — the server's answer to the decision guard, because eligibility is not derivable from this payload (`review_progress` lists the awaited rules but is advisory) and a `DEPLOYMENT_REVIEW`-only gate would offer a button the backend then refuses. They carry their own copy of the queue's comment modal (≤2000 chars — a third inline copy alongside `DeploymentReviewTabs`' two, matching how `ApiRequestDetailPage` duplicates its own queue's; there is no shared component) and invalidate the detail, list and review-queue keys on success. Where `can_review` is false no **decision** control renders at all — not a disabled one, unlike the queue — and the submitter of a `PENDING_REVIEW` request gets `deploygov.reviews.selfSubmissionHint` beside their Cancel button. A **Drift** row (#743) joins the pipeline matrix by environment: the drift chip when this request is the environment's live deploy, otherwise a muted "Superseded — {environment} now runs {version}"; a matrix 404 hides the row entirely, same treatment as the gate. A **Change ticket** card (#994) renders when the request's environment has `change_ticket_required` or a ticket is already linked: the `ChangeTicketLink`, the ticketing system label, and the ticket's status with its resolution when present — or "No change ticket linked yet". The releasability banner gains two states from the gate response: *waiting for the change ticket* (info) while no linked ticket is approved, and *the change ticket was rejected* (warning). **Post-deployment verification (#1027):** once `verification_status` leaves `PENDING`, a *Verification* row (status tag, beside drift — the matrix's unchanged "current" says nothing about health), a *Verification* card (the request's `verification_snapshot` window / interval / threshold, started / finished, detail, and the samples table — since #1331 with a *Source* column (*Scheduled check* / *Pipeline*), a pushed sample's step key under its check name, and the snapshot's pipeline failure threshold — from `GET /deployment-requests/{id}/verification-samples` under `deploymentKeys.verification(id)`, a child of the detail key) and a timeline stage after the outcome stage. The detail query and the samples query both refetch every 10 s only while `RUNNING`, because a breach pushes no WebSocket event to non-submitters, and the samples are invalidated once more when the status leaves `RUNNING` (the two polls tick independently). A `SKIPPED` request with no `verification_snapshot` was never sampled: no card, no samples request, and the row carries the reason, which `verificationDetailText` translates from the backend's machine tokens (`no verification configured`, `outcome:<OUTCOME>`). `FAILED` adds an error callout — "verification failed — the release is still running … AccessFlow did not roll back" — which becomes a warning saying the pipeline reported a rollback once `outcome` is `ROLLED_BACK` (the #1025 carve-out), and the release stage keeps reading as released (`executionFailed` is `FAILED` with no outcome only). **Linked changes (#1035):** `components/deployments/LinkedChangesPanel` renders the request's `linked_queries` (sequence, `QueryTypePill`, datasource, `StatusPill` — a muted *No longer exists* chip for a deleted query — and a link to `/queries/:id`) below the approvals card, with an "N of M ready" count from the gate's own rule (`linkedQueries.ts`: `APPROVED` or `EXECUTED`), then the ids still pending and — in the danger tone — the ids that can never become ready (`isLinkedQueryDeadEnd`: a terminal status or a deleted query) — both notes only while the request is `PENDING_REVIEW` or `APPROVED`, since they speak about the gate; no links, no card. The banner says *waiting for its linked queries* when that is what holds the gate. |
| `/deployment-reviews` | *redirect* → `/reviews?tab=deployments` (or `?tab=rollbacks`) | Since #772 the two `DEPLOYMENT_REVIEW`-gated queues are tabs of the unified review hub (`pages/deployments/DeploymentReviewTabs.tsx`). **Deployments** (`PendingDeploymentsTab`): queue rows (pipeline/environment/version/risk/approvals/schedule) with approve/reject via a shared comment modal (≤2000 chars); own submissions render disabled buttons with a tooltip (self-approval is also blocked server-side with 409). **Rollbacks** (`RollbackReviewsTab`, `?tab=rollbacks`): the mandatory post-rollback acknowledgements — status filter, outcome detail, acknowledge with optional comment (idempotent; self-ack 409), link to the deployment. The legacy URL (with or without `?tab=rollbacks`) redirects into the matching tab. |
| `/deployment-versions` | `DeploymentVersionsPage` | Org-wide version matrix (#743) — one row per environment deployed at least once: pipeline (linking to the per-pipeline matrix), environment + tag chips, current/previous version, deployed-at, last outcome + rollback badge, drift badge. Filters: pipeline, tag, environment name, and a drift tri-state (`Any` / `Behind latest only` / `Up to date only` → `drifted` `undefined`/`true`/`false` — the "up to date" case is why the api module guards on `typeof … === 'boolean'` rather than truthiness). Guarded any-of `DEPLOYMENT_PIPELINE_MANAGE` / `DEPLOYMENT_REVIEW` / `QUERY_ADMIN`, mirroring the controller's `hasAnyAuthority`. Tag options come from the loaded rows, so the list collapses to the selected tag until cleared (the selection is pinned so it cannot vanish from its own `Select`). Empty with no filters ⇒ `EmptyState`; empty with filters ⇒ the table's `emptyFiltered` text. |
| `/deployment-versions/:pipelineId` | `PipelineVersionsPage` | The per-pipeline matrix as a standalone route (#743), **deliberately unguarded** — the server answers 404-never-403, which is what gives a `can_trigger`-only user (who cannot reach the admin settings page, and cannot call `GET /deployment-pipelines` to pick from) a reachable surface. Entry points: the pipeline column on `/deployment-versions`, and a "Version matrix" button beside the pipeline filter on `/deployments`. Wraps the same `PipelineVersionsTab`; a matrix read that answers 404 renders the shared not-found state (#1510). |
| `/deployment-metrics` | `DeploymentMetricsPage` | DORA + approval-SLA metrics (#987) over the #984 read API — the page never derives a metric, it only formats (`deploymentMetricsFilters.ts`: presets → `[from, to)` UTC-day windows via `trendsFiltersForRange`, a custom `RangePicker` capped at 366 days like the backend, seconds → `formatDurationCompact`, rates → `Intl` percent, missing values → `—`). Body is the shared `components/deployments/DeploymentMetricsPanel`: `MetricTile` row (frequency, lead time p50/p95 with the `lead_time.source` caption, change failure rate with the `unreported` caveat, time to restore + open incidents, approval latency, timeout rate, break-glass count), a Bklit `AreaChart` of `daily` (deployments / failed / rolled back), a `RingChart` of failed + rolled back over executed with the rate in `RingCenter`, and the per-environment breakdown table from `GET /deployment-metrics/environments` (pipeline links to `/deployment-versions/:pipelineId`). Filters are `Select`s, never `Segmented`: period, environment (options from the breakdown, read without the environment filter so they do not collapse; the table rows are narrowed in memory), and a pipeline picker only for `DEPLOYMENT_PIPELINE_MANAGE` (`GET /deployment-pipelines` is admin-only). Empty when `deployment_frequency.total === 0`. Guarded any-of `DEPLOYMENT_PIPELINE_MANAGE` / `DEPLOYMENT_REVIEW` / `QUERY_ADMIN`. |
| `/deployment-metrics/:pipelineId` | `PipelineMetricsPage` | The same panel fixed to one pipeline (#987), **deliberately unguarded** like `PipelineVersionsPage` — the per-pipeline endpoint is 404-never-403 and open to `can_trigger`. Reached from the "Metrics" button beside "Version matrix" on `/deployments`; environment options come from the pipeline's version matrix, and there is no breakdown table (that endpoint needs a functional permission). The pipeline settings page carries the same panel as its *Metrics* tab (`?tab=metrics`). |
| `/admin/deployment-pipelines` | `DeploymentPipelinesPage` | `DEPLOYMENT_PIPELINE_MANAGE`-gated CRUD list (name, copyable id, provider label, repository, AI toggle, active tag) + create modal (name 3–255, provider, repository URL ≤2048, project ref ≤512, review plan, AI toggle + AI config — validation parity with `CreateDeploymentPipelineRequest`). Create navigates straight into settings. |
| `/admin/deployment-pipelines/:id` | `DeploymentPipelineSettingsPage` | The header subtitle carries the provider label plus the pipeline's full id as a `PipelineIdCopy` (#771) — the UUID every CI integration is configured with, previously readable only out of the address bar or the CI snippet. Tabs: **General** (edit form, `clear_review_plan`/`clear_ai_config` on unset, active switch); **Environments** (`PipelineEnvironmentsTab` — ordered list, per-env `tags` (a `Select mode="tags"` with parity validation against `@Size(max=10)` / element `@Size(max=32)`; both mutations always send an array, never null, because the server reads null as "leave unchanged"), `require_review`/`required_approvals`/review-plan overrides/`allow_break_glass`, and a **Requires change ticket** switch with a matching table column for `change_ticket_required` (#994); a **Post-deployment verification** section (#1027) — a switch revealing window / interval / threshold `InputNumber`s and a `Form.List` of up to ten checks whose type `Select` swaps HTTP fields (URL, expected status, body contains) for PromQL ones (Prometheus URL, query, comparator, threshold, no-data switch); form values ⇄ wire (minutes ⇄ ISO-8601, the other kind's fields dropped), the client rules (incl. `verificationUrlProblem`: http(s), a host, no userinfo, no query/fragment on a Prometheus URL) and `verificationInvalidMessage` — which turns the 422's `reason` / `checkName` into a translated sentence, since its `detail` is generic — live in the pure `verificationForm.ts`; off ⇒ `verification: null` on create and `clear_verification: true` on update; a *Verification* column shows the check count; since #877 the existing **Order** field gains a `{ type: 'number', min: 0 }` rule (parity with `@Min(0)`), is `required` in edit mode (the update path reads null as "leave unchanged", so a cleared value must not silently keep the old position) and takes its create prefill from the pure `environmentLadder.ts` (`max + 1`, `0` when empty — never the row count, which the unique `(pipeline, sort_order)` constraint would refuse), and a new **Database** `Select` over `listDatasources` is sent as `datasource_id` + `clear_datasource` (the `clear_review_plan` shape) and rendered as a table column that falls back to the raw id for a datasource deleted since binding); **Versions** (`PipelineVersionsTab` — the unpaginated per-pipeline matrix in server order, including never-deployed environments as `—` + a "Never deployed" chip, with a per-environment `EnvironmentHistoryDrawer`); **Metrics** (`DeploymentMetricsPanel` fixed to this pipeline, #987 — tiles and charts, no breakdown table); **Permissions** (`PipelinePermissionsTab` — user + group grant tables mirroring the connector-permission UI, capabilities `can_trigger`/`can_break_glass`/`expires_at`); **Freeze windows** (`PipelineFreezeWindowsTab` — the global list client-filtered to this pipeline + org-global rows ("Global" badge); one-off vs weekly-recurring editor with ISO-weekday multi-select, `HH:mm` time pickers, an IANA timezone select from `Intl.supportedValuesOf('timeZone')`, and a CSS-grid week-strip visualisation from the pure `freezeWindowCalendar.ts`); **Routing policies** (`PipelineRoutingPoliciesTab` — flat typed conditions (environments/providers/min-risk/version globs/day+time window), `required_approvals` required for `REQUIRE_APPROVALS`/`ESCALATE` and hidden for `AUTO_*`, priority conflicts surfaced from the 409); **Simulate** (`PipelineSimulateTab`, #1066 — the deployment decision trace at an optional hypothetical instant `at`, with the gate's `releasable` verdict in a banner above the shared `DecisionTraceView`); **CI setup** (`CiSnippetPanel` — copyable GitHub Actions / GitLab CI / Azure Pipelines / curl snippets from `ci-templates/`, pipeline id and origin pre-filled). The nine-tab strip is synced to `?tab=` (unknown values fall back to `general`), which makes a tab linkable and the e2e deterministic on an overflowed strip. Pure form logic lives in `freezeWindowForm.ts` / `deploymentRoutingPolicyForm.ts` / `versionMatrix.ts` / `environmentLadder.ts` / `verificationForm.ts` (coverage-listed). |

Live refresh: the backend pushes `deployment.status_changed` to the **submitter** on every
transition; `websocketManager.invokeDefault` invalidates the deployment detail (incl. its gate
child key), list, and review queue. Reviewer queues refresh off `notification.created` — a
`DEPLOYMENT_SUBMITTED` notification additionally invalidates the review queue and a
`DEPLOYMENT_OUTCOME_FAILED` one the rollback-review list, and a `DEPLOYMENT_VERIFICATION_FAILED`
one (#1026) the deployment detail and list, since its approvers get no status push.
`NotificationBell` routes deployment notifications into the pages (submission → the hub's
Deployments tab, a `ROLLED_BACK` outcome → its Rollbacks tab, the rest — verification failures
included, because nothing was rolled back — → the deployment detail). Schema-change promotions (#882) are reviewed and
run as request groups, so their notifications route into those pages instead — a
`SCHEMA_CHANGE_PROMOTION_SUBMITTED` notification to `/request-groups/reviews` (and it invalidates
`['request-groups', 'reviews']`), `_APPLIED` / `_FAILED` to the promoter's `/request-groups`, and
`SCHEMA_DRIFT_DETECTED` to `/schema-drift` (#883). The version caches are **not** WebSocket-invalidated — there is no
`deployment.version_changed` event — so they refresh on mount and whenever an environment mutation
drops `deploymentVersionKeys.matrix(pipelineId)` and `.lists()` (name, tags and sort order all
appear in matrix rows). Navigation: Workflow → **Deployments** `Deployments` (on `QUERY_SUBMIT_SELECT`, like
API requests), `Version Matrix` and `Deployment Metrics` (both any of
`DEPLOYMENT_PIPELINE_MANAGE` / `DEPLOYMENT_REVIEW` / `QUERY_ADMIN`); deployment reviews are reached
through the unified `Review queue` entry (#772); Connections →
**Deployments** `Deployment Pipelines` (`DEPLOYMENT_PIPELINE_MANAGE`). A `can_trigger`-only user gets no nav entry
and reaches `/deployment-versions/:pipelineId` and `/deployment-metrics/:pipelineId` from
`/deployments` instead.

The drift and rollback badge text is composed by the pure
`src/components/deployments/versionMatrix.ts` — `driftBadge` classifies the six shapes the
server's nullable quantities produce (`up_to_date`, `never_deployed`, `behind`, `days`,
`versions`, `versions_and_days`), and `driftBadgeText` renders the two-count case through a
`driftBoth` frame filled with two separately-pluralised fragments, because i18next carries one
`count` per key and a single combined string could not pluralise both halves in ru/hy. Shared
cells (tag chips, version, deployed-at, outcome + rollback badge, drift chip) live in
`versionMatrixCells.tsx` so the org-wide page, the tab, and the two deployment pages render them
identically.

## SQL Editor Component

Built on **CodeMirror 6** (`@codemirror/lang-sql`).

### Features

| Feature | Implementation |
|---------|---------------|
| SQL syntax highlighting | `@codemirror/lang-sql` with dialect set from selected datasource |
| Table/column autocomplete | Schema fetched from `/datasources/{id}/schema`, passed as `schema` option to `sql()` language extension |
| Keyword autocomplete | Built into `@codemirror/lang-sql` |
| On-demand AI analysis | User-triggered via the **Analyze** button → `POST /queries/analyze`; issues shown as CodeMirror lint diagnostics (below) and in the AI Hint Panel. Editing the SQL marks the analysis stale and drops its diagnostics. |
| Lint diagnostics (#865) | `@codemirror/lint`: `linter(null)` installs the lint state without a source and `lintGutter()` the marker gutter; `SqlEditor` pushes `setDiagnostics(...)` by transaction — never by rebuilding the view — whenever its `findings` (live SQL review) or `issues` (fresh AI analysis) props change, and re-applies them after a schema/syntax rebuild. The pure mapper `components/editor/sqlReviewDiagnostics.ts` marks the whole line of each finding (WARN → warning, BLOCK → error; AI CRITICAL/HIGH → error, MEDIUM/LOW → warning), clamps a stale line number into the document, skips findings the parser gave no position, and labels the hover tooltip's source through `t()`. The base theme's hard-coded colours are overridden in `codemirrorTheme.ts` with the `--risk-*` tokens. No `lintKeymap` (its panel text is untranslated). |
| Query formatter | `sql-formatter` library called on `Ctrl+Shift+F` keyboard binding |
| Read-only mode | `EditorState.readOnly` extension set to `true` for detail/history views |
| Theme | Custom theme matching Ant Design token colors; dark/light follows OS preference |
| Risk indicator | Risk score badge in toolbar updates live as AI analysis returns |

### Collaborative editing (AF-441)

When a query is in review (`PENDING_REVIEW`) and the viewer is an authorized co-author (submitter, or a
reviewer/admin — the backend confirms assigned-reviewer eligibility on join), the read-only SQL block on
`QueryDetailPage` is replaced by `components/editor/QueryCollaboration.tsx`, which composes:

- **`CollaborativeSqlEditor.tsx`** — a CodeMirror 6 editor bound to a shared **Yjs** document via the
  `yCollab` extension from `y-codemirror.next` (remote cursors/selections + a CRDT undo manager). It does
  **not** take a controlled `value`/`onChange` — the Yjs doc owns the content. It reuses the same
  language/theme/gutter stack as `SqlEditor` (`engineMode`/`activeSyntax`/`accessflowHighlight`).
- **`PresenceBar.tsx`** — avatars of the co-authors currently in the room (colour matches each user's
  remote cursor).
- **`CommentsPanel.tsx`** + **`CommentThread.tsx`** — inline comment threads anchored to a line range,
  with reply / resolve / reopen. Data via TanStack Query (`['queries','detail',id,'comments']`, `src/api/comments.ts`);
  a `collab.comment` WebSocket frame invalidates the key.
- A **"Save as draft"** action that submits the co-authored SQL through the normal `POST /queries` path
  (re-entering review) — never a silent mutation of the query under review.

The Yjs transport is `src/realtime/collabProvider.ts` (`QueryCollabProvider`): it owns the `Y.Doc` +
`Awareness`, sends `collab.join` on construct, relays document/awareness updates over the existing
`websocketManager` (a single subscription per open query), seeds the document from the query's SQL when it
is the first joiner, and `destroy()`s on unmount. Deps: `yjs`, `y-codemirror.next`, `y-protocols`.

### AiHintPanel

Displayed below or beside the editor. Shows:

- Overall `risk_level` badge (LOW / MEDIUM / HIGH / CRITICAL)
- `risk_score` progress bar
- List of issues, each with severity icon, message, and expandable suggestion
- "Analyzing…" skeleton state while request is in flight
- Empty state if SQL is blank or analysis returns no issues
- A separate empty state when AI is off or has no configuration for the datasource, because the editor then has no *Analyze* button (#580)

**No analysis is not low risk (#580).** A request without a risk level never falls back to `LOW`.
The dashboard widgets render `RiskPill` with `failed` (the neutral "AI N/A"); lists and review tables
render a dash, and there "AI N/A" means that the analysis failed. The backend omits null
fields, so test with `== null`, not `=== null`.

**A request in `PENDING_AI` is polled (#580).** The four request detail pages (query, API request,
request group, deployment) pass `pendingAiPoll(status)` (`src/utils/pendingAiPoll.ts`) as their
`refetchInterval`. The WebSocket push alone can leave a page on "Awaiting analysis": API requests
have none, and with AI off the push can arrive during the page's first load, when TanStack Query
ignores an invalidation.

### Dry-run plan panel (AF-445)

The editor's 340px right rail carries a `Segmented` **"AI analysis | Dry run"** toggle; the second tab renders `components/editor/DryRunPanel.tsx`. A **Dry run** action in the editor header (always available — not gated on AI being enabled) calls `POST /queries/dry-run` via `dryRunQuery` (`src/api/queries.ts`) and switches the rail to the Plan tab. The panel shows the estimated impact (operation + estimated rows, plus — when a warehouse engine reports one — an estimated-bytes-scanned line formatted by `formatBytes`, AF-634) and renders the execution plan through `components/editor/PlanTree.tsx` — an indented, read-only tree (`role="tree"`) of each node's operation, target, estimated rows, cost, and filter detail, flattened by the pure `src/utils/queryPlan.ts` (`flattenPlan` / `formatEstimatedRows` / `formatCost` / `formatBytes`). Under each node `PlanTree` lists the engine's native plan fields from `node.attributes` (#1341 — index choice, partitions, cost components) as a name/value list; the names are the engine's own identifiers and are deliberately **not** passed through `t()`. A *Hide details / Show details* toggle (`aria-expanded`) folds them away and appears only when some node has attributes. Because `CostEstimatePanel` on the query detail page reuses `PlanTree`, reviewers see the same fields. When the result carries a `plan_table` (MySQL / MariaDB) the panel adds a `Segmented` **Tree | Table** switch; **Table** renders `components/editor/PlanTable.tsx`, the classic EXPLAIN grid with the server's column names, scrolling sideways instead of wrapping. The rail is narrow, so an *Expand table* link opens the same grid in a full-width bottom `Drawer`. With a tree or a table on screen the raw plan sits behind a collapsed *Raw plan* disclosure. Engines without a plan concept render a graceful "not supported" message; when an engine returns no structured tree (e.g. Elasticsearch validation) the panel falls back to the raw plan text. A "stale" badge marks a plan whose SQL has since diverged, mirroring `AiHintPanel`.

### Query templates drawer (AF-364)

The editor's `actions` slot exposes two buttons next to **History**:

- **Templates** opens `QueryTemplatesDrawer` ([frontend/src/components/editor/QueryTemplatesDrawer.tsx](../frontend/src/components/editor/QueryTemplatesDrawer.tsx)) — an Ant `Drawer` listing templates the caller may read, filterable by `All / Mine / Team` and free-text search. Each row shows the template name, visibility, owner, a "pinned to current datasource" badge when `datasource_id` matches the editor's current datasource, plus tag chips. Row actions: `Open` always; `Delete` only when `editable === true` (the API returns this flag — owner-only).
- **Save as template** opens `SaveTemplateModal` ([frontend/src/components/editor/SaveTemplateModal.tsx](../frontend/src/components/editor/SaveTemplateModal.tsx)) — capture name, visibility (default `PRIVATE`), description, tags, and an optional "pin to current datasource" checkbox. Disabled until the editor has non-empty SQL. The current editor SQL is supplied as a prop (not a form field).

Picking **Open** stages the template in `pendingTemplate` state, which mounts `LoadTemplateModal` ([frontend/src/components/editor/LoadTemplateModal.tsx](../frontend/src/components/editor/LoadTemplateModal.tsx)). That component calls `extractPlaceholders(template.body)` ([frontend/src/utils/sqlPlaceholders.ts](../frontend/src/utils/sqlPlaceholders.ts)); when zero placeholders are present it auto-fires `onConfirm(body)` and skips the modal, otherwise it renders one required `Form.Item` per `:identifier` and substitutes via `substitutePlaceholders` on submit. The negative lookbehind `(?<![:\w])` excludes PostgreSQL `::` casts so `x::text` is never treated as a placeholder.

Each row also has a **History** action (and a clickable name) that opens `TemplateDetailDrawer` ([frontend/src/components/editor/TemplateDetailDrawer.tsx](../frontend/src/components/editor/TemplateDetailDrawer.tsx)) — an Ant `Drawer` with two tabs (AF-442):

- **Details** — name, visibility, owner, datasource pin, tags, description, and the read-only SQL body (reusing `SqlEditor` in `readOnly` mode).
- **History** — the version timeline (version number, a `change_type` badge — `CREATED` / `UPDATED` / `RESTORED` — author, and timestamp). Two `Select`s pick a **base** and a **compare** version (defaulting to the two newest); the chosen pair renders a side-by-side Git-style diff via `SqlDiffView` ([frontend/src/components/editor/SqlDiffView.tsx](../frontend/src/components/editor/SqlDiffView.tsx)), a thin SQL wrapper over the language-agnostic `MergeDiffView` ([frontend/src/components/editor/MergeDiffView.tsx](../frontend/src/components/editor/MergeDiffView.tsx), #888 — `@codemirror/merge`'s `MergeView` with an `extensions` prop, also used by the API response diff) (both panes read-only, reusing the shared SQL highlight + theme extracted to [frontend/src/components/editor/codemirrorTheme.ts](../frontend/src/components/editor/codemirrorTheme.ts)). A **Restore this version** action (owner-only, behind a `Popconfirm`) calls `restoreTemplateVersion` and invalidates the template + version caches; restore creates a new version rather than destroying history.

API access lives in [frontend/src/api/queryTemplates.ts](../frontend/src/api/queryTemplates.ts) with the `queryTemplateKeys` factory (`all`, `lists`, `list(filters)`, `detail(id)`, `versions(id)`, `version(id, versionId)`) plus `listTemplateVersions` / `getTemplateVersion` / `restoreTemplateVersion`. Mutations invalidate `queryTemplateKeys.all` on success.

**Validation parity** — every `Form.Item` rule mirrors a backend Bean Validation constraint per the CLAUDE.md parity rule:

| Field | Backend constraint | Frontend rule |
|---|---|---|
| `name` | `@NotBlank` + `@Size(max=128)` | `required` + `max: 128` |
| `body` | `@NotBlank` + `@Size(max=100_000)` | supplied as prop; gated by `sqlNonEmpty` |
| `description` | `@Size(max=1000)` | `max: 1000` |
| `tags` | `@Size(max=10)` + per-entry `@Size(max=32)` | custom validator (length + per-entry) |
| `visibility` | `@NotNull` | `required` |

The drawer / save modal / load modal / detail drawer / diff view each ship a Vitest + React Testing Library suite under [frontend/src/components/editor/](../frontend/src/components/editor/) covering the happy path, the auto-confirm shortcut, validation, the editable-flag visibility of Edit / Delete buttons, the default two-newest diff selection, and the restore confirm flow.

---

### API call templates and recurring requests (#981)

**Loading a template.** `ApiEditorPage` resolves `?template=` with `useQuery` and mounts the editor keyed by the template id, with the content as its *initial state*. No effect copies it in, so a later refetch cannot overwrite what the user typed. The query uses `staleTime: 0` and the page waits for that fetch (`isFetchedAfterMount`), so a version restored a moment ago is never replaced by the cached one, and going back to `?template=` from the blank editor loads it again. If the template is pinned to a connector the user cannot use, the connector and operation stay empty and an alert says so. If it cannot be loaded, the editor opens blank with an alert.

#### Resubmitting an API request (#1458)

`?resubmit=<id>` works the same way. The page reads the request first. It then reads `GET /api-requests/{id}/composition` (the headers and body exactly as typed), but only if the caller submitted the request, the request can be resubmitted and its connector is still listed. That content may hold credentials, so `ResubmissionLoader` reads it once with `gcTime: 0` and unmounts before the editor opens: a reconnect does not read it again, and the cache keeps no copy. `compositionFromSaved` turns it into the initial state, variable overrides included. An override the connector no longer allows stays visible on the *Variables* tab, because the server refuses the call until the user removes it. When the connector is no longer available to the caller, nothing is filled in and the banner says so. The banner and `resubmission_of` behave as in [QueryEditorPage](#queryeditorpage). The API editor has no tabs: the parameter stays in the address, a reload fills the editor in again from the original and loses the edits, and a request that is refused opens a blank editor with the reason.

#### Saving and history

**Saving.** `SaveApiCallTemplateModal` (`name="api-call-template"`) sends `compositionToTemplate(…)`, which drops `variable_overrides`: the server answers `400` to a template that carries them. Clearing *Keep the connector … and the operation* drops both. There is no edit form: `updateApiCallTemplate` exists in the API module only. The modal warns that headers and the body are stored as typed.

**History.** `ApiCallTemplateDetailDrawer` compares two versions in `MergeDiffView`. `apiCallTemplateText` prints a version as JSON settings with sorted keys, then the raw body exactly as typed; file content is replaced by its size and a fingerprint. Restoring a version that was `TEAM` on a template that is now `PRIVATE` shares it again, and the confirmation says so.

**Recurrence.** Both editors use `RecurrencePicker`, and the pure rules are in `utils/recurrence.ts`: `isRecurrenceInvalid`, `recurrenceRuleLabel`, `apiSeriesState` and `canExecuteManually`. On the request page `ApiSeriesBanner` shows an active, halted, completed or cancelled series, or links an occurrence to its series. `ApiRequestOccurrencesCard` lists the occurrences. The page's request query refetches every 15 seconds while the series is active (not merely while `recurrence_next_run_at` is set: a rejected series keeps it); the occurrences query does the same, and keeps going while a listed run is still `APPROVED`. *Cancel series* shows on an active series to its submitter and to `API_REQUEST_REVIEW` holders. A halt code the app does not know is shown as sent.

## Theming

- All colour comes from CSS custom properties defined in `src/styles/tokens.css` (light + dark blocks). The tokens are unprefixed (`--bg`, `--fg`, `--accent`, `--danger`); a `var(--af-…)` reference resolves to nothing. Ant Design needs literal values, so the subset it consumes lives in `src/theme/palette.ts`, from which `src/theme/antdTheme.ts` builds both themes. `src/theme/__tests__/tokenParity.test.ts` fails when `palette.ts` and `tokens.css` disagree, when a status/risk colour drops below 4.5:1 on its own `-bg` tint, or when one of the ratios under [Accessibility](#accessibility) is missed.
- `tokens.css` also carries the scales: type (`--text-2xs` 11px … `--text-2xl` 24px — nothing below 11px), spacing (`--sp-*`, 4px grid), layout (`--gutter`, `--w-narrow`, `--w-text`, `--w-form`, `--w-reading`, `--w-ctl-*`), motion (`--dur-1/2/3` = 120/180/260ms, `--ease-out`, `--ease-in`, `--ease-in-out`) and stacking (`--z-*`). Use them instead of raw numbers.
- **Utility classes.** `src/styles/utilities.css` holds single-property classes backed by those scales — `u-text-xs`, `u-fw-600`, `u-fg-muted`, `u-flex u-items-center u-gap-2`, `u-col`, `u-mb-4`, `u-p-4`, `u-w-full` and the like. Reach for them instead of a one-off `style={{ … }}` whenever the value is on a scale; they carry `!important` so they win over Ant Design's component rules the way an inline style did. A value that is not on a scale does not get a utility: keep it in a component stylesheet, or inline when it is computed at runtime. Tailwind stays reserved for the vendored charts.
- The utilities also cover surfaces (`u-bg-elev`, `u-bg-sunken`, `u-border`, `u-border-t`, `u-rounded-md`), fixed control widths (`u-w-xs` … `u-w-xl` = 120 / 160 / 200 / 240 / 320px, tokens `--w-ctl-*`), reading widths (`u-max-w-xs` / `-text` / `-form` / `-reading` = 360 / 640 / 760 / 960px), axis padding (`u-px-*`, `u-py-*`, `u-pt-*`) and text behaviour (`u-uppercase`, `u-tracking-wide`, `u-pre-wrap`, `u-break-word`, `u-ellipsis`). `af-box` is the plain bordered box (surface background, hairline border, card radius) for a block that is not a `SurfaceCard`. What stays inline is what cannot be a class: values computed at runtime (status colours, a depth-based indent, a chart height) and one-off dimensions. ESLint fails on a hand-rolled page gutter or an off-scale font size in an inline style.
- Motion: CSS transitions use the `--dur-*` / `--ease-*` tokens. For JS-driven animation, `src/motion/MotionProvider.tsx` wraps the app in `LazyMotion` (`domMax`, loaded on demand from `features.ts`) and `MotionConfig reducedMotion="user"`; animate with `m` from `motion/react-m` (never the full `motion` component, which `LazyMotion strict` rejects) and the presets in `src/motion/transitions.ts`. Animate `transform` and `opacity` only; exits are shorter than enters; staggers use `staggerDelay()`. Under `prefers-reduced-motion`, `globals.css` shortens every transition and animation to 0.01 ms, plays each animation once, and switches transitions off for AntD popups: a transition on a popup's position makes AntD measure it, and then place it, off-screen. Add the root class of any new popup type to that list.
- Page structure comes from `src/components/layout`: `Page`, `PageBody` (`width="full|reading|form"`, the page's single scroller), `FilterBar` (+ `.Search`, `.Count`), `DataTable` (every table in the app: the Ant Design `Table` with `size="middle"` by default, a first-load `skeleton`, the [empty, no-match and failed states](#empty-no-match-and-failed-lists-1511) through `emptyTitle` / `filtered` / `failure`, zero-based server paging, and rows that activate on click or Enter through `onRowActivate`; it passes every other `Table` prop through), `SurfaceCard`, `Section`, `StatusTag` and `useConfirm`. `AppLayout` renders the routed page inside `<main id="main-content">` behind a skip link and an `ErrorBoundary` that resets on navigation; lazy routes show `RouteFallback` while their chunk loads. An ESLint `no-restricted-syntax` error flags hand-rolled page gutters and font sizes off the type scale.
- **Small screens** (#1515). A phone is 720px or less, side columns stack at 900px or less, and tables drop columns below 768px, which is Ant Design's `md`. Use one of these instead of a new breakpoint. Use CSS or an existing prop first, and `hooks/useMediaQuery` only where the markup must change: CSS `order` moves what is seen but not the Tab order.
  - `FilterBar` with `activeCount` folds its children on a phone, saved views and buttons included. Only a direct child that is the search (`FilterBar.Search`, or `FilterInput` with `search`) or `FilterBar.Count` stays. A **Filters** button shows how many of the folded filters are active; leave the search out of the number. Without `activeCount` nothing folds, so no page hides an active filter without saying so. The queries, API requests and deployments lists pass it. The children stay mounted across the breakpoint.
  - Table columns a phone can do without take `responsive: ['md']`. `hooks/useCompactTable` is true where Ant Design drops them: the columns that stay then give up their `width`, the resource cell takes over the age, and the table gets `scroll={{ x: true }}`, which wraps cells first and keeps what cannot wrap inside the table.
  - On a phone the two months of every range picker stack and scroll inside the popup (`styles/globals.css`).
  - Unit tests run at 1280px. For another width, spy on `window.matchMedia` with `matchMediaAt(375)` from `src/mocks/matchMedia.ts`. `e2e/tests/small-screen.spec.ts` covers the dashboard, queries, request access, API requests and deployments at 375px.
- Signed-out pages (login, first-run setup, invitation, forgot / reset password) share `components/auth/AuthLayout.tsx`: the brand row with the real `APP_VERSION`, one centred card (`.af-card`, also an e2e hook) headed by an `<h1>`, an optional public language switcher and footer. Pass `wide` for forms with more than a couple of fields.
- Tabbed settings pages keep the active tab in `?tab=` through `hooks/useUrlTab` (an unknown value falls back to the first tab; the fallback is not written to the URL). `DatasourceSettingsPage` and `OAuth2ConfigPage` use it, alongside the pages that already read the parameter directly.
- `DatasourceListPage` renders each datasource as an `<article>` whose name is a real link stretched over the card (`.af-ds-card-name::after`), so the card is reachable and activatable by keyboard; the review-plan link and the favourite star (#1499) sit above it as targets of their own. Favourites come first, by name; the other cards keep the server's order. Loading shows skeleton cards; the [empty, no-match and failed states](#empty-no-match-and-failed-lists-1511) come from `ListState`.
- **Grouped tabs.** A settings page with more tabs than fit in one row uses `GroupedTabs` (`components/layout`) inside `.af-split`, with the content in `.af-split-panel` (`role="tabpanel"`, `aria-labelledby={groupedTabId(panelId, tab)}`), driven by `useUrlTab`. `DatasourceSettingsPage` is the one user so far.
- **Wizards.** A multi-step flow uses `WizardLayout` (header, step band, a scrolling body, a footer that stays in view; `width` caps the body at `--w-form` by default, `reading` and `full` widen it), `WizardSteps` (AntD `Steps`; `canOpen` / `onOpen` make earlier steps clickable, `optional: true` labels a skippable step), `WizardStep` (the step's `h2`, which receives focus on a step change unless the step focused a field itself) and `WizardFooter` (`start` = Back and Cancel, `status`, `end` = Skip and the one primary action). The primary button is `htmlType="submit"` with `form="<form id>"`, so Enter submits. `useWizardStep(keys, fallback, canShow)` keeps the step in `?step=` with history entries, so the browser's Back button walks the steps, and falls back when the URL names a step the wizard cannot show yet. A wizard that saves part-way must let the user go back and update that record, and must say on Cancel that the record is kept.
- **Unsaved changes.** `main.tsx` mounts a data router (`createBrowserRouter` with a single `path: '*'` route rendering the app), which keeps the `<Routes>` table in `App.tsx` unchanged and makes `useBlocker` available. Three pieces in `components/layout`:
  - **A form on a page** tracks edits with `useDirtyState()` (`onValuesChange={markDirty}`, `markClean()` in the save mutation's `onSuccess`) and renders `<UnsavedChangesGuard when={dirty} />`. The guard adds the browser's own prompt on reload / close and asks before in-app navigation to another *pathname*. Any number of guards may be mounted at once (React Router allows a single blocker, so they share a registry and one of them mounts it) — which is what lets several tab panels on one page each guard their own form. A save that navigates away clears the flag with `flushSync` first.
  - **A form in a tab that is unmounted on a switch** passes `tabs`: `<UnsavedChangesGuard when={dirty} tabs />` also asks before a `?tab=` change. Leave it off where Ant Design `Tabs` keeps the panel mounted, since nothing is lost there. `param` does the same for another query parameter that decides which form is mounted. `DatasourceSettingsPage`'s Configuration and Discovery tabs use it.
  - **A form in a modal or drawer** uses `useDirtyClose(open)`: `onValuesChange={guard.markDirty}` on the form and `onCancel={() => guard.close(onClose)}` on the dialog, so Cancel, Escape and a click on the mask ask before discarding typed input. Reopening the dialog starts clean. `useConfirmDiscard()` is the underlying prompt.
  - `FormActions` is a sticky save bar that shows an "Unsaved changes" hint, for single-form settings pages.

  Under a non-data router (unit tests with `MemoryRouter`) the guard only adds the reload prompt. Guarded pages: the SAML, Slack, Langfuse, Languages, Help agent and SCIM settings pages, OAuth2 providers, datasource configuration and discovery, AI configuration edit, API connector configuration and limits, deployment pipeline general settings, service account overview, organization detail, the access request form, and the datasource wizard. Guarded dialogs: review plans, routing policies (query and deployment), notification channels, audit sinks, lifecycle policies, API connector create / masking / variables, data budgets, row security, pipeline environments and freeze windows.
- Fonts are self-hosted through `@fontsource-variable/geist` and `@fontsource-variable/geist-mono` (imported in `main.tsx`); the app makes no request to a font CDN.
- The `<Avatar />` component picks its OKLCH lightness from `--avatar-bg-l` / `--avatar-fg-l` so initials remain legible in dark mode against the hue-rotated background. When introducing similar dynamic-colour components, follow the same token-layered pattern rather than branching on `theme` at runtime.
- Status / risk colours go through `src/utils/statusColors.ts` and `src/utils/riskColors.ts` — single source of truth, already covered by tests.
- The first theme in a new browser comes from `prefers-color-scheme`, read once; it does not follow a later change of the system setting. The theme lives in `preferencesStore` (Zustand), not `localStorage` directly, and follows the user to other browsers (see [Preference sync](#preference-sync-1504)).

---

## Accessibility

The target is WCAG 2.2 level AA. It is a self-assessment, not an audit, and the
[public statement](https://accessflow.io/docs/workflows/#flow-accessibility) lists the known gaps: correct
it in the same change that closes one or opens one. This section says what the app guarantees. How to
build a control that keeps to it is in
[`.claude/patterns/frontend-a11y.md`](../.claude/patterns/frontend-a11y.md).

- **Text contrast.** Both themes carry WCAG AA contrast (4.5:1) on the `--fg-*` text tiers (`--fg`, `--fg-muted`, `--fg-subtle`, `--fg-faint`) against every surface (`--bg`, `--bg-elev`, `--bg-sunken`, `--bg-hover`, `--bg-active`), on the `--risk-*` and `--status-warn` colours against the same surfaces, and on the `--sql-*` syntax colours against `--bg-code`. The accent keeps 4.5:1 as text, as a fill and on its own tint; the `--risk-*-text` and `--status-*-text` colours keep 7:1 on their tints. Components must read text colour via these tokens — never hardcode hex.
- **Control outlines.** `--border-control` outlines what a user types into, picks from or ticks, at 3:1 or more on `--bg` and `--bg-elev` (WCAG 1.4.11); it does not reach that on `--bg-hover` and `--bg-active`, so put no field there. `antdTheme.ts` gives it to the Ant Design controls, and `u-border-control` is for a hand-made field such as the SQL editor. Cards, dividers and tables keep `--border`, which is meant to be faint. `tokenParity.test.ts` checks all of these ratios.
- **Page titles** (#1513). `hooks/useDocumentTitle.ts` names the browser tab `<page> · AccessFlow`. `PageHeader` and `AuthLayout` call it with their title, so most pages need nothing. A `PageHeader` whose `title` is not a plain string must pass `documentTitle` (the types require it), and a page that can render without its header (a load error, say) calls the hook itself, ahead of its first `return`. The caller mounted last wins; the one below it gets its title back.
- **Focus after navigation** (#1513). `layouts/RouteAnnouncer.tsx`, mounted by `AppLayout` after the page, moves the focus to `#main-content` when the *pathname* changes and reads the new page title in a polite live region. It does nothing for the first page, for a redirect on the way to it, or for a change of the query string (`?tab=`), and it leaves the focus alone when the new page has already focused a field of its own. An overlay that navigates must not give the focus back to its opener when it closes: see `WhatsNewProvider` (`focusTriggerAfterClose`).
- **The SQL editor** (#1513). `ariaLabel` is a required prop of `SqlEditor` and `CollaborativeSqlEditor`. Tab indents, so each editable editor needs a visible way out: `components/editor/tabKey.ts` lets `Esc`, then `Tab` leave it, and `EditorTabHint` says so under the editor.
- **Single-character shortcuts** (WCAG 2.1.4) act only while the user is not typing, are listed in the cheat sheet, and can be switched off. `ShortcutProvider` takes care of this for every [registered shortcut](#keyboard-shortcuts), so register a new one there (this binds #1475 too), never in a `keydown` listener of the component.
- **Reduced motion** follows the operating system; see the motion bullet under [Theming](#theming).
- **The guard** (#1514). `e2e/tests/a11y.spec.ts` scans the main screens with axe in both themes, and `a11y-keyboard.spec.ts` goes through the main flows without a pointer. A new route or dialog gets a row in `SCREENS`. Fix what a scan finds. Only a defect in Ant Design's own markup or in the vendored charts may be excluded, per rule and selector with a reason; see [`e2e/README.md`](../e2e/README.md#accessibility-checks). Three lint selectors in `frontend/eslint.config.js` refuse an `onClick` on a plain element without a `role`, an `<a onClick>` without `href`, and an `img` without `alt`.

---

## State Management

### authStore (Zustand)

```typescript
interface AuthStore {
  user: User | null;
  accessToken: string | null;
  isAuthenticated: boolean;
  login: (email: string, password: string) => Promise<void>;
  logout: () => void;
  refreshToken: () => Promise<void>;
}
```

### Query cache per signed-in user

Query keys do not name the user (`['localization', 'me']`), so a TanStack Query cache must never
outlive the session that filled it. `SessionQueryProvider` (`components/auth/SessionQueryProvider.tsx`)
wraps `AppLayout` in `App.tsx`, inside `AuthGuard`, and gives every signed-in user a `QueryClient` of
their own, keyed by the user id in `authStore`:

| What happens | The cache |
|---|---|
| Logout, a failed token refresh, or `authStore.clear()` (after a password change) | Dropped: `AuthGuard` unmounts the signed-in tree and its client with it |
| A refresh answers with a **different** user (another tab signed in as someone else, and the tabs share the refresh cookie) | Dropped: the signed-in tree is mounted again with a new client, so the open page reloads its data and loses its unsaved state |
| A refresh for the same user, `patchUser`, or a display-name change | Kept, and nothing is mounted again |

- **Do not replace this with `queryClient.clear()` on a shared client.** A request of the previous
  user that finishes late would still write its answer (`setQueryData` in `onSuccess`) into the next
  user's cache.
- A mutation's `onSuccess` also runs after its page is gone. One that writes to `authStore` must
  check that the same user is still signed in, and use `patchUser`, never `setSession` with a token
  it captured earlier (`DisplayNameForm`).
- The client in `main.tsx` serves the pages outside `AppLayout` (sign-in, setup, invitation, password
  reset). Do not read per-user data on them. The one authenticated read there is the setup wizard's
  governance-preset step, which runs once, before the first administrator reaches the app.
- Always take the client from `useQueryClient()`. A module-level reference would bypass the isolation.
- Both clients come from `createQueryClient()` (`api/queryClient.ts`), which holds the defaults
  (`staleTime` 30 s, no refetch on window focus, three retries of a failed read but none of a 404).

### Nothing carries over to the next signed-in user

The query cache is one of several things that could outlive a session. An action or a piece of UI
state left by one user must never run as, or show for, the next one on the same tab:

| What is left over | What happens to it |
|---|---|
| A request that met a `401` | `api/client.ts` notes the user id when it sends a request. It resends only while that user is still signed in; otherwise the request rejects with its own `401`. If the user already changed when the `401` arrives, no refresh is started either |
| A token refresh still in flight | Its result counts only while the access token it started from is still the one in `authStore`. After a logout or a new sign-in, a late success does not sign anyone in, and a late failure neither signs the new user out nor shows "Session expired" |
| An open `modal.confirm` | `SessionConfirmCloser` (`components/auth/`) closes it. Confirms render in `<AntdApp>`, above the signed-in tree, so they do not go away with the page. Toasts are left alone, because "Session expired" must survive the redirect |
| The help chat drawer and its conversation id | `authStore` calls `preferencesStore.resetHelpChat()` on every user change, through a store subscription |
| The theme, sidebar, dashboard layout and checklist state | The same subscription resets them to their defaults when they belong to another user (`claimOwner`), before that user's own values arrive. After a sign-out they stay, so the sign-in page keeps the theme |

- A token refresh for the same user and `patchUser` trigger none of this.
- The resend check covers one request. Code that waits for one request and then sends another, or
  writes to a store, must compare the user id itself before the second step (`useHelpChat`'s
  `askQuestion`): by then the second request would carry the next user's token.
- New per-user state in a Zustand store must be reset in the same `authStore` subscription.

### Preference sync (#1504)

Some preferences follow the user to any browser. `preferencesStore` stays what components read, and
the server's document ([`/me/preferences`](04-api-spec.md#me-preferences-mepreferences)) is its
replica. Apart from the language, which `/me/localization` owns, this is the only server data a store
may mirror. It may because only this user changes these values, the theme must paint before the
network answers, and a change must survive being offline. A query cache can do neither of those last
two things. No component reads these values from the document.

| Preference key | Store fields | Value |
|---|---|---|
| `ui.theme` | `theme` | `"light"` / `"dark"` |
| `ui.character_shortcuts` | `characterShortcuts` | `true` / `false` |
| `nav.sidebar` | `sidebarCollapsed`, `navExpandedSubgroups`, `navPinned` | `{ collapsed, expanded, pinned }` |
| `dashboard.layout` | `dashboardWidgets` | `{ hidden, order, collapsed, size }` |
| `dashboard.trends_range` | `dashboardTrendsRange` | `"7d"` / `"30d"` / `"90d"` |
| `onboarding.setup` | `setupProgressCollapsed`, `setupProgressSkipped` | `{ collapsed, skipped }` |
| `lists.queries`, `lists.audit_log`, `lists.reviews_queries` | `listColumns`, one list each | `{ hidden_columns }` |

These fields are never part of the document: `language` (it follows the user too, through
`/me/localization`), `editorPanelWidths` (pixels of one screen), `navRecent` (it would be a write per
navigation), and `helpChatOpen` / `activeHelpSessionId` (state of one visit, not even kept in
`localStorage`).

`store/preferencesSync.ts` holds the rules, without React; `hooks/usePreferencesSync.ts`, mounted
once in `AppLayout`, does the work.

- **Reading.** The document is fetched after sign-in, when the tab becomes visible again, and when the
  connection returns. The local values paint first. Then, per key: a value changed here and not yet
  stored wins, else the server's value is applied, else the local one stays. A value of an unexpected
  shape is ignored, and so is one that a `PATCH` replaced while the document was on its way.
- **Writing.** A change marks its key in `syncDirty`, and 800 ms after the last change one `PATCH`
  sends every marked key. The last write wins for each key.
- **Failures are silent.** After a network or server error the keys stay marked, also across a reload,
  and go out when the connection returns, after the next fetch, or with the next change. A 400
  is not retried: the key it names, or every key sent when it names none (the document was too
  large), loses its mark, with one console warning. The value stays on screen until the next fetch
  brings the server's older one, if there is one.
- **Owner stamp.** `syncOwner` is the user the local values belong to, set by `authStore` at sign-in.
  Nothing is sent unless it is the signed-in user. When someone else signs in, the synced fields go
  back to their defaults first. A browser with no stamp keeps its setup for the first user who signs
  in, and the first successful read (`syncAdopted`) uploads the keys that the server lacks and that
  differ from the defaults, so a setup from before the sync is kept. Defaults are never uploaded:
  stored from a new browser, they would replace the setup of an older one that signs in later. The
  layout counts as a default when it is the one an older release stored, without the widgets added
  since (`isUntouched`).
- **Limits.** Two windows open side by side do not update each other until one is hidden and shown
  again. There is no push. Two tabs also share one `localStorage` entry, and each writes its whole
  state to it. A change that one tab could not send yet is lost if another tab writes and the first
  is then closed or reloaded. When someone else signs in to the browser, the previous user's unsent
  changes are discarded, and so is a setup from before the sync that no read has adopted yet. A stored
  theme does not say who chose it, so at the first read one taken from the system setting is uploaded
  too if that setting has changed since.

To sync another field, add it to `SyncedPreferences` and add a row to `SYNCED_KEYS`. The first segment
of its key must be a namespace the server knows. A row that owns only part of a field, as the three
`lists.*` rows do, also sets `slice`, which returns its part for comparison, and its `parse` merges
the value into the current state it receives; otherwise a change to one list would send all three. A browser whose `syncAdopted` is already set does not
upload a new key until the user changes it, so a field that existed before it synced needs a way to
be adopted. A later change of a value's shape must keep `parse` accepting the old one, because an
older client on another device still writes it. Code that writes synced fields to the store on the
server's behalf must also set a new `syncDirty` array: that is how the hook tells such a write from a
user's change.

### Onboarding state (#1469)

What a user has seen of the welcome card, the tours and the release notes is one value in the same
preference document, `onboarding.state`. The
[welcome card](#gettingstartedcard-componentsonboardinggettingstartedcardtsx-1470) uses `welcome_dismissed` and `steps`, and the
[tours](#guided-tours-componentstour-1471) write `tours_seen`, and [what's new](#whats-new-1473) writes `whats_new_seen`.

```json
{ "welcome_dismissed": true, "steps": ["review_queue"], "tours_seen": ["editor"], "whats_new_seen": "2.11.0" }
```

`hooks/useOnboardingState.ts` is the only code that knows the key. It reads and writes it through
`usePreferenceValue` (below). Fields and ids that this version does not know are ignored when read and
kept when written, because a newer version may have stored them. A failed read or write shows no toast.
A write lost to another device offers a tour again at worst.

`utils/personas.ts` says who a user is for onboarding: `resolvePersonas(user, t)` returns `requester` (the
sidebar offers `editor` or `request-access`), `reviewer` (it offers `reviews`) and `admin`
(the `SETUP_PROGRESS_VIEW` permission). They add up. None of them reads a role name, so custom roles
count, and the first two follow the governance domains as the sidebar does. `navEntryVisible(user, t, id)` answers for a
single entry, and `visibleNavItem(user, t, id)` returns it.

### Preference keys outside the store

Unlike the synced preferences above, some keys of the document are server state and stay in the TanStack
Query cache: `onboarding.state`, `datasources.favorites` and `datasources.recent`. Never copy them into a
store, and never add them to `SYNCED_KEYS`. `hooks/usePreferenceValue.ts` (`key`, `parse`, `onError`)
returns `{ value, ready, write }` for one key:

- **It never fetches.** It subscribes to the cache entry that `usePreferencesSync` fills. It does not call
  `useQuery` for it: a second observer replaces the options of the query, and a retry would then run
  without the sync's fetcher.
- **`ready` is false** until the document has been read, also when that failed. Render nothing until then.
- **Writes** show at once and are taken back when they fail: a pending write is laid over the cached
  document on read, and enters it only when the server has stored it. They go out one at a time per key,
  and a value that is already stored sends nothing. Before `ready`, a write does nothing. The whole value
  is sent, so of two devices writing the same key at the same time the last one wins.
- **A change must be safe to apply twice** ("add this id", never "toggle"), because it can briefly lie
  over a document that already contains it. `parse` must be a stable reference.

### Favourite and recent datasources (#1499)

`hooks/useDatasourceShortcuts.ts` owns two keys, each a list of datasource ids, so that a star and a
recent use never overwrite each other:

| Preference key | Value | Written by |
|---|---|---|
| `datasources.favorites` | at most 50 ids | The star in the picker and on the cards of `/datasources`. One more is refused with a message; a failed write shows the server's `detail` |
| `datasources.recent` | at most 5 ids, newest first | A successful submission or break-glass run in the query editor. A failure is silent |

- **They only order a list.** They grant nothing and hide nothing. Only ids are stored, never names.
- **Intersect before showing.** `groupDatasources` (`utils/datasourceOrder.ts`) drops every id that is not
  in the list the page already holds. That list is what the server lets the user see, so the id of a
  deleted or foreign datasource shows nothing. Such an id still counts towards the 50: it is not pruned,
  because the picker loads at most 100 datasources and a missing one may simply not have been loaded.
- **With groups, favourites and the rest are sorted by name**, and recents are newest first.
- **Without either, the picker is flat**, in the server's order. Before the preferences are read, or when
  that failed, it is flat and has no star.
- **The picker filters with its own `filterOption`.** AntD's `optionFilterProp` also matches the label of a
  group, so typing "rec" would list everything under *Recent*.

### List state and column chooser (#1506)

The queries list (filters, page), the audit log (filters, sort, page), the users list (text search,
page), the invitations list (status, text search, page) and the Queries tab of the review hub (sort,
page) keep their state in the URL, so a reload, back navigation and a pasted link restore it.

- **`useListUrlState(spec)`** returns `{ values, set, reset, spec, freshEntry }`; the last two are for
  [saved views](#saved-views-1507). `spec` is a constant outside the
  component that maps each query parameter to a parser from `utils/listUrlParams.ts` (`enumParam`,
  `uuidParam`, `instantParam`, `textParam`, `createdSortParam`, `pageParam`). The names are
  snake_case and match the filter object of the API module, which translates them where the endpoint
  spells them differently (`actor_id` is sent to the audit log as `actorId`).
- A value that its parser does not accept counts as absent. A stale or hand-edited link therefore
  opens the list; it never causes a 400.
- Defaults are not written, parameters the spec does not name are kept, and every write uses
  `replace`, so *Back* leaves the list instead of undoing filters one by one.
- `set` returns to the first page unless the patch sets `page`. A parameter wrapped in `clientSide()`
  keeps it, because it narrows only the rows already loaded (`q` and `risk` on the queries list).
- **`useLastPageFallback`** moves a page past the end to the last one, and returns `true` meanwhile so
  that the page shows its skeleton.
- **`useLoadFailure(query)`** (#1511) returns `{ error, retrying, retry, loaded }` when the query's
  read failed, else `null`. `loaded` says that an earlier read is still there. Lists pass it to `DataTable` or `ListState` (see
  [below](#empty-no-match-and-failed-lists-1511)); the invitations list and the Queries tab of the
  review hub pass it to `LoadError` themselves, and the detail pages pass it to
  [`DetailLoadError`](#unknown-pages-no-access-and-missing-items-1510). Do not test `isError` for this: a query without
  data goes back to `pending` (or to its placeholder data) as soon as it is read again, and the
  realtime bridge invalidates the two query lists on query events, so the error would give way to a skeleton
  on every event. The hook keeps the error until a read succeeds; **Retry** is busy meanwhile. A page
  or filter not read before starts with the skeleton. With no rows, only the error shows, never an
  empty table or *All caught up*. When a refresh fails, the rows already loaded stay, below the error.
- **`FilterInput`** is the text filter to use. It keeps what is typed until the typing pauses for
  300 ms, on `Enter` or on blur. An input bound straight to the URL loses characters, because the
  router applies a change in a transition. With `isValid`, unusable text stays in the field with an
  error and the filter is dropped. The reason shows while the field has the focus or the icon is hovered.
- A sortable *Created* column spreads `createdSortColumn(sort, t)` and the table takes
  `onCreatedSort(setSort)`. The header has two states, newest and oldest, never "unsorted".

**Columns.** `useColumnVisibility(list, columns, locked)` returns the columns to show and the options
for `<ColumnChooser>`. Every column needs a `key`. Only the *hidden* keys are stored, per list, in
`preferencesStore.listColumns`, so a column added later is visible by default. A locked column always
shows, and a stored key this version does not know is ignored but kept, since a newer client on
another device may use it. The choice follows the user (see [Preference sync](#preference-sync-1504)).
The chooser leaves out a column that its `responsive` drops at the current width.

To add a list: a value in `ListKey` (`types/api.ts`), a `listColumnsKey('…')` entry in `SYNCED_KEYS`,
a spec, and a `key` on each column. For saved views, the backend must accept the list key too.

#### Saved views (#1507)

`<SavedViewsPicker listKey listState columns onApply? />` is the first control of the three lists. It
saves the current state under a name and applies, updates, renames, deletes and marks a view as the
default, through `/me/saved-views` (`api/savedViews.ts`). Views are private to the user.

- **State.** `utils/savedViewState.ts` writes `{ v: 1, filters, sort?, hidden_columns }`. `filters`
  uses the names and formats of the URL and leaves out defaults. `from`, `to` and `page` are never
  part of a view: applying one keeps the date range, *All* clears it, and a range alone never makes a
  view *Modified*. A stored state is trusted no more than a pasted link: each value goes through its
  parser, and a bad one counts as the default. *Rename* and *Set as default* send `state` back as it
  came, so keys written by a newer client survive.
- **The view in use** is derived: it is the view that matches the list. The picker keeps the last match
  in component state only, so a changed view can still be updated, or restored by picking it again.
  After a reload with changed filters no view is active.
- **Default view.** `useDefaultView(listKey, listState)` applies it on a fresh visit and returns whether
  the list query may run (`enabled`), so the list never loads twice. A visit is fresh when the URL has
  none of the list's parameters, valid or not, and the list has not written to the history entry yet;
  every write marks the entry (`listStateWritten` in `location.state`). A link therefore wins over the
  default, and *All* survives a reload and *Back*.
- **Failure.** The first failed attempt lets the list load, without the default. Once the query has used
  up its retries, the picker shows a short message with **Retry**.
- The actions menu renders inside `.af-saved-views`, where `ShortcutProvider` ignores plain keys
  ([shortcut registry](#keyboard-shortcuts)). Otherwise `A` in it would approve the selected request.
  The view list and the dialogs are covered by the provider's general rules for comboboxes and dialogs.

### Empty, no-match and failed lists (#1511)

A list without rows says which of three things happened. `DataTable` draws all of them. A card grid
gets the same from `components/common/ListState.tsx`, with the props below.

| State | Props | What shows |
|---|---|---|
| The read failed | `failure` (from `useLoadFailure`), `errorTitle` | `LoadError`: the server's `detail` and **Retry**, in place of the table, or above the rows already loaded |
| A filter matches nothing | `filtered`, `onClearFilters` | *No matches* and **Clear filters**, which resets every filter and the page. The table keeps its header |
| Nothing here yet | `emptyTitle`, `emptyDescription`, `emptyAction` | The list's own text and the next step |

- A failure wins over the skeleton, because a retry without data is loading again.
- `DataTable` knows from `dataSource` whether there are rows. `ListState` is told: `loading` and `empty`.
- `emptyAction` is the next step for a user who may take it. Usually it repeats the page's primary button:

  | List | Next step when empty |
  |---|---|
  | Queries, API requests | **Open the SQL editor** / **Open the API editor**, with `QUERY_SUBMIT_DML` |
  | Deployments | A link to the guide on connecting a CI pipeline |
  | Review queues, own access and erasure requests, audit log, data classifications, anomalies, break-glass events, drift, reports | None; the text says how rows get there |
  | Any other | The page's primary button |

- Clearing keeps the sort of the audit log. A worklist that opens on one status (rollback reviews,
  anomalies, break-glass events, drift and discovery findings) returns to it. *All* does not count as a
  filter there, because without rows there is nothing at all.
- Only what the request or the list uses counts as a filter: text that is not a user id hides nothing.
- Pass `isPending`, not `isLoading`, as the loading state: a first read that waits for the network is not
  an empty list.
- Without rows only the error shows, with one exception: when a filter hides rows that were loaded, *No
  matches* stays below it. Placeholder rows of another page do not count as loaded.
- A paged list uses `useLastPageFallback`, so an emptied last page is not called an empty list.
- A list built from several reads passes `combineLoadFailures([...])` (`hooks/useLoadFailure.ts`): one
  error, and a **Retry** that repeats every failed read. A second table on the same tab, such as the
  group grants, reports its own failure and is never left out because its read failed.
- Settings that are not a list but cannot be edited without their read (discovery, change ledger,
  network zones) show `LoadError` in place of the form. A later read that fails keeps the form, with
  `LoadError` above it.
- A form that reloads after a `409` says so, and marks itself clean, only when the reload succeeded:
  check `isSuccess` of `await query.refetch()`. The promise of `invalidateQueries` resolves even when
  the read fails (#1688). If the reload fails, what was typed stays. **Retry** then replaces it on the
  change ledger; on network zones it stays until the admin chooses *Reload* on the banner. Both also
  check that the version differs from the one the form was filled with.
- The tabs of the settings pages follow the same rules. A list page has a row in
  `pages/__tests__/listPageStates.test.tsx`, a settings tab one in
  `components/__tests__/settingsTabStates.test.tsx`.
- Some small lists still draw their states themselves: those in drawers, on detail pages and in the
  profile, *My access*, SCIM tokens, knowledge documents and the auditor page.

### API errors (`apiErrors.ts`, `showApiError`, `ApiErrorNotice`)

**The text.** Every failed request shows the backend's RFC 9457 `ProblemDetail.detail`, which is already
localized, rather than a static sentence. The text comes from a domain handler in `src/utils/apiErrors.ts`,
or from `apiErrorMessage(err, () => t('...generic'))` where there is none. A handler maps its own `error`
codes to i18n texts first. For everything else, all handlers share one order (#1512):

1. no answer from the server → `errors.server_unreachable`
2. `detail`
3. a 5xx without a `detail` → `errors.server_unavailable`
4. `title` (the HTTP reason phrase, e.g. "Conflict")
5. the generic text of the handler

Never show the `message` of the error object: axios writes it in English and for developers.
`utils/__tests__/apiErrorFallback.test.ts` runs this order over every `*ErrorMessage` handler, and fails when
a new one is missing from its table. Only `connectionTestFailure` has an order of its own.

**The place.**

- **A toast** — `showApiError(message, err, builder)` (`src/utils/showApiError.tsx`), for an action whose
  result is visible elsewhere. It adds the trace id. Do not call `message.error(handler(err))`, which drops
  the trace id, `onError: () => message.error(t('...'))`, which drops the whole error, or pass a static
  `() => t('...')` builder, which does the same.
- **A notice** — `ApiErrorNotice` (`src/components/common/ApiErrorNotice.tsx`), where the user has to change
  something they wrote before trying again. It is an error `Alert` with the text, the trace id and the next
  step, and it stays until the input changes, the action runs again, or the user closes it. It is used by
  the query editor (submit, break-glass, analyze, dry run), by the step drawer of the group builder
  (analyze, dry run), and for the submit of the API editor and the group builder. Pass the request to
  `mutate` as its variable, store the failure with it, and show the notice only while it equals what would
  be sent now, so that an edit hides it without an effect. When the notice is not visible as the answer
  arrives, because the input was edited meanwhile or the user has left the screen (`useMountedRef`), show
  a toast instead, so a failure is never silent.

**The next step.** `errorNextSteps(err, { accessRequests })` (`src/utils/errorNextSteps.ts`) says which
steps help. **Retry** also needs the `onRetry` of the host:

| Error | Step |
|---|---|
| `403 DATASOURCE_ACCESS_DENIED` with `requestable: true`, in an organization that takes access requests | **Request access**, prefilled |
| No answer from the server | **Retry** |
| `429` with a wait (`retryAfterSeconds`, else the `Retry-After` header) | **Retry**, disabled until the countdown ends |
| Anything else | none: the text is the instruction |

A dry run answers a refusal with a plain `403 FORBIDDEN`. It does not say whether an access request would
help, so the notice offers none. Never guess it from the user's permissions.

**Offline.** `createQueryClient` sets `networkMode: 'always'` for mutations. With TanStack Query's default, a
mutation started offline waits without a word and is sent when the connection is back. Only
`usePreferenceValue` keeps that default: a preference shows at once and may be stored later.

Every request made with `responseType: 'blob'` (the CSV / PDF exports, the result export, attestation
evidence, the API-response download) receives their error body as a `Blob`. A response interceptor in
`src/api/client.ts` (`parseBlobErrorBody`, #1540) replaces a Blob whose type — or, when the Blob is
untyped, the response's `Content-Type` — is `…/json` or `…+json` with the parsed object before any other
handler runs, so the same extractors see `detail` and `error` — for
example the 403 `NETWORK_ZONE_INCOMPLETE_SCOPE` explanation on an unscoped query export. A non-JSON or
malformed body is left untouched.

### WebSocket Hook

The connection itself is owned by `<RealtimeBridge />`, mounted inside `AppLayout` so it only runs under `AuthGuard` — the WebSocket module is never imported by the `/login` or `/setup` routes, and no connection is attempted before authentication. It reads `accessToken` from `authStore`, opens `${VITE_WS_URL}?token=<JWT>` on auth, reconnects with exponential backoff, and disconnects on logout (when `AppLayout` unmounts). The bridge also wires **default `queryClient.invalidateQueries`** for the standard event/key mapping (see table below) — most callers don't need to subscribe at all; they just observe their existing TanStack queries refetching.

Detail and list views (`QueryDetailPage`, the review-hub tab bodies, etc.) **do not poll** — they rely on these WS-driven invalidations, with the manager's exponential backoff covering transient disconnects. A reload restores state if the WS is permanently unreachable. The exceptions are the `usePendingReviewCounts` badge/tab-count hook (#772), which keeps a 30 s `refetchInterval` as a backstop for dropped frames, and the detail pages of a request in `PENDING_AI` (#580, above), of an active recurring series and of a deployment under verification.

`QueryDetailPage` calls `useQueryWatch(id)` (#1366), which holds a per-query watch open while the page is mounted (`websocketManager.watchQuery` → a `query.watch` frame, `query.unwatch` on unmount). When the server admits the watch — the reader may open `GET /queries/{id}` — it sends that query's decision and status triggers to this session even though the reader is neither the submitter nor a plan reviewer. Watches are counted per mounted caller, survive `disconnect()` (the bridge disconnects and reconnects on every access-token refresh) and are re-sent each time the socket opens; the server never answers a watch, so there is nothing to await. Any new page that shows a single query to readers outside its plan should call the hook too.

For event-specific side effects (e.g. a toast on a new review request), subscribe inside a component:

```typescript
// useWebSocket.ts — typed subscribe wired to the singleton manager
const { subscribe } = useWebSocket();

useEffect(() =>
  subscribe('review.new_request', (data) => {
    message.info(t('realtime.new_review_request', { id: data.query_id }));
  }),
  [subscribe, message, t],
);
```

`subscribe` returns an unsubscribe function — return it from `useEffect` so the listener is removed on unmount.

#### Default invalidations

| Event                  | Invalidates                                                                |
| ---------------------- | -------------------------------------------------------------------------- |
| `query.status_changed` | `['queries','detail',query_id]`, `['queries','list']` and `['reviews','pending']` (#1366) |
| `query.executed`       | `['queries','detail',query_id]` and `['queries','list']`                    |
| `ai.analysis_complete` | `['queries','detail',query_id]`                                             |
| `query.estimate_complete` | `['queries','detail',query_id]`                                          |
| `query.prediction_complete` | `['queries','detail',query_id]` and `['reviews','pending']` (AF-645)   |
| `review.new_request`   | `['reviews','pending']`                                                     |
| `review.decision_made` | `['reviews','pending']` and `['queries','detail',query_id]`                 |
| `notification.created` | `['notifications','list']` and `['notifications','unread-count']`           |
| `access_request.status_changed` | `['access-requests']` (#1457), `['datasources','list']` (#1470) |
| `anomaly.detected`     | `['anomalies','list']` and `['anomalies','badge',datasource_id]` (UBA — AF-383) |

#### Reconnection

`websocketManager` (in `src/realtime/`) reconnects with exponential backoff `1s → 2s → 4s → 8s → 16s → 30s` (capped). The counter resets on a successful `onopen`. After 3 consecutive failures the log level drops to `debug` so a sustained backend outage does not spam the console. `disconnect()` clears any pending reconnect timer; re-mounting (`accessToken` becomes non-null) reopens immediately.

The Axios refresh interceptor calls `useAuthStore.setState(...)` whenever the access token rotates — the bridge's `useEffect` reacts to that change and reconnects with the new token. No extra plumbing required.

---

## Contextual docs links

Every admin / configuration page deep-links to the section of the public docs site
(<https://accessflow.io/docs/>) that explains it, so an admin never has to leave the app
and hunt for the right section. The page declares only *which* section it maps to; the URL and the
rendering live in one place.

`src/config/docs.ts` owns both halves:

- **`DOCS_BASE_URL`** — the docs site root. A hardcoded constant, deliberately *not* runtime-
  overridable like `apiBaseUrl` / `wsUrl`: the docs deploy with the marketing site, not per-install.
- **`DOCS_ANCHOR_PAGES` / `DOCS_ANCHORS` / `DocsAnchor`** — the `as const` map from every linkable
  anchor to the chapter page that owns it, the anchor list derived from it, and the literal union.
  Passing an anchor that isn't in the map is a compile error.
- **`docsUrl(anchor)`** — builds the absolute `…/docs/<chapter>/#anchor` URL.

A page opts in by passing the anchor to its existing `PageHeader`:

```tsx
<PageHeader
  docsAnchor="cfg-review-plans"
  title={t('admin.review_plans.title')}
  subtitle={t('admin.review_plans.subtitle')}
/>
```

The deployment-governance admin surface uses two anchors: `cfg-deployment-pipelines`
(`/docs/configuration/review-workflows/#cfg-deployment-pipelines`) on `DeploymentPipelinesPage` —
the conceptual reference — and `guide-deployment-approval`
(`/docs/guides/deployment-approval/#guide-deployment-approval`) on
`DeploymentPipelineSettingsPage`, the step-by-step setup runbook, which is what someone standing on
a half-configured pipeline actually needs (AF-773). The wider CI reference at
`/docs/iac/#iac-deployment-gate` is linked from both of those pages rather than from the app, so it
needs no anchor entry of its own.

`PageHeader` renders it as a "View docs" link (`target="_blank"` + `rel="noopener noreferrer"`,
label and `aria-label` via `t()`) in the header row, to the left of `actions` — so it stays clear of
the page's primary call to action. The prop is optional; end-user flow pages don't pass one.

**Adding a page:** add its anchor to `DOCS_ANCHOR_PAGES` naming the owning chapter, ship a matching
`id` in that chapter under `website/docs/`, *and* add the anchor to `LEGACY_DOCS_ANCHORS` in
`website/app.js` (the permanent forwarder for the pre-split `/docs/#anchor` form that already-released
self-hosted frontends still emit). `src/config/__tests__/docs.test.ts` asserts all three halves agree,
so a typo on any side fails CI.

---

## Environment Variables

Two values drive the frontend: the REST base URL and the WebSocket URL. They are read through a
single module — `src/config/runtimeConfig.ts` — which exposes `getApiBaseUrl()` and `getWsUrl()`.
Resolution precedence:

1. **`window.__APP_CONFIG__`** — set synchronously by `public/runtime-config.js`, loaded from
   `index.html` *before* the React bundle. This is the production override path: replace one
   file in the served static root (Docker bind-mount, Kubernetes ConfigMap, `sed` in an
   entrypoint) to retarget the same image at a different backend without rebuilding.
2. **`import.meta.env.VITE_*`** — read by Vite at build time. Use for `npm run dev` only; the
   values are baked into the production bundle and cannot be changed at container runtime.
3. **Localhost defaults** — `http://localhost:8080` and `ws://localhost:8080/ws`.

Build-time `.env` (for `npm run dev`):

```env
VITE_API_BASE_URL=http://localhost:8080
VITE_WS_URL=ws://localhost:8080/ws
```

Runtime override (`public/runtime-config.js`, shipped at
`/usr/share/nginx/html/runtime-config.js` in the image):

```js
window.__APP_CONFIG__ = {
  apiBaseUrl: "https://api.example.com",
  wsUrl: "wss://api.example.com/ws",
};
```

Never read `import.meta.env.VITE_*` directly from components — always go through
`getApiBaseUrl()` / `getWsUrl()` so the precedence stays consistent. See
[docs/09-deployment.md → "Frontend Runtime Configuration"](09-deployment.md#frontend-runtime-configuration)
for deployment recipes (Docker Compose, Helm).

---

## Routing Structure

```
/setup                              → SetupPage (4-step wizard: org+admin, governance domains, optional governance preset, optional system SMTP)
/login                              → LoginPage (also renders the TOTP verification stage)
/invite/:token                      → AcceptInvitePage (public; previews + accepts a user invitation)
/forgot-password                    → ForgotPasswordPage (public; request a password-reset email)
/reset-password/:token              → ResetPasswordPage (public; previews + consumes a password-reset token)
/auth/saml/callback                 → SamlCallbackPage

/dashboard                          → DashboardPage (lazy; default post-login home for non-auditor roles, AF-498)
/editor                             → QueryEditorPage
/my-requests                        → MyRequestsPage (lazy; everything the caller submitted, across the five request kinds — #1457)
/my-access                          → MyAccessPage (lazy; own access per datasource + what else can be requested — #1451)
/queries                            → QueryListPage  (filters and page live in the URL and columns can be hidden, see [List state](#list-state-and-column-chooser-1506), and both can be kept as a [saved view](#saved-views-1507); header **Export CSV** button hits `GET /queries/export.csv` with the active server-side filters — `status`, `datasource_id`, `application_name`, `from`, `to`, `query_type`. Client-only filters on the page, namely the free-text search and risk-level select, are sent neither to the export nor to the list. The page's search box matches the id, submitter and datasource name of the rows already loaded; it is not the `q` of `GET /queries`, which matches the start of the id and the SQL text (#1477) and which the export does not take. The mutation downloads via a temporary `<a>` element and shows a warning toast when the response carries `X-AccessFlow-Export-Truncated: true`.)
/queries/:id                        → QueryDetailPage
/reviews                            → ReviewHubPage (unified review queue — one permission-gated tab per request kind synced to `?tab=queries|api|deployments|rollbacks`; the Queries tab's header carries the **Enable push approvals** toggle — AF-444; #772)
/api-reviews                        → redirect → /reviews?tab=api (#772)
/reviews/:id/decide                 → PushDecidePage (lazy; REVIEWER/ADMIN — one-tap push decide landing with step-up auth, AF-444)
/reviews/attestations               → AttestationWorklistPage (lazy; REVIEWER/ADMIN — certify/revoke recertification items, bulk supported, AF-384; usage-evidence column + staleness-first server ordering + paging, #625; Resource column + API connector items with operation scope and a removed-operations badge, #1328)
/request-groups                     → RequestGroupListPage (lazy; grouped-request history — AF-501)
/request-groups/new                 → GroupBuilderPage (lazy; build + reorder + submit a grouped request — AF-501)
/request-groups/:id/edit            → GroupBuilderPage (lazy; re-open an own DRAFT for editing — #559)
/request-groups/:id                 → RequestGroupDetailPage (lazy; ordered step-by-step progress, live via WebSocket — AF-501)
/schema-change-sets                 → SchemaChangeSetListPage (lazy; SCHEMA_CHANGE_MANAGE — change sets with a ladder strip — #883)
/schema-change-sets/:id             → SchemaChangeSetDetailPage (lazy; SCHEMA_CHANGE_MANAGE — statement editor, promotion ladder, history — #883)
/schema-drift                       → SchemaDriftPage (lazy; SCHEMA_CHANGE_MANAGE — drift findings grouped by environment — #883)
/deployments                        → DeploymentListPage (lazy; deployment requests, own-scoped for non-reviewers — #696)
/deployments/:id                    → DeploymentDetailPage (lazy; metadata + AI risk + approvals + releasability banner + outcome timeline, plus the reviewer's approve/reject (#770) — #696)
/deployment-reviews                 → redirect → /reviews?tab=deployments, or ?tab=rollbacks when the legacy URL carried it (#772)
/deployment-versions                → DeploymentVersionsPage (lazy; any of DEPLOYMENT_PIPELINE_MANAGE / DEPLOYMENT_REVIEW / QUERY_ADMIN — org-wide version matrix with drift badges — #743)
/deployment-versions/:pipelineId    → PipelineVersionsPage (lazy; unguarded — the server's 404-never-403 rule is the gate, so can_trigger holders reach their own pipelines — #743)
/deployment-metrics                 → DeploymentMetricsPage (lazy; any of DEPLOYMENT_PIPELINE_MANAGE / DEPLOYMENT_REVIEW / QUERY_ADMIN — DORA + approval-SLA tiles, charts and per-environment breakdown — #987)
/deployment-metrics/:pipelineId     → PipelineMetricsPage (lazy; unguarded — the same 404-never-403 rule — #987)
/profile                            → ProfilePage

/datasources                        → DatasourceListPage
/datasources/new                    → DatasourceCreateWizardPage
/datasources/:id/settings           → DatasourceSettingsPage

/admin                              → SettingsHubPage (lazy; any authenticated — cards for every configuration page the user's own menu offers, #1465)
/admin/checkup                      → ConfigurationCheckupPage (lazy; SETUP_PROGRESS_VIEW — every configuration check, what it means and where to fix it, #1466)
/admin/users                        → UsersPage
/admin/roles                        → RolesPage (lazy; custom roles + permission-matrix editor — AF-522)
/admin/groups                       → GroupsListPage (lazy; user groups — AF-353)
/admin/groups/:id                   → GroupDetailPage (lazy; group membership — AF-353)
/admin/service-accounts             → ServiceAccountsPage (lazy; SERVICE_ACCOUNT_MANAGE — non-human identities list + create — #875)
/admin/service-accounts/:id         → ServiceAccountSettingsPage (lazy; SERVICE_ACCOUNT_MANAGE; tabs synced to ?tab=: overview, api-keys, mcp-tools, limits, attributes, principals, activity — #875, #1130)
/admin/audit-log                    → AuditLogPage
/admin/audit-sinks                  → AuditSinksPage (lazy; external SIEM/WORM audit sinks with per-sink delivery health — #628)
/admin/auditor                      → AuditorDashboardPage (lazy; AUDITOR or ADMIN — compliance reports + signed exports, AF-459)
/admin/anomalies                    → AnomaliesPage (lazy; AUDITOR or ADMIN — behavioural anomaly detection / UBA, AF-383)
/admin/attestation                  → CampaignListPage (lazy; ADMIN — access-recertification campaign list + create, AF-384; CONNECTOR / ORGANIZATION_CONNECTORS scopes with an API connector picker, #1328)
/admin/attestation/:id              → CampaignDetailPage (lazy; ADMIN — campaign items + open/cancel + evidence CSV export, AF-384; usage-evidence column, #625; Resource column, #1328)
/admin/over-provisioned-access      → OverProvisionedAccessPage (lazy; ADMIN or AUDITOR — unused/over-scoped standing grants + CSV export, #625)
/admin/privileged-access            → PrivilegedAccessPage (lazy; ADMIN or AUDITOR — QUERY_ADMIN holders and break-glass grantees with query evidence, #968)
/admin/access-simulations           → AccessSimulationPage (lazy; ADMIN or AUDITOR — query decision trace + effective-access reverse index, #1066)
/admin/lifecycle/policies           → LifecyclePoliciesListPage (lazy; ADMIN — retention/erasure-rule list + create + delete + dry-run preview; create modal embeds the shared ErasureConfigForm (target/columns/conditions/raw-WHERE; schema-driven cascading table→column pickers with free-text fallback when introspection is unavailable, #548) + cron field, AF-499/AF-519)
/lifecycle/erasure-reviews          → ErasureReviewQueuePage (lazy; REVIEWER/ADMIN — review-plan-based right-to-erasure review queue, optimistic approve/reject + scope snapshot, AF-519)
/lifecycle/erasure                  → ErasureSubmitPage (lazy; any authenticated — self-service erasure request submit (shared ErasureConfigForm, schema-driven target pickers #548) + my-requests list with cancel, AF-499/AF-519)
/admin/ai-configs                   → AiConfigListPage
/admin/ai-configs/new               → AiConfigCreateWizardPage (3-step wizard; connection step includes the optional system-prompt editor + RAG section)
/admin/ai-configs/:id               → AiConfigEditPage (edit connection + the per-config system prompt + RAG knowledge base)
/admin/ai-analyses                  → AiAnalysesPage (dashboard — risk-score-over-time + top categories + top submitters, lazy)
/admin/datasource-health            → DatasourceHealthPage (per-datasource pool ring + 24h query/latency/error stats, lazy)
/admin/routing-policies             → RoutingPoliciesPage (lazy; policy-as-code routing — AF-379)
/admin/decision-hooks               → DecisionHooksPage (lazy; ROUTING_POLICY_MANAGE — external policy decision hook — #945)
/admin/sql-review                   → SqlReviewRulesetsPage (lazy; SQL_REVIEW_MANAGE — deterministic SQL review rulesets — #865; ?tab=rules → custom rules — #1011)
/admin/deployment-pipelines         → DeploymentPipelinesPage (lazy; DEPLOYMENT_PIPELINE_MANAGE — pipeline CRUD — #696)
/admin/deployment-pipelines/:id     → DeploymentPipelineSettingsPage (lazy; tabs synced to ?tab=: general / environments / versions / metrics / permissions / freeze windows / routing policies / simulate / CI setup — #696, #743, #1066, #987)
/admin/notifications                → NotificationsPage
/admin/languages                    → LanguagesConfigPage
/admin/governance-domains           → GovernanceDomainsPage (SETUP_PROGRESS_VIEW — the org's own API / deployment domain switches and self-service surface switches, #926)
/admin/governance-presets           → GovernancePresetsPage (lazy; REVIEW_PLAN_MANAGE on the route, all three preset permissions in the page — quick-start governance presets, #1436)
/admin/drivers                      → CustomDriversPage (admin-uploaded JDBC drivers)
/admin/saml                         → SamlConfigPage
/admin/scim                         → ScimConfigPage (lazy; SCIM 2.0 provisioning — #621)
/admin/network-zones                → NetworkZonesPage (lazy; NETWORK_ZONE_MANAGE — datasource visibility by client network, #1423)
/admin/oauth2                       → OAuth2ConfigPage (lazy)
/admin/slack                        → SlackConfigPage (lazy; Slack app config — AF-362)
/admin/langfuse                     → LangfuseConfigPage (lazy; Langfuse tracing + prompt management — AF-333)
/admin/help-agent                   → HelpAgentConfigPage (lazy; in-app help chat agent settings + corpus status — AF-906)
/auth/oauth/callback                → OAuthCallbackPage (lazy, unauthenticated)
*                                   → NotFoundPage (any other path, inside the app shell — #1510)
```

All routes except `/login`, `/setup`, `/invite/:token`, `/forgot-password`, `/reset-password/:token`, `/auth/saml/callback`, and `/auth/oauth/callback` are protected by an `AuthGuard` component (see [Unknown pages, no access and missing items](#unknown-pages-no-access-and-missing-items-1510)). Route and nav gating is **permission-based** (AF-522): `AuthGuard` takes `requirePermission` (any-of over the `permissions` array carried in the auth payload) and `Sidebar` items declare `permissions: Permission[]` — the helpers live in `utils/permissions.ts` (`hasPermission`, `hasAnyPermission`, `usePermission`). Custom roles therefore gate correctly with no role-name special-casing; `/profile` is available to every authenticated user.

### Unknown pages, no access and missing items (#1510)

A signed-in user who opens a page that is unknown, not included in their role or about a missing item
is told so at the address they opened. There is no `/404` or `/403` route.

| Case | What shows |
|---|---|
| Signed out, on any guarded or unknown path | `AuthGuard` redirects to `/login` |
| Signed in without the permission a route needs (`requirePermission`, `requirePlatformAdmin`) | `ForbiddenPage`, in the app shell. It never names the missing permission |
| Signed in, on a path with no route | `NotFoundPage`, in the app shell, with a button that opens the command palette (`useOpenCommandPalette()`) |
| A detail page whose item answers **404** | `ResourceNotFound` under the page's header |
| A detail page whose item fails in any other way | `LoadError`: the server's `detail` and **Retry** |

The three screens are in `components/common/RouteStatus.tsx`. Some redirects remain: `/` to the home
page, the legacy review URLs to their tab, and every path to `/setup` until the first administrator
exists.

- **Only a 404 is "not found".** The server answers 404 for an item that does not exist and, with few
  exceptions (a request group of the caller's own organization is a 403), for one the caller may not
  see, so `ResourceNotFound` has one wording for both. Decide with
  `isNotFoundError` (`utils/loadState.ts`), never from the error code or the message. A 403, a 500 and
  a lost connection are failures, not missing items.
- **`ForbiddenPage` is for routes only.** The guards are in the JavaScript bundle, so the screen
  reveals nothing. Never show it for an item the server refused.
- **A detail page** passes its main query to `useLoadFailure` and, while there is no data, shows its
  skeleton or `DetailLoadError` (`components/common/DetailLoadError.tsx`), which shows
  `ResourceNotFound` for a 404 and `LoadError` for anything else. `DetailLoadErrorPage` adds the page
  header, for a page whose own header needs the item.
- **When a refresh fails**, the item already on screen stays, edits included, under a
  `DetailRefreshError` banner with **Retry**. A 404 then shows the wording of `ResourceNotFound`.

### Sidebar navigation (AF-837)

> **This file and `locales/en.json` are help-corpus sources (#925).** The in-app help assistant's
> menu vocabulary — every destination's label, its full `Group → Subgroup → Item` path and the
> permissions that reveal it — is parsed out of the `GROUPS` literal below and the `nav.*` keys it
> resolves. Renaming an entry or moving it between groups means regenerating
> `help-corpus/` (`node .github/scripts/build-help-corpus.mjs`) in the same commit, or the
> `help-corpus` CI job fails; a route with no `ROUTES` line in that script fails it too. See
> [help-corpus/README.md](../help-corpus/README.md) → "The UI vocabulary, and why it is derived".

`components/common/Sidebar.tsx` renders a **three-level** nav model:

```ts
interface NavSubGroup {
  id: string;
  label: string;
  items: NavItem[];
  domain?: GovernanceDomain;  // #926; absent ⇒ the always-on database domain
}
interface NavGroup {
  id: string;
  label?: string;          // absent ⇒ no divider heading (the top generic group)
  items?: NavItem[];       // rendered flat, directly under the group heading
  subgroups?: NavSubGroup[];
}
```

A group's own `items` always render **above** its `subgroups`, so a group can mix ungrouped
entries with sub-sections (only `system` does today). `NavItem` is unchanged — `permissions`
still gates each entry.

| Group | Sub-section | Routes |
|---|---|---|
| *(no heading)* | *(none)* | `/dashboard`, `/my-requests`, `/reviews` (the unified review queue — any of `QUERY_REVIEW` / `API_REQUEST_REVIEW` / `DEPLOYMENT_REVIEW`; the pending badge sums every queue the viewer may work, #772) |
| `WORKFLOW` | **Database** | `/editor`, `/queries` |
| | **API** *(domain `apis`)* | `/api-editor`, `/api-call-templates`, `/api-requests` |
| | **Deployments** *(domain `deployments`)* | `/deployments`, `/deployment-versions`, `/deployment-metrics` |
| | **Request groups** | `/request-groups`, `/request-groups/reviews` |
| | **Access & lifecycle** | `/my-access`, `/access-requests`, `/lifecycle/erasure`, `/lifecycle/erasure-reviews`, `/reviews/attestations` |
| `CONNECTIONS` | **Database** | `/datasources`, `/admin/connectors`, `/admin/drivers` |
| | **API** *(domain `apis`)* | `/api-connectors` |
| | **Deployments** *(domain `deployments`)* | `/admin/deployment-pipelines` |
| `IDENTITY & ACCESS` | **Identity** | `/admin/users`, `/admin/groups`, `/admin/roles`, `/admin/service-accounts`, `/admin/saml`, `/admin/oauth2`, `/admin/scim` |
| | **Access control** | `/admin/access-requests`, `/admin/review-plans`, `/admin/routing-policies`, `/admin/decision-hooks`, `/admin/sql-review`, `/admin/network-zones`, `/admin/over-provisioned-access`, `/admin/privileged-access`, `/admin/access-simulations`, `/admin/break-glass` |
| `GOVERNANCE & AUDIT` | **Data governance** | `/admin/data-classifications`, `/admin/lifecycle/policies`, `/admin/attestation` |
| | **Audit & compliance** | `/admin/audit-log`, `/admin/audit-sinks`, `/admin/auditor` |
| `SYSTEM` | *(none)* | `/admin/checkup`, `/admin/datasource-health`, `/admin/anomalies`, `/admin/notifications`, `/admin/slack`, `/admin/languages`, `/admin/governance-domains`, `/admin/governance-presets` |
| | **AI** | `/admin/ai-configs`, `/admin/ai-analyses`, `/admin/langfuse`, `/admin/help-agent` |
| `PLATFORM` | *(none)* | `/admin/organizations`, `/admin/jobs` |

**Scheduled jobs (`/admin/jobs`, #923).** `JobsPage` (platform admins only — `AuthGuard
requirePlatformAdmin`, `platformAdmin: true` nav item) reads `GET /platform/jobs` through
`src/api/jobs.ts` (`jobKeys`) and renders one row per registered `@Scheduled` job: module, cadence,
last status (`JobStatusPill`, colours from `jobExecutionStatusColor`, which shows an abandoned
`RUNNING` row as a warning), last run, duration, a consecutive-failures badge and the summary-window
counts. `scheduling_enabled=false` with no jobs renders a "Scheduler disabled" empty state rather
than "no jobs"; `recording_enabled=false` adds a warning banner. Clicking a row opens
`components/jobs/JobExecutionsDrawer`, whose body is keyed by job name (page and status filter reset
without a `useEffect`) and pages `GET /platform/jobs/{jobName}/executions` server-side, with a
failed run's error in an expandable row. Read-only: there are no mutations.

`/admin/slack` is the one entry that **moved groups**: it left what is now `IDENTITY & ACCESS` for `SYSTEM`, next to
`/admin/notifications` — it is a notification channel, not a security control.

Behaviour:

- **The Settings link (#1465)** goes to the settings hub, `/admin`. It is `settingsNavItem(t)`, declared
  beside the `GROUPS` literal rather than in it, and renders above the first group the hub covers —
  only when `hubGroups(...)` is non-empty. It cannot be pinned, and it is active only on `/admin`
  itself, never on the `/admin/…` pages below it.
- **Default closed.** Every sub-section starts collapsed; expanding is opt-in. A first login
  shows a short nav of group headings, the entries of the top group and the Settings link, and the user opens the
  sections they work in.
- **Persisted.** Expanded sub-section ids live in `preferencesStore.navExpandedSubgroups`
  (`toggleNavSubgroup`), persisted under `af-preferences` and synced to the user's other browsers
  ([Preference sync](#preference-sync-1504)). It is an **allow-list** of ids, so a
  sub-section added later starts collapsed like every other, and an older payload that predates
  the key falls back to `[]` through zustand's shallow merge. The
  v1 → v2 migration drops the retired `navCollapsedSubgroups` deny-list without inverting it —
  everyone starts fully collapsed once.
- **Active route always visible.** A sub-section containing the active route renders open
  regardless of the stored state, so a deep link — or a fresh login straight onto a page — never
  leaves the current page hidden behind a closed header. Its header is `disabled` while that
  holds: toggling could not change anything on screen, so a live control there would be a dead
  button announcing the wrong action. Its `aria-label` says so (`nav.section_locked_open`);
  sibling headers in the same group stay interactive.
- **One entry highlights at a time.** Nav destinations nest (`/request-groups` and
  `/request-groups/reviews`, `/reviews` and `/reviews/attestations`), so the active item is the
  **longest** declared path matching the current location, not every prefix of it. `NavLink`
  takes the callback form of `className` so react-router's own plain-prefix `active` class is
  not appended on top.
- **Icon rail.** When the sidebar is collapsed there is no room for headers: sub-section headers
  are dropped, every item renders flat, and each block (a group's own items, then each
  sub-section) is separated by `.af-sidebar-divider-line`. No collapsing inside the rail.
- **Permission filtering** cascades: invisible items are dropped, then sub-sections left empty,
  then groups left with neither items nor sub-sections. A sub-section that survives with a single
  item still renders its header, so positions stay predictable across roles.
- **Governance-domain filtering (#926)** runs first, on whole sub-sections: a `NavSubGroup` whose
  `domain` the organization switched off is dropped before its items are permission-filtered. It is
  **visibility, never entitlement** — an enabled domain grants nothing, a disabled one hides only
  entries the user could already see, every route stays registered and every deep link still works.
  The flags come from `governanceDomainsOf(user)` over the same signed-in user the permission
  checks use, so the nav can never disagree with itself; both default to `true` when absent, which
  is what keeps a session issued before #926 rendering the full nav.
- **Accessibility (a11y).** Each header is a real `<button aria-expanded aria-controls>` whose accessible name is
  `nav.expand_section` / `nav.collapse_section`; the controlled item list carries
  `id="af-nav-sub-<subgroup id>"`. Labelled groups are `role="group" aria-label="<group label>"`,
  which is what tells apart the sub-sections that reuse a label (**Database**, **API** and
  **Deployments** each appear under two groups).

Labels are `t()`-keyed under `nav.sub_*` (plus `nav.group_connections`, which replaced
`nav.group_data`) in all eight locales.

### Governance domains — the discovery model (#926)

`organizations.governs_apis` / `.governs_deployments` (AF-898) reach the SPA on the auth payload
(`AuthUser.governs_apis` / `.governs_deployments`, both **optional**) and are read through one
place — `hooks/useGovernanceDomains.ts`:

```ts
export type GovernanceDomain = 'apis' | 'deployments' | 'accessRequests' | 'erasureRequests';
export type GovernanceDomains = Record<GovernanceDomain, boolean>;
export function governanceDomainsOf(user: AuthUser | null | undefined): GovernanceDomains;
export function useGovernanceDomains(): GovernanceDomains;   // the same, over authStore
```

`accessRequests` / `erasureRequests` are not governance domains but the two self-service
surfaces an organization can choose not to offer — `organizations.offers_access_requests` /
`.offers_erasure_requests`, on the auth payload as `AuthUser.offers_access_requests` /
`.offers_erasure_requests` (also optional). They ride the same record and the same rules.

Three surfaces consume the governance domains: the sidebar (`NavSubGroup.domain` for a whole
sub-section, `NavItem.domain` for a single entry — both filtered in `visibleNavGroups`, so the
command palette and breadcrumbs follow), the review-hub tabs (`REVIEW_HUB_TAB_DOMAIN`) and the
dashboard widget catalogue (`WIDGET_DOMAIN`). The self-service flags are item-level: **Request
access** and **Access requests** (`/admin/access-requests`) carry `domain: 'accessRequests'`,
**Request erasure** and **Erasure review** carry `domain: 'erasureRequests'`, and the
`myAccessRequests` widget maps to `accessRequests`. `accessRequests` also hides the shortcuts that
lead to the request form, read through `useGovernanceDomains`: the schema tree's request link
(`QueryAuthoringPanel` → `SchemaTree.showRequestAccess`), the editor's **Request access** buttons
(the no-datasource empty state, and the refused-submission alert, which then says to ask an
administrator), on **My access** the **Request more** buttons and the *Available to request*
section, whose two queries are then not sent. Two deliberate exceptions keep switched-off work
reachable:

- **Entries come back while work reaches them.** `NavItem.showWhile` names the kind of work:
  **Access requests** and **Erasure review** carry `'reviewQueue'`, **Request erasure** carries
  `'ownRequests'` (that page is the only one listing and cancelling a user's erasure requests).
  `useSwitchedOffSurfaceWork(user)` probes (`size=1`) only a surface that is off and only what the
  user could act on — a queue they may review (re-checked every 30 s), their own erasure requests —
  and `visibleNavGroups` offers the entry while the answer is non-empty. A probe that fails counts
  as work, so a failing check never hides an entry; one still loading counts as none. A review
  page comes back within about 30 s for someone who has the app open; it is not a notification.
  The user's own erasure requests are not polled: submitting or cancelling one in the app
  refreshes the answer, and one filed through the API shows after the next page load. Requests of
  any status count, because that page is also the only history of them. `visibleNavGroups` takes
  the result as a required argument, so a consumer cannot omit it; every one (sidebar, command
  palette, breadcrumbs, `g` shortcuts, settings hub, checkup) passes the same probe.
- **A user's own access requests stay on My requests.** `useMyRequests` always fetches the `access`
  kind; with the surface off it is offered as a filter only while the user has any.

Two rules hold everywhere:

- **Permission AND domain.** An enabled domain grants nothing; a disabled one hides only what the
  user could already see. No route is unregistered, no `AuthGuard` check changes, no endpoint's
  authorization moves — hiding a domain must never 403 anyone, and the notification deep links
  into `/deployments` and `/reviews?tab=deployments` keep working.
- **Fail open on unknown.** An absent flag reads as `true`. A session issued before #926, or any
  payload that omits one, renders exactly as it did before; only an explicit `false` hides
  anything.

`GovernanceDomainsPage` (`/admin/governance-domains`, nav entry in **System**, guarded on
`SETUP_PROGRESS_VIEW`) is the in-app way back for an org admin who declined a domain in the
first-run wizard — before #926 that needed a platform admin on `/admin/organizations/:id`. Two
sections — **Governance domains** (the two `governs_*` switches) and **Self-service requests**
(the two `offers_*` switches) — over `GET`/`PUT /admin/governance-domains`; the SPA always sends
all four flags. On save it patches the cached session user through `authStore.patchUser`, so the
sidebar, review tabs and dashboard react on that render rather than at the next token refresh.
`OrganizationDetailPage` carries the same four switches for a platform admin.

### Governance presets (#1436)

`GovernancePresetsPage` (`/admin/governance-presets`, nav entry in **System**) shows the three quick-start
presets over `GET /admin/governance-presets` and applies one with
`POST /admin/governance-presets/{key}/apply` (`api/governancePresets.ts`). See
[Governance presets](05-backend.md#governance-presets-1434-1435) for what each contains.

- **The server decides what is created or skipped.** The page renders the preview it is given and sends
  only the preset key. The result panel is built from the apply response, not from the preview, because
  the two can differ. The query has `staleTime: 0`, because the answer depends on objects edited on other
  pages. A failed background refetch never replaces the page, so it cannot hide an apply result.
- **All three permissions.** The endpoints need `REVIEW_PLAN_MANAGE`, `ROUTING_POLICY_MANAGE` **and**
  `SQL_REVIEW_MANAGE`; `canManageGovernancePresets` in `utils/permissions.ts` is the one check. `AuthGuard`
  is any-of, so the route asks for `REVIEW_PLAN_MANAGE` and the page itself shows the missing permissions
  without calling the API. The nav entry sets `requireAllPermissions` on its `NavItem`, which makes
  `visibleNavGroups` treat `permissions` as all-of for the sidebar and the command palette alike.
- **`GovernancePresetPreview`** (`components/admin/`) is the per-item list. It loads the SQL review rule
  names itself and falls back to the rule id. A skipped item shows no settings: they are the preset's, not
  those in force. A plan's `requires_ai_review` reads "AI review, where AI analysis is turned on", not the
  review plan form's "Require AI review": a preset works without an AI provider. The setup wizard shows the
  same component.
- On the page, an apply, successful or not, invalidates the preset, review plan, routing policy, SQL review and setup-progress keys.
- The empty states of the review plans, routing policies and SQL review pages link here through
  `GovernancePresetHint`, under the same check.

### Setup wizard

`SetupPage` is a four-step state machine (`Step = 'account' | 'domains' | 'preset' | 'smtp'`).

Step 1 collects org name + admin email/password and **only advances** — it fires no request. `POST /auth/setup` is one-shot, so it must carry the governance-domain answer, which does not exist yet at that point; the button therefore reads **Continue**, not "Create admin".

Step 2 (AF-898) asks which domains the organization plans to govern: two switches, **Govern outbound API calls** and **Gate CI/CD deployments**, each off by default with one explanatory line and a `docsUrl()` deep link to the matching docs chapter. Database access governance is always on and has no switch. This is the step that submits `POST /auth/setup` — **Create admin** sends the switch values, **Skip — databases only** sends both as `false`; both paths create the admin. The response returns a `LoginResponse` and sets the refresh cookie so the SPA can call admin endpoints as the freshly-created admin. A failure keeps the user on this step with the shared error `Alert`, both buttons still live. **Back** returns to step 1 with the typed values intact — the request can be rejected on an account field (409 `EMAIL_ALREADY_EXISTS`), which lives on the previous step. Copy is `t()`-keyed under `auth.setup.domains.*`.

Each step carries its own `key`, so React remounts rather than reusing the fiber: rc-field-form latches both the `form` prop and `initialValues` on first mount, so without the keys only `accountForm` would ever be bound and every step's `initialValues` after the first would be silently dropped.

The answer is changeable later by an org admin on `/admin/governance-domains` (`GovernanceDomainsPage`, `PUT /admin/governance-domains`, `SETUP_PROGRESS_VIEW` — #926). The same two switches also remain on `/admin/organizations/:id` (`OrganizationDetailPage`, `PUT /platform/organizations/{id}`) for a platform admin managing any tenant; the first-run admin is provisioned as a platform admin, so both routes are open to them.

Step 3 (#1437, `SetupPresetStep`) optionally applies a [governance preset](#governance-presets-1436). It sits here because applying one is an authenticated call, and there is no session before `POST /auth/setup` returns. It has no **Back** button, because by now the admin exists and that request cannot be replayed.

- The three presets come from `GET /admin/governance-presets` as an AntD `Radio.Group` with nothing preselected. Choosing one shows its `GovernancePresetPreview` below the radio, outside its label, because the preview can contain links.
- **Apply and continue** is disabled until a preset is chosen. It calls `POST /admin/governance-presets/{key}/apply`, invalidates the setup-progress and preset keys, and moves on to SMTP. The onboarding checklist then shows its review-plan step as done.
- **Skip for now** moves on without a request.
- A failure never blocks setup. A failed apply shows the server's `detail` and trace id directly above the buttons (the open preview would push the wizard's shared `Alert` off the screen), reloads the preview (a lost response may still have created the objects) and leaves both buttons usable. If the list cannot be loaded, the step shows the error with **Retry**, and Skip still works.
- The copy says that no AI provider is needed, and what is missing until there is one: queries have no risk rating, so `SMALL_TEAM` approves reads without that check.

Copy is `t()`-keyed under `auth.setup.preset.*`; everything about the presets themselves reuses `admin.governance_presets.*`.

Step 4 is optional system-SMTP configuration that posts to `PUT /admin/system-smtp` — the **Skip for now** button bypasses it and lands on `/queries`. Users can configure or change SMTP later from `/admin/notifications` (the **System SMTP** card sits above the channels grid).

### Search on `/admin/users`

The text search is sent to the server as `q` (name or email, at most 100 characters) and kept in the
URL, so `/admin/users?q=<email>` opens the list filtered by that address; the command palette links
there (#1479). Such a link clears the other filters. The role and sign-in method filters narrow only
the page already loaded.

### User invitations on `/admin/users`

The primary action button is a `Dropdown.Button` — the default click sends an email invitation (`POST /admin/users/invitations`), while the dropdown menu holds *Invite several people* (`BulkInviteDrawer`, #1494) and the "Create with password" path (`POST /admin/users`).

The page has two tabs (#1493), deep-linkable as `?tab=users` (the default) and `?tab=invitations`: `pages/admin/users/UsersTab.tsx` and `InvitationsTab.tsx`. Both lists keep `q` and `page` in the URL under the same names, so only the open tab is mounted (`destroyOnHidden`) and switching tabs keeps nothing but `tab`.

**Invitations tab.** A server-paginated list of every invitation, newest first, with its status (*Pending*, *Expired*, *Accepted*, *Revoked*), role and groups. `status`, `q` (email) and `page` are server-side. No `sort` is sent, because the endpoint's default carries the tie-breaker. Each row can be resent (`POST …/invitations/{id}/resend`) or revoked (`DELETE …/invitations/{id}`) while it is pending or expired. Only such rows can be selected, and **Resend selected** / **Revoke selected** cover the selected rows on the current page (`POST …/invitations/bulk-action`). If some of them fail, a toast gives the numbers and an alert above the table names each with its reason; the reasons are not put in the rows, because such a row may be gone after the refetch. The bulk call and its result are held by `UsersPage` (`useInvitationBulkAction`), so they survive a tab switch. The list is refetched after a failed call too: a proxy can time out while the server still finishes the batch. After such a resend the selection is cleared and the admin is asked to check the expiry dates first, because a second resend breaks the links of the first.

**Invite modal** (`InviteByEmailModal.tsx`). **Groups** (at most 20, matching the backend) is shown only with `GROUP_MANAGE`, which the server requires for a non-empty `group_ids` and for the group list itself. Below the field are the names of the [default groups](05-backend.md#default-groups-for-new-users-1490) that the person also joins. A default group that an identity provider claimed over SCIM later is named too, although it is skipped: the API does not return the external id. The two 409s about the address (`INVITATION_EMAIL_ALREADY_MEMBER`, `DUPLICATE_PENDING_INVITATION`) show on the email field and the modal stays open. The groups field is `InviteGroupsField.tsx`, shared with the drawer below.

**Invite several people** (`BulkInviteDrawer.tsx`, #1494) invites up to 100 people with `POST /admin/users/invitations/bulk`, in three steps. It opens from the dropdown menu and from the empty state of the Invitations tab. Reopening it always starts with an empty form.

1. **People.** Paste addresses (separated by a new line, comma, semicolon or white space; `Name <address>` sets the display name) or choose a `.csv` file of at most 1 MB. The file is read in the browser and never uploaded. A role is required for the batch; groups need `GROUP_MANAGE`. *Continue* waits until the roles and groups have loaded, because names are resolved against them. If the groups fail to load, only a file that names groups is stopped here. So is a file that is empty, is not UTF-8, has no `email` column or a repeated column, or has a quoted value that never ends.
2. **Check.** `bulkInviteParse.ts` (pure, no React) resolves every row to *Ready* or *Problem* with a translated reason. Rows with a problem are not sent, and any row can be removed. A removed row stays removed when the admin goes back to change the role or groups; changing the list itself reads it again. A list with more than 100 ready rows is not cut: *Send invitations* stays disabled and the counters say how many are over. These checks are a preview only.
3. **Results.** One row per invitation, in the order sent, with the server's own status and `error`. Answers are matched by position. The list can be filtered by status, and *Copy emails that failed* copies the `INVALID` and `FAILED` ones.

The CSV needs a header row. Column names are case-insensitive, values may be quoted (RFC 4180), the delimiter is `,` or `;` (taken from the header line), and the file must be UTF-8.

| Column | Value |
|---|---|
| `email` | Required. |
| `display_name` | Optional, at most 255 characters. |
| `role` | Role **name**, case-insensitive (`ANALYST`, or a custom role). Empty keeps the role of the batch. |
| `groups` | Group names, case-insensitive, separated by `\|`, at most 20. They replace the groups of the batch; empty keeps them, so a row cannot ask for no groups. Needs `GROUP_MANAGE`. |

Any other column is named in a warning on the second step. A value with no column name above it is a row problem, because it usually means an unquoted delimiter. Zero-width and direction marks are removed from addresses. A row sends `role_id` or `group_ids` only where they differ from the batch. A display name or group list that is too long is a row problem here, because the server would refuse the whole request for it. An address counts as repeated only after an earlier row that is ready, so a row with a problem does not hide a good one.

A request that fails as a whole keeps the second step open with the server's `detail`; `SYSTEM_SMTP_NOT_CONFIGURED_FOR_INVITE` also links to `/admin/notifications` (in a new tab, so the list is kept) for an admin with `NOTIFICATION_CHANNEL_MANAGE` and `SMTP_CONFIGURE`. The message takes the focus, because the list may be scrolled past it. After a `5xx` or no answer, the drawer says that some invitations may have been sent and that sending again is safe: people already invited are answered `ALREADY_INVITED` and get no second email. The invitation list is refetched in every case.

The **Edit user** modal includes an **Attributes** key/value editor (AF-380, a `Form.List`) bound to `users.attributes`. Current values are loaded via `GET /admin/users/{id}/attributes` (`getUserAttributes`) and saved through the existing `PUT /admin/users/{id}` with the `attributes` field. These attributes resolve in row-security predicates as `:user.<key>` (up to 50 entries; key ≤ 128, value ≤ 512 chars — validation parity with the backend).

Every user row's action menu has a **Data usage** item (#942) that opens `components/admin/UserDataBudgetDrawer.tsx` — there is no user detail page. It lists, per datasource where a budget applies to that user, each budget's rows / bytes used against its limits, the window, and a *Used up* tag, from `GET /admin/users/{id}/data-budget-usage` (`dataBudgetKeys.forUser`); an empty state says no budget applies.

### User groups and reviewer scope (AF-353)

`GroupsListPage` (`/admin/groups`, lazy, admin-only) is a paginated `<Table>` of the org's user
groups (name → link to detail, description, `member_count`, `created_at`) with create / edit
(`Modal` + the shared `GroupFormFields.tsx`: `name` `1–128`, `description` `max 512`, and the
**Default for new users** switch, `default_for_new_users`) and `Popconfirm` delete. A default group
carries a tag in the list and on its detail page. The server refuses to mark a group that has a SCIM
`externalId` (409 `USER_GROUP_DEFAULT_SCIM_MANAGED`); the reason shows on the switch. Clicking a
group name opens `GroupDetailPage` (`/admin/groups/:id`): a members `<Table>` (email, display
name, a `source` tag — `MANUAL` blue / `IDP` gold — and `joined_at`) with **Add member** (a
searchable user `Select` filtered to active non-members) and per-row remove. API access lives in
[frontend/src/api/groups.ts](../frontend/src/api/groups.ts) (`groupKeys` factory); mutations
invalidate `groupKeys.all`. `IDP`-sourced memberships come from SSO group→group mapping and are
managed by the IdP, not removable by hand.

Groups (and individual users) can be assigned as **per-datasource reviewers** so each team only
sees the review queues it owns. They are managed on the **Reviewers** tab of the datasource settings
page (see DatasourceSettingsPage above); the client is
[frontend/src/api/datasourceReviewers.ts](../frontend/src/api/datasourceReviewers.ts)
(`listReviewers` / `addReviewer` / `removeReviewer` against `/datasources/{id}/reviewers`).

### Decision hooks (#945)

`DecisionHooksPage` (`/admin/decision-hooks`, lazy, `ROUTING_POLICY_MANAGE`) manages the external
policy decision hook consulted when no routing policy matched. The nav entry **Decision hooks** sits
in Security → **Access control**, right after **Routing policies**. An info `Alert` states the trust
model (a hook can add friction, never remove it) above a `<Table>` of hooks — organization default
or datasource, endpoint, timeout, whether the SQL is sent, an `enabled` `Switch` (a full `PUT` without
the secret) — with per-row **Send a test request** (`POST /admin/decision-hooks/{id}/test`, reported
as a success or warning toast naming the outcome or failure and the latency), edit and delete. The
create / edit `Modal` (named form `decision-hook`) mirrors the backend constraints: name ≤ 255,
endpoint URL ≤ 2048, timeout 100–10000, secret 32–512 and required on create only — on edit an empty
secret keeps the stored one and is left out of the body. Turning on **Send the SQL text** shows a
disclosure warning. API: [frontend/src/api/decisionHooks.ts](../frontend/src/api/decisionHooks.ts);
form mapping: [frontend/src/pages/admin/decisionHookForm.ts](../frontend/src/pages/admin/decisionHookForm.ts);
errors: `decisionHookErrorMessage`. `QueryDetailPage` renders the query's `decision_hook` result as an
`Alert` (`data-testid="decision-hook-alert"`, a warning when the hook failed) and suppresses the
routing-policy banner when `matched_policy.source` is `DECISION_HOOK`; the decision trace labels the
`DECISION_HOOK` step and its `outcome` / `failure` details.

### Routing policies (AF-379)

`RoutingPoliciesPage` (`/admin/routing-policies`, lazy, admin-only) is the admin surface for the
policy-as-code routing engine. The nav entry **Routing policies** sits in Security →
**Access control**, next to **Review plans**. The page renders a `<Table>` of the org's policies in priority order with
priority up/down reorder controls (`PUT /admin/routing-policies/reorder`), an action pill
(`AUTO_APPROVE` / `AUTO_REJECT` / `REQUIRE_APPROVALS` / `ESCALATE`), an `enabled` `Switch` toggle, a
human-readable condition summary, and per-row edit / delete. Create / edit open a `Modal` with a
**guided condition builder** — the builder produces a single-level ALL (AND) / ANY (OR) of leaf
conditions, each optionally negated (NOT); there is no raw-JSON editor. API access lives in
[frontend/src/api/routingPolicies.ts](../frontend/src/api/routingPolicies.ts); the form↔wire mapping
helper is [frontend/src/pages/admin/routingPolicyForm.ts](../frontend/src/pages/admin/routingPolicyForm.ts);
types (`RoutingPolicy`, `RoutingCondition`, `RoutingAction`, …) live in `src/types/api.ts`.
The builder itself is the shared `ConditionTreeEditor` (see *Shared condition builder* below),
fed the 20 routing operands by `routingOperandSpecs` in
[frontend/src/components/conditions/routingOperands.ts](../frontend/src/components/conditions/routingOperands.ts),
which also owns the time-of-day row adapter (`toRoutingFormRow` / `fromRoutingFormRow`, minutes ↔ a
Dayjs pair for the `RangePicker`).
The builder offers a **Query shape** operand (#940, `query_shape`) as a required multi-select of the
eight `QueryShape` values (`QUERY_SHAPES` / `queryShapeLabel` in `src/utils/enumLabels.ts`); the row
summary lists the labelled shapes, and the decision trace labels `query_shapes` / `denied_shapes`
details the same way.
The builder covers the `estimated_rows` (comparison operator + row count) and `scan_type`
(glob tags, e.g. `Seq*`, `COLLSCAN`) pre-flight-estimate operands (AF-624) alongside the
original leaf set, plus `estimated_bytes_scanned` (#941): a comparison operator and a byte count
entered through the shared `components/common/BytesInput.tsx` (amount + MB/GB/TB/PB unit select,
decimal units; the form value and the wire value are always raw bytes — helpers `pickUnit` /
`byteUnitFactor` in `src/utils/bytesCap.ts`). Its summary renders through `formatBytes`. `QueryDetailPage` shows a **matched-policy** alert when `GET /queries/{id}`
returns a non-null `matched_policy`, and a **bytes-scanned cap** alert (`data-testid="bytes-cap-banner"`,
#941) when it returns `bytes_scanned_cap`: the outcome label (`enums.bytes_scanned_cap_outcome.*`) as
the title — an error for `EXCEEDED` / `NO_ESTIMATE_REJECTED`, a warning for `NO_ESTIMATE_REVIEW`, info
for `WITHIN` — and the estimate, the cap and its source in the body. The decision trace labels the
`BYTES_SCANNED_CAP` step and formats its byte details through `formatBytes`.
The builder also offers **Data budget used (%)** (`data_budget_used_percent`, #942): a comparison
operator and a whole-percent value (≥ 0, above 100 allowed), mapped in `routingPolicyForm.ts`. The
decision trace labels the `DATA_BUDGET` step and its `data_budget_*` details (including
`data_budget_suppressed` on the routing and review-plan steps). A result cut short by the
submitter's remaining allowance shows its own truncation notice — `QueryResultsTable` and the
table-preview `SampleDataPreview` map `truncated_reason: "DATA_BUDGET"` to a dedicated message beside
the `ROW_LIMIT` / `BYTE_LIMIT` ones.

**Row-cap copy (#946).** Since #933 a `ROW_LIMIT` truncation can come from a personal or group
override, not only the datasource, so `queries.detail.results_truncated` and
`datasources.settings.sample_truncated` name *the effective row limit* rather than blaming the
datasource's `max_rows` (a `ROW_LIMIT` result stops at exactly the applied cap, so `{{count}}` is that
cap). On `DatasourceSettingsPage` → Permissions, `grant_row_limit_help` explains that an override can
only lower the datasource cap and that the smallest override across grants wins; the grant form shows a
non-blocking warning (`validateStatus="warning"`, `grant-row-limit-no-effect`) when the value is at or
above the datasource's `max_rows_per_query` (the `min: 1` rule stays in parity with the backend); and
the *Row limit* column — now on the group table too — marks an override above the cap *clamped to N*.

### Policy simulator (AF-630)

The **Simulate** affordance lets an admin dry-run a *draft* policy against the organization's own
historical traffic before saving it. It appears on all three policy forms, driven by one shared API
module and one shared drawer:

- **Where.** The create/edit `Modal` on `RoutingPoliciesPage` (`/admin/routing-policies`), and the
  create/edit modals of the **Masking** and **Row security** tabs on `DatasourceSettingsPage`. Each
  form gets a secondary **Simulate** button beside its submit action — enabled only once the form
  passes the same client-side rules a save would, since the backend validates the draft exactly as a
  create.
- **API module.** [frontend/src/api/policySimulation.ts](../frontend/src/api/policySimulation.ts) —
  one function per endpoint (`simulateRoutingPolicy`, `simulateRowSecurityPolicy`,
  `simulateMaskingPolicy`) over the three `POST …/simulate` paths. The call is a **TanStack Query
  mutation**, not a query: it is user-triggered, has a request body, and must not re-run on focus.
  There is deliberately no query-key factory — a simulation is not cached server state. Response
  types (`RoutingSimulationResponse`, `RowSecuritySimulationResponse`, `MaskingSimulationResponse`,
  `SimulationCaveat`) live in `src/types/api.ts`.
- **The window.** The drawer picks the replay window itself, with a `Segmented` control offering the
  last 7 / 30 / 90 days (30 by default). 90 days is the server's own `max-window` default, so the
  presets cannot produce a `400 INVALID_SIMULATION_PERIOD`; if a deployment lowers the knob, the
  error detail is surfaced through `apiErrorMessage` rather than swallowed. The routing corpus is
  the draft's own `datasource_id` — the API accepts a separate corpus scope, but the UI does not
  expose one.
- **The results drawer.**
  [frontend/src/components/policies/PolicySimulationDrawer.tsx](../frontend/src/components/policies/PolicySimulationDrawer.tsx)
  — a right-side `Drawer` (never a nested modal: the form stays open behind it, so an admin can
  adjust the draft and re-run) showing the replayed-row count and the headline stats for that policy
  kind, a `truncated` warning when the row cap was hit, a **per-user impact** table ordered by blast
  radius, and a second drill-down tab (routing and row security: sample queries; masking: per-column
  counts). Its body is **keyed on the draft**, so editing the form and reopening starts a clean run
  with no `useEffect`. An error renders as an error — never as "nothing would change", which is a
  positive claim about governance data that a failed request must not be able to make.
  Every string is `t()`-keyed under `policySimulation.*`; row-security transitions resolve through an
  exhaustive `Record<RowSecurityTransition, string>` map in `policySimulationSummaries.ts`, never a
  key built by string interpolation.
- **Caveats are rendered, not hidden.** The response's `caveats` array becomes a visible `Alert` list
  above the numbers ("memberships are read as they are now", "masking is matched on bare column
  names", …). Unclassifiable rows carry their own count — the UI must never fold them into
  "unaffected", because "we could not tell" is not "nothing breaks".
- **A soft nudge, never a hard gate.** Saving is never blocked on having simulated. A draft that
  could take access away without a human seeing it — a routing `AUTO_APPROVE`/`AUTO_REJECT`, or an
  *edit* to a row-security or masking policy that applies to everyone — gets one `modal.confirm`
  step offering **Simulate first** or **Save anyway**, and only when the current draft differs from
  the last one simulated. Esc is disabled on that confirm (`keyboard: false`) because its cancel arm
  is the write path. Creates never nudge: the forms default to org-wide, applies-to-everyone values,
  so prompting there would fire every time and train the admin to dismiss it. The pure predicates
  live in
  [frontend/src/components/policies/policyImpact.ts](../frontend/src/components/policies/policyImpact.ts).

### Shared condition builder (#1011)

[frontend/src/components/conditions/ConditionTreeEditor.tsx](../frontend/src/components/conditions/ConditionTreeEditor.tsx)
is the guided ALL / ANY builder used by routing policies and SQL review custom rules. It lives
inside the caller's `Form` (`Form.useFormInstance()`, field names `match_type` / `conditions` by
default) and renders the combinator `Select`, a `Form.List` of rows (operand `Select`, a NOT / IS
negate `Switch`, remove) and the row's value editor. The caller passes an **operand whitelist**
(`ConditionOperandSpec[]`): each spec names its value, label, a `defaultRow()` (picking an operand
resets the row to it) and an editor kind — `multi`, `tags` (optional per-list validator), `bool`,
`comparison` (number or `BytesInput`), `time-range` or `regex` (pattern + ignore-case switch).
`maxRows` adds a list-level limit (SQL rules: 20, the backend's leaf cap). Chrome strings live under
`conditions.editor.*`; operand-specific labels stay with the caller. The flat-row ↔ wire-tree
conversion is the pure, generic
[frontend/src/components/conditions/conditionTreeForm.ts](../frontend/src/components/conditions/conditionTreeForm.ts)
(`rowsToTree` wraps negated rows in `not` and the list in `and` / `or`; `treeToRows` returns
`supported: false` for a tree nested deeper than one level, which each page reports instead of
editing). `routingPolicyForm.ts` and `sqlReviewCustomRuleForm.ts` only map their leaves.

### SQL review rulesets (#865, epic #860)

`SqlReviewRulesetsPage` (`/admin/sql-review`, lazy, `SQL_REVIEW_MANAGE`) is the admin surface for
the deterministic SQL review rules the backend evaluates at submission (#862–#864). The nav entry
**SQL review** sits in Security → **Access control**, next to **Routing policies**. The page renders
a `<Table>` of the organization's rulesets — name + description, the environment binding as a pill
(`Development` / `Test` / `Staging` / `Production`, or **Organization default** when `environment` is
absent), an effective-severity summary (`N block · N warn · N off` across the whole catalog,
configured rows plus built-in defaults), an `enabled` `Switch` (PUT is a full replace, so the toggle
resends the stored rules verbatim through `toggleEnabledRequest`), and per-row edit / delete
(`modal.confirm`). Create / edit open a `Modal` with name (`{required, max: 255, whitespace}` ↔
`@NotBlank @Size(max = 255)`), description (`{max: 2000}` ↔ `@Size(max = 2000)`), an environment
`Select` whose first option is the organization default (form sentinel `ORG_DEFAULT_ENVIRONMENT`,
mapped to an *omitted* `environment` on the wire), an enabled `Switch`, and a **rules table driven
by `GET /sql-review/rules`** — never a client-side list, so a rule added on the backend appears
without a frontend change. Each row shows the localized rule name / description / category, a
severity **`Select`** (`aria-label` "Severity for {rule}"; a `Select`, not `Segmented`, because
Playwright cannot drive Segmented's hidden radio) with the built-in default under it, and a
`mode="tags"` input per declared param (`protected_table.globs`, `disallowed_function.names`) whose
placeholder shows the built-in defaults.

The form ↔ wire mapping is the pure, unit-tested
[frontend/src/pages/admin/sqlReviewForm.ts](../frontend/src/pages/admin/sqlReviewForm.ts):
`toFormValues` seeds every catalog rule with its configured or default severity; `toWriteRequest`
emits a rule row **only when its severity differs from the built-in default or it carries params**
(unlisted rules run at their default, exactly as the backend resolves them, so rulesets stay
sparse), omits an empty param list rather than sending `[]`, and sends `enabled` always and
`description` only when non-blank; `validateParam` mirrors the backend's 422
`SQL_REVIEW_RULESET_INVALID` rules client-side (a required param with no built-in defaults needs
≥ 1 entry whenever the row is stored; every entry must match the param's whole-string
`value_pattern`) while the server stays authoritative. API access lives in
[frontend/src/api/sqlReview.ts](../frontend/src/api/sqlReview.ts) (`sqlReviewKeys`), error toasts
go through `sqlReviewRulesetErrorMessage` (409 `SQL_REVIEW_RULESET_ENVIRONMENT_CONFLICT` /
`_DEFAULT_CONFLICT`, 422 `_INVALID` preferring the backend's localized `detail`, 404 `_NOT_FOUND`),
and the types (`SqlReviewRuleset`, `SqlReviewRule`, `SqlReviewFinding`, `SqlReviewSeverity`, …) live
in `src/types/api.ts`. The page header's *View docs* link is `docsAnchor="cfg-sql-review"` (#866 —
`DOCS_ANCHOR_PAGES` → `configuration/review-workflows/`, the section beside routing policies). The
feature chapter is [docs/19-sql-review.md](19-sql-review.md).

**Custom rules (#1011, epic #1008).** The page is tabbed (`?tab=` kept in the URL, the
`ServiceAccountSettingsPage` pattern): **Rulesets** (the default, no param) and **Custom rules**
(`?tab=rules`, `SqlReviewCustomRulesTab`). The tab lists the organization's custom rules — name +
description, `rule_id`, category, default severity pill, an `enabled` `Switch` (full-replace PUT via
`toggleEnabledRequest`), updated at, edit / delete (`modal.confirm`, warning that ruleset configs
go too). **Create rule** in the header and the row edit open `SqlReviewCustomRuleDrawer`
(`Form name="sql-review-custom-rule"`): the slug behind a fixed `custom_` prefix
(`^[a-z][a-z0-9_]{2,60}$`, disabled on edit — `rule_id` is immutable), name (`max 255`), description
(`max 2000`), message (`max 500`, with the `{tables}` / `{functions}` / `{statement_type}` hint),
category, default severity, enabled, and the shared `ConditionTreeEditor` with the twelve
pure-AST SQL operands from `sqlRuleOperandSpecs` (`query_type` incl. `OTHER`, table / column globs
and function names with the backend's syntax checks, seven `expected` booleans, `sql_matches` with an
ignore-case switch and a 500-character cap — no client-side regex compile, because Java and
JavaScript regex syntax differ). A tree authored through the API or Terraform that is nested deeper
than the builder shows an inline warning; saving replaces it. Every boolean (`expected`,
`ignore_case`, `enabled`) is always sent. The drawer's **Test against SQL** panel (a second
`Form name="sql-review-rule-test"`: dialect `Select` over the five relational engines + a
`SqlEditor`) validates the draft and posts it on demand — a button, never debounced — to
`POST /admin/sql-review-rules/test`, rendering the result with `SqlReviewFindingList` or a "no
findings" note; an unsaved draft works. On the Rulesets tab the modal's severity table splits the
catalog: built-ins first, then rows with `custom: true` under a **Custom rules** section header
(name / description come from the row, not `t()`). `toWriteRequest(values, catalog, existing)`
carries over a stored config whose rule is absent from the catalog — a *disabled* custom rule keeps
its configs — so saving a ruleset never drops it. Form mapping:
[frontend/src/pages/admin/sqlReviewCustomRuleForm.ts](../frontend/src/pages/admin/sqlReviewCustomRuleForm.ts);
API: [frontend/src/api/sqlReviewRules.ts](../frontend/src/api/sqlReviewRules.ts)
(`sqlReviewRuleKeys`); hooks: `src/hooks/useSqlReviewCustomRules.ts` (every write invalidates both
the rule list and `sqlReviewKeys.rules()`, the ruleset catalog); errors:
`sqlReviewRuleErrorMessage` (404 `SQL_REVIEW_RULE_NOT_FOUND` → a localized message; 409 `_CONFLICT`,
422 `_INVALID` and 422 `INVALID_SQL` prefer the backend `detail`). E2E: `e2e/tests/sql-review-custom-rules.spec.ts`.

### Service accounts admin pages (#875, epic #867)

The web surface for non-human identities. API module `src/api/serviceAccounts.ts`
(`serviceAccountKeys` factory: `lists/list/details/detail/delegations(id)/mcpTools`; the twelve
functions over `/admin/service-accounts` incl. `listMcpTools`, which unwraps
`GET /admin/service-accounts/mcp-tools`). Types in `src/types/api.ts` (`ServiceAccount`,
`ServiceAccountKey`, `ServiceAccountDelegation`, `UpdateServiceAccountInput` with its `clear`
list, `PrincipalType`, `ServiceAccountSource`). Enum labels `principalTypeLabel` /
`serviceAccountSourceLabel` / `serviceAccountDelegationStatusLabel` / `mcpToolDescription`
(`enums.mcp_tool.<wire name>`, empty for a tool this build does not know) in
`src/utils/enumLabels.ts`; errors through `serviceAccountErrorMessage` (`SERVICE_ACCOUNT_*`
codes, the 409's `field` and the 422's `tool` interpolated into the copy). Every string is
`t()`-keyed under `admin.service_accounts.*`.

The encoding decisions live in the pure, coverage-listed
`src/pages/admin/service-accounts/serviceAccountForm.ts`, never in a component:

- **Validation parity** is a constraint *table* per backend record (`CREATE_FORM_CONSTRAINTS`,
  `UPDATE_FORM_CONSTRAINTS`, `KEY_FORM_CONSTRAINTS`) that `fieldRules(t, …)` turns into AntD rules.
  `__tests__/createFormParity.test.ts` reads the Java request records with `readFileSync` and
  asserts the tables against their `@NotBlank` / `@Email` / `@Size(max)` / `@Positive`
  annotations field for field — a constraint added on one side alone fails the build.
- **MCP tools** are three-valued on the wire (`null` = every tool, `[]` = none, else the names)
  and a PUT reads `null` as *unchanged*, so the form holds `{ mode: 'ALL' | 'RESTRICTED', tools }`:
  `ALL` saves as `{ clear: ['MCP_TOOL_ALLOW_LIST'] }`, `RESTRICTED` as the list (an empty set sends
  `[]` and the tab warns that every call will be denied). The tab repeats the #872 caveat that
  `tools/list` still advertises every tool — the allow-list is an enforcement boundary.
- **Limits**: a blanked `InputNumber` means "back to the deployment default", which is the field
  name in `clear`; untouched fields are omitted.
- **Overview** sends only changed fields (blank description / unset owner go through `clear`).
  On a `BOOTSTRAP` account the declared fields (display name, role) are disabled in the form *and*
  stripped by `overviewUpdateInput`, so an untouched submit is a no-op rather than a 409 round trip;
  the page shows one banner naming `ACCESSFLOW_BOOTSTRAP_SERVICE_ACCOUNTS_<n>_*` as the source.

| Route | Page | Notes |
|-------|------|-------|
| `/admin/service-accounts` | `ServiceAccountsPage` | Server-paged list — display name, email, role pill, owner (`owner_display_name`/`owner_email`, resolved server-side), status, `ManagedByTag` (UI / Bootstrap), active key count, last used, tool count ("2 / 13 tools", "All tools", "No tools" — the total comes from the catalog query), rate limit ("60/min · 500/day" or "Deployment default"). `managed_by` filter. Create modal: email, display name, role (READONLY preselected once roles load; `RoleField` shows a warning `Alert` when the chosen role carries any `*_REVIEW` permission, because the account becomes an eligible approver), owner (people only — `useHumanUserOptions` calls `listUsers({ principal_type: 'HUMAN' })`), description, two rate limits. Create navigates into settings. |
| `/admin/service-accounts/:id` | `ServiceAccountSettingsPage` | Header: display name, email, `ManagedByTag`, active tag, **Deactivate** (`Popconfirm`) and Back. Tabs in `src/components/serviceaccounts/`: **Overview** (`ServiceAccountOverviewTab`), **API keys** (`ServiceAccountKeysTab` — key table with a `Declared` tag on `bootstrap_declared` keys; *Issue key* and *Rotate* modals share the `ApiKeysSection` future-only `ExpiresAtPicker`; the rotate modal takes a grace in hours → `PT{n}H`, default PT24H; `IssuedKeyModal` is the show-once treatment (`copy_once_warning` + `Typography.Paragraph copyable`) and, after a rotation, states until when the superseded key keeps working; a declared key's Rotate/Revoke are disabled inside one tooltip that explains the re-import would resurrect it and names the env var to remove), **MCP tools** (`ServiceAccountToolsTab` — radio + `Checkbox.Group` over the server catalog), **Limits** (`ServiceAccountLimitsTab`), **Attributes** (`ServiceAccountAttributesTab` — a `Form.List` key/value editor over the detail's `attributes`, the only write path for a service account's `:user.<key>` values since #1130; editable on `BOOTSTRAP` accounts; sends the full map, `{}` when emptied, nothing when unchanged; bounds from `ATTRIBUTE_CONSTRAINTS`, pinned to `UpdateServiceAccountRequest.attributes` by `createFormParity.test.ts`; a duplicate key is flagged on both rows), **On-behalf-of principals** (`ServiceAccountPrincipalsTab` — delegations table with status pill and revoke on `ACTIVE`; grant modal with a people-only picker and optional expiry), **Activity** (`ServiceAccountActivityTab` — `auditKeys.list({ actor_id })`, `OnBehalfOfTag` per row, and an *Open in audit log* link to `/admin/audit-log?actor_id=<id>`). Synced to `?tab=` (unknown → `overview`). |

**Keeping robots legible (#875).** `principal_type` now rides on every user-shaped payload the
UI lists, and three shared components in `src/components/common/` render it:
`PrincipalTypeTag` (a pill only for `SERVICE_ACCOUNT`; nothing for a person, so it can sit beside
any user cell), `renderUserOption` (an AntD `Select optionRender` that keeps the option `label` a
plain string — every picker's `showSearch.optionFilterProp: 'label'` still works — and draws the
badge beside it; fed by `userSelectOptions` in `src/utils/userOptions.ts`), and `ManagedByTag`.
`users/UsersTab` badges agents, routes their row action to the service-account page instead of the
edit modal, hides *Deactivate* on their rows (the users API refuses a service account with `409
USER_IS_SERVICE_ACCOUNT`, #1130 — `adminErrorMessage` surfaces that response's localised `detail`),
and offers a *People and service accounts / People only / Service accounts only*
filter that is server-side (`?principal_type=`) because an agent can sit on any page; the default
shows everyone. The user pickers (group members, datasource reviewers, pipeline / connector / datasource
permission grants, and the masking, row-security, row-limit, export-policy and data-budget lists) badge
agents through `renderUserOption`; `GroupDetailPage` badges members. `AttestationWorklistPage` and the campaign
item table badge a service-account subject and the worklist adds an *Owned by {name}* / *No owner
assigned* line from `subject_owner_*`, so a reviewer recognises the human accountable for a
robot's grant.

**Filling a user or group select.** A screen that only picks a user or a group reads
`listUserOptions()` (`userKeys.options()`) or `listGroupOptions()` (`groupKeys.options()`), never
`listUsers()` / `listAllGroups()`: those need `USER_MANAGE` / `GROUP_MANAGE`, which the permission
guarding the screen does not include, and a refused list leaves the select empty. The options are
complete, so search covers every active user, and `userSelectOptions` labels each one "Name (email)".
`src/api/principalCallers.test.ts` lists the files that may call the full lists and fails on a new one.

**On-behalf-of chips (#874).** `OnBehalfOfTag` (`src/components/common/`) is the one treatment:
a blue `Tag` reading *on behalf of {name}* with a tooltip, the review queue's *Delegated* tag
look (#622). It renders beside the submitter on `QueryDetailPage` (`query.on_behalf_of`),
`ApiRequestDetailPage` and `DeploymentDetailPage` (`on_behalf_of_email` / `_user_id`), and under
the actor on `AuditLogPage` rows (`on_behalf_of_email`, resolved server-side from
`metadata.on_behalf_of_user_id`; a *via service account* line when `metadata.service_account`).
`AuditLogPage` gained an *On behalf of (user id)* filter (`onBehalfOfUserId`) and reads `actor_id`
/ `on_behalf_of_user_id` from the URL, which is what the Activity tab links into.
The action / resource-type filter lists include the `SERVICE_ACCOUNT_*` actions and the
`service_account` resource.

**No self-service consent screen.** A human's own "this service account may act for me" surface
(`/me/service-account-delegations`) has no page yet — only the admin *On-behalf-of principals* tab
grants on a human's behalf. The feature reference is
[22-service-accounts.md](22-service-accounts.md).

**Calling application (#938).** `ClientApplicationTag` (`src/components/common/`) renders the
recorded application name in `code` style with a tooltip naming its source; a `HEADER` source
(`application_name_source`, or the lowercase `header` in audit metadata) adds a warning `Tag`
reading *Untrusted*. It appears in the `QueryDetailPage` subtitle (`query.application_name`) and
under the actor on `AuditLogPage` rows and in its detail drawer (from `metadata.application_name`).
`QueryListPage` and `AuditLogPage` each gained an *Application* text filter (`application_name` /
`applicationName`, sent server-side and kept in the URL as `?application_name=`). The key create / issue / rotate forms (`ApiKeysSection`, `ServiceAccountKeysTab`) take an
optional *Application name* (`max: 100`, mirrored in `KEY_FORM_CONSTRAINTS`; on rotate, empty keeps
the superseded key's) and both key tables gained an *Application* column. Strings live under
`client_application.*`; the source enum label is `applicationNameSourceLabel` in `enumLabels.ts`.

### OAuth 2.0 sign-in

`LoginPage` renders one "Continue with &lt;Provider&gt;" button per active row returned by
`GET /api/v1/auth/oauth2/providers` (a public endpoint, queried via TanStack Query with a
short 30 s `staleTime`). Click → `window.location.assign(${API_BASE_URL}/api/v1/auth/oauth2/authorize/<provider>)`
so Spring Security can take over the redirect dance.

`OAuthCallbackPage` parses `?code=...` or `?error=...` from the URL, calls
`exchangeOAuth2Code(code)` to swap the one-time code for a `LoginPayload`, hands it to
`useAuthStore.setSession`, and navigates to `/editor`. On `?error=...` it shows a localised
message (keys under `auth.oauth_callback.error.*`) plus a "Back to sign in" button.

`OAuth2ConfigPage` (`/admin/oauth2`) is admin-only. It renders one Ant `Tabs` per supported
provider (Google, GitHub, Microsoft, GitLab). Each tab is a `Form` with `client_id`,
`client_secret` (masked passthrough — leave `********` to keep the existing secret),
`scopes_override`, `tenant_id` (Microsoft only), `default_role`, and an `active` toggle.
Saving invalidates `oauth2ConfigKeys.all`. Deleting clears the row and the cache so the
button disappears from `/login` after the page is refreshed.

### Slack app configuration (AF-362)

`SlackConfigPage` (`/admin/slack`, lazy, admin-only) is the single-org form for the interactive
Slack app that powers Approve / Reject from a Slack message. The `Form` collects `app_id`,
`default_channel_id`, a masked `bot_token` and `signing_secret` (`********` passthrough — leave
the mask to keep the stored secret; required only on first save), and an `active` toggle. Three
actions sit below a divider: **Save** (`upsertSlackAppConfig`), **Test** (`testSlackAppConfig`,
disabled until configured — surfaces the `status`/`detail` of a probe), and **Delete** (gated by
`Popconfirm`). All mutations invalidate `slackAppConfigKeys.all`. API access lives in
[frontend/src/api/slack.ts](../frontend/src/api/slack.ts). Validation parity: `app_id` `max 64`,
`default_channel_id` `max 64`, `bot_token` `max 512`, `signing_secret` `max 255` — each mirroring
the backend `UpsertSlackAppConfigRequest` constraints.

### Profile page and 2FA

`/profile` is composed of seven Ant Design cards in `src/pages/profile/`:

- `DisplayNameForm` — Ant `Form` with a single input bound to `useMutation(updateProfile)`. On success it invalidates `meKeys.current` and patches `authStore.user.display_name` so the top-bar reflects the new name immediately.
- `ChangePasswordForm` — current / new / confirm fields (`min: 8, max: 128`). Hidden when `profile.auth_provider === 'SAML'`. On success the backend revokes all refresh tokens; the frontend explicitly calls `authStore.clear()` and navigates to `/login` so the user can re-authenticate cleanly.
- `SlackLinkSection` (AF-362) — links the AccessFlow account to a Slack user so approve/reject buttons attribute to the right person and personal Slack direct messages (#1486) can be delivered. When unlinked, **Generate code** (`createSlackLinkCode`) issues a one-time `/accessflow link <code>` snippet (copyable) to run in Slack; when linked it shows the mapped `slack_user_id` and an **Unlink** action (`unlinkSlack`, `Popconfirm`). Backed by `slackLinkKeys` in [frontend/src/api/slack.ts](../frontend/src/api/slack.ts).
- `ReviewDelegationSection` (#622) — out-of-office delegation. A delegate `Select` fed by `GET /me/review-delegations/candidates` (the admin user listing needs `USER_MANAGE`, which most reviewers lack), an optional scope, a `RangePicker` window, and two tables — granted and received — with revoke offered only while a delegation can still confer eligibility. Errors surface the server's localized `detail` through `apiErrorMessage`, since the backend names the specific rule that failed. Backed by `reviewDelegationKeys` in [frontend/src/api/reviewDelegations.ts](../frontend/src/api/reviewDelegations.ts).
- `ApiKeysSection` (AF-286) — personal API keys for the MCP server and programmatic clients. An AntD `Table` (name / prefix / created / last used / expires / status — the status is derived, reading **Revoked**, **Expired** once `expires_at` has passed, else **Active**) with a per-row **Revoke** `Popconfirm`, a **Create API key** modal (required `name`, 1–100 chars, plus an optional **Expires** `DatePicker` with `showTime` whose past dates and hours are disabled — #824), and a second modal that shows the raw `af_…` value once, copyable. A blank expiry sends only `name`, so the key never expires. Backed by `apiKeysKeys` in [frontend/src/api/apiKeys.ts](../frontend/src/api/apiKeys.ts).
- `TwoFactorSection` — branches on `profile.totp_enabled`. Enabled state shows a "Disable 2FA" button that opens `TotpDisableDialog` (password challenge). Disabled state opens `TotpEnrollmentDialog`, a 3-step `Steps` modal: (1) render the backend-supplied `qr_data_uri` in an `<img>` plus the raw secret for manual entry, (2) collect a 6-digit code and `POST /me/totp/confirm`, (3) display the 10 backup recovery codes with copy-to-clipboard and an explicit "I've saved these" acknowledgement before closing. SAML accounts see an info alert instead.
- `NotificationPreferencesSection` (#1487) — the signed-in user's own delivery settings, backed by `notificationPreferenceKeys` in [frontend/src/api/notificationPreferences.ts](../frontend/src/api/notificationPreferences.ts) (`GET` / `PUT /me/notification-preferences`; rules in [docs/08-notifications.md](08-notifications.md) → "Personal preferences").
  - **One form, one `PUT`.** A table of the six categories (in-app, email, push, Slack message), then time zone, quiet hours and digest time. The body carries the loaded `version`; a 409 replaces the unsaved edits with the latest settings and asks the user to make the changes again. A background refetch never replaces them: the newer copy is held back while the form is dirty, and a save cancels a read that is still running.
  - **Hidden choices survive a save.** `toUpdateInput` in `notificationPreferencesForm.ts` starts from the loaded copy, because AntD's `onFinish` leaves out fields that have no control on screen (an unsupported push cell, the hidden Slack column).
  - **What the server refuses is not offered.** *Daily digest* appears only for a `digestible` category, and in-app and email cannot both be off. In a `locked` category in-app and email are disabled; the Slack switch is not, because a personal Slack message only adds a delivery path.
  - **Slack column.** Shown only while `slack_dm_available` is true. Unlinking in `SlackLinkSection` invalidates `notificationPreferenceKeys.all`, so the column disappears at once.
  - **Time zone.** A stored zone wins. Without one the browser's zone is suggested, except when quiet hours or a digest are already stored: the server applies those in UTC, so UTC is shown.
  - **Outside the form**, each saving itself: the weekly dashboard digest (`useDigestSubscription`, shared with `DashboardPage`) and `PushApprovalsToggle`, which is per browser.

### Two-stage TOTP login

`LoginPage` is a single component with a `stage: 'CREDENTIALS' | 'TOTP'` flag.

1. The user submits email and password. The frontend calls `authStore.login(email, password)`.
2. If the backend returns `401 { error: 'TOTP_REQUIRED' }` the form switches to the TOTP stage (email and password stay in component state, never persisted) and renders a single 6-digit input.
3. On second submit, `authStore.login(email, password, totpCode)` re-posts to `/auth/login`. `TOTP_INVALID` keeps the form on the TOTP stage with an inline error; success navigates to `/editor` as usual. A "Back to sign-in" link returns to stage 1.

The Axios response interceptor in `api/client.ts` skips the auto-refresh path for `/auth/*` URLs so the `TOTP_REQUIRED` 401 reaches the LoginPage component without being absorbed.

When the refresh attempt **itself** fails (the cookie is gone or revoked, the server replies 401 on `/auth/refresh`), the interceptor clears the auth store, surfaces an `auth.session_expired` toast via the `messageBridge`, and navigates to `/login` via the `navigationBridge`. Both bridges are module-level handles bound from inside `<AntdApp>` — `MessageBridgeBinder` wires `App.useApp().message`, and `NavigationBridgeBinder` wires React Router's `useNavigate()`. None of this runs when the session the refresh started from is already gone (see "Nothing carries over to the next signed-in user"). The redirect is a soft SPA navigation (no full page reload), so the AntD message portal survives across the route change and the toast remains visible on `/login`. If the navigation bridge hasn't bound yet (e.g. before the React tree mounts), the interceptor falls back to `window.location.assign('/login')`. The end-to-end failure path is covered by `e2e/tests/auth-session-expiry.spec.ts`.

The Topbar replaces the standalone logout button with an Ant `Dropdown` whose menu items are **Profile settings** (`/profile`) and **Sign out**. On narrow viewports the display-name pill collapses to the icon via `topbar.css`.

## Progressive Web App & Web Push (AF-444)

The app is an installable PWA with one-tap push approvals. Its shell also starts without a network,
but nothing else works offline: the review queue and every decision need the server.

- **Build & service worker.** `vite-plugin-pwa` runs in `injectManifest` mode: we own the service
  worker source at [`src/sw.ts`](../frontend/src/sw.ts) (so the push / notificationclick handlers are
  hand-written), while Workbox injects the precache manifest for the app shell. `src/sw.ts` is a
  `ServiceWorkerGlobalScope` file excluded from the app `tsconfig`/ESLint (it is bundled by
  vite-plugin-pwa's esbuild); its fetch, install and activate handlers are covered by
  `src/sw.test.ts`. The SW renders the push notification with **Approve** / **Reject** actions, and on
  `notificationclick` deep-links to `/reviews/{id}/decide?action=…`.
- **Offline shell.** On install the SW stores the page (`/`) and the hashed JS / CSS under `/assets/`.
  A reload without a network then starts the app, and `BootGate` shows its "Could not reach the
  AccessFlow server" screen with a **Retry** button (`e2e/tests/offline-reload.spec.ts`).
  - Page loads go to the network first; the stored page is used only when that request fails.
  - A hashed asset is served from the cache first, because its content never changes under the same
    name. Only a JS or CSS answer is stored under such a name.
  - The page is stored only when every asset it names belongs to the SW's own release. During a rollout
    it can still come from the previous one.
  - The install never fails over a missing file, because Web Push needs the SW. What it missed is
    stored when a later page load brings it.
  - Everything else is left to the browser and never stored: `/api/**` (also when opened as a page,
    as in a single sign-on redirect), `/runtime-config.js`, fonts, icons and other origins. Do not add
    a file with a fixed name to the cache-first set: it would go stale.
  - The cache name holds the revision of `index.html`, so every release that changes an asset gets its
    own cache, and activating the new SW deletes the older ones.
- **Manifest & icons.** Generated from the plugin `manifest` option (`manifest.webmanifest`,
  `display: standalone`, `start_url: /reviews`), with a maskable SVG icon at `public/pwa-icon.svg`.
- **Registration.** `main.tsx` registers `/sw.js` manually (production only) — never via an inline
  script — so the strict CSP (`default-src 'self'`) is honoured. `frontend/nginx.conf` serves `sw.js`
  and `manifest.webmanifest` with `no-store` so updates propagate.
- **Subscription.** `hooks/usePushSubscription.ts` owns the opt-in: it requests notification permission,
  subscribes via the registered SW with the deployment VAPID key (`GET /push/vapid-public-key`), and
  registers / removes the subscription on the backend (`src/api/push.ts`). The
  `components/review/PushApprovalsToggle` (on the review-queue header and the profile page) drives it; it is hidden on
  browsers without push support and disabled when notifications are blocked. Pure helpers
  (`urlBase64ToUint8Array`, `serializePushSubscription`) live in `src/utils/push.ts`.
- **One-tap decide.** `pages/reviews/PushDecidePage.tsx` (`/reviews/:id/decide`) is the focused,
  mobile-friendly landing the notification opens. It shows the query summary, then requires **step-up
  auth** — password, or a TOTP code when 2FA is enrolled — via `POST /auth/step-up` (`src/api/stepup.ts`)
  before committing the decision through `decideFromPush` → `POST /reviews/{id}/decide`. A single tap
  never commits; the self-approval guard is enforced server-side regardless of channel.
