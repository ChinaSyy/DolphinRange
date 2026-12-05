package com.dolphin.range.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dolphin.range.core.AppCore
import com.dolphin.range.overlay.OverlayService

/** 浮窗开关的当前状态与操作，供首页和设置页共用。 */
data class OverlayToggle(
    val enabled: Boolean,
    val canShow: Boolean,
    val onEnable: () -> Unit,
    val onDisable: () -> Unit
)

/**
 * 统一的浮窗开关逻辑：
 * 1. 没有「显示在其他应用上层」权限时，先跳到系统授权页；
 * 2. Android 13+ 顺带申请通知权限（前台服务需要）；
 * 3. 都就绪后写入设置，由 AppCore 负责启停服务。
 */
@Composable
fun rememberOverlayToggle(core: AppCore): OverlayToggle {
    val context = LocalContext.current
    val state by core.state.collectAsStateWithLifecycle()
    var canShow by remember { mutableStateOf(OverlayService.canShow(context)) }

    val overlayPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        canShow = OverlayService.canShow(context)
        if (canShow) core.updateSettings { it.copy(overlayEnabled = true) }
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        // 通知被拒也不影响浮窗本身，只是前台服务通知不显示。
        core.updateSettings { it.copy(overlayEnabled = true) }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                canShow = OverlayService.canShow(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    return OverlayToggle(
        enabled = state.settings.overlayEnabled && canShow,
        canShow = canShow,
        onEnable = {
            if (!Settings.canDrawOverlays(context)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                )
                runCatching { overlayPermissionLauncher.launch(intent) }
            } else if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                canShow = true
                core.updateSettings { it.copy(overlayEnabled = true) }
            }
        },
        onDisable = { core.updateSettings { it.copy(overlayEnabled = false) } }
    )
}
