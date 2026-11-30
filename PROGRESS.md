# Progress

All milestones are done. Scope: [PROJECT_OVERVIEW.md](PROJECT_OVERVIEW.md). Run it: [README.md](README.md).

## Milestones

| Milestone | Scope | Status | Tests after |
|---|---|---|---|
| M1 | Project setup, user registration | Done | not recorded |
| M2 | Login, HS256 JWT issuing | Done | not recorded |
| M3 | JWT validation on requests, `GET /api/users/me` | Done | not recorded |
| M4 | Chat rooms: create, list (paged), details | Done | not recorded |
| M5 | Room membership: join/leave, list members, creator auto-joins | Done | not recorded |
| M6 | WebSocket + STOMP, JWT on CONNECT, membership-checked SUBSCRIBE | Done | not recorded |
| M7 | Live messaging: persist, broadcast, join/leave events, private errors | Done | not recorded |
| M8 | REST history, keyset pagination on `seq` | Done | not recorded |
| M9a | Case-insensitive usernames (V5), `ResponseEntityExceptionHandler`, STOMP token-expiry checks | Done | not recorded |
| M9b | `?after=` gap-fill, outbound cutoff of stale/expired listeners, multi-sender ordering test | Done | not recorded |
| M9c | Docker image + compose, Actuator health, graceful shutdown, smoke test, JaCoCo, docs | Done | 171 (177 minus the 6 added by M10) |
| M10 (extension) | Per-room commit ordering (`FOR UPDATE`), `BUSY` error, `@Order` on listeners, health test | Done | 177 |

## Final numbers (`./mvnw verify`, BUILD SUCCESS)

**177 tests, 0 failures, 0 errors, 0 skipped.**

| Area | Tests |
|---|---|
| Controllers: Auth 14, Message 14, Room 17, User 3 | 48 |
| Services: Auth 3, Jwt 3, Membership 10, Message 12, Room 5, User 6 | 39 |
| STOMP/WebSocket units: StompAuthInterceptor 22, OutboundAccessInterceptor 6, RoomMembershipCache 3, StompSessionRegistry 1, WebSocketExceptionHandler 1 | 33 |
| Integration (Testcontainers): Auth 17, Membership 7, Room 6, WebSocket 7, ChatMessaging 6, MessageHistory 3, ReconnectAndOrdering 7, RoomLock 4 | 57 |

JaCoCo (report: `target/site/jacoco/index.html`): **96.1% lines (515/536), 85.6% branches (125/146)**.

| Package | Lines | Branches |
|---|---|---|
| `controller` | 100.0% | 100.0% |
| `websocket` | 100.0% | 88.9% |
| `service` | 99.2% | 91.4% |
| `config` | 94.7% | 79.7% |
| `entity` | 92.7% | n/a |
| `exception` | 92.2% | 50.0% (1/2) |
| `dto`, `event` | 100.0% | n/a |

The live smoke test `tools/stomp-demo/smoke.mjs` runs against a running backend and is not part of `mvnw test`.

## Concepts learned

JWT with Spring's resource server; stateless security and why filter errors bypass `@ControllerAdvice`; STOMP interceptors on inbound and outbound channels; `@TransactionalEventListener(AFTER_COMMIT)` and `@Order`; keyset vs offset pagination; idempotent SQL (`ON CONFLICT`); `FOR UPDATE` and lock timeouts; `ConcurrentHashMap` atomics for caches; Testcontainers, STOMP client tests and concurrency tests; layered Docker images. Details by topic: [LEARNING_NOTES.md](LEARNING_NOTES.md).

## Concepts to practise

Optimistic locking (`@Version`); STOMP broker relay and a shared cache for multi-instance; refresh-token rotation; rate limiting; bounded caches (Caffeine); `EXPLAIN` on realistic data; `preserveReceiveOrder` with an explicit rejection path.

## Deferred or dropped

| Item | Why |
|---|---|
| Refresh tokens / revocation | Out of learning scope; token TTL is the only expiry |
| Rate limiting | Not needed for the learning goals |
| Multi-instance (broker relay, shared cache) | Initial scope excluded distributed WebSocket infrastructure |
| `setPreserveReceiveOrder(true)` | Spring 7.1 swallows interceptor exceptions with it, breaking fatal `ERROR` frames |
| Message edit/delete, read receipts, typing, presence, private rooms, attachments | Excluded in the original scope |
| TLS, browser CORS | Left to a reverse proxy |
