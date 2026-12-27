# R19 — Source-integrity recovery and CI gate

- Incoming Gemini R18 TXT was HTML-escaped in 382 of 715 files; decoded only entities and verified all original R18 per-file SHA-256 hashes. The original uploaded TXT must NOT be used as build input.
- Added GitHub Actions debug/JUnit CI with manual opt-in signed release; secrets required. No CI was run in this environment.
- RegistryAtomicWrite now creates and checks parent directory before creating staging file; preserves atomic move and best-effort directory sync.
- CP07/C7, Gemini Live, TTS and UI untouched.
- Do not claim Android build, device QA or Gemini merge complete.
- Remaining P0: shared emergency-stop state, lease generation safety; follow up with Android tests before shipping.
