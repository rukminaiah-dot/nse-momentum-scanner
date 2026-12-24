package com.nsemomentum.paper

import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test

class BreakoutLoaderTest {
    private val stocks = listOf(Stock("FAST", "NSE_EQ|FAST"), Stock("SLOW", "NSE_EQ|SLOW"))
    private val date = LocalDate.parse("2026-12-23")
    private fun regular(day: LocalDate) = MarketSession(day,
        day.atTime(9,15).atZone(MarketSession.ZONE).toInstant(),
        day.atTime(15,30).atZone(MarketSession.ZONE).toInstant())
    private fun feed(read: (LocalDate) -> MarketSession? = { regular(it) }) = object : CandleFeed {
        override suspend fun candles(token: String, path: String) = emptyList<Candle>()
        override suspend fun session(token: String, date: LocalDate): MarketSession? = read(date)
    }

    @Test fun firstResultIsPublishedBeforeSlowStockCompletes() = runBlocking {
        withTimeout(2000) {
            val release = CompletableDeferred<Unit>()
            val first = CompletableDeferred<Unit>()
            val rows = mutableListOf<BreakoutStock>()
            val job = async {
                loadBreakoutStocks(stocks, feed(), load = { _, stock ->
                    if (stock.symbol == "SLOW") release.await()
                    BreakoutHistory(emptyList())
                }, onRow = { rows += it; if (it.stock.symbol == "FAST") first.complete(Unit) })
            }
            first.await()
            assertEquals(listOf("FAST"), rows.map { it.stock.symbol })
            release.complete(Unit)
            job.await()
            assertEquals(2, rows.size)
        }
    }

    @Test fun calendarRepliesIncludingClosedDaysAreSharedAcrossStocks() = runBlocking {
        var calls = 0
        val underlying = feed { day -> calls++; if (day == date) regular(day) else null }
        loadBreakoutStocks(stocks, underlying, load = { shared, _ ->
            assertNotNull(shared.session("test", date, "NSE"))
            assertNull(shared.session("test", date.minusDays(1), "NSE"))
            assertNull(shared.session("test", date.minusDays(1), "NSE"))
            BreakoutHistory(emptyList())
        }, onRow = {})
        assertEquals(2, calls)
    }

    @Test fun slowStockTimesOutAndDoesNotDiscardOtherResult() = runBlocking {
        val rows = mutableListOf<BreakoutStock>()
        loadBreakoutStocks(stocks, feed(), timeoutMillis = 30, load = { _, stock ->
            if (stock.symbol == "SLOW") delay(1000)
            BreakoutHistory(emptyList())
        }, onRow = { rows += it })
        assertNull(rows.single { it.stock.symbol == "FAST" }.error)
        assertEquals("STOCK_LOAD_TIMED_OUT", rows.single { it.stock.symbol == "SLOW" }.error)
    }

    @Test fun parentCancellationDoesNotBecomeAStockFailure() = runBlocking {
        val rows = mutableListOf<BreakoutStock>()
        withTimeoutOrNull(30) {
            loadBreakoutStocks(stocks, feed(), timeoutMillis = 1000, load = { _, _ ->
                delay(1000)
                BreakoutHistory(emptyList())
            }, onRow = { rows += it })
        }
        assertTrue(rows.isEmpty())
    }

    @Test fun feedFailureIsReportedPerStockWithoutHidingOtherRows() = runBlocking {
        val rows = mutableListOf<BreakoutStock>()
        loadBreakoutStocks(stocks, feed(), load = { _, stock ->
            if (stock.symbol == "SLOW") throw java.io.IOException("UPSTOX_AUTH_REQUIRED")
            BreakoutHistory(emptyList())
        }, onRow = { rows += it })
        assertEquals("UPSTOX_AUTH_REQUIRED", rows.single { it.stock.symbol == "SLOW" }.error)
        assertNull(rows.single { it.stock.symbol == "FAST" }.error)
    }
}
