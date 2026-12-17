# تشغيل مساعد Sakura على Facebook Messenger (بدون تكلفة إضافية)

هذا الدليل يخص فرع `feat/sakura-ai-sales-agent-mvp` فقط. لا يغيّر رابط المتجر أو بيانات الإنتاج، ولا ينشر أي شيء تلقائياً.

## الحالة الحالية

- كود الـ Edge Function موجود في `supabase/functions/messenger-webhook/index.ts`.
- إعداد `verify_jwt = false` مقصود لأن Meta لا ترسل Supabase JWT؛ التحقق يتم بتوقيع `x-hub-signature-256`.
- جداول المحادثات والرسائل موجودة كـ migrations في هذا الفرع فقط.
- نجاح GitHub Actions يثبت فحوص الكود، وليس اتصال Meta الحقيقي.
- لا توجد حالياً Edge Function منشورة ولا migrations مطبقة على مشروع Supabase الإنتاجي.

## ما يلزم قبل التشغيل

يلزم استخدام مشروع Supabase الحالي نفسه، دون إنشاء مشروع أو Branch مدفوع. يجب أن تكون القيم التالية محفوظة في **Supabase Edge Function Secrets**، ولا تكتب في GitHub أو ترسل في Messenger أو المحادثة:

| Secret | الاستخدام |
|---|---|
| `META_APP_SECRET` | توقيع طلبات Meta |
| `META_PAGE_ACCESS_TOKEN` | إرسال الردود من صفحة Sakura |
| `META_VERIFY_TOKEN` | كلمة تحقق تختارها أنت وتدخل القيمة نفسها في إعداد Meta |
| `OPENAI_API_KEY` | تشغيل نموذج الرد |
| `SAKURA_OWNER_ID` | معرّف مالك سجل Sakura Manager |
| `SUPABASE_URL` | رابط مشروع Supabase الحالي |
| `SUPABASE_SERVICE_ROLE_KEY` | وصول الخادم فقط إلى بيانات المتجر |
| `META_GRAPH_VERSION` | إصدار Graph API المعتمد |

`OPENAI_MODEL` اختياري؛ الافتراضي `gpt-4.1-mini`.

> لا تشارك Page Access Token أو App Secret أو Service Role Key. إذا ظهر أي منها في صورة أو رسالة عامة، أبطله وولّد بديلاً.

## ترتيب الإطلاق الآمن

1. راجع قيم Secrets في إعدادات Supabase للمشروع الحالي. لا تنشئ مشروعاً جديداً ولا Branch.
2. خذ نسخة احتياطية من قاعدة البيانات قبل أي تغيير.
3. راجع migrations الثلاث الموجودة في هذا الفرع، ثم طبّقها على المشروع الحالي فقط بعد موافقة مالك المشروع:
   - `20261217_messenger_sales_agent.sql`
   - `20261217193000_messenger_message_retry_state.sql`
   - `20261217201500_messenger_service_role_grants_and_stale_sends.sql`
4. انشر Edge Function باسم `messenger-webhook` مع `verify_jwt = false`، بعد التأكد من حفظ كل Secrets.
5. عنوان Callback في Meta سيكون:
   `https://<PROJECT_REF>.supabase.co/functions/v1/messenger-webhook`
6. أدخل نفس `META_VERIFY_TOKEN` في إعداد Webhooks في Meta، ثم أكمل Verify and Save واشترك في حدث `messages` للصفحة.
7. اختبر برسالة حقيقية من حساب غير حساب إدارة الصفحة. تأكد من ظهور المحادثة في Sakura Manager، وصحة الرد، ثم جرّب تحويل المحادثة إلى Human وتأكد من توقف البوت.
8. لا تنشر تطبيق Meta للعامة قبل مراجعة الصلاحيات ومتطلبات Meta. وضع In development مناسب للاختبار مع الأدوار المصرح لها.

## ضوابط التشغيل

- لا ترسل ردوداً آلية في حال كانت المحادثة `human` أو `closed`.
- لا تعاود إرسال رد نتيجته غير مؤكدة؛ راجعها يدوياً لتجنب الرسائل المكررة.
- الأسعار والمخزون والمنتجات تؤخذ من سجل Sakura Manager الحالي، ولا تُخترع.
- صور المنتجات تُرسل من روابط HTTPS المسجلة فقط.
- أي خطأ في OpenAI أو قاعدة البيانات يظهر في سجلات الوظيفة؛ لا تعتبر استقبال Meta للـWebhook دليلاً على نجاح الرد.

## تعريف الاكتمال

لا يُعتبر الربط مكتملاً إلا بعد نجاح اختبار end-to-end موثق: Meta تتحقق من Callback، تصل رسالة حقيقية، تُحفظ في قاعدة البيانات، يرد البوت، ويظهر الرد في لوحة Sakura Manager، ثم ينجح اختبار إيقاف البوت والتحويل لموظف بشري.
