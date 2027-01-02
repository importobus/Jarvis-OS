package com.jarvis.os

/** Small pure dispatcher used to keep local grammar ahead of every model call. */
object CommandDispatch {
    fun <T> localFirst(local: () -> T?, cloud: () -> T): T {
        val resolved = local()
        return resolved ?: cloud()
    }
}
