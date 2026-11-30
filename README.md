# Chat App

A real-time chat backend: users register and log in (JWT), create and join rooms, and exchange messages live over WebSocket/STOMP. Messages are persisted in PostgreSQL and can be fetched over REST (keyset pagination) to fill gaps after a reconnect.

Stack: Spring Boot 4.2, Java 21, Spring Security (JWT resource server), Spring WebSocket (STOMP + in-memory simple broker), Spring Data JPA, PostgreSQL 16, Flyway, springdoc. Status: **project complete** (M1-M9), 177 tests. See [PROGRESS.md](PROGRESS.md).

## Architecture

```
            REST /api/**                                  WebSocket /ws (STOMP)
 client ──────────────────┐                      client ───────────────────────┐
                          v                                                    v
        Security filter chain (JWT)                         StompAuthInterceptor (CONNECT: JWT, SUBSCRIBE/SEND: rules)
                          v                                                    v
   Controller -> Service -> Repository             ChatMessageController -> MessageService (@Transactional)
                          \                                                    |  commit, then broadcast
                           \                                                   v
                            +--------> PostgreSQL <--------        simple broker /topic, /queue
                                                                               v
                                                           OutboundAccessInterceptor -> subscribed sessions
```

Details, flows and limits: [ARCHITECTURE.md](ARCHITECTURE.md). Schema: [DATABASE_DESIGN.md](DATABASE_DESIGN.md). Full API: [API_DOCUMENTATION.md](API_DOCUMENTATION.md).

## Quick start

### Docker (app + database)

```bash
cp .env.example .env
openssl rand -base64 48        # paste the output as JWT_SECRET in .env
docker compose up -d --build   # postgres + app; the app waits for a healthy database
docker compose ps              # both services should report (healthy)
```

`JWT_SECRET` is required: compose refuses to start without it. The app is on http://localhost:8080 (set `APP_PORT` in `.env` to publish another host port). Stop with `docker compose down` (the `chat-pgdata` volume is kept; add `-v` to wipe it).

### Local (app from Maven, database in Docker)

```bash
docker compose up -d postgres   # Postgres 16 on :5432 (db/user/password: chat)
./mvnw spring-boot:run          # app on :8080, dev-only default JWT secret
```

Swagger UI: http://localhost:8080/swagger-ui/index.html (click **Authorize** and paste the token without `Bearer `).

## Configuration (env vars)

| Variable | Default | Notes |
|---|---|---|
| `DB_URL` | `jdbc:postgresql://localhost:5432/chat` | Compose sets it to the `postgres` service |
| `DB_USERNAME` | `chat` | |
| `DB_PASSWORD` | `chat` | Change outside local dev |
| `JWT_SECRET` | dev-only default | **Required in compose**; >= 32 bytes (`openssl rand -base64 48`) |
| `JWT_TTL` | `1h` | Duration, e.g. `30m` |
| `WS_ALLOWED_ORIGINS` | `http://localhost:*` | Comma-separated origin patterns allowed to open `/ws` |
| `APP_PORT` | `8080` | Compose only: host port for the app |

## API summary

REST (Bearer JWT unless noted; details in [API_DOCUMENTATION.md](API_DOCUMENTATION.md)):

| Method | Path | Purpose |
|---|---|---|
| POST | `/api/auth/register`, `/api/auth/login` | public; login returns `{accessToken, tokenType, expiresIn}` |
| GET | `/api/users/me` | current user |
| POST / GET | `/api/rooms`, `/api/rooms/{id}` | create, list (paged), details |
| POST | `/api/rooms/{id}/join` | join (idempotent) |
| DELETE | `/api/rooms/{id}/members/me` | leave (idempotent) |
| GET | `/api/rooms/{id}/members` | participants (members only) |
| GET | `/api/rooms/{id}/messages` | history; `?before=` (older), `?after=` (gap-fill), `?limit=` (1-100, default 50); `before` + `after` -> 400 |
| GET | `/actuator/health` | public, status only |

WebSocket: connect to `ws://localhost:8080/ws`, send `Authorization: Bearer <token>` in the STOMP `CONNECT` headers.

| Frame | Destination | Notes |
|---|---|---|
| SUBSCRIBE | `/topic/rooms/{id}` | messages; members only |
| SUBSCRIBE | `/topic/rooms/{id}/events` | `JOINED` / `LEFT`; members only |
| SUBSCRIBE | `/user/queue/errors` | private `{type, detail}` errors (`VALIDATION`, `FORBIDDEN`, `NOT_FOUND`, `INTERNAL`) |
| SEND | `/app/chat/{id}` | body `{"content": "..."}` (1-2000 chars) |

Reconnect pattern: subscribe first, then `GET /api/rooms/{id}/messages?after=<last seq seen>`; dedupe by `seq`.

## Tests

```bash
./mvnw test                                        # 177 tests; integration tests need Docker (Testcontainers)
./mvnw test -Dtest=JwtServiceTest                  # one class
./mvnw verify                                      # tests + JaCoCo report in target/site/jacoco/index.html
```

Coverage at completion: 94.4% lines / 85.8% branches overall; service package 99.2% / 91.7%.

## End-to-end smoke test

Needs Node 20+ and a running backend (Docker or local):

```bash
docker compose up -d --build
cd tools/stomp-demo && npm install
node smoke.mjs                       # BASE_URL=http://localhost:8080 by default
```

It registers two users, creates and joins a room, exchanges messages over STOMP, triggers a private validation error, reconnects with `?after=` gap-fill, and checks that a user who left stops receiving. Exit code 0 means every expectation held.

## More docs

[ARCHITECTURE.md](ARCHITECTURE.md) · [INTERVIEW_PREPARATION.md](INTERVIEW_PREPARATION.md) · [LEARNING_NOTES.md](LEARNING_NOTES.md) · [PROJECT_OVERVIEW.md](PROJECT_OVERVIEW.md)
