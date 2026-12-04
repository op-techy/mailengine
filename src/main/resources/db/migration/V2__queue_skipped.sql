-- An email whose recipient opted out (unsubscribe, bounce, complaint) after it was queued is not sent but
-- marked 'skipped' by the worker, and counted on the campaign's job.
ALTER TABLE email_queue DROP CONSTRAINT email_queue_status_check;
ALTER TABLE email_queue ADD CONSTRAINT email_queue_status_check
    CHECK (status IN ('pending', 'sending', 'sent', 'failed', 'skipped'));

ALTER TABLE campaign_jobs ADD COLUMN skipped_count INTEGER DEFAULT 0;
