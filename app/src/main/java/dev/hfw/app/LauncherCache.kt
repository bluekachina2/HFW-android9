package dev.hfw.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One UI keeps its own icon cache (the `icons` table of launcher.db) and keeps showing the old picture after a custom icon
 * changes. Emptying the table is safe: the launcher rebuilds it, the home screen may just redraw slowly once.
 *
 * Runs in the app process through `su` (Magisk shows its normal grant prompt for HFW the first time). Without root nothing
 * happens. The same commands live in scripts/wipe-launcher-icons.sh for running by hand.
 */
object LauncherCache {
    private const val PKG = "com.sec.android.app.launcher"
    private const val DB = "/data/data/$PKG/databases/launcher.db"
    // [l] keeps the pattern from matching the shell that runs this very script (pkill -f would kill it before it got to sqlite3)
    private const val KILL = "pkill -f 'com.sec.android.app.[l]auncher'"
    private const val SCRIPT = "$KILL; sqlite3 $DB \"delete from icons;\"; rc=\$?; $KILL; exit \$rc"

    /** Time for system_server to finish building the new icon before the launcher restarts and re-reads it. */
    private const val SETTLE_MS = 2500L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pending: Job? = null

    /** Wipes after [SETTLE_MS]; several icon changes in a row restart the wait and cause a single wipe. */
    @Synchronized
    fun wipeSoon() {
        pending?.cancel()
        pending = scope.launch {
            delay(SETTLE_MS)
            wipeNow()
        }
    }

    /** True when `su` ran the commands and exited with 0. */
    suspend fun wipeNow(): Boolean = withContext(Dispatchers.IO) {
        try {
            val p = ProcessBuilder("su", "-c", SCRIPT).redirectErrorStream(true).start()
            p.inputStream.readBytes()
            p.waitFor() == 0
        } catch (_: Throwable) {
            false
        }
    }
}
