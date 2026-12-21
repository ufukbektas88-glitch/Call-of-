package com.ailefilmi.app

import android.content.Context

/** [Settings]'i SharedPreferences'ta saklar. */
object SettingsStore {
    private const val FILE = "ayarlar"

    fun load(ctx: Context): Settings {
        val p = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val d = Settings()
        val cats = p.getStringSet("cats", null)?.mapNotNull { n -> Category.values().firstOrNull { it.name == n } }?.toSet()
        return Settings(
            title = p.getString("title", d.title) ?: d.title,
            targetCount = p.getInt("target", d.targetCount),
            layout = enumOf(p.getString("layout", null), d.layout),
            music = enumOf(p.getString("music", null), d.music),
            ownMusicUri = p.getString("ownMusic", "") ?: "",
            height = p.getInt("height", d.height),
            photoSec = p.getInt("photoSec", d.photoSec),
            includeVideos = p.getBoolean("videos", d.includeVideos),
            maxVideoSec = p.getInt("maxVideoSec", d.maxVideoSec),
            excludeScreenshots = p.getBoolean("noShots", d.excludeScreenshots),
            includeMessaging = p.getBoolean("messaging2", d.includeMessaging),
            enabledCategories = cats?.takeIf { it.isNotEmpty() } ?: d.enabledCategories,
            excludedYears = p.getStringSet("noYears", null)?.mapNotNull { it.toIntOrNull() }?.toSet() ?: d.excludedYears,
            transitions = enumOf(p.getString("transitions", null), d.transitions),
            // eski sürümlerdeki "sinematik" onay kutusu → görünüm
            look = enumOf(p.getString("look", null), if (p.getBoolean("cinematic", true)) Look.CINEMATIC else Look.NATURAL),
            format = enumOf(p.getString("format", null), d.format),
            titleStyle = enumOf(p.getString("titleStyle", null), d.titleStyle),
            minutes = p.getInt("minutes", d.minutes),
            letterbox = p.getBoolean("letterbox", d.letterbox),
            template = p.getString("template", d.template) ?: d.template,
            contextShots = p.getBoolean("context", d.contextShots),
        )
    }

    fun save(ctx: Context, s: Settings) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString("title", s.title).putInt("target", s.targetCount)
            .putString("layout", s.layout.name).putString("music", s.music.name)
            .putString("ownMusic", s.ownMusicUri).putInt("height", s.height)
            .putInt("photoSec", s.photoSec).putBoolean("videos", s.includeVideos)
            .putInt("maxVideoSec", s.maxVideoSec).putBoolean("noShots", s.excludeScreenshots)
            .putBoolean("messaging2", s.includeMessaging)
            .putStringSet("cats", s.enabledCategories.map { it.name }.toSet())
            .putStringSet("noYears", s.excludedYears.map { it.toString() }.toSet())
            .putString("transitions", s.transitions.name)
            .putString("look", s.look.name).putString("format", s.format.name).putString("titleStyle", s.titleStyle.name).putInt("minutes", s.minutes).putBoolean("letterbox", s.letterbox)
            .putString("template", s.template).putBoolean("context", s.contextShots)
            .apply()
    }

    private inline fun <reified T : Enum<T>> enumOf(name: String?, default: T): T =
        enumValues<T>().firstOrNull { it.name == name } ?: default
}
