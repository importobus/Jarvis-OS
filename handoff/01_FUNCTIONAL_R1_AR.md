# JARVIS OS — Functional Foundation R1
**Baseline:** jarvis-v2.9.0-corec7 (4).zip، SHA256 180dd38dba1f821d0492409542b2527696bd3de690d9e7e8f8d4fa823879289c
**الهدف:** استكمال الوظائف الفعلية قبل تجميل التطبيق. لا يعتبر وجود زر أو ملف Kotlin إثباتًا لوظيفة تعمل.

## 1. حدود العمل
- Kotlin / Android الأصلي؛ لا إعادة كتابة ولا استبدال هوية C7 أو الشيدر.
- Local-first، Zero-root، SQLite؛ لا إضافة خادم. Gemini الخارجي اختياري.
- جميع العمليات الحقيقية عبر Android تحتاج إذنًا وتجربة هاتف؛ الاختبارات JVM لا تثبت ذلك.
- أبقينا التنقل الكلاسيكي الافتراضي كما هو. لا تغير في الستة XML الأساسية.
- R1 مرحلة تراكمية وليس ادعاء اكتمال التطبيق أو APK جاهز للنشر.

## 2. التنفيذ الفعلي
| المشكلة المثبتة | التنفيذ داخل المشروع | بوابة القبول |
|---|---|---|
| الوصفة كانت 4 رسائل نصية بلا تنفيذ | LocalRecipePolicy + LocalRecipeRuntime؛ جداول v7 recipe_definitions وrecipe_runs؛ تعريف مسودة، تجربة قراءة فعلية، اعتماد، تشغيل، checkpoint؛ القراءة فقط | تعريف في جهاز، إعادة إطلاق، تجربة، اعتماد وتشغيل؛ الحالات في SQLite |
| غموض هوية الرد وحساب Twin | FunctionalSafetyPolicy + JarvisNotificationService؛ الاسم المطابق والحساب المحدد، نافذة زمنية، مفتاح فريد وإشعار نشط | إشعاران باسم متشابه، حسابان، إشعار منتهٍ، رفض fallback |
| الرجوع لمسار إرسال آخر عند خطأ RemoteInput | CommandGrammar لا يعيد الإرسال إلى ActionEngine تلقائيًا | محاكاة فشل قبل وبعد dispatch؛ عدم تكرار الإرسال |
| أمر مولّد من النموذج يتحول مباشرة إلى أمر USER | GeminiClient وGeminiLiveClient: اقتراح اتصال/أمر صوتي يراجعه المستخدم، بدل تنفيذ مباشر | طلب صوتي متضمن أمرًا مغلوطًا؛ لا اتصال حتى أمر مباشر |
| قفل الاستجابة بدون Gemini API | Home/Assist يوجهان طلب الذكاء المحلي عبر GeminiClient عند غياب Key؛ المسار المحلي الصريح قبل تحليل الصوت/Skydive | جهاز بلا API وبجسر محلي؛ ثم بدون جسر: خطأ صادق |
| الجسر المحلي يسمح URL غير محلي ويعتبر 4xx جاهزية | URL loopback رقمي + port فقط، بلا DNS أو Proxy أو Redirect؛ 2xx probe | endpoint محلي فعلي؛ رفض URL خارجي |
| حملة مفقودة قد تُستبدل بأحدث حملة | ActionEngine يقرأ معرّف بعينه، يتحقق من الحالة، يطلق lease إذا فشل البدء؛ الحملة المنشأة PAUSED حتى التشغيل | حملتان، معرّف غير موجود، حملة منتهية، انقطاع |
| زر استئناف يعرض نجاحًا بغض النظر عن النتيجة | UnifiedTaskCenterSheet يعرض نتيجة StartOrResume | Accessibility مغلق → رسالة إذن لا نجاح |
| إيقاف الطوارئ بعد التعلّم التفاعلي للألقاب | تقديم emergency قبل alias؛ مسح alias وإلغاء وصفة/إذن AI وإيقاف Live ومحرك الأتمتة | إيقاف أثناء alias وLive وRecipe؛ بقية خدمات الخلفية تحتاج اختبار |
| حالة C7 لا تهيأ عند Attach، تقدم قديم يظل معروضًا | HomeTabController يقرأ الحالة الراهنة فور الربط، ويصفر progress عند null | دخول أثناء مهمة ثم نهايتها |
| عناصر تنقل C7 لا تملك click handler | Cp07BottomOrbController click + accessibility، syncSelectedTab، هدف 48dp، اسم واتساب يطابق وجهة index=1 | tap/long press/swipe/التنقل برموز الوصول |
| تكميم مؤقت FPS يهبط من 24 إلى 20 على شاشة 60Hz | Cp07FramePacer نانوثانية وdeadline متراكم دون catch-up | JVM على 60Hz/120Hz ثم قياس Perfetto على هاتف |
| حركة GPU تُستأنف رغم توفير البطارية/تقليل الحركة | شرط fallback/حراسة resume؛ الاختبار الحي مطلوب | تبديل الإعدادات أثناء الاستئناف |

## 3. تجربة الوصفات — مثال كامل
1. اكتب: علّم وصفة صباح: حالة الجوال؛ الردود المعلقة؛ التذكيرات
2. اكتب: جرّب وصفة صباح. التجربة تقوم باستعلامات قراءة لا إرسال ولا تعديل بيانات خارجية.
3. اكتب: اعتمد وصفة صباح. لا اعتماد من DRAFT.
4. اكتب: شغّل وصفة صباح. كل خطوة لها checkpoint؛ يظهر النجاح بعد آخر قراءة فقط.
5. اكتب: قائمة الوصفات. تظهر حالة التعريف وآخر حالة تشغيل.
الخطوات المدعومة حاليًا: حالة الجوال، الردود المعلقة، التذكيرات، الحملة. اسم فريد؛ لا استبدال صامت للوصفة. لا دعم لإرسال متكرر أو متغيرات أو عمليات خارجية بعد. التشغيل المتوقف لا يُستأنف تلقائيًا؛ تُسجل INTERRUPTED. قراءة الردود محدودة بآخر 250 رسالة. هذا قرار محافظ لكي لا يتسبب تعريف وصفة في إرسال غير مقصود.

## 4. عقد الحالات المطلوب للنسخة التالية
Request → Parse → Resolve → Permission/Health/Consent → Plan → Dry-run إن لزم → Explicit approval → Execute → Observe outcome → Persist → C7/Task Center.
- التفريق بين NOT_STARTED وRUNNING وDISPATCHED وVERIFIED وFAILED وUNKNOWN وCANCELLED وINTERRUPTED.
- لا تعرض كلمة «تم الإرسال» لأن Android PendingIntent لا يؤكد التسليم.
- لا إعادة محاولة لعملية ذات نتيجة UNKNOWN. اعرض المحادثة للتحقق من المستخدم.
- ربط الموافقة بـ package/account/recipient/phone/payload/idempotencyKey + مدة صالحة، عدم إعادة حل اسم بعد الموافقة.
- لا تعيين Origin.USER لمخرجات Gemini أو الإشعار أو OCR؛ اجعل المصدر ثابتًا على طول سلسلة التنفيذ.
- سجل أحداث محلي لا يتضمن نصًا خاصًا بلا حاجة.

## 5. خريطة التطوير المتبقي بالترتيب
| مرحلة | العمل المطلوب | اختبار قبول محدد |
|---|---|---|
| R2 P0 | بناء كامل Android، إصلاح AAPT/navigation، اختبار كل unit tests وإعادة تثبيت APK | assembleDebug / testDebugUnitTest / lintDebug / assembleRelease؛ تشغيل Android 15+ |
| R2 P0 | فحص كامل Origin في كل Gemini/Live/Skydive tool، صلاحيات وخزنة وAutomationSupervisor lease + CAS | prompt injection من إشعار/نص شاشة لا يتحول إلى إجراء؛ إلغاء لا يمس lease أحدث |
| R2 P0 | ربط الموافقة بهوية محادثة فعلية + اختيار Primary/Twin؛ direct route واضح قبل التنفيذ | لا fallback صامت؛ موافقة مختلفة لكل profile؛ صك idempotency |
| R2 P0 | تصحيح reminders: FIRED ≠ DONE، category/priority حقيقيان، canceled/stale rejection، snooze وrecurrence | إعادة تشغيل، تغيير الوقت، رفض إذن الإشعارات، ضغط done/snooze |
| R2 P0 | نظام capability registry: availability + requiredPermissions + backendReady + last result | لا زر صامت ولا رسالة نجاح وهمية؛ كل ميزة تظهر حالة واقعية |
| R2 P1 | Local LLM وWhisper: نموذج/محرك تثبيت منفصل، verified SHA، مساحة/ذاكرة/حرارة، endpoint contract | offline في وضع طيران؛ غياب الموديل؛ توقف عند الحماية؛ بدون Cloud |
| R2 P1 | App skills/abstract recipes: editor، typed parameters، delete/duplicate، audit، worker، cancellation، history | حفظ وإعادة تشغيل بعد قتل التطبيق؛ لا خطوات عشوائية؛ revoke |
| R2 P1 | WorkVault/consent: unlock وscope وexpiry ومسح البيانات وواجهة معرفية؛ ليس إعلانًا فقط | no cloud egress قبل إذن مؤقت؛ انتهاء/إلغاء؛ backup/restore |
| R2 P1 | تصنيفات المجموعات وربطها بواجهة إدارة مستقلة | تغيير فئة محلية وحفظها؛ فلترة الحملة بنفس account |
| R2 P1 | مجموعة مهام موحدة: رسائل/وصفات/حملات/تذكيرات/مهارات | كل بطاقة متصلة بمعرف/حالة فعلية؛ cancel/resume/inspect |
| R2 P1 | C7 core + dynamic island state machine واحدة مع session ownership | Home→خارج التطبيق→عودة؛ task progress، foreground، permission revoke، reduce motion |
| R2 P2 | Design system: Obsidian، hierarchies، RTL/EN، 48dp، صفحات empty/error/loading/permission/offline | screenshot & accessibility checks؛ لا انتقال تلقائي عند الكتابة |
| R2 P2 | Observability: battery/thermal/FPS/ANR، audit، data export/delete | Perfetto/JankStats، stress 30 min؛ بيانات بلا تسريب |
| R3 | On-device E2E مع WhatsApp primary/business/twin، Android 15/16، OEM مختلفة | لا أخطاء تحديد مستلم أو تكرار؛ حالات screen lock/permissions/offline |

## 6. فحص UI/UX وC7 المطلوب بالتفصيل
لا تجعل C7 شريط تنقل فقط ولا مجرد حركة زخرفية. لازم يكون تمثيل حالة موحدة: IDLE، LISTENING، THINKING، WAIT_CONFIRMATION، EXECUTING، PROGRESS، PAUSED، ERROR، SUCCESS. الاسم/الأيقونة/اللون يتبع الحدث الحقيقي. لا تعتمد على اللون وحده.
- Home: واجهة قيادة + سياق مختصر فعلي + أوامر، وإظهار التفاصيل عند الطلب.
- WhatsApp: Inbox / Pending / Rules / Contacts / Campaigns؛ فصل شخصي وتجاري؛ البحث والتصفية وحالات فارغة.
- Tasks: العمل الجاري، المتوقف، السجل؛ صاحب العملية ووجهتها، التحكم بالإيقاف، إثبات آخر خطوة.
- Tools: قائمة القدرات مع جاهزية حقيقية؛ كل أداة لها إعداد/صلاحية/تعطل.
- System: permissions، provider، local-first privacy، battery/performance، backup & audit.
- C7 tap = الصوت الحالي؛ long press = navigation الحالي؛ swipe = التنقل؛ لا تغير العقد الأصلي دون موافقة.
- Dynamic Island خارجي: مثّل مساحة تطبيق أصلية لا تتطابق مع واجهة ملكية أخرى، صلاحية Overlay صريحة، لا عرض محتوى خاص على شاشة القفل.
- تطبيق reduced motion الكامل على springs/morph/tether أيضاً في R2. Frame Pacer وحده ليس إثبات 24/60 FPS حقيقي.

## 7. مخاطر R1 وحدود قراراتي
- الإرسال المباشر بالـ ActionEngine كـ fallback التلقائي متوقف عمدًا. مسار إرسال جديد بموافقة تربط الرقم والحساب مطلوب قبل إعادته.
- أوامر اتصال/صوت تولّدها السحابة أصبحت مسودات بدل التنفيذ؛ الأمر المباشر المكتوب/المعترف به محليًا يبقى متاحًا. هذا يقلل راحة بعض الحالات مقابل سلامة التنفيذ.
- الجسر يقبل 127.0.0.1 و[::1] مع port فقط. مزود يدعم /health 2xx مطلوب؛ لا يدّعي تضمين native model.
- وصفة read-only لا تثبت صلاحية SQLite الفعلية قبل اختبار جهاز. الاستعلامات قصيرة لكنها تعمل حاليًا في المسار المحلي المتزامن؛ ينقلها R2 إلى executor مع state events.
- لا يدّعي إيقاف كل الخدمات في كل الظروف. الإلغاء بعد بدء عملية خارجية لا يستطيع التراجع عنها.
- لا تغيير على هوية C7 أو شيدر التصميم؛ الحركة الفيزيائية الجديدة للانفصال والدمج تحتاج خطوة مستقلة بعد قياس النسخة الحالية.
