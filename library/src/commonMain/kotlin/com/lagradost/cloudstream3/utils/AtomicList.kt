package com.lagradost.cloudstream3.utils

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * A thread-safe list backed by [SynchronizedObject].
 *
 * For iteration, wrap block in [withLock] to hold the lock for the duration:
 *   list.withLock { list.forEach { ... } }
 */
open class AtomicList<T>(
    private val delegate: List<T> = emptyList(),
) : List<T>, SynchronizedObject() {

    fun <R> withLock(block: () -> R): R = synchronized(this) { block() }

    fun filter(predicate: (T) -> Boolean): AtomicList<T> = AtomicList(toList().filter(predicate))
    fun distinctBy(selector: (T) -> Any?): AtomicList<T> = AtomicList(toList().distinctBy(selector))

    override val size: Int get() = synchronized(this) { delegate.size }
    override fun isEmpty(): Boolean = synchronized(this) { delegate.isEmpty() }
    override fun contains(element: T): Boolean = synchronized(this) { delegate.contains(element) }
    override fun containsAll(elements: Collection<T>): Boolean {
        // Snapshot before taking this list's lock so two atomic lists never hold
        // both locks at once when one contains the other.
        val snapshot = elements.toList()
        return synchronized(this) { delegate.containsAll(snapshot) }
    }
    override fun get(index: Int): T = synchronized(this) { delegate[index] }
    override fun indexOf(element: T): Int = synchronized(this) { delegate.indexOf(element) }
    override fun lastIndexOf(element: T): Int = synchronized(this) { delegate.lastIndexOf(element) }

    fun toList(): List<T> = synchronized(this) { delegate.toList() }

    override fun iterator(): Iterator<T> = synchronized(this) { delegate.toList().iterator() }
    override fun listIterator(): ListIterator<T> = synchronized(this) { delegate.toList().listIterator() }
    override fun listIterator(index: Int): ListIterator<T> = synchronized(this) { delegate.toList().listIterator(index) }
    override fun subList(fromIndex: Int, toIndex: Int): List<T> = synchronized(this) { delegate.subList(fromIndex, toIndex).toList() }

    operator fun plus(element: T): AtomicList<T> = synchronized(this) { AtomicList(delegate + element) }
    operator fun plus(elements: Collection<T>): AtomicList<T> {
        val snapshot = elements.toList()
        return synchronized(this) { AtomicList(delegate + snapshot) }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is List<*>) return false
        // Compare snapshots so comparing two atomic lists never nests their locks.
        val mine = toList()
        val theirs = if (other is AtomicList<*>) other.toList() else other
        return mine == theirs
    }

    override fun hashCode(): Int = toList().hashCode()

    override fun toString(): String = toList().toString()
}

class AtomicMutableList<T>(
    private val mutableDelegate: MutableList<T> = mutableListOf(),
) : AtomicList<T>(mutableDelegate), MutableList<T> {

    override fun add(element: T): Boolean = synchronized(this) { mutableDelegate.add(element) }
    override fun add(index: Int, element: T) = synchronized(this) { mutableDelegate.add(index, element) }
    override fun addAll(elements: Collection<T>): Boolean {
        val snapshot = elements.toList()
        return synchronized(this) { mutableDelegate.addAll(snapshot) }
    }
    override fun addAll(index: Int, elements: Collection<T>): Boolean {
        val snapshot = elements.toList()
        return synchronized(this) { mutableDelegate.addAll(index, snapshot) }
    }
    override fun remove(element: T): Boolean = synchronized(this) { mutableDelegate.remove(element) }
    override fun removeAt(index: Int): T = synchronized(this) { mutableDelegate.removeAt(index) }
    override fun removeAll(elements: Collection<T>): Boolean {
        val snapshot = elements.toList()
        return synchronized(this) { mutableDelegate.removeAll(snapshot) }
    }
    override fun retainAll(elements: Collection<T>): Boolean {
        val snapshot = elements.toList()
        return synchronized(this) { mutableDelegate.retainAll(snapshot) }
    }
    override fun set(index: Int, element: T): T = synchronized(this) { mutableDelegate.set(index, element) }
    override fun clear() = synchronized(this) { mutableDelegate.clear() }

    // Live views over the backing list: mutations through an iterator or subList
    // update this list, with each operation synchronized on it.
    override fun iterator(): MutableIterator<T> {
        val iterator = synchronized(this) { mutableDelegate.iterator() }
        return lockedIterator(this, iterator)
    }

    override fun listIterator(): MutableListIterator<T> {
        val iterator = synchronized(this) { mutableDelegate.listIterator() }
        return lockedListIterator(this, iterator)
    }

    override fun listIterator(index: Int): MutableListIterator<T> {
        val iterator = synchronized(this) { mutableDelegate.listIterator(index) }
        return lockedListIterator(this, iterator)
    }

    override fun subList(fromIndex: Int, toIndex: Int): MutableList<T> {
        val view = synchronized(this) { mutableDelegate.subList(fromIndex, toIndex) }
        return lockedMutableList(this, view)
    }
}

private fun <T> lockedIterator(
    lock: SynchronizedObject,
    iterator: MutableIterator<T>,
): MutableIterator<T> = object : MutableIterator<T> {
    override fun hasNext(): Boolean = synchronized(lock) { iterator.hasNext() }
    override fun next(): T = synchronized(lock) { iterator.next() }
    override fun remove() = synchronized(lock) { iterator.remove() }
}

private fun <T> lockedListIterator(
    lock: SynchronizedObject,
    iterator: MutableListIterator<T>,
): MutableListIterator<T> = object : MutableListIterator<T> {
    override fun hasNext(): Boolean = synchronized(lock) { iterator.hasNext() }
    override fun next(): T = synchronized(lock) { iterator.next() }
    override fun hasPrevious(): Boolean = synchronized(lock) { iterator.hasPrevious() }
    override fun previous(): T = synchronized(lock) { iterator.previous() }
    override fun nextIndex(): Int = synchronized(lock) { iterator.nextIndex() }
    override fun previousIndex(): Int = synchronized(lock) { iterator.previousIndex() }
    override fun remove() = synchronized(lock) { iterator.remove() }
    override fun set(element: T) = synchronized(lock) { iterator.set(element) }
    override fun add(element: T) = synchronized(lock) { iterator.add(element) }
}

private fun <T> lockedMutableList(
    lock: SynchronizedObject,
    view: MutableList<T>,
): MutableList<T> = object : MutableList<T> {
    override val size: Int get() = synchronized(lock) { view.size }
    override fun isEmpty(): Boolean = synchronized(lock) { view.isEmpty() }
    override fun contains(element: T): Boolean = synchronized(lock) { view.contains(element) }
    override fun containsAll(elements: Collection<T>): Boolean {
        val snapshot = elements.toList()
        return synchronized(lock) { view.containsAll(snapshot) }
    }
    override fun get(index: Int): T = synchronized(lock) { view[index] }
    override fun indexOf(element: T): Int = synchronized(lock) { view.indexOf(element) }
    override fun lastIndexOf(element: T): Int = synchronized(lock) { view.lastIndexOf(element) }
    override fun iterator(): MutableIterator<T> {
        val iterator = synchronized(lock) { view.iterator() }
        return lockedIterator(lock, iterator)
    }
    override fun listIterator(): MutableListIterator<T> {
        val iterator = synchronized(lock) { view.listIterator() }
        return lockedListIterator(lock, iterator)
    }
    override fun listIterator(index: Int): MutableListIterator<T> {
        val iterator = synchronized(lock) { view.listIterator(index) }
        return lockedListIterator(lock, iterator)
    }
    override fun subList(fromIndex: Int, toIndex: Int): MutableList<T> {
        val sub = synchronized(lock) { view.subList(fromIndex, toIndex) }
        return lockedMutableList(lock, sub)
    }
    override fun add(element: T): Boolean = synchronized(lock) { view.add(element) }
    override fun add(index: Int, element: T) = synchronized(lock) { view.add(index, element) }
    override fun addAll(elements: Collection<T>): Boolean {
        val snapshot = elements.toList()
        return synchronized(lock) { view.addAll(snapshot) }
    }
    override fun addAll(index: Int, elements: Collection<T>): Boolean {
        val snapshot = elements.toList()
        return synchronized(lock) { view.addAll(index, snapshot) }
    }
    override fun remove(element: T): Boolean = synchronized(lock) { view.remove(element) }
    override fun removeAt(index: Int): T = synchronized(lock) { view.removeAt(index) }
    override fun removeAll(elements: Collection<T>): Boolean {
        val snapshot = elements.toList()
        return synchronized(lock) { view.removeAll(snapshot) }
    }
    override fun retainAll(elements: Collection<T>): Boolean {
        val snapshot = elements.toList()
        return synchronized(lock) { view.retainAll(snapshot) }
    }
    override fun set(index: Int, element: T): T = synchronized(lock) { view.set(index, element) }
    override fun clear() = synchronized(lock) { view.clear() }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is List<*>) return false
        val mine = synchronized(lock) { view.toList() }
        val theirs = if (other is AtomicList<*>) other.toList() else other
        return mine == theirs
    }

    override fun hashCode(): Int = synchronized(lock) { view.toList() }.hashCode()

    override fun toString(): String = synchronized(lock) { view.toList() }.toString()
}
