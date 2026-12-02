# UniBudget JSON API (for the frontend team)

Base path `/api`. JSON in, JSON out. This document is the contract; it grows with each delivery state.

## Conventions

**Auth: session cookie.** Sign in via `POST /api/auth/login`; the server sets an HTTP-only `JSESSIONID`
cookie. The frontend must be served from the **same origin** as the API (e.g. built files served by this app,
or a reverse proxy) so the cookie is sent. Use `fetch(url, { credentials: "same-origin" })`.

**CSRF.** Every `POST`/`PUT`/`PATCH`/`DELETE` must include the CSRF token:

1. `GET /api/auth/csrf` once on app start. This also sets the `XSRF-TOKEN` cookie.
2. Send a token in the `X-XSRF-TOKEN` header. Either form works:
   - the `token` value from step 1, or
   - the current value of the `XSRF-TOKEN` cookie. Axios and Angular do this automatically.

   If a request returns `403 FORBIDDEN`, call step 1 again and retry once.

**Money.** Responses: `{"sen": 85000, "formatted": "RM850.00"}`. Use `sen` for comparisons and sorting,
and `formatted` for display. Negative values are valid, e.g. `{"sen": -85000, "formatted": "-RM850.00"}`.
Do no money arithmetic in the frontend.
Requests: amounts are **strings in ringgit**, e.g. `"850.00"`, `"12.5"`, `"RM8"`. Up to 2 decimals, not
negative. Strings avoid JavaScript floating-point errors.

**Dates.** ISO `YYYY-MM-DD`, Malaysia time.

**Envelopes.**

```json
{ "data": { ... } }
{ "error": { "code": "VALIDATION_FAILED", "message": "Some fields need attention.",
             "fields": { "currentBalance": "Enter an amount like 850.00" } } }
```

| HTTP | `error.code` | Meaning |
|---|---|---|
| 400 | `VALIDATION_FAILED` | See `fields` (keys match request property names; nested as `goal.target`) |
| 400 | `MALFORMED_JSON` | Body is not valid JSON |
| 401 | `UNAUTHENTICATED` | Not signed in |
| 401 | `AUTH_FAILED` | Wrong email/password, or sign-up rejected (`message` is user-friendly) |
| 403 | `FORBIDDEN` | Missing or stale CSRF token |
| 404 | `NOT_FOUND` | Record does not exist or belongs to someone else |
| 409 | `ONBOARDING_REQUIRED` | Call `POST /api/onboarding` first |
| 409 | `ALREADY_ONBOARDED` | Onboarding can only be done once; edit via Settings (later state) |
| 500 | `INTERNAL_ERROR` | Unexpected; safe generic message |

## Auth

### `GET /api/auth/csrf` (public)
`200 {"data": {"headerName": "X-XSRF-TOKEN", "token": "..."}}`

### `POST /api/auth/signup` (public)
Body `{"email": "a@b.com", "password": "at least 8 chars"}` → `201 {"data": {"userId", "email", "onboarded": false}}`
and the user is signed in.

### `POST /api/auth/login` (public)
Same body → `200 {"data": {"userId", "email", "onboarded": true|false}}`. Route to onboarding if `false`.

### `GET /api/auth/me`
`200 {"data": {"userId", "email", "onboarded"}}`, or `401` if signed out.

### `POST /api/auth/logout`
`204`, no body.

## Onboarding

### `POST /api/onboarding`
Saves the profile and the optional first goal in **one transaction**: either both are saved or neither.

```json
{
  "displayName": "Darren",
  "currentBalance": "850.00",
  "expectedMonthlyIncome": "1200.00",
  "essentialBudget": "280.00",
  "emergencyReserve": "100.00",
  "goal": { "name": "Langkawi trip", "target": "1500.00", "reserved": "200.00", "targetDate": "2027-03-01" }
}
```

- `goal` is optional (omit or `null`). `goal.targetDate` is optional. `goal.reserved` defaults to `"0.00"`.
- `expectedMonthlyIncome` is shown as context only. It is never counted as available money.
- `essentialBudget` is the essential costs still to pay this month.

→ `201` with the same body as `GET /api/dashboard`.

## Dashboard

### `GET /api/dashboard`

```json
{ "data": {
  "displayName": "Darren",
  "summary": {
    "currentBalance":  {"sen": 85000, "formatted": "RM850.00"},
    "plannedFunds":    {"sen": 58000, "formatted": "RM580.00"},
    "flexibleBalance": {"sen": 27000, "formatted": "RM270.00"},
    "flexibleIsNegative": false,
    "breakdown": {
      "essentialBudget":    {"sen": 28000, ...},
      "essentialSpent":     {"sen": 0, ...},
      "remainingEssential": {"sen": 28000, ...},
      "emergencyReserve":   {"sen": 10000, ...},
      "activeGoalReserved": {"sen": 20000, ...}
    },
    "expectedMonthlyIncome": {"sen": 120000, ...},
    "balanceAsOf": "2026-12-01"
  },
  "goals": [{
    "id": "uuid", "name": "Langkawi trip", "status": "active",
    "target": {...}, "reserved": {...}, "remaining": {...}, "progressPercent": 13,
    "targetDate": "2027-03-01", "daysLeft": 90,
    "perDayToTarget": {"sen": 1445, "formatted": "RM14.45"}
  }],
  "recentTransactions": [{
    "id": "uuid", "name": "Lunch", "amount": {...},
    "kind": {"code": "expense", "label": "Expense"}, "balanceSign": -1,
    "category": {"code": "food_and_beverage", "label": "Food & Beverage"},
    "occurredOn": "2026-12-01", "essential": false,
    "source": {"code": "text_ai", "label": "Extracted by ILMU from your text"}
  }],
  "pendingDraftCount": 0
}}
```

Formulas (computed on the server):

- `plannedFunds = remainingEssential + emergencyReserve + activeGoalReserved`
- `flexibleBalance = currentBalance − plannedFunds`. May be negative; show it as negative.
- `perDayToTarget = ceil((target − reserved) ÷ daysLeft)`. `null` when there is no target date or it is today or past.
- `balanceSign`: `-1` lowers the balance, `+1` raises it, `0` means a transfer or top-up that doesn't change it.
- `recentTransactions` holds the latest 5 **confirmed** transactions. Drafts never appear here.

## Options

### `GET /api/options`
Values for dropdowns: `{"categories": [{"code","label"}], "kinds": [{"code","label","balanceSign"}]}`.
Send the `code` values back in requests.

## Recording: drafts → review → confirm

Every new entry, typed or manual, starts as a **draft**. Drafts are saved, so they survive a refresh, but
they **never** affect any total. Only `POST /api/drafts/confirm` moves them into the ledger.

Entry body (manual create, draft edit, transaction edit):

```json
{ "name": "Lunch", "amount": "12.50", "category": "food_and_beverage", "kind": "expense",
  "occurredOn": "2026-12-02", "essential": false }
```

- `kind` is one of `expense`, `income`, `refund`, `transfer`, `top_up`.
- `transfer` and `top_up` never change the balance.
- `essential: true` is honoured only for `expense`. Such an expense reduces remaining essentials instead of
  the flexible balance.

| Endpoint | Body | Response |
|---|---|---|
| `GET /api/drafts` | | `200` list of drafts |
| `POST /api/drafts/text` | `{"text": "Lunch RM12.50, dinner RM20, Grab RM8"}` (≤1000 chars) | `201 {"created": [draft…], "parser": {"code","label"}, "notes": ["…"]}` |
| `POST /api/drafts` | entry body | `201` the new draft |
| `PUT /api/drafts/{id}` | entry body | `200` the updated draft |
| `POST /api/drafts/confirm` | `{"ids": ["uuid", …]}` | `200 {"confirmedCount": 3, "summary": {…as in dashboard}}` |
| `POST /api/drafts/discard` | `{"ids": ["uuid", …]}` | `204` |

- `parser.code` is `text_ai` (ILMU) or `text_rules` (the basic built-in parser). Show the label, so
  AI-extracted entries are never presented as manual.
- `notes` holds user-facing remarks, e.g. an item with no amount was skipped.
- **Confirm is all-or-nothing and exactly-once.** If any id is no longer a pending draft (already
  confirmed, discarded, or not yours), nothing is saved and you get `400` with
  `error.code = "INVALID_REQUEST"`. Refresh the draft list and retry.
- Draft fields: `id`, `batchId`, `name`, `amount`, `kind`, `balanceSign`, `category`, `occurredOn`, `essential`,
  `source`, and `willCountTowardBalance`. That last one is `false` when the draft is dated before the
  balance date: it will be saved to history only.

## Activity: confirmed transactions

| Endpoint | Response |
|---|---|
| `GET /api/transactions?category=food_and_beverage&month=2026-12` (both optional) | `200` list, newest first |
| `GET /api/transactions/{id}` | `200` one transaction |
| `PUT /api/transactions/{id}` with an entry body | `200` updated. The balance changes by exactly the difference. |
| `DELETE /api/transactions/{id}` | `204`. Its effect on the balance is removed. |

- There is no create endpoint. Confirmed transactions only come from drafts.
- Another user's id returns `404`.
- `countsTowardBalance: false` marks history-only entries dated before the balance date.

Later states add: goals CRUD, What-if, and settings.
