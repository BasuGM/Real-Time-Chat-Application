# Learning Notes

## BCrypt
Adaptive, salted password hash. The salt is embedded in the output (`$2a$10$...`, 60 chars), so no separate salt column. Default strength 10 = 2^10 rounds; raise it as hardware gets faster. Never reversible; verify with `matches(raw, hash)`.

## Why only spring-security-crypto
It gives `BCryptPasswordEncoder` without pulling in the full security filter chain (which would lock every endpoint behind auth by default). We add `spring-boot-starter-security` when we implement login/JWT.

## 72-byte limit
BCrypt only uses the first 72 bytes of input. Longer passwords are silently truncated (or rejected in newer versions), so we cap the password at 72 characters. Note: multi-byte UTF-8 characters could still exceed 72 *bytes*.

## Email normalisation
Emails are trimmed and lowercased before saving so `Alice@X.com` and `alice@x.com` collide on the unique constraint. Uniqueness is enforced by the DB, not a pre-check (`existsBy` is racy); we catch `DataIntegrityViolationException` and read the constraint name. `register` is not `@Transactional` so the flush fails inside our try/catch.

## UUID ids
Non-guessable, no sequence to coordinate, safe to expose in URLs, and can be generated outside the DB. Trade-off: larger index than a bigint and random (non-sequential) v4 values fragment B-tree indexes.

## SecurityFilterChain
Spring Security is a chain of servlet filters; the `SecurityFilterChain` bean declares which requests are public (`permitAll`) and which need authentication (`anyRequest().authenticated()`). Adding the starter locks everything down by default, so the bean is where we opt specific paths out. The default `Customizer`s for form login / basic auth are disabled since this is a JSON API.

## Stateless + CSRF
STATELESS means no HttpSession: every request must carry its own credentials (the JWT). CSRF attacks rely on the browser auto-attaching cookies/session; with a bearer token in an `Authorization` header that the client adds explicitly, there is nothing for an attacker's page to ride, so CSRF protection is disabled.

## JWT structure and HS256
`header.payload.signature`, each base64url. Header: `{"alg":"HS256"}`. Payload (claims): `iss`, `sub` (user id), `iat`, `exp`, plus custom `username`. HS256 = HMAC-SHA256 with one shared secret (>= 32 bytes) used to both sign and verify. The payload is only encoded, NOT encrypted: anyone can read it, so no secrets in claims. Tampering breaks the signature; `exp` is checked on decode.

## Timing-safe login
If an unknown email returned instantly while a known one ran BCrypt (~100ms), response time would reveal which emails are registered. For unknown emails we still run `matches` against a dummy BCrypt hash, and both failure paths throw the same exception with the same message ("Invalid email or password").
