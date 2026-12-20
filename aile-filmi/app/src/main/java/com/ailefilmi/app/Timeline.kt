package com.ailefilmi.app

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/*
 * Filmin zaman çizelgesi (saf Kotlin, Android'e bağlı değil; birim testleri var).
 *
 * - Kesmeler müziğin vuruşlarına oturur: her bölüm grubunun müziği bir ölçü başında başlar ve o grup
 *   içindeki tüm çekim süreleri vuruşun katlarıdır.
 * - Geçişler kesmenin tam ortasına yerleşir (yarısı önce, yarısı sonra), böylece geçişin en yoğun anı
 *   vuruşa denk gelir.
 * - Müzik ruh hâli değiştiğinde iki parça kesme etrafında çapraz geçişle birbirine bağlanır; yeni parça
 *   ölçünün ilk vuruşunu tam kesmede çalar.
 */

enum class ShotKind { INTRO, CHAPTER, PHOTO, VIDEO, OUTRO }

/** Geçiş türleri. Sıra (ordinal) shader'daki kip numarasıdır; değiştirme. */
enum class Transition { NONE, CROSSFADE, ZOOM, BLUR, SLIDE, WIPE, IRIS, LIGHT_LEAK, DIP_BLACK }

/** Zaman çizelgesine girecek bir öğe. [ref] çağıranın kendi listesindeki sırasıdır. */
data class Item(
    val kind: ShotKind,
    val chapter: Int,
    val event: Int = -1,
    /** Videolar için kullanılabilir kaynak süresi (µs). */
    val sourceUs: Long = 0,
    val hasAudio: Boolean = false,
    val ref: Int = -1,
    /** Videolar: tercih edilen başlangıç (µs; kolajda "en iyi an"). -1 = otomatik (ortadan). */
    val preferStartUs: Long = -1,
    /** Videolar: bu öğe için en uzun süre (µs). 0 = [TimelineSpec.maxVideoSec]. */
    val maxUs: Long = 0,
)

data class Shot(
    val index: Int,
    val item: Item,
    /** Kesme anı: bu çekimin "asıl" başladığı vuruş. */
    val cutUs: Long,
    val slotUs: Long,
    /** Bu çekime giriş geçişi ve süresi (kesmeye ortalanmış). */
    val transition: Transition,
    val transUs: Long,
    /** Çekimin ekranda göründüğü aralık (geçiş yarıları dahil). */
    val visStartUs: Long,
    val visEndUs: Long,
    val beatUs: Long,
    /** Videolar: kaynakta nereden başlanacağı. */
    val srcStartUs: Long = 0,
) {
    val endCutUs get() = cutUs + slotUs
    val visUs get() = visEndUs - visStartUs
}

/**
 * Müziğin bir parçası: [filmStartUs]'den itibaren [lengthUs] boyunca parçanın [trackStartUs] konumundan
 * çalınır. Kazanç: grup giriş/çıkış rampaları × (döngü sınırlarında kısa kenar rampaları).
 */
data class MusicSeg(
    val mood: Mood?,
    val filmStartUs: Long,
    val trackStartUs: Long,
    val lengthUs: Long,
    val inStartUs: Long,
    val inEndUs: Long,
    val outStartUs: Long,
    val outEndUs: Long,
    val edgeInUs: Long = 0,
    val edgeOutUs: Long = 0,
) {
    val filmEndUs get() = filmStartUs + lengthUs

    fun gain(t: Long): Float {
        var g = Ramp.up(t, inStartUs, inEndUs) * Ramp.down(t, outStartUs, outEndUs)
        if (edgeInUs > 0) g *= Ramp.up(t, filmStartUs, filmStartUs + edgeInUs)
        if (edgeOutUs > 0) g *= Ramp.down(t, filmEndUs - edgeOutUs, filmEndUs)
        return g
    }
}

object Ramp {
    /** a'dan önce 0, b'den sonra 1, arada yumuşak (sinüs) geçiş. a == b ise basamak. */
    fun up(t: Long, a: Long, b: Long): Float = when {
        t <= a -> if (a == b && t == a) 1f else 0f
        t >= b -> 1f
        else -> smooth((t - a).toDouble() / (b - a))
    }

    fun down(t: Long, a: Long, b: Long): Float = when {
        t <= a -> 1f
        t >= b -> 0f
        else -> 1f - smooth((t - a).toDouble() / (b - a))
    }

    fun smooth(x: Double): Float = (0.5 - 0.5 * cos(PI * x.coerceIn(0.0, 1.0))).toFloat()
}

data class TimelineSpec(
    val chapterMoods: List<Mood>,
    val chapterYearCard: List<Boolean> = chapterMoods.map { false },
    val photoSec: Int = 4,
    val maxVideoSec: Int = 10,
    val style: TransitionStyle = TransitionStyle.ELEGANT,
    val music: MusicMode = MusicMode.AUTO,
    val trackUs: Map<Mood, Long> = emptyMap(),
    val ownTrackUs: Long = 0,
    /** Konuşmalı videolarda müziğin inme düzeyi (kolajda müzik baskın kalır). */
    val duckLevel: Float = Timeline.DUCK_LEVEL,
    /** Videoların kendi sesi (1 = tam). */
    val videoLevel: Float = 1f,
)

data class Timeline(
    val shots: List<Shot>,
    val music: List<MusicSeg>,
    val totalUs: Long,
    /** Her bölüm kartının kesme anı (YouTube bölümleri). */
    val chapterStartsUs: List<Long>,
    val dropped: Int,
    val duckLevel: Float = DUCK_LEVEL,
    val videoLevel: Float = 1f,
) {
    /** Konuşmalı videolar sırasında müziğin kısılma çarpanı (1 = tam ses). */
    fun duck(t: Long): Float {
        var g = 1f
        for (s in shots) {
            if (s.item.kind != ShotKind.VIDEO || !s.item.hasAudio) continue
            if (t < s.visStartUs - DUCK_RAMP_US || t > s.visEndUs + DUCK_RAMP_US) continue
            val w = min(Ramp.up(t, s.visStartUs - DUCK_RAMP_US, s.visStartUs + DUCK_RAMP_US / 2),
                Ramp.down(t, s.visEndUs - DUCK_RAMP_US / 2, s.visEndUs + DUCK_RAMP_US))
            g = min(g, 1f - (1f - duckLevel) * w)
        }
        return g
    }

    /** Videonun kendi sesinin kazancı (geçişlerle birlikte açılıp kapanır). */
    fun videoGain(s: Shot, t: Long): Float {
        val next = shots.getOrNull(s.index + 1)
        val inLen = max(s.transUs, MIN_AUDIO_RAMP_US)
        val outLen = max(next?.transUs ?: 0L, MIN_AUDIO_RAMP_US)
        return videoLevel * Ramp.up(t, s.visStartUs, s.visStartUs + inLen) * Ramp.down(t, s.visEndUs - outLen, s.visEndUs)
    }

    /** t anında ekranda olan çekim(ler): (a, b, ilerleme). b null ise geçiş yok. */
    fun at(t: Long): Triple<Shot, Shot?, Float> {
        var lo = 0
        var hi = shots.size - 1
        // t'den önce kesmesi olan son çekim
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (shots[mid].cutUs <= t) lo = mid else hi = mid - 1
        }
        val cur = shots[lo]
        val next = shots.getOrNull(lo + 1)
        if (next != null && next.transUs > 0 && t >= next.visStartUs) {
            return Triple(cur, next, ((t - next.visStartUs).toDouble() / next.transUs).toFloat().coerceIn(0f, 1f))
        }
        if (cur.transUs > 0 && t < cur.visStartUs + cur.transUs && lo > 0) {
            val prev = shots[lo - 1]
            return Triple(prev, cur, ((t - cur.visStartUs).toDouble() / cur.transUs).toFloat().coerceIn(0f, 1f))
        }
        return Triple(cur, null, 0f)
    }

    companion object {
        const val DUCK_LEVEL = 0.22f
        const val DUCK_RAMP_US = 450_000L
        const val MIN_AUDIO_RAMP_US = 120_000L

        const val XFADE_US = 1_500_000L
        const val END_FADE_US = 3_000_000L
        const val TRACK_TAIL_US = 4_500_000L
        const val WRAP_EDGE_US = 25_000L
        const val OWN_WRAP_EDGE_US = 1_200_000L
        const val NO_MUSIC_BEAT_US = 500_000L

        fun build(items: List<Item>, spec: TimelineSpec): Timeline {
            require(items.isNotEmpty())
            val moodOf = { it: Item ->
                val c = it.chapter.coerceIn(0, max(0, spec.chapterMoods.size - 1))
                spec.chapterMoods.getOrElse(c) { Mood.DUYGUSAL }
            }
            val beatOf = { m: Mood -> if (spec.music == MusicMode.AUTO) 60_000_000L / m.bpm else NO_MUSIC_BEAT_US }

            // 1) süreler (vuruş katları); çok kısa videolar düşer
            data class Placed(val item: Item, val slot: Long, val beat: Long, val mood: Mood)
            val placed = ArrayList<Placed>()
            var dropped = 0
            for (it in items) {
                val mood = moodOf(it)
                val beat = beatOf(mood)
                val slot = slotFor(it, beat, spec)
                if (slot == null) dropped++ else placed += Placed(it, slot, beat, mood)
            }
            require(placed.isNotEmpty())

            // 2) kesme anları
            val cuts = LongArray(placed.size)
            for (i in 1 until placed.size) cuts[i] = cuts[i - 1] + placed[i - 1].slot
            val total = cuts.last() + placed.last().slot

            // 3) geçişler
            val trans = Array(placed.size) { Transition.NONE }
            val transUs = LongArray(placed.size)
            var prevFancy = Transition.NONE
            for (i in 1 until placed.size) {
                val a = placed[i - 1]
                val b = placed[i]
                val rel = relation(a.item, b.item)
                val kind = Transitions.choose(spec.style, rel, i, prevFancy, b.item.kind)
                if (kind != Transition.CROSSFADE) prevFancy = kind
                val d = Transitions.durationUs(spec.style, rel, b.beat)
                trans[i] = kind
                transUs[i] = min(d, (0.45 * min(a.slot, b.slot)).roundToLong())
            }

            // 4) çekimler
            val shots = placed.mapIndexed { i, p ->
                val visStart = cuts[i] - transUs[i] / 2
                val nextT = if (i + 1 < placed.size) transUs[i + 1] else 0L
                val visEnd = cuts[i] + p.slot + nextT / 2
                val src = when {
                    p.item.kind != ShotKind.VIDEO -> 0L
                    // en iyi an kesmede görünsün: giriş geçişinin yarısı kadar önceden başla
                    p.item.preferStartUs >= 0 -> (p.item.preferStartUs - transUs[i] / 2)
                        .coerceAtMost(p.item.sourceUs - (visEnd - visStart)).coerceAtLeast(0L)
                    else -> ((p.item.sourceUs - (visEnd - visStart)) / 2).coerceIn(0L, 1_000_000L)
                }
                Shot(i, p.item, cuts[i], p.slot, trans[i], transUs[i], visStart, visEnd, p.beat, src)
            }

            // 5) müzik
            val music = when (spec.music) {
                MusicMode.AUTO -> planAuto(shots, placed.map { it.mood }, total, spec.trackUs)
                MusicMode.OWN -> if (spec.ownTrackUs > 2_000_000L) planOwn(total, spec.ownTrackUs) else emptyList()
                MusicMode.NONE -> emptyList()
            }
            val chapterStarts = shots.filter { it.item.kind == ShotKind.CHAPTER }.map { it.cutUs }
            return Timeline(shots, music, total, chapterStarts, dropped, spec.duckLevel, spec.videoLevel)
        }

        enum class Rel { SAME_EVENT, NEW_EVENT, CHAPTER }

        fun relation(a: Item, b: Item): Rel = when {
            a.kind != ShotKind.PHOTO && a.kind != ShotKind.VIDEO -> Rel.CHAPTER
            b.kind != ShotKind.PHOTO && b.kind != ShotKind.VIDEO -> Rel.CHAPTER
            a.event == b.event && a.event >= 0 -> Rel.SAME_EVENT
            else -> Rel.NEW_EVENT
        }

        /** Vuruş katı olarak çekim süresi; kullanılamayacak kadar kısa videolar için null. */
        fun slotFor(it: Item, beat: Long, spec: TimelineSpec): Long? = when (it.kind) {
            ShotKind.PHOTO -> {
                var beats = max(2L, 2 * ((spec.photoSec * 1_000_000L).toDouble() / beat / 2).roundToLong())
                while (beats * beat < 2_200_000L) beats += 2
                beats * beat
            }
            // Yıl kartı bir ölçü daha uzun: dev yıl rakamı yerleşsin
            ShotKind.CHAPTER -> bars(4_000_000L, 3_000_000L, beat) + if (spec.chapterYearCard.getOrElse(it.chapter) { false }) 4 * beat else 0L
            ShotKind.INTRO -> bars(6_500_000L, 5_000_000L, beat)
            ShotKind.OUTRO -> bars(6_500_000L, 5_000_000L, beat)
            ShotKind.VIDEO -> {
                val cap = if (it.maxUs > 0) it.maxUs else spec.maxVideoSec * 1_000_000L
                val from = if (it.preferStartUs >= 0) it.preferStartUs.coerceIn(0L, it.sourceUs) else 0L
                // tercih edilen an varsa kaynağın sonuna kadar olan kısım; geçişler için pay bırak
                val avail = min(it.sourceUs - from, cap) - (if (it.preferStartUs >= 0) 300_000L else 700_000L)
                val beats = floor(avail.toDouble() / beat).toLong()
                if (beats * beat < 1_800_000L) null else beats * beat
            }
        }

        private fun bars(target: Long, min: Long, beat: Long): Long {
            val bar = 4 * beat
            var n = max(1L, (target.toDouble() / bar).roundToLong())
            while (n * bar < min) n++
            return n * bar
        }

        /**
         * Otomatik müzik: art arda aynı ruh hâlindeki çekimler bir grup oluşturur. Her grup kendi
         * parçasında kaldığı cümle (4 ölçü) başından devam eder; parça sonunda cümle sınırında başa
         * (ikinci cümleye) sarar. Gruplar kesme etrafında [XFADE_US] çapraz geçişle bağlanır.
         */
        fun planAuto(shots: List<Shot>, moods: List<Mood>, total: Long, trackUs: Map<Mood, Long>): List<MusicSeg> {
            data class Run(val mood: Mood, val start: Long, var end: Long)
            val runs = ArrayList<Run>()
            shots.forEachIndexed { i, s ->
                val m = moods[i]
                val last = runs.lastOrNull()
                if (last != null && last.mood == m) last.end = s.endCutUs
                else runs += Run(m, if (runs.isEmpty()) 0L else s.cutUs, s.endCutUs)
            }
            runs.last().end = total
            val cursor = HashMap<Mood, Long>()
            val out = ArrayList<MusicSeg>()
            runs.forEachIndexed { r, run ->
                val beat = 60_000_000L / run.mood.bpm
                val phrase = 16 * beat
                val len = trackUs[run.mood] ?: 0L
                val usableEnd = floor((len - TRACK_TAIL_US).toDouble() / phrase).toLong() * phrase
                require(usableEnd >= phrase) { "${run.mood} parçası çok kısa" }
                val wrapTo = if (usableEnd >= 3 * phrase) phrase else 0L
                var p = cursor[run.mood] ?: 0L
                if (p > usableEnd - phrase) p = wrapTo
                val last = r == runs.size - 1
                val pre = if (r == 0) 0L else min(XFADE_US / 2, p)
                val post = if (last) 0L else XFADE_US / 2
                val inStart = run.start - pre
                val inEnd = if (r == 0) run.start else run.start + (if (pre == 0L) 30_000L else 0L)
                val outStart = if (last) total - END_FADE_US else run.end - XFADE_US / 2
                val outEnd = if (last) total else run.end + XFADE_US / 2
                var t = run.start - pre
                var pos = p - pre
                val end = run.end + post
                var first = true
                while (t < end) {
                    if (pos >= usableEnd) pos = wrapTo
                    val take = min(end - t, usableEnd - pos)
                    val wrapsAfter = t + take < end
                    out += MusicSeg(
                        run.mood, t, pos, take, inStart, inEnd, outStart, outEnd,
                        edgeInUs = if (first) 0L else WRAP_EDGE_US,
                        edgeOutUs = if (wrapsAfter) WRAP_EDGE_US else 0L,
                    )
                    first = false
                    t += take
                    pos += take
                }
                // bir sonraki kullanımda yeni cümleden devam: grubun asıl bitişindeki konum, yukarı yuvarlanmış
                val endPos = trackPos(p, run.end - run.start, usableEnd, wrapTo)
                cursor[run.mood] = ((endPos + phrase - 1) / phrase) * phrase
            }
            return out
        }

        private fun trackPos(start: Long, elapsed: Long, usableEnd: Long, wrapTo: Long): Long {
            var pos = start
            var left = elapsed
            while (left > 0) {
                if (pos >= usableEnd) pos = wrapTo
                val take = min(left, usableEnd - pos)
                pos += take
                left -= take
            }
            return pos
        }

        /** Kendi müziğin: baştan çalar, biterse uzun bir çapraz rampayla başa sarar; sonda kısılır. */
        fun planOwn(total: Long, trackUs: Long): List<MusicSeg> {
            val usable = trackUs - 300_000L
            val out = ArrayList<MusicSeg>()
            var t = 0L
            var first = true
            while (t < total) {
                val take = min(total - t, usable)
                val wraps = t + take < total
                out += MusicSeg(
                    null, t, 0L, take, 0L, 0L, total - END_FADE_US, total,
                    edgeInUs = if (first) 0L else OWN_WRAP_EDGE_US,
                    edgeOutUs = if (wraps) OWN_WRAP_EDGE_US else 0L,
                )
                first = false
                t += take
            }
            return out
        }
    }
}

/** Geçiş seçimi: üsluba göre ağırlıklı, belirlenimci (aynı film iki kez aynı çıkar). */
object Transitions {
    fun durationUs(style: TransitionStyle, rel: Timeline.Companion.Rel, beat: Long): Long {
        val (beats, lo, hi) = when (style) {
            TransitionStyle.DYNAMIC -> when (rel) {
                Timeline.Companion.Rel.SAME_EVENT -> Triple(1.0, 250_000L, 600_000L)
                Timeline.Companion.Rel.NEW_EVENT -> Triple(1.0, 400_000L, 900_000L)
                Timeline.Companion.Rel.CHAPTER -> Triple(2.0, 700_000L, 1_300_000L)
            }
            else -> when (rel) {
                Timeline.Companion.Rel.SAME_EVENT -> Triple(1.0, 350_000L, 850_000L)
                Timeline.Companion.Rel.NEW_EVENT -> Triple(2.0, 650_000L, 1_400_000L)
                Timeline.Companion.Rel.CHAPTER -> Triple(2.0, 900_000L, 1_700_000L)
            }
        }
        return (beats * beat).roundToLong().coerceIn(lo, hi)
    }

    fun choose(style: TransitionStyle, rel: Timeline.Companion.Rel, i: Int, prevFancy: Transition, into: ShotKind): Transition {
        val table: List<Pair<Transition, Int>> = when (style) {
            TransitionStyle.CLASSIC -> when (rel) {
                Timeline.Companion.Rel.CHAPTER -> listOf(Transition.DIP_BLACK to 1)
                else -> listOf(Transition.CROSSFADE to 1)
            }
            TransitionStyle.ELEGANT -> when (rel) {
                Timeline.Companion.Rel.SAME_EVENT -> listOf(Transition.CROSSFADE to 70, Transition.BLUR to 15, Transition.ZOOM to 15)
                Timeline.Companion.Rel.NEW_EVENT -> listOf(Transition.CROSSFADE to 35, Transition.LIGHT_LEAK to 25, Transition.BLUR to 22, Transition.ZOOM to 18)
                Timeline.Companion.Rel.CHAPTER ->
                    if (into == ShotKind.CHAPTER || into == ShotKind.OUTRO) listOf(Transition.LIGHT_LEAK to 50, Transition.DIP_BLACK to 30, Transition.BLUR to 20)
                    else listOf(Transition.BLUR to 40, Transition.ZOOM to 35, Transition.CROSSFADE to 25)
            }
            TransitionStyle.DYNAMIC -> when (rel) {
                Timeline.Companion.Rel.SAME_EVENT -> listOf(Transition.SLIDE to 30, Transition.ZOOM to 25, Transition.CROSSFADE to 25, Transition.WIPE to 20)
                Timeline.Companion.Rel.NEW_EVENT -> listOf(Transition.SLIDE to 25, Transition.WIPE to 20, Transition.IRIS to 20, Transition.LIGHT_LEAK to 20, Transition.ZOOM to 15)
                Timeline.Companion.Rel.CHAPTER -> listOf(Transition.LIGHT_LEAK to 45, Transition.IRIS to 30, Transition.ZOOM to 25)
            }
        }
        // Aynı gösterişli geçiş art arda gelmesin
        val options = table.filter { it.first == Transition.CROSSFADE || it.first != prevFancy }.ifEmpty { table }
        val sum = options.sumOf { it.second }
        var r = (hash(i) % sum.toLong()).toInt()
        for ((t, w) in options) {
            if (r < w) return t
            r -= w
        }
        return options.last().first
    }

    private fun hash(i: Int): Long {
        var x = i.toLong() * -0x61c8864680b583ebL + 0x2545F4914F6CDD1DL
        x = (x xor (x ushr 31)) * -0x40a7b892e31b1a47L
        x = x xor (x ushr 29)
        return abs(x % 1_000_003L)
    }
}

/** Ken Burns hareketi: [at] u∈[0,1] için ölçek ve merkez (kare koordinatı, 0..1, y aşağı). */
data class Motion(val s0: Float, val s1: Float, val x0: Float, val y0: Float, val x1: Float, val y1: Float) {
    fun at(u: Float): FloatArray {
        val e = 0.65f * u + 0.35f * Ramp.smooth(u.toDouble())
        val s = s0 + (s1 - s0) * e
        val half = 0.5f / s
        val x = (x0 + (x1 - x0) * e).coerceIn(half, 1f - half)
        val y = (y0 + (y1 - y0) * e).coerceIn(half, 1f - half)
        return floatArrayOf(s, x, y)
    }

    companion object {
        val STILL = Motion(1f, 1f, 0.5f, 0.5f, 0.5f, 0.5f)

        /**
         * Çekim türüne ve süresine göre hareket. Fotoğraflarda yakınlaşma/uzaklaşma ve yatay kaydırma
         * sırayla gelir; yakınlaşma yüze doğrudur. Süre uzadıkça hareket büyür ama %12'yi geçmez.
         */
        fun forShot(kind: ShotKind, index: Int, visUs: Long, fx: Float, fy: Float, fullBleed: Boolean): Motion {
            val sec = visUs / 1_000_000f
            return when (kind) {
                ShotKind.VIDEO -> STILL
                ShotKind.CHAPTER, ShotKind.INTRO, ShotKind.OUTRO -> {
                    val d = min(0.06f, 0.012f * sec)
                    Motion(1f, 1f + d, 0.5f, 0.5f, 0.5f, 0.5f)
                }
                ShotKind.PHOTO -> {
                    val d = min(0.12f, 0.024f * sec)
                    val fxC = fx.coerceIn(0.2f, 0.8f)
                    val fyC = fy.coerceIn(0.2f, 0.8f)
                    when (index % 3) {
                        0 -> Motion(1f, 1f + d, 0.5f, 0.5f, fxC, fyC)
                        1 -> Motion(1f + d, 1f, fxC, fyC, 0.5f, 0.5f)
                        else -> if (fullBleed) {
                            val s = 1f + max(0.06f, d)
                            val left = (index / 3) % 2 == 0
                            val span = 0.5f - 0.5f / s
                            Motion(s, s, if (left) 0.5f - span else 0.5f + span, fyC, if (left) 0.5f + span else 0.5f - span, fyC)
                        } else {
                            Motion(1f, 1f + d * 0.8f, 0.5f, 0.5f, 0.5f, fyC)
                        }
                    }
                }
            }
        }
    }
}
