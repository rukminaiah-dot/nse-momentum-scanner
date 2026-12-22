package com.nsemomentum.paper

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class BreakoutIndicatorsTest {
    private val start = Instant.parse("2026-12-22T03:45:00Z")
    private fun bar(slot: Int, close: Double = 100.0, high: Double = 102.0, low: Double = 98.0) =
        Candle(start.plusSeconds(slot*900L), 100.0, high, low, close, 1000.0)
    private fun at(slot: Int) = start.plusSeconds((slot+1)*900L+1)

    @Test fun openingRangeRequiresLaterCloseAndResetsEachSession() {
        val opening = bar(0)
        assertEquals("WAIT", BreakoutIndicators.evaluate(BreakoutKind.ORB, listOf(opening), at(0)).signal)
        val rows = listOf(opening, bar(1,103.0,104.0))
        assertEquals("BULLISH", BreakoutIndicators.evaluate(BreakoutKind.ORB, rows, at(1)).signal)
        assertEquals("STALE", BreakoutIndicators.evaluate(BreakoutKind.ORB, rows, at(1).plusSeconds(86400)).signal)
    }
    @Test fun missingDuplicateAndIncompleteCandlesAreBlocked() {
        for (rows in listOf(listOf(bar(0),bar(0)), listOf(bar(0),bar(2))))
            assertEquals("UNAVAILABLE", BreakoutIndicators.evaluate(BreakoutKind.DARVAS, rows, at(2)).signal)
        assertEquals("UNAVAILABLE", BreakoutIndicators.evaluate(BreakoutKind.ORB, listOf(bar(0)), start).signal)
    }
    @Test fun darvasBoxIsConfirmedBeforeTheBreakoutCandle() {
        val rows = (0..7).map { i -> when(i) {
            3 -> bar(i, high=105.0)
            7 -> bar(i, close=106.0, high=107.0)
            else -> bar(i)
        } }
        assertEquals("BULLISH", BreakoutIndicators.evaluate(BreakoutKind.DARVAS, rows, at(7)).signal)
        assertEquals(105.0, BreakoutIndicators.evaluate(BreakoutKind.DARVAS, rows, at(7)).upper!!, 0.0)
    }
    @Test fun fractalsRequireBothRightHandConfirmationCandles() {
        val rows = (0..5).map { i -> if (i==2) bar(i,high=105.0,low=95.0) else bar(i) }
        val reading = BreakoutIndicators.evaluate(BreakoutKind.FRACTAL, rows, at(5))
        assertEquals(105.0, reading.upper!!, 0.0)
        assertEquals(95.0, reading.lower!!, 0.0)
        assertNull(BreakoutIndicators.evaluate(BreakoutKind.FRACTAL,rows.take(4),at(3)).upper)
    }
}
