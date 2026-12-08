package com.havenapp.fipsnode

import android.Manifest
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.havenapp.fipsnode.ui.AdvancedScreen
import com.havenapp.fipsnode.ui.FipsColors
import com.havenapp.fipsnode.ui.FipsTheme
import com.havenapp.fipsnode.ui.HomeScreen
import com.havenapp.fipsnode.ui.NodeKeyScreen

class MainActivity : ComponentActivity() {

    private val vpnConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == RESULT_OK) FipsVpnService.start(this)
    }
    private val notifyPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    private enum class Page { HOME, ADVANCED, KEY }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent {
            FipsTheme {
                var page by remember { mutableStateOf(Page.HOME) }
                BackHandler(enabled = page != Page.HOME) { page = if (page == Page.KEY) Page.ADVANCED else Page.HOME }
                Surface(Modifier.fillMaxSize(), color = FipsColors.page) {
                    when (page) {
                        Page.HOME -> HomeScreen(onToggle = ::toggle, onAdvanced = { page = Page.ADVANCED })
                        Page.ADVANCED -> AdvancedScreen(onBack = { page = Page.HOME }, onNodeKey = { page = Page.KEY })
                        Page.KEY -> NodeKeyScreen(onBack = { page = Page.ADVANCED })
                    }
                }
            }
        }
    }

    private fun toggle(on: Boolean) {
        if (!on) return FipsVpnService.stop(this)
        val consent = VpnService.prepare(this)
        if (consent != null) vpnConsent.launch(consent) else FipsVpnService.start(this)
    }
}
