-- V21 seeded the admin with a BCrypt hash that does not match the documented password
-- 'ChangeMe123!', so a fresh install had no way to log in.
-- Only the untouched seed hash is replaced: an admin whose password was already set some other
-- way (e.g. by hand in the database) keeps it.
UPDATE users
SET password_hash = '$2a$10$5Y1P3x81Oypux6VObKy1bOKTLAfBAgnf69o8lHdzLQhXTSnUAeDFW'
WHERE email = 'admin@mailengine.internal'
  AND password_hash = '$2a$10$92IXUNpkjO0rOQ5byMi.Ye4oKoEa3Ro9llC/.og/at2uheWG/igi.';
