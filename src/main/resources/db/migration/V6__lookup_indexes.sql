-- Indexes for lookups that scanned whole tables.

-- Every SES bounce, complaint and delivery event finds its email by message ID (SesEventService)
CREATE INDEX IF NOT EXISTS idx_email_queue_message_id
    ON email_queue (message_id) WHERE message_id IS NOT NULL;

-- After every batch the worker counts a campaign's emails still pending or sending (EmailQueueStore.finishIfDone)
CREATE INDEX IF NOT EXISTS idx_email_queue_campaign_status
    ON email_queue (campaign_id, status);

-- The primary key starts with recipient_list_id; lookups and cascading deletes by recipient need their own index
CREATE INDEX IF NOT EXISTS idx_recipient_list_members_recipient
    ON recipient_list_members (recipient_id);
