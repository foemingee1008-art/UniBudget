-- Subscriptions (contract v0.1 §07, schema v0.1 §06). They track expected renewals and never create ledger
-- payments. An eligible reserved renewal counts toward planned funds (see SummaryService).

create table public.subscriptions (
    id         uuid primary key default gen_random_uuid(),
    user_id    uuid        not null references public.users (id) on delete cascade,
    name       text        not null check (char_length(btrim(name)) between 1 and 80),
    -- RC6 nameKey: trim, lowercase, collapse whitespace. Maintained by the server on every write.
    name_key   text        not null,
    amount_sen bigint      not null check (amount_sen between 1 and 99999999),
    cycle      text        not null check (cycle in ('Weekly', 'Monthly', 'Quarterly', 'Yearly', 'Unknown')),
    date       date,
    reminder   boolean     not null default false,
    reserve    boolean     not null default false,
    active     boolean     not null default true,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    constraint subscription_date_when_needed check (date is not null or not (reminder or reserve))
);
create unique index subscriptions_user_name_key_uq on public.subscriptions (user_id, name_key);

-- Detection seen state: one row per payment the user has resolved (track / ordinary / dismiss), so the
-- suggestion does not come back after a restart. Deleting the payment removes its row (and its suggestion).
create table public.subscription_events (
    user_id        uuid        not null references public.users (id) on delete cascade,
    transaction_id uuid        not null references public.ledger_records (id) on delete cascade,
    choice         text        not null check (choice in ('track', 'ordinary', 'dismiss', 'seen')),
    created_at     timestamptz not null default now(),
    primary key (user_id, transaction_id)
);

alter table public.subscriptions       enable row level security;
alter table public.subscription_events enable row level security;
revoke all on public.subscriptions, public.subscription_events from anon, authenticated;
