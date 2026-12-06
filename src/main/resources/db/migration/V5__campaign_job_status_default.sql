-- The app creates every job as 'processing' and its JobStatus has no 'queued', so a row that took the old default
-- could not be loaded. The CHECK constraint still allows the values no version of the app has written.
ALTER TABLE campaign_jobs ALTER COLUMN status SET DEFAULT 'processing';
