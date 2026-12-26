package com.trading.common.strategy

import com.trading.common.config.TradingProperties
import com.trading.common.domain.Candle
import kotlin.math.max
import kotlin.math.min

class CombinedStrategy : TradingStrategy {
    override val name = "combined"
    override val minCandles = 21

    override suspend fun shouldBuy(
        candles: List<Candle>,
        currentPrice: Double,
        config: TradingProperties,
    ): Boolean {
        if (candles.size < minCandles) return false

        val targetPrice = Indicators.calculateTargetPrice(candles, config.kValue)
        if (targetPrice <= 0 || currentPrice <= targetPrice) return false

        val liveCandles = withTodayAt(candles, currentPrice)
        if (!Indicators.isMaUptrend(liveCandles, 5, 20)) return false

        val rsi = Indicators.calculateRsi(liveCandles, 14)
        return rsi in 30.0..70.0
    }

    // 저장소 일봉(1분봉 polling)과 REST 일봉(캐시)의 오늘 종가는 현재가보다 늦을 수 있다. 돌파와 같은 가격으로 지표를 계산한다.
    private fun withTodayAt(candles: List<Candle>, price: Double): List<Candle> {
        val today = candles.first()
        val live = today.copy(tradePrice = price, highPrice = max(today.highPrice, price), lowPrice = min(today.lowPrice, price))
        return listOf(live) + candles.drop(1)
    }
}
