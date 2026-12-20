package com.ailefilmi.app

import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs

/**
 * Tarih çözümü (saf; birim testleri var). WhatsApp, indirilen, Google Takeout ve Bluetooth ile gelen
 * dosyalarda EXIF çoğu zaman silinir ve dosya tarihi "indirildiği gün" olur; bu yüzden 2023'te çekilen
 * fotoğraf 2026'ya düşer. Dosya adı ise çoğunlukla gerçek tarihi taşır:
 * IMG_20230514_123456.jpg, IMG-20230514-WA0012.jpg, PXL_20230514_093012345.jpg, VID_20230514_…,
 * Screenshot_2023-05-14-…, "2023-05-14 12.34.56.jpg", "WhatsApp Image 2023-05-14 at 12.34.56.jpeg",
 * signal-2023-05-14-123456.jpg, 1684060800000.jpg (epoch ms).
 */
object Dates {
    /** Makul en eski tarih (1990) ve "gelecek" toleransı. */
    private const val MIN_MS = 631_152_000_000L
    private const val DAY = 86_400_000L

    private val YMD = Regex("""(?<!\d)((?:19|20)\d\d)[-_.]?(0[1-9]|1[0-2])[-_.]?(0[1-9]|[12]\d|3[01])(?=\D|$|\d{6}(?:\D|$|\d{3}(?:\D|$)))(?:[-_. T]*(?:at[ _]*)?([01]\d|2[0-3])[-_.:h]?([0-5]\d)[-_.:m]?([0-5]\d)?)?""")
    private val EPOCH = Regex("""(?<!\d)(1[2-9]\d{11})(?!\d)""")

    /** Dosya adındaki tarih (yerel saat), yoksa -1. */
    fun fromName(name: String, nowMs: Long = System.currentTimeMillis(), tz: TimeZone = TimeZone.getDefault()): Long {
        if (name.isBlank()) return -1
        val base = name.substringBeforeLast('.')
        for (m in YMD.findAll(base)) {
            val y = m.groupValues[1].toInt()
            val mo = m.groupValues[2].toInt()
            val d = m.groupValues[3].toInt()
            val hh = m.groupValues[4].toIntOrNull() ?: 12
            val mm = m.groupValues[5].toIntOrNull() ?: 0
            val ss = m.groupValues[6].toIntOrNull() ?: 0
            val cal = Calendar.getInstance(tz)
            cal.isLenient = false
            cal.clear()
            try {
                cal.set(y, mo - 1, d, hh, mm, ss)
                val t = cal.timeInMillis
                if (t in MIN_MS..(nowMs + DAY)) return t
            } catch (e: Exception) {
                // 31 Şubat gibi geçersiz tarih: sonraki eşleşmeye bak
            }
        }
        EPOCH.find(base)?.let { m ->
            val t = m.groupValues[1].toLong()
            if (t in MIN_MS..(nowMs + DAY)) return t
        }
        return -1
    }

    /**
     * En doğru çekim zamanı. [known]: MediaStore DATE_TAKEN ya da EXIF'ten gelen zaman (-1 olabilir),
     * [modifiedMs]: dosya tarihi (0 = bilinmiyor). Bilinen zaman yoksa ya da "dosya tarihiyle aynı gün"
     * (yani büyük olasılıkla indirme/kopyalama anı) iken dosya adı belirgin biçimde başka bir gün
     * diyorsa dosya adındaki tarih kullanılır.
     */
    fun resolve(known: Long, modifiedMs: Long, name: String, nowMs: Long = System.currentTimeMillis(), tz: TimeZone = TimeZone.getDefault()): Long {
        val k = known.takeIf { it in MIN_MS..(nowMs + DAY) } ?: -1L
        val fromName = fromName(name, nowMs, tz)
        if (k < 0) {
            if (fromName > 0) return fromName
            return modifiedMs.takeIf { it in MIN_MS..(nowMs + DAY) } ?: -1L
        }
        if (fromName > 0 && abs(fromName - k) > 2 * DAY) {
            val looksLikeCopyTime = modifiedMs > 0 && abs(k - modifiedMs) < 36 * 3_600_000L
            // dosya adı tarihi bilinen zamandan önceyse (eski fotoğraf yeni kopyalanmış) ona güven
            if (looksLikeCopyTime || fromName < k) return fromName
        }
        return k
    }
}
