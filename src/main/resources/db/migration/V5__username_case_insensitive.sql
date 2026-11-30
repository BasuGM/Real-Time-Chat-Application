-- Usernames become case-insensitive unique. Fail loudly (instead of with an opaque index error)
-- if existing data already contains names that differ only by case.
DO $$
DECLARE
    conflicts TEXT;
BEGIN
    SELECT string_agg(names, '; ')
      INTO conflicts
      FROM (SELECT string_agg(username, ', ' ORDER BY username) AS names
              FROM users
             GROUP BY lower(username)
            HAVING count(*) > 1) d;
    IF conflicts IS NOT NULL THEN
        RAISE EXCEPTION 'V5 cannot be applied: usernames conflict case-insensitively, rename one of each group first: %', conflicts;
    END IF;
END $$;

ALTER TABLE users DROP CONSTRAINT uk_users_username;
CREATE UNIQUE INDEX uk_users_username_lower ON users (lower(username));
