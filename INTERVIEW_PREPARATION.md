# Interview preparation

Practical questions about this implementation, with answers grounded in the code. File names are under `src/main/java/com/learninglab/chat/`.

## Auth and security

**1. How does stateless JWT auth work here?**
`POST /api/auth/login` verifies the BCrypt hash and `JwtService` signs an HS256 token (`sub` = user id, `iss`, `exp`) with the Nimbus encoder from `JwtConfig`. The server stores nothing. Every later request carries `Authorization: Bearer <token>`; `BearerTokenAuthenticationFilter` (from `oauth2ResourceServer().jwt()`) verifies signature, issuer and expiry with the matching `JwtDecoder` and puts a `JwtAuthenticationToken` in the `SecurityContext` for that request only (`SessionCreationPolicy.STATELESS`, no session, so CSRF is disabled). Trade-off: no server-side revocation, so a leaked token is valid until `exp`; that is why TTL is short and why refresh tokens are listed as a next step.

**2. Where does the security filter chain sit relative to the `DispatcherServlet`?**
The chain is a servlet `Filter` (`DelegatingFilterProxy` -> `FilterChainProxy`) and runs before the request reaches `DispatcherServlet`. So a 401/403 is produced without the controller, handler mappings or `@ControllerAdvice` ever running. That is why `GlobalExceptionHandler` cannot format those errors, and `ProblemDetailAuthenticationEntryPoint` / `ProblemDetailAccessDeniedHandler` exist to give them the same problem+json shape.

**3. `permitAll()` vs `authenticated()`: what exactly does `permitAll` mean, and what's public here?**
`permitAll` means the authorization step does not require an authenticated user; the filter chain still runs. Public: `POST /api/auth/register|login`, Swagger/OpenAPI, `/error`, `/actuator/health`, and the `/ws` handshake. `anyRequest().authenticated()` is the deny-by-default rule at the end. A token sent to a `permitAll` endpoint is still processed (a bad one can still produce 401), which is a classic surprise.

**4. Why is `/ws` `permitAll` if the chat is private?**
The browser WebSocket API cannot set an `Authorization` header on the handshake. So the HTTP upgrade is open (only the Origin check applies, `app.websocket.allowed-origins`) and authentication moves to the STOMP `CONNECT` frame, handled by `StompAuthInterceptor`. An unauthenticated socket can exist but cannot subscribe or send: the interceptor is deny-by-default and rejects any frame with no user.

**5. How is the JWT checked on a long-lived STOMP session?**
Once at CONNECT (same `JwtDecoder` as REST). The session keeps the decoded `JwtAuthenticationToken` as its principal and `StompSessionRegistry` remembers `expiresAt`. Expiry is re-checked on every SEND and SUBSCRIBE (fatal ERROR "Token expired, reconnect"), and `OutboundAccessInterceptor` drops outbound frames for expired sessions, so an idle listener does not keep receiving after its token expires.

## WebSocket / STOMP

**6. What is STOMP and why use it over raw WebSocket?**
STOMP is a simple text frame protocol (CONNECT, SUBSCRIBE, SEND, MESSAGE, ERROR) on top of the socket. Raw WebSocket gives you bytes; STOMP gives destinations, subscriptions, headers, heartbeats and a message-broker model, and Spring maps `@MessageMapping` / `@SendTo` onto it much like controllers.

**7. What does the simple broker do, and what are its limits?**
`enableSimpleBroker("/topic", "/queue")` is an in-memory broker inside the app: it tracks subscriptions and fans out MESSAGE frames. No persistence, no replay, no clustering. If the app restarts, subscriptions and in-flight frames are gone, which is why the REST history endpoint is the source of truth and clients gap-fill after reconnect.

**8. Fatal vs non-fatal errors on the socket.**
Two paths. (a) An exception in `StompAuthInterceptor.preSend` (unauthenticated, not a member, bad destination, expired token) is a protocol-level rejection: Spring sends a STOMP `ERROR` frame and closes the socket, the client must reconnect. (b) An exception inside the `@MessageMapping` handler (blank content, not a member of a room that was valid at SUBSCRIBE time, room deleted) goes to `WebSocketExceptionHandler`, which sends a `WsError{type, detail}` to `/user/queue/errors` for that user only. The socket stays open. The smoke test shows (b): a blank message yields `VALIDATION` and the session remains connected.

**9. Why is `setPreserveReceiveOrder` left `false`?**
With it `true`, Spring 7.1 swallows exceptions thrown by the channel interceptor, so rejections would no longer produce the fatal ERROR frame (documented in LEARNING_NOTES). `setPreservePublishOrder(true)` is on, which keeps broker delivery in publish order. The cost: two messages from different senders handled on different inbound threads can be persisted/broadcast in either order; `seq` (assigned by the DB) is the authoritative order.

**10. Why broadcast after commit?**
`ChatMessageController.send` returns the DTO from `MessageService.send`, which is `@Transactional`; `@SendTo` runs after the method returns, i.e. after commit. So nobody ever sees a message that later rolls back. Join/leave events use the same idea explicitly: `MembershipService` publishes `RoomMembershipChanged` and `RoomEventBroadcaster` handles it with `@TransactionalEventListener(AFTER_COMMIT)`, so a rolled-back join emits no phantom event.

## Data access

**11. How are join/leave made idempotent and race-safe?**
Join is a native `INSERT ... ON CONFLICT DO NOTHING` (`RoomMemberRepository`); the affected row count tells the service whether anything changed, and only then does it publish the event. Two concurrent joins by the same user cannot both insert, and neither raises a unique-violation exception (which would poison the transaction). Leave is a bulk `DELETE` with the same row-count logic. Repeating a request is a 204 with no event.

**12. Where did you avoid N+1, and how?**
Three techniques. `@EntityGraph(attributePaths = "createdBy")` on the room queries fetches the creator in the same SQL instead of one query per room. Constructor projections (`select new MessageRow(...)`, `MemberResponse`) join the sender and read only the needed columns, so history is one query with no lazy loads (and `open-in-view` is off, so a stray lazy access would fail loudly rather than hide). `ChatMessageResponse.from(Message)` is only used where the entity is already loaded inside the transaction.

**13. Offset vs keyset pagination, and why keyset for messages?**
`OFFSET n` makes the database walk and discard n rows, so page cost grows with depth, and inserts between requests shift the window (duplicates or skips). Keyset (`where seq < :before order by seq desc limit n`) uses `idx_messages_room_seq (room_id, seq DESC)` to seek straight to the cursor, constant cost, stable under inserts. It fits a chat where new rows arrive constantly. Limitation: you can't jump to "page 7". Implementation detail: fetch `limit + 1` rows to compute `hasMore`, then return the page in ascending order.

**14. Why a separate `seq` column rather than ordering by `created_at` or the UUID?**
`seq` is a `BIGINT GENERATED ALWAYS AS IDENTITY`, unique and monotonically increasing, so it is a total order with no ties (timestamps can collide, UUIDs are unordered). It is the cursor for pagination and for gap-fill. Honest caveat: identity values are assigned at insert, not at commit, so under concurrent senders a lower `seq` can commit after a higher one. A client that gap-fills with `?after=<higher>` in that tiny window could miss the lower one. Mitigations are listed in ARCHITECTURE (per-room sequence under a lock, or allocating at commit).

**15. How does reconnect work without losing or duplicating messages?**
Subscribe first, then fetch `GET /messages?after=<lastSeqSeen>`. Anything sent after the subscription arrives live; anything before it is in the REST page; the overlap (a message in both) is deduplicated by `seq`. If the order were reversed (fetch, then subscribe) there would be a window where messages are neither fetched nor delivered. `after` and `before` are mutually exclusive (400).

## Caches and concurrency

**16. How do `StompSessionRegistry` and `RoomMembershipCache` stay coherent?**
Both are `ConcurrentHashMap`s used on every outbound frame, so reads must be cheap. The registry is written when CONNECT is accepted and removed on `SessionDisconnectEvent`. The membership cache loads a room's member set lazily from the DB on first use, then is updated only by `RoomMembershipChanged` after commit, using `computeIfPresent` (rooms not in the cache are untouched and load fresh later, so there is no read-modify-write race on absent keys). Because updates are after commit, the cache never reflects an uncommitted state. Window: a frame already past the outbound interceptor when a leave commits may still be written (visible in the smoke test: the leaver sees their own `LEFT` event).

**17. What are the single-instance limits, and how would you scale out?**
Everything in memory is per-process: the simple broker (subscriptions and fan-out), `StompSessionRegistry`, `RoomMembershipCache`. A second instance would not deliver to the first's sessions, and cache updates would not cross nodes. Scaling path: (1) replace the simple broker with a broker relay (RabbitMQ or ActiveMQ STOMP) via `enableStompBrokerRelay`, so all nodes publish to and consume from one broker; (2) put the membership data in a shared cache (Redis) or invalidate via pub/sub; (3) keep REST stateless behind a load balancer (JWT already allows it); WebSockets need no sticky sessions once the broker is shared, though they help reconnects. Also bound the caches and add rate limiting per user.

## Testing

**18. What is the testing strategy?**
Layers: plain JUnit + Mockito for services and interceptors (fast, branchy logic), `@WebMvcTest` controller tests with MockMvc for validation and error shapes, and full `@SpringBootTest` integration tests against a real `postgres:16` from Testcontainers (started once in a static block and wired through `@DynamicPropertySource`). Migrations run for real, so Flyway-vs-entity drift (`ddl-auto: validate`) fails the tests. 177 tests, 94% line coverage (service package 99%).

**19. How do you test WebSocket behaviour?**
Spring's `WebSocketStompClient` against a random-port server (`RANDOM_PORT`) with a real JWT in the CONNECT headers: tests assert on frames received (blocking queues and latches with timeouts rather than sleeps), including the negative cases: no token, wrong room, expired token, blank content producing `VALIDATION` on `/user/queue/errors`, and a former member receiving nothing. Outside the JVM, `tools/stomp-demo/smoke.mjs` does the same against the Docker image with a different client stack, which also verifies packaging, config and the health endpoint.

**20. How do you test concurrency and ordering?**
`ReconnectAndOrderingIntegrationTest.multiSenderOrdering` has 5 senders x 20 messages published at once from a thread pool, with 3 receivers. It asserts each receiver gets all 100 messages, with unique `seq` values and no extra or duplicate delivery (a short poll for strays), and that all receivers saw the same set of `seq`s. A separate test, `reconnectGapFillSubscribeFirstThenFetchAfterLastSeq`, checks that gap-fill returns exactly the missed messages. The assertions are on invariants (no loss, no duplicate, same set everywhere) rather than on timing, which keeps them from being flaky. Note it checks the set, not that arrival order equals `seq` order: under concurrent senders those can differ (see Q9, Q14). The cache classes have plain unit tests (load once, update on events, uncached rooms untouched) but no multi-threaded stress test, which is a fair gap to admit.

## Operations

**21. What does the Docker setup do, and what is production-ready about it?**
Multi-stage build: dependencies cached with `dependency:go-offline`, Spring Boot layered extraction (`-Djarmode=tools extract --layers --launcher`) so a code change only rebuilds the small `application` layer, JRE-only final image, non-root user, `MaxRAMPercentage=75` so the heap follows the container limit. Compose waits on the database health check, `JWT_SECRET` is mandatory, `/actuator/health` (status only) backs the container health check, and `server.shutdown=graceful` (20 s) lets in-flight requests finish on SIGTERM. Not production-ready yet: HTTP only (terminate TLS at a proxy), simple broker, unbounded caches, no rate limiting, secrets via env instead of a secret manager.

**22. Identity `seq` can commit out of order. How do you stop gap-fill from skipping messages, and what does it cost?**
`seq` is assigned at insert but becomes visible at commit, so a reader may see seq 11 while seq 10 is still uncommitted and move its `?after=` cursor past 10 forever. Fix: `send` starts with `SELECT ... FOR UPDATE` on the room row (`@Lock(PESSIMISTIC_WRITE)`), so same-room senders queue until the previous one commits and seq order equals commit order; different rooms lock different rows and stay parallel. Cost: per-room throughput is bounded by one short transaction at a time, and a lock wait needs a cap (`jakarta.persistence.lock.timeout`, 3 s) that is reported to the client as a retryable `BUSY` error. Alternatives: a per-room counter column (same lock, different mechanism), advisory locks, or a gap-tolerant reader that re-reads a trailing window. Tested with `track_commit_timestamp` and `pg_xact_commit_timestamp(xmin)`: 10 same-room senders holding 200 ms each took ~2.2 s (serialized), 10 different-room senders ~0.23 s.
