package com.jarvis.os
import java.nio.file.Files
fun main() {
    var n=0
    fun test(v:Boolean){check(v);n++}
    for (m in V3TaskContract.Mode.values()) {
        test(V3TaskContract.canExecute(m,false,false)==(m!=V3TaskContract.Mode.ASK && m!=V3TaskContract.Mode.TEACH))
        test(!V3TaskContract.canExecute(m,true,false))
    }
    test(V3TaskContract.terminal(V3TaskContract.outcomeFor(true,true))==V3TaskContract.State.CANCELLED)
    test(V3TaskContract.terminal(V3TaskContract.outcomeFor(false))==V3TaskContract.State.FAILED)
    test(V3TaskContract.terminal(V3TaskContract.outcomeFor(true))==V3TaskContract.State.COMPLETED)
    for (s in LocalRunState.values()) test(V3TaskContract.mapLocalState(s).name==(if(s==LocalRunState.INTERRUPTED)"FAILED" else s.name))
    val dir=Files.createTempDirectory("registry-check").toFile()
    try {
        val f=dir.resolve("profile.json")
        test(RegistryAtomicWrite.write(f,"عربي"));test(f.readText()=="عربي")
        test(RegistryAtomicWrite.write(f,"new"));test(f.readText()=="new")
        val blocked=dir.resolve("blocked");blocked.mkdir();blocked.resolve("keep").writeText("old")
        test(!RegistryAtomicWrite.write(blocked,"new"));test(blocked.resolve("keep").readText()=="old")
        test(dir.listFiles()!!.none{it.name.endsWith(".tmp")})
    } finally {dir.deleteRecursively()}
    println("PASS $n checks")
}
