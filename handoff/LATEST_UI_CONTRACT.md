# JARVIS OS v2.9.0 Core C7 — Complete UI Blueprint, Code Architecture & Build Environment Handoff

> **Purpose**: Hand this file (alongside `jarvis-v2.9.0-corec7.zip`) to ChatGPT or any AI/human Android engineer so they can design UI, write Kotlin/XML/GLSL code, and run the exact same local Gradle 9.6.0 + Android SDK 36/34 unit test and Release APK verification pipeline with **100% parity** and **zero regressions**.

---

## 1. Target Device & Non-Negotiable Hardware Guardrails

- **App Package / Repo**: `com.jarvis.os` (`Importobus/Jarvis-OS`), version `2.9.0` (Core C7).
- **Target Hardware**: **Itel S25 Ultra (`S686LN`)** — Android 15 (API 35), Unisoc Tiger T620, **Mali-G57 MP1** GPU, 360–412dp screen width, top-center punch-hole camera, **Arabic-RTL (`layoutDirection="rtl"`)**.
- **Business Domains**: **Y-SHOP / Y-SHOP PERFUME** (retail & perfume orders) and **IMPORTO** (China sourcing & import logistics).
- **Zero-Blur Performance Contract (Mali-G57 MP1)**:
  - **NEVER** use `RenderEffect`, `BlurMaskFilter`, `Toolkit.blur`, or software live Gaussian blur.
  - Simulate depth exclusively with pre-composed XML radial/linear gradients (`<shape>` drawables), crisp `1dp` hairline borders (`#1F2A3F` / `#18FFFFFF`), and tonal elevation.
  - All primary touch targets **>= 48dp** (`btnBrandYshop`, `btnBrandImporto`, dock buttons, CTAs).
  - **Banned legacy hex colors** (enforced by JUnit): `#64748B`, `#0EA5E9`, `#7C3AED`.
  - **Banned SQLite**: `FTS5` (must never appear).

---

## 2. Obsidian Dark v3.0 + Core C7 Design System Tokens

### Color Palette (`res/values/colors.xml`)
| Token Role | Hex | Usage |
|---|---|---|
| Pure Pitch Root | `#06070B` / `#0B0F17` | Screen background (`OrganismThemeTokens.OBSIDIAN_DARK.bgRoot == 0xFF0B0F17`) |
| Elevated Card Surface | `#111622` / `#141B2B` | Bento cards, split stat cards, HITL cards |
| Hairline Stroke | `#1E293B` / `#1AFFFFFF` | `1dp` card & circular icon button borders |
| Primary Text | `#F8FAFC` / `#FFFFFF` | Headings, active transcript, primary values |
| Secondary Text | `#94A3B8` / `#CBD5E1` | Subtitles, metadata, labels |
| Muted Transcript | `#6E7385` | Past/inactive words in two-tone live Voice HUD |
| Primary Core Cyan | `#38BDF8` | Active voice, listening, primary aura |
| Indigo Aurora | `#6366F1` / `#818CF8` | Segmented thumb gradient, featured stat card, glow CTA |
| Approval Emerald | `#22C55E` / `#10B981` | HITL approve button, campaign progress, healthy status |
| Alert Amber | `#F59E0B` | AI consent, low battery, silent companion |
| Critical Crimson | `#EF4444` | Timer alarm, thermal guard, stop/kill-switch |

### Zero-Blur Drawables (`res/drawable/`)
- `bg_home_root_glow.xml` — Top ambient radial indigo/cyan glow over obsidian root.
- `bg_circle_hairline_btn.xml` — `44dp` circular top-bar hairline button.
- `bg_dock_scrim.xml` — `92dp` bottom gradient scrim under the floating dock.
- `bg_dock_side_btn.xml` — `48dp` circular dock side buttons (`btnDockHome`, `btnDockTools`).
- `bg_seg_track.xml` & `bg_seg_thumb_gradient.xml` — Reference 2 RTL sliding pill toggle (`Y-SHOP / IMPORTO`).
- `bg_stat_card_featured.xml`, `bg_stat_card.xml`, `bg_stat_check.xml` — Split stat cards (featured indigo aurora + dark obsidian).
- `bg_hitl_card.xml`, `bg_hitl_reply.xml` — WhatsApp Human-in-the-Loop approval cards.
- `bg_glow_cta.xml`, `bg_white_cta_pill.xml` — Primary luminous indigo CTA & high-contrast white pill CTA.
- `bg_bento_hero_aurora.xml`, `bg_voice_hud_radial.xml` — Hero card & full-screen Voice HUD backdrop.

---

## 3. Exact 6 Canonical XML Layouts & View-ID Contracts

> **CRITICAL JUnit Rule**: `app/src/main/res/layout/` MUST contain **exactly these 6 XML files** (no extra XML files, no renamed IDs):

1. **`activity_main.xml`** (`MainActivity.kt` MUST stay **< 600 lines**):
   - Minimal 2-button `44dp` circular hairline top bar (`btnTopMenu`, `btnTopProfile`), plus preserved legacy IDs (`tvTitle`, `statusPillButton`, `tvStatusPills`, `navBarContainer`).
   - Floating bottom dock (`floatingDockContainer`, `dockScrimView`, `btnDockHome`, `btnDockTools`) hosting the docked `176×46dp` CP07 liquid pill ("تحدث مع جارفيس") that morphs into a `68×68dp` orb on drag (`>22dp`) with elastic tether (`Cp07TetherView`).
2. **`tab_home.xml`** (`HomeTabController.kt`):
   - Clean greeting canvas + quick command chips; `commandCapsuleHost` defaults to `android:visibility="gone"` (1-tap expandable via `btnExpandCommand`) while preserving `etCommand`, `btnMic`, `btnRunCommand`.
3. **`activity_assist_overlay.xml`** (`JarvisAssistActivity.kt`):
   - Full-screen Voice HUD with `224dp` `Cp07LiquidCoreView` (`@+id/cp07VoiceCore`, `setHeroOrbMode(true)`, `setPillBlendTarget(0f)`) + fallback `AiVoiceOrbView` (`@+id/orbAssist`).
   - 3-part top bar, two-tone live transcript (`#FFFFFF` active / `#6E7385` prior), swipe-down dismiss.
4. **`tab_tools.xml`** (`ToolsTabController.kt`):
   - Reference 2 `Y-SHOP / IMPORTO` RTL sliding segmented bar (`toolsSegBar`, `toolsSegThumb`), split stat cards (`toolsSplitCards`) backed by live `JarvisDb` counts, luminous `btnToolsGlowCta`, plus all 7 Bento cards and 3 accordions.
5. **`tab_whatsapp.xml`** (`WhatsAppTabController.kt`):
   - Inline HITL approval cards (`waHitlContainer`: `اعتماد وإرسال` / `تجاهل`), RTL segmented thumb (`waBrandSegThumb`), and `48dp` brand buttons (`btnBrandYshop`, `btnBrandImporto`).
6. **`tab_system.xml`** (`SystemTabController.kt`):
   - Split health stat cards (`bg_stat_card_featured`, `bg_stat_card`), `bg_glow_cta`, `bg_white_cta_pill`, `bg_hitl_card`, `paddingStart="20dp"`, `paddingEnd="20dp"`, `paddingBottom="104dp"`, `clipToPadding="false"`, zero duplicate IDs, zero emoji clutter.

---

## 4. CP07 Liquid Core & Dynamic Island Expressions Architecture

All liquid core files live in `app/src/main/java/com/jarvis/os/ui/cp07/` + `app/src/main/res/raw/cp07_frag.glsl` + `JarvisDynamicIslandOverlay.kt`:

### OpenGL ES 3.0 Fragment Shader (`res/raw/cp07_frag.glsl`)
- Strict **5-tap `mapSDF`** budget on `TextureView` + dedicated `EGL14` `HandlerThread` (`Cp07LiquidCoreView.kt`) — zero `GLSurfaceView` z-order black-box bugs.
- Mali-G57 safe `pow(max(..., 1e-5))` guards.
- Bounded audio deformation (`Cp07UniformMath`): `computeHarmonics(0f).h1 == 0f`, max sum `<= 0.08f` (`h1<=0.032, h2<=0.018, h3<=0.010, ripple<=0.020`).
- Progressive `tanh` elastic drag damping (`MAX_DRAG_RADIUS = 170dp`).
- Built-in SDF morph expressions:
  - `u_morphType = 0.0`: Liquid orb / pill (`IDLE`, `LISTENING`, `APPROVAL`, `OFFLINE_LOCAL`, `XRAY_LENS`)
  - `u_morphType = 2.0`: Fluid Arabic/liquid `?` (`Cp07MorphGlyph.QUESTION_AR`, `semTint = 0.35f` — `THINKING`, `AI_CONSENT_SESSION`, `CALIBRATION_MODE`)
  - `u_morphType = 3.0`: Fluid alert `!` (`Cp07MorphGlyph.EXCLAMATION`, `semTint = 0.92f` — `TIMER_ALARM`, `REMINDER_ALERT`, `LOW_BATTERY`, `THERMAL_GUARD`)
  - `u_morphType = 5.0`: Vocal harmonic wave (`Cp07SystemState.SPEAKING`, `semTint = 0.72f` — active voice / TTS / media)

### Dynamic Island 2.0 + Embedded CP07 Core (`JarvisDynamicIslandOverlay.kt`)
- Spring physics (`SpringAnimation`: `k=440, d=0.82` compact; `k=340, d=0.70` expanded) + swipe-down expand (`dy > 28dp || vy > 260dp/s`).
- Embeds a live `26dp` (compact) / `36dp` (expanded) `Cp07LiquidCoreView` expression orb inside `topRow` (60× lower Mali-G57 fill-rate than a full-pill GL surface, keeping `#000000` pill text 100% legible).
- Driven by pure-JVM `DynamicIslandCp07Mapper.resolve(...)`:
  - Shifts `orbNormY = -0.24f` whenever a morph glyph (`!` / `؟`) is active so the glyph renders 100% unclipped inside the badge.
  - Feeds live microphone/TTS amplitude via `JarvisDynamicIslandOverlay.updateAudioRms(level)`.
  - Automatically falls back to `dotView` + `glyphTv` when `JarvisMotion.isReducedMotion` or `PowerManager.isPowerSaveMode` is active, and forces `STATIC_SLEEP_0` on screen-off, active phone calls, or `thermalWarning >= 45°C`.
  - Deterministically calls `core?.onPause(); core?.release()` in `hideInternal()` **before** `WindowManager.removeView()` so zero EGL contexts leak.

---

## 5. Exact Toolchain & Build Configuration

| Component | Exact Version |
|---|---|
| JDK | OpenJDK **17** (`JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64`) |
| Gradle | **9.6.0** |
| Android Gradle Plugin (AGP) | **9.5.3** (`build.gradle.kts`) |
| Kotlin Compose Plugin | **2.4.21** |
| Compose BOM | `androidx.compose:compose-bom:2026.03.01` |
| `compileSdk` / `targetSdk` / `minSdk` | **36** / **34** / **26** |
| Testing | JUnit **4.13.2** + `org.json:json:20240303` (`unitTests.isReturnDefaultValues = true`) |
| Active Test Suite | **32 suites, 385 JUnit 4 tests** (all must pass with 0 failures) |

### Mandatory Zero-Regression Invariants (Check Before Every Delivery)
1. `gradle testDebugUnitTest` → **BUILD SUCCESSFUL**, 0 failures.
2. `gradle assembleRelease` → **BUILD SUCCESSFUL**, produces `app/build/outputs/apk/release/app-release-unsigned.apk` (~12 MB).
3. `FeatureFlagsSnapshot()` defaults remain `cp07CoreMode = OFF_CLASSIC_NAV`, `nowContextStrip = false`.
4. `MainActivity.kt` stays `< 600` lines.
5. Output ZIP must be **Flat-Root** (`build.gradle.kts`, `settings.gradle.kts`, `app/`, `.github/` directly at the archive root — **no** top-level wrapper folder!) and exclude `.gradle/`, `build/`, `app/build/`, `.git/`.

---

## 6. Self-Contained Environment Bootstrap Script (For ChatGPT / Any Linux Container)

If ChatGPT (or another agent/machine) does not have Java 17, Gradle 9.6.0, or Android SDK 36/34 installed, run this exact script once to replicate our full local build & CI environment:

```bash
#!/usr/bin/env bash
set -euo pipefail

TOOLCHAIN_DIR="$HOME/.jarvis-toolchain"
SDK_DIR="$TOOLCHAIN_DIR/android-sdk"
GRADLE_VER="9.6.0"
CMDLINE_URL="https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip"
GRADLE_URL="https://services.gradle.org/distributions/gradle-${GRADLE_VER}-bin.zip"

mkdir -p "$TOOLCHAIN_DIR" "$SDK_DIR/cmdline-tools"

# 1. OpenJDK 17 (if missing)
if ! command -v java >/dev/null 2>&1 || ! java -version 2>&1 | grep -q '17\.'; then
  sudo apt-get update -y && sudo apt-get install -y openjdk-17-jdk unzip curl ca-certificates
fi
export JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-17-openjdk-amd64}"

# 2. Gradle 9.6.0
if [ ! -x "$TOOLCHAIN_DIR/gradle-${GRADLE_VER}/bin/gradle" ]; then
  curl -fL "$GRADLE_URL" -o "$TOOLCHAIN_DIR/gradle.zip"
  unzip -q "$TOOLCHAIN_DIR/gradle.zip" -d "$TOOLCHAIN_DIR"
  rm -f "$TOOLCHAIN_DIR/gradle.zip"
fi

# 3. Android SDK Command-Line Tools + Platforms 36 & 34 + Build-Tools 36.0.0
if [ ! -x "$SDK_DIR/cmdline-tools/latest/bin/sdkmanager" ]; then
  curl -fL "$CMDLINE_URL" -o "$TOOLCHAIN_DIR/cmdline-tools.zip"
  unzip -q "$TOOLCHAIN_DIR/cmdline-tools.zip" -d "$SDK_DIR/cmdline-tools"
  mv "$SDK_DIR/cmdline-tools/cmdline-tools" "$SDK_DIR/cmdline-tools/latest"
  rm -f "$TOOLCHAIN_DIR/cmdline-tools.zip"
fi

export ANDROID_HOME="$SDK_DIR"
yes | "$SDK_DIR/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK_DIR" --licenses >/dev/null
"$SDK_DIR/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK_DIR" \
  "platform-tools" \
  "platforms;android-36" \
  "platforms;android-34" \
  "build-tools;36.0.0"

# 4. JVM CA Truststore (prevents SSL issues in minimal containers)
if [ ! -f "$TOOLCHAIN_DIR/cacerts.jks" ]; then
  cp /etc/ssl/certs/java/cacerts "$TOOLCHAIN_DIR/cacerts.jks" 2>/dev/null || \
    cp "$JAVA_HOME/lib/security/cacerts" "$TOOLCHAIN_DIR/cacerts.jks"
fi

echo "JARVIS OS Build Toolchain Ready:"
echo "  JAVA_HOME=$JAVA_HOME"
echo "  ANDROID_HOME=$ANDROID_HOME"
echo "  GRADLE=$TOOLCHAIN_DIR/gradle-${GRADLE_VER}/bin/gradle"
```

### Exact Local Verification & Flat-Root ZIP Commands

```bash
# Step A: Copy clean workspace to /tmp and run all 385 JUnit 4 unit tests
rm -rf /tmp/jarvis-ci && cp -a ./jarvis-v2.9.0-corec7 /tmp/jarvis-ci
cd /tmp/jarvis-ci && rm -rf .gradle build app/build

export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
export ANDROID_HOME="$HOME/.jarvis-toolchain/android-sdk"
GRADLE="$HOME/.jarvis-toolchain/gradle-9.6.0/bin/gradle"
SSL_OPTS="-Djavax.net.ssl.trustStore=$HOME/.jarvis-toolchain/cacerts.jks -Djavax.net.ssl.trustStorePassword=changeit"

"$GRADLE" testDebugUnitTest --no-daemon --console=plain $SSL_OPTS

# Step B: Build Release APK (run as a separate command to avoid container timeouts)
"$GRADLE" assembleRelease --no-daemon --console=plain $SSL_OPTS
ls -lh app/build/outputs/apk/release/app-release-unsigned.apk

# Step C: Package verified Flat-Root ZIP (no wrapper folder, no build artifacts)
cd ./jarvis-v2.9.0-corec7
zip -qr ../jarvis-v2.9.0-corec7.zip . \
  -x ".gradle/*" "build/*" "app/build/*" ".git/*" "*.DS_Store"
unzip -tq ../jarvis-v2.9.0-corec7.zip
```

---

## 7. Ready-to-Paste Starter Prompt for ChatGPT

Copy and paste the block below into ChatGPT along with this file and `jarvis-v2.9.0-corec7.zip`:

> أنت مهندس Android Principal ومصمم UI/UX تعمل معي على مشروع **JARVIS OS v2.9.0 Core C7** (`com.jarvis.os`) المخصص لجهاز **Itel S25 Ultra (Android 15, Unisoc T620, Mali-G57 MP1, Arabic-RTL)**.
>
> أرفقت لك ملف المواصفات الكامل (`JARVIS_v290_CoreC7_UI_and_Build_Handoff.md`) والكود المصدري الكامل (`jarvis-v2.9.0-corec7.zip`).
> التزم حرفياً بـ:
> 1. نظام الألوان Obsidian Dark v3.0 ومنع أي `RenderEffect` أو `BlurMaskFilter` أو الألوان المحظورة (`#64748B`, `#0EA5E9`, `#7C3AED`).
> 2. الحفاظ على ملفات الـ 6 layouts الأساسية فقط وجميع View IDs وحجم `MainActivity.kt < 600` سطر.
> 3. استخدام النواة السائلة **CP07** (`Cp07LiquidCoreView` + `cp07_frag.glsl` + `DynamicIslandCp07Mapper`) للتعابير والحركات السائلة (`LISTENING`, `THINKING`/`؟`, `SPEAKING`, `APPROVAL`, `EXCLAMATION`/`!`).
> 4. إذا كانت لديك بيئة تنفيذ Linux ولم تكن أدوات Android مثبتة، شغّل سكربت التجهيز في القسم 6 ثم تحقق دائماً عبر `gradle testDebugUnitTest` و `gradle assembleRelease` وأنتج ZIP بنظام Flat-Root.
>
> المهمة المطلوبة الآن هي: [اكتب التعديل أو الشاشة المطلوبة هنا]
