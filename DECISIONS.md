# Technical Decisions (`DECISIONS.md`)

## 1. Spring Boot + JPA + Static Vanilla JS in One App
I kept the backend and frontend inside a single Spring Boot project (`src/main/resources/static/`). Because REST and WebSocket endpoints run on the same origin, there is no CORS setup, no proxy config, and only one Docker container to deploy.
- **Rejected:** Building a separate React/Vite app with a Node/Express backend. That would have meant managing two deployments, writing manual SQL transactions for version checks, and spending time on CORS/build tooling instead of sync logic.

## 2. Per-Board `ReentrantLock` Outside `TransactionTemplate`
Every board mutation goes through `BoardLocks.withLock(boardId, ...)` wrapping a programmatic `TransactionTemplate` with `saveAndFlush()`. Locking *outside* the transaction ensures Hibernate commits the updated positions and `@Version` before the lock is released to the next thread.
- **Rejected:**
  - *A single global lock:* Unrelated boards would block each other.
  - *No lock (DB only):* Two concurrent moves into the same gap can read the same neighbour positions and produce colliding placements.
  - *`@Transactional` method with a lock inside it:* Spring commits after the method returns, so `unlock()` runs before commit and another thread can read stale rows.

## 3. Optimistic Locking (`@Version`) with `409 Conflict`
`Card` uses JPA `@Version`. When editing, the client passes the version it saw; if it does not match the database row, `CardService.update` throws `ConflictException`, returning `409` with the latest card data.
- **Rejected:**
  - *Last-write-wins:* Quietly overwrites another user's edit with no warning.
  - *Pessimistic DB locks (`SELECT ... FOR UPDATE`) while editing:* Ties up database rows/connections while a user is still typing in a dialog.

## 4. Plain `TextWebSocketHandler` Over `/ws?token=...`
I used Spring's raw `TextWebSocketHandler` with a custom `AuthHandshakeInterceptor` and plain JSON messages (`JOIN`, `LEAVE`, `EDITING`, `PRESENCE`, `CARD_*`, `LIST_*`). It makes per-message permission checks (`PermissionService.hasRole`) and immediate `session.close()` on member removal straightforward.
- **Rejected:**
  - *STOMP / SockJS:* Adds extra framing and broker abstractions that are unnecessary for simple board rooms and harder to test cleanly with raw WebSocket clients.
  - *HTTP polling:* Wastes requests and adds delay for presence and typing indicators.

## 5. Stateful DB Bearer Tokens + `OncePerRequestFilter`
Passwords are hashed with `BCryptPasswordEncoder` (`spring-security-crypto`). Login issues a random UUID saved in `AuthToken`, and `TokenAuthFilter` checks `Authorization: Bearer <token>`.
- **Rejected:**
  - *Stateless JWTs:* Harder to revoke immediately on logout or when a member is removed from a workspace without adding a token blocklist anyway.
  - *Full Spring Security filter chain:* Too much boilerplate for a simple bearer token header and WS query token flow.
