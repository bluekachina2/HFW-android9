package dev.hfw.core

import android.content.Context
import android.os.Binder
import android.os.Build
import android.os.Process
import android.os.UserHandle
import dev.hfw.state.HideScope
import org.json.JSONObject
import dev.hfw.state.Overlay
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Runs after a state update was persisted and published: decides which launcher signals the change needs
 * (see [Notifier] for the matrix) and which icon overlays must be built or removed, then does it off the Binder thread.
 */
internal object Coordinator {
    private val overlays = IconOverlays()

    /**
     * Everything that registers or removes overlays holds this lock. The probe only ever *tries* it: if an icon job is running
     * that job produces the proof itself (see [syncProbeFromRealOverlay]), so the probe never waits behind a long batch.
     */
    private val overlayLock = ReentrantLock()

    private const val PROBE_TIMEOUT_MS = 3000L
    private const val PROBE_ATTEMPTS = 6
    private const val PROBE_RETRY_BASE_MS = 1000L
    private const val PROBE_RETRY_MAX_MS = 8000L

    /** A conclusive probe result exists for this boot (or the retries ran out). */
    private val bootProbeDone = AtomicBoolean(false)
    private val bootProbeScheduled = AtomicBoolean(false)

    /** Supervisor: runs the attempts and their retries, one at a time. The probe itself runs on [probeWorker] so it can be abandoned on a timeout. */
    // Both pools let their threads die when idle: on a hot reload this object is loaded again by a new class loader, and the old
    // generation's pools must not leave a parked thread behind for every reload (the module is never told to shut them down).
    private val probeScheduler = ScheduledThreadPoolExecutor(1) { r -> Thread(r, "hfw-probe").apply { isDaemon = true } }.apply {
        setKeepAliveTime(20, TimeUnit.SECONDS)
        allowCoreThreadTimeOut(true)
        executeExistingDelayedTasksAfterShutdownPolicy = false
    }
    private val probeWorker = Executors.newCachedThreadPool { r -> Thread(r, "hfw-probe-io").apply { isDaemon = true } }

    @Volatile
    var lastProbe: IconOverlays.ProbeReport? = null
        private set

    val overlaysSupported: Boolean get() = overlays.supported || overlays.legacy
    val overlaysBlocked: Boolean get() = overlays.blocked
    val overlayLast: Int get() = overlays.lastResult

    fun moduleStatus(): Triple<Boolean, Int, Int> = overlays.readModuleStatus()

    /**
     * Starts the boot-time probe (once per boot). It runs as early as the hook is loaded, i.e. while the system boots and
     * before BOOT_COMPLETED, and retries with a short back-off while the system services it needs are not up yet.
     * Cheap to call repeatedly: it returns at once when a result exists or an attempt is already scheduled.
     */
    fun ensureBootProbeAsync(ctx: Context) {
        if (overlays.legacy) {
            // Nothing to probe: no overlay, no SELinux. The hook is the whole mechanism, so it is "working" as soon as it runs.
            if (lastProbe == null && !StateStore.wiped) {
                lastProbe = overlays.report(ctx, "ok", "none", "client-side hook")
                bootProbeDone.set(true)
            }
            return
        }
        if (Build.VERSION.SDK_INT < 34 || StateStore.wiped) return
        if (bootProbeDone.get() || lastProbe?.state == "ok") return
        if (!bootProbeScheduled.compareAndSet(false, true)) return
        probeScheduler.execute { bootProbeAttempt(ctx, 0) }
    }

    private fun bootProbeAttempt(ctx: Context, attempt: Int) {
        if (bootProbeDone.get() || lastProbe?.state == "ok") return
        val last = attempt + 1 >= PROBE_ATTEMPTS
        val report = runCatching { probeOnce(ctx) }.onFailure { HealthLog.event("icon probe crashed", it) }.getOrNull()
        // ok and a SELinux block are conclusive at once; any other failure may be a half-started system, so it only counts on the last attempt
        val conclusive = report != null && (report.state == "ok" || report.state == "blocked" || last)
        if (conclusive) {
            lastProbe = report
            bootProbeDone.set(true)
            HealthLog.event("icon probe: ${report!!.state} (${report.cause}, attempt ${attempt + 1}, enforcing=${report.enforcing}, marker=${report.markerPresent})" + if (report.detail.isEmpty()) "" else " - ${report.detail}")
            return
        }
        if (!last) {
            val delay = minOf(PROBE_RETRY_BASE_MS shl attempt, PROBE_RETRY_MAX_MS)
            probeScheduler.schedule({ bootProbeAttempt(ctx, attempt + 1) }, delay, TimeUnit.MILLISECONDS)
        } else {
            // never got to run (services missing / icon jobs kept the lock): leave the state unknown and let a later reconciliation try again
            HealthLog.event("icon probe could not run after $PROBE_ATTEMPTS attempts; will retry later")
            bootProbeScheduled.set(false)
        }
    }

    /** One probe attempt: null when it could not run (system not ready, or an icon job is running). */
    private fun probeOnce(ctx: Context): IconOverlays.ProbeReport? {
        if (!overlayLock.tryLock()) return null
        try {
            val why = overlays.notReadyReason(ctx)
            if (why != null) {
                HealthLog.event("icon probe waiting: $why")
                return null
            }
            val fut = probeWorker.submit<IconOverlays.ProbeReport> { overlays.probe(ctx, 0) }
            return try {
                fut.get(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                fut.cancel(true)
                runCatching { overlays.clearProbe(ctx) }
                overlays.report(ctx, "failed", "other", "Probe timed out")
            } catch (t: ExecutionException) {
                overlays.report(ctx, "failed", "other", (t.cause ?: t).let { it.message ?: it.toString() })
            }
        } finally {
            overlayLock.unlock()
        }
    }

    /** A real overlay attempt is the best proof there is: it updates the probe result without any extra work. */
    private fun syncProbeFromRealOverlay(ctx: Context) {
        if (overlays.lastResult == 1 && lastProbe?.state != "ok") {
            lastProbe = overlays.report(ctx, "ok", "none", "")
            bootProbeDone.set(true)
        } else if (overlays.blocked && lastProbe?.state != "blocked") {
            val r = overlays.report(ctx, "blocked", "selinux", "Icon overlay blocked")
            // permissive SELinux does not block anything: whatever failed, it was not the module
            lastProbe = if (r.enforcing) r else r.copy(cause = "other")
            bootProbeDone.set(true)
        }
    }

    fun afterUpdate(u: StateStore.Update, impl: Any?, requester: UserHandle?) {
        if (impl == null) {
            // No LauncherAppsImpl captured yet: names and hiding already apply to every query; only the live signal is missing.
            HealthLog.event("update applied (rev ${u.after.rev}) but no LauncherAppsImpl instance to notify yet")
        }
        val be = Runtime.be()
        val ctx = Runtime.contextOf(impl)
        val user = requester ?: Process.myUserHandle()
        val handles = if (impl != null) Notifier.userHandles(impl, user) else listOf(user)
        val byId = LinkedHashMap<Int, UserHandle>()
        for (h in handles) byId[userIdOf(h, be)] = h
        val requesterId = userIdOf(user, be)
        val d = u.diff
        val before = u.before
        val after = u.after

        val moduleVerdicts = HashMap<Pair<Int, String>, Boolean>()
        fun isModule(id: Int, pkg: String, profile: UserHandle) =
            moduleVerdicts.getOrPut(id to pkg) { ModuleCache.isXposedModule(pkg, null, ctx, profile, be) }

        val hideSupported = android.os.Build.VERSION.SDK_INT >= 30
        val hideShow = LinkedHashMap<Int, MutableList<String>>()
        val transitioned = HashSet<Pair<Int, String>>()
        val widgetRefresh = LinkedHashSet<Pair<Int, String>>()
        if (hideSupported) {
            // 1) hide / show transitions (explicit changes, plus every detected module when auto-hide flipped)
            val candidates = LinkedHashSet<Pair<Int, String>>(d.hide)
            if (d.autoChanged) {
                for (pkg in ModuleCache.getDetectedModulePackages()) for (id in byId.keys) candidates.add(id to pkg)
            }
            if (before.hideWidgets != after.hideWidgets) {
                for ((uid, pkgs) in after.hide) for (pkg in pkgs.keys) candidates.add(uid to pkg)
            }
            for ((id, pkg) in candidates) {
                val profile = byId[id] ?: continue
                val mod = isModule(id, pkg, profile)
                if (before.shouldHideScope(pkg, id, mod, HideScope.LAUNCHER) != after.shouldHideScope(pkg, id, mod, HideScope.LAUNCHER)) {
                    hideShow.getOrPut(id) { ArrayList() }.add(pkg)
                    transitioned.add(id to pkg)
                } else if (before.shouldHideScope(pkg, id, mod, HideScope.WIDGETS) != after.shouldHideScope(pkg, id, mod, HideScope.WIDGETS)) {
                    widgetRefresh.add(id to pkg)
                }
            }

            // 2) explicit refresh requests re-announce the current state of the named packages
            for (pkg in u.refresh) for ((id, profile) in byId) {
                if (id != requesterId && !Notifier.installedIn(ctx, pkg, id)) continue
                if (after.shouldHideScope(pkg, id, isModule(id, pkg, profile), HideScope.LAUNCHER)) {
                    hideShow.getOrPut(id) { ArrayList() }.add(pkg)
                    transitioned.add(id to pkg)
                }
            }
        }

        // 3) icon work first: the overlay must exist before launchers are told
        val iconWork = LinkedHashSet<String>()
        for (pkg in d.icons) if ((after.apps[pkg]?.iconRev ?: 0L) > 0L) iconWork.add(pkg)
        if (u.force) for (pkg in u.refresh) if ((after.apps[pkg]?.iconRev ?: 0L) > 0L) iconWork.add(pkg)
        val removals = u.overlayRemove

        val userIconWork = LinkedHashSet<Pair<Int, String>>()
        for ((uid, pkg) in d.iconUsers) if ((after.icons[uid]?.get(pkg)?.iconRev ?: 0L) > 0L) userIconWork.add(uid to pkg)
        if (u.force) for (pkg in u.refresh) for ((uid, m) in after.icons) if ((m[pkg]?.iconRev ?: 0L) > 0L) userIconWork.add(uid to pkg)
        val userRemovals = u.overlayRemoveUsers

        // 4) name signals for visible packages that need no overlay work (hide/show transitions win)
        val nameCandidates = LinkedHashSet<String>()
        nameCandidates.addAll(d.names)
        nameCandidates.addAll(d.icons)
        nameCandidates.addAll(u.refresh)
        val nameSignals = LinkedHashMap<Int, MutableList<String>>()
        for (pkg in nameCandidates) {
            if (pkg in iconWork || pkg in removals) continue
            for ((id, profile) in byId) {
                if ((id to pkg) in transitioned || (id to pkg) in userIconWork || (id to pkg) in userRemovals) continue
                if (id != requesterId && !Notifier.installedIn(ctx, pkg, id)) continue
                if (hideSupported && after.shouldHideScope(pkg, id, isModule(id, pkg, profile), HideScope.LAUNCHER)) continue
                if (after.apps[pkg] == null && after.labelOf(pkg, id) == null && pkg !in u.refresh) continue
                nameSignals.getOrPut(id) { ArrayList() }.add(pkg)
            }
        }
        for ((id, pkg) in d.nameUsers) {
            if (pkg in iconWork || pkg in removals || (id to pkg) in transitioned || (id to pkg) in userIconWork || (id to pkg) in userRemovals) continue
            val profile = byId[id] ?: continue
            if (id != requesterId && !Notifier.installedIn(ctx, pkg, id)) continue
            if (hideSupported && after.shouldHide(pkg, id, isModule(id, pkg, profile))) continue
            val list = nameSignals.getOrPut(id) { ArrayList() }
            if (pkg !in list) list.add(pkg)
        }
        // Re-announce packages whose WIDGETS scope flipped without a LAUNCHER transition so launchers drop cached widgets.
        // Defer packages with pending overlay work until after runOverlayJob finishes.
        val deferredWidgetSignals = LinkedHashSet<Pair<Int, String>>()
        for ((id, pkg) in widgetRefresh) {
            if ((id to pkg) in transitioned) continue
            val profile = byId[id] ?: continue
            if (id != requesterId && !Notifier.installedIn(ctx, pkg, id)) continue
            if (after.shouldHideScope(pkg, id, isModule(id, pkg, profile), HideScope.LAUNCHER)) {
                hideShow.getOrPut(id) { ArrayList() }.add(pkg)
                transitioned.add(id to pkg)
            } else if (pkg in iconWork || pkg in removals || (id to pkg) in userIconWork || (id to pkg) in userRemovals) {
                deferredWidgetSignals.add(id to pkg)
            } else {
                val list = nameSignals.getOrPut(id) { ArrayList() }
                if (pkg !in list) list.add(pkg)
            }
        }

        if (impl != null) {
            for ((id, pkgs) in hideShow) byId[id]?.let { Notifier.hideShow(impl, it, pkgs) }
            for ((id, pkgs) in nameSignals) byId[id]?.let { Notifier.changed(impl, it, pkgs) }
        }
        if (iconWork.isNotEmpty() || removals.isNotEmpty() || userIconWork.isNotEmpty() || userRemovals.isNotEmpty()) {
            Work.execute {
                runOverlayJob(impl, user, byId, requesterId, iconWork.toList(), removals, userIconWork.toList(), userRemovals, u.force, transitioned, deferredWidgetSignals)
            }
        }
    }

    /**
     * "Remove module": undoes everything this module did and deletes its data. Runs on the caller's Binder thread and
     * answers when it is done, so the manager can tell the user exactly what happened.
     *  1. publishes the neutral state through the normal update path (overlays of known icons are unregistered, launchers are told),
     *  2. waits until that queued work has run,
     *  3. unregisters any `hfw_*` overlay that is still registered,
     *  4. deletes the module's files and blocks further writes (the hook stays loaded and inert until the next boot).
     */
    fun wipeAll(impl: Any?, requester: UserHandle?): JSONObject {
        val u = StateStore.neutralize() ?: return JSONObject().put("ok", false).put("error", "state")
        HealthLog.event("removal: neutral state published (rev ${u.after.rev})")
        afterUpdate(u, impl, requester)

        // Work is one ordered queue: when this marker runs, the overlay job and the launcher signals queued above are done.
        val marker = CountDownLatch(1)
        Work.execute { marker.countDown() }
        val settled = try { marker.await(20, TimeUnit.SECONDS) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); false }

        var sweepFound = 0
        var sweepRemoved = 0
        var checked = false
        var stillRegisteredPlanned = 0
        val ctx = Runtime.contextOf(impl)
        if (ctx != null) {
            overlayLock.withLock {
                val targets = LinkedHashSet<String>()
                targets.addAll(u.before.apps.keys)
                for (m in u.before.icons.values) targets.addAll(m.keys)
                // as the system, not as the manager: package visibility filtering must not hide anything from the sweep
                val token = Binder.clearCallingIdentity()
                try {
                    runCatching { ctx.packageManager.getInstalledApplications(0).forEach { targets.add(it.packageName) } }
                } finally {
                    Binder.restoreCallingIdentity(token)
                }
                val s = overlays.sweepLeftovers(ctx, targets)
                sweepFound = s.found
                sweepRemoved = s.removed
                checked = s.checked
                // planned removals the queued job did not manage (it logs and swallows errors): the sweep found them still registered
                val planned = u.overlayRemove.map { overlays.overlayName(it) } + u.overlayRemoveUsers.map { (uid, pkg) -> overlays.overlayName(pkg, uid) }
                stillRegisteredPlanned = planned.count { it in s.foundNames }
            }
        }
        val overlaysLeft = sweepFound - sweepRemoved
        // Confirmed removals: what the ledger planned minus what was still there afterwards, plus what the sweep removed itself.
        // When the overlay list could not be read nothing can be confirmed, so the planned number is reported and the UI says it is unverified.
        val planned = u.overlayRemove.size + u.overlayRemoveUsers.size
        val overlaysRemoved = if (checked) planned - stillRegisteredPlanned + sweepRemoved else planned + sweepRemoved
        val (deleted, filesLeft) = StateStore.wipeFiles()
        HealthLog.event("removal: $overlaysRemoved overlays removed ($overlaysLeft left, listed=$checked), $deleted files deleted ($filesLeft left)")
        return JSONObject()
            .put("ok", settled && overlaysLeft == 0 && filesLeft == 0)
            .put("settled", settled)
            .put("overlays", JSONObject().put("removed", overlaysRemoved).put("left", overlaysLeft).put("checked", checked))
            .put("files", JSONObject().put("deleted", deleted).put("left", filesLeft))
    }

    fun removeOverlays(pkgs: Set<String>, userId: Int? = null) {
        if (pkgs.isEmpty()) return
        Work.execute {
            val ctx = Runtime.contextOf(Runtime.impl()) ?: return@execute
            for (pkg in pkgs) {
                overlays.remove(ctx, pkg, userId)
                StateStore.recordOverlay(pkg, 0L, Overlay.NONE, userId)
            }
        }
    }

    /** Re-applies an active icon overlay after a package install or update. */
    fun reapplyOverlay(pkg: String, userId: Int) {
        Work.execute {
            val impl = Runtime.impl()
            val ctx = Runtime.contextOf(impl) ?: return@execute
            val be = Runtime.be()
            val snap = StateStore.snapshot
            val userRule = snap.icons[userId]?.get(pkg)
            val globalRule = snap.apps[pkg]
            if ((userRule?.iconRev ?: 0L) <= 0L && (globalRule?.iconRev ?: 0L) <= 0L) return@execute

            val handles = if (impl != null) Notifier.userHandles(impl, null) else emptyList()
            val byId = LinkedHashMap<Int, UserHandle>()
            for (h in handles) byId[userIdOf(h, be)] = h
            val profile = byId[userId] ?: (runCatching { be.callStaticMethod(UserHandle::class.java, "of", userId) as? UserHandle }.getOrNull()) ?: return@execute

            overlayLock.withLock {
                overlays.beginRound()
                if ((userRule?.iconRev ?: 0L) > 0L) {
                    val out = overlays.apply(ctx, pkg, listOf(profile), userId)
                    val ok = out.status == Overlay.OK
                    StateStore.recordOverlay(pkg, if (ok) out.rev else userRule!!.overlayRev, out.status, userId)
                    if (ok && impl != null && !StateStore.snapshot.shouldHideScope(pkg, userId, ModuleCache.isXposedModule(pkg, null, ctx, profile, be), HideScope.LAUNCHER)) {
                        Notifier.changed(impl, profile, listOf(pkg))
                    }
                } else if ((globalRule?.iconRev ?: 0L) > 0L) {
                    val targets = byId.filter { (id, _) -> Notifier.installedIn(ctx, pkg, id) }.values.toList().ifEmpty { listOf(profile) }
                    val out = overlays.apply(ctx, pkg, targets)
                    val ok = out.status == Overlay.OK
                    StateStore.recordOverlay(pkg, if (ok) out.rev else globalRule!!.overlayRev, out.status)
                    if (ok && impl != null) {
                        val latest = StateStore.snapshot
                        for ((id, prof) in byId) {
                            if (!Notifier.installedIn(ctx, pkg, id)) continue
                            if (latest.shouldHideScope(pkg, id, ModuleCache.isXposedModule(pkg, null, ctx, prof, be), HideScope.LAUNCHER)) continue
                            Notifier.changed(impl, prof, listOf(pkg))
                        }
                    }
                }
                syncProbeFromRealOverlay(ctx)
            }
        }
    }

    private fun runOverlayJob(
        impl: Any?,
        user: UserHandle,
        byId: Map<Int, UserHandle>,
        requesterId: Int,
        apply: List<String>,
        removals: Set<String>,
        userApply: List<Pair<Int, String>>,
        userRemovals: Set<Pair<Int, String>>,
        force: Boolean,
        transitioned: Set<Pair<Int, String>>,
        deferredWidgetSignals: Set<Pair<Int, String>> = emptySet(),
    ) {
        val ctx = Runtime.contextOf(impl) ?: run {
            HealthLog.event("overlay job skipped: no system context")
            return
        }
        val be = Runtime.be()
        val announce = LinkedHashSet<String>()
        val announceUsers = LinkedHashSet<Pair<Int, String>>()
        overlayLock.withLock {
            overlays.beginRound()
            for (pkg in removals) {
                overlays.remove(ctx, pkg)
                StateStore.recordOverlay(pkg, 0L, Overlay.NONE)
                announce.add(pkg)
            }
            for ((uid, pkg) in userRemovals) {
                overlays.remove(ctx, pkg, uid)
                StateStore.recordOverlay(pkg, 0L, Overlay.NONE, uid)
                announceUsers.add(uid to pkg)
            }
            for (pkg in apply) {
                val rule = StateStore.snapshot.apps[pkg] ?: continue
                if (rule.iconRev == 0L) continue
                // every profile that has the app (personal, work, clones); the requester's own user is the fallback
                val targets = byId.filter { (id, _) -> Notifier.installedIn(ctx, pkg, id) }.values.toList().ifEmpty { listOf(user) }
                if (!force && rule.overlayRev == rule.iconRev && rule.overlayStatus == Overlay.OK && targets.all { overlays.isEnabled(ctx, pkg, it) }) continue
                val out = overlays.apply(ctx, pkg, targets)
                val ok = out.status == Overlay.OK
                StateStore.recordOverlay(pkg, if (ok) out.rev else rule.overlayRev, out.status)
                if (ok) announce.add(pkg)
            }
            for ((uid, pkg) in userApply) {
                val rule = StateStore.snapshot.icons[uid]?.get(pkg) ?: continue
                if (rule.iconRev == 0L) continue
                val targetHandle = byId[uid] ?: if (uid == requesterId) user else continue
                if (!force && rule.overlayRev == rule.iconRev && rule.overlayStatus == Overlay.OK && overlays.isEnabled(ctx, pkg, targetHandle, uid)) continue
                val out = overlays.apply(ctx, pkg, listOf(targetHandle), uid)
                val ok = out.status == Overlay.OK
                StateStore.recordOverlay(pkg, if (ok) out.rev else rule.overlayRev, out.status, uid)
                if (ok) announceUsers.add(uid to pkg)
            }
            syncProbeFromRealOverlay(ctx)
        }
        if (impl == null || (announce.isEmpty() && announceUsers.isEmpty() && deferredWidgetSignals.isEmpty())) return
        val snap = StateStore.snapshot
        val perUser = LinkedHashMap<Int, MutableList<String>>()
        for (pkg in announce) for ((id, profile) in byId) {
            if ((id to pkg) in transitioned) continue
            if (id != requesterId && !Notifier.installedIn(ctx, pkg, id)) continue
            if (snap.shouldHideScope(pkg, id, ModuleCache.isXposedModule(pkg, null, ctx, profile, be), HideScope.LAUNCHER)) continue
            perUser.getOrPut(id) { ArrayList() }.add(pkg)
        }
        for ((id, pkg) in announceUsers) {
            if ((id to pkg) in transitioned) continue
            val profile = byId[id] ?: continue
            if (id != requesterId && !Notifier.installedIn(ctx, pkg, id)) continue
            if (snap.shouldHideScope(pkg, id, ModuleCache.isXposedModule(pkg, null, ctx, profile, be), HideScope.LAUNCHER)) continue
            val list = perUser.getOrPut(id) { ArrayList() }
            if (pkg !in list) list.add(pkg)
        }
        for ((id, pkg) in deferredWidgetSignals) {
            if ((id to pkg) in transitioned) continue
            val profile = byId[id] ?: continue
            if (id != requesterId && !Notifier.installedIn(ctx, pkg, id)) continue
            if (snap.shouldHideScope(pkg, id, ModuleCache.isXposedModule(pkg, null, ctx, profile, be), HideScope.LAUNCHER)) continue
            val list = perUser.getOrPut(id) { ArrayList() }
            if (pkg !in list) list.add(pkg)
        }
        for ((id, pkgs) in perUser) byId[id]?.let { Notifier.changed(impl, it, pkgs) }
    }
}
