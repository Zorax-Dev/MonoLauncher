// Portions adapted from curbox-android (GPL-3.0-or-later) for offline use in MonoLauncher.
package app.olauncher.reducers

import java.math.BigDecimal
import java.net.URLDecoder
import java.util.Calendar
import java.util.Locale
import kotlin.random.Random

object ScheduleMatcher {
    fun isWithinWindow(currentMinutes: Int, window: TimeWindow): Boolean {
        val m = ((currentMinutes % 1440) + 1440) % 1440
        val start = ((window.startMinutes % 1440) + 1440) % 1440
        val end = ((window.endMinutes % 1440) + 1440) % 1440
        if (start == end) return true
        return if (start < end) m in start until end else (m >= start || m < end)
    }

    fun formatMinutes(minutes: Int): String {
        val m = ((minutes % 1440) + 1440) % 1440
        return String.format(Locale.US, "%02d:%02d", m / 60, m % 60)
    }

    fun formatWindow(window: TimeWindow): String =
        "${formatMinutes(window.startMinutes)}–${formatMinutes(window.endMinutes)}"

    fun parseTimeList(raw: String): List<Int> =
        raw.split(',', ';', '\n', ' ')
            .mapNotNull { token ->
                val parts = token.trim().split(':')
                if (parts.size != 2) return@mapNotNull null
                val h = parts[0].toIntOrNull() ?: return@mapNotNull null
                val min = parts[1].toIntOrNull() ?: return@mapNotNull null
                if (h in 0..23 && min in 0..59) h * 60 + min else null
            }
            .distinct()
            .sorted()

    fun nextDeliveryAtMs(nowMs: Long, deliveryMinutes: List<Int>): Long? {
        if (deliveryMinutes.isEmpty()) return null
        val sorted = deliveryMinutes.map { ((it % 1440) + 1440) % 1440 }.distinct().sorted()
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val nowMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val nextToday = sorted.firstOrNull { it > nowMin }
        if (nextToday != null) {
            cal.set(Calendar.HOUR_OF_DAY, nextToday / 60)
            cal.set(Calendar.MINUTE, nextToday % 60)
        } else {
            val first = sorted.first()
            cal.add(Calendar.DAY_OF_YEAR, 1)
            cal.set(Calendar.HOUR_OF_DAY, first / 60)
            cal.set(Calendar.MINUTE, first % 60)
        }
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    fun lastDeliveryAtMs(nowMs: Long, deliveryMinutes: List<Int>): Long? {
        if (deliveryMinutes.isEmpty()) return null
        val sorted = deliveryMinutes.map { ((it % 1440) + 1440) % 1440 }.distinct().sorted()
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val nowMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val prevToday = sorted.lastOrNull { it <= nowMin }
        if (prevToday != null) {
            cal.set(Calendar.HOUR_OF_DAY, prevToday / 60)
            cal.set(Calendar.MINUTE, prevToday % 60)
        } else {
            val last = sorted.last()
            cal.add(Calendar.DAY_OF_YEAR, -1)
            cal.set(Calendar.HOUR_OF_DAY, last / 60)
            cal.set(Calendar.MINUTE, last % 60)
        }
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }
}

class CompiledKeywords internal constructor(
    private val regexes: List<Regex>,
    private val prefixes: Array<String>,
    private val paths: Array<String>,
    private val words: List<String>,
) {
    val isEmpty: Boolean get() = regexes.isEmpty() && prefixes.isEmpty() && paths.isEmpty()

    fun matches(urlIdentifier: String, plainWordsMatchAnywhere: Boolean = true): Boolean {
        if (isEmpty || urlIdentifier.isBlank()) return false
        val url = KeywordMatcher.normalize(urlIdentifier)
        if (regexes.any { it.containsMatchIn(url) }) return true
        if (hasPrefixOf(prefixes, url)) return true
        val pathStart = url.indexOf('/')
        if (pathStart >= 0 && hasPrefixOf(paths, url.substring(pathStart))) return true
        if (words.isEmpty()) return false
        if (plainWordsMatchAnywhere) {
            val decoded = runCatching { URLDecoder.decode(url, "UTF-8") }.getOrDefault(url)
            return words.any { decoded.contains(it) }
        }
        val labels = url.substringBefore('/').substringBefore('?').substringBefore('#').split('.')
        return words.any { it in labels }
    }

    private fun hasPrefixOf(sorted: Array<String>, text: String): Boolean {
        if (sorted.isEmpty()) return false
        for (end in 0..text.length) {
            if (end < text.length && text[end] != '/' && text[end] != '?' && text[end] != '#') continue
            if (sorted.binarySearch(text.substring(0, end)) >= 0) return true
        }
        return false
    }
}

object KeywordMatcher {
    fun compile(keywords: Iterable<String>): CompiledKeywords {
        val regexes = mutableListOf<Regex>()
        val prefixes = mutableListOf<String>()
        val paths = mutableListOf<String>()
        val words = mutableListOf<String>()
        for (input in keywords) {
            val keyword = input.trim()
            if (keyword.isEmpty()) continue
            when {
                keyword.startsWith("r:", ignoreCase = true) ->
                    runCatching { Regex(keyword.substring(2), RegexOption.IGNORE_CASE) }.getOrNull()
                        ?.let(regexes::add)
                keyword.contains('*') || keyword.contains('?') ->
                    regexes.add(wildcardToRegex(normalize(keyword)))
                else -> {
                    val literal = normalize(keyword)
                    if (literal.startsWith("/")) {
                        paths.add(literal)
                    } else {
                        prefixes.add(literal)
                        if (!literal.contains('.') && !literal.contains('/')) words.add(literal)
                    }
                }
            }
        }
        return CompiledKeywords(
            regexes = regexes,
            prefixes = prefixes.toTypedArray().apply { sort() },
            paths = paths.toTypedArray().apply { sort() },
            words = words,
        )
    }

    internal fun normalize(value: String): String = value
        .trim()
        .lowercase(Locale.ROOT)
        .removePrefix("https://")
        .removePrefix("http://")
        .removePrefix("www.")
        .trimEnd('/')

    private fun wildcardToRegex(pattern: String): Regex {
        val optionalSubdomain = pattern.startsWith("*.")
        val glob = if (optionalSubdomain) pattern.removePrefix("*.") else pattern
        val escaped = buildString {
            glob.forEach { ch ->
                append(
                    when (ch) {
                        '*' -> ".*"
                        '?' -> "."
                        else -> Regex.escape(ch.toString())
                    }
                )
            }
        }
        val prefix = when {
            optionalSubdomain -> "^(?:[^/]+\\.)?"
            pattern.startsWith("/") -> "^[^/]+"
            pattern.substringBefore('/').contains('.') -> "^"
            else -> ""
        }
        val suffix = if (optionalSubdomain && !pattern.contains('/')) "(?=$|[/?#])" else ""
        return Regex(prefix + escaped + suffix, RegexOption.IGNORE_CASE)
    }
}

data class MathProblem(val expression: String, val answer: BigDecimal)

data class MathResult(val correct: Boolean, val complete: Boolean, val solvedCount: Int)

class AdaptiveMathChallenge(
    private val random: Random = Random.Default,
    val requiredAnswers: Int = 3,
    startingDifficulty: Int = 3,
) {
    var solvedCount: Int = 0
        private set

    var difficulty: Int = startingDifficulty.coerceIn(1, 8)
        private set

    var currentProblem: MathProblem = createProblem()
        private set

    fun submit(answer: BigDecimal): MathResult {
        val ok = answer.compareTo(currentProblem.answer) == 0
        if (ok) {
            solvedCount++
            difficulty = (difficulty + 1).coerceAtMost(8)
        } else {
            difficulty = (difficulty - 1).coerceAtLeast(1)
        }
        val done = solvedCount >= requiredAnswers
        if (!done) currentProblem = createProblem()
        return MathResult(ok, done, solvedCount)
    }

    private fun createProblem(): MathProblem = when (difficulty) {
        1 -> addSub(2, 20)
        2 -> addSub(20, 100)
        3 -> mul(3, 13, 3, 13)
        4 -> mul(12, 26, 4, 15)
        5 -> multiStep()
        6 -> decimal()
        7 -> rootProblem()
        else -> squareMinusMul()
    }

    private fun addSub(lo: Int, hi: Int): MathProblem {
        val a = random.nextInt(lo, hi)
        val b = random.nextInt(lo / 2 + 1, a + 1)
        return if (random.nextBoolean()) {
            MathProblem("$a + $b", (a + b).toBigDecimal())
        } else {
            MathProblem("$a − $b", (a - b).toBigDecimal())
        }
    }

    private fun mul(aLo: Int, aHi: Int, bLo: Int, bHi: Int): MathProblem {
        val a = random.nextInt(aLo, aHi)
        val b = random.nextInt(bLo, bHi)
        return MathProblem("$a × $b", (a * b).toBigDecimal())
    }

    private fun multiStep(): MathProblem {
        val a = random.nextInt(8, 19)
        val b = random.nextInt(4, 12)
        val c = random.nextInt(10, 45)
        return if (random.nextBoolean()) {
            MathProblem("($a × $b) + $c", (a * b + c).toBigDecimal())
        } else {
            MathProblem("($a × $b) − $c", (a * b - c).toBigDecimal())
        }
    }

    private fun decimal(): MathProblem {
        var tenths = random.nextInt(11, 99)
        if (tenths % 10 == 0) tenths++
        val d = BigDecimal.valueOf(tenths.toLong(), 1)
        val m = random.nextInt(4, 15)
        return MathProblem("${d.toPlainString()} × $m", d.multiply(m.toBigDecimal()))
    }

    private fun rootProblem(): MathProblem {
        val root = random.nextInt(11, 35)
        val m = random.nextInt(4, 15)
        val c = random.nextInt(20, 120)
        return MathProblem("(√${root * root} × $m) + $c", (root * m + c).toBigDecimal())
    }

    private fun squareMinusMul(): MathProblem {
        val base = random.nextInt(13, 28)
        val a = random.nextInt(6, 15)
        val b = random.nextInt(4, 12)
        return MathProblem("$base² − ($a × $b)", (base * base - a * b).toBigDecimal())
    }
}

object UsageFormatter {
    fun formatDuration(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val totalMin = safe / 60_000L
        val h = totalMin / 60L
        val m = totalMin % 60L
        return when {
            h > 0 && m > 0 -> "${h}h ${m}m"
            h > 0 -> "${h}h"
            totalMin > 0 -> "${totalMin}m"
            safe >= 1000L -> "${safe / 1000L}s"
            else -> "0m"
        }
    }

    fun averageDrop(records: List<CravingRecord>): Int? {
        if (records.size < 3) return null
        return records.map { it.ratingBefore - it.ratingAfter }.average().toInt()
    }

    fun formatVsAverage(todayMs: Long, pastTotalsMs: List<Long>): String? {
        val active = pastTotalsMs.filter { it > 0L }
        if (active.isEmpty()) return null
        val avg = active.average()
        if (avg <= 0.0) return null
        val delta = todayMs - avg.toLong()
        val sign = if (delta >= 0) "+" else "−"
        return "$sign${formatDuration(kotlin.math.abs(delta))} vs avg"
    }
}

