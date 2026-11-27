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
   -> SimpAnnotationMethodMessageHandler (/app/** @MessageMapping; none until M7)
   -> SimpleBroker (/topic/**) -> clientOutboundChannel -> subscribed sessions
```
Auth happens **once on CONNECT** (JWT decoded with the same `JwtDecoder` as REST; the resulting `JwtAuthenticationToken` is stored as the session user, `getName()` = user id). Every later frame is authorized against that stored user: SUBSCRIBE requires room membership (`MembershipService.isMember`), SEND is limited to `/app/**`, and any frame with no user is rejected. The Spring Security filter chain never sees STOMP frames, so there is no `spring-security-messaging`.

## Components
- `config/WebSocketConfig`: endpoint `/ws`, simple in-memory broker on `/topic` (heartbeats 10 s), application prefix `/app`, registers the interceptor.
- `config/StompAuthInterceptor`: the deny-by-default gate described above.
- Simple broker is in-process: single node only, no persistence or replay (fine until M9).
