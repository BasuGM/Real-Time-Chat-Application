# Architecture

## Overview (final)

```
 REST client                                              STOMP client (browser / node)
     | HTTPS/HTTP  /api/**, /actuator/health                   | ws://host/ws  (handshake: Origin check only)
     v                                                         v
+-------------------------------+              +-----------------------------------------------+
| Spring Security filter chain  |              | clientInboundChannel                          |
|  JWT bearer filter -> 401/403 |              |  StompAuthInterceptor (preSend)               |
|  (problem+json)               |              |   CONNECT: decode JWT -> StompSessionRegistry |
+---------------+---------------+              |   SUBSCRIBE: token expiry + DB membership     |
                v                              |   SEND: /app/** only, token expiry            |
        DispatcherServlet                      +----------------------+------------------------+
                v                                                     v
 Controllers (Auth, User, Room, Message)         ChatMessageController (@MessageMapping /app/chat/{id})
                v                                                     v
 Services: Auth, User, Room, Membership, Message  (@Transactional)  <-+   WebSocketExceptionHandler
                v                         |                                -> /user/queue/errors
 Repositories (Spring Data JPA)           | AFTER_COMMIT: RoomMembershipChanged
                v                         v                                       |
          PostgreSQL (Flyway V1-V5)   RoomEventBroadcaster ---------> simple broker (/topic, /queue)
                                          RoomMembershipCache <- events                |
                                          (ConcurrentHashMap)                          v
                                                                      clientOutboundChannel
                                                         OutboundAccessInterceptor (per MESSAGE frame):
                                                          drops frames for unknown/expired sessions and for
                                                          users who are no longer room members
                                                                                       v
                                                                          subscribed STOMP sessions
```

In-memory state (per process): simple broker subscriptions, `StompSessionRegistry` (session -> user, token expiry), `RoomMembershipCache` (room -> member ids). Everything durable is in Postgres.

## Request paths

**REST** (`/api/**`)

```
HTTP request -> Spring Security filter chain (BearerTokenAuthenticationFilter validates the JWT,
                401/403 as problem+json) -> DispatcherServlet -> Controller -> Service -> Repository -> Postgres
```
Auth happens **per request**, in the servlet filter chain, using the `Authorization` header.

**WebSocket / STOMP** (`/ws`)

```
HTTP Upgrade GET /ws -> Security chain (permitAll, only the Origin check applies) -> WebSocket established
STOMP frame (text over the socket) -> clientInboundChannel
   -> StompAuthInterceptor.preSend   <- auth + authorization happen here, per frame
   -> SimpAnnotationMethodMessageHandler (/app/chat/{roomId} -> ChatMessageController)
   -> SimpleBroker (/topic/**, /queue/**) -> clientOutboundChannel -> subscribed sessions
```
Auth happens **once on CONNECT** (JWT decoded with the same `JwtDecoder` as REST; the resulting `JwtAuthenticationToken` is stored as the session user, `getName()` = user id). Every later frame is authorized against that stored user: SUBSCRIBE requires room membership (`MembershipService.isMember`), SEND is limited to `/app/**`, and any frame with no user is rejected. The Spring Security filter chain never sees STOMP frames, so there is no `spring-security-messaging`.

**Send flow (M7)**

```
SEND /app/chat/{roomId} -> interceptor (auth, /app/ only)
  -> ChatMessageController.send (@Valid payload)
  -> MessageService.send  [@Transactional: room exists, sender is member, saveAndFlush, map to DTO] -> COMMIT
  -> return value + @SendTo -> /topic/rooms/{roomId} -> all subscribers
  on exception -> WebSocketExceptionHandler -> @SendToUser /user/queue/errors (sender session only, socket stays open)
```
The broadcast happens after the service method returns, i.e. after commit, so nobody sees a rolled-back message. `setPreservePublishOrder(true)` keeps broker delivery in publish order. `setPreserveReceiveOrder` is deliberately left `false`: with `true`, Spring 7.1 swallows exceptions thrown by `StompAuthInterceptor`, so rejections would no longer produce a fatal ERROR frame (see LEARNING_NOTES).

**Join/leave event flow (AFTER_COMMIT)**

```
REST join/leave -> MembershipService [@Transactional] -> publishEvent(RoomMembershipChanged) only if the row really changed
  -> COMMIT -> RoomEventBroadcaster (@TransactionalEventListener AFTER_COMMIT) -> /topic/rooms/{roomId}/events
```
If the transaction rolls back the listener never runs, so no phantom events. The creator's auto-join in `RoomService.create` publishes nothing.

## Components
- `config/WebSocketConfig`: endpoint `/ws`, simple in-memory broker on `/topic` and `/queue` (heartbeats 10 s), user destination prefix `/user`, preserve publish order, application prefix `/app`, registers the interceptor.
- `config/StompAuthInterceptor`: the deny-by-default gate described above.
- Simple broker is in-process: single node only, no persistence or replay (fine until M9).
- `controller/ChatMessageController`, `service/MessageService`, `exception/WebSocketExceptionHandler` (`@ControllerAdvice` for STOMP), `websocket/RoomEventBroadcaster`, `event/RoomMembershipChanged`: M7 messaging.
- `websocket/StompSessionRegistry`: `ConcurrentHashMap<sessionId, (userId, expiresAt)>`, filled by `StompAuthInterceptor` on an accepted CONNECT (it already holds the decoded JWT, and the entry exists before CONNECTED reaches the client), emptied on `SessionDisconnectEvent`.
- `websocket/RoomMembershipCache`: `ConcurrentHashMap<roomId, Set<userId>>`, loaded lazily from the DB on first `isMember`, then updated by `RoomMembershipChanged` (`AFTER_COMMIT`) via `computeIfPresent` only (uncached rooms are untouched and load fresh later). New rooms have no entry until first use, so the creator's silent auto-join is picked up by the lazy load.
- `websocket/OutboundAccessInterceptor` (on `clientOutboundChannel`): for MESSAGE frames only, drops (returns null, DEBUG log) frames for an unknown or token-expired session, and `/topic/rooms/{id}[/events]` frames for a user who is not currently a member. Other destinations (`/user/queue/**`) only need a live session, so a non-member still receives their own errors. SUBSCRIBE keeps its authoritative DB membership check; this is the per-delivery re-check for subscriptions that outlive membership or token.
- **Limits:** both maps are in-process, so this is single-instance only (a second instance would need a shared broker plus cross-node cache invalidation). Caches are never evicted. A leave is visible to the outbound check right after the commit; a frame already past the interceptor may still be written.

## Deployment notes
- **Image:** multi-stage `Dockerfile` (Maven build -> `java -Djarmode=tools -jar app.jar extract --layers --launcher` -> JRE runtime, non-root `app` user). Layers are copied separately (dependencies, spring-boot-loader, snapshot-dependencies, application) so a code-only change rebuilds one small layer. Entry point is `org.springframework.boot.loader.launch.JarLauncher`. `JAVA_TOOL_OPTIONS=-XX:MaxRAMPercentage=75` sizes the heap from the container limit. Final image: about 603 MB of content (JRE base dominates).
- **Compose:** `postgres` (health check `pg_isready`, named volume `chat-pgdata`) and `app` (starts only when Postgres is healthy; health check calls `/actuator/health`; the JRE image has no curl, so it uses bash `/dev/tcp`). `JWT_SECRET` is required (`${JWT_SECRET:?...}`); everything comes from `.env` (see `.env.example`, `.env` is git-ignored). Flyway migrates the schema on startup.
- **Health and shutdown:** only `health` is exposed by Actuator, status only, no details, public. `server.shutdown=graceful` with a 20 s phase timeout lets in-flight requests finish on SIGTERM. Open WebSockets are closed at shutdown; clients reconnect and gap-fill via `?after=`.
- **Not handled by the app:** TLS (terminate at a reverse proxy/ingress; WebSocket upgrade must be allowed through), CORS for browser REST clients, secret management beyond env vars. Swagger UI and `/v3/api-docs` are enabled; disable them (`springdoc.*.enabled=false`) for a public deployment.

## Per-room send ordering
`messages.seq` is an identity column, so it is assigned at INSERT, not at COMMIT. Without coordination, sender A can insert (seq 10), sender B insert and commit (seq 11), and only then A commit. A reader that fetched `?after=` between those commits sees 11 and advances its cursor past 10, so 10 is never returned: a permanent gap-fill hole. `MessageService.send` now begins with `ChatRoomRepository.findByIdForUpdate` (`SELECT ... FOR UPDATE` on the room row, `PESSIMISTIC_WRITE`). A second sender to the same room blocks on that row until the first transaction commits, so inserts, and therefore seq values, are produced in commit order and a reader can never observe a higher seq committed before a lower one. Different rooms lock different rows and run in parallel. The wait is capped by `jakarta.persistence.lock.timeout=3000`; a timeout surfaces as `PessimisticLockingFailureException`, which `WebSocketExceptionHandler` sends to the sender as a private `BUSY` error. The lock query has no entity graph (Postgres rejects FOR UPDATE on the nullable side of an outer join). Cost: sends to one room are serialized for the length of one short transaction.

## Known limitations and next steps
- **Single instance.** The simple broker, session registry and membership cache are in-process. Next step: STOMP broker relay (RabbitMQ/ActiveMQ) via `enableStompBrokerRelay`, plus a shared membership cache (Redis) or pub/sub invalidation. The REST side is already stateless.
- **No refresh tokens / revocation.** A token is valid until `exp` (default 1 h). Next: short-lived access token + rotating refresh token, and a revocation list if immediate logout is needed. Open STOMP sessions are cut off at expiry but not on logout.
- **Unbounded caches.** `RoomMembershipCache` is never evicted and holds every cached room's member set. Next: size/TTL-bounded cache (e.g. Caffeine) with the same event-driven updates.
- **No rate limiting.** A member can flood a room. Next: per-user token bucket on SEND (in the interceptor) and on auth endpoints.
- **Broadcast order.** Commit order now equals `seq` order per room (see "Per-room send ordering"), but the broadcast still happens after commit on other threads, so frames can reach a client slightly out of `seq` order; clients sort by `seq`. `setPreserveReceiveOrder(true)` would make inbound handling ordered but, on Spring 7.1, swallows interceptor exceptions (see LEARNING_NOTES), so it needs the rejection path reworked first.
- **Leave race.** A frame already past `OutboundAccessInterceptor` when a leave commits can still be written. The `LEFT` event itself is ordered safely: the cache listener runs at `@Order(0)` and the broadcaster at `@Order(1)`, so the leaver is already out of the cache when `LEFT` is filtered.
- **Out of scope so far:** message edit/delete, read receipts, typing indicators, presence, private rooms/invites, file attachments.
