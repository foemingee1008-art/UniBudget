# Proposal: controlled test-data reset (awaiting authorization)

**Status:** proposed, NOT executed. Nothing has been deleted. R1 adds the new tables next to the old ones.

## Backup
- Taken 2026-12-02 22:06 MYT, read-only, from the Supabase project database.
- Stored locally in `backups/2026-12-02/` (excluded from Git because it holds financial test data).
- Files: `profiles.json`, `goals.json`, `transactions.json`, `transaction_drafts.json`,
  `auth_users_ids_emails.json`. Each contains every row of the table as JSON.

## Ownership check
The project has exactly **two** Supabase Auth accounts, both test accounts created during development:

| Account ID | Created (UTC) | profiles | goals | transactions | transaction_drafts |
|---|---|---|---|---|---|
| `8cbb47ed-9470-4448-9b93-7d4b07af6545` | 2026-12-01 12:55 | 1 | 1 | 0 | 0 |
| `41f35703-8720-4917-bea5-a331a437fdac` | 2026-12-02 01:20 | 1 | 1 | 3 | 1 |

Rows owned by any other account: **0** in every table. All 8 rows belong to the two test accounts.

## Proposed deletion scope
Only the **old (pre-RC6) tables**, which the new backend no longer uses:

| Table | Rows to delete |
|---|---|
| `public.profiles` | 2 |
| `public.goals` | 2 |
| `public.transactions` | 3 |
| `public.transaction_drafts` | 1 |
| **Total** | **8** |

After the rows are deleted, the four empty old tables would be dropped in a later migration, once R3 no
longer needs them as a reference.

## Preserved
- **Both Supabase Auth accounts** (`auth.users`): they keep working for sign-in.
- All new RC6 tables and their data.
- The local backup above.

## Restore
If needed, the backup JSON can be re-inserted into the old tables with a one-off script. It holds the
complete rows, including IDs and timestamps.

## To authorize
Reply with "authorize test-data reset as proposed". The reset would run as one database transaction, and
its row counts would be checked against the table above before committing.
