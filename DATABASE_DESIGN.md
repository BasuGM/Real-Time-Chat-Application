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

## room_members (V3)
| Column | Type | Notes |
|---|---|---|
| room_id | UUID | NOT NULL, FK -> chat_rooms(id) `ON DELETE CASCADE` |
| user_id | UUID | NOT NULL, FK -> users(id) `ON DELETE CASCADE` |
| joined_at | TIMESTAMPTZ | NOT NULL, default `now()` |

- **Composite PK `(room_id, user_id)`**: a user can be in a room at most once, enforced by the DB. The PK index also serves "members of a room" (leading column `room_id`) and membership checks.
- `idx_room_members_user` on `(user_id)`: serves "rooms of a user" (the PK cannot, its leading column is `room_id`).
- **Cascade**: deleting a room or a user removes their membership rows, so there are no orphans.
- **Backfill**: V3 inserts `(id, created_by, created_at)` for every existing `chat_rooms` row, so existing creators become members.

## Why `lower(name)`
A plain UNIQUE on `name` would allow both "General" and "general", which look identical to users.
A unique expression index on `lower(name)` enforces case-insensitive uniqueness in the DB (race-free),
while keeping the original casing for display. Alternative `citext` needs an extension; this needs none.
The service catches the violation and maps it by constraint name (`uk_chat_rooms_name_lower`).
