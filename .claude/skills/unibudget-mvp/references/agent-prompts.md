# Prompts for implementation agents

Paste the relevant prompt into an agent after it has access to the repository. Agents should read the project skill first.

## Lead implementation agent

```text
Use $unibudget-mvp. Build the smallest deployable UniBudget web MVP in this repository.

Treat `UniBudget_V3_0_RC6_Full_Preview.html` as a visual interaction reference only. Do not ship it as an iframe or preserve its mock state as production functionality. Use Next.js + TypeScript + Supabase if credentials are available; otherwise create a local development adapter with the same repository interfaces and document exactly what needs configuring for production.

Deliver the required vertical slice: auth, onboarding, manual/text-to-draft transactions with review and approval, persisted transactions and goals, deterministic dashboard calculation, and read-only What-if with a grounded supportive explanation. Use integer sen for all financial values. Do not implement PDF parsing, OCR, subscriptions, or forecasts until this works and is deployed.

At each stage, run relevant checks. Do not fabricate API results, import success, authentication, or AI processing. Do not expose any API key client-side. Finish with a concise README covering local setup, environment variables, database setup, tests, deployment, and the demo walkthrough.
```

## Backend/data agent

```text
Use $unibudget-mvp and implement only the persisted data, authorization, and calculation layer. Read `references/product-spec.md` first.

Create migrations/schema, RLS/user isolation, transaction draft approval, goal management, and a single authoritative financial summary service. Use integer sen throughout. A transaction must change current balance exactly once only after confirmation. What-if must be pure/read-only. Return typed data contracts suitable for the UI.

Do not add PDF/OCR/import integrations or call an LLM. Add focused tests for the financial invariants and report migration/configuration steps without applying production changes unless authorized.
```

## Frontend integration agent

```text
Use $unibudget-mvp. Implement the dashboard, onboarding, record/review, goals, and What-if UI against existing application services. Use the supplied HTML preview for visual direction, but replace mock state and sample-only claims with live loading, empty, error, and success states.

Never calculate financial values independently when the server summary is available. Preserve the draft-then-confirm interaction: previews are editable and do not update the dashboard; confirmation refreshes data. Make the primary mobile experience polished enough for a two-minute demo.
```

## AI integration agent

```text
Use $unibudget-mvp. Add server-only AI integrations for (1) extracting editable transaction drafts from typed natural language and (2) explaining a pre-calculated What-if result.

The app, not the model, computes every amount and writes every record. Enforce a strict JSON schema for drafts, validate amounts/dates/categories, minimize financial context, and treat user text as untrusted data. The explanation must be non-judgmental, state its assumptions, and never claim that a hypothetical purchase happened. Provide a deterministic fallback if the AI service is unavailable.
```

## QA/demo agent

```text
Use $unibudget-mvp to test the product as a student named Darren: onboard with RM850, RM280 essential costs, RM100 emergency reserve, a travel goal, then confirm RM12.50 lunch, RM20 dinner, and RM8 Grab expenses. Simulate an RM180 concert ticket.

Verify all totals, especially that the what-if is read-only and drafts do not affect totals until confirmed. Check mobile layout, empty/loading/error states, user isolation if auth is configured, and deployment readiness. Report only reproducible defects, severity, evidence, and the smallest recommended fix.
```
