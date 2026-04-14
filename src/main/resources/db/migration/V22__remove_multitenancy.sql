-- Drop account_id from all tables
ALTER TABLE templates DROP COLUMN IF EXISTS account_id;
ALTER TABLE recipient_lists DROP COLUMN IF EXISTS account_id;
ALTER TABLE recipients DROP COLUMN IF EXISTS account_id;
ALTER TABLE suppression_list DROP COLUMN IF EXISTS account_id;
ALTER TABLE file_uploads DROP COLUMN IF EXISTS account_id;
ALTER TABLE campaigns DROP COLUMN IF EXISTS account_id;
ALTER TABLE engagement_scores DROP COLUMN IF EXISTS account_id;

-- Fix unique constraints scoped to account
ALTER TABLE recipients DROP CONSTRAINT IF EXISTS recipients_account_id_email_key;
ALTER TABLE recipients ADD CONSTRAINT recipients_email_key UNIQUE (email);

ALTER TABLE suppression_list DROP CONSTRAINT IF EXISTS suppression_list_account_id_email_key;
ALTER TABLE suppression_list ADD CONSTRAINT suppression_list_email_key UNIQUE (email);

-- Drop account_id from users
ALTER TABLE users DROP COLUMN IF EXISTS account_id;

-- Drop accounts table
DROP TABLE IF EXISTS accounts;