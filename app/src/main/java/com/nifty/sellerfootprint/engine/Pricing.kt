package com.nifty.sellerfootprint.engine

import com.nifty.sellerfootprint.model.OptionSide
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Black-Scholes helpers. They turn settlement prices into implied volatility and delta, which
 * replaces the old hand-tuned moneyness formula.
 */
object Pricing {

    const val RISK_FREE_RATE = 0.065

    /** Standard normal CDF (Abramowitz & Stegun 26.2.17, error below 1e-7). */
    fun normCdf(x: Double): Double {
        val t = 1.0 / (1.0 + 0.2316419 * abs(x))
        val density = 0.3989422804014327 * exp(-x * x / 2.0)
        val poly = t * (0.319381530 + t * (-0.356563782 + t * (1.781477937 + t * (-1.821255978 + t * 1.330274429))))
        val tail = density * poly
        return if (x >= 0.0) 1.0 - tail else tail
    }

    fun intrinsic(side: OptionSide, spot: Double, strike: Double): Double = when (side) {
        OptionSide.CE -> maxOf(0.0, spot - strike)
        OptionSide.PE -> maxOf(0.0, strike - spot)
    }

    fun price(side: OptionSide, spot: Double, strike: Double, years: Double, vol: Double): Double {
        if (years <= 0.0 || vol <= 0.0) return intrinsic(side, spot, strike)
        val sqrtT = sqrt(years)
        val d1 = (ln(spot / strike) + (RISK_FREE_RATE + 0.5 * vol * vol) * years) / (vol * sqrtT)
        val d2 = d1 - vol * sqrtT
        val discount = exp(-RISK_FREE_RATE * years)
        return when (side) {
            OptionSide.CE -> spot * normCdf(d1) - strike * discount * normCdf(d2)
            OptionSide.PE -> strike * discount * normCdf(-d2) - spot * normCdf(-d1)
        }
    }

    fun delta(side: OptionSide, spot: Double, strike: Double, years: Double, vol: Double): Double {
        if (years <= 0.0 || vol <= 0.0) {
            return when (side) {
                OptionSide.CE -> if (spot > strike) 1.0 else 0.0
                OptionSide.PE -> if (spot < strike) -1.0 else 0.0
            }
        }
        val sqrtT = sqrt(years)
        val d1 = (ln(spot / strike) + (RISK_FREE_RATE + 0.5 * vol * vol) * years) / (vol * sqrtT)
        return when (side) {
            OptionSide.CE -> normCdf(d1)
            OptionSide.PE -> normCdf(d1) - 1.0
        }
    }

    /** Bisection implied volatility. Returns null when the price is not explainable (for example, deep OTM rounding). */
    fun impliedVol(side: OptionSide, spot: Double, strike: Double, years: Double, marketPrice: Double): Double? {
        if (years <= 0.0 || marketPrice <= 0.0 || spot <= 0.0 || strike <= 0.0) return null
        if (marketPrice < intrinsic(side, spot, strike) - 0.05) return null
        var low = 0.001
        var high = 3.0
        if (price(side, spot, strike, years, high) < marketPrice) return null
        repeat(70) {
            val mid = 0.5 * (low + high)
            if (price(side, spot, strike, years, mid) > marketPrice) high = mid else low = mid
        }
        val iv = 0.5 * (low + high)
        return if (iv in 0.02..2.0) iv else null
    }
}
