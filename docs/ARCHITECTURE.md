# UniBudget architecture

> **Frontend ownership:** the product frontend is designed and built by the frontend team (prototype in
> `frontend/`, never modified by backend work). The Thymeleaf pages in `src/main/resources/templates` are a
> **test-only dummy UI** for exercising the backend until that frontend is ready.

One Java 25 Spring Boot 4.1 application. Server-rendered Thymeleaf pages, Supabase Auth for passwords,
Supabase Postgres for data, ILMU (OpenAI-compatible) for optional AI. One Docker deploy.

```
Browser ──HTML forms──▶ Spring MVC controllers ──▶ services ──▶ repositories (JdbcClient) ──▶ Supabase Postgres
                              │                        │
                              │                        ├──▶ FinanceCalculator (pure, all money maths)
                              │                        └──▶ AiChatClient ──▶ ILMU /v1/chat/completions
                              └──▶ SupabaseAuthClient ──▶ Supabase Auth /auth/v1 (sign-up / sign-in only)
```

## Packages (`src/main/java/my/unibudget`)

| Package | Responsibility | Key classes |
|---|---|---|
| `config` | Settings, security, clock (Asia/Kuala_Lumpur) | `AppProperties`, `SecurityConfig`, `WebConfig`, `ClockConfig` |
| `common` | Money type, errors | `Money` (integer sen), `NotFoundException`, `DomainException`, `GlobalExceptionHandler` |
| `auth` | Sign-up/sign-in via Supabase Auth, server session | `SupabaseAuthClient`, `AuthController`, `AppUser` |
| `profile` | Financial setup, onboarding gate, settings | `FinancialProfile`, `ProfileService`, `OnboardingController`, `SettingsController`, `OnboardingInterceptor` |
| `transaction` | Confirmed ledger, Activity screen | `Transaction`, `EntryDetails`, `TransactionKind`, `Category`, `TransactionService`, `ActivityController` |
| `draft` | Manual/text → drafts → review → confirm | `DraftService`, `DraftParserService`, `RuleBasedDraftParser`, `AiDraftExtractor`, `RecordController` |
| `goal` | Savings goals and reservations | `Goal`, `GoalService`, `GoalController` |
| `finance` | Summary, dashboard, What-if, explanations | `FinanceCalculator`, `SummaryService`, `WhatIfService`, `ExplanationService`, `DashboardController`, `WhatIfController` |
| `ai` | ILMU client behind an interface | `AiChatClient`, `IlmuChatClient`, `AiUnavailableException` |

Each feature package holds its own domain record, repository, service, form and controller.

## Financial rules and where they live

| Rule | Enforced in |
|---|---|
| Money is integer sen; input parsed without floats | `Money.parse`, `bigint` columns |
| Balance = opening balance + confirmed transactions dated on/after `balance_as_of` | `FinanceCalculator.summarize` |
| Transfers/top-ups don't change balance; income/refunds add; expenses subtract | `TransactionKind.balanceSign` |
| Essential expenses reduce remaining essentials (floor 0), not counted twice | `FinanceCalculator.summarize` |
| Planned = remaining essentials + emergency reserve + **active** goal reservations | `FinanceCalculator.summarize` |
| Flexible = balance − planned; negative is valid | `FinanceCalculator.summarize` |
| Expected income is never cash | not used in balance; shown as context only |
| Drafts never affect totals; confirm applies once (row lock + delete in one DB transaction) | `DraftService.confirm`, `DraftRepository.lockForConfirm` |
| What-if is read-only | `WhatIfService` has no write dependencies |
| AI proposes text only; Java validates every field and computes every number | `AiDraftExtractor`, `ExplanationService` |
| Every query scoped by `user_id`; Supabase API roles have no table access | repositories, `V1__init_schema.sql` |

## Screens and routes

| Route | Screen |
|---|---|
| `GET/POST /login`, `/signup`, `POST /logout` | Auth |
| `GET/POST /onboarding` → `/goals/new?onboarding` | Onboarding (financial setup, then optional first goal) |
| `GET /` | Dashboard |
| `GET /record`, `POST /record/text`, `/record/manual`, `/record/drafts/{id}`, `/record/confirm`, `/record/discard` | Record + draft review |
| `GET /activity`, `/activity/{id}/edit`, `POST /activity/{id}`, `/activity/{id}/delete` | Activity |
| `GET /goals`, `/goals/new`, `/goals/{id}/edit`, `POST /goals`, `/goals/{id}`, `/goals/{id}/pause|resume|delete` | Goals |
| `GET/POST /what-if` | What-if |
| `GET/POST /settings` | Settings |

## Database (Flyway, `src/main/resources/db/migration`)

`profiles`, `goals`, `transactions`, `transaction_drafts`: see `V1__init_schema.sql`. All reference
`auth.users(id)` with `on delete cascade`. RLS is enabled with no policies and privileges are revoked from
`anon`/`authenticated`, so the public anon key cannot reach financial data through Supabase's REST API.

## Environment variables

| Name | Purpose |
|---|---|
| `SUPABASE_URL`, `SUPABASE_ANON_KEY` | Supabase Auth calls (server-side only) |
| `DATABASE_URL`, `DATABASE_USERNAME`, `DATABASE_PASSWORD` | Postgres via the Supabase session pooler |
| `ILMU_API_KEY`, `ILMU_BASE_URL`, `ILMU_MODEL` | ILMU; blank key → deterministic fallbacks |
| `PORT` | HTTP port (host-provided) |

## Delivery states

| State | Scope | Done when |
|---|---|---|
| 1. Architecture | Packages, domain, services, schema, routes, minimal pages, unit tests | Builds; financial-rule tests pass |
| 2. Supabase + auth | Create project, apply migration, sign-up/sign-in/sign-out end to end | Fresh account reaches onboarding locally |
| 3. Onboarding + dashboard | Multi-step onboarding like the prototype, dashboard + breakdown | Darren's numbers (RM580 planned, RM270 flexible) on screen |
| 4. Record + activity | Manual and text drafts, review/edit/confirm/discard, activity edit/delete | Drafts survive refresh; confirm applies once |
| 5. Goals | Create/edit/pause/delete with reservations | Pausing a goal frees its reservation |
| 6. ILMU | Live AI draft extraction and What-if explanation, with fallbacks | Works with and without the key |
| 7. Frontend integration | Connect the frontend team's UI to the backend (interface to be agreed) | Real UI runs the full journey |
| 8. Deploy + acceptance | Dockerfile, host deploy, README, acceptance checks, student test | Public URL passes every acceptance check |
