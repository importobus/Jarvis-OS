package com.jarvis.os

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import android.os.Handler
import android.os.Looper

/** App-process local read/explicit write runner. Only operation metadata is persisted. */
internal object UnifiedTaskRuntime {
    private val machine=LocalRunMachine()
    private var workerActive=false
    private var activeThread: Thread? = null
    private val pool=java.util.concurrent.Executors.newSingleThreadExecutor()
    private val main=Handler(Looper.getMainLooper())
    private const val PREF="v3_local_runs"
    private fun prefs(c:Context)=c.getSharedPreferences(PREF,Context.MODE_PRIVATE)
    private fun json(r:LocalRun)=JSONObject().put("id",r.id).put("tool",r.tool.name)
        .put("state",r.state.name).put("started",r.started).put("finished",r.finished)
    @Synchronized private fun put(c:Context,r:LocalRun):Boolean {
        val p=prefs(c)
        val old=runCatching{JSONArray(p.getString("runs","[]"))}.getOrElse{JSONArray()}
        val arr=JSONArray().put(json(r))
        for(i in 0 until old.length()) {
            val item=old.optJSONObject(i)?:continue
            if(item.optString("id")==r.id)continue
            if(arr.length()>=100)break
            arr.put(item)
        }
        return p.edit().putString("runs",arr.toString()).commit()
    }
    @Synchronized fun history(c:Context,requirePersistedRecovery:Boolean=false):List<LocalRun> {
        val arr=runCatching{JSONArray(prefs(c).getString("runs","[]"))}.getOrElse{JSONArray()}
        var recovered=false
        val rows=(0 until arr.length()).mapNotNull { i ->
            val x=arr.optJSONObject(i)?:return@mapNotNull null
            runCatching {
                val stored=LocalRun(x.getString("id"),LocalTool.valueOf(x.getString("tool")),
                    LocalRunState.valueOf(x.getString("state")),x.getLong("started"),x.optLong("finished"))
                val reconciled=RunRecoveryPolicy.reconcile(stored,machine.current(),System.currentTimeMillis())
                if(reconciled!=stored) recovered=true
                reconciled
            }.getOrNull()
        }
        if(recovered) {
            val persistedRecovery = prefs(c).edit().putString("runs",JSONArray().apply{rows.forEach{put(json(it))}}.toString()).commit()
            if(!persistedRecovery) {
                android.util.Log.w("UnifiedTaskRuntime","Failed to persist interrupted run recovery metadata")
                if(requirePersistedRecovery) throw IllegalStateException("Local run recovery was not persisted")
            }
        }
        return rows
    }
    fun current()=machine.current()
    @Synchronized fun clearHistory(c:Context):Boolean {
        if(!RunRecoveryPolicy.canClear(workerActive,machine.current()?.state))return false
        return prefs(c).edit().remove("runs").commit()
    }
    fun currentContractState() = machine.current()?.state?.let(V3TaskContract::mapLocalState)
    @Synchronized fun cancel(c:Context,id:String):Boolean {
        val r=machine.cancel(id)?:return false
        activeThread?.interrupt()
        val persisted = runCatching { put(c,r) }.getOrDefault(false)
        if(!workerActive) OrganismStateBus.update{it.copy(localTaskActive=false, localTaskId=null)}
        if(!persisted) android.util.Log.w("UnifiedTaskRuntime","Failed to persist cancelled run metadata for id=$id")
        return true
    }
    @Synchronized fun submit(c:Context,tool:LocalTool,a:String,b:String="",approved:Boolean=false,done:(LocalRun,LocalResult)->Unit):LocalRun? {
        val mode = if(tool.writes) V3TaskContract.Mode.ACT else V3TaskContract.Mode.ASSIST
        if(workerActive || !LocalToolPolicy.valid(tool,a,b) || !V3TaskContract.canExecute(mode,tool.writes,approved))return null
        val validatedEpoch = EmergencyLatch.visualEpoch()
        val lease = AutomationSupervisor.tryAcquireHandle("UNIFIED_TASK") ?: return null
        fun permit() = V3TaskContract.executionPermit(validatedEpoch, EmergencyLatch.visualEpoch(),
            EmergencyLatch.isStopped(), lease.token, AutomationSupervisor.currentToken())
        if(!permit()){ AutomationSupervisor.release(lease); return null }
        val app=c.applicationContext
        // Reconcile the previous live terminal outcome before create() supersedes it.
        try { history(app, requirePersistedRecovery=true) } catch (failure: Exception) {
            AutomationSupervisor.release(lease)
            android.util.Log.w("UnifiedTaskRuntime","Unable to read local task recovery metadata",failure)
            return null
        }
        val r=machine.create(tool)?:run { AutomationSupervisor.release(lease); return null }
        if(!machine.start(r.id,approved)){ AutomationSupervisor.release(lease); return null }
        val active=machine.current()!!
        if(!runCatching { put(app,active) }.getOrDefault(false)){
            machine.finish(r.id,false)
            AutomationSupervisor.release(lease)
            return null
        }
        workerActive=true
        OrganismStateBus.update{it.copy(localTaskActive=true, localTaskId=active.id)}
        pool.execute work@{
            try{
                val proceed = synchronized(this) {
                    activeThread = Thread.currentThread()
                    machine.current()?.let{it.id==r.id && it.state==LocalRunState.EXECUTING}==true
                }
                if(!proceed)return@work
                // Recheck at worker start, including stop→resume between submission and execution.
                // A revoked queued operation must never dispatch its tool (especially writes).
                val result=if(!permit()) LocalResult(false,"أُلغي تصريح التنفيذ / Execution authorization revoked")
                    else runCatching { execute(app,tool,a,b) }.getOrElse { LocalResult(false,"تعذر التنفيذ / Operation failed") }
                var persistedTerminal = true
                val finished=synchronized(this) {
                    machine.finish(r.id,V3TaskContract.terminal(V3TaskContract.outcomeFor(result.ok,Thread.currentThread().isInterrupted))==V3TaskContract.State.COMPLETED)?.also{
                        persistedTerminal = runCatching { put(app,it) }.getOrDefault(false)
                    }
                }
                val reportedResult = if(finished!=null && !persistedTerminal) {
                    result.copy(ok=false, text="${result.text}\n⚠️ تعذّر تأكيد حفظ حالة المهمة في السجل المحلي.")
                } else result
                if(finished!=null)main.post{done(finished,reportedResult)}
            }finally{synchronized(this){activeThread=null; workerActive=false; OrganismStateBus.update{state->state.copy(localTaskActive=false, localTaskId=null)}; AutomationSupervisor.release(lease)}}
        }
        return active
    }
    private fun execute(c:Context,tool:LocalTool,a:String,b:String):LocalResult=when(tool) {
        LocalTool.SEARCH -> {
            val db=JarvisDb.getInstance(c)
            val hits=db.recallMemories(a)
            LocalResult(true,hits.joinToString("\n\n"){"[#${it.id} • ${it.tag} • ${it.origin} • ${java.util.Date(it.createdAtMs)}] ${it.content}"}.ifBlank{"لا توجد نتائج / No matches"})
        }
        LocalTool.SAVE -> {
            val db=JarvisDb.getInstance(c)
            val text=a.trim()
            val id=db.addMemory(text,"decision","LOCAL_USER_APPROVED")
            val verified=id>0 && db.readableDatabase.rawQuery("SELECT content FROM memories WHERE id=?",arrayOf(id.toString())).use {
                it.moveToFirst() && it.getString(0)==text
            }
            LocalResult(verified,if(verified)"حُفظ القرار • #$id" else "لم يتأكد الحفظ؛ راجع الذاكرة قبل التكرار")
        }
        LocalTool.EXTRACT_LINKS -> LocalResult(true,ClosurePolicy.evidence(a))
        LocalTool.INSPECT_TEXT -> LocalResult(true,ClosurePolicy.inspect(a))
        LocalTool.SELECT_EXACT -> ClosurePolicy.select(a,b)?.let{LocalResult(true,it)} ?: LocalResult(false,"النص غير موجود أو متكرر / Missing or ambiguous text")
        LocalTool.COMPARE -> LocalResult(true,LocalToolPolicy.comparison(a,b))
        LocalTool.SKILLS -> LocalResult(true,AppSkillStore.listAllSkills(c).take(100).joinToString("\n"){"${it.displayNameAr} • ${it.appLabel} • ${it.state.name} • ${it.steps.size}"} .ifBlank{"لا توجد مهارات / No skills"})
        LocalTool.QWEN -> when(val result=OfflineEmergencyLlmEngine.inferOnDemand(c,a,LocalLlmRouteMode.LOCAL_PRIVATE_STRICT,true)) {
            is LocalLlmResult.Success -> LocalResult(result.text.isNotBlank(),result.text)
            is LocalLlmResult.Blocked -> LocalResult(false,result.gate.detailAr)
            is LocalLlmResult.Unavailable -> LocalResult(false,result.reasonAr)
            is LocalLlmResult.Error -> LocalResult(false,result.reasonAr)
        }
    }
}

