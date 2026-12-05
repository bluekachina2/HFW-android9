package dev.hfw.core

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import dev.hfw.Identity
import dev.hfw.state.Overlay
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * system_server side of custom icons on Android 8.0 - 13 (everything below the FabricatedOverlay path of [IconOverlays]).
 *
 * There is no runtime resource overlay to lean on here, so the icon travels with the app's own ApplicationInfo instead:
 * [NameHooks] adds the PNG bytes of the active icon rule to the *copy* of the ApplicationInfo it already makes for custom
 * names, under [Identity.ICON_META_KEY]. Every process that asks the package manager for that app gets the bytes along with
 * it, and [IconClient] (loaded into the launcher / Settings / ... through the module scope) draws them instead of the
 * app's own icon. No file is ever read by another process, so SELinux has nothing to say about it.
 *
 * The PNGs live in the same `icons/` directory the overlay path uses and are written by [IconOverlays.apply].
 */
internal object LegacyIcons {
    /** Below this the module keeps using FabricatedOverlays. */
    const val OVERLAY_SDK = 34

    /** Android 8.0 (the lower bound of libxposed API 101) up to, not including, the overlay path. */
    val active: Boolean get() = Build.VERSION.SDK_INT in 26 until OVERLAY_SDK

    /** One ApplicationInfo travels over Binder many times; keep each payload well below the 1 MB transaction limit. */
    const val MAX_PAYLOAD_BYTES = dev.hfw.state.Limits.LEGACY_ICON_BYTES

    private class Entry(val stamp: Long, val length: Long, val bytes: ByteArray)

    private val cache = ConcurrentHashMap<String, Entry>()

    private val noted = HashSet<String>()

    /**
     * Writes [msg] to [HealthLog] (the in-app log + the module log) once per [key]. payload() runs on every
     * ApplicationInfo system_server hands out, so anything it reports has to be de-duplicated.
     */
    fun note(key: String, msg: String) {
        synchronized(noted) {
            if (noted.size >= 512) noted.clear()
            if (!noted.add(key)) return
        }
        HealthLog.event("legacy icon: $msg")
    }

    fun iconFile(pkg: String, scopedUserId: Int?): File =
        File(File(StateStore.dir, "icons"), if (scopedUserId != null) "${scopedUserId}_$pkg.png" else "$pkg.png")

    /** Forgets what was read from disk (a rule was removed, or the module was wiped). */
    fun evict(pkg: String, scopedUserId: Int?) {
        cache.remove(iconFile(pkg, scopedUserId).path)
    }

    fun clear() = cache.clear()

    /** Returns the file's bytes, re-reading only when it changed on disk. Null when missing, empty or too large. */
    private fun read(file: File): ByteArray? {
        val stamp = file.lastModified()
        val length = file.length()
        if (stamp == 0L || length <= 0L || length > MAX_PAYLOAD_BYTES) {
            cache.remove(file.path)
            return null
        }
        cache[file.path]?.let { if (it.stamp == stamp && it.length == length) return it.bytes }
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        cache[file.path] = Entry(stamp, length, bytes)
        return bytes
    }

    /** The icon bytes and the revision they belong to for [pkg] in [userId]; null when the app has no (usable) custom icon. */
    fun payload(pkg: String, userId: Int): Pair<ByteArray, Long>? {
        val snap = StateStore.snapshot
        val rule = snap.iconRuleOf(pkg, userId) ?: return null // no rule = a normal app; deliberately not logged
        // overlayRev/overlayStatus are written by IconOverlays.apply *after* the file is in place: the client may only
        // ever see a revision whose bytes are already on disk, otherwise it would cache the old picture under the new one.
        if (rule.iconRev <= 0L || rule.overlayRev <= 0L || rule.overlayStatus != Overlay.OK) {
            note("$pkg:$userId:state:${rule.iconRev}:${rule.overlayRev}:${rule.overlayStatus}",
                "$pkg u$userId has an icon rule but it is not ready, nothing attached (iconRev=${rule.iconRev} overlayRev=${rule.overlayRev} overlayStatus=${rule.overlayStatus}, OK=${Overlay.OK})")
            return null
        }
        val scoped = if (snap.icons[userId]?.containsKey(pkg) == true) userId else null
        val file = iconFile(pkg, scoped)
        val bytes = read(file)
        if (bytes == null) {
            note("$pkg:$userId:file:${rule.overlayRev}",
                "$pkg u$userId rule is ready (rev ${rule.overlayRev}) but the PNG is missing, empty or over $MAX_PAYLOAD_BYTES bytes: ${file.path} exists=${file.exists()} length=${file.length()}")
            return null
        }
        note("$pkg:$userId:ready:${rule.overlayRev}:${bytes.size}", "$pkg u$userId payload ready (rev ${rule.overlayRev}, ${bytes.size} bytes, ${file.path})")
        return bytes to rule.overlayRev
    }

    /** Puts [payload] into [target]'s metaData (a fresh Bundle: the original may be shared with cached objects). */
    fun attach(target: ApplicationInfo, payload: Pair<ByteArray, Long>) {
        val meta = Bundle()
        target.metaData?.let { meta.putAll(it) }
        meta.putByteArray(Identity.ICON_META_KEY, payload.first)
        meta.putLong(Identity.ICON_REV_META_KEY, payload.second)
        target.metaData = meta
    }
}
