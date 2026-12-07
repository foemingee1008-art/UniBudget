-- Financial model v2, step 1 (docs/FINANCIAL_MODEL_V2.md §11.1). Additive only: no existing value is changed
-- except the backfill of the new columns, and nothing is deleted. Unused by the v1 calculation.

-- Which allocation an Expense or Refund is paid from. NULL = not chosen, which behaves as FLEXIBLE.
alter table public.ledger_records
    add column funding_source text check (funding_source in ('ESSENTIAL', 'FLEXIBLE'));

-- Only spending records carry a funding source; drafts may hold one before their type is final.
alter table public.ledger_records
    add constraint funding_source_only_for_spending
        check (funding_source is null or status = 'draft' or type in ('Expense', 'Refund'));

create index ledger_records_essential_idx on public.ledger_records (user_id, date)
    where funding_source = 'ESSENTIAL' and status = 'confirmed' and not history;

-- The essential budget boundary. essential_sen keeps its meaning for the current app ("still due").
alter table public.financial_profiles
    add column essential_basis_at     timestamptz,
    add column essential_basis_kind   text check (essential_basis_kind in ('REMAINING', 'FULL_PERIOD')),
    add column essential_period_start date,
    add column essential_monthly_sen  bigint check (essential_monthly_sen between 0 and 99999999);

-- Existing accounts: their amount is a "still due" figure set now, for the current Malaysian month. No
-- ESSENTIAL record exists yet, so this changes no result.
update public.financial_profiles
set essential_basis_at     = now(),
    essential_basis_kind   = 'REMAINING',
    essential_period_start = date_trunc('month', now() at time zone 'Asia/Kuala_Lumpur')::date
where onboarding_complete;
