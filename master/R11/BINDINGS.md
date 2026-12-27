# R11 traceability (additive)
Source of truth: master/R03/registry.json and master/legacy_binding.csv; no new parallel registry.
| Existing area | R11 actual integration | Evidence / missing |
|---|---|---|
| S05 / R03 29 AI & voice | OfflineEmergencyLlmEngine; LocalLlmHttpBridge; LocalTool.QWEN | R11IntelligenceTest local HTTP fixture, actual phone/model missing |
| S09 / R03 18 Memory | memory.search, memory.save, memory.update, memory.review → JarvisDb, RecallPolicy, MemoryReviewSheet, UnifiedTaskRuntime | R11IntelligenceTest and SQL; S097–S108 need device execution |
| S10 / R03 13,14,16 learning | Existing LocalFeedback → UnifiedHub local task suggestion and explicit reset | Existing LearningPolicy plus compiled UI; real device feedback interaction and autonomous skill-learning verification open |
| S12 / R03 23,29 voice | LocalWhisperBridgeClient and VoicePackManagerDialog | compile and port assertion; STT execution open |
| S15 / CP07 and Gemini Live | unchanged | SHA256 comparison with restored R10 |
| All other historical IDs | retained from R10 | no status elevated by R11 |
