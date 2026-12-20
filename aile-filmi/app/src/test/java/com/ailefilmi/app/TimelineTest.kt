package com.ailefilmi.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class TimelineTest {
    private val track = 220_000_000L
    private val tracks = Mood.values().associateWith { track }

    /** intro + her bölüm için kart + [perChapter] fotoğraf (olay başına 3) + outro */
    private fun items(chapters: Int, perChapter: Int, videoUs: Long = 0, audio: Boolean = true): List<Item> {
        val out = ArrayList<Item>()
        out += Item(ShotKind.INTRO, 0)
        var ev = 0
        for (c in 0 until chapters) {
            out += Item(ShotKind.CHAPTER, c)
            for (i in 0 until perChapter) {
                if (i % 3 == 0) ev++
                out += Item(ShotKind.PHOTO, c, ev)
            }
            if (videoUs > 0) out += Item(ShotKind.VIDEO, c, ++ev, videoUs, audio)
        }
        out += Item(ShotKind.OUTRO, chapters - 1)
        return out.mapIndexed { i, it -> it.copy(ref = i) }
    }

    private fun spec(moods: List<Mood>, style: TransitionStyle = TransitionStyle.ELEGANT, music: MusicMode = MusicMode.AUTO, photoSec: Int = 4) =
        TimelineSpec(moods, photoSec = photoSec, style = style, music = music, trackUs = tracks)

    @Test
    fun cutsSitOnTheBeatGridAndShotsAreContiguous() {
        val tl = Timeline.build(items(1, 12), spec(listOf(Mood.NESELI)))
        val beat = 60_000_000L / 108
        for (s in tl.shots) {
            assertEquals("kesme vuruşta değil: ${s.cutUs}", 0L, s.cutUs % beat)
            assertEquals(0L, s.slotUs % beat)
        }
        for (i in 1 until tl.shots.size) assertEquals(tl.shots[i - 1].endCutUs, tl.shots[i].cutUs)
        assertEquals(tl.shots.last().endCutUs, tl.totalUs)
    }

    @Test
    fun photoSlotIsCloseToRequestedSecondsInEvenBeats() {
        for (m in Mood.values()) for (sec in listOf(3, 4, 6)) {
            val tl = Timeline.build(items(1, 3), spec(listOf(m), photoSec = sec))
            val photo = tl.shots.first { it.item.kind == ShotKind.PHOTO }
            val beat = 60_000_000L / m.bpm
            assertEquals(0L, (photo.slotUs / beat) % 2)
            assertTrue("$m $sec sn → ${photo.slotUs}", abs(photo.slotUs - sec * 1_000_000L) <= beat + 1)
            assertTrue(photo.slotUs >= 2_200_000L)
        }
    }

    @Test
    fun transitionsAreCenteredOnCutsAndNeverOverlapThreeShots() {
        for (style in TransitionStyle.values()) {
            val tl = Timeline.build(items(3, 10), spec(listOf(Mood.DUYGUSAL, Mood.NESELI, Mood.HUZURLU), style))
            for (i in 1 until tl.shots.size) {
                val a = tl.shots[i - 1]
                val b = tl.shots[i]
                assertTrue(b.transUs <= 0.45 * minOf(a.slotUs, b.slotUs) + 1)
                assertEquals(b.cutUs - b.transUs / 2, b.visStartUs)
                assertEquals(b.cutUs + b.transUs / 2, a.visEndUs)
                if (i >= 2) assertTrue("üç çekim üst üste", tl.shots[i - 2].visEndUs <= b.visStartUs)
            }
            assertEquals(Transition.NONE, tl.shots[0].transition)
        }
    }

    @Test
    fun classicUsesCrossfadeAndDipToBlackAtChapters() {
        val tl = Timeline.build(items(2, 6), spec(listOf(Mood.DUYGUSAL, Mood.DUYGUSAL), TransitionStyle.CLASSIC))
        for (s in tl.shots.drop(1)) {
            val prev = tl.shots[s.index - 1]
            val chapterEdge = s.item.kind != ShotKind.PHOTO || prev.item.kind != ShotKind.PHOTO
            assertEquals(if (chapterEdge) Transition.DIP_BLACK else Transition.CROSSFADE, s.transition)
        }
    }

    @Test
    fun fancyTransitionsDoNotRepeatBackToBack() {
        for (style in listOf(TransitionStyle.ELEGANT, TransitionStyle.DYNAMIC)) {
            val tl = Timeline.build(items(4, 40), spec(List(4) { Mood.NESELI }, style))
            var last = Transition.NONE
            val used = HashSet<Transition>()
            for (s in tl.shots.drop(1)) {
                used += s.transition
                if (s.transition != Transition.CROSSFADE) {
                    assertNotEquals("art arda ${s.transition}", last, s.transition)
                    last = s.transition
                }
            }
            assertTrue("$style çeşitlilik: $used", used.size >= 4)
        }
    }

    @Test
    fun atReturnsTransitionPairWithProgressHalfAtCut() {
        val tl = Timeline.build(items(1, 6), spec(listOf(Mood.HUZURLU)))
        val b = tl.shots[3]
        val (x, y, p) = tl.at(b.cutUs)
        assertEquals(tl.shots[2], x)
        assertEquals(b, y)
        assertEquals(0.5f, p, 0.02f)
        val (only, none, _) = tl.at(b.cutUs + b.transUs)
        assertEquals(b, only)
        assertEquals(null, none)
        // geçiş öncesi
        val (pre, n2, p2) = tl.at(b.visStartUs + 1)
        assertEquals(tl.shots[2], pre)
        assertEquals(b, n2)
        assertTrue(p2 < 0.05f)
    }

    @Test
    fun videosTooShortAreDroppedAndLongOnesCapped() {
        val short = Timeline.build(items(1, 3, videoUs = 2_000_000L), spec(listOf(Mood.NESELI)))
        assertEquals(1, short.dropped)
        assertTrue(short.shots.none { it.item.kind == ShotKind.VIDEO })

        val long = Timeline.build(items(1, 3, videoUs = 60_000_000L), spec(listOf(Mood.NESELI)))
        val v = long.shots.first { it.item.kind == ShotKind.VIDEO }
        assertTrue(v.slotUs <= 10_000_000L)
        assertTrue(v.srcStartUs in 0..1_000_000L)
        assertTrue(v.srcStartUs + v.visUs <= 60_000_000L)
    }

    @Test
    fun musicRunsStartOnPhraseAtTheCutAndCoverTheFilm() {
        val moods = listOf(Mood.HUZURLU, Mood.NESELI, Mood.HUZURLU)
        val tl = Timeline.build(items(3, 9), spec(moods))
        // her film anında en az bir parça çalıyor
        var t = 0L
        while (t < tl.totalUs) {
            assertTrue("$t anında müzik yok", tl.music.any { t >= it.filmStartUs && t < it.filmEndUs })
            t += 250_000L
        }
        // ruh hâli değişiminde yeni parça, kesme anında bir cümle başında
        val neseliCut = tl.shots.first { it.item.kind == ShotKind.CHAPTER && it.item.chapter == 1 }.cutUs
        val seg = tl.music.first { it.mood == Mood.NESELI }
        val posAtCut = seg.trackStartUs + (neseliCut - seg.filmStartUs)
        assertEquals(0L, posAtCut % (16 * (60_000_000L / 108)))
        // çapraz geçiş: eski parça kesmeden sonra da bir süre sürüyor, sonra susuyor
        val prev = tl.music.last { it.mood == Mood.HUZURLU && it.filmStartUs < neseliCut }
        assertTrue(prev.filmEndUs > neseliCut)
        assertEquals(0f, prev.gain(prev.filmEndUs), 0.001f)
        assertTrue(prev.gain(neseliCut) in 0.3f..0.7f)
        // aynı ruh hâli geri dönünce parça kaldığı yerden (yeni cümleden) devam eder
        val again = tl.music.last { it.mood == Mood.HUZURLU }
        val firstHuzurlu = tl.music.first { it.mood == Mood.HUZURLU }
        assertTrue(again.trackStartUs > firstHuzurlu.trackStartUs)
        // film sonunda sessizliğe iner
        val last = tl.music.last()
        assertEquals(tl.totalUs, last.filmEndUs)
        assertEquals(0f, last.gain(tl.totalUs), 0.001f)
    }

    @Test
    fun musicWrapsAtPhraseBoundaryWhenFilmIsLongerThanTrack() {
        val tl = Timeline.build(items(1, 150), spec(listOf(Mood.DUYGUSAL)))
        assertTrue(tl.totalUs > track)
        val beat = 60_000_000L / 68
        val segs = tl.music
        assertTrue(segs.size >= 2)
        for (i in 1 until segs.size) {
            assertEquals(segs[i - 1].filmEndUs, segs[i].filmStartUs)
            assertEquals(0L, segs[i].trackStartUs % (16 * beat))
            assertTrue(segs[i].trackStartUs + segs[i].lengthUs <= track - Timeline.TRACK_TAIL_US + 1)
        }
    }

    @Test
    fun duckingOnlyDuringVideosWithSound() {
        val tl = Timeline.build(items(1, 3, videoUs = 12_000_000L), spec(listOf(Mood.NESELI)))
        val v = tl.shots.first { it.item.kind == ShotKind.VIDEO }
        assertEquals(Timeline.DUCK_LEVEL, tl.duck((v.visStartUs + v.visEndUs) / 2), 0.001f)
        assertEquals(1f, tl.duck(0), 0.001f)
        assertEquals(1f, tl.videoGain(v, (v.visStartUs + v.visEndUs) / 2), 0.001f)
        assertEquals(0f, tl.videoGain(v, v.visStartUs), 0.001f)

        val silent = Timeline.build(items(1, 3, videoUs = 12_000_000L, audio = false), spec(listOf(Mood.NESELI)))
        val sv = silent.shots.first { it.item.kind == ShotKind.VIDEO }
        assertEquals(1f, silent.duck((sv.visStartUs + sv.visEndUs) / 2), 0.001f)
    }

    @Test
    fun ownMusicLoopsWithLongEdgesAndNoMusicHasNone() {
        val own = Timeline.build(items(1, 40), TimelineSpec(listOf(Mood.NESELI), music = MusicMode.OWN, ownTrackUs = 60_000_000L))
        assertTrue(own.music.size >= 2)
        assertEquals(own.totalUs, own.music.last().filmEndUs)
        assertEquals(Timeline.NO_MUSIC_BEAT_US * 0, own.shots[0].cutUs)
        val none = Timeline.build(items(1, 5), TimelineSpec(listOf(Mood.NESELI), music = MusicMode.NONE))
        assertTrue(none.music.isEmpty())
    }

    @Test
    fun chapterStartsListEveryChapterCard() {
        val tl = Timeline.build(items(3, 6), spec(listOf(Mood.NESELI, Mood.DUYGUSAL, Mood.HUZURLU)))
        assertEquals(3, tl.chapterStartsUs.size)
        assertTrue(tl.chapterStartsUs.zipWithNext().all { (a, b) -> b - a >= 10_000_000L })
    }

    @Test
    fun yearCardsAreLongerThanNormalCards() {
        val normal = Timeline.build(items(1, 3), TimelineSpec(listOf(Mood.NESELI), trackUs = tracks))
        val year = Timeline.build(items(1, 3), TimelineSpec(listOf(Mood.NESELI), chapterYearCard = listOf(true), trackUs = tracks))
        val n = normal.shots.first { it.item.kind == ShotKind.CHAPTER }.slotUs
        val y = year.shots.first { it.item.kind == ShotKind.CHAPTER }.slotUs
        assertTrue(y > n)
    }

    @Test
    fun kenBurnsStaysInsideTheFrame() {
        for (i in 0 until 30) for (full in listOf(true, false)) {
            val m = Motion.forShot(ShotKind.PHOTO, i, 6_000_000L, (i % 7) / 6f, (i % 5) / 4f, full)
            for (k in 0..20) {
                val (s, x, y) = m.at(k / 20f).let { Triple(it[0], it[1], it[2]) }
                assertTrue(s in 1f..1.121f)
                assertTrue(x - 0.5f / s >= -1e-4f && x + 0.5f / s <= 1 + 1e-4f)
                assertTrue(y - 0.5f / s >= -1e-4f && y + 0.5f / s <= 1 + 1e-4f)
            }
        }
    }

    @Test
    fun rampsAreSmoothAndBounded() {
        assertEquals(0f, Ramp.up(0, 10, 20))
        assertEquals(1f, Ramp.up(30, 10, 20))
        assertEquals(0.5f, Ramp.up(15, 10, 20), 1e-4f)
        assertEquals(0.5f, Ramp.down(15, 10, 20), 1e-4f)
        assertEquals(1f, Ramp.up(10, 10, 10))
    }

    @Test
    fun montageVideosStartAtTheirBestMoment() {
        val its = listOf(
            Item(ShotKind.INTRO, 0, ref = 0),
            Item(ShotKind.CHAPTER, 0, ref = 1),
            Item(ShotKind.VIDEO, 0, 1, 30_000_000L, true, ref = 2, preferStartUs = 12_000_000L, maxUs = 6_000_000L),
            Item(ShotKind.VIDEO, 0, 2, 30_000_000L, true, ref = 3, preferStartUs = 27_000_000L, maxUs = 6_000_000L),
            Item(ShotKind.OUTRO, 0, ref = 4),
        )
        val tl = Timeline.build(its, TimelineSpec(listOf(Mood.NESELI), trackUs = tracks, duckLevel = 0.6f, videoLevel = 0.5f))
        val v = tl.shots.filter { it.item.kind == ShotKind.VIDEO }
        assertEquals(2, v.size)
        // 6 sn sınırı: 108 bpm'de 10 vuruş (5.56 sn)
        assertTrue(v[0].slotUs in 5_000_000L..6_000_000L)
        // en iyi an kesmede görünür (giriş geçişinin yarısı kadar önce başlar)
        assertEquals(12_000_000L - v[0].transUs / 2, v[0].srcStartUs)
        // kaynağın sonuna 3 sn kala istenmiş: kalan kısım kadar kısa kesit, kaynak taşmaz
        assertTrue(v[1].srcStartUs + v[1].visUs <= 30_000_000L)
        assertTrue(v[1].slotUs <= 3_000_000L)
        // müzik videolarda yalnızca 0.6'ya iner, video sesi yarıda
        val mid = (v[0].visStartUs + v[0].visEndUs) / 2
        assertEquals(0.6f, tl.duck(mid), 1e-3f)
        assertEquals(0.5f, tl.videoGain(v[0], mid), 1e-3f)
    }
}
