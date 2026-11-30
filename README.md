# Chat App

A real-time chat backend. Users register and log in (JWT), create and join rooms, and exchange messages live over WebSocket/STOMP. Messages are persisted in PostgreSQL and served over REST with keyset pagination, so a client can fill the gap after a reconnect. Status: **complete** (M1-M9c plus the per-room ordering extension), 177 tests.

## Features

- Registration and login; HS256 JWT validated per HTTP request and on the STOMP `CONNECT` frame.
- Chat rooms (create, list with offset paging, details) and membership (idempotent join/leave, member list).
- Live messaging: send over STOMP, persist, broadcast after commit; join/leave events; private errors on `/user/queue/errors`.
- Message history: keyset pagination on `seq` (`?before=`) and reconnect gap-fill (`?after=`).
- Hardening: case-insensitive usernames and room names, STOMP token-expiry checks, per-frame outbound membership/expiry check, per-room send ordering (`SELECT ... FOR UPDATE`).
- Ops: Docker image + compose, Actuator health, graceful shutdown, JaCoCo, end-to-end smoke test.

## Tech stack

| Component | Version / choice |
|---|---|
| Java | 21 |
| Spring Boot | 4.2.0 (Spring Framework 7.1.0, Spring Security 7.2.0, Spring Data JPA 4.2.0) |
| Web / WebSocket | `spring-boot-starter-webmvc`, `spring-boot-starter-websocket` (STOMP, in-memory simple broker) |
| Security | `spring-boot-starter-security` + `-security-oauth2-resource-server` (Nimbus JOSE 10.9.1, HS256) |
| Persistence | Hibernate 7.4.15, PostgreSQL 16 (driver 42.7.14), Flyway 12.11.0 |
| API docs / ops | springdoc-openapi 3.2.1, Spring Boot Actuator (`health` only) |
| JSON | Jackson 3 (`tools.jackson`) |
| Tests | JUnit 5, Mockito, Testcontainers 2.0.5, JaCoCo 0.8.13 |

## Quick start

**Docker (app + database)**

```bash
cp .env.example .env
openssl rand -base64 48          # paste the output as JWT_SECRET in .env
docker compose up -d --build     # app waits for a healthy Postgres
docker compose ps                # both services (healthy)
```

`JWT_SECRET` is required; compose refuses to start without it. App on http://localhost:8080; set `APP_PORT` in `.env` to publish another host port. `docker compose down` keeps the `chat-pgdata` volume (`-v` wipes it).

**Local (app from Maven, database in Docker)**

```bash
docker compose up -d postgres    # Postgres 16 on :5432 (db/user/password: chat)
./mvnw spring-boot:run           # app on :8080, dev-only default JWT secret
```

- Swagger UI: http://localhost:8080/swagger-ui/index.html (Authorize with the token, without `Bearer `)
- Health: http://localhost:8080/actuator/health

## Configuration

| Variable | Purpose | Default | Required? |
|---|---|---|---|
| `DB_URL` | JDBC URL | `jdbc:postgresql://localhost:5432/chat` | no (compose sets it) |
| `DB_USERNAME` | DB user | `chat` | no |
| `DB_PASSWORD` | DB password | `chat` | no (change outside dev) |
| `JWT_SECRET` | HS256 signing key, >= 32 bytes | dev-only value in `application.yml` | **yes in compose**; always set outside dev |
| `JWT_TTL` | Token lifetime (Duration) | `1h` | no |
| `WS_ALLOWED_ORIGINS` | Origin patterns allowed to open `/ws`, comma-separated | `http://localhost:*` | no |
| `APP_PORT` | Host port for the app (compose only) | `8080` | no |

## Testing

```bash
./mvnw test                         # 177 tests; integration tests need Docker (Testcontainers)
./mvnw test -Dtest=JwtServiceTest   # one class
./mvnw verify                       # tests + JaCoCo report: target/site/jacoco/index.html
```

Coverage: 96.1% lines / 85.6% branches overall (see [PROGRESS.md](PROGRESS.md)).

End-to-end smoke test (Node 20+, backend running):

```bash
cd tools/stomp-demo && npm install
node smoke.mjs                      # BASE_URL=http://localhost:8080 by default
```

Exit code 0 means every expectation held.

## Documentation

| File | Purpose |
|---|---|
| [PROJECT_OVERVIEW.md](PROJECT_OVERVIEW.md) | Original objective and scope, final status, milestones, exclusions |
| [ARCHITECTURE.md](ARCHITECTURE.md) | Components, flows, error handling, concurrency, deployment, limitations |
| [DATABASE_DESIGN.md](DATABASE_DESIGN.md) | Schema, indexes, migrations, key queries |
| [API_DOCUMENTATION.md](API_DOCUMENTATION.md) | REST endpoints and the WebSocket/STOMP protocol |
| [LEARNING_NOTES.md](LEARNING_NOTES.md) | Concepts by topic, with where they appear in the code |
| [INTERVIEW_PREPARATION.md](INTERVIEW_PREPARATION.md) | Questions and answers grounded in this code |
| [PROGRESS.md](PROGRESS.md) | Milestones, final numbers, deferred items |
| [CLAUDE.md](CLAUDE.md) | Conventions and gotchas for Claude Code |
