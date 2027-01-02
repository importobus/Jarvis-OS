package com.jarvis.os

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.SubscriptionManager
import androidx.core.content.ContextCompat

data class SimSlotInfo(
    val slotNumber: Int,
    val subId: Int,
    val label: String,
    val handle: PhoneAccountHandle
)

object DualSimCallManager {

    fun hasCallPermissions(context: Context): Boolean {
        val callOk = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        val stateOk = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        return callOk && stateOk
    }

    fun hasSimReadPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    fun getAvailableSims(context: Context): List<SimSlotInfo> {
        if (!hasSimReadPermission(context)) {
            return emptyList()
        }
        return try {
            val tm = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager ?: return emptyList()
            val handles = tm.callCapablePhoneAccounts
            val subs = try {
                val sm = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
                sm?.activeSubscriptionInfoList.orEmpty().sortedBy { it.simSlotIndex }
            } catch (t: Throwable) {
                JarvisDb.getInstance(context).logCrash("DualSimSubs", "${t.javaClass.simpleName}: ${t.message}")
                emptyList()
            }

            val usedSubIds = HashSet<Int>()
            val usedSlots = HashSet<Int>()
            val mapped = handles.mapIndexed { index, handle ->
                val acct = try { tm.getPhoneAccount(handle) } catch (_: Throwable) { null }
                val acctLabel = acct?.label?.toString()?.trim().orEmpty()
                val handleId = handle.id.orEmpty()

                val matchedSub = subs.firstOrNull { sub ->
                    sub.subscriptionId !in usedSubIds && (
                        handleId == sub.subscriptionId.toString() ||
                            (sub.iccId.orEmpty().isNotEmpty() && handleId.contains(sub.iccId.orEmpty(), ignoreCase = true))
                        )
                } ?: subs.firstOrNull { sub ->
                    sub.subscriptionId !in usedSubIds && (
                        handleId == sub.simSlotIndex.toString() ||
                            (subs.size == handles.size && subs.indexOf(sub) == index)
                        )
                } ?: subs.firstOrNull { it.subscriptionId !in usedSubIds }

                if (matchedSub != null) usedSubIds.add(matchedSub.subscriptionId)

                var slotNumber = if (matchedSub != null && matchedSub.simSlotIndex >= 0) {
                    matchedSub.simSlotIndex + 1
                } else {
                    index + 1
                }
                if (slotNumber in usedSlots) {
                    slotNumber = (1..4).firstOrNull { it !in usedSlots } ?: (index + 1)
                }
                usedSlots.add(slotNumber)

                val subId = matchedSub?.subscriptionId ?: handleId.toIntOrNull() ?: -1
                val carrierLabel = matchedSub?.displayName?.toString()?.trim()?.ifEmpty {
                    matchedSub.carrierName?.toString()?.trim().orEmpty()
                }.orEmpty().ifEmpty {
                    acctLabel.ifEmpty { "SIM $slotNumber" }
                }
                SimSlotInfo(slotNumber, subId, carrierLabel, handle)
            }
            mapped.sortedBy { it.slotNumber }
        } catch (t: Throwable) {
            JarvisDb.getInstance(context).logCrash("DualSimGet", "${t.javaClass.simpleName}: ${t.message}")
            emptyList()
        }
    }

    fun describeDetectedSims(context: Context): String {
        if (!hasSimReadPermission(context)) return "لا يوجد إذن قراءة الشرائح (READ_PHONE_STATE)."
        val sims = getAvailableSims(context)
        if (sims.isEmpty()) return "لم تُكتشف شرائح قابلة للاتصال."
        return sims.joinToString("\n") { s ->
            "• شريحة ${s.slotNumber}: ${s.label} (subId=${s.subId}, id=${s.handle.id.take(12)})"
        }
    }

    private fun matchCarrier(sim: SimSlotInfo, carrierHint: String): Boolean {
        val labelNorm = PhoneContactsHelper.normalizeForCmd(sim.label)
        val hintNorm = PhoneContactsHelper.normalizeForCmd(carrierHint)
        if (hintNorm.isEmpty()) return false
        if (labelNorm.contains(hintNorm)) return true
        return when {
            hintNorm.contains("يمن موبايل") || hintNorm.contains("موبايل") ->
                labelNorm.contains("yemen") || labelNorm.contains("mobile") || labelNorm.contains("ym") || labelNorm.contains("يمنموبايل") || labelNorm.contains("yemenmobile")
            hintNorm.contains("سبافون") || hintNorm.contains("سبا") ->
                labelNorm.contains("sabafon") || labelNorm.contains("saba") || labelNorm.contains("spafon")
            hintNorm == "you" || hintNorm == "يو" || hintNorm.contains("mtn") ->
                labelNorm.contains("you") || labelNorm.contains("mtn")
            hintNorm == "واي" || hintNorm == "y" ->
                labelNorm == "y" || labelNorm.contains("y telecom")
            else -> false
        }
    }

    @SuppressLint("MissingPermission")
    fun placeCall(
        context: Context,
        rawPhone: String,
        simSlot: Int? = null,
        carrierHint: String? = null
    ): String {
        val cleanPhone = PhoneContactsHelper.toAsciiDigits(rawPhone.trim()).filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
        if (cleanPhone.length < 4 || cleanPhone.none { it.isDigit() }) {
            return "رقم الهاتف غير صالح: «$rawPhone»."
        }

        val canDirectCall = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        val telUri = Uri.fromParts("tel", cleanPhone, null)
        val action = if (canDirectCall) Intent.ACTION_CALL else Intent.ACTION_DIAL
        val intent = Intent(action, telUri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        var usedLabel = "الافتراضية"
        val sims = getAvailableSims(context)
        if (!carrierHint.isNullOrBlank() && simSlot == null) {
            val carrierMatches = sims.filter { matchCarrier(it, carrierHint) }
            if (carrierMatches.size > 1) {
                val opts = carrierMatches.joinToString(" • ") { "شريحة ${it.slotNumber} (${it.label})" }
                return "كلتا الشريحتين تطابقان «$carrierHint» ($opts) — حدّد «من الشريحة 1» أو «من الشريحة 2»."
            }
        }
        val chosen = when {
            simSlot != null && simSlot >= 1 -> sims.firstOrNull { it.slotNumber == simSlot }
                ?: sims.getOrNull(simSlot - 1)
            !carrierHint.isNullOrBlank() -> sims.firstOrNull { matchCarrier(it, carrierHint) }
            else -> null
        }
        if (chosen != null) {
            val slotIndex = (chosen.slotNumber - 1).coerceAtLeast(0)
            intent.putExtra(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, chosen.handle)
            intent.putExtra("com.android.phone.extra.slot", slotIndex)
            intent.putExtra("simSlot", slotIndex)
            intent.putExtra("slot_id", slotIndex)
            if (chosen.subId >= 0) {
                intent.putExtra("subscription", chosen.subId)
                intent.putExtra("android.telephony.extra.SUBSCRIPTION_INDEX", chosen.subId)
            }
            usedLabel = "شريحة ${chosen.slotNumber} (${chosen.label})"
        } else if (simSlot != null && simSlot >= 1) {
            usedLabel = "الافتراضية (لم تُطابق شريحة $simSlot — المتاح: ${sims.size})"
        }

        return try {
            var placedViaTelecom = false
            if (canDirectCall && chosen != null) {
                try {
                    val tm = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
                    if (tm != null) {
                        val extras = Bundle().apply {
                            putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, chosen.handle)
                        }
                        tm.placeCall(telUri, extras)
                        placedViaTelecom = true
                    }
                } catch (_: Throwable) {
                    placedViaTelecom = false
                }
            }
            if (!placedViaTelecom) {
                context.startActivity(intent)
            }
            JarvisDb.getInstance(context).logAudit(
                "USER",
                if (canDirectCall) "DUAL_SIM_CALL" else "DIAL_FALLBACK",
                cleanPhone,
                "EXTERNAL",
                "EXECUTE",
                usedLabel
            )
            if (canDirectCall) {
                "جاري الاتصال بـ $cleanPhone عبر $usedLabel ✅"
            } else {
                "تم فتح شاشة الاتصال للرقم $cleanPhone (امنح إذن الهاتف للاتصال المباشر بالشريحة)."
            }
        } catch (t: Throwable) {
            JarvisDb.getInstance(context).logCrash("DualSimCall", "${t.javaClass.simpleName}: ${t.message}")
            "تعذّر بدء الاتصال: ${t.message}"
        }
    }
}
