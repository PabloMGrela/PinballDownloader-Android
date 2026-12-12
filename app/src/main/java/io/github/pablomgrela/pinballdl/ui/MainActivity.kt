package io.github.pablomgrela.pinballdl.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.pablomgrela.pinballdl.dl.Jobs

val Accent = Color(0xFF66C0F4)
val Good = Color(0xFFA4D007)
val Warn = Color(0xFFE5C07B)
val Bad = Color(0xFFE06C75)

private val Scheme = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF0B1A26),
    secondary = Good,
    background = Color(0xFF171A21),
    onBackground = Color(0xFFE6EDF3),
    surface = Color(0xFF171A21),
    onSurface = Color(0xFFE6EDF3),
    surfaceVariant = Color(0xFF2A475E),
    onSurfaceVariant = Color(0xFFC7D5E0),
    surfaceContainer = Color(0xFF1B2838),
    surfaceContainerHigh = Color(0xFF1F3044),
    surfaceContainerHighest = Color(0xFF25384D),
    error = Bad,
)

class MainActivity : ComponentActivity() {
    private var startTab by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        startTab = intent?.getIntExtra("tab", 0) ?: 0
        setContent {
            MaterialTheme(colorScheme = Scheme) {
                MainScreen(startTab, setTab = { startTab = it })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasExtra("tab")) startTab = intent.getIntExtra("tab", 0)
    }
}

@Composable
fun MainScreen(tab: Int, setTab: (Int) -> Unit, vm: MainViewModel = viewModel()) {
    val ctx = LocalContext.current
    val jobs by Jobs.state.collectAsState()
    val active = jobs.count { it.active }

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                NavigationBarItem(
                    selected = tab == 0, onClick = { setTab(0) },
                    icon = { Icon(Icons.Default.Search, null) }, label = { Text("Buscar") },
                )
                NavigationBarItem(
                    selected = tab == 1, onClick = { setTab(1) },
                    icon = {
                        BadgedBox(badge = { if (active > 0) Badge { Text("$active") } }) {
                            Icon(Icons.AutoMirrored.Filled.List, null)
                        }
                    },
                    label = { Text("Descargas") },
                )
                NavigationBarItem(
                    selected = tab == 2, onClick = { setTab(2) },
                    icon = { Icon(Icons.Default.Person, null) }, label = { Text("Cuentas") },
                )
            }
        },
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) {
            when (tab) {
                0 -> SearchScreen(vm, onQueued = { setTab(1) })
                1 -> DownloadsScreen(vm)
                else -> AccountsScreen(vm)
            }
        }
    }
}
