-- RC6 core schema (contract v0.1 / schema v0.1), added NEXT TO the pre-RC6 tables.
-- Nothing is dropped or deleted here; see docs/TEST_DATA_RESET_PROPOSAL.md.
-- All money is integer sen (bigint). Calendar dates are Asia/Kuala_Lumpur days; timestamps are UTC.
-- Access model as in V1: only the Java server touches these tables; RLS on, API roles revoked.

-- Account identity (Supabase Auth owns credentials; this holds the profile name).
create table public.users (
    id         uuid primary key references auth.users (id) on delete cascade,
    email      text        not null,
    email_key  text        not null unique,             -- trimmed, lower-cased email
    name       text        not null check (char_length(btrim(name)) between 1 and 80),
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);

-- One row per account, created at registration. Holds the per-account revision counter.
create table public.financial_profiles (
    user_id             uuid primary key references public.users (id) on delete cascade,
    revision            bigint      not null default 0 check (revision >= 0),
    onboarding_complete boolean     not null default false,
    opening_sen         bigint,                          -- durable anchor; null until onboarding completes
    opening_delta_sen   bigint      not null default 0,  -- cash deltas already inside the opening snapshot
    income_sen          bigint      not null default 0 check (income_sen >= 0),
    income_frequency    text        not null default 'Monthly'
                                    check (income_frequency in ('Monthly', 'Weekly', 'Irregular')),
    essential_sen       bigint      not null default 0 check (essential_sen >= 0),
    reserve_sen         bigint      not null default 0 check (reserve_sen >= 0),
    base_goal_sen       bigint      not null default 0 check (base_goal_sen >= 0),  -- demo compatibility; 0 for real users
    created_at          timestamptz not null default now(),
    updated_at          timestamptz not null default now()
);

create table public.onboarding_drafts (
    user_id     uuid primary key references public.users (id) on delete cascade,
    resume_step int         not null check (resume_step between 1 and 4),
    payload     jsonb       not null default '{}'::jsonb,
    updated_at  timestamptz not null default now()
);

-- Single ledger table for drafts and confirmed records, so a record keeps its id when confirmed.
-- ("transactions" is still taken by the pre-RC6 table; the API path remains /transactions.)
create table public.ledger_records (
    id                 uuid primary key default gen_random_uuid(),
    user_id            uuid        not null references public.users (id) on delete cascade,
    status             text        not null check (status in ('draft', 'confirmed')),
    name               text        not null default '',
    amount_sen         bigint      check (amount_sen between 0 and 99999999),
    currency           text        not null default 'MYR' check (currency = 'MYR'),
    type               text        check (type in ('Expense', 'Income', 'Refund', 'Transfer')),
    category           text        not null default 'Uncategorised' check (category in (
                           'Food & Beverage', 'Transport', 'Education', 'Entertainment', 'Laundry / Services',
                           'Daily Essentials', 'Allowance', 'Shopping', 'Subscriptions', 'Other', 'Uncategorised')),
    source             text        not null check (source in (
                           'Manual Entry', 'Smart Voice Recorder', 'Screenshot Scan', 'Receipt Scan',
                           'TNG History Import', 'Notification Detector')),
    date               date,
    note               text        not null default '',
    history            boolean     not null default false,
    duplicate_resolved boolean     not null default false,
    import_fingerprint text,
    category_status    text        check (category_status in ('auto', 'review', 'manual')),
    type_review        boolean     not null default false,
    draft_order        bigint,
    created_at         timestamptz not null default clock_timestamp(),
    updated_at         timestamptz not null default clock_timestamp(),
    -- A confirmed record must be complete and valid; drafts may be incomplete.
    constraint confirmed_record_is_valid check (
        status <> 'confirmed' or (
            char_length(btrim(name)) > 0
            and amount_sen between 1 and 99999999
            and type is not null
            and category <> 'Uncategorised'
            and not type_review
            and (history or date is not null)))
);
create index ledger_records_listing_idx on public.ledger_records (user_id, status, date desc nulls last, id);
create index ledger_records_fuzzy_idx on public.ledger_records (user_id, lower(btrim(name)), amount_sen, type, date);
-- Exact import dedupe across drafts and confirmed rows of one user and source.
create unique index ledger_records_fingerprint_uq on public.ledger_records (user_id, source, import_fingerprint)
    where import_fingerprint is not null;

-- Append-only balance corrections.
create table public.balance_adjustments (
    id         uuid primary key default gen_random_uuid(),
    user_id    uuid        not null references public.users (id) on delete cascade,
    delta_sen  bigint      not null check (delta_sen <> 0),
    reason     text        not null check (char_length(btrim(reason)) between 1 and 100),
    revision   bigint      not null,
    created_at timestamptz not null default now()
);
create index balance_adjustments_user_idx on public.balance_adjustments (user_id, created_at);

create table public.financial_plans (
    id           uuid primary key default gen_random_uuid(),
    user_id      uuid        not null references public.users (id) on delete cascade,
    name         text        not null check (char_length(btrim(name)) between 1 and 80),
    term         text        not null check (term in ('Short-term', 'Long-term')),
    target_sen   bigint      not null check (target_sen > 0),
    prior_sen    bigint      not null default 0 check (prior_sen >= 0),
    reserved_sen bigint      not null default 0 check (reserved_sen >= 0),
    date         date,
    pinned       boolean     not null default false,
    rank         int         not null default 0,
    paused       boolean     not null default false,
    created_at   timestamptz not null default now(),
    updated_at   timestamptz not null default now(),
    constraint plan_saved_within_target check (prior_sen + reserved_sen <= target_sen)
);
create index financial_plans_user_idx on public.financial_plans (user_id, created_at);
-- At most one pinned plan per user and term.
create unique index financial_plans_one_pin_per_term_uq on public.financial_plans (user_id, term) where pinned;

-- Idempotency-Key memory: same key + same payload replays the stored result for 24 hours.
create table public.mutation_keys (
    user_id       uuid        not null references public.users (id) on delete cascade,
    key           text        not null check (char_length(key) between 1 and 128),
    route         text        not null,
    payload_hash  text        not null,
    status_code   int         not null,
    response_body text        not null,
    created_at    timestamptz not null default now(),
    expires_at    timestamptz not null,
    primary key (user_id, key)
);
create index mutation_keys_expiry_idx on public.mutation_keys (expires_at);

alter table public.users               enable row level security;
alter table public.financial_profiles  enable row level security;
alter table public.onboarding_drafts   enable row level security;
alter table public.ledger_records      enable row level security;
alter table public.balance_adjustments enable row level security;
alter table public.financial_plans     enable row level security;
alter table public.mutation_keys       enable row level security;

revoke all on public.users, public.financial_profiles, public.onboarding_drafts, public.ledger_records,
    public.balance_adjustments, public.financial_plans, public.mutation_keys
    from anon, authenticated;
