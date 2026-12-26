Read when: tracing a request, changing auth, orders, eZee posting, schedulers or data.
Verified: 2026-11-17 on `main`
Covers: src/main/java/com/hostel/ordering/pms/**/*.java, src/main/java/com/hostel/ordering/housekeeping/**/*.java, src/main/java/com/hostel/ordering/controller/**/*.java, src/main/java/com/hostel/ordering/service/**/*.java, src/main/java/com/hostel/ordering/config/**/*.java, src/main/java/com/hostel/ordering/model/**/*.java, src/main/java/com/hostel/ordering/repository/**/*.java

# Architecture

Flow: `request -> RateLimitFilter / AuthTokenFilter (SecurityConfig) -> controller (@PreAuthorize) -> service -> repository (Mongo)`. Hot path: `OrderController -> OrderService -> EzeeChargePostService -> EzeeClient`, then `FCMNotificationService`, which resolves registered device tokens from users' current roles. No SQL.

## Routes and roles (SecurityConfig.java:75-81 + method @PreAuthorize)
| Route | Access |
| --- | --- |
| `/auth/login`, `/auth/refresh`, `/auth/logout` | public (permitAll) |
| `GET /health` | public |
| `POST /orders` | public in HTTP; method rule `permitAll()` (OrderController:32) |
| `GET /config`, `GET /menu-items/**`, `GET /other-essentials/**` | public |
| `GET /orders`, `/orders/{id}`, `PUT /orders/{id}/status` | ADMIN, KITCHEN, STAFF (STAFF only for the rollout window) |
| `DELETE /orders`, `/orders/{id}`; `POST /orders/{id}/chargepost`; `GET /orders/{id}/ezee-candidates` | ADMIN only (OrderController:93,108,175,202) |
| `GET /inventory`, `POST /inventory/entries`, `GET /inventory/{itemId}/history` | ADMIN (SUPERADMIN via hierarchy) |
| `POST /users/me/register-fcm` | any authenticated |
| `/users` CRUD, `/audit`, `GET /pms/status` | SUPERADMIN only (Admin gets 403) |
| `GET /app/android-version` | any authenticated (`anyRequest().authenticated()`; `AppVersionController`) |
| `GET /pms/unconfirmed`, `POST /pms/unconfirmed/{idempotencyKey}/resolve` (body `{outcome: APPLIED\|NOT_APPLIED}`) | ADMIN (`@PreAuthorize`) |
| `PUT /config/kitchen-hours` | ADMIN (SUPERADMIN via hierarchy) |
| POST/PUT/DELETE on `/config/categories`, `/config/dormitories`, `/config/statuses`, menu-items and other-essentials writes | ADMIN only |
| everything else | authenticated |

## Auth
- Stateless JWT Bearer, CSRF off, roles SUPERADMIN/ADMIN/KITCHEN/STAFF (`UserService.ALLOWED_ROLES`; STAFF is legacy, kept on orders+notifications only); hierarchy bean is only `ROLE_SUPERADMIN > ROLE_ADMIN`; login/refresh return hierarchy-expanded roles (`security/`, `SecurityConfig.roleHierarchy`). `JwtUtils` expiry default 3600000 ms; refresh grace default 365 days.
- Logout blacklists the token and raises `User.tokensValidFrom` with MongoDB `$max`. FCM registration uses `$set` on `fcmToken`. Both update one field by username. Refresh leaves the old token valid until expiry (DECISIONS.md).
- User creation and initial admin registration set `tokensValidFrom` so tokens from a previous account with the same username are rejected.
- `LoginThrottle`: per-account login guessing. `RateLimitFilter` (60s window, in-memory, max 10000 keys): `POST /orders` 30/min, `POST /auth/login` 10/min; key = JWT user else client IP (X-Forwarded-For trusted only if peer is private/loopback).

## Collections (@Document)
`orders` (unique sparse index on idempotency key; compound `status_createdAt`), `users` (unique username), `menu_items`, `other_essentials`, `categories`, `dormitories`, `order_status_config`, `kitchen_hours` (singleton), `audit_logs`, `idempotency_keys` (TTL 3600 s), `pms_write_claims`. Legacy cleaning collections remain in MongoDB until a separately approved data migration.

## Category rename
Items store their category by name: `CategoryService` update (:72-82) `updateMulti`s the new name into `menu_items` or `other_essentials` (by category type), then renumbers `showOrder`. Test: `CategoryRenameCascadeTest`.

## Beverage inventory

`InventoryService` appends admin movements and counts to `inventory_entries` with server timestamps and item-name snapshots. The compound index covers `itemId` and `createdAt`, and reads order entries by timestamp then ID. Non-deleted essentials in Beverages are tracked regardless of availability. Summary and history retain entries when a drink leaves that category or is removed.

On order creation, create replay, status updates, final charge-post saves, cancellation void-note saves and stale charge-post recovery, `OrderService` calls `syncSales` with the order ID. The sync reloads the saved order and compares each item's desired quantity with its net sales on the order. While the order is `CHECKED` (case-insensitive), desired quantity is the sum of positive essential quantities. Every other status has a desired quantity of zero. For a tracked item without entries on the order, the sync requires a first `COUNT` and an order creation timestamp at or after that count. It writes a `SALE` for a positive difference or a `SALE_REVERSED` for a negative difference. When the item has a count strictly after its latest sale on the order, the reversal's note names the order and the first such count in IST. For an untracked item with inventory history, the sync writes at most one `UNTRACKED_SALE` per order and item, and only when the desired quantity exceeds net sales (`SALE` minus `SALE_REVERSED`), with the difference as the marker quantity. System entries carry an item-name snapshot, order ID, server timestamp and creator `system`. User creation and renaming reserve that username case-insensitively after trimming, including when creating the initial admin.

Each entry is saved individually so a later sync can complete a partial write. Syncs are serialised within one JVM. Multiple backend instances would require a database-level guard. Inventory writes are best effort after the order save. `OrderService` logs failures and attempts an `INVENTORY_WRITE_FAILED` audit entry. Order deletion preserves the inventory log.

The first count and the first count after an `UNTRACKED_SALE` establish new baselines. Other counts compare the physical count with the prior count plus deliveries and signed corrections, less take-outs and net sales.

- `GET /inventory` returns HTTP 200 with a list of `InventoryRow` records that includes drinks with `tracked: false`.
- `POST /inventory/entries` accepts `{itemId, kind, quantity, note}` and returns HTTP 201 with the saved `InventoryEntry`. The authenticated username sets `createdBy`. Bean validation and service validation errors return HTTP 400.
- `GET /inventory/{itemId}/history` returns HTTP 200 with `InventoryHistory`, including newest-first entries and count reconciliations. Unknown items return HTTP 400. Entries are append-only.

## Kitchen hours

Public `GET /config` includes `kitchenHours` with `enabled`, `open`, `close` and `openNow`. An absent singleton means disabled, with null times and `openNow: true`. Admin `PUT /config/kitchen-hours` accepts distinct `HH:mm` opening and closing times, preserves omitted times when disabling, and logs `KITCHEN_HOURS_UPDATED`. The daily IST window includes opening time, excludes closing time and crosses midnight when closing time is earlier.

`POST /orders` checks the hours after repricing new guest orders that contain a MENU line. Essentials-only orders, authenticated Kitchen/Admin/SuperAdmin/legacy Staff orders and idempotent replays bypass the check.

## Order idempotency and concurrency
`POST /orders` accepts optional `kitchenInstructions` and validates the submitted string at 300 characters. Order creation strips surrounding whitespace and stores blank or omitted text as null. `Order` responses expose the stored value as `kitchenInstructions`.

`Idempotency-Key` on create is stored on the order plus `IdempotencyRecord` (TTL). Prices are always re-read from DB. Status updates send `{status, expectedVersion}`, and Mongo saves use `Order.version` to guard concurrent writes. Only successful charge posting sets `CHECKED`. The status endpoint locks a `CHECKED` order against all status changes, including cancellation. Charge removal is manual in eZee.

## eZee charge posting (highest risk)

- The admin picks an occupant from `GET /orders/{id}/ezee-candidates`. `POST /orders/{id}/chargepost` requires `room` and a non-blank `folio` (row `masterfolio`) and accepts optional `reservation` (row `resno`) and `acknowledgeUnconfirmed`. Missing or blank folios return HTTP 400 before the order is claimed or eZee is called. For a new posting attempt, a fresh `roomquery` must find the selected folio and, when supplied, reservation. If the live response lacks the selected occupant, the API returns HTTP 400 and asks the admin to search again. The guest-entered booking name plays no part in matching.
- `OrderRepositoryImpl.claimForChargePost` atomically claims a `DELIVERED` order. Charge state is null | IN_PROGRESS | QUEUED (eZee accepted) | FAILED. A folio error can trigger one fresh room query. An explicit selection stays on the resolved folio and reservation. A retry with earlier charge progress stays on its recorded destination.
- Before each `AddExtraCharge` send, a versioned Mongo save records the destination and `UNCONFIRMED:<id>`. A success response replaces the marker with the plain item ID. A definitive rejection clears that line's marker, and an unusable reply leaves it in place. Confirmed lines are skipped on retry.
- A claim older than 15 minutes becomes `FAILED` through versioned recovery. Recovery preserves existing item markers and uses `UNCONFIRMED:interrupted` when there is no line marker. An unconfirmed retry requires admin acknowledgement after checking the original folio (HTTP 409 until acknowledged).
- `AddExtraCharge` confirms success when the first entry in `Errors` or `Error` has `ErrorCode` `0`. Posting sends within a five-minute budget. `ezee.mock=true` switches `EzeeClient` to `EzeeMockResponses`.
- Deeper detail lives in backend AGENTS and the workspace skill `backend-ezee-integration`.

## Hub eZee calls (`pms/`)
- Flow: `hub service -> PmsCache (single-flight, stale-while-error) -> EzeeGateway (json()/text()) -> PmsRateLimiter -> PmsTransport`. Gateway routes by `EzeeFamily`, throws `PmsException` subclasses before any I/O when `pms.enabled=false`, caps body size, applies one 15 s exchange deadline, maps eZee's HTTP-200 error bodies (auth 611/301/303/602/612/614/121; not enabled 201/302; 210/"no data" = empty), never logs bodies or credentials.
- One shared 5 s window: HUB calls admitted while fewer than `hubPer5s` (2); `acquire(CAFE)` allows up to `hubPer5s+cafeReserve`. `ezee/EzeeClient` calls `recordCafeCall()` before every real request: café calls are counted, never refused or delayed.
- Write guard (`PmsWriteGuard`, collection `pms_write_claims`, `_id` = Idempotency-Key): claim IN_PROGRESS -> DONE, or UNCONFIRMED. Sparse unique `openLockKey` (`feature:targetId`) = one open claim per target; TTL on `doneAt` 24 h; UNCONFIRMED never expires; IN_PROGRESS older than 5 min becomes UNCONFIRMED. Definite failures (Busy/Auth/NotEnabled/FeatureDisabled, and `PmsUpstreamException` with `isSent()==false`: kill switch, unknown request type, request/URI build failure, all before I/O) delete the claim; ambiguous ones (`PmsUpstreamException` sent, others) mark UNCONFIRMED, never auto-retried; admin resolves via `/pms/unconfirmed`. A store or audit failure after the eZee call surfaces as `PmsUnconfirmedException`, never a raw 500.
- `GlobalExceptionHandler.handlePms` -> `{errorCode, message}` with fixed generic text: 502 auth/upstream, 503 busy (`Retry-After: 3`), 501 not-enabled, 403 feature-disabled, 409 unconfirmed/in-progress/target-busy/idempotency-mismatch. `GET /pms/status` reports eZee OK/AUTH/UPSTREAM/DISABLED (a stale probe reports UPSTREAM).

## Schedulers
`OrderService.recoverStaleChargePosts` (60 s), `AuditCleanupTask` (cron `0 0 0 * * *`, retention `audit.retention-days` default 90), `HeartbeatTask` (6 h log line only; does not keep the Space awake).

## Notifications / startup
`FCMNotificationService` sends to deduplicated registered tokens selected from users' current roles; invalid tokens are removed. NEW_ORDER/CANCELLED target ADMIN, SUPERADMIN, KITCHEN and legacy STAFF, except essentials-only orders omit KITCHEN. `FirebaseConfig` throws at startup without credentials. Initial admin is created/re-hashed at startup from `config.admin.*`.

## Housekeeping removal (2026-12-26)

The housekeeping role, cleaning list, task schedule, washroom flow and eZee room status integration were removed from the server. Their HTTP routes are unmapped. Existing MongoDB documents are retained; removing user or operational data requires a separately approved migration.
