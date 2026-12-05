# UniBudget backend API: integration notes for the Flutter app

Implements the RC6 **API Integration Contract v0.1**. This file lists what is **live** and every point where the
implementation makes a choice the contract leaves open. Interactive docs, always in sync with the code:
**`/swagger-ui.html`** (OpenAPI JSON at `/v3/api-docs`).

| Module | Status |
|---|---|
| R1 Foundations: auth, envelope, errors, revision/idempotency infrastructure | **Live** |
| R2 `/me`, `/bootstrap`, onboarding draft/complete, `/financial-profile` | **Live (local)** |
| R3 ledger: `/transactions`, `/drafts`, `/balance-adjustments` | **Live (local)** |
| R4 plans: `/plans` | **Live (local)** |
| R5 `/dashboard/summary`, `/reports`, `/reports/forecast`, `/what-if` | **Live (local)** |
| R6 `/ai/*` | Planned |

Base URL: staging `https://unibudget-staging.onrender.com/api/v1` (free server: sleeps after 15 minutes idle, so allow ~60 s for the first request); local `http://localhost:8080/api/v1`.

## Conventions (contract §02)

**Auth.** Every private route needs `Authorization: Bearer <accessToken>`. Tokens are issued by Supabase Auth
and returned unchanged by `/auth/login`, `/auth/register` and `/auth/refresh`.
- The server verifies each token's ES256 signature against Supabase's public keys, plus its issuer, its
  audience (`authenticated`) and its expiry.
- The user id is always taken from the token (`sub`). A `userId` sent by the client is ignored.
- There are no cookies, sessions or CSRF.

**Success envelope.** `{"data": {...}, "revision": 8}`. `revision` appears on financial reads and writes
(from R3) and is omitted elsewhere.

**Error envelope.**
```json
{"error": {"code": "STALE_REVISION", "message": "Refresh and review the change again.",
           "fieldErrors": {}, "requestId": "req_1a2b3c..."}}
```
- `message` is safe to show to the user.
- `fieldErrors` maps a request field to its message, e.g. for 422.
- `requestId` also comes back in the `X-Request-Id` header on every response. Quote it in bug reports.

| HTTP | Codes |
|---|---|
| 400 | `MALFORMED_REQUEST` (invalid JSON, missing header or parameter), `IDEMPOTENCY_KEY_REQUIRED` |
| 401 | `UNAUTHENTICATED` (missing, invalid or expired token: call `/auth/refresh`, else sign in), `INVALID_CREDENTIALS`, `INVALID_REFRESH_TOKEN` |
| 403 | `FORBIDDEN` |
| 404 | `NOT_FOUND` (unknown route or record, or a record belonging to another account) |
| 405 / 415 | `METHOD_NOT_ALLOWED` / `UNSUPPORTED_MEDIA_TYPE` |
| 409 | `STALE_REVISION`, `EMAIL_ALREADY_REGISTERED`, `IDEMPOTENCY_KEY_REUSED`, `IDEMPOTENCY_IN_PROGRESS`, plus duplicates from R3 |
| 422 | `VALIDATION_FAILED` (see `fieldErrors`), `WEAK_PASSWORD`, `INVALID_EMAIL`, `EMAIL_CONFIRMATION_REQUIRED`, business rules |
| 429 | `RATE_LIMITED` (passed on from Supabase Auth) |
| 500 / 503 | `INTERNAL_ERROR` / `AUTH_UNAVAILABLE` or another dependency down |

**Money and dates.** Integer sen in fields ending in `Sen`; currency MYR. Dates are `YYYY-MM-DD` in
Asia/Kuala_Lumpur; timestamps are UTC ISO-8601.

**`expectedRevision` (stale-write protection).** Required on every financial write from R3 onwards.
- The server locks the account, compares the value, applies the change and increments `revision` once, all
  in one transaction.
- If the revision doesn't match, the server returns `409 STALE_REVISION` and nothing changes. Refresh, show
  the user, and ask them to confirm again. Never retry blindly.

**`Idempotency-Key` header (duplicate-write protection).** Required on create, confirm, import and allocate
routes.
- Format: 8–128 characters from `A-Z a-z 0-9 . _ : -`. Use a fresh UUID per user action, and **reuse the same
  key when retrying that action**.
- Same key + same route + same body within **24 hours** returns the original response with the header
  `Idempotent-Replayed: true`. Nothing is written again.
- Same key with a different body returns `409 IDEMPOTENCY_KEY_REUSED`.
- Failed requests (e.g. 409 stale or 422) are not remembered, so they can be retried with the same key.

## Auth (contract §03)

### `POST /auth/register` (public)
```json
{"name": "Darren", "email": "darren@example.invalid", "password": "at-least-8-chars"}
```
Returns `201` with a session, and the user is signed in:
```json
{"data": {"user": {"id": "uuid", "name": "Darren", "email": "darren@example.invalid",
                   "onboardingComplete": false, "resumeStep": 1},
          "accessToken": "<jwt>", "refreshToken": "<opaque>", "expiresIn": 3600}}
```
- Email is trimmed and lower-cased; name is trimmed (1–80 characters); password is 8–72 characters.
- `409 EMAIL_ALREADY_REGISTERED`, `422 VALIDATION_FAILED` / `WEAK_PASSWORD`.

### `POST /auth/login` (public)
`{"email", "password"}` returns `200` with the same session shape. Any wrong email or password gives the
generic `401 INVALID_CREDENTIALS`.

### `POST /auth/refresh` (public)
`{"refreshToken"}` returns `200` with a session containing **new** tokens.
- **Refresh tokens rotate:** always store the new one, because the old one stops working.
- `401 INVALID_REFRESH_TOKEN` when the token is revoked or already used. Go back to sign-in.

### `POST /auth/logout` (Bearer)
No body. Returns `204` and revokes the session's refresh tokens. The app must also clear all account state.
- **Note:** an access token stays valid until it expires (`expiresIn` seconds), because tokens are checked
  offline. Discard it on logout.

### `POST /auth/password-reset` (public)
Request: `{email}`.

Always returns `202 {"data": {"message": "If an account exists for this email, we sent a reset code to it."}}`.
- The reply is the same whether or not the account exists, so nobody can use this route to find out which
  emails are registered.
- Only `429 RATE_LIMITED` and `503 AUTH_UNAVAILABLE` are reported as errors.

The email (sent by Supabase) contains a **6-digit code**. It is single-use and expires after 1 hour.

### `POST /auth/password-reset/confirm` (public)
Request: `{email, resetToken, newPassword}`.
- `resetToken` is the 6-digit code.
- `newPassword` is 8–72 characters.
- `email` is an addition to the contract: Supabase needs it to check the code.

Returns `204` and signs out **every** session of the account. The app then sends the user to the login screen.

Errors (all `422`):

| Code | Meaning |
|---|---|
| `INVALID_RESET_CODE` | The code is wrong or has expired |
| `WEAK_PASSWORD` | The new password is too weak |
| `SAME_PASSWORD` | The new password equals the old one |
| `VALIDATION_FAILED` | The code isn't digits, or a field is missing |

### `GET /me` (Bearer)
Returns `200 {"data": {"id", "name", "email", "onboardingComplete", "resumeStep"}}`. `resumeStep` is 1–4 while
financial onboarding is incomplete and 0 when complete.

### `GET /health` (public)
Returns `200 {"data": {"status": "ok", "database": "up"}}`, or `503` with `"database": "down"`.

## Implementation choices within contract v0.1
- **Accounts created before RC6** (the two test accounts) get their RC6 account rows automatically on first
  login. Their onboarding starts fresh (`resumeStep: 1`).
- **Registration with email confirmation on:** Supabase issues no session, and the API returns
  `422 EMAIL_CONFIRMATION_REQUIRED`. Confirmation is currently **off** in this project.
- **Password reset uses a 6-digit code, not a link**, so the app needs no deep link. The confirm request has an
  extra `email` field.

## Account bootstrap and onboarding (contract §03, §06)

| Route | Body | Response |
|---|---|---|
| `GET /bootstrap` | none | `{user, financialProfile, onboardingDraft, summary, records[], recordsTruncated, drafts[], plans[], adjustments[], subscriptions: [], preferences: null}` + `revision`, all from **one** consistent snapshot. `records` holds confirmed records (newest first, up to 2,000; page with `/transactions` beyond that). `drafts` carry `reviewStatus`. |
| `GET /onboarding/draft` | none | `{resumeStep, payload, updatedAt}` or `null` |
| `PUT /onboarding/draft` | `{resumeStep: 1..4, payload: {any JSON object}}` | Saved draft. No ledger effect. `/me` then reports this `resumeStep`. |
| `POST /onboarding/complete` | see below; **Idempotency-Key + expectedRevision** | The bootstrap snapshot + `revision`. `409 ALREADY_ONBOARDED` on a second completion. |
| `GET /financial-profile` | none | `{name, onboardingComplete, openingSen, openingDeltaSen, incomeSen, incomeFrequency, monthlyIncomeSen, essentialSen, reserveSen}` + `revision` |
| `PATCH /financial-profile` | any of `{incomeSen, incomeFrequency, essentialSen, reserveSen}` + `expectedRevision` | `{profile, summary}` + `revision`. **Never changes cash.** Caps 0–99,999,999 sen. |
| `PATCH /me` | `{name}` | The user. Not a financial write. |

`POST /onboarding/complete` body (RC6 `FinancialSetup`):

```json
{"name": "Darren", "balanceSen": 85000, "incomeSen": 120000, "incomeFrequency": "Monthly",
 "essentialSen": 28000, "reserveSen": 10000,
 "goalName": "Langkawi trip", "goalTerm": "Short-term", "goalTargetSen": 150000, "goalAllocationSen": 15000,
 "goalDate": "2027-03-01",
 "history": [{"name": "Campus Cafe", "amountSen": 1250, "type": "Expense", "category": "Food & Beverage",
              "date": "2026-11-30", "note": "", "importFingerprint": "opaque"}],
 "expectedRevision": 0}
```

- Amounts are 0–99,999,999,999 sen. `incomeFrequency` defaults to `Monthly`.
- The goal is created only if `goalName` is non-blank and `goalTargetSen` > 0 (RC6 `hasGoal`). It becomes a
  **pinned** plan with `reservedSen = goalAllocationSen`, which must not exceed the target.
- History rows are saved as confirmed with `history: true` and source `TNG History Import`. They have **zero
  cash effect** and are excluded from today/month totals. Each needs a real category (not Uncategorised).
- `weekly` monthly equivalent: `(incomeSen × 52 + 6) ÷ 12` (integer), as in RC6.

## Ledger (contract §04–05)

**Record shape** (`LedgerRecord`):
```json
{"id": "uuid", "status": "confirmed", "name": "Lunch", "amountSen": 1250, "currency": "MYR",
 "type": "Expense", "category": "Food & Beverage", "source": "Manual Entry", "date": "2026-12-02",
 "note": "", "history": false, "duplicateResolved": false, "categoryStatus": "manual", "typeReview": false,
 "hasImportFingerprint": false, "createdAt": "...", "updatedAt": "..."}
```
- Types, categories and sources are the exact RC6 strings (case-sensitive).
- `importFingerprint` is accepted on create but **never returned**. Only `hasImportFingerprint` is shown.
- `source` and the fingerprint cannot be changed after creation.
- Editing the category sets `categoryStatus` to `manual`, so a manually corrected category is preserved.

**Summary shape** (returned by every financial write): `{balanceSen, plannedSen, flexibleSen, todayExpenseSen,
monthExpenseSen, monthIncomeSen, draftCount}`.
- `planned = essentials + reserve + SUM(plan.reservedSen)`, including paused plans as in RC6. Subscription
  reserves arrive with R7.
- `flexible = balance − planned`, which may be negative.
- Expense totals are **net**: Expense minus Refund.

| Route | Body | Response |
|---|---|---|
| `GET /transactions` | query: `status` (`confirmed` default, or `draft`), `from` (inclusive), `to` (exclusive), `type`, `category`, `includeHistory` (default true), `cursor`, `limit` (≤200) | `{items, nextCursor}` + `revision`. Newest date first, null dates last. |
| `POST /transactions` | record fields + `expectedRevision`; **Idempotency-Key** | `201 {record, summary}`. Saved **directly as confirmed**, like RC6 manual entry, and must be valid (422 + `fieldErrors` otherwise). |
| `PATCH /transactions/{id}` | any record fields + `expectedRevision` | `{record, summary}`. The balance changes by the **difference** only. |
| `GET /transactions/{id}/deletion-preview` | none | `{id, balanceBeforeSen, balanceAfterSen, balanceChangeSen}` + `revision` |
| `DELETE /transactions/{id}?expectedRevision=n` | none | `{removedId, summary}`. A retry with the old revision gets 409, so nothing is reversed twice. |
| `GET /drafts` | none | Drafts in arrival order, each `{draft, reviewStatus}`, where `reviewStatus` is `READY`, `NEEDS_REVIEW` or `POSSIBLE_DUPLICATE`. |
| `POST /drafts` | record fields (+ optional `clientMutationId`, `importFingerprint`) + `expectedRevision`; **Idempotency-Key** | `201 {draft: {draft, reviewStatus}, clientMutationId, summary}`. May be incomplete. **No balance impact.** `409 EXACT_IMPORT_DUPLICATE` if the same source + fingerprint already exists. |
| `PATCH /drafts/{id}` | any fields + `expectedRevision` | Same shape as `POST /drafts` |
| `POST /drafts/{id}/keep-both` | `{expectedRevision}` | Resolves **only** the fuzzy-duplicate flag; validation still applies. |
| `POST /drafts/confirm` | `{ids: [...], expectedRevision}`; **Idempotency-Key** | `{confirmed: [records], skipped: [{id, reason}], summary}`. Processed in the order given. Only `READY` drafts are confirmed, and **each keeps its id**. Skip reasons: `NEEDS_REVIEW`, `POSSIBLE_DUPLICATE`, `NOT_FOUND`. |
| `DELETE /drafts/{id}?expectedRevision=n` | none | `{removedId, summary}` |
| `POST /balance-adjustments` | `{correctedBalanceSen, reason (1–100), expectedRevision}` | `{adjustment: {id, deltaSen, reason, date, revision}, summary}`. `422 BALANCE_UNCHANGED` if it equals the current balance. Not income or spending. |
| `GET /balance-adjustments` | `cursor`, `limit` | Paged correction history, newest first |

- **Notification Detector:** a new record with source `Notification Detector` and omitted `type` retains a null type and `typeReview: true`. A draft with an unknown type cannot be confirmed until an explicit type is provided using the existing draft edit API. `Uncategorised` remains draft-only. This does not change defaults for other sources.
- **Possible duplicate (RC6 `same`):** same trimmed lower-case name, amount, type and day, compared with
  confirmed records and with drafts that arrived **earlier**.
- **Ledger writes before onboarding** return `409 ONBOARDING_REQUIRED`.

### `POST /transactions/import` (Bearer, `Idempotency-Key` required)
The TNG PDF is parsed and reviewed **on the phone**. Only the reviewed rows are sent; never the PDF, the
statement text or raw reference numbers.

Request:
`{"mode": "openingHistory", "expectedRevision": n, "rows": [{clientMutationId?, name, amountSen, type?, category?, date, note?, importFingerprint, duplicateResolved?}]}`
- 1–500 rows per request.
- `importFingerprint` is **required** and **opaque**: a stable hash made by the app (RC6's wallet hash), not
  the raw statement reference.
- If `note` starts with `TNG PDF row:` it is dropped, because the fingerprint is kept separately as protected
  metadata.

Every row becomes a **history** record with source `TNG History Import`, and has **no effect on cash or
spending totals**. Rows are handled in order, like RC6 `commitRecorderRecords`:

| Row outcome | When |
|---|---|
| `skipped`, `EXACT_IMPORT_DUPLICATE` | The fingerprint already exists for this user, whether as a confirmed record or a draft, or appears earlier in the same request. Keep Both cannot override this. |
| `confirmed` | The row is valid and not a possible duplicate. |
| `pending`, `NEEDS_REVIEW` | The category or type is missing, or another field is invalid. The row stays in the inbox as a draft. |
| `pending`, `POSSIBLE_DUPLICATE` | It matches an existing record on the RC6 fuzzy rule and `duplicateResolved` is not true. It stays in the inbox; use Keep Both or edit it there. |

Response `data`: `{rows: [{index, clientMutationId, status, reason?, id?}], confirmedCount, pendingCount, skippedCount, summary}`.

Other rules:
- A request with any malformed field is rejected whole with `422`, and nothing is saved.
- One revision bump per import. If every row was skipped, there is no bump.
- Editing an imported record later keeps its fingerprint and `history` flag.
- A deleted imported record can be imported again by a **new** request (not by replaying an old Idempotency-Key).

## Plans (contract §07)

Reservations set aside existing cash for a goal. They are **not transactions**, and creating, allocating,
releasing or deleting a plan never changes `balanceSen`.

**Plan shape** (in RC6 funding order):
```json
{"id": "uuid", "name": "Langkawi trip", "term": "Short-term", "targetSen": 150000, "priorSen": 0,
 "reservedSen": 15000, "date": "2027-03-01", "pinned": true, "rank": 1, "paused": false,
 "savedSen": 15000, "remainingSen": 135000, "done": false, "percent": 10,
 "queueRank": 1, "status": "FUNDING_NEXT", "allocationLimitSen": 32000}
```
- `status` is one of `COMPLETED`, `PAUSED`, `FUNDING_NEXT` or `WAITING`.
- `queueRank` is 0 when the plan is paused or completed.
- **Queue order (RC6):** paused and completed plans are excluded. Pinned plans come first, ordered by `rank`;
  the rest follow by date (no date last), then by id.
- **Allocation:** only the queue leader can receive funds, up to `min(remaining, flexible)`, which is
  `allocationLimitSen`. Every other plan has a limit of 0.
- **Planned funds** count the `reservedSen` of every plan, including paused ones, as RC6 does.

| Route | Body | Response |
|---|---|---|
| `GET /plans` | none | List of plans + `revision` |
| `POST /plans` | `{name, term, targetSen, priorSen, date, pinned, expectedRevision}`; **Idempotency-Key** | `201 {plans, summary}`. Needs a name (1–80 characters), `targetSen` > 0, `priorSen` ≤ target and a date. |
| `PATCH /plans/{id}` | any of those fields + `expectedRevision` | `{plans, summary}`. `priorSen + reservedSen` must not exceed the target. Changing `term` unpins first. |
| `POST /plans/{id}/priority` | `{action, expectedRevision}`, where `action` is `pin`, `unpin`, `makeFirst`, `pause` or `resume` | `{plans, summary}`. **Never moves money between plans.** See the notes below. |
| `POST /plans/{id}/allocate` | `{amountSen, expectedRevision}`; **Idempotency-Key** | `{plans, summary}`, or `422 ALLOCATION_LIMIT_EXCEEDED` when 0 < amount ≤ `allocationLimitSen` is not met |
| `POST /plans/{id}/release` | `{expectedRevision}` | `{plans, summary}`. `reservedSen` goes back to 0. |
| `DELETE /plans/{id}?expectedRevision=n` | none | `{removedId, plans, summary}`. The reservation is released. |

- **`pin`:** only one plan per term can be pinned. Pinning a plan takes over the rank of the plan pinned before
  it in the same term, and that plan is unpinned.
- **`makeFirst`:** works only on a pinned, active plan. That plan gets rank 1 and the other pinned plans shift
  down.
- **The onboarding goal** becomes a pinned plan with rank 1.

## Dashboard, reports, forecast and what-if (contract §08)

All of these are **read-only**: the database transaction itself is read-only, so a report or what-if can
never change data. Each returns `revision` so the app can tell which snapshot it describes. The rules are
ported from RC6 `report_logic.dart`.

| Route | Request | Response `data` |
|---|---|---|
| `GET /dashboard/summary` | optional `asOf=YYYY-MM-DD` (not in the future) | `{balanceSen, plannedSen, flexibleSen, todayExpenseSen, monthExpenseSen, monthIncomeSen, draftCount}`. `asOf` changes only the today/month figures. |
| `GET /reports` | optional `month=YYYY-MM` (default: current month) | `{month, totals, weekly: [{start, endExclusive, totals}], previousMonthExpensesSen, expenseChangePercent}` |
| `POST /reports/forecast` | `{days: 7, 30 or 90, expectedIncomeSen?, expectedOutflowSen?}` | `{days, coverage, available, balanceSen, incomeSen, outflowSen, expectedSen, lowSen, highSen}` |
| `POST /what-if` | `{mode: "Spending", "Plans", "Income" or "Recurring", amountSen ≥ 0}` | `{mode, amountSen, beforeSen, afterSen, cashAfterSen, plannedAfterSen, allocatedSen, unallocatedSen, futureDeltaSen, futureEventDeltaSen, flexibleAfterEventSen, goals: [{planId, name, allocatedSen, beforeFundingSen, afterFundingSen, additionalGapSen}]}` |

**Report rules.**
- `totals` holds `{grossSen, refundsSen, expensesSen, incomeSen, cashFlowSen, count, remainingPercent,
  categories: [{category, grossSen}]}`.
- `expensesSen` = gross − refunds, and `cashFlowSen` = income − expenses.
- `categories` are **gross expense** amounts, largest first.
- Transfers aren't counted, and history rows are ignored.
- `remainingPercent` = round(cash flow × 100 / income), or `null` when income is 0.
- The current month stops after today. Weeks are 7-day buckets starting on the 1st.
- `expenseChangePercent` is `null` when the previous month has no expenses or the current month has no records.

**Forecast rules.**
- Based on the last 30 days (today − 29 to today) of Expense and Refund records.
- `coverage` = number of days since the earliest such record, plus 1.
- An automatic outflow needs `coverage` ≥ 7 and non-negative net spending. Otherwise `outflowSen` is `null` and
  `available` is false, never a fake zero.
- `expectedSen` = balance + income − outflow. `lowSen` uses 115% of outflow and `highSen` uses 85%.
- If `expectedIncomeSen` is omitted, it defaults to the profile's monthly income × days ÷ 30 (rounded), as RC6 does.
- This is a scenario estimate, not a probability.

**What-if modes.**
- `Spending` lowers projected cash and flexible funds.
- `Plans` fills the funding queue from flexible funds only, so cash is unchanged and anything left over is
  `unallocatedSen`.
- `Income` and `Recurring` are future events: today's figures stay the same, and `flexibleAfterEventSen` shows
  the effect.
- Negative flexible values stay negative.
- Example (Supplement 09): cash 85,000, planned 53,000, flexible 32,000. Spending RM120 gives after 20,000,
  cashAfter 73,000 and plannedAfter 53,000.

## Subscriptions (contract §07)

Tracking a subscription never pays for, charges or cancels a real service. It only does two things: estimates
the cost, and optionally reserves the next renewal.

### `GET /subscriptions` (Bearer)
Response `data`:
`{subscriptions[], suggestions[], upcomingIds[], activeCount, unknownCycleCount, monthlySen, annualSen, reservedSen, renewalReminders}`.

- **`subscriptions[]`:** each item is
  `{id, name, amountSen, cycle, date?, reminder, reserve, active, annualSen?, reserveCounted}`.
  - `cycle` is one of `Weekly | Monthly | Quarterly | Yearly | Unknown`.
  - `annualSen` is amount × 52 / 12 / 4 / 1. It is `null` for `Unknown`.
- **`monthlySen`:** round(annual of active subscriptions ÷ 12). `Unknown` cycles are left out of the estimate;
  `unknownCycleCount` says how many there are.
- **`reservedSen` (planned funds):** the eligible renewal reserves, which are added to `plannedSen` in every
  summary. A renewal counts once when all of these hold:
  - the subscription is active and `reserve` is on;
  - its date is from today to today + 30 days;
  - there is no confirmed non-history Expense with the same name (trimmed, lowercased, spaces collapsed), date
    and amount. If that payment exists, the cash has already moved.
- **`upcomingIds`:** active subscriptions with `reminder` on, due from today to today + 3 days, soonest first.
  `renewalReminders` is the global switch (`preferences.renewals`).
- **`suggestions[]`:** `{id, name, amountSen, date, existingSubscriptionId?}`. These are confirmed, non-history
  Expense payments whose name matches the RC6 detection words (Spotify, Netflix, Canva Pro, Google One,
  iCloud, Microsoft 365, subscription, membership).
  - Only one suggestion is shown per name.
  - `id` is the payment's transaction id.
  - Deleting the payment removes its suggestion. It never removes a tracked subscription.

### `POST /subscriptions` (Bearer, `Idempotency-Key` required) → 201
Request: `{name, amountSen, cycle, date?, reminder?, reserve?, expectedRevision}`.

Response `data`: `{subscription, summary}`.

The RC6 form rules return 422:
- name is 1–80 characters and unique per user after normalising (`"This service is already tracked. Edit its
  existing record."`);
- amount is 1–99,999,999 sen;
- the renewal date is not in the past;
- `reminder` or `reserve` needs a date.

### `PATCH /subscriptions/{id}` (Bearer)
Send any of `name, amountSen, cycle, date, reminder, reserve, active`, plus `expectedRevision`.
- Absent fields stay unchanged.
- `"date": null` clears the date.
- `{"active": false}` stops tracking. It does not cancel the real service.

Response `data`: `{subscription, summary}`. There is no delete route; stop tracking with `active: false`, as RC6 does.

### `POST /subscription-suggestions/{id}/resolve` (Bearer)
Request: `{action: "track" | "ordinary" | "dismiss", details?, expectedRevision}`.
- **`track`:** requires `details` (the same fields as `POST /subscriptions`). It saves the reviewed subscription
  and replaces an existing one with the payment's name, as the RC6 review form does.
- **`ordinary` / `dismiss`:** only remove the suggestion.

The decision is stored, so the suggestion does not come back after a restart. A later payment with the same name
is a new detection, as in RC6.

Response `data`: `{subscriptions: <the GET overview>, summary}`. An id that is not a current suggestion returns 404.

`/bootstrap` returns the same overview object in `subscriptions`.

**Not built yet:** the RC6 draft-time choice (`stageChoice`). The app can resolve the suggestion after confirming
the draft instead.

## More tab: preferences, profile picture, support (contract §09)

These routes never affect money and never change the revision.

### `GET /preferences` and `PATCH /preferences` (Bearer)
Fields: `{quickActions[], language, renewals, largerText, reduceMotion}`.

On PATCH, absent fields stay unchanged.

| Field | Values | Default (used until the user saves) |
|---|---|---|
| `quickActions` | Ordered and unique, at most 5, from `Voice, Scan, What-if, Import, Manual, Plans, Subscriptions, Inbox, Reports, Copilot, Detector` | `Voice, Scan, What-if, Import` |
| `language` | Exactly RC6's labels: `English`, `Bahasa Melayu`, `中文` | `English` |
| `renewals` | The global renewal-reminder switch. When `false`, `GET /subscriptions` returns no `upcomingIds`. | `true` |
| `largerText`, `reduceMotion` | Optional. They may stay device-only. | `false` |

`/bootstrap` returns the same object in `preferences`.

### `PUT /me/avatar` (Bearer, `multipart/form-data`)
Send one part named `image`: a JPG or PNG, 1 byte to 5 MiB.
- The **file content is checked**, not only the name; a renamed text file is rejected.
- Response `data`: `{contentType, sizeBytes, updatedAt, url: "/api/v1/me/avatar"}`.
- Errors: `422` (wrong type, empty or too big) and `413 PAYLOAD_TOO_LARGE` (over the upload limit).

### `GET /me/avatar` (Bearer)
This route is an addition to the contract, so the app can download the picture.

Returns the image bytes with its content type, or `404` if none was uploaded. It is never public: the Bearer
token is required.

### `POST /support/tickets` (Bearer, `multipart/form-data`) → 201
Parts:
- `kind`: `Report an issue` or `Suggestion`;
- `subject`: 1–100 characters;
- `description`: 1–1000 characters;
- `images`: 0–3 parts, each a JPG or PNG of at most 5 MiB, with the content checked.

Response `data`: `{id, ticketId, kind, subject, description, status, attachmentCount, createdAt}`.
- `ticketId` looks like `UB-000042`.
- `status` starts as `received`.

Rules:
- The app should show "sent" only after this `201`.
- **Limits:** 10 tickets per user per day (otherwise `429 RATE_LIMITED`), and 50 MB of attachments per user.
- Attachments are never served back or made public. The team reads them in Supabase.

### `GET /support/tickets?cursor=&limit=` (Bearer)
Returns a page of your own tickets, newest first, without the images.

## AI gateway: ILMU (contract §10, ILMU spec v0.1)

The ILMU key stays on the server (`ILMU_API_KEY`, model `ILMU_MODEL`, default `ilmu-glm-5.3-flash`). If the key
is blank, both routes still work using the local RC6 logic. AI output never writes data, and prompts and replies
are never logged.

### `POST /ai/copilot` (Bearer, 20 per minute per user)
Request: `{question (1–2000 chars), topic?, source?, now?, conversationId?, requestId?}`.
`topic` is one of `overview | scenario | spending | goals | forecast | subscriptions | inbox`, default `overview`.

Response `data`: `{text, title, metrics[{label, sen}], bars[{label, sen}], links[], topic, conversationId,
requestId, provider, turnId}`.
- **Saved history:** every answer is saved to the user's history.
  - Send back `conversationId` to continue a conversation.
  - Without it, or with an unknown or expired id, a new conversation starts and its id is returned.
  - `turnId` identifies this answer, for feedback.
  - Saving history never changes financial data or the revision.
- All numbers come from the server's RC6 LocalCopilot port, using the same summary as `/dashboard/summary`.
- ILMU may only reword `text`. The ILMU text is used only if every RM amount in it is one of the computed facts,
  it is not empty, it is at most 2000 characters, and it has no JSON, code or links.
  Otherwise the deterministic text is returned and `provider` is `"local"`.
- Questions asking to change data (add, delete, edit, confirm and similar) get a fixed refusal without calling
  ILMU.
- The reply language follows the question: English, Bahasa Melayu or Simplified Chinese.
- A question like "What if I spend RM120?" returns the read-only scenario (flexible 32,000 → 20,000). No records
  are created.
- `subscriptions` reports the active count and the monthly and annual estimates from `GET /subscriptions`.

### `POST /ai/categorize` (Bearer, 60 per minute per user)
Request: `{description (1–1000 chars), type, requestId?}`.

Response `data`: `{category | null, source: "rules" | "ilmu" | "none", requestId}`.
- The RC6 keyword rules run first. ILMU is asked only for `Expense` and `Refund` when the rules don't resolve, and
  has a 5-second deadline.
- `Transfer` always returns `null`. `Income` only returns `Allowance`, and only from the rules.
- The ILMU reply must be exactly `{"category": "<RC6 category>"}`. Anything else becomes `null`.
- Digit runs of 6 or more are masked before the description leaves the server.
- This is a suggestion for the user's review. The client saves a category only through the normal ledger routes.

Errors: 422 `VALIDATION_FAILED`, 429 `RATE_LIMITED`.

### `GET /ai/conversations?cursor=&limit=` (Bearer)
Returns a page of `{id, title, source, topic, createdAt, updatedAt, turns: [{id, question, reply, helpful, createdAt}]}`.
- Most recently used conversations come first.
- `reply` is the copilot reply exactly as it was returned.
- `title` is the first question, cut to 70 characters plus "…", as in RC6.
- **Retention (team decision):** a conversation is deleted automatically 30 days after its last message, and
  straight away when the user deletes it. Only the owner can see it.

### `DELETE /ai/conversations/{id}` (Bearer)
Returns `204`, or `404` if the conversation isn't yours or doesn't exist. Its turns are deleted with it.

### `POST /ai/conversations/{id}/feedback` (Bearer)
Request: `{turnId, helpful: true | false}`.

Response `data`: `{turnId, helpful}`. This is RC6's "helpful" flag. It makes no financial change. ILMU outages never surface as errors; the routes fall back as
described above.

## Voice and receipt capture: ILMU (Supplement 09 option B)

These routes only **return drafts for review**. They never write data. The app saves what the user approves
through the normal `POST /drafts` and `POST /drafts/confirm`, which keep `expectedRevision`, idempotency and
duplicate checks. Images, audio and transcripts are never stored or logged.

Models: `ILMU_VISION_MODEL` (default `ilmu-vision-v1.3`) and `ILMU_ASR_MODEL` (default `ilmu-asr-v4.2`); text
extraction uses `ILMU_MODEL`. Cost: about RM0.004 per scan and RM0.003 per transcription (pay-as-you-go).

If ILMU is down, times out or returns something malformed, the scan and transcribe routes return
`503 AI_UNAVAILABLE` ("… Please enter the transaction manually."), and voice extraction falls back to the RC6
local parser (`provider: "local"`).

**Review rules shared by both:**
- `type` is always `null`: the user must choose Expense, Income, Refund or Transfer. (A draft created without a
  type is saved as Expense, so the app must ask first.)
- An unknown amount stays `null`, never 0. MYR only.
- Model categories `Utilities`, `Health` and `Transfer` (and anything unknown) become `Uncategorised`.
- Future dates are cleared (`null`).
- **`batchBlocked: true` means no draft from this response may be confirmed** until the user fixes the problems
  in `blockReasons` (edit, split, merge or cancel). Never pick a candidate amount for the user.
- `manualReviewRequired` and `uncertainFields` show which fields to highlight. Every draft still needs the user's
  confirmation (`requiresUserConfirmation` is always true).

### `POST /ai/voice/transcribe` (Bearer, `multipart/form-data`, 10 per minute per user)
Parts: `audio` (flac, m4a/mp4, mp3, ogg, wav or webm, checked by content, at most 5 MB, about 5 minutes);
optional `language` (`en`, `ms`, `zh`; leave out to auto-detect) and `requestId`.

Response `data`: `{transcript, language, provider: "ilmu", requestId}`. Show the transcript so the user can
correct it, then send it to `/ai/voice/extract`.

Errors: 422 `VALIDATION_FAILED` (bad file or language), 413 `PAYLOAD_TOO_LARGE`, 429 `RATE_LIMITED`,
503 `AI_UNAVAILABLE`.

### `POST /ai/voice/extract` (Bearer, 20 per minute per user)
Request: `{transcript (1–4000 chars), requestId?}`.

Response `data`:
```
{drafts: [{name, merchantName, description, amountSen | null, candidateAmountsSen[], type: null, category,
           source: "Smart Voice Recorder", date | null, paymentMethod, manualReviewRequired, uncertainFields[]}],
 transactionCount, knownTotalSen, hasUnresolvedAmounts, batchBlocked, blockReasons[],
 requiresUserConfirmation: true, provider: "ilmu" | "local", promptVersion, requestId}
```
- Uses prompt v0.2 from Supplement 09 §11, with the server's Malaysia date. The transcript is sent as separate,
  untrusted data.
- The server checks the answer strictly (exact keys and types, integers only) and recomputes the count, the known
  total and the unresolved flag itself.
- A draft with no date said gets today's date (as RC6 does). A future date is cleared.
- `blockReasons` can be:
  - `AMBIGUOUS_AMOUNT`: more than one possible amount (shown in `candidateAmountsSen`);
  - `AMOUNT_UNRESOLVED`: no amount;
  - `UNSUPPORTED_CURRENCY`, `DATE_UNRESOLVED`;
  - `COUNT_MISMATCH`, `TOTAL_MISMATCH`: the model's own count or total was wrong;
  - `GROUPING_REVIEW`: the model's flags disagree, or the speaker sounded unsure ("or", "atau", "maybe",
    "还是" …);
  - `NO_TRANSACTIONS`.
- `knownTotalSen` is reliable only when `batchBlocked` is false.
- Example (Supplement 09 I-04): "Dinner RM15 or RM50, bus RM4" gives dinner `amountSen: null`,
  `candidateAmountsSen: [1500, 5000]`, `knownTotalSen: 400`, `batchBlocked: true`.

### `POST /ai/receipt/extract` (Bearer, `multipart/form-data`, 10 per minute per user)
Parts: `image` (JPG or PNG, checked by content, at most 5 MB); optional `kind` (`receipt` → source
`Receipt Scan`, the default; `screenshot` → `Screenshot Scan`) and `requestId`.

Response `data`:
```
{validDocument, documentType, draft: {name, amountSen | null, type: null, category, source, date | null} | null,
 merchantName, transactionDate, transactionTime, receiptReference, currency, paymentMethod, subtotalSen, taxSen,
 discountSen, totalAmountSen, items[{name, amountSen}], suggestedCategory, confidence, manualReviewRequired,
 uncertainFields[], limitations[], batchBlocked, blockReasons[], requiresUserConfirmation: true, provider,
 promptVersion, requestId}
```
- `draft` is what to show in the review sheet and then send to `/drafts`. It is `null` when the image is not a
  receipt or payment (`blockReasons: ["NOT_A_TRANSACTION_DOCUMENT"]`).
- `blockReasons` can also be `AMOUNT_UNRESOLVED`, `UNSUPPORTED_CURRENCY` and `ARITHMETIC_MISMATCH` (subtotal +
  tax − discount ≠ total, checked only with the printed parts).
- A numeric date that could also be read day/month swapped (02/12 vs 12/02) is flagged in `uncertainFields`.
- `confidence` below 0.6 also sets `manualReviewRequired`.
- A receipt is not proof that a payment was settled.

Errors: 422 `VALIDATION_FAILED`, 413 `PAYLOAD_TOO_LARGE`, 429 `RATE_LIMITED`, 503 `AI_UNAVAILABLE`.
