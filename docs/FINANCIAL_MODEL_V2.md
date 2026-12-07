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
