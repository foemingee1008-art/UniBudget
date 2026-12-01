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
Do not implement TNG PDF parsing, OCR, subscriptions, forecasting, bank integrations, or voice recording until the core MVP is deployed.

## Working style
Read relevant files before making claims. Keep changes focused. Run lint, type checks, and the relevant tests after each feature. Do not use mock data where a real implementation is required. Ask before destructive commands, production deployment, or pushing code.