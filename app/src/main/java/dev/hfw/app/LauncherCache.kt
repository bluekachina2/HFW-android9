package dev.hfw.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
    // pkill -f matches the full command line, including the shell that runs this script: the package name must never appear
    // in it as a whole word ([l]auncher, and the db path is built from $P), or the shell kills itself (exit 143).
    private const val KILL = "pkill -f 'com.sec.android.app.[l]auncher'"
    // an app process has a shorter PATH than adb shell: add the places sqlite3 / pkill usually live (Magisk, busybox, xbin)
    private const val PATHS = "export PATH=\$PATH:/sbin:/system/bin:/system/xbin:/vendor/bin:/data/adb/magisk:/data/adb/ksu/bin:/data/adb/ap/bin"
    private const val SCRIPT = "$PATHS; P=com.sec.android.app; $KILL; sqlite3 /data/data/\${P}.launcher/databases/launcher.db \"delete from icons;\"; rc=\$?; $KILL; exit \$rc"

    /** Time for system_server to finish building the new icon before the launcher restarts and re-reads it. */
    private const val SETTLE_MS = 2500L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pending: Job? = null

    private val _lastResult = MutableStateFlow("")
    /** What the last wipe did, e.g. "ok" or "exit 127: sqlite3: not found". Empty until a wipe ran. */
    val lastResult: StateFlow<String> get() = _lastResult

    /** Wipes after [SETTLE_MS]; several icon changes in a row restart the wait and cause a single wipe. */
    @Synchronized
    fun wipeSoon() {
        pending?.cancel()
        pending = scope.launch {
            delay(SETTLE_MS)
            wipeNow()
        }
    }

    /** True when `su` ran the commands and exited with 0; [lastResult] says what happened. */
    suspend fun wipeNow(): Boolean = withContext(Dispatchers.IO) {
        try {
            val p = ProcessBuilder("su", "-c", SCRIPT).redirectErrorStream(true).start()
            val out = p.inputStream.readBytes().toString(Charsets.UTF_8).trim().take(160)
            val code = p.waitFor()
            _lastResult.value = if (code == 0) "ok" else "exit $code" + if (out.isEmpty()) "" else ": $out"
            code == 0
        } catch (t: Throwable) {
            _lastResult.value = "su could not start: ${t.javaClass.simpleName}: ${t.message}".take(160)
            false
        }
    }
}
