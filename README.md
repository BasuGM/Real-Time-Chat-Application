# Chat App

Real-time chat backend (Spring Boot 4.2, Java 21, PostgreSQL). Milestone 2: registration + login (JWT issuing).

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

All other endpoints require authentication (token validation arrives in M3, so they currently return 401).

## Config (env vars)

| Var | Default |
|---|---|
| `DB_URL` | `jdbc:postgresql://localhost:5432/chat` |
| `DB_USERNAME` | `chat` |
| `DB_PASSWORD` | `chat` |
| `JWT_SECRET` | dev-only default; **set in any real environment**, must be >= 32 bytes |
| `JWT_TTL` | `1h` (Duration, e.g. `30m`) |
