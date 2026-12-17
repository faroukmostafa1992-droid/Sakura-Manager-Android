-- Message-level retry state for the isolated Sakura Messenger webhook.
-- This migration is intentionally committed only to the feature branch; it is not applied to Supabase.

alter table public.messenger_messages
  add column if not exists processing_status text not null default 'received'
    check (processing_status in ('received', 'processing', 'failed', 'completed')),
  add column if not exists reply_status text not null default 'pending'
    check (reply_status in ('pending', 'sending', 'sent', 'failed', 'uncertain')),
  add column if not exists attempt_count integer not null default 0
    check (attempt_count >= 0),
  add column if not exists lease_until timestamptz,
  add column if not exists processed_at timestamptz,
  add column if not exists last_error text;

create index if not exists messenger_messages_inbound_retry_idx
  on public.messenger_messages(processing_status, reply_status, lease_until)
  where direction = 'inbound';

-- Atomic claim: concurrent webhook deliveries cannot both process the same inbound message.
-- A stale "sending" reply is deliberately NOT claimable; its outcome may be unknown at Meta.
create or replace function public.claim_messenger_inbound_message(
  p_message_id uuid,
  p_lease_seconds integer default 90
)
returns boolean
language sql
set search_path = public
as $$
  with claimed as (
    update public.messenger_messages
    set processing_status = 'processing',
        attempt_count = attempt_count + 1,
        lease_until = now() + make_interval(secs => least(greatest(p_lease_seconds, 10), 300)),
        last_error = null
    where id = p_message_id
      and direction = 'inbound'
      and reply_status in ('pending', 'failed')
      and (
        processing_status in ('received', 'failed')
        or (processing_status = 'processing' and lease_until < now())
      )
    returning id
  )
  select exists(select 1 from claimed);
$$;

revoke all on function public.claim_messenger_inbound_message(uuid, integer) from public, anon, authenticated;
grant execute on function public.claim_messenger_inbound_message(uuid, integer) to service_role;
