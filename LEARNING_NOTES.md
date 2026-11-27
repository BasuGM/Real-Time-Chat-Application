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
