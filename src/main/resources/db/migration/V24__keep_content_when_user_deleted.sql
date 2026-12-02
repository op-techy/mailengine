-- Deleting a user failed (foreign key violation, shown as a 409) as soon as they had created a template or a
-- campaign. Their templates and campaigns now stay and simply lose their creator.
ALTER TABLE templates
    DROP CONSTRAINT templates_created_by_fkey,
    ADD CONSTRAINT templates_created_by_fkey FOREIGN KEY (created_by) REFERENCES users (id) ON DELETE SET NULL;

ALTER TABLE campaigns
    DROP CONSTRAINT campaigns_created_by_fkey,
    ADD CONSTRAINT campaigns_created_by_fkey FOREIGN KEY (created_by) REFERENCES users (id) ON DELETE SET NULL;

-- Users this user invited keep their accounts too (UserService also clears it, this makes it hold everywhere)
ALTER TABLE users
    DROP CONSTRAINT users_invited_by_fkey,
    ADD CONSTRAINT users_invited_by_fkey FOREIGN KEY (invited_by) REFERENCES users (id) ON DELETE SET NULL;
