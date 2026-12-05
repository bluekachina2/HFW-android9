package dev.hfw.core

import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.content.pm.ShortcutInfo
import java.util.concurrent.ConcurrentHashMap

/** Helpers for the result types of LauncherAppsImpl (ParceledListSlice of LauncherActivityInfoInternal / ResolveInfo). */
internal object Slices {
    private const val KIND_NONE = 0
    private const val KIND_GETTER = 1
    private const val KIND_FIELD_M = 2
    private const val KIND_FIELD_PLAIN = 3
    private val rebuildFailureLogged = java.util.concurrent.atomic.AtomicBoolean(false)
    private val activityInfoAccessCache = ConcurrentHashMap<Class<*>, Int>()
    fun list(result: Any): List<*>? {
        if (result is List<*>) return result
        val be = Runtime.be()
        return try {
            be.callMethod(result, "getList") as? List<*>
        } catch (_: Throwable) {
            try {
                be.getObjectField(result, "mList") as? List<*>
            } catch (_: Throwable) {
                null
            }
        }
    }

    fun rebuild(original: Any, items: ArrayList<Any>): Any {
        if (original is List<*>) return items
        val be = Runtime.be()
        return try {
            be.newInstance(original.javaClass, items) ?: original
        } catch (_: Throwable) {
            try {
                be.setObjectField(original, "mList", items)
                original
            } catch (t: Throwable) {
                // Handing back the original means the unfiltered list is returned: say so once, never silently.
                if (rebuildFailureLogged.compareAndSet(false, true)) HealthLog.event("could not rebuild filtered list (${original.javaClass.name}); hidden entries may leak", t)
                original
            }
        }
    }

    /** ResolveInfo (Android 11), LauncherActivityInfoInternal (12+), or a bare ActivityInfo. */
    fun activityInfo(item: Any?): ActivityInfo? {
        if (item == null) return null
        if (item is ActivityInfo) return item
        if (item is ResolveInfo) return item.activityInfo
        if (item is ShortcutInfo) return null
        val cls = item.javaClass
        val be = Runtime.be()
        return when (activityInfoAccessCache[cls]) {
            KIND_NONE -> null
            KIND_GETTER -> runCatching { be.callMethod(item, "getActivityInfo") as? ActivityInfo }.getOrNull()
            KIND_FIELD_M -> runCatching { be.getObjectField(item, "mActivityInfo") as? ActivityInfo }.getOrNull()
            KIND_FIELD_PLAIN -> runCatching { be.getObjectField(item, "activityInfo") as? ActivityInfo }.getOrNull()
            else -> try {
                (be.callMethod(item, "getActivityInfo") as? ActivityInfo).also {
                    activityInfoAccessCache.putIfAbsent(cls, KIND_GETTER)
                }
            } catch (_: Throwable) {
                try {
                    (be.getObjectField(item, "mActivityInfo") as? ActivityInfo).also {
                        activityInfoAccessCache.putIfAbsent(cls, KIND_FIELD_M)
                    }
                } catch (_: Throwable) {
                    try {
                        (be.getObjectField(item, "activityInfo") as? ActivityInfo).also {
                            activityInfoAccessCache.putIfAbsent(cls, KIND_FIELD_PLAIN)
                        }
                    } catch (_: Throwable) {
                        activityInfoAccessCache.putIfAbsent(cls, KIND_NONE)
                        null
                    }
                }
            }
        }
    }

    fun setActivityInfo(item: Any, ai: ActivityInfo) {
        if (item is ResolveInfo) {
            item.activityInfo = ai
            return
        }
        val be = Runtime.be()
        try {
            be.setObjectField(item, "mActivityInfo", ai)
        } catch (_: Throwable) {
            val f = item.javaClass.declaredFields.firstOrNull { it.type == ActivityInfo::class.java } ?: return
            f.isAccessible = true
            f.set(item, ai)
        }
    }
}
