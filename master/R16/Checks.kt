package com.jarvis.os
fun main(){
 var n=0
 fun checkIt(v:Boolean){check(v);n++}
 for(s in LocalRunState.entries){
  checkIt(RunRecoveryPolicy.recover(s,true)==s)
  val pending=s in setOf(LocalRunState.CREATED,LocalRunState.WAITING_APPROVAL,LocalRunState.EXECUTING)
  checkIt(RunRecoveryPolicy.recover(s,false)==if(pending)LocalRunState.INTERRUPTED else s)
  checkIt(!RunRecoveryPolicy.canClear(true,s))
  checkIt(RunRecoveryPolicy.canClear(false,s)==!pending)
 }
 checkIt(RunRecoveryPolicy.canClear(false,null))
 checkIt(!RunRecoveryPolicy.canClear(true,null))
 val m=LocalRunMachine();val r=m.create(LocalTool.SAVE)!!
 checkIt(!m.start(r.id,false));checkIt(m.start(r.id,true));checkIt(m.cancel(r.id)==null)
 checkIt(m.finish(r.id,true)?.state==LocalRunState.COMPLETED)
 println("PASS $n recovery and approval checks")
}
