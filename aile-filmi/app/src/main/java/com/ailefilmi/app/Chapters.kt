package com.ailefilmi.app

import java.util.Calendar
import java.util.TimeZone

object Chapters {
    private val MONTHS = arrayOf(
        "Ocak", "Şubat", "Mart", "Nisan", "Mayıs", "Haziran",
        "Temmuz", "Ağustos", "Eylül", "Ekim", "Kasım", "Aralık",
    )
    const val UNKNOWN_TITLE = "Tarihi belirsiz anılar"

    /** Tarihi bilinenleri zamana göre sıralar, bilinmeyenleri seçim sırasıyla sona ekler. */
    fun sort(clips: List<Clip>): List<Clip> {
        val known = clips.filter { it.timeMs >= 0 }.sortedBy { it.timeMs }
        return known + clips.filter { it.timeMs < 0 }
    }

    /**
     * Zaman sırasındaki yakın kareleri tek kareye indirir; aynı sahnenin
     * daha net olanını tutar. Videolar elenmez. Dönüş: (kalanlar, elenen sayısı).
     */
    fun dedupe(sorted: List<Clip>): Pair<List<Clip>, Int> {
        val kept = ArrayList<Clip>()
        var removed = 0
        for (c in sorted) {
            if (c.isVideo) {
                kept += c
                continue
            }
            var dupAt = -1
            var i = kept.size - 1
            var seen = 0
            while (i >= 0 && seen < Config.DUP_WINDOW) {
                val k = kept[i]
                if (!k.isVideo) {
                    seen++
                    if (java.lang.Long.bitCount(k.hash xor c.hash) <= Config.DUP_MAX_HAMMING) {
                        dupAt = i
                        break
                    }
                }
                i--
            }
            if (dupAt < 0) {
                kept += c
            } else {
                removed++
                if (c.sharpness > kept[dupAt].sharpness) kept[dupAt] = c
            }
        }
        return kept to removed
    }

    /** Yıl değişince ya da uzun bir boşluktan sonra yeni bölüm başlatır. */
    fun group(sorted: List<Clip>, tz: TimeZone = TimeZone.getDefault()): List<Chapter> {
        val known = sorted.filter { it.timeMs >= 0 }
        val unknown = sorted.filter { it.timeMs < 0 }
        val groups = ArrayList<MutableList<Clip>>()
        for (c in known) {
            val cur = groups.lastOrNull()
            val last = cur?.last()
            val newChapter = last == null ||
                year(c.timeMs, tz) != year(last.timeMs, tz) ||
                (c.timeMs - last.timeMs > Config.CHAPTER_GAP_MS && cur.size >= Config.CHAPTER_MIN_CLIPS)
            if (newChapter) groups += mutableListOf(c) else cur!!.add(c)
        }
        val chapters = groups.map { Chapter(title(it.first().timeMs, it.last().timeMs, tz), it) }
        return if (unknown.isEmpty()) chapters else chapters + Chapter(UNKNOWN_TITLE, unknown)
    }

    /**
     * Kategoriye göre bölümler: her kategori kendi bölümünü açar (anlatım sırası [Category] sırasıdır),
     * kare sayısı [Config.CATEGORY_MIN_CLIPS]'ten az olanlar "Günlük hayattan anlar"a katılır.
     * Bölüm içinde zaman sırası korunur.
     */
    fun groupByCategory(sorted: List<Clip>): List<Chapter> {
        val by = sorted.groupBy { it.category }.toMutableMap()
        val small = by.filter { (c, v) -> c != Category.DAILY && v.size < Config.CATEGORY_MIN_CLIPS }.keys
        for (c in small) {
            by[Category.DAILY] = (by[Category.DAILY].orEmpty() + by.remove(c)!!)
        }
        return Category.values().mapNotNull { c ->
            by[c]?.takeIf { it.isNotEmpty() }?.let {
                Chapter(c.tr, Selector.chrono(it), c.mood)
            }
        }
    }

    fun title(startMs: Long, endMs: Long, tz: TimeZone = TimeZone.getDefault()): String {
        val a = cal(startMs, tz)
        val b = cal(endMs, tz)
        val y = a.get(Calendar.YEAR)
        val ma = a.get(Calendar.MONTH)
        val mb = b.get(Calendar.MONTH)
        return if (a.get(Calendar.YEAR) != b.get(Calendar.YEAR)) {
            "$y – ${b.get(Calendar.YEAR)}"
        } else if (ma == mb) {
            "${MONTHS[ma]} $y"
        } else {
            "${MONTHS[ma]} – ${MONTHS[mb]} $y"
        }
    }

    /** "14 Temmuz 2019" */
    fun dateLabel(ms: Long, tz: TimeZone = TimeZone.getDefault()): String {
        val c = cal(ms, tz)
        return "${c.get(Calendar.DAY_OF_MONTH)} ${MONTHS[c.get(Calendar.MONTH)]} ${c.get(Calendar.YEAR)}"
    }

    /** YouTube bölüm zaman damgası: m:ss, bir saati geçince h:mm:ss. */
    fun timestamp(ms: Long): String {
        val s = ms / 1000
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }

    private fun cal(ms: Long, tz: TimeZone) = Calendar.getInstance(tz).apply { timeInMillis = ms }
    private fun year(ms: Long, tz: TimeZone) = cal(ms, tz).get(Calendar.YEAR)
}

object ImageStats {
    /** 8x8 gri tonlamadan 64 bitlik ortalama-hash. */
    fun averageHash(gray64: IntArray): Long {
        require(gray64.size == 64)
        val mean = gray64.sum() / 64
        var h = 0L
        for (i in 0 until 64) if (gray64[i] >= mean) h = h or (1L shl i)
        return h
    }

    /** Netlik ölçüsü: 4 komşulu Laplace filtresinin varyansı. */
    fun laplacianVariance(gray: IntArray, w: Int, h: Int): Double {
        if (w < 3 || h < 3) return 0.0
        var sum = 0.0
        var sumSq = 0.0
        var n = 0
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val i = y * w + x
                val v = 4 * gray[i] - gray[i - 1] - gray[i + 1] - gray[i - w] - gray[i + w]
                sum += v
                sumSq += v.toDouble() * v
                n++
            }
        }
        val mean = sum / n
        return sumSq / n - mean * mean
    }
}
