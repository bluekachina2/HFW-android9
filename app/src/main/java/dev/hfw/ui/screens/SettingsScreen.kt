package dev.hfw.ui.screens

import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.toArgb
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Alignment
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import dev.hfw.ui.components.LocalSegments
import dev.hfw.ui.components.SegmentCounter
import dev.hfw.ui.components.segmentShape
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected as semanticsSelected
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FormatSize
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Work
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.hfw.R
import dev.hfw.HfwViewModel
import dev.hfw.BuildConfig
import dev.hfw.data.AppIconPreset
import dev.hfw.data.Caps
import dev.hfw.data.IconHealth
import dev.hfw.data.IconSize
import dev.hfw.data.ThemeMode
import dev.hfw.data.UpdateState
import dev.hfw.ui.components.SectionTitle
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    vm: HfwViewModel,
    listState: LazyListState,
    onShowModule: () -> Unit,
    onExportModule: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val exportLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri -> if (uri != null) vm.exportBackup(uri) }
    val importLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri -> if (uri != null) vm.importBackup(uri) }
    var confirmImport by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    var showIconDetails by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    var showRebootInfo by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    if (confirmImport) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmImport = false },
            title = { Text(stringResource(R.string.backup_import_title)) },
            text = { Text(stringResource(R.string.backup_import_body)) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    confirmImport = false
                    importLauncher.launch(arrayOf("application/zip", "application/octet-stream", "application/x-zip-compressed"))
                }) { Text(stringResource(R.string.backup_import_ok)) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { confirmImport = false }) { Text(stringResource(R.string.protected_cancel)) }
            },
        )
    }
    // 0 = closed, 1 = what will be removed, 2 = last confirmation
    // not saveable on purpose: after the process was killed the destructive confirmation must not come back by itself
    var removeStep by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(0) }
    if (removeStep == 1) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { removeStep = 0 },
            title = { Text(stringResource(R.string.remove_confirm_title)) },
            text = { Text(stringResource(R.string.remove_confirm_body)) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { removeStep = 2 }) { Text(stringResource(R.string.remove_continue)) }
            },
            dismissButton = {
                androidx.compose.foundation.layout.Row {
                    androidx.compose.material3.TextButton(onClick = {
                        removeStep = 0
                        exportLauncher.launch("${dev.hfw.Identity.APP_NAME}-backup.zip")
                    }) { Text(stringResource(R.string.remove_backup_first)) }
                    androidx.compose.material3.TextButton(onClick = { removeStep = 0 }) { Text(stringResource(R.string.protected_cancel)) }
                }
            },
        )
    }
    if (removeStep == 2) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { removeStep = 0 },
            title = { Text(stringResource(R.string.remove_last_title)) },
            text = { Text(stringResource(R.string.remove_last_body)) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { removeStep = 0; vm.removeModule() }) {
                    Text(stringResource(R.string.remove_now), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { removeStep = 0 }) { Text(stringResource(R.string.protected_cancel)) }
            },
        )
    }
    when (val rs = vm.removeState) {
        dev.hfw.data.RemoveState.Idle -> Unit
        dev.hfw.data.RemoveState.Running -> androidx.compose.material3.AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.remove_running_title)) },
            text = {
                androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.CircularProgressIndicator(Modifier.size(28.dp))
                    Spacer(Modifier.width(16.dp))
                    Text(stringResource(R.string.remove_running_body))
                }
            },
            confirmButton = {},
        )
        is dev.hfw.data.RemoveState.Failed -> androidx.compose.material3.AlertDialog(
            onDismissRequest = { vm.dismissRemoveResult() },
            title = { Text(stringResource(R.string.remove_failed_title)) },
            text = {
                Text(
                    stringResource(
                        when (rs.reason) {
                            dev.hfw.data.RemoveFailure.UNREACHABLE -> R.string.remove_failed_unreachable
                            dev.hfw.data.RemoveFailure.REFUSED -> R.string.remove_failed_refused
                        },
                    ),
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { vm.dismissRemoveResult() }) { Text(stringResource(android.R.string.ok)) }
            },
        )
        is dev.hfw.data.RemoveState.Done -> androidx.compose.material3.AlertDialog(
            onDismissRequest = { vm.dismissRemoveResult() },
            title = { Text(stringResource(if (rs.report.clean) R.string.remove_done_title else R.string.remove_done_title_problems)) },
            text = {
                Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                    Text(stringResource(R.string.remove_done_summary, rs.report.overlaysRemoved, rs.report.filesDeleted))
                    if (!rs.report.settled) Text(stringResource(R.string.remove_problem_unsettled), color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
                    if (rs.report.overlaysLeft > 0) Text(stringResource(R.string.remove_problem_overlays, rs.report.overlaysLeft), color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
                    if (!rs.report.overlaysListed) Text(stringResource(R.string.remove_problem_unlisted), modifier = Modifier.padding(top = 8.dp))
                    if (rs.report.filesLeft > 0) Text(stringResource(R.string.remove_problem_files, rs.report.filesLeft), color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
                    if (!rs.localCleared) Text(stringResource(R.string.remove_problem_local), modifier = Modifier.padding(top = 8.dp))
                    Text(stringResource(R.string.remove_steps_title), fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 16.dp))
                    // The SELinux module step only exists on Android 14+ and only when the module is installed.
                    val steps = buildList {
                        if (vm.selinuxModuleInstalled) add(stringResource(R.string.remove_step_selinux))
                        add(stringResource(R.string.remove_step_app))
                        add(stringResource(R.string.remove_step_reboot))
                    }
                    steps.forEachIndexed { i, step ->
                        Text("${i + 1}. $step", modifier = Modifier.padding(top = 6.dp))
                    }
                    Text(stringResource(R.string.remove_steps_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp))
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { vm.dismissRemoveResult() }) { Text(stringResource(android.R.string.ok)) }
            },
        )
    }
    var showLog by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    if (showLog) dev.hfw.ui.components.LogSheet(vm.logLines, vm.logLoading, onRefresh = { vm.loadLog() }, onDismiss = { showLog = false })
    run {
        LazyColumn(
            state = listState,
            modifier = modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 14.dp,
                end = 14.dp,
                top = dev.hfw.ui.components.LocalListTopPadding.current + 6.dp,
                bottom = dev.hfw.ui.components.LocalListBottomPadding.current,
            ),
        ) {
            // ---- appearance ----
            item(key = "appearance") {
                Group(R.string.group_appearance, if (android.os.Build.VERSION.SDK_INT >= 31) 9 else 8) {
                    ChoiceRow(
                        title = stringResource(R.string.set_theme),
                        options = listOf(
                            stringResource(R.string.theme_system),
                            stringResource(R.string.theme_light),
                            stringResource(R.string.theme_dark),
                        ),
                        selected = vm.themeMode.ordinal,
                        onSelect = { vm.themeMode = ThemeMode.entries[it] },
                    )
                    if (android.os.Build.VERSION.SDK_INT >= 31) {
                    SwitchRow(
                        icon = Icons.Rounded.AutoAwesome,
                        title = stringResource(R.string.set_dynamic),
                        subtitle = stringResource(R.string.set_dynamic_sub),
                        checked = vm.dynamicColor,
                        onChange = { vm.dynamicColor = it },
                    )
                    }
                    SwitchRow(
                        icon = Icons.Rounded.DarkMode,
                        title = stringResource(R.string.set_amoled),
                        subtitle = stringResource(R.string.set_amoled_sub),
                        checked = vm.amoled,
                        onChange = { vm.amoled = it },
                    )
                    SliderRow(
                        icon = Icons.Rounded.FormatSize,
                        title = stringResource(R.string.set_scale),
                        valueText = "${(vm.uiScale * 100).roundToInt()}%",
                        value = vm.uiScale,
                        onChange = { vm.uiScale = (it * 20).roundToInt() / 20f },
                    )
                    PaletteRow(vm)
                    AppIconRow(vm)
                    SwitchRow(
                        icon = Icons.Rounded.Layers,
                        title = stringResource(R.string.set_reduce_motion),
                        subtitle = stringResource(R.string.set_reduce_motion_sub),
                        checked = vm.reduceMotion,
                        onChange = { vm.reduceMotion = it },
                    )
                    ChoiceRow(
                        title = stringResource(R.string.set_navbar),
                        options = listOf(stringResource(R.string.navbar_wide), stringResource(R.string.navbar_compact)),
                        selected = vm.navStyle,
                        onSelect = { vm.navStyle = it },
                    )
                    LanguageRow(vm)
                }
            }

            // ---- icons ----
            item(key = "icons") {
                Group(if (Caps.icon) R.string.group_icons else R.string.group_launcher, if (Caps.icon) 3 else 2) {
                    if (Caps.icon) {
                        ChoiceRow(
                            title = stringResource(R.string.set_icon_size),
                            options = IconSize.entries.map { "${it.px} px" },
                            selected = vm.iconSize.ordinal,
                            onSelect = { vm.iconSize = IconSize.entries[it] },
                        )
                    }
                    InfoRow(
                        icon = Icons.Rounded.Refresh,
                        title = stringResource(R.string.set_refresh),
                        subtitle = stringResource(R.string.set_refresh_sub),
                        ok = true,
                        onClick = { vm.refreshLaunchers() },
                    )
                    InfoRow(
                        icon = Icons.Rounded.Refresh,
                        title = stringResource(R.string.set_clear_launcher_cache),
                        subtitle = dev.hfw.app.LauncherCache.lastResult.collectAsState().value.let { r ->
                            if (r.isEmpty()) stringResource(R.string.set_clear_launcher_cache_sub) else "${stringResource(R.string.set_clear_launcher_cache_sub)}\n$r"
                        },
                        ok = true,
                        onClick = { vm.wipeLauncherIconCache() },
                    )
                }
            }

            // ---- hiding ----
            if (Caps.hide) item(key = "hiding") {
                Group(R.string.group_hiding, 2) {
                    SwitchRow(
                        icon = Icons.Rounded.Extension,
                        title = stringResource(R.string.set_auto_modules),
                        subtitle = stringResource(R.string.set_auto_modules_sub),
                        checked = vm.autoHideModules,
                        onChange = { vm.autoHideModules = it },
                    )
                    SwitchRow(
                        icon = Icons.Rounded.Layers,
                        title = stringResource(R.string.set_auto_clones),
                        subtitle = stringResource(R.string.set_auto_clones_sub),
                        checked = vm.autoHideClones,
                        onChange = { vm.autoHideClones = it },
                    )
                }
            }

            // ---- advanced (hide scope) ----
            if (Caps.hide) item(key = "advanced") {
                Group(R.string.group_advanced, if (vm.advancedMode) 9 else 1) {
                    SwitchRow(
                        icon = Icons.Rounded.Tune,
                        title = stringResource(R.string.set_advanced),
                        subtitle = stringResource(R.string.set_advanced_sub),
                        checked = vm.advancedMode,
                        onChange = { vm.advancedMode = it },
                    )
                    if (vm.advancedMode) {
                        Text(
                            stringResource(R.string.scope_global_sub),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                        SwitchRow(Icons.Rounded.Home, stringResource(R.string.scope_launcher), stringResource(R.string.scope_launcher_sub), vm.hideLauncher, { vm.hideLauncher = it })
                        SwitchRow(Icons.Rounded.Search, stringResource(R.string.scope_suggestions), stringResource(R.string.scope_suggestions_sub), vm.hideSuggestions, { vm.hideSuggestions = it })
                        SwitchRow(Icons.AutoMirrored.Rounded.OpenInNew, stringResource(R.string.scope_chooser), stringResource(R.string.scope_chooser_sub), vm.hideIntentChooser, { vm.hideIntentChooser = it })
                        SwitchRow(Icons.Rounded.Bolt, stringResource(R.string.scope_shortcuts), stringResource(R.string.scope_shortcuts_sub), vm.hideShortcuts, { vm.hideShortcuts = it })
                        SwitchRow(Icons.Rounded.Tune, stringResource(R.string.scope_shortcut_configs), stringResource(R.string.scope_shortcut_configs_sub), vm.hideShortcutConfigs, { vm.hideShortcutConfigs = it })
                        SwitchRow(Icons.Rounded.Share, stringResource(R.string.scope_share_targets), stringResource(R.string.scope_share_targets_sub), vm.hideShareTargets, { vm.hideShareTargets = it })
                        SwitchRow(Icons.Rounded.Widgets, stringResource(R.string.scope_widgets), stringResource(R.string.scope_widgets_sub), vm.hideWidgets, { vm.hideWidgets = it })
                        SwitchRow(Icons.Rounded.NotificationsOff, stringResource(R.string.scope_notifications), stringResource(R.string.scope_notifications_sub), vm.hideNotifications, { vm.hideNotifications = it })
                    }
                }
            }

            // ---- scope ----
            item(key = "scope") {
                val showUpdate = vm.updateState != UpdateState.UNKNOWN
                Group(R.string.group_scope, (if (Caps.icon) 4 else 2) + (if (showUpdate) 1 else 0)) {
                    if (showUpdate) UpdateStatusRow(vm.updateState)
                    val scopeActive = vm.link == dev.hfw.app.Syncer.Link.ONLINE && !vm.hookRemoved
                    val scopeSub = when {
                        vm.hookRemoved -> stringResource(R.string.scope_inactive_sub)
                        vm.link == dev.hfw.app.Syncer.Link.UNKNOWN -> stringResource(R.string.hook_row_checking)
                        scopeActive -> stringResource(R.string.scope_system_sub)
                        else -> stringResource(R.string.scope_inactive_sub)
                    }
                    InfoRow(Icons.Rounded.Tune, stringResource(R.string.scope_system_name), scopeSub, scopeActive, failIcon = Icons.Rounded.Warning)
                    InfoRow(Icons.Rounded.Tune, stringResource(R.string.scope_android_name), if (scopeActive) stringResource(R.string.scope_android_sub) else scopeSub, scopeActive, failIcon = Icons.Rounded.Warning)
                    if (Caps.icon) {
                        val probe = vm.iconProbe
                        val testedTime = if (probe != null && probe.ts > 0L) {
                            android.text.format.DateUtils.getRelativeTimeSpanString(probe.ts, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS).toString()
                        } else {
                            stringResource(R.string.icon_test_state_unknown)
                        }
                        val sub = when {
                            vm.moduleRebootPending -> stringResource(R.string.icon_health_update_reboot)
                            vm.moduleUpdateAvailable -> stringResource(
                                R.string.icon_health_update_available,
                                vm.activeSepolicyVersion,
                                BuildConfig.BUNDLED_MODULE_VERSION,
                            )
                            vm.iconHealth == IconHealth.WORKING -> stringResource(R.string.icon_health_working, testedTime)
                            vm.iconHealth == IconHealth.MODULE_MISSING -> stringResource(R.string.icon_health_missing)
                            vm.iconHealth == IconHealth.REBOOT_NEEDED -> stringResource(R.string.icon_health_reboot)
                            vm.iconHealth == IconHealth.INSTALLED_INEFFECTIVE -> stringResource(R.string.icon_health_ineffective)
                            vm.iconHealth == IconHealth.FAILED_OTHER -> stringResource(R.string.icon_health_failed, probe?.detail?.ifEmpty { null } ?: "error")
                            else -> stringResource(R.string.icon_health_unknown)
                        }
                        InfoRow(
                            icon = Icons.Rounded.Security,
                            title = stringResource(R.string.status_selinux),
                            subtitle = sub,
                            ok = vm.iconHealth == IconHealth.WORKING && !vm.moduleUpdateAvailable && !vm.moduleRebootPending,
                            onClick = {
                                when {
                                    vm.moduleRebootPending -> showRebootInfo = true
                                    vm.moduleUpdateAvailable || vm.iconHealth == IconHealth.MODULE_MISSING || vm.iconHealth == IconHealth.UNKNOWN -> onShowModule()
                                    vm.iconHealth == IconHealth.REBOOT_NEEDED -> showRebootInfo = true
                                    vm.iconHealth != IconHealth.UNSUPPORTED -> showIconDetails = true
                                }
                            },
                        )
                        // always available, so the module can be installed, reinstalled or shared whatever the status says
                        InfoRow(
                            icon = Icons.Rounded.Download,
                            title = stringResource(R.string.module_export_title),
                            subtitle = stringResource(R.string.module_export_sub, BuildConfig.BUNDLED_MODULE_VERSION),
                            ok = false,
                            onClick = onExportModule,
                        )
                    }
                }
            }

            // ---- diagnostics ----
            item(key = "diagnostics") {
                Group(R.string.group_diag, 3) {
                    val loaded = vm.hookLoadedAt
                    val hookSub = when {
                        vm.hookRemoved -> stringResource(R.string.hook_row_removed)
                        vm.link == dev.hfw.app.Syncer.Link.UNKNOWN -> stringResource(R.string.hook_row_checking)
                        vm.link != dev.hfw.app.Syncer.Link.ONLINE -> stringResource(R.string.hook_row_offline)
                        loaded > 0L -> stringResource(
                            R.string.hook_row_loaded,
                            java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(loaded)),
                            vm.hooksOk,
                        )
                        else -> stringResource(R.string.hook_row_loaded_unknown, vm.hooksOk)
                    }
                    InfoRow(
                        icon = Icons.Rounded.Bolt,
                        title = stringResource(R.string.hook_row_title),
                        subtitle = hookSub,
                        ok = vm.link == dev.hfw.app.Syncer.Link.ONLINE && vm.hooksProblems == 0 && !vm.hookRemoved,
                        onClick = { vm.refresh() },
                    )
                    InfoRow(
                        icon = Icons.Rounded.Refresh,
                        title = stringResource(R.string.set_sync),
                        subtitle = stringResource(R.string.set_sync_sub),
                        ok = vm.link == dev.hfw.app.Syncer.Link.ONLINE && vm.pending == 0,
                        onClick = { vm.refresh() },
                    )
                    InfoRow(
                        icon = Icons.Rounded.Info,
                        title = stringResource(R.string.set_log),
                        subtitle = stringResource(R.string.set_log_sub),
                        ok = true,
                        onClick = { vm.loadLog(); showLog = true },
                    )
                }
            }

            // ---- backup ----
            item(key = "backup") {
                Group(R.string.group_backup, 2) {
                    InfoRow(
                        icon = Icons.Rounded.Upload,
                        title = stringResource(R.string.backup_export),
                        subtitle = stringResource(R.string.backup_export_sub),
                        ok = true,
                        onClick = { exportLauncher.launch("${dev.hfw.Identity.APP_NAME}-backup.zip") },
                        chevron = true,
                    )
                    InfoRow(
                        icon = Icons.Rounded.Download,
                        title = stringResource(R.string.backup_import),
                        subtitle = stringResource(R.string.backup_import_sub),
                        ok = true,
                        onClick = { confirmImport = true },
                        chevron = true,
                    )
                }
            }

            // ---- remove module ----
            item(key = "remove") {
                Group(R.string.group_remove, 1) {
                    DangerRow(
                        icon = Icons.Rounded.Warning,
                        title = stringResource(R.string.remove_title),
                        subtitle = stringResource(if (vm.hookRemoved) R.string.remove_sub_done else R.string.remove_sub),
                        enabled = vm.link == dev.hfw.app.Syncer.Link.ONLINE && !vm.hookRemoved,
                        onClick = { removeStep = 1 },
                    )
                }
            }

            // ---- about ----
            item(key = "about") {
                // Plain centred footer: app version and source link.
                val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
                val muted = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                Column(
                    Modifier.fillMaxWidth().padding(top = 28.dp, bottom = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        "${stringResource(R.string.about_app)} ${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = muted,
                    )
                    Text(
                        stringResource(R.string.about_source),
                        style = MaterialTheme.typography.bodyMedium,
                        color = muted,
                        modifier = Modifier
                            .padding(top = 4.dp)
                            .clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                            .clickable { runCatching { uriHandler.openUri("https://github.com/everyoneexe/HFW") } }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
    if (showRebootInfo) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showRebootInfo = false },
            title = { Text(stringResource(R.string.status_selinux)) },
            text = { Text(stringResource(if (vm.moduleRebootPending) R.string.icon_details_update_reboot_msg else R.string.icon_details_reboot_msg)) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { showRebootInfo = false }) {
                    Text(stringResource(android.R.string.ok))
                }
            },
        )
    }
    if (showIconDetails) {
        val probe = vm.iconProbe
        val context = androidx.compose.ui.platform.LocalContext.current
        val stateLine = stringResource(R.string.icon_details_state, vm.iconHealth.name)
        val detailsText = if (probe == null) {
            stateLine
        } else {
            val modeText = stringResource(if (probe.enforcing) R.string.icon_details_selinux_enforcing else R.string.icon_details_selinux_permissive)
            val markerText = if (probe.markerPresent) {
                stringResource(R.string.icon_details_marker_present, probe.markerVersion)
            } else {
                stringResource(R.string.icon_details_marker_absent)
            }
            val causeLine = stringResource(R.string.icon_details_cause, probe.cause)
            val selinuxLine = stringResource(R.string.icon_details_selinux, modeText)
            val markerLine = stringResource(R.string.icon_details_marker, markerText)
            val bootLine = stringResource(R.string.icon_details_boot, probe.boot)
            val testedLine = if (probe.ts > 0L) {
                stringResource(R.string.icon_details_tested, java.text.DateFormat.getDateTimeInstance().format(java.util.Date(probe.ts)))
            } else {
                null
            }
            val detailLine = if (probe.detail.isNotEmpty()) stringResource(R.string.icon_details_detail, probe.detail) else null
            listOfNotNull(stateLine, causeLine, selinuxLine, markerLine, bootLine, testedLine, detailLine).joinToString("\n")
        }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showIconDetails = false },
            title = { Text(stringResource(R.string.icon_details_title)) },
            text = {
                Text(
                    text = detailsText,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                        cm?.setPrimaryClip(android.content.ClipData.newPlainText("HFW Icon Health", detailsText))
                        android.widget.Toast.makeText(context, context.getString(R.string.icon_details_copied), android.widget.Toast.LENGTH_SHORT).show()
                        showIconDetails = false
                    },
                ) { Text(stringResource(R.string.icon_details_copy)) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { showIconDetails = false }) {
                    Text(stringResource(android.R.string.ok))
                }
            },
        )
    }
}

// ---------------------------------------------------------------------------------------
// building blocks

/** A titled stack of small boxes, one per setting, cut from one block (see [segmentShape]). [count] = number of rows. */
@Composable
private fun Group(titleRes: Int, count: Int, content: @Composable ColumnScope.() -> Unit) {
    val segments = remember(count) { SegmentCounter(count) }
    Column(Modifier.fillMaxWidth()) {
        SectionTitle(stringResource(titleRes))
        CompositionLocalProvider(LocalSegments provides segments) {
            Column(
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(3.dp),
                content = content,
            )
        }
    }
}

/** One setting: a box whose corners come from its position in the group. */
@Composable
private fun RowCard(onClick: (() -> Unit)? = null, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val segments = LocalSegments.current
    val shape = remember(segments) { segments?.let { segmentShape(it.take(), it.count) } ?: RoundedCornerShape(24.dp) }
    val color = MaterialTheme.colorScheme.surfaceContainerHigh
    if (onClick != null) {
        Surface(onClick = onClick, shape = shape, color = color, modifier = modifier.fillMaxWidth(), content = content)
    } else {
        Surface(shape = shape, color = color, modifier = Modifier.fillMaxWidth().clip(shape).then(modifier), content = content)
    }
}

/** Row with leading/trailing content centered against the whole text block (ListItem pins them to the top). */
@Composable
private fun SettingItem(
    leadingContent: @Composable () -> Unit,
    headlineContent: @Composable () -> Unit,
    supportingContent: (@Composable () -> Unit)? = null,
    trailingContent: @Composable () -> Unit,
) {
    androidx.compose.foundation.layout.Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        leadingContent()
        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            ProvideTextStyle(MaterialTheme.typography.bodyLarge) { headlineContent() }
            if (supportingContent != null) {
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) {
                    ProvideTextStyle(MaterialTheme.typography.bodyMedium) { supportingContent() }
                }
            }
        }
        trailingContent()
    }
}

@Composable
private fun RowIcon(icon: ImageVector) {
    Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface)
}

@Composable
private fun SwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    RowCard(
        modifier = Modifier.toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
    ) {
        SettingItem(
            leadingContent = { RowIcon(icon) },
            headlineContent = { Text(title, fontWeight = FontWeight.Medium) },
            supportingContent = if (subtitle != null) {
                { Text(subtitle) }
            } else {
                null
            },
            trailingContent = { Switch(checked = checked, onCheckedChange = null, enabled = enabled) },
        )
    }
}

@Composable
private fun UpdateStatusRow(state: UpdateState) {
    val sub = stringResource(
        when (state) {
            UpdateState.CURRENT -> R.string.update_current
            UpdateState.APPLYING -> R.string.update_applying
            UpdateState.FAILED -> R.string.update_failed_reload
            UpdateState.RESTART_NEEDED -> R.string.update_restart_no_reload
            UpdateState.UNKNOWN -> R.string.update_current
        },
    )
    RowCard {
        SettingItem(
            leadingContent = {
                RowIcon(
                    when (state) {
                        UpdateState.FAILED -> Icons.Rounded.Warning
                        UpdateState.RESTART_NEEDED -> Icons.Rounded.Info
                        else -> Icons.Rounded.Refresh
                    },
                )
            },
            headlineContent = { Text(stringResource(R.string.update_status), fontWeight = FontWeight.Medium) },
            supportingContent = {
                Text(
                    sub,
                    color = if (state == UpdateState.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            trailingContent = {
                when (state) {
                    UpdateState.APPLYING -> androidx.compose.material3.CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                    )
                    UpdateState.CURRENT -> Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    UpdateState.FAILED -> Icon(Icons.Rounded.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                    UpdateState.RESTART_NEEDED -> Icon(Icons.Rounded.Info, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    UpdateState.UNKNOWN -> Unit
                }
            },
        )
    }
}

@Composable
private fun InfoRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    ok: Boolean,
    onClick: (() -> Unit)? = null,
    chevron: Boolean = false,
    failIcon: ImageVector = Icons.Rounded.Download,
) {
    RowCard(onClick = onClick) {
        SettingItem(
            leadingContent = { RowIcon(icon) },
            headlineContent = { Text(title, fontWeight = FontWeight.Medium) },
            supportingContent = { Text(subtitle) },
            trailingContent = {
                if (chevron) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) else Icon(
                    imageVector = if (ok) Icons.Rounded.CheckCircle else failIcon,
                    contentDescription = null,
                    tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
        )
    }
}

/** Like [InfoRow], but the title is in the error colour and the trailing icon is a warning: the one action here that deletes things. */
@Composable
private fun DangerRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    RowCard(onClick = if (enabled) onClick else null) {
        SettingItem(
            leadingContent = { Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.error.copy(alpha = if (enabled) 1f else 0.4f)) },
            headlineContent = {
                Text(title, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.error.copy(alpha = if (enabled) 1f else 0.4f))
            },
            supportingContent = { Text(subtitle) },
            trailingContent = {},
        )
    }
}

@Composable
private fun ChoiceRow(
    title: String,
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    footnote: String? = null,
) {
    RowCard {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                options.forEachIndexed { index, label ->
                    SegmentedButton(
                        selected = index == selected,
                        onClick = { onSelect(index) },
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                    ) { Text(label, maxLines = 1) }
                }
            }
            if (footnote != null) {
                Text(
                    text = footnote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun SliderRow(
    icon: ImageVector,
    title: String,
    valueText: String,
    value: Float,
    onChange: (Float) -> Unit,
) {
    RowCard {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
            androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                RowIcon(icon)
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f).padding(start = 16.dp),
                )
                Text(text = valueText, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            Slider(
                value = value,
                onValueChange = onChange,
                valueRange = 0.8f..1.3f,
                steps = 9,
            )
        }
    }
}

/**
 * Language: always picks inside the app. On Android 13+, supported locales are read from the generated
 * `LocaleConfig` and applied via `LocaleManager`; on Android 12 and below, stored in `Prefs`.
 */
@Composable
private fun LanguageRow(vm: HfwViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var dialog by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    val system = stringResource(R.string.lang_system)
    val selectedTag = if (android.os.Build.VERSION.SDK_INT >= 33) {
        val locales = context.getSystemService(android.app.LocaleManager::class.java)?.applicationLocales
        if (locales == null || locales.isEmpty) "" else locales[0].toLanguageTag()
    } else {
        vm.languageTag
    }
    fun displayNameFor(tag: String): String {
        if (tag.isEmpty()) return system
        val loc = java.util.Locale.forLanguageTag(tag)
        return loc.getDisplayName(loc).replaceFirstChar { c -> c.titlecase(loc) }
    }
    val current = displayNameFor(selectedTag)
    RowCard(onClick = { dialog = true }) {
        SettingItem(
            leadingContent = { RowIcon(Icons.Rounded.Language) },
            headlineContent = { Text(stringResource(R.string.set_language), fontWeight = FontWeight.Medium) },
            supportingContent = { Text(current) },
            trailingContent = {
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            },
        )
    }
    if (dialog) {
        val options = remember(context) {
            val tags = LinkedHashSet<String>()
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                val supported = try {
                    android.app.LocaleConfig(context).supportedLocales
                } catch (_: Throwable) {
                    null
                }
                if (supported != null) {
                    for (i in 0 until supported.size()) {
                        supported[i]?.toLanguageTag()?.takeIf { it.isNotEmpty() }?.let(tags::add)
                    }
                }
            }
            if (tags.isEmpty()) tags.add("en")
            listOf("") + tags.sortedBy { displayNameFor(it).lowercase() }
        }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { dialog = false },
            title = { Text(stringResource(R.string.set_language)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    options.forEach { tag ->
                        val isSelected = if (tag.isEmpty()) {
                            selectedTag.isEmpty()
                        } else {
                            selectedTag.equals(tag, ignoreCase = true)
                        }
                        androidx.compose.foundation.layout.Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    vm.languageTag = tag
                                    if (android.os.Build.VERSION.SDK_INT >= 33) {
                                        val list = if (tag.isEmpty()) {
                                            android.os.LocaleList.getEmptyLocaleList()
                                        } else {
                                            android.os.LocaleList.forLanguageTags(tag)
                                        }
                                        context.getSystemService(android.app.LocaleManager::class.java)?.applicationLocales = list
                                    }
                                    dialog = false
                                }
                                .padding(vertical = 10.dp, horizontal = 4.dp),
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        ) {
                            androidx.compose.material3.RadioButton(selected = isSelected, onClick = null)
                            Text(displayNameFor(tag), modifier = Modifier.padding(start = 12.dp))
                        }
                    }
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { dialog = false }) { Text(stringResource(R.string.protected_cancel)) }
            },
        )
    }
}

/** Palette picker: a sideways-scrolling row of swatches, the last one opens the custom color dialog. */
@Composable
private fun PaletteRow(vm: HfwViewModel) {
    var showCustom by remember { mutableStateOf(false) }
    val palettesInUse = android.os.Build.VERSION.SDK_INT < 31 || !vm.dynamicColor
    RowCard {
        Column(Modifier.padding(vertical = 12.dp)) {
            Text(stringResource(R.string.set_palette), fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 16.dp))
            Text(
                stringResource(R.string.set_palette_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            androidx.compose.foundation.layout.Spacer(Modifier.height(10.dp))
            androidx.compose.foundation.lazy.LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
            ) {
                items(dev.hfw.ui.theme.Palettes.list.size) { i ->
                    val p = dev.hfw.ui.theme.Palettes.list[i]
                    Swatch(dev.hfw.ui.theme.Palettes.swatch(p), vm.palette == i && palettesInUse, true, stringResource(p.nameRes)) { vm.palette = i; vm.dynamicColor = false }
                }
                item {
                    val custom = dev.hfw.ui.theme.Palettes.fromColor(vm.customColor)
                    Swatch(
                        color = dev.hfw.ui.theme.Palettes.swatch(custom),
                        selected = vm.palette == dev.hfw.ui.theme.Palettes.CUSTOM && palettesInUse,
                        enabled = true,
                        description = stringResource(R.string.set_palette_custom),
                        icon = Icons.Rounded.Edit,
                    ) { showCustom = true }
                }
            }
        }
    }
    if (showCustom) {
        ThemeColorSheet(
            initial = vm.customColor,
            onDismiss = { showCustom = false },
            onApply = { vm.customColor = it; vm.palette = dev.hfw.ui.theme.Palettes.CUSTOM; vm.dynamicColor = false; showCustom = false },
        )
    }
}

@Composable
private fun Swatch(
    color: Color,
    selected: Boolean,
    enabled: Boolean,
    description: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    onClick: () -> Unit,
) {
    androidx.compose.foundation.layout.Box(
        Modifier
            .size(40.dp)
            .clip(androidx.compose.foundation.shape.CircleShape)
            .background(color)
            .then(if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, androidx.compose.foundation.shape.CircleShape) else Modifier)
            .semantics {
                contentDescription = description
                semanticsSelected = selected
            }
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (selected && icon == null) Icon(Icons.Rounded.CheckCircle, null, tint = Color.White, modifier = Modifier.size(20.dp))
        if (icon != null) Icon(icon, null, tint = Color.White, modifier = Modifier.size(18.dp))
    }
}

/** Shared bottom-sheet frame for the color / icon pickers: title, scrolling content, Cancel + Apply. */
@Composable
private fun PickerSheet(
    title: String,
    onDismiss: () -> Unit,
    onApply: () -> Unit,
    applyEnabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    androidx.compose.material3.ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 24.dp, vertical = 8.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(14.dp))
            // The sheet is its own block: settings-group segment corners must not leak into it.
            CompositionLocalProvider(LocalSegments provides null) {
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) { content() }
            }
            Spacer(Modifier.height(16.dp))
            androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                androidx.compose.material3.OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.protected_cancel))
                }
                androidx.compose.material3.Button(onClick = onApply, enabled = applyEnabled, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.custom_apply))
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun ThemeColorSheet(initial: Int, onDismiss: () -> Unit, onApply: (Int) -> Unit) {
    var color by remember { mutableStateOf(initial) }
    var hexValid by remember { mutableStateOf(true) }
    PickerSheet(
        title = stringResource(R.string.set_palette_custom),
        onDismiss = onDismiss,
        onApply = { onApply(color) },
        applyEnabled = hexValid,
    ) {
        dev.hfw.ui.components.HfwColorPicker(color = initial, onColor = { color = it }, onValidChange = { hexValid = it })
    }
}

@Composable
private fun AppIconPreset.label(): String = stringResource(
    when (this) {
        AppIconPreset.DEFAULT -> R.string.icon_preset_default
        AppIconPreset.DARK -> R.string.icon_preset_dark
        AppIconPreset.PINK -> R.string.icon_preset_pink
        AppIconPreset.BLUE -> R.string.icon_preset_blue
        AppIconPreset.GREEN -> R.string.icon_preset_green
        AppIconPreset.AMBER -> R.string.icon_preset_amber
        AppIconPreset.CUSTOM -> R.string.icon_preset_custom
    },
)

@Composable
private fun HfwIconPreview(bg: Int, outline: Int, fill: Int, sizeDp: Int) {
    val glyph = remember { androidx.compose.ui.graphics.vector.PathParser().parsePathString(dev.hfw.ui.components.HfwGlyph.PATH).toPath() }
    val mod = Modifier
        .size(sizeDp.dp)
        .clip(RoundedCornerShape((sizeDp * 0.28f).dp))
        .background(if ((bg ushr 24) == 0) MaterialTheme.colorScheme.surfaceVariant else Color(bg))
    androidx.compose.foundation.Canvas(mod) {
        val k = size.minDimension / 72f
        withTransform({
            scale(k, k, androidx.compose.ui.geometry.Offset.Zero)
            translate(-18f, -18f)
        }) {
            drawPath(glyph, Color(outline), style = androidx.compose.ui.graphics.drawscope.Fill)
            drawPath(
                glyph, Color(outline),
                style = androidx.compose.ui.graphics.drawscope.Stroke(
                    width = 6f,
                    cap = androidx.compose.ui.graphics.StrokeCap.Round,
                    join = androidx.compose.ui.graphics.StrokeJoin.Round,
                ),
            )
            drawPath(glyph, Color(fill), style = androidx.compose.ui.graphics.drawscope.Fill)
        }
    }
}

@Composable
private fun AppIconRow(vm: HfwViewModel) {
    var showPicker by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var showCustom by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var customNoBg by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val cur = vm.appIconPreset
    val noBg = vm.appIconNoBg
    val (pBg, pOut, pFill) = if (cur == AppIconPreset.CUSTOM) {
        Triple(vm.customIconBg, vm.customIconOutline, vm.customIconFill)
    } else {
        Triple(if (noBg) 0x00000000 else cur.bg, cur.outline, cur.fill)
    }
    RowCard(onClick = { showPicker = true }) {
        SettingItem(
            leadingContent = { HfwIconPreview(pBg, pOut, pFill, 32) },
            headlineContent = { Text(stringResource(R.string.set_app_icon), fontWeight = FontWeight.Medium) },
            supportingContent = { Text(cur.label()) },
            trailingContent = {
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            },
        )
    }
    if (showPicker) {
        val presets = if (Caps.icon) AppIconPreset.entries else AppIconPreset.entries.filter { it != AppIconPreset.CUSTOM }
        var selectedPreset by remember { mutableStateOf(cur) }
        var selectedNoBg by remember {
            mutableStateOf(if (cur == AppIconPreset.CUSTOM) (vm.customIconBg ushr 24) == 0 else noBg)
        }
        PickerSheet(
            title = stringResource(R.string.set_app_icon),
            onDismiss = { showPicker = false },
            onApply = {
                showPicker = false
                if (selectedPreset == AppIconPreset.CUSTOM) {
                    customNoBg = selectedNoBg
                    showCustom = true
                } else {
                    vm.setAppIconPreset(selectedPreset, selectedNoBg)
                }
            },
        ) {
            presets.forEach { preset ->
                if (preset == AppIconPreset.CUSTOM) {
                    val customBg = when {
                        selectedNoBg -> 0x00000000
                        (vm.customIconBg ushr 24) == 0 -> AppIconPreset.DEFAULT.bg
                        else -> vm.customIconBg
                    }
                    IconChoiceRow(
                        selected = selectedPreset == AppIconPreset.CUSTOM,
                        label = preset.label(),
                        onClick = {
                            customNoBg = selectedNoBg
                            showPicker = false
                            showCustom = true
                        },
                        trailing = {
                            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        },
                        preview = { HfwIconPreview(customBg, vm.customIconOutline, vm.customIconFill, 40) },
                    )
                } else {
                    IconChoiceRow(
                        selected = selectedPreset == preset,
                        label = preset.label(),
                        onClick = { selectedPreset = preset },
                        trailing = {
                            if (selectedPreset == preset) Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface)
                        },
                        preview = { HfwIconPreview(if (selectedNoBg) 0x00000000 else preset.bg, preset.outline, preset.fill, 40) },
                    )
                }
            }
            SwitchRow(
                icon = Icons.Rounded.Layers,
                title = stringResource(R.string.icon_transparent_bg),
                subtitle = null,
                checked = selectedNoBg,
                onChange = { selectedNoBg = it },
            )
        }
    }
    if (showCustom) {
        CustomAppIconSheet(vm = vm, transparentBg = customNoBg, onDismiss = { showCustom = false })
    }
}

@Composable
private fun IconChoiceRow(
    selected: Boolean,
    label: String,
    onClick: () -> Unit,
    trailing: @Composable () -> Unit,
    preview: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(24.dp),
        // selected: the normal row color with a light wash of the primary color (never a heavy dark fill)
        color = if (selected) androidx.compose.ui.graphics.lerp(cs.surfaceContainerHigh, cs.primary, 0.14f) else cs.surfaceContainerHigh,
        contentColor = cs.onSurface,
        modifier = Modifier.fillMaxWidth().semantics { semanticsSelected = selected },
    ) {
        androidx.compose.foundation.layout.Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            preview()
            Text(label, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f).padding(horizontal = 16.dp))
            trailing()
        }
    }
}

@Composable
private fun CustomAppIconSheet(vm: HfwViewModel, transparentBg: Boolean, onDismiss: () -> Unit) {
    var slot by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(0) } // 0=bg, 1=outline, 2=text
    var bg by androidx.compose.runtime.saveable.rememberSaveable {
        mutableStateOf(if ((vm.customIconBg ushr 24) == 0) AppIconPreset.DEFAULT.bg else vm.customIconBg)
    }
    var outline by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(vm.customIconOutline) }
    var fill by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(vm.customIconFill) }
    val effectiveBg = if (transparentBg) 0x00000000 else bg
    var hexValid by remember { mutableStateOf(true) }

    PickerSheet(
        title = stringResource(R.string.icon_preset_custom),
        applyEnabled = hexValid,
        onDismiss = onDismiss,
        onApply = {
            vm.applyCustomAppIcon(effectiveBg, outline, fill)
            onDismiss()
        },
    ) {
        androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            HfwIconPreview(effectiveBg, outline, fill, 72)
        }
        val slotLabels = listOf(R.string.icon_custom_bg, R.string.icon_custom_outline, R.string.icon_custom_text)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            slotLabels.forEachIndexed { idx, res ->
                SegmentedButton(
                    selected = slot == idx,
                    onClick = { slot = idx },
                    shape = SegmentedButtonDefaults.itemShape(index = idx, count = slotLabels.size),
                    icon = {}, // no check mark: keeps the label exactly centered
                ) { Text(stringResource(res), maxLines = 1, textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
            }
        }
        if (slot == 0 && transparentBg) {
            Text(
                stringResource(R.string.icon_bg_transparent_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            androidx.compose.runtime.key(slot) {
                dev.hfw.ui.components.HfwColorPicker(
                    onValidChange = { hexValid = it },
                    color = when (slot) { 0 -> bg; 1 -> outline; else -> fill },
                    onColor = { c ->
                        when (slot) {
                            0 -> bg = c
                            1 -> outline = c
                            else -> fill = c
                        }
                    },
                )
            }
        }
    }
}
