-- Optional P2 features (contract v0.1 §09–10): preferences, avatar, support tickets, AI conversation history.
-- Images are stored in the database (team decision): JPG/PNG only, each 1 byte .. 5 MiB, content checked by
-- the server. None of these tables affects money or the revision counter.

create table public.user_preferences (
    user_id       uuid primary key references public.users (id) on delete cascade,
    -- Ordered, unique, max 5 RC6 quick actions.
    quick_actions text[]      not null,
    language      text        not null check (language in ('English', 'Bahasa Melayu', '中文')),
    renewals      boolean     not null default true,
    larger_text   boolean     not null default false,
    reduce_motion boolean     not null default false,
    updated_at    timestamptz not null default now(),
    constraint quick_actions_max_5 check (cardinality(quick_actions) <= 5)
);

create table public.user_avatars (
    user_id      uuid primary key references public.users (id) on delete cascade,
    content_type text        not null check (content_type in ('image/jpeg', 'image/png')),
    size_bytes   int         not null check (size_bytes between 1 and 5242880),
    data         bytea       not null,
    updated_at   timestamptz not null default now()
);

create table public.support_tickets (
    id          uuid primary key default gen_random_uuid(),
    number      bigint generated always as identity unique,
    user_id     uuid        not null references public.users (id) on delete cascade,
    kind        text        not null check (kind in ('Report an issue', 'Suggestion')),
    subject     text        not null check (char_length(subject) between 1 and 100),
    description text        not null check (char_length(description) between 1 and 1000),
    status      text        not null default 'received' check (status in ('received', 'in_progress', 'closed')),
    created_at  timestamptz not null default now()
);
create index support_tickets_user_idx on public.support_tickets (user_id, created_at desc);

create table public.support_attachments (
    id           uuid primary key default gen_random_uuid(),
    ticket_id    uuid        not null references public.support_tickets (id) on delete cascade,
    user_id      uuid        not null references public.users (id) on delete cascade,
    file_name    text        not null check (char_length(file_name) between 1 and 200),
    content_type text        not null check (content_type in ('image/jpeg', 'image/png')),
    size_bytes   int         not null check (size_bytes between 1 and 5242880),
    data         bytea       not null,
    created_at   timestamptz not null default now()
);
create index support_attachments_ticket_idx on public.support_attachments (ticket_id);

-- Copilot history: kept for 30 days after the last message, or until the user deletes it.
create table public.ai_conversations (
    id         uuid primary key default gen_random_uuid(),
    user_id    uuid        not null references public.users (id) on delete cascade,
    title      text        not null,
    source     text,
    topic      text        not null,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);
create index ai_conversations_user_idx on public.ai_conversations (user_id, updated_at desc);
create index ai_conversations_expiry_idx on public.ai_conversations (updated_at);

create table public.ai_turns (
    id              uuid primary key default gen_random_uuid(),
    conversation_id uuid        not null references public.ai_conversations (id) on delete cascade,
    user_id         uuid        not null references public.users (id) on delete cascade,
    question        text        not null,
    reply           jsonb       not null,
    helpful         boolean,
    created_at      timestamptz not null default clock_timestamp()
);
create index ai_turns_conversation_idx on public.ai_turns (conversation_id, created_at);

alter table public.user_preferences    enable row level security;
alter table public.user_avatars        enable row level security;
alter table public.support_tickets     enable row level security;
alter table public.support_attachments enable row level security;
alter table public.ai_conversations    enable row level security;
alter table public.ai_turns            enable row level security;
revoke all on public.user_preferences, public.user_avatars, public.support_tickets, public.support_attachments,
    public.ai_conversations, public.ai_turns from anon, authenticated;
