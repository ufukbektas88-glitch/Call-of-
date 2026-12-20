package com.ailefilmi.app

import org.junit.Test
import java.io.File

/**
 * İsteğe bağlı (AF_DEMO=çıktı.json): gerçek [Timeline] ile kısa bir örnek kurgunun planını dışa aktarır.
 * WebGL önizleme aracı bu planı uygulamanın kendi gölgelendiricileriyle çizer.
 */
class DemoExportTest {
    @Test
    fun exportDemoTimeline() {
        val outPath = System.getenv("AF_DEMO") ?: return
        val style = TransitionStyle.values().firstOrNull { it.name == System.getenv("AF_DEMO_STYLE") } ?: TransitionStyle.ELEGANT
        val items = ArrayList<Item>()
        items += Item(ShotKind.INTRO, 0)
        items += Item(ShotKind.CHAPTER, 0)
        listOf(0, 0, 1, 1, 2, 2).forEach { items += Item(ShotKind.PHOTO, 0, it) }
        items += Item(ShotKind.CHAPTER, 1)
        listOf(3, 3, 4, 4).forEach { items += Item(ShotKind.PHOTO, 1, it) }
        items += Item(ShotKind.OUTRO, 1)
        val withRef = items.mapIndexed { i, it -> it.copy(ref = i) }
        val track = System.getenv("AF_TRACK_US")?.toLong() ?: 219_000_000L
        val tl = Timeline.build(
            withRef,
            TimelineSpec(
                chapterMoods = listOf(Mood.NESELI, Mood.HUZURLU), chapterYearCard = listOf(true, false),
                photoSec = 3, style = style, trackUs = Mood.values().associateWith { track },
            ),
        )
        val sb = StringBuilder()
        sb.append("{\"totalUs\":").append(tl.totalUs).append(",\"shots\":[")
        tl.shots.forEachIndexed { i, s ->
            if (i > 0) sb.append(',')
            val m = Motion.forShot(s.item.kind, s.index, s.visUs, 0.5f, 0.4f, true)
            sb.append("{\"kind\":\"${s.item.kind}\",\"chapter\":${s.item.chapter},\"cut\":${s.cutUs},\"slot\":${s.slotUs},")
            sb.append("\"mode\":${s.transition.ordinal},\"trans\":${s.transUs},\"vis0\":${s.visStartUs},\"vis1\":${s.visEndUs},")
            sb.append("\"m\":[${m.s0},${m.s1},${m.x0},${m.y0},${m.x1},${m.y1}]}")
        }
        sb.append("],\"music\":[")
        tl.music.forEachIndexed { i, g ->
            if (i > 0) sb.append(',')
            sb.append("{\"mood\":\"${g.mood?.file}\",\"film\":${g.filmStartUs},\"track\":${g.trackStartUs},\"len\":${g.lengthUs},\"gain\":[")
            var t = g.filmStartUs
            var first = true
            while (t <= g.filmEndUs) {
                if (!first) sb.append(',')
                sb.append("%.4f".format(java.util.Locale.ROOT, g.gain(t) * tl.duck(t)))
                first = false
                t += 10_000
            }
            sb.append("]}")
        }
        sb.append("]}")
        File(outPath).writeText(sb.toString())
    }
}
