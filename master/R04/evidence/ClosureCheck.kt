package com.jarvis.os
fun main(){
 check(ClosurePolicy.extractLinks("https://example.org https://example.org http://bad.org")==listOf("https://example.org"))
 check(ClosurePolicy.extractLinks("https://user:pass@example.org").isEmpty())
 check(ClosurePolicy.extractLinks("https://example.org،")==listOf("https://example.org"))
 check(ClosurePolicy.select("مرحبا بالعالم","العالم")=="العالم")
 check(ClosurePolicy.select("abc abc","abc")==null)
 check(ClosurePolicy.select("😀","\uD83D")==null)
 check(ClosurePolicy.inspect("a 😀").contains("محارف: 3"))
 check(LocalToolPolicy.valid(LocalTool.SELECT_EXACT,"abc","a"))
 check(!LocalToolPolicy.valid(LocalTool.SELECT_EXACT,"abc",""))
 check(!LocalToolPolicy.valid(LocalTool.EXTRACT_LINKS,""))
 check(LocalToolPolicy.valid(LocalTool.INSPECT_TEXT,"abc"))
 check(LocalRunMachine().create(LocalTool.EXTRACT_LINKS)!=null)
 println("12 pure Kotlin checks passed; no Android build or device test")
}
