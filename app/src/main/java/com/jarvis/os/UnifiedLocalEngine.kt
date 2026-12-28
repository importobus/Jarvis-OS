package com.jarvis.os

import java.net.URI
import java.util.UUID

/** Deliberately limited tool catalog. Model output cannot invoke this engine. */
internal enum class LocalTool(val titleAr:String, val titleEn:String, val writes:Boolean=false) {
    SEARCH("استرجاع قرارات","Recall decisions"),
    SAVE("حفظ قرار","Save decision",true),
    COMPARE("مقارنة مرجعين","Compare references"),
    SKILLS("المهارات المحلية","Local skills"),
    QWEN("سؤال للنموذج المحلي","Ask local model"),
    EXTRACT_LINKS("استخراج روابط آمنة","Extract HTTPS links"),
    INSPECT_TEXT("فحص النص","Inspect text"),
    SELECT_EXACT("تحديد نص حرفي","Select exact text");
    fun label(ar:Boolean)=if(ar) titleAr else titleEn
}
internal enum class LocalRunState { CREATED, WAITING_APPROVAL, EXECUTING, COMPLETED, FAILED, CANCELLED, INTERRUPTED }
internal data class LocalRun(val id:String,val tool:LocalTool,val state:LocalRunState,val started:Long,val finished:Long=0L)
internal data class LocalResult(val ok:Boolean,val text:String)
internal class LocalRunMachine(private val now:()->Long=System::currentTimeMillis) {
    private var run:LocalRun?=null
    @Synchronized fun current()=run
    @Synchronized fun create(tool:LocalTool):LocalRun? {
        if(run?.state in setOf(LocalRunState.CREATED,LocalRunState.WAITING_APPROVAL,LocalRunState.EXECUTING)) return null
        return LocalRun(UUID.randomUUID().toString(),tool,if(tool.writes) LocalRunState.WAITING_APPROVAL else LocalRunState.CREATED,now()).also{run=it}
    }
    @Synchronized fun start(id:String,approved:Boolean):Boolean {
        val r=run?:return false
        if(r.id!=id || (r.state!=LocalRunState.CREATED && r.state!=LocalRunState.WAITING_APPROVAL))return false
        if(r.tool.writes && !approved)return false
        run=r.copy(state=LocalRunState.EXECUTING);return true
    }
    @Synchronized fun finish(id:String,ok:Boolean):LocalRun? {
        val r=run?:return null
        if(r.id!=id || r.state!=LocalRunState.EXECUTING)return null
        return r.copy(state=if(ok)LocalRunState.COMPLETED else LocalRunState.FAILED,finished=now()).also{run=it}
    }
    /** A committed or running write cannot be undone by cancelling a display. */
    @Synchronized fun cancel(id:String):LocalRun? {
        val r=run?:return null
        if(r.id!=id || r.state !in setOf(LocalRunState.CREATED,LocalRunState.WAITING_APPROVAL,LocalRunState.EXECUTING))return null
        if(r.tool.writes && r.state==LocalRunState.EXECUTING)return null
        return r.copy(state=LocalRunState.CANCELLED,finished=now()).also{run=it}
    }
}
internal object LocalToolPolicy {
    fun valid(tool:LocalTool,a:String,b:String=""):Boolean {
        if(a.length>8000 || b.length>8000) return false
        return when(tool) {
            LocalTool.SEARCH -> a.trim().length>=2
            LocalTool.COMPARE,LocalTool.SELECT_EXACT -> a.isNotBlank() && b.isNotBlank()
            LocalTool.SKILLS -> true
            LocalTool.SAVE,LocalTool.QWEN,LocalTool.EXTRACT_LINKS,LocalTool.INSPECT_TEXT -> a.isNotBlank()
        }
    }
    fun comparison(a:String,b:String):String=WorkspacePolicy.compare(a,b).mapIndexed{i,lines ->
        listOf("Shared / مشترك","A only / أ فقط","B only / ب فقط")[i]+" ("+lines.size+")\n"+lines.joinToString("\n").ifEmpty{"—"}
    }.joinToString("\n\n")
}
internal object ResearchUrlPolicy {
    fun parse(raw:String):String? {
        val s=raw.trim()
        if(s.length !in 1..2048 || s.any{it.isWhitespace() || it.isISOControl()} || '\\' in s)return null
        val uri=runCatching{URI(s)}.getOrNull()?:return null
        if(!uri.scheme.equals("https",true) || uri.host.isNullOrBlank() || uri.rawUserInfo!=null)return null
        return uri.toASCIIString()
    }
}

/** Exact, unique UTF-16 range. Never guess when duplicate text appears. */
internal object SelectionPolicy {
    fun range(body:String,needle:String):Pair<Int,Int>? {
        if(needle.isEmpty() || body.length>100_000 || needle.length>8000)return null
        val start=body.indexOf(needle)
        if(start<0 || body.indexOf(needle,start+1)>=0)return null
        val end=start+needle.length
        fun boundary(i:Int)=i==0 || i==body.length || !(Character.isHighSurrogate(body[i-1]) && Character.isLowSurrogate(body[i]))
        return if(boundary(start)&&boundary(end))start to end else null
    }
}
internal data class ToolRating(val useful:Int=0,val notUseful:Int=0)
internal object LearningPolicy {
    // Wilson lower bound: a small perfect sample must not dominate mature evidence.
    fun confidence(r:ToolRating):Double {
        val yes=r.useful.coerceIn(0,10000).toDouble()
        val no=r.notUseful.coerceIn(0,10000).toDouble()
        val n=yes+no
        if(n==0.0)return 0.0
        val p=yes/n; val z=1.96; val z2=z*z
        return (p+z2/(2*n)-z*kotlin.math.sqrt((p*(1-p)+z2/(4*n))/n))/(1+z2/n)
    }
    fun recommend(scores:Map<LocalTool,ToolRating>):LocalTool?=scores.entries
        .filter{it.value.useful>=2 && it.value.useful>it.value.notUseful}
        .sortedWith(compareByDescending<Map.Entry<LocalTool,ToolRating>>{confidence(it.value)}.thenBy{it.key.ordinal})
        .firstOrNull()?.key
}

internal data class RecallCandidate(val id:Long,val text:String,val tag:String,val time:Long)
internal object RecallPolicy {
    private fun normalize(s:String)=jarvis.core.TextNorm.key(s)
    fun terms(q:String)=normalize(q.take(512)).split(' ').filter{it.length>=2 || it.singleOrNull()?.isDigit()==true}.distinct().take(8)
    fun rank(query:String,items:List<RecallCandidate>,limit:Int=15):List<RecallCandidate>{
        val tokens=terms(query)
        if(tokens.isEmpty() || limit<=0)return emptyList()
        val phrase=normalize(query.take(512))
        return items.distinctBy{it.id}.map{item->
            val body=normalize(item.text)
            val words=body.split(" ").toSet()
            val count=tokens.count{it in words}
            val prefixes=tokens.count{t->t.length>=3 && t !in words && words.any{it.startsWith(t)}}
            val full=count==tokens.size
            item to (count*10+prefixes*3+(if(full)40 else 0)+(if((" "+body+" ").contains(" "+phrase+" "))80 else 0))
        }.filter{it.second>0}.sortedWith(compareByDescending<Pair<RecallCandidate,Int>>{it.second}.thenByDescending{it.first.time}.thenByDescending{it.first.id})
            .take(limit.coerceAtMost(30)).map{it.first}
    }
}

internal object LocalSearchPolicy {
    fun query(raw:String)=raw.trim().take(512)
    fun literalLike(raw:String)="%"+raw.replace("!","!!").replace("%","!%").replace("_","!_")+"%"
    fun limit(n:Int)=n.coerceIn(0,100)
}

internal object HybridTapPolicy {
    private val hybrid=setOf("com.alibaba.intl.android.apps.poseidon","com.einnovation.temu","com.zzkko")
    fun preferGesture(pkg:String, classes:List<String>):Boolean=
        pkg in hybrid || classes.any{it.contains("webview",true)||it.contains("flutter",true)||it.contains("weex",true)}
}

internal object AliasPolicy {
    fun key(raw:String):String?{
        val v=raw.trim().lowercase(java.util.Locale.ROOT).replace(Regex("\\s+")," ")
        return v.takeIf{it.length in 2..32 && it.matches(Regex("[\\p{L}\\p{N} _-]+"))}
    }
}

/** Recovery is metadata-only: never replay a write after an uncertain exit. */
internal object RunRecoveryPolicy {
    private val pending=setOf(LocalRunState.CREATED,LocalRunState.WAITING_APPROVAL,LocalRunState.EXECUTING)
    fun recover(state:LocalRunState,live:Boolean)=if(!live && state in pending) LocalRunState.INTERRUPTED else state
    /** Reconcile metadata only. A same-process terminal result is newer than a stale pending row. */
    fun reconcile(stored:LocalRun, live:LocalRun?, now:Long):LocalRun {
        if (stored.state !in pending) return stored
        if (live != null && live.id == stored.id && live.tool == stored.tool) {
            return stored.copy(state=live.state,finished=live.finished)
        }
        return stored.copy(state=LocalRunState.INTERRUPTED,finished=now)
    }
    fun canClear(workerActive:Boolean,state:LocalRunState?)=!workerActive && state !in pending
}
