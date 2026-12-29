package com.jarvis.os

internal object WorkspacePolicy {
    const val LIMIT = 8000
    fun append(existing:String,incoming:String):String? {
        if(incoming.isBlank() || existing.length>LIMIT || incoming.length>LIMIT)return null
        return listOf(existing,incoming).filter{it.isNotBlank()}.joinToString("\n").takeIf{it.length<=LIMIT}
    }
    fun excerpt(s: String, start: Int, end: Int): String {
        var lo = minOf(start,end)
        var hi = maxOf(start,end)
        if(lo<0 || hi>s.length || hi<=lo)return s.trim()
        if(lo>0 && lo<s.length && Character.isLowSurrogate(s[lo]) && Character.isHighSurrogate(s[lo-1]))lo--
        if(hi>0 && hi<s.length && Character.isHighSurrogate(s[hi-1]) && Character.isLowSurrogate(s[hi]))hi++
        return s.substring(lo,hi).trim()
    }
    fun compare(a: String,b: String): List<List<String>> {
        fun lines(text: String) = text.lineSequence().map { it.trim() }
            .filter { it.isNotEmpty() }.toCollection(linkedSetOf())
        val x = lines(a)
        val y = lines(b)
        return listOf(x.intersect(y), x-y, y-x).map { it.toList() }
    }
    fun swipe(left:Int, top:Int, right:Int, bottom:Int, horizontal:Boolean, reverse:Boolean): FloatArray? {
        if (left < 0 || top < 0 || right-left < 32 || bottom-top < 32) return null
        val dx = if(horizontal) (right-left)*0.26f else 0f
        val dy = if(horizontal) 0f else (bottom-top)*0.23f
        val x = left + (right-left)*0.5f
        val y = top + (bottom-top)*0.5f
        val sign = if(reverse) -1 else 1
        return floatArrayOf(x+sign*dx,y+sign*dy,x-sign*dx,y-sign*dy)
    }
}
