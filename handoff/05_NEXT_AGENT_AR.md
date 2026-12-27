# أمر الاستمرار — لا تعيد البناء من الصفر
أنت Principal Android Systems Engineer وProduct Architect. استلم هذا checkpoint من النسخة الفعلية. اقرأ 00_RELEASE_STATUS_AR.md و01_FUNCTIONAL_R1_AR.md و03_CHANGED_FILES.json. 
1. تحقق من checksum وملفات الجذر؛ لا ترفع الملفات إلى GitHub تلقائيًا.
2. أصلح بناء Android أولاً مع تسجيل الخطأ الكامل؛ لا تزعم نجاحاً دون ناتج Gradle.
3. شغّل كافة اختبارات المشروع؛ لا تحذف اختبارًا لتجاوز خطأ ولا تستخدم stubs لإثبات تشغيل فعلي.
4. ثبّت debug APK في بيئة Android 15+ حقيقية أو emulator. نفذ سيناريوهات رفض الإذن، الشاشة المغلقة، no API key، no local model، cancellation، crash/relaunch.
5. أكمل P0 من التقرير: reminders، typed action contract، identity-bound approval، state/lease ownership، capability registry. لا تبدأ UI redesign شامل قبل إثبات الوظائف.
6. ثم أكمل C7 unified in-app/out-of-app lifecycle، مع الحفاظ على الشيدر، والـ gesture contract الأساسي، والواجهة Obsidian.
7. كل ميزة يجب أن تملك entry point وbackend وهندسة الحالة وpermissions وأخطاء واضحة وtest evidence. لا placeholders ولا رسائل نجاح وهمية.
8. اخرج نسخة تراكمية كاملة + source diff + test result + قائمة ما لم يكتمل بوضوح. لا تتجاهل النسخة الحالية أو تعيد إدخال مسارات fallback غير الآمنة.
