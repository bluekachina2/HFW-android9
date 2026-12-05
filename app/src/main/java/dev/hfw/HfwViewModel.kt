package dev.hfw

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.hfw.app.AppCatalog
import dev.hfw.data.RemoveState
import dev.hfw.app.BackupManager
import dev.hfw.app.ExportFailure
import dev.hfw.app.ExportResult
import dev.hfw.app.ImportFailure
import dev.hfw.app.ImportResult
import dev.hfw.app.Services
import dev.hfw.app.Syncer
import dev.hfw.app.IconCodec
import dev.hfw.app.IconPackInfo
import dev.hfw.app.IconPackRepo
import dev.hfw.data.ActivityEntry
import dev.hfw.data.ActivityKind
import dev.hfw.data.AppFilter
import dev.hfw.data.AppIconPreset
import dev.hfw.data.AppItem
import dev.hfw.data.AppProfile
import dev.hfw.data.AppSort
import dev.hfw.data.BulkAction
import dev.hfw.data.Caps
import dev.hfw.data.IconHealth
import dev.hfw.data.IconHealthResolver
import dev.hfw.data.IconProbeInfo
import dev.hfw.data.IconSize
import dev.hfw.data.ThemeMode
import dev.hfw.data.UpdateState
import dev.hfw.data.supported
import dev.hfw.state.AppRule
import dev.hfw.state.Limits
import dev.hfw.state.Op
import dev.hfw.state.Overlay
import dev.hfw.state.Pkg
import dev.hfw.state.StateData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** UI state on top of the real stores: catalog (what is installed), RuleStore (what the user chose), Syncer (what the hook says). */
class HfwViewModel(application: Application) : AndroidViewModel(application) {
    private val sv = Services.get(application)
    private val store = sv.store
    private val syncer = sv.syncer
    private val prefs = sv.prefs

    @Volatile private var entries: List<AppCatalog.Entry> = emptyList()
    @Volatile private var profilesComplete = false
    var apps by mutableStateOf<List<AppItem>>(emptyList()); private set
    var activity by mutableStateOf(prefs.loadActivity()); private set
    var loaded by mutableStateOf(false); private set

    var query by mutableStateOf("")
    var filters by mutableStateOf(setOf<AppFilter>())
    /** Profile chips on the Apps screen (union among themselves, combined with the other filters). */
    var profileFilters by mutableStateOf<Set<AppProfile>>(emptySet()); private set
    /** Profiles that actually have apps on this device, in a stable order. */
    val availableProfiles: List<AppProfile> get() = AppProfile.entries.filter { p -> apps.any { it.profile == p } }
    var refreshing by mutableStateOf(false)

    // A channel, not a shared flow: a message sent before the UI starts collecting (e.g. a failed first load) waits for it instead of being dropped.
    private val _messages = Channel<Int>(Channel.BUFFERED)
    /** String resource ids to show once (snackbar). */
    val messages: Flow<Int> get() = _messages.receiveAsFlow()

    // ---- live status ---------------------------------------------------------------
    var link by mutableStateOf(Syncer.Link.UNKNOWN); private set
    var hookVersion by mutableStateOf(0); private set
    var hookApi by mutableStateOf(0); private set
    var reloadState by mutableStateOf(""); private set
    var hooksOk by mutableStateOf(0); private set
    /** Epoch ms when the module's hooks were installed in this boot's system_server; 0 when unknown or unreachable. */
    var hookLoadedAt by mutableStateOf(0L); private set
    /** The module was removed from here: the hook is still loaded but inert until the next boot. */
    var hookRemoved by mutableStateOf(false); private set
    var removeState by mutableStateOf<RemoveState>(RemoveState.Idle); private set
    var hooksProblems by mutableStateOf(0); private set
    var overlayBlocked by mutableStateOf(false); private set
    private var overlayLast = 0
    var pending by mutableStateOf(0); private set
    var iconHealth by mutableStateOf(if (Caps.icon) IconHealth.UNKNOWN else IconHealth.UNSUPPORTED); private set
    var iconProbe by mutableStateOf<IconProbeInfo?>(null); private set
    private var sepolicyVersion by mutableStateOf(0)
    private var sepolicyPendingVersion by mutableStateOf(0)
    val activeSepolicyVersion: Int
        get() = sepolicyVersion.takeIf { it > 0 } ?: iconProbe?.takeIf { it.markerPresent }?.markerVersion ?: 0
    /** The SELinux module is known to be installed (running this boot, or installed and waiting for a reboot). Always false below Android 14. */
    val selinuxModuleInstalled: Boolean
        get() = Caps.icon && (activeSepolicyVersion > 0 || sepolicyPendingVersion > 0)
    val moduleUpdateAvailable: Boolean
        get() = Caps.icon && link == Syncer.Link.ONLINE &&
            activeSepolicyVersion in 1 until BuildConfig.BUNDLED_MODULE_VERSION &&
            sepolicyPendingVersion < BuildConfig.BUNDLED_MODULE_VERSION
    var updateState by mutableStateOf(UpdateState.UNKNOWN); private set
    private var mismatchSinceMs = 0L
    private var mismatchTimeoutJob: Job? = null

    /** The module needs a reboot (either hot reload failed on API 102 or the device runs API 101 without hot reload). */
    val restartNeeded: Boolean get() = updateState == UpdateState.FAILED || updateState == UpdateState.RESTART_NEEDED

    // ---- settings (persisted) -------------------------------------------------------
    private var _theme by mutableStateOf(prefs.themeMode)
    var themeMode: ThemeMode get() = _theme; set(v) { _theme = v; prefs.themeMode = v }
    private var _dynamic by mutableStateOf(prefs.dynamicColor)
    var dynamicColor: Boolean get() = _dynamic; set(v) { _dynamic = v; prefs.dynamicColor = v }
    private var _amoled by mutableStateOf(prefs.amoled)
    var amoled: Boolean get() = _amoled; set(v) { _amoled = v; prefs.amoled = v }
    private var _palette by mutableStateOf(prefs.palette)
    var palette: Int get() = _palette; set(v) { _palette = v; prefs.palette = v }
    private var _customColor by mutableStateOf(prefs.customColor)
    var customColor: Int get() = _customColor; set(v) { _customColor = v; prefs.customColor = v }
    private var _appIconPreset by mutableStateOf(prefs.appIconPreset)
    val appIconPreset: AppIconPreset get() = _appIconPreset
    private var _appIconNoBg by mutableStateOf(prefs.appIconNoBg)
    val appIconNoBg: Boolean get() = _appIconNoBg
    var customIconBg by mutableStateOf(prefs.customIconBg)
    var customIconOutline by mutableStateOf(prefs.customIconOutline)
    var customIconFill by mutableStateOf(prefs.customIconFill)
    private val iconMutex = Mutex()
    private var _reduce by mutableStateOf(prefs.reduceMotion)
    var reduceMotion: Boolean get() = _reduce; set(v) { _reduce = v; prefs.reduceMotion = v }
    private var _navStyle by mutableStateOf(prefs.navStyle)
    var navStyle: Int get() = _navStyle; set(v) { _navStyle = v; prefs.navStyle = v }
    private var _scale by mutableStateOf(prefs.uiScale)
    var uiScale: Float get() = _scale; set(v) { _scale = v; prefs.uiScale = v }
    private var _lang by mutableStateOf(prefs.languageTag)
    var languageTag: String get() = _lang; set(v) { _lang = v; prefs.languageTag = v }
    private var _iconSize by mutableStateOf(prefs.iconSize)
    var iconSize: IconSize get() = _iconSize; set(v) { _iconSize = v; prefs.iconSize = v }
    private var _sort by mutableStateOf(prefs.sort)
    var sort: AppSort get() = _sort; set(v) { _sort = v; prefs.sort = v }

    private var _advanced by mutableStateOf(prefs.advancedMode)
    /** Shows the per-app hide scope (Detail) and the default scope switches (Settings). */
    var advancedMode: Boolean get() = _advanced; set(v) { _advanced = v; prefs.advancedMode = v }

    private var _showSystem by mutableStateOf(prefs.showSystemApps)
    /** System apps are not listed unless this is on (the switch in the sort menu). */
    var showSystemApps: Boolean get() = _showSystem; set(v) { _showSystem = v; prefs.showSystemApps = v }
    private var _sysWarn by mutableStateOf(prefs.systemWarningAccepted)
    /** True once the user confirmed the risk warning of that switch; cancelling leaves it false, so it is shown again. */
    var systemWarningAccepted: Boolean get() = _sysWarn; set(v) { _sysWarn = v; prefs.systemWarningAccepted = v }

    private var _hideSelfWarning by mutableStateOf(prefs.hideSelfWarning)
    /** "Don't show again" for the warnings about changing or hiding HFW itself. */
    var hideSelfWarning: Boolean get() = _hideSelfWarning; set(v) { _hideSelfWarning = v; prefs.hideSelfWarning = v }

    var autoHideModules: Boolean
        get() = store.state.autoHide.also { changes }
        set(v) { apply(listOf(Op.Auto(v, null))) }
    var autoHideClones: Boolean
        get() = store.state.autoHideClone.also { changes }
        set(v) { apply(listOf(Op.Auto(null, v))) }
    var hideIntentChooser: Boolean
        get() = store.state.hideIntentChooser.also { changes }
        set(v) { apply(listOf(Op.Auto(null, null, hideIntentChooser = v))) }
    var hideShortcuts: Boolean
        get() = store.state.hideShortcuts.also { changes }
        set(v) { apply(listOf(Op.Auto(null, null, hideShortcuts = v))) }
    var hideShortcutConfigs: Boolean
        get() = store.state.hideShortcutConfigs.also { changes }
        set(v) { apply(listOf(Op.Auto(null, null, hideShortcutConfigs = v))) }
    var hideShareTargets: Boolean
        get() = store.state.hideShareTargets.also { changes }
        set(v) { apply(listOf(Op.Auto(null, null, hideShareTargets = v))) }
    var hideWidgets: Boolean
        get() = store.state.hideWidgets.also { changes }
        set(v) { apply(listOf(Op.Auto(null, null, hideWidgets = v))) }
    var hideNotifications: Boolean
        get() = store.state.hideNotifications.also { changes }
        set(v) { apply(listOf(Op.Auto(null, null, hideNotifications = v))) }
    var hideLauncher: Boolean
        get() = store.state.hideLauncher.also { changes }
        set(v) { apply(listOf(Op.Auto(null, null, hideLauncher = v))) }
    var hideSuggestions: Boolean
        get() = store.state.hideSuggestions.also { changes }
        set(v) { apply(listOf(Op.Auto(null, null, hideSuggestions = v))) }

    /** Reading this inside a getter makes Compose recompose when the store changes. */
    private var changes by mutableStateOf(0L)

    init {
        viewModelScope.launch {
            store.changes.collect { changes = it; rebuild(); pending = store.pendingCount }
        }
        viewModelScope.launch { syncer.link.collect { link = it; updateUpdateState(); updateIconHealth() } }
        viewModelScope.launch {
            syncer.ping.collect { p ->
                hookVersion = p?.hook ?: 0
                hooksOk = p?.health?.optInt("ok") ?: 0
                hookLoadedAt = p?.loadedAt ?: 0L
                hookRemoved = p?.removed ?: false
                hooksProblems = p?.health?.optInt("failed") ?: 0 // "missing" optional hooks simply do not exist on this Android version
                updateUpdateState()
            }
        }
        viewModelScope.launch { syncer.hookApi.collect { hookApi = it; updateUpdateState() } }
        viewModelScope.launch { syncer.reload.collect { reloadState = it; updateUpdateState() } }
        viewModelScope.launch { syncer.hookApps.collect { rebuild(); updateIconHealth() } }
        viewModelScope.launch { syncer.hookUserApps.collect { rebuild(); updateIconHealth() } }
        viewModelScope.launch { syncer.overlayBlocked.collect { overlayBlocked = it; updateIconHealth() } }
        viewModelScope.launch { syncer.overlayLast.collect { overlayLast = it; updateIconHealth() } }
        viewModelScope.launch { syncer.iconProbe.collect { iconProbe = it; updateIconHealth() } }
        viewModelScope.launch { syncer.sepolicyVersion.collect { sepolicyVersion = it; updateIconHealth() } }
        viewModelScope.launch { syncer.sepolicyPendingVersion.collect { sepolicyPendingVersion = it; updateIconHealth() } }
        viewModelScope.launch { syncer.reverted.collect { if (it > 0) _messages.trySend(R.string.msg_reverted) } }
        refresh()
    }

    /** An installed module update waits for a reboot. A first install that is still blocked has its own state, [IconHealth.REBOOT_NEEDED]. */
    val moduleRebootPending: Boolean
        get() = Caps.icon && link == Syncer.Link.ONLINE && iconHealth != IconHealth.REBOOT_NEEDED &&
            IconHealthResolver.moduleRebootPending(sepolicyPendingVersion, activeSepolicyVersion)

    private fun updateIconHealth() {
        iconHealth = IconHealthResolver.resolve(
            supported = Caps.icon,
            online = link == Syncer.Link.ONLINE,
            probe = iconProbe,
            installedThisBoot = sepolicyPendingVersion > 0,
        )
    }

    private fun updateUpdateState() {
        val next = when {
            link != Syncer.Link.ONLINE || hookVersion == 0 -> {
                mismatchSinceMs = 0L
                UpdateState.UNKNOWN
            }
            hookVersion == BuildConfig.VERSION_CODE && reloadState != "failed" -> {
                mismatchSinceMs = 0L
                UpdateState.CURRENT
            }
            reloadState == "reloading" -> {
                mismatchSinceMs = 0L
                UpdateState.APPLYING
            }
            reloadState == "failed" -> {
                mismatchSinceMs = 0L
                UpdateState.FAILED
            }
            hookApi in 1..101 && reloadState != "ok" -> {
                mismatchSinceMs = 0L
                UpdateState.RESTART_NEEDED
            }
            else -> {
                val now = android.os.SystemClock.elapsedRealtime()
                if (mismatchSinceMs == 0L) mismatchSinceMs = now
                if (now - mismatchSinceMs < 10_000L) UpdateState.APPLYING else UpdateState.FAILED
            }
        }
        updateState = next
        val shouldPoll = next == UpdateState.APPLYING || (reloadState == "reloading" && link != Syncer.Link.ONLINE)
        if (shouldPoll) {
            if (mismatchTimeoutJob?.isActive != true) {
                mismatchTimeoutJob = viewModelScope.launch {
                    val startedAt = android.os.SystemClock.elapsedRealtime()
                    while (updateState == UpdateState.APPLYING || (reloadState == "reloading" && link != Syncer.Link.ONLINE)) {
                        if (android.os.SystemClock.elapsedRealtime() - startedAt > 20_000L && updateState != UpdateState.APPLYING) break
                        delay(1_500L)
                        syncer.syncAsync()
                        updateUpdateState()
                    }
                }
            }
        } else {
            mismatchTimeoutJob?.cancel()
            mismatchTimeoutJob = null
        }
    }

    fun refresh() {
        if (refreshing) return
        refreshing = true
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    coroutineScope {
                        val syncJob = async { syncer.sync() }
                        val r = sv.catalog.load()
                        syncJob.await()
                        entries = r.entries
                        profilesComplete = r.profilesComplete
                        forgetStale(r)
                    }
                }
                rebuild()
                loaded = true
            } catch (_: Throwable) {
                // Keep the UI responsive and say so: without this the first load would stay on the loading state for good.
                _messages.trySend(R.string.msg_refresh_failed)
                loaded = true
            } finally {
                refreshing = false
            }
        }
    }

    /** Rules of packages that are gone everywhere: the hook already forgot them, so the local copy must too. */
    private fun forgetStale(r: AppCatalog.Result) {
        if (!r.inventoryOk || !r.profilesComplete) return
        val ownUser = android.os.Process.myUid() / 100_000
        val present = r.entries.map { it.pkg }.toSet()
        val s = store.state
        // Secondary-profile headless packages are invisible to AppCatalog/isInstalledHere; keep packages with secondary-profile rules.
        val secondaryProfilePkgs = HashSet<String>().apply {
            for ((uid, m) in s.labels) if (uid != ownUser) addAll(m.keys)
            for ((uid, m) in s.icons) if (uid != ownUser) addAll(m.keys)
            for ((uid, m) in s.hide) if (uid != ownUser) addAll(m.keys)
            for ((uid, m) in s.hideScopes) if (uid != ownUser) addAll(m.keys)
        }
        val known = s.apps.keys +
            s.labels[ownUser]?.keys.orEmpty() +
            s.icons[ownUser]?.keys.orEmpty() +
            s.hide[ownUser]?.keys.orEmpty() +
            s.hideScopes[ownUser]?.keys.orEmpty()
        val stale = known.filter { it !in present && it !in secondaryProfilePkgs && !sv.catalog.isInstalledHere(it) }
        if (stale.isNotEmpty()) store.apply(stale.map { Op.Forget(it) })
    }

    private fun rebuild() {
        val s: StateData = store.state
        val hook = syncer.hookApps.value
        val hookUsers = syncer.hookUserApps.value
        apps = entries.map { e ->
            val rule: AppRule? = s.iconRuleOf(e.pkg, e.userId)
            val customLabel = s.labelOf(e.pkg, e.userId)
            val want = rule?.iconRev ?: 0L
            val h = hookUsers[e.userId]?.get(e.pkg) ?: hook[e.pkg]
            val isHidden = Caps.hide && s.effectiveHideMask(e.pkg, e.userId, e.isModule) != 0
            AppItem(
                userId = e.userId, pkg = e.pkg, label = e.label, sizeMb = e.sizeMb,
                installedAt = e.installedAt, updatedAt = e.updatedAt, version = e.version,
                profile = e.profile, isSystem = e.isSystem, isModule = e.isModule,
                customLabel = customLabel,
                iconRev = if (Caps.icon) want else 0L,
                iconStatus = if (want > 0 && h != null && h.overlayRev == want) h.overlayStatus else if (want > 0 && h != null && h.overlayStatus != Overlay.OK) h.overlayStatus else Overlay.NONE,
                hidden = isHidden,
                lookProtected = Pkg.isProtectedForLook(e.pkg),
                modified = customLabel != null || (Caps.icon && want > 0) || isHidden ||
                    (Caps.hide && (s.hide[e.userId]?.containsKey(e.pkg) == true || s.hideScopes[e.userId]?.containsKey(e.pkg) == true)),
                iconToken = (if (Caps.icon) want else 0L) * 31 + (h?.overlayRev ?: 0L) * 7 + (h?.overlayStatus ?: 0),
            )
        }
    }

    // ---- derived lists ---------------------------------------------------------------
    fun filteredApps(): List<AppItem> {
        val q = query.trim()
        var list: List<AppItem> = if (showSystemApps) apps else apps.filter { !it.isSystem }
        if (q.isNotEmpty()) {
            list = list.filter {
                it.label.contains(q, ignoreCase = true) || it.pkg.contains(q, ignoreCase = true) ||
                    (it.customLabel?.contains(q, ignoreCase = true) == true)
            }
        }
        val f = filters
        if (f.isNotEmpty()) {
            list = list.filter { a ->
                (AppFilter.ICON_CHANGED in f && a.iconChanged) || (AppFilter.RENAMED in f && a.renamed) || (AppFilter.HIDDEN in f && a.hidden)
            }
        }
        val pf = profileFilters
        if (pf.isNotEmpty()) list = list.filter { it.profile in pf }
        val byName = compareBy<AppItem, String>(String.CASE_INSENSITIVE_ORDER) { it.displayLabel }
        return when (sort) {
            AppSort.CHANGED_FIRST -> list.sortedWith(compareByDescending<AppItem> { it.modified }.then(byName))
            AppSort.NAME_ASC -> list.sortedWith(byName)
            AppSort.NAME_DESC -> list.sortedWith(byName).reversed()
            AppSort.SIZE_ASC -> list.sortedBy { it.sizeMb }
            AppSort.SIZE_DESC -> list.sortedByDescending { it.sizeMb }
            AppSort.INSTALLED_NEWEST -> list.sortedByDescending { it.installedAt }
            AppSort.UPDATED_NEWEST -> list.sortedByDescending { it.updatedAt }
        }
    }

    fun find(key: String): AppItem? = apps.firstOrNull { it.key == key }

    fun visibleActivity(): List<ActivityEntry> = activity.filter {
        when (it.kind) {
            ActivityKind.HIDDEN, ActivityKind.UNHIDDEN -> Caps.hide
            ActivityKind.ICON_CHANGED -> Caps.icon
            else -> true
        }
    }

    // counts for the Home tiles (one number per package for name/icon, per profile entry for hidden)
    val hiddenCount: Int get() = apps.count { it.hidden }
    val renamedCount: Int get() = apps.count { it.renamed }
    val iconCount: Int get() = apps.count { it.iconChanged }

    // ---- multi-select (Apps tab) ------------------------------------------------------
    /** Item keys (user:package) of the selected apps. Not empty = selection mode. */
    var selection by mutableStateOf<Set<String>>(emptySet()); private set
    /** Keys of the apps currently listed in the Apps tab (what "select all" selects); set by that screen. */
    var selectableKeys by mutableStateOf<List<String>>(emptyList())
    val selecting: Boolean get() = selection.isNotEmpty()
    fun toggleSelect(key: String) { selection = if (key in selection) selection - key else selection + key }
    fun selectAll(keys: Collection<String>) { selection = keys.toSet() }
    fun clearSelection() { selection = emptySet() }

    /** Applies [action] to every selected app (each in its own profile) as ONE batch, then leaves selection mode. */
    fun bulk(action: BulkAction) {
        val items = selection.mapNotNull { find(it) }
        val s = store.state
        val auto = StateData(autoHide = s.autoHide, autoHideClone = s.autoHideClone)
        val ops = ArrayList<Op>()
        val extraIcons = ArrayList<Pair<String, ByteArray>>()
        val touched = ArrayList<Pair<ActivityKind, AppItem>>()
        val resetNamePkgs = HashSet<String>()
        val resetIconPkgs = HashSet<String>()
        val usersByPkg = items.groupBy { it.pkg }.mapValues { (_, list) -> list.map { it.userId }.toSet() }
        for (it in items) {
            val before = ops.size
            when (action) {
                BulkAction.RESET_ALL -> {
                    if (Caps.hide) { ops += Op.Hide(it.userId, it.pkg, null); ops += Op.HideScope(it.userId, it.pkg, null) }
                    if (!it.lookProtected) {
                        if (it.renamed && resetNamePkgs.add(it.pkg)) addNameResetOps(it.pkg, usersByPkg[it.pkg].orEmpty(), ops)
                        if (Caps.icon && it.iconChanged && resetIconPkgs.add(it.pkg)) addIconResetOps(it.pkg, usersByPkg[it.pkg].orEmpty(), ops, extraIcons)
                    }
                }
                BulkAction.RESET_NAME -> if (!it.lookProtected && it.renamed && resetNamePkgs.add(it.pkg)) {
                    addNameResetOps(it.pkg, usersByPkg[it.pkg].orEmpty(), ops)
                }
                BulkAction.RESET_ICON -> if (Caps.icon && !it.lookProtected && it.iconChanged && resetIconPkgs.add(it.pkg)) {
                    addIconResetOps(it.pkg, usersByPkg[it.pkg].orEmpty(), ops, extraIcons)
                }
                BulkAction.HIDE, BulkAction.SHOW -> if (Caps.hide && it.pkg != Identity.PACKAGE) {
                    val hide = action == BulkAction.HIDE
                    ops += Op.Hide(it.userId, it.pkg, if (hide == auto.shouldHide(it.pkg, it.userId, it.isModule)) null else hide)
                    ops += Op.HideScope(it.userId, it.pkg, null)
                }
            }
            if (ops.size > before) {
                touched += when (action) {
                    BulkAction.HIDE -> ActivityKind.HIDDEN
                    BulkAction.SHOW -> ActivityKind.UNHIDDEN
                    else -> ActivityKind.RESET
                } to it
            }
        }
        val batch = ops.distinct()
        clearSelection()
        if (batch.isEmpty()) { _messages.trySend(R.string.msg_bulk_nothing); return }
        if (apply(batch, extraIcons = extraIcons)) {
            touched.take(5).forEach { (kind, item) -> log(kind, item) }
            _messages.trySend(R.string.msg_bulk_done)
        }
    }

    /** Other profiles of the same package, this one included (used by the detail screen's profile switcher). */
    fun siblings(item: AppItem): List<AppItem> = apps.filter { it.pkg == item.pkg }.sortedBy { it.userId }

    // ---- actions ---------------------------------------------------------------------
    fun toggleFilter(filter: AppFilter) {
        filters = if (filter in filters) filters - filter else filters + filter
        filters = filters.filter { it.supported() }.toSet()
    }

    fun toggleProfileFilter(profile: AppProfile) {
        profileFilters = if (profile in profileFilters) profileFilters - profile else profileFilters + profile
    }

    fun clearFilters() { filters = emptySet(); profileFilters = emptySet() }

    private fun log(kind: ActivityKind, item: AppItem) {
        activity = (listOf(ActivityEntry(kind, item.pkg, item.displayLabel, System.currentTimeMillis(), item.key)) + activity).take(20)
        prefs.saveActivity(activity)
    }

    private fun apply(
        ops: List<Op>,
        icon: Pair<String, ByteArray>? = null,
        extraIcons: List<Pair<String, ByteArray>> = emptyList(),
    ): Boolean {
        val ok = store.apply(ops, icon, extraIcons)
        if (!ok) _messages.trySend(R.string.msg_save_failed) else syncer.syncAsync()
        return ok
    }

    fun setHidden(item: AppItem, hidden: Boolean) {
        val s = store.state
        val default = StateData(autoHide = s.autoHide, autoHideClone = s.autoHideClone).shouldHide(item.pkg, item.userId, item.isModule)
        if (apply(listOf(Op.Hide(item.userId, item.pkg, if (hidden == default) null else hidden), Op.HideScope(item.userId, item.pkg, null)))) {
            log(if (hidden) ActivityKind.HIDDEN else ActivityKind.UNHIDDEN, item)
        }
    }

    fun hideScopeOf(item: AppItem): Int {
        changes
        return store.state.effectiveHideMask(item.pkg, item.userId, item.isModule)
    }

    fun hasCustomHideScope(item: AppItem): Boolean {
        changes
        return store.state.hideScopes[item.userId]?.containsKey(item.pkg) == true
    }

    fun setHideScope(item: AppItem, mask: Int?) {
        apply(listOf(Op.HideScope(item.userId, item.pkg, mask)))
    }

    fun toggleHideScope(item: AppItem, flag: Int) {
        val current = store.state.effectiveHideMask(item.pkg, item.userId, item.isModule)
        setHideScope(item, current xor flag)
    }

    private fun addNameResetOps(pkg: String, targetUsers: Set<Int>, ops: MutableList<Op>) {
        val s = store.state
        for (uid in targetUsers) ops.add(Op.Name(pkg, null, uid))
        val legacyLabel = s.apps[pkg]?.label ?: return
        for (otherUser in entries.asSequence().filter { it.pkg == pkg && it.userId !in targetUsers }.map { it.userId }.distinct()) {
            if (s.labels[otherUser]?.containsKey(pkg) != true) {
                ops.add(Op.Name(pkg, legacyLabel, otherUser))
            }
        }
        ops.add(Op.Name(pkg, null, null))
    }

    private fun addIconResetOps(
        pkg: String,
        targetUsers: Set<Int>,
        ops: MutableList<Op>,
        extraIcons: MutableList<Pair<String, ByteArray>>,
    ) {
        val s = store.state
        for (uid in targetUsers) ops.add(Op.Icon(pkg, 0L, uid))
        val hasLegacyIcon = (s.apps[pkg]?.iconRev ?: 0L) > 0L
        if (!hasLegacyIcon || !profilesComplete) return
        val otherUsers = entries.asSequence()
            .filter { it.pkg == pkg && it.userId !in targetUsers }
            .map { it.userId }
            .distinct()
            .filter { (s.icons[it]?.get(pkg)?.iconRev ?: 0L) <= 0L }
            .toList()
        if (otherUsers.isNotEmpty()) {
            // If the legacy file is gone there is nothing to hand to the other profiles, but the legacy rule must still be cleared below.
            val legacyBytes = store.iconBytes(pkg)?.first
            if (legacyBytes != null) {
                for (otherUser in otherUsers) {
                    val rev = store.nextIconRev(pkg, otherUser)
                    ops.add(Op.Icon(pkg, rev, otherUser))
                    extraIcons.add("$otherUser:$pkg" to legacyBytes)
                }
            }
        }
        ops.add(Op.Icon(pkg, 0L, null))
    }

    private fun targets(item: AppItem, allProfiles: Boolean): List<AppItem> = if (allProfiles) siblings(item) else listOf(item)

    fun setCustomLabel(item: AppItem, label: String?, allProfiles: Boolean = false) {
        val clean = label?.trim()?.takeIf { it.isNotEmpty() }
        val ops = ArrayList<Op>(4)
        val list = targets(item, allProfiles)
        if (clean == null) {
            addNameResetOps(item.pkg, list.map { it.userId }.toSet(), ops)
        } else {
            for (t in list) ops.add(Op.Name(t.pkg, clean, t.userId))
        }
        if (apply(ops.distinct())) log(if (clean == null) ActivityKind.RESET else ActivityKind.RENAMED, item)
    }

    fun setIconFromUri(item: AppItem, uri: Uri, allProfiles: Boolean = false) {
        viewModelScope.launch {
            val png = withContext(Dispatchers.IO) {
                val bmp = IconCodec.decodeSampled({ getApplication<Application>().contentResolver.openInputStream(uri) })
                bmp?.let {
                    // Android 8-13 sends the icon inside ApplicationInfo: keep it small enough for that
                    if (android.os.Build.VERSION.SDK_INT < 34) IconCodec.encodePng(it, minOf(prefs.iconSize.px, Limits.LEGACY_ICON_PX), Limits.LEGACY_ICON_BYTES)
                    else IconCodec.encodePng(it, prefs.iconSize.px)
                }
            }
            if (png == null) { _messages.trySend(R.string.msg_icon_unreadable); return@launch }
            applyIconPng(item, png, allProfiles)
        }
    }

    /** One batch for every profile: either all of them change or none does (and the hook is told once). */
    private fun applyIconPng(item: AppItem, png: ByteArray, allProfiles: Boolean) {
        val ops = ArrayList<Op>()
        val icons = ArrayList<Pair<String, ByteArray>>()
        for (t in targets(item, allProfiles)) {
            ops.add(Op.Icon(t.pkg, store.nextIconRev(t.pkg, t.userId), t.userId))
            icons.add("${t.userId}:${t.pkg}" to png)
        }
        if (apply(ops, extraIcons = icons)) {
            log(ActivityKind.ICON_CHANGED, item)
            watchOverlay()
        }
    }

    // ---- icon packs ----
    val iconPackRepo = IconPackRepo(application)

    /** Installed icon packs, in the order the picker shows them. */
    fun installedIconPacks(): List<IconPackInfo> = iconPackRepo.installedPacks()

    /** Applies [drawable] from [pack] to [item] through the same path as a gallery image. */
    fun setIconFromPack(item: AppItem, pack: String, drawable: String, allProfiles: Boolean = false) {
        viewModelScope.launch {
            val png = withContext(Dispatchers.IO) {
                val legacy = android.os.Build.VERSION.SDK_INT < 34
                val px = if (legacy) minOf(prefs.iconSize.px, Limits.LEGACY_ICON_PX) else prefs.iconSize.px
                iconPackRepo.render(pack, drawable, px)?.let {
                    if (legacy) IconCodec.encodePng(it, px, Limits.LEGACY_ICON_BYTES) else IconCodec.encodePng(it, px)
                }
            }
            if (png == null) { _messages.trySend(R.string.msg_icon_unreadable); return@launch }
            applyIconPng(item, png, allProfiles)
        }
    }

    private fun reconcileOwnIconPreset(pkg: String) {
        if (pkg != Identity.PACKAGE) return
        val ownUser = android.os.Process.myUid() / 100_000
        if ((store.state.iconRuleOf(Identity.PACKAGE, ownUser)?.iconRev ?: 0L) == 0L) {
            _appIconPreset = AppIconPreset.DEFAULT
            prefs.appIconPreset = AppIconPreset.DEFAULT
        }
    }

    fun resetIcon(item: AppItem, allProfiles: Boolean = false) {
        val ops = ArrayList<Op>(2)
        val extraIcons = ArrayList<Pair<String, ByteArray>>()
        addIconResetOps(item.pkg, targets(item, allProfiles).map { it.userId }.toSet(), ops, extraIcons)
        if (apply(ops.distinct(), extraIcons = extraIcons)) {
            reconcileOwnIconPreset(item.pkg)
            log(ActivityKind.RESET, item)
        }
    }

    /** Resets name, icon, and hide state for [item] (single profile or all profiles via [Op.Forget]). */
    fun resetApp(item: AppItem, allProfiles: Boolean = false) {
        val extraIcons = ArrayList<Pair<String, ByteArray>>()
        val ops = if (allProfiles) {
            listOf(Op.Forget(item.pkg))
        } else {
            buildList<Op> {
                add(Op.Hide(item.userId, item.pkg, null))
                add(Op.HideScope(item.userId, item.pkg, null))
                addNameResetOps(item.pkg, setOf(item.userId), this)
                addIconResetOps(item.pkg, setOf(item.userId), this, extraIcons)
            }
        }
        if (apply(ops, extraIcons = extraIcons)) {
            reconcileOwnIconPreset(item.pkg)
            log(ActivityKind.RESET, item)
        }
    }

    /** Presets switch manifest activity-aliases (works without overlay support); custom colours overlay the default adaptive icon. */
    fun setAppIconPreset(preset: AppIconPreset, noBg: Boolean = _appIconNoBg) {
        val target = preset.aliasClass(noBg) ?: return
        viewModelScope.launch {
            iconMutex.withLock {
                withContext(Dispatchers.IO) {
                    switchLauncherAlias(target)
                    resetOwnIconColors()
                }
                _appIconPreset = preset
                prefs.appIconPreset = preset
                _appIconNoBg = noBg
                prefs.appIconNoBg = noBg
            }
        }
    }

    fun setAppIconNoBg(noBg: Boolean) {
        _appIconNoBg = noBg
        prefs.appIconNoBg = noBg
        if (_appIconPreset != AppIconPreset.CUSTOM) {
            setAppIconPreset(_appIconPreset, noBg)
        }
    }

    fun applyCustomAppIcon(bg: Int, outline: Int, fill: Int) {
        if (!Caps.icon) return
        val targetAlias = AppIconPreset.DEFAULT.aliasClass((bg ushr 24) == 0) ?: return
        viewModelScope.launch {
            iconMutex.withLock {
                val ok = withContext(Dispatchers.IO) {
                    pushIconColors(bg, outline, fill).also { applied ->
                        if (applied) switchLauncherAlias(targetAlias)
                    }
                }
                if (ok) {
                    customIconBg = bg; prefs.customIconBg = bg
                    customIconOutline = outline; prefs.customIconOutline = outline
                    customIconFill = fill; prefs.customIconFill = fill
                    _appIconPreset = AppIconPreset.CUSTOM
                    prefs.appIconPreset = AppIconPreset.CUSTOM
                    watchOverlay()
                }
            }
        }
    }

    private fun switchLauncherAlias(targetClass: String) {
        val ctx = getApplication<Application>()
        val pm = ctx.packageManager
        val pkg = ctx.packageName
        val flags = android.content.pm.PackageManager.DONT_KILL_APP
        // Enable the new alias before disabling the others so the package always has an active launcher entry.
        pm.setComponentEnabledSetting(
            android.content.ComponentName(pkg, targetClass),
            android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            flags,
        )
        for (preset in AppIconPreset.entries) {
            for (noBg in booleanArrayOf(false, true)) {
                val cls = preset.aliasClass(noBg) ?: continue
                if (cls == targetClass) continue
                pm.setComponentEnabledSetting(
                    android.content.ComponentName(pkg, cls),
                    android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    flags,
                )
            }
        }
    }

    private fun resetOwnIconColors(): Boolean {
        val ownUser = android.os.Process.myUid() / 100_000
        if (!Caps.icon || (store.state.iconRuleOf(Identity.PACKAGE, ownUser)?.iconRev ?: 0L) <= 0L) return true
        val ops = ArrayList<Op>(2)
        val extraIcons = ArrayList<Pair<String, ByteArray>>()
        addIconResetOps(Identity.PACKAGE, setOf(ownUser), ops, extraIcons)
        return apply(ops.distinct(), extraIcons = extraIcons)
    }

    private fun pushIconColors(bg: Int, outline: Int, fill: Int): Boolean {
        if (!Caps.icon) return false
        val payload = dev.hfw.state.IconColors.encode(bg, outline, fill) ?: return false
        val ownUser = android.os.Process.myUid() / 100_000
        val rev = store.nextIconRev(Identity.PACKAGE, ownUser)
        return apply(listOf(Op.Icon(Identity.PACKAGE, rev, ownUser)), "$ownUser:${Identity.PACKAGE}" to payload)
    }

    /** Asks the hook to re-apply and re-announce every customized package, rebuilding overlays too. */
    fun refreshLaunchers() {
        val pkgs = store.state.apps.keys.toList() +
            store.state.hide.values.flatMap { it.keys } +
            store.state.labels.values.flatMap { it.keys } +
            store.state.icons.values.flatMap { it.keys }
        if (apply(listOf(Op.Refresh(pkgs.distinct().take(90), true)))) { _messages.trySend(R.string.msg_refresh_sent); watchOverlay() }
    }

    fun wipeLauncherIconCache() {
        viewModelScope.launch {
            _messages.trySend(if (dev.hfw.app.LauncherCache.wipeNow()) R.string.msg_launcher_cache_ok else R.string.msg_launcher_cache_failed)
        }
    }

    /** Overlay building happens asynchronously in system_server: poll its ledger for a few seconds. */
    private fun watchOverlay() {
        viewModelScope.launch { repeat(6) { delay(1500); syncer.refreshOverlays() } }
    }

    fun requestSync() = syncer.syncAsync()

    /** Settings -> Remove module. The result is shown by the UI as a written list of what is left to do by hand. */
    fun removeModule() {
        if (removeState == RemoveState.Running) return
        removeState = RemoveState.Running
        viewModelScope.launch {
            removeState = withContext(Dispatchers.IO) { syncer.removeModule() }
        }
    }

    fun dismissRemoveResult() {
        if (removeState != RemoveState.Running) removeState = RemoveState.Idle
    }

    fun exportBackup(uri: Uri, onDone: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                // The picked document can vanish or lose its permission: treat that as a failed export, not a crash.
                runCatching {
                    getApplication<Application>().contentResolver.openOutputStream(uri, "wt")?.use {
                        BackupManager.exportZip(store, it, BuildConfig.VERSION_NAME)
                    } ?: ExportResult(ExportFailure.IO)
                }.getOrDefault(ExportResult(ExportFailure.IO))
            }
            _messages.trySend(
                when (result.failure) {
                    null -> R.string.msg_backup_exported
                    ExportFailure.TOO_MANY_ENTRIES -> R.string.msg_backup_export_too_many
                    ExportFailure.TOO_LARGE -> R.string.msg_backup_export_too_large
                    ExportFailure.ICON_TOO_LARGE -> R.string.msg_backup_export_icon
                    ExportFailure.IO -> R.string.msg_backup_export_failed
                },
            )
            onDone(result.ok)
        }
    }

    fun importBackup(uri: Uri, onDone: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    getApplication<Application>().contentResolver.openInputStream(uri)?.use {
                        BackupManager.importZip(store, it)
                    } ?: ImportResult(ImportFailure.NOT_A_BACKUP)
                }.getOrDefault(ImportResult(ImportFailure.NOT_A_BACKUP))
            }
            if (result.ok) refresh()
            _messages.trySend(
                when (result.failure) {
                    null -> if (result.droppedIcons > 0) R.string.msg_backup_imported_partial else R.string.msg_backup_imported
                    ImportFailure.NOT_A_BACKUP -> R.string.msg_backup_import_failed
                    ImportFailure.NEWER_VERSION -> R.string.msg_backup_import_newer
                    ImportFailure.TOO_LARGE -> R.string.msg_backup_import_large
                    ImportFailure.WRITE_FAILED -> R.string.msg_backup_import_write
                },
            )
            onDone(result.ok)
        }
    }

    // ---- diagnostics -----------------------------------------------------------------
    var logLines by mutableStateOf<List<String>>(emptyList()); private set
    var logLoading by mutableStateOf(false); private set

    /** Pulls the hook's event log plus a status summary (the same data a bug report needs). */
    fun loadLog() {
        viewModelScope.launch {
            logLoading = true
            val lines = withContext(Dispatchers.IO) {
                val head = ArrayList<String>()
                head.add("app ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), android ${android.os.Build.VERSION.SDK_INT}, ${android.os.Build.MODEL}")
                head.add("link=${syncer.link.value} pending=${store.pendingCount} synced=${store.everSynced}")
                sv.client.status()?.let { head.add("status: $it") } ?: head.add("status: hook not reachable")
                head + sv.client.log()
            }
            logLines = lines
            logLoading = false
        }
    }
}
