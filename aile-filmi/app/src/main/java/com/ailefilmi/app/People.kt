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
        /**
         * Bağlı grup: aynı kişinin farklı yaşlardaki grupları (bebeklik/çocukluk) aynı [group] değerini
         * taşır ve tek kişi olarak gösterilir. Varsayılan: kendi numarası.
         */
        var group: Int = index
        val count get() = faces.size
        /** Yüzlerin bulunduğu kareler (aynı karede görünen iki grup aynı kişi olamaz). */
        val frames: Set<Long> by lazy { faces.map { frameKey(it) }.toHashSet() }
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
        link(result)
        return result
    }

    // ------------------------------------------------------------------ yaş bağlama

    /** Ortalamalar bu kadar yakınsa (ve hiç aynı karede görünmüyorlarsa) aynı kişi. */
    const val LINK_MEAN = 0.42f
    /** Zaman sınırındaki yüzler (birinin son, diğerinin ilk kareleri) bu kadar yakınsa: büyüyen çocuk. */
    const val LINK_BOUNDARY = 0.45f
    /** Sınır/çift kanıtı olsa bile ortalamalar bundan uzaksa bağlanmaz. */
    const val LINK_MAX_MEAN = 0.75f
    /** Çift kanıtı: bu kadar yakın en az [LINK_PAIRS] yüz çifti. */
    const val LINK_PAIR_D = 0.36f
    const val LINK_PAIRS = 3
    /** Bağlanacak iki grup arasındaki en büyük zaman boşluğu. */
    const val LINK_GAP_MS = 365L * 86_400_000L

    fun frameKey(r: FaceRef): Long = r.clip.toLong() * 1_000_003L + (if (r.tUs < 0) 0L else r.tUs / 1000 + 1)

    /**
     * Aynı kişinin ayrı düşmüş gruplarını bağlar ([Cluster.group]). Çocuklar büyüdükçe yüz imzası
     * değişir ve gruplama bebekliği/çocukluğu ayrı kişi sanabilir. Kurallar:
     *  - aynı karede birlikte görünen gruplar (kardeşler, anne-kız) asla bağlanmaz; bu, birleşen
     *    grupların tümü için geçerlidir (grup düzeyinde "bağlanamaz" kısıtı);
     *  - aralarındaki zaman boşluğu bir yılı aşmamalı;
     *  - ortalamalar çok yakın, ya da zaman sınırındaki yüzler yakın, ya da birkaç yüz çifti çok yakın.
     * En güçlü kanıttan başlanır.
     */
    fun link(clusters: List<Cluster>) {
        if (clusters.size < 2) return
        class Cand(val a: Int, val b: Int, val score: Float)
        val sorted = clusters.map { c -> c.faces.sortedBy { if (it.timeMs < 0) Long.MAX_VALUE else it.timeMs } }
        val cands = ArrayList<Cand>()
        for (i in clusters.indices) for (j in i + 1 until clusters.size) {
            val a = clusters[i]
            val b = clusters[j]
            val md = Align.distance(a.mean, b.mean)
            if (md >= LINK_MAX_MEAN) continue
            val timed = a.firstMs >= 0 && b.firstMs >= 0
            val gap = if (timed) max(0L, max(b.firstMs - a.lastMs, a.firstMs - b.lastMs)) else 0L
            if (gap > LINK_GAP_MS) continue
            if (cooccur(a, b)) continue
            var score = Float.MAX_VALUE
            if (md < LINK_MEAN) score = md
            if (timed && sequential(a, b)) {
                val bd = boundary(sorted[i], sorted[j], a, b)
                if (bd < LINK_BOUNDARY) score = minOf(score, bd)
            }
            if (score == Float.MAX_VALUE && md < 0.60f && closePairs(a, b) >= LINK_PAIRS) score = 0.45f + md / 10f
            if (score < Float.MAX_VALUE) cands += Cand(i, j, score)
        }
        if (cands.isEmpty()) return
        cands.sortBy { it.score }
        val parent = IntArray(clusters.size) { it }
        val frames = Array(clusters.size) { HashSet(clusters[it].frames) }
        val sizes = IntArray(clusters.size) { clusters[it].frames.size }
        fun root(x: Int): Int {
            var r = x
            while (parent[r] != r) r = parent[r]
            return r
        }
        for (c in cands) {
            val ra = root(c.a)
            val rb = root(c.b)
            if (ra == rb) continue
            val (small, large) = if (frames[ra].size <= frames[rb].size) frames[ra] to frames[rb] else frames[rb] to frames[ra]
            val co = small.count { it in large }
            if (co > allowedCooccur(minOf(sizes[ra], sizes[rb]))) continue
            parent[rb] = ra
            frames[ra].addAll(frames[rb])
            sizes[ra] += sizes[rb]
        }
        // grup numarası: gruptaki en büyük (en küçük indeksli) grubun numarası
        val rep = HashMap<Int, Int>()
        for (i in clusters.indices) {
            val r = root(i)
            rep[r] = minOf(rep[r] ?: Int.MAX_VALUE, clusters[i].index)
        }
        for (i in clusters.indices) clusters[i].group = rep.getValue(root(i))
    }

    /** Biri ötekinden sonra mı (büyüme): zamanda örtüşme kısa olanın çeyreğini (+1 ay) aşmıyor. */
    private fun sequential(a: Cluster, b: Cluster): Boolean {
        val overlap = minOf(a.lastMs, b.lastMs) - max(a.firstMs, b.firstMs)
        if (overlap <= 0) return true
        val shortSpan = minOf(a.lastMs - a.firstMs, b.lastMs - b.firstMs)
        return overlap <= shortSpan / 4 + 30L * 86_400_000L
    }

    /** Yanlış atanmış tek tük yüze tolerans: büyük gruplarda her 40 karede bir ortak kare. */
    private fun allowedCooccur(frames: Int) = frames / 40

    private fun cooccur(a: Cluster, b: Cluster): Boolean {
        val (s, l) = if (a.frames.size <= b.frames.size) a.frames to b.frames else b.frames to a.frames
        return s.count { it in l } > allowedCooccur(minOf(a.frames.size, b.frames.size))
    }

    /** Önce gelen grubun son yüzleri ile sonra gelenin ilk yüzlerinin ortalamaları arası uzaklık. */
    private fun boundary(fa: List<FaceRef>, fb: List<FaceRef>, a: Cluster, b: Cluster): Float {
        val (early, late) = if (a.firstMs <= b.firstMs) fa to fb else fb to fa
        val ke = (early.size / 4).coerceIn(3, 12).coerceAtMost(early.size)
        val kl = (late.size / 4).coerceIn(3, 12).coerceAtMost(late.size)
        val e = meanOf(early.takeLast(ke))
        val l = meanOf(late.take(kl))
        return Align.distance(e, l)
    }

    private fun meanOf(refs: List<FaceRef>): FloatArray {
        val dim = refs[0].face.emb!!.size
        val m = FloatArray(dim)
        for (r in refs) {
            val e = r.face.emb!!
            for (j in 0 until dim) m[j] = m[j] + e[j]
        }
        for (j in 0 until dim) m[j] = m[j] / refs.size
        return m
    }

    private fun closePairs(a: Cluster, b: Cluster): Int {
        val sa = sample(a.faces, 60)
        val sb = sample(b.faces, 60)
        var n = 0
        for (x in sa) for (y in sb) if (dist(x.face.emb!!, y.face.emb!!, LINK_PAIR_D) < LINK_PAIR_D) n++
        return n
    }

    private fun <T> sample(l: List<T>, k: Int): List<T> = if (l.size <= k) l else List(k) { l[it * l.size / k] }

    /**
     * "Bu da o mu?" önerileri: [p] ile hiç aynı karede görünmeyen ve yüzü benzeyen diğer kişiler
     * (en benzer önce). Kullanıcı onaylarsa [merge] ile birleştirilir.
     */
    fun suggestions(p: Person, people: List<Person>, limit: Int = 6): List<Pair<Person, Float>> {
        val mine = p.clusters.flatMap { it.frames }.toHashSet()
        return people.asSequence()
            .filter { it.id != p.id && !it.hidden }
            .mapNotNull { q ->
                if (q.clusters.any { c -> c.frames.any { it in mine } }) return@mapNotNull null
                var best = Float.MAX_VALUE
                for (a in p.clusters) for (b in q.clusters) best = minOf(best, Align.distance(a.mean, b.mean))
                if (best < 0.80f) q to best else null
            }
            .sortedBy { it.second }.take(limit).toList()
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
        // bağlı gruplar: gruptaki eşleşmemiş parçalar, grubun (tek) kayıtlı kişisine katılır
        for ((_, cs) in clusters.groupBy { it.group }) {
            val ids = cs.mapNotNull { assign[it.index] }.toSet()
            if (ids.size == 1) for (c in cs) if (!assign.containsKey(c.index)) assign[c.index] = ids.first()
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
        val rest = clusters.filter { !assign.containsKey(it.index) }.groupBy { it.group }.values
            .sortedByDescending { g -> g.sumOf { it.count } }
        for (g in rest) {
            val id = NEW_ID_BASE + g.minOf { it.index }
            for (c in g) assign[c.index] = id
            val events = g.flatMap { c -> c.faces.map { it.event } }.toSet().size
            val family = auto && events >= minEvents && autoPicked < 8
            if (family) autoPicked++
            people += Person(id, "", -1, family, g.sortedByDescending { it.count }, known = false)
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

    /**
     * "Bu da o" onayı: [other] kişisinin yüzleri [target] kişisine katılır (kayıtlı değilse önce
     * kaydedilir), [other]'ın kaydı silinir.
     */
    fun merge(known: List<KnownPerson>, target: Person, other: Person): List<KnownPerson> {
        var list = update(known, target)
        val probe = target.clusters.first().mean
        val rec = list.firstOrNull { it.id == target.id && target.known }
            ?: list.firstOrNull { r -> r.vectors.any { it === probe || Align.distance(it, probe) < 1e-4f } }
            ?: return list
        list = list.filter { it.id != other.id || !other.known || it.id == rec.id }
        val i = list.indexOfFirst { it.id == rec.id }
        val out = list.toMutableList()
        out[i] = rec.copy(vectors = mergeVectors(rec.vectors, other.clusters.map { it.mean }))
        return out
    }

    private fun mergeVectors(a: List<FloatArray>, b: List<FloatArray>): List<FloatArray> {
        val out = a.toMutableList()
        for (v in b) if (out.none { Align.distance(it, v) < 0.15f }) out += v
        return out.takeLast(32)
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
