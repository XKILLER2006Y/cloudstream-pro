package com.lagradost.cloudstream3.utils

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

class JsInterpreterAllocationBoundsTest {

    private fun num(code: String): Double = evalJsInternal(code) as? Double ?: Double.NaN

    private fun str(code: String): String = jsValueToString(evalJsInternal(code))

    @Test
    fun arrayConstructorRejectsOversizedLengthAsScriptVisibleRangeError() {
        val overflow = str(
            "var m=''; try { new Array(2147483647) } catch (e) { m = e; } m"
        )
        assertEquals("RangeError: Invalid array length", overflow)

        val overBoundary = str(
            "var m=''; try { new Array(${JS_MAX_ARRAY_LENGTH + 1}) } catch (e) { m = e; } m"
        )
        assertEquals("RangeError: Invalid array length", overBoundary)
    }

    @Test
    fun arrayConstructorAcceptsExactMaximumLength() {
        assertEquals(
            JS_MAX_ARRAY_LENGTH.toDouble(),
            num("new Array($JS_MAX_ARRAY_LENGTH).length"),
        )
    }

    @Test
    fun arrayAllocationIsChargedToInstructionBudget() {
        assertEquals(
            Unit,
            evalJsInternal(
                "new Array(1000).length",
                maxExecutionTime = 60.seconds,
                maxInstructions = 100,
            ),
        )
    }

    @Test
    fun cumulativeArrayAllocationBudgetStopsRepeatedAllocations() {
        val code = "var i=0; while(i<10){ new Array(900000); i++; } i"
        assertEquals(Unit, evalJsInternal(code, maxExecutionTime = 60.seconds))
    }

    @Test
    fun arrayGrowthRejectsLengthAndIndexPastLimit() {
        val lengthFailure = str(
            "var a=[]; var m=''; try { a.length=${JS_MAX_ARRAY_LENGTH + 1} } catch (e) { m=e; } m"
        )
        assertEquals("RangeError: Invalid array length", lengthFailure)

        val indexFailure = str(
            "var a=[]; var m=''; try { a[$JS_MAX_ARRAY_LENGTH]=1 } catch (e) { m=e; } m"
        )
        assertEquals("RangeError: Invalid array length", indexFailure)

        val pushFailure = str(
            "var a=new Array($JS_MAX_ARRAY_LENGTH); var m=''; try { a.push(1) } catch (e) { m=e; } m"
        )
        assertEquals("RangeError: Invalid array length", pushFailure)
    }

    @Test
    fun splitCapsPartCountBeforeAllocatingAndAllowsExactMaximum() {
        val exactMaximum = num(
            "'a'.repeat(${JS_MAX_ARRAY_LENGTH - 1}).split('a').length"
        )
        assertEquals(JS_MAX_ARRAY_LENGTH.toDouble(), exactMaximum)

        val nonEmptyFailure = str(
            "var m=''; try { 'a'.repeat($JS_MAX_ARRAY_LENGTH).split('a') } catch (e) { m=e; } m"
        )
        assertEquals("RangeError: Invalid array length", nonEmptyFailure)

        val emptySeparatorFailure = str(
            "var m=''; try { 'a'.repeat(${JS_MAX_ARRAY_LENGTH + 1}).split('') } catch (e) { m=e; } m"
        )
        assertEquals("RangeError: Invalid array length", emptySeparatorFailure)
    }

    @Test
    fun repeatRejectsOversizedResultAndInvalidCounts() {
        val tooLong = str(
            "var m=''; try { 'a'.repeat(${JS_MAX_STRING_LENGTH + 1}) } catch (e) { m=e; } m"
        )
        assertEquals("RangeError: Invalid string length", tooLong)

        val productTooLong = str(
            "var m=''; try { 'ab'.repeat(2000001) } catch (e) { m=e; } m"
        )
        assertEquals("RangeError: Invalid string length", productTooLong)

        val infinite = str(
            "var m=''; try { 'a'.repeat(1/0) } catch (e) { m=e; } m"
        )
        assertEquals("RangeError: Invalid string length", infinite)

        assertEquals("", str("''.repeat(${JS_MAX_STRING_LENGTH})"))
        assertEquals("", str("'a'.repeat(-1)"))
    }

    @Test
    fun padRejectsOversizedTargetAndPreservesEmptyPadSemantics() {
        val startTooLong = str(
            "var m=''; try { '5'.padStart(${JS_MAX_STRING_LENGTH + 1},'0') } catch (e) { m=e; } m"
        )
        assertEquals("RangeError: Invalid string length", startTooLong)

        val endInfinite = str(
            "var m=''; try { '5'.padEnd(1/0,'0') } catch (e) { m=e; } m"
        )
        assertEquals("RangeError: Invalid string length", endInfinite)

        assertEquals("5", str("'5'.padStart(100,'')"))
        assertEquals("5", str("'5'.padEnd(100,'')"))
        assertEquals(
            JS_MAX_STRING_LENGTH.toDouble(),
            num("'5'.padStart($JS_MAX_STRING_LENGTH,'0').length"),
        )
    }

    @Test
    fun cumulativeStringAllocationBudgetStopsRepeatedRepeatAndPad() {
        assertEquals(4.0, num("var i=0; while(i<4){ 'a'.repeat(4000000); i++; } i"))
        assertEquals(
            Unit,
            evalJsInternal(
                "var i=0; while(i<5){ 'a'.repeat(4000000); i++; } i",
                maxExecutionTime = 60.seconds,
            ),
        )
        assertEquals(
            Unit,
            evalJsInternal(
                "var i=0; while(i<5){ 'a'.padEnd(4000000,'0'); i++; } i",
                maxExecutionTime = 60.seconds,
            ),
        )
        assertEquals(
            5.0,
            num("var i=0; while(i<5){ 'a'.padStart(4000000,''); i++; } i"),
        )
    }
}
