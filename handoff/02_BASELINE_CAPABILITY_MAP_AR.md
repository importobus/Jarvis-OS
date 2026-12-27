> هذا الجرد من فحص أقدم للنسخة 2.9.0؛ مرجع لإعادة التحقق وليس نتيجة قبول حديثة. لا يفترض أن كل صف في آخر ZIP يعمل.
# خريطة القدرات الحالية — قائمة الربط الوظيفي
هذا جرد موجه للتطوير وليس إثبات نجاح. PRESENT/WIRED يعني وجود implementation وentry path مقروء. كل صف يحتاج test مستقل. Programmatic sheets قد تكون في ملف مشترك. لا تضاعف UI لميزة موجودة. جميع المسارات أدناه ضمن com/jarvis/os إلا JarvisCore.
| ID | القدرة | نقطة الدخول/المسار | backend الأساسي | متطلب تشغيل مهم |
|---|---|---|---|---|
| C01 | أمر مكتوب local | Home console، Assist | CommandGrammar، JarvisCore | local grammar |
| C02 | فهم سحابي | Home/Assist fallback | GeminiClient | key, network, permission scope |
| C03 | محادثة صوت Live | Home voice CTA → Assist | GeminiLiveClient | mic, API, WS |
| C04 | Voice STT | Home/Assist mic | VoiceInputManager، VoiceEngineRouter | mic/STT engine |
| C05 | TTS | response، digest | VoiceOutputManager، VoiceEngineRouter | engine/audio focus |
| C06 | تفريغ صوت WhatsApp | WA voice UI/grammar/share | VoiceNoteAnalyzer | SAF/media or shared URI; provider |
| C07 | Local LLM | Tools offline LLM؛ GeminiClient offline route | OfflineEmergencyLlmEngine | runtime absent in source; local bridge |
| C08 | Local Whisper | Voice pack/settings | LocalWhisperBridgeClient | native/HTTP runtime not bundled |
| C09 | Providers/settings | System | SecureVault، GeminiClient | verify actual provider path |
| C10 | Notification intake | Listener service | JarvisNotificationService، JarvisDb | NLS approved |
| C11 | Unhandled inbox | WA/Home chips | InteractiveInboxSheet، CommandGrammar | captured data |
| C12 | Pending replies | WA/Home chips | JarvisDb، DailyDigest | NLS/data |
| C13 | Direct RemoteInput reply | grammar/confirmation/rules | JarvisNotificationService | exact valid reply target |
| C14 | Direct WhatsApp UI action | explicit consent flow | ActionEngine | accessibility, unlocked device, exact target |
| C15 | Primary/Twin profile | inbox/campaign/rules | WaPackageAuthority، JarvisNotificationService | account mapping validated |
| C16 | Auto reply | WhatsApp rules sheet | WaAutoReplyPolicy/Engine | master opt-in and rule scope |
| C17 | Supplier relay | WA relay sheet | SupplierStockRelayEngine/Classifier | supplier directory, consent |
| C18 | Group indexing | WA advanced | ActionEngine | explicit profile + permission |
| C19 | Group exclusion/category | WA group manager | GroupExclusionEngine، JarvisDb | selected groups |
| C20 | Status campaigns | WA campaign UI | ActionEngine، WaCampaignOverhaul | consent + campaign/target validation |
| C21 | Campaign stop/resume/report | WA detail | AutomationSupervisor، JarvisDb | lifecycle checkpoint |
| C22 | App open | grammar, model tools | AppLauncherHelper | installed app |
| C23 | Search within apps | Skydive, Live | ActionEngine، SkillComposer | Accessibility, target foreground |
| C24 | User-assisted teach | grammar/learning | AppTeachRecorder، AppSkillStore | explicit session |
| C25 | Page mapping | Tools page maps / commands | AppPageMapEngine، AppUiMapper | target foreground |
| C26 | Manual calibration | app learning/overlay | AppCalibrationStore، VisualCalibrationOverlay | overlay + consent |
| C27 | Local semantic perception | app control | A11yTreeWalker، AppSelectorRegistry، UniversalCardParser | node visibility |
| C28 | Vision fallback | locator | VisualScreenLocator، GeminiClient.analyzeImageForJson | one-shot screenshot consent |
| C29 | Gesture visualization | external task | AiCursorOverlay، HumanGestureEngine | user-controlled automation |
| C30 | Task shield / cancellation | active automation | TouchShieldOverlay، AutomationSupervisor | safe lifecycle, kill guard |
| C31 | Screen X-Ray / currency | overlay/input routes | ScreenXRayOverlay، CurrencyAndUnitParser | screen consent, rate config |
| C32 | Personal memories | Home command | JarvisDb | local SQLite |
| C33 | Work Vault | Tools vault | WorkVaultModels، WorkVaultRepository، WorkVaultSheets | zone permissions/URI |
| C34 | Quick Capture | Tools / Android share | QuickCaptureSheet in WorkVaultSheets | explicit user save |
| C35 | Work/Personal AI consent | vault sheets/command | GlobalAiConsentGate، ConsentEnforcementGuard | scoped expiry/revoke |
| C36 | Local search | Tools | UnifiedLocalSearchSheet | local records |
| C37 | Deal ledger | Tools deals | ShadowDealLedger، ShadowDealLedgerSheet | data and currency provenance |
| C38 | Task center | Tools tasks | UnifiedTaskCenterSheet، SchedulerManager | task state |
| C39 | Reminders | chips/grammar/task center | SmartReminderEngine، SchedulerManager، AlarmReceiver | notification/exact alarm |
| C40 | Daily digest | WA/Home/system config | DailyDigest، SchedulerManager | local captured data |
| C41 | Quiet hours | System/config | QuietHours، SecureVault | local clock |
| C42 | Phone calls / SIM | Tools permissions/grammar | DualSimCallManager، PhoneContactsHelper | user intent, call/contacts permission |
| C43 | VIP / aliases | Tools | JarvisDb، CommandGrammar، AliasResolver | stable target + user consent |
| C44 | Photo cleanup | Tools photos | SmartPhotoCleaner، PhotoReviewDialog | MediaStore/user trash confirmation |
| C45 | Habit patterns | Tools skills/grammar | PatternEngine، PlaybookEngine | confirmed local trajectories |
| C46 | Skill generation/replay | Tools/grammar | SkillGenerator، SkillComposer، AppSkillStore | inspect generated plan/approved action |
| C47 | Health battery/thermal | status/system | SystemHealthGuard، DeviceContextMonitor | device telemetry |
| C48 | Driving mode | local command/context | DrivingModeController، SmartReminderPolicy | explicit mode & safe interactions |
| C49 | Ambient context | background | AmbientCompanionEngine، DeviceContextMonitor | permissions and privacy |
| C50 | Sentinel / boot | System and BootReceiver | SentinelForegroundService | explicit service enable; OS |
| C51 | Floating notification island | NLS/router | AppAwareIslandRouter، JarvisDynamicIslandOverlay | overlay; sensitive content protection |
| C52 | Clipboard pulse | context flags | ClipboardPulseObserver | opt-in, OS restrictions |
| C53 | Living Core inside | Activity mount | CP07 renderer/controller/state/physics | GL supported & user setting |
| C54 | Assist voice orb | Assist layout | AiVoiceOrbView | common state needed |
| C55 | Global overlay coordination | multiple surfaces | OrganismStateBus، OverlayCoordinator | screen/call lifecycle |
| C56 | Feature toggles | System | JarvisFeatureFlags | live/default state tested |
| C57 | Privacy audit | System privacy | PrivacyTrustDialog، SecureVault، JarvisDb | safe audit output |
| C58 | Encrypted backup | System | BackupManager | password and storage |
| C59 | Restore | System/SAF | BackupManager، JarvisDb | validate & rollback |
| C60 | Update check | System | UpdateChecker | repo access; public/private |
| C61 | Developer self deploy | System advanced | GitHubSelfDeployer | explicit permission, scoped token, CI/signing |
| C62 | Diagnostics | System | WaUiProbe، JarvisDb، SystemHealthGuard | scrubbed logs |
| C63 | Quick settings tile | OS tile | JarvisTileService | Android tile consent |
| C64 | System assistant entry | default assistant | JarvisAssistActivity | user chooses role |
| C65 | Voice pack manager | System | VoicePackManagerDialog | explicitly approved download/install |
| C66 | Context strip/typing intent | CP07 Home | NowContextStrip، Cp07TypingReactiveBar | flag, IME, accessibility |
| C67 | Wake word support code | WakeWordMonitor | WakeWordMonitor | Verify registration, mic/permission and background availability; not confirmed running |
| C68 | Media conversion/file organization | Vault tools | WorkVaultRepository | user-selected files and URI |
| C69 | App-specific skill selectors | automation | WaSelectorConfig، AppSelectorRegistry | versioned selectors and regression fixtures |
| C70 | User onboarding | System/first run | OnboardingDialog | permission per capability |

**ملاحظات:** 70 قدرة مصنفة للتدقيق وليست عدد وظائف رسمي أو 70 ميزات ناجحة. بعضها متداخل وبعضها يحتاج runtime أو مصدر خارجي. C67 specifically presence only، والقدرات الأخرى تحتاج تصنيف binding/runtime individual tests حسب المرجع. مطلوب توسيعها إلى registry machine-readable بعد فحص جميع callsites. لا تعتمد على الأسماء وحدها لإثبات القدرة.
