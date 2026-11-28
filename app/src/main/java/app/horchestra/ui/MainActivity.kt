package app.horchestra.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge() // Android 15 принудительно включает edge-to-edge для targetSdk 35
        setContent { HOrchestraTheme { AppRoot() } }
    }
}

@Composable
fun HOrchestraTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val scheme = if (isSystemInDarkTheme()) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    MaterialTheme(colorScheme = scheme, content = content)
}

sealed interface Screen {
    data object Chat : Screen
    data object History : Screen
    data object Settings : Screen
    data class Detail(val id: String) : Screen
}

@Composable
fun AppRoot(vm: MainViewModel = viewModel()) {
    var screen by remember { mutableStateOf<Screen>(Screen.Chat) }

    BackHandler(enabled = screen != Screen.Chat) {
        screen = if (screen is Screen.Detail) Screen.History else Screen.Chat
    }

    when (val s = screen) {
        Screen.Chat -> ChatScreen(
            vm = vm,
            onHistory = { screen = Screen.History },
            onSettings = { screen = Screen.Settings },
        )
        Screen.History -> HistoryScreen(
            vm = vm,
            onBack = { screen = Screen.Chat },
            onOpen = { screen = Screen.Detail(it) },
        )
        Screen.Settings -> SettingsScreen(vm = vm, onBack = { screen = Screen.Chat })
        is Screen.Detail -> DetailScreen(vm = vm, id = s.id, onBack = { screen = Screen.History })
    }
}
