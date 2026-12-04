-- When the temporary password from an invite or an admin reset stops working. Login refuses it after this time;
-- changing or resetting the password clears it. NULL means no expiry, which covers the seeded admin's first login.
ALTER TABLE users ADD COLUMN temp_password_expires_at TIMESTAMP;
