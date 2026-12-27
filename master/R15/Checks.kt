package com.jarvis.os
fun main(){
 var n=0
 fun expect(v:Boolean){check(v){"check ${n+1}"};n++}
 val h=AutomationSupervisor.tryAcquireHandle("UNIFIED_TASK",1)!!
 Thread.sleep(20)
 expect(AutomationSupervisor.currentToken()==h.token)
 expect(AutomationSupervisor.currentOwner()=="UNIFIED_TASK")
 expect(AutomationSupervisor.tryAcquireHandle("OTHER")==null)
 expect(AutomationSupervisor.summary().startsWith("UNIFIED_TASK"))
 AutomationSupervisor.clearExcept("UNIFIED_TASK");expect(AutomationSupervisor.isBusy())
 AutomationSupervisor.release(h);expect(!AutomationSupervisor.isBusy())
 val old=AutomationSupervisor.tryAcquireHandle("OTHER",1)!!
 Thread.sleep(20)
 val fresh=AutomationSupervisor.tryAcquireHandle("NEW")!!
 AutomationSupervisor.release(old);expect(AutomationSupervisor.currentToken()==fresh.token)
 AutomationSupervisor.release(fresh);expect(!AutomationSupervisor.isBusy())
 println("PASS $n lease checks")
}
