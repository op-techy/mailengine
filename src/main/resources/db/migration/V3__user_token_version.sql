-- Bumped whenever a user's password changes (change, forgot/reset, admin reset). Every JWT carries the version it
-- was issued with in its "ver" claim, and a token behind the user's current version is refused: changing a password
-- signs that user out everywhere.
ALTER TABLE users ADD COLUMN token_version INTEGER NOT NULL DEFAULT 0;
