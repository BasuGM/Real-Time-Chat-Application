# Chat App

Real-time chat backend (Spring Boot 4.2, Java 21, PostgreSQL). Milestone 3: registration, login (JWT issuing) and JWT-protected endpoints (`GET /api/users/me`).

## Run

```bash
docker compose up -d          # Postgres 16 on :5432 (db: chat)
./mvnw spring-boot:run        # app on :8080
./mvnw test                   # unit + integration tests (integration tests need Docker)
```

- Swagger UI: http://localhost:8080/swagger-ui/index.html
- Register: `POST /api/auth/register` with `{"username","email","password"}`
- Login: `POST /api/auth/login` returns `{"accessToken","tokenType":"Bearer","expiresIn"}`

```bash
curl -X POST localhost:8080/api/auth/login -H 'Content-Type: application/json' \
  -d '{"email":"alice@example.com","password":"secret123"}'
```

Current user (requires the token from login):

```bash
curl localhost:8080/api/users/me -H "Authorization: Bearer $TOKEN"
```

All other endpoints require a valid Bearer token. In Swagger UI click **Authorize** and paste the token (no `Bearer ` prefix). Request/response and error formats: [API_DOCUMENTATION.md](API_DOCUMENTATION.md).

## Config (env vars)

| Var | Default |
|---|---|
| `DB_URL` | `jdbc:postgresql://localhost:5432/chat` |
| `DB_USERNAME` | `chat` |
| `DB_PASSWORD` | `chat` |
| `JWT_SECRET` | dev-only default; **set in any real environment**, must be >= 32 bytes |
| `JWT_TTL` | `1h` (Duration, e.g. `30m`) |
