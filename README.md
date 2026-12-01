# UniBudget

Financial decision support for Malaysian university students: see how a planned purchase affects your
flexible balance and savings goals. Java 25 · Spring Boot 4.1 · Thymeleaf · Supabase · ILMU.

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for the design, rules and delivery states.

## Run the tests

```powershell
.\mvnw.cmd test
```

## Supabase setup (once)

1. Create a project at supabase.com, region **Southeast Asia (Singapore)**. Save the database password.
2. **Authentication → Sign In / Providers → Email:** turn **Confirm email** off (demo setting).
3. Fill in `.env` (copy of `.env.example`; never commit it):
   - `SUPABASE_URL`: the base URL only, `https://<ref>.supabase.co`. No `/rest/v1/`.
   - `SUPABASE_ANON_KEY`: the anon or `sb_publishable_` key. Never the service-role/secret key.
   - `DATABASE_URL`: from **Connect → Session pooler**, rewritten as
     `jdbc:postgresql://<pooler-host>:5432/postgres?sslmode=require`. No user or password inside the URL.
   - `DATABASE_USERNAME`: `postgres.<ref>`. `DATABASE_PASSWORD`: the database password.

Flyway creates the tables on first start. Its history table lives in the `flyway_meta` schema, which the
Supabase API does not expose.

## Run locally

1. `.\mvnw.cmd spring-boot:run`
2. Open http://localhost:8080.

Sessions are kept in server memory, so restarting the server signs everyone out.
