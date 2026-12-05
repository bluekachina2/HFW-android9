package dev.hfw.core

import dev.hfw.Identity
import dev.hfw.data.DurableFiles
import dev.hfw.state.Canonical
import dev.hfw.state.AppRule
import dev.hfw.state.Diff
import dev.hfw.state.Limits
import dev.hfw.state.Op
import dev.hfw.state.Overlay
import dev.hfw.state.Reducer
import dev.hfw.state.StateCodec
import dev.hfw.state.StateData
import dev.hfw.state.neutralState
import java.io.File

/**
 * system_server's one store: hide choices, names, icon revisions and the overlay ledger in a single `state` file.
 * One writer (this object's lock), lock-free readers (the volatile immutable [snapshot]). Every change is written
 * durably first and published second, so memory, disk and the manager never diverge.
 */
internal object StateStore {
    class Update(
        val before: StateData,
        val after: StateData,
        val diff: Diff,
        val refresh: Set<String>,
        val force: Boolean,
        val overlayRemove: Set<String>,
        val overlayRemoveUsers: Set<Pair<Int, String>> = emptySet(),
    )

    @Volatile
    internal var dir: String = Identity.STATE_DIR

    @Volatile
    var snapshot: StateData = StateData()
        private set

    @Volatile
    var loadedFrom: String = "none"
        private set

    @Volatile
    private var loaded = false

    /**
     * Set once the module was removed from the manager: the files are gone and nothing may write them again until the
     * next boot (the hook keeps running in memory with the neutral state until then).
     */
    @Volatile
    var wiped: Boolean = false
        private set

    private val writeLock = Any()

    private fun stateFile() = File(dir, "state")
    private fun backupFile() = File(dir, "state.bak")

    /** Synchronous: called while the hooks are installed, so no hook ever runs against an empty default. */
    fun load(): StateData = synchronized(writeLock) {
        if (wiped) return snapshot // a reload must not bring the defaults (hiding on) back after a removal
        val now = System.currentTimeMillis()
        var data: StateData? = null
        var from = "default"
        var corrupt = false
        for ((file, name) in listOf(stateFile() to "state", backupFile() to "state.bak")) {
            val d = readFile(file)
            if (d == null) {
                if (file.isFile) corrupt = true
                continue
            }
            data = d
            from = name
            break
        }
        if (corrupt) {
            if (data == null) {
                // Nothing readable left: keep the broken files for inspection instead of overwriting them with defaults.
                val kept = keepBroken(stateFile(), "state.corrupt") and keepBroken(backupFile(), "state.bak.corrupt")
                HealthLog.event(
                    "state and state.bak are unreadable: starting from defaults" +
                        if (kept) " (broken files kept as *.corrupt)" else " (could not keep all broken files, the next write replaces them)",
                )
            } else {
                HealthLog.event("state file unreadable, recovered from $from")
            }
        }
        val base = data ?: StateData()
        val apps = LinkedHashMap(base.apps)
        Reducer.pruneTombstones(apps, now)
        val icons = LinkedHashMap<Int, Map<String, AppRule>>()
        for ((u, m) in base.icons) {
            val copy = LinkedHashMap(m)
            Reducer.pruneTombstones(copy, now)
            if (copy.isNotEmpty()) icons[u] = copy
        }
        snapshot = base.copy(apps = apps, icons = icons)
        loadedFrom = from
        loaded = true
        snapshot
    }

    /** Moves an unreadable file aside (copy + delete when a rename is not possible). False when it is still in place or lost. */
    private fun keepBroken(file: File, newName: String): Boolean {
        if (!file.exists()) return true
        val target = File(dir, newName)
        if (runCatching { file.renameTo(target) }.getOrDefault(false)) return true
        return runCatching { file.copyTo(target, overwrite = true); file.delete() }.getOrDefault(false)
    }

    private fun readFile(file: File): StateData? = try {
        if (!file.isFile || file.length() > Limits.MAX_STATE_FILE_BYTES) null
        else StateCodec.decodeText(file.readText(), strict = false)
    } catch (_: Throwable) {
        null
    }

    fun ensureLoaded() {
        if (!loaded) load()
    }

    /**
     * Applies [ops]. Returns null when the request is invalid or could not be persisted; the published snapshot is
     * then unchanged and the manager reports failure instead of believing the update was applied.
     */
    fun update(ops: List<Op>): Update? = synchronized(writeLock) {
        ensureLoaded()
        val before = snapshot
        val reduced = try {
            Reducer.reduce(before, ops, System.currentTimeMillis())
        } catch (_: IllegalArgumentException) {
            return null
        }
        val changed = !Reducer.sameContent(before, reduced.data)
        val after = if (changed) reduced.data.copy(rev = before.rev + 1) else before
        if (changed && !persist(after)) return null
        snapshot = after
        Update(before, after, Diff.between(before, after), reduced.refresh, reduced.forceRefresh, reduced.overlayRemove, reduced.overlayRemoveUsers)
    }

    /** Records the outcome of an overlay build/removal. Writes only when something actually changed. */
    fun recordOverlay(pkg: String, rev: Long, status: Int, userId: Int? = null): Boolean = synchronized(writeLock) {
        ensureLoaded()
        val before = snapshot
        val after = if (userId != null) {
            val oldMap = before.icons[userId].orEmpty()
            val old = oldMap[pkg] ?: return true
            val updated = old.copy(overlayRev = rev, overlayStatus = status)
            if (updated == old) return true
            val nextUser = LinkedHashMap(oldMap)
            if (updated == AppRule()) nextUser.remove(pkg) else nextUser[pkg] = updated
            val nextIcons = LinkedHashMap(before.icons)
            if (nextUser.isEmpty()) nextIcons.remove(userId) else nextIcons[userId] = nextUser
            before.copy(rev = before.rev + 1, icons = nextIcons)
        } else {
            val old = before.apps[pkg] ?: return true // forgotten in the meantime
            val updated = old.copy(overlayRev = rev, overlayStatus = status)
            if (updated == old) return true
            val apps = LinkedHashMap(before.apps)
            if (updated == AppRule()) apps.remove(pkg) else apps[pkg] = updated
            before.copy(rev = before.rev + 1, apps = apps)
        }
        if (!persist(after)) return false
        snapshot = after
        // the launcher may only rebuild its icon cache once the new payload is visible in the snapshot
        if (status == Overlay.OK && LegacyIcons.active) LauncherIconCache.wipeAsync()
        true
    }

    /** Drops everything known about [pkg] (uninstall). User-scoped only when the package still exists for other users. */
    fun forget(pkg: String, userId: Int?): Update? {
        val ops = if (userId == null) listOf(Op.Forget(pkg)) else listOf(Op.Hide(userId, pkg, null), Op.Name(pkg, null, userId), Op.Icon(pkg, 0L, userId))
        return update(ops)
    }

    /** Removal, step 1: publish the neutral state through the normal update path (overlays are unregistered, launchers are told). */
    fun neutralize(): Update? = update(listOf(Op.Replace(neutralState())))

    /**
     * Removal, last step: deletes everything this module keeps in its directory except the SELinux module's own markers,
     * and stops all further writes. Returns (deleted, left).
     */
    fun wipeFiles(): Pair<Int, Int> = synchronized(writeLock) {
        wiped = true
        var deleted = 0
        var left = 0
        fun del(f: File) { if (f.delete()) deleted++ else if (f.exists()) left++ }
        val keep = setOf("sepolicy_ready", "sepolicy_installed")
        File(dir).listFiles()?.forEach { f ->
            if (f.name in keep) return@forEach
            if (f.isDirectory) f.listFiles()?.forEach { del(it) }
            del(f)
        }
        deleted to left
    }

    private fun persist(data: StateData): Boolean = if (wiped) true else try {
        val d = File(dir)
        d.mkdirs()
        d.setExecutable(true, false)
        val bytes = StateCodec.encodeText(data).toByteArray(Charsets.UTF_8)
        if (bytes.size > Limits.MAX_STATE_FILE_BYTES) false
        else {
            val f = stateFile()
            if (f.isFile) runCatching { f.copyTo(backupFile(), overwrite = true) }
            DurableFiles.writeAtomically(f.path, bytes)
            true
        }
    } catch (_: Throwable) {
        false
    }

    fun hash(): String = Canonical.hash(snapshot)

    /** Removes leftover icon PNGs that no active rule references anymore. */
    fun pruneOrphanedIcons() {
        val iconsDir = File(dir, "icons")
        val files = iconsDir.listFiles() ?: return
        val snap = snapshot
        for (f in files) {
            if (!f.isFile || !f.name.endsWith(".png")) continue
            val base = f.name.removeSuffix(".png")
            val sep = base.indexOf('_')
            val userPrefix = if (sep > 0) base.substring(0, sep).toIntOrNull() else null
            val active = if (userPrefix != null) {
                (snap.icons[userPrefix]?.get(base.substring(sep + 1))?.iconRev ?: 0L) > 0L
            } else {
                (snap.apps[base]?.iconRev ?: 0L) > 0L
            }
            if (!active) runCatching { f.delete() }
        }
    }
}
