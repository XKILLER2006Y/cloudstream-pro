package com.lagradost.cloudstream3.utils

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class M3u8AttributeListTest {

    @Test
    fun commasInsideQuotedValuesArePreserved() {
        val parsed = parseAttributeList(
            """METHOD=AES-128,URI="https://cdn.example.com/key,a,b.bin?x=1,2",IV=0x00000000000000000000000000000001,KEYFORMAT="identity""""
        )
        assertEquals("AES-128", parsed["METHOD"])
        assertEquals("https://cdn.example.com/key,a,b.bin?x=1,2", parsed["URI"])
        assertEquals("0x00000000000000000000000000000001", parsed["IV"])
        assertEquals("identity", parsed["KEYFORMAT"])
    }

    @Test
    fun quotedInitMapWithByteRangeIsParsed() {
        val parsed = parseAttributeList(
            """URI="init,part.mp4",BYTERANGE="64@32""""
        )
        assertEquals("init,part.mp4", parsed["URI"])
        assertEquals("64@32", parsed["BYTERANGE"])
    }

    @Test
    fun unquotedValuesEndAtTheNextCommaAndNamesAreNormalized() {
        val parsed = parseAttributeList(" method = AES-128 , uri = key.bin , iv=0x01 ")
        assertEquals("AES-128", parsed["METHOD"])
        assertEquals("key.bin", parsed["URI"])
        assertEquals("0x01", parsed["IV"])
        assertEquals(listOf("METHOD", "URI", "IV"), parsed.keys.toList())
    }

    @Test
    fun firstDuplicateWinsAndEscapedQuotesAreUnescaped() {
        val parsed = parseAttributeList(
            """URI="first,value",URI="second",NOTE="a \"quote\" and comma, here""""
        )
        assertEquals("first,value", parsed["URI"])
        assertEquals("a \"quote\" and comma, here", parsed["NOTE"])
        assertTrue(parseAttributeList("").isEmpty())
        assertEquals(mapOf("METHOD" to "NONE"), parseAttributeList("BROKEN,METHOD=NONE"))
    }
}
