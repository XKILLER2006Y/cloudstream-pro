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
}
