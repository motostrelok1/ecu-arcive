package com.honorassistant.audiolab

import android.os.Process

/** Moderate priority only for active inference threads; never modify process-wide policy or
 * CPU affinity. A denied priority is diagnostic, not an inference failure. */
internal object WorkerProfile {
    fun foregroundNice(): Int {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_FOREGROUND) }
        return runCatching { Process.getThreadPriority(Process.myTid()) }.getOrDefault(99)
    }
}
