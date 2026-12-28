# CP10 design review (not native implementation)
Open `directions.html` locally. Each direction navigates the same 32 real HubCatalog routes and displays the exact source entry point; it does not execute Android actions. No C7 substitute is drawn: the existing native renderer mount is reserved, with Dynamic Island excluded from redesign.

| Direction | IA | Tradeoff |
| --- | --- | --- |
| Living Intelligence (recommend) | 5 stable domains and context-sensitive content; C7 mounted in JARVIS only | Best continuity and easy discovery; preserve existing renderer lifecycle |
| Minimal Personal Intelligence | Command/search first, compact catalog with grouped results | Low visual density; more reliance on search |
| Spatial Intelligence | Domain rail, selectable list and persistent detail on wide screens; stacked on phones | Better workspace depth; more layout complexity on narrow phones |

All directions share bilingual data, keyboard navigation, search, focus and responsive layouts. Touch targets ≥48 CSS px; honor reduced motion; validate TalkBack and font scale natively. Proposed taxonomy places follow-ups in Activity, voice in JARVIS, knowledge and tools in Workspace, permissions and island settings in System. The original island itself stays unchanged.

## Audit boundaries
32 current UnifiedHub route IDs verified from source; not a claim of 136 total. Several IDs share one screen (8/9/11, 21/22, 3/23). Do not duplicate their backends; use contextual entry arguments only after backend review. Additional direct controls identified in HomeTabController (command/mic/live/approval/digest/reminders), WhatsAppTabController (sync/inbox/replies/digest/mark handled, rules, supplier relay, group management, campaign start/resume/report/stop, voice analysis/folder), ToolsTabController (supplier relay, deal ledger, task center, vault, search, quick capture, local LLM, page maps, photos, skills, VIP, profile transfer, alias), SystemTabController (sentinel, NLS/A11y/default assistant, battery settings, privacy, AI config, flags, backup/update, dev lab). Full 136 contract and backend evidence remain pending. Approval needed before native visual migration.

## Historical contract audit
The authoritative contract was found at `master/Jarvis Os Ui Binding Contract 136.md`; its 136 unique IDs exactly match `master/legacy_binding.csv`. `contract-136-audit.csv` maps every ID to a proposed domain, original behavior and current XML/Kotlin source lines (source-only, not functional certification). Scanned all six current layout XML files plus MainActivity, Home/WhatsApp/Tools/System controllers, JarvisAssistActivity, UnifiedHub, SessionWorkspace and island overlay. Results: 112 current XML + Kotlin references, 2 XML only, 22 not in scanned files. Several of the 22 have real replacement routes (memory, Home core, Live, inbox, emergency); unresolved entries need source expansion and semantic checks. `additional-resource-audit.csv` records 117 extra current XML IDs, NOT 117 additional features. Preserve all mapped and unresolved functions before changing native navigation.
