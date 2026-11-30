# CLAUDE.md

Guidance for Claude Code (claude.ai/code) in this repository.

## Project

Real-time chat backend: Spring Boot 4.2.0, Java 21, PostgreSQL 16, Flyway. **Status: complete** (M1-M9c plus the per-room ordering extension), 177 tests. Milestones: [PROGRESS.md](PROGRESS.md); scope: [PROJECT_OVERVIEW.md](PROJECT_OVERVIEW.md); design: [ARCHITECTURE.md](ARCHITECTURE.md); schema: [DATABASE_DESIGN.md](DATABASE_DESIGN.md); API: [API_DOCUMENTATION.md](API_DOCUMENTATION.md). Update the status line and the docs' numbers when behaviour changes. Commits are one per milestone.

## Commands

```bash
docker compose up -d postgres        # Postgres 16 on :5432 (db/user/password: chat)
docker compose up -d --build         # whole stack; needs JWT_SECRET in .env (see .env.example)
./mvnw spring-boot:run               # app on :8080 (Swagger UI at /swagger-ui/index.html)
./mvnw test                          # all tests; integration tests need Docker running
./mvnw test -Dtest=JwtServiceTest    # single class
./mvnw test -Dtest=AuthServiceTest#methodName   # single method
./mvnw verify                        # tests + JaCoCo report (target/site/jacoco)
node tools/stomp-demo/smoke.mjs      # live smoke test (npm install in that dir first; BASE_URL optional)
```

No linter is configured. Config comes from env vars (`DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET` >= 32 bytes, `JWT_TTL`, `WS_ALLOWED_ORIGINS`; compose also `APP_PORT`); full table in [README.md](README.md). Defaults in [application.yml](src/main/resources/application.yml) are dev-only.

## Package layout (`com.learninglab.chat`)

| Package | Contents |
|---|---|
| `config` | `SecurityConfig`, `JwtConfig`/`JwtProperties`, `WebSocketConfig`, `StompAuthInterceptor`, problem+json 401/403 writers |
| `controller` | REST controllers + `ChatMessageController` (`@MessageMapping`) |
| `service` | `User`, `Auth`, `Jwt`, `Room`, `Membership`, `Message` services (transactions live here) |
| `repository` | Spring Data JPA; projections, native upsert, `FOR UPDATE` |
| `entity`, `dto`, `event` | JPA entities; request/response records; `RoomMembershipChanged` |
| `exception` | Domain exceptions, `GlobalExceptionHandler` (REST), `WebSocketExceptionHandler` (STOMP) |
| `websocket` | `StompSessionRegistry`, `RoomMembershipCache`, `OutboundAccessInterceptor`, `RoomEventBroadcaster` |

## Conventions

- **DTOs, not entities**, cross the service boundary; `open-in-view` is off, so map inside the transaction.
- **Errors**: REST uses `ProblemDetail` via `GlobalExceptionHandler` (extends `ResponseEntityExceptionHandler`; override its `handleXxx` hooks instead of adding duplicate `@ExceptionHandler`s). 401/403 from the filter chain are written by `ProblemDetail*` handlers. STOMP business errors go to `/user/queue/errors` as `WsError`; interceptor rejections are fatal.
- **Uniqueness**: rely on DB constraints. `saveAndFlush` inside a try/catch, map `DataIntegrityViolationException` by constraint/index name (`uk_users_username_lower`, `uk_users_email`, `uk_chat_rooms_name_lower`). Catch-and-translate only, never catch-and-continue in a transaction.
- **Broadcasting happens after commit**: `@SendTo` on the controller return value, and `@TransactionalEventListener(AFTER_COMMIT)` for membership events (`@Order(0)` cache, `@Order(1)` broadcaster).
- **Ordering is `seq`** (identity column), never `created_at` or arrival order. `MessageService.send` locks the room row first (`findByIdForUpdate`, 3 s timeout, `BUSY`).
- **Schema is owned by Flyway**: `src/main/resources/db/migration` (`V1`-`V5`); Hibernate is `ddl-auto: validate`. Entity changes need a new migration.
- A `Clock` bean (UTC) is injected where time matters.
- **Tests**: no `Thread.sleep` for waiting in tests (latches/queues with timeouts). Integration tests use Testcontainers `postgres:16` started in a static block and wired via `@DynamicPropertySource`; they fail without Docker.

## Gotchas

- **Boot 4 names and packages**: starters are `spring-boot-starter-webmvc`, `-flyway` (plus `flyway-database-postgresql`), `-security-oauth2-resource-server`, test starters `-webmvc-test`, `-websocket-test`, `-security-test`; Testcontainers is `testcontainers-postgresql` (`org.testcontainers.postgresql.PostgreSQLContainer`). Test imports such as `org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest` / `AutoConfigureMockMvc`. Don't copy Boot 3-era imports.
- **Jackson 3**: package `tools.jackson.databind` (e.g. `tools.jackson.databind.json.JsonMapper`, injected in the problem+json writers).
- **`setPreserveReceiveOrder` stays false**: in Spring 7.1 it swallows exceptions thrown by channel interceptors, so `StompAuthInterceptor` rejections produce no `ERROR` frame and clients hang. `setPreservePublishOrder(true)` is on.
- **`FOR UPDATE` and entity graphs don't mix**: `findByIdForUpdate` must not use an `@EntityGraph` (Postgres rejects locking the nullable side of an outer join).
- `Message.seq` is DB-generated: `insertable = false`, `@Generated`; use `saveAndFlush` before reading it.
- `UserService.register` is deliberately not `@Transactional` (the flush must fail inside its try/catch).
- `RoomMembershipCache` updates use `computeIfPresent` only; never `put` from an event.
- Caches and the broker are in-process: single instance only.
- `/ws` is `permitAll`; auth happens in `StompAuthInterceptor` on CONNECT, and token expiry is re-checked on SEND/SUBSCRIBE.
