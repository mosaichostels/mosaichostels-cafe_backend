Read when: you must find where code lives or add a file.
Verified: 2026-11-17 on `main`
Covers: src/main/java/**/*.java, src/main/resources/**, src/test/java/**/*.java, scripts/**, pom.xml

# Structure

Base package `src/main/java/com/hostel/ordering/` (all paths below relative to it):

| Dir | Contents |
| --- | --- |
| `HostelOrderingApplication.java` | entry; `@EnableAsync`, `@EnableScheduling`; `CommandLineRunner init` seeds initial admin via `AuthService.registerInitialAdmin` |
| `config/` | `SecurityConfig`, `WebConfig` (CORS), `RateLimitFilter`, `RequestLoggingFilter`, `FirebaseConfig`, `HeartbeatTask` |
| `controller/` | Audit, AppVersion (`GET /app/android-version`), Auth, Config, Health, MenuItem, Order, OtherEssential, User |
| `service/` | Audit(+CleanupTask), Auth, Category, ConfirmToken, Dormitory, FCMNotification, Idempotency, MenuItem, Order, OrderStatus, OtherEssential, User |
| `repository/` | Spring Data repos; `OrderRepositoryCustom`/`OrderRepositoryImpl` hold atomic charge claims, stale queries and version-checked status writes |
| `model/` | Mongo documents (see ARCHITECTURE.md), `ErrorResponse` |
| `security/` | `AuthTokenFilter`, `JwtUtils`, `LoginThrottle`, `AuthUserDetails`, `UserDetailsServiceImpl` |
| `ezee/` | `EzeeClient`, `EzeeChargePostService`, `EzeeXmlUtil`, `EzeeMockResponses`, `RoomQueryResult`, `EzeeUnavailableException` |
| `pms/` | staff-hub eZee foundation, read-only rooms/cleaning feeds, status/unconfirmed administration, and `PmsRoomStatusWriteService` used internally by Cleaning List Done. Reconcile and public room-write routes are removed |
| `dto/` | `CreateOrderRequest`, `StatusUpdateRequest` |
| `exception/` | `GlobalExceptionHandler`, `ChargeUnconfirmedException` |

Other paths:
- `src/main/resources/`: `application.yml` (multipart size limits), `application-prod.yml` (production config), `mongodb-init.js` (manual seed script for categories and dormitories)
- `src/test/java/com/hostel/ordering/`: mirrors packages; no `src/test/resources`
- `scripts/promote-superadmin.sh`: sets one user to `ROLE_SUPERADMIN` and bumps `tokensValidFrom` (needs `MONGODB_URI`, `mongosh`)
- `scripts/migrate-staff-to-kitchen.sh`: rewrites `ROLE_STAFF`/`STAFF` to `ROLE_KITCHEN` in every user's roles, also drops the unused `cleaning_assignments` collection, `--dry-run` supported (needs `MONGODB_URI`, `mongosh`)
- `scripts/housekeeping-return-cleanup.sh` clears pre-cutoff cleaning and schedule records. It takes `MONGODB_URI`, a required `--cutoff` and optional `--dry-run`.
- `.github/workflows/sync_to_hf.yml`: CI + deploy. `Dockerfile`, `pom.xml`, `README.md` (HF front matter)
- `.claude/settings.json`: tracked hooks (GOTCHAS.md). Codex guard and post-edit hooks run from the managed machine-wide `/etc/codex/hooks.json` (GOTCHAS.md). `target/`: build output, ignored

Do NOT touch without the user: `application-prod.yml` (hook-blocked, deploys on push), `sync_to_hf.yml`.
