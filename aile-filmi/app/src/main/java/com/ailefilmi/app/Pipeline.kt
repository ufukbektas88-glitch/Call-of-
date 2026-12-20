package com.ailefilmi.app

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

data class Stats(
    val found: Int,
    val unreadable: Int,
    val blurry: Int,
    val duplicates: Int,
    val junk: Int,
    val selectedPhotos: Int,
    val selectedVideos: Int,
    val byCategory: Map<Category, Int>,
    val eligible: Int,
)

data class Plan(val settings: Settings, val chapters: List<Chapter>, val stats: Stats, val totalMs: Long)

data class RenderResult(val video: Uri?, val cover: Uri?, val text: Uri?, val totalMs: Long, val skippedFrames: Int)

/** Arayüzün okuduğu paylaşımlı durum (servis ve etkinlik aynı süreçte çalışır). */
object JobState {
    enum class Phase { IDLE, SCANNING, READY, RENDERING, DONE, ERROR }

    @Volatile var phase = Phase.IDLE
    @Volatile var message = ""
    /** 0..100, bilinmiyorsa -1. */
    @Volatile var progress = -1
    @Volatile var plan: Plan? = null
    @Volatile var result: RenderResult? = null
    @Volatile var settings = Settings()
    @Volatile var pipeline: Pipeline? = null

    val working get() = phase == Phase.SCANNING || phase == Phase.RENDERING
}

private class Cancelled : Exception()
private class UserError(msg: String) : Exception(msg)

@UnstableApi
class Pipeline(context: Context) {
    private val ctx = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val analyzer = Analyzer(ctx)

    @Volatile private var cancelled = false
    private var pool: List<Clip>? = null
    private var poolKey: Triple<Boolean, Boolean, Boolean>? = null
    private var poolStats = intArrayOf(0, 0, 0, 0) // found, unreadable, blurry, duplicates
    private val deepMemo = ConcurrentHashMap<String, Clip>()
    private var transformer: Transformer? = null

    private fun check() {
        if (cancelled) throw Cancelled()
    }

    private fun status(msg: String, progress: Int = -1) {
        JobState.message = msg
        JobState.progress = progress
    }

    // ================================================================== tarama + plan

    fun scanAndPlan(s: Settings) {
        cancelled = false
        JobState.phase = JobState.Phase.SCANNING
        JobState.result = null
        Thread {
            try {
                val key = Triple(s.excludeScreenshots, s.includeMessaging, s.includeVideos)
                if (pool == null || key != poolKey) {
                    buildPool(s)
                    poolKey = key
                }
                plan(s)
                JobState.phase = JobState.Phase.READY
            } catch (e: Cancelled) {
                JobState.phase = if (JobState.plan != null) JobState.Phase.READY else JobState.Phase.IDLE
                status("İptal edildi.")
            } catch (e: UserError) {
                JobState.phase = JobState.Phase.ERROR
                status(e.message ?: "Hata")
            } catch (e: Exception) {
                JobState.phase = JobState.Phase.ERROR
                status("Beklenmeyen hata: ${e.javaClass.simpleName}: ${e.message}")
            }
        }.start()
    }

    /** Tüm galeriyi bir kez tarar; hızlı ölçümleri çıkarır, bulanık/kopyaları eler. */
    private fun buildPool(s: Settings) {
        status("Galeri taranıyor…")
        val assets = Library.scan(ctx, s) { cancelled }
        check()
        if (assets.isEmpty()) {
            throw UserError("Galeride uygun fotoğraf bulunamadı. Fotoğraflara erişim izni verdiğinden emin ol (Ekran görüntüleri ve mesajlaşma klasörleri varsayılan olarak dışarıda tutulur).")
        }
        val photos = assets.filter { !it.isVideo }
        val videos = assets.filter { it.isVideo }
        val done = AtomicInteger()
        val ex = Executors.newFixedThreadPool(3)
        val clips = ArrayList<Clip>(assets.size)
        var unreadable = 0
        try {
            val futures = photos.map { a ->
                ex.submit(Callable { if (cancelled) null else analyzer.cheap(a).also { done.incrementAndGet() } })
            }
            futures.forEachIndexed { i, f ->
                check()
                val c = f.get()
                if (c == null) unreadable++ else clips += c
                if (i % 20 == 0) status("Fotoğraflar inceleniyor: ${i + 1} / ${photos.size}", (i * 100L / photos.size).toInt())
            }
        } finally {
            ex.shutdownNow()
        }
        videos.forEach { clips += analyzer.video(it) }

        var blurry = 0
        val usable = clips.filter { c ->
            if (c.isVideo) return@filter true
            val bad = c.sharpness < Config.BLUR_MIN || (c.brightness < 22f || (c.brightness > 245f && c.contrast < 12f))
            if (bad) blurry++
            !bad
        }
        val (kept, dups) = Chapters.dedupe(Selector.chrono(usable))
        pool = Selector.assignEvents(kept)
        poolStats = intArrayOf(assets.size, unreadable, blurry, dups)
    }

    /** Havuzdan hedef sayıda en iyi kareyi seçer, bölümlere ve müziğe böler. Yeniden çağrılabilir (ML sonuçları önbellekte). */
    private fun plan(s: Settings) {
        check()
        val all = pool ?: throw UserError("Önce galeri taranmalı.")
        val photos = all.filter { !it.isVideo }.map { it.copy(score = Selector.quality(it)) }
        val videos = all.filter { it.isVideo }
        if (photos.isEmpty()) throw UserError("Seçilebilir fotoğraf kalmadı (hepsi bulanık, kopya ya da küçük).")

        val target0 = Selector.resolveTarget(s.targetCount, photos.size)
        val m = minOf(photos.size, maxOf(400, target0 * 3))
        val pre = Selector.pick(photos, m)

        val total = pre.size
        val done = AtomicInteger()
        val ex = Executors.newFixedThreadPool(2)
        val deepClips = ArrayList<Clip>(total)
        try {
            val futures = pre.map { c ->
                ex.submit(Callable {
                    if (cancelled) c else deepMemo.computeIfAbsent(c.uri) { analyzer.deep(c) }.copy(event = c.event, timeMs = c.timeMs)
                        .also { done.incrementAndGet() }
                })
            }
            futures.forEachIndexed { i, f ->
                check()
                deepClips += f.get()
                if (i % 5 == 0) status("Yüzler, gülümsemeler ve kategoriler inceleniyor: ${i + 1} / $total", (i * 100L / total).toInt())
            }
        } finally {
            ex.shutdownNow()
        }

        status("En iyi kareler seçiliyor…")
        val scored = deepClips.map { it.copy(score = Selector.quality(it)) }
        val junk = scored.count { it.junk }
        val eligible = scored.filter { !it.junk && it.category in s.enabledCategories }
        if (eligible.isEmpty()) throw UserError("Seçili kategorilerde uygun fotoğraf bulunamadı. Ayarlardan kategorileri genişlet.")
        val target = Selector.resolveTarget(s.targetCount, eligible.size)
        val chosenPhotos = Selector.pick(eligible, target)
        val chosenVideos = if (s.includeVideos) Selector.pickVideos(videos, chosenPhotos.size) else emptyList()
        val selected = Selector.markEventStarts(Selector.chrono(chosenPhotos + chosenVideos))
        val chapters = Selector.buildChapters(s.layout, selected)

        val photoMs = s.photoSec * 1000L
        val maxVideoMs = s.maxVideoSec * 1000L
        val totalMs = Config.INTRO_MS + Config.OUTRO_MS + chapters.sumOf { Selector.chapterMs(it, photoMs, maxVideoMs) }
        val stats = Stats(
            found = poolStats[0], unreadable = poolStats[1], blurry = poolStats[2], duplicates = poolStats[3],
            junk = junk, selectedPhotos = chosenPhotos.size, selectedVideos = chosenVideos.size,
            byCategory = chosenPhotos.groupingBy { it.category }.eachCount(), eligible = eligible.size,
        )
        JobState.plan = Plan(s, chapters, stats, totalMs)
        status("Plan hazır.")
    }

    // ================================================================== film

    fun render() {
        cancelled = false
        JobState.phase = JobState.Phase.RENDERING
        JobState.result = null
        Thread {
            try {
                renderFrames()
            } catch (e: Cancelled) {
                cleanup()
                JobState.phase = JobState.Phase.READY
                status("İptal edildi.")
            } catch (e: UserError) {
                cleanup()
                JobState.phase = JobState.Phase.ERROR
                status(e.message ?: "Hata")
            } catch (e: Throwable) {
                cleanup()
                JobState.phase = JobState.Phase.ERROR
                status("Film hazırlanamadı: ${e.javaClass.simpleName}: ${e.message}")
            }
        }.start()
    }

    private var coverBitmapPath: File? = null

    private fun renderFrames() {
        val plan = JobState.plan ?: throw UserError("Önce plan hazırlanmalı.")
        val s = plan.settings
        val h = s.height
        val w = h * 16 / 9
        val dir = File(ctx.cacheDir, "frames").also { it.deleteRecursively(); it.mkdirs() }
        val r = Renderer(ctx, w, h, dir)

        // 1) fotoğraf kareleri
        val photos = plan.chapters.flatMap { it.clips }.filter { !it.isVideo }
        val frames = HashMap<String, File>()
        var skipped = 0
        photos.forEachIndexed { i, c ->
            check()
            status("Kareler işleniyor: ${i + 1} / ${photos.size}", (i * 60L / photos.size).toInt())
            val caption = if (c.eventStart && c.timeMs >= 0) Chapters.dateLabel(c.timeMs) else null
            val f = try {
                r.photo(c, i, caption)
            } catch (e: Throwable) {
                null
            }
            if (f != null) frames[c.uri] = f else skipped++
        }
        // Kare üretilemeyen kareleri bölümlerden çıkar; süre ve müzik hesapları gerçeğe uysun.
        val chapters = plan.chapters
            .map { ch -> ch.copy(clips = ch.clips.filter { it.isVideo || frames.containsKey(it.uri) }) }
            .filter { it.clips.isNotEmpty() }
        if (chapters.isEmpty()) throw UserError("Hiçbir fotoğraf işlenemedi.")

        // 2) kartlar
        check()
        status("Bölüm kartları hazırlanıyor…", 62)
        fun best(ch: Chapter) = ch.clips.filter { !it.isVideo }.maxByOrNull { it.score }
        val allPhotos = chapters.flatMap { it.clips }.filter { !it.isVideo }
        val range = allPhotos.filter { it.timeMs >= 0 }.let {
            if (it.isEmpty()) "" else Chapters.title(it.minOf { c -> c.timeMs }, it.maxOf { c -> c.timeMs })
        }
        val intro = r.coverCard("intro", s.title, range, allPhotos.maxByOrNull { it.score })
        val cards = chapters.mapIndexed { i, ch ->
            r.chapterCard("b$i", ch.title, "${ch.clips.size} anı", best(ch))
        }
        val outro = r.plainCard("outro", "Devam edecek…", s.title)
        // Kapak resmi (YouTube için 1280×720)
        val coverBmp = Renderer(ctx, 1280, 720, dir).cover(s.title, range, allPhotos.maxByOrNull { it.score })
        val coverFile = File(dir, "kapak.jpg")
        coverFile.outputStream().use { coverBmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, it) }
        coverBmp.recycle()
        coverBitmapPath = coverFile

        // 3) müzik
        check()
        status("Müzik hazırlanıyor…", 66)
        val photoMs = s.photoSec * 1000L
        val maxVideoMs = s.maxVideoSec * 1000L
        var segs = emptyList<Selector.Seg>()
        val files = HashMap<Mood, File>()
        if (s.music == MusicMode.AUTO) {
            val trackMs = HashMap<Mood, Long>()
            for (m in Mood.values()) {
                val f = File(ctx.cacheDir, "music_${m.file}")
                if (!f.exists() || f.length() == 0L) {
                    ctx.assets.open("music/${m.file}").use { i -> f.outputStream().use { o -> i.copyTo(o) } }
                }
                files[m] = f
                trackMs[m] = durationMs(f)
            }
            val runs = chapters.mapIndexed { i, ch ->
                var ms = Selector.chapterMs(ch, photoMs, maxVideoMs)
                if (i == 0) ms += Config.INTRO_MS
                if (i == chapters.size - 1) ms += Config.OUTRO_MS
                Selector.Run(ch.mood, ms, ch.clips.any { it.isVideo })
            }
            segs = Selector.planMusic(runs, trackMs)
        }

        val spec = FilmSpec(s, chapters, frames, intro, cards, outro)
        val film = FilmBuilder(w, h).build(spec, segs, files, if (s.ownMusicUri.isNotEmpty()) Uri.parse(s.ownMusicUri) else null)
        skippedFrames = skipped
        main.post { startTransformer(film, s, chapters, plan.stats) }
    }

    @Volatile private var skippedFrames = 0

    private fun durationMs(f: File): Long {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(f.absolutePath)
            return r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
        } finally {
            r.release()
        }
    }

    private fun startTransformer(film: Film, s: Settings, chapters: List<Chapter>, stats: Stats) {
        if (cancelled) {
            cleanup()
            JobState.phase = JobState.Phase.READY
            status("İptal edildi.")
            return
        }
        val out = File(ctx.cacheDir, "film.mp4").also { it.delete() }
        val uhd = s.height >= 2160
        val encoder = DefaultEncoderFactory.Builder(ctx)
            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(if (uhd) 45_000_000 else 16_000_000).build())
            .setEnableFallback(true)
            .build()
        val t = Transformer.Builder(ctx)
            .setVideoMimeType(if (uhd) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setEncoderFactory(encoder)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    transformer = null
                    Thread { finish(out, s, chapters, film, stats) }.start()
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    transformer = null
                    cleanup()
                    JobState.phase = JobState.Phase.ERROR
                    status("Dışa aktarma hatası: ${exportException.errorCodeName} — ${exportException.message}")
                }
            })
            .build()
        transformer = t
        status("Film oluşturuluyor…", 0)
        t.start(film.composition, out.absolutePath)
        val holder = ProgressHolder()
        val tick = object : Runnable {
            override fun run() {
                if (JobState.phase != JobState.Phase.RENDERING || transformer !== t) return
                if (t.getProgress(holder) != Transformer.PROGRESS_STATE_NOT_STARTED) {
                    JobState.progress = 70 + holder.progress * 28 / 100
                    JobState.message = "Film kodlanıyor… %${holder.progress}"
                }
                main.postDelayed(this, 700)
            }
        }
        main.postDelayed(tick, 700)
    }

    private fun finish(out: File, s: Settings, chapters: List<Chapter>, film: Film, stats: Stats) {
        try {
            status("Galeriye kaydediliyor…", 99)
            val stamp = System.currentTimeMillis()
            val video = Store.save(ctx, Store.movies(), "aile-filmi-$stamp.mp4", "video/mp4", "Movies/AileFilmi") { os ->
                out.inputStream().use { it.copyTo(os) }
            }
            val cover = coverBitmapPath?.takeIf { it.exists() }?.let { f ->
                Store.save(ctx, Store.pictures(), "aile-filmi-kapak-$stamp.jpg", "image/jpeg", "Pictures/AileFilmi") { os ->
                    f.inputStream().use { it.copyTo(os) }
                }
            }
            val text = Store.save(ctx, Store.downloads(), "aile-filmi-youtube-$stamp.txt", "text/plain", "Download/AileFilmi") {
                it.write(youtubeText(s, film, chapters, stats).toByteArray())
            }
            cleanup()
            JobState.result = RenderResult(video, cover, text, film.totalMs, skippedFrames)
            JobState.phase = JobState.Phase.DONE
            status("Hazır!", 100)
        } catch (e: Throwable) {
            cleanup()
            JobState.phase = JobState.Phase.ERROR
            status("Kaydedilemedi: ${e.message}")
        }
    }

    private fun cleanup() {
        File(ctx.cacheDir, "frames").deleteRecursively()
        File(ctx.cacheDir, "film.mp4").delete()
    }

    fun cancel() {
        cancelled = true
        main.post {
            transformer?.cancel()
            transformer = null
        }
    }

    private fun youtubeText(s: Settings, film: Film, chapters: List<Chapter>, stats: Stats): String {
        val years = chapters.flatMap { it.clips }.filter { it.timeMs >= 0 }
        val range = if (years.isEmpty()) "" else " (${Chapters.title(years.minOf { it.timeMs }, years.maxOf { it.timeMs })})"
        val sb = StringBuilder()
        sb.append("BAŞLIK\n").append(s.title).append(" | Aile Filmi").append(range).append("\n\n")
        sb.append("AÇIKLAMA\nYıllar içinde biriken anılarımız tek bir filmde: ")
        sb.append("${stats.selectedPhotos} fotoğraf ve ${stats.selectedVideos} video, ${Chapters.timestamp(film.totalMs)} süresince.\n\n")
        sb.append("BÖLÜMLER\n")
        film.marks.forEach { sb.append(Chapters.timestamp(it.startMs)).append(' ').append(it.title).append('\n') }
        sb.append("\nMüzik: bu uygulamada üretilmiş özgün besteler (telif hakkı sorunu yoktur).\n")
        sb.append("\nNot: YouTube bölümleri için ilk satırın 0:00 ile başlaması ve her bölümün en az 10 saniye olması gerekir.\n")
        return sb.toString()
    }
}
