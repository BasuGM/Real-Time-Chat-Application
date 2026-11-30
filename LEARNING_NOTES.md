# Learning notes

Organised by topic. Each entry: what/why, where it lives in our code, and a JS/Node comparison where it helps. Class names are under `com.learninglab.chat`. Design context: [ARCHITECTURE.md](ARCHITECTURE.md); interview angles: [INTERVIEW_PREPARATION.md](INTERVIEW_PREPARATION.md).

## Spring Security and JWT

- **Filter chain**: Spring Security is a chain of servlet filters in front of `DispatcherServlet`; the `SecurityFilterChain` bean says what is public and what needs auth (`anyRequest().authenticated()` is the deny-by-default). Where: `SecurityConfig`. Node: Express middleware order.
- **Stateless + CSRF off**: no `HttpSession`; every request carries its own bearer token. CSRF abuses cookies the browser attaches automatically; an `Authorization` header set by our client is not, so CSRF protection is disabled. Where: `SecurityConfig`.
- **JWT**: `header.payload.signature`, base64url. HS256 = HMAC-SHA256 with one shared secret (>= 32 bytes, validated in `JwtProperties`). The payload is encoded, not encrypted: no secrets in claims. Claims we set: `iss`, `sub` (user id), `username`, `iat`, `exp`. Where: `JwtService`, `JwtConfig` (Nimbus encoder/decoder, no jjwt). Node: `jsonwebtoken` sign/verify.
- **Verification**: `oauth2ResourceServer().jwt()` adds `BearerTokenAuthenticationFilter`, which decodes via `JwtDecoder` and stores a `JwtAuthenticationToken` in `SecurityContextHolder` (a ThreadLocal, cleared at request end). It runs for every request, including `permitAll` paths, so a malformed Bearer header on login is a 401. A valid signature only proves our key signed it, so `JwtValidators.createDefaultWithIssuer` adds the `iss` check. A deleted user's token still passes and gets 404 from `/me`.
- **Why filter errors bypass `@RestControllerAdvice`**: advice only sees exceptions inside `DispatcherServlet`; 401/403 come from the filter chain. We write problem+json by hand in `ProblemDetailAuthenticationEntryPoint` (which first delegates to `BearerTokenAuthenticationEntryPoint` for `WWW-Authenticate`) and `ProblemDetailAccessDeniedHandler`. Node: Express error middleware vs an auth middleware that responds early.
- **BCrypt**: adaptive, salted, 60-char output with the salt embedded (no salt column); strength 10 = 2^10 rounds; verify with `matches`. Input is limited to 72 bytes, so `RegisterRequest` caps passwords at 72 characters (multi-byte characters can still exceed 72 bytes). Where: `PasswordConfig`.
- **Timing-safe login**: unknown email still runs `matches` against a dummy hash, and both failures throw the same exception, so response time does not reveal which emails exist. Where: `AuthService`.
- **Normalisation**: email trimmed and lowercased on register and login. Uniqueness is enforced by the DB, not a racy `existsBy` pre-check. Where: `UserService`.
- **UUID ids**: unguessable, generatable outside the DB; cost is a larger, random (non-sequential) index.

## WebSocket and STOMP

- **Upgrade**: a WebSocket starts as an HTTP GET with `Upgrade: websocket`, then the same TCP connection carries frames. It passes the security chain once (`/ws` is `permitAll`; the Origin check applies); after that Spring Security sees nothing. Where: `WebSocketConfig`, `SecurityConfig`.
- **STOMP**: a small text protocol (`CONNECT`, `SUBSCRIBE`, `SEND`, `MESSAGE`, `ERROR`, `DISCONNECT`) that adds destinations and subscriptions on top of a socket. Node analogue: socket.io rooms/events, but a standard wire format.
- **`/app` vs `/topic`**: `/app/**` routes to `@MessageMapping` methods (client to server logic); `/topic/**` goes to the broker and fans out. Clients must never SEND to `/topic` (they could forge broadcasts); the interceptor rejects it.
- **Simple broker**: in-memory, one JVM, no persistence, no replay, no clustering. Scale-out needs a broker relay. History therefore lives in the DB. Where: `WebSocketConfig.configureMessageBroker`.
- **JWT on CONNECT**: browsers cannot set headers on the handshake, so the token travels in the CONNECT frame, is checked once, and the session keeps the identity. Where: `StompAuthInterceptor`. Because a socket outlives its token, `exp` is stored in session attributes and re-checked against the injected `Clock` on every SEND/SUBSCRIBE; heartbeats and DISCONNECT are not checked, so an idle session is not proactively closed.
- **`ChannelInterceptor`**: every inbound frame passes `clientInboundChannel`; `preSend` can modify (`accessor.setUser`) or veto (throw). Use `MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class)`, not `wrap`, so `setUser` mutates the real headers. Node: socket.io `io.use` middleware.
- **Deny-by-default destinations**: allow-list regex, then a membership check; unknown rooms read as "not a member" so existence is not revealed.
- **Fatal vs non-fatal errors**: an exception from the interceptor becomes a STOMP `ERROR` frame and the server closes the socket; exceptions in the handler go to `@MessageExceptionHandler` and reach the sender only. Authentication/authorisation of the channel is fatal, business errors are not. Where: `StompAuthInterceptor`, `WebSocketExceptionHandler`.
- **`@MessageMapping` / `@SendTo`**: STOMP analogue of `@PostMapping`; `@SendTo` publishes the return value, filling `{roomId}` from the destination. `@Valid @Payload` throws the messaging `MethodArgumentNotValidException`. Where: `ChatMessageController`.
- **User destinations**: a client subscribes to `/user/queue/errors`; Spring rewrites it per session. `@SendToUser(broadcast = false)` targets only the originating session. The broker must enable `/queue` too. Where: `WebSocketExceptionHandler`.
- **Heartbeats**: 10 s each way so both sides notice dead connections; the simple broker needs a `TaskScheduler` (`wsHeartbeatScheduler`).
- **Preserve receive/publish order**: `setPreservePublishOrder(true)` keeps broker delivery in publish order (enabled). `setPreserveReceiveOrder(true)` would process one session's frames in sequence, but in Spring 7.1 its `OrderedMessageChannelDecorator` catches and logs interceptor exceptions, so rejections produce no `ERROR` frame and clients hang. We leave it `false`. Where: `WebSocketConfig`.
- **Outbound interception**: SUBSCRIBE is checked once, but a subscription outlives membership and token. A `ChannelInterceptor` on `clientOutboundChannel` sees each MESSAGE frame before it is written; returning `null` drops it. Needs the session owner/expiry (`StompSessionRegistry`) and a fast membership answer (`RoomMembershipCache`). Frames to the private error queue only need a live session. Where: `OutboundAccessInterceptor`.
- **Reconnect gap**: a socket gives no replay. Subscribe first, then `GET ?after=<lastSeq>`: this can only produce overlap, which `seq` dedupes; fetch-then-subscribe leaves an undetectable hole. The simple broker sends no RECEIPT, so tests cannot wait for one.

## JPA and queries

- **`@ManyToOne(fetch = LAZY)`**: the default is EAGER; LAZY puts a proxy and only queries when a non-id property is touched. `optional = false` matches the NOT NULL FK. Where: `Message`, `ChatRoom`.
- **`open-in-view: false`**: lazy data must be read inside the service transaction (otherwise `LazyInitializationException`), so services map entities to DTOs before returning. Where: `RoomService`.
- **N+1 and `@EntityGraph`**: listing N rooms with lazy `createdBy` costs 1 + one query per creator; `@EntityGraph(attributePaths = "createdBy")` join-fetches it. Verified with Hibernate statistics in `RoomIntegrationTest`. Where: `ChatRoomRepository`.
- **Projections**: constructor expressions (`select new MemberResponse(...)`, `MessageRow`) select only the needed columns, with no entities to hydrate and no `password_hash`. Use projections for read-only views, entity graphs when managed entities are needed. Where: `RoomMemberRepository.findMembers`, `MessageRepository`.
- **`@EmbeddedId` + `@MapsId`**: `room_members` identity is `(room_id, user_id)`; `RoomMemberId` is an `@Embeddable` record; `@MapsId("roomId")`/`("userId")` make the FK column the id column. Where: `RoomMember`.
- **DB-generated column**: `seq` is `GENERATED ALWAYS AS IDENTITY`, so Hibernate must not write it (`insertable = false`) and reads it back with `@Generated(event = INSERT)`. The UUID id is client-generated, so the INSERT is deferred to flush: use `saveAndFlush` before reading `seq`. Where: `Message`, `MessageService`.
- **`ON CONFLICT DO NOTHING`**: check-then-insert is racy and a unique violation aborts the Postgres transaction. The native upsert is atomic and returns 1 (new) or 0 (existing). Where: `RoomMemberRepository.insertIfAbsent`.
- **Case-insensitive uniqueness**: unique index on `lower(col)`; the service maps the violation by index name. Where: `V2`, `V5`, `UserService`, `RoomService`.
- **Migrating under a tighter constraint**: V5 checks for conflicts first and raises a readable error; Postgres DDL is transactional, so a failed V5 leaves the schema untouched.
- **Planner and skew**: an index is only chosen if it helps on the real data distribution; check `EXPLAIN` on realistic data.

## Transactions and events

- **`readOnly = true`**: one session for the method (lazy loads work), no dirty checking/flush. Where: `RoomService.list`, `MessageService.history`.
- **Catch-and-translate vs catch-and-continue**: after a failed statement Postgres aborts the transaction and Spring marks it rollback-only. Translating the exception and stopping is safe (`RoomService.create`); continuing work is not. `UserService.register` is deliberately not `@Transactional` so the flush fails inside its try/catch.
- **Broadcast after commit**: `MessageService.send` is `@Transactional`; the controller's `@SendTo` runs after it returns, i.e. after commit, so subscribers never see rolled-back data.
- **`@TransactionalEventListener(AFTER_COMMIT)`**: ties a side effect (WebSocket push, cache update) to a successful commit; the listener cannot rely on the transaction. Publish only when something changed. Several listeners on one event run in unspecified order unless `@Order` is set: cache `@Order(0)`, broadcaster `@Order(1)`. Where: `MembershipService`, `RoomMembershipCache`, `RoomEventBroadcaster`. Node: emit an event after `await tx.commit()`.
- **`ResponseEntityExceptionHandler`**: gives ProblemDetail handling for Spring MVC's own exceptions. Customise by overriding its `handleXxx` hook and returning `handleExceptionInternal`, not by adding a second `@ExceptionHandler` for the same type (ambiguous mapping). Where: `GlobalExceptionHandler`.
- **`HandlerMethodValidationException`**: `@Min`/`@Max` directly on controller parameters fail with it (Spring 6.1+), unlike `@Valid @RequestBody` (`MethodArgumentNotValidException`). We map it to 400 with `errors`; non-numeric values fail earlier as `MethodArgumentTypeMismatchException`. No class-level `@Validated` (that would switch to `ConstraintViolationException`).

## Pagination

- **Offset**: `page`+`size` become `OFFSET/LIMIT` plus `count(*)`. Allows jumping to any page; deep pages cost more and rows shift when inserts happen. Used for rooms, capped by `max-page-size`; `PagedResponse` avoids serialising Spring's `Page`.
- **Keyset**: remember a value (`seq`) and ask `WHERE seq < :cursor ORDER BY seq DESC LIMIT n`; the index seeks to the cursor, cost is constant and inserts cannot move it. Needs a unique monotonic key (`seq`, not `created_at`). No "jump to page 17". Where: `MessageRepository`, `idx_messages_room_seq`; `cursorIsStableWhenNewMessagesArriveBetweenPages` in `MessageHistoryIntegrationTest`.
- **`limit + 1`**: fetch one extra row to learn `hasMore` without `COUNT(*)`, then drop it. Where: `MessageService.history`.

## Concurrency and locking

- **`ConcurrentHashMap` atomics**: `computeIfAbsent` loads a key once under concurrency; a check-then-put on a `HashMap` is a race and can corrupt the table. Values must be concurrent sets too (`newKeySet()`). Where: `RoomMembershipCache`. Node note: JS is single-threaded per event loop, so this class of bug mostly does not exist there.
- **Cache coherence**: events use `computeIfPresent` only. If the room is not cached the next load reads committed DB state; a `put` could create a set holding one user that lookups would treat as the full list. compute* calls on a key exclude each other, so a racing load and event serialise; add/remove are idempotent.
- **Identity `seq` vs commit order**: the value is assigned at insert but visible at commit. Serialising writers on the parent row (`@Lock(PESSIMISTIC_WRITE)` -> `SELECT ... FOR UPDATE`) makes seq order equal commit order. Keep the locking transaction short and take the lock first. Where: `ChatRoomRepository.findByIdForUpdate`, `MessageService.send`.
- **Lock timeout**: without a cap, a stuck holder queues everyone. `jakarta.persistence.lock.timeout=3000` makes Postgres fail the wait; Spring translates it to `PessimisticLockingFailureException`, retryable, reported as `BUSY`. A locking query must not use an `@EntityGraph` outer join (Postgres rejects `FOR UPDATE` on the nullable side).
- **Pessimistic vs optimistic**: pessimistic suits high-contention writers where a retry is costly (all senders to one room); optimistic (`@Version`) suits rare conflicts.
- **Arrival order vs `seq` order**: commit order equals `seq` order, but the broadcast happens after commit on other threads, so frames can arrive out of order. Contract: clients sort and dedupe by `seq`.

## Testing

- **Testcontainers**: a real `postgres:16` started in a static block and wired via `@DynamicPropertySource`; Flyway runs for real, so entity/migration drift fails the tests (`ddl-auto: validate`). Boot 4 packages: `org.testcontainers.postgresql.PostgreSQLContainer`. Node: `testcontainers` npm package.
- **Slices and mocks**: Mockito for services/interceptors; `@WebMvcTest` for controllers (validation, error shapes); `@SpringBootTest` + MockMvc or `RANDOM_PORT` for integration.
- **`WebSocketStompClient`**: connects to the random-port server with a real JWT; asserts on frames via blocking queues and latches with timeouts, never `Thread.sleep` in assertions. Covers no token, wrong room, expired token, blank content, former member receiving nothing. Where: `WebSocketIntegrationTest`, `ChatMessagingIntegrationTest`.
- **Concurrency tests**: N threads start together via ready/start `CountDownLatch`es; `Future.get()` rethrows task exceptions; then assert the DB end state (one row, no gaps), not just responses. Ordering invariants (no loss, no duplicate, same set everywhere) are asserted instead of timing. Where: `MembershipIntegrationTest`, `ReconnectAndOrderingIntegrationTest`. `RoomLockIntegrationTest` starts Postgres with `track_commit_timestamp=on` and orders rows by `pg_xact_commit_timestamp(xmin)` to compare commit order with `seq`; it also asserts the lock timeout fires within a window.
- **Mutation-style check**: to see whether a test really guards a behaviour, temporarily break the behaviour (flip a setting, remove a guard) and confirm the test fails. Example: the ordering comment in `WebSocketConfig` is backed by the fact that enabling `preserveReceiveOrder` made `WebSocketIntegrationTest` hang; a race test passing with a setting off proves nothing about the setting.
- **Smoke test**: `tools/stomp-demo/smoke.mjs` drives the Docker image with a different client stack (REST + STOMP, error, reconnect gap-fill, leave), which also verifies packaging and config.
- **Coverage**: JaCoCo `verify` report; the number is a map of untested code, not a quality score.

## Docker

- **Multi-stage + layers**: build stage caches `dependency:go-offline` before `COPY src`; `-Djarmode=tools extract --layers --launcher` splits the jar so a code-only change rebuilds one small layer; the runtime is a JRE-only image with a non-root user. Where: `Dockerfile`. Node: multi-stage with `npm ci` then copy `dist`.
- **Memory**: `-XX:MaxRAMPercentage=75` in `JAVA_TOOL_OPTIONS` sizes the heap from the container limit.
- **Compose health**: the app starts after Postgres is healthy; the JRE image has no curl, so the app health check uses bash `/dev/tcp` against `/actuator/health`. `JWT_SECRET: ${JWT_SECRET:?...}` makes a missing secret fail fast.
- **Graceful shutdown**: `server.shutdown: graceful` with a 20 s phase timeout lets in-flight requests finish on SIGTERM.
