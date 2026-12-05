# UniBudget backend: progress report for the frontend team

**Date:** 4 December 2026. **Backend:** `main`.

**Follows:** RC6 handover: API contract v0.1, schema v0.1, ILMU spec v0.1 and Supplement 09.

## 1. Summary

- **Built:** the backend covers **all P0 items in the contract** (accounts with password reset, onboarding, ledger,
  TNG history import, plans, subscriptions), the P1 AI gateway, and the **P2 / optional** routes (preferences,
  profile picture, support tickets, AI conversation history) and the **Supplement 09 voice and receipt routes**
  (option B; see section 6).
- **Testing:** 137 automated tests pass, plus a manual live ILMU check.
- **Staging:** the backend is live on staging for phone testing.
- **Frontend:** no RC6 frontend file was changed.

| Item | Value |
|---|---|
| Staging base URL | `https://unibudget-staging.onrender.com/api/v1` |
| Health | `GET /api/v1/health` returns `{"data":{"status":"ok","database":"up"}}` |
| Interactive docs (Swagger) | `https://unibudget-staging.onrender.com/swagger-ui.html` |
| Integration notes | `docs/API.md` in the repository: every route, its fields, errors and examples |
| Stack | Java 25, Spring Boot 4, PostgreSQL on Supabase, Supabase Auth, Flyway migrations |
| Hosting | Render free plan (Singapore), deploys automatically from `main` |

**Free plan behaviour:** the server sleeps after about 15 minutes idle, so the first request after that takes
about a minute. Please allow for this in timeouts and the loading UI.

## 2. Conventions the app must follow (contract §02)

- **Auth:** send `Authorization: Bearer <accessToken>` on every route except register, login, refresh and
  health.
  - Tokens are Supabase-issued (ES256), and the server takes the user only from the token.
  - Refresh with `POST /auth/refresh`.
- **Success:** `{"data": ..., "revision": N}`. Use `revision` as `expectedRevision` on the next financial write.
- **Error:** `{"error": {"code", "message", "fieldErrors", "requestId"}}`, plus an `X-Request-Id` header.

  | Status | Meaning |
  |---|---|
  | 400 | Malformed request |
  | 401 | Not signed in or invalid token |
  | 404 | Not found, including other users' resources (never disclosed) |
  | 409 | Stale revision or conflict |
  | 422 | Validation failed |
  | 429 | Rate limited |
  | 503 | Service unavailable |

- **Revision check:** every financial write takes `expectedRevision`. If it is stale, the server returns 409 and
  changes nothing.
- **Idempotency:** the `Idempotency-Key` header is required on these routes:
  - creating transactions, drafts, adjustments and plans;
  - `drafts/confirm`;
  - `onboarding/complete`;
  - `plans/{id}/allocate`.

  The server remembers each key for 24 hours. A retry with the same key and body replays the first result.
- **Money:** always integer **sen** (`amountSen`, `balanceSen` and so on). Never floats.

## 3. Endpoints built (59 routes, all under `/api/v1`)

| Area | Routes |
|---|---|
| Auth (§03) | `POST /auth/register`, `/auth/login`, `/auth/refresh`, `/auth/logout`, `/auth/password-reset`, `/auth/password-reset/confirm`; `GET /me`; `PATCH /me` |
| Account and onboarding (§03, §06) | `GET /bootstrap`; `GET`/`PUT /onboarding/draft`; `POST /onboarding/complete`; `GET`/`PATCH /financial-profile` |
| Ledger (§04–05) | `GET`/`POST /transactions`; `PATCH`/`DELETE /transactions/{id}`; `GET /transactions/{id}/deletion-preview`; `POST /transactions/import` |
| Drafts (§05) | `GET`/`POST /drafts`; `PATCH`/`DELETE /drafts/{id}`; `POST /drafts/{id}/keep-both`; `POST /drafts/confirm` (partial confirm) |
| Balance corrections (§06) | `GET`/`POST /balance-adjustments` |
| Plans (§07) | `GET`/`POST /plans`; `PATCH`/`DELETE /plans/{id}`; `POST /plans/{id}/priority` (pin, unpin, makeFirst, pause, resume); `POST /plans/{id}/allocate`; `POST /plans/{id}/release` |
| Dashboard and reports (§08) | `GET /dashboard/summary`; `GET /reports`; `POST /reports/forecast`; `POST /what-if` |
| Subscriptions (§07) | `GET`/`POST /subscriptions`; `PATCH /subscriptions/{id}`; `POST /subscription-suggestions/{id}/resolve` |
| More (§09) | `GET`/`PATCH /preferences`; `PUT`/`GET /me/avatar`; `POST`/`GET /support/tickets` |
| AI (§10) | `POST /ai/copilot`; `POST /ai/categorize`; `GET /ai/conversations`; `DELETE /ai/conversations/{id}`; `POST /ai/conversations/{id}/feedback` |
| AI capture (Supplement 09 option B) | `POST /ai/voice/transcribe`; `POST /ai/voice/extract`; `POST /ai/receipt/extract` |
| Ops | `GET /health` |

## 4. How the protected requirements are enforced

| Requirement | How the server enforces it |
|---|---|
| MYR stored as integer sen | Every amount column is `bigint` sen, and the API rejects decimals and floats. |
| Only confirmed records affect balance and reports | Drafts and history records have zero cash effect. Balance = opening + Σ confirmed non-history deltas + Σ adjustments. |
| Expected income is not cash | It is used only in forecast and what-if inputs and is never added to the balance. |
| Flexible = balance − essentials − emergency reserve − plan reserves − eligible subscription reserves | Computed on the server from one consistent snapshot. Paused plans keep their reserve. A reserved renewal due within 30 days counts once, and stops counting when its exact payment is confirmed. A negative result is returned as-is. |
| What-if is read-only | `/what-if`, `/reports/forecast` and `/ai/copilot` run in read-only transactions and never create records. |
| AI never calculates or writes money | Copilot figures come from a server-side port of RC6 `LocalCopilot`, and ILMU only rewords the text. Any RM amount in ILMU's text that is not one of the computed figures makes the server fall back to its own text (`provider: "local"`). Categorize only suggests; nothing is saved. Voice and receipt extraction only return drafts; amounts are checked and totals recomputed in code. |
| Privacy | The ILMU key exists only on the server. Prompts, replies, images, audio, transcripts and financial data are never logged or stored, and long digit runs are masked before text is sent to ILMU. |
| User isolation | Every query is scoped to the token's user, and other users' IDs return 404. |
| Retries and concurrency | Profile row lock, `expectedRevision` check, one revision bump per write, and idempotency keys stored in the same transaction as the write. |

The RC6 rules were ported from the Dart source rather than redesigned:

- **Ledger:** `valid`, `same`, `match` and `status` (exact and possible duplicates, keep-both).
- **Plans:** funding queue, pin, makeFirst and allocation limits.
- **Subscriptions:** `nameKey`, annual and monthly estimates, renewal reserve window, upcoming reminders, and
  detection with remembered decisions.
- **Reports:** period totals, weekly bars, forecast coverage (85% / 115% band) and what-if modes. Dart's
  half-away-from-zero rounding is kept.
- **Copilot and categorize:** LocalCopilot (EN / BM / ZH, mutation refusal, topics) and `suggestLocalCategory`.

## 5. Tests

**137 automated tests, all passing.** The database tests run against a separate disposable Supabase test
project, never production data.

| Group | Tests | What they cover |
|---|---|---|
| Auth contract and token validation | 23 | Register, login, refresh, logout, password reset (generic reply, code check, rate limit); ES256, issuer, audience and expiry checks |
| Money and config | 7 | Sen parsing and formatting; database URL handling |
| Consistency | 9 | Stale revision returns 409 with no change; idempotent replay; cross-user 404 |
| Ledger and import | 19 | Contract vectors: 85,000 → 83,750 → 83,500 → 85,000; refund and transfer; drafts have no effect until confirmed; duplicates. Import: a RM20 history row leaves cash and month expense unchanged; a repeated fingerprint is skipped; an edit keeps the fingerprint; the confirmed / pending / skipped outcomes |
| Plans | 12 | Planned 53,000 / flexible 32,000; allocating 1,000 gives flexible 31,000 with cash unchanged; queue, pin and pause |
| Reports | 14 | Totals, weekly bars, forecast, all what-if modes; Supplement 09: RM120 spend gives flexible 32,000 → 20,000 |
| Subscriptions | 13 | Cost estimates; a reserved renewal lowers flexible but not cash; no double count after payment; unique names; suggestions remembered after resolving; PATCH parsing |
| More tab | 4 | Preference defaults, validation and the renewal switch; avatar accepts only real JPG/PNG (content-checked), private per user; ticket rules (kind, lengths, max 3 images, content check), owner-only listing, daily limit |
| AI history | 2 | Turns saved per conversation without changing the revision; owner-only access, feedback and delete; 30-day expiry and purge |
| AI | 14 | Rules first; strict category parse; Transfer and Income guards; invented-amount rejection; fallback; languages |
| Voice and receipt capture | 16 | Supplement 09 I-04: "RM15 or RM50" keeps amount null with both candidates, total 400, whole batch blocked; clean control; count and total mismatches; MYR only; future dates; category mapping; malformed answers rejected (fractions, strings, extra or missing keys); RC6 local parser fallback; V01 date ambiguity, V03 arithmetic, V04 null total, V05 rejection; audio format detection |

A manual live check (`IlmuLiveCheck`, run only with `ILMU_LIVE=1`) called the real ILMU API
(`ilmu-glm-5.3-flash`) with synthetic data:

- "Kedai Runcit Ah Seng" was categorised as Daily Essentials.
- The copilot's reworded answer passed the amount guard.

A second manual check (`IlmuLiveCheck.liveCapture`, run only with `ILMU_LIVE_CAPTURE=1`) tested option B on
4 December 2026 with synthetic data:

- **Vision:** a drawn receipt (subtotal RM26.00, SST RM1.44, discount RM2.00, total RM25.44) came back with
  2,544 sen, the right date, time, items and arithmetic, category Shopping, and nothing blocked.
- **Speech:** a computer-voice clip, "seven ringgit fifty on nasi lemak and two ringgit thirty for the bus", was
  transcribed correctly, except that "nasi" came out as "nasei".
- **Extraction:** the transcript gave two drafts (750 sen Food & Beverage, 230 sen Transport), total 980, and
  nothing blocked.

## 6. Open items

### Contract P0 items

All built.

### P2 / optional

All built (see section 3). Decisions taken by our team:

- Images (avatar and ticket screenshots) are stored in the database.
- Copilot history is kept on the server for 30 days.

### Supplement 09 voice and receipt routes: built (option B)

Our team approved option B. See `docs/API.md`, section "Voice and receipt capture", for the full shapes.

- **Flow:** record → `POST /ai/voice/transcribe` → the user edits the transcript → `POST /ai/voice/extract` →
  review sheet → `POST /drafts` (+ `/drafts/confirm`). Scan: `POST /ai/receipt/extract` → review sheet →
  `/drafts`.
- **Nothing is saved by these routes.** Images, audio and transcripts are not stored or logged.
- **What the app needs to do:**
  - If `batchBlocked` is true, disable confirming every draft from that response until the user fixes
    `blockReasons`. RC6's `commitRecorderRecords` confirms ready drafts straight away, so it must check this flag.
  - Never pick one of `candidateAmountsSen` automatically.
  - `type` comes back `null`; ask the user to choose it (a draft without a type is saved as Expense).
  - Highlight `uncertainFields`; show `limitations` for scans.
  - On `503 AI_UNAVAILABLE`, offer manual entry (or typing the text).
- **Cost:** about RM0.004 per scan and RM0.003 per transcription, paid from the ILMU pay-as-you-go balance.
  Per-user limits: 10 scans, 10 transcriptions and 20 extractions per minute.

### Decisions or actions needed from you

- **Old test data:** the pre-RC6 tables still hold 8 old test rows, already backed up. We will delete them only
  with your written OK; see `docs/TEST_DATA_RESET_PROPOSAL.md`.
- **Import fingerprint:** please send RC6's wallet hash (`_walletHash(...)`) as `importFingerprint`, and not the
  `TNG PDF row:<reference>` note, so raw statement references never leave the phone.
- **Language values:** preferences use RC6's own labels (`English`, `Bahasa Melayu`, `中文`). Tell us if you
  would rather send `en` / `ms` / `zh`.

## 7. Implementation choices within the contract

- **Registration:** if email confirmation is turned on in Supabase, registration returns
  `422 EMAIL_CONFIRMATION_REQUIRED`, because no session is issued. Confirmation is currently off.
- **Pre-RC6 accounts:** accounts created before RC6 get their RC6 rows on first login and start onboarding at
  step 1.
- **Password reset uses a 6-digit code**, typed into the app, instead of a link. That way the app needs no deep
  link.
  - `/auth/password-reset/confirm` takes `{email, resetToken, newPassword}`. `email` is an addition to the contract.
  - A successful reset signs out every session.
  - Emails are sent by Supabase's built-in sender, which only delivers to the team's own addresses and a few per
    hour. That is fine for the demo. For real students, connect a free SMTP service in Supabase; no code change
    is needed.
- **Import:**
  - `importFingerprint` is required per row and must be the app's opaque hash (RC6's wallet hash), never the raw
    statement reference.
  - Rows that need review or may be duplicates stay in the inbox as drafts (`pending`).
  - A note starting with `TNG PDF row:` is dropped.
- **More tab:**
  - **Images:** the profile picture and ticket images are stored in the database, and their content is checked.
    There is an extra `GET /me/avatar` route to download the picture.
  - **Tickets:** limited to 10 per day and 50 MB of attachments per user. Ticket ids look like `UB-000042`.
  - **Copilot history:** copilot answers are saved and deleted 30 days after the last message. `conversationId`
    and the new `turnId` in the reply link to `/ai/conversations`.
- **Subscription details:**
  - `GET /subscriptions` and `bootstrap.subscriptions` return one overview object (tracked list, suggestions
    and estimates), not a bare list.
  - Suggestion ids are the payment's transaction id.
  - The RC6 draft-time choice (`stageChoice`) is not built; resolve the suggestion after confirming instead.
- **Additive response fields:**
  - `/ai/copilot` adds `provider` (`ilmu` or `local`).
  - `/ai/categorize` adds `source` (`rules`, `ilmu` or `none`).
- **AI rate limits:** 20 copilot and 60 categorize requests per minute per user. ILMU outages never surface as
  errors; the routes fall back to the local logic.
- **Without an ILMU key:** if no key is configured on the server, both AI routes work using the local RC6 logic
  only.
