package com.ailefilmi.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class DiagnosisTest {
    private val tz = TimeZone.getTimeZone("UTC")
    private fun at(y: Int) = Calendar.getInstance(tz).apply { clear(); set(y, 5, 1) }.timeInMillis

    @Test
    fun explainsWhyAYearIsMissing() {
        val d = Diagnosis(tz)
        for (y in listOf(2019, 2020, 2022, 2023, 2024)) repeat(400) { d.add(at(y), Diagnosis.Stage.FOUND) }
        repeat(2) { d.add(at(2021), Diagnosis.Stage.FOUND) }
        // 2023: çoğu kapalı klasörde; 2024: kişi tanınmadı
        repeat(300) { d.add(at(2023), Diagnosis.Stage.FOLDER) }
        repeat(250) { d.add(at(2024), Diagnosis.Stage.NO_FAMILY) }
        repeat(100) { d.add(at(2019), Diagnosis.Stage.FAMILY); d.add(at(2019), Diagnosis.Stage.CHOSEN) }
        d.folder("WhatsApp Images", at(2023), true)
        val f = d.findings()
        assertTrue(f.toString(), f.any { it.startsWith("2021:") && "bulut" in it })
        assertTrue(f.toString(), f.any { it.startsWith("2023:") && "klasör" in it })
        assertTrue(f.toString(), f.any { it.startsWith("2024:") && "tanınmadı" in it })
        val t = d.text()
        assertTrue(t.contains("2023: bulunan 400 · klasör 300"))
        assertTrue(t.contains("WhatsApp Images: 1 (2023) — 1 dışarıda"))
        // plan kopyası tarama sayılarını korur, plan sayılarını sıfırlar
        val p = d.forPlan()
        assertEquals(400, p.count(2019, Diagnosis.Stage.FOUND))
        assertEquals(0, p.count(2019, Diagnosis.Stage.CHOSEN))
    }
}
