package dev.hfw.core

import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.PackageItemInfo
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import dev.hfw.Identity
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Client side of custom icons on Android 8-13, loaded into every scoped app process (launcher, Settings, SystemUI, ...).
 *
 * system_server ([LegacyIcons] / [NameHooks]) puts the PNG of the custom icon into the metaData of the ApplicationInfo it
 * hands out. Here the two places that turn such an object into a picture are hooked, and when the payload is present the
 * app's own icon is replaced by it:
 *  - ApplicationPackageManager.loadUnbadgedItemIcon: ApplicationInfo.loadIcon, ActivityInfo.loadIcon, getApplicationIcon,
 *    getActivityIcon - everything that goes through the package manager's icon loading.
 *  - LauncherActivityInfo.getIcon(int): launchers ask for a specific density and bypass the path above.
 *
 * Nothing here ever throws into the host app: any problem simply leaves the original icon in place.
 */
internal object IconClient {
    private val installed = AtomicBoolean(false)

    /** Set at install time so the hook callbacks can log through the same backend (module log + LSPosed/Vector log). */
    @Volatile private var backend: HookBackend? = null

    /** Names of the two hooked entry points, used as the "which method triggered it" tag in every log line. */
    private const val M_UNBADGED = "loadUnbadgedItemIcon"
    private const val M_LAUNCHER = "LauncherActivityInfo.getIcon"
    private const val M_GETDRAWABLE = "getDrawable"
    private const val HOOK_COUNT = 3

    /** Flip to true to log every single call instead of the first one per (method, package, revision). */
    private const val VERBOSE = false
    private const val MAX_SEEN_KEYS = 1024
    private val seenKeys = HashSet<String>()

    private val processName: String by lazy {
        val name: String? = try {
            Class.forName("android.app.ActivityThread").getMethod("currentProcessName").invoke(null) as? String
        } catch (_: Throwable) {
            null
        }
        name ?: "pid${android.os.Process.myPid()}"
    }

    /** True the first time [key] is reported (always true when [VERBOSE]); bounded so it cannot grow forever. */
    private fun firstTime(key: String): Boolean {
        if (VERBOSE) return true
        synchronized(seenKeys) {
            if (seenKeys.size >= MAX_SEEN_KEYS) seenKeys.clear()
            return seenKeys.add(key)
        }
    }

    /** Every client line goes to logcat directly (tag HFW-icon) and through the Xposed logger, so it shows up even if one of them is broken. */
    private fun out(msg: String, t: Throwable? = null) {
        try { if (t != null) android.util.Log.w("HFW-icon", msg, t) else android.util.Log.i("HFW-icon", msg) } catch (_: Throwable) {}
        try { backend?.log(msg, t) } catch (_: Throwable) {}
    }

    // ---- diagnostic probes: find out which icon-loading method a process really uses -----------------------------

    /** Log-only hooks on the other icon entry points. Set to false once the real path is known. */
    private const val PROBES = true
    private const val PROBE_LIMIT = 6
    private val probeCounts = java.util.concurrent.ConcurrentHashMap<String, Int>()

    private val probeTargets = listOf(
        "android.app.ApplicationPackageManager" to listOf(
            "getApplicationIcon", "getActivityIcon", "getDrawable", "getUserBadgedIcon",
            "getUserBadgedDrawableForDensity", "loadItemIcon", "getDefaultActivityIcon"
        ),
        "android.content.pm.PackageItemInfo" to listOf("loadIcon", "loadUnbadgedIcon"),
        "android.content.pm.ApplicationInfo" to listOf("loadIcon", "loadUnbadgedIcon"),
        "android.content.pm.ActivityInfo" to listOf("loadIcon"),
        "android.content.pm.ResolveInfo" to listOf("loadIcon"),
        "android.content.pm.LauncherActivityInfo" to listOf("getBadgedIcon")
    )

    private fun describe(a: Any?): String = when (a) {
        null -> "null"
        is ApplicationInfo -> "ApplicationInfo:${a.packageName}${if (a.metaData?.containsKey(Identity.ICON_META_KEY) == true) "+PAYLOAD" else ""}"
        is PackageItemInfo -> "${a.javaClass.simpleName}:${a.packageName}"
        is android.content.ComponentName -> a.flattenToShortString()
        is String -> a.take(80)
        is Number, is Boolean -> a.toString()
        else -> a.javaClass.simpleName
    }

    private fun probeLog(tag: String, param: HookParam) {
        try {
            val desc = param.args.joinToString { describe(it) }
            val ours = desc.contains("nagramx") // always interesting, counted separately
            val key = if (ours) "$tag!" else tag
            val n = (probeCounts[key] ?: 0) + 1
            probeCounts[key] = n
            if (n > (if (ours) 20 else PROBE_LIMIT)) return
            out("probe [$tag] call#$n${if (ours) " NAGRAMX" else ""} args=($desc) this=${describe(param.thisObject)} proc=$processName")
            if (n == 1) {
                val frames = Throwable().stackTrace
                    .filter { f -> !f.className.startsWith("dev.hfw") && !f.className.startsWith("org.lsposed") && !f.className.startsWith("io.github.libxposed") && !f.className.startsWith("de.robv") }
                    .take(12).joinToString(" <- ") { f -> "${f.className.substringAfterLast('.')}.${f.methodName}" }
                out("probe [$tag] stack: $frames")
            }
        } catch (_: Throwable) {
            // diagnostics only
        }
    }

    private fun probeCallback(tag: String) = object : HookCallback() {
        override fun before(param: HookParam) = probeLog(tag, param)
    }

    private fun installProbes(be: HookBackend): Int {
        var n = 0
        for ((cls, names) in probeTargets) {
            val c = try { Class.forName(cls) } catch (_: Throwable) { continue }
            for (m in c.declaredMethods) {
                if (m.name !in names) continue
                try {
                    be.hookMethod(m, probeCallback("${c.simpleName}.${m.name}"))
                    n++
                } catch (_: Throwable) {
                    // not hookable on this Android version
                }
            }
        }
        return n
    }

    private fun trace(method: String, event: String, pkg: String, detail: String = "", dedupeKey: String? = null) {
        if (dedupeKey != null && !firstTime("$method|$event|$pkg|$dedupeKey")) return
        out("icon client [$method] $event pkg=$pkg proc=$processName${if (detail.isEmpty()) "" else " $detail"}")
    }

    /** Decoded icons, newest last. Small on purpose: only apps with a custom icon ever end up here. */
    private val bitmaps = object : LinkedHashMap<String, Bitmap>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?) = size > 48
    }

    fun install(be: HookBackend) {
        if (!installed.compareAndSet(false, true)) return
        backend = be
        out("icon client install() running in proc=$processName")
        var hooked = 0
        if (hook(be, "android.app.ApplicationPackageManager", "loadUnbadgedItemIcon", unbadgedItemIcon, PackageItemInfo::class.java, ApplicationInfo::class.java)) hooked++
        if (hook(be, "android.content.pm.LauncherActivityInfo", "getIcon", launcherIcon, Int::class.javaPrimitiveType!!)) hooked++
        // Samsung One UI (Android 9): Settings and the launcher load app icons through getDrawable(pkg, resid, appInfo),
        // never through loadUnbadgedItemIcon.
        if (hook(be, "android.app.ApplicationPackageManager", "getDrawable", getDrawableIcon, String::class.java, Int::class.javaPrimitiveType!!, ApplicationInfo::class.java)) hooked++
        out("icon client hooks installed: $hooked of $HOOK_COUNT in proc=$processName")
        if (PROBES) out("icon client probes installed: ${installProbes(be)} in proc=$processName")
        if (hooked == 0) installed.set(false)
    }

    private fun hook(be: HookBackend, className: String, method: String, cb: HookCallback, vararg types: Class<*>): Boolean = try {
        be.hookMethod(Class.forName(className).getDeclaredMethod(method, *types), cb)
        true
    } catch (t: Throwable) {
        out("icon client: cannot hook $className.$method", t)
        false
    }

    private val unbadgedItemIcon = object : HookCallback() {
        override fun before(param: HookParam) {
            if (PROBES) probeLog("RAW $M_UNBADGED", param)
            try {
                val item = param.args[0] as? PackageItemInfo ?: return
                if (item !is ApplicationInfo && item !is ActivityInfo) return // services, providers, permissions keep their icons
                val app = (param.args[1] as? ApplicationInfo) ?: (item as? ApplicationInfo) ?: (item as? ActivityInfo)?.applicationInfo ?: return
                if (item.packageName != app.packageName) return
                swapOrLog(M_UNBADGED, param, app, item.javaClass.simpleName)
            } catch (t: Throwable) {
                trace(M_UNBADGED, "ERROR", "?", t.toString(), dedupeKey = t.javaClass.name)
                // leave the original icon
            }
        }
    }

    private val launcherIcon = object : HookCallback() {
        override fun before(param: HookParam) {
            if (PROBES) probeLog("RAW $M_LAUNCHER", param)
            try {
                val app = (param.thisObject as? LauncherActivityInfo)?.applicationInfo ?: return
                swapOrLog(M_LAUNCHER, param, app, "density=${param.args.getOrNull(0)}")
            } catch (t: Throwable) {
                trace(M_LAUNCHER, "ERROR", "?", t.toString(), dedupeKey = t.javaClass.name)
                // leave the original icon
            }
        }
    }

    private val getDrawableIcon = object : HookCallback() {
        override fun before(param: HookParam) {
            try {
                val resid = param.args[1] as? Int ?: return
                val app = param.args[2] as? ApplicationInfo ?: return
                if (resid == 0) return
                val pkg = param.args[0] as? String
                if (pkg != null && pkg != app.packageName) return
                if (app.metaData?.getByteArray(Identity.ICON_META_KEY) == null) return // normal app: leave alone
                if (resid != app.icon && !isIconResource(param.thisObject as? android.content.pm.PackageManager, app, resid)) {
                    trace(M_GETDRAWABLE, "SKIPPED (not an icon resource)", app.packageName, "resid=$resid appIcon=${app.icon}", dedupeKey = "$resid")
                    return
                }
                swapOrLog(M_GETDRAWABLE, param, app, "resid=$resid")
            } catch (t: Throwable) {
                trace(M_GETDRAWABLE, "ERROR", "?", t.toString(), dedupeKey = t.javaClass.name)
            }
        }
    }

    /** getDrawable is also used for other resources: only a mipmap or an ic_launcher* entry counts as an app icon. */
    private fun isIconResource(pm: android.content.pm.PackageManager?, app: ApplicationInfo, resid: Int): Boolean = try {
        val res = pm?.getResourcesForApplication(app)
        res?.getResourceTypeName(resid) == "mipmap" || res?.getResourceEntryName(resid)?.startsWith("ic_launcher") == true
    } catch (_: Throwable) {
        false
    }

    /** Shared tail of both hooks: log what was seen, swap the icon when a payload exists, log the outcome. */
    private fun swapOrLog(method: String, param: HookParam, app: ApplicationInfo, via: String) {
        val pkg = app.packageName
        val meta = app.metaData
        val bytes = meta?.getByteArray(Identity.ICON_META_KEY)
        val rev = meta?.getLong(Identity.ICON_REV_META_KEY, 0L) ?: 0L
        trace(method, "SEEN", pkg, "via=$via payload=${if (bytes == null) "none" else "${bytes.size}B rev=$rev"}", dedupeKey = "$rev:${bytes?.size}")
        if (bytes == null) return
        val drawable = drawableFor(app)
        if (drawable == null) {
            trace(method, "SWAP-FAILED (decode)", pkg, "rev=$rev bytes=${bytes.size}", dedupeKey = "$rev")
            return
        }
        param.setResult(drawable)
        trace(method, "SWAPPED", pkg, "via=$via rev=$rev bytes=${bytes.size}", dedupeKey = "$rev")
    }

    private fun drawableFor(app: ApplicationInfo): Drawable? {
        val meta = app.metaData ?: return null
        val bytes = meta.getByteArray(Identity.ICON_META_KEY) ?: return null
        val rev = meta.getLong(Identity.ICON_REV_META_KEY, 0L)
        val key = "${app.packageName}:${app.uid / 100_000}:$rev:${bytes.size}"
        val bmp = synchronized(bitmaps) { bitmaps[key] } ?: decode(bytes)?.also { synchronized(bitmaps) { bitmaps[key] = it } } ?: return null
        return BitmapDrawable(Resources.getSystem(), bmp)
    }

    private fun decode(bytes: ByteArray): Bitmap? = try {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.also {
            it.density = Bitmap.DENSITY_NONE // intrinsic size = pixel size; the launcher scales to what it needs
        }
    } catch (_: Throwable) {
        null
    }
}
