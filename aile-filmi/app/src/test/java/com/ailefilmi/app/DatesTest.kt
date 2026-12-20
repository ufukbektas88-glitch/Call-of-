package com.ailefilmi.app

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class DatesTest {
    private val tz = TimeZone.getTimeZone("Europe/Istanbul")
    private val now = at(2026, 12, 20, 10, 0, 0)

    private fun at(y: Int, mo: Int, d: Int, h: Int = 12, mi: Int = 0, s: Int = 0): Long =
        Calendar.getInstance(tz).apply { clear(); set(y, mo - 1, d, h, mi, s) }.timeInMillis

    private fun name(n: String) = Dates.fromName(n, now, tz)

    @Test
    fun parsesCommonCameraAndMessengerNames() {
        assertEquals(at(2023, 5, 14, 12, 34, 56), name("IMG_20230514_123456.jpg"))
        assertEquals(at(2023, 5, 14), name("IMG-20230514-WA0012.jpg"))
        assertEquals(at(2024, 1, 2), name("VID-20240102-WA0003.mp4"))
        assertEquals(at(2023, 5, 14, 9, 30, 12), name("PXL_20230514_093012345.jpg"))
        assertEquals(at(2023, 5, 14, 9, 30, 12), name("PXL_20230514_093012345.MP.jpg"))
        assertEquals(at(2023, 5, 14, 12, 34, 56), name("WhatsApp Image 2023-05-14 at 12.34.56.jpeg"))
        assertEquals(at(2023, 5, 14, 12, 34, 56), name("2023-05-14 12.34.56.jpg"))
        assertEquals(at(2023, 5, 14, 12, 34, 56), name("Screenshot_2023-05-14-12-34-56-123_com.app.jpg"))
        assertEquals(at(2023, 5, 14, 12, 34, 56), name("20230514_123456.heic"))
        assertEquals(at(2023, 5, 14, 12, 34, 56), name("20230514123456.jpg"))
        assertEquals(at(2024, 8, 3, 18, 5, 0), name("signal-2024-08-03-180500.jpg"))
        assertEquals(1684060800000L, name("1684060800000.jpg"))
    }

    @Test
    fun rejectsNonDates() {
        assertEquals(-1L, name("IMG_1234.jpg"))
        assertEquals(-1L, name("DSC09876.JPG"))
        assertEquals(-1L, name("20231345_000000.jpg")) // 13. ay yok
        assertEquals(-1L, name("IMG_20230231_101010.jpg")) // 31 Şubat yok
        assertEquals(-1L, name("IMG_20290101_101010.jpg")) // gelecek
        assertEquals(-1L, name("a1b2c3d4e5.jpg"))
        assertEquals(-1L, name(""))
    }

    @Test
    fun copiedOldPhotoTakesNameDate() {
        val copied = at(2026, 11, 2, 9)
        // WhatsApp/indirilen: DATE_TAKEN yok, dosya tarihi indirme anı
        assertEquals(at(2023, 5, 14), Dates.resolve(-1, copied, "IMG-20230514-WA0012.jpg", now, tz))
        // DATE_TAKEN dosya tarihine eşit (kopyalama anı) → dosya adı kazanır
        assertEquals(at(2023, 5, 14), Dates.resolve(copied + 60_000, copied, "IMG-20230514-WA0012.jpg", now, tz))
        // gerçek EXIF tarihi ile dosya adı uyumlu → EXIF korunur
        val exif = at(2023, 5, 14, 12, 34, 56)
        assertEquals(exif, Dates.resolve(exif, copied, "IMG_20230514_123456.jpg", now, tz))
        // ad tarih taşımıyorsa bilinen zaman
        assertEquals(exif, Dates.resolve(exif, copied, "IMG_1234.jpg", now, tz))
        // hiçbir şey yoksa dosya tarihi
        assertEquals(copied, Dates.resolve(-1, copied, "IMG_1234.jpg", now, tz))
        assertEquals(-1L, Dates.resolve(-1, 0, "IMG_1234.jpg", now, tz))
        // saçma DATE_TAKEN (1970) yok sayılır
        assertEquals(at(2023, 5, 14), Dates.resolve(5_000L, copied, "IMG-20230514-WA0012.jpg", now, tz))
    }
}
