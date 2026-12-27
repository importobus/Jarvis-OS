package com.jarvis.os
fun main() {
 val g=V3InteractionGeometry
 check(g.center(listOf(10,5,90,11),1080,2400)==(540f to 192f))
 check(g.center(listOf(-1,0,50,50),100,100)==null)
 check(g.center(listOf(50,0,10,50),100,100)==null)
 check(g.center(listOf(0,0,0,50),100,100)==null)
 check(g.center(listOf(0,0,100,100),16,100)==null)
 check(g.center(listOf(0,0,100),100,100)==null)
 val t=V3TaskContract
 check(t.terminal(V3TaskContract.Outcome.UNKNOWN)==V3TaskContract.State.FAILED)
 check(t.terminal(V3TaskContract.Outcome.VERIFIED)==V3TaskContract.State.COMPLETED)
 check(!t.canExecute(V3TaskContract.Mode.ASK,false,true))
 check(!t.canExecute(V3TaskContract.Mode.AGENT,true,false))
 check(t.canExecute(V3TaskContract.Mode.ACT,true,true))
 check(t.terminal(V3TaskContract.Outcome.CANCELLED)==V3TaskContract.State.CANCELLED)
 println("12 checks passed (pure Kotlin; no Android runtime)")
}
