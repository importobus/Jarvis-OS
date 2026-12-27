package com.jarvis.os
import java.nio.file.Files
fun main() {
    val root=Files.createTempDirectory("jarvis-registry-test").toFile()
    try {
        val target=root.resolve("new/sub/registry.json")
        check(RegistryAtomicWrite.write(target,"first"))
        check(target.readText()=="first")
        check(RegistryAtomicWrite.write(target,"second"))
        check(target.readText()=="second")
        check(target.parentFile.listFiles()!!.size==1)
        val blocked=root.resolve("file").apply{writeText("not-a-dir")}.resolve("x")
        check(!RegistryAtomicWrite.write(blocked,"should-fail"))
        check(root.resolve("file").readText()=="not-a-dir")
        println("PASS 7 registry atomic write assertions")
    } finally {root.deleteRecursively()}
}
