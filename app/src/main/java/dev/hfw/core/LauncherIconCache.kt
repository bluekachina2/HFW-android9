package dev.hfw.core

/** Superseded by dev.hfw.app.LauncherCache (runs in the app process). Kept as a no-op so older call sites still compile. */
internal object LauncherIconCache {
    fun wipeAsync() = Unit
}
