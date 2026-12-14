package com.meaq.androiddetect

import kotlinx.coroutines.flow.collectLatest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.TrackChanges
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.meaq.androiddetect.ui.AppViewModel
import com.meaq.androiddetect.ui.batch.BatchScreen
import com.meaq.androiddetect.ui.detect.SingleDetectScreen
import com.meaq.androiddetect.ui.home.HomeScreen
import com.meaq.androiddetect.ui.models.ModelManageScreen
import com.meaq.androiddetect.ui.report.ReportScreen
import com.meaq.androiddetect.ui.theme.AndroidDetectTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestNotificationPermissionIfNeeded()
        setContent {
            AndroidDetectTheme {
                MainApp()
            }
        }
    }

    /** Android 13+ 请求通知权限（前台服务进度通知显示需要） */
    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1001)
            }
        }
    }
}

private data class TabItem(
    val route: String,
    val labelRes: Int,
    val icon: androidx.compose.ui.graphics.vector.ImageVector
)

@Composable
fun MainApp() {
    val vm: AppViewModel = viewModel()
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }

    val tabs = listOf(
        TabItem("home", R.string.tab_home, Icons.Filled.Home),
        TabItem("models", R.string.tab_models, Icons.Filled.Memory),
        TabItem("detect", R.string.tab_detect, Icons.Filled.TrackChanges),
        TabItem("batch", R.string.tab_batch, Icons.Filled.Speed),
        TabItem("report", R.string.tab_report, Icons.Filled.Assessment)
    )

    // 全局消息 Snackbar
    LaunchedEffect(vm) {
        vm.toast.collectLatest { msg ->
            if (msg.isNotEmpty()) {
                snackbarHostState.showSnackbar(msg)
                vm.clearToast()
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                val backStackEntry by navController.currentBackStackEntryAsState()
                val currentRoute = backStackEntry?.destination?.route
                tabs.forEach { tab ->
                    NavigationBarItem(
                        icon = { Icon(tab.icon, contentDescription = null) },
                        label = { Text(stringResource(tab.labelRes)) },
                        selected = currentRoute == tab.route,
                        onClick = {
                            navController.navigate(tab.route) {
                                popUpTo(navController.graph.findStartDestination().id) {
                                    saveState = true
                                }
                                launchSingleTop = true
                                restoreState = true
                            }
                        }
                    )
                }
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = "home",
            modifier = Modifier.padding(innerPadding)
        ) {
            composable("home") {
                HomeScreen(
                    vm = vm,
                    onNavigate = { route -> navController.navigate(route) }
                )
            }
            composable("models") { ModelManageScreen(vm) }
            composable("detect") { SingleDetectScreen(vm) }
            composable("batch") { BatchScreen(vm) }
            composable("report") { ReportScreen(vm) }
        }
    }
}