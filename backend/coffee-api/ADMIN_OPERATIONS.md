# Live café operations

## Scope and capability boundaries

The existing Express/Clerk edge remains the only public API; Java/Spring owns permissions and domain writes. Customer APIs use a verified Clerk identity or an edge-issued signed HttpOnly guest cookie. Guest email is contact data, never ownership proof. Losing the guest cookie loses tracking access; sign-in does not silently claim guest tickets.

The main `/admin` workspace now uses real API data. Canvas prototype files remain for reference, but the app's sample reducer, reset controls, role picker, demo credentials and simulated customer window are not shipped in the operations workspace. Desktop and phone screens use internal panel scrolling, not page scrolling.

**Implemented:** four statuses; placed-only owned cancellation; narrow staff forward updates; any-status audited admin override; versioned persistent FIFO/priority queue; menu create/edit/archive; immutable lines; server-priced practice checkout; analytics; transactional outbox and snapshot-first SSE recovery.

**Not provisioned or verified:** production deployment, Railway service, real RabbitMQ broker/multiple running replicas, Stripe, charge/refund processing, tax/settlement ledger, outgoing email/SMS, paid fulfillment, guest email-claim flow, new pickup confirmation or new loyalty policy. These require separate approval. No real purchases can be placed; a real-order request returns 503 before any charge or order creation.

Shop reporting timezone is owner-confirmed **US Pacific (`America/Los_Angeles`)**, configured with `SHOP_TIMEZONE`. An unset timezone produces an explicit 503 setup message, not an inferred reporting zone. Timestamp storage remains UTC. Start is local midnight inclusive; end is local midnight exclusive, using `ZoneId`, including 23/25-hour DST days.

## Status, ownership and audit

Statuses are `placed`, `inprogress`, `complete`, `cancelled`. **Complete means ready for pickup**, not collected, paid or refunded. New readiness never awards loyalty. Existing paid/non-practice legacy-collected eligibility is preserved independently of operational state; missing historical preparation/pickup timestamps remain unknown. Existing ready orders do not acquire a collected fact.

Customers cancel only their own placed ticket, checking ownership/status/version under the transaction lock; absent and unowned IDs both return 404. Staff can only advance placed → inprogress → complete. Admins can set any four-state status, including reopening, with an audit reason. Same-state updates are no-ops. Reopening preserves original placement and appends to the queue tail. Paid cancellations do not imply refunds.

History is separate, append-only application data, never deleted on outbox delivery. Each entry records actor/role, request ID, before/after status, version, reason and commit-transaction timestamp. Staff detail returns audit metadata; customer detail exposes only status/time/version.

All mutations take the authenticated principal; unknown JSON fields (including forged owner, role, prices and payment fields) fail deserialization. Integer coercion rejects fractional cents. Shared create/edit validation requires name 1–80, description ≤250, category coffee/tea/treats, price 50–10000 cents. Archive is not deletion, and sold-out is not archived.

## Transactions and API contracts

Source of truth: `shared/api-spec/openapi.yaml`. Regenerate with `pnpm --filter @workspace/api-spec run codegen`. Main callers use generated React Query functions/types.

Lock order is **singleton queue/catalog metadata first, then affected orders in sorted ID order** (a single-order write locks that one row). Catalog changes also use that lock to keep checkout pricing/catalog revision atomic. Queue/catalog GETs use the same metadata lock to obtain consistent snapshots. Reorder validates the complete, unique permutation; it never submits a history page as the queue.

Requests are durably deduplicated by trusted actor + operation + request ID, with a JSON fingerprint and recorded canonical response. Identical retries return the recorded representation; changed content with the same ID conflicts. Versions are checked before writing. A stale update returns 409 and requires refresh/review. Order/queue/catalog changes and their outbox entries commit in one transaction. Publication failure cannot roll back a committed order.

The queue is complete and uncapped; ranks have deferrable uniqueness. Active→active status changes retain rank. Placement/reopening/completion/cancellation/reorder change queue revision as applicable. Customer snapshots disclose only their own queue position, never the identities ahead of them.

The keyboard Up/Down controls use `PATCH /api/admin/queue/move` with order ID, before-order ID (null appends) and expected queue version. This bounded-size move-before action avoids the edge's 32 KB JSON body limit for large queues; it still validates/resequences the complete queue under the same lock. Full-list PUT remains available for clients whose complete payload fits that limit. Neither path silently truncates membership.

- `GET /api/menu`: `{items, revision}`, excludes archived; includes sold-out.
- `GET /api/admin/menu`: same envelope including archive.
- `POST /api/admin/menu`, `PATCH /api/admin/menu/{id}`, `DELETE /api/admin/menu/{id}`: create, version-checked full allowed-field edit, idempotent archive.
- `POST /api/orders`: own server-priced practice ticket with catalog revision/request ID. A changed revision produces 409, prompting review instead of silently accepting new prices.
- `GET /api/orders`, `GET /api/staff/orders`: `{items,nextCursor}`, 50 records/page, stable `(created_at,id)` cursor. Status filters include active/history/all or one status. UTC instant start inclusive/end exclusive; staff also has bounded name/number search. The workspace exposes date/status/search and next/previous controls.
- `GET /api/orders/{id}`: own ticket and safe timeline.
- `POST /api/orders/{id}/cancel`: expected version/request ID.
- `GET /api/staff/orders/{id}`: operational detail, preparation timestamps, audit.
- `PATCH /api/staff/orders/{id}/status`: narrow forward updates.
- `PATCH /api/admin/orders/{id}/status`: expected version/request ID/reason, any status.
- `GET /api/staff/queue`, `PUT /api/admin/queue`: full snapshot and exact-permutation reorder with queue version.
- `GET /api/admin/analytics`: one repeatable-read report snapshot; local-date start/end.
- `GET /api/admin/event-health`: private transport mode, outbox lag, pending count and maximum retry attempts.
- `GET /api/events`: one shared stream per mounted frontend session.

## Website subtitle and customer navigation

`GET /api/shop` now includes persisted `subtitle` and `version`. `PATCH /api/admin/shop`
accepts `{subtitle, expectedVersion, requestId}`. Both the private route guard and
domain method require a signed-in admin; the public edge still overwrites identity
headers and enforces origin/rate limits. Subtitle must be nonblank, single-line,
without control characters, and at most 80 UTF-16 code units. It is trimmed on save.
Invalid input returns a specific 400 message; stale edits return 409. Request
deduplication, the revision lock and the transactional outbox apply as for other
catalog writes. `shop.updated` is a public revision-only invalidation, not an
untrusted text/HTML broadcast. React renders the stored subtitle as literal text.

The admin Settings page preserves unsaved drafts, labels conflicts and reports
save/error feedback. Customer screens refetch shop settings on `shop.updated` and
every stream reconnection, alongside menu and applicable order snapshots. A long
subtitle is ellipsized in a narrow header with the full text retained in the DOM
and title; it does not crowd out Account or Settings.

Migration `004_shop_subtitle.sql` creates only a singleton settings row with the
existing `neighborhood counter, pickup only` default. It does not replace or reset
orders/menu. The development post-merge migration runner applies it idempotently;
there is no production/startup DDL.

Customer header actions are Account and Settings only. Menu, Crew, Order and cart
remain scene shortcuts. Staff Rail and the admin workspace are reachable through
Account. Near-16:9 desktops retain the side rail; other ratios reserve a separate
bottom dock, with a separate right-hand dock on short landscape phones. These
controls do not cover the artwork or require page scrolling; drawers retain
internal scrolling. Internal order identifiers are unchanged.

Domain errors return `{code,error}` using 400 invalid input, 403 permission, 404 absent/unowned, 409 stale/conflicting request, 429 limits, 503 unavailable required capability. The unchanged edge/security layer may return its existing `{error}` envelope for origin/identity/permission failures.

## Reconnect strategy: full authorized snapshots, no replay

`LiveData` owns one EventSource across SPA routes. On every `connected` signal it keeps the subscription open while refetching authorized active query snapshots. Events arriving during resync mark another snapshot pass necessary; after a quiet pass the label becomes connected. Events are invalidations rather than local counter increments, so the second fetch includes every buffered change without applying stale objects over newer snapshots. Failed snapshot recovery does not claim connected. Per-aggregate versions and bounded event-ID deduplication ignore duplicate/out-of-order invalidations. Every successful writer also invalidates affected queries locally.

Orders/menu/queue analytics read authoritative replacements, not event counters. Active views also poll every 30 seconds and refetch on focus/mount, protecting against a dropped notification. Unsaved forms keep their original entity version/draft when background snapshots change; stale menu drafts are labeled and cannot overwrite another operator. Account changes clear queries and replace the stream.

There is **no retained replay log**. `Last-Event-ID`/opaque event IDs are not commit cursors; an outbox deleted on publish cannot replay missed events. Resubscription always takes fresh snapshots. A future replay implementation needs an audience-filtered commit-ordered retained log and retention policy.

Named `order.updated` events expose only ID/status/version to their owner and authorized staff. Public `queue.updated` contains only queue aggregate revision, not ticket IDs, names or a list. Public `menu.updated` is only catalog revision. The pet reacts to changes in its own customer query, never arbitrary staff events.

Streams heartbeat every 20 seconds and expire after 25 seconds; reconnect passes through Clerk verification and the edge's ≤30-second role cache. Privileged access therefore expires/revalidates within approximately 55 seconds after revocation (plus network scheduling). Jittered exponential reconnect goes from 0.5s to 30s. Labels distinguish connecting/resyncing/connected/reconnecting/offline. Each identity is limited to five simultaneous streams per replica; each browser tab uses one. Multiple tabs share that limit. The edge keeps streaming/no-buffering and an adequate proxy timeout.

The edge limits all writes to 10/minute for customer identities, 120/minute for staff/admin and 180/minute per IP. Practice placement also has a persisted 20/hour owner limit. Counters at the edge are process-local; a shared production rate-limit store would require separately configured infrastructure.

## Outbox/RabbitMQ operational limits

Workers atomically claim up to 30 due rows with `FOR UPDATE SKIP LOCKED`, a 150-second lease and unique claim token. Messages are persistent with correlated publisher confirms; delete requires acknowledgement and the matching claim. Expired claims are reclaimable after crashes. Failures retain the row and back off exponentially to 300 seconds, allowing other rows to proceed. At attempt 10 and later, an operator-attention error is logged; retained retry is the poison-message quarantine policy (no silent discard). Monitor the admin event-health endpoint and logs for increasing lag/attempts; no external alert destination is configured.

A durable fanout exchange plus an anonymous per-replica subscription sends notifications to every connected replica. Offline/late subscribers recover from DB snapshots, not broker/browser replay. `rabbitEnabled`/`rabbitConfigured` means transport configured, not verified healthy.

The scheduling pool separates heartbeats from a slow publisher; malformed/unsupported envelopes enter the same retained backoff/attention path rather than preventing the rest of the claimed batch from being handled.

Without `RABBITMQ_URL`, development uses explicitly logged single-process practice transport. Production refuses silent local-only fallback: `COFFEE_REQUIRE_RABBITMQ=true` requires a broker; `NODE_ENV=production` also requires one unless the operator explicitly sets `COFFEE_ALLOW_LOCAL_PRACTICE=true` for a single-process practice-only deployment. Never use that exception with multiple replicas. Broker initialization failure prevents startup; later failure retains outbox rows, exposes lag/retries and logs degradation. No production reliability claim is made without a real-broker multi-replica exercise.

## Analytics definitions

One PostgreSQL repeatable-read snapshot supplies metrics, rankings and tables. Cohort is original placement time. Eligible sales are currently paid, non-practice, non-cancelled orders; status transitions/reopens never multiply a sale. Units use line quantities, gross uses immutable quantity × unit cents. Rankings include archived and zero-sale items, without top-N truncation. Categories come from immutable line snapshots. Legacy lines lack provable item identity and remain `legacy-unknown`, explicitly included rather than guessed from names. Order volume and time patterns include non-practice placements including cancellation; practice/excluded counts are separate. Empty periods show real zeros and empty chart explanations.

Tables accompany charts with exact accessible values. Operational details show first/latest start/ready/update timestamps; audit preserves repeated cycles. Readiness has no effect on payment flags or existing legacy pickup facts. Operational sales under these definitions are **not financial settlement totals**.

## Migrations and verification

The baseline remains `src/main/resources/schema.sql`; apply versioned `002_admin_operations.sql` and `003_preparation_timestamps.sql` explicitly after the baseline. There is no startup DDL. `scripts/post-merge.sh` installs dependencies, applies **development-only** idempotent migrations, and rebuilds. `migrate-coffee-dev.ts` refuses deployment/production environments. No production migration/build/start hook was added.

Migration 002 takes the application tables' cutover lock, maps legacy states, preserves legacy-collected eligibility without inventing pickup timestamps, leaves unknown line attribution unknown and initializes FIFO by `(created_at,id)`. Its transaction was rehearsed with ROLLBACK against development before applying; subsequent reruns are idempotent. No separate database-copy restoration was performed here. Development recovery is covered by the platform checkpoint history, not an application-created backup database/dump.

No live production cutover was attempted. A future external Railway cutover needs separately approved maintenance, provider-owned recoverable backup, a migration/restore rehearsal on an authorized isolated environment, write pause and coordinated four-state client/server rollout. Replit-managed production schema follows the platform's Publish review; row-data cutover/legacy status conversion still needs a separately approved production plan, not an invented app startup migration.

Verification commands:

```sh
pnpm run typecheck
pnpm --filter @workspace/scripts run check-coffee
```

Domain checks use real development PostgreSQL, uniquely identified fixtures, independent concurrent connections, and cleanup in `finally`. They cover permissions, owned cancellation/preparation race, every admin state transition, no-op/reopen/audit, idempotency, queue permutation/staleness/concurrency and >100-ticket membership, uncapped cursor history, catalog version conflicts, immutable archived attribution, quantities, empty reports and DST dates. Checks fabricate paid **DB-only test fixtures**, never payment API behavior. HTTP checks through the public edge verify forged-header rejection, cross-site mutation rejection, unowned 404 and SSE connected transport disclosure. A real signed-in browser pass verifies persisted menu/order changes and responsive navigation. Real broker failure/restart/multi-replica scenarios remain unverified because no broker was provisioned.

Final development evidence: 166 domain assertions passed; the full workspace typecheck passed; the signed-in desktop/mobile browser journey passed (create/edit/reload menu item, server-priced practice checkout, audited inprogress/complete, queue removal, archive). A briefly stale audit cache observed by that pass was corrected by installing canonical mutation responses using generated query keys before invalidation. Browser tests left no privileged fixture account, menu item or order behind. No app code or user data was published.

### Subtitle/navigation verification

The updated domain suite passes 178 assertions, including admin-only subtitle
writes, ordinary/Unicode blank input, length/control-character validation, version
conflicts, deduplication, database-backed reads and transactional shop events.
Workspace typecheck and the frontend production build passed.

Public-edge HTTP checks confirmed forged guest-role rejection, cross-site
rejection, clear invalid-subtitle errors and stale-write conflicts. A fresh
development admin and an independent signed-cookie guest received actual
`shop.updated`, `menu.updated`, `queue.updated` and `order.updated` SSE events.
HTTP regressions verified menu edits, practice placement, owned placed
cancellation, rejection after preparation, priority movement, readiness without
collection/payment/loyalty, zero practice sales and disabled real payments.

The browser verified independent-session subtitle updates without reload, literal
markup rendering, blank validation and retention after reload. Screenshots checked
1440×810, 768×1024, 390×844 and 844×390. The continuation was interrupted and could
not resume; forced browser reconnect recovery, the remaining viewport matrix and
the full menu/order browser journey were not completed. The user requested
immediate handoff and accepted the implemented changes. Existing snapshot
reconnect logic remains in place. No full standalone restart-persistence exercise
or real-broker/multi-replica test is claimed.

All temporary privileged accounts and identified test menu/orders were removed,
and the original subtitle restored. Existing customer order/menu records were
not reset. Nothing was published.
