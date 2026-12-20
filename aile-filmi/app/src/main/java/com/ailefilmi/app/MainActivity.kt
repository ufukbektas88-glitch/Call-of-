package com.ailefilmi.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.media3.common.util.UnstableApi

@UnstableApi
class MainActivity : ComponentActivity() {
    private lateinit var s: Settings
    private val main = Handler(Looper.getMainLooper())

    private lateinit var statusText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var planCard: LinearLayout
    private lateinit var planText: TextView
    private lateinit var primary: Button
    private lateinit var secondary: Button
    private lateinit var tertiary: Button
    private lateinit var musicText: TextView
    private var pendingAction: String? = null

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val action = pendingAction
        pendingAction = null
        if (action != null && hasMediaAccess()) {
            start(action)
        } else if (action != null) {
            statusText.text = "Galeriye erişim izni verilmedi. İzin vermeden fotoğrafları seçemem."
        }
    }

    private val musicPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: Exception) {
                // Kalıcı izin verilemezse bu oturumda yine de çalışır.
            }
            update(s.copy(music = MusicMode.OWN, ownMusicUri = uri.toString()))
            musicText.text = "Seçilen müzik: ${uri.lastPathSegment?.substringAfterLast('/') ?: "dosya"}"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        s = SettingsStore.load(this)
        JobState.settings = s
        setContentView(buildUi())
        main.post(refresh)
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ------------------------------------------------------------------ ayar değişimi

    private fun update(n: Settings) {
        s = n
        JobState.settings = n
        SettingsStore.save(this, n)
    }

    // ------------------------------------------------------------------ eylemler

    private fun hasMediaAccess(): Boolean = when {
        Build.VERSION.SDK_INT >= 33 ->
            granted(Manifest.permission.READ_MEDIA_IMAGES) ||
                (Build.VERSION.SDK_INT >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))
        else -> granted(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun ensureAccessThen(action: String) {
        if (hasMediaAccess()) {
            start(action)
            return
        }
        pendingAction = action
        val req = ArrayList<String>()
        when {
            Build.VERSION.SDK_INT >= 34 -> req += listOf(
                Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            )
            Build.VERSION.SDK_INT >= 33 -> req += listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
            else -> req += Manifest.permission.READ_EXTERNAL_STORAGE
        }
        if (Build.VERSION.SDK_INT >= 33) req += Manifest.permission.POST_NOTIFICATIONS
        permissions.launch(req.toTypedArray())
    }

    private fun start(action: String) {
        JobState.settings = s
        FilmService.start(this, action)
    }

    private fun share() {
        val uri = JobState.result?.video ?: return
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

    // ------------------------------------------------------------------ yenileme döngüsü

    private val refresh = object : Runnable {
        override fun run() {
            render()
            main.postDelayed(this, 700)
        }
    }

    private fun render() {
        val phase = JobState.phase
        val plan = JobState.plan
        val stale = plan != null && plan.settings != s

        statusText.text = when (phase) {
            JobState.Phase.IDLE -> "Hazır. Aşağıdan ayarları gözden geçir, sonra arşivini taratıp film planını hazırlat."
            JobState.Phase.ERROR -> JobState.message
            JobState.Phase.READY -> if (stale) "Ayarlar değişti. Planı yenile ya da mevcut planla devam et." else "Plan hazır. Aşağıda özetini gör, beğendiysen filmi oluştur."
            JobState.Phase.DONE -> doneText()
            else -> JobState.message
        }
        val showBar = JobState.working
        progress.visibility = if (showBar) View.VISIBLE else View.GONE
        progress.isIndeterminate = JobState.progress < 0
        if (JobState.progress >= 0) progress.progress = JobState.progress

        planCard.visibility = if (plan != null && phase != JobState.Phase.SCANNING) View.VISIBLE else View.GONE
        if (plan != null) planText.text = planSummary(plan)

        when (phase) {
            JobState.Phase.IDLE, JobState.Phase.ERROR -> {
                show(primary, "Arşivimi tara ve film planını hazırla") { ensureAccessThen(FilmService.ACTION_SCAN) }
                hide(secondary); hide(tertiary)
            }
            JobState.Phase.SCANNING, JobState.Phase.RENDERING -> {
                show(primary, "İptal") { start(FilmService.ACTION_CANCEL) }
                hide(secondary); hide(tertiary)
            }
            JobState.Phase.READY -> {
                show(primary, "Filmi oluştur") { ensureAccessThen(FilmService.ACTION_RENDER) }
                show(secondary, if (stale) "Planı yeni ayarlarla yenile" else "Planı yenile") { ensureAccessThen(FilmService.ACTION_SCAN) }
                hide(tertiary)
            }
            JobState.Phase.DONE -> {
                show(primary, "Filmi paylaş") { share() }
                show(secondary, "Yeni plan hazırla") { ensureAccessThen(FilmService.ACTION_SCAN) }
                hide(tertiary)
            }
        }
    }

    private fun doneText(): String {
        val r = JobState.result ?: return "Hazır!"
        val skip = if (r.skippedFrames > 0) "\n(${r.skippedFrames} fotoğraf işlenemediği için atlandı.)" else ""
        return "Film hazır! Süre: ${Chapters.timestamp(r.totalMs)}\n" +
            "• Film: Galeri → Movies/AileFilmi\n• Kapak: Pictures/AileFilmi\n• YouTube başlığı ve açıklaması: Download/AileFilmi$skip"
    }

    private fun planSummary(p: Plan): String {
        val st = p.stats
        val sb = StringBuilder()
        sb.append("Galeride ${st.found} dosya bulundu; ${st.eligible} fotoğraf filme uygun görüldü.\n")
        sb.append("Elenenler: ${st.blurry} bulanık/karanlık • ${st.duplicates} kopya • ${st.junk} ekran görüntüsü/belge • ${st.unreadable} okunamayan\n\n")
        sb.append("Seçilen: ${st.selectedPhotos} fotoğraf")
        if (st.selectedVideos > 0) sb.append(" + ${st.selectedVideos} video")
        sb.append("  →  film süresi ≈ ${Chapters.timestamp(p.totalMs)}\n")
        if (st.selectedPhotos < Config.AUTO_MIN) {
            sb.append("(Uygun fotoğraf sayısı ${Config.AUTO_MIN}'ün altında kaldı; hepsi kullanıldı.)\n")
        }
        sb.append("\nKategoriler: ")
        sb.append(
            st.byCategory.entries.sortedByDescending { it.value }.joinToString(" • ") { "${it.key.tr} ${it.value}" }
                .ifEmpty { "—" },
        )
        sb.append("\n\nBölümler:\n")
        p.chapters.forEachIndexed { i, ch ->
            sb.append("${i + 1}. ${ch.title} — ${ch.clips.size} anı • ${ch.mood.tr} müzik\n")
        }
        return sb.toString().trimEnd()
    }

    private fun show(b: Button, text: String, onClick: () -> Unit) {
        b.visibility = View.VISIBLE
        b.text = text
        b.setOnClickListener { onClick() }
    }

    private fun hide(b: Button) {
        b.visibility = View.GONE
    }

    // ------------------------------------------------------------------ arayüz

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(14))
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = dp(16).toFloat()
            setStroke(dp(1), Color.rgb(230, 222, 210))
        }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
    }

    private fun text(t: String, size: Float = 15f, bold: Boolean = false, color: Int = Color.rgb(43, 33, 24)) = TextView(this).apply {
        text = t
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(3), 0, dp(3))
    }

    private fun heading(t: String) = text(t, 16f, true, Color.rgb(120, 78, 30)).apply { setPadding(0, dp(2), 0, dp(6)) }

    private fun buttonStyle(b: Button, filled: Boolean) {
        b.isAllCaps = false
        b.textSize = 16f
        b.setTextColor(if (filled) Color.WHITE else Color.rgb(43, 33, 24))
        b.background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            if (filled) setColor(Color.rgb(43, 33, 24)) else {
                setColor(Color.rgb(247, 243, 238))
                setStroke(dp(1), Color.rgb(200, 188, 170))
            }
        }
        b.layoutParams = LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(8) }
    }

    private fun <T> radios(parent: LinearLayout, labels: List<String>, values: List<T>, current: T, onPick: (T) -> Unit) {
        val g = RadioGroup(this)
        labels.forEachIndexed { i, l ->
            g.addView(RadioButton(this).apply { id = View.generateViewId(); text = l; textSize = 15f; isChecked = values[i] == current })
        }
        g.setOnCheckedChangeListener { grp, id ->
            val idx = (0 until grp.childCount).indexOfFirst { grp.getChildAt(it).id == id }
            if (idx >= 0) onPick(values[idx])
        }
        parent.addView(g)
    }

    private fun check(parent: LinearLayout, label: String, on: Boolean, onChange: (Boolean) -> Unit) {
        parent.addView(CheckBox(this).apply {
            text = label
            textSize = 15f
            isChecked = on
            setOnCheckedChangeListener { _, v -> onChange(v) }
        })
    }

    private fun buildUi(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(32))
        }
        col.addView(text("Aile Filmi", 30f, true))
        col.addView(text("Galerindeki en güzel anıları kendisi bulur, kategorilere ayırır, müzik ekler ve tek bir film yapar. Her şey telefonunda işlenir; uygulamanın internet izni yoktur.", 14f, color = Color.rgb(100, 90, 78)))

        // durum + düğmeler
        val status = card()
        statusText = text("", 15f)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; visibility = View.GONE }
        primary = Button(this).also { buttonStyle(it, true) }
        secondary = Button(this).also { buttonStyle(it, false) }
        tertiary = Button(this).also { buttonStyle(it, false) }
        status.addView(statusText); status.addView(progress); status.addView(primary); status.addView(secondary); status.addView(tertiary)
        col.addView(status)

        planCard = card().apply { visibility = View.GONE }
        planCard.addView(heading("Film planı"))
        planText = text("", 14f)
        planCard.addView(planText)
        col.addView(planCard)

        // --- içerik
        val c1 = card()
        c1.addView(heading("Film"))
        c1.addView(text("Başlık", 13f))
        c1.addView(EditText(this).apply {
            setText(s.title); setSingleLine(); textSize = 16f
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(e: android.text.Editable?) { update(s.copy(title = e?.toString().orEmpty())) }
                override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            })
        })
        c1.addView(text("Fotoğraf sayısı", 13f).apply { setPadding(0, dp(10), 0, 0) })
        radios(c1, listOf("Otomatik (arşive göre 100–300)", "100", "200", "400", "Uygun olanların hepsi"), listOf(0, 100, 200, 400, -1), s.targetCount) { update(s.copy(targetCount = it)) }
        c1.addView(text("Bölüm düzeni", 13f).apply { setPadding(0, dp(10), 0, 0) })
        radios(c1, listOf("Zamana göre (yıllar/dönemler)", "Kategoriye göre (tatil, aile, kutlama…)"), listOf(Layout.TIME, Layout.CATEGORY), s.layout) { update(s.copy(layout = it)) }
        col.addView(c1)

        // --- kategoriler
        val c2 = card()
        c2.addView(heading("Filme girecek kategoriler"))
        c2.addView(text("Kapattığın kategorideki fotoğraflar filme alınmaz.", 13f, color = Color.rgb(100, 90, 78)))
        Category.values().forEach { cat ->
            check(c2, cat.tr, cat in s.enabledCategories) { on ->
                val next = if (on) s.enabledCategories + cat else s.enabledCategories - cat
                update(s.copy(enabledCategories = if (next.isEmpty()) s.enabledCategories else next))
            }
        }
        col.addView(c2)

        // --- müzik
        val c3 = card()
        c3.addView(heading("Müzik"))
        radios(c3, listOf("Otomatik (bölümün havasına göre)", "Kendi müziğim", "Müziksiz"), listOf(MusicMode.AUTO, MusicMode.OWN, MusicMode.NONE), s.music) { update(s.copy(music = it)) }
        musicText = text(if (s.ownMusicUri.isEmpty()) "" else "Seçilen müzik kayıtlı.", 13f)
        c3.addView(musicText)
        c3.addView(Button(this).also { buttonStyle(it, false); it.text = "Müzik dosyası seç"; it.setOnClickListener { musicPicker.launch(arrayOf("audio/*")) } })
        c3.addView(text("Otomatik müzikler bu uygulamada üretilmiş özgün besteler; YouTube'da telif sorunu çıkarmaz. Dört hava: neşeli, duygusal, huzurlu, nostaljik.", 12f, color = Color.rgb(100, 90, 78)))
        col.addView(c3)

        // --- görünüm
        val c4 = card()
        c4.addView(heading("Görüntü"))
        c4.addView(text("Çözünürlük", 13f))
        radios(c4, listOf("1080p (önerilen)", "4K (telefon destekliyorsa; yavaş ve büyük dosya)"), listOf(1080, 2160), s.height) { update(s.copy(height = it)) }
        c4.addView(text("Her fotoğraf kaç saniye görünsün", 13f).apply { setPadding(0, dp(10), 0, 0) })
        radios(c4, listOf("3 sn", "4 sn", "6 sn"), listOf(3, 4, 6), s.photoSec) { update(s.copy(photoSec = it)) }
        check(c4, "Videoları da kat", s.includeVideos) { update(s.copy(includeVideos = it)) }
        c4.addView(text("Bir videodan en çok", 13f))
        radios(c4, listOf("5 sn", "10 sn", "20 sn"), listOf(5, 10, 20), s.maxVideoSec) { update(s.copy(maxVideoSec = it)) }
        col.addView(c4)

        // --- kaynaklar
        val c5 = card()
        c5.addView(heading("Hangi dosyalar taransın"))
        check(c5, "Ekran görüntülerini ve ekran kayıtlarını hariç tut", s.excludeScreenshots) { update(s.copy(excludeScreenshots = it)) }
        check(c5, "WhatsApp, Telegram, Instagram ve İndirilenler klasörlerini de tara", s.includeMessaging) { update(s.copy(includeMessaging = it)) }
        c5.addView(text("Not: Yalnızca telefonda bulunan dosyalar taranır. Google Fotoğraflar'da yalnızca bulutta duran (telefondan silinmiş) fotoğraflara erişilemez.", 12f, color = Color.rgb(100, 90, 78)))
        col.addView(c5)

        return ScrollView(this).apply { addView(col, LinearLayout.LayoutParams(-1, -2)) }
    }
}
