-- JSONB reorders object keys, so an upload's columns came back out of file order (the mapping screen showed
-- them shuffled). JSON keeps the text as written, so the order is kept.
ALTER TABLE file_uploads
    ALTER COLUMN column_preview TYPE JSON USING column_preview::json;

-- Deleting a recipient list failed (409) once anything had been uploaded to it: its upload history now goes
-- with it (and any file still waiting for a column mapping, through pending_upload_files' own cascade).
ALTER TABLE file_uploads
    DROP CONSTRAINT file_uploads_recipient_list_id_fkey,
    ADD CONSTRAINT file_uploads_recipient_list_id_fkey
        FOREIGN KEY (recipient_list_id) REFERENCES recipient_lists (id) ON DELETE CASCADE;
