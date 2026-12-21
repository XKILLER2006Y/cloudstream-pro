package com.lagradost.cloudstream3.utils

/**
 * Holds a value (for example an ActivityResultLauncher) bound to an owner object and ensures
 * only that owner can read, clear or replace it. Used to avoid static launchers retaining
 * destroyed Activities and to prevent one Activity from clearing another's registration.
 */
internal class OwnerScopedSlot<Owner : Any, Value : Any> {
    private var owner: Owner? = null
    private var value: Value? = null
    private var pendingCallback: ((Boolean) -> Unit)? = null

    fun bind(owner: Owner, value: Value) {
        this.owner = owner
        this.value = value
        this.pendingCallback = null
    }

    fun valueFor(owner: Owner): Value? {
        return if (this.owner === owner) value else null
    }

    fun setPending(owner: Owner, callback: (Boolean) -> Unit): Boolean {
        if (this.owner !== owner) return false
        pendingCallback = callback
        return true
    }

    fun consumePending(owner: Owner): ((Boolean) -> Unit)? {
        if (this.owner !== owner) return null
        val callback = pendingCallback
        pendingCallback = null
        return callback
    }

    fun clearPending(owner: Owner) {
        if (this.owner === owner) {
            pendingCallback = null
        }
    }

    /** Clears the slot only when [owner] is the current owner. */
    fun clearIfOwner(owner: Owner): Boolean {
        if (this.owner !== owner) return false
        this.owner = null
        this.value = null
        this.pendingCallback = null
        return true
    }

    fun hasPendingFor(owner: Owner): Boolean {
        return this.owner === owner && pendingCallback != null
    }
}
