package com.ailefilmi.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class PeopleTest {
    private val rnd = Random(3)

    private fun unit(): FloatArray {
        val v = FloatArray(128) { rnd.nextGaussian().toFloat() }
        val n = kotlin.math.sqrt(v.sumOf { (it * it).toDouble() }).toFloat()
        // gerçek imzaların normu ~1.0–1.3; kişiler arası uzaklık ~0.9
        return FloatArray(128) { v[it] / n * 0.65f }
    }

    private fun noisy(c: FloatArray, sigma: Float = 0.022f) = FloatArray(128) { c[it] + rnd.nextGaussian().toFloat() * sigma }

    private fun face(e: FloatArray, px: Float = 120f) = Face(0.3f, 0.3f, 0.2f, 0.2f, 0.5f, 0.9f, px, e)

    @Test
    fun clustersSyntheticPeopleAndIgnoresStrangers() {
        val centers = List(3) { unit() }
        val refs = ArrayList<People.FaceRef>()
        var t = 0L
        centers.forEachIndexed { k, c -> repeat(20 + 10 * k) { refs += People.FaceRef(face(noisy(c)), refs.size, t++ * 1000, it / 3) } }
        repeat(15) { refs += People.FaceRef(face(unit()), refs.size, t++ * 1000, 100 + it) } // yabancılar, her biri bir kez
        val clusters = People.cluster(refs)
        assertEquals(3, clusters.size)
        assertEquals(listOf(40, 30, 20), clusters.map { it.count })
        // yabancılar hiçbir gruba girmedi
        assertTrue(refs.takeLast(15).all { it.face.person == -1 })
        // her grup tek kişiden
        for (cl in clusters) {
            val ids = cl.faces.map { r -> centers.indexOfFirst { Align.distance(it, r.face.emb!!) < 0.5f } }.toSet()
            assertEquals(1, ids.size)
        }
    }

    @Test
    fun growingChildStaysOnePerson() {
        // yüz zamanla yavaşça değişir: başı ile sonu arası 0.8'den fazla
        val a = unit()
        val b = unit()
        val refs = (0 until 120).map { i ->
            val f = i / 119f
            val c = FloatArray(128) { a[it] * (1 - f) + b[it] * f }
            People.FaceRef(face(noisy(c, 0.015f)), i, i * 86_400_000L, i / 4)
        }
        assertTrue(Align.distance(a, b) > 0.8f)
        val clusters = People.cluster(refs)
        assertTrue("çok parçalandı: ${clusters.map { it.count }}", clusters.size <= 2)
        assertTrue(clusters.first().count >= 80)
    }

    @Test
    fun tinyFacesHaveNoIdentity() {
        val c = unit()
        val refs = (0 until 10).map { People.FaceRef(face(noisy(c), px = 12f), it, it.toLong(), it) }
        assertTrue(People.cluster(refs).isEmpty())
    }

    @Test
    fun realEmbeddingsGroupByIdentity() {
        // Gerçek modelin (TFLite) 22 kişinin 88 yüzünden çıkardığı imzalar: aynı fotoğrafın küçültülmüş,
        // aynalanmış, karartılmış/bulanıklaştırılmış hâlleri (tools/facenet ile üretildi).
        val text = javaClass.getResourceAsStream("/faces-real.json")!!.bufferedReader().readText()
        val items = Regex("\\{\"id\": \"([^\"]+)\", \"img\": \"[^\"]+\", \"emb\": \\[([^\\]]+)\\]\\}").findAll(text).map {
            // Örnek 1'deki 3. kişi ile örnek 3'teki 3. kişi aynı kadın (gözle doğrulandı); tek kimlik say
            (if (it.groupValues[1] == "s3f2") "s1f2" else it.groupValues[1]) to it.groupValues[2].split(",").map { v -> v.trim().toFloat() }.toFloatArray()
        }.toList()
        assertEquals(88, items.size)
        val refs = items.mapIndexed { i, (_, e) -> People.FaceRef(face(e), i, i.toLong(), i) }
        val clusters = People.cluster(refs)
        // çiftler üzerinden kesinlik/duyarlılık
        var tp = 0; var fp = 0; var fn = 0
        for (i in items.indices) for (j in i + 1 until items.size) {
            val same = items[i].first == items[j].first
            val pi = refs[i].face.person
            val together = pi >= 0 && pi == refs[j].face.person
            if (same && together) tp++ else if (!same && together) fp++ else if (same) fn++
        }
        val precision = tp.toDouble() / (tp + fp)
        val recall = tp.toDouble() / (tp + fn)
        assertTrue("kesinlik $precision", precision >= 0.99)
        assertTrue("duyarlılık $recall", recall >= 0.95)
        assertEquals(21, clusters.size)
    }

    @Test
    fun resolveMatchesKnownPeopleAndMergesSameName() {
        val c1 = unit()
        val c2 = unit()
        val refs = ArrayList<People.FaceRef>()
        repeat(10) { refs += People.FaceRef(face(noisy(c1)), refs.size, refs.size.toLong(), it) }
        repeat(8) { refs += People.FaceRef(face(noisy(c2)), refs.size, refs.size.toLong(), 50 + it) }
        val clusters = People.cluster(refs)
        assertEquals(2, clusters.size)
        // ilk açılış: ikisi de sık görünüyor → otomatik aile
        val (auto, _) = People.resolve(clusters, emptyList(), 18)
        assertTrue(auto.all { it.selected })
        // ikisine de "Elif" adı ver → tek kişi
        var known = People.update(emptyList(), auto[0], name = "Elif")
        val (p2, _) = People.resolve(clusters, known, 18)
        val other = p2.first { !it.known }
        known = People.update(known, other, name = "elif")
        val (p3, assign) = People.resolve(clusters, known, 18)
        assertEquals(1, p3.size)
        assertEquals("Elif", p3[0].name)
        assertEquals(18, p3[0].count)
        assertEquals(setOf(p3[0].id), assign.values.toSet())
    }

    @Test
    fun hiddenPersonIsNotSelected() {
        val c = unit()
        val refs = (0 until 6).map { People.FaceRef(face(noisy(c)), it, it.toLong(), it) }
        val clusters = People.cluster(refs)
        val (p, _) = People.resolve(clusters, emptyList(), 6)
        val known = People.update(emptyList(), p[0], selected = false, hidden = true)
        val (p2, _) = People.resolve(clusters, known, 6)
        assertTrue(p2[0].hidden)
        assertFalse(p2[0].selected)
    }

    @Test
    fun turkishGenitive() {
        assertEquals("Elif'in", People.genitive("Elif"))
        assertEquals("Ayşe'nin", People.genitive("Ayşe"))
        assertEquals("Umut'un", People.genitive("Umut"))
        assertEquals("Zeynep'in", People.genitive("Zeynep"))
        assertEquals("Defne'nin", People.genitive("Defne"))
        assertEquals("Ada'nın", People.genitive("Ada"))
        assertEquals("Öykü'nün", People.genitive("Öykü"))
        assertEquals("Ömür'ün", People.genitive("Ömür"))
    }

    @Test
    fun familyFilterRejectsStrangerCrowds() {
        fun f(area: Float, person: Int) = Face(0f, 0f, kotlin.math.sqrt(area), kotlin.math.sqrt(area), 0.5f, 0.9f, 100f, null).also { it.person = person }
        val ours = Clip("a", false, 0, faceList = listOf(f(0.05f, 1), f(0.04f, -1)))
        val none = Clip("b", false, 0, faceList = listOf(f(0.05f, -1)))
        val crowd = Clip("c", false, 0, faceList = listOf(f(0.01f, 1)) + List(5) { f(0.02f, -1) })
        val background = Clip("d", false, 0, faceList = listOf(f(0.06f, 2)) + List(8) { f(0.002f, -1) })
        assertTrue(Family.photoOk(ours))
        assertFalse(Family.photoOk(none))
        assertFalse(Family.photoOk(crowd))
        assertTrue(Family.photoOk(background))
        assertEquals(setOf(1), Family.persons(ours))
    }
}
