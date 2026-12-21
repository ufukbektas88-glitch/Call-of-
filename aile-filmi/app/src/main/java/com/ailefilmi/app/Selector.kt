package com.ailefilmi.app

import java.util.Calendar
import java.util.PriorityQueue
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Otomatik seçim: olaylara ayırma, kalite puanı, dengeli seçim, bölümler, müzik planı. */
object Selector {
    const val UNKNOWN_EVENT = Int.MAX_VALUE

    // ------------------------------------------------------------------ olaylar

    /** [sorted] zamana göre sıralı olmalı (bilinmeyenler sonda). Aradaki boşluğa göre olay no atar. */
    fun assignEvents(sorted: List<Clip>): List<Clip> {
        var ev = -1
        var last = Long.MIN_VALUE
        return sorted.map { c ->
            if (c.timeMs < 0) {
                c.copy(event = UNKNOWN_EVENT)
            } else {
                if (ev < 0 || c.timeMs - last > Config.EVENT_GAP_MS) ev++
                last = c.timeMs
                c.copy(event = ev)
            }
        }
    }

    /** Seçilmiş (zamana göre sıralı) karelerde her olayın ilk karesini işaretler. */
    fun markEventStarts(sorted: List<Clip>): List<Clip> {
        var prev = Int.MIN_VALUE
        return sorted.map { c ->
            val start = c.event != prev
            prev = c.event
            c.copy(eventStart = start)
        }
    }

    // ------------------------------------------------------------------ kalite

    /** 0–~93 arası; netlik, pozlama, çözünürlük, yüz/gülümseme/göz açıklığı, özel gün payı. Kullanışsızsa negatif. */
    fun quality(c: Clip): Double {
        if (c.junk) return -100.0
        val sharp = (ln(1 + min(c.sharpness, 5000.0)) / ln(1 + 800.0)).coerceIn(0.0, 1.0) * 35
        val expo = (1 - abs(c.brightness - 118.0) / 118.0).coerceIn(0.0, 1.0)
        val con = (c.contrast / 60.0).coerceIn(0.0, 1.0)
        val exposure = (0.7 * expo + 0.3 * con) * 15
        val res = (c.width.toDouble() * c.height / 2_000_000.0).coerceIn(0.0, 1.0) * 5
        var faces = 0.0
        if (c.faces > 0) {
            val a = c.faceArea.toDouble()
            val size = when {
                a < 0.02 -> a / 0.02
                a <= 0.35 -> 1.0
                else -> max(0.0, 1 - (a - 0.35) / 0.5)
            }
            faces = 15 + 10 * c.smile + 5 * c.eyesOpen + 5 * size + min(c.faces, 5)
        }
        val bonus = when (c.category) {
            Category.CELEBRATION, Category.KIDS, Category.FAMILY -> 3.0
            else -> 0.0
        }
        return sharp + exposure + res + faces + bonus
    }

    // ------------------------------------------------------------------ hedef sayı

    fun autoTarget(good: Int): Int =
        if (good <= Config.AUTO_MIN) good
        else (good * Config.AUTO_RATIO).roundToInt().coerceIn(Config.AUTO_MIN, Config.AUTO_MAX)

    /** Ayardan gerçek hedefe: 0 = otomatik, -1 = hepsi, aksi halde istenen sayı (en çok [good]). */
    fun resolveTarget(setting: Int, good: Int): Int = when {
        setting == 0 -> autoTarget(good)
        setting < 0 -> good
        else -> min(setting, good)
    }

    // ------------------------------------------------------------------ seçim

    /**
     * En iyi [target] kareyi seçer. Her olayın en iyisi sırayla alınır; aynı olaydan her ek karenin
     * değeri [Config.EVENT_DECAY] kadar düşer, böylece büyük bir olay (düğün gibi) tüm filmi doldurmaz
     * ama küçük olaylar da atlanmaz. Sonuç zamana göre sıralıdır. Puan = [Clip.score].
     */
    fun pick(clips: List<Clip>, target: Int, tz: TimeZone = TimeZone.getDefault()): List<Clip> {
        if (target >= clips.size) return chrono(clips)
        if (target <= 0) return emptyList()
        val quotas = yearQuotas(clips, target, tz) ?: return pickEvents(clips, target)
        val byYear = clips.groupBy { yearKey(it, tz) }
        return chrono(quotas.flatMap { (y, q) -> pickEvents(byYear.getValue(y), q) })
    }

    private fun yearKey(c: Clip, tz: TimeZone): Int =
        if (c.timeMs < 0) -1 else Calendar.getInstance(tz).apply { timeInMillis = c.timeMs }.get(Calendar.YEAR)

    /**
     * Yıl dengesi: her yıl, kare sayısının 0.4. kuvveti oranında pay alır (en az birkaç kare). Böylece
     * eski telefonların daha düşük çözünürlüklü/daha az net fotoğrafları, yeni yılların yüksek
     * puanlı kareleri karşısında filmden düşmez; kalite karşılaştırması yıl içinde yapılır.
     * Tek yıl varsa null.
     */
    fun yearQuotas(clips: List<Clip>, target: Int, tz: TimeZone = TimeZone.getDefault()): Map<Int, Int>? {
        val counts = clips.groupingBy { yearKey(it, tz) }.eachCount()
        if (counts.size <= 1) return null
        val weight = counts.mapValues { (y, n) -> Math.pow(n.toDouble(), 0.4) * (if (y < 0) 0.5 else 1.0) }
        val total = weight.values.sum()
        val q = HashMap<Int, Int>()
        val floor = if (target >= counts.size * 4) 3 else 1
        for ((y, n) in counts) q[y] = min(n, max(floor, (target * weight.getValue(y) / total).toInt()))
        // kalan payı ağırlığa göre dağıt; fazla verildiyse büyüklerden geri al
        var sum = q.values.sum()
        while (sum < target) {
            val y = counts.keys.filter { q.getValue(it) < counts.getValue(it) }
                .maxByOrNull { weight.getValue(it) / (q.getValue(it) + 1) } ?: break
            q[y] = q.getValue(y) + 1
            sum++
        }
        while (sum > target) {
            val y = q.keys.filter { q.getValue(it) > 1 }.maxByOrNull { q.getValue(it) } ?: break
            q[y] = q.getValue(y) - 1
            sum--
        }
        return q.filterValues { it > 0 }.toSortedMap()
    }

    private fun pickEvents(clips: List<Clip>, target: Int): List<Clip> {
        if (target >= clips.size) return chrono(clips)
        if (target <= 0) return emptyList()
        val lists = clips.groupBy { it.event }.map { (_, v) -> v.sortedByDescending { it.score } }
        val taken = IntArray(lists.size)
        class Entry(val value: Double, val list: Int)
        val pq = PriorityQueue<Entry>(compareByDescending { it.value })
        fun push(i: Int) {
            val k = taken[i]
            if (k < lists[i].size) pq.add(Entry(lists[i][k].score / (1 + Config.EVENT_DECAY * k), i))
        }
        lists.indices.forEach(::push)
        val out = ArrayList<Clip>(target)
        while (out.size < target) {
            val e = pq.poll() ?: break
            out += lists[e.list][taken[e.list]]
            taken[e.list]++
            push(e.list)
        }
        return chrono(out)
    }

    /** Videolar: olay başına en çok bir tane, 4–30 sn arası tercih edilir, toplam sınırlı. */
    fun pickVideos(videos: List<Clip>, photoCount: Int, tz: TimeZone = TimeZone.getDefault()): List<Clip> {
        val limit = max(5, (photoCount * Config.VIDEO_MAX_RATIO).toInt())
        val cands = videos.filter { it.durationMs >= 2000 }
            .groupBy { it.event }
            .map { (_, v) -> v.maxByOrNull { videoFit(it) }!! }
        if (cands.size <= limit) return chrono(cands)
        // fotoğraflar gibi videolar da yıllara dengeli dağılır (hepsi tek yıldan gelmesin)
        val quotas = yearQuotas(cands, limit, tz) ?: return chrono(cands.sortedByDescending { videoFit(it) }.take(limit))
        val byYear = cands.groupBy { yearKey(it, tz) }
        return chrono(quotas.flatMap { (y, q) -> byYear.getValue(y).sortedByDescending { videoFit(it) }.take(q) })
    }

    /** Süresi ~12 sn'ye yakın, içinde seçili kişiler olan videolar öne çıkar. */
    private fun videoFit(c: Clip) = -abs(ln(c.durationMs / 12_000.0)) + 0.25 * min(c.persons.size, 3)

    fun chrono(clips: List<Clip>): List<Clip> {
        val known = clips.filter { it.timeMs >= 0 }.sortedBy { it.timeMs }
        return known + clips.filter { it.timeMs < 0 }
    }

    // ------------------------------------------------------------------ bölümler ve ruh hâli

    fun buildChapters(layout: Layout, selectedChrono: List<Clip>, tz: TimeZone = TimeZone.getDefault()): List<Chapter> =
        chaptersFor(layout, selectedChrono, tz).map { it.copy(clips = markEventStarts(it.clips)) }

    private fun chaptersFor(layout: Layout, selectedChrono: List<Clip>, tz: TimeZone): List<Chapter> =
        when (layout) {
            Layout.TIME -> {
                val latest = selectedChrono.filter { it.timeMs >= 0 }.maxOfOrNull { it.timeMs } ?: -1L
                Chapters.group(selectedChrono, tz).map { it.copy(mood = moodFor(it, latest, tz)) }
            }
            Layout.YEARS -> {
                val latest = selectedChrono.filter { it.timeMs >= 0 }.maxOfOrNull { it.timeMs } ?: -1L
                Chapters.groupByYear(selectedChrono, tz).map { it.copy(mood = moodFor(it, latest, tz)) }
            }
            Layout.CATEGORY -> Chapters.groupByCategory(selectedChrono)
            Layout.MIXED -> {
                val latest = selectedChrono.filter { it.timeMs >= 0 }.maxOfOrNull { it.timeMs } ?: -1L
                Chapters.mixed(selectedChrono, { c ->
                    if (latest >= 0 && c.timeMs >= 0 && year(c.timeMs, tz) <= year(latest, tz) - Config.NOSTALGIA_YEARS) Mood.NOSTALJIK
                    else c.category.mood
                }, tz = tz)
            }
        }

    /** Eski bölümler nostaljik; diğerlerinde en çok kareye sahip kategorinin ruh hâli. */
    fun moodFor(ch: Chapter, latestMs: Long, tz: TimeZone = TimeZone.getDefault()): Mood {
        val known = ch.clips.filter { it.timeMs >= 0 }
        if (known.isNotEmpty() && latestMs >= 0) {
            val chYear = year(known.maxOf { it.timeMs }, tz)
            if (chYear <= year(latestMs, tz) - Config.NOSTALGIA_YEARS) return Mood.NOSTALJIK
        }
        val counts = ch.clips.groupingBy { it.category.mood }.eachCount()
        val top = counts.maxByOrNull { it.value } ?: return Mood.DUYGUSAL
        return counts.filter { it.value == top.value }.keys.let { tied ->
            if (tied.size == 1) top.key else Mood.values().first { it in tied }
        }
    }

    private fun year(ms: Long, tz: TimeZone) = Calendar.getInstance(tz).apply { timeInMillis = ms }.get(Calendar.YEAR)

    // ------------------------------------------------------------------ süreler ve müzik planı

    fun clipMs(c: Clip, photoMs: Long, maxVideoMs: Long): Long =
        if (c.isVideo) min(c.durationMs, maxVideoMs) else photoMs

    fun chapterMs(ch: Chapter, photoMs: Long, maxVideoMs: Long): Long =
        Config.TITLE_MS + ch.clips.sumOf { clipMs(it, photoMs, maxVideoMs) }

    /** Müziğin bir bölüm grubuna düşen [startMs, endMs) dilimi; [duck] videolu kısımlarda kısık çalar. */
    data class Seg(val mood: Mood, val startMs: Long, val endMs: Long, val duck: Boolean) {
        val lengthMs get() = endMs - startMs
    }

    data class Run(val mood: Mood, val ms: Long, val hasVideo: Boolean)

    const val TRACK_TAIL_MS = 4_000L

    /**
     * Art arda aynı ruh hâlindeki bölümleri birleştirip her ruh hâlinin parçasında kaldığı yerden devam
     * eden dilimler üretir; parça sonuna gelince başa sarar. Toplam dilim süresi toplam süreye eşittir.
     */
    fun planMusic(runs: List<Run>, trackMs: Map<Mood, Long>): List<Seg> {
        val merged = ArrayList<Run>()
        for (r in runs) {
            val last = merged.lastOrNull()
            if (last != null && last.mood == r.mood) {
                merged[merged.size - 1] = Run(r.mood, last.ms + r.ms, last.hasVideo || r.hasVideo)
            } else {
                merged += r
            }
        }
        val cursor = HashMap<Mood, Long>()
        val out = ArrayList<Seg>()
        for (r in merged) {
            val usable = (trackMs[r.mood] ?: 0L) - TRACK_TAIL_MS
            require(usable > 10_000) { "${r.mood} parçası çok kısa" }
            var remaining = r.ms
            var pos = cursor[r.mood] ?: 0L
            while (remaining > 0) {
                if (usable - pos < 3_000) pos = 0
                val take = min(remaining, usable - pos)
                out += Seg(r.mood, pos, pos + take, r.hasVideo)
                pos += take
                remaining -= take
                if (pos >= usable) pos = 0
            }
            cursor[r.mood] = pos
        }
        return out
    }
}
