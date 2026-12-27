package com.jarvis.os

import android.content.Context
import java.util.Locale

/**
 * Composable Atomic Skill Library ("Lego-Block Automation") & Dynamic Pipeline Composer.
 *
 * Chains small, reusable atomic primitives (OPEN_APP, OPEN_SEARCH, TYPE_QUERY, SUBMIT_SEARCH,
 * OPEN_FIRST_RESULT, SCROLL_*, SWIPE_*, TAP_SLOT, OPEN_STATUS, ATTACH_MEDIA, SEND_CONFIRMED)
 * using real locked selectors from AppSelectorRegistry first, with automatic fallback to
 * ActionEngine's bulletproof heuristics only for unlocked slots.
 *
 * Zero new Gradle dependencies, zero Gemini tokens for deterministic composition.
 */
object SkillComposer {

    enum class AtomicId {
        OPEN_APP,
        OPEN_SEARCH,
        TYPE_QUERY,
        SUBMIT_SEARCH,
        OPEN_FIRST_RESULT,
        SCROLL_DOWN,
        SCROLL_UP,
        SWIPE_LEFT,
        SWIPE_RIGHT,
        TAP_SLOT,
        OPEN_STATUS,
        ATTACH_MEDIA,
        SEND_CONFIRMED
    }

    enum class ResolutionMode { VERIFIED_SKILL, LOCKED_SLOT, HEURISTIC_FALLBACK }

    data class AtomicStepSpec(
        val atomicId: AtomicId,
        val step: AppSkillStore.SkillStep? = null,
        val resolution: ResolutionMode,
        val params: Map<String, String> = emptyMap(),
        val requiresConfirm: Boolean = false
    )

    data class ExecutionPlan(
        val packageName: String,
        val intentKey: String,
        val steps: List<AtomicStepSpec>,
        val missingSlots: List<String> = emptyList(),
        val error: String? = null
    ) {
        val isExecutable: Boolean get() = error == null && steps.isNotEmpty()
    }

    val LOCKED_SENSITIVE_SLOTS = setOf(
        "SEND_CONFIRMED", "SEND_BTN", "PAY_BUTTON", "DELETE_BUTTON", "CHECKOUT_BUTTON"
    )

    internal fun isSensitiveSlot(slotKey: String): Boolean =
        slotKey.trim().uppercase(Locale.US) in LOCKED_SENSITIVE_SLOTS

    /**
     * Parses optional Arabic slot qualifier from "علّم جارفيس <qualifier> <app>"
     * returning Pair(slotOrNull, remainingAppName).
     */
    internal fun parseSlotQualifier(rawTarget: String): Pair<AppSelectorRegistry.SelectorSlot?, String> {
        val clean = rawTarget.trim().replace(Regex("\\s+"), " ")
        val mappings = listOf(
            "خانة البحث " to AppSelectorRegistry.SelectorSlot.SEARCH_INPUT,
            "خانه البحث " to AppSelectorRegistry.SelectorSlot.SEARCH_INPUT,
            "زر البحث " to AppSelectorRegistry.SelectorSlot.SEARCH_SUBMIT,
            "بحث " to AppSelectorRegistry.SelectorSlot.SEARCH_TRIGGER,
            "أول نتيجة " to AppSelectorRegistry.SelectorSlot.FIRST_RESULT,
            "اول نتيجة " to AppSelectorRegistry.SelectorSlot.FIRST_RESULT,
            "اول نتيجه " to AppSelectorRegistry.SelectorSlot.FIRST_RESULT,
            "حالة " to AppSelectorRegistry.SelectorSlot.MY_STATUS,
            "حاله " to AppSelectorRegistry.SelectorSlot.MY_STATUS,
            "المستجدات " to AppSelectorRegistry.SelectorSlot.TAB_UPDATES,
            "التحديثات " to AppSelectorRegistry.SelectorSlot.TAB_UPDATES,
            "إرسال " to AppSelectorRegistry.SelectorSlot.SEND_BTN,
            "ارسال " to AppSelectorRegistry.SelectorSlot.SEND_BTN
        )
        for ((prefix, slot) in mappings) {
            if (clean.startsWith(prefix)) {
                val rest = clean.removePrefix(prefix).trim()
                if (rest.isNotEmpty()) return slot to rest
            }
        }
        return null to clean
    }

    /**
     * Pure-Kotlin deterministic planner (JVM unit-testable without Android Context).
     */
    internal fun composePlan(
        appPkg: String,
        intent: String,
        params: Map<String, String> = emptyMap(),
        lockedSlots: Map<AppSelectorRegistry.SelectorSlot, AppSelectorRegistry.SlotMatcher> = emptyMap(),
        hasVerifiedSkill: Boolean = false
    ): ExecutionPlan {
        val pkg = appPkg.trim()
        val intentNorm = intent.trim().lowercase(Locale.US)
        if (pkg.isEmpty()) {
            return ExecutionPlan("", intentNorm, emptyList(), error = "اسم حزمة التطبيق فارغ.")
        }

        // 1) Verified composite skill takes precedence
        if (hasVerifiedSkill) {
            return ExecutionPlan(
                packageName = pkg,
                intentKey = intentNorm,
                steps = listOf(
                    AtomicStepSpec(
                        atomicId = AtomicId.TAP_SLOT,
                        step = null,
                        resolution = ResolutionMode.VERIFIED_SKILL,
                        params = params
                    )
                )
            )
        }

        val needsQuery = intentNorm in setOf(
            "open_and_search", "open_search_and_open_first", "search_current_app", "search_and_open_first"
        )
        if (needsQuery) {
            val resolved = AppSkillStore.resolveTemplate("{{query}}", params)
            if (resolved.isNullOrBlank()) {
                return ExecutionPlan(pkg, intentNorm, emptyList(), error = "كلمة البحث ({{query}}) مفقودة.")
            }
        }

        val missing = LinkedHashSet<String>()
        fun buildSlotStep(
            atomicId: AtomicId,
            slot: AppSelectorRegistry.SelectorSlot,
            action: AppSkillStore.StepAction,
            inputTemplate: String = "",
            forceConfirm: Boolean = false
        ): AtomicStepSpec {
            val matcher = lockedSlots[slot]?.takeIf { it.hasAnyLocator() }
            val sensitive = forceConfirm || isSensitiveSlot(slot.name)
            val effectiveAction = if (sensitive) AppSkillStore.StepAction.CONFIRM_GATE else action
            return if (matcher != null) {
                AtomicStepSpec(
                    atomicId = atomicId,
                    step = AppSkillStore.SkillStep(
                        action = effectiveAction,
                        viewId = matcher.viewIds.firstOrNull().orEmpty(),
                        text = matcher.texts.firstOrNull().orEmpty(),
                        contentDesc = matcher.contentDescs.firstOrNull().orEmpty(),
                        inputTemplate = inputTemplate,
                        waitMs = 600L,
                        hintAr = slot.name,
                        slotKey = slot.name,
                        boundsPct = matcher.boundsPct
                    ),
                    resolution = ResolutionMode.LOCKED_SLOT,
                    params = params,
                    requiresConfirm = sensitive
                )
            } else {
                missing.add(slot.name)
                AtomicStepSpec(
                    atomicId = atomicId,
                    step = null,
                    resolution = ResolutionMode.HEURISTIC_FALLBACK,
                    params = params,
                    requiresConfirm = sensitive
                )
            }
        }

        val steps = ArrayList<AtomicStepSpec>()
        when (intentNorm) {
            "open_and_search" -> {
                steps.add(AtomicStepSpec(AtomicId.OPEN_APP, null, ResolutionMode.LOCKED_SLOT, params))
                steps.add(buildSlotStep(AtomicId.OPEN_SEARCH, AppSelectorRegistry.SelectorSlot.SEARCH_TRIGGER, AppSkillStore.StepAction.CLICK))
                steps.add(buildSlotStep(AtomicId.TYPE_QUERY, AppSelectorRegistry.SelectorSlot.SEARCH_INPUT, AppSkillStore.StepAction.INPUT_TEXT, "{{query}}"))
                steps.add(buildSlotStep(AtomicId.SUBMIT_SEARCH, AppSelectorRegistry.SelectorSlot.SEARCH_SUBMIT, AppSkillStore.StepAction.SUBMIT_IME))
            }
            "open_search_and_open_first" -> {
                steps.add(AtomicStepSpec(AtomicId.OPEN_APP, null, ResolutionMode.LOCKED_SLOT, params))
                steps.add(buildSlotStep(AtomicId.OPEN_SEARCH, AppSelectorRegistry.SelectorSlot.SEARCH_TRIGGER, AppSkillStore.StepAction.CLICK))
                steps.add(buildSlotStep(AtomicId.TYPE_QUERY, AppSelectorRegistry.SelectorSlot.SEARCH_INPUT, AppSkillStore.StepAction.INPUT_TEXT, "{{query}}"))
                steps.add(buildSlotStep(AtomicId.SUBMIT_SEARCH, AppSelectorRegistry.SelectorSlot.SEARCH_SUBMIT, AppSkillStore.StepAction.SUBMIT_IME))
                steps.add(buildSlotStep(AtomicId.OPEN_FIRST_RESULT, AppSelectorRegistry.SelectorSlot.FIRST_RESULT, AppSkillStore.StepAction.CLICK))
            }
            "search_current_app" -> {
                steps.add(buildSlotStep(AtomicId.OPEN_SEARCH, AppSelectorRegistry.SelectorSlot.SEARCH_TRIGGER, AppSkillStore.StepAction.CLICK))
                steps.add(buildSlotStep(AtomicId.TYPE_QUERY, AppSelectorRegistry.SelectorSlot.SEARCH_INPUT, AppSkillStore.StepAction.INPUT_TEXT, "{{query}}"))
                steps.add(buildSlotStep(AtomicId.SUBMIT_SEARCH, AppSelectorRegistry.SelectorSlot.SEARCH_SUBMIT, AppSkillStore.StepAction.SUBMIT_IME))
            }
            "search_and_open_first" -> {
                steps.add(buildSlotStep(AtomicId.OPEN_SEARCH, AppSelectorRegistry.SelectorSlot.SEARCH_TRIGGER, AppSkillStore.StepAction.CLICK))
                steps.add(buildSlotStep(AtomicId.TYPE_QUERY, AppSelectorRegistry.SelectorSlot.SEARCH_INPUT, AppSkillStore.StepAction.INPUT_TEXT, "{{query}}"))
                steps.add(buildSlotStep(AtomicId.SUBMIT_SEARCH, AppSelectorRegistry.SelectorSlot.SEARCH_SUBMIT, AppSkillStore.StepAction.SUBMIT_IME))
                steps.add(buildSlotStep(AtomicId.OPEN_FIRST_RESULT, AppSelectorRegistry.SelectorSlot.FIRST_RESULT, AppSkillStore.StepAction.CLICK))
            }
            "open_first_result" -> {
                steps.add(buildSlotStep(AtomicId.OPEN_FIRST_RESULT, AppSelectorRegistry.SelectorSlot.FIRST_RESULT, AppSkillStore.StepAction.CLICK))
            }
            "scroll_down" -> steps.add(AtomicStepSpec(AtomicId.SCROLL_DOWN, AppSkillStore.SkillStep(AppSkillStore.StepAction.SCROLL_DOWN), ResolutionMode.LOCKED_SLOT))
            "scroll_up" -> steps.add(AtomicStepSpec(AtomicId.SCROLL_UP, AppSkillStore.SkillStep(AppSkillStore.StepAction.SCROLL_UP), ResolutionMode.LOCKED_SLOT))
            "swipe_left" -> steps.add(AtomicStepSpec(AtomicId.SWIPE_LEFT, AppSkillStore.SkillStep(AppSkillStore.StepAction.SWIPE_LEFT), ResolutionMode.LOCKED_SLOT))
            "swipe_right" -> steps.add(AtomicStepSpec(AtomicId.SWIPE_RIGHT, AppSkillStore.SkillStep(AppSkillStore.StepAction.SWIPE_RIGHT), ResolutionMode.LOCKED_SLOT))
            "tap_slot" -> {
                val slotName = params["slot"].orEmpty().trim().uppercase(Locale.US)
                val slot = runCatching { AppSelectorRegistry.SelectorSlot.valueOf(slotName) }.getOrNull()
                    ?: return ExecutionPlan(pkg, intentNorm, emptyList(), error = "الخانة «$slotName» غير معروفة.")
                steps.add(buildSlotStep(AtomicId.TAP_SLOT, slot, AppSkillStore.StepAction.CLICK, forceConfirm = isSensitiveSlot(slotName)))
            }
            "wa_status_draft", "post_status" -> {
                steps.add(AtomicStepSpec(AtomicId.OPEN_APP, null, ResolutionMode.LOCKED_SLOT, params))
                steps.add(buildSlotStep(AtomicId.OPEN_STATUS, AppSelectorRegistry.SelectorSlot.MY_STATUS, AppSkillStore.StepAction.CLICK))
                steps.add(buildSlotStep(AtomicId.SEND_CONFIRMED, AppSelectorRegistry.SelectorSlot.SEND_BTN, AppSkillStore.StepAction.CONFIRM_GATE, forceConfirm = true))
            }
            else -> return ExecutionPlan(pkg, intentNorm, emptyList(), error = "النية «$intentNorm» غير مدعومة في SkillComposer.")
        }

        return ExecutionPlan(pkg, intentNorm, steps, missing.toList())
    }

    /**
     * Composes and executes an atomic pipeline on-device:
     * 1) Verified AppSkillStore skill -> 2) Locked AppSelectorRegistry slots -> 3) ActionEngine heuristics.
     */
    fun composeAndExecute(
        context: Context,
        packageName: String,
        intent: String,
        params: Map<String, String> = emptyMap(),
        allowConfirmedGate: Boolean = false
    ): Pair<Boolean, String> {
        val verified = AppSkillStore.findVerifiedSkill(context, packageName, intent)
        if (verified != null) {
            val (ok, msg) = ActionEngine.replaySkillSteps(context, packageName, verified.steps, params, allowConfirmedGate)
            if (ok) return true to msg
        }

        val profile = AppSelectorRegistry.getProfile(context, packageName)
        val plan = composePlan(packageName, intent, params, profile.slots, hasVerifiedSkill = false)
        if (!plan.isExecutable) {
            return false to (plan.error ?: "تعذر بناء خطة التنفيذ.")
        }

        val query = params["query"].orEmpty()
        var searchCompletedByHeuristic = false

        for (spec in plan.steps) {
            if (spec.requiresConfirm && !allowConfirmedGate) {
                return false to "⚠️ توقف أمان (CONFIRM_GATE): الخطوة «${spec.atomicId.name}» تتطلب موافقتك اليدوية."
            }
            when (spec.atomicId) {
                AtomicId.OPEN_APP -> {
                    val fg = ActionEngine.getForegroundContext(context).packageName
                    if (fg != packageName) {
                        AppLauncherHelper.launchApp(
                            context,
                            AppLauncherHelper.AppMatch(packageName, profile.appLabel)
                        )
                        Thread.sleep(1_100L)
                    }
                }
                AtomicId.OPEN_SEARCH, AtomicId.TYPE_QUERY, AtomicId.SUBMIT_SEARCH -> {
                    if (searchCompletedByHeuristic) continue
                    val step = spec.step
                    val ranSlot = if (step != null && spec.resolution == ResolutionMode.LOCKED_SLOT) {
                        val (ok, _) = ActionEngine.replaySkillSteps(
                            context,
                            packageName,
                            listOf(step),
                            params,
                            allowConfirmedGate = allowConfirmedGate,
                            autoSubmit = false
                        )
                        ok
                    } else false

                    if (!ranSlot) {
                        val (ok, msg) = ActionEngine.smartSearchAndSubmit(context, query, packageName)
                        if (!ok) return false to msg
                        searchCompletedByHeuristic = true
                    }
                }
                AtomicId.OPEN_FIRST_RESULT -> {
                    Thread.sleep(900L)
                    ActionEngine.waitForScreenSettle(3_500L)
                    val step = spec.step
                    val ranSlot = if (step != null && spec.resolution == ResolutionMode.LOCKED_SLOT) {
                        val (ok, _) = ActionEngine.replaySkillSteps(context, packageName, listOf(step), params, allowConfirmedGate)
                        ok
                    } else false
                    if (!ranSlot) {
                        val (ok, msg) = ActionEngine.clickFirstSearchResult(packageName)
                        if (!ok) return false to msg
                    }
                }
                AtomicId.SCROLL_DOWN -> if (!ActionEngine.scrollCurrentScreen(ActionEngine.ScrollDirection.DOWN, packageName)) return false to "تعذر التمرير للأسفل."
                AtomicId.SCROLL_UP -> if (!ActionEngine.scrollCurrentScreen(ActionEngine.ScrollDirection.UP, packageName)) return false to "تعذر التمرير للأعلى."
                AtomicId.SWIPE_LEFT -> if (!ActionEngine.scrollCurrentScreen(ActionEngine.ScrollDirection.LEFT, packageName)) return false to "تعذر السحب لليسار."
                AtomicId.SWIPE_RIGHT -> if (!ActionEngine.scrollCurrentScreen(ActionEngine.ScrollDirection.RIGHT, packageName)) return false to "تعذر السحب لليمين."
                AtomicId.TAP_SLOT, AtomicId.OPEN_STATUS, AtomicId.ATTACH_MEDIA, AtomicId.SEND_CONFIRMED -> {
                    val step = spec.step ?: return false to "لم يتم تثبيت معرّف «${spec.atomicId.name}» لهذا التطبيق بعد."
                    val (ok, msg) = ActionEngine.replaySkillSteps(context, packageName, listOf(step), params, allowConfirmedGate)
                    if (!ok) return false to msg
                }
            }
        }
        return true to if (query.isNotBlank()) "تم تنفيذ البحث عن «$query» بنجاح ✅" else "تم تنفيذ الخطة بنجاح ✅"
    }
}
