# Financial model v2: essential budget and subscription settlement (revised combined design)

> Status: **design for approval. Nothing is implemented or deployed.** This answers the frontend team's
> "Review and Conditional Approval" of [ESSENTIAL_BUDGET_PROPOSAL.md](ESSENTIAL_BUDGET_PROPOSAL.md) and
> [SUBSCRIPTION_DETECTION_PROPOSAL.md](SUBSCRIPTION_DETECTION_PROPOSAL.md). Where this document differs from
> them, **this document wins**. Items marked **NEEDS APPROVAL** change the API contract and are not built until
> approved.

## 0. What was approved and what this document settles

| Topic | Status |
|---|---|
| ESSENTIAL / FLEXIBLE funding sources, calendar month (MYT), no rollover, derived consumption, negative flexible kept | Approved; unchanged here |
| PLAN and EMERGENCY one-step payments, push notifications, ILMU recurring evidence, ILMU funding-source suggestion | Deferred |
| Normal vs current-period essential budget, next-period confirmation | **§2, NEEDS APPROVAL** |
| Mutual exclusivity of essential consumption and subscription settlement | **§3** |
| Settlement vs reservation, overdue policy | **§4, NEEDS APPROVAL** |
| Refunds and period boundaries | **§5** |
| Old-APK compatibility, rollout and rollback | **§7–§8** |
| Merchant alias rules for subscription phase A | **§6** |

## 1. The combined model in one place

```
balance  = opening + Σ confirmed non-history cash deltas − openingDelta + Σ adjustments          (unchanged)

planned  = essentialRemaining                                   (§2, replaces the static essential amount)
         + emergency reserve + base goal + Σ plan.reserved      (unchanged; explicit release only)
         + subscriptionReserve                                  (§4, replaces the exact-match-only rule)

flexible = balance − planned                                    (never clamped; negative is shown)
```

Every confirmed, non-history transaction affects cash **exactly once**, through `balance`. It can additionally
lower **at most one** allocation, decided by this precedence (§3):

1. **Subscription settlement**, if it settles a subscription renewal: by explicit link, or by the legacy exact
   match.
2. Otherwise **essential consumption**, if its funding source is ESSENTIAL and it falls inside the current
   essential window.
3. Otherwise **flexible** (no allocation).

Every value is computed on read inside the request's database transaction. There are no stored "used" counters,
so edits, deletions, retries and replays cannot drift or double-count.

## 2. Essential budget lifecycle (**NEEDS APPROVAL**)

### 2.1 Fields

Two new columns on `financial_profiles`. `essential_sen` stays, with a precise meaning:

| Column | Meaning | Old APK |
|---|---|---|
| `essential_sen` (existing) | **Current-period budget**: essentials still to be paid from `essential_from` until the end of that month. Onboarding's "still due this month" value lands here, as today. | Reads and writes it as today. |
| `essential_from` (new, date) | The first day this budget covers: the onboarding date, the date it was last edited, or the 1st of a month the user confirmed. | Never sees it. |
| `essential_monthly_sen` (new, nullable) | **Normal monthly budget**, used only to propose next month's amount. `null` = not set yet. | Never sees it. |

Existing rows: `essential_from` = the 1st of the month when the migration runs. `essential_monthly_sen` = null.

### 2.2 Rules

```
window          = [essential_from, last day of essential_from's month]          when that month is the current month
used            = eligible ESSENTIAL spending dated inside the window (§3, §5), never below 0
remaining       = max(0, essential_sen − used)
```

**When a new month starts and the user has not confirmed it yet**, the current-period budget is
**provisional**:

```
provisional budget = essential_monthly_sen if set, otherwise essential_sen   (window = whole new month)
essentialStatus    = NEEDS_CONFIRMATION
```

This is the conservative choice: money stays reserved rather than suddenly becoming "flexible". It is also
exactly what users of the current APK experience today, because they never confirm and the static amount simply
continues. Last month's unused budget **expires**: it is not added to the new month, and cash is unchanged.

**Confirming** (new route, §2.3) sets `essential_sen`, `essential_from` = the 1st of the month, and optionally
`essential_monthly_sen`. Then `essentialStatus = CONFIRMED`.

**Editing from the old APK** (`PATCH /financial-profile {essentialSen}`) keeps its meaning, "essentials still
due": it sets `essential_sen` and moves `essential_from` to today, so spending recorded earlier in the month is
not subtracted twice. Editing other profile fields never touches the essential window.

Worked example (the teammate's case): on 25 December the user onboards with RM100 still due.

| Date | Event | Budget | Window | Used | Remaining | Status |
|---|---|---|---|---|---|---|
| 25 Dec | Onboarding, RM100 still due | 10,000 | 25–31 Dec | 0 | 10,000 | CONFIRMED |
| 27 Dec | RM12 essential lunch | 10,000 | 25–31 Dec | 1,200 | 8,800 | CONFIRMED |
| 1 Jan | New month, nothing confirmed, no monthly budget set | 10,000 (provisional) | 1–31 Jan | 0 | 10,000 | NEEDS_CONFIRMATION |
| 1 Jan | User confirms RM600 for January and sets RM600 as normal monthly | 60,000 | 1–31 Jan | 0 | 60,000 | CONFIRMED |
| 1 Feb | New month | 60,000 (provisional, from the monthly budget) | 1–28 Feb | 0 | 60,000 | NEEDS_CONFIRMATION |

### 2.3 Contract additions

**Summary** (every financial write, `/dashboard/summary`, `/bootstrap`): new fields only.

```json
"essential": {
  "periodStart": "2026-12-01", "periodEnd": "2026-12-31", "windowFrom": "2026-12-25",
  "monthlyBudgetSen": null, "periodBudgetSen": 10000, "usedSen": 1200, "remainingSen": 8800,
  "status": "CONFIRMED"
}
```

`status` is `CONFIRMED` or `NEEDS_CONFIRMATION`.

**New route** `POST /essential-budget/confirm` (Bearer, `Idempotency-Key`, `expectedRevision`):

```json
{"periodStart": "2027-01-01", "periodBudgetSen": 60000, "monthlyBudgetSen": 60000, "expectedRevision": 88}
```

- `periodStart` must be the current month (`422` otherwise).
- `periodBudgetSen` is 0–99,999,999. `monthlyBudgetSen` is optional; `null` leaves it unchanged.
- Never changes cash.
- Response: `{profile, summary}` + `revision`.

**Onboarding** (`POST /onboarding/complete`) accepts an optional `essentialMonthlySen`. **Financial profile**
(`GET` and `PATCH`) gains optional `essentialMonthlySen`; `essentialSen` keeps its current meaning.

## 3. Mutual exclusivity (essential vs subscription)

The category rule from the first proposal is **dropped**: as the review notes, it does not cover legacy name
matching. Exclusivity is instead enforced **where the money is calculated**, so every path is covered at once:

```
settles(t)    = t is linked to a renewal (§4)
                OR t legacy-matches an active subscription renewal (same name key, date and amount; RC6 rule)
essential(t)  = t.fundingSource = ESSENTIAL AND NOT settles(t) AND t is inside the window
```

Because `used` and the subscription reserve are both computed from the same snapshot with this one predicate, a
transaction can never do both, whether it got there through a funding-source change, a category change, draft
confirmation, an edit, a refund, a deletion, or a subscription created or unlinked later.

To make this visible rather than silent, every record in responses gains a read-only `fundingEffect`:

| Value | Meaning |
|---|---|
| `ESSENTIAL` | Consuming the essential budget. |
| `FLEXIBLE` | Lowering flexible (includes null and FLEXIBLE sources). |
| `SUBSCRIPTION` | Settling a renewal; its ESSENTIAL tag, if any, has no effect while this holds. |
| `OUTSIDE_PERIOD` | Tagged ESSENTIAL but dated outside the current window (for example last month). |

Write-time checks give clear errors for the explicit cases:
- `link` on a transaction tagged ESSENTIAL → `422`: "Change Paid from to Flexible first."
- Setting ESSENTIAL on a linked transaction → `422`: "Unlink the subscription payment first."

## 4. Subscription settlement vs reservation; overdue policy (**NEEDS APPROVAL**)

**Settlement** answers "is this particular renewal paid?":
- A renewal is settled by **one** linked confirmed Expense (`subscription_payments`, unique per renewal and
  unique per transaction) or by the legacy exact match.
- It can also be marked **skipped** by the user ("not charged this time"): a settlement row with no transaction
  and no cash effect.

**Reservation** answers "how much money is held for the next renewal?":
- The next unsettled renewal (anchor, then anchor + n × cycle) is reserved when it is due within 30 days.
- **Overdue renewals stay reserved.**

**Overdue policy.** Today a renewal whose date has passed silently stops being reserved. In v2 it stays reserved
and shows `renewalStatus = OVERDUE` until the user does one of these:
- links a payment;
- marks the renewal skipped;
- changes the renewal date;
- stops tracking the subscription (`active = false`).

Nothing is removed silently. The next renewal is reserved only after the current one is settled or skipped.

**Existing subscriptions.** A new column, `subscriptions.tracking_from`, is set to the migration date for existing
rows and to the creation date for new ones. Renewals dated before `tracking_from` are never overdue. This stops
existing users' planned funds from jumping on deploy day because of old, unlinked renewal dates.

**Unknown cycle.** There is only the anchor renewal. Once it is settled or skipped, `renewalStatus = NEEDS_DATE`
and nothing more is reserved. **No date is guessed.**

**Amounts.** The reserve is the subscription's amount. A linked payment releases it, so cash falls by the payment
and planned falls by the reserve. Flexible therefore changes only by the difference (paying RM10.00 for an
RM8.90 renewal costs flexible RM1.10). The recurring monthly and annual estimates are never changed by
payments.

**Contract additions:**

- `resolve` action `link` (with `subscriptionId`, optional `settlesDate`).
- `POST /subscriptions/{id}/unlink-payment {transactionId, expectedRevision}`.
- New: `POST /subscriptions/{id}/skip-renewal {renewalDate, expectedRevision}`. Undo with
  `POST /subscriptions/{id}/unskip-renewal`.
- Subscription view adds `nextRenewalDate`, `lastPaymentDate`, `lastPaymentId`, `renewalStatus` (`UPCOMING`,
  `DUE_SOON`, `OVERDUE`, `SETTLED`, `NEEDS_DATE`, `INACTIVE`). The overview adds `overdueIds`.

All writes use `expectedRevision` and `Idempotency-Key` like every other write.

## 5. Refunds, dates and period boundaries

Refunds are not linked to their original expense in the current schema. Phase 1 therefore uses rules that cannot
replenish an unrelated budget, without adding a link:

| Case | Rule | Cash | Essential budget | Flexible |
|---|---|---|---|---|
| Refund tagged FLEXIBLE or untagged (**default**) | Ordinary refund | +amount | unchanged | +amount |
| Refund tagged ESSENTIAL, dated inside the window | Gives budget back, **capped** at this window's essential spending | +amount | used −min(amount, used) | +(the part above the cap) |
| Partial refund | Same rules for the refunded amount | +part | as above | as above |
| Refund larger than the window's essential spending | The cap applies; the excess goes to flexible | +amount | used → 0 | +excess |
| Refund of last month's expense, dated this month | The app tags it FLEXIBLE (default). If the user forces ESSENTIAL, the cap limits it to this month's own essential spending, and the label says "refund of an essential expense **from this month**". | +amount | at most this month's spending | rest |
| Refund dated last month (backdated) | `OUTSIDE_PERIOD`: no effect on the current budget | +amount | unchanged | +amount |

**Dates:**

| Case | Rule |
|---|---|
| Backdated expense (dated last month, recorded today) | Cash −amount now. `OUTSIDE_PERIOD`: it never consumes this month's budget. |
| Expense dated before `essential_from` this month | Also `OUTSIDE_PERIOD`. The "still due" figure was entered after it. |
| Future-dated transaction | Not possible: confirmed records must be dated today or earlier (`LedgerRules.valid`). Drafts may hold any date and have no effect until confirmed. |
| Date edited across the month boundary | Recomputed on read; consumption moves with the date. |
| Month boundary | 00:00 Asia/Kuala_Lumpur on the 1st, using the server clock (`ClockConfig`). |

Phase 2 option: an optional `refundOfId` on Refund records, which would allow exact cross-month handling.

## 6. Subscription phase A: alias rules (clarification)

- **Category rule:** confirmed Expense with category `Subscriptions`, dated within the last 60 days, and no
  remembered decision.
- **Name rule:** the RC6 phrases plus this alias table. Each entry is a whole-word, case-insensitive match on the
  trimmed name:

  | Family | Aliases |
  |---|---|
  | google | google, youtube, google one, google play |
  | apple | apple, icloud, apple music, apple tv |
  | microsoft | microsoft, microsoft 365, office 365, xbox |
  | amazon | amazon prime, prime video |
  | (single services) | spotify, netflix, disney, viu, iqiyi, canva, adobe, chatgpt, openai, duolingo, notion |

- **Generic names** such as "google" or "apple" create a suggestion only. They are never linked or tracked
  automatically.
- **`possibleMatches`** = active subscriptions with the same name key, **or** in the same family **and** with the
  identical amount. Matches are never auto-linked, even when there is only one.
- Phase A changes only `suggestions[]` (`reason` and `possibleMatches` added). It does not change any balance.

## 7. Compatibility with the distributed APK

Additive fields are necessary but not sufficient. These are the specific risks and how each is handled:

| Risk from the review | Handling |
|---|---|
| Parsers reject unknown fields | Verified in the rollout (§8, stage 1), before any behaviour changes. |
| Dashboard total ≠ Balance Breakdown | The old APK presumably builds the breakdown from `financialProfile.essentialSen`. An account only ever used with the old APK has no ESSENTIAL records, so remaining = `essentialSen` and the totals still match. **An account used with both the new and the old APK would show a breakdown that doesn't add up in the old APK.** Mitigation: the new APK is a required update; the teammate verifies this in stage 2. |
| Old APK treats the original budget as remaining | `essentialSen` is not redefined. The remaining amount appears only in the new `essential` object. |
| Omitted `fundingSource` on PATCH | Kept unchanged. |
| Old APK changes a tagged Expense to Income or Transfer | The server clears `fundingSource` when the type no longer allows one, instead of returning `422`. A link on a record that stops being a confirmed Expense stops settling (derived) and is shown as `INVALID_LINK` in the subscription detail for the user to unlink. |
| Profile edits | `PATCH essentialSen` = "still due from today" (§2.2); other fields are unchanged. |
| Existing records | `fundingSource` null = FLEXIBLE: identical results. No reclassification; no historical budget is changed. |
| Existing subscriptions | `tracking_from` prevents sudden overdue reserves (§4). |

## 8. Migrations, rollout and rollback

**Flyway** (after the teammate's V6):

| Version | Content |
|---|---|
| `V7__essential_budget.sql` | `ledger_records.funding_source` (nullable, check `ESSENTIAL`/`FLEXIBLE`); `financial_profiles.essential_from` (backfilled to the 1st of the current month) and `essential_monthly_sen` (nullable); partial index on ESSENTIAL confirmed records |
| `V8__subscription_settlement.sql` | `subscription_payments` (settlement rows, nullable `transaction_id` for skipped renewals, unique per renewal and per transaction, RLS on, grants revoked); `subscriptions.tracking_from` (backfilled to the migration date); `subscription_events` gains the `link` choice |

Both are additive. No existing row is deleted, and no existing value is changed except the two backfilled new
columns.

**Feature flag**, `FINANCIAL_MODEL` (Render environment variable), so no code rollback is ever needed:

| Value | Behaviour |
|---|---|
| `v1` (default) | Migrations applied, new request fields accepted and stored, **no new response fields, the old formulas**. The old APK sees exactly today's API. |
| `fields` | New response fields included; old formulas. |
| `v2` | New formulas live. |

**Rollout:**
1. Deploy with `v1`. Run the full regression suite and the staging smoke scripts. The teammate runs the old APK
   through a checklist: login, dashboard, add, edit and delete a transaction, Inbox confirm, plans,
   subscriptions, what-if, copilot.
2. Switch to `fields`. The teammate repeats the checklist with the old APK. **This is the unknown-JSON-field
   test.**
3. Ship the new APK. Switch to `v2`. Repeat the checklist with both APKs, plus the new flows.

**Rollback** = set the flag back (`fields` or `v1`). It takes effect on Render's restart without a deploy.
Funding sources, settlement rows and confirmations already recorded **stay in the database** and are used again
when the flag returns to `v2`. Nothing is dropped. A code rollback, if ever needed, works too, because the
columns are nullable and the tables are unused by older code.

## 9. Build order and handover

| Step | Contents | Gate |
|---|---|---|
| 1 | V7/V8 migrations, feature flag, `fundingSource` stored and validated, subscription phase A (alias rules, `possibleMatches`) | Phase A approved; the flag keeps everything else off |
| 2 | §2 lifecycle, §3 exclusivity, §5 refunds, `essential` summary object, confirm route, what-if `fundingSource` | **Approval of §2** |
| 3 | §4 settlement, link, unlink, skip, overdue, `tracking_from` | **Approval of §4** |
| 4 | OpenAPI (Swagger) published from the code; combined regression results; old-APK checklist results; this document updated with the results | — |

Handover items 1–5 and 8 of the review are this document. Items 6–7 (test results) are produced in step 4,
because they need the implementation.

## 10. Combined regression tests (added to the existing 147)

1. **Essential within and over budget, exhausted:** remaining, used and flexible match §2.
2. **Onboarding mid-month:** an expense before `essential_from` is `OUTSIDE_PERIOD`.
3. **Month boundary:** provisional budget, `NEEDS_CONFIRMATION`, expiry of unused budget with cash unchanged;
   confirm route; old-APK `PATCH` moves `essential_from`.
4. **Refunds:** every row of the §5 table, including the cap and cross-month cases.
5. **Exclusivity:** an ESSENTIAL transaction that later legacy-matches a new subscription becomes `SUBSCRIPTION`
   and stops consuming essentials. Link and set-ESSENTIAL conflicts return `422`.
6. **Old-client edits:** Expense → Income clears `fundingSource`; a link becomes ineffective and is reported.
7. **Settlement:** link, unlink, skip and unskip; payment above, equal to and below the reserve.
8. **Overdue:** stays reserved and shows `OVERDUE`; `tracking_from` protects existing subscriptions.
9. **Unknown cycle:** `NEEDS_DATE`, nothing reserved after settlement.
10. **Phase A:** category rule, 60-day window, alias families, two Google subscriptions with the same amount, no
    auto-link.
11. **History imports:** never consume, never settle, never suggested.
12. **Revision and idempotency:** stale revision `409` and replay on every new write (confirm, link, unlink, skip).
13. **Account isolation:** another user's subscription or transaction ids return 404 for every new route.
14. **Flag:** `v1` responses are byte-for-byte today's shape; `fields` adds only new fields; `v2` changes the
    numbers.
15. **Consistency:** summary, bootstrap, what-if, forecast and copilot facts agree in all three flag modes.

## 11. Resolutions after the second review (these override §2–§8 where they differ)

### 11.1 Essential budget boundary (same-day edits, confirmation)

A date is not precise enough: a user who spent RM25 today and then says "RM200 still due" must see RM200
remaining, not RM175. The boundary is therefore a **timestamp**:

| Column | Meaning |
|---|---|
| `essential_sen` | The amount set at the boundary (unchanged meaning for the old APK: "still due") |
| `essential_basis_at` (timestamptz) | The moment that amount was set |
| `essential_basis_kind` | `REMAINING` (an amount still due from that moment) or `FULL_PERIOD` (the whole month's budget) |
| `essential_period_start` (date) | The month the amount belongs to |
| `essential_monthly_sen` (nullable) | The normal monthly budget, used only to propose next month's amount |

These replace `essential_from` from §2.1.

**Which essential spending counts** in the current month:

- **`FULL_PERIOD`:** every ESSENTIAL record dated in the month.
- **`REMAINING`:** a record dated **after** the boundary's date counts. A record dated **on** the boundary's date
  counts only if it was created at or after `essential_basis_at`. A record dated **before** it is
  `OUTSIDE_PERIOD`, because the user's "still due" figure already excluded it.

Consequences, all covered by tests:

| Situation | Result |
|---|---|
| RM25 spent today, then "RM200 still due" | Remaining RM200 |
| Backdated record created later, dated before the boundary | `OUTSIDE_PERIOD` |
| A record's amount edited later | Keeps its creation time, so its side of the boundary doesn't change |
| A record's date moved past the boundary date | Counts from then on |

**Who sets the boundary:**

| Action | Kind | Boundary |
|---|---|---|
| Onboarding | `REMAINING` | now |
| `PATCH /financial-profile {essentialSen}` (old and new APK) | `REMAINING` | now |
| `POST /essential-budget/confirm` | sent by the app (`FULL_PERIOD` or `REMAINING`) | `FULL_PERIOD` → the 1st, 00:00 MYT; `REMAINING` → now |

**Confirmation.** The confirm request must say which kind the amount is. The app asks either "What is your
essential budget for January?" (`FULL_PERIOD`, so spending already recorded this month is subtracted) or "How
much is still due this month?" (`REMAINING`).

**Provisional budget.** Shown with `status = NEEDS_CONFIRMATION` and these extra fields:
- `provisionalSource`: `MONTHLY_BUDGET` or `PREVIOUS_PERIOD_AMOUNT`;
- `previousAmountWasPartial: true` when last month's amount was a `REMAINING` figure set after the 1st, so the
  app can warn "Last month's amount covered only part of the month".

### 11.2 Subscription settlement: released vs newly reserved

Settling a renewal and reserving the next one are separate effects. A fully covered payment does **not**
necessarily leave flexible unchanged: a Weekly or Monthly subscription's next renewal may enter the 30-day
window the moment the current one is settled.

Every settlement write (`link`, `unlink`, `skip`, `unskip`) returns, next to `summary`:

```json
"settlementEffect": {
  "subscriptionId": "…", "settledRenewalDate": "2026-12-07",
  "releasedReserveSen": 890,          "nextRenewalDate": "2027-01-07",
  "newReserveSen": 0,                 "netFlexibleChangeSen": 890,
  "flexibleBeforeSen": -1700,         "flexibleAfterSen": -810
}
```

All values come from the same summary before and after the write, inside one transaction. The copilot reads the
same fields, so its explanation matches the dashboard. Each subscription in the overview also exposes
`reservedSen` (held now) and `reservedForDate`.

**Schedule rules:**

| Case | Rule |
|---|---|
| Early payment (before the renewal date) | `link` settles the current renewal, which is the oldest unsettled one. The next renewal is reserved as soon as it is within 30 days. |
| Late payment | Settles the overdue renewal; it stops being reserved. |
| Several missed renewals | Only the **current** (oldest unsettled) renewal is reserved, never several at once. The overview shows `missedRenewalCount`. Each one is settled or skipped in turn. |
| Amount changed | Unsettled renewals use the new amount; settled ones keep their payment. |
| Cycle or anchor (date) changed | The schedule restarts at the new date: `tracking_from` moves to it, and earlier settlement rows stay as history (`lastPaymentDate` is kept). Nothing becomes overdue because of the change. |
| `track` with a name already tracked | **`409 SUBSCRIPTION_ALREADY_TRACKED`** with the existing id; never an overwrite. The app offers `link` or an explicit edit. (`v1` keeps the RC6 upsert, so the old APK behaves as today until v2.) |

### 11.3 Exclusivity: uniqueness for legacy matches too

- A transaction settles **at most one** renewal: the explicit link is unique per transaction, and a linked
  transaction is never also considered for legacy matching.
- A renewal is settled at most once: a renewal with a link is never legacy-settled.
- **Legacy match:** exactly one confirmed Expense with the same name key, amount and date as an unsettled
  scheduled renewal. With **two or more** such payments, none settles. The renewal shows
  `LEGACY_MATCH_AMBIGUOUS` and needs an explicit `link`.
- Name keys are unique per user (existing index), so one payment can legacy-match at most one subscription.

`fundingEffect` values, covering every record kind:

| Value | Records |
|---|---|
| `PENDING` | Draft (no effect) |
| `HISTORY` | Imported history (no effect) |
| `INCOME` | Income (adds cash, so flexible) |
| `TRANSFER` | Transfer (no effect) |
| `SUBSCRIPTION` | Expense or Refund settling a renewal |
| `ESSENTIAL` | Expense or Refund consuming or returning essential budget |
| `OUTSIDE_PERIOD` | Tagged ESSENTIAL but outside the current essential window |
| `FLEXIBLE` | Any other Expense or Refund |

### 11.4 Refunds when essential spending is over budget

`used = max(0, Σ essential expenses − Σ essential refunds)` in the window, and `remaining = max(0, budget − used)`.
A refund therefore **offsets overspending first**. With a budget of RM280, spending of RM300 and a refund of RM10:
used RM290, remaining RM0 both before and after, and flexible **+RM10**. (The §5 phrase "used −min(amount,
used)" is replaced by this.)

**Limitation (stated plainly):** without a reference to the original expense, the model cannot know which
expense a refund belongs to. A refund dated this month and tagged ESSENTIAL is attributed to this month even if
the purchase was last month. The default (FLEXIBLE) avoids this, and the cap prevents it from creating budget
that was never spent this month. **Exact cross-month attribution is not guaranteed.** `refundOfId` stays
deferred.

### 11.5 Phase A detection windows

**Every new detection rule is bounded to 60 days:** the Subscriptions category and all new aliases, including
generic ones like Google and Apple. Only the original RC6 phrases keep today's unbounded behaviour, so nothing
that is suggested today disappears. Suggestions remain advisory only.

### 11.6 Capabilities and the old APK

**`GET /capabilities`** (public, available in every mode):

```json
{"data": {"financialModel": "v1",
  "capabilities": {"fundingSource": false, "essentialBudget": false, "subscriptionSettlement": false,
                   "subscriptionSuggestionMatches": false},
  "minimumClientVersion": null}}
```

**What each mode shows:**

| Mode | What appears |
|---|---|
| `v1` | No new response fields. `fundingSource` sent by an app is stored but has no effect. |
| `fields` | New fields appear with values that **match the v1 calculation**: `essential.usedSen = 0`, `remainingSen = periodBudgetSen`, `fundingEffect` never `ESSENTIAL`. Every financial capability is `false`, so no new financial feature appears to work. The one exception is `subscriptionSuggestionMatches`, which is `true`: phase A suggestion fields are real values in this mode, which keeps phase A separate from the v2 calculation. |
| `v2` | Capabilities `true`; the new calculation is live. |

**Mixed APK versions.** When v2 is activated, the server can require a minimum app version. The new APK sends
`X-UniBudget-Client: <version>`. With `CLIENT_MIN_VERSION` set, authenticated requests without a sufficient
version get `426 CLIENT_UPGRADE_REQUIRED` ("Please update UniBudget"), and the old APK can no longer write data
that it would misinterpret, or show a Balance Breakdown that doesn't add up. This is the coordinated-upgrade
strategy; the team chooses when to set it.

### 11.7 Delivery steps (implementation order)

| Step | Contents |
|---|---|
| 1 | V7 (funding source and essential columns), `FINANCIAL_MODEL` flag, `/capabilities`, `fundingSource` stored and validated, phase A |
| 2 | Essential lifecycle, confirm route, `fundingEffect`, exclusivity with legacy matching, refunds, what-if |
| 3 | V8 (`subscription_payments`, `tracking_from`), link, unlink, skip, overdue, `settlementEffect`, no-overwrite `track` |
| 4 | Client-version gate, OpenAPI, the remaining handover items |

`v2` is activated only with the team's explicit approval.

## 12. Implementation status

### Step 1: done (not deployed)

- **`V7__essential_budget.sql`:**
  - `ledger_records.funding_source`, with a constraint allowing it only on Expense, Refund or drafts;
  - a partial index for ESSENTIAL records;
  - the four essential boundary columns on `financial_profiles`, backfilled for existing accounts as a
    `REMAINING` amount set at migration time.
- **`FINANCIAL_MODEL` flag:**
  - `FinancialModel`: `v1`, `fields` or `v2`; unknown values fall back to `v1`.
  - `@V2Field` and `V2FieldsModule`: v2-only response fields are removed while in `v1`.
- **`GET /capabilities`:** public. In step 1 every financial capability is `false`. `subscriptionSuggestionMatches`
  is `true` from `fields` mode.
- **`fundingSource`:**
  - Stored and validated on `POST`/`PATCH /transactions` and `POST`/`PATCH /drafts`, and kept through draft
    confirmation. **It has no effect on any balance yet.**
  - Omitted on an edit = unchanged.
  - Rejected with Income or Transfer.
  - Cleared automatically when an edit changes the type to Income or Transfer.
- **Essential boundary:**
  - Onboarding records it.
  - `PATCH /financial-profile` moves it only when the essential amount actually changes.
- **Subscription phase A:**
  - Category rule and alias families, 60-day window for the new rules, RC6 phrases unchanged.
  - Behind its own switch, **`SUBSCRIPTION_DETECTION`**: `rc6` (default, today's rule) or `phase-a`. It is
    independent of `FINANCIAL_MODEL`, so phase A can be turned on alone after the compatibility check.
  - `reason` and `possibleMatches` on suggestions (shown from `fields`); never auto-linked.
  - `subscriptionSuggestionMatches` is `true` only with `phase-a` and `fields` or `v2`.
- **Deploying step 1 changes nothing for the current APK:** with both switches at their defaults, every response
  and every suggestion is exactly as today. The only effect is the additive V7 migration.
- **Tests:** 171 automated tests pass, 24 of them new for step 1:
  - flag and capabilities;
  - hidden fields over the real Spring mapper;
  - detection rules and matches;
  - `fundingSource` lifecycle against the test database;
  - the boundary;
  - the reported Google payment.

  One existing test fixture was corrected: it filed "Lunch" under the Subscriptions category.

### Step 2: done (not deployed)

All of it is inactive until `FINANCIAL_MODEL=v2`. In `v1` responses are unchanged; in `fields` the new fields
appear with v1 numbers.

- **`Allocations`:** the single place that decides which allocation each confirmed transaction uses.
  - It is computed on read, inside the caller's transaction, and nothing is stored, so edits, deletions and
    replays cannot double-count.
  - Precedence: a payment that settles a subscription renewal comes first, then an eligible ESSENTIAL record,
    then flexible.
  - Settling means a unique legacy exact match: same name key, amount and date as an active reserved
    subscription. In `v2`, with two or more identical payments none settles and the reserve stays until one is
    linked (step 3).
- **Summary `essential` object:**
  - Fields: `calculation` (`STATIC` in v1/fields, `DYNAMIC` in v2), `periodStart`, `periodEnd`, `windowFrom`,
    `basisKind`, `monthlyBudgetSen`, `periodBudgetSen`, `usedSen`, `remainingSen`, `status`,
    `provisionalSource` and `previousAmountWasPartial`.
  - `used = max(0, Σ expenses − Σ refunds)` and `remaining = max(0, budget − used)`, so refunds offset
    overspending first.
  - The window follows §11.1:
    - `FULL_PERIOD`: the whole month.
    - `REMAINING`: a record counts if it is dated after the boundary day, or dated that same day and created at
      or after the boundary.
  - A new month the user has not confirmed is `NEEDS_CONFIRMATION`, with a provisional `FULL_PERIOD` budget
    taken from `essentialMonthlySen`, or else from last month's amount.
- **`planned` in v2:** uses the remaining essential amount instead of `essentialSen`. In v1 and fields, planned
  is identical to today.
- **`fundingEffect`:** on records in `GET /transactions`, create, update, draft confirmation and bootstrap.
  - Values: `PENDING`, `HISTORY`, `INCOME`, `TRANSFER`, `SUBSCRIPTION`, `ESSENTIAL`, `OUTSIDE_PERIOD` or
    `FLEXIBLE`.
  - It is computed only when the field is shown, so v1 does no extra work.
- **`POST /essential-budget/confirm`:**
  - Takes `periodStart` (must be the current month), `kind` (`FULL_PERIOD` or `REMAINING`), `periodBudgetSen`,
    an optional `monthlyBudgetSen` and `expectedRevision`. Requires `Idempotency-Key`.
  - Boundary: `FULL_PERIOD` → the 1st, 00:00 MYT; `REMAINING` → now.
  - Returns `{profile, summary}`. Returns `409 FEATURE_NOT_ACTIVE` unless v2. Never changes cash.
- **`essentialMonthlySen`:**
  - On `GET`/`PATCH /financial-profile` (null on PATCH = unchanged).
  - Optional in `POST /onboarding/complete`.
- **What-if:** an optional `fundingSource` (Spending only).
  - In v2, `ESSENTIAL` splits the amount into `coveredByEssentialSen` (up to the remaining budget) and
    `uncoveredSen`. Only the uncovered part lowers flexible; cash still falls by the whole amount.
  - In v1 the field is accepted and ignored.
- **Copilot:** reads the same summary, so its planned and flexible figures always match the dashboard.
- **Forecast:** unchanged in every mode. It projects from the balance only, which no allocation changes.
- **Subscriptions in v2:** the reserve uses the same "exactly one payment settles" rule as `Allocations`.
- **Capabilities:** `fundingSource` and `essentialBudget` are `true` only in v2.
- **Tests:** 10 new integration tests against the test database:
  - the same-day boundary (RM25 before, RM200 after);
  - overspend and refunds;
  - `FULL_PERIOD` and `REMAINING` confirmation and its validation;
  - `409` outside v2;
  - the provisional month;
  - subscription exclusivity, including the ambiguous duplicate;
  - backdated records;
  - fields-mode consistency;
  - the what-if split;
  - v1 unchanged.
