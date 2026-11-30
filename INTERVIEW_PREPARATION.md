# Interview preparation

Questions about this implementation, answered from the code. Classes are under `com.learninglab.chat`. System design: [ARCHITECTURE.md](ARCHITECTURE.md); concepts: [LEARNING_NOTES.md](LEARNING_NOTES.md).

## Auth and security

**1. How does stateless JWT auth work here?**
`AuthService.login` checks the BCrypt hash; `JwtService` signs an HS256 token (`iss`, `sub` = user id, `username`, `iat`, `exp`) with the Nimbus encoder from `JwtConfig`. The server stores nothing. Each request carries `Authorization: Bearer`; `BearerTokenAuthenticationFilter` (from `oauth2ResourceServer().jwt()`) verifies signature, issuer and expiry and sets a `JwtAuthenticationToken` for that request only (`STATELESS`, so CSRF is off). Trade-off: no revocation; a leaked token lives until `exp`.

**2. Why can't `GlobalExceptionHandler` format 401/403?**
The security chain is a servlet filter in front of `DispatcherServlet`; `@RestControllerAdvice` only sees exceptions inside MVC. `ProblemDetailAuthenticationEntryPoint` and `ProblemDetailAccessDeniedHandler` write the same problem+json shape by hand.

**3. What does `permitAll` mean, and what is public?**
No authenticated user is required, but the filter chain still runs, so a malformed Bearer header still yields 401. Public: `POST /api/auth/register|login`, Swagger/OpenAPI, `/error`, `/actuator/health`, `/ws`. `anyRequest().authenticated()` is the deny-by-default.

**4. Why is `/ws` `permitAll`?**
Browsers cannot set `Authorization` on the WebSocket handshake. So authentication moves to the STOMP `CONNECT` frame (`StompAuthInterceptor`). An unauthenticated socket can exist but cannot subscribe or send: any frame with no user is rejected.

**5. How is the token checked on a long-lived STOMP session?**
Decoded once at CONNECT with the same `JwtDecoder`; `exp` is stored in the session attributes and in `StompSessionRegistry`. SEND and SUBSCRIBE compare it with the injected `Clock` (fatal `Token expired...`), and `OutboundAccessInterceptor` drops outbound frames for expired sessions.

**6. How would you add refresh tokens?**
Issue a short-lived access token plus an opaque, rotating refresh token stored hashed in a new table (user, expiry, replaced-by). A `POST /api/auth/refresh` endpoint swaps a valid refresh token for a new pair and invalidates the old one; reuse of an old one revokes the family. Logout deletes the refresh token. For immediate access-token revocation add a denylist or a per-user token-version claim checked at decode. STOMP sessions already re-check `exp` per frame, so the client reconnects with the fresh token.

**7. How is login protected against user enumeration?**
Unknown email runs `matches` against a dummy BCrypt hash and both failures throw `InvalidCredentialsException` with the same message, so neither the body nor the timing differs (`AuthService`).

## WebSocket and STOMP

**8. Why STOMP rather than raw WebSocket?**
STOMP adds destinations, subscriptions, headers and heartbeats on top of bytes, and Spring maps `@MessageMapping`/`@SendTo` onto it like controllers.

**9. What does the simple broker do, and what are its limits?**
`enableSimpleBroker("/topic", "/queue")` is an in-memory broker in the app JVM. No persistence, replay or clustering. After a restart subscriptions are gone, so REST history is the source of truth and clients gap-fill.

**10. Fatal vs non-fatal errors.**
An exception from `StompAuthInterceptor` (no/invalid/expired token, unknown destination, not a member at SUBSCRIBE) becomes a STOMP `ERROR` frame and the server closes the socket. An exception inside the `@MessageMapping` path goes to `WebSocketExceptionHandler` and reaches only the sender on `/user/queue/errors` as `WsError` (`VALIDATION`, `FORBIDDEN`, `NOT_FOUND`, `BUSY`, `INTERNAL`); the socket stays open.

**11. Why broadcast after commit?**
`MessageService.send` is `@Transactional`; `@SendTo` on `ChatMessageController.send` runs after it returns, i.e. after commit, so nobody sees a rolled-back message. Join/leave events use `@TransactionalEventListener(AFTER_COMMIT)` in `RoomEventBroadcaster` for the same reason.

**12. Why is `setPreserveReceiveOrder` false, and why is the receive order off?**
In Spring 7.1 enabling it wraps the inbound channel in a decorator that catches and logs exceptions from interceptors, so rejections would produce no `ERROR` frame and clients would hang. With it off, inbound frames run on a thread pool. `MessageService.send` serializes same-room writers (so `seq` equals commit order), but the broadcast happens after commit on whichever thread finished, so a client can see frames slightly out of `seq` order. `setPreservePublishOrder(true)` only keeps publish order. Contract: clients sort and dedupe by `seq`.

## Data and pagination

**13. How are join/leave idempotent and race-safe?**
`RoomMemberRepository.insertIfAbsent` is `INSERT ... ON CONFLICT DO NOTHING`; the row count says whether anything changed and only then does `MembershipService` publish an event. Concurrent joins cannot raise a unique violation (which would abort the Postgres transaction). Leave is a `DELETE` with the same logic.

**14. Where did you avoid N+1?**
`@EntityGraph(attributePaths = "createdBy")` on the room queries; constructor projections (`MessageRow`, `MemberResponse`) for history and members, which select only the needed columns. `open-in-view` is off, so a stray lazy access would fail loudly. `RoomIntegrationTest` checks statement counts with Hibernate statistics.

**15. Offset vs keyset pagination?**
Offset makes the DB walk and discard rows (cost grows with depth) and shifts under inserts. Keyset (`seq < :before ... LIMIT n+1`) seeks via `idx_messages_room_seq (room_id, seq DESC)`, has constant cost and is stable while messages arrive. Cost: no jumping to page N. Rooms use offset paging (`PagedResponse` with totals).

**16. Why a `seq` column instead of `created_at` or the UUID?**
`seq` is `GENERATED ALWAYS AS IDENTITY` and UNIQUE: a total order with no ties, usable as a cursor. Timestamps tie; random UUIDs have no order. Gaps from rollbacks are fine.

**17. Identity `seq` is assigned at insert, visible at commit. How do you stop gap-fill skipping messages?**
Without coordination seq 10 can commit after seq 11 and a client's `?after=11` cursor skips 10 forever. `MessageService.send` first takes `ChatRoomRepository.findByIdForUpdate` (`PESSIMISTIC_WRITE`), so same-room senders queue until the previous commit and `seq` order equals commit order; other rooms are unaffected. Cost: one short transaction at a time per room, and a 3 s lock timeout reported as `BUSY`. `RoomLockIntegrationTest` verifies commit order via `pg_xact_commit_timestamp`.

**18. Pessimistic vs optimistic locking?**
Optimistic (`@Version`) detects conflicts at commit and makes the loser retry: cheap when conflicts are rare. All senders to one room conflict by design, and the problem is ordering of inserts, not lost updates, so queuing on the row (pessimistic) is simpler and avoids retry storms. The lock must be taken first, held briefly and given a timeout. The lock query cannot use an entity graph (Postgres rejects `FOR UPDATE` on an outer join's nullable side).

**19. How does reconnect avoid loss and duplicates?**
Subscribe first, then `GET ...?after=<lastSeq>` (repeat while `hasMore`), then dedupe and sort by `seq`. Fetch-then-subscribe would leave an undetectable gap; subscribe-then-fetch can only overlap, and `seq` detects overlap.

## Caches and concurrency

**20. How do `StompSessionRegistry` and `RoomMembershipCache` stay coherent?**
Both are `ConcurrentHashMap`s read on every outbound frame. The registry is written on accepted CONNECT and removed on `SessionDisconnectEvent`. The cache loads a room lazily with `computeIfAbsent` and is updated only by committed `RoomMembershipChanged` events via `computeIfPresent`: an uncached room is untouched and loads committed state later, so a one-user partial set can never pass for the full list. `@Order(0)` on the cache listener (broadcaster is `@Order(1)`) removes the leaver before `LEFT` goes out. Residual race: a frame already past the outbound interceptor when a leave commits can still be written.

**21. How would you scale to multiple instances?**
Everything in memory is per process: simple broker, registry, cache. Replace the broker with `enableStompBrokerRelay` (RabbitMQ/ActiveMQ) so all nodes share subscriptions and fan-out; move membership to a shared cache (Redis) or invalidate via pub/sub; REST is already stateless behind a load balancer (JWT). The per-room `FOR UPDATE` already works across instances because it lives in Postgres. Also bound the caches and add rate limiting.

## Testing and operations

**22. What is the testing strategy?**
Mockito unit tests for services and interceptors, `@WebMvcTest` for controllers (validation and error shapes), `@SpringBootTest` integration tests against a Testcontainers `postgres:16` (Flyway runs for real). 177 tests; JaCoCo 96.1% lines / 85.6% branches.

**23. How do you test WebSocket behaviour and concurrency?**
`WebSocketStompClient` against a `RANDOM_PORT` server with real JWTs; waiting uses queues and latches with timeouts, not `Thread.sleep`. `multiSenderOrdering` publishes 5 senders x 20 messages with 3 receivers and asserts no loss, no duplicates, and identical `seq` sets; assertions are on invariants, not timing. `tools/stomp-demo/smoke.mjs` repeats a scenario against the Docker image with a different client stack.

**24. What does the Docker setup do and what is not production-ready?**
Multi-stage build with layered extraction (a code change rebuilds one small layer), JRE-only non-root image, `MaxRAMPercentage=75`. Compose waits for Postgres health, requires `JWT_SECRET`, health-checks `/actuator/health`; graceful shutdown is 20 s. Not production-ready: no TLS, simple broker, unbounded cache, no rate limiting, secrets via env, public Swagger.

**25. Why `saveAndFlush` and constraint-name mapping instead of an `existsBy` pre-check?**
A pre-check is racy; the DB unique index is the only authority. `UserService.register` is deliberately not `@Transactional` so the flush fails inside its try/catch, where the violation is mapped by index name to a 409. `RoomService.create` is transactional but translates and stops, which is safe; continuing after a failed statement is not (Postgres aborts the transaction).

## Walk me through the system

"It's a Spring Boot 4 chat backend on Java 21 with PostgreSQL and Flyway. Users register and log in over REST and get an HS256 JWT; a security filter validates it on every request and a stateless chain means no sessions. They create and join rooms; membership is a composite-key table and joins are idempotent upserts. For live chat, clients open a WebSocket to `/ws` and send the same token in the STOMP CONNECT frame, because browsers can't set headers on the handshake. An inbound interceptor authenticates, checks token expiry on every send and subscribe, and checks room membership on subscribe, deny by default. A send goes to `/app/chat/{room}`: one transaction takes a row lock on the room so sequence numbers match commit order, checks membership, saves the message and reads back a database-assigned `seq`. After commit the result is broadcast through the in-memory broker to `/topic/rooms/{room}`, and an outbound interceptor re-checks every frame against a cached membership view and the session's token expiry. Business errors come back privately on `/user/queue/errors`; protocol violations close the socket. History is a REST keyset-paginated endpoint on `seq`, and `?after=` lets a reconnecting client fill the gap: subscribe first, fetch, dedupe by `seq`. It ships as a layered Docker image with compose, health checks and graceful shutdown, covered by 177 tests including Testcontainers, STOMP and concurrency tests. The known limits are single instance, no refresh tokens and no rate limiting, each with a clear fix."
