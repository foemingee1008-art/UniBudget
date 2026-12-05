# UniBudget

**Know what you can really spend before you buy.**

UniBudget is a budgeting app for Malaysian university students. It doesn't block your spending. Instead, it
shows how a planned purchase affects the money you can spend freely (your **flexible balance**) and your
savings goals, so you can decide for yourself.

> Hackathon MVP. This repository holds the **backend** (Java, Spring Boot). The Android app is built with
> Flutter by the frontend team in a separate project.

---

## Why UniBudget

A student's bank balance is misleading. Part of it is already promised: rent and food still to pay this month,
an emergency cushion, money set aside for a trip or a laptop, and a Spotify renewal next week. UniBudget
subtracts all of that and shows what's actually free:

```
Flexible balance = current balance
                 − essential expenses still to pay this month
                 − emergency reserve
                 − money reserved for your goals
                 − upcoming subscription renewals you chose to reserve
```

Example: RM850 in the bank, with RM280 of essentials still due, a RM100 emergency reserve and RM150 saved toward a
goal, leaves **RM320 flexible**. Ask "what if I spend RM120?" and UniBudget shows RM320 → RM200, without
recording anything.

A negative flexible balance is allowed. It's an honest warning, not an error.

## Features

| Area | What you can do |
|---|---|
| **Onboarding** | Enter your balance, monthly income, essential expenses, an emergency reserve and a first goal. |
| **Transactions** | Add expenses, income, refunds and transfers. Nothing touches your balance until you confirm it. |
| **Inbox** | Review drafts before saving them; possible duplicates are flagged. |
| **Smart Voice Recorder** | Say "nasi lemak RM6 and Grab RM10": the speech becomes editable drafts. |
| **Receipt and screenshot scan** | Photograph a receipt or e-wallet payment and get a draft with the total, date and category. |
| **TNG history import** | Import past Touch 'n Go eWallet history for reports, without changing your current cash. |
| **Plans and goals** | Save toward goals with a funding queue: pin, reorder, pause, add or release money. |
| **Dashboard** | Balance, flexible balance, today's and this month's spending. |
| **Reports and forecast** | Weekly and monthly breakdowns, plus a month-end forecast. |
| **What-if simulator** | See the effect of a purchase or extra income before it happens. Read-only. |
| **Subscriptions** | Track recurring bills, see monthly and yearly cost, and reserve upcoming renewals. |
| **AI copilot** | Ask "How is my spending?" in English, Bahasa Melayu or Chinese. |
| **Category suggestions** | A category is suggested for each transaction. |
| **Account** | Password reset with an emailed 6-digit code, profile picture, preferences, support tickets. |

## How to use the app

1. **Install** the UniBudget APK on an Android phone. The frontend team provides it; allow "install unknown
   apps" when Android asks.
2. **Register** with your email and a password.
3. **Onboard:** enter your current balance, essential expenses still due this month, an emergency reserve and a
   savings goal. The dashboard then shows your flexible balance.
4. **Record spending** in any of three ways:
   - type it in manually;
   - tap the recorder and speak, then correct the transcript if needed;
   - scan a receipt or import a payment screenshot.
5. **Review and confirm.** Recorded and scanned items arrive as drafts. Check the amount, type, category and
   date, then confirm. If UniBudget isn't sure about an amount (for example, "dinner RM15 or RM50"), it leaves
   the amount empty and blocks confirmation until you choose.
6. **Plan:** add goals, move money into them and watch the flexible balance update.
7. **Ask before you buy:** use the what-if simulator or ask the copilot ("Can I afford RM120 shoes?").
8. **Stay on top of bills:** track subscriptions and get renewal reminders.

## The rules UniBudget never breaks

- Money is stored as whole **sen** (RM12.50 = 1250), never as decimals.
- Only **confirmed** transactions change your balance and reports. Drafts and imported history don't.
- Expected income is not cash until it arrives.
- What-if and the copilot are **read-only**: they never create a transaction.
- **AI suggests; code decides.** AI may read receipts, transcribe speech, suggest categories and word
  explanations. Every amount is checked, and every total is calculated, by deterministic code. Every saved
  record goes through your review.
- Your data stays private. API keys stay on the server. Prompts, images, audio and financial values are never
  logged, and every user sees only their own data.

## How it works

```
Android app (Flutter)
      │  HTTPS + JSON, Supabase access token
      ▼
UniBudget backend (this repo, Java 25 · Spring Boot 4.1) — hosted on Render
      ├──▶ Supabase Auth         sign-up, sign-in, password-reset codes
      ├──▶ Supabase Postgres     all data (Flyway migrations, row-level security on)
      └──▶ ILMU API              GLM 5.3 Flash (copilot, categories, voice extraction)
                                 Vision v1.3 (receipts) · ASR v4.2 (speech to text)
```

- **59 REST routes** under `/api/v1`, following the frontend team's API contract v0.1.
  - Responses look like `{ "data": …, "revision": n }`; errors look like
    `{ "error": { "code", "message", "fieldErrors", "requestId" } }`.
  - Every write checks `expectedRevision`, so a stale screen can't overwrite newer data, and accepts an
    `Idempotency-Key`, so a retry never saves twice.
- If ILMU is unavailable, the app keeps working:
  - the copilot and category suggestions fall back to built-in rules;
  - voice extraction falls back to a simple RM-amount parser;
  - scanning and transcription ask the user to enter the transaction manually.

| Package (`src/main/java/my/unibudget`) | Responsibility |
|---|---|
| `auth` | Registration, sign-in, token checks, password reset (Supabase Auth) |
| `account` | Profile, onboarding, the bootstrap snapshot the app loads on start |
| `ledger` | Transactions, drafts, duplicates, balance adjustments, TNG import, the summary |
| `plans` | Goals and the funding queue |
| `reports` | Reports, forecast, what-if |
| `subscriptions` | Recurring bills, renewal reserves, detection |
| `ai` | ILMU client, copilot, categories, voice and receipt extraction |
| `more` | Preferences, profile picture, support tickets |
| `consistency` | Revision checks and idempotency |
| `api`, `common`, `config` | Response format, errors, settings |

## For developers

### Try the API

- Staging: `https://unibudget-staging.onrender.com/api/v1`. It runs on Render's free plan, so the first request
  after a quiet period can take up to a minute.
- Interactive docs (Swagger UI): `https://unibudget-staging.onrender.com/swagger-ui/index.html`. Sign in with
  `POST /auth/login`, then paste the `accessToken` into **Authorize**.
- Full reference: [docs/API.md](docs/API.md). Status report for the frontend team:
  [docs/BACKEND_REPORT.md](docs/BACKEND_REPORT.md).

### Run it locally

Requirements: Java 25 and a Supabase project. Maven comes with the repo (`mvnw`).

1. Copy `.env.example` to `.env` and fill it in. **Never commit `.env`.**
   - `SUPABASE_URL`: `https://<ref>.supabase.co` (base URL only).
   - `SUPABASE_ANON_KEY`: the anon / publishable key. Never the service-role key.
   - `DATABASE_URL`: from **Connect → Session pooler**, written as
     `jdbc:postgresql://<pooler-host>:5432/postgres?sslmode=require`.
   - `DATABASE_USERNAME` (`postgres.<ref>`) and `DATABASE_PASSWORD`.
   - `ILMU_API_KEY`: optional. Leave it empty to run with the built-in fallbacks.
2. Start the server:
   ```powershell
   .\mvnw.cmd spring-boot:run
   ```
   Flyway creates the tables on first start.
3. Check it: http://localhost:8080/api/v1/health should return `{"data":{"status":"ok","database":"up"}}`.

Supabase settings used by the app:
- **Email confirmation** is off for the demo.
- The **Reset Password** email template must show `{{ .Token }}` (a 6-digit code), not a link.
- Supabase's built-in email sender only mails team members, 2 emails an hour. Connect a custom SMTP service
  (for example Brevo) for real users.

### Tests

```powershell
.\mvnw.cmd test
```

There are 137 automated tests:
- the contract's test vectors;
- the financial rules;
- revision and idempotency checks;
- user isolation;
- the AI safety gates (for example, an ambiguous amount blocks the whole voice batch).

Database tests need a **separate, disposable** Supabase project, set in `.env` as `TEST_DATABASE_URL`,
`TEST_DATABASE_USERNAME` and `TEST_DATABASE_PASSWORD`. They refuse to run against the main project.

Live checks against staging, which ask for your password and never print it or the token:

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\smoke-ai.ps1 -BaseUrl https://unibudget-staging.onrender.com
```

`smoke-auth.ps1` and `smoke-ledger.ps1` cover accounts and the ledger. `smoke-ai.ps1` uses about RM0.01 of
ILMU credit per run.

### Deploy

`render.yaml` deploys the Docker image to Render (free plan, Singapore) and redeploys automatically on every push
to `main`. Secrets are entered in the Render dashboard, never in Git:
- the five Supabase variables;
- `ILMU_API_KEY` and `ILMU_MODEL`;
- optionally `ILMU_VISION_MODEL` and `ILMU_ASR_MODEL`.

## Team

- **Backend:** this repository (Spring Boot, Supabase, ILMU integration, Render deployment).
- **Frontend:** the Flutter Android app (RC6 design and later), built from the shared API contract v0.1, schema
  v0.1 and ILMU specification.
