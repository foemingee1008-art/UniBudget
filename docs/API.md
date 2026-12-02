# UniBudget backend API: integration notes for the Flutter app

Implements the RC6 **API Integration Contract v0.1**. This file lists what is **live** and every point where the
implementation makes a choice the contract leaves open. Interactive docs, always in sync with the code:
**`/swagger-ui.html`** (OpenAPI JSON at `/v3/api-docs`).

| Module | Status |
|---|---|
| R1 Foundations: auth, envelope, errors, revision/idempotency infrastructure | **Live** |
| R2 `/me` resume step, `/bootstrap`, onboarding | `/me` live; the rest is next |
| R3 ledger (`/transactions`, `/drafts`, balance adjustments) | Planned |
| R4 plans · R5 dashboard/reports/what-if · R6 `/ai/*` | Planned |

Base URL: local `http://localhost:8080/api/v1`; staging URL to follow.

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
- **`/auth/password-reset` and `/auth/password-reset/confirm`** are not implemented yet: they need an email
  flow. Planned for R2 if required.
