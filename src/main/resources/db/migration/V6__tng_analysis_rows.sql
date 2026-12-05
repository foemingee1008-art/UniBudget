-- Additive analysis-only store. No change to ledger, balances, or old drafts.
create table public.tng_analysis_rows (
    user_id uuid not null references public.users(id) on delete cascade,
    fingerprint text not null check (char_length(fingerprint) between 1 and 100),
    date date not null,
    signed_sen bigint not null check (signed_sen between -99999999 and 99999999 and signed_sen <> 0),
    kind text not null check (kind in ('Expense','Refund','Income','Transfer')),
    primary key (user_id, fingerprint),
    check ((kind = 'Expense' and signed_sen < 0) or (kind in ('Refund','Income') and signed_sen > 0) or kind = 'Transfer')
);
create index tng_analysis_rows_user_date_idx on public.tng_analysis_rows(user_id,date);
alter table public.tng_analysis_rows enable row level security;
revoke all on public.tng_analysis_rows from anon, authenticated;
