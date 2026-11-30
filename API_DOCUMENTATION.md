# API

Base URL `http://localhost:8080`. JSON everywhere. Interactive docs: `/swagger-ui/index.html`.

| Method | Path | Auth | Success |
|---|---|---|---|
| POST | `/api/auth/register` | none | 201 `{id, username, email, createdAt}` |
| POST | `/api/auth/login` | none | 200 `{accessToken, tokenType: "Bearer", expiresIn}` |
| GET | `/actuator/health` | none | 200 `{"groups":["liveness","readiness"],"status":"UP"}` (status only, no details) |
| GET | `/api/users/me` | Bearer JWT | 200 `{id, username, email, createdAt}` |
| POST | `/api/rooms` | Bearer JWT | 201 `RoomResponse` + `Location: /api/rooms/{id}` |
| GET | `/api/rooms` | Bearer JWT | 200 `PagedResponse<RoomResponse>` |
| GET | `/api/rooms/{id}` | Bearer JWT | 200 `RoomResponse` |
| POST | `/api/rooms/{id}/join` | Bearer JWT | 204 (no body) |
| DELETE | `/api/rooms/{id}/members/me` | Bearer JWT | 204 (no body) |
| GET | `/api/rooms/{id}/members` | Bearer JWT (room member) | 200 `[MemberResponse]` |

Register body: `{"username","email","password"}`. Usernames are unique case-insensitively (`Alice_1` blocks `alice_1`) but keep the casing they were registered with. Login body: `{"email","password"}`.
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

## Message history
`GET /api/rooms/{roomId}/messages?before={seq}&limit={n}` or `?after={seq}&limit={n}`. Members only (Bearer token required).

| Param | Default | Rules |
|---|---|---|
| `before` | absent = start from the newest message | optional, integer >= 1; returns messages with `seq` strictly lower |
| `after` | absent | optional, integer >= 0; returns messages with `seq` strictly higher, **oldest first**, for catching up after a disconnect. Cannot be combined with `before` (400 `'before' and 'after' cannot be combined`) |
| `limit` | 50 | integer 1-100 |

Response `MessagePage`: `{messages: [ChatMessageResponse], nextBefore, nextAfter, hasMore}`.
- `messages` are **oldest first** within the page, so a client can render them as-is. `ChatMessageResponse` is the same shape as the STOMP broadcast: `{id, seq, roomId, sender: {id, username}, content, createdAt}`.
- `nextBefore` is the `seq` of the oldest message in this page (`null` when the page is empty). Pass it as `before` to get the next older page.
- `nextAfter` is the `seq` of the newest message in an `after`-mode page; `null` in default/before mode and for an empty page. Likewise `nextBefore` is `null` in `after` mode. An empty `after` page means "caught up": keep your old cursor.
- `hasMore` is `true` when older messages exist beyond this page (default/before mode) or newer ones exist (`after` mode).

**Scrolling up:** call without `before` for the latest page; prepend it to the view. While `hasMore`, call again with `before=<nextBefore of the last page>` and prepend the result. Stop when `hasMore` is `false`. Live messages arriving over STOMP carry their own `seq`, so they never disturb the cursor: pages are anchored to a message, not to a position.

**Reconnect recipe (gap-fill):** remember the highest `seq` you have seen per room. After reconnecting: (1) re-`CONNECT` and **subscribe first**, so nothing published from now on is missed; (2) `GET ...?after=<lastSeq>` and repeat with `after=<nextAfter>` while `hasMore`; (3) merge live frames and fetched pages **deduplicating by `seq`** (a message published between subscribe and fetch arrives both ways). **Sort by `seq`**: arrival order over STOMP is not a contract, `seq` is. Subscriptions are **not** replayed by the server: re-subscribe after every reconnect.

**Listeners are cut off:** each frame the server delivers is re-checked. After you leave a room (`DELETE /members/me`) you receive nothing more from its topics even if the subscription is still open (no resubscribe needed after re-joining), and once your token has expired the server delivers nothing to that session at all (including `/user/queue/errors`). Frames are silently dropped; the socket is not closed until your next SEND/SUBSCRIBE.

Errors: 400 `Validation failed` with `errors.limit` / `errors.before` / `errors.after` for out-of-range values, or `Invalid value for parameter 'before'` (+ `errors`) when not a number; 401 no/invalid token; 403 `You are not a member of this room`; 404 `Room not found`.

## WebSocket (STOMP)

- **Endpoint:** `ws://localhost:8080/ws` (plain WebSocket, no SockJS). The handshake itself is unauthenticated; the origin must match `app.websocket.allowed-origins` (env `WS_ALLOWED_ORIGINS`, dev default `http://localhost:*`).
- **Authenticate on the STOMP `CONNECT` frame** with the native header `Authorization: Bearer <accessToken>` (the token from `/api/auth/login`). Browsers cannot set headers on the WebSocket handshake, which is why the token goes in the STOMP frame.
- **Allowed destinations** (everything else is rejected):

| Frame | Destination | Rule |
|---|---|---|
| SUBSCRIBE | `/topic/rooms/{roomId}` | caller must be a member of the room |
| SUBSCRIBE | `/topic/rooms/{roomId}/events` | caller must be a member of the room |
| SUBSCRIBE | `/user/queue/errors` | any authenticated user (private error queue, no membership check) |
| SEND | `/app/chat/{roomId}` | send a message (see below) |
| SEND | other `/app/**` | passes the interceptor, but no handler exists |
| SEND | anything else, e.g. `/topic/...` | rejected: clients cannot publish to topics directly |

- **Interceptor errors (fatal):** a rejected frame gets a STOMP `ERROR` frame whose `message` header is one of `Authentication required`, `Invalid or expired token`, `Token expired, reconnect with a new token`, `Unknown destination`, `You are not a member of this room`; the server then **closes the WebSocket**, so reconnect (with a fresh `CONNECT`) to continue. A non-existent room counts as "not a member". The token is validated at CONNECT and its expiry is re-checked on every SEND and SUBSCRIBE: once it has expired the next such frame gets the `Token expired...` ERROR and the socket closes, so the client must log in again and reconnect; membership is checked at SUBSCRIBE time and again on every outbound frame (see "Listeners are cut off" above).
- Heartbeats: 10 s in both directions.

### Sending and receiving messages (M7)

Send to `/app/chat/{roomId}` with a JSON body; the sender must be a member of the room.

```json
{"content": "hello"}
```
`content` is required, not blank, at most 2000 characters; it is trimmed server-side. The message is persisted, then broadcast to everyone subscribed to `/topic/rooms/{roomId}` (including the sender):

```json
{"id":"86b1e946-429c-4f97-96cf-829e4fd9c6d8","seq":1,"roomId":"2edeb267-386c-4abf-9726-16f197f5b901",
 "sender":{"id":"06f4068b-3c02-47b4-8dcf-aa66bdf29526","username":"bob"},
 "content":"hello","createdAt":"2026-11-27T18:17:02.307619Z"}
```
`seq` is a global, strictly increasing number assigned by the database: order messages by `seq`, not `createdAt`. Timestamps are ISO-8601 UTC strings. Messages from one session are processed and delivered in the order sent.

**Join/leave events** on `/topic/rooms/{roomId}/events`, sent only when membership really changes (not for repeat joins, leaves by non-members, or the creator's auto-join on room create):

```json
{"type":"JOINED","roomId":"319d8132-333e-47bf-92fd-1c1df08f898d","user":{"id":"0410d7e2-f55b-483e-b69e-4428fb2bb232","username":"bob"},"at":"2026-11-27T18:17:09.390430Z"}
```
`type` is `JOINED` or `LEFT`. Events are sent after the change has committed.

**Errors from sending** are delivered privately to the sender's `/user/queue/errors` (subscribe to it after CONNECT). They are **non-fatal**: the connection stays open.

```json
{"type":"FORBIDDEN","detail":"You are not a member of this room"}
```

| type | when | detail |
|---|---|---|
| `VALIDATION` | blank or >2000-char content, missing body | e.g. `content: must not be blank` (several joined by `; `) |
| `FORBIDDEN` | not a member of the room | `You are not a member of this room` |
| `NOT_FOUND` | room does not exist | `Room not found` |
| `INTERNAL` | anything unexpected (logged server-side) | `Internal error` |

**Fatal vs non-fatal:** problems caught by the interceptor (bad/missing token, unknown destination, subscribing to a room you are not in, SEND outside `/app/`) produce a STOMP `ERROR` frame and the server closes the socket. Problems inside the message handler (above table) are non-fatal `WsError`s on `/user/queue/errors`. Subscribe to the error queue *before* sending, or you can miss the error.

```js
import { Client } from '@stomp/stompjs';

const client = new Client({
  brokerURL: 'ws://localhost:8080/ws',
  connectHeaders: { Authorization: `Bearer ${accessToken}` },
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
| 403 | listing members or reading history of a room you have not joined | `You are not a member of this room` |
| 400 | `limit` / `before` out of range on message history | `Validation failed` (+ `errors.<param>`) |
| 400 | `{id}` is not a UUID | `Invalid value for parameter 'id'` |
| 404 | token valid but user no longer exists | `User not found` |
| 404 | no room with that id | `Room not found` |
| 409 | duplicate room name (case-insensitive) | `Room name already exists` |
| 404 / 405 / 415 | unknown path / wrong method / wrong Content-Type | Spring's standard `application/problem+json` body |
| 409 | duplicate username (case-insensitive) / email | `Username is already taken` / `Email is already registered` |

401 responses carry `WWW-Authenticate: Bearer`; a rejected token adds `error="invalid_token"`.
Note: a malformed `Authorization: Bearer ...` header is rejected with 401 even on public endpoints such as login.
