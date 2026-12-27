# JARVIS OS — CP02 Functional R1 | Source checkpoint
## النتيجة المثبتة
- اختبار JVM المعزول: **29/29 PASS** (17 اختبار FunctionalR1PolicyTest + 4 CP01 physics/navigation + 8 اختبارات أساسية موجودة). تم تشغيل JUnit 4.13.2 في JDK21.
- اختبار SQLite schema مستقل: PASS. استعمل تعريف الجداول الفعلي v7؛ لا يثبت Android runtime.
- 20 ملفًا جديدًا/معدلاً داخل app/src (18 source و2 test). لم نحذف أي ملف من baseline.
- MainActivity: 549 سطرًا. جميع ملفات XML layouts الستة وملفا shaders cp07 على حالها، مقارنة bytes.
- CP07 classic navigation default محفوظ، لا اعتماد على images أو external assets.
- الاختبار المعزول الأول تعطل لغياب تبعيات Android في V290CoreC7ParityTest؛ فصلنا اختبارات JVM المستقلة بدل محاكاة نتائج ذلك الاختبار. اختبار parity الكامل لا يزال ضمن مشروع Gradle.
## ليست نتيجة اعتماد كاملة
- Android compile/assemble/lint لم تُعتمد: baseline أظهر compileDebugNavigationResources وcompileReleaseNavigationResources FAILED قبل أن أوقف المحاولة؛ محاولة R1 الأولى اصطدمت بقفل cache Gradle؛ محاولة cache معزولة جارية عند أخذ snapshot ولم تُثبت نتيجة نهائية.
- لم يتم تثبيت APK أو اختبار Accessibility/NotificationListener أو WhatsApp أو ديناميكية overlay على هاتف.
- 385 @Test تقريبًا في baseline (عدد annotations لا نجاح)، أضفنا 21؛ لا ندعي نجاح جميعها.
- ليس واجهة كاملة جديدة؛ التغييرات مقصودة additive. لا تُرفع Production قبل بوابات R2.
## بدء العمل
1. فك ZIP إلى مجلد مستقل. الجذر يحتوي app وgradlew وsettings.gradle.kts.
2. Android SDK 36 وJDK21 وGradle wrapper؛ عيّن sdk.dir محليًا أو ANDROID_HOME. لا تنسخ local.properties من بيئة أخرى.
3. sh gradlew :app:compileDebugKotlin
4. sh gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
5. بعد الإصلاحات: sh gradlew :app:assembleRelease
6. عند توفر Build Lab: JARVIS_LAB_ROOT=/path/to/build-lab bash handoff/run_pure_jvm_tests.sh
7. اختبر SQLite schema: python handoff/04_TEST_SQLITE_SCHEMA.py
8. ابدأ R2 حسب 01_FUNCTIONAL_R1_AR.md. اختبر نقطة التوقف بالأجهزة لا بمجرد نجاح compile.
