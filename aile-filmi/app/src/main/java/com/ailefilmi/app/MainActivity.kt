package com.ailefilmi.app

import android.Manifest
import android.app.AlertDialog
import android.app.DatePickerDialog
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
import android.provider.MediaStore
import android.provider.Settings as SysSettings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.media3.common.util.UnstableApi
import java.util.TimeZone

/**
 * Ana ekran — dört adım: 1 Kişiler, 2 Film türü, 3 Görünüm, 4 Plan; altta sabit eylem çubuğu.
 * Görünüm kod ile kurulur (XML yok); veriler [JobState]'ten 0.7 sn'de bir okunur, yalnızca değişen
 * bölümler yeniden çizilir.
 */
@UnstableApi
class MainActivity : ComponentActivity() {
    private lateinit var s: Settings
    private val main = Handler(Looper.getMainLooper())
    private lateinit var thumbs: Thumbs

    // alt çubuk
    private lateinit var statusText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var primary: TextView
    private lateinit var secondaryRow: LinearLayout

    // bölümler
    private lateinit var heroBox: LinearLayout
    private lateinit var noticeBox: LinearLayout
    private lateinit var peopleBox: LinearLayout
    private lateinit var templatesBox: LinearLayout
    private lateinit var lookBox: LinearLayout
    private lateinit var planBox: LinearLayout
    private lateinit var advancedBox: LinearLayout
    private lateinit var musicText: TextView
    private lateinit var pickedText: TextView

    private var shownPeople: List<People.Person>? = null
    private var shownThumbs: Map<Int, java.io.File>? = null
    private var shownTemplates: Triple<List<FilmTemplate>, String, TplGroup?>? = null
    private var shownPlan: Any? = null
    private var shownHero: Any? = null
    private var shownNotice: String? = null
    private var tplGroup: TplGroup? = null
    private var tplQuery: String = ""
    private var tplSearch: EditText? = null
    private var lookFor: Any? = null
    private val sample by lazy { sampleScene(dp(78)) }
    private var pendingAction: String? = null

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val action = pendingAction
        pendingAction = null
        shownNotice = null
        if (action != null && hasMediaAccess()) {
            start(action)
        } else if (action != null) {
            JobState.autoRender = false
            statusText.text = "Galeriye erişim izni verilmedi. İzin olmadan fotoğraflarını tarayamam."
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
            rebuildLook()
        }
    }

    /** Sistem fotoğraf seçicisi: Google Fotoğraflar'daki bulut öğelerini de gösterir. */
    private val mediaPicker = registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(if (Build.VERSION.SDK_INT >= 33) MediaStore.getPickImagesMaxLimit().coerceAtLeast(2) else 100),
    ) { uris ->
        if (uris.isNotEmpty()) {
            val added = Picked.add(this, uris)
            JobState.forceRescan = true
            refreshPicked()
            statusText.text = "$added yeni dosya eklendi. Arşiv yeniden taranınca filme katılabilir."
            if (JobState.pipeline != null && !JobState.working && JobState.plan != null) start(FilmService.ACTION_SCAN)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        s = SettingsStore.load(this)
        JobState.settings = s
        thumbs = Thumbs(this)
        setContentView(buildUi())
        main.post(refresh)
    }

    override fun onResume() {
        super.onResume()
        shownNotice = null // ayarlardan izin verilip dönülmüş olabilir
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        thumbs.close()
        super.onDestroy()
    }

    private fun update(n: Settings) {
        s = n
        JobState.settings = n
        SettingsStore.save(this, n)
    }

    // ================================================================== izinler

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun hasMediaAccess(): Boolean = when {
        Build.VERSION.SDK_INT >= 33 ->
            granted(Manifest.permission.READ_MEDIA_IMAGES) ||
                (Build.VERSION.SDK_INT >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))
        else -> granted(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    /** Android 14+: "Yalnızca seçilen fotoğraflar" izni — eski fotoğrafların çoğu görünmez. */
    private fun partialAccess(): Boolean = Build.VERSION.SDK_INT >= 34 &&
        !granted(Manifest.permission.READ_MEDIA_IMAGES) && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)

    private fun videoDenied(): Boolean = Build.VERSION.SDK_INT >= 33 && granted(Manifest.permission.READ_MEDIA_IMAGES) &&
        !granted(Manifest.permission.READ_MEDIA_VIDEO) && s.includeVideos

    private fun requestAll(action: String?) {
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

    private fun ensureAccessThen(action: String) {
        if (hasMediaAccess()) start(action) else requestAll(action)
    }

    private fun openAppSettings() {
        startActivity(Intent(SysSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    private fun start(action: String) {
        JobState.settings = s
        FilmService.start(this, action)
    }

    /** Kişi/şablon değişince planı (arşivi yeniden okumadan) yenile. */
    private fun replan() {
        if (JobState.working) return
        if (JobState.pipeline == null || JobState.people.isEmpty() && JobState.templates.isEmpty()) return
        ensureAccessThen(FilmService.ACTION_SCAN)
    }

    // ================================================================== yenileme döngüsü

    private val refresh = object : Runnable {
        override fun run() {
            render()
            main.postDelayed(this, 700)
        }
    }

    private fun stale(plan: Plan?) = plan != null && (
        plan.settings.selection().copy(layout = Layout.TIME, template = "") != s.selection().copy(layout = Layout.TIME, template = "") ||
            (plan.settings.template != s.template && JobState.templates.any { it.id == s.template })
        )

    private fun render() {
        val phase = JobState.phase
        val plan = JobState.plan
        val stale = stale(plan)

        statusText.text = when (phase) {
            JobState.Phase.IDLE -> "Başlamak için arşivini tarat. İlk tarama yüzleri tanıdığı için uzun sürebilir; sonrakiler hızlıdır."
            JobState.Phase.ERROR -> JobState.message
            JobState.Phase.READY -> if (stale) "Ayarlar değişti — planı yenile." else planLine(plan)
            JobState.Phase.DONE -> doneText()
            else -> JobState.message
        }
        progress.visibility = if (JobState.working) View.VISIBLE else View.GONE
        progress.isIndeterminate = JobState.progress < 0
        if (JobState.progress >= 0) progress.progress = JobState.progress

        secondaryRow.removeAllViews()
        when (phase) {
            JobState.Phase.IDLE -> {
                setPrimary("Arşivimi tara  ✦") { ensureAccessThen(FilmService.ACTION_SCAN) }
                secondary("✦ Sihirli film: tara ve kendisi yapsın") { magic() }
            }
            JobState.Phase.ERROR -> {
                if (plan != null) {
                    setPrimary("Filmi tekrar oluştur") { ensureAccessThen(FilmService.ACTION_RENDER) }
                    secondary("Yeniden tara") { ensureAccessThen(FilmService.ACTION_SCAN) }
                } else setPrimary("Arşivimi tara  ✦") { ensureAccessThen(FilmService.ACTION_SCAN) }
                if (JobState.report != null) secondary("Hata raporunu paylaş") { shareReport() }
                secondary("Ayrıntı") { showText("Durum", JobState.message) }
            }
            JobState.Phase.SCANNING, JobState.Phase.RENDERING -> {
                setPrimary("İptal", ghost = true) { JobState.autoRender = false; start(FilmService.ACTION_CANCEL) }
                if (phase == JobState.Phase.SCANNING && JobState.analysing && !JobState.stopAnalysis) {
                    secondary("Eldekilerle devam ▸") {
                        JobState.stopAnalysis = true
                        statusText.text = "Çözümlenenlerle plan yapılıyor; kalan dosyalar sonraki taramada sürer."
                    }
                }
                if (JobState.autoRender) secondaryRow.addView(text("✦ Sihirli film: plan bitince film kendiliğinden oluşturulacak", 11.5f, color = Ui.MUTED))
            }
            JobState.Phase.READY -> {
                if (stale) {
                    setPrimary("Planı yenile") { ensureAccessThen(FilmService.ACTION_SCAN) }
                    secondary("Eski planla oluştur") { ensureAccessThen(FilmService.ACTION_RENDER) }
                } else {
                    setPrimary("Filmi oluştur  ▶") { ensureAccessThen(FilmService.ACTION_RENDER) }
                    secondary("✦ Sihirli film") { magic() }
                    secondary("Planı yenile") { ensureAccessThen(FilmService.ACTION_SCAN) }
                }
            }
            JobState.Phase.DONE -> {
                setPrimary("Filmi izle  ▶") { watch() }
                secondary("Paylaş") { share() }
                secondary("Yeniden oluştur") { ensureAccessThen(FilmService.ACTION_RENDER) }
                secondary("Yeni plan") { ensureAccessThen(FilmService.ACTION_SCAN) }
            }
        }
        refreshNotices()
        refreshHero(plan)
        refreshPeople()
        refreshTemplates()
        refreshPlan(plan)
        if (lookFor != (plan to JobState.templates)) rebuildLook()
    }

    private fun planLine(p: Plan?): String {
        p ?: return ""
        val st = p.stats
        val v = if (st.selectedVideos > 0) " + ${st.selectedVideos} video" else ""
        return "${p.production?.template?.title ?: "Film"} · ${st.selectedPhotos} fotoğraf$v · ≈ ${Chapters.timestamp(p.totalMs)} · ${s.format.desc}"
    }

    private fun setPrimary(label: String, ghost: Boolean = false, onClick: () -> Unit) {
        primary.text = label
        primary.background = if (ghost) Ui.rounded(Ui.SURFACE2, dp(26).toFloat()) else Ui.gradient(dp(26).toFloat())
        primary.setOnClickListener { onClick() }
    }

    private fun secondary(label: String, onClick: () -> Unit) {
        secondaryRow.addView(TextView(this).apply {
            text = label
            textSize = 13.5f
            setTextColor(Ui.TEXT)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = Ui.rounded(Ui.SURFACE2, dp(18).toFloat())
            setOnClickListener { onClick() }
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })
    }

    // ================================================================== üst bölüm

    private fun refreshHero(plan: Plan?) {
        val key = plan?.stats to JobState.people.size
        if (key == shownHero) return
        shownHero = key
        heroBox.removeAllViews()
        val st = plan?.stats
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            background = Ui.gradient(dp(22).toFloat(), Color.rgb(92, 54, 230), Color.rgb(160, 70, 220), Color.rgb(0, 160, 190))
        }
        card.addView(text("Aile Filmi Stüdyosu", 13f, color = Color.argb(220, 255, 255, 255)).apply { letterSpacing = 0.12f })
        if (st == null) {
            card.addView(text("Yüzleri tanıyan, anılarından film yapan stüdyo", 22f, bold = true, color = Color.WHITE))
            card.addView(text("Tüm galeri, WhatsApp ve İndirilenler taranır · her şey telefonunda işlenir, internet izni yok", 13f, color = Color.argb(220, 255, 255, 255)))
        } else {
            val years = st.scannedYears.keys
            val span = if (years.isEmpty()) "" else if (years.first() == years.last()) "${years.first()}" else "${years.first()}–${years.last()}"
            card.addView(text("${fmt(st.found)} dosya · $span", 24f, bold = true, color = Color.WHITE))
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, 0) }
            fun stat(n: String, l: String) = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(n, 20f, bold = true, color = Color.WHITE))
                addView(text(l, 11.5f, color = Color.argb(210, 255, 255, 255)))
            }
            row.addView(stat("${st.people}", "kişi tanındı"), LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(stat(fmt(st.eligible), "aile karesi"), LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(stat("${JobState.templates.size}", "film türü"), LinearLayout.LayoutParams(0, -2, 1f))
            card.addView(row)
        }
        heroBox.addView(card)
    }

    private fun refreshNotices() {
        val notes = ArrayList<Triple<String, String, List<Pair<String, () -> Unit>>>>()
        if (partialAccess()) {
            notes += Triple(
                "Yalnızca seçtiğin fotoğraflara izin verilmiş",
                "Bu yüzden 2023-2024 gibi eski fotoğrafların taranamıyor. \"Tüm fotoğraflara izin ver\"i seç: Ayarlar → İzinler → Fotoğraflar ve videolar → Her zaman tümüne izin ver.",
                listOf("İzni yeniden iste" to { requestAll(null) }, "Ayarları aç" to { openAppSettings() }),
            )
        } else if (videoDenied()) {
            notes += Triple("Videolara izin verilmemiş", "Video kolajları ve videolu filmler için videolara da izin ver.", listOf("Ayarları aç" to { openAppSettings() }))
        }
        JobState.faceNote?.let { notes += Triple("Yüz tanıma", it, emptyList()) }
        val findings = JobState.diagnosis?.findings().orEmpty()
        if (findings.isNotEmpty()) {
            val more = if (findings.size > 3) "\n… ve ${findings.size - 3} bulgu daha (raporda)" else ""
            notes += Triple(
                "Arşiv taraması: dikkat edilecekler",
                findings.take(3).joinToString("\n") { "• $it" } + more,
                listOf("Arşiv raporu" to { archiveReport() }, "Buluttan ekle" to { pickFromCloud() }),
            )
        } else missingYearsHint()?.let { notes += Triple("Bazı yıllar eksik görünüyor", it, listOf("Buluttan ekle" to { pickFromCloud() })) }
        val key = notes.joinToString("|") { it.first + it.second }
        if (key == shownNotice) return
        shownNotice = key
        noticeBox.removeAllViews()
        for ((title, body, actions) in notes) {
            val c = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
                background = Ui.rounded(Color.rgb(46, 36, 20), dp(16).toFloat(), dp(1), Color.rgb(120, 90, 40))
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
            }
            c.addView(text("⚠  $title", 15f, bold = true, color = Ui.WARN))
            c.addView(text(body, 13f, color = Ui.TEXT))
            if (actions.isNotEmpty()) {
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
                for ((l, a) in actions) row.addView(chip(this, l, true, ::dp) { a() })
                c.addView(row)
            }
            noticeBox.addView(c)
        }
    }

    /** Taranan yıllar arasında hiç fotoğrafı olmayan yıl varsa uyarı. */
    private fun missingYearsHint(): String? {
        val y = JobState.plan?.stats?.scannedYears ?: return null
        if (y.size < 2) return null
        val now = Templates.yearOf(System.currentTimeMillis(), TimeZone.getDefault())
        val range = (y.keys.first()..minOf(y.keys.last(), now))
        val med = y.values.sorted()[y.size / 2]
        val missing = range.filter { (y[it] ?: 0) < maxOf(5, med / 20) }
        if (missing.isEmpty()) return null
        return "${missing.joinToString(", ")} yılından telefonda (neredeyse) hiç fotoğraf bulunamadı. Bu yılların fotoğrafları yalnızca Google Fotoğraflar bulutundaysa: " +
            "\"Buluttan ekle\" ile seç ya da Google Fotoğraflar'da o yılı seçip \"İndir\" de; inenler otomatik taranır."
    }

    // ================================================================== 1 · kişiler

    private fun refreshPeople() {
        val people = JobState.people
        if (people === shownPeople && JobState.faceThumbs === shownThumbs) return
        shownPeople = people
        shownThumbs = JobState.faceThumbs
        peopleBox.removeAllViews()
        if (people.isEmpty()) {
            peopleBox.addView(emptyHint("Arşiv tarandıktan sonra fotoğraflarında en çok görünen yüzler burada çıkar. Kızlarını ve aileni seç; filme yalnızca onların olduğu kareler girer, yabancılar elenir."))
            return
        }
        val visible = people.filter { !it.hidden }
        val sel = visible.count { it.selected }
        peopleBox.addView(text("$sel kişi seçili · dokun: seç / bırak · basılı tut: ad, doğum günü, birleştir", 12.5f, color = Ui.MUTED))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, dp(4)) }
        for (p in visible.take(40)) row.addView(personCell(p, 74))
        if (visible.size > 40 || people.any { it.hidden }) {
            row.addView(TextView(this).apply {
                text = "Tümü\n${people.size}"
                gravity = Gravity.CENTER
                setTextColor(Ui.TEXT)
                textSize = 13f
                background = Ui.oval(Ui.SURFACE2)
                setOnClickListener { allPeopleDialog() }
            }, LinearLayout.LayoutParams(dp(74), dp(74)).apply { topMargin = dp(0); leftMargin = dp(6) })
        }
        peopleBox.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) })
        // birleştirme önerisi: seçili ve adlı kişiye benzeyen, hiç birlikte görünmeyen biri
        val target = visible.firstOrNull { it.selected && it.name.isNotBlank() }
        val sug = target?.let { People.suggestions(it, people, 1).firstOrNull() }
        if (target != null && sug != null && sug.second < 0.62f && !sug.first.selected) {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = Ui.rounded(Ui.SURFACE2, dp(14).toFloat())
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
            }
            val av = Avatar(this, dp(44)).also { it.setSelectedLook(false); thumbs.file(it.image, JobState.faceThumbs[sug.first.id], true) }
            box.addView(av, LinearLayout.LayoutParams(dp(44), dp(44)))
            box.addView(text("  Bu da ${target.name} mı? (küçüklüğü olabilir)", 13.5f, color = Ui.TEXT), LinearLayout.LayoutParams(0, -2, 1f))
            box.addView(chip(this, "Evet", true, ::dp) { mergePeople(target, sug.first) })
            box.addView(chip(this, "Hayır", false, ::dp) { box.visibility = View.GONE })
            peopleBox.addView(box)
        }
    }

    private fun personCell(p: People.Person, size: Int): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(4), 0, dp(4), 0)
        }
        val av = Avatar(this, dp(size))
        av.setSelectedLook(p.selected)
        thumbs.file(av.image, JobState.faceThumbs[p.id], true)
        box.addView(av, LinearLayout.LayoutParams(dp(size), dp(size)))
        box.addView(text(p.label, 12.5f, bold = p.selected, color = if (p.selected) Ui.TEXT else Ui.MUTED).apply {
            gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(dp(size + 6), -2))
        box.addView(text(ageOrCount(p), 10.5f, color = Ui.MUTED).apply { gravity = Gravity.CENTER; maxLines = 1 }, LinearLayout.LayoutParams(dp(size + 6), -2))
        box.setOnClickListener { savePerson(p, selected = !p.selected) }
        box.setOnLongClickListener { editPerson(p); true }
        return box
    }

    private fun ageOrCount(p: People.Person): String {
        if (p.birthMs >= 0) {
            val age = Templates.ageYears(p.birthMs, System.currentTimeMillis(), TimeZone.getDefault())
            return "$age · ${p.count}"
        }
        val tz = TimeZone.getDefault()
        val years = if (p.firstMs >= 0) {
            val a = Templates.yearOf(p.firstMs, tz)
            val b = Templates.yearOf(p.lastMs, tz)
            if (a == b) "$a" else "'${a % 100}–'${b % 100}"
        } else ""
        return "${p.count} · $years"
    }

    private fun savePerson(p: People.Person, name: String = p.name, birthMs: Long = p.birthMs, selected: Boolean = p.selected, hidden: Boolean = p.hidden) {
        val list = People.update(PeopleStore.load(this), p, name, birthMs, selected, hidden)
        PeopleStore.save(this, list)
        JobState.people = JobState.people.map { if (it.id == p.id) it.copy(name = name, birthMs = birthMs, selected = selected && !hidden, hidden = hidden) else it }
        replan()
    }

    private fun mergePeople(target: People.Person, other: People.Person) {
        PeopleStore.save(this, People.merge(PeopleStore.load(this), target, other))
        JobState.people = JobState.people.filter { it.id != other.id }.map {
            if (it.id == target.id) it.copy(clusters = it.clusters + other.clusters) else it
        }
        statusText.text = "${other.label}, ${target.label} ile birleştirildi."
        replan()
    }

    private fun editPerson(p: People.Person) {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(18), dp(22), dp(4)) }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val av = Avatar(this, dp(64)).also { it.setSelectedLook(p.selected); thumbs.file(it.image, JobState.faceThumbs[p.id], true) }
        head.addView(av, LinearLayout.LayoutParams(dp(64), dp(64)))
        head.addView(text("   ${p.count} kare · ${p.clusters.size} yüz grubu", 13f, color = Ui.MUTED))
        col.addView(head)
        val name = EditText(this).apply {
            hint = "Ad (ör. Elif)"; setText(p.name); setSingleLine(); setTextColor(Ui.TEXT); setHintTextColor(Ui.MUTED)
        }
        col.addView(name)
        var birth = p.birthMs
        val birthBtn = chip(this, "", false, ::dp) {}
        fun label() {
            birthBtn.text = if (birth >= 0) "🎂  Doğum: ${Chapters.dateLabel(birth)}" else "🎂  Doğum tarihi ekle (yaş yaş filmler açılır)"
        }
        label()
        birthBtn.setOnClickListener {
            val c = java.util.Calendar.getInstance().apply { if (birth >= 0) timeInMillis = birth else if (p.firstMs >= 0) timeInMillis = p.firstMs }
            DatePickerDialog(this, { _, y, m, d ->
                birth = java.util.Calendar.getInstance().apply { clear(); set(y, m, d, 12, 0) }.timeInMillis
                label()
            }, c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH), c.get(java.util.Calendar.DAY_OF_MONTH)).show()
        }
        col.addView(birthBtn)
        var dialog: AlertDialog? = null
        val sug = People.suggestions(p, JobState.people)
        if (sug.isNotEmpty()) {
            col.addView(text("Bu da ${p.name.ifBlank { "bu kişi" }} olabilir mi? (hiç birlikte görünmüyorlar)", 13f, bold = true, color = Ui.TEXT).apply { setPadding(0, dp(12), 0, dp(4)) })
            col.addView(text("Çocukların bebeklik ve büyüklük yüzleri ayrı çıkabilir. Aynı kişiyse dokun, birleşsin.", 11.5f, color = Ui.MUTED))
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, 0) }
            for ((q, _) in sug) {
                val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(4), 0, dp(4), 0) }
                val a = Avatar(this, dp(54)).also { it.setSelectedLook(false); thumbs.file(it.image, JobState.faceThumbs[q.id], true) }
                cell.addView(a, LinearLayout.LayoutParams(dp(54), dp(54)))
                cell.addView(text(q.label, 10.5f, color = Ui.MUTED).apply { maxLines = 1; gravity = Gravity.CENTER }, LinearLayout.LayoutParams(dp(60), -2))
                cell.setOnClickListener {
                    AlertDialog.Builder(this)
                        .setMessage("${q.label} ile ${p.label} aynı kişi mi? Birleştirilsin mi?")
                        .setPositiveButton("Birleştir") { _, _ ->
                            val n = name.text.toString().trim()
                            val target = if (n != p.name || birth != p.birthMs) p.copy(name = n, birthMs = birth) else p
                            mergePeople(target, q)
                            dialog?.dismiss()
                        }
                        .setNegativeButton("Hayır", null).show()
                }
                row.addView(cell)
            }
            col.addView(HorizontalScrollView(this).apply { addView(row) })
        }
        dialog = AlertDialog.Builder(this)
            .setTitle(if (p.name.isBlank()) "Bu kim?" else p.name)
            .setView(ScrollView(this).apply { addView(col) })
            .setPositiveButton("Kaydet ve seç") { _, _ -> savePerson(p, name.text.toString().trim(), birth, true, false) }
            .setNeutralButton(if (p.hidden) "Gizlemeyi kaldır" else "Yabancı — gizle") { _, _ ->
                if (p.hidden) savePerson(p, p.name, p.birthMs, false, false) else savePerson(p, p.name, p.birthMs, false, true)
            }
            .setNegativeButton("Vazgeç", null)
            .show()
    }

    private fun allPeopleDialog() {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(12), dp(12), dp(12)) }
        var dialog: AlertDialog? = null
        fun grid(list: List<People.Person>) {
            var row: LinearLayout? = null
            list.forEachIndexed { i, p ->
                if (i % 4 == 0) {
                    row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, dp(6)) }
                    col.addView(row)
                }
                val cell = personCell(p, 62)
                cell.setOnClickListener { savePerson(p, selected = !p.selected); dialog?.dismiss() }
                cell.setOnLongClickListener { dialog?.dismiss(); editPerson(p); true }
                row!!.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
            }
            val rest = (4 - list.size % 4) % 4
            repeat(rest) { row?.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f)) }
        }
        val people = JobState.people
        grid(people.filter { !it.hidden })
        val hidden = people.filter { it.hidden }
        if (hidden.isNotEmpty()) {
            col.addView(text("Gizlenenler (basılı tut: geri al)", 13f, bold = true, color = Ui.MUTED).apply { setPadding(dp(4), dp(14), 0, dp(4)) })
            grid(hidden)
        }
        dialog = AlertDialog.Builder(this).setTitle("Tüm kişiler (${people.size})").setView(ScrollView(this).apply { addView(col) })
            .setPositiveButton("Kapat", null).show()
    }

    // ================================================================== 2 · film türü

    private fun refreshTemplates() {
        val list = JobState.templates
        if (shownTemplates?.first === list && shownTemplates?.second == s.template && shownTemplates?.third == tplGroup) return
        shownTemplates = Triple(list, s.template, tplGroup)
        // arama kutusu yeniden kurulmaz (klavye kapanmasın); yalnızca altındaki kartlar
        val search = tplSearch ?: EditText(this).apply {
            hint = "🔍  Film türü ara: doğum günü, 2016, deniz, Elif…"
            setHintTextColor(Ui.MUTED)
            setTextColor(Ui.TEXT)
            textSize = 14f
            isSingleLine = true
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = Ui.rounded(Ui.SURFACE2, dp(14).toFloat())
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(e: android.text.Editable?) {
                    tplQuery = e?.toString().orEmpty().trim()
                    shownTemplates = null
                    refreshTemplates()
                }
                override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            })
        }.also { tplSearch = it }
        (search.parent as? ViewGroup)?.removeView(search)
        templatesBox.removeAllViews()
        if (list.isEmpty()) {
            templatesBox.addView(emptyHint("Tarama bitince arşivine ve seçtiğin kişilere göre onlarca film türü burada kapaklarıyla çıkar: \"Elif'in hikâyesi\", \"Doğum günleri\", \"Bayramlar\", \"Yaz tatilleri\", \"2023 özeti\", 5-6 saniyelik video kolajları…"))
            return
        }
        val current = list.firstOrNull { it.id == s.template }?.id ?: list.first().id
        templatesBox.addView(search, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        chips.addView(chip(this, "Tümü · ${list.size}", tplGroup == null, ::dp) { tplGroup = null; shownTemplates = null })
        for (g in TplGroup.values()) {
            val n = list.count { it.group == g }
            if (n == 0) continue
            chips.addView(chip(this, "${g.tr.substringBefore(" (")} · $n", tplGroup == g, ::dp) { tplGroup = g; shownTemplates = null })
        }
        templatesBox.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
        val tr = java.util.Locale("tr")
        val q = tplQuery.lowercase(tr)
        val items = list.filter { (tplGroup == null || it.group == tplGroup) && (q.isEmpty() || "${it.title} ${it.desc}".lowercase(tr).contains(q)) }
        if (items.isEmpty()) templatesBox.addView(emptyHint("\"$tplQuery\" ile eşleşen film türü yok."))
        // seçili olan en üstte
        val ordered = items.sortedByDescending { it.id == current }
        var row: LinearLayout? = null
        ordered.forEachIndexed { i, t ->
            if (i % 2 == 0) {
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                templatesBox.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
            }
            row!!.addView(templateCard(t, t.id == current), LinearLayout.LayoutParams(0, dp(176), 1f).apply {
                if (i % 2 == 0) rightMargin = dp(5) else leftMargin = dp(5)
            })
        }
        if (ordered.size % 2 == 1) row?.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f).apply { leftMargin = dp(5) })
    }

    private fun templateCard(t: FilmTemplate, on: Boolean): View {
        val radius = dp(18).toFloat()
        val f = FrameLayout(this)
        f.background = Ui.rounded(Ui.SURFACE2, radius)
        Ui.clipRound(f, radius)
        val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        f.addView(img, FrameLayout.LayoutParams(-1, -1))
        thumbs.clip(img, t.cover, 420)
        f.addView(View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.argb(30, 0, 0, 0), Color.argb(70, 0, 0, 0), Color.argb(235, 8, 8, 12)))
        }, FrameLayout.LayoutParams(-1, -1))
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(12), dp(11)) }
        texts.addView(text(t.title, 14.5f, bold = true, color = Color.WHITE).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setShadowLayer(6f, 0f, 1f, Color.BLACK) })
        texts.addView(text(t.desc, 11f, color = Color.argb(215, 255, 255, 255)).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
        f.addView(texts, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        val counts = buildList {
            if (t.photos > 0) add("${t.photos} 📷")
            if (t.videos > 0) add("${t.videos} 🎬")
        }.joinToString("  ")
        f.addView(text(counts, 10.5f, bold = true, color = Color.WHITE).apply {
            setPadding(dp(8), dp(3), dp(8), dp(3)); background = Ui.rounded(Color.argb(150, 0, 0, 0), dp(10).toFloat())
        }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(8), dp(8), 0) })
        if (on) {
            f.foreground = GradientDrawable().apply { cornerRadius = radius; setStroke(dp(3), Color.rgb(160, 124, 255)) }
            f.addView(text("✓ Seçili", 11f, bold = true, color = Color.WHITE).apply {
                setPadding(dp(9), dp(3), dp(9), dp(3)); background = Ui.gradient(dp(10).toFloat())
            }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(dp(8), dp(8), 0, 0) })
        }
        f.setOnClickListener {
            if (s.template != t.id) {
                update(s.copy(template = t.id))
                shownTemplates = null
                replan()
            }
        }
        return f
    }

    // ================================================================== 3 · görünüm

    private fun rebuildLook() {
        lookFor = JobState.plan to JobState.templates
        lookBox.removeAllViews()
        val hero = JobState.plan?.chapters?.flatMap { it.clips }?.filter { !it.isVideo }?.maxByOrNull { it.score }
            ?: JobState.templates.firstOrNull()?.cover

        sub(lookBox, "Biçim")
        val fr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (f in VideoFormat.values()) fr.addView(formatTile(f), LinearLayout.LayoutParams(0, dp(112), 1f).apply { rightMargin = if (f != VideoFormat.SQUARE) dp(8) else 0 })
        lookBox.addView(fr)

        sub(lookBox, "Filtre")
        val lr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (l in Look.values()) lr.addView(lookTile(l, hero), LinearLayout.LayoutParams(dp(84), -2).apply { rightMargin = dp(8) })
        lookBox.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(lr) })

        sub(lookBox, "Yazı stili")
        chipRow(lookBox, TitleStyle.values().map { it.tr to it }, s.titleStyle) { update(s.copy(titleStyle = it)) }
        lookBox.addView(text("Başlıklar, bölüm kartları, kapak ve alt yazılar bu stille yazılır.", 11.5f, color = Ui.MUTED))

        sub(lookBox, "Film süresi")
        chipRow(lookBox, listOf("Otomatik" to 0, "1 dk" to 1, "3 dk" to 3, "5 dk" to 5, "10 dk" to 10, "20 dk" to 20, "30 dk" to 30), s.minutes) { update(s.copy(minutes = it)) }
        lookBox.addView(text("Süre seçilirse fotoğraf sayısı ona göre ayarlanır; yıllar yine eşit pay alır.", 11.5f, color = Ui.MUTED))

        sub(lookBox, "Geçişler")
        chipRow(lookBox, listOf("Zarif" to TransitionStyle.ELEGANT, "Dinamik" to TransitionStyle.DYNAMIC, "Klasik" to TransitionStyle.CLASSIC), s.transitions) { update(s.copy(transitions = it)) }
        lookBox.addView(text(
            when (s.transitions) {
                TransitionStyle.ELEGANT -> "Yumuşak çapraz geçiş, bulanık yakınlaşma, ışık sızması"
                TransitionStyle.DYNAMIC -> "Kayma, silme, iris açılışı, hızlı yakınlaşma"
                TransitionStyle.CLASSIC -> "Sade çapraz geçiş, bölümlerde siyaha kararma"
            } + " · kesmeler müziğin vuruşuna oturur",
            11.5f, color = Ui.MUTED,
        ))

        sub(lookBox, "Müzik")
        chipRow(lookBox, listOf("Otomatik" to MusicMode.AUTO, "Kendi müziğim" to MusicMode.OWN, "Müziksiz" to MusicMode.NONE), s.music) {
            if (it == MusicMode.OWN && s.ownMusicUri.isEmpty()) musicPicker.launch(arrayOf("audio/*")) else update(s.copy(music = it))
        }
        musicText = text(
            when {
                s.music == MusicMode.OWN && s.ownMusicUri.isNotEmpty() -> "♪ " + (Uri.parse(s.ownMusicUri).lastPathSegment?.substringAfterLast('/') ?: "seçilen dosya") + "  ·  değiştirmek için \"Kendi müziğim\"e tekrar dokun"
                s.music == MusicMode.AUTO -> "Özgün besteler, bölümün havasına göre (neşeli, duygusal, huzurlu, nostaljik); YouTube'da telif sorunu çıkmaz."
                else -> "Videoların kendi sesleri korunur."
            },
            11.5f, color = Ui.MUTED,
        )
        lookBox.addView(musicText)

        sub(lookBox, "Tempo ve kalite")
        chipRow(lookBox, listOf("Hızlı · 3 sn" to 3, "Normal · 4 sn" to 4, "Sakin · 6 sn" to 6), s.photoSec) { update(s.copy(photoSec = it)) }
        chipRow(lookBox, listOf("1080p" to 1080, "4K" to 2160), s.height) { update(s.copy(height = it)) }
        if (s.format == VideoFormat.LANDSCAPE) toggle(lookBox, "Sinema bantları (2.39:1)", s.letterbox) { update(s.copy(letterbox = it)) }
    }

    private fun formatTile(f: VideoFormat): View {
        val on = s.format == f
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(10), dp(6), dp(10))
            background = if (on) Ui.rounded(Color.rgb(44, 34, 78), dp(16).toFloat(), dp(2), Color.rgb(160, 124, 255)) else Ui.rounded(Ui.SURFACE2, dp(16).toFloat())
        }
        val k = 40f / maxOf(f.w, f.h)
        val shape = View(this).apply { background = if (on) Ui.gradient(dp(5).toFloat()) else Ui.rounded(Color.TRANSPARENT, dp(5).toFloat(), dp(2), Ui.MUTED) }
        box.addView(shape, LinearLayout.LayoutParams(dp((f.w * k).toInt()), dp((f.h * k).toInt())))
        box.addView(text(f.desc, 12.5f, bold = true, color = if (on) Ui.TEXT else Ui.MUTED).apply { gravity = Gravity.CENTER; setPadding(0, dp(6), 0, 0) })
        box.addView(text(f.tr, 10f, color = Ui.MUTED).apply { gravity = Gravity.CENTER; maxLines = 2 })
        box.setOnClickListener { update(s.copy(format = f)); rebuildLook() }
        return box
    }

    private fun lookTile(l: Look, hero: Clip?): View {
        val on = s.look == l
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val frame = FrameLayout(this).apply {
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = if (on) Ui.gradient(dp(16).toFloat()) else Ui.rounded(Color.TRANSPARENT, dp(16).toFloat())
        }
        val img = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            colorFilter = Ui.lookFilter(l)
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Color.rgb(220, 150, 110), Color.rgb(90, 130, 200)))
        }
        Ui.clipRound(img, dp(13).toFloat())
        if (hero != null) thumbs.clip(img, hero, 240) else img.setImageBitmap(sample)
        frame.addView(img, FrameLayout.LayoutParams(dp(78), dp(78)))
        box.addView(frame)
        box.addView(text(l.tr, 12f, bold = on, color = if (on) Ui.TEXT else Ui.MUTED).apply { gravity = Gravity.CENTER })
        box.setOnClickListener { update(s.copy(look = l)); rebuildLook() }
        return box
    }

    // ================================================================== 4 · plan

    private fun refreshPlan(plan: Plan?) {
        val key = Triple(plan, s.excludedYears, JobState.phase == JobState.Phase.DONE)
        if (key == shownPlan) return
        shownPlan = key
        planBox.removeAllViews()
        if (plan == null) {
            planBox.addView(emptyHint("Plan hazır olunca bölümler, süre ve yıl yıl hangi fotoğrafların bulunduğu burada görünür."))
            return
        }
        val st = plan.stats
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun stat(n: String, l: String) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = Ui.rounded(Ui.SURFACE2, dp(14).toFloat())
            addView(text(n, 18f, bold = true, color = Ui.TEXT))
            addView(text(l, 11f, color = Ui.MUTED))
        }
        head.addView(stat("${st.selectedPhotos}", "fotoğraf"), LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })
        head.addView(stat("${st.selectedVideos}", "video"), LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })
        head.addView(stat(Chapters.timestamp(plan.totalMs), "süre"), LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })
        head.addView(stat("${plan.chapters.size}", "bölüm"), LinearLayout.LayoutParams(0, -2, 1f))
        planBox.addView(head)

        plan.production?.let { planBox.addView(text("🎬  ${it.template.title} — \"${plan.settings.title}\"", 14f, bold = true, color = Ui.TEXT).apply { setPadding(0, dp(12), 0, 0) }) }
        val sel = JobState.people.filter { it.selected }
        if (sel.isNotEmpty()) planBox.addView(text("Kişiler: ${sel.joinToString(", ") { it.label }}", 12.5f, color = Ui.MUTED))

        // bölümler
        sub(planBox, "Bölümler")
        plan.chapters.forEachIndexed { i, ch ->
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(3), 0, dp(3)) }
            r.addView(text("${i + 1}", 12f, bold = true, color = Color.WHITE).apply {
                gravity = Gravity.CENTER; background = Ui.ovalGradient()
            }, LinearLayout.LayoutParams(dp(24), dp(24)))
            r.addView(text("  ${ch.title}", 13.5f, color = Ui.TEXT).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f))
            r.addView(text("${ch.clips.size} anı · ${ch.mood.tr}", 11.5f, color = Ui.MUTED))
            planBox.addView(r)
        }

        // yıllar: tanı + seçim
        sub(planBox, "Yıllar")
        planBox.addView(text("Çubuk: telefonda bulunan fotoğraflar · renkli kısım: seçili kişilerin olduğu kareler · sayı: filme girenler. Dokunarak yılı çıkar/ekle.", 11.5f, color = Ui.MUTED))
        val years = (st.scannedYears.keys + st.familyYears.keys + st.yearCounts.keys).toSortedSet()
        val maxN = (st.scannedYears.values.maxOrNull() ?: 1).coerceAtLeast(1)
        for (y in years) {
            val excluded = y in s.excludedYears
            val n = st.scannedYears[y] ?: 0
            val fam = st.familyYears[y] ?: 0
            val inFilm = st.chosenYears[y] ?: 0
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
                alpha = if (excluded) 0.4f else 1f
            }
            r.addView(text("$y", 13.5f, bold = true, color = Ui.TEXT), LinearLayout.LayoutParams(dp(48), -2))
            val bar = FrameLayout(this).apply { background = Ui.rounded(Ui.SURFACE2, dp(5).toFloat()) }
            val total = View(this).apply { background = Ui.rounded(Ui.LINE, dp(5).toFloat()) }
            val famBar = View(this).apply { background = Ui.gradient(dp(5).toFloat()) }
            bar.addView(total, FrameLayout.LayoutParams(0, -1))
            bar.addView(famBar, FrameLayout.LayoutParams(0, -1))
            bar.post {
                total.layoutParams = FrameLayout.LayoutParams((bar.width * n / maxN.toFloat()).toInt().coerceAtLeast(if (n > 0) dp(3) else 0), -1)
                famBar.layoutParams = FrameLayout.LayoutParams((bar.width * fam / maxN.toFloat()).toInt().coerceAtLeast(if (fam > 0) dp(3) else 0), -1)
                total.requestLayout(); famBar.requestLayout()
            }
            r.addView(bar, LinearLayout.LayoutParams(0, dp(12), 1f))
            r.addView(text(if (excluded) "çıkarıldı" else "  ${fmt(n)} · ${fmt(fam)} · $inFilm", 11.5f, color = Ui.MUTED).apply { gravity = Gravity.END }, LinearLayout.LayoutParams(dp(118), -2))
            r.setOnClickListener {
                val next = if (excluded) s.excludedYears - y else s.excludedYears + y
                if (years.all { it in next }) statusText.text = "En az bir yıl seçili kalmalı."
                else {
                    update(s.copy(excludedYears = next))
                    shownPlan = null
                }
            }
            planBox.addView(r)
        }

        JobState.diagnosis?.let { d ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, 0) }
            row.addView(chip(this, "📋 Arşiv raporu: hangi yıl neden eksik?", true, ::dp) { archiveReport() })
            planBox.addView(row)
            if (d.pending > 0) planBox.addView(text("${fmt(d.pending)} dosya henüz çözümlenmedi; \"Planı yenile\" kaldığı yerden sürdürür.", 11.5f, color = Ui.WARN))
        }

        sub(planBox, "Neler elendi")
        planBox.addView(text(
            buildString {
                if (st.strangers > 0) append("${fmt(st.strangers)} kare yabancı ya da seçili kişi yok · ")
                append("${fmt(st.blurry)} bulanık/karanlık · ${fmt(st.duplicates)} benzer kare · ${fmt(st.junk)} belge/ekran görüntüsü")
                if (st.unreadable > 0) append(" · ${st.unreadable} okunamadı")
                if (st.droppedVideos > 0) append(" · ${st.droppedVideos} çok kısa video")
            },
            12f, color = Ui.MUTED,
        ))
        if (st.byCategory.isNotEmpty()) {
            sub(planBox, "Kategoriler")
            planBox.addView(text(st.byCategory.entries.sortedByDescending { it.value }.joinToString("  ·  ") { "${it.key.tr} ${it.value}" }, 12f, color = Ui.MUTED))
        }
    }

    // ================================================================== gelişmiş

    private fun buildAdvanced() {
        val b = advancedBox
        sub(b, "Film başlığı")
        b.addView(EditText(this).apply {
            setText(s.title); setSingleLine(); textSize = 16f; setTextColor(Ui.TEXT); setHintTextColor(Ui.MUTED)
            hint = "Boş ya da varsayılan bırakılırsa film türünün adı"
            background = Ui.rounded(Ui.SURFACE2, dp(12).toFloat())
            setPadding(dp(14), dp(12), dp(14), dp(12))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(e: android.text.Editable?) { update(s.copy(title = e?.toString().orEmpty())) }
                override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            })
        })
        sub(b, "Fotoğraf sayısı")
        chipRow(b, listOf("Otomatik" to 0, "100" to 100, "200" to 200, "400" to 400, "Hepsi" to -1), s.targetCount) { update(s.copy(targetCount = it)) }

        sub(b, "Videolar")
        toggle(b, "Videoları da kat", s.includeVideos) { update(s.copy(includeVideos = it)) }
        chipRow(b, listOf("En çok 5 sn" to 5, "10 sn" to 10, "20 sn" to 20), s.maxVideoSec) { update(s.copy(maxVideoSec = it)) }

        sub(b, "Taranacak yerler")
        toggle(b, "WhatsApp, Telegram, Instagram klasörleri (eski aile fotoğrafları çoğu zaman buradadır)", s.includeMessaging) { update(s.copy(includeMessaging = it)) }
        toggle(b, "Ekran görüntülerini hariç tut", s.excludeScreenshots) { update(s.copy(excludeScreenshots = it)) }
        toggle(b, "Ailenin olduğu günlerden birkaç kişisiz \"ortam\" karesi (pasta, manzara)", s.contextShots) { update(s.copy(contextShots = it)) }
        b.addView(text("İndirilenler, Google Takeout, Bluetooth ve tüm kamera klasörleri her zaman taranır. Dosya adındaki tarih (IMG-20230514-WA…) okunur; WhatsApp'tan gelen eski fotoğraflar doğru yıla yerleşir.", 11.5f, color = Ui.MUTED))

        sub(b, "Google Fotoğraflar (bulut)")
        b.addView(text(
            "Telefona inmiş/yedeklenmiş fotoğraflar zaten taranır. Yalnızca bulutta duranlar için Android'in seçicisini aç; Google Fotoğraflar hesabındaki öğeler orada görünür. " +
                "Google, 2025'ten beri uygulamaların bulut kitaplığını kendiliğinden okumasına izin vermiyor; tüm arşiv için Google Fotoğraflar'da seçip \"İndir\" ya da takeout.google.com.",
            11.5f, color = Ui.MUTED,
        ))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
        row.addView(chip(this, "＋ Buluttan ekle", true, ::dp) { pickFromCloud() })
        row.addView(chip(this, "Eklenenleri temizle", false, ::dp) { Picked.clear(this); JobState.forceRescan = true; refreshPicked() })
        b.addView(row)
        pickedText = text("", 12f, color = Ui.MUTED)
        b.addView(pickedText)
        refreshPicked()

        sub(b, "Kategoriler")
        val cats = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun drawCats() {
            cats.removeAllViews()
            val r1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (cat in Category.values()) {
                r1.addView(chip(this, cat.tr, cat in s.enabledCategories, ::dp) {
                    val next = if (cat in s.enabledCategories) s.enabledCategories - cat else s.enabledCategories + cat
                    if (next.isNotEmpty()) update(s.copy(enabledCategories = next))
                    drawCats()
                })
            }
            cats.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(r1) })
        }
        drawCats()
        b.addView(cats)
        b.addView(text("Önbelleği silmek istersen: Ayarlar → Uygulamalar → Aile Filmi → Depolama. Yüzler ve çözümlemeler telefonda saklanır, dışarı gönderilmez.", 11f, color = Ui.MUTED).apply { setPadding(0, dp(12), 0, 0) })
    }

    private fun pickFromCloud() {
        mediaPicker.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
    }

    private fun refreshPicked() {
        if (!::pickedText.isInitialized) return
        val n = Picked.uris(this).size
        pickedText.text = if (n == 0) "Buluttan eklenen yok." else "Buluttan eklenen: $n dosya (her taramada arşive katılır)."
    }

    // ================================================================== paylaşım

    private fun watch() {
        val uri = JobState.result?.video ?: return
        try {
            startActivity(Intent(Intent.ACTION_VIEW).apply { setDataAndType(uri, "video/mp4"); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) })
        } catch (e: Exception) {
            share()
        }
    }

    private fun share() {
        val uri = JobState.result?.video ?: return
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "Filmi paylaş"))
    }

    /** Yapay zekâ seçsin: en uygun film türü + önerilen görünüm, plan bitince film kendiliğinden oluşur. */
    private fun magic() {
        val sel = JobState.people.filter { it.selected && !it.hidden }.map { PersonInfo(it.id, it.name, it.birthMs) }
        val years = JobState.plan?.stats?.scannedYears?.count { it.value >= 20 } ?: 0
        val t = Templates.magic(JobState.templates, sel, years)
        update(s.copy(
            template = t?.id ?: s.template,
            look = if (s.look == Look.NATURAL) Look.CINEMATIC else s.look,
            transitions = TransitionStyle.ELEGANT,
            minutes = 0,
            excludedYears = emptySet(),
        ))
        shownTemplates = null
        rebuildLook()
        JobState.autoRender = true
        statusText.text = if (t != null) "✦ Yapay zekâ seçti: ${t.title}. Plan yenilenip film oluşturulacak." else "✦ Arşiv taranıyor; bitince film kendiliğinden oluşturulacak."
        ensureAccessThen(FilmService.ACTION_SCAN)
    }

    private fun archiveReport() {
        val d = JobState.diagnosis ?: return showText("Arşiv raporu", "Önce arşivi tarat.")
        val body = d.text()
        AlertDialog.Builder(this).setTitle("Arşiv raporu")
            .setMessage(body)
            .setPositiveButton("Tamam", null)
            .setNeutralButton("Kaydet ve paylaş") { _, _ ->
                try {
                    val name = "aile-filmi-arsiv-raporu-${System.currentTimeMillis() / 1000}.txt"
                    val uri = Store.save(this, Store.downloads(), name, "text/plain", "Download/AileFilmi") { it.write(body.toByteArray()) }
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, body)
                        if (uri != null) { putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                        putExtra(Intent.EXTRA_SUBJECT, "Aile Filmi arşiv raporu")
                    }, "Arşiv raporunu paylaş"))
                    statusText.text = "Rapor kaydedildi: İndirilenler/AileFilmi/$name"
                } catch (e: Exception) {
                    statusText.text = "Rapor kaydedilemedi: ${e.message}"
                }
            }
            .show()
    }

    private fun shareReport() {
        val uri = JobState.report ?: return
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"; putExtra(Intent.EXTRA_STREAM, uri); putExtra(Intent.EXTRA_SUBJECT, "Aile Filmi hata raporu")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "Hata raporunu paylaş"))
    }

    private fun doneText(): String {
        val r = JobState.result ?: return "Hazır!"
        val skip = if (r.skippedFrames > 0) " · ${r.skippedFrames} fotoğraf atlandı" else ""
        return "✨ Film hazır! ${Chapters.timestamp(r.totalMs)} · Galeri → Movies/AileFilmi · kapak Pictures/AileFilmi · YouTube metni Download/AileFilmi$skip"
    }

    private fun showText(title: String, body: String) {
        AlertDialog.Builder(this).setTitle(title).setMessage(body).setPositiveButton("Tamam", null).show()
    }

    // ================================================================== yapı taşları

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun fmt(n: Int) = String.format(java.util.Locale("tr"), "%,d", n)

    private fun text(t: String, size: Float = 15f, bold: Boolean = false, color: Int = Ui.TEXT) = TextView(this).apply {
        text = t
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setPadding(0, dp(2), 0, dp(2))
        setLineSpacing(0f, 1.12f)
    }

    private fun emptyHint(t: String) = text(t, 13f, color = Ui.MUTED).apply {
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = Ui.rounded(Ui.SURFACE2, dp(14).toFloat())
    }

    private fun sub(parent: LinearLayout, t: String) {
        parent.addView(text(t.uppercase(java.util.Locale("tr")), 11.5f, bold = true, color = Ui.MUTED).apply {
            letterSpacing = 0.1f; setPadding(0, dp(16), 0, dp(8))
        })
    }

    private fun <T> chipRow(parent: LinearLayout, options: List<Pair<String, T>>, current: T, onPick: (T) -> Unit) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun draw(cur: T) {
            row.removeAllViews()
            for ((l, v) in options) row.addView(chip(this, l, v == cur, ::dp) { onPick(v); draw(v) })
        }
        draw(current)
        parent.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) })
    }

    @Suppress("UseSwitchCompatOrMaterialCode")
    private fun toggle(parent: LinearLayout, label: String, on: Boolean, onChange: (Boolean) -> Unit) {
        parent.addView(Switch(this).apply {
            text = label
            textSize = 14f
            setTextColor(Ui.TEXT)
            isChecked = on
            setPadding(0, dp(6), 0, dp(6))
            setOnCheckedChangeListener { _, v -> onChange(v) }
        }, LinearLayout.LayoutParams(-1, -2))
    }

    /** Numaralı bölüm kartı. */
    private fun section(parent: LinearLayout, n: String, title: String, subtitle: String): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = Ui.rounded(Ui.SURFACE, dp(22).toFloat())
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) }
        }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(text(n, 14f, bold = true, color = Color.WHITE).apply { gravity = Gravity.CENTER; background = Ui.ovalGradient() }, LinearLayout.LayoutParams(dp(30), dp(30)))
        val tcol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
        tcol.addView(text(title, 18f, bold = true))
        tcol.addView(text(subtitle, 12f, color = Ui.MUTED))
        head.addView(tcol, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(head)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(12), 0, 0) }
        card.addView(body)
        parent.addView(card)
        return body
    }

    private fun buildUi(): View {
        window.statusBarColor = Ui.BG
        val root = FrameLayout(this).apply { setBackgroundColor(Ui.BG) }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(220))
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(text("✦", 22f, bold = true, color = Color.WHITE).apply { gravity = Gravity.CENTER; background = Ui.gradient(dp(12).toFloat()) }, LinearLayout.LayoutParams(dp(40), dp(40)))
        top.addView(text("  Aile Filmi", 24f, bold = true))
        col.addView(top)

        heroBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(14), 0, 0) }
        col.addView(heroBox)
        noticeBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(noticeBox)

        peopleBox = section(col, "1", "Kişiler", "Filmde kimler olsun? Yüzler otomatik tanınır")
        templatesBox = section(col, "2", "Film türü", "Arşivine göre hazırlanmış filmler")
        lookBox = section(col, "3", "Görünüm", "Biçim, filtre, geçiş ve müzik")
        rebuildLook()
        planBox = section(col, "4", "Plan", "Bölümler, süre ve yıllar")

        // gelişmiş (katlanır)
        val adv = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = Ui.rounded(Ui.SURFACE, dp(22).toFloat())
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) }
        }
        val advHead = text("⚙  Gelişmiş ayarlar  ▾", 15f, bold = true)
        advancedBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        advHead.setOnClickListener {
            val open = advancedBox.visibility != View.VISIBLE
            advancedBox.visibility = if (open) View.VISIBLE else View.GONE
            advHead.text = if (open) "⚙  Gelişmiş ayarlar  ▴" else "⚙  Gelişmiş ayarlar  ▾"
        }
        adv.addView(advHead)
        adv.addView(advancedBox)
        buildAdvanced()
        col.addView(adv)
        col.addView(text("Her şey telefonunda işlenir · uygulamanın internet izni yoktur", 11f, color = Ui.MUTED).apply { gravity = Gravity.CENTER; setPadding(0, dp(16), 0, 0) }, LinearLayout.LayoutParams(-1, -2))

        root.addView(ScrollView(this).apply { addView(col, ViewGroup.LayoutParams(-1, -2)) }, FrameLayout.LayoutParams(-1, -1))

        // sabit alt çubuk
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(14))
            background = GradientDrawable().apply {
                setColor(Color.rgb(21, 21, 26))
                cornerRadii = floatArrayOf(dp(22).toFloat(), dp(22).toFloat(), dp(22).toFloat(), dp(22).toFloat(), 0f, 0f, 0f, 0f)
                setStroke(dp(1), Ui.LINE)
            }
            elevation = dp(12).toFloat()
        }
        statusText = text("", 13f, color = Ui.TEXT).apply {
            maxLines = 4; ellipsize = TextUtils.TruncateAt.END
            setOnClickListener { showText("Durum", text.toString()) }
        }
        bar.addView(statusText)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; visibility = View.GONE
            progressTintList = android.content.res.ColorStateList.valueOf(Color.rgb(160, 124, 255))
            indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.rgb(160, 124, 255))
        }
        bar.addView(progress, LinearLayout.LayoutParams(-1, dp(10)).apply { topMargin = dp(6) })
        primary = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 16.5f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = Ui.gradient(dp(26).toFloat())
        }
        bar.addView(primary, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(10) })
        secondaryRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bar.addView(secondaryRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        root.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        return root
    }
}
