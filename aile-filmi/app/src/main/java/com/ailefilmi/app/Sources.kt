package com.ailefilmi.app

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Kullanıcının kişi kayıtları (ad, doğum tarihi, seçim, imzalar) — files/kisiler.json. */
object PeopleStore {
    private fun file(ctx: Context) = File(ctx.filesDir, "kisiler.json")

    fun load(ctx: Context): List<People.KnownPerson> = try {
        val f = file(ctx)
        if (!f.exists()) emptyList() else parse(f.readText())
    } catch (e: Exception) {
        emptyList()
    }

    fun save(ctx: Context, list: List<People.KnownPerson>) {
        val f = file(ctx)
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(serialize(list))
        if (!tmp.renameTo(f)) {
            f.delete()
            tmp.renameTo(f)
        }
    }

    fun serialize(list: List<People.KnownPerson>): String {
        val arr = JSONArray()
        for (p in list) {
            val vs = JSONArray()
            for (v in p.vectors) vs.put(JSONArray().apply { v.forEach { put(it.toDouble()) } })
            arr.put(
                JSONObject().put("id", p.id).put("name", p.name).put("birth", p.birthMs)
                    .put("selected", p.selected).put("hidden", p.hidden).put("vectors", vs),
            )
        }
        return arr.toString()
    }

    fun parse(text: String): List<People.KnownPerson> {
        val arr = JSONArray(text)
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val vs = o.optJSONArray("vectors") ?: JSONArray()
            People.KnownPerson(
                id = o.getInt("id"), name = o.optString("name", ""), birthMs = o.optLong("birth", -1),
                selected = o.optBoolean("selected", true), hidden = o.optBoolean("hidden", false),
                vectors = (0 until vs.length()).map { k ->
                    val a = vs.getJSONArray(k)
                    FloatArray(a.length()) { a.getDouble(it).toFloat() }
                },
            )
        }
    }
}

/**
 * Sistem fotoğraf seçicisiyle (Google Fotoğraflar'daki bulut öğeleri dahil) eklenen dosyalar.
 * URI'ler kalıcı izinle files/eklenenler.txt'de saklanır ve her taramada arşive katılır.
 */
object Picked {
    private fun file(ctx: Context) = File(ctx.filesDir, "eklenenler.txt")

    fun uris(ctx: Context): List<Uri> = try {
        file(ctx).takeIf { it.exists() }?.readLines()?.filter { it.isNotBlank() }?.map(Uri::parse) ?: emptyList()
    } catch (e: Exception) {
        emptyList()
    }

    /** Yeni seçilenleri ekler; eklenen (yeni) sayısını döndürür. */
    fun add(ctx: Context, picked: List<Uri>): Int {
        val have = uris(ctx).map { it.toString() }.toMutableSet()
        var added = 0
        for (u in picked) {
            try {
                ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: Exception) {
                // bazı sağlayıcılar kalıcı izin vermez; bu oturumda yine de okunur
            }
            if (have.add(u.toString())) added++
        }
        file(ctx).writeText(have.joinToString("\n"))
        return added
    }

    fun clear(ctx: Context) {
        for (u in uris(ctx)) {
            try {
                ctx.contentResolver.releasePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {
            }
        }
        file(ctx).delete()
    }

    /** Eklenen dosyaları [Asset] olarak okur (artık açılamayanlar atlanır). */
    fun assets(ctx: Context): List<Asset> = uris(ctx).mapNotNull { u -> asset(ctx, u) }

    private fun asset(ctx: Context, u: Uri): Asset? {
        var mime = ctx.contentResolver.getType(u) ?: ""
        var taken = -1L
        var w = 0
        var h = 0
        var dur = 0L
        var name = ""
        try {
            ctx.contentResolver.query(u, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    fun col(n: String) = c.getColumnIndex(n).takeIf { it >= 0 }
                    col(MediaStore.MediaColumns.MIME_TYPE)?.let { c.getString(it) }?.let { mime = it }
                    col(MediaStore.MediaColumns.DATE_TAKEN)?.let { if (!c.isNull(it)) taken = c.getLong(it) }
                    col(MediaStore.MediaColumns.WIDTH)?.let { w = c.getInt(it) }
                    col(MediaStore.MediaColumns.HEIGHT)?.let { h = c.getInt(it) }
                    col(MediaStore.MediaColumns.DURATION)?.let { dur = c.getLong(it) }
                    col(android.provider.OpenableColumns.DISPLAY_NAME)?.let { c.getString(it) }?.let { name = it }
                }
            }
        } catch (e: Exception) {
            return null // izin düşmüş ya da dosya silinmiş
        }
        val video = mime.startsWith("video/")
        if (video && dur <= 0) {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(ctx, u)
                dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                if (taken <= 0) taken = parseVideoDate(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE))
            } catch (e: Exception) {
                return null
            } finally {
                try {
                    r.release()
                } catch (_: Exception) {
                }
            }
            if (dur < 2000) return null
        }
        return Asset(u, video, if (taken > 0) taken else -1L, 0L, w, h, dur, "Google Fotoğraflar", name = name)
    }

    /** "20190714T153012.000Z" biçimi. */
    private fun parseVideoDate(s: String?): Long {
        if (s.isNullOrBlank()) return -1
        return try {
            val f = java.text.SimpleDateFormat("yyyyMMdd'T'HHmmss", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            f.parse(s.take(15))?.time?.takeIf { it > 0 && it > 946_684_800_000L } ?: -1L
        } catch (e: Exception) {
            -1L
        }
    }
}
