package com.ailefilmi.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class SelectorTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private fun ms(y: Int, m: Int, d: Int, h: Int = 12): Long =
        Calendar.getInstance(utc).apply { clear(); set(y, m - 1, d, h, 0, 0) }.timeInMillis

    private fun p(t: Long, score: Double = 50.0, cat: Category = Category.DAILY, ev: Int = 0, uri: String = "u$t") =
        Clip(uri, false, t, score = score, category = cat, event = ev)

    @Test
    fun eventsSplitOnGapAndUnknownsShareOne() {
        val h = 3600_000L
        val t0 = ms(2020, 5, 1)
        val sorted = listOf(p(t0), p(t0 + h), p(t0 + 2 * h), p(t0 + 10 * h), p(t0 + 11 * h), p(-1, uri = "a"), p(-1, uri = "b"))
        val ev = Selector.assignEvents(sorted).map { it.event }
        assertEquals(listOf(0, 0, 0, 1, 1, Selector.UNKNOWN_EVENT, Selector.UNKNOWN_EVENT), ev)
    }

    @Test
    fun eventStartsMarkedOnSelectedClips() {
        val a = p(1, ev = 0); val b = p(2, ev = 0); val c = p(3, ev = 2)
        assertEquals(listOf(true, false, true), Selector.markEventStarts(listOf(a, b, c)).map { it.eventStart })
    }

    @Test
    fun qualityPrefersSharpSmilingWellExposed() {
        val good = Clip("g", false, 1, width = 4000, height = 3000, sharpness = 600.0, brightness = 120f, contrast = 60f,
            faces = 3, smile = 0.9f, eyesOpen = 0.9f, faceArea = 0.1f)
        val blurry = good.copy(sharpness = 20.0)
        val dark = good.copy(brightness = 20f)
        val noSmile = good.copy(smile = 0f, eyesOpen = 0.1f)
        assertTrue(Selector.quality(good) > Selector.quality(blurry))
        assertTrue(Selector.quality(good) > Selector.quality(dark))
        assertTrue(Selector.quality(good) > Selector.quality(noSmile))
        assertTrue(Selector.quality(good) <= 100.0)
        assertTrue(Selector.quality(good.copy(junk = true)) < 0)
    }

    @Test
    fun resolveTarget() {
        assertEquals(40, Selector.autoTarget(40))               // arşiv küçükse hepsi
        assertEquals(100, Selector.autoTarget(100))
        assertEquals(100, Selector.autoTarget(200))             // %25 = 50 → en az 100
        assertEquals(250, Selector.autoTarget(1000))
        assertEquals(300, Selector.autoTarget(50_000))          // tavan
        assertEquals(250, Selector.resolveTarget(0, 1000))
        assertEquals(1000, Selector.resolveTarget(-1, 1000))
        assertEquals(200, Selector.resolveTarget(200, 1000))
        assertEquals(80, Selector.resolveTarget(200, 80))
    }

    @Test
    fun pickReturnsRequestedCountChronologically() {
        val clips = (0 until 300).map { p(1000L + it, score = (it * 37 % 100).toDouble(), ev = it / 30) }
        val out = Selector.pick(clips, 100)
        assertEquals(100, out.size)
        assertEquals(out.sortedBy { it.timeMs }, out)
        assertEquals(100, out.map { it.uri }.toSet().size)
    }

    @Test
    fun pickGivesEveryEventAShareAndDoesNotLetOneEventDominate() {
        val big = (0 until 200).map { p(1000L + it, score = 80.0, ev = 0) }
        val mid = (0 until 20).map { p(5000L + it, score = 60.0, ev = 1) }
        val tiny = (0 until 3).map { p(9000L + it, score = 55.0, ev = 2) }
        val out = Selector.pick(big + mid + tiny, 60)
        val counts = out.groupingBy { it.event }.eachCount()
        assertEquals(60, out.size)
        assertTrue("küçük olay da yer almalı: $counts", (counts[2] ?: 0) >= 1)
        assertTrue("orta olay da yer almalı: $counts", (counts[1] ?: 0) >= 5)
        assertTrue("büyük olay filmi doldurmamalı: $counts", (counts[0] ?: 0) < 50)
    }

    @Test
    fun pickPrefersHigherScoresWithinAnEvent() {
        val clips = (0 until 10).map { p(100L + it, score = it.toDouble(), ev = 0) }
        val out = Selector.pick(clips, 3).map { it.score }.toSet()
        assertEquals(setOf(7.0, 8.0, 9.0), out)
    }

    @Test
    fun pickReturnsEverythingWhenTargetIsLarge() {
        val clips = (0 until 10).map { p(100L + it, ev = it % 2) }
        assertEquals(10, Selector.pick(clips, 500).size)
        assertEquals(0, Selector.pick(clips, 0).size)
    }

    @Test
    fun videosLimitedOnePerEventAndByRatio() {
        val v = (0 until 30).map { Clip("v$it", true, 1000L + it, durationMs = 8000L + it, event = it) }
        assertEquals(5, Selector.pickVideos(v, 20).size)         // en az 5
        assertEquals(30, Selector.pickVideos(v, 300).size.coerceAtMost(30)) // %15 de 45 → hepsi
        val sameEvent = (0 until 5).map { Clip("w$it", true, 2000L + it, durationMs = 9000, event = 1) }
        assertEquals(1, Selector.pickVideos(sameEvent, 100).size)
        val tooShort = listOf(Clip("s", true, 1, durationMs = 1500, event = 0))
        assertEquals(0, Selector.pickVideos(tooShort, 100).size)
    }

    @Test
    fun timeChaptersGetNostalgicMoodWhenOld() {
        val old = (1..10).map { p(ms(2012, 6, it), cat = Category.FAMILY) }
        val recent = (1..10).map { p(ms(2024, 6, it), cat = Category.CELEBRATION) }
        val ch = Selector.buildChapters(Layout.TIME, old + recent, utc)
        assertEquals(2, ch.size)
        assertEquals(Mood.NOSTALJIK, ch[0].mood)
        assertEquals(Mood.NESELI, ch[1].mood)   // kutlama → neşeli
    }

    @Test
    fun categoryChaptersFollowStoryOrderAndMergeSmallOnes() {
        val celebr = (1..8).map { p(ms(2022, 1, it), cat = Category.CELEBRATION) }
        val family = (1..9).map { p(ms(2022, 2, it), cat = Category.FAMILY) }
        val fewPets = (1..2).map { p(ms(2022, 3, it), cat = Category.PETS) }
        val daily = (1..7).map { p(ms(2022, 4, it), cat = Category.DAILY) }
        val ch = Selector.buildChapters(Layout.CATEGORY, celebr + family + fewPets + daily, utc)
        assertEquals(listOf(Category.CELEBRATION.tr, Category.FAMILY.tr, Category.DAILY.tr), ch.map { it.title })
        assertEquals(9, ch.last().clips.size)    // 7 günlük + 2 hayvan
        assertEquals(ch.last().clips.sortedBy { it.timeMs }, ch.last().clips)
        assertEquals(Mood.NESELI, ch[0].mood)
        assertEquals(Mood.DUYGUSAL, ch[1].mood)
    }

    @Test
    fun musicPlanCoversTotalTimeAndContinuesAcrossRuns() {
        val tracks = mapOf(Mood.NESELI to 220_000L, Mood.DUYGUSAL to 220_000L)
        val runs = listOf(
            Selector.Run(Mood.NESELI, 60_000, false),
            Selector.Run(Mood.DUYGUSAL, 30_000, true),
            Selector.Run(Mood.NESELI, 40_000, false),
        )
        val plan = Selector.planMusic(runs, tracks)
        assertEquals(130_000L, plan.sumOf { it.lengthMs })
        assertEquals(listOf(0L, 0L, 60_000L), plan.map { it.startMs })    // neşeli kaldığı yerden devam eder
        assertEquals(listOf(false, true, false), plan.map { it.duck })
    }

    @Test
    fun musicPlanMergesAdjacentSameMoodAndWrapsAtTrackEnd() {
        val tracks = mapOf(Mood.HUZURLU to 100_000L)    // kullanılabilir 96 sn
        val plan = Selector.planMusic(
            listOf(Selector.Run(Mood.HUZURLU, 50_000, false), Selector.Run(Mood.HUZURLU, 100_000, true)), tracks,
        )
        assertEquals(150_000L, plan.sumOf { it.lengthMs })
        assertTrue(plan.all { it.endMs <= 96_000L })
        assertEquals(0L, plan.first().startMs)
        assertTrue(plan.size >= 2)
        assertTrue(plan.all { it.duck })    // birleşen koşuda video varsa hepsi kısık
    }

    @Test
    fun oldYearsKeepTheirShareAgainstSharperNewPhotos() {
        val tz = java.util.TimeZone.getTimeZone("UTC")
        fun at(y: Int, i: Int) = java.util.Calendar.getInstance(tz).apply { clear(); set(y, 0, 1); add(java.util.Calendar.DAY_OF_YEAR, i * 3) }.timeInMillis
        // 2016-2018: az ve düşük puanlı (eski telefon); 2023-2025: çok ve yüksek puanlı
        val old = (2016..2018).flatMap { y -> (0 until 120).map { i -> Clip("o$y-$i", false, at(y, i), score = 20.0 + i % 7, event = y * 1000 + i / 4) } }
        val new = (2023..2025).flatMap { y -> (0 until 1500).map { i -> Clip("n$y-$i", false, at(y, i % 120) + i, score = 60.0 + i % 11, event = y * 1000 + i / 10) } }
        val out = Selector.pick(old + new, 200, tz)
        assertEquals(200, out.size)
        val perYear = out.groupingBy { java.util.Calendar.getInstance(tz).apply { timeInMillis = it.timeMs }.get(java.util.Calendar.YEAR) }.eachCount()
        for (y in 2016..2018) assertTrue("$y: ${perYear[y]}", (perYear[y] ?: 0) >= 15)
        for (y in 2023..2025) assertTrue((perYear[y] ?: 0) > (perYear[2016] ?: 0))
    }

    @Test
    fun videosAreSpreadOverYears() {
        val tz = java.util.TimeZone.getTimeZone("UTC")
        fun at(y: Int, i: Int) = java.util.Calendar.getInstance(tz).apply { clear(); set(y, 0, 1); add(java.util.Calendar.DAY_OF_YEAR, i * 5) }.timeInMillis
        // 2012-2025, her yıl 40 video; hepsi aynı uygunlukta (eski sürüm hepsini ilk yıldan alıyordu)
        val vids = (2012..2025).flatMap { y -> (0 until 40).map { i -> Clip("v$y-$i", true, at(y, i), durationMs = 12_000, event = y * 100 + i) } }
        val out = Selector.pickVideos(vids, 200, tz)
        val perYear = out.groupingBy { java.util.Calendar.getInstance(tz).apply { timeInMillis = it.timeMs }.get(java.util.Calendar.YEAR) }.eachCount()
        assertEquals("$perYear", 14, perYear.size)
        assertTrue("$perYear", perYear.values.max() - perYear.values.min() <= 1)
    }
}
