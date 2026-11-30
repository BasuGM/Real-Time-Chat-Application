# Architecture

Base package `com.learninglab.chat`. Single Spring Boot instance, PostgreSQL for everything durable, in-process state for live connections. Schema: [DATABASE_DESIGN.md](DATABASE_DESIGN.md). Wire formats: [API_DOCUMENTATION.md](API_DOCUMENTATION.md).

## Components

```mermaid
flowchart TB
  subgraph clients
    R[REST client]
    W[STOMP client]
  end
  R -->|/api/**, /actuator/health| SEC[Security filter chain<br/>BearerTokenAuthenticationFilter<br/>entry point / denied handler: problem+json]
  SEC --> CTRL[Controllers<br/>Auth, User, Room, Message]
  W -->|ws:///ws| HS[Handshake: Origin check only]
  HS --> IN[clientInboundChannel<br/>StompAuthInterceptor]
  IN --> MM[ChatMessageController<br/>@MessageMapping /app/chat/id<br/>@SendTo /topic/rooms/id]
  MM -.errors.-> WEH[WebSocketExceptionHandler<br/>/user/queue/errors]
  CTRL --> SVC[Services<br/>Auth, User, Room, Membership, Message, Jwt]
  MM --> SVC
  SVC --> REPO[Spring Data JPA repositories]
  REPO --> PG[(PostgreSQL<br/>Flyway V1-V5)]
  SVC -->|RoomMembershipChanged| EV{{AFTER_COMMIT listeners}}
  EV -->|"@Order(0)"| CACHE[RoomMembershipCache]
  EV -->|"@Order(1)"| BC[RoomEventBroadcaster]
  BC --> BR
  MM -->|return value| BR[Simple broker<br/>/topic, /queue]
  WEH --> BR
  BR --> OUT[clientOutboundChannel<br/>OutboundAccessInterceptor]
  OUT --> W
  IN -->|CONNECT| REG[StompSessionRegistry]
  OUT --> REG
  OUT --> CACHE
  CACHE --> REPO
```

In-memory state (per process, lost on restart): simple-broker subscriptions, `StompSessionRegistry` (sessionId to userId + token expiry), `RoomMembershipCache` (roomId to member ids).

## Packages

| Package | Responsibility | Key classes |
|---|---|---|
| `config` | Security chain, JWT beans, WebSocket/STOMP setup, 401/403 writers | `SecurityConfig`, `JwtConfig`, `JwtProperties`, `WebSocketConfig`, `StompAuthInterceptor`, `ProblemDetailAuthenticationEntryPoint`, `ProblemDetailAccessDeniedHandler`, `PasswordConfig`, `OpenApiConfig` |
| `controller` | HTTP and STOMP endpoints; thin, no logic | `AuthController`, `UserController`, `RoomController`, `MessageController`, `ChatMessageController` |
| `service` | Business rules, transactions | `UserService`, `AuthService`, `JwtService`, `RoomService`, `MembershipService`, `MessageService` |
| `repository` | Spring Data JPA, JPQL projections, native upsert, `FOR UPDATE` | `UserRepository`, `ChatRoomRepository`, `RoomMemberRepository`, `MessageRepository` |
| `entity` | JPA mappings (validated against Flyway schema) | `User`, `ChatRoom`, `RoomMember` + `RoomMemberId`, `Message` |
| `dto` | Request/response records; entities never leave the service layer | `RegisterRequest`, `RoomResponse`, `MessagePage`, `MessageRow`, `WsError`, ... |
| `event` | Domain event | `RoomMembershipChanged` |
| `exception` | Domain exceptions + central mapping | `GlobalExceptionHandler` (REST), `WebSocketExceptionHandler` (STOMP) |
| `websocket` | Live-connection state and per-frame filters | `StompSessionRegistry`, `RoomMembershipCache`, `OutboundAccessInterceptor`, `RoomEventBroadcaster` |

## Flows

**Register** `POST /api/auth/register`
1. `permitAll`; `@Valid RegisterRequest` (400 on failure).
2. `UserService.register` (deliberately not `@Transactional`): trims username, lowercases email, BCrypt-hashes, `saveAndFlush`.
3. Unique violation is mapped by constraint name (`uk_users_username_lower`, `uk_users_email`) to `DuplicateUserException` (409). Returns 201 `UserResponse`.

**Login** `POST /api/auth/login`
1. `AuthService.login` lowercases email, loads user. Unknown email: BCrypt `matches` against a dummy hash, then throws, so timing matches a wrong password.
2. Wrong credentials: `InvalidCredentialsException` (401, same message for both cases).
3. `JwtService.issue`: HS256, claims `iss`, `sub` (user id), `username`, `iat`, `exp`. Returns `{accessToken, tokenType: "Bearer", expiresIn}`.

**Authenticated REST request**
1. `BearerTokenAuthenticationFilter` (from `oauth2ResourceServer().jwt()`) decodes the bearer token: HS256 signature, `exp`/`nbf`, issuer.
2. Valid: `JwtAuthenticationToken` placed in the request's `SecurityContext` (stateless, no session). Invalid: entry point writes 401 problem+json with `WWW-Authenticate: Bearer`.
3. Controller reads `@AuthenticationPrincipal Jwt`; `sub` is the user id. The filter runs before `DispatcherServlet`, so `GlobalExceptionHandler` never sees 401/403 from the chain.

**STOMP CONNECT**
1. `GET /ws` upgrade passes the security chain (`permitAll`) and the Origin check (`app.websocket.allowed-origins`).
2. `StompAuthInterceptor.preSend` on `CONNECT`/`STOMP`: requires `Authorization: Bearer <jwt>` native header, decodes with the same `JwtDecoder`, sets the session user (`JwtAuthenticationToken`), stores `exp` in the session attributes and registers `(sessionId, userId, exp)` in `StompSessionRegistry`.
3. Failure: `MessagingException` becomes a STOMP `ERROR` frame (fatal). `SessionDisconnectEvent` removes the registry entry.

**SUBSCRIBE**
1. Frame without a user: rejected. Token expiry re-checked against the injected `Clock`.
2. Allow-list: `/user/queue/errors` (any authenticated user) or `/topic/rooms/{36-char id}[/events]`; anything else: `Unknown destination`.
3. Room topics: `MembershipService.isMember` (DB). Not a member (or unknown/malformed room): `You are not a member of this room`.

**SEND to `/app/chat/{roomId}` -> persist -> broadcast**
1. Interceptor: user present, token not expired, destination starts with `/app/` (else `Unknown destination`).
2. `ChatMessageController.send`: `@Valid` payload (`content` not blank, max 2000).
3. `MessageService.send` (`@Transactional`): `findByIdForUpdate` (`SELECT ... FOR UPDATE` on the room row, 3 s lock timeout) -> sender membership check -> load sender -> `saveAndFlush` (reads back DB-assigned `seq`) -> commit on return.
4. Return value goes through `@SendTo("/topic/rooms/{roomId}")` after the commit, to the simple broker.
5. `OutboundAccessInterceptor` checks each MESSAGE frame per recipient session (see Concurrency), then it is written to the socket.
6. Exceptions thrown in steps 2-3 go to `WebSocketExceptionHandler` and reach only the sender on `/user/queue/errors`.

**Join / leave event**
1. `MembershipService.join` runs `INSERT ... ON CONFLICT DO NOTHING`; `leave` runs a `DELETE`. Both return the affected row count.
2. Only if a row changed: publish `RoomMembershipChanged` (JOINED/LEFT).
3. After commit (`@TransactionalEventListener(AFTER_COMMIT)`): `RoomMembershipCache` (`@Order(0)`) updates, then `RoomEventBroadcaster` (`@Order(1)`) sends to `/topic/rooms/{id}/events`. A rolled-back change emits nothing. The creator's auto-join in `RoomService.create` publishes no event.

**Reconnect gap-fill** (client side recipe)
1. New socket: CONNECT, subscribe to the room topics (subscriptions are not restored).
2. `GET /api/rooms/{id}/messages?after=<last seq seen>`; repeat with `after=<nextAfter>` while `hasMore`.
3. Merge live frames and fetched pages, dedupe and sort by `seq`.

**History paging** `GET /api/rooms/{id}/messages`
1. `MessageService.history` (read-only tx): room exists (404), requester is a member (403).
2. Fetches `limit + 1` rows with a keyset predicate (`seq < before`, `seq > after`, or none for newest). The extra row only proves `hasMore` and is dropped.
3. Before mode: rows come back `seq DESC`, reversed to ascending; `nextBefore` = oldest seq. After mode: ascending already; `nextAfter` = newest seq.

## Error handling

| Channel | Mechanism | Result |
|---|---|---|
| REST, inside MVC | `GlobalExceptionHandler` extends `ResponseEntityExceptionHandler` (RFC 9457 `ProblemDetail`); Spring MVC's own exceptions (405, 415, ...) handled by the base class | `application/problem+json` |
| REST, in the filter chain | `ProblemDetailAuthenticationEntryPoint` (401, adds `WWW-Authenticate`), `ProblemDetailAccessDeniedHandler` (403) | same shape, written by hand |
| STOMP, interceptor | `MessagingException` from `StompAuthInterceptor` | `ERROR` frame, **fatal**: the server closes the socket |
| STOMP, handler | `@MessageExceptionHandler` in `WebSocketExceptionHandler`, `@SendToUser(broadcast = false)` | `WsError{type, detail}` on `/user/queue/errors`, **non-fatal** |

| Error | REST | WebSocket |
|---|---|---|
| Validation (body, params, malformed JSON, `before`+`after`) | 400 | `VALIDATION` (payload only) |
| Bad/missing/expired token | 401 `Invalid or expired token` / `Authentication required` | fatal `ERROR` frame |
| Wrong email/password (`InvalidCredentialsException`) | 401 | n/a |
| Not a room member (`NotRoomMemberException`) | 403 | SEND: `FORBIDDEN`; SUBSCRIBE: fatal `ERROR` |
| Access denied (no roles exist; handler is wired for future use) | 403 | n/a |
| `RoomNotFoundException` | 404 | SEND: `NOT_FOUND`; SUBSCRIBE: reported as not a member (fatal) |
| `UserNotFoundException` | 404 | SEND: `INTERNAL` (no dedicated handler) |
| Unknown path (`NoResourceFoundException`) | 404 | n/a |
| `DuplicateUserException`, `DuplicateRoomException` | 409 | n/a |
| Room lock wait timeout (`PessimisticLockingFailureException`) | n/a (REST does not lock) | `BUSY` (retryable) |
| Anything else | 500 `An unexpected error occurred` (logged) | `INTERNAL` (logged) |
| Unknown destination, SEND outside `/app/` | n/a | fatal `ERROR` frame |

## Concurrency and ordering

- **Idempotent membership**: `INSERT ... ON CONFLICT DO NOTHING` never raises a unique violation (which would abort the Postgres transaction); the row count says whether anything changed. Leave is a `DELETE` with the same logic.
- **`seq` and per-room lock**: `messages.seq` is an identity value assigned at INSERT, visible at COMMIT. Without coordination, seq 10 could commit after seq 11 and a reader's `?after=11` cursor would skip 10 forever. `MessageService.send` therefore takes `FOR UPDATE` on the room row first: same-room senders queue until the holder commits, so seq order equals commit order. Different rooms lock different rows and run in parallel. Cost: one short transaction at a time per room. The 3 s lock timeout surfaces as `BUSY`.
- **Publish order, not receive order**: `setPreservePublishOrder(true)` keeps broker delivery in publish order. `setPreserveReceiveOrder(false)` because in Spring 7.1 its channel decorator swallows exceptions thrown by `StompAuthInterceptor`, so rejections would no longer produce an `ERROR` frame. Consequence: inbound frames are handled on a thread pool, and the broadcast happens after commit on whichever thread finished; frames can reach a client slightly out of `seq` order. **Clients sort and dedupe by `seq`.**
- **Caches**: `StompSessionRegistry` and `RoomMembershipCache` are `ConcurrentHashMap`s read on every outbound frame. The membership cache loads a room's set lazily with `computeIfAbsent` (atomic per key) into a concurrent set, and committed events apply with `computeIfPresent` only. If the room is not cached the event is a no-op and the next lookup reads committed DB state, so a partial set can never be mistaken for the full member list. `@Order(0)` on the cache listener guarantees the leaver is out of the cache before the `LEFT` event is broadcast.
- **Outbound re-check**: SUBSCRIBE is checked once, but subscriptions outlive membership and token. `OutboundAccessInterceptor` drops (returns null, connection stays open) any MESSAGE frame for an unknown or token-expired session, and room-topic frames for users no longer in the room. Frames to `/user/queue/errors` need only a live session.

## Deployment

- **Image** (`Dockerfile`, 3 stages): `eclipse-temurin:21-jdk` builds (`dependency:go-offline` cached before `COPY src`, `package -DskipTests`); a second JDK stage runs `java -Djarmode=tools -jar app.jar extract --layers --launcher`; the `eclipse-temurin:21-jre` runtime copies the four layers separately (dependencies, spring-boot-loader, snapshot-dependencies, application), runs as non-root user `app`, `JAVA_TOOL_OPTIONS=-XX:MaxRAMPercentage=75`, entry point `JarLauncher`, `EXPOSE 8080`.
- **Compose**: `postgres` (`postgres:16`, health check `pg_isready`, volume `chat-pgdata`, port 5432) and `app` (`depends_on: postgres: service_healthy`; `JWT_SECRET` mandatory; port `${APP_PORT:-8080}:8080`; health check `GET /actuator/health` via bash `/dev/tcp`, since the JRE image has no curl; `start_period: 40s`). Flyway migrates on startup.
- **Health and shutdown**: Actuator exposes `health` only, no details, public. `server.shutdown: graceful`, `spring.lifecycle.timeout-per-shutdown-phase: 20s`. Open WebSockets end at shutdown; clients reconnect and gap-fill.
- **Not handled by the app**: TLS (terminate at a proxy that allows WebSocket upgrade), CORS for browser REST clients, secret management beyond env vars. Swagger UI and `/v3/api-docs` are public; disable for a public deployment.

## Known limitations and next steps

| Limitation | Fix |
|---|---|
| Single instance: simple broker, session registry and membership cache are in-process | STOMP broker relay (`enableStompBrokerRelay`, RabbitMQ/ActiveMQ); shared membership cache (Redis) or pub/sub invalidation; REST is already stateless |
| Unbounded caches: `RoomMembershipCache` never evicts | Size/TTL-bounded cache (e.g. Caffeine) with the same event-driven updates |
| No refresh tokens or revocation: a token is valid until `exp`; open STOMP sessions are cut off at expiry, not at logout | Short access token + rotating refresh token; a denylist (or session-version claim) for immediate logout |
| Residual leave race: a frame already past `OutboundAccessInterceptor` when a leave commits can still be written | Accept (bounded to in-flight frames) or move the check into the broker delivery path |
| Broadcast arrival order can differ from `seq` order | Clients sort by `seq`; server-side fix needs `preserveReceiveOrder` plus a rejection path that does not rely on interceptor exceptions (e.g. send the `ERROR` frame explicitly) |
| No rate limiting: a member can flood a room | Per-user token bucket on SEND (in the interceptor) and on auth endpoints |
| Per-room sends serialize on the room row | Acceptable at this scale; alternatives are a per-room counter or a gap-tolerant reader |
| Out of scope: message edit/delete, read receipts, typing, presence, private rooms, attachments | See [PROJECT_OVERVIEW.md](PROJECT_OVERVIEW.md) |
