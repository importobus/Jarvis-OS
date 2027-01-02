package com.jarvis.os

import android.content.Context

/** Only local tool enum identifiers are stored; aliases never contain executable commands. */
internal object HubPreferences {
    private fun prefs(c:Context)=c.getSharedPreferences("v3_hub_prefs",Context.MODE_PRIVATE)
    fun focus(c:Context)=prefs(c).getInt("focus",-1).takeIf{it in HubCatalog.groups.indices}
    fun focus(c:Context,group:Int?){prefs(c).edit().putInt("focus",group?.takeIf{it in HubCatalog.groups.indices}?:-1).apply()}
    fun compact(c:Context)=prefs(c).getBoolean("compact",false)
    fun compact(c:Context,on:Boolean){prefs(c).edit().putBoolean("compact",on).apply()}
    fun aliases(c:Context):Map<String,LocalTool> = prefs(c).all.entries.mapNotNull{(k,v)->
        if(!k.startsWith("alias:") || v !is String)null else runCatching{k.removePrefix("alias:") to LocalTool.valueOf(v)}.getOrNull()
    }.toMap()
    @Synchronized fun add(c:Context,name:String,tool:LocalTool):Boolean{
        val key=AliasPolicy.key(name)?:return false
        val existing=aliases(c)
        if(key in existing || existing.size>=30)return false
        prefs(c).edit().putString("alias:$key",tool.name).apply();return true
    }
    @Synchronized fun remove(c:Context,name:String):Boolean{
        val key=AliasPolicy.key(name)?:return false
        if(key !in aliases(c))return false
        prefs(c).edit().remove("alias:$key").apply();return true
    }
}
