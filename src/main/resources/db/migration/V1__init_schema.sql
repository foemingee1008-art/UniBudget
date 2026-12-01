-- UniBudget initial schema (Supabase Postgres).
-- All money is integer sen (bigint). Never use numeric/float for money.
--
-- Access model: the Java server is the only client of these tables. It connects with the
-- database role and filters every query by the signed-in user's id.
-- RLS is enabled with NO policies and table privileges are revoked from the Supabase API roles,
-- so the public anon key can never read or write financial data through the Supabase REST API.

create table public.profiles (
    user_id                     uuid primary key references auth.users (id) on delete cascade,
    display_name                text        not null default '' check (char_length(display_name) <= 60),
    onboarding_complete         boolean     not null default false,
    opening_balance_sen         bigint      not null default 0,
    balance_as_of               date        not null default current_date,
    expected_monthly_income_sen bigint      not null default 0 check (expected_monthly_income_sen >= 0),
    essential_budget_sen        bigint      not null default 0 check (essential_budget_sen >= 0),
    emergency_reserve_sen       bigint      not null default 0 check (emergency_reserve_sen >= 0),
    updated_at                  timestamptz not null default now()
);

create table public.goals (
    id                  uuid primary key default gen_random_uuid(),
    user_id             uuid        not null references auth.users (id) on delete cascade,
    name                text        not null check (char_length(name) between 1 and 80),
    target_amount_sen   bigint      not null check (target_amount_sen > 0),
    reserved_amount_sen bigint      not null default 0 check (reserved_amount_sen >= 0),
    target_date         date,
    status              text        not null default 'active' check (status in ('active', 'paused')),
    created_at          timestamptz not null default now(),
    updated_at          timestamptz not null default now()
);
create index goals_user_idx on public.goals (user_id, created_at);

-- Confirmed transactions only. Drafts live in transaction_drafts and never affect totals.
create table public.transactions (
    id           uuid primary key default gen_random_uuid(),
    user_id      uuid        not null references auth.users (id) on delete cascade,
    occurred_on  date        not null,
    name         text        not null check (char_length(name) between 1 and 80),
    category     text        not null,
    kind         text        not null check (kind in ('expense', 'income', 'refund', 'transfer', 'top_up')),
    amount_sen   bigint      not null check (amount_sen > 0),
    is_essential boolean     not null default false,
    source       text        not null check (source in ('manual', 'text_ai', 'text_rules')),
    created_at   timestamptz not null default now(),
    updated_at   timestamptz not null default now()
);
create index transactions_user_date_idx on public.transactions (user_id, occurred_on desc, created_at desc);

create table public.transaction_drafts (
    id           uuid primary key default gen_random_uuid(),
    user_id      uuid        not null references auth.users (id) on delete cascade,
    batch_id     uuid        not null,
    occurred_on  date        not null,
    name         text        not null check (char_length(name) between 1 and 80),
    category     text        not null,
    kind         text        not null check (kind in ('expense', 'income', 'refund', 'transfer', 'top_up')),
    amount_sen   bigint      not null check (amount_sen > 0),
    is_essential boolean     not null default false,
    source       text        not null check (source in ('manual', 'text_ai', 'text_rules')),
    created_at   timestamptz not null default now()
);
create index transaction_drafts_user_idx on public.transaction_drafts (user_id, created_at);

alter table public.profiles           enable row level security;
alter table public.goals              enable row level security;
alter table public.transactions       enable row level security;
alter table public.transaction_drafts enable row level security;

revoke all on public.profiles, public.goals, public.transactions, public.transaction_drafts
    from anon, authenticated;