# Database design

PostgreSQL 16; schema owned by Flyway (`src/main/resources/db/migration`), Hibernate runs with `ddl-auto: validate`.

## users (V1)
| Column | Type | Notes |
|---|---|---|
| id | UUID | PK |
| username | VARCHAR(30) | NOT NULL, `uk_users_username` UNIQUE |
| email | VARCHAR(254) | NOT NULL, `uk_users_email` UNIQUE (stored lowercased) |
| password_hash | VARCHAR(60) | NOT NULL, BCrypt |
| created_at | TIMESTAMPTZ | NOT NULL, default `now()` |

## chat_rooms (V2)
| Column | Type | Notes |
|---|---|---|
| id | UUID | PK |
| name | VARCHAR(50) | NOT NULL |
| created_by | UUID | NOT NULL, FK `fk_chat_rooms_created_by` -> users(id) |
| created_at | TIMESTAMPTZ | NOT NULL, default `now()` |

Indexes:
- `uk_chat_rooms_name_lower` UNIQUE on `lower(name)`: room names are unique case-insensitively.
- `idx_chat_rooms_created_at` on `created_at DESC`: serves the default "newest first" listing.

## Why `lower(name)`
A plain UNIQUE on `name` would allow both "General" and "general", which look identical to users.
A unique expression index on `lower(name)` enforces case-insensitive uniqueness in the DB (race-free),
while keeping the original casing for display. Alternative `citext` needs an extension; this needs none.
The service catches the violation and maps it by constraint name (`uk_chat_rooms_name_lower`).
