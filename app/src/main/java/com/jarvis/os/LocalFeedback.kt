package com.jarvis.os

import android.content.Context

/** Explicit per-run ratings, no text, model prompts or identifiers of external apps retained. */
internal object LocalFeedback {
    private fun prefs(c:Context)=c.getSharedPreferences("v3_feedback",Context.MODE_PRIVATE)
    fun enabled(c:Context)=prefs(c).getBoolean("enabled",false)
    @Synchronized fun enable(c:Context,on:Boolean){
        val e=prefs(c).edit()
        if(!on)e.clear()
        e.putBoolean("enabled",on).apply()
    }
    @Synchronized fun reset(c:Context){
        val on=enabled(c)
        prefs(c).edit().clear().putBoolean("enabled",on).apply()
    }
    @Synchronized fun rate(c:Context,id:String,useful:Boolean):Boolean{
        val p=prefs(c)
        if(!enabled(c)||p.getStringSet("rated",emptySet()).orEmpty().contains(id))return false
        val history=UnifiedTaskRuntime.history(c)
        val run=history.find{it.id==id && it.state==LocalRunState.COMPLETED}?:return false
        val seen=p.getStringSet("rated",emptySet()).orEmpty().toMutableSet()
        // Match retention to history; keep ids needed to reject duplicate ratings.
        val live=history.map{it.id}.toSet()
        seen.retainAll(live);seen.add(id)
        val k=run.tool.name+(if(useful)"_yes" else "_no")
        return p.edit().putStringSet("rated",seen).putInt(k,(p.getInt(k,0).coerceIn(0,10000)+1).coerceAtMost(10000)).commit()
    }
    fun suggestion(c:Context):LocalTool?{
        if(!enabled(c))return null
        val p=prefs(c)
        return LearningPolicy.recommend(LocalTool.entries.associateWith{ToolRating(p.getInt(it.name+"_yes",0),p.getInt(it.name+"_no",0))})
    }
}
