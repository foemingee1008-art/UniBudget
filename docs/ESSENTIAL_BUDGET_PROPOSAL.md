# Proposal: essential expenses as a consumable monthly budget

> Status: **proposal only. Nothing is implemented or deployed.** Answers the frontend team's "Financial Engine
> Enhancement Request" (static fund reservation → dynamic budget allocation). Every change below is additive and
> keeps the distributed Competition Edition APK working unchanged.

## 1. Root cause (confirmed in the current source)

`SummaryService.summary` computes, in one SQL statement:

```
planned  = financial_profiles.essential_sen + reserve_sen + base_goal_sen
         + SUM(financial_plans.reserved_sen) + eligible subscription renewal reserves
flexible = balance − planned
```

`essential_sen` is the number the user typed at onboarding ("essential expenses still due this month") or later
through `PATCH /financial-profile`. **Nothing in the backend ever reduces it.** A confirmed RM20 meal lowers
`balance` by 2,000 sen while `planned` stays the same, so `flexible` drops by RM20. The teammate's example
reproduces exactly: 73,970 − 74,780 = −810, then 71,970 − 74,780 = −2,810.

This is a faithful port of RC6 (which behaves the same on the device). It is a gap in the original model, not a
backend regression. It also differs from the project rule "flexible = balance − **remaining** essential
expenses − …", which this proposal brings the code in line with.

What already works and is reused, not duplicated:

| Allocation | Current behaviour | Change needed |
|---|---|---|
| Subscriptions | A renewal reserve counts once and **stops automatically** when its exact payment is confirmed (`SubscriptionRules.reserveSen`). No double counting today. | None |
| Plans | `POST /plans/{id}/release` returns a plan's reserve to flexible; spending it afterwards nets to zero. | None in phase 1 (see §3) |
| Emergency reserve | Changed only by the user through `PATCH /financial-profile`. | None in phase 1 (see §3) |
| Essentials | Static. | **This proposal** |

## 2. Financial model and calculation rules

**Budget period:** the calendar month in Asia/Kuala_Lumpur, the same month that already drives
`monthExpenseSen`.

```
essentialBudgetSen     = financial_profiles.essential_sen                       (meaning unchanged: this month's essential budget)
essentialSpentSen      = max(0, Σ confirmed, non-history Expense with fundingSource = ESSENTIAL dated in this month
                                − Σ confirmed, non-history Refund  with fundingSource = ESSENTIAL dated in this month)
essentialRemainingSen  = max(0, essentialBudgetSen − essentialSpentSen)

planned  = essentialRemainingSen + reserve + baseGoal + Σ plan.reserved + eligible subscription reserves
flexible = balance − planned                                                   (negative still allowed, never clamped)
```

All values are integer sen and are **computed in SQL on every read, never stored**. That one choice gives most of
the safety requirements for free:

- Editing a record (amount, date, type, funding source) or deleting it recomputes consumption on the next read.
  There is no stored "used" counter that could drift or be consumed twice.
- Drafts (`status = 'draft'`) and imported history (`history = true`) are excluded by the same filters the
  balance already uses.
- Idempotent replay and stale revisions behave exactly as today: a replay returns the stored first response,
  and a replayed write cannot add consumption because there is nothing to add to.
- It runs inside the existing write transaction, so the summary returned by a write is consistent with it.

**Worked examples** (teammate's figures: balance 73,970; essentials 28,000; plans 35,000; reserve 10,000;
subscriptions 1,780):

| Event | Balance | Essential remaining | Planned | Flexible |
|---|---|---|---|---|
| Start | 73,970 | 28,000 | 74,780 | −810 |
| RM20 meal, ESSENTIAL | 71,970 | 26,000 | 72,780 | **−810** (unchanged) |
| RM20 meal, FLEXIBLE or no source | 71,970 | 28,000 | 74,780 | −2,810 |
| RM300 ESSENTIAL from the start (over budget by RM20) | 43,970 | 0 | 46,780 | −2,810 (only the uncovered RM20 lowers flexible) |
| RM5 ESSENTIAL refund after the RM20 meal | 72,470 | 26,500 | 73,280 | −810 |

**Behaviour by type:**

| Record | Effect |
|---|---|
| Expense, ESSENTIAL | Lowers cash and remaining essential budget; flexible unchanged for the covered part. |
| Expense, FLEXIBLE or null | Lowers cash and flexible (today's behaviour). |
| Expense beyond the remaining budget | The uncovered part lowers flexible (follows from the `max(0, …)`). |
| Refund, ESSENTIAL | Restores budget (net spent never below 0) and adds cash. |
| Income | Adds cash; never reallocates anything. `fundingSource` must be null. |
| Transfer | No cash effect, as today. `fundingSource` must be null. |
| Subscription payment | Unchanged: the existing exact-payment match releases the renewal reserve. Tag it FLEXIBLE or leave it null; tagging it ESSENTIAL would consume essentials **and** release the reserve, so the API rejects ESSENTIAL when the category is `Subscriptions`. |
| Draft | No effect until confirmed; the chosen source is kept on the draft and applied on confirmation. |
| TNG history import | No effect (`history = true` is excluded). |

## 3. Funding sources

Phase 1 adds **two** values: `ESSENTIAL` and `FLEXIBLE`. `null` means "not chosen" and behaves exactly like
FLEXIBLE, which is how every existing record and every request from the current APK is treated.

The other proposed sources are deliberately left out of phase 1, because existing mechanisms already cover them
and a second path would create the duplicate release logic the request warns against:

- **SUBSCRIPTION:** already automatic through the exact-payment match.
- **PLAN:** the user releases the plan (existing route), then records the purchase. Phase 2 could add an optional
  `planId` that releases and records in one atomic write, reusing `PlanService.release`.
- **EMERGENCY:** the user lowers the reserve explicitly (existing `PATCH /financial-profile`), which is the
  explicit authorisation the request asks for. Phase 2 could add a one-step "pay from emergency reserve".

Category and funding source stay separate fields. The backend **never infers** a source from the category, so
"Food & Beverage" can be either. The app may pre-select ESSENTIAL for typical essential categories, and ILMU
categorize may later return a `suggestedFundingSource`, but only the user's explicit choice is saved.

## 4. Budget lifecycle

| Question | Proposed rule |
|---|---|
| Period | Calendar month, MYT. |
| Reset | On the 1st, spent starts again from 0 because only this month's records count; the budget is `essential_sen` again. No stored value is reset, so there is no job to run or miss. |
| Unused budget | Not rolled over. Unused essentials simply stop being reserved and show up as flexible. |
| Editing the budget | `PATCH /financial-profile {essentialSen}` sets **this month's total** essential budget (spent is subtracted from it). Never changes cash. |
| Onboarding mid-month | The user enters what is still due this month. A new account has no ESSENTIAL records yet, so remaining = the entered amount. |
| Next month's amount | **Open decision for the team (§10).** The onboarding figure is "still due this month", which may be less than a full month. Proposed: keep using `essential_sen` and have the app prompt "Check your essential budget for January" on the first open of a new month. |
| Refunds | ESSENTIAL refunds restore budget within the month; net spent never goes below 0. |
| Edits, deletions, source changes | Recomputed automatically (§2). Moving a record to another month moves its consumption. |
| Existing records and accounts | Every existing record gets `funding_source = null` (= FLEXIBLE). Nothing is reclassified retroactively. For existing users the dashboard is **identical** until they tag a new expense ESSENTIAL. |

## 5. Database migration (`V7__essential_funding_source.sql`, additive only)

```sql
alter table public.ledger_records
    add column funding_source text
        check (funding_source in ('ESSENTIAL', 'FLEXIBLE')),
    add constraint funding_source_only_for_spending
        check (funding_source is null or type in ('Expense', 'Refund') or status = 'draft');
create index ledger_records_essential_idx on public.ledger_records (user_id, date)
    where funding_source = 'ESSENTIAL' and status = 'confirmed' and not history;
```

No data is rewritten or deleted. Row-level security and grants are unchanged. Rollback: drop the column and the
index.

## 6. API contract (all additive)

**Record fields**, on `POST /transactions`, `PATCH /transactions/{id}`, `POST /drafts`, `PATCH /drafts/{id}` and
every record in responses:

```json
"fundingSource": "ESSENTIAL"      // or "FLEXIBLE" or null; optional on requests
```

- Omitted on create → null. Omitted on PATCH → unchanged, so editing from the current APK never clears it.
- `422 fieldErrors.fundingSource` when it is set on Income or Transfer, or ESSENTIAL on category Subscriptions.
- Confirming a draft keeps its value.

**Summary** (returned by every financial write and by bootstrap); new fields added, existing ones unchanged in
name and meaning:

```json
{
  "balanceSen": 71970, "plannedSen": 72780, "flexibleSen": -810,
  "todayExpenseSen": 2000, "monthExpenseSen": 2000, "monthIncomeSen": 0, "draftCount": 0,
  "essentialBudgetSen": 28000, "essentialSpentSen": 2000, "essentialRemainingSen": 26000,
  "essentialPeriodStart": "2026-12-01", "essentialPeriodEnd": "2026-12-31"
}
```

`plannedSen` already is "total planned", so no separate `totalPlannedSen` is needed.

**What-if:** `POST /what-if` (Spending mode) accepts an optional `"fundingSource": "ESSENTIAL"`. The part
covered by `essentialRemainingSen` leaves flexible unchanged; only the uncovered part lowers it. The response adds
`coveredByEssentialSen` and `uncoveredSen`. Without the field, the result is exactly today's.

**Example: create an essential expense**

```http
POST /api/v1/transactions
Idempotency-Key: 7f3c…
{"name": "Nasi lemak", "amountSen": 2000, "type": "Expense", "category": "Food & Beverage",
 "source": "Manual Entry", "date": "2026-12-07", "fundingSource": "ESSENTIAL", "expectedRevision": 41}
```

```json
{"data": {"record": {"id": "…", "name": "Nasi lemak", "amountSen": 2000, "type": "Expense",
  "category": "Food & Beverage", "fundingSource": "ESSENTIAL", "…": "…"},
  "summary": {"balanceSen": 71970, "plannedSen": 72780, "flexibleSen": -810,
  "essentialBudgetSen": 28000, "essentialSpentSen": 2000, "essentialRemainingSen": 26000, "…": "…"}},
 "revision": 42}
```

## 7. Impact by module

| Module | Change |
|---|---|
| Financial engine / summary | `SummaryService`: one extra subquery for ESSENTIAL spending this month; new summary fields. The one place every other module reads from. |
| Transaction CRUD, drafts, confirmation | `RecordInput`, `Vocabulary`, `LedgerRules.valid`, the repository: carry and validate `fundingSource`. |
| Financial profile | No schema change; docs clarify `essentialSen` = this month's budget. |
| Plans | None (phase 1). |
| Subscriptions | None; API rejects ESSENTIAL on category Subscriptions. |
| Reports and forecast | Reports unchanged (they total spending by category). The forecast reads `plannedSen`, so it picks up the remaining budget automatically. |
| What-if | `ReportMath.simulate` gains an optional covered-by-essentials split. |
| AI copilot | `CopilotFacts` gets the essential figures from the same summary, so its numbers match the dashboard. Categorize may later add a suggestion only. |
| Database, contract | §5 and §6. |

## 8. Frontend integration

1. Add a "Paid from: Essentials / Flexible" choice on manual entry, draft review and edit, shown only for
   Expense and Refund. The pre-selection is the app's choice; the saved value is the user's.
2. Dashboard: show "Essentials RM260 left of RM280" from the new summary fields.
3. What-if: offer "This is an essential expense" for spending scenarios.
4. Optionally, on the first open of a new month, ask the user to check the essential budget.
5. Make sure the JSON models ignore unknown fields (the current APK must not crash on the new summary and record
   fields; **please confirm this for the Competition Edition build**).

## 9. Complexity, risks and compatibility

- **Size:** about one to two days on the backend: migration, about six classes and tests. No new routes.
- **Backward compatibility:** the current APK never sends `fundingSource`, so all its records are null =
  FLEXIBLE and its users see exactly today's numbers. Only additive JSON fields appear.
- **Risks:**
  - an older app version that fails on unknown JSON fields (confirm, see §8);
  - users misunderstanding "this month's budget" after the 1st (mitigated by the monthly prompt);
  - a subscription tagged ESSENTIAL double-counting (prevented by validation).
- **Deployment:** backend first (safe for the current APK), then the new APK. Nothing is deployed until the team
  approves this contract.

## 10. Decisions needed from the team

1. Monthly reset with no rollover (proposed), or carry unused essentials into next month?
2. Next month's budget: keep `essential_sen` and prompt the user (proposed), or ask for a separate "full monthly
   essential budget" at onboarding?
3. Phase 1 with ESSENTIAL / FLEXIBLE only (proposed), with PLAN and EMERGENCY one-step payments as phase 2?
4. Confirm the current APK ignores unknown JSON fields.

## 11. Regression test plan

Unit tests (pure calculation) and integration tests against the disposable test database, fixed clock:

| # | Case | Expected |
|---|---|---|
| 1 | ESSENTIAL expense within budget | remaining −amount, flexible unchanged |
| 2 | ESSENTIAL expense larger than remaining | remaining 0, flexible lowered by the uncovered part only |
| 3 | Budget already exhausted | every further ESSENTIAL sen lowers flexible |
| 4 | FLEXIBLE and null expenses | today's behaviour exactly |
| 5 | Subscription payment | reserve released once; ESSENTIAL on Subscriptions → 422 |
| 6 | Plan release then purchase | flexible nets to zero; no essential consumption |
| 7 | Emergency reserve lowered explicitly | only through PATCH; never by a transaction |
| 8 | ESSENTIAL draft | no effect until confirmed; consumption appears on confirm |
| 9 | Idempotent replay and stale revision | no double consumption; 409 unchanged |
| 10 | Edit amount, date, source; delete | consumption recomputed; moving to last month frees this month |
| 11 | ESSENTIAL refund; TNG history import | budget restored, never below 0 spent; history has no effect |
| 12 | Month boundary (30 Nov → 1 Dec) | spent restarts at 0; no rollover |
| 13 | Existing account with old records | summary identical before and after the migration |
| 14 | Consistency | dashboard summary, bootstrap, what-if, forecast and copilot facts report the same planned and flexible |
| 15 | Contract test | old-style request without `fundingSource` succeeds; Income/Transfer with it → 422 |
