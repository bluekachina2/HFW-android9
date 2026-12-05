package dev.hfw.core

import java.util.concurrent.atomic.AtomicBoolean

/**
 * One UI keeps its own icon cache (the `icons` table of launcher.db) and keeps showing the old picture after a custom icon
 * changes. Emptying the table is safe: the launcher rebuilds it, the home screen may just redraw slowly once.
 *
 * Needs root (`su`). Best effort and silent: without root nothing happens and the icon shows up after the launcher refreshes
 * by itself. The same commands live in scripts/wipe-launcher-icons.sh for running by hand from `adb shell`.
 */
internal object LauncherIconCache {
    private const val PKG = "com.sec.android.app.launcher"
    private const val DB = "/data/data/$PKG/databases/launcher.db"

    private const val SCRIPT = "pkill -f $PKG; sqlite3 $DB \"delete from icons;\"; pkill -f $PKG"

    private val running = AtomicBoolean(false)

    fun wipeAsync() {
        if (!running.compareAndSet(false, true)) return
        Thread({
            try {
                Thread.sleep(1500) // let the new icon reach the package manager before the launcher restarts and re-reads it
                val p = ProcessBuilder("su", "-c", SCRIPT).redirectErrorStream(true).start()
                p.inputStream.readBytes()
                p.waitFor()
            } catch (_: Throwable) {
                // no root: nothing to do
            } finally {
                running.set(false)
            }
        }, "hfw-launcher-cache").start()
    }
}
