package dev.hfw.core

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.UserHandle
import android.provider.Settings
import dev.hfw.Identity
import dev.hfw.data.DurableFiles
import dev.hfw.state.IconColors
import dev.hfw.state.Limits
import dev.hfw.state.Overlay
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * system_server only. Custom icons are FabricatedOverlays (runtime resource overlays) on the target app's launcher
 * icon resource, so every process that loads that resource - launcher, Settings, apps that list installed apps -
 * sees the new icon without being in the module's scope and without any client-side hook.
 *
 * Android 14+ only (FabricatedOverlay values from file descriptors). All platform classes are reached by reflection.
 * The ledger (which overlay is registered at which revision) lives in [StateStore], not here.
 */
internal class IconOverlays {
    class Outcome(val status: Int, val rev: Long)

    data class ProbeReport(
        val state: String,
        val cause: String,
        val ts: Long,
        val boot: Int,
        val enforcing: Boolean,
        val detail: String,
        val markerPresent: Boolean = false,
        val markerVersion: Int = 0,
    )

    val supported: Boolean get() = Build.VERSION.SDK_INT >= LegacyIcons.OVERLAY_SDK

    /** Android 8-13: no overlays; the icon is delivered to the launcher through the ApplicationInfo ([LegacyIcons], [IconClient]). */
    val legacy: Boolean get() = LegacyIcons.active

    /** idmap2d died on our file descriptor (SELinux). Reset per round with [beginRound]; every package would fail alike. */
    @Volatile
    var blocked = false
        private set

    /** Sticky result of the last real overlay attempt: 0 = never tried, 1 = registered fine, 2 = blocked by SELinux. Not reset per round. */
    @Volatile
    var lastResult = 0
        private set

    fun beginRound() {
        blocked = false
    }

    private fun iconDir() = File(StateStore.dir, "icons")

    private class Api(
        val builderCtor: java.lang.reflect.Constructor<*>,
        val setValue: java.lang.reflect.Method,
        val build: java.lang.reflect.Method,
        val getIdentifier: java.lang.reflect.Method,
        val idCtor: java.lang.reflect.Constructor<*>,
        val txBuilderCtor: java.lang.reflect.Constructor<*>,
        val txRegister: java.lang.reflect.Method,
        val txUnregister: java.lang.reflect.Method,
        val txSetEnabled: java.lang.reflect.Method,
        val txBuild: java.lang.reflect.Method,
        val commit: java.lang.reflect.Method,
        val getInfo: java.lang.reflect.Method?,
        val setColor: java.lang.reflect.Method?,
        val isEnabled: java.lang.reflect.Method?,
    )

    private val api: Api? by lazy {
        runCatching {
            val fo = Class.forName("android.content.om.FabricatedOverlay")
            val fb = Class.forName("android.content.om.FabricatedOverlay\$Builder")
            val id = Class.forName("android.content.om.OverlayIdentifier")
            val tx = Class.forName("android.content.om.OverlayManagerTransaction")
            val tb = Class.forName("android.content.om.OverlayManagerTransaction\$Builder")
            val om = Class.forName("android.content.om.OverlayManager")
            val info = runCatching { Class.forName("android.content.om.OverlayInfo") }.getOrNull()
            Api(
                builderCtor = fb.getConstructor(String::class.java, String::class.java, String::class.java),
                setValue = fb.getMethod("setResourceValue", String::class.java, ParcelFileDescriptor::class.java, String::class.java),
                build = fb.getMethod("build"),
                getIdentifier = fo.getMethod("getIdentifier"),
                idCtor = id.getConstructor(String::class.java, String::class.java),
                txBuilderCtor = tb.getConstructor(),
                txRegister = tb.getMethod("registerFabricatedOverlay", fo),
                txUnregister = tb.getMethod("unregisterFabricatedOverlay", id),
                txSetEnabled = tb.getMethod("setEnabled", id, java.lang.Boolean.TYPE, Integer.TYPE),
                txBuild = tb.getMethod("build"),
                commit = om.getMethod("commit", tx),
                setColor = runCatching { fb.getMethod("setResourceValue", String::class.java, Integer.TYPE, Integer.TYPE, String::class.java) }.getOrNull(),
                getInfo = info?.let { runCatching { om.getMethod("getOverlayInfo", id, UserHandle::class.java) }.getOrNull() },
                isEnabled = info?.let { runCatching { it.getMethod("isEnabled") }.getOrNull() },
            )
        }.onFailure { HealthLog.event("overlay API not available on this Android version", it) }.getOrNull()
    }

    /** The name of the overlay registered for [pkg] (per-profile when [scopedUserId] is set). */
    internal fun overlayName(pkg: String, scopedUserId: Int? = null) =
        if (scopedUserId != null) "hfw_u${scopedUserId}_" + pkg.replace('.', '_')
        else "hfw_" + pkg.replace('.', '_')

    private fun iconFileName(pkg: String, scopedUserId: Int? = null) =
        if (scopedUserId != null) "${scopedUserId}_$pkg.png" else "$pkg.png"

    private fun overlayManager(ctx: Context): Any? = ctx.getSystemService("overlay")

    fun isEnabled(ctx: Context, pkg: String, user: UserHandle, scopedUserId: Int? = null): Boolean {
        if (legacy) return LegacyIcons.iconFile(pkg, scopedUserId).isFile
        val a = api ?: return false
        val om = overlayManager(ctx) ?: return false
        val gi = a.getInfo ?: return false
        val en = a.isEnabled ?: return false
        return runCatching {
            val id = a.idCtor.newInstance("android", overlayName(pkg, scopedUserId))
            val info = gi.invoke(om, id, user) ?: return false
            en.invoke(info) as Boolean
        }.getOrDefault(false)
    }

    /** Builds (or rebuilds) the overlay for [pkg] from the icon the manager provides. Must run off the binder thread. */
    fun apply(ctx: Context, pkg: String, users: List<UserHandle>, scopedUserId: Int? = null): Outcome {
        if (legacy) return applyLegacy(ctx, pkg, scopedUserId)
        if (!supported) return Outcome(Overlay.UNSUPPORTED, 0L)
        val a = api ?: return Outcome(Overlay.UNSUPPORTED, 0L)
        if (blocked) return Outcome(Overlay.BLOCKED, 0L)
        if (StateStore.wiped) return Outcome(Overlay.FAILED, 0L) // the module was removed: never write into its directory again
        val identity = Binder.clearCallingIdentity()
        try {
            val om = overlayManager(ctx) ?: run {
                HealthLog.event("overlay service not available")
                return Outcome(Overlay.FAILED, 0L)
            }
            val fetchArg = if (scopedUserId != null) "$scopedUserId:$pkg" else pkg
            val (png, rev) = fetchIcon(ctx, fetchArg, pkg) ?: return Outcome(Overlay.FAILED, 0L)
            if (pkg == Identity.PACKAGE) {
                IconColors.decode(png)?.let { return applyOwnColors(ctx, a, om, users, scopedUserId, it, rev) }
            }
            val res = runCatching { iconResources(ctx, pkg, users) }
                .onFailure { HealthLog.event("$pkg: icon resource lookup failed", it) }.getOrNull()
                ?.takeIf { it.isNotEmpty() } ?: return Outcome(Overlay.FAILED, 0L)
            val dir = iconDir()
            dir.mkdirs()
            dir.setExecutable(true, false)
            val file = File(dir, iconFileName(pkg, scopedUserId))
            DurableFiles.writeAtomically(file.path, png, worldReadable = true)

            val sdk = Build.VERSION.SDK_INT
            // every density with the current SDK qualifier: beats whatever variant the app ships (mdpi..xxxhdpi, anydpi-v26)
            val full = listOf("ldpi", "mdpi", "tvdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi", "anydpi", "nodpi").map { "$it-v$sdk" }
            val ovName = overlayName(pkg, scopedUserId)

            var id: Any?
            try {
                id = register(a, om, pkg, ovName, res, file, full)
            } catch (t: Throwable) {
                HealthLog.event("overlay register failed for $pkg (${full.size} configs): ${root(t)}")
                if (root(t).contains("DeadObject")) {
                    // idmap2d is killed on the fd by SELinux; every package would fail the same way
                    blocked = true
                    lastResult = 2
                    HealthLog.event("SELinux blocks icon overlays: install the ${Identity.APP_NAME} SELinux module")
                    return Outcome(Overlay.BLOCKED, 0L)
                }
                try {
                    id = register(a, om, pkg, ovName, res, file, listOf(null))
                    HealthLog.event("overlay for $pkg works with a single unqualified entry only")
                } catch (t2: Throwable) {
                    HealthLog.event("overlay register failed for $pkg even with one entry: ${root(t2)}")
                    if (root(t2).contains("DeadObject")) {
                        // same SELinux block as above, just seen on the fallback attempt
                        blocked = true
                        lastResult = 2
                        HealthLog.event("SELinux blocks icon overlays: install the ${Identity.APP_NAME} SELinux module")
                        return Outcome(Overlay.BLOCKED, 0L)
                    }
                    return Outcome(Overlay.FAILED, 0L)
                }
            }
            return enableEverywhere(ctx, a, om, pkg, users, scopedUserId, id, rev, res.joinToString(" + "))
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    /** Android 8-13: just keep the PNG on disk; [LegacyIcons] hands it out with the ApplicationInfo once this reports OK. */
    private fun applyLegacy(ctx: Context, pkg: String, scopedUserId: Int?): Outcome {
        if (StateStore.wiped) {
            HealthLog.event("legacy icon: $pkg not applied, the module state was wiped")
            return Outcome(Overlay.FAILED, 0L)
        }
        HealthLog.event("legacy icon: applying $pkg (scopedUser=${scopedUserId ?: "global"})")
        val identity = Binder.clearCallingIdentity()
        try {
            val fetchArg = if (scopedUserId != null) "$scopedUserId:$pkg" else pkg
            val (png, rev) = fetchIcon(ctx, fetchArg, pkg) ?: return Outcome(Overlay.FAILED, 0L)
            if (png.size > LegacyIcons.MAX_PAYLOAD_BYTES) {
                HealthLog.event("$pkg: icon is ${png.size} bytes, more than the ${LegacyIcons.MAX_PAYLOAD_BYTES} this Android version can carry; use a smaller icon size")
                return Outcome(Overlay.FAILED, 0L)
            }
            val file = LegacyIcons.iconFile(pkg, scopedUserId)
            file.parentFile?.mkdirs()
            DurableFiles.writeAtomically(file.path, png)
            LegacyIcons.evict(pkg, scopedUserId)
            lastResult = 1
            HealthLog.event("icon stored for $pkg (rev $rev, ${png.size} bytes, client-side hook)")
            return Outcome(Overlay.OK, rev)
        } catch (t: Throwable) {
            HealthLog.event("$pkg: storing the icon failed: ${root(t)}")
            return Outcome(Overlay.FAILED, 0L)
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    private fun enableEverywhere(ctx: Context, a: Api, om: Any, pkg: String, users: List<UserHandle>, scopedUserId: Int?, id: Any?, rev: Long, desc: String, recordVerification: Boolean = true): Outcome {
        if (recordVerification) lastResult = 1
        // the overlay is registered once for everybody; enabling is per user (personal profile, work profile, clones)
        val be = Runtime.be()
        var enabledFor = 0
        for (user in users) {
            val uid = userIdOf(user, be)
            try {
                val tx = a.txBuilderCtor.newInstance()
                a.txSetEnabled.invoke(tx, id, true, uid)
                a.commit.invoke(om, a.txBuild.invoke(tx))
                if (a.getInfo != null && a.isEnabled != null && !isEnabled(ctx, pkg, user, scopedUserId)) {
                    HealthLog.event("overlay not active for $pkg in user $uid (no idmap)")
                } else {
                    enabledFor++
                }
            } catch (t: Throwable) {
                HealthLog.event("overlay enable failed for $pkg in user $uid: ${root(t)}")
            }
        }
        if (enabledFor == 0) {
            runCatching { remove(ctx, pkg, scopedUserId) }
            return Outcome(Overlay.FAILED, 0L)
        }
        HealthLog.event("icon overlay applied: $pkg -> $desc (rev $rev, $enabledFor user(s))")
        return Outcome(Overlay.OK, rev)
    }

    /** HFW's own launcher icon: only three colour resources are overlaid, so the icon stays a real adaptive icon (no file, no SELinux fd issue). */
    private fun applyOwnColors(ctx: Context, a: Api, om: Any, users: List<UserHandle>, scopedUserId: Int?, argb: IntArray, rev: Long): Outcome {
        val pkg = Identity.PACKAGE
        val setColor = a.setColor ?: run {
            HealthLog.event("colour overlays not available on this Android version")
            return Outcome(Overlay.UNSUPPORTED, 0L)
        }
        val id = try {
            val builder = a.builderCtor.newInstance("android", overlayName(pkg, scopedUserId), pkg)
            val names = arrayOf("hfw_icon_bg", "hfw_icon_outline", "hfw_icon_fill")
            for (i in names.indices) setColor.invoke(builder, "$pkg:color/${names[i]}", 0x1c /* TYPE_INT_COLOR_ARGB8 */, argb[i], null)
            val overlay = a.build.invoke(builder)
            val tx = a.txBuilderCtor.newInstance()
            a.txRegister.invoke(tx, overlay)
            a.commit.invoke(om, a.txBuild.invoke(tx))
            a.getIdentifier.invoke(overlay)
        } catch (t: Throwable) {
            HealthLog.event("colour overlay register failed: ${root(t)}")
            return Outcome(Overlay.FAILED, 0L)
        }
        return enableEverywhere(ctx, a, om, pkg, users, scopedUserId, id, rev, "launcher icon colours", recordVerification = false)
    }

    fun remove(ctx: Context, pkg: String, scopedUserId: Int? = null) {
        if (legacy) {
            LegacyIcons.evict(pkg, scopedUserId)
            runCatching { LegacyIcons.iconFile(pkg, scopedUserId).delete() }
            HealthLog.event("icon removed: $pkg${if (scopedUserId != null) " (user $scopedUserId)" else ""}")
            return
        }
        val a = api ?: return
        val om = overlayManager(ctx) ?: return
        val identity = Binder.clearCallingIdentity()
        try {
            val id = a.idCtor.newInstance("android", overlayName(pkg, scopedUserId))
            val tx = a.txBuilderCtor.newInstance()
            a.txUnregister.invoke(tx, id)
            a.commit.invoke(om, a.txBuild.invoke(tx))
            HealthLog.event("icon overlay removed: $pkg${if (scopedUserId != null) " (user $scopedUserId)" else ""}")
        } catch (t: Throwable) {
            HealthLog.event("removing overlay of $pkg failed: ${root(t)}")
        } finally {
            runCatching { File(iconDir(), iconFileName(pkg, scopedUserId)).delete() }
            Binder.restoreCallingIdentity(identity)
        }
    }

    private fun fetchIcon(ctx: Context, arg: String, pkg: String): Pair<ByteArray, Long>? {
        val b = try {
            ctx.contentResolver.call(Uri.parse("content://${Identity.PROVIDER_AUTHORITY}"), Identity.PROVIDER_METHOD_ICON, arg, null)
        } catch (t: Throwable) {
            HealthLog.event("$pkg: icon fetch failed", t)
            return null
        }
        val png = b?.getByteArray(Identity.PROVIDER_EXTRA_PNG)
        if (png == null || png.isEmpty() || png.size > Limits.MAX_ICON_BYTES) {
            HealthLog.event("manager returned no usable icon for $pkg")
            return null
        }
        return png to (b.getLong(Identity.PROVIDER_EXTRA_REV, 0L))
    }

    /**
     * Resource names ("pkg:mipmap/ic_launcher") of every icon the launcher can show for [pkg]: the application icon plus
     * the icon of each enabled launcher entry (activities and aliases often declare their own android:icon).
     */
    private fun iconResources(ctx: Context, pkg: String, users: List<UserHandle>): List<String> {
        val pm = ctx.packageManager
        val be = Runtime.be()
        // the app may exist only in the work profile: ask per user instead of assuming user 0
        var ai: android.content.pm.ApplicationInfo? = null
        for (u in users) {
            ai = runCatching { be.callMethod(pm, "getApplicationInfoAsUser", pkg, 0, userIdOf(u, be)) as? android.content.pm.ApplicationInfo }.getOrNull()
            if (ai != null) break
        }
        if (ai == null) ai = pm.getApplicationInfo(pkg, 0)
        val res = pm.getResourcesForApplication(ai!!)
        val ids = LinkedHashSet<Int>()
        if (ai.icon != 0) ids.add(ai.icon)
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg)
        val entries = ArrayList<android.content.pm.ResolveInfo>()
        for (u in users) {
            @Suppress("UNCHECKED_CAST")
            val r = runCatching { be.callMethod(pm, "queryIntentActivitiesAsUser", intent, PackageManager.MATCH_DISABLED_COMPONENTS, userIdOf(u, be)) as? List<android.content.pm.ResolveInfo> }
                .onFailure { HealthLog.event("$pkg: launcher entry lookup failed", it) }.getOrNull()
            if (r != null) entries.addAll(r)
        }
        for (ri in entries) {
            val info = ri.activityInfo ?: continue
            // disabled aliases are other logos of the app: leave them alone
            if (info.icon != 0 && info.enabled) ids.add(info.icon)
        }
        if (ids.isEmpty()) {
            HealthLog.event("$pkg has no icon resource; nothing to overlay")
            return emptyList()
        }
        return ids.mapNotNull { id ->
            runCatching { res.getResourceName(id) }.onFailure { HealthLog.event("$pkg: no name for icon 0x${Integer.toHexString(id)}", it) }.getOrNull()
        }.distinct()
    }

    /** Builds the overlay from [file] (one fd per config) and registers it; returns its OverlayIdentifier. */
    private fun register(a: Api, om: Any, pkg: String, ovName: String, res: List<String>, file: File, configs: List<String?>): Any? {
        val fds = ArrayList<ParcelFileDescriptor>()
        try {
            val builder = a.builderCtor.newInstance("android", ovName, pkg)
            for (r in res) for (c in configs) {
                val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                fds.add(fd)
                a.setValue.invoke(builder, r, fd, c)
            }
            val overlay = a.build.invoke(builder)
            val tx = a.txBuilderCtor.newInstance()
            a.txRegister.invoke(tx, overlay)
            a.commit.invoke(om, a.txBuild.invoke(tx))
            return a.getIdentifier.invoke(overlay)
        } finally {
            fds.forEach { runCatching { it.close() } }
        }
    }

    /**
     * Checks the SELinux module's boot marker (`/data/system/hfw/sepolicy_ready` vs `/proc/sys/kernel/random/boot_id`)
     * and runs a one-shot file-descriptor FRRO probe against [Identity.PACKAGE]'s `drawable/hfw_probe`.
     */
    fun probe(ctx: Context, userId: Int): ProbeReport {
        val now = System.currentTimeMillis()
        val boot = bootCount(ctx)
        val enforcing = isSELinuxEnforced()
        val (markerPresent, markerVersion) = readModuleMarker()
        if (!supported) return ProbeReport("unknown", "other", now, boot, enforcing, "Android 14+ required", markerPresent, markerVersion)
        val a = api ?: return ProbeReport("failed", "other", now, boot, enforcing, "Overlay API unavailable", markerPresent, markerVersion)
        val om = overlayManager(ctx) ?: return ProbeReport("failed", "other", now, boot, enforcing, "Overlay service unavailable", markerPresent, markerVersion)

        val pkg = Identity.PACKAGE
        val ovName = "hfw_probe"
        val dir = iconDir()
        val file = File(dir, "hfw_probe.png")
        val identity = Binder.clearCallingIdentity()
        try {
            dir.mkdirs()
            dir.setExecutable(true, false)
            val png = probeRedPng()
            DurableFiles.writeAtomically(file.path, png, worldReadable = true)

            val id = register(a, om, pkg, ovName, listOf("$pkg:drawable/hfw_probe"), file, listOf(null))
            val tx = a.txBuilderCtor.newInstance()
            a.txSetEnabled.invoke(tx, id, true, userId)
            a.commit.invoke(om, a.txBuild.invoke(tx))

            val active = if (a.getInfo != null && a.isEnabled != null) {
                val info = a.getInfo.invoke(om, id, UserHandle.getUserHandleForUid(userId * 100_000))
                info != null && (a.isEnabled.invoke(info) as Boolean)
            } else {
                true
            }
            if (!active) {
                val avc = if (enforcing) readAvcSnippet() else null
                val cause = if (avc != null) "selinux" else "other"
                val detail = (avc ?: "Overlay not active (no idmap)").take(200)
                return ProbeReport(if (cause == "selinux") "blocked" else "failed", cause, now, boot, enforcing, detail, markerPresent, markerVersion)
            }
            lastResult = 1
            return ProbeReport("ok", "none", now, boot, enforcing, "", markerPresent, markerVersion)
        } catch (t: Throwable) {
            val err = root(t)
            val sig = isSelinuxSignature(t, err)
            val cause = if (enforcing && sig) "selinux" else "other"
            val avc = if (cause == "selinux") readAvcSnippet() else null
            if (cause == "selinux") lastResult = 2
            val detail = (avc ?: err).take(200)
            return ProbeReport(if (cause == "selinux") "blocked" else "failed", cause, now, boot, enforcing, detail, markerPresent, markerVersion)
        } finally {
            unregisterByName(a, om, ovName)
            runCatching { file.delete() }
            Binder.restoreCallingIdentity(identity)
        }
    }

    /**
     * Null when the services the probe needs exist yet; otherwise why not. The probe runs while the system is still booting,
     * so "not ready" must never be mistaken for "SELinux blocks it".
     */
    fun notReadyReason(ctx: Context): String? {
        if (overlayManager(ctx) == null) return "overlay service not ready"
        return try {
            ctx.packageManager.getApplicationInfo(Identity.PACKAGE, 0)
            null
        } catch (_: PackageManager.NameNotFoundException) {
            "${Identity.APP_NAME} package not scanned yet"
        } catch (t: Throwable) {
            "package manager not ready: ${root(t)}".take(200)
        }
    }

    /** A report with the current boot, SELinux mode and module marker filled in. */
    fun report(ctx: Context, state: String, cause: String, detail: String): ProbeReport {
        val (markerPresent, markerVersion) = readModuleMarker()
        return ProbeReport(state, cause, System.currentTimeMillis(), bootCount(ctx), isSELinuxEnforced(), detail.take(200), markerPresent, markerVersion)
    }

    /** Returns `(presentForCurrentBoot, moduleVersionCode)` from `/data/system/hfw/sepolicy_ready`. */
    fun readModuleMarker(): Pair<Boolean, Int> = readMarkerFile("sepolicy_ready")

    /** Returns `(activePresent, activeVersion, pendingInstallVersion)` for the current boot. */
    fun readModuleStatus(): Triple<Boolean, Int, Int> {
        val (activePresent, activeVersion) = readMarkerFile("sepolicy_ready")
        val (pendingPresent, pendingVersion) = readMarkerFile("sepolicy_installed")
        return Triple(activePresent, activeVersion, if (pendingPresent) pendingVersion else 0)
    }

    private fun readMarkerFile(name: String): Pair<Boolean, Int> = runCatching {
        val marker = File(StateStore.dir, name)
        if (!marker.isFile) return@runCatching false to 0
        val parts = marker.readText().trim().split(':', limit = 2)
        val ver = parts.getOrNull(0)?.toIntOrNull() ?: 0
        val markerBootId = parts.getOrNull(1)?.trim().orEmpty()
        val currentBootId = File("/proc/sys/kernel/random/boot_id").readText().trim()
        (markerBootId.isNotEmpty() && markerBootId == currentBootId) to ver
    }.getOrDefault(false to 0)

    fun clearProbe(ctx: Context) {
        val a = api ?: return
        val om = overlayManager(ctx) ?: return
        val identity = Binder.clearCallingIdentity()
        try {
            unregisterByName(a, om, "hfw_probe")
        } finally {
            runCatching { File(iconDir(), "hfw_probe.png").delete() }
            Binder.restoreCallingIdentity(identity)
        }
    }

    /** [checked] is false when the overlay list could not be read on this Android version (then [found] says nothing). */
    class Sweep(val found: Int, val removed: Int, val checked: Boolean, val foundNames: Set<String> = emptySet())

    /**
     * Removal safety net: unregisters every overlay named `hfw_*` that is still registered for one of [targets], including
     * ones the ledger lost track of. Best effort through the OverlayManager API; never throws.
     */
    fun sweepLeftovers(ctx: Context, targets: Collection<String>): Sweep {
        if (legacy) { LegacyIcons.clear(); return Sweep(0, 0, true) } // nothing is registered anywhere; the files go with the module's directory
        val a = api ?: return Sweep(0, 0, false)
        val om = overlayManager(ctx) ?: return Sweep(0, 0, false)
        val identity = Binder.clearCallingIdentity()
        try {
            val list = om.javaClass.getMethod("getOverlayInfosForTarget", String::class.java, UserHandle::class.java)
            val infoClass = Class.forName("android.content.om.OverlayInfo")
            val getId = infoClass.getMethod("getOverlayIdentifier")
            val user = android.os.Process.myUserHandle()
            val found = LinkedHashMap<String, String>() // overlay name -> owning package
            var listingFailures = 0 // a target or entry that could not be read: the listing is then partial
            for (target in targets) {
                val infos = runCatching { list.invoke(om, target, user) as? List<*> }.getOrNull()
                if (infos == null) { listingFailures++; continue }
                for (info in infos) {
                    if (info == null) continue
                    val id = runCatching { getId.invoke(info) }.getOrNull()
                    val name = id?.let { runCatching { it.javaClass.getMethod("getOverlayName").invoke(it) as? String }.getOrNull() }
                    val pkg = id?.let { runCatching { it.javaClass.getMethod("getPackageName").invoke(it) as? String }.getOrNull() }
                    if (name == null || pkg == null) { listingFailures++; continue }
                    if (name.startsWith("hfw_")) found[name] = pkg
                }
            }
            var removed = 0
            for ((name, pkg) in found) {
                val ok = runCatching {
                    val id = a.idCtor.newInstance(pkg, name)
                    val tx = a.txBuilderCtor.newInstance()
                    a.txUnregister.invoke(tx, id)
                    a.commit.invoke(om, a.txBuild.invoke(tx))
                }.isSuccess
                if (ok) removed++
            }
            // A partial listing proves nothing about what is gone, so it must not count as "checked".
            if (listingFailures > 0) HealthLog.event("overlay sweep: $listingFailures query/entry failure(s), listing is incomplete")
            return Sweep(found.size, removed, listingFailures == 0, found.keys.toSet())
        } catch (t: Throwable) {
            HealthLog.event("overlay sweep unavailable: ${root(t)}")
            return Sweep(0, 0, false)
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    private fun unregisterByName(a: Api, om: Any, ovName: String) {
        runCatching {
            val id = a.idCtor.newInstance("android", ovName)
            val tx = a.txBuilderCtor.newInstance()
            a.txUnregister.invoke(tx, id)
            a.commit.invoke(om, a.txBuild.invoke(tx))
        }
    }

    private fun probeRedPng(): ByteArray {
        val bmp = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.RED)
        return ByteArrayOutputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            bmp.recycle()
            out.toByteArray()
        }
    }

    private fun bootCount(ctx: Context): Int =
        runCatching { Settings.Global.getInt(ctx.contentResolver, Settings.Global.BOOT_COUNT, 0) }.getOrDefault(0)

    private fun isSELinuxEnforced(): Boolean =
        runCatching { Class.forName("android.os.SELinux").getMethod("isSELinuxEnforced").invoke(null) as Boolean }.getOrDefault(true)

    private fun isSelinuxSignature(t: Throwable, rootMsg: String): Boolean {
        var cur: Throwable? = t
        while (cur != null) {
            if (cur is android.os.DeadObjectException || cur is SecurityException) return true
            cur = cur.cause.takeIf { it !== cur }
        }
        val lower = rootMsg.lowercase()
        return "deadobject" in lower || "unable to open" in lower || "commit failed" in lower ||
            "securityexception" in lower || "permission denied" in lower || "idmap" in lower
    }

    /** Best-effort diagnostic snippet from recent audit logs; never affects classification if unreadable. */
    private fun readAvcSnippet(): String? = runCatching {
        val proc = ProcessBuilder("logcat", "-d", "-t", "40", "-b", "main,system,kernel", "auditd:I", "*:S")
            .redirectErrorStream(true)
            .start()
        if (!proc.waitFor(300, TimeUnit.MILLISECONDS)) {
            proc.destroyForcibly()
            return@runCatching null
        }
        val lines = proc.inputStream.bufferedReader().readLines()
        lines.lastOrNull { line ->
            "avc:" in line && ("idmap" in line || "fabricated" in line || Identity.STATE_DIR in line)
        }?.substringAfter("avc:")?.trim()?.let { "avc: $it" }?.take(200)
    }.getOrNull()

    private fun root(t: Throwable): String {
        var c: Throwable = t
        while (c.cause != null && c.cause !== c) c = c.cause!!
        return c.toString()
    }
}
