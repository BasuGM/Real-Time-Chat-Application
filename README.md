# Real-Time Chat

![Java 21](https://img.shields.io/badge/Java-21-orange?logo=openjdk&logoColor=white)
![Spring Boot 4.2](https://img.shields.io/badge/Spring%20Boot-4.2-6DB33F?logo=springboot&logoColor=white)
![PostgreSQL 16](https://img.shields.io/badge/PostgreSQL-16-336791?logo=postgresql&logoColor=white)
![Docker](https://img.shields.io/badge/Docker-ready-2496ED?logo=docker&logoColor=white)
![Tests: 177 passing](https://img.shields.io/badge/tests-177%20passing-brightgreen)

A chat backend where users register and log in, create and join rooms, chat in real time over STOMP/WebSocket and read paginated message history over REST. It is a small service built to show production-style Spring Boot practice: stateless JWT auth (REST and STOMP), authentication on the STOMP `CONNECT` frame, broadcasting after commit, keyset pagination, race-safe membership, a per-room ordering lock, schema migrations with Flyway, RFC 9457 error responses, a layered test suite on a real PostgreSQL (Testcontainers) and a containerized deployment.

## Features

- **Register / login**: `POST /api/auth/register`, `POST /api/auth/login`; HS256 JWT, validated on every HTTP request and on the STOMP `CONNECT` frame. Usernames and room names are unique case-insensitively.
- **Rooms**: create, list (offset paging, `size` capped at 100) and details.
- **Membership**: idempotent join and leave (`204`, also on repeats and concurrent calls) and a participant list for members.
- **Real-time messaging**: send to `/app/chat/{roomId}`, persisted, then broadcast to `/topic/rooms/{roomId}` (sender included).
- **Join/leave events**: `JOINED` / `LEFT` on `/topic/rooms/{roomId}/events`, only when membership really changes.
- **Private errors**: business errors (validation, not a member, busy) go to the sender's `/user/queue/errors`; the socket stays open.
- **Message history**: keyset pagination on `seq` (`?before=`), `limit` 1-100, `hasMore` and next-cursor fields.
- **Reconnect gap-fill**: `?after=<lastSeq>` returns what was missed, oldest first.
- **Access cutoff**: after a user leaves a room or their token expires, open sockets stop receiving frames.
- **Per-room ordering**: sends lock the room row, so `seq` order matches commit order inside a room; lock timeout returns `BUSY`.
- **RFC 9457 errors** (`application/problem+json`) for every REST failure, including Spring's own 404/405/415.
- **OpenAPI / Swagger UI** generated from the code.

## Tech stack

| Technology | Purpose | Why chosen |
|------------|---------|------------|
| Java 21 | Language/runtime | Current LTS; records for DTOs |
| Spring Boot 4.2 (MVC) | Web framework | Standard for Java REST services; auto-configuration |
| Spring WebSocket / STOMP | Real-time messaging | `@MessageMapping` programming model; in-memory simple broker, no extra infrastructure |
| Spring Security + OAuth2 Resource Server (Nimbus JWT) | Authentication | Stateless HS256 JWT validation with `JwtDecoder`; no hand-written filter |
| Spring Data JPA / Hibernate | Persistence | Repository abstraction; projections and native queries where needed |
| PostgreSQL 16 | Database | Reliable, strong constraint, locking and transaction support |
| Flyway | Schema migrations | Versioned, reviewable schema; Hibernate only validates |
| Bean Validation | Request validation | Declarative rules on request records, REST and STOMP |
| Spring Boot Actuator | Health | `/actuator/health` for the compose healthcheck (only `health` is exposed) |
| springdoc-openapi 3.2.1 | API docs | Swagger UI and OpenAPI JSON from the code |
| JUnit 5, Mockito, MockMvc | Unit and web tests | Fast tests without a full stack |
| Testcontainers | Integration tests | Tests run against real PostgreSQL |
| JaCoCo | Coverage | Report generated on `./mvnw verify` |
| `@stomp/stompjs` | Smoke-test client | End-to-end check of REST + STOMP against a running server |
| Docker, Docker Compose | Packaging | Multi-stage image; one command runs app + DB |

## Architecture

```mermaid
flowchart LR
    Client([Client])

    Client -->|REST + Bearer JWT| Sec[Security filter chain<br/>JwtDecoder]
    Sec --> Controller[REST controllers<br/>Auth, User, Room, Message]

    Client -->|/ws, STOMP frames| Auth[StompAuthInterceptor<br/>JWT on CONNECT,<br/>SUBSCRIBE/SEND checks]
    Auth --> Msg[ChatMessageController<br/>@MessageMapping]
    Msg -->|@SendTo after commit| Broker[Simple broker<br/>/topic, /queue]
    Broker --> Out[OutboundAccessInterceptor]
    Out --> Client

    Controller --> Service[Services<br/>Auth, Room, Membership, Message]
    Msg --> Service
    Service --> Repository[Repositories<br/>Spring Data JPA]
    Repository --> DB[(PostgreSQL)]

    Service -. AFTER_COMMIT event .-> Listeners[RoomMembershipCache<br/>RoomEventBroadcaster]
    Listeners --> Broker
    Auth -. reads/writes .-> Registry[(StompSessionRegistry)]
    Out -. reads .-> Registry
    Out -. reads .-> Cache[(RoomMembershipCache)]
    Listeners -. updates .-> Cache

    Sec -. 401/403 .-> PD[ProblemDetail<br/>entry point + denied handler]
    Controller -. exceptions .-> Handler[GlobalExceptionHandler<br/>ProblemDetail]
    Service -. exceptions .-> Handler
    Msg -. exceptions .-> WsHandler[WebSocketExceptionHandler<br/>/user/queue/errors]
    PD --> Client
    Handler --> Client
    WsHandler --> Broker
```

- **Security filter chain** (`config`): stateless, CSRF off; register, login, `/ws`, Swagger and health are public, everything else needs a valid Bearer JWT. 401/403 are written as `ProblemDetail`.
- **Controllers** (`controller`): HTTP and STOMP concerns only: routing, validation trigger, status codes. No business logic.
- **Services** (`service`): business rules, transactions, entity → DTO mapping, uniqueness handling, the room lock.
- **Repositories** (`repository`): Spring Data JPA with DTO projections, a native `ON CONFLICT DO NOTHING` insert and `FOR UPDATE` lookup.
- **Entities / DTOs / events**: entities stay inside the service layer; the API uses Java records; `RoomMembershipChanged` is published inside the transaction.
- **WebSocket** (`websocket`): `StompSessionRegistry` (session → user and token expiry), `RoomMembershipCache` (user → rooms), `OutboundAccessInterceptor` (per-frame check), `RoomEventBroadcaster` (after-commit events).
- **Exception handlers**: `GlobalExceptionHandler` for REST, `WebSocketExceptionHandler` for STOMP business errors.

## Request flows

### Login, then an authenticated REST request

```mermaid
sequenceDiagram
    participant C as Client
    participant A as AuthController
    participant S as AuthService
    participant F as Security filter chain
    participant D as JwtDecoder
    participant K as RoomController
    C->>A: POST /api/auth/login {email, password}
    A->>S: login(request)
    alt unknown email or wrong password
        S-->>A: InvalidCredentialsException
        A-->>C: 401 problem+json "Invalid email or password"
    else valid
        S-->>A: signed HS256 JWT (sub, username, iss, exp)
        A-->>C: 200 {accessToken, tokenType, expiresIn}
    end
    C->>F: GET /api/rooms + Authorization: Bearer token
    F->>D: decode and validate (signature, issuer, exp)
    alt missing, malformed, wrong issuer or expired
        D-->>F: invalid
        F-->>C: 401 problem+json + WWW-Authenticate: Bearer
    else valid
        D-->>F: Jwt
        F->>K: request with authenticated principal
        K-->>C: 200 PagedResponse
    end
```

### STOMP `CONNECT` and `SUBSCRIBE`

```mermaid
sequenceDiagram
    participant C as Client
    participant W as /ws handshake
    participant I as StompAuthInterceptor
    participant R as StompSessionRegistry
    participant M as RoomMembershipCache / DB
    C->>W: WebSocket upgrade (Origin checked, no auth)
    W-->>C: 101 Switching Protocols
    C->>I: CONNECT + Authorization: Bearer token
    alt no header or token fails validation
        I-->>C: ERROR frame (message header) and close
    else valid
        I->>R: remember session → user, token exp
        I-->>C: CONNECTED
    end
    C->>I: SUBSCRIBE /topic/rooms/{id}
    Note over I: exp re-checked on every SUBSCRIBE and SEND
    I->>M: is user a member?
    alt unknown destination, not a member or unknown room
        I-->>C: ERROR frame and close (fatal)
    else member
        I-->>C: subscription registered
    end
```

### STOMP `SEND`: persist, then broadcast

```mermaid
sequenceDiagram
    participant C as Client
    participant I as StompAuthInterceptor
    participant K as ChatMessageController
    participant S as MessageService
    participant R as Repositories
    participant B as Simple broker
    participant O as OutboundAccessInterceptor
    C->>I: SEND /app/chat/{roomId} {content}
    I->>I: token expiry and destination check
    I->>K: @MessageMapping
    K->>K: @Valid SendMessageRequest
    K->>S: send(roomId, userId, content)
    Note over S,R: single @Transactional
    S->>R: findByIdForUpdate(roomId) (3 s lock timeout)
    S->>R: membership check
    S->>R: saveAndFlush(message) → identity seq
    alt validation, not a member, no such room, lock timeout, other error
        S-->>K: exception (transaction rolled back)
        K->>B: WsError to /user/queue/errors (VALIDATION, FORBIDDEN, NOT_FOUND, BUSY, INTERNAL)
        B-->>C: private error frame, socket stays open
    else committed
        S-->>K: ChatMessageResponse
        Note over K,B: @SendTo runs after the transaction has committed
        K->>B: /topic/rooms/{roomId}
        B->>O: frame for each subscriber
        O-->>C: delivered if session token valid and user still a member
    end
```

### Reconnect gap-fill

```mermaid
sequenceDiagram
    participant C as Client
    participant WS as STOMP
    participant API as GET /api/rooms/{id}/messages
    Note over C: keeps highest seq seen per room (lastSeq)
    C->>WS: CONNECT with a fresh token
    C->>WS: SUBSCRIBE /topic/rooms/{id} (subscriptions are not replayed)
    loop while hasMore
        C->>API: ?after=lastSeq
        API-->>C: messages ascending, nextAfter, hasMore
    end
    Note over C: merge live and fetched messages, dedupe by seq, sort by seq
```

## Quick start

**Prerequisites:** Docker (with Compose). Java is not needed to run the container.

```bash
cp .env.example .env
openssl rand -base64 48          # paste the output as JWT_SECRET in .env
docker compose up --build
```

This builds the image, starts PostgreSQL 16 and the app, and waits for the database to be healthy. `JWT_SECRET` is required; compose refuses to start without it. The API is then on <http://localhost:8080> (set `APP_PORT` in `.env` for another host port).

```bash
# Register
curl -i -X POST http://localhost:8080/api/auth/register \
  -H 'Content-Type: application/json' \
  -d '{"username":"alice","email":"alice@example.com","password":"s3cretpass"}'
```

```http
HTTP/1.1 201
Content-Type: application/json

{"id":"2b63faf1-…","username":"alice","email":"alice@example.com","createdAt":"2026-11-30T08:21:28.325838501Z"}
```

```bash
# Log in
curl -i -X POST http://localhost:8080/api/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"email":"alice@example.com","password":"s3cretpass"}'
```

```http
HTTP/1.1 200
Content-Type: application/json

{"accessToken":"eyJhbGciOiJIUzI1NiJ9.…","tokenType":"Bearer","expiresIn":3600}
```

```bash
export TOKEN=eyJhbGciOiJIUzI1NiJ9.…   # accessToken from the login response

# Create a room (the creator becomes a member)
curl -i -X POST http://localhost:8080/api/rooms \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"name":"general"}'
```

```http
HTTP/1.1 201
Location: /api/rooms/66dd08c5-…
Content-Type: application/json

{"id":"66dd08c5-…","name":"general","createdBy":{"id":"2b63faf1-…","username":"alice"},"createdAt":"2026-11-30T08:21:28.885571335Z"}
```

```bash
# Join (idempotent; another user would do this)
curl -i -X POST http://localhost:8080/api/rooms/66dd08c5-…/join -H "Authorization: Bearer $TOKEN"
```

```http
HTTP/1.1 204
```

```bash
# History (empty before the first message)
curl -i "http://localhost:8080/api/rooms/66dd08c5-…/messages?limit=2" -H "Authorization: Bearer $TOKEN"
```

```http
HTTP/1.1 200
Content-Type: application/json

{"messages":[],"nextBefore":null,"nextAfter":null,"hasMore":false}
```

Chat from a client with `@stomp/stompjs` (the token goes in the `CONNECT` frame, because browsers cannot set headers on a WebSocket handshake):

```js
import { Client } from '@stomp/stompjs';

const client = new Client({
  brokerURL: 'ws://localhost:8080/ws',
  connectHeaders: { Authorization: `Bearer ${accessToken}` },
  onConnect: () => {
    client.subscribe('/user/queue/errors', (f) => console.warn('send failed:', JSON.parse(f.body)));
    client.subscribe(`/topic/rooms/${roomId}`, (f) => console.log('message:', JSON.parse(f.body)));
    client.publish({ destination: `/app/chat/${roomId}`, body: JSON.stringify({ content: 'hello' }) });
  },
  onStompError: (frame) => console.error('rejected (fatal):', frame.headers['message']),
});
client.activate();
```

The broadcast received on `/topic/rooms/{roomId}`:

```json
{"id":"831cb62b-…","seq":600018,"roomId":"66dd08c5-…","sender":{"id":"2b63faf1-…","username":"alice"},"content":"hello","createdAt":"2026-11-30T08:21:37.060748255Z"}
```

A complete scripted run (register, rooms, STOMP send/receive, history, reconnect, errors) is in [tools/stomp-demo/smoke.mjs](tools/stomp-demo/smoke.mjs).

Swagger UI: <http://localhost:8080/swagger-ui/index.html> (Authorize with the token, without `Bearer `) · OpenAPI JSON: <http://localhost:8080/v3/api-docs> · Health: <http://localhost:8080/actuator/health>

Stop with `docker compose down` (add `-v` to also delete the `chat-pgdata` database volume).

## Local development

Prerequisites: Java 21 and Docker. Run only PostgreSQL in Docker and the app from Maven:

```bash
docker compose up -d postgres    # Postgres 16 on :5432 (db/user/password: chat)
./mvnw spring-boot:run           # app on :8080, dev-only default JWT secret
```

Flyway applies the migrations on startup. Configuration comes from `application.yml` and can be overridden by environment variables:

| Variable | Default | Purpose |
|----------|---------|---------|
| `DB_URL` | `jdbc:postgresql://localhost:5432/chat` | JDBC URL (compose sets `jdbc:postgresql://postgres:5432/chat` for the app container) |
| `DB_USERNAME` | `chat` | Database user (also used by the compose `postgres` service) |
| `DB_PASSWORD` | `chat` | Database password (also used by the compose `postgres` service) |
| `JWT_SECRET` | dev-only value in `application.yml` | HS256 signing key, at least 32 bytes. **Required in compose** (it refuses to start without it); always set it outside local development |
| `JWT_TTL` | `1h` | Token lifetime (Duration) |
| `WS_ALLOWED_ORIGINS` | `http://localhost:*` | Comma-separated origin patterns allowed to open `/ws` |
| `APP_PORT` | `8080` | Host port for the app (compose only) |

The defaults are for local development only.

## API overview

| Method | Path | Auth | Success | Error statuses |
|--------|------|------|---------|----------------|
| `POST` | `/api/auth/register` | none | `201 Created` | `400`, `409` (username or email taken), `415` |
| `POST` | `/api/auth/login` | none | `200 OK` | `400`, `401`, `415` |
| `GET` | `/api/users/me` | Bearer | `200 OK` | `401`, `404` |
| `POST` | `/api/rooms` | Bearer | `201 Created` + `Location` | `400`, `401`, `409` (name taken) |
| `GET` | `/api/rooms` | Bearer | `200 OK` (paged) | `400`, `401` |
| `GET` | `/api/rooms/{id}` | Bearer | `200 OK` | `400` (bad UUID), `401`, `404` |
| `POST` | `/api/rooms/{id}/join` | Bearer | `204 No Content` | `400`, `401`, `404` |
| `DELETE` | `/api/rooms/{id}/members/me` | Bearer | `204 No Content` | `400`, `401`, `404` |
| `GET` | `/api/rooms/{id}/members` | Bearer, member | `200 OK` | `401`, `403`, `404` |
| `GET` | `/api/rooms/{id}/messages` | Bearer, member | `200 OK` | `400` (bad cursor, `before` + `after`), `401`, `403`, `404` |
| `GET` | `/actuator/health` | none | `200 OK` | n/a |

Unknown paths return `404`, wrong methods `405`, and unexpected failures `500`, all as `problem+json`. Interactive docs: [Swagger UI](http://localhost:8080/swagger-ui/index.html) (when running). Details and examples: [API_DOCUMENTATION.md](API_DOCUMENTATION.md).

### WebSocket

Endpoint `ws://localhost:8080/ws` (plain WebSocket, no SockJS), heartbeats 10 s in both directions.

| Destination | Direction | Who | Payload |
|-------------|-----------|-----|---------|
| `/ws` `CONNECT` frame | client → server | anyone with a valid JWT | header `Authorization: Bearer <accessToken>` |
| `/app/chat/{roomId}` | `SEND` | room members | `{"content": "..."}` (required, not blank, max 2000 chars) |
| `/topic/rooms/{id}` | `SUBSCRIBE` | room members | receives `ChatMessageResponse` (`id`, `seq`, `roomId`, `sender`, `content`, `createdAt`) |
| `/topic/rooms/{id}/events` | `SUBSCRIBE` | room members | receives `RoomEventResponse` (`type` `JOINED`/`LEFT`, `roomId`, `user`, `at`) |
| `/user/queue/errors` | `SUBSCRIBE` | any authenticated user | receives `WsError` (`type`, `detail`), private to the sender |

Any other destination is rejected. Protocol details, error types and the reconnect recipe: [API_DOCUMENTATION.md](API_DOCUMENTATION.md).

## Error format

Every REST error is a [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) `ProblemDetail`. Validation failure on `POST /api/auth/register` with `{"username":"a","email":"nope","password":"x"}`:

```json
{
  "detail": "Validation failed",
  "status": 400,
  "title": "Bad Request",
  "errors": {
    "username": "size must be between 3 and 30",
    "email": "must be a well-formed email address",
    "password": "size must be between 8 and 72"
  }
}
```

A non-fatal STOMP error, sent to the sender's `/user/queue/errors` after publishing `{"content":"   "}` to `/app/chat/{roomId}`:

```json
{"type":"VALIDATION","detail":"content: must not be blank"}
```

Errors raised by the channel interceptor (bad or expired token, unknown destination, not a member) are fatal: the server sends a STOMP `ERROR` frame with a `message` header and closes the socket. Errors raised inside the message handler are non-fatal: they go to the private queue and the socket stays open.

## Testing

Docker must be running: integration tests share one static PostgreSQL 16 Testcontainers container.

```bash
./mvnw test                                   # all tests
./mvnw test -Dtest=JwtServiceTest             # one class
./mvnw verify                                 # tests + JaCoCo report
open target/site/jacoco/index.html            # coverage report
BASE_URL=http://localhost:8080 node tools/stomp-demo/smoke.mjs   # live smoke test (npm install in tools/stomp-demo first; backend running)
```

| Type | Classes | Notes |
|------|---------|-------|
| Unit (Mockito) | `AuthServiceTest`, `JwtServiceTest`, `UserServiceTest`, `RoomServiceTest`, `MembershipServiceTest`, `MessageServiceTest`, `StompAuthInterceptorTest`, `OutboundAccessInterceptorTest`, `RoomMembershipCacheTest`, `StompSessionRegistryTest`, `WebSocketExceptionHandlerTest` | No Spring context |
| Web slice (`@WebMvcTest`, MockMvc) | `AuthControllerTest`, `UserControllerTest`, `RoomControllerTest`, `MessageControllerTest` | Service mocked; security and problem+json bodies |
| Integration (`@SpringBootTest` + Testcontainers) | `AuthIntegrationTest`, `RoomIntegrationTest`, `MembershipIntegrationTest`, `MessageHistoryIntegrationTest` | Full stack on real PostgreSQL + Flyway |
| WebSocket integration (`WebSocketStompClient`) | `WebSocketIntegrationTest`, `ChatMessagingIntegrationTest`, `ReconnectAndOrderingIntegrationTest` | Real STOMP over a random port: auth, send/broadcast, private errors, gap-fill |
| Concurrency / ordering | `RoomLockIntegrationTest`, `ReconnectAndOrderingIntegrationTest` | Room lock and `BUSY` timeout, multi-sender `seq` ordering |

**Latest run** (`./mvnw clean verify`): 177 tests, 0 failures. JaCoCo: 96.1% line coverage (513 of 534 lines), 85.6% branch coverage (125 of 146).

## Project structure

```text
src/
├── main/
│   ├── java/com/learninglab/chat/
│   │   ├── ChatApplication.java
│   │   ├── config/        Security chain, JWT config, WebSocket/STOMP config, StompAuthInterceptor, 401/403 writers, OpenAPI
│   │   ├── controller/    REST controllers + ChatMessageController (@MessageMapping)
│   │   ├── service/       User, Auth, Jwt, Room, Membership, Message services (transactions)
│   │   ├── repository/    Spring Data JPA: projections, native upsert, FOR UPDATE
│   │   ├── entity/        User, ChatRoom, RoomMember, Message
│   │   ├── dto/           Request/response records, MessagePage, PagedResponse, WsError
│   │   ├── exception/     Domain exceptions, GlobalExceptionHandler, WebSocketExceptionHandler
│   │   ├── event/         RoomMembershipChanged
│   │   └── websocket/     Session registry, membership cache, outbound interceptor, event broadcaster
│   └── resources/
│       ├── application.yml
│       └── db/migration/  Flyway: V1 users, V2 chat_rooms, V3 room_members, V4 messages, V5 case-insensitive usernames
└── test/java/com/learninglab/chat/
    ├── config/            StompAuthInterceptorTest
    ├── controller/        Web slice tests
    ├── exception/         WebSocketExceptionHandlerTest
    ├── integration/       Testcontainers + WebSocket + concurrency tests
    ├── service/           Mockito unit tests
    └── websocket/         Cache, registry and outbound interceptor tests
tools/stomp-demo/          Node smoke test (@stomp/stompjs)
Dockerfile · docker-compose.yml · .env.example · pom.xml
```

## Key design decisions

- **JWT on the STOMP `CONNECT` frame**: browser WebSocket APIs cannot set headers on the handshake, so the token travels in the frame.
- **`/ws` is `permitAll`**: the handshake carries no credentials; `StompAuthInterceptor` is the gate, and token expiry is re-checked on every `SEND`/`SUBSCRIBE`.
- **Simple in-memory broker**: no external infrastructure, at the cost of a single instance only.
- **Broadcast after commit**: `@SendTo` and `@TransactionalEventListener(AFTER_COMMIT)` mean subscribers never see a message or event that was rolled back.
- **Fatal vs private errors**: protocol and auth violations close the socket; business errors go to `/user/queue/errors` so one bad message does not drop the connection.
- **`ON CONFLICT DO NOTHING` for join**: the database arbitrates concurrent joins, so repeats are idempotent and only a real change emits an event.
- **Identity `seq` plus a per-room `FOR UPDATE` lock**: `seq` is the order key; locking the room row makes `seq` order match commit order within a room (3 s timeout, then `BUSY`).
- **Keyset, not offset, for messages**: cursors on `seq` stay stable while new messages arrive; offset paging is fine for the small, slow-changing room list.
- **`setPreserveReceiveOrder` stays off**: in Spring 7.1 it swallows exceptions thrown by channel interceptors, so rejections would produce no `ERROR` frame and clients would hang.
- **Outbound cutoff with `ConcurrentHashMap` caches**: every delivered frame is checked against session expiry and cached membership, so leaving a room or token expiry stops delivery on open sockets.
- **DTO projections**: queries return only the needed columns, which avoids N+1 loads and never reads `password_hash`.
- **Flyway + `ddl-auto=validate`**: the schema is versioned in SQL; Hibernate only checks the entities match.
- **`JWT_SECRET` required in compose**: a container never starts with the dev-only default secret.

## Possible extensions

- External broker relay (RabbitMQ or similar) and shared caches to run multiple instances
- Refresh tokens and token revocation
- Bounded or expiring caches for sessions and memberships
- Rate limiting on login and on sending messages
- Typing indicators and read receipts
- Message edit and delete

## Documentation index

| File | Contents |
|------|----------|
| [PROJECT_OVERVIEW.md](PROJECT_OVERVIEW.md) | Original objective and scope, final status, milestones, exclusions |
| [ARCHITECTURE.md](ARCHITECTURE.md) | Components, flows, error handling, concurrency, deployment, limitations |
| [DATABASE_DESIGN.md](DATABASE_DESIGN.md) | Schema, indexes, migrations, key queries |
| [API_DOCUMENTATION.md](API_DOCUMENTATION.md) | REST endpoints and the WebSocket/STOMP protocol |
| [LEARNING_NOTES.md](LEARNING_NOTES.md) | Concepts by topic, with where they appear in the code |
| [PROGRESS.md](PROGRESS.md) | Milestones, final numbers, deferred items |
| [INTERVIEW_PREPARATION.md](INTERVIEW_PREPARATION.md) | Practical Q&A based on this codebase |
| [CLAUDE.md](CLAUDE.md) | Conventions and gotchas for Claude Code working in this repo |
