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
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min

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
    /** Havuzdaki fotoğrafların yıllara dağılımı (yıl seçimi için; dışarıda bırakılanlar dahil). */
    val yearCounts: Map<Int, Int> = emptyMap(),
    /** Kısa olduğu için filme giremeyen video sayısı. */
    val droppedVideos: Int = 0,
    /** Seçili kişilerin olmadığı ya da yabancıların çoğunlukta olduğu için elenen kare sayısı. */
    val strangers: Int = 0,
    /** Bulunan yüz ve kişi sayıları. */
    val faces: Int = 0,
    val people: Int = 0,
    /** Yıl tanısı: taranan fotoğraflar / seçili kişilerin olduğu kareler / filme girenler. */
    val scannedYears: Map<Int, Int> = emptyMap(),
    val familyYears: Map<Int, Int> = emptyMap(),
    val chosenYears: Map<Int, Int> = emptyMap(),
)

data class Plan(val settings: Settings, val chapters: List<Chapter>, val stats: Stats, val totalMs: Long, val production: Production? = null)

data class RenderResult(
    val video: Uri?,
    val cover: Uri?,
    val text: Uri?,
    val totalMs: Long,
    val skippedFrames: Int,
    /** Kullanılan kodlayıcı (ya da "basit mod"). */
    val encoder: String = "",
)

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
    /** Son hatanın raporu (Download/AileFilmi). */
    @Volatile var report: Uri? = null
    /** Arşivde tanınan kişiler (ekranda seçim için) ve yüz küçük resimleri. */
    @Volatile var people: List<People.Person> = emptyList()
    @Volatile var faceThumbs: Map<Int, java.io.File> = emptyMap()
    /** Kullanılabilir film şablonları. */
    @Volatile var templates: List<FilmTemplate> = emptyList()
    /** Yüz tanıma çalışamıyorsa nedeni. */
    @Volatile var faceNote: String? = null
    /** Bir sonraki taramada arşiv baştan okunsun (eklenen dosya vb.). */
    @Volatile var forceRescan = false
    /** Yüz/etiket çözümlemesi sürüyor; kullanıcı "eldekilerle devam" diyebilir. */
    @Volatile var analysing = false
    @Volatile var stopAnalysis = false
    /** "Sihirli film": plan hazır olunca filmi kendiliğinden oluştur. */
    @Volatile var autoRender = false
    /** Son planın arşiv raporu. */
    @Volatile var diagnosis: Diagnosis? = null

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
    private var poolKey: List<Any>? = null
    private var poolStats = intArrayOf(0, 0, 0, 0) // found, unreadable, blurry, duplicates
    private val cache = AnalysisCache(File(ctx.filesDir, "cozumleme.bin"))
    private var cacheLoaded = false
    private var clusters: List<People.Cluster> = emptyList()
    private val clusterOf = java.util.IdentityHashMap<Face, Int>()
    private var assign: Map<Int, Int> = emptyMap()
    /** Mesajlaşma klasörlerinden gelenler (ortam karesi olarak kullanılmaz: "caps", ekran resmi riski). */
    private val socialUris = HashSet<String>()
    /** Çözümlenen tüm fotoğrafların yıllara dağılımı (bulanık/kopya dahil; tanı için). */
    private var scannedYears: Map<Int, Int> = emptyMap()
    /** Taramanın yıl yıl raporu; plan aşaması bunun kopyasına eklenir. */
    private var scanDiag: Diagnosis? = null

    private var usableCache: Pair<List<Clip>, Set<Clip>>? = null
    private fun usableSet(usable: List<Clip>): Set<Clip> {
        usableCache?.let { if (it.first === usable) return it.second }
        val set = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Clip, Boolean>()).apply { addAll(usable) }
        usableCache = usable to set
        return set
    }

    /** Dizinleri yıllara göre sırayla dağıtır (her yıldan birer). */
    private fun interleaveByYear(idx: List<Int>, timeOf: (Int) -> Long): List<Int> {
        val cal = java.util.Calendar.getInstance()
        val groups = idx.groupBy { i -> timeOf(i).let { t -> if (t < 0) -1 else cal.apply { timeInMillis = t }.get(java.util.Calendar.YEAR) } }
            .toSortedMap().values.map { it.toMutableList() }
        val out = ArrayList<Int>(idx.size)
        var k = 0
        while (out.size < idx.size) {
            for (g in groups) if (k < g.size) out += g[k]
            k++
        }
        return out
    }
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
                val picked = Picked.uris(ctx).size
                val key = listOf(s.excludeScreenshots, s.includeMessaging, s.includeVideos, picked)
                if (pool == null || key != poolKey || JobState.forceRescan) {
                    JobState.forceRescan = false
                    buildPool(s)
                    poolKey = key
                }
                resolvePeople()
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

    /**
     * Tüm arşivi (galeri + seçiciyle eklenenler) çözümler: netlik, kopya, etiketler, yüzler ve yüz
     * imzaları. Sonuçlar kalıcı önbellektedir; yalnızca yeni dosyalar işlenir. Sonra kişiler gruplanır.
     */
    private fun buildPool(s: Settings) {
        status("Galeri taranıyor…")
        if (!cacheLoaded) {
            cache.load()
            cacheLoaded = true
        }
        val diag = Diagnosis()
        val picked = Picked.assets(ctx).filter { s.includeVideos || !it.isVideo }
        val assets = Library.scan(ctx, s, { cancelled }, diag) + picked
        for (a in picked) if (!a.isVideo) {
            val t = Dates.resolve(a.takenMs, a.modifiedMs, a.name)
            diag.add(t, Diagnosis.Stage.FOUND)
            diag.folder(a.bucket, t, false)
        }
        check()
        if (assets.isEmpty()) {
            throw UserError("Galeride uygun fotoğraf bulunamadı. Fotoğraflara erişim izni verdiğinden emin ol (Ekran görüntüleri ve mesajlaşma klasörleri varsayılan olarak dışarıda tutulur).")
        }
        if (analyzer.faceNet == null) JobState.faceNote = "Yüz tanıma bu cihazda başlatılamadı (${FaceNet.loadError}). Kişi seçimi olmadan devam edilir."
        else JobState.faceNote = null

        // yüz tanımasız çözümlenenler, model çalışınca yeniden çözümlensin
        val suffix = if (analyzer.faceNet == null) "|yuzsuz" else ""
        val keys = assets.map { cache.key(it.uri.toString(), it.modifiedMs) + suffix }
        // Yıllar arasında sırayla (2016, 2017, … 2025, 2016, …): tarama yarıda kalsa da her yıldan kare olsun
        val todo = interleaveByYear(assets.indices.filter { cache[keys[it]] == null }) { i ->
            val a = assets[i]
            Dates.resolve(a.takenMs, a.modifiedMs, a.name)
        }
        JobState.analysing = true
        JobState.stopAnalysis = false
        val done = AtomicInteger()
        val started = System.currentTimeMillis()
        val ex = Executors.newFixedThreadPool(3)
        try {
            val futures = todo.map { i ->
                ex.submit(Callable {
                    if (cancelled) return@Callable null
                    val a = assets[i]
                    val c = try {
                        if (a.isVideo) analyzer.video(a) else analyzer.photo(a)
                    } catch (e: Throwable) {
                        null
                    }
                    if (c != null) cache.put(keys[i], c)
                    done.incrementAndGet()
                    c
                })
            }
            for ((k, f) in futures.withIndex()) {
                check()
                if (JobState.stopAnalysis) break
                f.get()
                if (k % 10 == 0) {
                    val n = done.get()
                    val el = System.currentTimeMillis() - started
                    val eta = if (n > 20) (el.toDouble() / n * (todo.size - n) / 60000).toInt() else -1
                    val etaText = when {
                        eta >= 90 -> " · ~${eta / 60} sa ${eta % 60} dk kaldı"
                        eta > 0 -> " · ~$eta dk kaldı"
                        else -> ""
                    }
                    status(
                        "Yapay zekâ arşivi çözümlüyor (yüzler, gülümseme, netlik, konu): $n / ${todo.size}$etaText" +
                            "\nYıllar sırayla işleniyor; istediğin an \"Eldekilerle devam\" diyebilirsin. Kalanlar sonraki taramada sürer.",
                        (n * 90L / todo.size.coerceAtLeast(1)).toInt(),
                    )
                    cache.saveIfDirty()
                }
            }
        } finally {
            ex.shutdownNow()
            JobState.analysing = false
            try {
                cache.save()
            } catch (_: Exception) {
            }
        }
        val stoppedEarly = JobState.stopAnalysis
        JobState.stopAnalysis = false
        if (stoppedEarly) JobState.forceRescan = true // bir sonraki taramada kalanlardan sürsün
        cache.retain(keys.toSet())
        try {
            cache.save()
        } catch (_: Exception) {
        }

        val clips = ArrayList<Clip>(assets.size)
        socialUris.clear()
        var unreadable = 0
        var pendingCount = 0
        for (i in assets.indices) {
            val c = cache[keys[i]]
            val a = assets[i]
            if (c == null) {
                if (stoppedEarly) pendingCount++ else unreadable++
                if (!a.isVideo) diag.add(Dates.resolve(a.takenMs, a.modifiedMs, a.name), Diagnosis.Stage.UNREADABLE)
                continue
            }
            // eski önbellek kayıtlarında da dosya adındaki tarih düzeltmesi geçerli olsun
            val t = Dates.resolve(c.timeMs, a.modifiedMs, a.name)
            clips += c.copy(
                timeMs = t,
                durationMs = if (c.isVideo && c.durationMs <= 0) a.durationMs else c.durationMs,
            )
            if (a.social) socialUris += c.uri
        }
        scannedYears = clips.filter { !it.isVideo && it.timeMs >= 0 }.groupingBy { yearOf(it.timeMs) }.eachCount().toSortedMap()
        var blurry = 0
        val usable = clips.filter { c ->
            if (c.isVideo) return@filter true
            val bad = c.sharpness < Config.BLUR_MIN || (c.brightness < 22f || (c.brightness > 245f && c.contrast < 12f))
            if (bad) blurry++
            !bad
        }
        for (c in clips) if (!c.isVideo && c !in usableSet(usable)) diag.add(c.timeMs, Diagnosis.Stage.BLURRY)
        val (kept, dups) = Chapters.dedupe(Selector.chrono(usable))
        val keptUris = kept.mapTo(HashSet()) { it.uri }
        for (c in usable) if (!c.isVideo && c.uri !in keptUris) diag.add(c.timeMs, Diagnosis.Stage.DUPLICATE)
        diag.analysed = clips.size
        diag.pending = pendingCount
        scanDiag = diag
        val events = Selector.assignEvents(kept)
        pool = events
        poolStats = intArrayOf(assets.size, unreadable, blurry, dups)

        // kişiler
        status("Kişiler gruplanıyor…", 92)
        val refs = ArrayList<People.FaceRef>()
        events.forEachIndexed { idx, c ->
            if (c.isVideo) c.samples.forEach { smp -> smp.faces.forEach { refs += People.FaceRef(it, idx, c.timeMs, c.event, smp.tUs) } }
            else c.faceList.forEach { refs += People.FaceRef(it, idx, c.timeMs, c.event) }
        }
        clusters = People.cluster(refs)
        clusterOf.clear()
        for (cl in clusters) for (r in cl.faces) clusterOf[r.face] = cl.index
        status("Yüz resimleri hazırlanıyor…", 96)
        JobState.faceThumbs = emptyMap()
        thumbsByCluster = clusters.take(80).mapNotNull { cl -> faceThumb(cl.best, events)?.let { cl.index to it } }.toMap()
    }

    private var thumbsByCluster: Map<Int, File> = emptyMap()

    /** Kayıtlı kişilerle eşleştirir ve ekrandaki kişi listesini günceller. */
    private fun resolvePeople() {
        val known = PeopleStore.load(ctx)
        val events = pool?.map { it.event }?.toSet()?.size ?: 0
        val (people, a) = People.resolve(clusters, known, events)
        assign = a
        JobState.people = people
        JobState.faceThumbs = people.mapNotNull { p -> p.clusters.maxByOrNull { it.count }?.let { thumbsByCluster[it.index] }?.let { p.id to it } }.toMap()
        // İlk açılışta otomatik tahmin edilen aile kaydedilsin (sonraki taramalarda aynı kişiler seçili kalsın)
        if (known.isEmpty() && people.any { it.selected }) {
            var list = known
            for (p in people.filter { it.selected }) list = People.update(list, p)
            PeopleStore.save(ctx, list)
            val (again, a2) = People.resolve(clusters, list, events)
            assign = a2
            JobState.people = again
            JobState.faceThumbs = again.mapNotNull { p -> p.clusters.maxByOrNull { it.count }?.let { thumbsByCluster[it.index] }?.let { p.id to it } }.toMap()
        }
    }

    /** Yüzün kare küçük resmi (files/yuzler). */
    private fun faceThumb(r: People.FaceRef, events: List<Clip>): File? {
        val c = events.getOrNull(r.clip) ?: return null
        val dir = File(ctx.filesDir, "yuzler").also { it.mkdirs() }
        val f = r.face
        val name = "y" + Integer.toHexString((c.uri + r.tUs + f.x + f.y).hashCode()) + ".jpg"
        val out = File(dir, name)
        if (out.exists()) return out
        val bmp = try {
            if (c.isVideo) {
                val m = MediaMetadataRetriever()
                try {
                    m.setDataSource(ctx, Uri.parse(c.uri))
                    m.getScaledFrameAtTime(r.tUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 960, 960)
                } finally {
                    m.release()
                }
            } else Bitmaps.decode(ctx, Uri.parse(c.uri), 900)
        } catch (e: Exception) {
            null
        } ?: return null
        try {
            val cx = (f.x + f.w / 2) * bmp.width
            val cy = (f.y + f.h / 2) * bmp.height
            val side = (maxOf(f.w * bmp.width, f.h * bmp.height) * 1.6f).coerceAtMost(minOf(bmp.width, bmp.height).toFloat())
            val x0 = (cx - side / 2).toInt().coerceIn(0, (bmp.width - side).toInt().coerceAtLeast(0))
            val y0 = (cy - side / 2).toInt().coerceIn(0, (bmp.height - side).toInt().coerceAtLeast(0))
            val crop = android.graphics.Bitmap.createBitmap(bmp, x0, y0, side.toInt().coerceAtLeast(1), side.toInt().coerceAtLeast(1))
            val small = android.graphics.Bitmap.createScaledBitmap(crop, 220, 220, true)
            out.outputStream().use { small.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, it) }
            if (small !== crop) small.recycle()
            if (crop !== bmp) crop.recycle()
            return out
        } catch (e: Exception) {
            return null
        } finally {
            bmp.recycle()
        }
    }

    /** Seçili kişilere ve şablona göre plan. Hızlıdır (ML yok); kişi/şablon değişince yeniden çağrılır. */
    private fun plan(s: Settings) {
        check()
        val all = pool ?: throw UserError("Önce galeri taranmalı.")
        val yearCounts = all.filter { !it.isVideo && it.timeMs >= 0 }.groupingBy { yearOf(it.timeMs) }.eachCount().toSortedMap()
        val inYears = { c: Clip -> c.timeMs < 0 || yearOf(c.timeMs) !in s.excludedYears }

        // kişiler: seçili kişilerin yüzlerini işaretle
        val people = JobState.people
        val selected = people.filter { it.selected }.map { it.id }.toSet()
        val recognition = clusters.isNotEmpty() && selected.isNotEmpty()
        for (c in all) {
            Family.mark(c.faceList, { clusterOf[it] ?: -1 }, assign, selected)
            for (smp in c.samples) Family.mark(smp.faces, { clusterOf[it] ?: -1 }, assign, selected)
        }
        val withPersons = all.map { c -> c.copy(persons = Family.persons(c)) }

        val photos0 = withPersons.filter { !it.isVideo && inYears(it) && !it.junk && it.category in s.enabledCategories }
            .map { it.copy(score = Selector.quality(it) + 4.0 * it.persons.size) }
        val videos0 = withPersons.filter { it.isVideo && inYears(it) }
        if (photos0.isEmpty() && videos0.isEmpty()) {
            throw UserError(
                if (s.excludedYears.isNotEmpty()) "Seçili yıllarda uygun fotoğraf yok. Yıllar bölümünden en az bir yılı işaretle."
                else "Seçilebilir fotoğraf kalmadı (hepsi bulanık, kopya ya da küçük).",
            )
        }
        val photos: List<Clip>
        val videos: List<Clip>
        var strangers = 0
        if (recognition) {
            val fam = photos0.filter { Family.photoOk(it) }
            strangers = photos0.size - fam.size
            val famEvents = fam.groupingBy { it.event }.eachCount()
            val ctxShots = if (s.contextShots) Family.context(photos0.filter { it.faces == 0 && it.uri !in socialUris }, famEvents, fam.size) else emptyList()
            photos = fam + ctxShots
            videos = videos0.filter { Family.videoOk(it) }
        } else {
            photos = photos0
            videos = videos0
        }
        // arşiv raporu: her fotoğrafın plan aşamasında nerede kaldığı
        val diag = scanDiag?.forPlan()
        if (diag != null) {
            for (c in all) if (!c.isVideo) {
                val stage = when {
                    c.junk -> Diagnosis.Stage.JUNK
                    c.category !in s.enabledCategories -> Diagnosis.Stage.CATEGORY
                    !inYears(c) -> Diagnosis.Stage.YEAR_OFF
                    recognition && !Family.photoOk(c) -> Diagnosis.Stage.NO_FAMILY
                    else -> Diagnosis.Stage.FAMILY
                }
                diag.add(c.timeMs, stage)
            }
            if (!recognition) diag.note = if (clusters.isEmpty()) "Yüz tanıma sonucu yok: kişi filtresi uygulanmadı." else "Kişi seçilmedi: kişi filtresi uygulanmadı."
        }
        val names = people.filter { it.selected }.map { PersonInfo(it.id, it.name, it.birthMs) }
        // süre hedefi: dakika → fotoğraf sayısı (videolar ve kartlar için pay bırakılır)
        val target = if (s.minutes > 0) maxOf(8, (s.minutes * 60 * 0.78 / s.photoSec).toInt()) else s.targetCount
        val input = TemplateInput(Selector.chrono(photos), Selector.chrono(videos), names, target, s.includeVideos)
        status("Film türleri hazırlanıyor…")
        val catalog = Templates.catalog(input)
        JobState.templates = catalog
        val chosen = catalog.firstOrNull { it.id == s.template } ?: catalog.firstOrNull()
            ?: throw UserError(if (recognition) "Seçtiğin kişilerin olduğu yeterli kare bulunamadı. Kişiler bölümünden başka kişileri de seç." else "Uygun kare bulunamadı.")
        val prod = Templates.build(chosen.id, input)
            ?: throw UserError("\"${chosen.title}\" için yeterli kare bulunamadı; başka bir film türü seç.")
        val chapters = prod.chapters
        val ps = applyProduction(s, prod)

        val estimate = Timeline.build(items(chapters) { false }.map { it.first }, timelineSpec(ps, chapters, Mood.values().associateWith { 220_000_000L }, 220_000_000L, prod.montage))
        val totalMs = estimate.totalUs / 1000
        val chosenClips = chapters.flatMap { it.clips }
        val stats = Stats(
            found = poolStats[0], unreadable = poolStats[1], blurry = poolStats[2], duplicates = poolStats[3],
            junk = all.count { it.junk }, selectedPhotos = chosenClips.count { !it.isVideo }, selectedVideos = chosenClips.count { it.isVideo },
            byCategory = chosenClips.filter { !it.isVideo }.groupingBy { it.category }.eachCount(), eligible = photos.size,
            yearCounts = yearCounts, droppedVideos = estimate.dropped, strangers = strangers,
            faces = clusters.sumOf { it.count }, people = people.size,
            scannedYears = scannedYears,
            familyYears = (if (recognition) photos0.filter { it.persons.isNotEmpty() } else photos0)
                .filter { it.timeMs >= 0 }.groupingBy { yearOf(it.timeMs) }.eachCount().toSortedMap(),
            chosenYears = chosenClips.filter { it.timeMs >= 0 }.groupingBy { yearOf(it.timeMs) }.eachCount().toSortedMap(),
        )
        if (diag != null) {
            for (c in chosenClips) if (!c.isVideo) diag.add(c.timeMs, Diagnosis.Stage.CHOSEN)
            JobState.diagnosis = diag
        }
        JobState.plan = Plan(ps.copy(template = chosen.id), chapters, stats, totalMs, prod)
        status("Plan hazır.")
    }

    /** Şablonun ayar üzerine yazmaları. */
    private fun applyProduction(s: Settings, p: Production): Settings = s.copy(
        layout = p.layout,
        photoSec = p.photoSec ?: s.photoSec,
        maxVideoSec = p.maxVideoSec ?: s.maxVideoSec,
        transitions = p.transitions ?: s.transitions,
        title = if (s.title.isBlank() || s.title == Settings().title) p.filmTitle else s.title,
    )

    // ================================================================== film

    fun render() {
        cancelled = false
        JobState.phase = JobState.Phase.RENDERING
        JobState.result = null
        JobState.report = null
        Thread {
            try {
                renderFilm()
            } catch (e: Cancelled) {
                cancelledState()
            } catch (e: InterruptedException) {
                cancelledState()
            } catch (e: UserError) {
                cleanup()
                fail(e.message ?: "Hata", e)
            } catch (e: Throwable) {
                cleanup()
                fail("Film hazırlanamadı: ${e.javaClass.simpleName}: ${e.message}", e)
            }
        }.start()
    }

    private fun cancelledState() {
        cleanup()
        JobState.phase = JobState.Phase.READY
        status("İptal edildi.")
    }

    private fun fail(msg: String, e: Throwable?) {
        attempts += "SON HATA: $msg"
        JobState.report = try {
            writeReport(msg, e)
        } catch (_: Throwable) {
            null
        }
        JobState.phase = JobState.Phase.ERROR
        status(msg + if (JobState.report != null) "\n\nAyrıntılı hata raporu İndirilenler/AileFilmi klasörüne kaydedildi." else "")
    }

    /** Hata raporu için denenen kodlayıcılar ve sonuçları. */
    private val attempts = ArrayList<String>()
    private var coverFile: File? = null
    @Volatile private var skippedFrames = 0

    /** Bir zaman çizelgesi öğesi ve onu üretecek kaynak (kart ya da kare). */
    private sealed class Source {
        object Intro : Source()
        object Outro : Source()
        class Card(val index: Int, val chapter: Chapter) : Source()
        class Media(val clip: Clip) : Source()
    }

    private fun items(chapters: List<Chapter>, hasAudio: (Clip) -> Boolean): List<Pair<Item, Source>> {
        val out = ArrayList<Pair<Item, Source>>()
        fun add(item: Item, src: Source) {
            out += item.copy(ref = out.size) to src
        }
        add(Item(ShotKind.INTRO, 0), Source.Intro)
        chapters.forEachIndexed { ci, ch ->
            add(Item(ShotKind.CHAPTER, ci), Source.Card(ci, ch))
            for (c in ch.clips) {
                if (c.isVideo) add(Item(ShotKind.VIDEO, ci, c.event, c.durationMs * 1000, hasAudio(c), preferStartUs = c.startUs, maxUs = c.maxUs), Source.Media(c))
                else add(Item(ShotKind.PHOTO, ci, c.event), Source.Media(c))
            }
        }
        add(Item(ShotKind.OUTRO, chapters.size - 1), Source.Outro)
        return out
    }

    private fun timelineSpec(s: Settings, chapters: List<Chapter>, trackUs: Map<Mood, Long>, ownUs: Long, montage: Boolean) = TimelineSpec(
        chapterMoods = chapters.map { it.mood },
        chapterYearCard = chapters.map { it.yearCard },
        photoSec = s.photoSec,
        maxVideoSec = s.maxVideoSec,
        style = s.transitions,
        music = if (s.music == MusicMode.OWN && s.ownMusicUri.isEmpty()) MusicMode.NONE else s.music,
        trackUs = trackUs,
        ownTrackUs = ownUs,
        // video kolajında müzik baskın, videoların sesi arkada
        duckLevel = if (montage) 0.6f else Timeline.DUCK_LEVEL,
        videoLevel = if (montage) 0.55f else 1f,
    )

    private fun renderFilm() {
        val plan = JobState.plan ?: throw UserError("Önce plan hazırlanmalı.")
        // Seçim ve şablonun ayarları plandan; görünüm (müzik, renk, çözünürlük…) güncel ayarlardan
        val cur = JobState.settings
        val s = (plan.production?.let { applyProduction(cur, it) } ?: cur.copy(layout = plan.settings.layout))
        val montage = plan.production?.montage == true
        val (w, h) = s.format.size(s.height)
        attempts.clear()
        val dir = File(ctx.cacheDir, "frames").also { it.deleteRecursively(); it.mkdirs() }
        val r = Renderer(ctx, w, h, dir, s.titleStyle)

        // 1) fotoğraf kareleri (yazısız; yazılar ayrı katman olarak canlandırılır)
        val photos = plan.chapters.flatMap { it.clips }.filter { !it.isVideo }
        val frames = HashMap<String, Renderer.Frame>()
        var skipped = 0
        photos.forEachIndexed { i, c ->
            check()
            status("Kareler işleniyor: ${i + 1} / ${photos.size}", (i * 33L / photos.size).toInt())
            val f = try {
                r.photo(c, i)
            } catch (e: Throwable) {
                null
            }
            if (f != null) frames[c.uri] = f else skipped++
        }
        skippedFrames = skipped
        val chapters = plan.chapters
            .map { ch -> ch.copy(clips = ch.clips.filter { it.isVideo || frames.containsKey(it.uri) }) }
            .filter { it.clips.isNotEmpty() }
        if (chapters.isEmpty()) throw UserError("Hiçbir fotoğraf işlenemedi.")

        // 2) arka planlar ve kapak
        check()
        status("Bölüm kartları hazırlanıyor…", 34)
        fun best(ch: Chapter) = ch.clips.filter { !it.isVideo }.maxByOrNull { it.score } ?: ch.clips.maxByOrNull { it.score }
        val allPhotos = chapters.flatMap { it.clips }.filter { !it.isVideo }
        val allVideos = chapters.flatMap { it.clips }.filter { it.isVideo }
        val range = (allPhotos + allVideos).filter { it.timeMs >= 0 }.let {
            if (it.isEmpty()) "" else Chapters.title(it.minOf { c -> c.timeMs }, it.maxOf { c -> c.timeMs })
        }
        val hero = allPhotos.maxByOrNull { it.score } ?: allVideos.maxByOrNull { it.score }
        val introBg = r.introBackground(hero)
        val cardBgs = chapters.mapIndexed { i, ch -> r.chapterBackground("b$i", best(ch)) }
        val outroBg = r.outroBackground()
        val (cvW, cvH) = s.format.size(720)
        val coverBmp = Renderer(ctx, cvW, cvH, dir, s.titleStyle).cover(s.title, range, hero)
        coverFile = File(dir, "kapak.jpg").also { f -> f.outputStream().use { coverBmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, it) } }
        coverBmp.recycle()

        // 3) müzik dosyaları ve videoların ses izleri
        check()
        status("Müzik ve videolar hazırlanıyor…", 36)
        val musicFiles = HashMap<Mood, File>()
        val trackUs = HashMap<Mood, Long>()
        for (m in Mood.values()) {
            val f = File(ctx.cacheDir, "music48_${m.file}")
            if (!f.exists() || f.length() == 0L) {
                ctx.assets.open("music/${m.file}").use { i -> f.outputStream().use { o -> i.copyTo(o) } }
            }
            musicFiles[m] = f
            trackUs[m] = durationMs(f.absolutePath, null) * 1000
        }
        val ownUri = if (s.music == MusicMode.OWN && s.ownMusicUri.isNotEmpty()) Uri.parse(s.ownMusicUri) else null
        val ownUs = ownUri?.let { durationMs(null, it) * 1000 } ?: 0L
        val audioOf = HashMap<String, Boolean>()
        allVideos.forEach { audioOf[it.uri] = VideoSource.hasAudio(ctx, Uri.parse(it.uri)) }

        // 4) zaman çizelgesi
        val pairs = items(chapters) { audioOf[it.uri] == true }
        val tl = Timeline.build(pairs.map { it.first }, timelineSpec(s, chapters, trackUs, ownUs, montage))
        val marks = ArrayList<Mark>()
        marks += Mark("Giriş", 0)
        tl.shots.filter { it.item.kind == ShotKind.CHAPTER }.forEach { marks += Mark(chapters[it.item.chapter].title, it.cutUs / 1000) }

        val credits = buildString {
            append("${allPhotos.size} fotoğraf")
            if (allVideos.isNotEmpty()) append(" · ${allVideos.size} video")
            if (range.isNotEmpty()) append(" · ").append(range)
        }.uppercase(java.util.Locale("tr"))
        val media = tl.shots.map { shot ->
            mediaFor(shot, pairs[shot.item.ref].second, tl, r, frames, introBg, cardBgs, outroBg, s, range, credits, dir)
        }

        // 5) ses
        check()
        status("Ses karıştırılıyor…", 38)
        val audioFile = File(ctx.cacheDir, "film-ses.bin")
        val clipOf = { shot: Shot -> (pairs[shot.item.ref].second as? Source.Media)?.clip }
        val audio = try {
            AudioMixer(ctx).render(
                tl,
                musicFile = { mood ->
                    when {
                        s.music == MusicMode.AUTO && mood != null -> null to musicFiles[mood]!!.absolutePath
                        s.music == MusicMode.OWN && ownUri != null -> ownUri to null
                        else -> null
                    }
                },
                videoUri = { shot -> clipOf(shot)?.let { Uri.parse(it.uri) } },
                hasAudio = { shot -> shot.item.hasAudio },
                out = audioFile,
                cancelled = { cancelled },
                progress = { f -> status("Ses karıştırılıyor… %${(f * 100).toInt()}", 38 + (f * 6).toInt()) },
            )
        } catch (e: InterruptedException) {
            throw Cancelled()
        } catch (e: Throwable) {
            attempts += "Ses karıştırılamadı (sessiz devam): ${e.javaClass.simpleName}: ${e.message}"
            null
        }

        // 6) görüntü: kodlayıcıları sırayla dene
        val out = File(ctx.cacheDir, "film.mp4")
        var used: String? = null
        val candidates = Encoders.candidates(w, h)
        if (candidates.isEmpty()) attempts += "Cihazda uygun video kodlayıcı bulunamadı."
        for (cfg in candidates) {
            check()
            status("Kodlayıcı deneniyor: ${cfg.codecName}", 45)
            val err = Encoders.probe(cfg)
            if (err != null) {
                attempts += "DENEME BAŞARISIZ ${cfg.label}: $err"
                continue
            }
            try {
                Engine(ctx, cfg.w, cfg.h, tl, media, s.look, s.letterbox && s.format == VideoFormat.LANDSCAPE, audio).run(cfg, out, { cancelled }) { f ->
                    status("Film oluşturuluyor… %${(f * 100).toInt()}", 45 + (f * 53).toInt())
                }
                used = cfg.label
                attempts += "BAŞARILI ${cfg.label}"
                break
            } catch (e: InterruptedException) {
                throw Cancelled()
            } catch (e: EncoderFailure) {
                attempts += "KODLAMA SIRASINDA HATA ${cfg.label}: ${e.message}"
                continue
            } catch (e: Throwable) {
                if (cancelled) throw Cancelled()
                attempts += "MOTOR HATASI ${cfg.label}: ${e.javaClass.simpleName}: ${e.message}\n${e.stackTraceToString().take(1500)}"
                break
            }
        }
        audioFile.delete()
        if (used != null) {
            finish(out, s, chapters, marks, tl.totalUs / 1000, plan.stats, used)
            return
        }

        // 7) son çare: basit mod (Media3 Transformer, kodlayıcı varsayılanları)
        check()
        status("Gelişmiş motor bu cihazda çalışamadı; basit modla deneniyor…", 46)
        fallback(r, s, chapters, frames, introBg, cardBgs, outroBg, range, credits)
    }

    private fun mediaFor(
        shot: Shot, src: Source, tl: Timeline, r: Renderer, frames: Map<String, Renderer.Frame>,
        introBg: File, cardBgs: List<File>, outroBg: File, s: Settings, range: String, credits: String, dir: File,
    ): ShotMedia {
        val next = tl.shots.getOrNull(shot.index + 1)
        val end = shot.endCutUs + (next?.transUs ?: 0L) / 2
        return when (src) {
            Source.Intro -> ShotMedia(
                introBg, focusX = 0.5f, focusY = 0.5f,
                layers = listOf(
                    { r.coverTitleLayer(s.title, range) } to TextAnim(shot.cutUs + 700_000, 1_100_000, shot.endCutUs, 700_000, rise = 0.025f),
                ),
            )
            Source.Outro -> ShotMedia(
                outroBg,
                layers = listOf(
                    { r.outroLayer("Devam edecek…", s.title) } to TextAnim(shot.cutUs + 500_000, 1_200_000, tl.totalUs + 1, 1, rise = 0.02f, scaleFrom = 0.97f),
                    { r.creditsLayer(credits) } to TextAnim(shot.cutUs + 1_600_000, 1_000_000, tl.totalUs + 1, 1, rise = 0f),
                ),
            )
            is Source.Card -> {
                val ch = src.chapter
                val subtitle = chapterSubtitle(ch, s.layout)
                ShotMedia(
                    cardBgs[src.index],
                    layers = listOf(
                        { r.titleLayer(ch.title, subtitle, ch.yearCard) } to TextAnim(
                            shot.cutUs + 150_000, 900_000, shot.endCutUs, 600_000,
                            rise = if (ch.yearCard) 0f else 0.02f, scaleFrom = if (ch.yearCard) 0.88f else 0.97f,
                        ),
                    ),
                )
            }
            is Source.Media -> {
                val c = src.clip
                val caption = if (c.eventStart && c.timeMs >= 0) Chapters.dateLabel(c.timeMs) else null
                val capLayers = if (caption != null) {
                    val start = shot.cutUs + 450_000
                    listOf({ r.captionLayer(caption) } to TextAnim(start, 600_000, min(end - 200_000, start + 3_400_000), 500_000, rise = 0.012f))
                } else emptyList()
                if (c.isVideo) {
                    ShotMedia(
                        video = Uri.parse(c.uri), layers = capLayers,
                        still = { stillFor(c, r, shot.srcStartUs, shot.index) },
                    )
                } else {
                    val f = frames.getValue(c.uri)
                    ShotMedia(f.file, focusX = f.focusX, focusY = f.focusY, fullBleed = f.fullBleed, layers = capLayers)
                }
            }
        }
    }

    private fun chapterSubtitle(ch: Chapter, layout: Layout): String {
        val ai = Tags.describe(ch.clips.map { it.tags })
        val n = if (ai != null) "$ai · ${ch.clips.size} anı" else "${ch.clips.size} anı"
        ch.subtitle?.let { return "$it · $n" }
        if (ch.yearCard || layout == Layout.TIME) return n
        val known = ch.clips.filter { it.timeMs >= 0 }
        if (known.isEmpty()) return n
        val a = yearOf(known.minOf { it.timeMs })
        val b = yearOf(known.maxOf { it.timeMs })
        return if (a == b) "$a · $n" else "$a – $b · $n"
    }

    /** Açılamayan videonun yerine, ondan alınmış tek kare. */
    private fun stillFor(c: Clip, r: Renderer, atUs: Long, index: Int): File? {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(ctx, Uri.parse(c.uri))
            val bmp = mmr.getFrameAtTime(atUs + 500_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
            try {
                return r.still(bmp, "v_$index.jpg").file
            } finally {
                bmp.recycle()
            }
        } catch (_: Exception) {
            return null
        } finally {
            mmr.release()
        }
    }

    private fun durationMs(path: String?, uri: Uri?): Long {
        val r = MediaMetadataRetriever()
        try {
            if (path != null) r.setDataSource(path) else r.setDataSource(ctx, uri)
            return r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
        } catch (_: Exception) {
            return 0L
        } finally {
            r.release()
        }
    }

    private fun yearOf(ms: Long) = java.util.Calendar.getInstance().apply { timeInMillis = ms }.get(java.util.Calendar.YEAR)

    // ------------------------------------------------------------------ basit mod (yedek)

    private fun fallback(
        r: Renderer, s: Settings, chapters: List<Chapter>, frames: Map<String, Renderer.Frame>,
        introBg: File, cardBgs: List<File>, outroBg: File, range: String, credits: String,
    ) {
        status("Basit mod: kareler hazırlanıyor…", 46)
        val baked = HashMap<String, File>()
        var i = 0
        for (ch in chapters) for (c in ch.clips) {
            if (c.isVideo) continue
            val f = frames[c.uri] ?: continue
            baked[c.uri] = if (c.eventStart && c.timeMs >= 0) r.bake(f.file, listOf(r.captionLayer(Chapters.dateLabel(c.timeMs))), "fb_${i++}.jpg") else f.file
        }
        val intro = r.bake(introBg, listOf(r.coverTitleLayer(s.title, range)), "fb_intro.jpg")
        val cards = chapters.mapIndexed { k, ch -> r.bake(cardBgs[k], listOf(r.titleLayer(ch.title, chapterSubtitle(ch, s.layout), ch.yearCard)), "fb_k$k.jpg") }
        val outro = r.bake(outroBg, listOf(r.outroLayer("Devam edecek…", s.title), r.creditsLayer(credits)), "fb_outro.jpg")

        val photoMs = s.photoSec * 1000L
        val maxVideoMs = s.maxVideoSec * 1000L
        var segs = emptyList<Selector.Seg>()
        val files = HashMap<Mood, File>()
        if (s.music == MusicMode.AUTO) {
            val trackMs = HashMap<Mood, Long>()
            for (m in Mood.values()) {
                val f = File(ctx.cacheDir, "music48_${m.file}")
                files[m] = f
                trackMs[m] = durationMs(f.absolutePath, null)
            }
            val runs = chapters.mapIndexed { k, ch ->
                var ms = Selector.chapterMs(ch, photoMs, maxVideoMs)
                if (k == 0) ms += Config.INTRO_MS
                if (k == chapters.size - 1) ms += Config.OUTRO_MS
                Selector.Run(ch.mood, ms, ch.clips.any { it.isVideo })
            }
            segs = Selector.planMusic(runs, trackMs)
        }
        val spec = FilmSpec(s, chapters, baked, intro, cards, outro)
        val (fw, fh) = s.format.size(minOf(1080, s.height))
        val film = FilmBuilder(fw, fh).build(
            spec, segs, files, if (s.music == MusicMode.OWN && s.ownMusicUri.isNotEmpty()) Uri.parse(s.ownMusicUri) else null,
        )
        main.post { startTransformer(film, s, chapters) }
    }

    private fun startTransformer(film: Film, s: Settings, chapters: List<Chapter>) {
        if (cancelled) {
            cancelledState()
            return
        }
        val out = File(ctx.cacheDir, "film.mp4").also { it.delete() }
        val stats = JobState.plan?.stats
        val t = Transformer.Builder(ctx)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setEncoderFactory(DefaultEncoderFactory.Builder(ctx).setEnableFallback(true).build())
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    transformer = null
                    attempts += "BAŞARILI basit mod"
                    Thread { finish(out, s, chapters, film.marks, film.totalMs, stats, "basit mod (Media3)") }.start()
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    transformer = null
                    Thread {
                        cleanup()
                        attempts += "BASİT MOD HATASI: ${exportException.errorCodeName} — ${exportException.message}"
                        fail("Film bu cihazda kodlanamadı (${exportException.errorCodeName}).", exportException)
                    }.start()
                }
            })
            .build()
        transformer = t
        status("Basit mod: film kodlanıyor…", 50)
        t.start(film.composition, out.absolutePath)
        val holder = ProgressHolder()
        val tick = object : Runnable {
            override fun run() {
                if (JobState.phase != JobState.Phase.RENDERING || transformer !== t) return
                if (t.getProgress(holder) != Transformer.PROGRESS_STATE_NOT_STARTED) {
                    JobState.progress = 50 + holder.progress * 48 / 100
                    JobState.message = "Basit mod: film kodlanıyor… %${holder.progress}"
                }
                main.postDelayed(this, 700)
            }
        }
        main.postDelayed(tick, 700)
    }

    // ------------------------------------------------------------------ kayıt

    private fun finish(out: File, s: Settings, chapters: List<Chapter>, marks: List<Mark>, totalMs: Long, stats: Stats?, encoder: String) {
        try {
            if (!out.exists() || out.length() < 1024) throw IllegalStateException("film dosyası boş")
            status("Galeriye kaydediliyor…", 99)
            val stamp = System.currentTimeMillis()
            val video = Store.save(ctx, Store.movies(), "aile-filmi-$stamp.mp4", "video/mp4", "Movies/AileFilmi") { os ->
                out.inputStream().use { it.copyTo(os) }
            }
            val cover = coverFile?.takeIf { it.exists() }?.let { f ->
                Store.save(ctx, Store.pictures(), "aile-filmi-kapak-$stamp.jpg", "image/jpeg", "Pictures/AileFilmi") { os ->
                    f.inputStream().use { it.copyTo(os) }
                }
            }
            val text = Store.save(ctx, Store.downloads(), "aile-filmi-youtube-$stamp.txt", "text/plain", "Download/AileFilmi") {
                it.write(youtubeText(s, marks, totalMs, chapters, stats).toByteArray())
            }
            cleanup()
            JobState.result = RenderResult(video, cover, text, totalMs, skippedFrames, encoder)
            JobState.phase = JobState.Phase.DONE
            status("Hazır!", 100)
        } catch (e: Throwable) {
            cleanup()
            fail("Kaydedilemedi: ${e.message}", e)
        }
    }

    private fun writeReport(msg: String, e: Throwable?): Uri? {
        val sb = StringBuilder()
        sb.append("AİLE FİLMİ — HATA RAPORU\n").append(java.util.Date()).append("\n\n")
        sb.append("Mesaj: ").append(msg).append("\n\n")
        sb.append("Cihaz: ").append(android.os.Build.MANUFACTURER).append(' ').append(android.os.Build.MODEL)
        sb.append(" (Android ").append(android.os.Build.VERSION.RELEASE).append(", API ").append(android.os.Build.VERSION.SDK_INT).append(")\n")
        if (android.os.Build.VERSION.SDK_INT >= 31) sb.append("Yonga: ").append(android.os.Build.SOC_MANUFACTURER).append(' ').append(android.os.Build.SOC_MODEL).append('\n')
        JobState.plan?.let { p ->
            sb.append("Ayarlar: ").append(p.settings.copy(ownMusicUri = if (p.settings.ownMusicUri.isEmpty()) "" else "(var)")).append('\n')
            sb.append("Plan: ${p.stats.selectedPhotos} fotoğraf, ${p.stats.selectedVideos} video, ${p.chapters.size} bölüm, ~${Chapters.timestamp(p.totalMs)}\n")
        }
        sb.append("\nDenemeler:\n")
        attempts.forEach { sb.append("- ").append(it).append('\n') }
        sb.append("\nVideo kodlayıcıları:\n").append(try { Encoders.describe() } catch (_: Throwable) { "?" })
        if (e != null) sb.append("\nYığın izi:\n").append(e.stackTraceToString())
        return Store.save(ctx, Store.downloads(), "aile-filmi-hata-${System.currentTimeMillis()}.txt", "text/plain", "Download/AileFilmi") {
            it.write(sb.toString().toByteArray())
        }
    }

    private fun cleanup() {
        File(ctx.cacheDir, "frames").deleteRecursively()
        File(ctx.cacheDir, "film.mp4").delete()
        File(ctx.cacheDir, "film-ses.bin").delete()
    }

    fun cancel() {
        cancelled = true
        main.post {
            transformer?.cancel()
            transformer = null
        }
    }

    private fun youtubeText(s: Settings, marks: List<Mark>, totalMs: Long, chapters: List<Chapter>, stats: Stats?): String {
        val years = chapters.flatMap { it.clips }.filter { it.timeMs >= 0 }
        val range = if (years.isEmpty()) "" else " (${Chapters.title(years.minOf { it.timeMs }, years.maxOf { it.timeMs })})"
        val photos = chapters.sumOf { ch -> ch.clips.count { !it.isVideo } }
        val videos = chapters.sumOf { ch -> ch.clips.count { it.isVideo } }
        val sb = StringBuilder()
        sb.append("BAŞLIK\n").append(s.title).append(" | Aile Filmi").append(range).append("\n\n")
        sb.append("AÇIKLAMA\nYıllar içinde biriken anılarımız tek bir filmde: ")
        sb.append("$photos fotoğraf ve $videos video, ${Chapters.timestamp(totalMs)} süresince.\n\n")
        sb.append("BÖLÜMLER\n")
        // YouTube: ilk bölüm 0:00, her bölüm en az 10 sn
        var last = -100_000L
        marks.forEach {
            if (it.startMs - last >= 10_000 || it.startMs == 0L) {
                sb.append(Chapters.timestamp(it.startMs)).append(' ').append(it.title).append('\n')
                last = it.startMs
            }
        }
        sb.append("\nMüzik: bu uygulamada üretilmiş özgün besteler (telif hakkı sorunu yoktur).\n")
        if (stats != null) sb.append("\n(${stats.found} dosya tarandı; bulanık, kopya ve ekran görüntüleri ayıklandı.)\n")
        return sb.toString()
    }
}
