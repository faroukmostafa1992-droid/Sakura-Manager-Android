-- Ensure the Edge Function's service-role client can use these tables.
-- This is required on projects where new public tables are not auto-exposed to the Data API.
grant all privileges on table public.messenger_conversations to service_role;
grant all privileges on table public.messenger_messages to service_role;

-- Recover abandoned send attempts conservatively: a stale in-flight send has an
-- unknown delivery outcome and must never be automatically sent a second time.
create or replace function public.claim_messenger_inbound_message(
  p_message_id uuid,
  p_lease_seconds integer default 90
)
returns boolean
language sql
set search_path = public
as $$
  with stale_sends as (
    update public.messenger_messages
    set processing_status = 'failed',
        reply_status = 'uncertain',
        lease_until = null,
        last_error = coalesce(
          last_error,
          'Previous worker stopped while sending; delivery outcome is unknown.'
        )
    where id = p_message_id
      and direction = 'inbound'
      and processing_status = 'processing'
      and reply_status = 'sending'
      and lease_until < now()
    returning id
  ),
  claimed as (
    update public.messenger_messages
    set processing_status = 'processing',
        attempt_count = attempt_count + 1,
        lease_until = now() + make_interval(secs => least(greatest(p_lease_seconds, 10), 300)),
        last_error = null
    where id = p_message_id
      and direction = 'inbound'
      and reply_status in ('pending', 'failed')
      and attempt_count < 5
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
