package dev.hfw.app

import dev.hfw.data.IconProbeInfo
import dev.hfw.data.RemoveFailure
import dev.hfw.data.RemoveState
import dev.hfw.state.AppRule
import dev.hfw.state.Limits
import dev.hfw.state.Op
import dev.hfw.state.Request
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID

/**
 * Keeps system_server's replica equal to the [RuleStore]: replays the offline queue, then compares hashes and repairs
 * a difference (adopt on a never-synced empty store, otherwise a full Replace). A rejected edit is reverted locally.
 */
class Syncer(private val store: RuleStore, private val client: HookClient) {
    enum class Link { UNKNOWN, ONLINE, OFFLINE, REJECTED }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    private val _link = MutableStateFlow(Link.UNKNOWN)
    val link: StateFlow<Link> get() = _link

    private val _ping = MutableStateFlow<HookClient.Ping?>(null)
    val ping: StateFlow<HookClient.Ping?> get() = _ping

    /** The hook's ledger (overlay status per package), refreshed by [refreshOverlays]. */
    private val _hookApps = MutableStateFlow<Map<String, AppRule>>(emptyMap())
    val hookApps: StateFlow<Map<String, AppRule>> get() = _hookApps

    private val _hookUserApps = MutableStateFlow<Map<Int, Map<String, AppRule>>>(emptyMap())
    val hookUserApps: StateFlow<Map<Int, Map<String, AppRule>>> get() = _hookUserApps

    private val _overlayBlocked = MutableStateFlow(false)
    val overlayBlocked: StateFlow<Boolean> get() = _overlayBlocked
    private val _overlayLast = MutableStateFlow(0)
    /** 0 = no overlay attempt yet, 1 = the last attempt worked (module present), 2 = blocked by SELinux. */
    val overlayLast: StateFlow<Int> get() = _overlayLast
    private val _iconProbe = MutableStateFlow<IconProbeInfo?>(null)
    val iconProbe: StateFlow<IconProbeInfo?> get() = _iconProbe
    private val _sepolicyVersion = MutableStateFlow(0)
    val sepolicyVersion: StateFlow<Int> get() = _sepolicyVersion
    private val _sepolicyPendingVersion = MutableStateFlow(0)
    val sepolicyPendingVersion: StateFlow<Int> get() = _sepolicyPendingVersion
    private val _reload = MutableStateFlow("")
    /** Hook hot-reload state ("idle", "reloading", "ok", "failed", or "" if omitted by an older hook). */
    val reload: StateFlow<String> get() = _reload
    private val _hookApi = MutableStateFlow(0)
    /** LibXposed API version reported by the running hook (101 or 102+). */
    val hookApi: StateFlow<Int> get() = _hookApi

    /** True once an edit was refused by the hook and rolled back (the UI tells the user once). */
    private val _reverted = MutableStateFlow(0)
    val reverted: StateFlow<Int> get() = _reverted

    fun syncAsync() { scope.launch { sync() } }

    suspend fun sync() = mutex.withLock {
        val first = client.ping()
        if (first == null) { _link.value = Link.OFFLINE; return@withLock }
        _ping.value = first
        _link.value = Link.ONLINE

        // 1. replay the queue
        var iconsChanged = false
        while (true) {
            val batch = store.batch(Limits.MAX_OPS, 80_000)
            if (batch.isEmpty()) break
            when (client.update(Request(UUID.randomUUID().toString(), batch))) {
                is HookClient.UpdateResult.Ok -> {
                    store.ack(batch)
                    if (batch.any { it is Op.Icon }) iconsChanged = true
                }
                HookClient.UpdateResult.Unreachable -> { _link.value = Link.OFFLINE; return@withLock }
                HookClient.UpdateResult.Rejected -> {
                    val remote = client.stateGet()
                    if (remote == null) { _link.value = Link.REJECTED; return@withLock } // not authorized: keep the edits
                    store.adopt(remote) // refused edit: the hook's state wins, the local change is reverted
                    _reverted.value++
                    break
                }
            }
        }

        if (iconsChanged) LauncherCache.wipeSoon() // the launcher's own icon cache would keep showing the old picture

        // 2. reconcile
        val now = client.ping() ?: run { _link.value = Link.OFFLINE; return@withLock }
        _ping.value = now
        if (store.hash() != now.hash) {
            if (!store.everSynced && store.isPristine()) {
                client.stateGet()?.let { store.adopt(it) }
            } else {
                when (client.update(Request(UUID.randomUUID().toString(), listOf(store.fullReplace())))) {
                    is HookClient.UpdateResult.Ok -> Unit
                    HookClient.UpdateResult.Unreachable -> { _link.value = Link.OFFLINE; return@withLock }
                    HookClient.UpdateResult.Rejected -> { _link.value = Link.REJECTED; return@withLock }
                }
            }
        }
        val fin = client.ping()
        if (fin != null && fin.hash == store.hash() && store.pendingCount == 0) store.markSynced()
        refreshOverlaysLocked()
    }

    /**
     * "Remove module": the hook undoes everything and deletes its data, then the app's own copy is cleared to the same
     * neutral state. Holds the sync lock so no queued edit can be pushed back in between.
     */
    suspend fun removeModule(): RemoveState = mutex.withLock {
        when (val reply = client.uninstall()) {
            null -> RemoveState.Failed(RemoveFailure.UNREACHABLE)
            HookClient.RemoveReply.Refused -> RemoveState.Failed(RemoveFailure.REFUSED)
            is HookClient.RemoveReply.Report -> {
                val cleared = store.wipeLocal()
                client.ping()?.let { _ping.value = it }
                refreshOverlaysLocked()
                RemoveState.Done(reply.report, cleared)
            }
        }
    }

    private fun refreshOverlaysLocked() {
        client.stateGet()?.let {
            _hookApps.value = it.apps
            _hookUserApps.value = it.icons
        }
        client.status()?.let { applyStatusJson(it) }
    }

    private fun applyStatusJson(o: JSONObject) {
        _overlayBlocked.value = o.optBoolean("overlayBlocked", false)
        _overlayLast.value = o.optInt("overlayLast", 0)
        _reload.value = o.optString("reload", "")
        _hookApi.value = o.optInt("api", 0)
        o.optJSONObject("sepolicy")?.let { s ->
            _sepolicyVersion.value = if (s.optBoolean("present", false)) s.optInt("version", 0) else 0
            _sepolicyPendingVersion.value = s.optInt("pendingVersion", 0)
        }
        _iconProbe.value = o.optJSONObject("iconProbe")?.let { p ->
            IconProbeInfo(
                state = p.optString("state", "unknown"),
                cause = p.optString("cause", "other"),
                ts = p.optLong("ts", 0L),
                boot = p.optInt("boot", 0),
                enforcing = p.optBoolean("enforcing", true),
                detail = p.optString("detail", ""),
                markerPresent = p.optBoolean("marker", false),
                markerVersion = p.optInt("markerVersion", 0),
            )
        }
    }

    suspend fun refreshOverlays() = withContext(Dispatchers.IO) { mutex.withLock { refreshOverlaysLocked() } }
}
