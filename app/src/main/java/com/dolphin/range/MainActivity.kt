package com.dolphin.range

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import com.dolphin.range.overlay.OverlayService
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.dolphin.range.core.AppCore
import com.dolphin.range.ui.AppRoot
import com.dolphin.range.ui.theme.DolphinTheme

class MainActivity : ComponentActivity() {
    private lateinit var core: AppCore

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        core = (application as DolphinApp).core
        setContent {
            DolphinTheme {
                AppRoot(core)
            }
        }

        requestPermissions()
    }

    override fun onResume() {
        super.onResume()
        // 回到 App 时先藏起浮窗，避免它盖在自己的界面上；离开 App 再恢复。
        OverlayService.setVisibleForApp(this, hidden = true)
    }

    override fun onPause() {
        OverlayService.setVisibleForApp(this, hidden = false)
        super.onPause()
    }

    private fun requestPermissions() {
        val bluetooth = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN
            )
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        val permissions = buildList {
            addAll(bluetooth)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        val missing = permissions.any {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing) permissionLauncher.launch(permissions.toTypedArray())
    }
}
