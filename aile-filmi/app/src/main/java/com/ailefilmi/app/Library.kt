package com.ailefilmi.app

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore

/** Galerideki bir fotoğraf/video (MediaStore kaydı). */
data class Asset(
    val uri: Uri,
    val isVideo: Boolean,
    /** Çekim tarihi (ms), yoksa -1. */
    val takenMs: Long,
    /** Çekim tarihi yoksa son çare: dosya değişiklik tarihi (ms). */
    val modifiedMs: Long,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val bucket: String,
    /** Dosya adı (tarih çıkarmak için: IMG-20230514-WA0012.jpg). */
    val name: String = "",
    /** Mesajlaşma/sosyal uygulama klasöründen (yabancı ve "caps" olasılığı yüksek). */
    val social: Boolean = false,
)

/** Telefondaki tüm fotoğraf ve videoları izinle (READ_MEDIA_*) listeler; filtreleri uygular. */
object Library {
    private val SCREEN = listOf("screenshot", "ekran görüntü", "ekran goruntu", "screen record", "ekran kayd", "screenrecord")
    /**
     * Mesajlaşma uygulamaları. Eski aile fotoğraflarının çoğu (2023-2024 gibi) buralarda ya da
     * İndirilenler/Takeout/Bluetooth klasörlerinde durur; bu yüzden varsayılan olarak taranır, yabancı
     * yüzleri kişi filtresi eler. İndirilenler, Takeout, Restored, Bluetooth hiçbir zaman dışlanmaz.
     */
    private val MESSAGING = listOf(
        "whatsapp", "telegram", "instagram", "messenger", "signal", "snapchat", "viber",
        "facebook", "twitter", "tiktok", "bip",
    )
    private val STICKERS = listOf("sticker", "çıkartma", "gif", "meme", "wallpaper", "duvar kağıdı")

    /** Çok küçük görüntüler (küçük resim, sticker) filmde kötü durur. */
    const val MIN_SHORT_SIDE = 600

    fun social(bucket: String): Boolean {
        val b = bucket.lowercase()
        return MESSAGING.any { b.contains(it) }
    }

    fun scan(ctx: Context, s: Settings, cancelled: () -> Boolean = { false }, diag: Diagnosis? = null): List<Asset> {
        val out = ArrayList<Asset>()
        query(ctx, false, s, out, cancelled, diag)
        if (s.includeVideos) query(ctx, true, s, out, cancelled, diag)
        return out
    }

    fun excludedBucket(bucket: String, s: Settings): Boolean {
        val b = bucket.lowercase()
        if (b == "ailefilmi") return true // uygulamanın kendi çıktıları
        if (s.excludeScreenshots && SCREEN.any { b.contains(it) }) return true
        if (STICKERS.any { b.contains(it) }) return true
        if (!s.includeMessaging && MESSAGING.any { b.contains(it) }) return true
        return false
    }

    private fun query(ctx: Context, video: Boolean, s: Settings, out: MutableList<Asset>, cancelled: () -> Boolean, diag: Diagnosis?) {
        val base = if (video) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val proj = arrayListOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT, MediaStore.MediaColumns.BUCKET_DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.DISPLAY_NAME,
        )
        if (video) proj += MediaStore.Video.VideoColumns.DURATION
        ctx.contentResolver.query(base, proj.toTypedArray(), null, null, "${MediaStore.MediaColumns.DATE_TAKEN} ASC")?.use { c ->
            val iId = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val iTaken = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_TAKEN)
            val iMod = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
            val iW = c.getColumnIndexOrThrow(MediaStore.MediaColumns.WIDTH)
            val iH = c.getColumnIndexOrThrow(MediaStore.MediaColumns.HEIGHT)
            val iB = c.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
            val iM = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
            val iN = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val iD = if (video) c.getColumnIndexOrThrow(MediaStore.Video.VideoColumns.DURATION) else -1
            while (c.moveToNext()) {
                if (cancelled()) return
                val bucket = c.getString(iB) ?: ""
                val mime = c.getString(iM) ?: ""
                val w = c.getInt(iW)
                val h = c.getInt(iH)
                val dur = if (video) c.getLong(iD) else 0L
                val taken = if (c.isNull(iTaken)) -1L else c.getLong(iTaken).takeIf { it > 0 } ?: -1L
                val modified = c.getLong(iMod) * 1000
                val name = c.getString(iN) ?: ""
                val excluded = excludedBucket(bucket, s)
                val small = !video && ((mime == "image/gif" || mime == "image/svg+xml") || (w > 0 && h > 0 && minOf(w, h) < MIN_SHORT_SIDE))
                if (diag != null) {
                    if (video) diag.videos++
                    else {
                        val t = Dates.resolve(taken, modified, name)
                        diag.add(t, Diagnosis.Stage.FOUND)
                        if (excluded) diag.add(t, Diagnosis.Stage.FOLDER) else if (small) diag.add(t, Diagnosis.Stage.SMALL)
                        diag.folder(bucket, t, excluded || small)
                    }
                }
                if (excluded || small) continue
                if (video && dur < 2000) continue
                out += Asset(
                    uri = ContentUris.withAppendedId(base, c.getLong(iId)),
                    isVideo = video,
                    takenMs = taken,
                    modifiedMs = modified,
                    width = w,
                    height = h,
                    durationMs = dur,
                    bucket = bucket,
                    name = name,
                    social = social(bucket),
                )
            }
        }
    }
}
