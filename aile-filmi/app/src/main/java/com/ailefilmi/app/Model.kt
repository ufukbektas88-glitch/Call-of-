package com.ailefilmi.app

/** Müzik ruh hâli; her biri assets/music/<dosya> altındaki özgün bir parçadır. */
enum class Mood(val file: String, val tr: String) {
    NESELI("neseli.m4a", "Neşeli"),
    DUYGUSAL("duygusal.m4a", "Duygusal"),
    HUZURLU("huzurlu.m4a", "Huzurlu"),
    NOSTALJIK("nostaljik.m4a", "Nostaljik"),
}

/** Fotoğraf kategorileri. Sıra, "kategoriye göre" düzende bölümlerin anlatım sırasıdır. */
enum class Category(val tr: String, val mood: Mood) {
    CELEBRATION("Kutlamalar ve özel günler", Mood.NESELI),
    FAMILY("Aile ve sevdiklerimiz", Mood.DUYGUSAL),
    KIDS("Çocuklar ve bebekler", Mood.NESELI),
    HOLIDAY("Tatil ve deniz", Mood.HUZURLU),
    TRAVEL("Geziler ve şehirler", Mood.HUZURLU),
    NATURE("Doğa", Mood.HUZURLU),
    PETS("Hayvanlar", Mood.NESELI),
    FOOD("Sofralar ve lezzetler", Mood.NESELI),
    SPORT("Spor ve hareket", Mood.NESELI),
    DAILY("Günlük hayattan anlar", Mood.DUYGUSAL),
}

/** Seçilen ya da aday bir fotoğraf/video ve çözümlemesinden çıkan değerler. */
data class Clip(
    val uri: String,
    val isVideo: Boolean,
    /** Çekim zamanı (ms); bilinmiyorsa -1. */
    val timeMs: Long,
    val durationMs: Long = 0,
    val width: Int = 0,
    val height: Int = 0,
    val sharpness: Double = Double.MAX_VALUE,
    val hash: Long = 0L,
    val brightness: Float = 118f,
    val contrast: Float = 50f,
    val faces: Int = 0,
    val smile: Float = 0f,
    val eyesOpen: Float = 0f,
    /** En büyük yüzün kareye oranı (0..1) ve merkezi (0..1). */
    val faceArea: Float = 0f,
    val faceX: Float = 0.5f,
    val faceY: Float = 0.4f,
    val category: Category = Category.DAILY,
    val junk: Boolean = false,
    val score: Double = 0.0,
    val event: Int = 0,
    /** Bu kare kendi olayının ilk karesi mi (tarih yazısı için). */
    val eventStart: Boolean = false,
)

data class Chapter(val title: String, val clips: List<Clip>, val mood: Mood = Mood.DUYGUSAL)

enum class Layout { TIME, CATEGORY }
enum class MusicMode { AUTO, OWN, NONE }

/** Kullanıcının değiştirebildiği ayarlar. [targetCount] 0 = otomatik, -1 = uygun olanların hepsi. */
data class Settings(
    val title: String = "Ailemizin Hikâyesi",
    val targetCount: Int = 0,
    val layout: Layout = Layout.TIME,
    val music: MusicMode = MusicMode.AUTO,
    val ownMusicUri: String = "",
    val height: Int = 1080,
    val photoSec: Int = 4,
    val includeVideos: Boolean = true,
    val maxVideoSec: Int = 10,
    val excludeScreenshots: Boolean = true,
    val includeMessaging: Boolean = false,
    val enabledCategories: Set<Category> = Category.values().toSet(),
)

object Config {
    const val TITLE_MS = 3_000L
    const val INTRO_MS = 4_000L
    const val OUTRO_MS = 4_000L
    const val FADE_MS = 400L

    /** Küçültülmüş görüntünün Laplace varyansı bunun altındaysa bulanık sayılır. */
    const val BLUR_MIN = 15.0

    /** İki karenin ortalama-hash farkı bu değer ya da altındaysa kopya sayılır. */
    const val DUP_MAX_HAMMING = 5

    /** Kopya ararken zaman sırasında kaç önceki kareye bakılır. */
    const val DUP_WINDOW = 6

    const val CHAPTER_GAP_MS = 14L * 24 * 3600 * 1000
    const val CHAPTER_MIN_CLIPS = 8

    /** Otomatik hedef: uygun fotoğrafların %25'i, en az 100, en çok 300. */
    const val AUTO_MIN = 100
    const val AUTO_MAX = 300
    const val AUTO_RATIO = 0.25

    /** Aynı olaydan seçilen her ek fotoğrafın değeri bu oranda düşer. */
    const val EVENT_DECAY = 0.35
    const val EVENT_GAP_MS = 4L * 3600 * 1000

    /** Kategori modunda bundan az kareli bölümler "Günlük hayattan anlar"a katılır. */
    const val CATEGORY_MIN_CLIPS = 6

    /** Nostaljik müzik: en yeni kareden bu kadar yıl eski bölümler. */
    const val NOSTALGIA_YEARS = 6

    /** Videolar toplam karelerin en çok bu oranı kadar olur (en az 5). */
    const val VIDEO_MAX_RATIO = 0.15
}
