-- Stable draft arrival order (schema v0.1 §04: draft_order). Drafts are reviewed and confirmed in this order,
-- and fuzzy-duplicate checks compare a draft only with drafts that arrived before it.
create sequence public.ledger_draft_order_seq;
alter table public.ledger_records alter column draft_order set default nextval('public.ledger_draft_order_seq');
revoke all on sequence public.ledger_draft_order_seq from anon, authenticated;
