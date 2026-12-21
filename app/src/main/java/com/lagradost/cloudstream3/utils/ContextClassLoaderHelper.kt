package com.lagradost.cloudstream3.utils

/** Runs [block] with the thread context classloader temporarily replaced and always restores it. */
internal fun <T> withContextClassLoader(loader: ClassLoader?, block: () -> T): T {
    val thread = Thread.currentThread()
    val oldLoader = thread.contextClassLoader
    thread.contextClassLoader = loader
    return try {
        block()
    } finally {
        thread.contextClassLoader = oldLoader
    }
}
