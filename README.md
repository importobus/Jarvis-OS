# JARVIS OS v1.0-alpha 1 (com.jarvis.os)

Offline-first personal AI OS core for **ITEL itel S686LN (Android 15 / SDK 35)**.
- Includes verified pure-Kotlin `jarvis.core.JarvisCore.kt` (`TextNorm`, exact-emoji `AliasResolver`, deterministic `PolicyGate`).
- Full SQLite schema without FTS5 (`content_norm` + `LIKE`), deduplicated silent WhatsApp inbox (`UserHandle{0}` & `UserHandle{999}` + `MessagingStyle` parsing), and password-encrypted `VACUUM INTO` backup.
