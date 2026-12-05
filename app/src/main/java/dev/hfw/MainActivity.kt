package dev.hfw

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import android.content.Context
import dev.hfw.app.Services
import dev.hfw.ui.HfwApp
import dev.hfw.ui.theme.HfwTheme
import dev.hfw.ui.theme.resolveDarkTheme

class MainActivity : ComponentActivity() {
    private val vm: HfwViewModel by viewModels()

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(Services.get(newBase).prefs.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val dark = resolveDarkTheme(vm.themeMode)
            if (android.os.Build.VERSION.SDK_INT < 33) {
                val startLanguage = remember { vm.languageTag }
                LaunchedEffect(vm.languageTag) { if (vm.languageTag != startLanguage) recreate() }
            }
            LaunchedEffect(Unit) { vm.requestSync() }
            DisposableEffect(dark) {
                this@MainActivity.enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
                    navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
                )
                onDispose { }
            }
            HfwTheme(
                themeMode = vm.themeMode,
                dynamicColor = vm.dynamicColor,
                amoled = vm.amoled,
                palette = vm.palette,
                customColor = vm.customColor,
                reduceMotion = vm.reduceMotion,
                uiScale = vm.uiScale,
            ) {
                HfwApp(vm)
            }
        }
    }
}
