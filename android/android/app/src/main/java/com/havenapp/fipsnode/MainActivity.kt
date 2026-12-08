package com.havenapp.fipsnode

import android.Manifest
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import com.havenapp.fipsnode.node.Node
import com.havenapp.fipsnode.ui.AdvancedScreen
import com.havenapp.fipsnode.ui.FipsNodeTheme
import com.havenapp.fipsnode.ui.HomeScreen
import com.havenapp.fipsnode.ui.NodeKeyScreen

class MainActivity : ComponentActivity() {

    private val askVpn = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == RESULT_OK) start()
    }
    private val askNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    private enum class Screen { HOME, ADVANCED, NODE_KEY }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Dark bars on the navy page, whatever the system theme.
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        setContent {
            FipsNodeTheme {
                var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
                BackHandler(enabled = screen != Screen.HOME) {
                    screen = if (screen == Screen.NODE_KEY) Screen.ADVANCED else Screen.HOME
                }
                AnimatedContent(screen, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "screen") { s ->
                    when (s) {
                        Screen.HOME -> HomeScreen(onToggle = ::setOn, onAdvanced = { screen = Screen.ADVANCED })
                        Screen.ADVANCED -> AdvancedScreen(onBack = { screen = Screen.HOME }, onNodeKey = { screen = Screen.NODE_KEY })
                        Screen.NODE_KEY -> NodeKeyScreen(onBack = { screen = Screen.ADVANCED })
                    }
                }
            }
        }
    }

    private fun setOn(on: Boolean) {
        if (!on) return Node.turnOff(this)
        val consent = VpnService.prepare(this)
        if (consent != null) askVpn.launch(consent) else start()
    }

    private fun start() {
        Node.turnOn(this)
        // The "FIPS is on" notice (with its Turn off button) is shown either way;
        // ask when FIPS first goes on, not at launch.
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}
