package dev.hfw.app

import android.content.Context
import android.content.res.Configuration
import dev.hfw.data.ActivityEntry
import dev.hfw.data.ActivityKind
import dev.hfw.data.AppIconPreset
import dev.hfw.data.AppSort
import dev.hfw.data.IconSize
import dev.hfw.data.ThemeMode
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Purely local UI preferences (nothing here reaches the hook). */
class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("ui", Context.MODE_PRIVATE)

    private inline fun <reified E : Enum<E>> enumOf(key: String, def: E): E =
        enumValues<E>().getOrElse(sp.getInt(key, def.ordinal)) { def }

    var themeMode: ThemeMode
        get() = enumOf("theme", ThemeMode.SYSTEM)
        set(v) = sp.edit().putInt("theme", v.ordinal).apply()
    var dynamicColor: Boolean
        get() = sp.getBoolean("dynamic", true)
        set(v) = sp.edit().putBoolean("dynamic", v).apply()
    var amoled: Boolean
        get() = sp.getBoolean("amoled", true)
        set(v) = sp.edit().putBoolean("amoled", v).apply()
    /** Color of the custom palette (ARGB). Used when [palette] is -1. */
    var customColor: Int
        get() = sp.getInt("customColor", 0xFF4F7CAC.toInt())
        set(v) = sp.edit().putInt("customColor", v).apply()
    var appIconPreset: AppIconPreset
        get() = enumOf("appIconPreset", AppIconPreset.DEFAULT)
        set(v) = sp.edit().putInt("appIconPreset", v.ordinal).apply()
    var appIconNoBg: Boolean
        get() = sp.getBoolean("appIconNoBg", false)
        set(v) = sp.edit().putBoolean("appIconNoBg", v).apply()
    var customIconBg: Int
        get() = sp.getInt("customIconBg", AppIconPreset.DEFAULT.bg)
        set(v) = sp.edit().putInt("customIconBg", v).apply()
    var customIconOutline: Int
        get() = sp.getInt("customIconOutline", AppIconPreset.DEFAULT.outline)
        set(v) = sp.edit().putInt("customIconOutline", v).apply()
    var customIconFill: Int
        get() = sp.getInt("customIconFill", AppIconPreset.DEFAULT.fill)
        set(v) = sp.edit().putInt("customIconFill", v).apply()
    var palette: Int
        get() = sp.getInt("palette", 0)
        set(v) = sp.edit().putInt("palette", v).apply()
    var reduceMotion: Boolean
        get() = sp.getBoolean("reduceMotion", false)
        set(v) = sp.edit().putBoolean("reduceMotion", v).apply()
    /** 0 = wide bottom bar (the selected tab shows its label), 1 = compact. */
    var navStyle: Int
        get() = sp.getInt("navStyle", 0)
        set(v) = sp.edit().putInt("navStyle", v).apply()
    var uiScale: Float
        get() = sp.getFloat("scale", 1.0f)
        set(v) = sp.edit().putFloat("scale", v).apply()
    var languageTag: String
        get() = sp.getString("langTag", null) ?: when (sp.getInt("lang", 0)) {
            1 -> "tr"
            2 -> "en"
            else -> ""
        }
        set(v) = sp.edit().putString("langTag", v).apply()
    var iconSize: IconSize
        get() = enumOf("iconSize", IconSize.PX_192)
        set(v) = sp.edit().putInt("iconSize", v.ordinal).apply()
    var advancedMode: Boolean
        get() = sp.getBoolean("advancedMode", false)
        set(v) = sp.edit().putBoolean("advancedMode", v).apply()

    var showSystemApps: Boolean
        get() = sp.getBoolean("showSystemApps", false)
        set(v) = sp.edit().putBoolean("showSystemApps", v).apply()
    var systemWarningAccepted: Boolean
        get() = sp.getBoolean("systemWarningAccepted", false)
        set(v) = sp.edit().putBoolean("systemWarningAccepted", v).apply()
    var hideSelfWarning: Boolean
        get() = sp.getBoolean("hideSelfWarning", false)
        set(v) = sp.edit().putBoolean("hideSelfWarning", v).apply()
    var sort: AppSort
        get() = enumOf("sort", AppSort.CHANGED_FIRST)
        set(v) = sp.edit().putInt("sort", v.ordinal).apply()

    fun loadActivity(): List<ActivityEntry> = try {
        val a = JSONArray(sp.getString("activity", "[]"))
        (0 until a.length()).mapNotNull {
            val o = a.getJSONObject(it)
            val kind = ActivityKind.entries.getOrNull(o.getInt("k")) ?: return@mapNotNull null
            ActivityEntry(kind, o.getString("p"), o.optString("l"), o.getLong("t"), o.optString("key"))
        }
    } catch (_: Throwable) {
        emptyList()
    }

    fun saveActivity(list: List<ActivityEntry>) {
        val a = JSONArray()
        list.take(20).forEach {
            val obj = JSONObject().put("k", it.kind.ordinal).put("p", it.pkg).put("l", it.label).put("t", it.at)
            if (it.key.isNotEmpty()) obj.put("key", it.key)
            a.put(obj)
        }
        sp.edit().putString("activity", a.toString()).apply()
    }

    /** Applies the chosen language to a context (used from attachBaseContext). */
    fun wrap(base: Context): Context {
        if (android.os.Build.VERSION.SDK_INT >= 33) return base
        val tag = languageTag
        if (tag.isEmpty()) return base
        val cfg = Configuration(base.resources.configuration)
        cfg.setLocale(Locale.forLanguageTag(tag))
        return base.createConfigurationContext(cfg)
    }
}
