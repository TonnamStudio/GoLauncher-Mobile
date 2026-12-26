package com.tonnamstudio.golauncher

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.tonnamstudio.golauncher.ui.GoDarkBg
import com.tonnamstudio.golauncher.ui.GoLauncherApp
import com.tonnamstudio.golauncher.ui.GoLauncherTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Request highest supported display refresh rate (90Hz / 120Hz / 144Hz) for ultra-fluid UI
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            @Suppress("DEPRECATION")
            val modes = windowManager.defaultDisplay.supportedModes
            val fastest = modes.maxByOrNull { it.refreshRate }
            if (fastest != null) {
                window.attributes = window.attributes.apply {
                    preferredDisplayModeId = fastest.modeId
                }
            }
        }

        setContent {
            GoLauncherTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = GoDarkBg
                ) {
                    GoLauncherApp()
                }
            }
        }
    }
}
