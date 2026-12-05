package dev.hfw.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.content.res.XmlResourceParser
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.util.concurrent.ConcurrentHashMap

/** An installed icon pack (ADW / Nova / Go launcher style). */
data class IconPackInfo(val pkg: String, val label: String)

/** What a pack declares: every drawable it offers and which component each one is meant for. */
class IconPackIndex(
    /** Sorted, distinct drawable names. */
    val drawables: List<String>,
    /** "pkg/cls" -> drawable. */
    val byComponent: Map<String, String>,
    /** package -> first drawable declared for any of its components. */
    val byPackage: Map<String, String>,
)

/** Finds icon packs and reads icons out of them. Pure reading: nothing is written and no pack is modified. */
class IconPackRepo(private val ctx: Context) {
    private val pm: PackageManager get() = ctx.packageManager
    private val cache = ConcurrentHashMap<String, Pair<Long, IconPackIndex>>()

    fun installedPacks(): List<IconPackInfo> {
        val seen = LinkedHashMap<String, IconPackInfo>()
        for (action in ACTIONS) {
            val list = try { pm.queryIntentActivities(Intent(action), 0) } catch (_: Throwable) { emptyList() }
            for (ri in list) {
                val ai = ri.activityInfo?.applicationInfo ?: continue
                if (ai.packageName == ctx.packageName || ai.packageName in seen) continue
                seen[ai.packageName] = IconPackInfo(ai.packageName, ai.loadLabel(pm).toString())
            }
        }
        return seen.values.sortedBy { it.label.lowercase() }
    }

    fun index(pack: String): IconPackIndex? {
        val stamp = try { pm.getPackageInfo(pack, 0).lastUpdateTime } catch (_: Throwable) { return null }
        cache[pack]?.let { if (it.first == stamp) return it.second }
        val built = try { build(pack) } catch (_: Throwable) { null } ?: return null
        cache[pack] = stamp to built
        return built
    }

    private fun build(pack: String): IconPackIndex? {
        val res = pm.getResourcesForApplication(pack)
        val byComponent = LinkedHashMap<String, String>()
        val byPackage = LinkedHashMap<String, String>()
        val names = HashSet<String>()

        openParser(res, pack, "appfilter")?.let { p ->
            try {
                while (p.next() != XmlPullParser.END_DOCUMENT) {
                    if (p.eventType != XmlPullParser.START_TAG || p.name != "item") continue
                    val dr = clean(p.getAttributeValue(null, "drawable")) ?: continue
                    val comp = p.getAttributeValue(null, "component") ?: continue
                    names.add(dr)
                    val m = COMPONENT.find(comp) ?: continue
                    val pkg = m.groupValues[1]
                    var cls = m.groupValues[2]
                    if (cls.startsWith(".")) cls = pkg + cls
                    byComponent.putIfAbsent("$pkg/$cls", dr)
                    byPackage.putIfAbsent(pkg, dr)
                }
            } finally { (p as? XmlResourceParser)?.close() }
        }
        // Optional full list some packs ship so launchers can show every icon, not only the mapped ones.
        openParser(res, pack, "drawable")?.let { p ->
            try {
                while (p.next() != XmlPullParser.END_DOCUMENT) {
                    if (p.eventType == XmlPullParser.START_TAG && p.name == "item") {
                        clean(p.getAttributeValue(null, "drawable"))?.let { names.add(it) }
                    }
                }
            } finally { (p as? XmlResourceParser)?.close() }
        }
        if (names.isEmpty()) return null
        return IconPackIndex(names.sorted(), byComponent, byPackage)
    }

    /** res/xml/<name> first, then assets/<name>.xml (the two places packs put these files). */
    private fun openParser(res: Resources, pack: String, name: String): XmlPullParser? {
        val id = res.getIdentifier(name, "xml", pack)
        if (id != 0) return try { res.getXml(id) } catch (_: Throwable) { null }
        return try {
            Xml.newPullParser().also { it.setInput(res.assets.open("$name.xml"), null) }
        } catch (_: Throwable) { null }
    }

    private fun clean(v: String?): String? = v?.removePrefix("@drawable/")?.removePrefix("@mipmap/")?.trim()?.takeIf { it.isNotEmpty() }

    /** The icon this pack has for [pkg] (by launcher component first, then by package), or null. */
    fun suggestion(pack: String, pkg: String): String? {
        val idx = index(pack) ?: return null
        val launchers = try {
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg), 0)
                .mapNotNull { it.activityInfo?.let { a -> "${a.packageName}/${a.name}" } }
        } catch (_: Throwable) { emptyList() }
        for (c in launchers) idx.byComponent[c]?.let { return it }
        return idx.byPackage[pkg]
    }

    fun drawable(pack: String, name: String): Drawable? = try {
        val res = pm.getResourcesForApplication(pack)
        var id = res.getIdentifier(name, "drawable", pack)
        if (id == 0) id = res.getIdentifier(name, "mipmap", pack)
        if (id == 0) null else res.getDrawable(id, null)
    } catch (_: Throwable) { null }

    /** Renders a pack icon to a square bitmap (transparent background kept). */
    fun render(pack: String, name: String, px: Int): Bitmap? {
        val d = drawable(pack, name) ?: return null
        return try {
            val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
            d.setBounds(0, 0, px, px)
            d.draw(Canvas(bmp))
            bmp
        } catch (_: Throwable) { null }
    }

    companion object {
        val ACTIONS = listOf(
            "org.adw.launcher.THEMES",
            "com.novalauncher.THEME",
            "com.gau.go.launcherex.theme",
            "org.adw.launcher.icons.ACTION_PICK_ICON",
        )
        // Both braces escaped: Android's ICU regex engine rejects a bare "}" (the JVM accepts it), which threw while the class loaded.
        // Lazy, so a pattern problem can never again take down the ViewModel at startup.
        private val COMPONENT by lazy { Regex("ComponentInfo\\{([^/]+)/([^}]+)\\}") }
    }
}
