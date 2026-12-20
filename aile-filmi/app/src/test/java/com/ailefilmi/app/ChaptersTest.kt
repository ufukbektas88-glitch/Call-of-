package com.ailefilmi.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class ChaptersTest {
    private val utc = TimeZone.getTimeZone("UTC")

    private fun ms(y: Int, m: Int, d: Int): Long =
        Calendar.getInstance(utc).apply { clear(); set(y, m - 1, d, 12, 0, 0) }.timeInMillis

    private fun photo(t: Long, hash: Long = t, sharp: Double = 100.0) =
        Clip("u$t", false, t, hash = hash, sharpness = sharp)

    @Test
    fun sortPutsUnknownDatesLastInPickOrder() {
        val a = photo(-1).copy(uri = "a")
        val b = photo(ms(2020, 1, 1))
        val c = photo(-1).copy(uri = "c")
        val d = photo(ms(2019, 1, 1))
        val out = Chapters.sort(listOf(a, b, c, d))
        assertEquals(listOf(d, b, a, c), out)
    }

    @Test
    fun dedupeKeepsSharperOfNearDuplicates() {
        val blurry = photo(1, hash = 0b1111L, sharp = 30.0)
        val sharp = photo(2, hash = 0b1110L, sharp = 90.0)
        val other = photo(3, hash = -1L, sharp = 50.0)
        val (kept, removed) = Chapters.dedupe(listOf(blurry, sharp, other))
        assertEquals(1, removed)
        assertEquals(listOf(sharp, other), kept)
    }

    @Test
    fun dedupeNeverDropsVideos() {
        val v1 = Clip("v1", true, 1, durationMs = 5000)
        val v2 = Clip("v2", true, 2, durationMs = 5000)
        val (kept, removed) = Chapters.dedupe(listOf(v1, v2))
        assertEquals(0, removed)
        assertEquals(2, kept.size)
    }

    @Test
    fun dedupeIgnoresFarApartPhotosBeyondWindow() {
        val dup = photo(1, hash = 7L)
        val rnd = java.util.Random(42)
        val fillers = (2..(Config.DUP_WINDOW + 2)).map { photo(it.toLong(), hash = rnd.nextLong()) }
        val again = photo(100, hash = 7L)
        val all = listOf(dup) + fillers + again
        // Test geçerli olsun diye: 7L'den ve birbirlerinden uzak olmalılar.
        for (i in 0 until all.size - 1) for (j in i + 1 until all.size - 1) {
            assertTrue(java.lang.Long.bitCount(all[i].hash xor all[j].hash) > Config.DUP_MAX_HAMMING)
        }
        val (kept, removed) = Chapters.dedupe(all)
        assertEquals(0, removed)
        assertEquals(fillers.size + 2, kept.size)
    }

    @Test
    fun groupSplitsOnYearChange() {
        val clips = (20..26).map { photo(ms(2019, 12, it)) } + (1..6).map { photo(ms(2020, 1, it)) }
        val ch = Chapters.group(clips, utc)
        assertEquals(2, ch.size)
        assertEquals("Aralık 2019", ch[0].title)
        assertEquals("Ocak 2020", ch[1].title)
    }

    @Test
    fun tinyChaptersMergeIntoNearestNeighbour() {
        // Ekran görüntüsündeki durum: Aralık 2026'da tek anı ayrı bölüm olmamalı
        val autumn = (1..19).map { photo(ms(2026, 10, it)) }
        val single = listOf(photo(ms(2026, 11, 30)))
        val nextYear = (1..6).map { photo(ms(2027, 3, it)) }
        val ch = Chapters.group(autumn + single + nextYear, utc)
        assertTrue(ch.all { it.clips.size >= Config.CHAPTER_MERGE_BELOW })
        assertEquals(26, ch.sumOf { it.clips.size })
        assertEquals(20, ch[0].clips.size)     // Ekim'e daha yakın
        assertEquals("Ekim – Kasım 2026", ch[0].title)
    }

    @Test
    fun mergedChapterAcrossYearsGetsMonthYearTitle() {
        val clips = (1..3).map { photo(ms(2025, 11, it)) } + (1..3).map { photo(ms(2026, 1, it)) }
        val ch = Chapters.group(clips, utc)
        assertEquals(1, ch.size)
        assertEquals("Kasım 2025 – Ocak 2026", ch[0].title)
    }

    @Test
    fun yearLayoutOneChapterPerYearWithBigCards() {
        val clips = (1..6).map { photo(ms(2018, 5, it)) } + (1..2).map { photo(ms(2019, 7, it)) } +
            (1..9).map { photo(ms(2021, 8, it)) } + photo(-1)
        val ch = Chapters.groupByYear(clips, utc)
        assertEquals(listOf("2018 – 2019", "2021", Chapters.UNKNOWN_TITLE), ch.map { it.title })
        assertTrue(ch[0].yearCard && ch[1].yearCard)
        assertEquals(8, ch[0].clips.size)
    }

    @Test
    fun mixedLayoutInterleavesYearsAndGroupsByMood() {
        var ev = 0
        val clips = (2015..2024).flatMap { y ->
            val e = ev++
            (1..3).map { photo(ms(y, 6, it)).copy(event = e, category = if (y % 2 == 0) Category.HOLIDAY else Category.CELEBRATION) }
        }
        val ch = Selector.buildChapters(Layout.MIXED, clips, utc)
        assertEquals(clips.size, ch.sumOf { it.clips.size })
        // 2018 ve öncesi (en yeniden 6+ yıl eski) nostaljik bölüme gider
        assertEquals(listOf("Huzurlu anlar", "Neşeli anlar", "Eski günler"), ch.map { it.title })
        assertEquals(12, ch[2].clips.size)
        for (c in ch) {
            // olay içi sıra korunur
            c.clips.groupBy { it.event }.values.forEach { e -> assertEquals(e.sortedBy { it.timeMs }, e) }
            assertTrue(c.clips.first().eventStart)
        }
    }

    @Test
    fun groupSplitsOnLongGapOnlyWhenChapterIsBigEnough() {
        val small = (1..3).map { photo(ms(2021, 1, it)) } + photo(ms(2021, 6, 1))
        assertEquals(1, Chapters.group(small, utc).size)

        val big = (1..Config.CHAPTER_MIN_CLIPS).map { photo(ms(2021, 1, it)) } + (1..5).map { photo(ms(2021, 6, it)) }
        val ch = Chapters.group(big, utc)
        assertEquals(2, ch.size)
        assertEquals("Ocak 2021", ch[0].title)
        assertEquals("Haziran 2021", ch[1].title)
    }

    @Test
    fun groupTitlesSpanMonthsAndAppendsUnknown() {
        val clips = listOf(photo(ms(2022, 3, 5)), photo(ms(2022, 5, 20)), photo(-1))
        val ch = Chapters.group(clips, utc)
        assertEquals("Mart – Mayıs 2022", ch[0].title)
        assertEquals(Chapters.UNKNOWN_TITLE, ch[1].title)
    }

    @Test
    fun timestampFormats() {
        assertEquals("0:00", Chapters.timestamp(0))
        assertEquals("1:05", Chapters.timestamp(65_000))
        assertEquals("1:01:01", Chapters.timestamp(3_661_000))
    }

    @Test
    fun averageHashAndSharpness() {
        val flat = IntArray(64) { 100 }
        assertEquals(-1L, ImageStats.averageHash(flat)) // hepsi >= ortalama
        val grad = IntArray(64) { it * 4 }
        assertEquals(32, java.lang.Long.bitCount(ImageStats.averageHash(grad)))

        val w = 16
        val flatImg = IntArray(w * w) { 128 }
        val checker = IntArray(w * w) { if ((it / w + it % w) % 2 == 0) 0 else 255 }
        assertEquals(0.0, ImageStats.laplacianVariance(flatImg, w, w), 1e-9)
        assertTrue(ImageStats.laplacianVariance(checker, w, w) > 1e5)
    }
}
