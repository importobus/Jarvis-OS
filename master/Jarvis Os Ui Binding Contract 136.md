# JARVIS OS — Complete UI Binding Contract (136 `R.id.*` + Overlays + New Backend Hooks)

- **Package**: `com.jarvis.os` | **Baseline**: `v2.2.6` (ready for `v2.2.7` + Phase 3 UI Kit)
- **Target Device**: ITEL S686LN (Android 15 / SDK 35, `compileSdk=34`, `minSdk=26`, Unisoc Tiger T620, 8 GB RAM)
- **Locale / Direction**: Arabic RTL primary (`ar`), with technical English terms
- **Hardware Performance Rules for UI Kit**:
  - Zero continuous background 60fps animations or stacked real-time `RenderEffect`/Blur passes (preserves battery & GPU headroom on Unisoc T620).
  - Prefer lightweight Vector drawables, XML shapes/gradients, and short state-driven transitions.
  - All destructive/external actions (Send, Publish, Delete, Buy/Pay, Skill Promotion) MUST surface a clear visual confirmation state (`PolicyGate` / `CONFIRM_GATE`).
- **Freedom of Redesign**: You may completely redesign layout structure, visual style, navigation, and grouping. To guarantee zero backend collision, map every item below in your **Coverage Matrix** as either **Mapped (1:1)**, **Merged/Grouped**, **Deferred to Secondary Menu**, or **New UI Feature (needs new backend hook)**.

---

## 1. App Shell & Navigation (`activity_main.xml` — 7 IDs)

| # | Resource ID | View Type | Default Label / Hint | Bound Action / Event | Bound State / Visibility |
|---|---|---|---|---|---|
| 1 | `R.id.tvTitle` | `TextView` | JARVIS OS | Display only (static header) | Static brand title 'JARVIS OS' *(default: `visible`)* |
| 2 | `R.id.tvStatusPills` | `TextView` | — | Click/tap-free status readout | State: refreshHealthStatus() -> A11y / NLS / Sentinel / Gemini live status pills *(default: `visible`)* |
| 3 | `R.id.navBarContainer` | `LinearLayout` | — | Container for bottom/top tab bar | Holds 4 primary tab buttons *(default: `visible`)* |
| 4 | `R.id.btnTabHome` | `Button` | الرئيسية | onClick -> selectTab(0) | Active/inactive tab highlight state (tabHome visible) *(default: `visible`)* |
| 5 | `R.id.btnTabWa` | `Button` | الواتساب | onClick -> selectTab(1) | Active/inactive tab highlight state (tabWhatsapp visible) *(default: `visible`)* |
| 6 | `R.id.btnTabTools` | `Button` | الأدوات | onClick -> selectTab(2) | Active/inactive tab highlight state (tabTools visible) *(default: `visible`)* |
| 7 | `R.id.btnTabSystem` | `Button` | النظام | onClick -> selectTab(3) | Active/inactive tab highlight state (tabSystem visible) *(default: `visible`)* |

## 2. Home & Co-Pilot Hub (`tab_home.xml` — 24 IDs)

| # | Resource ID | View Type | Default Label / Hint | Bound Action / Event | Bound State / Visibility |
|---|---|---|---|---|---|
| 1 | `R.id.tabHome` | `LinearLayout` | — | Root container for Home tab | Visibility: VISIBLE when activeTab == 0 else GONE *(default: `visible`)* |
| 2 | `R.id.homeScrollArea` | `ScrollView` | — | Scroll container for Home content | Auto-scrolls chat/response feed *(default: `visible`)* |
| 3 | `R.id.orbHome` | `AiVoiceOrbView` | — | onClick -> toggle Gemini Live or Voice Mic | State: AiVoiceOrbView.OrbState (IDLE / LISTENING / THINKING / SPEAKING / LIVE / ACTING) *(default: `visible`)* |
| 4 | `R.id.btnChipDigest` | `Button` | ملخص اليوم | onClick -> runCommand('ملخص اليوم') | Quick action chip -> CommandGrammar daily digest *(default: `visible`)* |
| 5 | `R.id.btnChipPending` | `Button` | من ينتظر ردي؟ | onClick -> runCommand('من ينتظر ردي؟') | Quick action chip -> CommandGrammar pending replies *(default: `visible`)* |
| 6 | `R.id.btnChipReminders` | `Button` | التذكيرات | onClick -> runCommand('التذكيرات') | Quick action chip -> CommandGrammar reminders list *(default: `visible`)* |
| 7 | `R.id.btnChipRoutine` | `Button` | الصباح | onClick -> runCommand('روتين الصباح') | Quick action chip -> PlaybookEngine morning routine *(default: `visible`)* |
| 8 | `R.id.starterInstagram` | `TextView` | إنستغرام\nافتح وابحث | onClick -> prefill/run Skydive Instagram search | Starter card -> SkydiveEngine ('افتح انستغرام وابحث عن ...') *(default: `visible`)* |
| 9 | `R.id.starterAlibaba` | `TextView` | علي بابا\nبحث موردين | onClick -> prefill/run Skydive Alibaba search | Starter card -> SkydiveEngine ('افتح علي بابا وابحث عن ...') *(default: `visible`)* |
| 10 | `R.id.starterLive` | `TextView` | بث حي 🎙️\nتحكم بالشاشة | onClick -> toggleGeminiLive() | Starter card -> GeminiLiveClient voice+screen co-pilot *(default: `visible`)* |
| 11 | `R.id.chatFeedContainer` | `LinearLayout` | — | Dynamic message bubble list container | State: appends User & JARVIS chat bubbles dynamically *(default: `visible`)* |
| 12 | `R.id.tvResponse` | `TextView` | جاهز. | Latest response text display | State: last command/AI response string *(default: `visible`)* |
| 13 | `R.id.btnConfirmPending` | `Button` | تأكيد التنفيذ الآن | onClick -> execute pending PolicyGate confirmation | Visibility: VISIBLE only when pendingConfirmation != null else GONE *(default: `gone`)* |
| 14 | `R.id.memoryAccordionHeader` | `LinearLayout` | — | onClick -> toggle memoryAccordionContent visibility | State: expanded/collapsed boolean *(default: `visible`)* |
| 15 | `R.id.tvMemoryAccordionToggle` | `TextView` | عرض ▾ | Displays accordion arrow state | State: 'عرض ▾' when collapsed / 'إخفاء ▴' when expanded *(default: `visible`)* |
| 16 | `R.id.memoryAccordionContent` | `LinearLayout` | — | Expandable quick-memory panel | Visibility: VISIBLE when expanded else GONE *(default: `gone`)* |
| 17 | `R.id.etMemoryInput` | `EditText` | اكتب معلومة للحفظ أو كلمة للبحث... | Text input for memory save/search query | State: user text string *(default: `visible`)* |
| 18 | `R.id.btnSaveMemory` | `Button` | حفظ | onClick -> JarvisDb.saveMemory(etMemoryInput.text) | Event: saves note to local SQLite memory + Toast *(default: `visible`)* |
| 19 | `R.id.btnSearchMemory` | `Button` | بحث | onClick -> JarvisDb.searchMemory(etMemoryInput.text) | Event: renders matched memories into tvResponse/chatFeed *(default: `visible`)* |
| 20 | `R.id.etCommand` | `EditText` | اسأل جارفيس أو نفّذ أمراً على الشاشة... | Primary command / chat input (IME Send supported) | State: user command text; cleared on send *(default: `visible`)* |
| 21 | `R.id.btnMic` | `Button` | — | onClick -> VoiceInputManager.startListening() | State: listening active / idle; feeds recognized Arabic/EN text to runCommand *(default: `visible`)* |
| 22 | `R.id.btnRunCommand` | `Button` | — | onClick -> runCommand(etCommand.text) | Event: routes through CommandGrammar -> SkydiveEngine -> GeminiClient *(default: `visible`)* |
| 23 | `R.id.btnHomeLive` | `Button` | بث حي بالصوت والشاشة | onClick -> toggleGeminiLive() | State: GeminiLiveClient.isConnected() (Start / Stop Live session) *(default: `visible`)* |
| 24 | `R.id.btnWakeWord` | `Button` | يا جارفيس | onClick -> toggleWakeWordService() | State: WakeWord listener ON/OFF ('يا جارفيس') *(default: `visible`)* |

## 3. WhatsApp Automation Hub (`tab_whatsapp.xml` — 23 IDs)

| # | Resource ID | View Type | Default Label / Hint | Bound Action / Event | Bound State / Visibility |
|---|---|---|---|---|---|
| 1 | `R.id.tabWhatsapp` | `ScrollView` | — | Root container for WhatsApp tab | Visibility: VISIBLE when activeTab == 1 else GONE *(default: `gone`)* |
| 2 | `R.id.tvInboxSummary` | `TextView` | — | Readout of unread/unhandled WA notifications | State: JarvisDb inbox count & latest senders *(default: `visible`)* |
| 3 | `R.id.btnSyncInbox` | `Button` | سحب الإشعارات الحالية بصمت | onClick -> NotificationListener silent sync | Event: pulls active WA notifications into JarvisDb *(default: `visible`)* |
| 4 | `R.id.btnShowInbox` | `Button` | عرض الرسائل غير المتعامل معها | onClick -> render unhandled WA messages | Event: updates tvInboxSummary / tvResponse *(default: `visible`)* |
| 5 | `R.id.btnPendingReplies` | `Button` | من ينتظر ردي؟ | onClick -> list contacts awaiting reply | Event: queries JarvisDb pending replies *(default: `visible`)* |
| 6 | `R.id.btnDailyDigest` | `Button` | ملخص اليوم | onClick -> generate WA daily digest | Event: summarizes today's WA inbox *(default: `visible`)* |
| 7 | `R.id.btnMarkHandled` | `Button` | تعليم الكل كمُعالَج داخل جارفيس | onClick -> mark all WA inbox items handled | Event: updates JarvisDb status + refreshes tvInboxSummary *(default: `visible`)* |
| 8 | `R.id.tvCampaignStatus` | `TextView` | — | Live campaign / group count / automation status | State: ActionEngine.lastStatusMessage + JarvisDb group & chunk counts *(default: `visible`)* |
| 9 | `R.id.rgWaAccount` | `RadioGroup` | — | RadioGroup selecting active WhatsApp profile | State: 'PRIMARY' (rbAccountPrimary) vs 'TWIN' (rbAccountTwin) *(default: `visible`)* |
| 10 | `R.id.rbAccountPrimary` | `RadioButton` | واتساب الأساسي | Selects Primary WhatsApp (w4b / com.whatsapp) | State: checked when profile == 'PRIMARY' *(default: `visible`)* |
| 11 | `R.id.rbAccountTwin` | `RadioButton` | واتساب المنسوخ | Selects Twin / HiOS Dual App WhatsApp | State: checked when profile == 'TWIN' *(default: `visible`)* |
| 12 | `R.id.btnIndexGroups` | `Button` | سحب قروبات الحساب | onClick -> ActionEngine.startGroupIndexing(ctx, profile) | Event: launches Primary/Twin WA & scrapes @ mention groups into JarvisDb *(default: `visible`)* |
| 13 | `R.id.btnManageGroups` | `Button` | بحث/استبعاد قروبات | onClick -> open Group Exclusion/Manage Dialog | Event: toggle enabled/disabled per group or add exclude keywords *(default: `visible`)* |
| 14 | `R.id.etCampaignCaption` | `EditText` | وصف الحالة (اختياري) | Optional caption text for WA Status campaign | State: caption string passed to startStatusCampaign *(default: `visible`)* |
| 15 | `R.id.cbTeachFirstChunk` | `CheckBox` | تعليم الدفعة الأولى يدوياً (يحفظ الأزرار تلقائياً للباقي) | CheckBox: teach first 5-group chunk manually | State: Boolean passed as teachFirstChunk to startOrResumeStatusCampaign *(default: `visible`)* |
| 16 | `R.id.btnStartCampaign` | `Button` | بدء حملة حالات جديدة (اختر صورة أو فيديو) | onClick -> pick media (image/video) -> create & start campaign | Event: ActivityResult media picker -> JarvisDb campaign -> ActionEngine *(default: `visible`)* |
| 17 | `R.id.btnResumeCampaign` | `Button` | استئناف الحملة | onClick -> ActionEngine.startOrResumeStatusCampaign(lastId) | Event: resumes paused/interrupted campaign chunks *(default: `visible`)* |
| 18 | `R.id.btnCampaignReport` | `Button` | تقرير الحملة | onClick -> display campaign chunk/group report | Event: queries JarvisDb campaign & chunk statuses *(default: `visible`)* |
| 19 | `R.id.btnStopAutomation` | `Button` | إيقاف الأتمتة فوراً | onClick -> ActionEngine.stopAll() + SkydiveEngine.stopSession() | Event: immediate emergency stop + releases AutomationSupervisor *(default: `visible`)* |
| 20 | `R.id.tvVoiceAccessStatus` | `TextView` | الملفات: غير مفعّل • مجلد المنسوخ: غير مربوط | Displays All-Files & Twin folder permission state | State: Environment.isExternalStorageManager() + SAF Twin URI status *(default: `visible`)* |
| 21 | `R.id.btnAnalyzeLatestVoice` | `Button` | 🎙️ تفريغ وتحليل آخر تسجيل صوتي | onClick -> transcribe & summarize latest WA voice note | Event: reads latest .opus/.m4a -> Gemini audio analysis *(default: `visible`)* |
| 22 | `R.id.btnGrantAllFiles` | `Button` | 📂 إذن الملفات (أساسي) | onClick -> open MANAGE_APP_ALL_FILES_ACCESS_PERMISSION | Event: Android settings intent for Primary WA media folder *(default: `visible`)* |
| 23 | `R.id.btnLinkTwinVoiceFolder` | `Button` | 🔗 ربط مجلد Twin | onClick -> ACTION_OPEN_DOCUMENT_TREE (SAF) | Event: persists URI permission for Twin WA voice notes folder *(default: `visible`)* |

## 4. Tools, Playbooks, Photos & Contacts (`tab_tools.xml` — 21 IDs)

| # | Resource ID | View Type | Default Label / Hint | Bound Action / Event | Bound State / Visibility |
|---|---|---|---|---|---|
| 1 | `R.id.tabTools` | `ScrollView` | — | Root container for Tools tab | Visibility: VISIBLE when activeTab == 2 else GONE *(default: `gone`)* |
| 2 | `R.id.tvPhotoStatus` | `TextView` | اضغط فحص لكشف الصور المكررة تماماً ولقطات الشاشة والصور المهزوزة. | Displays photo scan results (dups/screenshots/blurry) | State: PhotoCleanerEngine scan summary *(default: `visible`)* |
| 3 | `R.id.btnScanPhotos` | `Button` | فحص الاستوديو الآن | onClick -> PhotoCleanerEngine.scanGallery() | Event: background scan of MediaStore images *(default: `visible`)* |
| 4 | `R.id.btnTrashDuplicates` | `Button` | المكرر | onClick -> MediaStore.createTrashRequest(duplicates) | Event: Android 11+ scoped trash confirmation dialog *(default: `visible`)* |
| 5 | `R.id.btnTrashScreenshots` | `Button` | اللقطات | onClick -> MediaStore.createTrashRequest(screenshots) | Event: Android 11+ scoped trash confirmation dialog *(default: `visible`)* |
| 6 | `R.id.btnTrashBlurry` | `Button` | المهزوز | onClick -> MediaStore.createTrashRequest(blurry) | Event: Android 11+ scoped trash confirmation dialog *(default: `visible`)* |
| 7 | `R.id.etCustomSkill` | `EditText` | الاسم \| عبارة التشغيل \| أمر 1 ; أمر 2 | Input: 'Name | Trigger | cmd1 ; cmd2' for Playbook | State: Playbook definition text *(default: `visible`)* |
| 8 | `R.id.btnCreateSkill` | `Button` | حفظ مهارة جديدة | onClick -> PlaybookEngine.savePlaybook(etCustomSkill.text) | Event: saves custom Playbook to JarvisDb *(default: `visible`)* |
| 9 | `R.id.btnSkillsFromHabits` | `Button` | توليد من عاداتي | onClick -> generate Playbooks from usage habits | Event: analyzes audit/habit logs and suggests Playbooks *(default: `visible`)* |
| 10 | `R.id.btnExportNeedle` | `Button` | تصدير سجل التعلّم | onClick -> export learning/needle log | Event: shares/copies JSON learning log *(default: `visible`)* |
| 11 | `R.id.etVipName` | `EditText` | اسم جهة VIP | Input: VIP contact display name | State: VIP name string *(default: `visible`)* |
| 12 | `R.id.etVipPhone` | `EditText` | رقم الهاتف (اختياري) | Input: optional VIP phone number | State: VIP phone string *(default: `visible`)* |
| 13 | `R.id.btnAddVip` | `Button` | إضافة VIP | onClick -> JarvisDb.addVip(name, phone) | Event: adds contact to VIP exclusion/priority list *(default: `visible`)* |
| 14 | `R.id.btnListVip` | `Button` | عرض قائمة VIP | onClick -> display all VIP contacts | Event: shows VIP list in response/dialog *(default: `visible`)* |
| 15 | `R.id.btnCallPerms` | `Button` | تفعيل إذن الاتصال الذكي (SIM 1 / SIM 2) | onClick -> request CALL_PHONE / READ_PHONE_STATE | Event: enables Dual-SIM (SIM 1 / SIM 2) smart calling *(default: `visible`)* |
| 16 | `R.id.btnExportProfile` | `Button` | تصدير الإعدادات | onClick -> export user profile/aliases JSON | Event: shares/saves profile config *(default: `visible`)* |
| 17 | `R.id.btnImportProfile` | `Button` | استيراد الإعدادات | onClick -> import user profile/aliases JSON | Event: restores profile config from file *(default: `visible`)* |
| 18 | `R.id.etContactDisplay` | `EditText` | الاسم الأصلي (مثال: My bro أو Ali ❤️) | Input: original contact name (as in phonebook) | State: display name string *(default: `visible`)* |
| 19 | `R.id.etContactAlias` | `EditText` | اللقب (مثال: أخويا محمد) | Input: spoken Arabic alias (e.g. 'أخويا محمد') | State: alias string *(default: `visible`)* |
| 20 | `R.id.etContactPhone` | `EditText` | رقم الواتساب مع المفتاح (967...) | Input: international phone (e.g. 967...) | State: phone string *(default: `visible`)* |
| 21 | `R.id.btnSaveAlias` | `Button` | إضافة جهة / لقب | onClick -> JarvisDb.saveContactAlias(display, alias, phone) | Event: saves spoken alias for voice calls/WA *(default: `visible`)* |

## 5. System, AI, GitHub CI & Diagnostics (`tab_system.xml` — 42 IDs)

| # | Resource ID | View Type | Default Label / Hint | Bound Action / Event | Bound State / Visibility |
|---|---|---|---|---|---|
| 1 | `R.id.tabSystem` | `ScrollView` | — | Root container for System tab | Visibility: VISIBLE when activeTab == 3 else GONE *(default: `gone`)* |
| 2 | `R.id.btnSysSubMain` | `Button` | الأساسي | onClick -> show panelSysMain, hide panelSysMaint | State: active sub-tab indicator (Main) *(default: `visible`)* |
| 3 | `R.id.btnSysSubMaint` | `Button` | الصيانة والنسخ | onClick -> show panelSysMaint, hide panelSysMain | State: active sub-tab indicator (Maintenance) *(default: `visible`)* |
| 4 | `R.id.panelSysMain` | `LinearLayout` | — | Sub-panel: AI, Assistant, Cursor & GitHub CI | Visibility: VISIBLE when sysSubTab == 0 else GONE *(default: `visible`)* |
| 5 | `R.id.btnSetDefaultAssistant` | `Button` | تعيين كمساعد للنظام | onClick -> open ACTION_VOICE_INPUT_SETTINGS | Event: lets user set JARVIS as default Android Assistant *(default: `visible`)* |
| 6 | `R.id.btnLaunchAssistNow` | `Button` | تجربة النافذة العائمة | onClick -> startActivity(JarvisAssistActivity) | Event: previews floating Assist bottom sheet *(default: `visible`)* |
| 7 | `R.id.swCursorEnabled` | `SwitchCompat` | إظهار المؤشر البصري العائم أثناء التنفيذ | onCheckedChanged -> toggle AiCursorOverlay.enabled | State: persisted boolean in SharedPreferences *(default: `visible`)* |
| 8 | `R.id.swCursorFastMode` | `SwitchCompat` | وضع المؤشر السريع (حركة أسرع لتنفيذ فوري) | onCheckedChanged -> toggle AiCursorOverlay.batchFastMode | State: persisted boolean in SharedPreferences *(default: `visible`)* |
| 9 | `R.id.tvAiStatus` | `TextView` | — | Displays Gemini API key/model/daily quota status | State: SecurePrefs key presence + today's call count / dailyLimit *(default: `visible`)* |
| 10 | `R.id.etGeminiKey` | `EditText` | مفتاح Gemini API (يُشفر بـ KeyStore) | Password/masked input for Gemini API Key | State: encrypted via Android KeyStore in SecurePrefs *(default: `visible`)* |
| 11 | `R.id.etModelName` | `EditText` | اسم الموديل | Input for Gemini model ID (e.g. gemini-2.5-flash) | State: persisted model string *(default: `visible`)* |
| 12 | `R.id.etDailyLimit` | `EditText` | الحد اليومي | Numeric input for max daily Gemini API calls | State: persisted Int cost guard *(default: `visible`)* |
| 13 | `R.id.cbRedactPhones` | `CheckBox` | إخفاء أرقام الهواتف تلقائيًا قبل الإرسال | CheckBox: mask phone numbers before sending to Gemini | State: persisted Boolean privacy guard *(default: `visible`)* |
| 14 | `R.id.cbHealthOverride` | `CheckBox` | تجاوز حماية الجهاز مؤقتاً (حد الأمان الأقصى 47°C) | CheckBox: temporarily override battery/thermal safety | State: persisted Boolean *(default: `visible`)* |
| 15 | `R.id.cbQuietHours` | `CheckBox` | ساعات الهدوء (23:00 → 07:00) لكتم تنبيهات الحارس | CheckBox: silence proactive alerts 23:00 -> 07:00 | State: persisted Boolean *(default: `visible`)* |
| 16 | `R.id.cbDailyDigest` | `CheckBox` | إشعار الملخص اليومي الصباحي (08:00) | CheckBox: schedule 08:00 morning digest notification | State: persisted Boolean *(default: `visible`)* |
| 17 | `R.id.btnSaveAiConfig` | `Button` | حفظ الإعدادات والمفتاح | onClick -> save Gemini key, model, limit & checkboxes | Event: encrypts key + refreshes tvAiStatus *(default: `visible`)* |
| 18 | `R.id.btnClearGeminiKey` | `Button` | حذف المفتاح | onClick -> wipe stored Gemini API key | Event: clears SecurePrefs key + refreshes tvAiStatus *(default: `visible`)* |
| 19 | `R.id.tvGithubDeployStatus` | `TextView` | ارفع ملف jarvis-*.zip مباشرة لـ GitHub Actions وحمّل الـ APK الموقّع تلقائياً. | Displays GitHub self-deploy status/progress | State: GitHubSelfDeployer live status message *(default: `visible`)* |
| 20 | `R.id.etGithubRepo` | `EditText` | المستودع (مثل: importobus/Jarvis-OS) | Input: GitHub repo 'owner/repo' (e.g. importobus/Jarvis-OS) | State: persisted repo string *(default: `visible`)* |
| 21 | `R.id.etGithubToken` | `EditText` | مفتاح GitHub Fine-Grained PAT (يُشفر بـ KeyStore) | Masked input: GitHub Fine-Grained PAT | State: encrypted in SecurePrefs *(default: `visible`)* |
| 22 | `R.id.btnSaveGithubToken` | `Button` | حفظ المفتاح | onClick -> save encrypted GitHub repo & PAT | Event: updates SecurePrefs + tvGithubDeployStatus *(default: `visible`)* |
| 23 | `R.id.btnTestGithubToken` | `Button` | فحص Dry-Run | onClick -> GitHubSelfDeployer.dryRunTest() | Event: verifies repo access & permissions without pushing *(default: `visible`)* |
| 24 | `R.id.btnDeployZipGithub` | `Button` | اختر jarvis-*.zip وارفعه وابنِ الآن 🚀 | onClick -> pick jarvis-*.zip -> GitHubSelfDeployer.deploy() | State: disabled while uploading; pushes flat-root tree & triggers CI *(default: `visible`)* |
| 25 | `R.id.panelSysMaint` | `LinearLayout` | — | Sub-panel: Permissions, Backup, Audit & WaProbe | Visibility: VISIBLE when sysSubTab == 1 else GONE *(default: `gone`)* |
| 26 | `R.id.btnStartSentinel` | `Button` | تشغيل الحارس الصامت في الخلفية | onClick -> start SentinelForegroundService | Event: keeps background listener alive on HiOS *(default: `visible`)* |
| 27 | `R.id.btnOpenNls` | `Button` | الإشعارات | onClick -> open Notification Listener Settings | State: visual badge reflects NLS granted/missing *(default: `visible`)* |
| 28 | `R.id.btnOpenA11y` | `Button` | الوصول | onClick -> open Accessibility Settings | State: visual badge reflects AccessibilityService active/inactive *(default: `visible`)* |
| 29 | `R.id.btnBattery` | `Button` | البطارية | onClick -> request IGNORE_BATTERY_OPTIMIZATIONS | State: visual badge reflects battery exemption granted/missing *(default: `visible`)* |
| 30 | `R.id.etBackupPass` | `EditText` | كلمة مرور النسخة المشفّرة (6+ أحرف) | Password input (6+ chars) for encrypted .jvb backup | State: passphrase string (never persisted) *(default: `visible`)* |
| 31 | `R.id.btnExportBackup` | `Button` | تصدير (.jvb) | onClick -> EncryptedBackupManager.export(.jvb) | Event: AES-GCM encrypted export via SAF *(default: `visible`)* |
| 32 | `R.id.btnRestoreBackup` | `Button` | استعادة (.jvb) | onClick -> EncryptedBackupManager.restore(.jvb) | Event: AES-GCM decrypt & restore via SAF *(default: `visible`)* |
| 33 | `R.id.btnShowAudit` | `Button` | سجل القرارات | onClick -> display JarvisDb audit decision log | Event: renders recent audit entries in dialog/feed *(default: `visible`)* |
| 34 | `R.id.btnShowDiagnostics` | `Button` | سجل الأعطال | onClick -> display crash & error diagnostics log | Event: renders JarvisDb crash entries *(default: `visible`)* |
| 35 | `R.id.btnCopyDevSnapshot` | `Button` | نسخ لقطة المطور (نسخ تقرير الدعم) | onClick -> copy full sanitized Dev Snapshot to clipboard | Event: exports device/version/perms/logs/skill stats for debugging *(default: `visible`)* |
| 36 | `R.id.tvProbeStatus` | `TextView` | — | Displays WaUiProbe armed/captured status | State: WaUiProbe state string *(default: `visible`)* |
| 37 | `R.id.btnArmWaProbe` | `Button` | تشغيل الفحص (60 ث) | onClick -> arm WaUiProbe for 60s on WhatsApp | Event: captures live WA accessibility tree for selector tuning *(default: `visible`)* |
| 38 | `R.id.btnTestShareChooser` | `Button` | فحص نافذة Twin | onClick -> test Twin WA share chooser intent | Event: verifies HiOS Dual App share routing *(default: `visible`)* |
| 39 | `R.id.btnCopyProbeReport` | `Button` | نسخ تقرير الفحص | onClick -> copy WaUiProbe JSON report to clipboard | Event: copies captured WA node tree *(default: `visible`)* |
| 40 | `R.id.btnOnboardingWizard` | `Button` | معالج الإعداد | onClick -> launch step-by-step setup wizard dialog | Event: guides user through A11y/NLS/Battery/API setup *(default: `visible`)* |
| 41 | `R.id.btnPrivacyTrust` | `Button` | الشفافية والأمان | onClick -> show local-first Privacy & PolicyGate dialog | Event: explains zero-server / redaction / confirm gates *(default: `visible`)* |
| 42 | `R.id.btnCheckUpdate` | `Button` | التحديثات | onClick -> UpdateChecker.checkLatestRelease() | Event: checks GitHub Releases for newer APK *(default: `visible`)* |

## 6. Floating Assist Bottom Sheet (`activity_assist_overlay.xml` — 19 IDs)

| # | Resource ID | View Type | Default Label / Hint | Bound Action / Event | Bound State / Visibility |
|---|---|---|---|---|---|
| 1 | `R.id.assistRootBackdrop` | `FrameLayout` | — | onClick -> finish() (dismiss overlay sheet) | Full-screen dimmed scrim behind bottom sheet *(default: `visible`)* |
| 2 | `R.id.assistSheetCard` | `LinearLayout` | — | Draggable/anchored bottom sheet card | Container for Assist UI over external apps *(default: `visible`)* |
| 3 | `R.id.assistDragHandle` | `FrameLayout` | — | Swipe-down drag handle to dismiss | Gesture: drag down closes JarvisAssistActivity *(default: `visible`)* |
| 4 | `R.id.orbAssist` | `AiVoiceOrbView` | — | onClick -> toggle voice/live listening | State: AiVoiceOrbView.OrbState *(default: `visible`)* |
| 5 | `R.id.tvAssistHealth` | `TextView` | — | Compact A11y/Gemini health badge | State: live service & network status *(default: `visible`)* |
| 6 | `R.id.btnAssistClose` | `Button` | — | onClick -> finish() | Closes Assist overlay cleanly *(default: `visible`)* |
| 7 | `R.id.assistSupervisorBanner` | `LinearLayout` | — | Active automation warning banner | Visibility: VISIBLE when AutomationSupervisor.isBusy() else GONE *(default: `gone`)* |
| 8 | `R.id.tvAssistSupervisorInfo` | `TextView` | حملة أتمتة نشطة حالياً | Displays current AutomationSupervisor owner/status | State: AutomationSupervisor.summary() *(default: `visible`)* |
| 9 | `R.id.btnAssistPauseAutomation` | `Button` | إيقاف مؤقت | onClick -> ActionEngine.stopAll() / pause | Event: stops active automation immediately *(default: `visible`)* |
| 10 | `R.id.tvAssistResponse` | `TextView` | جاهز — اضغط «بث حي» وتكلم معي وسأنفّذ على الشاشة معك مباشرة، أو اضغط «اقرأ الشاشة». | Live response / transcript readout | State: last command or Gemini Live response *(default: `visible`)* |
| 11 | `R.id.btnAssistConfirm` | `Button` | تأكيد التنفيذ | onClick -> confirm pending sensitive action | Visibility: VISIBLE when pendingConfirmation != null else GONE *(default: `gone`)* |
| 12 | `R.id.btnAssistLive` | `Button` | بث حي | onClick -> toggle GeminiLiveClient voice+screen session | State: Live active / inactive styling *(default: `visible`)* |
| 13 | `R.id.btnAssistSmartMic` | `Button` | اضغط وتكلم | onClick -> push-to-talk smart voice command | State: listening active / idle *(default: `visible`)* |
| 14 | `R.id.btnAssistQuickMic` | `Button` | مايك سريع | onClick -> fast Layer-0 local voice command | Event: low-latency offline CommandGrammar STT *(default: `visible`)* |
| 15 | `R.id.btnAssistReadScreen` | `Button` | اقرأ الشاشة | onClick -> capture & summarize foreground app screen | Event: ActionEngine.captureVisibleScreenText -> Gemini summary *(default: `visible`)* |
| 16 | `R.id.btnAssistInbox` | `Button` | الصندوق | onClick -> quick-read unread WA inbox | Event: summarizes unread notifications without leaving current app *(default: `visible`)* |
| 17 | `R.id.btnAssistEmergency` | `Button` | طارئ | onClick -> emergency stop all automations + Skydive | Event: ActionEngine.stopAll + SkydiveEngine.stopSession + AppTeachRecorder.stopAll *(default: `visible`)* |
| 18 | `R.id.etAssistInput` | `EditText` | اطلب أي شيء (مثلاً: افتح انستغرام وابحث عن...) | Quick command text field over external app | State: text input; launches Skydive/CommandGrammar *(default: `visible`)* |
| 19 | `R.id.btnAssistSend` | `Button` | — | onClick -> dispatch etAssistInput (pre-launches target app before finish) | Event: routes to SkydiveEngine / CommandGrammar / Gemini *(default: `visible`)* |

## 7. System Floating Overlays (Programmatic `TYPE_ACCESSIBILITY_OVERLAY` — Outside Activity XML)

These overlays render directly over external apps (WhatsApp, Alibaba, Instagram, etc.) via `WindowManager`:

| Overlay Module | Anchor & Touch Policy | Visual States | Interactive Actions / Events |
|---|---|---|---|
| `SkydiveOverlayPill` | `Gravity.BOTTOM \| CENTER_HORIZONTAL` (`y = 72dp`, above nav bar — NEVER top-center so search bars stay unobstructed). Clickable Stop button (`FLAG_NOT_FOCUSABLE`). | `ACTING` (Cyan), `WAITING_USER` (Emerald), `PAUSED_CONFIRM` (Amber), `ERROR` (Red) | `onStopClick` -> `SkydiveEngine.stopSession()` |
| `TouchShieldOverlay` | `Gravity.TOP \| CENTER_HORIZONTAL` (`y = statusBar + 4dp`), `TYPE_ACCESSIBILITY_OVERLAY`. Conditional `FLAG_WATCH_OUTSIDE_TOUCH`. | Active automation banner (`INDEX_GROUPS`, `STATUS_CAMPAIGN`, `DIRECT_WA_SEND`) | Tap banner -> `ActionEngine.stopAll()` |
| `AppTeachRecorder` Capsule | Floating pill over target app during Teach & Guided Dry-Run | `RECORDING` (step counter), `DRY_RUN` (step `i/N` progress), `CONFIRM_GATE` (Amber approval prompt), `COMPLETED` (1-tap Save) | Recording: `تجربة` / `إلغاء`; Confirm Gate: `موافق` / `إيقاف`; Completed: `موافق — احفظ نهائياً` (`promoteToVerified`) |
| `AiCursorOverlay` | Full-screen `MATCH_PARENT`, **100% pass-through** (`FLAG_NOT_TOUCHABLE \| FLAG_NOT_FOCUSABLE`) | `TAP`, `TYPE`, `SCROLL_DOWN`, `SCROLL_UP`, `SCROLL_LEFT` *(v2.2.7)*, `SCROLL_RIGHT` *(v2.2.7)*, `BACK`, `DONE` | Visual feedback only — never intercepts user or `dispatchGesture` touches |
| `AppUiMapper` Capsule *(v2.2.7)* | Compact bottom pill during Guided App UI Dump session | `READY` (captured screens count), `CAPTURING`, `EXPORTED` | `📸 التقط الشاشة` (captures privacy-scrubbed node map) / `📤 تصدير JSON` (saves & copies/shares map) |

---

## 8. New & Upcoming Backend Capabilities (No Legacy `R.id.*` Yet — Ready for New UI Cards)

| Module | Status | Exposed Backend APIs | Suggested UI Surface |
|---|---|---|---|
| **Per-App JSON Skill Store** (`AppSkillStore`) | Live (`v2.2.5+`) | `listAllSkills(ctx)`, `importSkillJson(ctx, json)`, `markDryRun(...)`, `promoteToVerified(...)`, `deleteSkill(...)` | Dedicated **Skills Hub** list with state badges (`DRAFT` / `DRY_RUN` / `VERIFIED`), Import JSON button, Test & Delete actions |
| **Interactive Teach Recorder** (`AppTeachRecorder`) | Live (`v2.2.5+`) | `startTeaching(ctx, svc, pkg, label, intentKey)`, `runGuidedDryRun(ctx, svc, skill)`, `stopAll()` | **"علّم جارفيس" CTA** + App picker + 1-tap Dry-Run button |
| **Guided App UI Mapper** (`AppUiMapper`) | Incoming (`v2.2.7`) | `startMappingSession(ctx, pkg)`, `captureCurrentScreen(svc)`, `exportMapJson(ctx)` | **"امسح تطبيق" CTA** inside Tools/System for 1-click real-device selector export |
| **Brand Media Manager** | Planned (`v2.3.0`) | Brand-isolated folders (`IMPORTO`, `Y-SHOP`, `PERSONAL`) for WhatsApp/Instagram publishing | Brand switcher tabs + media grid picker |
| **Command-Only Gemini Diagnostic Advisor** | Planned (`v2.3.0`) | On-demand code/log failure inspection (never auto-mutates without user approval) | Diagnostic card inside System/Maintenance |

---

## 9. Global Shared States & Lifecycle Events

- **`AutomationSupervisor` Lease**: Single-owner lock (`IDLE`, `SKYDIVE`, `INDEX_GROUPS`, `STATUS_CAMPAIGN`, `DIRECT_SEND`, `TEACH_RECORDER`, `GEMINI_LIVE_SCREEN`). UI should show a global active-automation banner whenever `isBusy() == true` with a 1-tap Stop action.
- **`SkydiveEngine.State`**: `IDLE` → `ACTING` → `WAITING_USER` → `PAUSED_CONFIRM` (PolicyGate).
- **`AiVoiceOrbView.OrbState`**: `IDLE`, `LISTENING`, `THINKING`, `SPEAKING`, `LIVE`, `ACTING`.
- **Health / Permission Flags**: `isAccessibilityEnabled`, `isNotificationListenerEnabled`, `isBatteryOptimizationIgnored`, `isAllFilesAccessGranted`, `hasGeminiApiKey`, `isSentinelRunning`.
