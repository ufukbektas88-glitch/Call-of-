package com.ailefilmi.app

/** Müzik ruh hâli; her biri assets/music/<dosya> altındaki özgün bir parçadır. */
enum class Mood(val file: String, val tr: String, val bpm: Int) {
    NESELI("neseli.m4a", "Neşeli", 108),
    DUYGUSAL("duygusal.m4a", "Duygusal", 68),
    HUZURLU("huzurlu.m4a", "Huzurlu", 84),
    NOSTALJIK("nostaljik.m4a", "Nostaljik", 76),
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

/**
 * Bir yüz. Kutu görüntüye göre 0..1; [px] imzanın çıkarıldığı görüntüde yüz genişliği (piksel, kalite
 * ölçüsü). [emb] 128 boyutlu imza; yüz çok küçük ya da hizalanamadıysa null. [person] kişi gruplamasından
 * sonra atanır (-1 = tanınmayan/yabancı).
 */
class Face(
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    val smile: Float,
    val eyes: Float,
    val px: Float,
    val emb: FloatArray?,
) {
    @Volatile var person: Int = -1
    val area get() = w * h
}

/** Videodan alınmış bir örnek kare: zamanı, yüzleri ve netliği. */
class VideoSample(val tUs: Long, val faces: List<Face>, val sharp: Float)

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
    /** Tüm yüzler (kimlik imzalarıyla). */
    val faceList: List<Face> = emptyList(),
    /** [Tags] bit maskesi (pasta, kar, deniz…). */
    val tags: Int = 0,
    /** Videolar: örnek kareler. */
    val samples: List<VideoSample> = emptyList(),
    /** Karede (videoda: herhangi bir örnekte) görünen kişiler. */
    val persons: Set<Int> = emptySet(),
    /** Videolar: kolajda kullanılacak başlangıç (µs, -1 = otomatik) ve en uzun süre (µs, 0 = ayar). */
    val startUs: Long = -1,
    val maxUs: Long = 0,
)

/** [yearCard]: bölüm kartında büyük yıl rakamı gösterilir ("Yıllara göre" düzen). */
data class Chapter(
    val title: String,
    val clips: List<Clip>,
    val mood: Mood = Mood.DUYGUSAL,
    val yearCard: Boolean = false,
    /** Kart alt yazısı (null = otomatik: kare sayısı ve yıllar). */
    val subtitle: String? = null,
)

/** TIME: dönemlere göre, YEARS: her yıl bir bölüm, CATEGORY: konulara göre, MIXED: yıllar harmanlanır. */
enum class Layout { TIME, YEARS, CATEGORY, MIXED }

/** Geçiş üslubu. */
enum class TransitionStyle(val tr: String) {
    ELEGANT("Zarif"),
    DYNAMIC("Dinamik"),
    CLASSIC("Klasik"),
}
enum class MusicMode { AUTO, OWN, NONE }

/** Kullanıcının değiştirebildiği ayarlar. [targetCount] 0 = otomatik, -1 = uygun olanların hepsi. */
/** Renk görünümleri; sıra Shaders'taki uGrade ile aynı. */
enum class Look(val tr: String, val desc: String) {
    NATURAL("Doğal", "Renkler olduğu gibi"),
    CINEMATIC("Sinematik", "Sıcak tonlar, vinyet, ince gren"),
    VIVID("Canlı", "Doygun, parlak renkler"),
    VINTAGE("Nostaljik", "Solgun, sıcak, eski film"),
    MONO("Siyah-beyaz", "Zamansız klasik"),
    WARM("Sıcak yaz", "Altın saat ışığı"),
    COOL("Serin", "Mavi, ferah tonlar"),
    PASTEL("Pastel", "Açık, yumuşak, rüya gibi"),
    DRAMA("Dramatik", "Güçlü kontrast, koyu kenarlar"),
    FILM("Film", "Analog film rengi ve greni"),
}

/**
 * Yazı stili: başlık yazı tipi, vurgu rengi (çizgiler, alt yazılar), büyük harf.
 * [family] Android sistem yazı tipi adı.
 */
enum class TitleStyle(val tr: String, val family: String, val style: Int, val accent: Int, val upper: Boolean, val spacing: Float) {
    CLASSIC("Klasik", "serif", android.graphics.Typeface.BOLD, 0xFFD6B878.toInt(), false, 0.02f),
    MODERN("Modern", "sans-serif-medium", android.graphics.Typeface.BOLD, 0xFFFFFFFF.toInt(), true, 0.06f),
    ELEGANT("Zarif", "serif", android.graphics.Typeface.ITALIC, 0xFFE8B4A6.toInt(), false, 0.01f),
    PLAYFUL("Neşeli", "casual", android.graphics.Typeface.BOLD, 0xFFFFC94D.toInt(), false, 0.0f),
    MINIMAL("Minimal", "sans-serif-light", android.graphics.Typeface.NORMAL, 0xFFBFD8E8.toInt(), true, 0.22f),
    CINEMA("Sinema", "sans-serif-condensed", android.graphics.Typeface.BOLD, 0xFFE0C080.toInt(), true, 0.12f),
}

/** Çıktı biçimi: [w]:[h] oranı. */
enum class VideoFormat(val tr: String, val desc: String, val w: Int, val h: Int) {
    LANDSCAPE("YouTube · TV", "16:9 yatay", 16, 9),
    PORTRAIT("Reels · Shorts · TikTok", "9:16 dikey", 9, 16),
    SQUARE("Instagram gönderi", "1:1 kare", 1, 1),
    ;

    /** Kısa kenarı [short] olan çift sayılı boyutlar (kodlayıcılar çift ister). */
    fun size(short: Int): Pair<Int, Int> {
        fun even(v: Int) = v and 1.inv()
        return when (this) {
            LANDSCAPE -> even(short * 16 / 9) to short
            PORTRAIT -> short to even(short * 16 / 9)
            SQUARE -> short to short
        }
    }
}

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
    /** WhatsApp/Telegram vb. klasörleri (eski aile fotoğrafları çoğunlukla buradadır). */
    val includeMessaging: Boolean = true,
    val enabledCategories: Set<Category> = Category.values().toSet(),
    /** Filme alınmayacak yıllar (tarihi bilinmeyenler her zaman dahildir). */
    val excludedYears: Set<Int> = emptySet(),
    val transitions: TransitionStyle = TransitionStyle.ELEGANT,
    /** Renk görünümü (filtre). */
    val look: Look = Look.CINEMATIC,
    /** Başlık ve yazı stili. */
    val titleStyle: TitleStyle = TitleStyle.CLASSIC,
    /** Film süresi hedefi (dakika); 0 = otomatik. Fotoğraf sayısından önceliklidir. */
    val minutes: Int = 0,
    /** Video biçimi: YouTube 16:9, Reels/Shorts 9:16, Instagram 1:1. */
    val format: VideoFormat = VideoFormat.LANDSCAPE,
    /** 2.39:1 sinema bantları. */
    val letterbox: Boolean = false,
    /** Seçilen film şablonu ([Templates]). */
    val template: String = "aile_donem",
    /** Ailenin olduğu olaylardan kişisiz "ortam" kareleri (pasta, manzara) az sayıda katılsın. */
    val contextShots: Boolean = true,
) {
    /** Yalnızca seçimi/planı etkileyen alanlar (görünüm ayarları değişince plan yenilenmez). */
    fun selection(): Settings = Settings().copy(
        targetCount = targetCount, layout = layout, includeVideos = includeVideos,
        excludeScreenshots = excludeScreenshots, includeMessaging = includeMessaging,
        enabledCategories = enabledCategories, excludedYears = excludedYears,
        template = template, contextShots = contextShots, minutes = minutes,
        photoSec = if (minutes > 0) photoSec else Settings().photoSec,
    )
}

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

    /** Bundan az kareli bölümler komşusuna katılır ("1 anı" gibi bölümler olmasın). */
    const val CHAPTER_MERGE_BELOW = 5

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
