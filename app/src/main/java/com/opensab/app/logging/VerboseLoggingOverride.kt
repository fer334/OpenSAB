package com.opensab.app.logging

import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/** Owns temporary verbose logging requests independently of the stored preference. */
@Singleton
class VerboseLoggingOverride @Inject constructor() {
    private val requests = AtomicInteger()

    val isForced: Boolean get() = requests.get() > 0

    fun acquire() {
        requests.incrementAndGet()
    }

    fun release() {
        requests.updateAndGet { (it - 1).coerceAtLeast(0) }
    }
}
