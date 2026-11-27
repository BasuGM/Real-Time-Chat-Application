# API

Base URL `http://localhost:8080`. JSON everywhere. Interactive docs: `/swagger-ui/index.html`.

| Method | Path | Auth | Success |
|---|---|---|---|
| POST | `/api/auth/register` | none | 201 `{id, username, email, createdAt}` |
| POST | `/api/auth/login` | none | 200 `{accessToken, tokenType: "Bearer", expiresIn}` |
| GET | `/api/users/me` | Bearer JWT | 200 `{id, username, email, createdAt}` |
| POST | `/api/rooms` | Bearer JWT | 201 `RoomResponse` + `Location: /api/rooms/{id}` |
| GET | `/api/rooms` | Bearer JWT | 200 `PagedResponse<RoomResponse>` |
| GET | `/api/rooms/{id}` | Bearer JWT | 200 `RoomResponse` |
| POST | `/api/rooms/{id}/join` | Bearer JWT | 204 (no body) |
| DELETE | `/api/rooms/{id}/members/me` | Bearer JWT | 204 (no body) |
| GET | `/api/rooms/{id}/members` | Bearer JWT (room member) | 200 `[MemberResponse]` |

Register body: `{"username","email","password"}`. Login body: `{"email","password"}`.
Send the token as `Authorization: Bearer <accessToken>`.

## Rooms
Create body: `{"name"}` (trimmed, 3-50 chars). Names are unique case-insensitively.
`RoomResponse`: `{id, name, createdBy: {id, username}, createdAt}`.

`GET /api/rooms` paging params: `page` (0-based, default 0), `size` (default 20, capped at 100), `sort` (default `createdAt,desc` then `id,desc`, so pagination is stable when timestamps tie).
Response: `{content: [RoomResponse], page, size, totalElements, totalPages}`.

## Room membership
The creator of a room is automatically a member. `MemberResponse`: `{userId, username, joinedAt}`.

- `POST /api/rooms/{id}/join`: idempotent. Joining a room you are already in is still 204 (one row, no error), including under concurrent requests.
- `DELETE /api/rooms/{id}/members/me`: idempotent. Leaving a room you are not in is still 204.
- `GET /api/rooms/{id}/members`: members ordered by `joinedAt` ascending (ties by user id). Only members may list; a non-member gets 403 `You are not a member of this room`.
- All three return 404 `Room not found` for an unknown room.

## WebSocket (STOMP)

- **Endpoint:** `ws://localhost:8080/ws` (plain WebSocket, no SockJS). The handshake itself is unauthenticated; the origin must match `app.websocket.allowed-origins` (env `WS_ALLOWED_ORIGINS`, dev default `http://localhost:*`).
- **Authenticate on the STOMP `CONNECT` frame** with the native header `Authorization: Bearer <accessToken>` (the token from `/api/auth/login`). Browsers cannot set headers on the WebSocket handshake, which is why the token goes in the STOMP frame.
- **Allowed destinations** (everything else is rejected):

| Frame | Destination | Rule |
|---|---|---|
| SUBSCRIBE | `/topic/rooms/{roomId}` | caller must be a member of the room |
| SUBSCRIBE | `/topic/rooms/{roomId}/events` | caller must be a member of the room |
| SEND | `/app/**` | allowed through (no handlers exist until M7) |
| SEND | anything else, e.g. `/topic/...` | rejected: clients cannot publish to topics directly |

- **Errors:** a rejected frame gets a STOMP `ERROR` frame whose `message` header is one of `Authentication required`, `Invalid or expired token`, `Unknown destination`, `You are not a member of this room`; the server then **closes the WebSocket**, so reconnect (with a fresh `CONNECT`) to continue. A non-existent room counts as "not a member". The token is validated only at CONNECT; membership is checked at SUBSCRIBE time only (leaving a room does not drop an existing subscription yet).
- Heartbeats: 10 s in both directions.

```js
import { Client } from '@stomp/stompjs';

const client = new Client({
  brokerURL: 'ws://localhost:8080/ws',
  connectHeaders: { Authorization: `Bearer ${accessToken}` },
  heartbeatIncoming: 10000,
  heartbeatOutgoing: 10000,
  onConnect: () => {
    client.subscribe(`/topic/rooms/${roomId}`, (frame) => console.log(JSON.parse(frame.body)));
  },
  onStompError: (frame) => console.error('rejected:', frame.headers['message']),
});
client.activate();
```

## Errors

All errors are RFC 9457 `application/problem+json`: `{"status","title","detail"}` (validation errors add `errors`).

| Status | When | detail |
|---|---|---|
| 400 | validation / malformed JSON | `Validation failed` / `Malformed JSON request` |
| 401 | login failed | `Invalid email or password` |
| 401 | no token on a protected path | `Authentication required` |
| 401 | bad signature, wrong issuer, expired or malformed token | `Invalid or expired token` |
| 403 | authenticated but not allowed (no roles yet) | `Access denied` |
| 403 | listing members of a room you have not joined | `You are not a member of this room` |
| 400 | `{id}` is not a UUID | `Invalid value for parameter 'id'` |
| 404 | token valid but user no longer exists | `User not found` |
| 404 | no room with that id | `Room not found` |
| 409 | duplicate room name (case-insensitive) | `Room name already exists` |
| 409 | duplicate username / email | `Username is already taken` / `Email is already registered` |

401 responses carry `WWW-Authenticate: Bearer`; a rejected token adds `error="invalid_token"`.
Note: a malformed `Authorization: Bearer ...` header is rejected with 401 even on public endpoints such as login.
