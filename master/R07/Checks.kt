package com.jarvis.os
fun main() {
    var count=0
    fun test(v:Boolean){check(v){"check ${count+1}"};count++}
    val empty=AmbientRuleState(); val now=1_000_000L
    fun eval(s:AmbientRuleState=empty,enabled:Boolean=true,condition:Boolean?=true,clear:Boolean=false,t:Long=now,deliver:Boolean=true)=AmbientDeviceRules.evaluate(s,enabled,condition,clear,t,deliver)
    val first=eval();test(first.alert);test(first.state.active);test(first.state.lastAlertMs==now)
    test(!eval(first.state).alert);test(!eval(first.state,t=now+9999999).alert)
    val cleared=eval(first.state,condition=false,clear=true);test(!cleared.state.active);test(!cleared.alert)
    test(!eval(cleared.state,t=now+1).alert);test(eval(cleared.state,t=now+AmbientDeviceRules.COOLDOWN_MS).alert)
    test(eval(first.state,enabled=false).state==empty);test(!eval(enabled=false).alert)
    test(eval(first.state,condition=null).state==first.state);test(!eval(deliver=false).alert);test(eval(deliver=false).state==empty)
    test(eval(t=-1).state==empty);test(eval(cleared.state,t=now-1).alert)
    test(AmbientDeviceRules.charge(100,true)==(true to false));test(AmbientDeviceRules.charge(99,true)==(false to false));test(AmbientDeviceRules.charge(95,true)==(false to true));test(AmbientDeviceRules.charge(100,false)==(false to true));test(AmbientDeviceRules.charge(-1,true)==(null to false))
    test(AmbientDeviceRules.storage(5,100)==(true to false));test(AmbientDeviceRules.storage(6,100)==(false to false));test(AmbientDeviceRules.storage(8,100)==(false to true));test(AmbientDeviceRules.storage(0,0)==(null to false));test(AmbientDeviceRules.storage(101,100)==(null to false));test(AmbientDeviceRules.storage(-1,100)==(null to false))
    println("PASS $count ambient rule checks")
    count=0
    val sw=LocalStopwatch();test(!sw.running);test(sw.elapsed(100)==0L);sw.start(100);test(sw.running);test(sw.elapsed(1100)==1000L);sw.start(500);test(sw.elapsed(1100)==1000L);sw.pause(1100);test(!sw.running);test(sw.elapsed(5000)==1000L);sw.start(5000);test(sw.elapsed(5500)==1500L);sw.pause(5500);sw.pause(6000);test(sw.elapsed(7000)==1500L);sw.reset();test(sw.elapsed(8000)==0L);test(!sw.running)
    println("PASS $count stopwatch checks")
}
