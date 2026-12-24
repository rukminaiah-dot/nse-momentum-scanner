package com.nsemomentum.paper

import java.net.URLEncoder
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

internal data class BreakoutHistory(val bars: List<Candle>, val note: String? = null)

/** Verify today's completed slots first. Older missing days cannot hide a valid opening range. */
internal suspend fun breakoutHistory(
    feed: CandleFeed, token: String, stock: Stock, now: Instant, cached: List<Candle> = emptyList()
): BreakoutHistory {
    val date = now.atZone(MarketSession.ZONE).toLocalDate()
    val exchange = stock.instrumentKey.substringBefore('_')
    val today = feed.session(token, date, exchange) ?: throw IllegalArgumentException("MARKET_CLOSED")
    require(today.isRegular()) { "UNSUPPORTED_SPECIAL_SESSION" }
    val expected = today.slots().filter { it.plusSeconds(900) <= now }
    require(expected.isNotEmpty()) { "NO_COMPLETED_MARKET_CANDLE" }
    val encoded = URLEncoder.encode(stock.instrumentKey, "UTF-8").replace("+", "%20")
    fun validDay(bars: List<Candle>, slots: List<Instant>): Boolean =
        bars.all { PaperStrategy.validCandle(it) && it.timestamp in slots } &&
            bars.map { it.timestamp }.distinct().size == bars.size
    fun complete(bars: List<Candle>, slots: List<Instant>): Boolean =
        validDay(bars, slots) && bars.map { it.timestamp }.toSet() == slots.toSet()
    val savedToday = cached.filter { it.timestamp in expected }
    val current = if (complete(savedToday, expected)) savedToday else {
        val raw = feed.candles(token, "/v3/historical-candle/intraday/$encoded/minutes/15")
        require(validDay(raw, today.slots())) { "INVALID_INTRADAY_CANDLES" }
        val completed = raw.filter { it.timestamp in expected }
        if (!complete(completed, expected)) HistoryDiagnostics.day("BREAKOUT_INTRADAY_BLOCKED", today, completed, stock.symbol, expected = expected.toSet())
        require(complete(completed, expected)) { "MISSING_COMPLETED_15M_CANDLE" }
        completed
    }.sortedBy { it.timestamp }

    // Three recent verified sessions provide enough warm-up for the custom 35-bar scalper.
    // Preserve a contiguous suffix: a missing intervening trading session breaks the warm-up.
    val sessions = mutableListOf<MarketSession>()
    return try {
        withTimeoutOrNull(20_000) {
            var prior = date.minusDays(1)
            repeat(14) {
                if (sessions.size < 3) {
                    feed.session(token, prior, exchange)?.let {
                        require(it.hasVerifiedSlots()) { "UNVERIFIED_MARKET_CALENDAR" }
                        sessions += it
                    }
                    prior = prior.minusDays(1)
                }
            }
            require(sessions.size == 3) { "UNVERIFIED_MARKET_CALENDAR" }
            fun day(bars: List<Candle>, session: MarketSession) = bars.filter {
                it.timestamp.atZone(MarketSession.ZONE).toLocalDate() == session.date
            }
            val history = if (sessions.all { complete(day(cached, it), it.slots()) }) cached else {
                val start = sessions.minOf { it.date }
                val end = sessions.maxOf { it.date }
                val fetched = feed.candles(token, "/v3/historical-candle/$encoded/minutes/15/$end/$start")
                require(fetched.all { it.timestamp.atZone(MarketSession.ZONE).toLocalDate() in start..end }) { "INVALID_CANDLE_DATE" }
                recoverSessionHistory(feed, token, encoded, sessions, fetched, cached, stock.symbol)
            }
            val recent = mutableListOf<Candle>()
            val missing = sessions.firstOrNull { session ->
                val bars = day(history, session)
                if (complete(bars, session.slots())) { recent += bars; false } else true
            }
            val note = missing?.let { "Older history incomplete for ${it.date} · using ${recent.size + current.size} verified recent candles" }
            DiagnosticLog.event("BREAKOUT_HISTORY", if (missing == null) "READY" else "RECENT_HISTORY_ONLY",
                "bars=${recent.size + current.size}", stock.symbol)
            BreakoutHistory((recent + current).sortedBy { it.timestamp }, note)
        } ?: BreakoutHistory(current, "Older history lookup timed out · using ${current.size} verified candles from today")
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        val code = DiagnosticLog.errorCode(error)
        DiagnosticLog.event("BREAKOUT_HISTORY", code, "currentBars=${current.size}", stock.symbol)
        BreakoutHistory(current, "Older history unavailable ($code) · using ${current.size} verified candles from today")
    }
}
