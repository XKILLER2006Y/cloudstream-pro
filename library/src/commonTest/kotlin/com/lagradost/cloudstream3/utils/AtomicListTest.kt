package com.lagradost.cloudstream3.utils

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class AtomicListTest {

    @Test
    fun mutableIteratorMutationsUpdateTheBackingList() {
        val list = AtomicMutableList(mutableListOf(1, 2, 3, 4))

        val iterator = list.iterator()
        assertEquals(1, iterator.next())
        iterator.remove()

        val predicateRemoved = list.removeAll { it % 2 == 0 }
        assertTrue(predicateRemoved)

        assertEquals(listOf(3), list.toList())
        assertEquals(1, list.size)
    }

    @Test
    fun listIteratorSetAddAndRemoveUpdateTheBackingList() {
        val list = AtomicMutableList(mutableListOf(1, 2, 3))

        val iterator = list.listIterator()
        assertTrue(iterator.hasNext())
        assertEquals(1, iterator.next())
        iterator.set(10)
        iterator.add(15)
        assertEquals(2, iterator.next())
        iterator.remove()

        assertEquals(listOf(10, 15, 3), list.toList())
        assertEquals(15, list.listIterator(1).next())
    }

    @Test
    fun subListMutationsAreLiveViews() {
        val list = AtomicMutableList(mutableListOf(1, 2, 3, 4))

        val middle = list.subList(1, 3)
        middle.clear()
        assertEquals(listOf(1, 4), list.toList())

        list.addAll(1, listOf(8, 9))
        val tailView = list.subList(1, 3)
        tailView.removeAt(0)
        assertEquals(listOf(1, 9, 4), list.toList())
        assertEquals(9, list[1])

        tailView.clear()
        assertEquals(listOf(1, 4), list.toList())
    }

    @Test
    fun atomicListKeepsSnapshotIteratorsAndStructuralEquality() {
        val list = AtomicList(listOf(1, 2, 3))
        val mutableList = AtomicMutableList(mutableListOf(1, 2, 3))

        assertEquals(list, mutableList)
        assertEquals(mutableList, list)
        assertEquals(list, listOf(1, 2, 3))
        assertEquals(listOf(1, 2, 3).hashCode(), list.hashCode())
        assertEquals(mutableList.hashCode(), list.hashCode())
        assertEquals("[1, 2, 3]", list.toString())
        assertNotEquals(list, AtomicList(listOf(1, 2)))

        assertEquals(listOf(1, 2, 3), list.toList())
        assertEquals(listOf(1, 2), list.subList(0, 2))
        assertFalse(list.isEmpty())
        assertTrue(AtomicList<Int>().isEmpty())
    }
}
