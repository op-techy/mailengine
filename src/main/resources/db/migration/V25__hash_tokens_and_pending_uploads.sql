-- One-time tokens are now stored as their SHA-256 (see TokenHashing). Tokens issued before this change were
-- stored as sent and could be read from the database; they are removed (a reset link lives one hour, so
-- anyone affected just asks for a new one).
DELETE FROM password_reset_tokens;
DELETE FROM email_verification_tokens;

-- An upload whose headers don't match email/first_name/last_name keeps its file here until the user maps
-- the columns (POST /api/uploads/{id}/map). Removed once imported, and after a day if never mapped.
CREATE TABLE pending_upload_files (
    upload_id  BIGINT PRIMARY KEY REFERENCES file_uploads (id) ON DELETE CASCADE,
    file_name  VARCHAR(255),
    content    BYTEA     NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT NOW()
);
