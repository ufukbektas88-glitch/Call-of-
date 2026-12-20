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
        assertEquals("tek kişi olarak bağlanmalı", 1, clusters.map { it.group }.toSet().size)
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
        val rx = Regex("\\{\"id\": \"([^\"]+)\", \"img\": \"([^\"]+)\", \"emb\": \\[([^\\]]+)\\]\\}")
        val items = rx.findAll(text).map {
            // Örnek 1'deki 3. kişi ile örnek 3'teki 3. kişi aynı kadın (gözle doğrulandı); tek kimlik say
            Triple(if (it.groupValues[1] == "s3f2") "s1f2" else it.groupValues[1], it.groupValues[2], it.groupValues[3].split(",").map { v -> v.trim().toFloat() }.toFloatArray())
        }.toList()
        assertEquals(88, items.size)
        // aynı fotoğraftaki yüzler aynı "kare" (birlikte görünenler aynı kişi olamaz)
        val imgs = items.map { it.second }.distinct()
        val refs = items.mapIndexed { i, (_, img, e) -> People.FaceRef(face(e), imgs.indexOf(img), i.toLong(), i) }
        val clusters = People.cluster(refs)
        val groupOf = clusters.associate { it.index to it.group }
        // çiftler üzerinden kesinlik/duyarlılık (bağlı gruplar tek kişi sayılır)
        var tp = 0; var fp = 0; var fn = 0
        for (i in items.indices) for (j in i + 1 until items.size) {
            val same = items[i].first == items[j].first
            val pi = refs[i].face.person
            val together = pi >= 0 && groupOf[pi] == groupOf[refs[j].face.person]
            if (same && together) tp++ else if (!same && together) fp++ else if (same) fn++
        }
        val precision = tp.toDouble() / (tp + fp)
        val recall = tp.toDouble() / (tp + fn)
        assertTrue("kesinlik $precision", precision >= 0.99)
        assertTrue("duyarlılık $recall", recall >= 0.95)
        assertEquals(21, clusters.size)
        assertEquals(21, clusters.map { it.group }.toSet().size)
    }

    private val day = 86_400_000L

    /** Birim yön (norm 1). */
    private fun dir(): FloatArray {
        val v = unit()
        return FloatArray(128) { v[it] / 0.65f }
    }

    private fun along(o: FloatArray, d: FloatArray, x: Float) = FloatArray(128) { o[it] + d[it] * x }

    /** Gerçekçi gürültü: tek yüzün kendi merkezine uzaklığı ~0.28 (gerçek imzalardaki gibi). */
    private fun real(c: FloatArray) = noisy(c, 0.025f)

    private fun cluster(index: Int, faces: List<People.FaceRef>): People.Cluster {
        val m = FloatArray(128)
        for (r in faces) for (j in 0 until 128) m[j] = m[j] + r.face.emb!![j] / faces.size
        return People.Cluster(index, m, faces)
    }

    @Test
    fun agingSplitIsLinkedButSistersAreNot() {
        // Elif: bebeklikte yüz sürekli değişiyor (0 → 0.30), 4 ay fotoğraf yok, sonra 0.62 → 1.0.
        // Grupların ortalamaları birbirinden uzak (~0.6) ama sınırdaki yüzler yakın.
        val o = unit()
        val d = dir()
        var clip = 0
        val baby = (0 until 30).map { i -> People.FaceRef(face(real(along(o, d, 0.30f * i / 29))), clip++, i * 7 * day, i / 3) }
        val start = 29 * 7 * day + 120 * day
        val sisterC = along(along(o, d, 0.8f), dir(), 0.62f)
        val child = ArrayList<People.FaceRef>()
        val sister = ArrayList<People.FaceRef>()
        for (i in 0 until 40) {
            val t = start + i * 7 * day
            val c = clip++
            child += People.FaceRef(face(real(along(o, d, 0.62f + 0.38f * i / 39))), c, t, 100 + i / 3)
            if (i % 2 == 0) sister += People.FaceRef(face(real(sisterC)), c, t, 100 + i / 3)
        }
        val a = cluster(0, baby)
        val b = cluster(1, child)
        val s = cluster(2, sister)
        assertTrue("ortalamalar uzak olmalı", Align.distance(a.mean, b.mean) > People.LINK_MEAN + 0.1f)
        People.link(listOf(a, b, s))
        assertEquals("yaşla bölünen gruplar bağlanmalı", a.group, b.group)
        assertTrue("kardeş bağlanmamalı", s.group != a.group)
        // kişi listesi: Elif tek kişi (iki grup), kardeş ayrı
        val (people, assign) = People.resolve(listOf(a, b, s), emptyList(), 40)
        assertEquals(assign[a.index], assign[b.index])
        assertTrue(assign[s.index] != assign[a.index])
        val elif = people.first { p -> p.clusters.any { it === a } }
        assertEquals(2, elif.clusters.size)
        assertEquals(2, people.size)
        // kardeş Elif'le aynı karelerde → "bu da o mu?" diye önerilmez
        assertTrue(People.suggestions(elif, people).isEmpty())
    }

    @Test
    fun distantPeriodsAndCoexistingStrangersAreNotLinked() {
        val o = unit()
        val d = dir()
        // iki farklı bebek, aralarında 2 yıl: sınır yüzleri yakın olsa da bağlanmaz
        val a = cluster(0, (0 until 20).map { People.FaceRef(face(real(along(o, d, 0.01f * it))), it, it * 7 * day, it) })
        val b = cluster(1, (0 until 20).map { People.FaceRef(face(real(along(o, d, 0.35f + 0.01f * it))), 100 + it, (900 + it * 7) * day, 100 + it) })
        // aynı dönemde yaşayan, hiç birlikte görünmeyen benzer biri (komşu): sırayla değil → sınır kuralı yok
        val c = cluster(2, (0 until 20).map { People.FaceRef(face(real(along(o, d, 0.62f))), 200 + it, (it * 7 + 3) * day, 200 + it) })
        People.link(listOf(a, b, c))
        assertEquals(setOf(0, 1, 2), setOf(a.group, b.group, c.group))
    }

    @Test
    fun mergeSuggestionJoinsRecords() {
        val c1 = unit()
        val u = unit()
        val c2 = FloatArray(128) { c1[it] * 0.4f + u[it] * 0.6f }
        val refs = ArrayList<People.FaceRef>()
        repeat(10) { refs += People.FaceRef(face(noisy(c1)), refs.size, it * day, it) }
        repeat(10) { refs += People.FaceRef(face(noisy(c2)), refs.size, (3000 + it) * day, 50 + it) }
        val clusters = People.cluster(refs)
        assertEquals(2, clusters.size)
        var known = People.update(emptyList(), People.resolve(clusters, emptyList(), 20).first.first { it.clusters[0] === clusters[0] }, name = "Elif")
        val (people, _) = People.resolve(clusters, known, 20)
        val elif = people.first { it.name == "Elif" }
        val other = people.first { it !== elif }
        known = People.merge(known, elif, other)
        assertEquals(1, known.size)
        val (after, assign) = People.resolve(clusters, known, 20)
        assertEquals(1, after.size)
        assertEquals("Elif", after[0].name)
        assertEquals(1, assign.values.toSet().size)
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
