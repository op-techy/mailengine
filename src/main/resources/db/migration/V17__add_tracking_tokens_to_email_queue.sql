-- Adds unique tracking tokens to the email_queue table.
-- These tokens are generated when emails are queued and embedded
-- in the HTML so we can identify open, click, and unsubscribe events.

ALTER TABLE email_queue
    ADD COLUMN pixel_token VARCHAR(255) UNIQUE,
    ADD COLUMN click_token VARCHAR(255) UNIQUE,
    ADD COLUMN unsub_token VARCHAR(255) UNIQUE;