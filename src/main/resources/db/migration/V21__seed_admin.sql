-- Seed the single internal admin account
INSERT INTO accounts (company_name)
VALUES ('MailEngine Internal')
ON CONFLICT DO NOTHING;

-- Seed the admin user (password = ChangeMe123!)
-- BCrypt hash of 'ChangeMe123!'
INSERT INTO users (name, email, password_hash, role, email_verified, must_change_pwd, account_id)
VALUES (
           'Admin',
           'admin@mailengine.internal',
           '$2a$10$92IXUNpkjO0rOQ5byMi.Ye4oKoEa3Ro9llC/.og/at2uheWG/igi.',
           'admin',
           true,
           true,
           (SELECT id FROM accounts WHERE company_name = 'MailEngine Internal' LIMIT 1)
       )
ON CONFLICT (email) DO NOTHING;