package com.ailefilmi.app

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import androidx.media3.transformer.Composition
import java.io.File

@UnstableApi
class MainActivity : ComponentActivity() {
    private val picked = LinkedHashMap<Uri, Boolean>() // uri -> video mu
    private var music: Uri? = null
    private var busy = false
    private var transformer: Transformer? = null
    private var resultUri: Uri? = null

    private val main = Handler(Looper.getMainLooper())
    private lateinit var countText: TextView
    private lateinit var musicText: TextView
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var titleEdit: EditText
    private lateinit var qualityGroup: RadioGroup
    private lateinit var buildBtn: Button
    private lateinit var shareBtn: Button

    private val pickMedia = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        uris.forEach { picked[it] = contentResolver.getType(it)?.startsWith("video/") == true }
        refresh()
    }
    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) scanFolder(tree)
    }
    private val pickMusic = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            music = uri
            musicText.text = "Müzik: ${uri.lastPathSegment?.substringAfterLast('/') ?: "seçildi"}"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(buildUi())
        refresh()
    }

    override fun onDestroy() {
        transformer?.cancel()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- arayüz

    private fun buildUi(): View {
        val pad = dp(20)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(28), pad, pad)
        }
        fun label(text: String, sizeSp: Float = 15f, bold: Boolean = false) = TextView(this).apply {
            this.text = text
            textSize = sizeSp
            setTextColor(Color.rgb(43, 33, 24))
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(6), 0, dp(6))
        }
        fun button(text: String, onClick: () -> Unit) = Button(this).apply {
            this.text = text
            isAllCaps = false
            setOnClickListener { if (!busy) onClick() }
        }

        col.addView(label("Aile Filmi", 28f, true))
        col.addView(label("Fotoğraf ve videolarını seç; uygulama tarihe göre sıralar, kopya ve bulanıkları eler, bölümlere ayırıp tek bir film yapar. Her şey telefonunda işlenir."))

        titleEdit = EditText(this).apply { setText("Ailemizin Hikâyesi"); hint = "Film başlığı"; setSingleLine() }
        col.addView(label("Film başlığı", 13f, true))
        col.addView(titleEdit)

        col.addView(button("Fotoğraf / video ekle (Google Fotoğraflar dahil)") {
            pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
        })
        col.addView(button("Klasörden ekle (sayı sınırı yok)") { pickFolder.launch(null) })
        col.addView(button("Seçimi temizle") { picked.clear(); refresh() })
        countText = label("")
        col.addView(countText)

        col.addView(button("Müzik seç (isteğe bağlı)") { pickMusic.launch(arrayOf("audio/*")) })
        musicText = label("Müzik: yok", 13f)
        col.addView(musicText)

        col.addView(label("Çıktı kalitesi", 13f, true))
        qualityGroup = RadioGroup(this).apply {
            addView(RadioButton(context).apply { id = 1080; text = "1080p – önerilen, her telefonda çalışır"; isChecked = true })
            addView(RadioButton(context).apply { id = 2160; text = "4K – telefon destekliyorsa (yavaş, büyük dosya)" })
        }
        col.addView(qualityGroup)

        buildBtn = button("Filmi oluştur") { start() }.apply { textSize = 17f }
        col.addView(buildBtn)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; visibility = View.GONE }
        col.addView(progress)
        status = label("")
        col.addView(status)
        shareBtn = button("Filmi paylaş") { share() }.apply { visibility = View.GONE }
        col.addView(shareBtn)
        col.addView(label("Not: Film hazırlanırken uygulamayı açık ve ekranı yanık tut. Uzun arşivler saatler sürebilir ve çok yer kaplar.", 12f))

        return ScrollView(this).apply { addView(col, LinearLayout.LayoutParams(-1, -2)) }
    }

    private fun refresh() {
        val v = picked.values.count { it }
        countText.text = "Seçili: ${picked.size - v} fotoğraf, $v video"
    }

    private fun say(text: String) = main.post { status.text = text }

    private fun setBusy(b: Boolean) = main.post {
        busy = b
        buildBtn.isEnabled = !b
        progress.visibility = if (b) View.VISIBLE else View.GONE
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ---------------------------------------------------------------- klasör tarama

    private fun scanFolder(tree: Uri) {
        setBusy(true)
        say("Klasör taranıyor…")
        Thread {
            val found = ArrayList<Pair<Uri, Boolean>>()
            try {
                walk(tree, DocumentsContract.getTreeDocumentId(tree), found)
            } catch (e: Exception) {
                say("Klasör okunamadı: ${e.message}")
            }
            main.post {
                found.forEach { picked[it.first] = it.second }
                refresh()
                status.text = "Klasörden ${found.size} dosya eklendi."
                setBusy(false)
            }
        }.start()
    }

    private fun walk(tree: Uri, docId: String, out: MutableList<Pair<Uri, Boolean>>) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        contentResolver.query(
            children,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_MIME_TYPE),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                val mime = c.getString(1) ?: ""
                when {
                    mime == DocumentsContract.Document.MIME_TYPE_DIR -> walk(tree, id, out)
                    mime.startsWith("image/") || mime.startsWith("video/") ->
                        out += DocumentsContract.buildDocumentUriUsingTree(tree, id) to mime.startsWith("video/")
                }
            }
        }
    }

    // ---------------------------------------------------------------- film

    private fun start() {
        if (picked.isEmpty()) {
            status.text = "Önce fotoğraf ya da video ekle."
            return
        }
        resultUri = null
        shareBtn.visibility = View.GONE
        val height = qualityGroup.checkedRadioButtonId
        val title = titleEdit.text.toString().ifBlank { "Ailemizin Hikâyesi" }
        setBusy(true)
        progress.isIndeterminate = true

        Thread {
            val analyzer = Analyzer(this)
            val clips = ArrayList<Clip>()
            var unreadable = 0
            var blurry = 0
            val total = picked.size
            picked.entries.toList().forEachIndexed { i, (uri, isVideo) ->
                val c = analyzer.analyze(uri, isVideo)
                when {
                    c == null -> unreadable++
                    !c.isVideo && c.sharpness < Config.BLUR_MIN -> blurry++
                    else -> clips += c
                }
                if (i % 5 == 0) say("Analiz ediliyor: ${i + 1} / $total")
            }
            val (unique, dups) = Chapters.dedupe(Chapters.sort(clips))
            val chapters = Chapters.group(unique)
            val summary = "Kullanılan: ${unique.size} • Kopya: $dups • Bulanık: $blurry • Okunamayan: $unreadable"
            if (unique.isEmpty()) {
                say("Kullanılabilir görüntü kalmadı. $summary")
                setBusy(false)
                return@Thread
            }
            main.post { export(title, chapters, height, summary) }
        }.start()
    }

    private fun export(title: String, chapters: List<Chapter>, height: Int, summary: String) {
        val width = height * 16 / 9
        val film = try {
            FilmBuilder(this, width, height).build(title, chapters, music)
        } catch (e: Exception) {
            say("Film hazırlanamadı: ${e.message}")
            setBusy(false)
            return
        }
        val out = File(cacheDir, "film.mp4").also { it.delete() }
        val uhd = height >= 2160
        val encoder = DefaultEncoderFactory.Builder(this)
            .setRequestedVideoEncoderSettings(
                VideoEncoderSettings.Builder().setBitrate(if (uhd) 45_000_000 else 16_000_000).build(),
            )
            .setEnableFallback(true)
            .build()
        val t = Transformer.Builder(this)
            .setVideoMimeType(if (uhd) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setEncoderFactory(encoder)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    finish(out, title, chapters, film, summary)
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    say("Dışa aktarma hatası: ${exportException.message}")
                    setBusy(false)
                }
            })
            .build()
        transformer = t
        progress.isIndeterminate = false
        progress.progress = 0
        say("Film oluşturuluyor… ($summary)")
        t.start(film.composition, out.absolutePath)
        val holder = ProgressHolder()
        val tick = object : Runnable {
            override fun run() {
                if (!busy) return
                if (t.getProgress(holder) != Transformer.PROGRESS_STATE_NOT_STARTED) progress.progress = holder.progress
                main.postDelayed(this, 500)
            }
        }
        main.postDelayed(tick, 500)
    }

    private fun finish(out: File, title: String, chapters: List<Chapter>, film: Film, summary: String) {
        say("Galeriye kaydediliyor…")
        Thread {
            try {
                val stamp = System.currentTimeMillis()
                val video = Store.save(this, Store.movies(), "aile-filmi-$stamp.mp4", "video/mp4", "Movies/AileFilmi") { os ->
                    out.inputStream().use { it.copyTo(os) }
                }
                out.delete()
                resultUri = video

                val cover = makeCover(title, chapters)
                if (cover != null) {
                    Store.save(this, Store.pictures(), "aile-filmi-kapak-$stamp.jpg", "image/jpeg", "Pictures/AileFilmi") {
                        cover.compress(Bitmap.CompressFormat.JPEG, 92, it)
                    }
                }
                Store.save(this, Store.downloads(), "aile-filmi-youtube-$stamp.txt", "text/plain", "Download/AileFilmi") {
                    it.write(youtubeText(title, film).toByteArray())
                }
                say("Hazır! Film: Movies/AileFilmi • Kapak: Pictures/AileFilmi • YouTube başlığı/açıklaması: Download/AileFilmi\n$summary\nSüre: ${Chapters.timestamp(film.totalMs)}")
                main.post { shareBtn.visibility = if (video != null) View.VISIBLE else View.GONE }
            } catch (e: Exception) {
                say("Kaydedilemedi: ${e.message}")
            } finally {
                setBusy(false)
            }
        }.start()
    }

    private fun share() {
        val uri = resultUri ?: return
        startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND).apply {
                    type = "video/mp4"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                },
                "Filmi paylaş",
            ),
        )
    }

    private fun youtubeText(title: String, film: Film): String {
        val sb = StringBuilder()
        sb.append("BAŞLIK\n").append(title).append(" | Aile Filmi\n\nAÇIKLAMA\n")
        sb.append("Yıllar içinde biriken anılarımız tek bir filmde.\n\nBÖLÜMLER\n")
        film.marks.forEach { sb.append(Chapters.timestamp(it.startMs)).append(' ').append(it.title).append('\n') }
        sb.append("\nNot: YouTube bölümleri için ilk satırın 0:00 ile başlaması ve her bölümün en az 10 saniye olması gerekir.\n")
        return sb.toString()
    }

    /** 1280x720 kapak: en net fotoğraf, koyu şerit ve başlık. */
    private fun makeCover(title: String, chapters: List<Chapter>): Bitmap? {
        val best = chapters.flatMap { it.clips }.filter { !it.isVideo }.maxByOrNull { it.sharpness } ?: return null
        val src = Bitmaps.decode(this, Uri.parse(best.uri), 1280) ?: return null
        val w = 1280
        val h = 720
        val scale = maxOf(w.toFloat() / src.width, h.toFloat() / src.height)
        val sw = (src.width * scale).toInt()
        val sh = (src.height * scale).toInt()
        val scaled = Bitmap.createScaledBitmap(src, sw, sh, true)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawBitmap(scaled, (w - sw) / 2f, (h - sh) / 2f, null)
        val shade = Paint().apply {
            shader = LinearGradient(0f, h * 0.45f, 0f, h.toFloat(), Color.TRANSPARENT, Color.argb(220, 10, 8, 6), Shader.TileMode.CLAMP)
        }
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), shade)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            textAlign = Paint.Align.LEFT
            textSize = 84f
        }
        while (p.measureText(title) > w - 120 && p.textSize > 24f) p.textSize *= 0.92f
        c.drawText(title, 60f, h - 70f, p)
        return bmp
    }
}
