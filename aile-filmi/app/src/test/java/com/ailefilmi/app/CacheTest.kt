package com.ailefilmi.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class CacheTest {
    @Test
    fun roundTripKeepsFacesAndSamples() {
        val f = File.createTempFile("cache", ".bin")
        val emb = FloatArray(128) { it / 100f }
        val face = Face(0.1f, 0.2f, 0.3f, 0.4f, 0.8f, 0.9f, 140f, emb)
        val photo = Clip("content://a/1", false, 123L, width = 4000, height = 3000, sharpness = 321.0, hash = 42L,
            faces = 1, faceList = listOf(face, Face(0f, 0f, 0.01f, 0.01f, 0f, 0f, 10f, null)), category = Category.HOLIDAY, tags = Tags.BEACH or Tags.CAKE)
        val video = Clip("content://v/2", true, 456L, durationMs = 9000, samples = listOf(VideoSample(1_000_000, listOf(face), 77f)))
        val c = AnalysisCache(f)
        c.put(c.key(photo.uri, 5), photo)
        c.put(c.key(video.uri, 6), video)
        c.save()
        val d = AnalysisCache(f)
        d.load()
        assertEquals(2, d.size)
        val p = d[d.key(photo.uri, 5)]!!
        assertEquals(photo.copy(faceList = emptyList()), p.copy(faceList = emptyList()))
        assertArrayEquals(emb, p.faceList[0].emb, 0f)
        assertNull(p.faceList[1].emb)
        val v = d[d.key(video.uri, 6)]!!
        assertEquals(1_000_000L, v.samples[0].tUs)
        assertEquals(140f, v.samples[0].faces[0].px)
        assertNull(d[d.key(photo.uri, 7)]) // değişmiş dosya yeniden çözümlenir
        d.retain(setOf(d.key(video.uri, 6)))
        assertEquals(1, d.size)
        f.delete()
    }
}
