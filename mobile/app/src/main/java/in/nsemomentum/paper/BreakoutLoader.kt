package com.nsemomentum.paper

import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

internal data class BreakoutStock(
    val stock: Stock,
    val bars: List<Candle>,
    val error: String? = null,
    val loading: Boolean = false,
    val historyNote: String? = null
)

/** One refresh shares verified calendar replies, including closed days, across stocks. */
internal suspend fun loadBreakoutStocks(
    stocks: List<Stock>,
    feed: CandleFeed,
    timeoutMillis: Long = 60_000,
    load: suspend (CandleFeed, Stock) -> BreakoutHistory,
    onRow: suspend (BreakoutStock) -> Unit
) = coroutineScope {
    val calendars = mutableMapOf<Pair<LocalDate, String>, MarketSession?>()
    val calendarLock = Mutex()
    val shared = object : CandleFeed by feed {
        override suspend fun session(token: String, date: LocalDate): MarketSession? = session(token, date, "NSE")
        override suspend fun session(token: String, date: LocalDate, exchange: String): MarketSession? = calendarLock.withLock {
            val key = date to exchange
            if (!calendars.containsKey(key)) calendars[key] = feed.session(token, date, exchange)
            calendars[key]
        }
    }
    val permits = Semaphore(4)
    stocks.map { stock ->
        async {
            permits.withPermit {
                val row = try {
                    val bars = withTimeoutOrNull(timeoutMillis) { load(shared, stock) }
                    if (bars == null) BreakoutStock(stock, emptyList(), "STOCK_LOAD_TIMED_OUT")
                    else BreakoutStock(stock, bars.bars, historyNote = bars.note)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    BreakoutStock(stock, emptyList(), DiagnosticLog.errorCode(error))
                }
                onRow(row)
            }
        }
    }.awaitAll()
}
