package com.ailefilmi.app

import java.util.Calendar
import java.util.TimeZone
import java.util.TreeMap

/**
 * Arşiv raporu (saf; birim testi var): her yıl için fotoğrafların hangi aşamada ve neden elendiği.
 * "2023 fotoğraflarım nerede?" sorusunun cevabı buradan okunur: telefonda kaç tane var, kaçı klasör
 * ya da boyut yüzünden alınmadı, kaçı bulanık/kopya, kaçında seçili kişiler var, kaçı filme girdi.
 */
class Diagnosis(private val tz: TimeZone = TimeZone.getDefault()) {
    enum class Stage(val tr: String) {
        FOUND("Telefonda bulunan"),
        FOLDER("Klasör ayarıyla dışarıda (ekran görüntüsü, mesajlaşma, çıkartma)"),
        SMALL("Çok küçük (600 pikselden az) ya da GIF"),
        UNREADABLE("Açılamadı / henüz çözümlenmedi"),
        BLURRY("Bulanık ya da çok karanlık"),
        DUPLICATE("Benzer kare (seriden en iyisi kaldı)"),
        JUNK("Belge, ekran görüntüsü, yazı"),
        CATEGORY("Kapatılan kategoride"),
        YEAR_OFF("Yıl ayarıyla çıkarıldı"),
        NO_FAMILY("Seçili kişiler yok ya da yabancı kalabalık"),
        FAMILY("Seçili kişilerin olduğu kare"),
        CHOSEN("Filme giren"),
    }

    class Folder(var photos: Int = 0, var excluded: Int = 0, var minYear: Int = Int.MAX_VALUE, var maxYear: Int = Int.MIN_VALUE)

    val years = TreeMap<Int, IntArray>()
    val folders = HashMap<String, Folder>()
    var videos = 0
    var analysed = 0
    var pending = 0
    var note: String = ""

    fun year(ms: Long): Int = if (ms < 0) -1 else Calendar.getInstance(tz).apply { timeInMillis = ms }.get(Calendar.YEAR)

    fun add(ms: Long, stage: Stage, n: Int = 1) {
        val a = years.getOrPut(year(ms)) { IntArray(Stage.values().size) }
        a[stage.ordinal] += n
    }

    fun folder(bucket: String, ms: Long, excluded: Boolean) {
        val f = folders.getOrPut(bucket.ifBlank { "(adsız klasör)" }) { Folder() }
        f.photos++
        if (excluded) f.excluded++
        val y = year(ms)
        if (y > 0) {
            f.minYear = minOf(f.minYear, y)
            f.maxYear = maxOf(f.maxYear, y)
        }
    }

    fun count(y: Int, s: Stage) = years[y]?.get(s.ordinal) ?: 0
    fun total(s: Stage) = years.values.sumOf { it[s.ordinal] }

    /** Plan aşaması sayıları sıfırlanmış kopya (tarama aşaması korunur). */
    fun forPlan(): Diagnosis {
        val d = Diagnosis(tz)
        val planStages = setOf(Stage.JUNK, Stage.CATEGORY, Stage.YEAR_OFF, Stage.NO_FAMILY, Stage.FAMILY, Stage.CHOSEN)
        for ((y, a) in years) d.years[y] = IntArray(a.size) { if (Stage.values()[it] in planStages) 0 else a[it] }
        d.folders.putAll(folders)
        d.videos = videos
        d.analysed = analysed
        d.pending = pending
        d.note = note
        return d
    }

    /** En büyük sorunu tek cümleyle: bir yılın fotoğrafları neden filme girmiyor. */
    fun findings(): List<String> {
        val out = ArrayList<String>()
        val nowYear = year(System.currentTimeMillis())
        val known = years.keys.filter { it > 0 }
        if (known.size >= 2) {
            val med = known.map { count(it, Stage.FOUND) }.sorted()[known.size / 2]
            for (y in known.first()..minOf(known.last(), nowYear)) {
                val n = count(y, Stage.FOUND)
                if (n < maxOf(5, med / 20)) out += "$y: telefonda neredeyse hiç fotoğraf yok ($n). Bu yılın fotoğrafları büyük olasılıkla yalnızca Google Fotoğraflar bulutunda; indirilmeleri gerekir."
            }
        }
        for (y in known) {
            val found = count(y, Stage.FOUND)
            if (found < 20) continue
            val folder = count(y, Stage.FOLDER)
            val small = count(y, Stage.SMALL)
            val noFam = count(y, Stage.NO_FAMILY)
            val fam = count(y, Stage.FAMILY)
            val chosen = count(y, Stage.CHOSEN)
            when {
                folder > found / 2 -> out += "$y: fotoğrafların çoğu ($folder / $found) kapalı klasörlerde (Gelişmiş ayarlar → Taranacak yerler)."
                small > found / 2 -> out += "$y: fotoğrafların çoğu ($small / $found) çok küçük çözünürlükte (eski mesajlaşma kopyaları olabilir)."
                fam == 0 && noFam > 0 -> out += "$y: $noFam fotoğrafta seçili kişiler tanınmadı. Kişiler bölümünde o yıllardaki yüzleri (çocukların küçüklüğü) seç ya da birleştir."
                fam > 0 && chosen == 0 && total(Stage.CHOSEN) > 0 -> out += "$y: $fam aile karesi var ama bu film türü o yılı kapsamıyor; \"Ailemizin hikâyesi\" ya da yıl özetlerini seç."
            }
        }
        if (pending > 0) out += "$pending dosya henüz çözümlenmedi (tarama yarıda kaldı). Taramayı sürdür; kalanlar yalnızca bir kez işlenir."
        return out
    }

    fun text(): String {
        val sb = StringBuilder()
        sb.append("AİLE FİLMİ — ARŞİV RAPORU\n")
        sb.append("Fotoğraf: ${total(Stage.FOUND)} · Video: $videos · Çözümlenen: $analysed")
        if (pending > 0) sb.append(" · Bekleyen: $pending")
        sb.append("\n")
        if (note.isNotEmpty()) sb.append(note).append('\n')
        val f = findings()
        if (f.isNotEmpty()) {
            sb.append("\nBULGULAR\n")
            f.forEach { sb.append("• ").append(it).append('\n') }
        }
        sb.append("\nYIL YIL (fotoğraf)\n")
        for ((y, a) in years) {
            sb.append(if (y < 0) "Tarihsiz" else "$y").append(": ")
            sb.append(Stage.values().filter { a[it.ordinal] > 0 }.joinToString(" · ") { "${short(it)} ${a[it.ordinal]}" })
            sb.append('\n')
        }
        sb.append("\nAşamalar: ").append(Stage.values().joinToString("; ") { "${short(it)} = ${it.tr}" }).append('\n')
        sb.append("\nKLASÖRLER (en kalabalık 25)\n")
        folders.entries.sortedByDescending { it.value.photos }.take(25).forEach { (name, v) ->
            val span = if (v.minYear <= v.maxYear) (if (v.minYear == v.maxYear) " (${v.minYear})" else " (${v.minYear}–${v.maxYear})") else ""
            sb.append("$name: ${v.photos}$span")
            if (v.excluded > 0) sb.append(" — ${v.excluded} dışarıda")
            sb.append('\n')
        }
        return sb.toString()
    }

    companion object {
        fun short(s: Stage) = when (s) {
            Stage.FOUND -> "bulunan"
            Stage.FOLDER -> "klasör"
            Stage.SMALL -> "küçük"
            Stage.UNREADABLE -> "açılmayan"
            Stage.BLURRY -> "bulanık"
            Stage.DUPLICATE -> "benzer"
            Stage.JUNK -> "belge"
            Stage.CATEGORY -> "kategori"
            Stage.YEAR_OFF -> "yıl kapalı"
            Stage.NO_FAMILY -> "kişisiz"
            Stage.FAMILY -> "aile"
            Stage.CHOSEN -> "filmde"
        }
    }
}
