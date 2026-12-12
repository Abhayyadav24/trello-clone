# AI Usage Notes (`AI_USAGE.md`)

I used AI coding tools alongside my own setup, manual testing, and debugging across the build. My rule was to understand and verify every piece locally (especially permissions, locking, and version checks) rather than blindly pasting code.

## Day 1 — Setup, Entities & Token Auth
- Created the Spring Boot project from `start.spring.io`, added `spring-security-crypto`, set up H2, and built the initial entities, `AuthController`, `MeController`, and `TokenAuthFilter`.
- Used AI to double-check BCrypt salt behavior, `@ManyToOne` lazy loading pitfalls, and `OncePerRequestFilter` exclusions.
- Tested `/auth/register`, `/auth/login`, `/auth/logout`, and `GET /me` (`401` without token) manually in Postman and H2 console.

## Day 2 & 4 — Workspaces, RBAC, Locking & WebSockets
- Added `Role` ordering (`VIEWER < MEMBER < ADMIN < OWNER`), invites with `expiresAt`, central `PermissionService`, `BoardLocks`, `CardService` / `ListService` with `@Version` conflict handling, `ActivityLog`, and `BoardWebSocketHandler`.
- Used AI to help write the `TransactionTemplate` locking wrapper, `TextWebSocketHandler` room/presence code, `Dockerfile`, and JUnit integration/concurrency tests.
- Fixed real issues while building on Spring Boot 4.2.0: Jackson moved to `tools.jackson.databind.ObjectMapper`, `@AutoConfigureMockMvc` moved to `org.springframework.boot.webmvc.test.autoconfigure`, and `open-in-view=false` required `JOIN FETCH` queries to avoid `LazyInitializationException`.
- Verified all 5 backend tests (`RbacPermissionTest`, `ConcurrencyAndWebSocketTest`) via `.\mvnw.cmd test` and pushed the commits from VS Code.

## Day 3 & 5 — Frontend, Drag-Drop & Offline Queue
- Added the single-page UI in `src/main/resources/static/` (`index.html`, `style.css`, `app.js`) with HTML5 drag-and-drop for cards and lists, WebSocket live updates, `409 Conflict` modal, `localStorage` offline queue/replay, activity drawer, comments, and search/filters.
- Used AI to scaffold the Vanilla JS DOM/drag-drop handlers and offline replay logic, then checked `app.js` syntax with `node --check`, updated `TokenAuthFilter` so static assets aren't blocked, and tested the live UI on `http://localhost:8080`.

## Day 6 — Load Testing, Seeding & Docs
- Added `DataSeeder` for demo accounts (`owner@demo.com` etc.) and `load-test/load-test.mjs` to simulate 50 concurrent WebSocket clients.
- Used AI to help draft the load test script and clean up `README.md` / `DECISIONS.md`.
- Ran `load-test/load-test.mjs` locally against the packaged jar and confirmed `0` server errors and `50/50` clients converging to the identical server state, plus `6/6` passing Maven tests.
