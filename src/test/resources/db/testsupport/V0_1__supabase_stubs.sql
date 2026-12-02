-- TEST ONLY: the minimal Supabase objects our migrations reference, for a plain PostgreSQL.
create schema if not exists auth;
create table if not exists auth.users (id uuid primary key, email text);
do $$ begin
    if not exists (select 1 from pg_roles where rolname = 'anon') then create role anon; end if;
    if not exists (select 1 from pg_roles where rolname = 'authenticated') then create role authenticated; end if;
end $$;
