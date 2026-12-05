# UniBudget backend architecture

> **Source of truth:** the frontend team's RC6 handover (API contract v0.1, schema v0.1, ILMU spec v0.1 and
> Supplement 09). The backend follows it exactly and never changes the Flutter frontend. Route-by-route details
> are in [API.md](API.md); the status report for the frontend team is in [BACKEND_REPORT.md](BACKEND_REPORT.md).

One Java 25 / Spring Boot 4.1 application, serving a JSON REST API under `/api/v1` and deployed as one Docker
image on Render. It holds no web pages: the only client is the Flutter Android app.

```
Flutter app ──HTTPS JSON, Bearer token──▶ REST controllers ──▶ services ──▶ repositories (JdbcClient) ──▶ Supabase Postgres
                                              │                   │
                                              │                   ├──▶ pure rule classes (LedgerRules, PlanRules,
                                              │                   │    SubscriptionRules, ReportMath, CopilotFacts)
                                              │                   ├──▶ RevisionGuard + IdempotencyService (every write)
                                              │                   └──▶ AiChatClient ──▶ ILMU /chat/completions, /audio/transcriptions
                                              └──▶ SupabaseAuthClient ──▶ Supabase Auth /auth/v1
```

## Request path

1. **Authentication:**
   - The app signs in through `/auth/*`. The backend calls Supabase Auth and returns Supabase's access and refresh
     tokens.
   - Every other route needs `Authorization: Bearer <access token>`.
   - `SecurityConfig` checks the token's ES256 signature against Supabase's public keys (JWKS), plus its issuer,
     audience (`authenticated`) and expiry.
   - The user id is always the token's `sub` claim, never a value sent by the app.
2. **Controller:** validates the input against the exact RC6 vocabularies (`Vocabulary`) and limits, then calls
   one service method.
3. **Service, in one database transaction:**
   - Every write runs `RevisionGuard.lockAndCheck`: it locks the user's profile row and compares the request's
     `expectedRevision`, returning `409 STALE_REVISION` if they differ.
   - Then it writes, and bumps the revision exactly once.
   - Writes that take an `Idempotency-Key` run through `IdempotencyService`, which stores the key and the response
     in the same transaction. A retry with the same key and body replays the first response; a different body
     gets `409`.
4. **Response:** success is `{ "data": …, "revision": n }`. Errors are
   `{ "error": { "code", "message", "fieldErrors", "requestId" } }`, from `ApiExceptionHandler`, which never echoes
   request bodies or exposes stack traces.

## Packages (`src/main/java/my/unibudget`)

| Package | Responsibility | Key classes |
|---|---|---|
| `auth` | Register, sign in, refresh, sign out, password reset with an emailed code | `AuthApiController`, `SupabaseAuthClient`, `AppUser` |
| `account` | Profile, onboarding draft and completion, financial profile, the start-up snapshot | `AccountApiController`, `OnboardingService`, `BootstrapService`, `ProfileRepository` |
| `ledger` | Transactions, drafts, duplicates, keep-both, partial confirm, balance adjustments, TNG history import, the financial summary | `LedgerService`, `LedgerRules`, `SummaryService`, `Vocabulary`, `RecordInput` |
| `plans` | Goals with a funding queue: pin, make first, pause/resume, allocate, release | `PlanService`, `PlanRules` |
| `reports` | Period reports, weekly bars, forecast, read-only what-if | `ReportService`, `ReportMath` |
| `subscriptions` | Tracked subscriptions, cost estimates, renewal reserves, reminders, detection with remembered decisions | `SubscriptionService`, `SubscriptionRules` |
| `ai` | ILMU gateway: copilot, category suggestions, conversation history, voice and receipt extraction | `IlmuChatClient`, `CopilotService`, `CopilotFacts`, `CategorySuggestionService`, `VoiceExtractionService`, `ReceiptExtractionService`, `StrictJson`, `AiRateLimiter` |
| `more` | Preferences, profile picture, support tickets | `PreferenceService`, `SupportService`, `Images` |
| `consistency` | Revision checks and idempotency | `RevisionGuard`, `IdempotencyService` |
| `api` | Response envelope, errors, paging, request ids, health | `ApiResponse`, `ApiExceptionHandler`, `Page`, `HealthController` |
| `common` | Money type and exception types | `Money`, `ApiException`, `ValidationException`, `NotFoundException` |
| `config` | Settings, security, clock (Asia/Kuala_Lumpur), OpenAPI | `AppProperties`, `SecurityConfig`, `ClockConfig`, `OpenApiConfig` |

The RC6 business rules were **ported from the Dart source, not redesigned**:
- `LedgerRules`: `valid`, `same`, `match`, `status`.
- `PlanRules`: the funding queue.
- `SubscriptionRules`: `nameKey`, annual and monthly cost, reserve window.
- `ReportMath`: periods, forecast band, Dart's half-away-from-zero rounding.
- `CopilotFacts`: RC6 `LocalCopilot`.
- `CategorySuggestionService.localCategory`: RC6 `suggestLocalCategory`.

These are pure classes with no I/O, covered by unit tests.

## Financial rules and where they live

| Rule | Enforced in |
|---|---|
| Money is integer sen; no floats anywhere | `bigint` columns, `Money`, input validation |
| Balance = opening + Σ confirmed non-history cash deltas − deltas already inside the opening snapshot + Σ balance adjustments | `SummaryService` (computed in SQL, never stored) |
| Expense subtracts; Income and Refund add; Transfer has no cash effect | `SummaryService`, `LedgerRules` |
| Planned = essentials + emergency reserve + base goal + Σ plan reserves + eligible subscription renewal reserves | `SummaryService`, `SubscriptionRepository.reserveSen` |
| Flexible = balance − planned; negative is valid | `SummaryService` |
| Only confirmed records count; drafts and imported history have zero cash effect | `SummaryService` filters, `LedgerService.confirm` |
| A confirmed record must be `valid` (name, amount 1..99,999,999 sen, real category, reviewed type, past date) | `LedgerRules.valid`, `LedgerService` |
| Duplicates are flagged, never merged silently; "keep both" is an explicit choice | `LedgerRules.match`, `LedgerService.keepBoth` |
| A renewal reserve counts once and stops when its exact payment is confirmed | `SubscriptionRules.reserveSen` |
| Expected income is never cash | used only by forecast and what-if inputs |
| What-if, forecast and reports are read-only | `ReportService` (read-only transactions) |
| AI never decides money or writes data | see [AI boundary](#ai-boundary) |
| Every query is scoped by `user_id`; other users' ids return 404 | repositories; RLS on, grants revoked from `anon`/`authenticated` |

## AI boundary

ILMU (OpenAI-compatible) is called only from `IlmuChatClient`, with the key held on the server.

| Feature | Model | What AI does | What code does |
|---|---|---|---|
| Copilot (`/ai/copilot`) | `ilmu-glm-5.3-flash` | Rewords an answer | Computes every figure (`CopilotFacts`). Rejects the AI text if it contains any RM amount that isn't a computed fact, JSON, code or links. Refuses requests to change data. |
| Categorize (`/ai/categorize`) | Flash | Suggests a category when the RC6 rules are unsure | Accepts only an exact RC6 category. Never for Transfer. Masks long digit runs before sending. |
| Voice (`/ai/voice/transcribe`, `/ai/voice/extract`) | `ilmu-asr-v4.2`, then Flash with prompt v0.2 | Transcribes speech; proposes drafts | `StrictJson` checks exact keys and types. Recomputes counts and totals. Never picks a candidate amount. Blocks the whole batch on any ambiguity. |
| Receipt (`/ai/receipt/extract`) | `ilmu-vision-v1.3` | Reads the receipt | Strict schema. Checks the arithmetic. MYR only, no future dates. Flags day/month-ambiguous dates. Returns one draft for review. |

Shared guarantees:
- AI routes never write financial data. Drafts are saved only through `/drafts` after the user reviews them.
- Prompts, replies, images, audio and transcripts are never logged or stored. The only exception is copilot
  history, kept 30 days so the user can see past answers.
- Any ILMU failure (timeout, HTTP error, malformed answer, bad configuration) becomes `AiUnavailableException`:
  - the copilot and categorize fall back to the RC6 rules;
  - voice extraction falls back to the RC6 local parser;
  - scanning and transcription return `503 AI_UNAVAILABLE`, so the app offers manual entry.
- Per-user rate limits (`AiRateLimiter`) protect the ILMU quota and credit.

## Database (Flyway, `src/main/resources/db/migration`)

| Migration | Tables |
|---|---|
| `V2__rc6_core_schema.sql` | `users`, `financial_profiles` (with the `revision` counter), `onboarding_drafts`, `ledger_records`, `balance_adjustments`, `financial_plans`, `mutation_keys` (idempotency) |
| `V3__ledger_draft_order.sql` | Draft ordering for duplicate detection |
| `V4__subscriptions.sql` | `subscriptions`, `subscription_events` |
| `V5__preferences_support_ai_history.sql` | `user_preferences`, `user_avatars`, `support_tickets`, `support_attachments`, `ai_conversations`, `ai_turns` |
| `V1__init_schema.sql` | Legacy pre-RC6 tables (`profiles`, `goals`, `transactions`, `transaction_drafts`), no longer used; removal awaits the team's OK ([TEST_DATA_RESET_PROPOSAL.md](TEST_DATA_RESET_PROPOSAL.md)) |

Every table:
- references the user with `on delete cascade`;
- has row-level security enabled, with no policies and privileges revoked from `anon` and `authenticated`, so
  the public Supabase key cannot reach financial data;
- is reached only by the backend's database user.

Flyway keeps its history in the `flyway_meta` schema, which the Supabase REST API doesn't expose.

## Environment variables

| Name | Purpose |
|---|---|
| `SUPABASE_URL`, `SUPABASE_ANON_KEY` | Supabase Auth calls and token checks (server only) |
| `DATABASE_URL`, `DATABASE_USERNAME`, `DATABASE_PASSWORD` | Postgres through the Supabase session pooler |
| `ILMU_API_KEY` | ILMU; blank turns on the fallbacks above |
| `ILMU_BASE_URL`, `ILMU_MODEL`, `ILMU_VISION_MODEL`, `ILMU_ASR_MODEL` | Optional overrides (defaults: `https://api.ilmu.ai/v1`, `ilmu-glm-5.3-flash`, `ilmu-vision-v1.3`, `ilmu-asr-v4.2`) |
| `TEST_DATABASE_URL`, `TEST_DATABASE_USERNAME`, `TEST_DATABASE_PASSWORD` | Tests only: a separate, disposable Supabase project |
| `PORT` | HTTP port (set by the host) |

Pasted values are trimmed of stray spaces, line breaks and quotes. Secrets live only in `.env` (git-ignored) and
in the Render dashboard.

## Testing

- **Unit tests** cover the pure rule classes, strict AI parsing, the voice and receipt gates (Supplement 09 I-04,
  V01–V05) and the configuration. AI tests use `FakeAi`, so they never call ILMU.
- **Integration tests** wire the real services against the disposable test database with a fixed clock
  (2026-12-03). They cover the contract test vectors, stale revisions, idempotent replay, cross-user 404s, import,
  subscriptions, AI history and the More tab.
- **Contract tests** (`AuthApiContractTest`) cover the HTTP layer and token validation with MockMvc.
- **Manual live checks:**
  - `IlmuLiveCheck`, which runs only with `ILMU_LIVE=1` or `ILMU_LIVE_CAPTURE=1`;
  - `scripts/smoke-*.ps1` against staging; the user types the password and it is never printed.

## Delivery history

| Stage | Scope | Status |
|---|---|---|
| R1 | Foundations: config, errors, security, revision and idempotency | Done |
| R2 | Accounts, onboarding, bootstrap | Done |
| R3 | Ledger, drafts, duplicates, balance adjustments | Done |
| R4 | Plans and the funding queue | Done |
| R5 | Dashboard summary, reports, forecast, what-if | Done |
| R6 | ILMU copilot and category suggestions | Done |
| R7 | TNG import, subscriptions, password reset, preferences, avatar, support, copilot history | Done |
| Supplement 09 option B | Voice transcription and extraction, receipt scan | Done; live-checked on staging |
| Frontend integration | Flutter app connected to staging | In progress (frontend team) |
