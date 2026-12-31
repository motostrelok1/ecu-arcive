package com.honorassistant.audiolab

import android.os.Process

/** Moderate priority only for active inference threads; never modify process-wide policy or
 * CPU affinity. A denied priority is diagnostic, not an inference failure. */
internal object WorkerProfile {
    // Read-only diagnostic, no change to scheduler or affinity.
    fun cpuMask():String = runCatching {
        java.io.File("/proc/self/task/${Process.myTid()}/status").useLines { lines ->
            lines.firstOrNull { it.startsWith("Cpus_allowed_list:") }?.substringAfter(':')?.trim() ?: "?"
        }
    }.getOrDefault("?")
    fun foregroundNice(): Int {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_FOREGROUND) }
        return runCatching { Process.getThreadPriority(Process.myTid()) }.getOrDefault(99)
    }
}
