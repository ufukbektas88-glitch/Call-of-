package com.ailefilmi.app

import java.util.Calendar
import java.util.TimeZone
import kotlin.math.max
import kotlin.math.min

/*
 * Film şablonları (saf Kotlin; birim testleri var). Katalog arşive ve seçilen kişilere göre dinamik
 * üretilir: genel filmler, her adlı kişi için hikâye/ilk yıl/doğum günleri/gülüşler/video kolajı,
 * kardeşler, bayramlar, yılbaşı, mevsimler, yıl özetleri ve yalnızca videolardan kısa kesit kolajları.
 * Yeterli malzemesi olmayan şablon listelenmez.
 */

enum class TplGroup(val tr: String) {
    GENEL("Genel filmler"),
    KISI("Kişiye özel"),
    BIRLIKTE("Birlikte"),
    OZEL("Özel günler"),
    MEVSIM("Mevsimler ve yerler"),
    YIL("Yıllar ve aylar"),
    VIDEO("Video kolajları (kısa kesitler)"),
}

data class FilmTemplate(
    val id: String,
    val group: TplGroup,
    val title: String,
    val desc: String,
    val photos: Int,
    val videos: Int,
    /** Kartta gösterilecek kapak karesi. */
    val cover: Clip? = null,
)

/** Şablondan çıkan film: bölümler ve ayar üzerine yazmaları (null = kullanıcının ayarı). */
data class Production(
    val template: FilmTemplate,
    val filmTitle: String,
    val chapters: List<Chapter>,
    val layout: Layout = Layout.TIME,
    val photoSec: Int? = null,
    val maxVideoSec: Int? = null,
    val transitions: TransitionStyle? = null,
    /** Video kolajı: kısa kesitler, müzik baskın. */
    val montage: Boolean = false,
)

data class PersonInfo(val id: Int, val name: String, val birthMs: Long) {
    val named get() = name.isNotBlank()
}

/**
 * [photos]/[videos]: filme girebilecek (aile filtresinden geçmiş, puanlı, olay no'lu) kareler.
 * Kişisiz kareler (manzara, pasta…) [Clip.persons] boş olarak gelir. [people]: seçili kişiler.
 */
class TemplateInput(
    val photos: List<Clip>,
    val videos: List<Clip>,
    val people: List<PersonInfo>,
    val targetCount: Int = 0,
    val includeVideos: Boolean = true,
    val tz: TimeZone = TimeZone.getDefault(),
    val nowMs: Long = System.currentTimeMillis(),
)

object Templates {
    const val MIN_PHOTOS = 10
    private val MONTHS_TR = arrayOf("Ocak", "Şubat", "Mart", "Nisan", "Mayıs", "Haziran", "Temmuz", "Ağustos", "Eylül", "Ekim", "Kasım", "Aralık")
    const val MIN_VIDEOS = 5
    private const val DAY = 24L * 3600 * 1000

    // ================================================================== katalog

    private class Def(
        val id: String,
        val group: TplGroup,
        val title: String,
        val desc: String,
        val photo: (Clip) -> Boolean,
        val video: ((Clip) -> Boolean)? = null,
        val minPhotos: Int = MIN_PHOTOS,
        val videoOnly: Boolean = false,
        val build: (List<Clip>, List<Clip>, Def) -> Production?,
    )

    fun catalog(inp: TemplateInput): List<FilmTemplate> {
        val used = HashSet<String>()
        return defs(inp).mapNotNull { d ->
            val ps = if (d.videoOnly) emptyList() else inp.photos.filter(d.photo)
            val vs = d.video?.let { f -> inp.videos.filter(f) } ?: emptyList()
            val ok = if (d.videoOnly) vs.size >= MIN_VIDEOS else ps.size >= d.minPhotos
            if (ok) FilmTemplate(d.id, d.group, d.title, d.desc, ps.size, vs.size, coverOf(if (d.videoOnly) vs else ps, used)) else null
        }
    }

    /**
     * "Sihirli film": katalogdan en uygun filmi seçer.
     * Tek kişi seçiliyse onun hikâyesi; birden çok çocuk varsa "Çocuklarımız büyüyor";
     * arşiv 3+ yıla yayılıyorsa her yılın eşit pay aldığı "Yıl yıl ailemiz"; yoksa dönem dönem aile filmi.
     */
    fun magic(list: List<FilmTemplate>, selected: List<PersonInfo>, years: Int): FilmTemplate? {
        fun id(x: String) = list.firstOrNull { it.id == x && it.photos >= 20 }
        if (selected.size == 1) id("p${selected[0].id}_hikaye")?.let { return it }
        if (selected.count { it.birthMs >= 0 } >= 2) id("cocuklar")?.let { return it }
        if (years >= 3) id("aile_yil")?.let { return it }
        return id("aile_donem") ?: list.filter { it.group == TplGroup.GENEL }.maxByOrNull { it.photos } ?: list.firstOrNull()
    }

    /** Kapak: en iyi karelerden, başka kartlarda kullanılmamış olanı (kartlar birbirine benzemesin). */
    private fun coverOf(clips: List<Clip>, used: MutableSet<String>): Clip? {
        val top = clips.sortedByDescending { it.score + 2.0 * it.persons.size + (if (it.faces > 0) 1.0 else 0.0) }.take(24)
        val pick = top.firstOrNull { it.uri !in used } ?: top.firstOrNull()
        pick?.let { used += it.uri }
        return pick
    }

    fun build(id: String, inp: TemplateInput): Production? {
        val d = defs(inp).firstOrNull { it.id == id } ?: return null
        val photos = if (d.videoOnly) emptyList() else inp.photos.filter(d.photo)
        val videos = d.video?.let { f -> inp.videos.filter(f) } ?: emptyList()
        if (photos.isEmpty() && videos.isEmpty()) return null
        return d.build(photos, videos, d)?.let { p -> p.copy(chapters = p.chapters.filter { it.clips.isNotEmpty() }.map { it.copy(clips = Selector.markEventStarts(it.clips)) }) }
            ?.takeIf { it.chapters.isNotEmpty() }
    }

    private fun tpl(d: Def, photos: List<Clip>, videos: List<Clip>) =
        FilmTemplate(d.id, d.group, d.title, d.desc, photos.size, videos.size)

    private fun defs(inp: TemplateInput): List<Def> {
        val out = ArrayList<Def>()
        val tz = inp.tz
        val anyone = { c: Clip -> c.persons.isNotEmpty() }
        val all = { _: Clip -> true }
        val named = inp.people.filter { it.named }
        val kids = named.filter { it.birthMs >= 0 }

        // ---------------------------------------------------------- genel
        out += Def("aile_donem", TplGroup.GENEL, "Ailemizin hikâyesi", "Tüm yıllar, dönem dönem bölümlerle", all, all) { p, v, d ->
            general(inp, d, p, v, Layout.TIME, "Ailemizin Hikâyesi")
        }
        out += Def("aile_yil", TplGroup.GENEL, "Yıl yıl ailemiz", "Her yıl kendi bölümü, büyük yıl kartlarıyla", all, all) { p, v, d ->
            general(inp, d, p, v, Layout.YEARS, "Yıl Yıl Ailemiz")
        }
        out += Def("aile_karisik", TplGroup.GENEL, "Karışık anılar", "Yıllar harmanlanır; ruh hâline göre bölümler", all, all) { p, v, d ->
            general(inp, d, p, v, Layout.MIXED, "Anılarımız")
        }
        out += Def("aile_konu", TplGroup.GENEL, "Konu konu anılar", "Kutlamalar, tatiller, doğa, sofralar…", all, all) { p, v, d ->
            general(inp, d, p, v, Layout.CATEGORY, "Anılarımız")
        }
        out += Def("en_iyi_100", TplGroup.GENEL, "En güzel 100 an", "Arşivin en iyi 100 karesi, hızlı tempo", all, minPhotos = 30) { p, _, d ->
            val pick = Selector.pick(p, 100)
            Production(tpl(d, pick, emptyList()), "En Güzel 100 An", byTime(pick, tz), photoSec = 3, transitions = TransitionStyle.DYNAMIC)
        }
        out += Def("kisa_ozet", TplGroup.GENEL, "1 dakikalık özet", "Paylaşmalık kısa film: en iyi 18 kare", all, minPhotos = 18) { p, _, d ->
            val pick = Selector.pick(p, 18)
            Production(tpl(d, pick, emptyList()), "Bir Dakikada Biz", listOf(Chapter("En güzel anlar", pick, Mood.NESELI)), photoSec = 3, transitions = TransitionStyle.DYNAMIC)
        }
        out += Def("gulusler", TplGroup.GENEL, "Gülümseyen yüzler", "Yalnızca kahkahalı, gülümseyen kareler", { c -> anyone(c) && smileOf(c, null) >= 0.7f }) { p, _, d ->
            val pick = Selector.pick(p, target(inp, p.size, 120))
            Production(tpl(d, pick, emptyList()), "Gülümseyen Yüzler", byYear(pick, tz, Mood.NESELI), Layout.YEARS)
        }

        out += Def("hizli_klip", TplGroup.GENEL, "Hızlı tempolu klip (3 dakika)", "En iyi 50 kare, vuruşlara oturan hızlı kesmeler", all, minPhotos = 40) { p, _, d ->
            val pick = Selector.pick(p, 50)
            Production(tpl(d, pick, emptyList()), "Biz", byYear(pick, tz, Mood.NESELI), Layout.YEARS, photoSec = 3, transitions = TransitionStyle.DYNAMIC)
        }
        out += Def("uzun_sinema", TplGroup.GENEL, "Uzun sinematik versiyon", "Uygun karelerin hepsi, sakin tempo, yumuşak geçişler", all, all, minPhotos = 60) { p, v, d ->
            val pick = Selector.pick(p, min(p.size, 600))
            val vids = videosFor(inp, v, pick.size)
            Production(tpl(d, pick, vids), "Ailemizin Hikâyesi", byTime(Selector.chrono(pick + vids), tz), Layout.TIME, photoSec = 6, transitions = TransitionStyle.ELEGANT)
        }
        val lastYearPhotos = { c: Clip -> c.timeMs >= inp.nowMs - 365 * DAY }
        out += Def("son_12_ay", TplGroup.GENEL, "Son 12 ayımız", "Geçen bir yılın en güzel anları", lastYearPhotos, lastYearPhotos) { p, v, d ->
            val pick = Selector.pick(p, target(inp, p.size, 120))
            val vids = videosFor(inp, v, pick.size)
            Production(tpl(d, pick, vids), "Son Bir Yılımız", byTime(Selector.chrono(pick + vids), tz), Layout.TIME)
        }
        val known = inp.photos.filter { it.timeMs >= 0 }.map { it.timeMs }.sorted()
        if (known.size >= 30) {
            val cut = known[known.size / 3]
            val early = { c: Clip -> c.timeMs in 0..cut }
            out += Def("ilk_yillar", TplGroup.GENEL, "İlk yıllarımız (nostalji)", "Arşivin en eski üçte biri, nostaljik müzikle", early, early) { p, v, d ->
                val pick = Selector.pick(p, target(inp, p.size, 150))
                val vids = videosFor(inp, v, pick.size)
                Production(tpl(d, pick, vids), "İlk Yıllarımız", byYear(Selector.chrono(pick + vids), tz, Mood.NOSTALJIK), Layout.YEARS)
            }
        }
        val thisMonth = monthOf(inp.nowMs, tz)
        val sameMonth = { c: Clip -> monthOf(c.timeMs, tz) == thisMonth && yearOf(c.timeMs, tz) < yearOf(inp.nowMs, tz) }
        out += Def("bu_ay", TplGroup.GENEL, "Geçmiş yıllarda bu ay", "Önceki yılların ${MONTHS_TR[thisMonth]} ayları", sameMonth, sameMonth) { p, v, d ->
            val pick = Selector.pick(p, target(inp, p.size, 100))
            val vids = videosFor(inp, v, pick.size)
            Production(tpl(d, pick, vids), "Geçmiş Yıllarda ${MONTHS_TR[thisMonth]}", byYear(Selector.chrono(pick + vids), tz, Mood.NOSTALJIK), Layout.YEARS)
        }

        // ---------------------------------------------------------- birlikte
        if (inp.people.size >= 2) {
            val need = min(3, inp.people.size)
            out += Def("hep_birlikte", TplGroup.BIRLIKTE, "Hep birlikte", "Seçtiğin kişilerden en az $need tanesinin bir arada olduğu kareler", { c -> c.persons.size >= need }) { p, _, d ->
                val pick = Selector.pick(p, target(inp, p.size, 150))
                Production(tpl(d, pick, emptyList()), "Hep Birlikte", byYear(pick, tz, Mood.DUYGUSAL), Layout.YEARS)
            }
        }
        if (kids.size >= 2) {
            val ids = kids.map { it.id }.toSet()
            out += Def("cocuklar", TplGroup.BIRLIKTE, "Çocuklarımız büyüyor", "${kids.joinToString(", ") { it.name }}: yıl yıl, yaşlarıyla", { c -> c.persons.any { it in ids } }, { c -> c.persons.any { it in ids } }) { p, v, d ->
                val pick = Selector.pick(p, target(inp, p.size, 200))
                val vids = videosFor(inp, v, pick.size)
                val chapters = byYear(Selector.chrono(pick + vids), tz, null).map { ch ->
                    val t = ch.clips.filter { it.timeMs >= 0 }.map { it.timeMs }.average().toLong()
                    ch.copy(subtitle = kids.filter { t >= it.birthMs }.joinToString(" · ") { "${it.name} ${ageYears(it.birthMs, t, tz)}" }.ifEmpty { null })
                }
                Production(tpl(d, pick, vids), "Çocuklarımız Büyüyor", chapters, Layout.YEARS)
            }
        }
        val pairs = named.indices.flatMap { i -> (i + 1 until named.size).map { j -> named[i] to named[j] } }.take(10)
        for ((a, b) in pairs) {
            out += Def("p${a.id}_p${b.id}", TplGroup.BIRLIKTE, "${a.name} ve ${b.name}", "İkisinin birlikte olduğu kareler", { c -> a.id in c.persons && b.id in c.persons }, { c -> a.id in c.persons && b.id in c.persons }) { p, v, d ->
                val pick = Selector.pick(p, target(inp, p.size, 150))
                val vids = videosFor(inp, v, pick.size)
                Production(tpl(d, pick, vids), "${a.name} ve ${b.name}", byYear(Selector.chrono(pick + vids), tz, null), Layout.YEARS)
            }
        }

        // ---------------------------------------------------------- kişiye özel
        for (pi in named) {
            val has = { c: Clip -> pi.id in c.persons }
            val gen = People.genitive(pi.name)
            out += Def("p${pi.id}_hikaye", TplGroup.KISI, "$gen hikâyesi", if (pi.birthMs >= 0) "Doğumdan bugüne, yaş yaş bölümler" else "İlk karesinden bugüne (doğum tarihini girersen yaş yaş bölünür)", has, has) { p, v, d ->
                val pick = Selector.pick(p, target(inp, p.size, 220))
                val vids = videosFor(inp, v, pick.size)
                val clips = Selector.chrono(pick + vids)
                val chapters = if (pi.birthMs >= 0) byAge(clips, pi.birthMs, tz) else byYear(clips, tz, null)
                Production(tpl(d, pick, vids), "$gen Hikâyesi", chapters, if (pi.birthMs >= 0) Layout.CATEGORY else Layout.YEARS)
            }
            val start = pi.birthMs.takeIf { it >= 0 } ?: inp.photos.filter(has).filter { it.timeMs >= 0 }.minOfOrNull { it.timeMs } ?: -1L
            if (start >= 0) {
                val firstYear = { c: Clip -> has(c) && c.timeMs >= start - 2 * DAY && c.timeMs < start + 395 * DAY }
                out += Def("p${pi.id}_ilkyil", TplGroup.KISI, "$gen ilk yılı — ay ay", "İlk 12 ay, her ay bir bölüm", firstYear, firstYear) { p, v, d ->
                    val pick = Selector.pick(p, target(inp, p.size, 150))
                    val vids = videosFor(inp, v, pick.size)
                    Production(tpl(d, pick, vids), "$gen İlk Yılı", byMonthAge(Selector.chrono(pick + vids), start), Layout.CATEGORY, transitions = TransitionStyle.ELEGANT)
                }
            }
            if (pi.birthMs >= 0) {
                val bday = { c: Clip -> (has(c) || (c.persons.isEmpty() && c.tags and (Tags.CAKE or Tags.PARTY) != 0)) && birthdayAge(pi.birthMs, c.timeMs, tz) != null }
                out += Def("p${pi.id}_dogumgunu", TplGroup.KISI, "$gen doğum günleri", "Her yaş günü bir bölüm", bday, bday, minPhotos = 6) { p, v, d ->
                    val pick = Selector.pick(p, target(inp, p.size, 150))
                    val vids = videosFor(inp, v, pick.size)
                    val groups = Selector.chrono(pick + vids).groupBy { birthdayAge(pi.birthMs, it.timeMs, tz)!! }.toSortedMap()
                    val chapters = groups.map { (age, cs) -> Chapter(if (age == 0) "Dünyaya geldiği gün" else "$age. yaş günü", cs, Mood.NESELI, subtitle = yearOf(cs.first().timeMs, tz).toString()) }
                    Production(tpl(d, pick, vids), "$gen Doğum Günleri", mergeNamed(chapters, 2), Layout.CATEGORY)
                }
            } else {
                val party = { c: Clip -> has(c) && (c.tags and (Tags.CAKE or Tags.PARTY) != 0 || c.category == Category.CELEBRATION) }
                out += Def("p${pi.id}_kutlama", TplGroup.KISI, "$gen kutlamaları", "Pastalı, balonlu, kutlamalı anlar (doğum tarihini girersen yaş günleri ayrılır)", party, party, minPhotos = 6) { p, v, d ->
                    val pick = Selector.pick(p, target(inp, p.size, 150))
                    val vids = videosFor(inp, v, pick.size)
                    Production(tpl(d, pick, vids), "$gen Kutlamaları", byYear(Selector.chrono(pick + vids), tz, Mood.NESELI), Layout.YEARS)
                }
            }
            out += Def("p${pi.id}_yil", TplGroup.KISI, "${pi.name} yıl yıl", "Her yıl kendi bölümü", has, has) { p, v, d ->
                val pick = Selector.pick(p, target(inp, p.size, 200))
                val vids = videosFor(inp, v, pick.size)
                Production(tpl(d, pick, vids), "${pi.name} Yıl Yıl", byYear(Selector.chrono(pick + vids), tz, null), Layout.YEARS)
            }
            val smiles = { c: Clip -> has(c) && smileOf(c, pi.id) >= 0.7f }
            out += Def("p${pi.id}_gulus", TplGroup.KISI, "$gen gülüşleri", "Yalnızca gülümsediği kareler", smiles) { p, _, d ->
                val pick = Selector.pick(p, target(inp, p.size, 100))
                Production(tpl(d, pick, emptyList()), "$gen Gülüşleri", byYear(pick, tz, Mood.NESELI), Layout.YEARS, transitions = TransitionStyle.DYNAMIC)
            }
            out += Def("p${pi.id}_kisa", TplGroup.KISI, "${pi.name} — 1 dakikalık klip", "En iyi 18 kare, hızlı tempo", has, minPhotos = 18) { p, _, d ->
                val pick = Selector.pick(p, 18)
                Production(tpl(d, pick, emptyList()), pi.name, listOf(Chapter(pi.name, pick, Mood.NESELI)), photoSec = 3, transitions = TransitionStyle.DYNAMIC)
            }
            val recent = { c: Clip -> has(c) && c.timeMs >= inp.nowMs - 365 * DAY }
            out += Def("p${pi.id}_son", TplGroup.KISI, "${pi.name}: son bir yıl", "Son 12 ayda çekilen kareleri", recent, recent) { p, v, d ->
                val pick = Selector.pick(p, target(inp, p.size, 100))
                val vids = videosFor(inp, v, pick.size)
                Production(tpl(d, pick, vids), "${pi.name}: Son Bir Yıl", byTime(Selector.chrono(pick + vids), tz), Layout.TIME)
            }
            out += Def("p${pi.id}_video", TplGroup.VIDEO, "${pi.name} — video kolajı", "Videolarından 5–6 saniyelik en güzel anlar", all, { c -> c.isVideo && has(c) }, videoOnly = true) { _, v, d ->
                montage(inp, d, v, setOf(pi.id), 100, "${pi.name}", smiles = false)
            }
        }

        // ---------------------------------------------------------- özel günler
        val party = { c: Clip -> c.tags and (Tags.CAKE or Tags.PARTY) != 0 || c.category == Category.CELEBRATION || kids.any { k -> birthdayAge(k.birthMs, c.timeMs, tz) != null && k.id in c.persons } }
        out += Def("dogumgunleri", TplGroup.OZEL, "Doğum günleri ve kutlamalar", "Pastalar, mumlar, balonlar; yıl yıl", party, party) { p, v, d ->
            val pick = Selector.pick(p, target(inp, p.size, 150))
            val vids = videosFor(inp, v, pick.size)
            val clips = Selector.chrono(pick + vids)
            val chapters = clips.groupBy { c ->
                kids.firstOrNull { k -> k.id in c.persons && birthdayAge(k.birthMs, c.timeMs, tz) != null }
                    ?.let { k -> "${People.genitive(k.name)} ${birthdayAge(k.birthMs, c.timeMs, tz)}. yaş günü" }
                    ?: "${yearOf(c.timeMs, tz)} kutlamaları"
            }.map { (t, cs) -> Chapter(t, cs, Mood.NESELI) }.sortedBy { it.clips.first().timeMs }
            Production(tpl(d, pick, vids), "Doğum Günleri ve Kutlamalar", mergeNamed(chapters, 3), Layout.CATEGORY)
        }
        val bayram = { c: Clip -> Holidays.bayram(c.timeMs, tz) != null }
        out += Def("bayramlar", TplGroup.OZEL, "Bayramlarımız", "Ramazan ve Kurban bayramları, yıl yıl", bayram, bayram, minPhotos = 8) { p, v, d ->
            val pick = Selector.pick(p, target(inp, p.size, 150))
            val vids = videosFor(inp, v, pick.size)
            val chapters = Selector.chrono(pick + vids).groupBy { "${Holidays.bayram(it.timeMs, tz)} ${yearOf(it.timeMs, tz)}" }
                .map { (t, cs) -> Chapter(t, cs, Mood.HUZURLU) }.sortedBy { it.clips.first().timeMs }
            Production(tpl(d, pick, vids), "Bayramlarımız", mergeNamed(chapters, 3), Layout.CATEGORY)
        }
        val newYear = { c: Clip -> Holidays.newYear(c.timeMs, tz) != null || c.tags and Tags.NEW_YEAR != 0 && monthOf(c.timeMs, tz) in listOf(0, 11) }
        out += Def("yilbasi", TplGroup.OZEL, "Yılbaşı kutlamaları", "Her yeni yıla merhaba", newYear, newYear, minPhotos = 8) { p, v, d ->
            val pick = Selector.pick(p, target(inp, p.size, 120))
            val vids = videosFor(inp, v, pick.size)
            val chapters = Selector.chrono(pick + vids).groupBy { Holidays.newYear(it.timeMs, tz) ?: yearOf(it.timeMs, tz) }
                .toSortedMap().map { (y, cs) -> Chapter("$y'e merhaba", cs, Mood.NESELI) }
            Production(tpl(d, pick, vids), "Yeni Yıllarımız", mergeNamed(chapters, 3), Layout.CATEGORY)
        }
        val school = { c: Clip -> c.tags and Tags.SCHOOL != 0 || Holidays.childrensDay(c.timeMs, tz) }
        out += Def("okul", TplGroup.OZEL, "Okul yılları ve 23 Nisan", "Okul, mezuniyet ve çocuk bayramı kareleri", school, school, minPhotos = 8) { p, v, d ->
            val pick = Selector.pick(p, target(inp, p.size, 120))
            val vids = videosFor(inp, v, pick.size)
            Production(tpl(d, pick, vids), "Okul Yıllarımız", byYear(Selector.chrono(pick + vids), tz, Mood.NESELI), Layout.YEARS)
        }
        val parents = { c: Clip -> Holidays.parentsDay(c.timeMs, tz) != null }
        out += Def("anne_baba", TplGroup.OZEL, "Anneler ve Babalar Günü", "O günlerde çekilen kareler", parents, parents, minPhotos = 8) { p, v, d ->
            val pick = Selector.pick(p, target(inp, p.size, 100))
            val vids = videosFor(inp, v, pick.size)
            val chapters = Selector.chrono(pick + vids).groupBy { "${Holidays.parentsDay(it.timeMs, tz)} ${yearOf(it.timeMs, tz)}" }
                .map { (t, cs) -> Chapter(t, cs, Mood.DUYGUSAL) }.sortedBy { it.clips.first().timeMs }
            Production(tpl(d, pick, vids), "Anneler ve Babalar Günü", mergeNamed(chapters, 3), Layout.CATEGORY)
        }
        val wedding = { c: Clip -> c.tags and Tags.WEDDING != 0 }
        out += Def("dugunler", TplGroup.OZEL, "Düğünler", "Gelinler, damatlar, düğün eğlenceleri", wedding, wedding, minPhotos = 8) { p, v, d ->
            val pick = Selector.pick(p, target(inp, p.size, 120))
            val vids = videosFor(inp, v, pick.size)
            Production(tpl(d, pick, vids), "Düğünlerimiz", byTime(Selector.chrono(pick + vids), tz), Layout.TIME)
        }

        // ---------------------------------------------------------- mevsimler ve yerler
        fun place(id: String, title: String, desc: String, film: String, mood: Mood, f: (Clip) -> Boolean, seasonTitle: ((Int) -> String)? = null) {
            out += Def(id, TplGroup.MEVSIM, title, desc, f, f) { p, v, d ->
                val pick = Selector.pick(p, target(inp, p.size, 150))
                val vids = videosFor(inp, v, pick.size)
                val clips = Selector.chrono(pick + vids)
                val chapters = if (seasonTitle != null) {
                    clips.groupBy { yearOf(it.timeMs, tz) }.toSortedMap().map { (y, cs) -> Chapter(seasonTitle(y), cs, mood) }.let { mergeNamed(it, 4) }
                } else byYear(clips, tz, mood)
                Production(tpl(d, pick, vids), film, chapters, Layout.YEARS)
            }
        }
        val summer = { c: Clip -> monthOf(c.timeMs, tz) in 5..8 && (c.category == Category.HOLIDAY || c.tags and (Tags.BEACH or Tags.POOL) != 0) }
        place("yaz", "Yaz tatilleri", "Haziran–Eylül tatil kareleri, her yaz bir bölüm", "Yaz Tatillerimiz", Mood.HUZURLU, summer) { "$it yazı" }
        place("deniz", "Deniz ve havuz keyfi", "Kumsal, deniz, havuz", "Deniz Keyfi", Mood.HUZURLU, { c -> c.tags and (Tags.BEACH or Tags.POOL) != 0 })
        place("kis", "Kar ve kış", "Kar, kayak, kızak", "Kış Masalı", Mood.HUZURLU, { c -> c.tags and Tags.SNOW != 0 }) { "$it kışı" }
        place("bahar", "Bahar ve çiçekler", "Mart–Mayıs, çiçekler ve yeşillik", "Baharın Renkleri", Mood.HUZURLU,
            { c -> monthOf(c.timeMs, tz) in 2..4 && (c.tags and (Tags.FLOWER or Tags.NATURE) != 0 || c.category == Category.NATURE) }) { "$it baharı" }
        place("sonbahar", "Sonbahar", "Eylül–Kasım, dışarıda geçen günler", "Sonbahar", Mood.NOSTALJIK,
            { c -> monthOf(c.timeMs, tz) in 8..10 && (c.category == Category.NATURE || c.category == Category.TRAVEL || c.tags and Tags.NATURE != 0) }) { "$it sonbaharı" }
        place("doga", "Doğa ve geziler", "Dağlar, göller, şehirler, yolculuklar", "Gezilerimiz", Mood.HUZURLU,
            { c -> c.category == Category.NATURE || c.category == Category.TRAVEL || c.tags and Tags.NATURE != 0 })
        place("hayvan", "Hayvan dostlarımız", "Kediler, köpekler ve diğer dostlar", "Can Dostlarımız", Mood.NESELI,
            { c -> c.tags and Tags.PET != 0 || c.category == Category.PETS })
        place("oyun", "Oyun ve spor", "Parklar, oyuncaklar, spor", "Oyun Zamanı", Mood.NESELI,
            { c -> c.tags and Tags.PLAY != 0 || c.category == Category.SPORT })
        place("sofra", "Sofralarımız", "Yemekler, kahvaltılar, pastalar", "Sofralarımız", Mood.NESELI,
            { c -> c.tags and Tags.FOOD != 0 || c.category == Category.FOOD })

        // ---------------------------------------------------------- yıl özetleri
        val years = inp.photos.filter { it.timeMs >= 0 }.groupingBy { yearOf(it.timeMs, tz) }.eachCount()
            .filter { it.value >= 20 }.keys.sortedDescending()
        for (y in years) {
            val inYear = { c: Clip -> c.timeMs >= 0 && yearOf(c.timeMs, tz) == y }
            out += Def("yil$y", TplGroup.YIL, "$y yılımız", "O yılın en güzel anları, dönem dönem", inYear, inYear) { p, v, d ->
                val pick = Selector.pick(p, target(inp, p.size, 150))
                val vids = videosFor(inp, v, pick.size)
                Production(tpl(d, pick, vids), "$y Yılımız", byTime(Selector.chrono(pick + vids), tz), Layout.TIME)
            }
        }

        // her yıldan en iyiler (eski yıllar eşit söz hakkıyla)
        if (years.size >= 3) {
            out += Def("her_yildan", TplGroup.YIL, "Her yıldan en güzel 12 an", "${years.last()}–${years.first()}: her yıl eşit pay, eskiler de", { c -> c.timeMs >= 0 }, minPhotos = 30) { p, _, d ->
                val pick = p.groupBy { yearOf(it.timeMs, tz) }.toSortedMap().flatMap { (_, l) -> Selector.pick(l, 12) }
                Production(tpl(d, pick, emptyList()), "Yıllar İçinde", byYear(pick, tz, Mood.NOSTALJIK), Layout.YEARS)
            }
        }
        // ay ay: kalabalık aylar
        val months = inp.photos.filter { it.timeMs >= 0 }.groupingBy { yearOf(it.timeMs, tz) * 12 + monthOf(it.timeMs, tz) }.eachCount()
            .filter { it.value >= 40 }.keys.sortedDescending()
        for (ym in months) {
            val y = ym / 12
            val m = ym % 12
            val inMonth = { c: Clip -> c.timeMs >= 0 && yearOf(c.timeMs, tz) == y && monthOf(c.timeMs, tz) == m }
            out += Def("ay${y}_$m", TplGroup.YIL, "${MONTHS_TR[m]} $y", "O ayın günleri, gün gün", inMonth, inMonth) { p, v, d ->
                val pick = Selector.pick(p, target(inp, p.size, 60))
                val vids = videosFor(inp, v, pick.size)
                val chapters = Selector.chrono(pick + vids).groupBy { Chapters.dateLabel(it.timeMs, tz) }
                    .map { (t, cs) -> Chapter(t, cs, Mood.NESELI) }.sortedBy { it.clips.first().timeMs }
                Production(tpl(d, pick, vids), "${MONTHS_TR[m]} $y", mergeNamed(chapters, 4), Layout.CATEGORY, photoSec = 3)
            }
        }
        // geçmiş yıllarda bugün (±3 gün)
        val today = java.util.Calendar.getInstance(tz).apply { timeInMillis = inp.nowMs }
        val todayDoy = today.get(java.util.Calendar.DAY_OF_YEAR)
        val onThisDay = { c: Clip ->
            c.timeMs >= 0 && yearOf(c.timeMs, tz) < today.get(java.util.Calendar.YEAR) &&
                kotlin.math.abs(java.util.Calendar.getInstance(tz).apply { timeInMillis = c.timeMs }.get(java.util.Calendar.DAY_OF_YEAR) - todayDoy) <= 3
        }
        out += Def("bugun", TplGroup.GENEL, "Geçmiş yıllarda bugün", "Bu haftanın önceki yıllardaki anıları", onThisDay, onThisDay, minPhotos = 6) { p, v, d ->
            val pick = Selector.pick(p, target(inp, p.size, 80))
            val vids = videosFor(inp, v, pick.size)
            Production(tpl(d, pick, vids), "Geçmiş Yıllarda Bugün", byYear(Selector.chrono(pick + vids), tz, Mood.NOSTALJIK), Layout.YEARS)
        }
        // kişi × yıl ve kişinin bebeklik yılları
        for (pi in named) {
            val has = { c: Clip -> pi.id in c.persons }
            val py = inp.photos.filter { has(it) && it.timeMs >= 0 }.groupingBy { yearOf(it.timeMs, tz) }.eachCount().filter { it.value >= 15 }.keys.sortedDescending()
            for (y in py) {
                val f = { c: Clip -> has(c) && c.timeMs >= 0 && yearOf(c.timeMs, tz) == y }
                val age = if (pi.birthMs >= 0) " · " + ageYears(pi.birthMs, java.util.Calendar.getInstance(tz).apply { clear(); set(y, 6, 1) }.timeInMillis, tz) else ""
                out += Def("p${pi.id}_y$y", TplGroup.KISI, "${pi.name} · $y", "O yılın ${pi.name} kareleri$age", f, f) { p, v, d ->
                    val pick = Selector.pick(p, target(inp, p.size, 80))
                    val vids = videosFor(inp, v, pick.size)
                    Production(tpl(d, pick, vids), "${pi.name} · $y", byTime(Selector.chrono(pick + vids), tz), Layout.TIME)
                }
            }
            if (pi.birthMs >= 0) {
                val baby = { c: Clip -> has(c) && c.timeMs in (pi.birthMs - 2 * DAY)..(pi.birthMs + 3 * 365 * DAY) }
                out += Def("p${pi.id}_bebek", TplGroup.KISI, "${People.genitive(pi.name)} bebekliği", "İlk 3 yıl, ay ay ve yaş yaş", baby, baby) { p, v, d ->
                    val pick = Selector.pick(p, target(inp, p.size, 150))
                    val vids = videosFor(inp, v, pick.size)
                    Production(tpl(d, pick, vids), "${People.genitive(pi.name)} Bebekliği", byAge(Selector.chrono(pick + vids), pi.birthMs, tz), Layout.CATEGORY, transitions = TransitionStyle.ELEGANT)
                }
            }
        }
        // mevsim × yıl
        val seasonsOf = listOf(Triple("yaz", "yazı", 5..7), Triple("kis", "kışı", 0..1), Triple("bahar", "baharı", 2..4), Triple("guz", "sonbaharı", 8..10))
        for (y in years) for ((id, word, range) in seasonsOf) {
            val f = { c: Clip -> c.timeMs >= 0 && yearOf(c.timeMs, tz) == y && monthOf(c.timeMs, tz) in range }
            if (inp.photos.count(f) < 40) continue
            out += Def("m_${id}_$y", TplGroup.MEVSIM, "$y $word", "O mevsimin günleri", f, f) { p, v, d ->
                val pick = Selector.pick(p, target(inp, p.size, 80))
                val vids = videosFor(inp, v, pick.size)
                Production(tpl(d, pick, vids), "$y ${word.replaceFirstChar { it.titlecase(java.util.Locale("tr")) }}", byTime(Selector.chrono(pick + vids), tz), Layout.TIME)
            }
        }

        // ---------------------------------------------------------- video kolajları
        val everyone = inp.people.map { it.id }.toSet()
        out += Def("v_aile", TplGroup.VIDEO, "Video kolajı: tüm aile", "100 videodan 5–6 saniyelik en güzel anlar, müzik eşliğinde", all, { c -> c.isVideo && (everyone.isEmpty() || c.persons.any { it in everyone }) }, videoOnly = true) { _, v, d ->
            montage(inp, d, v, everyone, 100, "Videolarımız", smiles = false)
        }
        out += Def("v_kahkaha", TplGroup.VIDEO, "Kahkahalar ve neşe", "Videolardaki gülen anlar", all, { c -> c.isVideo && bestWindow(c, everyone, true).second > 0.9f }, videoOnly = true) { _, v, d ->
            montage(inp, d, v, everyone, 60, "Kahkahalar", smiles = true)
        }
        out += Def("v_kisa", TplGroup.VIDEO, "1 dakikalık video kolajı", "En iyi 10 videodan kısa kesitler", all, { c -> c.isVideo && (everyone.isEmpty() || c.persons.any { it in everyone }) }, videoOnly = true) { _, v, d ->
            montage(inp, d, v, everyone, 10, "Bir Dakikada Biz", smiles = false, single = true)
        }
        val lastYear = { c: Clip -> c.isVideo && c.timeMs >= inp.nowMs - 365 * DAY && (everyone.isEmpty() || c.persons.any { it in everyone }) }
        val videoYears = inp.videos.filter { it.timeMs >= 0 && (everyone.isEmpty() || it.persons.any { p -> p in everyone }) }
            .groupingBy { yearOf(it.timeMs, tz) }.eachCount().filter { it.value >= MIN_VIDEOS }.keys.sortedDescending()
        for (y in videoYears) {
            val f = { c: Clip -> c.isVideo && c.timeMs >= 0 && yearOf(c.timeMs, tz) == y && (everyone.isEmpty() || c.persons.any { it in everyone }) }
            out += Def("v_$y", TplGroup.VIDEO, "$y videoları", "O yılın videolarından kısa kesitler", all, f, videoOnly = true) { _, v, d ->
                montage(inp, d, v, everyone, 60, "$y", smiles = false)
            }
        }
        out += Def("v_son", TplGroup.VIDEO, "Son 12 ayın videoları", "Geçen yılın en güzel video anları", all, lastYear, videoOnly = true) { _, v, d ->
            montage(inp, d, v, everyone, 60, "Son Bir Yıl", smiles = false)
        }
        return out
    }

    // ================================================================== yapı taşları

    private fun target(inp: TemplateInput, available: Int, cap: Int): Int =
        if (inp.targetCount != 0) Selector.resolveTarget(inp.targetCount, available) else min(available, max(cap, min(available, Config.AUTO_MIN)))

    private fun general(inp: TemplateInput, d: Def, p: List<Clip>, v: List<Clip>, layout: Layout, title: String): Production {
        val pick = Selector.pick(p, Selector.resolveTarget(inp.targetCount, p.size))
        val vids = videosFor(inp, v, pick.size)
        return Production(tpl(d, pick, vids), title, Selector.buildChapters(layout, Selector.chrono(pick + vids), inp.tz), layout)
    }

    private fun videosFor(inp: TemplateInput, v: List<Clip>, photoCount: Int): List<Clip> =
        if (inp.includeVideos) Selector.pickVideos(v, photoCount, inp.tz) else emptyList()

    private fun byTime(clips: List<Clip>, tz: TimeZone): List<Chapter> =
        Selector.buildChapters(Layout.TIME, Selector.chrono(clips), tz)

    private fun byYear(clips: List<Clip>, tz: TimeZone, mood: Mood?): List<Chapter> {
        val ch = Selector.buildChapters(Layout.YEARS, Selector.chrono(clips), tz)
        return if (mood == null) ch else ch.map { it.copy(mood = mood) }
    }

    /** Doğum tarihine göre yaş bölümleri: ilk günler, aylar, sonra yaşlar. Küçük bölümler birleşir. */
    fun byAge(clips: List<Clip>, birthMs: Long, tz: TimeZone): List<Chapter> {
        val known = clips.filter { it.timeMs >= 0 }
        val bounds = listOf(0, 1, 3, 6, 9, 12) // ay
        fun key(c: Clip): Int {
            val m = monthsBetween(birthMs, c.timeMs, tz)
            if (m < 12) return bounds.indexOfLast { m >= it }.coerceAtLeast(0)
            return 100 + m / 12
        }
        fun range(k: Int): IntRange = if (k < 100) bounds[k] until (bounds.getOrElse(k + 1) { 12 }) else ((k - 100) * 12) until ((k - 99) * 12)
        val groups = known.groupBy(::key).toSortedMap()
        val merged = Chapters.mergeSmall(groups.values.toList(), Config.CHAPTER_MERGE_BELOW)
        // birleşmiş grupların ay aralığını yeniden bul
        return merged.map { g ->
            val ks = g.map(::key).toSet()
            val lo = ks.minOf { range(it).first }
            val hi = ks.maxOf { range(it).last + 1 }
            val mood = if (hi <= 12) Mood.DUYGUSAL else if (lo >= 72) Mood.NESELI else Mood.HUZURLU
            Chapter(ageTitle(lo, hi), g, mood, subtitle = yearSpan(g, tz))
        } + unknownChapter(clips)
    }

    /** İlk yıl: her ay bir bölüm. */
    fun byMonthAge(clips: List<Clip>, birthMs: Long): List<Chapter> {
        val known = clips.filter { it.timeMs >= 0 }
        val groups = known.groupBy { ((it.timeMs - birthMs).coerceAtLeast(0) / (30.44 * DAY)).toInt().coerceAtMost(12) }.toSortedMap()
        val merged = Chapters.mergeSmall(groups.values.toList(), 3)
        return merged.map { g ->
            val ms = g.map { ((it.timeMs - birthMs).coerceAtLeast(0) / (30.44 * DAY)).toInt().coerceAtMost(12) }
            val lo = ms.minOrNull() ?: 0
            val hi = ms.maxOrNull() ?: 0
            val title = when {
                hi == 0 -> "İlk ay"
                lo == hi && lo == 12 -> "Bir yaşına girerken"
                lo == hi -> "$lo aylık"
                lo == 0 -> "Doğumdan $hi aylığa"
                else -> "$lo–$hi aylık"
            }
            Chapter(title, g, if (lo < 6) Mood.DUYGUSAL else Mood.NESELI)
        }
    }

    fun ageTitle(loMonths: Int, hiMonths: Int): String = when {
        hiMonths <= 1 -> "İlk günler"
        hiMonths <= 12 && loMonths == 0 -> "İlk $hiMonths ay"
        hiMonths <= 12 -> "$loMonths–$hiMonths ay"
        loMonths < 12 -> if (hiMonths <= 24) "Bebeklikten 1 yaşına" else "Bebeklikten ${hiMonths / 12 - 1} yaşına"
        hiMonths - loMonths <= 12 -> "${loMonths / 12} yaşında"
        else -> "${loMonths / 12}–${hiMonths / 12 - 1} yaş"
    }

    private fun unknownChapter(clips: List<Clip>): List<Chapter> {
        val u = clips.filter { it.timeMs < 0 }
        return if (u.isEmpty()) emptyList() else listOf(Chapter(Chapters.UNKNOWN_TITLE, u))
    }

    private fun yearSpan(g: List<Clip>, tz: TimeZone): String? {
        val k = g.filter { it.timeMs >= 0 }
        if (k.isEmpty()) return null
        val a = yearOf(k.minOf { it.timeMs }, tz)
        val b = yearOf(k.maxOf { it.timeMs }, tz)
        return if (a == b) "$a" else "$a – $b"
    }

    /** Adlı bölümlerde: [min]'den az kareli bölüm bir öncekine (ilkse sonrakine) katılır, alanın adı kalır. */
    fun mergeNamed(chapters: List<Chapter>, min: Int): List<Chapter> {
        val out = chapters.toMutableList()
        var i = 0
        while (out.size > 1 && i < out.size) {
            if (out[i].clips.size >= min) {
                i++
                continue
            }
            val small = out.removeAt(i)
            if (i > 0) out[i - 1] = out[i - 1].copy(clips = Selector.chrono(out[i - 1].clips + small.clips))
            else out[0] = out[0].copy(clips = Selector.chrono(small.clips + out[0].clips))
        }
        return out
    }

    /** Yüzlerin (kişi verilmişse yalnızca onun) en yüksek gülümsemesi. */
    fun smileOf(c: Clip, person: Int?): Float {
        val fs = c.faceList.filter { if (person == null) it.person >= 0 else it.person == person }
        return fs.maxOfOrNull { it.smile } ?: 0f
    }

    // ------------------------------------------------------------------ video kolajı

    const val MONTAGE_US = 6_000_000L
    private const val LEAD_US = 1_200_000L

    /**
     * Videonun en güzel anı: ilgili kişilerin göründüğü, yüzü büyük, gülümseyen, net örnek kare.
     * Dönüş: (pencere başlangıcı µs, puan). Puan 0 = uygun an yok.
     */
    fun bestWindow(c: Clip, persons: Set<Int>, smiles: Boolean): Pair<Long, Float> {
        var best = 0f
        var at = -1L
        for (s in c.samples) {
            val fs = s.faces.filter { f -> if (persons.isEmpty()) f.person >= 0 || f.emb == null else f.person in persons }
            if (fs.isEmpty()) continue
            val area = fs.maxOf { it.area }.coerceAtMost(0.25f)
            val smile = fs.maxOf { it.smile }
            val sharp = (s.sharp / 300f).coerceIn(0f, 1f)
            val score = if (smiles) 0.3f + 1.6f * smile + 1.5f * area + 0.2f * sharp else 0.6f + 2f * area + 0.5f * smile + 0.3f * sharp + 0.1f * fs.size
            if (score > best) {
                best = score
                at = s.tUs
            }
        }
        if (at < 0) return 0L to 0f
        val dur = c.durationMs * 1000
        val start = (at - LEAD_US).coerceAtMost(dur - MONTAGE_US).coerceAtLeast(0L)
        return start to best
    }

    private fun montage(inp: TemplateInput, d: Def, videos: List<Clip>, persons: Set<Int>, limit: Int, title: String, smiles: Boolean, single: Boolean = false): Production? {
        val scored = videos.filter { it.durationMs >= 2_500 }.map { v -> v to bestWindow(v, persons, smiles) }.filter { it.second.second > 0f }
        if (scored.isEmpty()) return null
        // olay başına en çok iki video; puana göre
        val perEvent = scored.groupBy { it.first.event }.flatMap { (_, l) -> l.sortedByDescending { it.second.second }.take(2) }
        // yıllara dengeli: yeni telefonların videoları puanda öne geçse de eski yıllar kolajdan düşmez
        val quotas = if (perEvent.size > limit) Selector.yearQuotas(perEvent.map { it.first }, limit, inp.tz) else null
        val picked = if (quotas == null) perEvent.sortedByDescending { it.second.second }.take(limit)
        else perEvent.groupBy { if (it.first.timeMs < 0) -1 else yearOf(it.first.timeMs, inp.tz) }
            .flatMap { (y, l) -> l.sortedByDescending { it.second.second }.take(quotas[y] ?: 0) }
        val chosen = picked.map { (v, w) ->
            v.copy(startUs = w.first, maxUs = MONTAGE_US, score = w.second.toDouble())
        }
        val clips = Selector.chrono(chosen)
        val chapters = if (single || clips.size < 12) listOf(Chapter(title, clips, Mood.NESELI))
        else byYear(clips, inp.tz, Mood.NESELI)
        return Production(tpl(d, emptyList(), chosen), title, chapters, Layout.YEARS, maxVideoSec = 6, transitions = TransitionStyle.DYNAMIC, montage = true)
    }

    // ------------------------------------------------------------------ tarih yardımcıları

    fun yearOf(ms: Long, tz: TimeZone) = ym(ms, tz) / 12
    private fun monthOf(ms: Long, tz: TimeZone) = if (ms < 0) -1 else ym(ms, tz) % 12

    /**
     * yıl*12+ay; yerel gün başına önbellekli (katalog yüzlerce şablonda on binlerce kareyi süzer,
     * her seferinde Calendar oluşturmak telefonda saniyeler sürer).
     */
    private fun ym(ms: Long, tz: TimeZone): Int {
        val day = Math.floorDiv(ms + tz.getOffset(ms), DAY)
        val key = day * 65_536 + (tz.id.hashCode() and 0xffff)
        ymCache[key]?.let { return it }
        val c = cal(ms, tz)
        val v = c.get(Calendar.YEAR) * 12 + c.get(Calendar.MONTH)
        if (ymCache.size > 200_000) ymCache.clear()
        ymCache[key] = v
        return v
    }
    private val ymCache = java.util.concurrent.ConcurrentHashMap<Long, Int>()
    private fun cal(ms: Long, tz: TimeZone) = Calendar.getInstance(tz).apply { timeInMillis = ms }

    fun monthsBetween(fromMs: Long, toMs: Long, tz: TimeZone): Int {
        if (toMs <= fromMs) return 0
        val a = cal(fromMs, tz)
        val b = cal(toMs, tz)
        var m = (b.get(Calendar.YEAR) - a.get(Calendar.YEAR)) * 12 + b.get(Calendar.MONTH) - a.get(Calendar.MONTH)
        if (b.get(Calendar.DAY_OF_MONTH) < a.get(Calendar.DAY_OF_MONTH)) m--
        return max(0, m)
    }

    fun ageYears(birthMs: Long, atMs: Long, tz: TimeZone): String {
        val m = monthsBetween(birthMs, atMs, tz)
        return if (m < 12) "$m aylık" else "${m / 12} yaşında"
    }

    /** Doğum gününe yakın (−3…+4 gün) bir kareyse kaçıncı yaş günü olduğu; değilse null. */
    fun birthdayAge(birthMs: Long, ms: Long, tz: TimeZone): Int? {
        if (birthMs < 0 || ms < 0 || ms < birthMs - 2 * DAY) return null
        val b = cal(birthMs, tz)
        val y = cal(ms, tz).get(Calendar.YEAR)
        for (yy in listOf(y - 1, y, y + 1)) {
            val c = Calendar.getInstance(tz).apply {
                clear()
                set(yy, b.get(Calendar.MONTH), 1, 12, 0)
                // 29 Şubat doğumlular artık olmayan yıllarda 28 Şubat'ta kutlar
                set(Calendar.DAY_OF_MONTH, b.get(Calendar.DAY_OF_MONTH).coerceAtMost(getActualMaximum(Calendar.DAY_OF_MONTH)))
            }
            val diff = ms - c.timeInMillis
            if (diff >= -3 * DAY - 12 * 3600_000L && diff <= 4 * DAY + 12 * 3600_000L) {
                val age = yy - b.get(Calendar.YEAR)
                return if (age >= 0) age else null
            }
        }
        return null
    }
}

/** Türkiye'deki özel günler. Hicri takvim için tablo (aritmetik) yöntemi: ±1 gün tolerans. */
object Holidays {
    /** "Ramazan Bayramı" / "Kurban Bayramı" ya da null. Arife ve bir gün pay dahildir. */
    fun bayram(ms: Long, tz: TimeZone): String? {
        if (ms < 0) return null
        val (_, m, d) = hijri(ms, tz)
        return when {
            (m == 9 && d >= 29) || (m == 10 && d <= 4) -> "Ramazan Bayramı"
            m == 12 && d in 9..14 -> "Kurban Bayramı"
            else -> null
        }
    }

    /** Yılbaşı (24 Aralık – 2 Ocak): karşılanan yıl; değilse null. */
    fun newYear(ms: Long, tz: TimeZone): Int? {
        if (ms < 0) return null
        val c = Calendar.getInstance(tz).apply { timeInMillis = ms }
        val m = c.get(Calendar.MONTH)
        val d = c.get(Calendar.DAY_OF_MONTH)
        return when {
            m == Calendar.DECEMBER && d >= 24 -> c.get(Calendar.YEAR) + 1
            m == Calendar.JANUARY && d <= 2 -> c.get(Calendar.YEAR)
            else -> null
        }
    }

    fun childrensDay(ms: Long, tz: TimeZone): Boolean {
        if (ms < 0) return false
        val c = Calendar.getInstance(tz).apply { timeInMillis = ms }
        return c.get(Calendar.MONTH) == Calendar.APRIL && c.get(Calendar.DAY_OF_MONTH) in 22..24
    }

    /** Anneler Günü (Mayıs 2. pazar) / Babalar Günü (Haziran 3. pazar), cumartesi–pazartesi. */
    fun parentsDay(ms: Long, tz: TimeZone): String? {
        if (ms < 0) return null
        val c = Calendar.getInstance(tz).apply { timeInMillis = ms }
        val y = c.get(Calendar.YEAR)
        fun nthSunday(month: Int, n: Int): Calendar = Calendar.getInstance(tz).apply {
            clear()
            set(y, month, 1, 12, 0)
            while (get(Calendar.DAY_OF_WEEK) != Calendar.SUNDAY) add(Calendar.DAY_OF_MONTH, 1)
            add(Calendar.DAY_OF_MONTH, 7 * (n - 1))
        }
        val doy = c.get(Calendar.DAY_OF_YEAR)
        val mom = nthSunday(Calendar.MAY, 2).get(Calendar.DAY_OF_YEAR)
        val dad = nthSunday(Calendar.JUNE, 3).get(Calendar.DAY_OF_YEAR)
        return when (doy) {
            in mom - 1..mom + 1 -> "Anneler Günü"
            in dad - 1..dad + 1 -> "Babalar Günü"
            else -> null
        }
    }

    /** Miladi tarihten tablo Hicri tarihe (yıl, ay 1–12, gün). */
    fun hijri(ms: Long, tz: TimeZone): Triple<Int, Int, Int> {
        val c = Calendar.getInstance(tz).apply { timeInMillis = ms }
        return hijriOf(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
    }

    fun hijriOf(y: Int, m: Int, d: Int): Triple<Int, Int, Int> {
        val jd = (1461 * (y + 4800 + (m - 14) / 12)) / 4 + (367 * (m - 2 - 12 * ((m - 14) / 12))) / 12 -
            (3 * ((y + 4900 + (m - 14) / 12) / 100)) / 4 + d - 32075
        var l = jd - 1948440 + 10632
        val n = (l - 1) / 10631
        l = l - 10631 * n + 354
        val j = ((10985 - l) / 5316) * ((50 * l) / 17719) + (l / 5670) * ((43 * l) / 15238)
        l = l - ((30 - j) / 15) * ((17719 * j) / 50) - (j / 16) * ((15238 * j) / 43) + 29
        val hm = (24 * l) / 709
        val hd = l - (709 * hm) / 24
        val hy = 30 * n + j - 30
        return Triple(hy, hm, hd)
    }
}
