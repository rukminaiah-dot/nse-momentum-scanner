package com.nsemomentum.paper

import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BreakoutHistoryTest {
    private val date = LocalDate.parse("2026-12-24")
    private val stock = Stock("TEST", "NSE_EQ|TEST")
    private fun session(day: LocalDate) = MarketSession(day,
        day.atTime(9,15).atZone(MarketSession.ZONE).toInstant(),
        day.atTime(15,30).atZone(MarketSession.ZONE).toInstant())
    private fun day(day: LocalDate) = session(day).slots().map { Candle(it,100.0,101.0,99.0,100.0,1000.0) }
    private val today = day(date).take(9)
    private val now = today.last().timestamp.plusSeconds(901)
    private fun feed(current: List<Candle> = today, history: List<Candle> = emptyList()) = object : CandleFeed {
        override suspend fun session(token: String, date: LocalDate): MarketSession = session(date)
        override suspend fun candles(token: String, path: String) = if (path.contains("/intraday/")) current else {
            val requested = path.substringAfterLast('/').let(LocalDate::parse)
            if (path.substringBeforeLast('/').substringAfterLast('/') == requested.toString())
                history.filter { it.timestamp.atZone(MarketSession.ZONE).toLocalDate() == requested }
            else history
        }
    }

    @Test fun missingTwentyDayBaselineDoesNotBlockTodaysOpeningRange() = runBlocking {
        val result = breakoutHistory(feed(), "test", stock, now)
        assertEquals(today, result.bars)
        assertNotNull(result.note)
        assertEquals("WAIT", BreakoutIndicators.evaluate(BreakoutKind.ORB, result.bars, now).signal)
        val scalper = BreakoutIndicators.evaluate(BreakoutKind.SCALPER, result.bars, now)
        assertEquals("WAIT", scalper.signal)
        assertTrue(scalper.reason.contains("35"))
    }

    @Test fun recentThreeDaysAreEnoughAndIncompleteOlderCacheIsIgnored() = runBlocking {
        val prior = (1L..3L).flatMap { day(date.minusDays(it)) }
        val oldPartial = day(date.minusDays(20)).take(1)
        val result = breakoutHistory(feed(history = prior), "test", stock, now, oldPartial)
        assertEquals(84, result.bars.size)
        assertNull(result.note)
        assertEquals("WAIT", BreakoutIndicators.evaluate(BreakoutKind.SCALPER, result.bars, now).signal)
    }

    @Test fun missingInterveningSessionCannotBeSkippedForWarmup() = runBlocking {
        val older = day(date.minusDays(2)) + day(date.minusDays(3))
        val result = breakoutHistory(feed(history = older), "test", stock, now)
        assertEquals(today, result.bars)
        assertTrue(result.note!!.contains(date.minusDays(1).toString()))
    }

    @Test fun fullVerifiedCachedRecentDaysRecoverAnEmptyHistoricalReply() = runBlocking {
        val cached = (1L..3L).flatMap { day(date.minusDays(it)) }
        val result = breakoutHistory(feed(), "test", stock, now, cached)
        assertEquals(84, result.bars.size)
        assertNull(result.note)
    }

    @Test fun missingDuplicateAndInvalidCurrentCandlesRemainBlocked() = runBlocking {
        val bad = listOf(today.drop(1), today + today.first(), today.mapIndexed { i, b -> if (i == 2) b.copy(high = 0.0) else b })
        for (bars in bad) {
            try { breakoutHistory(feed(current = bars), "test", stock, now); fail("Invalid current history accepted") }
            catch (error: IllegalArgumentException) {
                assertTrue(error.message in setOf("INVALID_INTRADAY_CANDLES", "MISSING_COMPLETED_15M_CANDLE"))
            }
        }
    }

    @Test fun incompleteLiveCandleIsExcludedAndPriorInvalidPayloadCannotContaminateToday() = runBlocking {
        val inProgress = day(date)[9]
        val prior = day(date.minusDays(1))
        val result = breakoutHistory(feed(current = today + inProgress, history = prior + prior.first()), "test", stock, now)
        assertEquals(today, result.bars)
        assertFalse(result.bars.any { it.timestamp == inProgress.timestamp })
        assertTrue(result.note!!.contains("INVALID_HISTORY_CANDLES"))
    }

    @Test fun closedOrUnstartedSessionsCannotProduceCurrentSignals() = runBlocking {
        try { breakoutHistory(feed(), "test", stock, session(date).start); fail("Accepted no completed candles") }
        catch (error: IllegalArgumentException) { assertEquals("NO_COMPLETED_MARKET_CANDLE", error.message) }
    }
}
