package com.past9.phoneaos.checkout

/**
 * Shared minor-unit formatting for checkout quotes, cards and receipts. Amounts are always stored in the
 * currency's smallest unit: 2 decimals for most currencies, 0 for JPY/KRW/VND/CLP/ISK and other zero-decimal
 * currencies, and 3 for BHD/JOD/KWD/OMR/TND (and IQD/LYD). Display never assumes cents.
 */
object MoneyFormat {
    private val ZERO_DECIMAL = setOf(
        "JPY", "KRW", "VND", "CLP", "ISK",
        "BIF", "DJF", "GNF", "KMF", "PYG", "RWF", "UGX", "VUV", "XAF", "XOF", "XPF",
    )
    private val THREE_DECIMAL = setOf("BHD", "JOD", "KWD", "OMR", "TND", "IQD", "LYD")

    fun minorExponent(currency: String?): Int {
        val code = currency?.trim()?.uppercase(java.util.Locale.US).orEmpty()
        return when (code) {
            in ZERO_DECIMAL -> 0
            in THREE_DECIMAL -> 3
            else -> 2
        }
    }

    /** Formats minor units as a plain decimal string in [currency]'s exponent (no currency code, no grouping). */
    fun formatAmount(minorUnits: Int, currency: String?): String {
        val exponent = minorExponent(currency)
        val negative = minorUnits < 0
        val abs = kotlin.math.abs(minorUnits.toLong())
        val sign = if (negative) "-" else ""
        if (exponent == 0) return "$sign$abs"
        var scale = 1L
        repeat(exponent) { scale *= 10 }
        val whole = abs / scale
        val frac = abs % scale
        return "$sign$whole.${frac.toString().padStart(exponent, '0')}"
    }

    /** Formats minor units with the ISO currency code, e.g. "129.90 BRL", "500 JPY", "12.345 BHD". */
    fun formatMoney(minorUnits: Int, currency: String?): String {
        val code = currency?.trim()?.uppercase(java.util.Locale.US).orEmpty()
        val amount = formatAmount(minorUnits, code)
        return if (code.isEmpty()) amount else "$amount $code"
    }
}
