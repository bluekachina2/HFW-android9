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
import dev.hfw.Identity
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Client side of custom icons on Android 8-13, loaded into every scoped app process. See LegacyIcons / NameHooks for the
 * system_server half. Nothing here ever throws into the host app: any problem simply leaves the original icon in place.
 */
internal object IconClient {
    private val installed = AtomicBoolean(false)

    /** Decoded icons, newest last. Small on purpose: only apps with a custom icon ever end up here. */
    private val bitmaps = object : LinkedHashMap<String, Bitmap>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?) = size > 48
    }

    fun install(be: HookBackend) {
        if (!installed.compareAndSet(false, true)) return
        var hooked = 0
        if (hook(be, "android.app.ApplicationPackageManager", "loadUnbadgedItemIcon", unbadgedItemIcon, PackageItemInfo::class.java, ApplicationInfo::class.java)) hooked++
        if (hook(be, "android.content.pm.LauncherActivityInfo", "getIcon", launcherIcon, Int::class.javaPrimitiveType!!)) hooked++
        if (hook(be, "android.app.ApplicationPackageManager", "getDrawable", getDrawableIcon, String::class.java, Int::class.javaPrimitiveType!!, ApplicationInfo::class.java)) hooked++
        be.log("icon client hooks installed: $hooked of 3")
        if (hooked == 0) installed.set(false)
    }

    private fun hook(be: HookBackend, className: String, method: String, cb: HookCallback, vararg types: Class<*>): Boolean = try {
        be.hookMethod(Class.forName(className).getDeclaredMethod(method, *types), cb)
        true
    } catch (t: Throwable) {
        be.log("icon client: cannot hook $className.$method", t)
        false
    }

    private val unbadgedItemIcon = object : HookCallback() {
        override fun before(param: HookParam) {
            try {
                val item = param.args[0] as? PackageItemInfo ?: return
                if (item !is ApplicationInfo && item !is ActivityInfo) return // services, providers, permissions keep their icons
                val app = (param.args[1] as? ApplicationInfo) ?: (item as? ApplicationInfo) ?: (item as? ActivityInfo)?.applicationInfo ?: return
                if (item.packageName != app.packageName) return
                val d = drawableFor(app) ?: return
                param.setResult(d)
            } catch (_: Throwable) {
                // leave the original icon
            }
        }
    }

    private val launcherIcon = object : HookCallback() {
        override fun before(param: HookParam) {
            try {
                val app = (param.thisObject as? LauncherActivityInfo)?.applicationInfo ?: return
                val d = drawableFor(app) ?: return
                param.setResult(d)
            } catch (_: Throwable) {
                // leave the original icon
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
                if (!hasMeta) return // normal app: the common, cheap exit
                val pkg = param.args[0] as? String
                if (pkg != null && pkg != app.packageName) return
                if (resid != app.icon && !isIconResource(param.thisObject as? PackageManager, app, resid)) return
                val d = drawableFor(app) ?: return
                param.setResult(d)
            } catch (_: Throwable) {
                // leave the original icon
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
        if (bmp == null) return null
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
