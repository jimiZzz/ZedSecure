package dev.cluvex.zedsecure.core

import java.text.BreakIterator
import java.util.Locale
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Formatting helpers for Android 16 promoted notification chips (`setShortCriticalText`).
 * Keeps labels concise (<= 7 graphemes, no bidi isolate chars) so OEM capsules like
 * HyperOS Super Island stay clear of the camera cutout, preserves distinguishing server
 * numbers and flag emojis, and guarantees readable chip tint contrast under white text.
 */
internal object NotifChipText {
    const val MAX_CHARS = 7
    const val MAX_NAME_CHARS = 6
    private const val MIN_WHITE_CONTRAST = 4.5
    private const val OPAQUE_ALPHA = 0xFF shl 24

    fun compactSpeed(bytesPerSecond: Long): String =
        if (bytesPerSecond <= 0L) "0K" else compactSize(bytesPerSecond)

    fun compactSize(value: Long): String {
        val n = value.coerceAtLeast(0L)
        return when {
            n < 1_024L -> "${n}B"
            n < 1_048_576L -> formatUnit(n, 1_024L, 'K', decimalBelow = 10L, maxWhole = 999L)
            n < 1_073_741_824L -> formatUnit(n, 1_048_576L, 'M', decimalBelow = 100L, maxWhole = 999L)
            else -> formatUnit(n, 1_073_741_824L, 'G', decimalBelow = 100L, maxWhole = Long.MAX_VALUE)
        }
    }

    private fun formatUnit(n: Long, divisor: Long, unit: Char, decimalBelow: Long, maxWhole: Long): String {
        if (n < divisor * decimalBelow) {
            val tenths = (n * 10L + divisor / 2L) / divisor
            if (tenths < decimalBelow * 10L) {
                return "${tenths / 10L}.${tenths % 10L}$unit"
            }
        }
        val whole = (n / divisor + if (n % divisor >= divisor / 2L) 1L else 0L).coerceAtMost(maxWhole)
        return "$whole$unit"
    }

    fun compactElapsed(connectedAtMs: Long, nowMs: Long): String {
        if (connectedAtMs <= 0L) return "0s"
        val s = ((nowMs - connectedAtMs) / 1_000L).coerceAtLeast(0L)
        return when {
            s < 60L -> "${s}s"
            s < 3_600L -> "${s / 60L}m"
            s < 86_400L -> "${s / 3_600L}h"
            else -> "${s / 86_400L}d"
        }
    }

    /**
     * Compacts a server/profile name for narrow status-bar chips:
     * drops generic leading words (e.g. "Server", "سرور") when more specific text follows,
     * and preserves a short trailing index (e.g. "01", "2") when truncating long names.
     */
    fun compactName(raw: String, fallback: String, maxChars: Int = MAX_NAME_CHARS): String {
        val base = stripGenericPrefix(sanitize(raw, normalizeSeparators = true))
            .ifEmpty { sanitize(fallback) }
        if (graphemeCount(base) <= maxChars) return base

        val tail = trailingIndex(base)
        if (tail != null && tail.length <= 2) {
            val headBudget = (maxChars - tail.length - 1).coerceAtLeast(1)
            val headSource = base.substring(0, base.length - tail.length).trimEnd(' ', '#', '-')
            if (headSource.isNotEmpty()) {
                val joined = "$headSource$tail"
                if (graphemeCount(joined) <= maxChars) return joined
                val head = takeGraphemes(headSource, headBudget)
                    .trimEnd(' ', '#', '-', '_', '|', '•', '·')
                if (head.isNotEmpty()) {
                    val combined = "$head…$tail"
                    if (graphemeCount(combined) <= maxChars) return combined
                }
            }
        }
        return clamp(base, fallback, maxChars)
    }

    fun clamp(raw: String, fallback: String, maxChars: Int = MAX_CHARS): String {
        val cleaned = sanitize(raw).ifEmpty { sanitize(fallback) }
        val limit = maxChars.coerceAtLeast(2)
        if (graphemeCount(cleaned) <= limit) return cleaned
        return takeGraphemes(cleaned, limit - 1).trimEnd() + "…"
    }

    fun safeColor(accent: Int, deepFallback: Int): Int {
        if (contrastWithWhite(accent) >= MIN_WHITE_CONTRAST) return accent or OPAQUE_ALPHA
        if (contrastWithWhite(deepFallback) >= MIN_WHITE_CONTRAST) return deepFallback or OPAQUE_ALPHA
        return darkenForWhiteText(accent)
    }

    internal fun contrastWithWhite(argb: Int): Double = 1.05 / (luminance(argb) + 0.05)

    private fun stripGenericPrefix(text: String): String {
        var s = text
        while (true) {
            val space = s.indexOf(' ')
            if (space <= 0) return s
            val first = s.substring(0, space).lowercase(Locale.ROOT)
            val rest = s.substring(space + 1).trimStart()
            if (rest.isEmpty() || !isGenericPrefix(first)) return s
            s = rest
        }
    }

    private fun isGenericPrefix(word: String): Boolean = when (word) {
        "server", "config", "profile", "node", "vpn", "edge", "fast",
        "سرور", "کانفیگ", "پروفایل", "فست", "سریع",
        -> true
        else -> false
    }

    private fun trailingIndex(text: String): String? {
        var i = text.length
        while (i > 0 && isChipDigit(text[i - 1])) i--
        val len = text.length - i
        if (len !in 1..2) return null
        val digits = text.substring(i)
        return if (i > 0 && (text[i - 1] == ' ' || text[i - 1] == '#' || text[i - 1] == '-')) digits else null
    }

    private fun isChipDigit(ch: Char): Boolean =
        ch in '0'..'9' || ch in '\u06F0'..'\u06F9' || ch in '\u0660'..'\u0669'

    private fun graphemeCount(text: String): Int {
        val iter = BreakIterator.getCharacterInstance(Locale.ROOT)
        iter.setText(text)
        var n = 0
        while (iter.next() != BreakIterator.DONE) n++
        return n
    }

    private fun takeGraphemes(text: String, maxCount: Int): String {
        if (maxCount <= 0) return ""
        val iter = BreakIterator.getCharacterInstance(Locale.ROOT)
        iter.setText(text)
        var n = 0
        var end = 0
        var next = iter.next()
        while (next != BreakIterator.DONE) {
            n++
            end = next
            if (n >= maxCount) return text.substring(0, end)
            next = iter.next()
        }
        return text
    }

    private fun sanitize(input: String, normalizeSeparators: Boolean = false): String {
        val out = StringBuilder(input.length)
        var pendingSpace = false
        for (ch in input) {
            if (isBidiControl(ch)) continue
            val isSep = ch.isWhitespace() || (normalizeSeparators && (ch == '_' || ch == '|' || ch == '•' || ch == '·'))
            if (isSep) {
                if (out.isNotEmpty()) pendingSpace = true
            } else {
                if (pendingSpace) {
                    out.append(' ')
                    pendingSpace = false
                }
                out.append(ch)
            }
        }
        return out.toString()
    }

    private fun isBidiControl(ch: Char): Boolean = when (ch) {
        '\u061C', '\u200E', '\u200F', in '\u202A'..'\u202E', in '\u2066'..'\u2069' -> true
        else -> false
    }

    // Binary search finds the brightest shade of the user's accent that still meets 4.5:1 on white.
    private fun darkenForWhiteText(argb: Int): Int {
        val r0 = (argb ushr 16) and 0xFF
        val g0 = (argb ushr 8) and 0xFF
        val b0 = argb and 0xFF
        var lo = 0.0
        var hi = 1.0
        var best = 0xFF1F1F1F.toInt()
        repeat(10) {
            val mid = (lo + hi) * 0.5
            val r = (r0 * mid).roundToInt().coerceIn(0, 255)
            val g = (g0 * mid).roundToInt().coerceIn(0, 255)
            val b = (b0 * mid).roundToInt().coerceIn(0, 255)
            val color = OPAQUE_ALPHA or (r shl 16) or (g shl 8) or b
            if (contrastWithWhite(color) >= MIN_WHITE_CONTRAST) {
                best = color
                lo = mid
            } else {
                hi = mid
            }
        }
        return best
    }

    private fun luminance(argb: Int): Double {
        fun ch(v: Int): Double {
            val c = v / 255.0
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * ch((argb ushr 16) and 0xFF) +
            0.7152 * ch((argb ushr 8) and 0xFF) +
            0.0722 * ch(argb and 0xFF)
    }
}
