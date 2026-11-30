# Learning Notes

## BCrypt
Adaptive, salted password hash. The salt is embedded in the output (`$2a$10$...`, 60 chars), so no separate salt column. Default strength 10 = 2^10 rounds; raise it as hardware gets faster. Never reversible; verify with `matches(raw, hash)`.

## Why only spring-security-crypto
It gives `BCryptPasswordEncoder` without pulling in the full security filter chain (which would lock every endpoint behind auth by default). We add `spring-boot-starter-security` when we implement login/JWT.

## 72-byte limit
BCrypt only uses the first 72 bytes of input. Longer passwords are silently truncated (or rejected in newer versions), so we cap the password at 72 characters. Note: multi-byte UTF-8 characters could still exceed 72 *bytes*.

## Email normalisation
Emails are trimmed and lowercased before saving so `Alice@X.com` and `alice@x.com` collide on the unique constraint. Uniqueness is enforced by the DB, not a pre-check (`existsBy` is racy); we catch `DataIntegrityViolationException` and read the constraint name. `register` is not `@Transactional` so the flush fails inside our try/catch.

## UUID ids
Non-guessable, no sequence to coordinate, safe to expose in URLs, and can be generated outside the DB. Trade-off: larger index than a bigint and random (non-sequential) v4 values fragment B-tree indexes.

## SecurityFilterChain
Spring Security is a chain of servlet filters; the `SecurityFilterChain` bean declares which requests are public (`permitAll`) and which need authentication (`anyRequest().authenticated()`). Adding the starter locks everything down by default, so the bean is where we opt specific paths out. The default `Customizer`s for form login / basic auth are disabled since this is a JSON API.

## Stateless + CSRF
STATELESS means no HttpSession: every request must carry its own credentials (the JWT). CSRF attacks rely on the browser auto-attaching cookies/session; with a bearer token in an `Authorization` header that the client adds explicitly, there is nothing for an attacker's page to ride, so CSRF protection is disabled.

## JWT structure and HS256
`header.payload.signature`, each base64url. Header: `{"alg":"HS256"}`. Payload (claims): `iss`, `sub` (user id), `iat`, `exp`, plus custom `username`. HS256 = HMAC-SHA256 with one shared secret (>= 32 bytes) used to both sign and verify. The payload is only encoded, NOT encrypted: anyone can read it, so no secrets in claims. Tampering breaks the signature; `exp` is checked on decode.

## Timing-safe login
If an unknown email returned instantly while a known one ran BCrypt (~100ms), response time would reveal which emails are registered. For unknown emails we still run `matches` against a dummy BCrypt hash, and both failure paths throw the same exception with the same message ("Invalid email or password").

## BearerTokenAuthenticationFilter
`oauth2ResourceServer(jwt)` adds this filter. It reads `Authorization: Bearer <token>`, asks the `JwtDecoder` to verify signature + claims, and on success stores an authenticated `JwtAuthenticationToken` in the `SecurityContext`. No header means it does nothing and the request continues unauthenticated; authorization then rejects it. It runs for *every* request, including `permitAll` paths, so a malformed Bearer header on `/api/auth/login` is rejected with 401 before the controller is reached.

## SecurityContextHolder is a ThreadLocal
The context is bound to the current request thread (and cleared at the end of the request), which is why stateless works: each request re-authenticates from its token. `@AuthenticationPrincipal Jwt jwt` reads from it. Work handed to other threads does not see it unless propagated.

## Why filter errors bypass @RestControllerAdvice
`@RestControllerAdvice` only handles exceptions thrown inside Spring MVC's `DispatcherServlet`. Security filters run earlier in the servlet filter chain, so 401/403 are produced by the `AuthenticationEntryPoint` / `AccessDeniedHandler` instead. Ours write the `ProblemDetail` JSON by hand to keep the same error shape. The 401 entry point first delegates to Spring's `BearerTokenAuthenticationEntryPoint` so `WWW-Authenticate: Bearer error="invalid_token"` is set.

## Issuer validation
A valid signature only proves the token was signed with our secret. Default validation checks `exp`/`nbf`; `JwtValidators.createDefaultWithIssuer` adds an `iss` check so tokens minted for another service/environment sharing the key are rejected. A deleted user with a still-valid token passes the filter and gets 404 from `/me`.

## @ManyToOne(fetch = LAZY)
`@ManyToOne` defaults to EAGER, which loads the related row whether or not you need it. LAZY makes Hibernate put a proxy in `createdBy` and only query when a non-id property is touched. `optional = false` matches the NOT NULL FK (and lets Hibernate skip null handling).

## LazyInitializationException and open-in-view=false
Touching a lazy proxy after the Hibernate session is closed throws `LazyInitializationException`. Open-in-view keeps the session open through the web layer (hiding the problem, and holding a DB connection during rendering); we disable it. So lazy data must be read inside the service/transaction, which is why `RoomService` maps entities to DTOs before returning.

## N+1 and @EntityGraph
Listing N rooms with lazy `createdBy` costs 1 query for the rooms + 1 per distinct creator when the DTO mapping touches `createdBy.username`. `@EntityGraph(attributePaths = "createdBy")` on the repository method makes Hibernate join-fetch the creator in the same query. Verified in `RoomIntegrationTest` with Hibernate statistics (prepared statement count).

## readOnly transactions
`@Transactional(readOnly = true)` keeps one session open for the whole method (so lazy loads work), lets Hibernate skip dirty checking/flush, and hints the driver/DB. `create` is deliberately not transactional so `saveAndFlush` fails inside our try/catch.

## Offset pagination
`page` + `size` become `OFFSET/LIMIT` plus a `count(*)` for totals. Simple and allows jumping to any page, but deep pages get slower (the DB still walks the skipped rows) and results can shift if rows are inserted between requests. Keyset (cursor) pagination avoids both; we may need it for message history. `max-page-size` caps abuse, and `PagedResponse` avoids serializing Spring's `Page` (unstable JSON shape).

## Composite key: @EmbeddedId and @MapsId
`room_members` has no surrogate id; its identity is `(room_id, user_id)`. `RoomMemberId` is an `@Embeddable` record (must be `Serializable`, with equals/hashCode, which records give for free) used as `@EmbeddedId`. The two `@ManyToOne` associations use `@MapsId("roomId")` / `@MapsId("userId")`: the FK column *is* the id column, so Hibernate fills the id from the association instead of mapping the same column twice.

## ON CONFLICT DO NOTHING idempotency
"Check then insert" is racy: two requests both see "not a member" and one hits a unique violation (which also aborts the Postgres transaction). `INSERT ... ON CONFLICT DO NOTHING` does it atomically in the DB and returns the affected row count: 1 = newly joined, 0 = already a member. No exception, so join is idempotent even under concurrency. Same idea for leave: `DELETE` returns 0 or 1 and both map to 204.

## JPQL DTO projection vs entity graph
`@EntityGraph` (rooms) still loads full entities, just avoiding N+1 by joining. For the members list we only need 3 values, so `select new MemberResponse(u.id, u.username, m.joinedAt) ...` reads exactly those columns (verified in the SQL log: `select u.id, u.username, rm.joined_at from room_members rm join users u ...`) with no entities to hydrate or lazy-load. Use projections for read-only views, entity graphs when you need managed entities.

## Catch-and-translate vs catch-and-continue in transactions
Once a statement fails in PostgreSQL, the whole transaction is aborted ("commands ignored until end of transaction block"), and Spring marks it rollback-only. Catching the exception and *translating* it (DuplicateRoomException) is safe: we stop and roll back. Catching it and *continuing* to do more work on the same transaction is not. That is why `RoomService.create` can now be `@Transactional` (room + creator membership atomically) while still mapping the duplicate-name violation; the failed flush happens inside the try, and nothing else is attempted after it.

## ExecutorService + CountDownLatch
To test races, N threads must start at the same instant, not as they are submitted. Each task counts down a `ready` latch then blocks on a `start` latch; the test thread waits for `ready`, then releases `start` once. `Future.get()` rethrows any task exception, so "no exceptions" is asserted for free. Then assert the DB end state (exactly one row), not just the responses.

## WebSocket upgrade
A WebSocket starts as a normal HTTP GET with `Upgrade: websocket`; the server answers 101 and the same TCP connection then carries frames both ways. Because it begins as HTTP, it passes through the servlet filter chain once (we `permitAll` `/ws` and rely on the Origin check there); after the upgrade, Spring Security no longer sees anything.

## STOMP frames
STOMP is a tiny text protocol on top of the socket: `CONNECT`, `SUBSCRIBE`, `SEND`, `MESSAGE`, `ERROR`, `DISCONNECT`, each a command line, headers, blank line, body. It gives a bare WebSocket the missing pub/sub vocabulary (destinations, subscriptions).

## /app vs /topic
`/app/**` destinations are routed to our `@MessageMapping` methods (client -> server logic). `/topic/**` goes to the broker, which fans out to subscribers (server -> clients). Clients must never SEND to `/topic` directly, or they could forge broadcasts; the interceptor rejects it.

## Simple broker limits
`enableSimpleBroker` keeps subscriptions in memory in one JVM: no persistence, no replay for disconnected clients, no clustering. Scaling out needs a relay to RabbitMQ/ActiveMQ. Fine for learning, and history comes from the DB (M8).

## Why JWT on CONNECT
Browser WebSocket APIs cannot set an `Authorization` header on the handshake, so the token travels in the STOMP CONNECT frame instead. It is checked once; the session then carries the identity. Consequence: a token that expires mid-session does not drop the socket.

## ChannelInterceptor
Every inbound frame passes through the `clientInboundChannel`; a `ChannelInterceptor.preSend` can inspect, modify (e.g. `accessor.setUser`) or veto (throw) it. Gotcha: use `MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class)`, not `wrap`, so `setUser` mutates the real headers.

## Deny-by-default destinations
Subscriptions are matched against an allow-list regex; anything else is "Unknown destination", and a valid-looking room id still needs a membership check. Unknown rooms are reported as "not a member" so the response does not reveal which rooms exist.

## Heartbeats
STOMP heartbeats (10 s each way here) are tiny keep-alive frames so each side notices a dead connection (and proxies do not idle-timeout it). The simple broker needs a `TaskScheduler` to send them, hence the `ThreadPoolTaskScheduler` bean.

## What a rejected frame does
An exception thrown in `preSend` makes Spring send a STOMP `ERROR` frame with the exception message, and (observed in `WebSocketIntegrationTest`) the server then closes the whole WebSocket. The client sees `ERROR` followed by a connection-lost event, so it must reconnect.

## @MessageMapping and @SendTo
`@MessageMapping("/chat/{roomId}")` is the STOMP analogue of `@PostMapping`: it matches SEND frames to `/app/chat/...` (the `/app` prefix is stripped). `@SendTo("/topic/rooms/{roomId}")` publishes the return value to that topic; `{roomId}` placeholders are filled from the same destination variables. `@Valid @Payload` works with Boot's auto-configured validator (verified by the blank/too-long tests) and throws the messaging `MethodArgumentNotValidException`.

## Broadcast after commit
The service is `@Transactional`; the controller is not. The controller's return value is broadcast only after the service returned, i.e. after commit, so subscribers never see rolled-back data. Doing the broadcast inside the transaction would leak uncommitted messages.

## @TransactionalEventListener
Publishing `RoomMembershipChanged` inside the transaction and handling it with `@TransactionalEventListener(AFTER_COMMIT)` ties the side effect (a WebSocket push) to a successful commit. The listener runs after commit, so it must not rely on the transaction (no more DB writes in it). Publish only when something changed (`newlyJoined`/`wasMember`) so retries do not spam events.

## User destinations and @SendToUser
A client subscribes to `/user/queue/errors`; Spring rewrites it to a session-specific destination, and `convertAndSendToUser(name, "/queue/errors", ...)` / `@SendToUser` target it. The user name is `Principal.getName()` (our user id). `@SendToUser(broadcast = false)` sends only to the originating session, not all sessions of that user. The simple broker must be enabled for `/queue` too.

## @MessageExceptionHandler
In a `@ControllerAdvice`, it maps exceptions thrown from `@MessageMapping` methods to a reply (here a private `WsError`). The WebSocket stays open. Specific handlers win over the `Exception` catch-all, which logs and returns a generic `INTERNAL`.

## Fatal interceptor errors vs handler errors
Exceptions thrown by the `ChannelInterceptor` (bad token, forbidden SUBSCRIBE) bypass `@MessageExceptionHandler` and become a STOMP `ERROR` frame that closes the connection. Exceptions inside the controller/service are recoverable. Hence: authentication/authorization of the channel is fatal, business errors are not.

## Preserve receive/publish order
By default inbound frames are handled on a thread pool, so two frames from one session can be processed concurrently and finish out of order. `setPreserveReceiveOrder(true)` would make each session's frames be processed in sequence; `setPreservePublishOrder(true)` does the same for delivery to subscribers (enabled). **We could not enable receive order:** in Spring 7.1 it wraps the inbound channel in `OrderedMessageChannelDecorator`, whose `sendNextMessage` does `catch (Throwable)` + log, so an exception thrown from `StompAuthInterceptor.preSend` never reaches `StompSubProtocolHandler`: no ERROR frame, no close, the client just hangs (existing `WebSocketIntegrationTest` hung). Enabling it needs a different way to reject frames (e.g. send the ERROR frame explicitly). Observation: with receive order forced off, the 50-message ordering test still passed in 5/5 runs here, so that test does not reliably prove the setting is needed (races are timing dependent); the setting is a guarantee, not something the test can demonstrate.

## Identity seq
`GENERATED ALWAYS AS IDENTITY` hands out increasing numbers independent of the clock; use it as the order key. Hibernate must not write it (`insertable=false`) and reads it back with `@Generated(event = INSERT)` (RETURNING on PostgreSQL). Because the id is a client-generated UUID, the INSERT is deferred until flush, so the service uses `saveAndFlush`. Gaps are normal (rollbacks).

## The simple broker sends no RECEIPT
Subscribing with a `receipt` header never gets a RECEIPT from the in-memory broker, so tests cannot wait for it. The integration test publishes probe messages until the subscription delivers one.

## Offset vs keyset pagination
`OFFSET n` makes the database find and throw away n rows, so page 3000 is ~3000x the work of page 1, and the result shifts when rows are inserted (a new message pushes everything down one slot, so the next page repeats the last row(s) of the previous one). Keyset pagination remembers a *value* (`seq` of the oldest message seen) and asks `WHERE seq < cursor ORDER BY seq DESC LIMIT n`: the index jumps straight to the cursor, cost is constant, and inserts at the newest end cannot move it. Needs a unique, monotonic ordering key (`seq`, not `created_at`, which can tie); the trade-off is no "jump to page 17", only next/previous.

## limit + 1
To know whether an older page exists without a `COUNT(*)`, fetch `limit + 1` rows: if the extra row came back, `hasMore = true`; drop it before responding. One query, no count scan.

## Cursor stability under inserts
Page 1 = newest 50, then 5 new messages arrive, then page 2 with `before = page1.nextBefore`: the cursor refers to a fixed message, so page 2 is exactly the 50 messages just below it, contiguous, with none from page 1 and none of the new ones. With `OFFSET 50` page 2 would start 5 rows too early and repeat 5 messages from page 1. The integration test `cursorIsStableWhenNewMessagesArriveBetweenPages` pins this.

## HandlerMethodValidationException
Constraint annotations directly on `@RequestParam`/`@PathVariable` (`@Min`, `@Max`) are validated by Spring MVC itself (6.1+) and, unlike `@Valid @RequestBody` (MethodArgumentNotValidException), fail with `HandlerMethodValidationException`. Without a dedicated handler it fell through to the generic `ErrorResponse` branch with no parameter name. We map it to a 400 ProblemDetail with `errors: {param: message}`; non-numeric values fail earlier, at conversion, as `MethodArgumentTypeMismatchException` (same `errors` shape). No `@Validated` on the controller is needed (adding it would switch to AOP-based `ConstraintViolationException` instead).

## Planner and skewed data
In a throwaway experiment with one room holding all rows, Postgres ignored `idx_messages_room_seq` and used the global `seq` index, because the `room_id` filter removes nothing. Always check EXPLAIN on realistic data distribution before concluding an index is (un)used.

## Migrating data under a new constraint
Tightening a constraint (username unique ignoring case) can fail on data that already violates it, and a bare index error says nothing useful. V5 checks first (`GROUP BY lower(username) HAVING count(*) > 1`) and `RAISE EXCEPTION`s with the conflicting names, so a failed deploy tells you what to fix. Postgres DDL is transactional, so a failed V5 leaves the schema untouched. The duplicate-key mapping in `UserService` matches by constraint/index name, so it had to be renamed to `uk_users_username_lower` too.

## ResponseEntityExceptionHandler hooks vs @ExceptionHandler
Extending `ResponseEntityExceptionHandler` gives ProblemDetail handling for all of Spring MVC's own exceptions (404, 405, 415, ...). To customise one, override its protected `handleXxx` hook and return `handleExceptionInternal(...)`, rather than declaring a second `@ExceptionHandler` for the same type (that is an ambiguous-mapping error). Our own domain exceptions and the catch-all stay as `@ExceptionHandler`s, and the old "if it is an ErrorResponse, return its body" pass-through in the catch-all is no longer needed.

## Per-frame token expiry on open STOMP sessions
A JWT is only checked at CONNECT, so a socket would outlive its token forever. The interceptor stores `exp` in the STOMP session attributes at CONNECT and compares it with the injected `Clock` on every SEND and SUBSCRIBE (a missing value is rejected too: deny by default). It is a cheap in-memory comparison, no decoding per frame. Frames that are neither (heartbeats, DISCONNECT) are not checked, and an idle session is not proactively closed; the next SEND/SUBSCRIBE finds out.

## The reconnect gap and subscribe-then-fetch
A WebSocket gives no replay: anything published while a client is offline is gone from the live stream. The fix is the REST history with `?after=<lastSeq>`. Order matters: **subscribe first, then fetch.** Fetch-then-subscribe leaves a hole for messages published between the two calls; subscribe-then-fetch can only produce overlap, and overlap is harmless because every message has a unique `seq` to dedupe on. Prefer duplicates you can detect over gaps you cannot.

## Outbound interception
SUBSCRIBE is checked once, but a subscription outlives membership and token. A `ChannelInterceptor` on `clientOutboundChannel` sees each MESSAGE frame just before it is written; returning `null` drops it. It needs the session's owner and expiry, hence `StompSessionRegistry`, and a fast membership answer per frame, hence `RoomMembershipCache` (a DB hit per delivered frame would not scale). Frames to the private error queue skip the membership rule so errors still reach a user who is not in the room. Match room topics by pattern and let everything else fall through: the broker may rewrite a `/user/...` destination to a session-specific one.

## ConcurrentHashMap: atomic computeIfAbsent / computeIfPresent
`if (!map.containsKey(k)) map.put(k, load(k))` on a `HashMap` is a race even if each call were safe: two threads both load, one overwrites the other, and concurrent structural changes can corrupt the table. `ConcurrentHashMap.computeIfAbsent` runs the loader atomically per key, so concurrent first lookups load once. The event side uses `computeIfPresent` only: if the room is not cached there is nothing to update, and the next lookup reads the already-committed DB state. `put`/`computeIfAbsent` on an event could create a set holding only the one user, which lookups would then treat as the complete member list. Because compute* calls on a key exclude each other, a load racing an event is either "event first, no-op, load sees committed data" or "load first, event applied to it"; add/remove are idempotent so a double-apply is harmless. Values must themselves be concurrent (`ConcurrentHashMap.newKeySet()`) as readers do not hold the key lock.

## Arrival order vs seq order
`seq` is assigned by the database, but with several senders the order in which frames are broadcast is not guaranteed to equal `seq` order (insert/commit and publish are in different threads). `setPreservePublishOrder(true)` keeps per-publish ordering, not DB-commit ordering. So the contract is: clients sort by `seq`. The multi-sender test asserts what is guaranteed (each receiver gets every message exactly once, unique seqs, identical sorted lists equal to REST history) and only *records* whether arrival matched `seq` order. In three local runs (5 senders x 20 messages, 3 receivers) arrival matched `seq` order every time; that is an observation, not a guarantee.


## Pessimistic locking: SELECT ... FOR UPDATE, lock timeouts, @Order on listeners
An identity/sequence value is handed out at insert, but visibility follows commit, so "lower seq" does not imply "committed first". To make them agree, serialize the writers on something they all touch: lock the parent row. `@Lock(LockModeType.PESSIMISTIC_WRITE)` on a repository query emits `SELECT ... FOR UPDATE`; other transactions wanting the same row wait until the holder commits or rolls back, while other rows are unaffected. The lock lives exactly as long as the transaction, so keep that transaction short and take the lock first. Without a limit a stuck holder would queue everyone forever, so add `@QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "3000"))`; on Postgres this was verified to fail after about 3 s, and Spring translates it to `PessimisticLockingFailureException` (a `CannotAcquireLockException`), which is retryable, unlike a validation error. A locking query must not use an `@EntityGraph` with an outer join: Postgres rejects `FOR UPDATE` on the nullable side. Pessimistic suits high-contention writes where retries are costly; optimistic (`@Version`) suits rare conflicts.
Listener order: several `@TransactionalEventListener`s on one event run in unspecified order unless annotated. `@Order(0)` on the membership cache and `@Order(1)` on the broadcaster guarantees the cache is updated before the LEFT event is sent, so the outbound filter already excludes the leaver.
Testing commit order: start Postgres with `-c track_commit_timestamp=on` and order rows by `pg_xact_commit_timestamp(xmin)`; compare with `seq` order.
