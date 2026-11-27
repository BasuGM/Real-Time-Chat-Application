# Chat App

Real-time chat backend (Spring Boot 4.2, Java 21, PostgreSQL). Milestone 1: project setup + user registration.

## Run

```bash
docker compose up -d          # Postgres 16 on :5432 (db: chat)
./mvnw spring-boot:run        # app on :8080
./mvnw test                   # unit + integration tests (integration tests need Docker)
```

- Swagger UI: http://localhost:8080/swagger-ui/index.html
- Register: `POST /api/auth/register` with `{"username","email","password"}`

## Config (env vars)

| Var | Default |
|---|---|
| `DB_URL` | `jdbc:postgresql://localhost:5432/chat` |
| `DB_USERNAME` | `chat` |
| `DB_PASSWORD` | `chat` |
