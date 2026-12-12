-- V10: a deleted account (soft delete, rows kept) no longer holds its email.
-- Uniqueness now covers active users only: the functional key is NULL for deleted users, and a
-- UNIQUE index allows any number of NULLs. It keeps the column's case-insensitive collation.
-- Lookups (WHERE email = ? AND deleted_at IS NULL) use the plain index; MySQL only uses a
-- functional index for queries that repeat its expression.
ALTER TABLE users
    DROP INDEX uk_users_email,
    ADD UNIQUE INDEX uk_users_active_email ((CASE WHEN deleted_at IS NULL THEN email END)),
    ADD INDEX idx_users_email (email);
