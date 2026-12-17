package com.tabletdiag

import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class PriorForeground(val description: String) {
    ABSENT("No previous foreground marker found."),
    ENDED("The previous foreground session recorded a stop."),
    INTERRUPTED("Previous foreground session ended without a stop marker. Cause unknown."),
    UNKNOWN("Previous foreground session status unavailable.")
}

internal data class ForegroundEvidence(val prior: PriorForeground, val persisted: Boolean) {
    val message: String get() = prior.description + if (persisted) "" else " Current marker unavailable."
}

/** One writer for all Activity instances. Only the first start describes the prior process. */
internal class ForegroundTracker {
    private val owners = mutableSetOf<Any>()
    private var sentinel: CrashRecoverySentinel? = null
    private var prior: PriorForeground? = null
    private var storageFailed = false

    fun start(owner: Any, file: File?): ForegroundEvidence {
        if (owners.add(owner) && owners.size == 1) {
            try {
                val existed = requireNotNull(file).exists()
                val next = CrashRecoverySentinel(requireNotNull(file))
                sentinel = next
                if (prior == null) prior = when {
                    next.marker.wasIncompletePriorSession -> PriorForeground.INTERRUPTED
                    next.marker.crashSummarySanitized != null -> PriorForeground.UNKNOWN
                    !existed && !next.persistenceAvailable -> PriorForeground.UNKNOWN
                    !existed -> PriorForeground.ABSENT
                    else -> PriorForeground.ENDED
                }
                storageFailed = !next.persistenceAvailable
            } catch (_: Exception) {
                sentinel = null
                storageFailed = true
                if (prior == null) prior = PriorForeground.UNKNOWN
            }
        }
        return ForegroundEvidence(prior ?: PriorForeground.UNKNOWN,
            !storageFailed && sentinel?.persistenceAvailable == true)
    }

    fun stop(owner: Any): Boolean {
        if (!owners.remove(owner) || owners.isNotEmpty()) return false
        val active = sentinel ?: return true
        sentinel = null
        try {
            active.shutdown()
            if (!active.persistenceAvailable) prior = PriorForeground.UNKNOWN
        } catch (_: Exception) {
            prior = PriorForeground.UNKNOWN
        }
        return true
    }
}

internal object ForegroundMonitor {
    private val worker = Executors.newSingleThreadExecutor()
    private val tracker = ForegroundTracker()
    private val current = MutableStateFlow<ForegroundEvidence?>(null)
    val evidence = current.asStateFlow()

    fun start(owner: Any, file: File?) {
        worker.execute { current.value = tracker.start(owner,file) }
    }

    fun stop(owner: Any) {
        worker.execute { if (tracker.stop(owner)) current.value = null }
    }
}
