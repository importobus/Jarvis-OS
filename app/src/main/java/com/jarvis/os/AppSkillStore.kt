package com.jarvis.os

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Modular Per-App JSON Skill Store for JARVIS OS (v2.2.5).
 * Stores one lightweight JSON file per app under filesDir/app_skills/<packageName>.json.
 * Enforces strict DRAFT -> DRY_RUN -> VERIFIED lifecycle so no imported or newly recorded
 * skill can execute automatically without passing a live guided Dry-Run & user confirmation.
 */
object AppSkillStore {

    private const val DIR_NAME = "app_skills"
    private const val MAX_JSON_BYTES = 128 * 1024
    private const val MAX_STEPS_PER_SKILL = 40

    enum class SkillState { DRAFT, DRY_RUN, VERIFIED }

    enum class StepAction { CLICK, INPUT_TEXT, SCROLL_DOWN, SCROLL_UP, SWIPE_LEFT, SWIPE_RIGHT, SUBMIT_IME, TAP_SLOT, WAIT, CONFIRM_GATE }

    data class SkillStep(
        val action: StepAction,
        val viewId: String = "",
        val text: String = "",
        val contentDesc: String = "",
        val inputTemplate: String = "",
        val waitMs: Long = 500L,
        val hintAr: String = "",
        val slotKey: String = "",
        val boundsPct: List<Int> = emptyList()
    )

    data class AppSkill(
        val id: String,
        val packageName: String,
        val appLabel: String,
        val intentKey: String,
        val displayNameAr: String,
        val state: SkillState = SkillState.DRAFT,
        val version: Int = 1,
        val steps: List<SkillStep> = emptyList(),
        val updatedAtMs: Long = System.currentTimeMillis()
    )

    internal fun safePackageFilename(packageName: String): String {
        val cleaned = packageName.trim().lowercase(Locale.US).replace(Regex("[^a-z0-9._-]"), "_")
        return if (cleaned.isEmpty()) "unknown_app" else cleaned
    }

    internal fun parseStepAction(raw: String): StepAction? {
        return when (raw.trim().uppercase(Locale.US)) {
            "CLICK" -> StepAction.CLICK
            "INPUT_TEXT" -> StepAction.INPUT_TEXT
            "SCROLL_DOWN" -> StepAction.SCROLL_DOWN
            "SCROLL_UP" -> StepAction.SCROLL_UP
            "SWIPE_LEFT" -> StepAction.SWIPE_LEFT
            "SWIPE_RIGHT" -> StepAction.SWIPE_RIGHT
            "SUBMIT_IME" -> StepAction.SUBMIT_IME
            "TAP_SLOT" -> StepAction.TAP_SLOT
            "WAIT" -> StepAction.WAIT
            "CONFIRM_GATE" -> StepAction.CONFIRM_GATE
            else -> null
        }
    }

    internal fun parseSkillState(raw: String): SkillState {
        return when (raw.trim().uppercase(Locale.US)) {
            "DRY_RUN" -> SkillState.DRY_RUN
            "VERIFIED" -> SkillState.VERIFIED
            else -> SkillState.DRAFT
        }
    }

    /**
     * Single-pass template placeholder substitution (e.g. {{query}}, {{group}}, {{caption}}).
     * Never re-substitutes values injected by earlier placeholders and fails closed (returns null)
     * if any {{placeholder}} in the template is missing or blank in params.
     */
    internal fun resolveTemplate(template: String, params: Map<String, String>): String? {
        if (template.isEmpty()) return ""
        val rx = Regex("\\{\\{\\s*([a-zA-Z0-9_]+)\\s*\\}\\}")
        val sb = StringBuilder(template.length + 16)
        var lastIdx = 0
        for (m in rx.findAll(template)) {
            sb.append(template, lastIdx, m.range.first)
            val key = m.groupValues[1]
            val value = params[key]?.trim()
            if (value.isNullOrEmpty()) return null
            sb.append(value)
            lastIdx = m.range.last + 1
        }
        sb.append(template, lastIdx, template.length)
        return sb.toString()
    }

    /**
     * Checks whether a step touches a sensitive/irreversible label (pay, buy, send, delete, broadcast)
     * and therefore MUST be gated by CONFIRM_GATE rather than auto-clicked.
     */
    internal fun requiresConfirmGate(step: SkillStep): Boolean {
        if (step.action == StepAction.CONFIRM_GATE) return true
        if (step.slotKey.isNotBlank() && SkillComposer.isSensitiveSlot(step.slotKey)) return true
        val combined = "${step.text} ${step.contentDesc} ${step.hintAr}".trim()
        if (combined.isEmpty()) return false
        return SkydiveEngine.isDangerousLabel(combined) || WaSelectorConfig.isBlockedSafetyText(combined)
    }

    /**
     * Pure-Kotlin serialization of an AppSkill to JSONObject.
     */
    internal fun skillToJson(skill: AppSkill, forceState: SkillState? = null): JSONObject {
        val stepsArr = JSONArray()
        for (st in skill.steps.take(MAX_STEPS_PER_SKILL)) {
            val effectiveAction = if (st.action == StepAction.CLICK && requiresConfirmGate(st)) {
                StepAction.CONFIRM_GATE
            } else {
                st.action
            }
            val stepObj = JSONObject()
                .put("action", effectiveAction.name)
                .put("viewId", st.viewId)
                .put("text", st.text)
                .put("contentDesc", st.contentDesc)
                .put("inputTemplate", st.inputTemplate)
                .put("waitMs", st.waitMs.coerceIn(100L, 15_000L))
                .put("hintAr", st.hintAr)
            if (st.slotKey.isNotBlank()) stepObj.put("slotKey", st.slotKey)
            if (st.boundsPct.size == 4) stepObj.put("boundsPct", JSONArray(st.boundsPct))
            stepsArr.put(stepObj)
        }
        return JSONObject()
            .put("id", skill.id)
            .put("packageName", skill.packageName)
            .put("appLabel", skill.appLabel)
            .put("intentKey", skill.intentKey)
            .put("displayNameAr", skill.displayNameAr)
            .put("state", (forceState ?: skill.state).name)
            .put("version", skill.version)
            .put("updatedAtMs", skill.updatedAtMs)
            .put("steps", stepsArr)
    }

    /**
     * Pure-Kotlin strict parser. Returns null on malformed JSON, missing required fields, or empty steps.
     * When forceDraft=true (used for all external imports), state is ALWAYS forced to SkillState.DRAFT.
     */
    internal fun parseSkillFromJson(rawJson: String, forceDraft: Boolean = false): AppSkill? {
        if (rawJson.isBlank() || rawJson.length > MAX_JSON_BYTES) return null
        return try {
            val obj = JSONObject(rawJson)
            parseSkillObject(obj, forceDraft)
        } catch (_: Throwable) {
            null
        }
    }

    internal fun parseSkillObject(obj: JSONObject, forceDraft: Boolean = false): AppSkill? {
        val pkg = obj.optString("packageName", "").trim()
        val intentKey = obj.optString("intentKey", "").trim().lowercase(Locale.US)
        if (pkg.isEmpty() || intentKey.isEmpty()) return null
        val id = obj.optString("id", "").trim().ifEmpty { "${safePackageFilename(pkg)}_$intentKey" }
        val appLabel = obj.optString("appLabel", "").trim().ifEmpty { pkg.substringAfterLast('.') }
        val displayNameAr = obj.optString("displayNameAr", "").trim().ifEmpty { "$appLabel ($intentKey)" }
        val rawSteps = obj.optJSONArray("steps") ?: return null
        if (rawSteps.length() == 0 || rawSteps.length() > MAX_STEPS_PER_SKILL) return null

        val steps = ArrayList<SkillStep>(rawSteps.length())
        for (i in 0 until rawSteps.length()) {
            val so = rawSteps.optJSONObject(i) ?: return null
            val act = parseStepAction(so.optString("action", "")) ?: return null
            val bpArr = so.optJSONArray("boundsPct")
            val bpList = if (bpArr != null && bpArr.length() == 4) {
                (0 until 4).map { bpArr.optInt(it, 0).coerceIn(0, 100) }
            } else emptyList()
            val step = SkillStep(
                action = act,
                viewId = so.optString("viewId", "").trim(),
                text = so.optString("text", "").trim(),
                contentDesc = so.optString("contentDesc", "").trim(),
                inputTemplate = so.optString("inputTemplate", ""),
                waitMs = so.optLong("waitMs", 500L).coerceIn(100L, 15_000L),
                hintAr = so.optString("hintAr", "").trim(),
                slotKey = so.optString("slotKey", "").trim(),
                boundsPct = bpList
            )
            val safeStep = if (step.action == StepAction.CLICK && requiresConfirmGate(step)) {
                step.copy(action = StepAction.CONFIRM_GATE)
            } else {
                step
            }
            steps.add(safeStep)
        }

        val parsedState = if (forceDraft) SkillState.DRAFT else parseSkillState(obj.optString("state", "DRAFT"))
        return AppSkill(
            id = id,
            packageName = pkg,
            appLabel = appLabel,
            intentKey = intentKey,
            displayNameAr = displayNameAr,
            state = parsedState,
            version = obj.optInt("version", 1).coerceAtLeast(1),
            steps = steps,
            updatedAtMs = obj.optLong("updatedAtMs", System.currentTimeMillis())
        )
    }

    /**
     * Pure-Kotlin state machine transition validator:
     * Only DRY_RUN skills may be promoted to VERIFIED. DRAFT cannot jump straight to VERIFIED.
     */
    internal fun canPromoteToVerified(currentState: SkillState): Boolean {
        return currentState == SkillState.DRY_RUN || currentState == SkillState.VERIFIED
    }

    // ─── File-backed storage (filesDir/app_skills/<packageName>.json) ───

    private fun skillsDir(context: Context): File {
        val dir = File(context.applicationContext.filesDir, DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun packageFile(context: Context, packageName: String): File {
        return File(skillsDir(context), "${safePackageFilename(packageName)}.json")
    }

    @Synchronized
    private fun loadPackageSkillsInternal(context: Context, packageName: String): MutableList<AppSkill> {
        val file = packageFile(context, packageName)
        if (!file.exists() || !file.isFile) return mutableListOf()
        return try {
            val raw = file.readText(Charsets.UTF_8)
            val root = JSONObject(raw)
            val arr = root.optJSONArray("skills") ?: return mutableListOf()
            val out = mutableListOf<AppSkill>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                parseSkillObject(obj, forceDraft = false)?.let { out.add(it) }
            }
            out
        } catch (_: Throwable) {
            mutableListOf()
        }
    }

    @Synchronized
    private fun writePackageSkillsAtomic(context: Context, packageName: String, skills: List<AppSkill>): Boolean {
        val target = packageFile(context, packageName)
        val tmp = File(target.parentFile, "${target.name}.tmp")
        return try {
            val arr = JSONArray()
            for (sk in skills) {
                arr.put(skillToJson(sk))
            }
            val root = JSONObject()
                .put("schemaVersion", 1)
                .put("packageName", packageName)
                .put("skills", arr)
            tmp.writeText(root.toString(2), Charsets.UTF_8)
            if (target.exists()) target.delete()
            tmp.renameTo(target)
        } catch (_: Throwable) {
            try { tmp.delete() } catch (_: Throwable) {}
            false
        }
    }

    @Synchronized
    fun saveSkill(context: Context, skill: AppSkill): Boolean {
        val list = loadPackageSkillsInternal(context, skill.packageName)
        val idx = list.indexOfFirst { it.id == skill.id }
        val updated = skill.copy(updatedAtMs = System.currentTimeMillis())
        if (idx >= 0) list[idx] = updated else list.add(updated)
        return writePackageSkillsAtomic(context, skill.packageName, list)
    }

    /**
     * Imports a user-provided JSON skill file. ALWAYS forces state = DRAFT so the user must
     * run a live guided Dry-Run ("تجربة هذا الملف") and tap Confirm before it becomes VERIFIED.
     */
    @Synchronized
    fun importSkillJson(context: Context, rawJson: String): AppSkill? {
        val parsed = parseSkillFromJson(rawJson, forceDraft = true) ?: return null
        return if (saveSkill(context, parsed)) parsed else null
    }

    @Synchronized
    fun exportSkillJson(context: Context, packageName: String, skillId: String): String? {
        val skill = loadPackageSkillsInternal(context, packageName).firstOrNull { it.id == skillId } ?: return null
        return skillToJson(skill, forceState = SkillState.DRAFT).toString(2)
    }

    @Synchronized
    fun markDryRun(context: Context, packageName: String, skillId: String): AppSkill? {
        val list = loadPackageSkillsInternal(context, packageName)
        val idx = list.indexOfFirst { it.id == skillId }
        if (idx < 0) return null
        val updated = list[idx].copy(state = SkillState.DRY_RUN, updatedAtMs = System.currentTimeMillis())
        list[idx] = updated
        return if (writePackageSkillsAtomic(context, packageName, list)) updated else null
    }

    @Synchronized
    fun promoteToVerified(context: Context, packageName: String, skillId: String): AppSkill? {
        val list = loadPackageSkillsInternal(context, packageName)
        val idx = list.indexOfFirst { it.id == skillId }
        if (idx < 0) return null
        val cur = list[idx]
        if (!canPromoteToVerified(cur.state)) return null
        val updated = cur.copy(state = SkillState.VERIFIED, updatedAtMs = System.currentTimeMillis())
        list[idx] = updated
        if (!writePackageSkillsAtomic(context, packageName, list)) return null
        try {
            JarvisDb.getInstance(context).logAudit(
                "USER", "PROMOTE_APP_SKILL", "${updated.packageName}:${updated.intentKey}",
                "LOCAL", "EXECUTE", "steps=${updated.steps.size}"
            )
        } catch (_: Throwable) {
        }
        // If this is a verified WhatsApp skill, also sync its safe selectors into WaSelectorConfig
        if (updated.packageName == "com.whatsapp.w4b" || updated.packageName == "com.whatsapp") {
            WaSelectorConfig.applyVerifiedSkillJson(context, "PRIMARY", skillToJson(updated).toString())
        }
        return updated
    }

    @Synchronized
    fun findVerifiedSkill(context: Context, packageName: String, intentKey: String): AppSkill? {
        if (packageName.isBlank() || intentKey.isBlank()) return null
        val targetIntent = intentKey.trim().lowercase(Locale.US)
        return loadPackageSkillsInternal(context, packageName)
            .filter { it.state == SkillState.VERIFIED && it.intentKey.lowercase(Locale.US) == targetIntent }
            .maxByOrNull { it.updatedAtMs }
    }

    @Synchronized
    fun findLatestSkillByIdOrName(context: Context, query: String): AppSkill? {
        val q = query.trim().lowercase(Locale.US)
        val all = listAllSkills(context)
        if (q.isEmpty()) return all.maxByOrNull { it.updatedAtMs }
        return all.firstOrNull {
            it.id.lowercase(Locale.US) == q ||
                it.packageName.lowercase(Locale.US) == q ||
                it.displayNameAr.lowercase(Locale.US).contains(q) ||
                it.appLabel.lowercase(Locale.US).contains(q)
        }
    }

    @Synchronized
    fun listAllSkills(context: Context): List<AppSkill> {
        val dir = skillsDir(context)
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return emptyList()
        val out = mutableListOf<AppSkill>()
        for (f in files) {
            try {
                val root = JSONObject(f.readText(Charsets.UTF_8))
                val arr = root.optJSONArray("skills") ?: continue
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    parseSkillObject(obj, forceDraft = false)?.let { out.add(it) }
                }
            } catch (_: Throwable) {
            }
        }
        return out.sortedByDescending { it.updatedAtMs }
    }

    @Synchronized
    fun deleteSkill(context: Context, packageName: String, skillId: String): Boolean {
        val list = loadPackageSkillsInternal(context, packageName)
        val removed = list.removeAll { it.id == skillId }
        if (!removed) return false
        return writePackageSkillsAtomic(context, packageName, list)
    }
}
