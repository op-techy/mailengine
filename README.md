# MailEngine

A self-hosted email marketing platform for sending bulk campaigns, tracking engagement, and analysing results. Built with Spring Boot 3.5 / Java 21 / PostgreSQL.

---

## Table of Contents

1. [What It Does](#what-it-does)
2. [Tech Stack](#tech-stack)
3. [Architecture](#architecture)
4. [Project Structure](#project-structure)
5. [Prerequisites](#prerequisites)
6. [Local Setup](#local-setup)
7. [Environment Variables](#environment-variables)
8. [Database](#database)
9. [Running the App](#running-the-app)
10. [Mock Email Mode](#mock-email-mode)
11. [API Reference](#api-reference)
12. [Core Concepts](#core-concepts)
    - [Campaign Send Pipeline](#campaign-send-pipeline)
    - [Email Tracking](#email-tracking)
    - [Webhook Events (AWS SNS)](#webhook-events-aws-sns)
    - [Analytics](#analytics)
    - [File Import](#file-import)
    - [Engagement Scoring](#engagement-scoring)
13. [Adding a New Feature](#adding-a-new-feature)
14. [Deployment](#deployment)

---

## What It Does

MailEngine lets you:

- Build and manage **recipient lists** (manually or via CSV / XLSX bulk import)
- Design **email templates** (raw HTML or visual editor JSON)
- Create **campaigns** and send or schedule them
- Track **opens, clicks, unsubscribes, bounces, and complaints** in real time
- View **analytics dashboards** broken down by device, geography, and link performance
- Score recipients by **engagement** using an RFM-style model

---

## Tech Stack

| Layer | Technology |
|---|---|
| Language | Java 21 |
| Framework | Spring Boot 3.5.13 |
| Build | Gradle 8 |
| Database | PostgreSQL |
| Migrations | Flyway |
| Auth | JWT (HMAC-SHA256 via jjwt 0.12) |
| ORM | Spring Data JPA / Hibernate |
| Email — primary | Resend REST API |
| Email — fallback 1 | AWS SES SDK v2 |
| Email — fallback 2 | SMTP (JavaMailSender) |
| File storage | AWS S3 |
| Bounce / complaint webhooks | AWS SNS → SES |
| IP geolocation | IPinfo API |
| User-Agent parsing | Yauaa 7.28 |
| CSV parsing | OpenCSV 5.9 |
| Excel parsing | Apache POI 5.5 |
| Rate limiting | Bucket4j 8.10 |
| Caching | Caffeine (Spring Cache) |
| API docs | SpringDoc / Swagger UI |

---

## Architecture

```
                         ┌─────────────────────────────────────┐
                         │           REST API (port 8080)      │
                         │                                     │
          JWT Auth ──►   │  Controllers (11 files)             │
                         │  GlobalExceptionHandler             │
                         └──────────────┬──────────────────────┘
                                        │
                         ┌──────────────▼──────────────────────┐
                         │           Service Layer             │
                         │                                     │
                         │  AuthService  CampaignService       │
                         │  CampaignSendingService             │
                         │  RecipientService  TrackingService  │
                         │  AnalyticsService  FileUploadService│
                         │  TemplateService   EmailService     │
                         └──────────────┬──────────────────────┘
                                        │
                  ┌─────────────────────┼──────────────────┐
                  │                     │                  │
      ┌───────────▼──────┐  ┌───────────▼──────┐  ┌───────▼────────┐
      │  Repository Layer │  │  EmailSender     │  │  External APIs │
      │  (Spring Data JPA)│  │  (Composite)     │  │                │
      │                  │  │  1. Resend        │  │  IPinfo        │
      │  PostgreSQL       │  │  2. AWS SES       │  │  Yauaa (UA)   │
      │  (Flyway schema)  │  │  3. SMTP          │  │  AWS S3        │
      └──────────────────┘  └──────────────────┘  └────────────────┘

Background:
  EmailSenderWorker  ──► polls email_queue every 3 s (SELECT … FOR UPDATE SKIP LOCKED)

Inbound webhooks:
  AWS SNS  ──►  POST /webhooks/ses  ──►  SesWebhookController

Public tracking (no auth):
  Email client  ──►  GET /track/open/{token}       (1×1 PNG pixel)
                ──►  GET /track/click/{token}      (302 redirect)
                ──►  GET /track/unsubscribe/{token} (HTML page)
```

---

## Project Structure

```
src/main/java/com/mailengine/mailengine/
├── config/           # Spring beans: AwsConfig, SecurityConfig, MailConfig, CorsConfig, OpenApiConfig
├── controller/       # REST controllers (one file per resource)
├── dto/
│   ├── request/      # Inbound JSON bodies
│   └── response/     # Outbound JSON bodies
├── entity/           # JPA entity classes (mapped to DB tables)
├── exception/        # Custom exceptions + GlobalExceptionHandler
├── repository/       # Spring Data JPA interfaces
├── security/         # JwtService, JwtAuthFilter
├── service/          # Business logic (one class per concern)
│   ├── email/        # EmailSender interface + Resend / SES / SMTP / Mock / Composite impls
└── worker/           # EmailSenderWorker (scheduled background task)

src/main/resources/
├── application.yaml          # All config (reads from environment variables)
├── db/migration/             # Flyway SQL migrations (V1 – V22)
└── templates/                # CSV / XLSX import templates served at /template/csv and /template/xlsx
```

---

## Prerequisites

Install these before running the project locally:

| Tool | Version | Notes |
|---|---|---|
| Java JDK | 21 | `java -version` to check |
| Gradle | 8 (wrapper included) | Use `./gradlew` — no global install needed |
| PostgreSQL | 14+ | Must have a running instance |
| Git | any | — |

**Optional but recommended for full functionality:**

| Tool | Why |
|---|---|
| Resend account | Primary email sending |
| AWS account | SES (email fallback), S3 (image storage), SNS (bounce/complaint webhooks) |
| IPinfo token | IP → country/city on open and click events |
| ngrok | Expose local server so AWS SNS and email tracking links work |

---

## Local Setup

### 1. Clone the repo

```bash
git clone <repo-url>
cd mailengine
```

### 2. Create the database

```bash
psql -U postgres
```

```sql
CREATE DATABASE mailengine;
CREATE USER mailengine_user WITH PASSWORD 'your-password';
GRANT ALL PRIVILEGES ON DATABASE mailengine TO mailengine_user;
\q
```

### 3. Set up environment variables

Copy the example file and fill in your values:

```bash
cp .env.example .env
```

Open `.env` and fill in at minimum the **required** variables (see [Environment Variables](#environment-variables) below). For local development you can skip AWS credentials by enabling mock email mode.

### 4. Generate a JWT secret

```bash
openssl rand -base64 32
```

Paste the output into `JWT_SECRET` in your `.env`.

### 5. Run the application

```bash
./gradlew bootRun
```

Flyway runs automatically on startup and applies all migrations in `src/main/resources/db/migration/`. The database schema will be created from scratch on first run.

### 6. Verify it started

```
http://localhost:8080/ready          → "OK"
http://localhost:8080/swagger-ui.html → API docs
```

### 7. Log in with the seeded admin account

Migration `V21` seeds a default admin user:

```
Email:    admin@mailengine.internal
Password: ChangeMe123!
```

> **The first thing you must do** is change this password. The account has `mustChangePwd = true`, which means the JWT filter blocks all endpoints except `POST /api/auth/change-password` until you do.

```bash
# 1. Log in
curl -X POST http://localhost:8080/api/auth/login \
  -H "Content-Type: application/json" \
  -d '{"email":"admin@mailengine.internal","password":"ChangeMe123!"}'

# 2. Change password (use the token from step 1)
curl -X POST http://localhost:8080/api/auth/change-password \
  -H "Authorization: Bearer <token>" \
  -H "Content-Type: application/json" \
  -d '{"currentPassword":"ChangeMe123!","newPassword":"YourNewPassword!"}'
```

---

## Environment Variables

The app reads all configuration from environment variables via `.env` (loaded by `spring-dotenv`). There is no `application-local.yaml` — `.env` is the only file you need to edit.

### Required (app will not start without these)

| Variable | Example | Description |
|---|---|---|
| `DB_HOST` | `localhost` | PostgreSQL host |
| `DB_PORT` | `5432` | PostgreSQL port |
| `DB_NAME` | `mailengine` | Database name |
| `DB_USERNAME` | `mailengine_user` | Database user |
| `DB_PASSWORD` | `secret` | Database password |
| `JWT_SECRET` | *(32-char base64 string)* | HMAC signing key for JWTs. Generate with `openssl rand -base64 32` |
| `JWT_EXPIRATION` | `86400000` | Token TTL in milliseconds (86400000 = 24 h) |
| `APP_BASE_URL` | `http://localhost:8080` | Base URL used to build tracking links inside emails. Must be publicly reachable by email clients. Use your ngrok URL locally. |

### Email sending

At least one of the three senders must be configured. The `CompositeEmailSender` tries them in order: Resend → SES → SMTP.

| Variable | Example | Description |
|---|---|---|
| `RESEND_API_KEY` | `re_xxxxxxxxxxxx` | Resend API key (primary sender) |
| `AWS_FROM_EMAIL` | `hello@yourdomain.com` | Verified sender address (used by SES and as fallback From) |
| `MAIL_HOST` | `smtp.resend.com` | SMTP host |
| `MAIL_PORT` | `587` | SMTP port (STARTTLS) |
| `MAIL_USERNAME` | `resend` | SMTP username |
| `MAIL_PASSWORD` | `re_xxxxxxxxxxxx` | SMTP password / API key |

### AWS

| Variable | Example | Description |
|---|---|---|
| `AWS_REGION` | `eu-north-1` | AWS region for SES and S3 |
| `AWS_ACCESS_KEY_ID` | `AKIA…` | IAM access key |
| `AWS_SECRET_ACCESS_KEY` | `…` | IAM secret key |
| `AWS_S3_BUCKET` | `mailengine-assets` | S3 bucket for template images and uploads |

### Optional enrichment

| Variable | Example | Description |
|---|---|---|
| `IPINFO_TOKEN` | `abc123def456` | IPinfo API token for IP → country/city lookup on tracking events |
| `SPRING_PROFILES_ACTIVE` | `mock-email` | Set to `mock-email` to log emails to console instead of sending them |

---

## Database

Schema is managed entirely by **Flyway**. Never edit the database by hand — add a new migration file instead.

### Migration files

```
src/main/resources/db/migration/
  V1__create_accounts.sql
  V2__create_users.sql
  V3__create_templates.sql
  V4__create_recipient_lists.sql
  V5__create_recipients.sql
  V6__create_recipient_list_members.sql
  V7__create_campaigns.sql
  V8__create_campaign_recipient_lists.sql
  V9__create_campaign_jobs.sql
  V10__create_tracking_events.sql
  V11__create_read_duration_events.sql
  V12__create_engagement_scores.sql
  V13__create_suppression_list.sql
  V14__create_file_uploads.sql
  V15__create_email_queue.sql
  V16__fix_ip_address.sql
  V17__add_tracking_tokens_to_email_queue.sql
  V18__add_login_lockout.sql
  V19__add_token_tables.sql
  V20__add_message_id_to_email_queue.sql
  V21__seed_admin.sql          ← seeds the default admin account
  V22__remove_multitenancy.sql ← dropped multi-tenant account_id columns
```

### Adding a migration

Create the next file in sequence:

```
src/main/resources/db/migration/V23__your_description.sql
```

Flyway applies it automatically on the next startup. **Never modify an already-applied migration** — Flyway checksums every file and will refuse to start if a previously applied file changes.

### Key tables

| Table | Purpose |
|---|---|
| `users` | Accounts with roles (admin / user), lockout state, mustChangePwd |
| `campaigns` | Campaign metadata + aggregate stat counters |
| `email_queue` | One row per recipient per campaign; drives the send worker |
| `tracking_events` | Every open / click / unsubscribe / bounce / complaint event |
| `recipients` | Contact records |
| `recipient_lists` | Named groups of recipients |
| `suppression_list` | Emails that must never be sent to again (bounces, complaints, unsubscribes) |
| `campaign_jobs` | Tracks the progress of an in-flight send (sentCount, failedCount, status) |
| `engagement_scores` | Per-recipient RFM engagement score, refreshed nightly |
| `file_uploads` | Tracks async CSV/XLSX import jobs |
| `templates` | HTML email templates with optional JSON visual-editor state |

---

## Running the App

### Development

```bash
./gradlew bootRun
```

Spring DevTools is on the classpath — the app will restart automatically when you recompile.

### Build a JAR

```bash
./gradlew bootJar
java -jar build/libs/mailengine-0.0.1-SNAPSHOT.jar
```

### Run tests

```bash
./gradlew test
```

---

## Mock Email Mode

To develop without real email infrastructure, set:

```
SPRING_PROFILES_ACTIVE=mock-email
```

This activates `MockEmailSender`, which logs every outbound email to the console (to address, subject, first 200 characters of HTML body) and returns a synthetic `mock-{UUID}` message ID. No external service is called.

All other functionality (queueing, tracking, analytics) works identically in this mode.

---

## API Reference

Full interactive docs are available at `http://localhost:8080/swagger-ui.html` once the app is running. All endpoints (except those listed as public) require:

```
Authorization: Bearer <jwt-token>
```

### Auth — `/api/auth`

| Method | Path | Auth | Description |
|---|---|---|---|
| POST | `/login` | — | Returns JWT token + `mustChangePassword` flag |
| POST | `/change-password` | JWT | Changes password; clears `mustChangePassword` |
| POST | `/forgot-password` | — | Sends password reset email (always 200 — no user enumeration) |
| POST | `/reset-password` | — | Consumes single-use token, sets new password |
| GET/POST | `/verify-email` | — | Verifies email address via one-time token |

### Users — `/api/users` (admin only for mutations)

| Method | Path | Description |
|---|---|---|
| GET | `/` | List all users |
| POST | `/invite` | Invite a new user (temp password emailed, mustChangePwd = true) |
| PUT | `/{id}/role` | Update a user's role (cannot change own role) |
| DELETE | `/{id}` | Delete a user (cannot delete self) |
| POST | `/{id}/reset-password` | Admin-generates a new temp password for a user |

### Campaigns — `/api/campaigns`

| Method | Path | Description |
|---|---|---|
| GET | `/` | Paginated list; optional `?status=` filter |
| POST | `/` | Create a campaign (starts as DRAFT) |
| GET | `/{id}` | Get campaign details + counters |
| PUT | `/{id}` | Update (DRAFT only) |
| DELETE | `/{id}` | Delete (DRAFT only) |
| POST | `/{id}/schedule` | Schedule for a future time |
| POST | `/{id}/send` | Start the send pipeline immediately |
| POST | `/{id}/test` | Send a preview to a list of test email addresses |
| GET | `/{id}/job-status` | Poll send progress: progress %, ETA, sent/failed counts |
| POST | `/{id}/pause` | Pause an in-progress send |
| POST | `/{id}/resume` | Resume a paused send |

### Recipient Lists — `/api/recipient-lists`

| Method | Path | Description |
|---|---|---|
| GET | `/` | All lists |
| POST | `/` | Create a list |
| PUT | `/{id}` | Rename / update description |
| DELETE | `/{id}` | Delete a list |
| GET | `/{id}/export` | Download all recipients as CSV |
| GET | `/{listId}/recipients` | Paginated recipients with optional `?search=` |
| POST | `/{listId}/upload` | Upload CSV or XLSX file (202, async — returns uploadId) |
| GET | `/template/csv` | Download the CSV import template |
| GET | `/template/xlsx` | Download the XLSX import template |

### Uploads — `/api/uploads`

| Method | Path | Description |
|---|---|---|
| GET | `/{uploadId}/status` | Poll file import progress and stats |
| POST | `/{uploadId}/map` | Apply column mapping after initial upload |

### Templates — `/api/templates`

| Method | Path | Description |
|---|---|---|
| GET | `/` | Paginated list; optional `?category=` filter |
| POST | `/` | Create a template |
| GET | `/{id}` | Get template |
| PUT | `/{id}` | Update template |
| DELETE | `/{id}` | Delete template |
| POST | `/{id}/duplicate` | Clone template (appends " (Copy)") |
| POST | `/upload-html` | Parse a raw `.html` file, returns the HTML string |

### Image Upload — `/api/upload`

| Method | Path | Description |
|---|---|---|
| POST | `/image` | Upload an image to S3, returns `{url}` |

### Analytics — `/api/analytics`

| Method | Path | Description |
|---|---|---|
| GET | `/campaigns/{id}/overview` | Open/click/bounce/unsub rates + totals |
| GET | `/campaigns/{id}/timeline` | Hourly engagement curve |
| GET | `/campaigns/{id}/links` | Per-link click count and unique click rate |
| GET | `/campaigns/{id}/devices` | Breakdown by device type, OS, email client |
| GET | `/campaigns/{id}/geography` | Breakdown by country and city |
| GET | `/engagement-scores` | All recipient engagement scores |
| POST | `/engagement-scores/refresh` | Manually trigger score recalculation |

### Tracking — `/track` (public, no auth)

| Method | Path | Description |
|---|---|---|
| GET | `/open/{pixelToken}` | Called by email clients loading the 1×1 pixel |
| GET | `/click/{clickToken}` | Logs click, redirects to original URL |
| GET | `/unsubscribe/{unsubToken}` | Marks recipient unsubscribed, returns HTML confirmation |

### Webhooks — `/webhooks` (public, no auth)

| Method | Path | Description |
|---|---|---|
| POST | `/ses` | Receives SNS notifications for delivery, bounce, complaint events |

---

## Core Concepts

### Campaign Send Pipeline

When you call `POST /api/campaigns/{id}/send`, this is what happens:

```
1. Validate
   └─ Campaign must be DRAFT or SCHEDULED
   └─ Campaign must have a template assigned

2. Collect eligible recipients
   └─ Join: campaign → recipient lists → list members → recipients
   └─ Filter: recipient.status = ACTIVE only
   └─ Exclude: any email present in suppression_list
   └─ Deduplicate: by email address across lists

3. Personalise HTML  (for each recipient)
   └─ Replace merge tags:  {{first_name}}  {{last_name}}  {{email}}  {{company}}
   └─ Rewrite links:       href="https://..."
                           → href="/track/click/{clickToken}?t={base64url(originalUrl)}"
                           (skips mailto:, #anchors, already-tracked links)
   └─ Inject unsubscribe:  replaces {{unsubscribe_url}}  or appends link before </body>
   └─ Inject open pixel:   <img src="/track/open/{pixelToken}?cb={ts}" />  before </body>

4. Queue emails
   └─ Insert one email_queue row per recipient (status = PENDING)
   └─ Each row gets three unique UUID tokens: pixelToken, clickToken, unsubToken

5. Update state
   └─ campaign.status = SENDING
   └─ campaign.totalRecipients = count
   └─ Create campaign_job (status = PROCESSING, totalEmails = count)
```

The background worker (`EmailSenderWorker`) then picks up from the queue:

```
Every 3 seconds:
  SELECT * FROM email_queue
  WHERE status = 'pending'
  AND (locked_until IS NULL OR locked_until < NOW())
  LIMIT 20
  FOR UPDATE SKIP LOCKED          ← safe for multiple concurrent workers

  For each row:
    If campaign is PAUSED → skip
    Send via CompositeEmailSender (Resend → SES → SMTP)

    Success → status = SENT, store SES messageId (for webhook correlation)
    Failure → increment attempts
              attempts < 3: status = PENDING, retry with exponential backoff
                            (2 min → 4 min → 6 min)
              attempts ≥ 3: status = FAILED

  Update campaign_job counters atomically (SQL INCREMENT)
  If 0 pending rows remain → job.status = COMPLETED
```

### Email Tracking

Every email contains three invisible tracking mechanisms:

**Open tracking** — a 1×1 transparent PNG pixel:
```html
<img src="{APP_BASE_URL}/track/open/{pixelToken}?cb=1234567890" width="1" height="1" />
```
When the email client loads this image, `TrackingService.handleOpen()` fires:
- Resolves campaign + recipient from `pixelToken`
- Extracts IP from `X-Forwarded-For` → calls IPinfo for country/city
- Parses User-Agent via Yauaa for device type, OS, email client
- Sets `isAppleProxy = true` if the User-Agent contains "Apple" and "Mail" (iOS Mail's privacy prefetch — these opens are flagged so you can filter them from open rates)
- Saves a `TrackingEvent(type=open)`
- Returns the 67-byte PNG so the email renders normally

**Click tracking** — every link is rewritten:
```html
<!-- Original -->
<a href="https://yoursite.com/pricing">See pricing</a>

<!-- After personalisation -->
<a href="{APP_BASE_URL}/track/click/{clickToken}?t=aHR0cHM6Ly95b3Vyc2l0ZS5jb20vcHJpY2luZw==">See pricing</a>
```
The `?t=` value is the original URL base64url-encoded. On click: log event → 302 redirect → recipient lands on original URL. Transparent to the recipient.

**Unsubscribe tracking** — a link injected near the bottom of every email:
```
{APP_BASE_URL}/track/unsubscribe/{unsubToken}
```
On click: `recipient.status = UNSUBSCRIBED` → add to `suppression_list` → return HTML confirmation page.

> `APP_BASE_URL` must be publicly reachable by real email clients. Set it to your ngrok URL during local development.

### Webhook Events (AWS SNS)

AWS SES can publish delivery events to an SNS topic which forwards them as HTTP POSTs to `/webhooks/ses`. This is the only way to receive **bounce** and **complaint** notifications.

Setup (one-time in AWS console):
1. Create an SNS topic
2. Add an HTTP subscription pointing to `{APP_BASE_URL}/webhooks/ses`
3. Set the SNS topic as the SES notification destination for Bounces and Complaints

On each webhook:
- The controller verifies the AWS SNS signature to prevent spoofing
- Events are correlated to the right campaign + recipient via `email_queue.message_id` (the SES message ID stored when each email is sent)
- **Bounce** → `recipient.status = BOUNCED`, add to `suppression_list`
- **Complaint** → `recipient.status = COMPLAINED`, add to `suppression_list`
- **Delivery** → increment `campaign.totalDelivered`

Once an email is in the suppression list it can never be imported or sent to again.

### Analytics

`AnalyticsService` aggregates `tracking_events` rows on demand. Results are cached with Caffeine (5-minute TTL) to avoid repeated expensive queries.

| Endpoint | How it's calculated |
|---|---|
| Overview rates | `openRate = opens / delivered × 100` (rounded to 2 dp) |
| Timeline | `DATE_TRUNC('hour', created_at)` buckets, one row per hour |
| Link performance | Group by `link_url`, count total + `COUNT(DISTINCT recipient_id)` for uniques |
| Device breakdown | Group by `device_type`, count opens and clicks, calculate `%` of total |
| Geography | Group by `geo_country`, `geo_city`, count opens and clicks |

### File Import

`POST /api/recipient-lists/{listId}/upload` accepts a CSV or XLSX file (max 10 MB). The response is immediate (HTTP 202) — processing happens asynchronously via `@Async`.

Poll `GET /api/uploads/{uploadId}/status` for progress.

Per-row import logic:

```
1. Skip if email is blank                → stats.skipped++
2. Normalise email to lowercase
3. Skip if email is in suppression_list  → stats.skipped++
4. If recipient already exists:
   a. If status is UNSUBSCRIBED or BOUNCED → skip
   b. If not already in this list → add membership  → stats.imported++
   c. If already in this list → stats.duplicates++
5. If new email → create Recipient + add to list    → stats.imported++
```

Import templates (with the correct column headers) are downloadable at:
- `GET /api/recipient-lists/template/csv`
- `GET /api/recipient-lists/template/xlsx`

### Engagement Scoring

`EngagementScoreService` runs a scheduled job every night at 02:00 and recalculates a score (0–100) for every recipient using an RFM-style model:

```
recencyScore   = (1 − min(daysSinceLastOpen, 90) / 90) × 40   (max 40 pts)
frequencyScore = min(opened / sent, 1)                × 30   (max 30 pts)
clickScore     = min(clicked / opened, 1)             × 30   (max 30 pts)

total = recencyScore + frequencyScore + clickScore

Categories:
  ≥ 70  → "high"
  ≥ 40  → "medium"
  > 0   → "low"
  = 0   → "inactive"
```

Scores can also be refreshed manually via `POST /api/analytics/engagement-scores/refresh`.

---

## Adding a New Feature

The typical pattern for adding a new resource (e.g. "Tags"):

### 1. Database migration

```sql
-- src/main/resources/db/migration/V23__create_tags.sql
CREATE TABLE tags (
    id BIGSERIAL PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    created_at TIMESTAMP DEFAULT NOW()
);
```

### 2. Entity

```java
// src/.../entity/Tag.java
@Entity
@Table(name = "tags")
@Data @NoArgsConstructor
public class Tag {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private String name;
    private Instant createdAt;
}
```

### 3. Repository

```java
// src/.../repository/TagRepository.java
public interface TagRepository extends JpaRepository<Tag, Long> {
    Optional<Tag> findByName(String name);
}
```

### 4. DTOs

```java
// dto/request/CreateTagRequest.java
public record CreateTagRequest(@NotBlank String name) {}

// dto/response/TagResponse.java
public record TagResponse(Long id, String name, Instant createdAt) {}
```

### 5. Service

```java
@Service
@RequiredArgsConstructor
public class TagService {
    private final TagRepository tagRepository;

    @Transactional(readOnly = true)
    public List<TagResponse> getTags() { ... }

    @Transactional
    public TagResponse createTag(CreateTagRequest req) { ... }
}
```

### 6. Controller

```java
@RestController
@RequestMapping("/api/tags")
@RequiredArgsConstructor
public class TagController {
    private final TagService tagService;

    @GetMapping
    public ResponseEntity<List<TagResponse>> getTags() { ... }

    @PostMapping
    public ResponseEntity<TagResponse> createTag(@Valid @RequestBody CreateTagRequest req) { ... }
}
```

### 7. Exception handling

Use the existing custom exceptions — no new classes needed in most cases:
- `ResourceNotFoundException` → 404
- `ConflictException` → 409
- `BadRequestException` → 400

`GlobalExceptionHandler` catches them automatically.

---

## Deployment

### Required infrastructure

| Service | Purpose |
|---|---|
| PostgreSQL instance | Primary database |
| Resend account | Email sending (recommended primary) |
| AWS SES | Email sending fallback + bounce/complaint webhooks |
| AWS S3 | Template image and file storage |
| AWS SNS | Forwards SES events to `/webhooks/ses` |
| IPinfo | IP geolocation on tracking events |

### Key configuration for production

1. **`APP_BASE_URL`** — Set to your public domain (`https://api.yourdomain.com`). This URL is baked into every tracking link inside sent emails. If it changes after sending, existing tracking links break.

2. **`JWT_SECRET`** — Must be at minimum 32 characters. Rotate it only during a maintenance window (all existing tokens become invalid).

3. **CORS** — `application.yaml` currently allows all origins. Restrict `spring.mvc.cors.allowed-origins` to your frontend domain before going to production.

4. **Logging levels** — `application.yaml` has verbose DEBUG logging enabled for Spring Security, Web, and Data layers. Set these to `INFO` or `WARN` in production to avoid log volume and potential token leakage.

5. **`server.forward-headers-strategy: native`** — Already configured. This ensures `X-Forwarded-For` and `X-Forwarded-Proto` are trusted when running behind a reverse proxy (Railway, Heroku, nginx, etc.).

### Environment variable checklist for production

```
DB_HOST, DB_PORT, DB_NAME, DB_USERNAME, DB_PASSWORD
JWT_SECRET, JWT_EXPIRATION
APP_BASE_URL
RESEND_API_KEY  (or MAIL_HOST/MAIL_PORT/MAIL_USERNAME/MAIL_PASSWORD for SMTP)
AWS_REGION, AWS_ACCESS_KEY_ID, AWS_SECRET_ACCESS_KEY
AWS_FROM_EMAIL, AWS_S3_BUCKET
IPINFO_TOKEN
```

### Health check endpoint

```
GET /ready → 200 "OK"
```

Use this for load balancer and container orchestration health checks.
