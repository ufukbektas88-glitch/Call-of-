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
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.graphics.BitmapFactory
import android.provider.MediaStore
import android.widget.Button
import android.widget.ImageView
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
    private lateinit var yearsBox: LinearLayout
    private var shownYears: Map<Int, Int>? = null
    private lateinit var peopleBox: LinearLayout
    private var shownPeople: List<People.Person>? = null
    private var showAllPeople = false
    private lateinit var templatesBox: LinearLayout
    private var shownTemplates: Pair<List<FilmTemplate>, String>? = null
    private lateinit var pickedText: TextView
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

    /** Sistem fotoğraf seçicisi: Google Fotoğraflar'daki bulut öğelerini de gösterir. */
    private val mediaPicker = registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(if (Build.VERSION.SDK_INT >= 33) MediaStore.getPickImagesMaxLimit().coerceAtLeast(2) else 100),
    ) { uris ->
        if (uris.isNotEmpty()) {
            val added = Picked.add(this, uris)
            JobState.forceRescan = true
            refreshPicked()
            statusText.text = "$added yeni dosya eklendi. Arşivi tarayınca filme katılabilir."
            if (JobState.pipeline != null && !JobState.working && JobState.plan != null) start(FilmService.ACTION_SCAN)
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
        val stale = plan != null && (
            plan.settings.selection().copy(layout = Layout.TIME, template = "") != s.selection().copy(layout = Layout.TIME, template = "") ||
                (plan.settings.template != s.template && JobState.templates.any { it.id == s.template })
            )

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
            JobState.Phase.IDLE -> {
                show(primary, "Arşivimi tara ve film planını hazırla") { ensureAccessThen(FilmService.ACTION_SCAN) }
                hide(secondary); hide(tertiary)
            }
            JobState.Phase.ERROR -> {
                if (plan != null) {
                    show(primary, "Filmi tekrar oluştur") { ensureAccessThen(FilmService.ACTION_RENDER) }
                    show(secondary, "Arşivi yeniden tara") { ensureAccessThen(FilmService.ACTION_SCAN) }
                } else {
                    show(primary, "Arşivimi tara ve film planını hazırla") { ensureAccessThen(FilmService.ACTION_SCAN) }
                    hide(secondary)
                }
                if (JobState.report != null) show(tertiary, "Hata raporunu paylaş") { shareReport() } else hide(tertiary)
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
                show(secondary, "Aynı planla yeniden oluştur") { ensureAccessThen(FilmService.ACTION_RENDER) }
                show(tertiary, "Yeni plan hazırla") { ensureAccessThen(FilmService.ACTION_SCAN) }
            }
        }
        refreshYears(plan)
        refreshPeople()
        refreshTemplates()
    }

    /** Kişi/şablon değişince planı (arşivi yeniden okumadan) yenile. */
    private fun replan() {
        if (JobState.working) return
        if (JobState.pipeline == null || JobState.people.isEmpty() && JobState.templates.isEmpty()) return
        ensureAccessThen(FilmService.ACTION_SCAN)
    }

    private fun refreshPicked() {
        val n = Picked.uris(this).size
        pickedText.text = if (n == 0) "Henüz eklenen yok." else "Seçiciden eklenen: $n dosya (her taramada arşive katılır)."
    }

    // ------------------------------------------------------------------ kişiler

    private fun refreshPeople() {
        val people = JobState.people
        if (people === shownPeople) return
        shownPeople = people
        peopleBox.removeAllViews()
        if (people.isEmpty()) {
            peopleBox.addView(
                text(
                    JobState.faceNote ?: "Arşiv tarandıktan sonra burada fotoğraflarında en çok görünen kişiler yüzleriyle listelenir. " +
                        "Kızlarını ve aileni işaretle; filme yalnızca onların olduğu kareler girer, yabancılar elenir.",
                    13f, color = Color.rgb(100, 90, 78),
                ),
            )
            return
        }
        JobState.faceNote?.let { peopleBox.addView(text(it, 13f, color = Color.rgb(160, 60, 40))) }
        val sel = people.count { it.selected }
        peopleBox.addView(
            text(
                "Dokun: filme kat / çıkar. Basılı tut: ad ve doğum tarihi ver (kişiye özel filmler açılır). " +
                    "Aynı çocuğun bebeklik ve büyüklük yüzleri ayrı çıktıysa ikisine de aynı adı ver; birleşirler.\n" +
                    "Seçili: $sel kişi",
                13f, color = Color.rgb(100, 90, 78),
            ),
        )
        val visible = people.filter { !it.hidden }.let { if (showAllPeople) it else it.take(24) }
        var row: LinearLayout? = null
        visible.forEachIndexed { i, p ->
            if (i % 3 == 0) {
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                peopleBox.addView(row)
            }
            row!!.addView(personCell(p), LinearLayout.LayoutParams(0, -2, 1f))
        }
        // satırı tamamla
        val rest = (3 - visible.size % 3) % 3
        repeat(rest) { row?.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f)) }
        val hidden = people.count { it.hidden }
        if (!showAllPeople && people.count { !it.hidden } > visible.size) {
            peopleBox.addView(Button(this).also { buttonStyle(it, false); it.text = "Tüm kişileri göster (${people.count { !it.hidden }})"; it.setOnClickListener { showAllPeople = true; shownPeople = null } })
        }
        if (hidden > 0) peopleBox.addView(text("$hidden kişi gizlendi (yabancı olarak işaretlendi).", 12f, color = Color.rgb(100, 90, 78)))
    }

    private fun personCell(p: People.Person): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            setPadding(dp(4), dp(8), dp(4), dp(8))
        }
        val img = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            val f = JobState.faceThumbs[p.id]
            if (f != null) setImageBitmap(BitmapFactory.decodeFile(f.absolutePath))
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(if (p.selected) Color.rgb(56, 142, 60) else Color.rgb(225, 218, 208))
            }
            clipToOutline = true
            alpha = if (p.selected) 1f else 0.55f
        }
        box.addView(img, LinearLayout.LayoutParams(dp(92), dp(92)))
        val years = if (p.firstMs >= 0) {
            val a = Templates.yearOf(p.firstMs, java.util.TimeZone.getDefault())
            val b = Templates.yearOf(p.lastMs, java.util.TimeZone.getDefault())
            if (a == b) " · $a" else " · $a–$b"
        } else ""
        box.addView(text((if (p.selected) "✓ " else "") + p.label, 14f, bold = p.selected).apply { gravity = android.view.Gravity.CENTER; maxLines = 1 })
        box.addView(text("${p.count} kare$years", 11f, color = Color.rgb(100, 90, 78)).apply { gravity = android.view.Gravity.CENTER })
        if (p.birthMs >= 0) box.addView(text("Doğum: ${Chapters.dateLabel(p.birthMs)}", 11f, color = Color.rgb(100, 90, 78)).apply { gravity = android.view.Gravity.CENTER })
        box.setOnClickListener { savePerson(p, selected = !p.selected) }
        box.setOnLongClickListener { editPerson(p); true }
        return box
    }

    private fun savePerson(p: People.Person, name: String = p.name, birthMs: Long = p.birthMs, selected: Boolean = p.selected, hidden: Boolean = p.hidden) {
        val list = People.update(PeopleStore.load(this), p, name, birthMs, selected, hidden)
        PeopleStore.save(this, list)
        // ekranda hemen göster, plan arkada yenilensin
        JobState.people = JobState.people.map { if (it.id == p.id) it.copy(name = name, birthMs = birthMs, selected = selected && !hidden, hidden = hidden) else it }
        replan()
    }

    private fun editPerson(p: People.Person) {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val name = EditText(this).apply { hint = "Ad (ör. Elif)"; setText(p.name); setSingleLine() }
        col.addView(name)
        var birth = p.birthMs
        val birthBtn = Button(this).also { buttonStyle(it, false) }
        fun label() {
            birthBtn.text = if (birth >= 0) "Doğum tarihi: ${Chapters.dateLabel(birth)}" else "Doğum tarihi ekle (yaş yaş filmler için)"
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
        col.addView(text("İpucu: aynı ada sahip kişiler tek kişi olarak birleşir.", 12f, color = Color.rgb(100, 90, 78)))
        AlertDialog.Builder(this)
            .setTitle(if (p.name.isBlank()) "Bu kim?" else p.name)
            .setView(col)
            .setPositiveButton("Kaydet ve filme kat") { _, _ -> savePerson(p, name.text.toString().trim(), birth, true, false) }
            .setNeutralButton("Yabancı — gizle") { _, _ -> savePerson(p, p.name, p.birthMs, false, true) }
            .setNegativeButton("Vazgeç", null)
            .show()
    }

    // ------------------------------------------------------------------ şablonlar

    private fun refreshTemplates() {
        val list = JobState.templates
        val key = list to s.template
        if (shownTemplates?.first === list && shownTemplates?.second == s.template) return
        shownTemplates = key
        templatesBox.removeAllViews()
        if (list.isEmpty()) {
            templatesBox.addView(text("Arşiv tarandıktan sonra burada arşivine ve seçtiğin kişilere göre hazırlanabilecek film türleri listelenir (ör. \"Elif'in hikâyesi: doğumdan bugüne\", \"Doğum günleri\", \"Bayramlarımız\", \"Video kolajı\").", 13f, color = Color.rgb(100, 90, 78)))
            return
        }
        templatesBox.addView(text("${list.size} film türü hazır. Birini seç; plan hemen güncellenir.", 13f, color = Color.rgb(100, 90, 78)))
        val current = list.firstOrNull { it.id == s.template }?.id ?: list.first().id
        for (g in TplGroup.values()) {
            val items = list.filter { it.group == g }
            if (items.isEmpty()) continue
            templatesBox.addView(text(g.tr, 14f, true, Color.rgb(120, 78, 30)).apply { setPadding(0, dp(10), 0, dp(2)) })
            for (t in items) {
                val counts = buildList {
                    if (t.photos > 0) add("${t.photos} fotoğraf")
                    if (t.videos > 0) add("${t.videos} video")
                }.joinToString(" · ")
                templatesBox.addView(RadioButton(this).apply {
                    text = "${t.title}\n${t.desc} · $counts"
                    textSize = 14f
                    isChecked = t.id == current
                    setPadding(dp(4), dp(6), 0, dp(6))
                    setOnClickListener {
                        if (s.template != t.id) {
                            update(s.copy(template = t.id))
                            shownTemplates = null
                            replan()
                        }
                    }
                })
            }
        }
    }

    /** Yıllar bölümü: plandaki yıl dağılımına göre onay kutuları. */
    private fun refreshYears(plan: Plan?) {
        val counts = plan?.stats?.yearCounts ?: emptyMap()
        if (counts == shownYears) return
        shownYears = counts
        yearsBox.removeAllViews()
        if (counts.isEmpty()) {
            yearsBox.addView(text("Arşiv tarandıktan sonra burada her yıl ve fotoğraf sayısı listelenir; istemediğin yılları çıkarabilirsin.", 13f, color = Color.rgb(100, 90, 78)))
            return
        }
        yearsBox.addView(text("İşaretli yıllar filme girer. Yılları karıştırmak için film türlerinden \"Karışık anılar\"ı seç.", 13f, color = Color.rgb(100, 90, 78)))
        for ((year, n) in counts) {
            check(yearsBox, "$year  ($n fotoğraf)", year !in s.excludedYears) { on ->
                val next = if (on) s.excludedYears - year else s.excludedYears + year
                if (counts.keys.all { it in next }) {
                    statusText.text = "En az bir yıl seçili kalmalı."
                    shownYears = null // kutuyu geri işaretlemek için yeniden çiz
                } else {
                    update(s.copy(excludedYears = next))
                }
            }
        }
    }

    private fun shareReport() {
        val uri = JobState.report ?: return
        startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "Aile Filmi hata raporu")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                },
                "Hata raporunu paylaş",
            ),
        )
    }

    private fun doneText(): String {
        val r = JobState.result ?: return "Hazır!"
        val skip = if (r.skippedFrames > 0) "\n(${r.skippedFrames} fotoğraf işlenemediği için atlandı.)" else ""
        val enc = if (r.encoder.isNotEmpty()) "\nKodlayıcı: ${r.encoder}" else ""
        return "Film hazır! Süre: ${Chapters.timestamp(r.totalMs)}\n" +
            "• Film: Galeri → Movies/AileFilmi\n• Kapak: Pictures/AileFilmi\n• YouTube başlığı, açıklaması ve bölümleri: Download/AileFilmi$skip$enc"
    }

    private fun planSummary(p: Plan): String {
        val st = p.stats
        val sb = StringBuilder()
        p.production?.let { sb.append("Film türü: ${it.template.title}\nBaşlık: ${p.settings.title}\n") }
        val sel = JobState.people.filter { it.selected }
        if (sel.isNotEmpty()) sb.append("Kişiler: ${sel.joinToString(", ") { it.label }}\n")
        sb.append("\nArşivde ${st.found} dosya; ${st.people} kişi tanındı. Seçili kişilerin olduğu ${st.eligible} kare filme uygun.\n")
        if (st.strangers > 0) sb.append("Yabancıların olduğu ya da seçili kişilerin görünmediği ${st.strangers} kare elendi.\n")
        sb.append("Elenenler: ${st.blurry} bulanık/karanlık • ${st.duplicates} kopya • ${st.junk} ekran görüntüsü/belge • ${st.unreadable} okunamayan\n\n")
        sb.append("Seçilen: ${st.selectedPhotos} fotoğraf")
        if (st.selectedVideos > 0) sb.append(" + ${st.selectedVideos} video")
        sb.append("  →  film süresi ≈ ${Chapters.timestamp(p.totalMs)}\n")
        if (st.selectedPhotos < Config.AUTO_MIN) {
            sb.append("(Uygun fotoğraf sayısı ${Config.AUTO_MIN}'ün altında kaldı; hepsi kullanıldı.)\n")
        }
        if (st.droppedVideos > 0) sb.append("(${st.droppedVideos} video 2 saniyeden kısa kaldığı için kullanılmayacak.)\n")
        if (st.yearCounts.isNotEmpty()) {
            val years = st.yearCounts.keys.filter { it !in p.settings.excludedYears }
            if (years.isNotEmpty()) sb.append("Yıllar: ${years.first()}–${years.last()} (${years.size} yıl)\n")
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
        col.addView(text("Arşivindeki yüzleri tanır; seçtiğin kişilerle (kızların, ailen) onlarca farklı film yapar: doğumdan bugüne hikâyeler, doğum günleri, bayramlar, yıl özetleri, video kolajları. Her şey telefonunda işlenir; uygulamanın internet izni yoktur.", 14f, color = Color.rgb(100, 90, 78)))

        // durum + düğmeler
        val status = card()
        statusText = text("", 15f)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; visibility = View.GONE }
        primary = Button(this).also { buttonStyle(it, true) }
        secondary = Button(this).also { buttonStyle(it, false) }
        tertiary = Button(this).also { buttonStyle(it, false) }
        status.addView(statusText); status.addView(progress); status.addView(primary); status.addView(secondary); status.addView(tertiary)
        col.addView(status)

        // --- kişiler
        val cp = card()
        cp.addView(heading("Kişiler — filmde kimler olsun?"))
        peopleBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        cp.addView(peopleBox)
        col.addView(cp)

        // --- film türü
        val cf = card()
        cf.addView(heading("Film türü"))
        templatesBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        cf.addView(templatesBox)
        col.addView(cf)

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
        c1.addView(text("Başlığı \"${Settings().title}\" bırakırsan film türünün adı kullanılır.", 12f, color = Color.rgb(100, 90, 78)))
        col.addView(c1)

        // --- yıllar
        val cy = card()
        cy.addView(heading("Yıllar"))
        yearsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        cy.addView(yearsBox)
        col.addView(cy)

        // --- geçişler ve görünüm
        val ct = card()
        ct.addView(heading("Geçişler ve sinematik görünüm"))
        radios(
            ct,
            listOf(
                "Zarif — yumuşak çapraz geçiş, bulanık ve yakınlaşan geçiş, ışık sızması",
                "Dinamik — kayma, silme, iris açılışı, hızlı yakınlaşma",
                "Klasik — sade çapraz geçiş, bölümlerde siyaha kararma",
            ),
            listOf(TransitionStyle.ELEGANT, TransitionStyle.DYNAMIC, TransitionStyle.CLASSIC), s.transitions,
        ) { update(s.copy(transitions = it)) }
        check(ct, "Sinematik renk, vinyet ve film greni", s.cinematic) { update(s.copy(cinematic = it)) }
        check(ct, "Sinema bantları (2.39:1, üst ve alt siyah şerit)", s.letterbox) { update(s.copy(letterbox = it)) }
        ct.addView(text("Kesmeler müziğin vuruşlarına denk getirilir; geçişin en yoğun anı vuruşa oturur.", 12f, color = Color.rgb(100, 90, 78)))
        col.addView(ct)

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
        check(c5, "Ailenin olduğu günlerden birkaç kişisiz \"ortam\" karesi (pasta, manzara) katılsın", s.contextShots) { update(s.copy(contextShots = it)) }
        c5.addView(text("Telefondaki tüm fotoğraf ve videolar (galeri, kamera, indirilenler) otomatik taranır.", 12f, color = Color.rgb(100, 90, 78)))
        col.addView(c5)

        // --- google fotoğraflar
        val cg = card()
        cg.addView(heading("Google Fotoğraflar (bulut)"))
        cg.addView(text(
            "Telefona yedeklenmiş/indirilmiş Google Fotoğraflar zaten galeride olduğu için otomatik taranır. " +
                "Yalnızca bulutta duran fotoğraflar için: aşağıdaki düğme Android'in fotoğraf seçicisini açar; Google Fotoğraflar hesabındaki öğeler de orada görünür. " +
                "Seçtiklerin kalıcı olarak eklenir; düğmeyi istediğin kadar tekrar kullanabilirsin.\n\n" +
                "Not: Google, 2025'ten beri uygulamaların tüm Google Fotoğraflar kitaplığını kendiliğinden okumasına izin vermiyor. " +
                "Tüm bulut arşivi için en kolayı: Google Fotoğraflar uygulamasında fotoğrafları seçip \"İndir\" demek ya da takeout.google.com'dan arşivi indirip telefona açmak; inen her şey otomatik taranır.",
            12f, color = Color.rgb(100, 90, 78),
        ))
        cg.addView(Button(this).also {
            buttonStyle(it, true); it.text = "Google Fotoğraflar'dan / buluttan ekle"
            it.setOnClickListener { mediaPicker.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
        })
        pickedText = text("", 13f)
        cg.addView(pickedText)
        cg.addView(Button(this).also {
            buttonStyle(it, false); it.text = "Eklenenleri listeden çıkar"
            it.setOnClickListener { Picked.clear(this); JobState.forceRescan = true; refreshPicked() }
        })
        col.addView(cg)
        refreshPicked()

        return ScrollView(this).apply { addView(col, LinearLayout.LayoutParams(-1, -2)) }
    }
}
