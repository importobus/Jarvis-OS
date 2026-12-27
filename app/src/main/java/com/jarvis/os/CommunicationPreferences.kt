package com.jarvis.os

import android.content.Context
import java.security.MessageDigest

/** Explicit presentation-only policies. A scoped display name is not a verified account identity. */
object CommunicationPreferences {
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("communication_preferences_v1", Context.MODE_PRIVATE)
    private fun hash(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
    private fun key(pkg: String, account: String, sender: String) = hash(listOf(pkg, account, sender.trim()).joinToString("\u0000"))
    fun relationship(c: Context, pkg: String, account: String, sender: String): CommunicationIntelligence.Relationship =
        runCatching { CommunicationIntelligence.Relationship.valueOf(prefs(c).getString("rel."+key(pkg,account,sender), "DEFAULT")!!) }
            .getOrDefault(CommunicationIntelligence.Relationship.DEFAULT)
    fun setRelationship(c: Context, pkg: String, account: String, sender: String, value: CommunicationIntelligence.Relationship) {
        val k = "rel."+key(pkg,account,sender)
        if(value == CommunicationIntelligence.Relationship.DEFAULT) prefs(c).edit().remove(k).apply()
        else prefs(c).edit().putString(k,value.name).apply()
    }
    private fun correctionKey(pkg: String, account: String, sender: String, text: String) =
        "fix."+hash(key(pkg,account,sender)+"\u0000"+text)
    fun correct(c: Context, pkg: String, account: String, sender: String, text: String, kind: CommunicationIntelligence.Kind?) {
        val p = prefs(c); val k = correctionKey(pkg,account,sender,text)
        val edit = p.edit()
        if (kind == null) edit.remove(k) else {
            // Bound local correction storage. Never retain message bodies in this preference store.
            val keys = p.all.keys.filter { it.startsWith("fix.") }
            if (keys.size >= 1000 && k !in keys) edit.remove(keys.first())
            edit.putString(k,kind.name)
        }
        edit.apply()
    }
    fun assess(c: Context, pkg: String, account: String, sender: String, text: String, group: Boolean = false): CommunicationIntelligence.Decision {
        val corrected = runCatching { prefs(c).getString(correctionKey(pkg,account,sender,text),null)
            ?.let(CommunicationIntelligence.Kind::valueOf) }.getOrNull()
        val rel = if(group) CommunicationIntelligence.Relationship.DEFAULT else relationship(c,pkg,account,sender)
        return CommunicationIntelligence.assess(text,group,rel,corrected)
    }
    fun genericEnabled(c: Context) = prefs(c).getBoolean("generic_enabled",false)
    fun setGenericEnabled(c: Context, value: Boolean) { prefs(c).edit().putBoolean("generic_enabled",value).apply() }
}
