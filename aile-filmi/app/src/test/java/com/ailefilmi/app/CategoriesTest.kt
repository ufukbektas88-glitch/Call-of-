package com.ailefilmi.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CategoriesTest {
    private fun cat(faces: Int = 0, area: Float = 0f, vararg l: Pair<String, Float>) =
        Categories.categorize(l.toMap(), faces, area)

    @Test
    fun strongSettingLabelBeatsGenericPeople() {
        // Plajda aile fotoğrafı: Deniz/tatil kazanır.
        assertEquals(Category.HOLIDAY, cat(3, 0.1f, "Beach" to 0.9f, "Person" to 0.9f))
    }

    @Test
    fun peopleOnlyBecomesFamily() {
        assertEquals(Category.FAMILY, cat(2, 0.08f, "Sitting" to 0.8f))
        assertEquals(Category.FAMILY, cat(1, 0.06f))
    }

    @Test
    fun celebrationAndKidsAreRecognised() {
        assertEquals(Category.CELEBRATION, cat(4, 0.05f, "Party" to 0.85f, "Balloon" to 0.8f))
        assertEquals(Category.KIDS, cat(1, 0.1f, "Baby" to 0.95f))
    }

    @Test
    fun weakGenericLabelsDoNotBeatPeople() {
        // Gökyüzü (zayıf doğa etiketi) önde duran yüzlerin önüne geçmez.
        assertEquals(Category.FAMILY, cat(2, 0.1f, "Sky" to 0.95f))
    }

    @Test
    fun sceneWithoutPeopleIsClassifiedByLabel() {
        assertEquals(Category.NATURE, cat(0, 0f, "Mountain" to 0.8f))
        assertEquals(Category.FOOD, cat(0, 0f, "Pizza" to 0.9f))
        assertEquals(Category.PETS, cat(0, 0f, "Dog" to 0.9f))
        assertEquals(Category.TRAVEL, cat(0, 0f, "Mosque" to 0.9f))
    }

    @Test
    fun nothingConvincingFallsBackToDaily() {
        assertEquals(Category.DAILY, cat(0, 0f))
        assertEquals(Category.DAILY, cat(0, 0f, "Sky" to 0.8f)) // 0.8 * 0.55 = 0.44 < eşik
    }

    @Test
    fun labelMatchingIgnoresCase() {
        assertEquals(Category.PETS, Categories.categorize(mapOf("DOG" to 0.9f), 0, 0f))
    }

    @Test
    fun junkDetection() {
        assertTrue(Categories.isJunk(mapOf("Screenshot" to 0.9f)))
        assertTrue(Categories.isJunk(mapOf("receipt" to 0.7f, "beach" to 0.9f)))
        assertFalse(Categories.isJunk(mapOf("Screenshot" to 0.4f)))
        assertFalse(Categories.isJunk(mapOf("Beach" to 0.9f)))
    }

    @Test
    fun everyMappedLabelExistsInTheRealModelVocabulary() {
        // Gerçek model sözlüğü (0-labels-en.txt) test kaynağına kopyalandı; yazım hatası/olmayan etiketi yakalar.
        val vocab = javaClass.getResourceAsStream("/mlkit-labels-en.txt")!!.bufferedReader().readLines()
            .map { it.trim().lowercase() }.toSet()
        assertTrue("beklenenden az etiket: ${vocab.size}", vocab.size > 400)
        val missing = Categories.allMappedLabels().filter { it !in vocab }
        assertTrue("Sözlükte olmayan etiketler: $missing", missing.isEmpty())
    }
}
