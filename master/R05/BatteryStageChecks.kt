package com.jarvis.os
fun main() {
    var checks=0
    fun expect(ok:Boolean){check(ok){"failed check ${checks+1}"};checks++}
    val p=BatteryStagePolicy();val s=BatteryStageSettings(enabled=true)
    fun e(n:Int,c:Boolean=false,config:BatteryStageSettings=s)=p.evaluate(n,c,config)
    expect(e(100)==null);expect(e(21)==null);expect(e(20)?.level==20);expect(e(19)==null)
    expect(e(15)?.level==15);expect(e(16)==null);expect(e(15)==null);expect(e(10)?.level==10)
    expect(e(5)?.level==5);expect(e(0)==null);expect(e(5,true)==null);expect(e(10)?.level==10)
    expect(e(25)==null);expect(e(20)?.level==20);expect(e(15,config=s.copy(levels=setOf(10,5)))==null)
    expect(e(10,config=s.copy(playful=true))==BatteryStage(10,true));expect(e(5,config=s.copy(playful=true))==BatteryStage(5,false))
    expect(e(0,config=s.copy(enabled=false))==null);expect(e(-1)==null);expect(e(101)==null)
    expect(e(4)?.level==5);expect(e(25)==null);expect(e(14)?.level==15);expect(e(20)==null)
    println("PASS $checks battery stage checks")
}
