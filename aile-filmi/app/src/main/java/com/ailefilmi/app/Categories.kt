package com.ailefilmi.app

/**
 * ML Kit'in bundled görüntü etiketleme modelinin (445 İngilizce etiket) çıktısını
 * kategorilere ve "kullanışsız görüntü" (ekran görüntüsü, fiş vb.) tespitine çevirir.
 * Etiket adları modelin gerçek sözlüğünden alınmıştır.
 */
object Categories {
    private fun w(weight: Float, vararg labels: String) = labels.associate { it to weight }

    private val TABLE: Map<Category, Map<String, Float>> = mapOf(
        Category.CELEBRATION to (
            w(1.0f, "party", "cake", "balloon", "sparkler", "fireworks", "carnival", "christmas", "santa claus",
                "diwali", "hanukkah", "thanksgiving", "graduation", "mortarboard", "bride", "groom", "marriage",
                "veil", "ballroom", "prom", "wreath", "glitter") +
                w(0.8f, "event", "fun", "costume", "tuxedo", "gown", "dance", "icing", "centrepiece", "ring", "heart")
            ),
        Category.KIDS to (
            w(1.0f, "baby", "child", "playground", "doll", "lego", "plush", "stuffed toy") +
                w(0.8f, "toy", "swing", "school", "class", "youth")
            ),
        Category.HOLIDAY to (
            w(1.0f, "beach", "sand", "vacation", "swimming", "swimwear", "pool", "snorkeling", "scuba diving",
                "underwater", "reef", "surfing", "sailboat", "speedboat", "kayak", "canoe", "pier", "lighthouse",
                "backpacking", "camping", "safari", "skiing", "snowboarding", "sledding", "sled", "tubing", "rafting",
                "windsurfing", "wakeboarding", "waterskiing", "bathing", "shipwreck") +
                w(0.85f, "boat", "sunset", "airplane", "aircraft", "airliner", "aviation")
            ),
        Category.TRAVEL to (
            w(1.0f, "monument", "castle", "palace", "cathedral", "mosque", "temple", "museum", "statue", "tower",
                "skyline", "skyscraper", "ruins", "ferris wheel") +
                w(0.7f, "church", "bridge", "building", "road", "infrastructure", "train", "bus")
            ),
        Category.NATURE to (
            w(1.0f, "mountain", "forest", "waterfall", "canyon", "cliff", "desert", "dune", "volcano", "glacier",
                "iceberg", "aurora", "rainbow", "cave", "jungle", "lake", "river", "swamp", "prairie") +
                w(0.8f, "flower", "petal", "garden", "farm", "ranch", "park", "rock", "fog", "moon") +
                w(0.55f, "flora", "plant", "sky", "field", "branch", "twig", "soil", "star", "ice")
            ),
        Category.PETS to (
            w(1.0f, "dog", "cat", "pet", "horse", "cattle", "herd", "bear", "monkey", "penguin", "turtle",
                "zoo", "aquarium", "gerbil", "basset hound", "cairn terrier", "dalmatian", "shetland sheepdog",
                "shikoku", "sphynx", "ragdoll", "pixie-bob", "himalayan", "cavalier") +
                w(0.85f, "animal", "bird", "duck", "butterfly", "insect", "waterfowl")
            ),
        Category.FOOD to (
            w(1.0f, "food", "cuisine", "meal", "lunch", "supper", "pizza", "sushi", "bread", "fruit", "vegetable",
                "bento", "hot dog", "cheeseburger", "fast food", "cookie", "pie", "gelato", "couscous", "pho",
                "pasteles", "picnic", "eating") +
                w(0.8f, "coffee", "cappuccino", "juice", "wine", "cola", "alcohol", "steaming", "cup", "kitchen",
                    "cookware and bakeware") +
                w(0.6f, "tableware", "cutlery", "tablecloth", "placemat", "menu")
            ),
        Category.SPORT to (
            w(1.0f, "soccer", "running", "cycling", "gymnastics", "marathon", "rugby", "badminton", "archery",
                "curling", "polo", "softball", "skateboard", "skateboarder", "longboard", "rowing", "stadium") +
                w(0.8f, "sports", "competition", "race", "racing", "pitch", "track")
            ),
        Category.FAMILY to (
            w(0.9f, "selfie", "grandparent", "love", "laugh", "smile") +
                w(0.7f, "community", "team", "interaction", "crowd") +
                w(0.55f, "person", "human", "sitting", "standing", "dude")
            ),
    )

    /** Bunlar görünüyorsa kare filme uygun değildir. */
    private val JUNK = setOf(
        "screenshot", "receipt", "web page", "whiteboard", "blackboard", "newspaper", "presentation",
        "passport", "icon", "comics", "poster", "paper", "money",
    )
    private const val JUNK_MIN_CONF = 0.6f
    private const val MIN_SCORE = 0.5f

    /** Testler için: tabloda geçen tüm etiketler (küçük harf). */
    fun allMappedLabels(): Set<String> = TABLE.values.flatMap { it.keys }.toSet() + JUNK + Tags.labels()

    fun isJunk(labels: Map<String, Float>): Boolean =
        labels.any { (k, v) -> k.lowercase() in JUNK && v >= JUNK_MIN_CONF }

    /**
     * [labels]: etiket (küçük harf) → güven. [faces]: yüz sayısı, [faceArea]: en büyük yüzün kare oranı.
     * Ortam/etkinlik etiketi güçlüyse o kazanır; yalnızca insan varsa Aile; hiçbiri yoksa Günlük hayat.
     */
    fun categorize(labels: Map<String, Float>, faces: Int, faceArea: Float): Category {
        val scores = HashMap<Category, Float>()
        for ((raw, conf) in labels) {
            val label = raw.lowercase()
            for ((cat, table) in TABLE) {
                val weight = table[label] ?: continue
                val s = conf * weight
                if (s > (scores[cat] ?: 0f)) scores[cat] = s
            }
        }
        if (faces >= 1) {
            val prominent = faceArea >= 0.03f
            val base = if (prominent) 0.62f else 0.45f
            val s = base + 0.03f * minOf(faces, 5)
            if (s > (scores[Category.FAMILY] ?: 0f)) scores[Category.FAMILY] = s
        }
        val order = Category.values()
        var best: Category? = null
        var bestScore = 0f
        for (c in order) {
            val s = scores[c] ?: continue
            if (s > bestScore + 1e-4f) {
                best = c
                bestScore = s
            }
        }
        return if (best != null && bestScore >= MIN_SCORE) best else Category.DAILY
    }
}

/** Şablonlar için ayrıntılı konu bitleri (ML Kit etiketlerinden). */
object Tags {
    const val CAKE = 1
    const val PARTY = 2
    const val SNOW = 4
    const val BEACH = 8
    const val POOL = 16
    const val PET = 32
    const val NATURE = 64
    const val SCHOOL = 128
    const val BABY = 256
    const val FLOWER = 512
    const val FOOD = 1024
    const val PLAY = 2048
    const val NEW_YEAR = 4096
    const val WEDDING = 8192

    private val TABLE: Map<String, Int> = mapOf(
        "cake" to CAKE, "icing" to CAKE,
        "party" to PARTY, "balloon" to PARTY, "sparkler" to PARTY, "fireworks" to NEW_YEAR, "christmas" to NEW_YEAR,
        "santa claus" to NEW_YEAR,
        "sled" to SNOW, "sledding" to SNOW, "skiing" to SNOW, "snowboarding" to SNOW, "ice" to SNOW,
        "beach" to BEACH, "sand" to BEACH, "surfing" to BEACH, "surfboard" to BEACH,
        "pool" to POOL, "swimming" to POOL, "swimwear" to POOL,
        "dog" to PET, "cat" to PET, "pet" to PET, "horse" to PET, "bird" to PET,
        "mountain" to NATURE, "forest" to NATURE, "lake" to NATURE, "waterfall" to NATURE, "river" to NATURE,
        "school" to SCHOOL, "class" to SCHOOL, "graduation" to SCHOOL, "mortarboard" to SCHOOL,
        "baby" to BABY,
        "flower" to FLOWER, "petal" to FLOWER, "garden" to FLOWER,
        "food" to FOOD, "meal" to FOOD, "cuisine" to FOOD,
        "playground" to PLAY, "toy" to PLAY, "swing" to PLAY, "lego" to PLAY,
        "bride" to WEDDING, "groom" to WEDDING, "marriage" to WEDDING, "veil" to WEDDING,
    )

    fun labels(): Set<String> = TABLE.keys

    private val NAMES = linkedMapOf(
        WEDDING to "Düğün", CAKE to "Doğum günü", NEW_YEAR to "Yılbaşı", PARTY to "Kutlama", BEACH to "Deniz",
        POOL to "Havuz", SNOW to "Kar", SCHOOL to "Okul", BABY to "Bebeklik", PLAY to "Oyun", PET to "Can dostlarımız",
        NATURE to "Doğa", FLOWER to "Çiçekler", FOOD to "Sofra",
    )

    /**
     * Yapay zekâ sahne özeti: kümede en az [share] oranında görülen etiketlerden en fazla iki tanesi
     * ("Deniz · Doğum günü"). Etiket yoksa null.
     */
    fun describe(tags: List<Int>, share: Float = 0.2f, max: Int = 2): String? {
        if (tags.isEmpty()) return null
        val need = maxOf(2, (tags.size * share).toInt())
        val hits = NAMES.keys.map { bit -> bit to tags.count { it and bit != 0 } }
            .filter { it.second >= need }
            .sortedByDescending { it.second }
            .take(max)
        if (hits.isEmpty()) return null
        return hits.joinToString(" · ") { NAMES.getValue(it.first) }
    }

    fun of(labels: Map<String, Float>, minConf: Float = 0.6f): Int {
        var t = 0
        for ((k, v) in labels) if (v >= minConf) t = t or (TABLE[k.lowercase()] ?: 0)
        return t
    }
}
