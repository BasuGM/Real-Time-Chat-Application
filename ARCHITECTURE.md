# Architecture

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
