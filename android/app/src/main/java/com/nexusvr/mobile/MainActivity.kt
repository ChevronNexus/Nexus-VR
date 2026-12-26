package com.nexusvr.mobile

import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.nexusvr.mobile.protocol.ConnectionMode
import com.nexusvr.mobile.ui.components.NeumorphicWell
import com.nexusvr.mobile.ui.components.StatusPill
import com.nexusvr.mobile.ui.components.neuDebossed
import com.nexusvr.mobile.ui.components.neuRaised
import com.nexusvr.mobile.ui.navigation.NexusRoute
import com.nexusvr.mobile.ui.screens.AboutScreen
import com.nexusvr.mobile.ui.screens.ConnectPcScreen
import com.nexusvr.mobile.ui.screens.ControllersScreen
import com.nexusvr.mobile.ui.screens.DiagnosticsScreen
import com.nexusvr.mobile.ui.screens.HomeScreen
import com.nexusvr.mobile.ui.screens.SettingsScreen
import com.nexusvr.mobile.ui.screens.StreamingScreen
import com.nexusvr.mobile.ui.screens.TrackingScreen
import com.nexusvr.mobile.ui.screens.VrSetupScreen
import com.nexusvr.mobile.ui.theme.NeuBase
import com.nexusvr.mobile.ui.theme.NeuDebossedBg
import com.nexusvr.mobile.ui.theme.NexusCyan
import com.nexusvr.mobile.ui.theme.NexusError
import com.nexusvr.mobile.ui.theme.NexusSuccess
import com.nexusvr.mobile.ui.theme.NexusTextPrimary
import com.nexusvr.mobile.ui.theme.NexusTextSecondary
import com.nexusvr.mobile.ui.theme.NexusVRTheme
import com.nexusvr.mobile.ui.theme.NexusWarning
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val appInstance: NexusVrApplication
        get() = application as NexusVrApplication

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            appInstance.trackingEngine.setDisplayRotation(currentWindowRotation())
        }
        setContent {
            NexusVRTheme {
                NexusVrShell(appInstance)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        appInstance.trackingEngine.setDisplayRotation(currentWindowRotation())
        appInstance.networkPolicyManager.refresh()
        appInstance.controllerEngine.refreshConnectedDevices()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (appInstance.controllerEngine.handleKeyEvent(event)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (appInstance.controllerEngine.handleMotionEvent(ev)) {
            return true
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    private fun currentWindowRotation(): Int {
        return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            display?.rotation ?: android.view.Surface.ROTATION_0
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.rotation
        }
    }
}

@Composable
private fun NexusVrShell(app: NexusVrApplication) {
    val navController = rememberNavController()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRouteString = backStackEntry?.destination?.route ?: NexusRoute.HOME.route
    val currentRoute = NexusRoute.entries.find { it.route == currentRouteString } ?: NexusRoute.HOME

    val netState by app.networkPolicyManager.state.collectAsState()

    val navigateTo: (NexusRoute) -> Unit = { target ->
        navController.navigate(target.route) {
            popUpTo(NexusRoute.HOME.route) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = NeuBase,
                modifier = Modifier
                    .width(292.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    NeumorphicWell(
                        cornerRadius = 18.dp,
                        depth = 5.dp,
                        fillColor = Color.Black,
                        contentPadding = 10.dp
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.nexus_vr_logo),
                            contentDescription = "NVR — Nexus VR Logo",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(92.dp)
                        )
                    }
                    Text(
                        text = "Chevron Nexus • Soft Spatial Deck",
                        color = NexusTextSecondary,
                        fontSize = 12.sp
                    )
                }

                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    NexusRoute.entries.forEach { item ->
                        val selected = currentRoute == item
                        val itemMod = if (selected) {
                            Modifier.neuDebossed(cornerRadius = 16.dp, depth = 4.dp, fillColor = NeuDebossedBg)
                        } else {
                            Modifier.neuRaised(cornerRadius = 16.dp, shadowElevation = 4.dp)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(itemMod)
                                .clip(RoundedCornerShape(16.dp))
                                .clickable {
                                    scope.launch { drawerState.close() }
                                    navigateTo(item)
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = item.icon,
                                contentDescription = item.title,
                                tint = if (selected) NexusCyan else NexusTextSecondary,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = item.title,
                                color = if (selected) NexusCyan else NexusTextPrimary,
                                fontSize = 14.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(18.dp))
            }
        }
    ) {
        Scaffold(
            containerColor = NeuBase,
            topBar = {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(NeuBase)
                        .statusBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .neuRaised(cornerRadius = 14.dp, shadowElevation = 4.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable {
                                    if (currentRoute == NexusRoute.ABOUT) {
                                        navController.popBackStack()
                                    } else {
                                        scope.launch { drawerState.open() }
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (currentRoute == NexusRoute.ABOUT) {
                                    Icons.AutoMirrored.Filled.ArrowBack
                                } else {
                                    Icons.Default.Menu
                                },
                                contentDescription = "Menu",
                                tint = NexusTextPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Text(
                            text = currentRoute.title,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = NexusTextPrimary
                        )
                    }

                    val (pillText, pillColor) = when (netState.activeMode) {
                        ConnectionMode.USB_TETHER -> "USB" to NexusSuccess
                        ConnectionMode.WIFI_5GHZ -> "5GHz" to NexusSuccess
                        ConnectionMode.REJECTED_24GHZ -> "2.4G!" to NexusError
                        ConnectionMode.WIFI_BAND_UNKNOWN -> "Wi-Fi?" to NexusWarning
                        ConnectionMode.DISCONNECTED -> "Offline" to NexusWarning
                    }
                    StatusPill(label = pillText, color = pillColor)
                }
            },
            bottomBar = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(NeuBase)
                        .navigationBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .neuRaised(cornerRadius = 22.dp, shadowElevation = 6.dp)
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        NexusRoute.entries.filter { it.showInBottomBar }.forEach { item ->
                            val selected = currentRoute == item
                            NeumorphicNavItem(
                                selected = selected,
                                label = item.shortLabel,
                                icon = item.icon,
                                onClick = { navigateTo(item) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        NeumorphicNavItem(
                            selected = !currentRoute.showInBottomBar,
                            label = "Modules",
                            icon = Icons.Default.MoreHoriz,
                            onClick = { scope.launch { drawerState.open() } },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(NeuBase)
                    .padding(innerPadding)
            ) {
                NavHost(
                    navController = navController,
                    startDestination = NexusRoute.HOME.route
                ) {
                    composable(NexusRoute.HOME.route) { HomeScreen(app, navigateTo) }
                    composable(NexusRoute.CONNECT_PC.route) { ConnectPcScreen(app) }
                    composable(NexusRoute.VR_SETUP.route) { VrSetupScreen(app) }
                    composable(NexusRoute.TRACKING.route) { TrackingScreen(app) }
                    composable(NexusRoute.CONTROLLERS.route) { ControllersScreen(app) }
                    composable(NexusRoute.STREAMING.route) { StreamingScreen(app) }
                    composable(NexusRoute.DIAGNOSTICS.route) { DiagnosticsScreen(app) }
                    composable(NexusRoute.SETTINGS.route) {
                        SettingsScreen(
                            app = app,
                            onOpenAbout = { navigateTo(NexusRoute.ABOUT) }
                        )
                    }
                    composable(NexusRoute.ABOUT.route) { AboutScreen() }
                }
            }
        }
    }
}

@Composable
private fun NeumorphicNavItem(
    selected: Boolean,
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val mod = if (selected) {
        modifier
            .padding(horizontal = 3.dp)
            .neuDebossed(cornerRadius = 16.dp, depth = 3.5.dp, fillColor = NeuDebossedBg)
    } else {
        modifier.padding(horizontal = 3.dp)
    }

    Column(
        modifier = mod
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (selected) NexusCyan else NexusTextSecondary,
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) NexusCyan else NexusTextSecondary,
            maxLines = 1
        )
    }
}
