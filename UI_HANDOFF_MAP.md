# JARVIS OS — UI/UX Designer & Developer Handoff Map

## 1. Design Tokens (Zero-Code Theme Updates)
- `app/src/main/res/values/colors.xml` — Full palette (surfaces, accents, status, nav).
- `app/src/main/res/values/dimens.xml` — Standard spacing, radii, and typography sizes.
- `app/src/main/res/drawable/bg_card.xml`, `bg_input.xml` — Card and input shapes.

## 2. Modular Tab Layouts (`app/src/main/res/layout/`)
- `activity_main.xml` — Top header + 4 `<include>` tabs + bottom navigation bar.
- `tab_home.xml` — Quick chips, hybrid command console (local + AI + voice), local memory.
- `tab_whatsapp.xml` — Unread inbox triage, Status Mention Campaigns (Primary + Twin), Voice Note Analyzer.
- `tab_tools.xml` — Smart Photo Cleaner (SHA-256 + dHash + Visual Review Grid), Skill Generator, VIP & Dual-SIM.
- `tab_system.xml` — API & Provider settings, Accessibility/Sentinel controls, Encrypted Backup, Onboarding, Privacy & Trust, Updates.

## 3. Clean Core Bridge (`JarvisFacade.kt`)
When migrating to a new XML layout or Jetpack Compose, bind UI actions to `JarvisFacade` instead of calling `JarvisDb`, `ActionEngine`, or `GeminiClient` directly:
- `JarvisFacade.executeCommand(context, input)`
- `JarvisFacade.scanPhotos(context)` / `JarvisFacade.getCampaignSummary(context, profile)`
- `JarvisFacade.startStatusCampaign(...)` / `JarvisFacade.resumeStatusCampaign(...)`
- `JarvisFacade.getExcludedGroups(context, profile)` / `JarvisFacade.runSmartCleanup(...)`
- `JarvisFacade.getHealthSnapshot(context)` / `JarvisFacade.getPrivacyAuditSummary(context)`

## 4. Standalone UI Dialogs (Safe to Restyle Independently)
- `PhotoReviewDialog.kt` — 3-column thumbnail grid + tap-to-zoom preview.
- `GroupManagerDialog.kt` — Searchable WhatsApp group manager + AI/Whitelist/Individual filters.
- `OnboardingDialog.kt` — First-run setup wizard (Accessibility, Overlay, Battery, API Key).
- `PrivacyTrustDialog.kt` — Local-only privacy dashboard, live audit log, and crash log viewer.
