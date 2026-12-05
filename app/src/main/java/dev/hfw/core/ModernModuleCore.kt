package dev.hfw.core

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface


/** The lifecycle and methods shared by the real API 101 and 102 module entries. */
abstract class ModernModuleCore : XposedModule() {
    @Volatile
    private var systemServerClassLoader: ClassLoader? = null

    @Volatile
    private var processName: String = ""

    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        processName = param.processName
        log(android.util.Log.INFO, TAG, "Modern module loaded in ${param.processName}; API ${apiVersion}")
        Runtime.apiVersion = apiVersion
        initializeOptionalLayer(this)
    }

    override fun onSystemServerStarting(param: XposedModuleInterface.SystemServerStartingParam) {
        systemServerClassLoader = param.classLoader
        try {
            LauncherHook.install(param.classLoader, ModernHookBackend(this, LinkedHashMap()))
        } catch (t: Throwable) {
            log(android.util.Log.ERROR, dev.hfw.Identity.TAG, "Failed to install LauncherHook on startup", t)
        }
    }

    /**
     * Android 8-13 custom icons are drawn by the app that shows them (launcher, Settings, ...), see [IconClient]. This runs
     * in every process the user added to the module's scope. onPackageReady, not onPackageLoaded: the latter is Android 10+.
     */
    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        android.util.Log.i("HFW-ICON", "onPackageReady pkg=${param.packageName} proc=$processName legacyActive=${LegacyIcons.active}") // DEBUG
        if (!LegacyIcons.active) return
        if (processName == "system_server" || param.packageName == "android" || param.packageName == dev.hfw.Identity.PACKAGE) return
        try {
            IconClient.install(ModernHookBackend(this, LinkedHashMap()))
        } catch (t: Throwable) {
            log(android.util.Log.ERROR, dev.hfw.Identity.TAG, "Failed to install IconClient in ${param.packageName}", t)
        }
    }

    protected open fun initializeOptionalLayer(module: ModernModuleCore) = Unit

    internal fun reinstallAfterHotReload(
        classLoader: ClassLoader? = null,
        fallbackHandles: MutableMap<java.lang.reflect.Executable, HookHandle> = LinkedHashMap()
    ): Boolean {
        val loader = classLoader ?: requireSystemServerClassLoader()
        return LauncherHook.install(loader, ModernHookBackend(this, fallbackHandles))
    }

    internal fun requireSystemServerClassLoader(): ClassLoader =
        systemServerClassLoader
            ?: Thread.currentThread().contextClassLoader
            ?: ClassLoader.getSystemClassLoader()

    internal fun resumeAfterHotReload() {
        LauncherHook.resumeAfterHotReload()
    }

    companion object {
        private const val TAG = dev.hfw.Identity.TAG

        internal fun invokeHookCallback(
            chain: XposedInterface.Chain,
            callback: HookCallback
        ): Any? {
            val arguments = ChainArguments(chain.args, chain.executable)
            val shared = HookParam(chain.thisObject, arguments) {
                chain.proceed(arguments.toTypedArray())
            }
            callback.before(shared)
            if (!shared.hasResult) {
                val originalResult = chain.proceed(arguments.toTypedArray())
                shared.result = originalResult
            }
            callback.after(shared)
            return shared.result
        }
    }
}
