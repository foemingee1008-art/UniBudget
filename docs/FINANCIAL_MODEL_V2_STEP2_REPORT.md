# Financial Model v2: Step 2 Report

**Status:** built, all 179 tests pass, committed locally. **Not pushed, not deployed.** Nothing changes
for the current APK until `FINANCIAL_MODEL=v2` is set on the server, which needs the team's approval.

## 1. What step 2 delivers

Step 1 only stored the "Paid from" tag (`fundingSource`). Step 2 makes the tag count in the money calculation,
in v2 mode only.

### Essential budget that gets used up

The dashboard used to subtract the full essential amount (for example RM280) all month, however much was
already spent. In v2:

- Spending tagged **ESSENTIAL** uses up the essential budget.
- `planned` includes only what is **left** of the budget.
- So an essential purchase lowers cash and planned by the same amount, and **flexible does not change**.
- Spending more than the budget lowers flexible by only the part above the budget.
- An ESSENTIAL refund first cancels any overspend, then returns money to the budget.

| Example (budget RM100) | Used | Left | Flexible |
|---|---|---|---|
| Start | 0 | 100 | unchanged |
| Spend RM120 tagged ESSENTIAL | 120 | 0 | −RM20 (the overspend only) |
| Refund RM30 tagged ESSENTIAL | 90 | 10 | back to the start figure |

### Which records count (the boundary)

Each budget has a starting point:

- **"Still due from now"** (`REMAINING`): set by onboarding, by changing essentials in settings, or by confirming
  with this kind. Only spending recorded **after** that moment counts. Example: an RM25 grocery entered in the
  morning does not count against an amount set at noon; RM200 rent entered afterwards does.
- **"Whole month"** (`FULL_PERIOD`): everything tagged ESSENTIAL this month counts, including spending already
  recorded.
- Records dated in an earlier month, or backdated before the boundary, show as `OUTSIDE_PERIOD` and do not
  count.

### New month: confirm the budget

When a new month starts, the server keeps money reserved and marks the budget `NEEDS_CONFIRMATION`. The
provisional amount comes from:

1. the usual monthly budget (`essentialMonthlySen`), if one is set;
2. otherwise last month's amount. If that was only a partial-month figure, the summary says so, so the app can
   warn the user.

The app then calls the new route **`POST /api/v1/essential-budget/confirm`**:

```json
{"periodStart": "2026-12-01", "kind": "FULL_PERIOD", "periodBudgetSen": 40000,
 "monthlyBudgetSen": 40000, "expectedRevision": 12}
```

- Requires `Idempotency-Key`.
- `periodStart` must be the current month.
- Never changes cash.
- Returns `{profile, summary}`.
- Returns `409 FEATURE_NOT_ACTIVE` unless the server is in v2.

### A subscription payment never uses up essentials

A payment that settles a reserved subscription renewal (same name, amount and date) shows as `SUBSCRIPTION`.
It releases the subscription reserve and does not touch the essential budget, even if it was tagged ESSENTIAL by
mistake. This prevents counting the same money twice.

If two identical payments match one renewal, v2 lets **neither** settle it. The reserve stays until the user
links one; linking arrives in step 3. This replaces the RC6 rule that let any match release the reserve.

### New response fields (hidden in v1)

| Where | Field |
|---|---|
| Every `summary` (dashboard, bootstrap, every financial write) | `essential` object (see below) |
| Every confirmed record | `fundingEffect` |
| `GET`/`PATCH /financial-profile`, `POST /onboarding/complete` | `essentialMonthlySen` (optional) |
| `POST /what-if` (request) | `fundingSource` (Spending only) |
| `POST /what-if` (response) | `fundingSource`, `coveredByEssentialSen`, `uncoveredSen` |
| `GET /capabilities` | `fundingSource` and `essentialBudget` are `true` in v2 |

The `essential` object contains:

- `calculation`: `STATIC` or `DYNAMIC`;
- `periodStart`, `periodEnd`, `windowFrom` and `basisKind`;
- `monthlyBudgetSen`, `periodBudgetSen`, `usedSen` and `remainingSen`;
- `status`, `provisionalSource` and `previousAmountWasPartial`.

`fundingEffect` is one of:

| Value | Meaning |
|---|---|
| `PENDING` | still a draft |
| `HISTORY` | imported history |
| `INCOME` | income |
| `TRANSFER` | transfer |
| `SUBSCRIPTION` | settles a subscription renewal |
| `ESSENTIAL` | uses the essential budget |
| `OUTSIDE_PERIOD` | tagged ESSENTIAL but outside the current window |
| `FLEXIBLE` | comes out of flexible funds |

**What-if** tells the user how much of a planned essential purchase the remaining budget covers. Only the
uncovered part lowers flexible. It still writes nothing.

**Copilot** reads the same summary, so its figures always match the dashboard. **Forecast** is unchanged in every
mode, because it projects from the balance only.

## 2. Behaviour in each mode

| `FINANCIAL_MODEL` | Numbers | New fields |
|---|---|---|
| `v1` (default, current APK) | exactly as today | hidden |
| `fields` | exactly as today (`essential.calculation = STATIC`, used 0) | shown |
| `v2` | new essential calculation | shown |

## 3. How it is built

- **`ledger/Allocations.java` (new):** the one place that decides which allocation each confirmed transaction
  uses.
  - Order: subscription first, then essential, then flexible.
  - It is computed fresh on every read inside the same database transaction, and nothing extra is stored. So
    edits, deletions, retries and replays cannot double-count.
- **`SummaryService`:** uses `Allocations`. In v2, `planned` uses the remaining essential amount.
- **`LedgerService`:** adds `fundingEffect` to records only when the field is shown, so v1 does no extra work.
  `BootstrapService` does the same.
- **`ProfileService` and `ProfileRepository`:** the confirm route and the monthly budget field.
- **`AccountApiController`:** the confirm route and the profile patch field.
- **`OnboardingService`:** accepts the optional monthly budget.
- **`ReportService` and `ReportApiController`:** the what-if split.
- **`SubscriptionRules`, `SubscriptionRepository` and `SubscriptionService`:** the v2 "exactly one payment
  settles" reserve rule.
- **`CapabilitiesController`:** reports the two new features as live in v2.
- **`docs/FINANCIAL_MODEL_V2.md` §12:** step 2 status added.

## 4. Tests

`FinancialModelStep2IntegrationTest`: **10 new tests against the real test database, all passing.**

1. The same-day boundary: RM25 before the boundary doesn't count; RM200 after it does; flexible is unchanged.
2. Overspend lowers flexible by the excess only; a refund offsets the overspend first.
3. `FULL_PERIOD` confirmation counts the whole month, `REMAINING` counts from now, and bad input is rejected.
4. The confirm route returns `409` outside v2.
5. The provisional month: previous amount, then the monthly budget, then confirmed.
6. Subscription exclusivity, including the ambiguous duplicate payment.
7. Last month's records are `OUTSIDE_PERIOD`.
8. Fields mode shows the new fields with v1 numbers.
9. The what-if covered/uncovered split, and that it is read-only.
10. v1 ignores the tag and hides the fields.

The capabilities unit test was updated for the two new v2 flags.

**Full regression suite:** all 179 tests pass.

- The first full run had two non-code failures: the capabilities test was compiled before its update, and the
  test database connection dropped after 512 s.
- Both classes passed on a rerun.

## 5. Not done yet

- **Push:** waiting for your approval. Pushing deploys to staging, which
  the APK uses; staging stays on v1 until someone changes `FINANCIAL_MODEL`.
- **Step 3 (`V8`, subscription settlement):** link, unlink, skip and unskip of renewal payments, `settlementEffect`,
  and `tracking_from`.
- **Step 4:** client version gate (`X-UniBudget-Client` / `CLIENT_MIN_VERSION` → `426`), OpenAPI and handover
  updates, and the APK compatibility checklist.
- **For the frontend teammate:**
  - show the `essential` object;
  - add a "Paid from" choice on expenses and refunds;
  - add the monthly confirm prompt, asking either "What is your essential budget for this month?"
    (`FULL_PERIOD`) or "How much is still due?" (`REMAINING`);
  - show the what-if split.

  Check `GET /capabilities` before showing any of these.
