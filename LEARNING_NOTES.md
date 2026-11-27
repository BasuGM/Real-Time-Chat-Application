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
