-- TEST ONLY: the minimal Supabase objects our migrations reference, for a plain PostgreSQL.
-- On a real Supabase test project these all exist already (and creating them is not permitted), so every
-- step checks first and does nothing there.
do $$ begin
    if not exists (select 1 from pg_namespace where nspname = 'auth') then
        execute 'create schema auth';
    end if;
    if to_regclass('auth.users') is null then
        execute 'create table auth.users (id uuid primary key, email text)';
    end if;
    if not exists (select 1 from pg_roles where rolname = 'anon') then
        execute 'create role anon';
    end if;
    if not exists (select 1 from pg_roles where rolname = 'authenticated') then
        execute 'create role authenticated';
    end if;
end $$;
