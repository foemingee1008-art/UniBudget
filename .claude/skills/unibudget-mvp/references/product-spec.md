# UniBudget: product and build specification

## One-sentence concept

UniBudget is an AI financial copilot for Malaysian university students: it turns confirmed spending and goals into a clear flexible balance, then explains what a potential purchase changes.

It is a **decision-support product**, not a spending restriction tool and not a generic chatbot.

## User and demo story

The primary user is a student living on a finite allowance, possibly with part-time income, who wants to save for something meaningful while still participating in university life.

Demo story:

1. Darren has RM850 currently available, RM280 of essential costs left this month, a RM100 emergency reserve, and a travel goal.
2. He records “Lunch RM12.50, dinner RM20, Grab RM8.”
3. UniBudget produces three editable drafts and he confirms them.
4. The dashboard shows the updated balance and flexible funds after his goal allocation.
5. Darren asks whether a RM180 concert ticket fits. UniBudget shows the remaining flexible balance and explains the trade-off without making the choice for him.

## MVP screens

| Screen | Required behaviour |
| --- | --- |
| Auth | Email/password or magic-link sign-in. A demo login may be supplied, but no fake production authentication. |
| Onboarding | Capture current available balance, expected monthly income, remaining essential expenses, emergency reserve, and optional first goal. |
| Dashboard | Show current balance, planned funds, flexible balance, a short breakdown, recent confirmed transactions, and a shortcut to What-if. |
| Record | Manual transaction form plus a natural-language text input. The AI/parser returns drafts; the user can edit category, amount, date, and name before approving. |
| Activity | List confirmed transactions; basic category and date filtering is enough. |
| Goals | Create, edit, pause, and delete a goal. Each active goal can reserve money from current funds. |
| What-if / Copilot | Enter item and amount. Calculate the result server-side, then return a concise explanation based only on the supplied financial context. |

## Scope tiers

### Must ship

- Authentication and user data isolation.
- Onboarding and editable financial profile.
- Confirmed transaction create/read/update/delete.
- Draft review and approval flow.
- One or more active goals with reserved funds.
- Dashboard calculation and breakdown.
- What-if calculation and grounded AI explanation.
- Deployment, a README, and one real student usability test.

### Nice if time permits

- Natural-language parser powered by an LLM; otherwise support a constrained parser and label it clearly.
- Category totals and a monthly bar/pie chart.
- Voice-to-text input that feeds the same draft endpoint.
- Seeded sample TNG import review flow; do not call it a real PDF import.

### Do not start until the MVP is deployed

- Encrypted TNG PDF parsing and historical reconciliation.
- OCR/screenshot extraction.
- Automatic subscription detection.
- Forecasting, dynamic reallocations, notifications, business mode, bank/e-wallet integrations.

## Recommended technical shape

Use a single Next.js TypeScript repository deployed to Vercel.

- **UI:** React components and CSS/Tailwind, rebuilt from the supplied prototype rather than embedding its large `srcdoc` demo.
- **Auth and data:** Supabase Auth + Postgres with Row Level Security on every user-owned table.
- **Server:** Next route handlers or server actions validate sessions and own all mutations/calculations.
- **AI:** one server-only route. The UI never sees an API key. Pass a minimized, structured context, not raw database dumps.
- **Money:** integer `amount_sen`; format only at the UI boundary.

This keeps the demo easy to deploy and avoids synchronizing a separate backend service.

## Minimal data model

```text
profiles
  user_id (PK/FK auth.users), display_name, onboarding_complete,
  current_balance_sen, expected_monthly_income_sen,
  remaining_essential_sen, emergency_reserve_sen, updated_at

goals
  id, user_id, name, target_amount_sen, reserved_amount_sen,
  target_date nullable, status (active|paused), created_at

transactions
  id, user_id, occurred_on, name, category,
  kind (expense|income|transfer|refund|top_up), amount_sen,
  status (confirmed), created_at

transaction_drafts
  id, user_id, batch_id, occurred_on, name, category,
  kind, amount_sen, source (manual|text_ai|voice), created_at
```

For the MVP, create drafts separately and move/copy only approved entries into `transactions`. Never aggregate drafts into dashboard totals.

## Calculations

All values are in sen.

```text
activeGoalReservedFunds = sum(reserved_amount_sen for active goals)
plannedFunds = remaining_essential_sen + emergency_reserve_sen + activeGoalReservedFunds
flexibleBalance = current_balance_sen - plannedFunds

whatIfRemainingFlexible = flexibleBalance - proposedPurchaseAmount
```

When a confirmed expense is created, reduce `current_balance_sen`. A confirmed income/refund increases it. Transfers and top-ups must have an explicit product rule; the MVP can exclude them from balance mutation unless both sides are modeled. Keep this rule visible in the code and UI.

## API/application contracts

The exact route names may vary, but maintain these boundaries:

| Operation | Input | Output |
| --- | --- | --- |
| Financial summary | authenticated user | balance, planned funds, flexible balance, breakdown |
| Create drafts | user text or typed form | editable draft records; no balance change |
| Confirm drafts | draft IDs and edited values | confirmed transaction records plus new summary |
| Goals CRUD | validated goal fields | persisted goal and recalculated summary |
| What-if | description, positive amount | deterministic impact fields and an AI explanation |
| Copilot message | question | constrained response grounded in current summary and relevant records |

Use a consistent JSON envelope and actionable validation errors. Protect all user-owned reads and writes by authenticated user ID.

## AI behaviour

For text-to-draft, request a strict JSON array with `name`, `amount_sen`, `category`, `kind`, and `occurred_on`. Validate every field server-side. If information is uncertain, return `Uncategorized` or a clarification rather than inventing details.

For What-if, calculate numbers before the AI call. Give the model only the proposed item/amount, summary, active goals, and assumptions. Require it to explain consequences, caveats, and options in a short supportive response. Never permit it to call mutations or claim a purchase was made.

## Acceptance checks

- A user cannot read another user’s rows.
- A rejected/unconfirmed draft does not change the dashboard.
- Approving an RM40.50 expense lowers balance exactly RM40.50 once.
- An RM180 what-if changes only the preview result, never the dashboard state.
- Historical/demo records are visibly marked and not silently used as live imports.
- A fresh user can complete the demo journey without editing source code.
