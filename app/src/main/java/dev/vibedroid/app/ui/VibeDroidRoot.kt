package dev.vibedroid.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.vibedroid.app.MainViewModel
import dev.vibedroid.app.R
import dev.vibedroid.app.ui.screens.AgentScreen
import dev.vibedroid.app.ui.screens.EngineScreen
import dev.vibedroid.app.ui.screens.GitScreen
import dev.vibedroid.app.ui.screens.OnboardingScreen
import dev.vibedroid.app.ui.screens.StoreScreen

private data class TabSpec(val labelRes: Int, val icon: ImageVector)

private val tabs = listOf(
    TabSpec(R.string.nav_agent, Icons.Rounded.SmartToy),
    TabSpec(R.string.nav_git, Icons.Rounded.AccountTree),
    TabSpec(R.string.nav_store, Icons.Rounded.Storefront),
    TabSpec(R.string.nav_engine, Icons.Rounded.Memory),
)

@Composable
fun VibeDroidRoot() {
    val viewModel: MainViewModel = hiltViewModel()
    val done by viewModel.onboardingDone.collectAsStateWithLifecycle()
    AnimatedContent(
        targetState = done,
        transitionSpec = { fadeIn(tween(350)) togetherWith fadeOut(tween(200)) },
        label = "root",
    ) { state ->
        when (state) {
            null -> SplashContent()
            false -> OnboardingScreen()
            true -> MainScaffold()
        }
    }
}

@Composable
private fun SplashContent() {
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = stringResource(R.string.app_tagline),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp, bottom = 24.dp),
            )
            CircularProgressIndicator()
        }
    }
}

@Composable
private fun MainScaffold() {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                tabs.forEachIndexed { index, spec ->
                    NavigationBarItem(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        icon = { Icon(imageVector = spec.icon, contentDescription = null) },
                        label = { Text(text = stringResource(spec.labelRes)) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            selectedTextColor = MaterialTheme.colorScheme.onSurface,
                            indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                        ),
                    )
                }
            }
        },
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            AnimatedContent(
                targetState = selectedTab,
                transitionSpec = {
                    val forward = targetState > initialState
                    val offset = if (forward) 1 else -1
                    (slideInHorizontally(tween(260)) { width -> offset * width / 5 } + fadeIn(tween(220))) togetherWith
                        (slideOutHorizontally(tween(220)) { width -> -offset * width / 5 } + fadeOut(tween(160)))
                },
                label = "tabs",
            ) { tab ->
                when (tab) {
                    0 -> AgentScreen()
                    1 -> GitScreen()
                    2 -> StoreScreen()
                    else -> EngineScreen()
                }
            }
        }
    }
}
