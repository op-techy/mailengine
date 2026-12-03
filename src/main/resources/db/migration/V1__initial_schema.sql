-- MailEngine schema. Squashed from the original V1-V26 migrations: a new database gets the same schema in one
-- step. Times are TIMESTAMP (without time zone) holding UTC, which is how Hibernate writes Instant values.

-- ── Users and one-time tokens ─────────────────────────────────────────────────

CREATE TABLE users (
    id                    BIGSERIAL PRIMARY KEY,
    name                  VARCHAR(255) NOT NULL,
    email                 VARCHAR(255) NOT NULL UNIQUE,
    password_hash         VARCHAR(255) NOT NULL,
    role                  VARCHAR(20)  NOT NULL CHECK (role IN ('admin', 'editor', 'viewer')),
    email_verified        BOOLEAN   DEFAULT false,
    must_change_pwd       BOOLEAN   DEFAULT false,
    -- users someone invited keep their accounts when that someone is deleted
    invited_by            BIGINT REFERENCES users (id) ON DELETE SET NULL,
    last_login            TIMESTAMP,
    created_at            TIMESTAMP DEFAULT NOW(),
    failed_login_attempts INTEGER   NOT NULL DEFAULT 0,
    locked_until          TIMESTAMP
);

-- Tokens are stored as the SHA-256 of what was emailed (see TokenHashing)
CREATE TABLE email_verification_tokens (
    id         BIGSERIAL PRIMARY KEY,
    token      VARCHAR(255) NOT NULL UNIQUE,
    user_id    BIGINT       NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    expires_at TIMESTAMP    NOT NULL,
    used       BOOLEAN      NOT NULL DEFAULT false
);

CREATE TABLE password_reset_tokens (
    id         BIGSERIAL PRIMARY KEY,
    token      VARCHAR(255) NOT NULL UNIQUE,
    user_id    BIGINT       NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    expires_at TIMESTAMP    NOT NULL,
    used       BOOLEAN      NOT NULL DEFAULT false
);

-- ── Templates ─────────────────────────────────────────────────────────────────

CREATE TABLE templates (
    id            BIGSERIAL PRIMARY KEY,
    name          VARCHAR(255) NOT NULL,
    category      VARCHAR(100),
    html_content  TEXT         NOT NULL,
    json_design   JSONB,
    thumbnail_url VARCHAR(500),
    -- content outlives the user who made it
    created_by    BIGINT REFERENCES users (id) ON DELETE SET NULL,
    created_at    TIMESTAMP DEFAULT NOW(),
    updated_at    TIMESTAMP DEFAULT NOW()
);

-- ── Recipients and lists ──────────────────────────────────────────────────────

CREATE TABLE recipient_lists (
    id              BIGSERIAL PRIMARY KEY,
    name            VARCHAR(255) NOT NULL,
    description     TEXT,
    recipient_count INTEGER   DEFAULT 0,
    created_at      TIMESTAMP DEFAULT NOW()
);

CREATE TABLE recipients (
    id            BIGSERIAL PRIMARY KEY,
    email         VARCHAR(255) NOT NULL UNIQUE,
    first_name    VARCHAR(255),
    last_name     VARCHAR(255),
    company       VARCHAR(255),
    custom_fields JSONB       DEFAULT '{}',
    status        VARCHAR(20) DEFAULT 'active' CHECK (status IN ('active', 'unsubscribed', 'bounced', 'complained')),
    created_at    TIMESTAMP   DEFAULT NOW()
);

CREATE TABLE recipient_list_members (
    recipient_list_id BIGINT REFERENCES recipient_lists (id) ON DELETE CASCADE,
    recipient_id      BIGINT REFERENCES recipients (id) ON DELETE CASCADE,
    PRIMARY KEY (recipient_list_id, recipient_id)
);

CREATE TABLE suppression_list (
    id         BIGSERIAL PRIMARY KEY,
    email      VARCHAR(255) NOT NULL UNIQUE,
    reason     VARCHAR(20),
    created_at TIMESTAMP DEFAULT NOW()
);

-- ── File imports ──────────────────────────────────────────────────────────────

CREATE TABLE file_uploads (
    id                BIGSERIAL PRIMARY KEY,
    -- a list's upload history goes with the list
    recipient_list_id BIGINT REFERENCES recipient_lists (id) ON DELETE CASCADE,
    file_name         VARCHAR(255),
    status            VARCHAR(20) DEFAULT 'processing',
    total_rows        INTEGER,
    imported_rows     INTEGER,
    skipped_rows      INTEGER,
    duplicate_rows    INTEGER,
    -- JSON, not JSONB: JSONB reorders keys, and the columns must stay in the file's order
    column_preview    JSON,
    column_mapping    JSONB,
    created_at        TIMESTAMP DEFAULT NOW()
);

-- The file of an upload whose columns need mapping (POST /api/uploads/{id}/map): deleted once imported, and
-- after a day if never mapped
CREATE TABLE pending_upload_files (
    upload_id  BIGINT PRIMARY KEY REFERENCES file_uploads (id) ON DELETE CASCADE,
    file_name  VARCHAR(255),
    content    BYTEA     NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT NOW()
);

-- ── Campaigns ─────────────────────────────────────────────────────────────────

CREATE TABLE campaigns (
    id                 BIGSERIAL PRIMARY KEY,
    name               VARCHAR(255) NOT NULL,
    subject_line       VARCHAR(500) NOT NULL,
    from_name          VARCHAR(255) NOT NULL,
    from_email         VARCHAR(255) NOT NULL,
    -- a template in use can't be deleted (TemplateService checks first and explains)
    template_id        BIGINT REFERENCES templates (id),
    status             VARCHAR(20) DEFAULT 'draft'
        CHECK (status IN ('draft', 'scheduled', 'sending', 'sent', 'cancelled', 'failed')),
    scheduled_at       TIMESTAMP,
    timezone           VARCHAR(50),
    sent_at            TIMESTAMP,
    created_by         BIGINT REFERENCES users (id) ON DELETE SET NULL,
    total_recipients   INTEGER   DEFAULT 0,
    total_sent         INTEGER   DEFAULT 0,
    total_delivered    INTEGER   DEFAULT 0,
    total_bounced      INTEGER   DEFAULT 0,
    total_opened       INTEGER   DEFAULT 0,
    total_clicked      INTEGER   DEFAULT 0,
    total_complained   INTEGER   DEFAULT 0,
    total_unsubscribed INTEGER   DEFAULT 0,
    created_at         TIMESTAMP DEFAULT NOW()
);

CREATE TABLE campaign_recipient_lists (
    campaign_id       BIGINT REFERENCES campaigns (id) ON DELETE CASCADE,
    -- a list in use can't be deleted (RecipientListService checks first and explains)
    recipient_list_id BIGINT REFERENCES recipient_lists (id),
    PRIMARY KEY (campaign_id, recipient_list_id)
);

CREATE TABLE campaign_jobs (
    id            BIGSERIAL PRIMARY KEY,
    campaign_id   BIGINT UNIQUE REFERENCES campaigns (id),
    status        VARCHAR(20) DEFAULT 'queued'
        CHECK (status IN ('queued', 'processing', 'paused', 'completed', 'failed', 'cancelled')),
    total_emails  INTEGER   DEFAULT 0,
    queued_count  INTEGER   DEFAULT 0,
    sent_count    INTEGER   DEFAULT 0,
    failed_count  INTEGER   DEFAULT 0,
    started_at    TIMESTAMP,
    completed_at  TIMESTAMP,
    error_message TEXT,
    created_at    TIMESTAMP DEFAULT NOW(),
    updated_at    TIMESTAMP DEFAULT NOW()
);

-- One row per email to send; workers claim rows by status and locked_until
CREATE TABLE email_queue (
    id            BIGSERIAL PRIMARY KEY,
    campaign_id   BIGINT REFERENCES campaigns (id),
    recipient_id  BIGINT REFERENCES recipients (id),
    to_email      VARCHAR(255) NOT NULL,
    html_content  TEXT         NOT NULL,
    subject_line  VARCHAR(500) NOT NULL,
    from_name     VARCHAR(255) NOT NULL,
    from_email    VARCHAR(255) NOT NULL,
    status        VARCHAR(20) DEFAULT 'pending' CHECK (status IN ('pending', 'sending', 'sent', 'failed')),
    attempts      INTEGER   DEFAULT 0,
    error_message TEXT,
    locked_until  TIMESTAMP,
    created_at    TIMESTAMP DEFAULT NOW(),
    sent_at       TIMESTAMP,
    pixel_token   VARCHAR(255) UNIQUE,
    click_token   VARCHAR(255) UNIQUE,
    unsub_token   VARCHAR(255) UNIQUE,
    message_id    VARCHAR(255)
);

CREATE INDEX idx_email_queue_status ON email_queue (status, locked_until);

-- ── Tracking and engagement ───────────────────────────────────────────────────

CREATE TABLE tracking_events (
    id             BIGSERIAL PRIMARY KEY,
    campaign_id    BIGINT REFERENCES campaigns (id),
    recipient_id   BIGINT REFERENCES recipients (id),
    event_type     VARCHAR(30) NOT NULL,
    link_url       TEXT,
    link_position  VARCHAR(50),
    ip_address     VARCHAR(45),
    geo_country    VARCHAR(5),
    geo_city       VARCHAR(100),
    device_type    VARCHAR(20),
    email_client   VARCHAR(50),
    os             VARCHAR(50),
    user_agent     TEXT,
    is_apple_proxy BOOLEAN   DEFAULT false,
    created_at     TIMESTAMP DEFAULT NOW()
);

CREATE INDEX idx_tracking_campaign ON tracking_events (campaign_id);
CREATE INDEX idx_tracking_recipient ON tracking_events (recipient_id);
CREATE INDEX idx_tracking_type ON tracking_events (event_type);

CREATE TABLE read_duration_events (
    id           BIGSERIAL PRIMARY KEY,
    campaign_id  BIGINT REFERENCES campaigns (id),
    recipient_id BIGINT REFERENCES recipients (id),
    checkpoint   INTEGER NOT NULL,
    source       VARCHAR(20),
    created_at   TIMESTAMP DEFAULT NOW()
);

CREATE TABLE engagement_scores (
    recipient_id      BIGINT PRIMARY KEY REFERENCES recipients (id),
    score             DECIMAL(5, 2) DEFAULT 0,
    category          VARCHAR(20),
    last_open_at      TIMESTAMP,
    last_click_at     TIMESTAMP,
    campaigns_sent    INTEGER   DEFAULT 0,
    campaigns_opened  INTEGER   DEFAULT 0,
    campaigns_clicked INTEGER   DEFAULT 0,
    updated_at        TIMESTAMP DEFAULT NOW()
);

-- ── Seed ──────────────────────────────────────────────────────────────────────

-- The first admin. Password: ChangeMe123! (BCrypt); it must be changed at first login.
INSERT INTO users (name, email, password_hash, role, email_verified, must_change_pwd)
VALUES ('Admin', 'admin@mailengine.internal', '$2a$10$5Y1P3x81Oypux6VObKy1bOKTLAfBAgnf69o8lHdzLQhXTSnUAeDFW',
        'admin', true, true);
