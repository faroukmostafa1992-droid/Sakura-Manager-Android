# Sakura AI Sales Agent — isolated MVP

This branch adds a Facebook Messenger webhook for Sakura Cosmetics. It is deliberately isolated from the production store and does not deploy or alter the live application.

## Current design

- Consultative Egyptian-Arabic sales conversation.
- Balanced recommendation: a suitable routine when one exists, otherwise an appropriate individual product.
- Catalog is read from the existing \`sakura_app_state\` record in the Sakura Manager Supabase project.
- Only original HTTPS image URLs stored in product \`img\` and routine \`image\`/\`img\` fields are sent.
- If a routine has a combined image, it is sent first, followed by the selected individual product images.
- Conversation history and per-message processing state are stored in dedicated Messenger tables.
- Human/closed conversation states suppress AI replies; the state is checked again immediately before sending.
- Inbound messages are claimed atomically with a short processing lease, so concurrent Meta retries do not generate parallel replies.
- OpenAI and Meta requests have explicit timeouts. A send with an uncertain outcome is marked `uncertain` and is not automatically resent, avoiding a likely duplicate at the cost of requiring human review.
- The AI cannot invent stock, prices, products, discounts, ingredients, or medical claims.

## Important current data limitations

The current manager state was inspected read-only: it contains 17 product records, but the routine array is empty and the sample product image URLs are blank. Therefore the webhook can answer from existing product fields, but it cannot yet send product photos or recommend saved routines until original image URLs and routine records are added in Sakura Manager.

## Required Supabase Edge Function secrets

Set these in the Sakura Manager Supabase project before deploying the function:

- \`SUPABASE_URL\`
- \`SUPABASE_SERVICE_ROLE_KEY\` (server-side secret only; never put in Android or browser code)
- \`SAKURA_OWNER_ID\` (the manager account UUID)
- \`OPENAI_API_KEY\`
- \`OPENAI_MODEL\` (optional; default \`gpt-4.1-mini\`)
- \`META_APP_SECRET\`
- \`META_VERIFY_TOKEN\`
- \`META_PAGE_ACCESS_TOKEN\`
- \`META_GRAPH_VERSION\` (use a currently supported Meta Graph API version)

## Deployment checklist

1. Apply \`supabase/migrations/20261217_messenger_sales_agent.sql\` to a non-production/test project first.
2. Deploy \`supabase/functions/messenger-webhook\` to a test Supabase project and configure secrets.
3. Configure a Meta App webhook for the Page \`messages\` field and subscribe the Page.
4. Complete Meta app review / permissions required for the intended Page and production use.
5. Test with an authorized test account before enabling customer replies.
6. Add original product photos and saved routines to Sakura Manager, then test image delivery.
7. Verify the manager UI can list conversations and switch between bot, human, and closed modes.

Do not deploy to production or enable automatic replies until the owner approves the preview and Meta permissions are confirmed.


## Reliability notes and remaining work

- `claim_messenger_inbound_message` performs an atomic database claim and increments `attempt_count`.
- If AI generation fails before sending, the inbound message is marked failed and can be retried by a subsequent Meta delivery.
- If the Meta send request fails or times out after the send was initiated, the reply is marked `uncertain` and suppressed from automatic retry. This is intentional: the Graph API may have accepted a request even if the webhook did not receive the response. Review the conversation manually before retrying.
- The database migration and Edge Function changes are branch-only. They have not been applied or deployed.
- GitHub type-check is not an end-to-end Meta/Supabase test. Real webhook verification, database RPC behavior, delivery, and the staff handoff UI remain to be tested in a dedicated test project.


## Sakura Manager Messenger inbox

The Android app is a WebView wrapper around `app/src/main/assets/index.html`. The feature branch now adds a **رسائل العملاء** tab to that manager interface:

- Lists the latest 100 conversations using the signed-in manager's authenticated Supabase session and existing owner-scoped RLS policies.
- Opens the conversation history and shows inbound/outbound messages plus processing and delivery state.
- Allows the manager to switch a conversation to `bot`, `human`, or `closed`.
- Switching to `human` or `closed` pauses automatic AI replies. Switching back to `bot` re-enables them for new incoming messages.
- Staff should reply to customers from Meta Business Suite / Messenger while the conversation is in human mode; this MVP does not send staff replies from the manager screen.

The inbox expects all three Messenger migrations to have been applied to a test Supabase project before testing. It does not expose service-role credentials in the app. The APK build workflow has been enabled for this feature branch so the UI can be validated without merging to the production branch.


## Database access and retry safeguards

- The final Messenger migration explicitly grants the Edge Function's `service_role` access to the two new tables. This matters for Supabase projects where newly created public tables are not automatically exposed through the Data API.
- The claim RPC converts expired in-flight sends to `uncertain` rather than resending them, and caps automatic attempts at five.
- A definite non-2xx response from Meta is recorded as `failed` and returns an error so Meta can redeliver. A network error or timeout after initiating the send is recorded as `uncertain` and is not automatically resent.

## Free validation completed

- The webhook has isolated unit tests for Meta HMAC signature validation, HTTPS-only image URLs, and allowlisting/deduplicating AI-selected product and routine IDs.
- These tests run in the GitHub Actions check alongside Deno type-checking and the manager WebView JavaScript syntax check.
- The authenticated manager role is granted column-level update access only to the conversation `status` field; it cannot rewrite conversation ownership or platform identity.
- A second existing Supabase project was inspected read-only and contains a populated Sakura schema, so it is not being repurposed as a test database. No paid branch or new project is being created.

- AI product recommendations are allowlisted against products that are currently active and have positive stock; missing/unknown stock is treated as unavailable. Missing prices are passed as `null`, never as a fabricated zero price.
- Routines are allowlisted only when active and when every explicitly linked product is currently available. Routines with no explicit product links remain eligible for AI suitability assessment.
- Unit tests cover signature validation, safe image URLs, catalog allowlisting, out-of-stock/inactive product rejection, and routine stock dependencies.
