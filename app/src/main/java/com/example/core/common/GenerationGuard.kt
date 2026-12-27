package com.example.core.common

import java.util.concurrent.atomic.AtomicLong

/**
 * Thread-safe monotonic generation token used to cancel/discard stale async analysis,
 * smart-mask selection, and draft persistence results cleanly.
 */
class MonotonicGeneration {
    private val counter = AtomicLong(0L)

    fun current(): Long = counter.get()

    fun advance(): Long = counter.incrementAndGet()

    /**
     * Advances the counter monotonically to at least [token] and returns the resulting value.
     * Used when tokens are minted by a process-lifetime guard shared across editor sessions.
     */
    fun advanceTo(token: Long): Long = counter.updateAndGet { current -> maxOf(current, token) }

    fun isCurrent(token: Long): Boolean = counter.get() == token
}

/**
 * Lease handle keeping an active resource (such as a studio proxy [android.graphics.Bitmap]) alive
 * until all background readers finish, preventing premature recycle races.
 */
class ResourceLease<T> internal constructor(
    val value: T,
    val generation: Long,
    internal val slot: ResourceSlot<T>
)

internal class ResourceSlot<T>(
    val value: T,
    val generation: Long
) {
    var activeReaders: Int = 0
    var retired: Boolean = false
    var disposed: Boolean = false
}

/**
 * Thread-safe reader/retire coordinator for large mutable-lifecycle resources (e.g. proxy bitmaps).
 * Calling [replace] or [retireAll] never invokes [onRetire] while any background coroutine holds
 * an active [ResourceLease]; the final [releaseLease] retires it deterministically once idle.
 */
class ResourceLeaseManager<T : Any>(
    private val isStillValid: (T) -> Boolean = { true },
    private val onRetire: (T) -> Unit
) {
    private val lock = Any()
    private var currentSlot: ResourceSlot<T>? = null
    private var generationCounter = 0L

    fun currentGeneration(): Long = synchronized(lock) { generationCounter }

    fun replace(nextValue: T?): Long {
        val toDispose: T?
        val newGen: Long
        synchronized(lock) {
            val prev = currentSlot
            toDispose = markSlotRetiredLocked(prev)
            generationCounter++
            newGen = generationCounter
            currentSlot = nextValue?.takeIf(isStillValid)?.let { valid ->
                ResourceSlot(valid, newGen)
            }
        }
        if (toDispose != null) {
            runCatching { onRetire(toDispose) }
        }
        return newGen
    }

    fun retireAll(): Long = replace(null)

    fun hasActiveResource(): Boolean = synchronized(lock) {
        val slot = currentSlot ?: return false
        !slot.retired && !slot.disposed && isStillValid(slot.value)
    }

    fun acquireLease(): ResourceLease<T>? {
        synchronized(lock) {
            val slot = currentSlot ?: return null
            if (slot.retired || slot.disposed || !isStillValid(slot.value)) {
                return null
            }
            slot.activeReaders++
            return ResourceLease(slot.value, slot.generation, slot)
        }
    }

    fun releaseLease(lease: ResourceLease<T>) {
        val toDispose: T?
        synchronized(lock) {
            val slot = lease.slot
            if (slot.activeReaders > 0) {
                slot.activeReaders--
            }
            toDispose = if (slot.retired && slot.activeReaders == 0 && !slot.disposed) {
                slot.disposed = true
                slot.value
            } else {
                null
            }
        }
        if (toDispose != null) {
            runCatching { onRetire(toDispose) }
        }
    }

    inline fun <R> withLease(block: (value: T, generation: Long) -> R): R? {
        val lease = acquireLease() ?: return null
        return try {
            block(lease.value, lease.generation)
        } finally {
            releaseLease(lease)
        }
    }

    private fun markSlotRetiredLocked(slot: ResourceSlot<T>?): T? {
        if (slot == null) return null
        slot.retired = true
        return if (slot.activeReaders == 0 && !slot.disposed) {
            slot.disposed = true
            slot.value
        } else {
            null
        }
    }
}
