package dev.hfw.core

import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.PackageManager
import android.content.pm.PackageItemInfo
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.Log
import dev.hfw.Identity
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * DEBUG BUILD of IconClient: same behaviour as the normal one, plus plain android.util.Log output (tag HFW-ICON) that shows
 * up in logcat of the process it runs in (launcher, Settings, ...). Set [DEBUG] to false to silence it again.
 *
 * Client side of custom icons on Android 8-13, loaded into every scoped app process. See LegacyIcons / NameHooks for the
 * system_server half. Nothing here ever throws into the host app: any problem simply leaves the original icon in place.
 */
internal object IconClient {
    private const val DEBUG = true
    private const val TAG = "HFW-ICON"

    /** Packages whose every icon request is logged, payload or not (so we can see whether system_server attached one). */
    private val WATCH = arrayOf("nagramx")

    private val installed = AtomicBoolean(false)
    private val calls = AtomicInteger(0)
    private val errors = AtomicInteger(0)

    private fun dbg(msg: String) {
        if (!DEBUG) return
        try { Log.i(TAG, msg) } catch (_: Throwable) {}
    }

    private fun dbgErr(msg: String, t: Throwable) {
        if (!DEBUG) return
        if (errors.incrementAndGet() > 30) return
        try { Log.w(TAG, msg, t) } catch (_: Throwable) {}
    }

    private fun watched(pkg: String?): Boolean = pkg != null && WATCH.any { pkg.contains(it) }

    /** Decoded icons, newest last. Small on purpose: only apps with a custom icon ever end up here. */
    private val bitmaps = object : LinkedHashMap<String, Bitmap>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?) = size > 48
    }

    fun install(be: HookBackend) {
        dbg("install() called in pid=${android.os.Process.myPid()} alreadyInstalled=${installed.get()}")
        if (!installed.compareAndSet(false, true)) return
        var hooked = 0
        if (hook(be, "android.app.ApplicationPackageManager", "loadUnbadgedItemIcon", unbadgedItemIcon, PackageItemInfo::class.java, ApplicationInfo::class.java)) hooked++
        if (hook(be, "android.content.pm.LauncherActivityInfo", "getIcon", launcherIcon, Int::class.javaPrimitiveType!!)) hooked++
        if (hook(be, "android.app.ApplicationPackageManager", "getDrawable", getDrawableIcon, String::class.java, Int::class.javaPrimitiveType!!, ApplicationInfo::class.java)) hooked++
        be.log("icon client hooks installed: $hooked of 3")
        dbg("icon client hooks installed: $hooked of 3 (pid=${android.os.Process.myPid()})")
        if (hooked == 0) installed.set(false)
    }

    private fun hook(be: HookBackend, className: String, method: String, cb: HookCallback, vararg types: Class<*>): Boolean = try {
        be.hookMethod(Class.forName(className).getDeclaredMethod(method, *types), cb)
        dbg("hooked $className.$method")
        true
    } catch (t: Throwable) {
        be.log("icon client: cannot hook $className.$method", t)
        dbgErr("cannot hook $className.$method", t)
        false
    }

    private val unbadgedItemIcon = object : HookCallback() {
        override fun before(param: HookParam) {
            try {
                val item = param.args[0] as? PackageItemInfo ?: return
                if (item !is ApplicationInfo && item !is ActivityInfo) return // services, providers, permissions keep their icons
                val app = (param.args[1] as? ApplicationInfo) ?: (item as? ApplicationInfo) ?: (item as? ActivityInfo)?.applicationInfo ?: return
                val hasMeta = app.metaData?.containsKey(Identity.ICON_META_KEY) == true
                if (hasMeta || watched(app.packageName) || calls.incrementAndGet() <= 5) {
                    dbg("unbadgedItemIcon pkg=${item.packageName} app=${app.packageName} hasPayload=$hasMeta")
                }
                if (item.packageName != app.packageName) return
                val d = drawableFor(app) ?: return
                dbg("unbadgedItemIcon -> replaced icon of ${app.packageName}")
                param.setResult(d)
            } catch (t: Throwable) {
                dbgErr("unbadgedItemIcon failed", t) // leave the original icon
            }
        }
    }

    private val launcherIcon = object : HookCallback() {
        override fun before(param: HookParam) {
            try {
                val app = (param.thisObject as? LauncherActivityInfo)?.applicationInfo ?: return
                val hasMeta = app.metaData?.containsKey(Identity.ICON_META_KEY) == true
                if (hasMeta || watched(app.packageName) || calls.incrementAndGet() <= 5) {
                    dbg("LauncherActivityInfo.getIcon pkg=${app.packageName} hasPayload=$hasMeta")
                }
                val d = drawableFor(app) ?: return
                dbg("LauncherActivityInfo.getIcon -> replaced icon of ${app.packageName}")
                param.setResult(d)
            } catch (t: Throwable) {
                dbgErr("getIcon failed", t) // leave the original icon
            }
        }
    }

    private val getDrawableIcon = object : HookCallback() {
        override fun before(param: HookParam) {
            try {
                val resid = param.args[1] as? Int ?: return
                if (resid == 0) return
                val app = param.args[2] as? ApplicationInfo ?: return
                val hasMeta = app.metaData?.containsKey(Identity.ICON_META_KEY) == true
                if (hasMeta || watched(app.packageName)) {
                    dbg("getDrawable pkg=${param.args[0]} app=${app.packageName} resid=$resid appIcon=${app.icon} hasPayload=$hasMeta")
                }
                if (!hasMeta) return // normal app: the common, cheap exit
                val pkg = param.args[0] as? String
                if (pkg != null && pkg != app.packageName) return
                if (resid != app.icon && !isIconResource(param.thisObject as? PackageManager, app, resid)) {
                    dbg("getDrawable: resid $resid of ${app.packageName} is not an icon resource, skipped")
                    return
                }
                val d = drawableFor(app) ?: return
                dbg("getDrawable -> replaced icon of ${app.packageName}")
                param.setResult(d)
            } catch (t: Throwable) {
                dbgErr("getDrawable failed", t) // leave the original icon
            }
        }
    }

    /** getDrawable also serves other resources: only a mipmap or an ic_launcher* entry counts as an app icon. */
    private fun isIconResource(pm: PackageManager?, app: ApplicationInfo, resid: Int): Boolean = try {
        val res = pm?.getResourcesForApplication(app)
        res?.getResourceTypeName(resid) == "mipmap" || res?.getResourceEntryName(resid)?.startsWith("ic_launcher") == true
    } catch (_: Throwable) {
        false
    }

    private fun drawableFor(app: ApplicationInfo): Drawable? {
        val meta = app.metaData ?: return null
        val bytes = meta.getByteArray(Identity.ICON_META_KEY) ?: return null
        val rev = meta.getLong(Identity.ICON_REV_META_KEY, 0L)
        val key = "${app.packageName}:${app.uid / 100_000}:$rev:${bytes.size}"
        val cached = synchronized(bitmaps) { bitmaps[key] }
        val bmp = cached ?: decode(bytes)?.also { synchronized(bitmaps) { bitmaps[key] = it } }
        if (bmp == null) {
            dbg("drawableFor ${app.packageName}: payload ${bytes.size} bytes but decode FAILED")
            return null
        }
        dbg("drawableFor ${app.packageName}: payload ${bytes.size} bytes rev=$rev bitmap=${bmp.width}x${bmp.height} cached=${cached != null}")
        return BitmapDrawable(Resources.getSystem(), bmp)
    }

    private fun decode(bytes: ByteArray): Bitmap? = try {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.also {
            it.density = Bitmap.DENSITY_NONE // intrinsic size = pixel size; the launcher scales to what it needs
        }
    } catch (t: Throwable) {
        dbgErr("decode failed", t)
        null
    }
}
