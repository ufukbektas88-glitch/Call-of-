package com.ailefilmi.app

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Çözümleme sonuçlarının kalıcı önbelleği: arşiv bir kez çözümlenir, sonraki açılışlarda yalnızca
 * yeni ya da değişmiş dosyalar işlenir. Anahtar: uri + değişiklik zamanı. Saf Kotlin (test edilebilir).
 */
class AnalysisCache(private val file: File) {
    private val map = ConcurrentHashMap<String, Clip>()
    @Volatile private var dirty = 0

    val size get() = map.size

    fun key(uri: String, modifiedMs: Long) = "$uri|$modifiedMs"

    operator fun get(key: String): Clip? = map[key]

    fun put(key: String, c: Clip) {
        map[key] = c
        dirty++
    }

    /** Değişiklik [every] kaydı geçtiyse diske yazar (çözümleme yarıda kesilse de emek kaybolmasın). */
    fun saveIfDirty(every: Int = 150) {
        if (dirty >= every) save()
    }

    /** Taramada artık bulunmayanları atar. */
    fun retain(keys: Set<String>) {
        val before = map.size
        map.keys.retainAll(keys)
        if (map.size != before) dirty++
    }

    @Synchronized
    fun load() {
        map.clear()
        if (!file.exists()) return
        try {
            DataInputStream(BufferedInputStream(file.inputStream(), 1 shl 16)).use { i ->
                if (i.readInt() != MAGIC || i.readInt() != VERSION) return
                val n = i.readInt()
                repeat(n) {
                    val k = i.readUTF()
                    map[k] = readClip(i)
                }
            }
        } catch (e: Exception) {
            // bozuk önbellek: baştan çözümlenir
            map.clear()
        }
        dirty = 0
    }

    @Synchronized
    fun save() {
        val tmp = File(file.parentFile, file.name + ".tmp")
        DataOutputStream(BufferedOutputStream(tmp.outputStream(), 1 shl 16)).use { o ->
            o.writeInt(MAGIC)
            o.writeInt(VERSION)
            val entries = map.entries.toList()
            o.writeInt(entries.size)
            for ((k, c) in entries) {
                o.writeUTF(k)
                writeClip(o, c)
            }
        }
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
        dirty = 0
    }

    companion object {
        private const val MAGIC = 0x41464331 // "AFC1"
        private const val VERSION = 2

        fun writeClip(o: DataOutputStream, c: Clip) {
            o.writeUTF(c.uri)
            o.writeBoolean(c.isVideo)
            o.writeLong(c.timeMs)
            o.writeLong(c.durationMs)
            o.writeInt(c.width)
            o.writeInt(c.height)
            o.writeDouble(c.sharpness)
            o.writeLong(c.hash)
            o.writeFloat(c.brightness)
            o.writeFloat(c.contrast)
            o.writeInt(c.faces)
            o.writeFloat(c.smile)
            o.writeFloat(c.eyesOpen)
            o.writeFloat(c.faceArea)
            o.writeFloat(c.faceX)
            o.writeFloat(c.faceY)
            o.writeInt(c.category.ordinal)
            o.writeBoolean(c.junk)
            o.writeInt(c.tags)
            writeFaces(o, c.faceList)
            o.writeInt(c.samples.size)
            for (s in c.samples) {
                o.writeLong(s.tUs)
                o.writeFloat(s.sharp)
                writeFaces(o, s.faces)
            }
        }

        fun readClip(i: DataInputStream): Clip {
            val uri = i.readUTF()
            val isVideo = i.readBoolean()
            val timeMs = i.readLong()
            val dur = i.readLong()
            val w = i.readInt()
            val h = i.readInt()
            val sharp = i.readDouble()
            val hash = i.readLong()
            val bright = i.readFloat()
            val con = i.readFloat()
            val faces = i.readInt()
            val smile = i.readFloat()
            val eyes = i.readFloat()
            val area = i.readFloat()
            val fx = i.readFloat()
            val fy = i.readFloat()
            val cat = Category.values().getOrElse(i.readInt()) { Category.DAILY }
            val junk = i.readBoolean()
            val tags = i.readInt()
            val list = readFaces(i)
            val ns = i.readInt()
            val samples = ArrayList<VideoSample>(ns)
            repeat(ns) {
                val t = i.readLong()
                val sh = i.readFloat()
                samples += VideoSample(t, readFaces(i), sh)
            }
            return Clip(
                uri = uri, isVideo = isVideo, timeMs = timeMs, durationMs = dur, width = w, height = h,
                sharpness = sharp, hash = hash, brightness = bright, contrast = con, faces = faces, smile = smile,
                eyesOpen = eyes, faceArea = area, faceX = fx, faceY = fy, category = cat, junk = junk, tags = tags,
                faceList = list, samples = samples,
            )
        }

        private fun writeFaces(o: DataOutputStream, faces: List<Face>) {
            o.writeInt(faces.size)
            for (f in faces) {
                o.writeFloat(f.x); o.writeFloat(f.y); o.writeFloat(f.w); o.writeFloat(f.h)
                o.writeFloat(f.smile); o.writeFloat(f.eyes); o.writeFloat(f.px)
                val e = f.emb
                o.writeShort(e?.size ?: 0)
                e?.forEach { o.writeFloat(it) }
            }
        }

        private fun readFaces(i: DataInputStream): List<Face> {
            val n = i.readInt()
            val out = ArrayList<Face>(n)
            repeat(n) {
                val x = i.readFloat(); val y = i.readFloat(); val w = i.readFloat(); val h = i.readFloat()
                val sm = i.readFloat(); val ey = i.readFloat(); val px = i.readFloat()
                val k = i.readShort().toInt()
                val e = if (k > 0) FloatArray(k) { i.readFloat() } else null
                out += Face(x, y, w, h, sm, ey, px, e)
            }
            return out
        }
    }
}
