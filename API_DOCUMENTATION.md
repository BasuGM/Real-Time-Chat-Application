# API

Interactive docs: `/swagger-ui/index.html`. Architecture and flows: [ARCHITECTURE.md](ARCHITECTURE.md).

## Conventions

- **Base URL** `http://localhost:8080`, JSON everywhere, timestamps ISO-8601 UTC, ids UUIDs.
- **Auth**: `Authorization: Bearer <accessToken>` (token from login). Public: register, login, `/actuator/health`, Swagger/OpenAPI, `/ws` handshake. A malformed `Bearer` header is rejected with 401 even on public endpoints.
- **Errors**: RFC 9457 `application/problem+json`. Spring may add `type`/`instance`; validation errors add `errors` (field or parameter to message).

```json
{"title":"Bad Request","status":400,"detail":"Validation failed",
 "errors":{"email":"must be a well-formed email address"}}
```

- **Pagination**: rooms use offset paging (`page`, `size`, `sort`) with a `PagedResponse`; messages use keyset cursors on `seq` (`before`, `after`, `limit`) with a `MessagePage`.

## REST endpoints

| Method | Path | Auth | Success |
|---|---|---|---|
| POST | `/api/auth/register` | none | 201 `UserResponse` |
| POST | `/api/auth/login` | none | 200 `TokenResponse` |
| GET | `/api/users/me` | Bearer | 200 `UserResponse` |
| POST | `/api/rooms` | Bearer | 201 `RoomResponse` + `Location: /api/rooms/{id}` |
| GET | `/api/rooms` | Bearer | 200 `PagedResponse<RoomResponse>` |
| GET | `/api/rooms/{id}` | Bearer | 200 `RoomResponse` |
| POST | `/api/rooms/{id}/join` | Bearer | 204 |
| DELETE | `/api/rooms/{id}/members/me` | Bearer | 204 |
| GET | `/api/rooms/{id}/members` | Bearer, room member | 200 `[MemberResponse]` |
| GET | `/api/rooms/{id}/messages` | Bearer, room member | 200 `MessagePage` |
| GET | `/actuator/health` | none | 200 `{"status":"UP", ...}` (status only, no `components`) |

### POST /api/auth/register

| Field | Rules |
|---|---|
| `username` | required, 3-30 chars, `[A-Za-z0-9_]+`; unique case-insensitively (`Alice_1` blocks `alice_1`), casing kept |
| `email` | required, valid email, max 254; stored lowercased |
| `password` | required, 8-72 chars |

201:
```json
{"id":"06f4068b-3c02-47b4-8dcf-aa66bdf29526","username":"bob","email":"bob@example.com","createdAt":"2026-11-27T18:17:02.307619Z"}
```
Errors: 400 `Validation failed` / `Malformed JSON request`; 409 `Username is already taken` / `Email is already registered`.

### POST /api/auth/login

Body `{"email","password"}` (both required, email well-formed). 200:
```json
{"accessToken":"eyJhbGciOi...","tokenType":"Bearer","expiresIn":3600}
```
`expiresIn` is the token TTL in seconds (default 1 h). Errors: 400 validation; 401 `Invalid email or password` (same for unknown email and wrong password).

### GET /api/users/me

200 `UserResponse` `{id, username, email, createdAt}`. Errors: 401; 404 `User not found` (valid token, user deleted).

### POST /api/rooms

Body `{"name"}`: required, trimmed, 3-50 chars, unique case-insensitively. The creator becomes a member (no event is broadcast). 201:
```json
{"id":"2edeb267-386c-4abf-9726-16f197f5b901","name":"general","createdBy":{"id":"06f4068b-3c02-47b4-8dcf-aa66bdf29526","username":"bob"},"createdAt":"2026-11-27T18:17:00Z"}
```
Errors: 400 validation; 401; 409 `Room name already exists`.

### GET /api/rooms

Params: `page` (0-based, default 0), `size` (default 20, max 100), `sort` (default `createdAt,desc` then `id,desc`). 200:
```json
{"content":[{"id":"...","name":"general","createdBy":{"id":"...","username":"bob"},"createdAt":"..."}],"page":0,"size":20,"totalElements":1,"totalPages":1}
```
`size` above 100 is capped (`spring.data.web.pageable.max-page-size`). Errors: 401.

### GET /api/rooms/{id}

200 `RoomResponse`. Errors: 400 `Invalid value for parameter 'id'` (not a UUID); 401; 404 `Room not found`.

### POST /api/rooms/{id}/join and DELETE /api/rooms/{id}/members/me

Both idempotent, 204 with no body, including repeat calls and concurrent requests. A real change broadcasts a `JOINED`/`LEFT` event; a repeat does not. Errors: 400 bad UUID; 401; 404 `Room not found`.

### GET /api/rooms/{id}/members

200 `[{"userId","username","joinedAt"}]`, ordered by `joinedAt` then user id. Errors: 401; 403 `You are not a member of this room`; 404 `Room not found`.

### GET /api/rooms/{roomId}/messages

| Param | Default | Rules |
|---|---|---|
| `before` | absent = newest | integer >= 1; messages with `seq` strictly lower |
| `after` | absent | integer >= 0; messages with `seq` strictly higher, oldest first. Cannot be combined with `before` (400 `'before' and 'after' cannot be combined`) |
| `limit` | 50 | integer 1-100 |

200 `MessagePage`:
```json
{"messages":[{"id":"86b1e946-429c-4f97-96cf-829e4fd9c6d8","seq":41,"roomId":"2edeb267-386c-4abf-9726-16f197f5b901",
  "sender":{"id":"06f4068b-3c02-47b4-8dcf-aa66bdf29526","username":"bob"},"content":"hello","createdAt":"2026-11-27T18:17:02.307619Z"}],
 "nextBefore":41,"nextAfter":null,"hasMore":true}
```

- `messages` are always ascending by `seq`; `ChatMessageResponse` is identical to the STOMP broadcast payload.
- Before mode (default): `nextBefore` = oldest `seq` in the page, `nextAfter` is null, `hasMore` = older messages exist.
- After mode: `nextAfter` = newest `seq` in the page, `nextBefore` is null, `hasMore` = newer messages exist. An empty page means caught up: keep your old cursor.
- Empty page: both cursors null.

Scroll up: call without `before`, then repeat with `before=<nextBefore>` while `hasMore`. Pages are anchored to a message, so live messages never shift the cursor.

Errors: 400 `Validation failed` with `errors.limit|before|after` (out of range), `Invalid value for parameter '<name>'` (not a number), or the combined-params message; 401; 403 `You are not a member of this room`; 404 `Room not found` (checked before membership).

### Other errors

| Status | When |
|---|---|
| 401 | No token (`Authentication required`); bad signature, wrong issuer, expired or malformed token (`Invalid or expired token`). Responses carry `WWW-Authenticate: Bearer` |
| 403 | `Access denied`: handler exists but no roles are defined, so it is not reachable today |
| 404 / 405 / 415 | Unknown path (`Resource not found`) / wrong method / wrong Content-Type (Spring's standard problem body) |
| 500 | `An unexpected error occurred` (logged server-side) |

## WebSocket (STOMP)

- **Endpoint** `ws://localhost:8080/ws` (plain WebSocket, no SockJS). The handshake is unauthenticated; the `Origin` must match `WS_ALLOWED_ORIGINS` (default `http://localhost:*`).
- **CONNECT** frame must carry `Authorization: Bearer <accessToken>` (browsers cannot set headers on the handshake, so the token goes in the STOMP frame).
- **Heartbeats** 10 s both directions.

| Direction | Destination | Who | Payload |
|---|---|---|---|
| SUBSCRIBE | `/topic/rooms/{roomId}` | room members | receives `ChatMessageResponse` |
| SUBSCRIBE | `/topic/rooms/{roomId}/events` | room members | receives `RoomEventResponse` |
| SUBSCRIBE | `/user/queue/errors` | any authenticated user | receives `WsError` (private) |
| SEND | `/app/chat/{roomId}` | room members | `{"content": "..."}` |
| SEND | other `/app/**` | authenticated | passes the interceptor, no handler exists |
| SEND | anything else (e.g. `/topic/...`) | nobody | rejected (fatal) |

Anything not listed is rejected with `Unknown destination`.

### Payloads

Send: `content` required, not blank, max 2000 chars, trimmed server-side.
```json
{"content": "hello"}
```
Broadcast to `/topic/rooms/{roomId}` (sender included, after the message is committed):
```json
{"id":"86b1e946-429c-4f97-96cf-829e4fd9c6d8","seq":1,"roomId":"2edeb267-386c-4abf-9726-16f197f5b901",
 "sender":{"id":"06f4068b-3c02-47b4-8dcf-aa66bdf29526","username":"bob"},"content":"hello","createdAt":"2026-11-27T18:17:02.307619Z"}
```
`seq` is a global, strictly increasing number from the database. **Order by `seq`, not `createdAt` and not arrival order**: with several concurrent senders, arrival order is not guaranteed to match `seq`.

Event on `/topic/rooms/{roomId}/events`, sent only when membership really changes (not for repeat joins, leaves by non-members, or the creator's auto-join):
```json
{"type":"JOINED","roomId":"319d8132-333e-47bf-92fd-1c1df08f898d","user":{"id":"0410d7e2-f55b-483e-b69e-4428fb2bb232","username":"bob"},"at":"2026-11-27T18:17:09.390430Z"}
```
`type` is `JOINED` or `LEFT`.

### Errors

**Non-fatal** (inside the message handler): delivered only to the sender's `/user/queue/errors`; the socket stays open. Subscribe to the queue *before* sending.
```json
{"type":"FORBIDDEN","detail":"You are not a member of this room"}
```

| type | When | detail |
|---|---|---|
| `VALIDATION` | blank or >2000-char content, missing body | e.g. `content: must not be blank` (several joined by `; `) |
| `FORBIDDEN` | sender not a member | `You are not a member of this room` |
| `NOT_FOUND` | room does not exist | `Room not found` |
| `BUSY` | room row lock not obtained within 3 s; retry | `Room is busy, please retry` |
| `INTERNAL` | anything unexpected (logged) | `Internal error` |

**Fatal** (rejected by the interceptor): a STOMP `ERROR` frame with a `message` header, then the server closes the WebSocket. Reconnect with a fresh CONNECT.

| `message` header | Cause |
|---|---|
| `Authentication required` | CONNECT without a Bearer header, or any frame on a session with no user |
| `Invalid or expired token` | CONNECT token fails validation |
| `Token expired, reconnect with a new token` | SEND or SUBSCRIBE after the CONNECT token's `exp` (or session has no recorded expiry) |
| `Unknown destination` | SUBSCRIBE not in the table, or SEND outside `/app/` |
| `You are not a member of this room` | SUBSCRIBE to a room you are not in; an unknown room reads the same |

### Token expiry and listeners

The token is validated at CONNECT; `exp` is re-checked on every SEND and SUBSCRIBE. An idle session is not closed proactively. For every delivered frame the server also re-checks the session: after your token expires nothing more is delivered to that session (including `/user/queue/errors`), and after you leave a room you receive nothing from its topics even if the subscription is open. Frames are dropped silently; the socket stays open until your next SEND/SUBSCRIBE. Re-joining needs no re-subscribe.

### Reconnect recipe

1. Keep the highest `seq` seen per room.
2. After reconnecting, CONNECT and **subscribe first** (subscriptions are not replayed).
3. `GET /api/rooms/{id}/messages?after=<lastSeq>`; repeat with `after=<nextAfter>` while `hasMore`.
4. Merge live and fetched messages, **dedupe by `seq`** (a message published between subscribe and fetch arrives both ways), sort by `seq`.

### Example (@stomp/stompjs)

```js
import { Client } from '@stomp/stompjs';

const client = new Client({
  brokerURL: 'ws://localhost:8080/ws',
  connectHeaders: { Authorization: `Bearer ${accessToken}` },
  heartbeatIncoming: 10000,
  heartbeatOutgoing: 10000,
  onConnect: () => {
    client.subscribe('/user/queue/errors', (f) => console.warn('send failed:', JSON.parse(f.body)));
    client.subscribe(`/topic/rooms/${roomId}`, (f) => console.log('message:', JSON.parse(f.body)));
    client.subscribe(`/topic/rooms/${roomId}/events`, (f) => console.log('event:', JSON.parse(f.body)));
    client.publish({ destination: `/app/chat/${roomId}`, body: JSON.stringify({ content: 'hello' }) });
  },
  onStompError: (frame) => console.error('rejected (fatal):', frame.headers['message']),
});
client.activate();
```
