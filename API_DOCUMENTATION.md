# API

Base URL `http://localhost:8080`. JSON everywhere. Interactive docs: `/swagger-ui/index.html`.

| Method | Path | Auth | Success |
|---|---|---|---|
| POST | `/api/auth/register` | none | 201 `{id, username, email, createdAt}` |
| POST | `/api/auth/login` | none | 200 `{accessToken, tokenType: "Bearer", expiresIn}` |
| GET | `/api/users/me` | Bearer JWT | 200 `{id, username, email, createdAt}` |

Register body: `{"username","email","password"}`. Login body: `{"email","password"}`.
Send the token as `Authorization: Bearer <accessToken>`.

## Errors

All errors are RFC 9457 `application/problem+json`: `{"status","title","detail"}` (validation errors add `errors`).

| Status | When | detail |
|---|---|---|
| 400 | validation / malformed JSON | `Validation failed` / `Malformed JSON request` |
| 401 | login failed | `Invalid email or password` |
| 401 | no token on a protected path | `Authentication required` |
| 401 | bad signature, wrong issuer, expired or malformed token | `Invalid or expired token` |
| 403 | authenticated but not allowed (no roles yet) | `Access denied` |
| 404 | token valid but user no longer exists | `User not found` |
| 409 | duplicate username / email | `Username is already taken` / `Email is already registered` |

401 responses carry `WWW-Authenticate: Bearer`; a rejected token adds `error="invalid_token"`.
Note: a malformed `Authorization: Bearer ...` header is rejected with 401 even on public endpoints such as login.
