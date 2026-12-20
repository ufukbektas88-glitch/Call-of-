package com.ailefilmi.app

import kotlin.math.max
import kotlin.math.sqrt

/**
 * Kişi gruplama (saf Kotlin; birim testleri var). Yüz imzaları kişilere ayrılır; kullanıcının
 * adlandırdığı/seçtiği kişiler [KnownPerson] olarak saklanır ve yeni taramalarda yeniden tanınır.
 *
 * Yöntem: (1) yüzler zaman sırasıyla gezilir, her yüz en yakın grubun "güncel" imzasına (üstel
 * ortalama — çocuklar büyüdükçe yüz değişir, grup onu izler) eşik altındaysa katılır, değilse yeni grup
 * açar. (2) Ortalamaları çok yakın gruplar birleşir. (3) Her yüz son ortalamalara göre yeniden atanır;
 * küçük gruplar "tanınmayan" sayılır.
 */
object People {
    /** Yeni yüzün bir gruba katılma eşiği (Öklid). */
    const val JOIN = 0.50f
    /** İki grubun birleşme eşiği (ortalamalar arası). */
    const val MERGE = 0.42f
    /** Son atamada kabul eşiği. */
    const val ASSIGN = 0.54f
    /** Kayıtlı bir kişiyle eşleşme eşiği. */
    const val KNOWN = 0.45f
    /** Bir grubun kişi sayılması için en az yüz. */
    const val MIN_FACES = 3
    /** İmza için en küçük yüz genişliği (piksel). */
    const val MIN_PX = 28f

    class FaceRef(val face: Face, val clip: Int, val timeMs: Long, val event: Int, val tUs: Long = -1)

    /** Bir yüz grubu (kişi adayı). */
    class Cluster(
        val index: Int,
        val mean: FloatArray,
        val faces: List<FaceRef>,
    ) {
        val count get() = faces.size
        val events: Int by lazy { faces.map { it.event }.toSet().size }
        val firstMs: Long by lazy { faces.filter { it.timeMs >= 0 }.minOfOrNull { it.timeMs } ?: -1L }
        val lastMs: Long by lazy { faces.filter { it.timeMs >= 0 }.maxOfOrNull { it.timeMs } ?: -1L }
        /** Küçük resim için en iyi yüz: büyük, gülümseyen, ortalamaya yakın. */
        val best: FaceRef by lazy {
            faces.maxByOrNull { r ->
                val d = Align.distance(r.face.emb!!, mean)
                r.face.px / 100f + r.face.smile * 0.5f + r.face.eyes * 0.3f - d * 3f
            }!!
        }
    }

    /** Kullanıcının bildiği kişi: ad (boş olabilir), doğum tarihi (-1 = bilinmiyor), filmde olsun mu. */
    data class KnownPerson(
        val id: Int,
        val name: String,
        val birthMs: Long = -1,
        val selected: Boolean = true,
        /** Bu kişiye bağlanmış grupların ortalama imzaları. */
        val vectors: List<FloatArray> = emptyList(),
        /** Kullanıcı "bu kişi değil/gizle" dedi. */
        val hidden: Boolean = false,
    )

    /** Ekranda gösterilen kişi: bir ya da birden çok grup (aynı adlı gruplar birleşir). */
    data class Person(
        val id: Int,
        val name: String,
        val birthMs: Long,
        val selected: Boolean,
        val clusters: List<Cluster>,
        val known: Boolean,
        val hidden: Boolean = false,
    ) {
        val count get() = clusters.sumOf { it.count }
        val events get() = clusters.sumOf { it.events }
        val best get() = clusters.maxByOrNull { it.count }!!.best
        val firstMs get() = clusters.map { it.firstMs }.filter { it >= 0 }.minOrNull() ?: -1L
        val lastMs get() = clusters.map { it.lastMs }.filter { it >= 0 }.maxOrNull() ?: -1L
        val label get() = name.ifBlank { "Kişi ${id.toString().takeLast(2)}" }
    }

    // ------------------------------------------------------------------ gruplama

    fun usable(f: Face) = f.emb != null && f.px >= MIN_PX

    /** [refs] içindeki yüzleri gruplar; her yüzün [Face.person] alanına grup no (ya da -1) yazar. */
    fun cluster(refs: List<FaceRef>): List<Cluster> {
        val faces = refs.filter { usable(it.face) }.sortedWith(compareBy<FaceRef> { if (it.timeMs < 0) Long.MAX_VALUE else it.timeMs })
        refs.forEach { it.face.person = -1 }
        if (faces.isEmpty()) return emptyList()
        val dim = faces[0].face.emb!!.size

        // 1) öncü gruplama (üstel ortalama ile)
        val ema = ArrayList<FloatArray>()
        val sum = ArrayList<FloatArray>()
        val cnt = ArrayList<Int>()
        val owner = IntArray(faces.size)
        faces.forEachIndexed { i, r ->
            val e = r.face.emb!!
            var best = -1
            var bestD = Float.MAX_VALUE
            for (k in ema.indices) {
                val d = dist(e, ema[k], bestD)
                if (d < bestD) {
                    bestD = d
                    best = k
                }
            }
            if (best >= 0 && bestD < JOIN) {
                val n = cnt[best] + 1
                cnt[best] = n
                val a = max(1f / n, 0.12f)
                val m = ema[best]
                val s = sum[best]
                for (j in 0 until dim) {
                    m[j] += a * (e[j] - m[j])
                    s[j] += e[j]
                }
                owner[i] = best
            } else {
                ema += e.copyOf()
                sum += e.copyOf()
                cnt += 1
                owner[i] = ema.size - 1
            }
        }

        // 2) birleştirme: büyükten küçüğe, ortalamaları yakın olanlar
        val means = sum.indices.map { k -> FloatArray(dim) { sum[k][it] / cnt[k] } }
        val parent = IntArray(means.size) { it }
        fun root(x: Int): Int {
            var r = x
            while (parent[r] != r) r = parent[r]
            return r
        }
        val order = means.indices.filter { cnt[it] >= 2 }.sortedByDescending { cnt[it] }
        for (a in order.indices) for (b in a + 1 until order.size) {
            val i = order[a]
            val j = order[b]
            if (root(i) == root(j)) continue
            if (dist(means[i], means[j], MERGE) < MERGE) parent[root(j)] = root(i)
        }
        val groupSum = HashMap<Int, FloatArray>()
        val groupCnt = HashMap<Int, Int>()
        faces.forEachIndexed { i, r ->
            val g = root(owner[i])
            val s = groupSum.getOrPut(g) { FloatArray(dim) }
            val e = r.face.emb!!
            for (j in 0 until dim) s[j] += e[j]
            groupCnt[g] = (groupCnt[g] ?: 0) + 1
        }
        val big = groupSum.keys.filter { groupCnt.getValue(it) >= MIN_FACES }
        val centers = big.map { g -> FloatArray(dim) { groupSum.getValue(g)[it] / groupCnt.getValue(g) } }

        // 3) son atama
        val members = Array(centers.size) { ArrayList<FaceRef>() }
        for (r in faces) {
            var best = -1
            var bestD = ASSIGN
            for (k in centers.indices) {
                val d = dist(r.face.emb!!, centers[k], bestD)
                if (d < bestD) {
                    bestD = d
                    best = k
                }
            }
            if (best >= 0) members[best] += r
        }
        val result = centers.indices.filter { members[it].size >= MIN_FACES }
            .sortedByDescending { members[it].size }
            .mapIndexed { idx, k ->
                val m = members[k]
                val mean = FloatArray(dim)
                for (r in m) {
                    val e = r.face.emb!!
                    for (j in 0 until dim) mean[j] = mean[j] + e[j]
                }
                for (j in 0 until dim) mean[j] = mean[j] / m.size
                Cluster(idx, mean, m)
            }
        for (c in result) for (r in c.faces) r.face.person = c.index
        return result
    }

    /** Erken çıkışlı uzaklık: [limit]'i aşınca hesaplamayı keser. */
    private fun dist(a: FloatArray, b: FloatArray, limit: Float): Float {
        val lim2 = limit * limit
        var s = 0f
        var j = 0
        while (j < a.size) {
            val d = a[j] - b[j]
            s += d * d
            if ((j and 15) == 15 && s > lim2) return sqrt(s)
            j++
        }
        return sqrt(s)
    }

    // ------------------------------------------------------------------ kişiler

    /**
     * Grupları kayıtlı kişilerle eşleştirir. Aynı kişiye bağlanan gruplar birleşir. Kayıtlı kişi yoksa
     * (ilk açılış) aile otomatik tahmin edilir: çok farklı olayda tekrar tekrar görünen yüzler.
     * Dönüş: kişiler (önce seçili ve adlı olanlar), [assign]: grup no → kişi id.
     */
    fun resolve(clusters: List<Cluster>, known: List<KnownPerson>, totalEvents: Int): Pair<List<Person>, Map<Int, Int>> {
        val assign = HashMap<Int, Int>()
        for (c in clusters) {
            var best: KnownPerson? = null
            var bestD = KNOWN
            for (p in known) for (v in p.vectors) {
                if (v.size != c.mean.size) continue
                val d = Align.distance(c.mean, v)
                if (d < bestD) {
                    bestD = d
                    best = p
                }
            }
            if (best != null) assign[c.index] = best.id
        }
        val people = ArrayList<Person>()
        val byKnown = clusters.filter { assign.containsKey(it.index) }.groupBy { assign.getValue(it.index) }
        for ((id, cs) in byKnown) {
            val k = known.first { it.id == id }
            people += Person(id, k.name, k.birthMs, k.selected && !k.hidden, cs, known = true, hidden = k.hidden)
        }
        val auto = known.isEmpty()
        val minEvents = max(4, totalEvents / 50)
        var autoPicked = 0
        for (c in clusters) {
            if (assign.containsKey(c.index)) continue
            val id = NEW_ID_BASE + c.index
            assign[c.index] = id
            val family = auto && c.events >= minEvents && autoPicked < 8
            if (family) autoPicked++
            people += Person(id, "", -1, family, listOf(c), known = false)
        }
        val sorted = people.sortedWith(
            compareByDescending<Person> { it.selected && it.name.isNotBlank() }
                .thenByDescending { it.selected }
                .thenByDescending { it.count },
        )
        return sorted to assign
    }

    /** Henüz kaydı olmayan kişilere verilen geçici id'lerin tabanı. */
    const val NEW_ID_BASE = 1_000_000

    /**
     * Kullanıcının bir kişiyi değiştirmesinden sonra kayıt listesini günceller. Aynı ad verilen kişiler
     * birleşir (çocuğun bebeklik ve sonraki yüzleri ayrı gruplanmışsa "aynı adı ver" yeter).
     */
    fun update(
        known: List<KnownPerson>,
        person: Person,
        name: String = person.name,
        birthMs: Long = person.birthMs,
        selected: Boolean = person.selected,
        hidden: Boolean = person.hidden,
    ): List<KnownPerson> {
        val vectors = person.clusters.map { it.mean }
        val out = known.toMutableList()
        val trimmed = name.trim()
        // aynı adlı başka kayıt varsa ona kat
        val sameName = if (trimmed.isNotEmpty()) out.firstOrNull { it.id != person.id && it.name.equals(trimmed, ignoreCase = true) } else null
        val existing = out.indexOfFirst { it.id == person.id }
        if (sameName != null) {
            if (existing >= 0) out.removeAt(existing)
            val i = out.indexOfFirst { it.id == sameName.id }
            out[i] = sameName.copy(
                vectors = mergeVectors(sameName.vectors, vectors),
                birthMs = if (birthMs >= 0) birthMs else sameName.birthMs,
                selected = selected, hidden = hidden,
            )
            return out
        }
        val rec = KnownPerson(
            id = if (person.known) person.id else (out.maxOfOrNull { it.id } ?: 0) + 1,
            name = trimmed, birthMs = birthMs, selected = selected,
            vectors = if (existing >= 0) mergeVectors(out[existing].vectors, vectors) else vectors,
            hidden = hidden,
        )
        if (existing >= 0) out[existing] = rec else out += rec
        return out
    }

    private fun mergeVectors(a: List<FloatArray>, b: List<FloatArray>): List<FloatArray> {
        val out = a.toMutableList()
        for (v in b) if (out.none { Align.distance(it, v) < 0.15f }) out += v
        return out.takeLast(24)
    }

    // ------------------------------------------------------------------ türkçe ek

    /** "Elif" → "Elif'in", "Ayşe" → "Ayşe'nin", "Umut" → "Umut'un". */
    fun genitive(name: String): String {
        val n = name.trim()
        if (n.isEmpty()) return n
        val lower = n.lowercase(java.util.Locale("tr"))
        val vowels = "aeıioöuü"
        val last = lower.lastOrNull { it in vowels } ?: 'e'
        val suffix = when (last) {
            'a', 'ı' -> "ın"
            'e', 'i' -> "in"
            'o', 'u' -> "un"
            else -> "ün"
        }
        val endsVowel = lower.last() in vowels
        return n + "'" + (if (endsVowel) "n" else "") + suffix
    }
}

/**
 * Seçili kişilere göre filtre (saf). Önkoşul: her yüzün [Face.person] alanı seçili kişinin id'si,
 * değilse -1 olmalı ([Family.mark]).
 */
object Family {
    /** Yüz → seçili kişi id'si (ya da -1). [assign]: grup no → kişi id, [selected]: seçili kişi id'leri. */
    fun mark(faces: List<Face>, clusterOf: (Face) -> Int, assign: Map<Int, Int>, selected: Set<Int>) {
        for (f in faces) {
            val pid = assign[clusterOf(f)]
            f.person = if (pid != null && pid in selected) pid else -1
        }
    }

    fun persons(c: Clip): Set<Int> =
        if (c.isVideo) c.samples.flatMap { s -> s.faces.mapNotNull { f -> f.person.takeIf { it >= 0 } } }.toSet()
        else c.faceList.mapNotNull { f -> f.person.takeIf { it >= 0 } }.toSet()

    /**
     * Fotoğraf ailenin karesi mi: en az bir seçili kişi var ve kayda değer büyüklükte yabancı yüzler
     * çoğunlukta değil (arka plandaki küçük yüzler sayılmaz).
     */
    fun photoOk(c: Clip): Boolean {
        val sel = c.faceList.filter { it.person >= 0 }
        if (sel.isEmpty()) return false
        val big = sel.maxOf { it.area }
        val others = c.faceList.count { it.person < 0 && it.area >= 0.3f * big }
        return others <= max(3, 2 * sel.size)
    }

    /** Video ailenin mi: örnek karelerin en az birinde seçili kişi, ve çoğunda yabancı kalabalık yok. */
    fun videoOk(c: Clip): Boolean {
        val withFamily = c.samples.count { s -> s.faces.any { it.person >= 0 } }
        if (withFamily == 0) return false
        val crowd = c.samples.count { s ->
            val sel = s.faces.count { it.person >= 0 }
            s.faces.count { it.person < 0 } > max(3, 2 * sel)
        }
        return crowd * 2 <= c.samples.size
    }

    /**
     * Kişisiz "ortam" kareleri: ailenin bulunduğu olaylardan, yüzsüz, iyi puanlı kareler; en çok
     * aile karelerinin [ratio] oranı kadar ve olay başına bir tane.
     */
    fun context(candidates: List<Clip>, familyEvents: Map<Int, Int>, familyCount: Int, ratio: Double = 0.08): List<Clip> {
        val limit = (familyCount * ratio).toInt()
        if (limit <= 0) return emptyList()
        return candidates.asSequence()
            .filter { it.faces == 0 && !it.isVideo && (familyEvents[it.event] ?: 0) >= 2 && it.event != Selector.UNKNOWN_EVENT }
            .groupBy { it.event }.values.map { l -> l.maxByOrNull { it.score }!! }
            .sortedByDescending { it.score }.take(limit).toList()
    }
}
