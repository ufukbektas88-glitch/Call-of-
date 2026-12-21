package com.ailefilmi.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class TemplatesTest {
    private val tz = TimeZone.getTimeZone("Europe/Istanbul")

    private fun ms(y: Int, m: Int, d: Int, h: Int = 12): Long =
        Calendar.getInstance(tz).apply { clear(); set(y, m - 1, d, h, 0, 0) }.timeInMillis

    private var n = 0

    private fun photo(t: Long, persons: Set<Int>, tags: Int = 0, cat: Category = Category.FAMILY, smile: Float = 0.5f): Clip {
        val faces = persons.map { p -> Face(0.3f, 0.3f, 0.2f, 0.2f, smile, 0.9f, 120f, null).also { it.person = p } }
        return Clip("p${n++}", false, t, width = 3000, height = 2000, sharpness = 300.0, faces = faces.size,
            faceList = faces, persons = persons, tags = tags, category = cat, score = 50.0 + (n % 7), smile = smile)
    }

    private fun video(t: Long, persons: Set<Int>, durMs: Long = 20_000): Clip {
        val samples = (0 until 6).map { k ->
            val faces = persons.map { p -> Face(0.3f, 0.3f, 0.1f + 0.05f * k, 0.2f, 0.2f * k, 0.9f, 120f, null).also { it.person = p } }
            VideoSample(durMs * 1000 * (k + 1) / 7, faces, 200f)
        }
        return Clip("v${n++}", true, t, durationMs = durMs, samples = samples, persons = persons, score = 40.0)
    }

    private val elif = PersonInfo(1, "Elif", ms(2016, 5, 10, 8))
    private val zeynep = PersonInfo(2, "Zeynep", ms(2019, 9, 3, 8))
    private val anne = PersonInfo(3, "", -1)

    private fun archive(): TemplateInput {
        val photos = ArrayList<Clip>()
        // 2016–2024: her ay birkaç kare
        for (y in 2016..2024) for (m in 1..12) for (d in listOf(3, 12, 21)) {
            val t = ms(y, m, d)
            val who = mutableSetOf<Int>()
            if (t >= elif.birthMs) who += 1
            if (t >= zeynep.birthMs && d != 3) who += 2
            if (d == 21) who += 3
            if (who.isEmpty()) continue
            photos += photo(t, who, smile = if (d == 12) 0.9f else 0.3f, cat = if (m in 6..8) Category.HOLIDAY else Category.FAMILY,
                tags = if (m in 6..8) Tags.BEACH else 0)
        }
        // doğum günleri (pastalı)
        for (y in 2017..2024) {
            repeat(3) { photos += photo(ms(y, 5, 10) + it * 3600_000L, setOf(1), Tags.CAKE, Category.CELEBRATION) }
            if (y >= 2020) repeat(3) { photos += photo(ms(y, 9, 3) + it * 3600_000L, setOf(2), Tags.CAKE, Category.CELEBRATION) }
        }
        // bayramlar: 2023 Ramazan 21 Nisan, Kurban 28 Haziran; 2024 Ramazan 10 Nisan, Kurban 16 Haziran
        for (t in listOf(ms(2023, 4, 21), ms(2023, 6, 28), ms(2024, 4, 10), ms(2024, 6, 16))) repeat(4) { photos += photo(t + it * 3600_000L, setOf(1, 2)) }
        // yılbaşı ve kar
        for (y in 2019..2023) repeat(3) { photos += photo(ms(y, 12, 31, 22) + it * 60_000L, setOf(1, 2), Tags.NEW_YEAR) }
        for (y in 2018..2023) repeat(3) { photos += photo(ms(y, 1, 15) + it * 60_000L, setOf(1), Tags.SNOW) }
        val videos = (0 until 40).map { video(ms(2017 + it / 6, 1 + it % 12, 15), if (it % 3 == 0) setOf(1, 2) else setOf(1)) }
        val ev = Selector.assignEvents(Selector.chrono(photos + videos))
        return TemplateInput(ev.filter { !it.isVideo }, ev.filter { it.isVideo }, listOf(elif, zeynep, anne), tz = tz, nowMs = ms(2024, 12, 31))
    }

    @Test
    fun catalogHasManyVariations() {
        val cat = Templates.catalog(archive())
        val ids = cat.map { it.id }.toSet()
        assertTrue("yalnızca ${cat.size} şablon: $ids", cat.size >= 50)
        for (id in listOf(
            "aile_donem", "aile_yil", "aile_karisik", "en_iyi_100", "kisa_ozet", "hep_birlikte", "cocuklar", "p1_p2",
            "p1_hikaye", "p1_ilkyil", "p1_dogumgunu", "p2_dogumgunu", "p1_video", "bayramlar", "yilbasi", "kis", "yaz",
            "yil2024", "v_aile", "v_kisa",
        )) assertTrue("eksik: $id", id in ids)
        // adsız kişiye kişisel şablon yok
        assertTrue(ids.none { it.startsWith("p3_") })
        assertEquals(cat.size, ids.size)
    }

    @Test
    fun magicPicksSensibleFilm() {
        val inp = archive()
        val cat = Templates.catalog(inp)
        assertEquals("p1_hikaye", Templates.magic(cat, listOf(elif), 9)?.id)
        assertEquals("cocuklar", Templates.magic(cat, listOf(elif, zeynep), 9)?.id)
        assertEquals("aile_yil", Templates.magic(cat, emptyList(), 9)?.id)
        assertEquals("aile_donem", Templates.magic(cat, emptyList(), 1)?.id)
        assertEquals(null, Templates.magic(emptyList(), emptyList(), 1))
    }

    @Test
    fun everyTemplateBuilds() {
        val inp = archive()
        for (t in Templates.catalog(inp)) {
            val p = Templates.build(t.id, inp)
            assertNotNull("kurulamadı: ${t.id}", p)
            p!!
            assertTrue(t.id, p.chapters.isNotEmpty() && p.chapters.all { it.clips.isNotEmpty() })
            val uris = p.chapters.flatMap { it.clips }.map { it.uri }
            assertEquals("tekrarlı kare: ${t.id}", uris.size, uris.toSet().size)
            assertTrue(p.filmTitle.isNotBlank())
        }
    }

    @Test
    fun storyIsSplitByAge() {
        val p = Templates.build("p1_hikaye", archive())!!
        val titles = p.chapters.map { it.title }
        assertEquals("İlk günler", titles.first().let { if (it.startsWith("İlk")) "İlk günler" else it })
        assertTrue(titles.toString(), titles.any { it == "3 yaşında" })
        assertTrue(p.chapters.flatMap { it.clips }.all { 1 in it.persons })
        assertEquals("Elif'in Hikâyesi", p.filmTitle)
    }

    @Test
    fun birthdaysGetOneChapterPerAge() {
        val p = Templates.build("p2_dogumgunu", archive())!!
        val titles = p.chapters.map { it.title }
        assertTrue(titles.toString(), titles.containsAll(listOf("1. yaş günü", "2. yaş günü", "5. yaş günü")))
    }

    @Test
    fun bayramChaptersAreNamed() {
        val p = Templates.build("bayramlar", archive())!!
        val titles = p.chapters.map { it.title }
        assertTrue(titles.toString(), titles.containsAll(listOf("Ramazan Bayramı 2023", "Kurban Bayramı 2023", "Ramazan Bayramı 2024", "Kurban Bayramı 2024")))
    }

    @Test
    fun montageUsesShortBestWindows() {
        val p = Templates.build("v_aile", archive())!!
        assertTrue(p.montage)
        val clips = p.chapters.flatMap { it.clips }
        assertTrue(clips.all { it.isVideo && it.maxUs == Templates.MONTAGE_US && it.startUs >= 0 })
        // en iyi an: yüzün en büyük olduğu son örnek (6/7 · 20 sn ≈ 17.1 sn) → pencere süreyi aşmaz
        assertTrue(clips.all { it.startUs + Templates.MONTAGE_US <= it.durationMs * 1000 })
        assertTrue(clips.all { it.startUs >= 10_000_000L })
    }

    @Test
    fun hijriDatesMatchTurkishHolidays() {
        // Diyanet: Ramazan Bayramı 1. gün 10 Nisan 2024, 21 Nisan 2023, 30 Mart 2025; Kurban 16 Haziran 2024
        assertEquals("Ramazan Bayramı", Holidays.bayram(ms(2024, 4, 10), tz))
        assertEquals("Ramazan Bayramı", Holidays.bayram(ms(2023, 4, 21), tz))
        assertEquals("Ramazan Bayramı", Holidays.bayram(ms(2025, 3, 30), tz))
        assertEquals("Kurban Bayramı", Holidays.bayram(ms(2024, 6, 16), tz))
        assertEquals("Kurban Bayramı", Holidays.bayram(ms(2019, 8, 11), tz))
        assertNull(Holidays.bayram(ms(2024, 5, 20), tz))
        assertNull(Holidays.bayram(ms(2024, 3, 15), tz))
    }

    @Test
    fun otherSpecialDays() {
        assertEquals(2024, Holidays.newYear(ms(2023, 12, 31), tz))
        assertEquals(2024, Holidays.newYear(ms(2024, 1, 1), tz))
        assertNull(Holidays.newYear(ms(2024, 1, 5), tz))
        assertEquals("Anneler Günü", Holidays.parentsDay(ms(2024, 5, 12), tz))
        assertEquals("Babalar Günü", Holidays.parentsDay(ms(2024, 6, 16), tz))
        assertTrue(Holidays.childrensDay(ms(2022, 4, 23), tz))
    }

    @Test
    fun birthdayAgeWindow() {
        val b = ms(2016, 5, 10, 8)
        assertEquals(3, Templates.birthdayAge(b, ms(2019, 5, 10), tz))
        assertEquals(3, Templates.birthdayAge(b, ms(2019, 5, 13), tz))
        assertEquals(3, Templates.birthdayAge(b, ms(2019, 5, 8), tz))
        assertNull(Templates.birthdayAge(b, ms(2019, 5, 20), tz))
        assertNull(Templates.birthdayAge(b, ms(2019, 4, 30), tz))
        // 29 Şubat doğumlu
        val leap = ms(2016, 2, 29)
        assertEquals(1, Templates.birthdayAge(leap, ms(2017, 2, 28), tz))
    }

    @Test
    fun ageTitles() {
        assertEquals("İlk günler", Templates.ageTitle(0, 1))
        assertEquals("İlk 3 ay", Templates.ageTitle(0, 3))
        assertEquals("6–9 ay", Templates.ageTitle(6, 9))
        assertEquals("2 yaşında", Templates.ageTitle(24, 36))
        assertEquals("3–4 yaş", Templates.ageTitle(36, 60))
        assertEquals("Bebeklikten 1 yaşına", Templates.ageTitle(6, 24))
    }
}
