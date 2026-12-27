package com.jarvis.os

/** Local deterministic tools: no network, clipboard, or external effects. */
internal object ClosurePolicy {
    fun extractLinks(text:String):List<String> = Regex("https://[^\\s<>\\\"']+")
        .findAll(text.take(8000)).mapNotNull { ResearchUrlPolicy.parse(it.value.trimEnd('.', ',', ')', '،', ';')) }
        .distinct().take(50).toList()
    fun inspect(text:String):String {
        val words=Regex("[\\p{L}\\p{N}]+").findAll(text).count()
        return "Words / كلمات: $words\nLines / أسطر: ${text.lineSequence().count()}\nCharacters / محارف: ${text.codePointCount(0,text.length)}"
    }
    fun select(text:String,query:String):String? = SelectionPolicy.range(text,query)?.let { (a,b) -> text.substring(a,b) }
    fun evidence(text:String):String = extractLinks(text).joinToString("\n").ifBlank { "لا توجد روابط HTTPS / No HTTPS links" }
}
