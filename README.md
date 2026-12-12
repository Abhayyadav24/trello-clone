# CollabBoard

A real-time collaborative Kanban board built with Spring Boot, JPA, and WebSockets.

The main goal of this project was getting concurrency, permissions, and sync right rather than building a flashy UI. The server is the single source of truth: clients never assume their local edit or drag-and-drop position won. Every board write goes through a per-board lock, card updates check a `version` column to catch conflicts, and changes are broadcast to connected board members over WebSockets.

---

## Architecture

```text
Browser / Client                           Load Test / WS Client
       |                                            |
       | REST (Authorization: Bearer <token>)       | WS (/ws?token=...)
       v                                            v
 TokenAuthFilter                           AuthHandshakeInterceptor
       |                                            |
       v                                            v
 REST Controllers                          BoardWebSocketHandler
 (Workspace / Board / List / Card)         (rooms, presence, editing status)
       |                                            ^
       v                                            |
 PermissionService.requireRole(...)                 |
       |                                            |
       v                                            |
 BoardLocks (ReentrantLock per boardId)             |
   -> TransactionTemplate (commit + @Version)       |
   -> ActivityService                               |
   -> broadcast() ----------------------------------+
```

---

## How Sync, Locking, and Offline Mode Work

- **Per-board lock (`BoardLocks`):** `ConcurrentHashMap<Long, ReentrantLock>` keyed by `boardId`. The lock is acquired *outside* `TransactionTemplate` so the DB transaction commits before the next thread enters. Different boards do not block each other.
- **Optimistic locking (`@Version`):** `Card` has a JPA `@Version` field. Updates must send the `version` the client read. If the DB already moved ahead, `CardService.update` throws `ConflictException` and the server responds with `409 Conflict` plus `{ error, latest }` so no edit is silently overwritten.
- **Relative positioning:** Lists and cards use `double position` spaced by `1000.0`. Moving a card sends `{ targetListId, prevCardId, nextCardId }`, and the server places it at `(prev + next) / 2.0` instead of renumbering every item in the list. Queries sort by `position ASC, id ASC` as a tie-breaker.
- **WebSockets & presence:** `/ws?token=...` authenticates on handshake, checks workspace membership again on `JOIN` / `EDITING`, tracks active viewers per board, and immediately closes all open sockets for a user if an admin removes them from the workspace.
- **Offline queue:** When `navigator.onLine` is false (or the `Simulate Offline` toggle is enabled), mutations are stored in `localStorage` (`cb_queue_<userId>`) and replayed one by one on reconnect.
  - **Conflict rule:** If a replayed edit hits a `409 Conflict`, the server version wins and the client shows a dialog comparing your queued change against the latest server card.

---

## Local Setup

Requirements: Java 21+ (Maven Wrapper `./mvnw` / `mvnw.cmd` is included; Node 22+ is only needed if you want to run the load test).

```powershell
# Run all tests (RBAC MockMvc, 2-thread concurrency, WebSocket tests)
.\mvnw.cmd test

# Start locally on port 8080 (uses H2 in-memory DB)
.\mvnw.cmd spring-boot:run
```

Open `http://localhost:8080` in two browser windows side by side to test live sync.

### Demo Accounts (Seeded on Startup)

`DataSeeder` creates a `Demo Engineering` workspace and `Sprint Board` automatically on startup if `owner@demo.com` does not exist yet (password for all four: `demo123`):

| Role | Email | Password | What they can do |
|---|---|---|---|
| `OWNER` | `owner@demo.com` | `demo123` | Everything, including archiving the workspace |
| `ADMIN` | `admin@demo.com` | `demo123` | Create/archive boards, manage members and invites |
| `MEMBER` | `member@demo.com` | `demo123` | Create, edit, move, archive/restore lists and cards |
| `VIEWER` | `viewer@demo.com` | `demo123` | Read-only (any write via UI or Postman returns `403`) |

---

## Load Test Results (50 Concurrent Clients)

`load-test/load-test.mjs` connects 50 authenticated WebSocket clients to one board, sends 200 concurrent create/update/move requests (4 per client), applies incoming WebSocket broadcasts on each client's local mirror, and checks at the end that every client matches the server's final board state.

Run against a running server:
```powershell
node load-test/load-test.mjs http://localhost:8080
```

Measured run (local packaged jar on port 18080, Node v26.14.0, H2):
```text
Virtual WS clients : 50
Total operations   : 200 (4/client)
2xx Successes      : 123
409 Conflicts      : 46 (expected optimistic locking catches)
400 Stale Move     : 31 (expected concurrent neighbour moves)
5xx / Other Errors : 0
Total time         : 546 ms
Latency avg / p95  : 122.8 ms / 187.4 ms
WS events received : 6150
State convergence  : 50 / 50 clients identical to server
```

---

## Docker & Render + Neon Postgres

```bash
docker build -t collab-board .
docker run -p 8080:8080 \
  -e SPRING_PROFILES_ACTIVE=prod \
  -e SPRING_DATASOURCE_URL="jdbc:postgresql://<neon-host>/<db>?sslmode=require" \
  -e SPRING_DATASOURCE_USERNAME="<user>" \
  -e SPRING_DATASOURCE_PASSWORD="<password>" \
  collab-board
```

For Render, deploy using the `Dockerfile` and set those same four environment variables (`SPRING_PROFILES_ACTIVE=prod` and the Neon Postgres `SPRING_DATASOURCE_*` values).

---

## Assumptions & Known Limitations

- **Single server instance:** `BoardLocks` and WebSocket room maps live in JVM memory. Running multiple backend instances behind a load balancer would require distributed locks (e.g., Postgres advisory locks or Redis) and Redis Pub/Sub for WebSocket broadcasts.
- **Decimal position precision:** Splitting the exact same gap between two cards ~50+ times will eventually hit `double` precision limits; a periodic rebalance job to reset positions to multiples of `1000.0` is not implemented yet.
- **Offline edits on unsynced cards:** If you create a card while offline, it stays read-only until it syncs and gets a real database ID from the server.
- **Out of scope:** Undo/redo, sending invite emails (invite tokens/links are generated in the UI to copy), push notifications, and file attachments.
