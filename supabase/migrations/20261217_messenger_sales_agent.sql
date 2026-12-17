create table if not exists public.messenger_conversations (
  id uuid primary key default gen_random_uuid(),
  owner_id uuid not null references auth.users(id) on delete cascade,
  platform text not null default 'facebook' check (platform in ('facebook','instagram')),
  page_scoped_id text not null,
  customer_name text,
  status text not null default 'bot' check (status in ('bot','human','closed')),
  last_message_at timestamptz not null default now(),
  created_at timestamptz not null default now(),
  unique (owner_id, platform, page_scoped_id)
);

create table if not exists public.messenger_messages (
  id uuid primary key default gen_random_uuid(),
  conversation_id uuid not null references public.messenger_conversations(id) on delete cascade,
  direction text not null check (direction in ('inbound','outbound')),
  body text not null,
  platform_message_id text,
  created_at timestamptz not null default now()
);

create index if not exists messenger_conversations_owner_recent_idx
  on public.messenger_conversations(owner_id, last_message_at desc);
create index if not exists messenger_messages_conversation_recent_idx
  on public.messenger_messages(conversation_id, created_at);
create unique index if not exists messenger_messages_platform_message_id_uidx
  on public.messenger_messages(platform_message_id)
  where platform_message_id is not null;

alter table public.messenger_conversations enable row level security;
alter table public.messenger_messages enable row level security;

create policy "Owners can read their Messenger conversations"
  on public.messenger_conversations for select to authenticated
  using (owner_id = auth.uid());
create policy "Owners can update their Messenger conversations"
  on public.messenger_conversations for update to authenticated
  using (owner_id = auth.uid()) with check (owner_id = auth.uid());
create policy "Owners can read messages in their conversations"
  on public.messenger_messages for select to authenticated
  using (exists (
    select 1 from public.messenger_conversations c
    where c.id = conversation_id and c.owner_id = auth.uid()
  ));

-- Writes are performed only by the Edge Function with the service-role key.
revoke all on public.messenger_conversations from anon, authenticated;
grant select on public.messenger_conversations to authenticated;
-- The manager UI may change only the handoff state, not conversation ownership or identity.
grant update (status) on public.messenger_conversations to authenticated;
revoke all on public.messenger_messages from anon, authenticated;
grant select on public.messenger_messages to authenticated;