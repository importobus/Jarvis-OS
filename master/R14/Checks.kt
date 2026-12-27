package com.jarvis.os
fun main(){
 var n=0
 fun expect(v:Boolean){check(v){"check ${n+1}"};n++}
 val on=BatteryStageSettings(enabled=true);val off=on.copy(enabled=false)
 val p=BatteryStagePolicy();expect(p.evaluate(15,false,on)?.level==15)
 expect(p.evaluate(14,false,off)==null);expect(p.snapshot()==15)
 expect(p.evaluate(14,false,on)==null);expect(p.evaluate(10,false,on)?.level==10)
 expect(p.evaluate(10,true,off)==null);expect(p.snapshot()==null)
 expect(p.evaluate(10,false,on)?.level==10);expect(p.evaluate(25,false,off)==null);expect(p.snapshot()==null)
 val lease=AutomationSupervisor.tryAcquireHandle("UNIFIED_TASK")!!
 AutomationSupervisor.clearExcept("UNIFIED_TASK");expect(AutomationSupervisor.currentToken()==lease.token)
 expect(AutomationSupervisor.tryAcquireHandle("OTHER")==null)
 AutomationSupervisor.release(lease);expect(!AutomationSupervisor.isBusy())
 val other=AutomationSupervisor.tryAcquireHandle("OTHER")!!
 AutomationSupervisor.clearExcept("UNIFIED_TASK");expect(!AutomationSupervisor.isBusy())
 val fresh=AutomationSupervisor.tryAcquireHandle("UNIFIED_TASK")!!
 AutomationSupervisor.release(other);expect(AutomationSupervisor.currentToken()==fresh.token)
 AutomationSupervisor.release(fresh);expect(!AutomationSupervisor.isBusy())
 println("PASS $n R14 battery and lease checks")
}
