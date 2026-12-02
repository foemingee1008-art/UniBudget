# UniBudget

UniBudget is a hackathon MVP for Malaysian university students.
It is a financial decision-support app, not a spending restriction app.

## Product goal
Help a student understand how a planned purchase affects their flexible balance and savings goals.

## MVP user journey
Onboarding → transaction draft → user approval → dashboard update → goal → what-if analysis.

## Non-negotiable financial rules
- Store MYR as integer sen, never floats.
- Only confirmed transactions affect balance and reports.
- Expected income is not current cash.
- Flexible balance = current balance - remaining essential expenses - emergency reserve - active goal reserved funds.
- A negative flexible balance is valid.
- What-if is read-only and never creates a transaction.
- AI may extract and explain, but deterministic code calculates money and writes data.
- Never expose API keys or user financial data in the client, logs, or Git.

## Scope
The frozen RC6 Flutter frontend and its handover contracts (API contract v0.1, schema v0.1, ILMU spec v0.1) are the source of truth; follow them exactly. Build in this order: R1 foundations, R2 accounts and onboarding, R3 ledger, R4 plans, R5 dashboard/reports/what-if, R6 ILMU (categorize, copilot); then R7 import, subscriptions, preferences and support if time allows.
TNG PDF parsing, OCR, voice recording and notification detection stay on the device; the backend only receives reviewed data. No bank integrations or payment execution.
Never modify the frontend; the frontend teammate writes the Flutter networking code.

## Working style
Read relevant files before making claims. Keep changes focused. Run lint, type checks, and the relevant tests after each feature. Do not use mock data where a real implementation is required. Ask before destructive commands, production deployment, or pushing code.