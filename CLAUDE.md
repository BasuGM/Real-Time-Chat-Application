# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project

Real-time chat backend: Spring Boot 4.2, Java 21, PostgreSQL, Flyway. Built incrementally by milestone (see [PROGRESS.md](PROGRESS.md); [PROJECT_OVERVIEW.md](PROJECT_OVERVIEW.md) has the full feature scope). **Current status:** project complete (M1-M9). Registration, login/JWT issuing, request-time JWT validation, chat rooms, room membership, WebSocket + STOMP with JWT on CONNECT and membership-checked SUBSCRIBE, live messaging (send over STOMP, persist, broadcast, join/leave events, private errors on `/user/queue/errors`), REST history with keyset pagination on `seq` and `?after=` gap-fill; hardening (case-insensitive usernames, STOMP token-expiry checks, `OutboundAccessInterceptor`); 9c added Docker (multi-stage image, compose with health checks), Actuator `/actuator/health`, graceful shutdown, JaCoCo, `tools/stomp-demo/smoke.mjs` and the final docs. 177 tests. Optional M10: `MessageService.send` locks the room row (`ChatRoomRepository.findByIdForUpdate`, FOR UPDATE, 3 s timeout, `BUSY` WS error) so seq order equals commit order per room; listeners ordered with `@Order`. Update this line at the end of every milestone. Commits are one per milestone.

## Commands

```bash
docker compose up -d postgres        # Postgres 16 on :5432 (db/user/password: chat)
docker compose up -d --build         # whole stack in Docker; needs JWT_SECRET in .env (see .env.example)
./mvnw spring-boot:run               # app on :8080 (Swagger UI at /swagger-ui/index.html)
./mvnw test                          # all tests; integration tests need Docker running
./mvnw test -Dtest=JwtServiceTest    # single test class
./mvnw test -Dtest=AuthServiceTest#methodName   # single test method
./mvnw verify                        # tests + JaCoCo report (target/site/jacoco)
node tools/stomp-demo/smoke.mjs      # live end-to-end smoke test (npm install in that dir first; BASE_URL optional)
```

No linter is configured. Config comes from env vars (`DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET` (>= 32 bytes), `JWT_TTL`); defaults in [application.yml](src/main/resources/application.yml) are dev-only.

## Architecture

Base package `com.learninglab.chat`, layered: `controller` → `service` → `repository` (Spring Data JPA) → `entity`, with `dto` for request/response records and `exception` for domain exceptions mapped centrally by `GlobalExceptionHandler`.

Things that span multiple files:

- **Auth/JWT wiring**: `SecurityConfig` runs a stateless filter chain (CSRF, form login, and basic auth disabled); only `POST /api/auth/register`, `POST /api/auth/login`, Swagger/OpenAPI, `/error`, and the `/ws` handshake are public (the WebSocket is authenticated by `StompAuthInterceptor` on the STOMP CONNECT frame, see [ARCHITECTURE.md](ARCHITECTURE.md)), everything else requires authentication. `JwtConfig` + `JwtProperties` (`app.jwt.*`) build an HS256 `JwtEncoder` and `JwtDecoder` from the shared secret via Spring's Nimbus support (no jjwt). `JwtService` issues tokens; `AuthService` orchestrates login. The same `JwtDecoder` bean is used by `oauth2ResourceServer` (HTTP requests) and by `StompAuthInterceptor` (STOMP CONNECT).
- **Schema is owned by Flyway**: migrations in `src/main/resources/db/migration` (`V1`-`V4`: users, chat_rooms, room_members, messages), and Hibernate is `ddl-auto: validate`. Entity changes need a matching new migration or the app fails at startup.
- `open-in-view` is disabled, so lazy associations must be loaded inside the service/transaction.
- A `Clock` bean (UTC) is injected where time matters, so tests can fix it.

## Testing

- Unit tests (`service/`, `controller/`) are plain JUnit; `AuthIntegrationTest` is a full `@SpringBootTest` + MockMvc run against a Testcontainers `postgres:16` started in a static block and wired in via `@DynamicPropertySource`. It will fail without Docker.
- Spring Boot 4 package layout applies (e.g. `org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc`, `org.testcontainers.postgresql.PostgreSQLContainer`); don't copy Boot 3-era imports.
