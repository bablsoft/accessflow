# Notification fan-out

**When to use:** Adding a `NotificationEventType` (or `NotificationChannelType`) value.
**Canonical example:** `backend/src/main/java/com/bablsoft/accessflow/notifications/api/NotificationEventType.java:3` (44 values)
**Tests:** `backend/src/test/java/com/bablsoft/accessflow/notifications/internal/strategy/**`
**Related:** [engine-fanout.md](engine-fanout.md), [backend-i18n.md](backend-i18n.md), `docs/08-notifications.md`

## Shape

One enum value reaches thirteen Java switches, a Thymeleaf template, sixteen message files, and the
frontend. **Verified 2026-12-31** (#1482) — re-derive rather than trust this list:
`grep -rln NotificationEventType backend/src/main`, then check each switch for a `default`.

| Site | File | Method | On a new value |
|---|---|---|---|
| Context assembly | `notifications/internal/NotificationContextBuilder.java` | `resolveRecipients` | **compile error** |
| Slack Block Kit | `notifications/internal/strategy/SlackBlockKitFactory.java` | `headerLabel` | **compile error** |
| Discord | `notifications/internal/strategy/DiscordPayloadFactory.java` | `headerLabel` | **compile error** |
| MS Teams | `notifications/internal/strategy/MsTeamsPayloadFactory.java` | `headerLabel` | **compile error** |
| Telegram | `notifications/internal/strategy/TelegramMessageFactory.java` | `headerLabel` | **compile error** |
| Email — subject key | `notifications/internal/strategy/EmailNotificationStrategy.java` | `subjectKey` | **compile error** |
| Email — template | `notifications/internal/strategy/EmailNotificationStrategy.java` | `templateName` | **compile error** — `null` means the event sends no email |
| Preference category | `notifications/internal/NotificationCategories.java` | `of` | **compile error** — pick the category a user would look for the event in, and add it to `NotificationCategoriesTest` and to the table in `docs/03-data-model.md`. An event that must always arrive belongs in `SECURITY_ALERTS`, the one category a user cannot mute (`MandatoryNotifications`). A new **category** also needs the `NotificationCategory` union in `frontend/src/types/api.ts` and, in all eight frontend locales, `enums.notification_category.*` and `profile.notifications.category_description.*`; a missing key shows as the raw key and nothing fails |
| **PagerDuty** | `notifications/internal/strategy/PagerDutyPayloadFactory.java` | `summaryLine` | ⚠️ **silent** — has a `default` |
| **Deployment recipients** | `notifications/internal/NotificationContextBuilder.java` | `deploymentRecipients` | ⚠️ **silent** — the `default` sends the event to the submitter |
| **Email — subject args** | `notifications/internal/strategy/EmailNotificationStrategy.java` | `subject` | ⚠️ **silent** — has a `default` |
| **Ticket body** | `notifications/internal/strategy/TicketDescriptionBuilder.java` | `headline` | ⚠️ **silent** — has a `default` |
| **API-connector detail label** | `notifications/internal/strategy/ApiConnectorText.java` | `detailLabel` | ⚠️ **silent** — the `default` label is "Detail" |
| Dispatcher / channel scope | `notifications/internal/NotificationDispatcher.java` | `resolveChannels` | org-wide events must be listed explicitly, and so must one that reaches no channel (`ERASURE_APPROVED`) |
| PagerDuty / ticketing triggers | `internal/codec/{PagerDutyTrigger,TicketingTrigger}.java` | | absent ⇒ never pages / never opens a ticket (usually right). A `TicketingTrigger` may map **several** event types — `DEPLOYMENT_SUBMITTED` (#991) opens on `DEPLOYMENT_SUBMITTED` *or* `DEPLOYMENT_APPROVED` — so check every trigger's event set, not just its name. The ticket headline in `strategy/TicketDescriptionBuilder.java` has explicit deployment cases and a `default` that drops the "on <datasource>" suffix when the context has none (deployment-aware) — a new event that can open a ticket still wants its own case |
| Thymeleaf template | `backend/src/main/resources/templates/email/<event>.html` | | silent |
| i18n subject/body | `i18n/messages.properties` + 7 locales | | `MessagesParityTest` |
| **Frontend — in-app label** | `frontend/src/components/common/NotificationBell.tsx` (`renderMessage` switch + `routeForNotification`) | | ⚠️ **silent** — has a `default` returning `notifications.events.fallback` |
| Frontend — union + locales | `frontend/src/types/api.ts` (`UserNotificationEventType`) + `locales/*.json` | | silent |

**Eight of the thirteen Java switches are exhaustive**, so the compiler finds those. **Deployment
recipients, PagerDuty, the email subject args, the ticket body and the API-connector detail label are
not.**

⚠️ **The frontend bell is the one most often missed** (#625 shipped the locale key and the union but
not the `case`, so every admin would have seen a contentless "New notification"). The backend
records an in-app row for *every* event except `TEST` — `NotificationDispatcher.deliver` always
calls `recordInAppNotifications` — so if your event reaches any recipient, it reaches the bell of
everyone who did not turn it off for the event's category (#1484).
Nothing tests for unused locale keys, and the parity test only compares locales to each other.

## Required (acceptance checklist)

- [ ] All thirteen Java switch sites handled — **verify the five with a `default` by hand**
      (`deploymentRecipients`, PagerDuty, the email subject args, `TicketDescriptionBuilder`,
      `ApiConnectorText`), the compiler will not flag them.
- [ ] `EmailNotificationStrategy` covered at **all three** sites: the template selector, the
      subject-args switch, and the subject-key switch (the subject-args switch is not exhaustive).
- [ ] `NotificationBell`'s `renderMessage` has a `case` — otherwise the in-app entry silently renders
      "New notification" — and `routeForNotification` sends it somewhere useful.
- [ ] `NotificationDispatcher.resolveChannels` lists the event if it fans out org-wide rather than
      to a review plan's channels, or if it must reach no channel at all.
- [ ] A test that drives the real listener and reads `user_notifications` afterwards
      (`NotificationListenerIntegrationTest`) — a dispatcher test on mocks cannot see the row being
      rolled back.
- [ ] A Thymeleaf template at `templates/email/<event>.html` if the email strategy routes the
      event to one.
- [ ] Subject and body keys in `messages.properties` **and all seven** locale files
      (see [backend-i18n.md](backend-i18n.md)).
- [ ] Frontend `UserNotificationEventType` union + the `notifications.events.*` strings in all
      eight locale JSONs, if the event surfaces in the in-app notification feed.
- [ ] A `PagerDutyTrigger` mapping and a listener entry if the event should page.
- [ ] The listener method that hands the event to `NotificationDispatcher`, or asks
      `NotificationDeliveryPlanner` and delivers by itself, opens no transaction,
      so it is never an `@ApplicationModuleListener`: `@Async @TransactionalEventListener`, with
      `fallbackExecution = true` when a publisher of the event holds no transaction.
      (`QUERY_EXECUTED` and `SENSITIVE_RESULT_EXPORTED` use a synchronous `@EventListener`, which
      is safe only because their events are never published inside a transaction.)
      `NotificationHandlerTransactionTest` fails the build for a handler with a transaction and for
      one that waits for a commit without `@Async`; it cannot see a missing `fallbackExecution`.
- [ ] Row added to `docs/08-notifications.md`.
- [ ] Webhook payload shape unchanged — the `X-AccessFlow-Signature` HMAC covers the body, so a
      shape change is a breaking contract change for every subscriber.
- [ ] Per-factory tests extended under `notifications/internal/strategy/`.
- [ ] Every value a chat message shows goes through the builder's one escaping point, as it is —
      no `nullToDash`, no pre-escaping: Slack `field(label, value)`, Discord
      `addField(fields, label, value)`, Teams `fact(label, value)`, Telegram
      `appendField(sb, label, value)`. A value the message did not show before is added to
      `ChatMarkupInjectionTest.SLOTS`. A value that is shortened first is put on one line before
      the cut (`SchemaChangeText.truncate`), or line breaks and padding count toward its length.
      See `docs/08-notifications.md` → "Values in chat messages".
- [ ] Every value a ServiceNow or Jira ticket shows goes through `Body.line(label, value)` in
      `TicketDescriptionBuilder`, as it is. When two values share a line, each goes through
      `body.value(...)` and a space is written before it (`name + " <" + email + ">"`): an
      escape that opens one value must not touch an address that ends the other. Jira reads the
      description as wiki markup and both systems keep its line breaks. See
      `docs/08-notifications.md` → "Values in ticket text".

## Anti-patterns

- **Trusting the compiler** → five of the switches have `default` branches. Green build, silently
  wrong notification.
- **Adding the template selector case but not the subject-args case** → the email renders with an
  untranslated or mis-parameterized subject. Both switches are in the same file, ~24 lines apart.
- **A new event that blocks the workflow** → notification delivery is async and non-blocking by
  contract. A failure must never affect query workflow state. Never call the dispatcher
  synchronously from the workflow engine; publish an `ApplicationEvent`.
- **Adding the enum value and the template but no i18n keys** → `MessagesParityTest` fails six
  times over, once per locale.
- **Changing an existing webhook payload's field names** → subscribers verify the HMAC over the
  body; renaming a field breaks them silently at the far end.
- **Declaring a handler that calls the dispatcher as `@ApplicationModuleListener`** (the default
  everywhere else) → it wraps the whole delivery in one transaction, and the inbox rows the
  dispatcher writes join it. An exception that crosses a `@Transactional` method anywhere in the
  handler, before the write or after it, marks that transaction rollback-only *even when it is
  caught*: the commit ends in `UnexpectedRollbackException` and the rows are rolled back — as is
  the link a ticketing channel stored for a ticket it had already opened in Jira or ServiceNow. A
  system SMTP password that no longer decrypts is enough, and `ERASURE_APPROVED` reached nobody
  that way. The transaction also holds a pooled connection until the last channel has answered.
  `REQUIRES_NEW` on the inbox write is not the way out: under a handler-wide transaction it is a
  second connection per handler, on unbounded virtual threads.
- **Dropping `@Async` from such a handler** → it runs inline in the publisher's after-commit
  callback, where the transaction that has just committed is still bound to the thread. Every
  `@Transactional` write below it joins that transaction and is never committed: no inbox row, no
  ticket link, and nothing in the log.
- **Reading a name for the context with a lookup that throws on a miss** → uncaught, the exception
  skips the whole notice; caught, it is noise. Use a lookup that answers a miss with an empty
  `Optional` (`DatasourceLookupService.findRef`, not `DatasourceAdminService.getForAdmin`).
  `findRef` checks no organization, so give it only an id the owning module has already checked.
- **Putting the secret in the channel config unencrypted** → `smtp_password` and `webhook_secret`
  are AES-256-GCM encrypted before persistence and never returned in GET responses.
- **Concatenating a value into chat markup** → `mrkdwn("*Label:*\n" + value)` in
  `SlackBlockKitFactory`, a hand-built embed field or a raw `TextBlock` compiles and renders, and
  lets a display name, an error text or SQL add a link, a mention or a forged field to the alert.
  `mrkdwn(...)`, `addLinkField(...)` and `textBlock(...)` are for text the builder wrote itself.
  `ChatMarkupInjectionTest.everyStringAnEventCarriesIsShownAsTextOnEveryChannel` fails on it.
- **Concatenating a value into ticket text** → `body.written("Label", ctx.someValue())` in
  `TicketDescriptionBuilder` compiles and reads fine in a test with an ordinary value. In Jira
  the value can then add a link with its own label, a mention that emails someone or an image,
  and on both systems a line break in it starts a line that reads as the ticket's own.
  `written(...)` is for text the builder wrote itself.
  `TicketDescriptionBuilderTest.everyStringAContextCarriesIsTextInATicket` fails on it.

## Extending

Adding a whole new **channel type** (a sibling of Slack/Discord/Teams/Telegram/PagerDuty) means a
new `*NotificationStrategy` plus its payload factory, a `ChannelConfigCodec` branch for the
encrypted config fields, the enum value, i18n, the frontend union and config form, and
`docs/08-notifications.md`. Follow `TelegramMessageFactory` as the smallest complete example.

Retry policy is fixed and shared: 1 attempt + 3 retries at +30s / +2m / +10m, configurable via
`accessflow.notifications.retry.{first,second,third}`. Don't add a per-channel retry loop.
