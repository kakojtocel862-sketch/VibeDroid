package dev.vibedroid.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.vibedroid.app.R
import dev.vibedroid.app.data.model.EnginePhase
import dev.vibedroid.app.data.model.InstallStep
import dev.vibedroid.app.ui.engineErrorText
import dev.vibedroid.app.ui.enginePhaseText
import dev.vibedroid.app.ui.components.BigActionButton
import dev.vibedroid.app.ui.components.EmptyHint
import dev.vibedroid.app.ui.components.MonospaceBlock
import dev.vibedroid.app.ui.components.SectionCard

@Composable
fun OnboardingScreen(viewModel: OnboardingViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var packagesSkipped by rememberSaveable { mutableStateOf(false) }

    val installingRootfs = state.install.running && (
        state.install.step == InstallStep.DOWNLOADING ||
            state.install.step == InstallStep.VERIFYING ||
            state.install.step == InstallStep.EXTRACTING
        )
    val installingPackages = state.install.running && state.install.step == InstallStep.PACKAGES
    val enginePhase = state.engine.phase
    val engineStarting = enginePhase == EnginePhase.PREPARING ||
        enginePhase == EnginePhase.STARTING_ROUTER ||
        enginePhase == EnginePhase.STARTING_OPENCODE
    val engineRunning = enginePhase == EnginePhase.RUNNING

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = stringResource(R.string.onboarding_title),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = stringResource(R.string.onboarding_subtitle),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // -----------------------------------------------------------------
            // Step 1: device / native binaries check
            // -----------------------------------------------------------------
            StepHeader(number = 1, done = state.nativeReady)
            SectionCard(
                title = stringResource(R.string.onboarding_prereq_title),
                subtitle = stringResource(R.string.onboarding_prereq_desc),
                icon = Icons.Rounded.Build,
            ) {
                if (state.nativeReady) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.onboarding_native_ok),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                } else {
                    Row(verticalAlignment = Alignment.Top) {
                        Icon(
                            imageVector = Icons.Rounded.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(
                                R.string.onboarding_native_missing,
                                state.missingLibs.joinToString(stringResource(R.string.common_list_separator)),
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            // -----------------------------------------------------------------
            // Step 2: Alpine rootfs
            // -----------------------------------------------------------------
            StepHeader(number = 2, done = state.rootfsInstalled && !installingRootfs)
            SectionCard(
                title = stringResource(R.string.onboarding_rootfs_title),
                subtitle = stringResource(R.string.onboarding_rootfs_desc),
                icon = Icons.Rounded.Download,
            ) {
                when {
                    installingRootfs -> {
                        val statusText = when (state.install.step) {
                            InstallStep.DOWNLOADING -> stringResource(R.string.onboarding_downloading_alpine)
                            InstallStep.VERIFYING -> stringResource(R.string.onboarding_verifying_rootfs)
                            InstallStep.EXTRACTING -> stringResource(R.string.onboarding_extracting_rootfs)
                            else -> stringResource(R.string.common_wait)
                        }
                        Text(text = statusText, style = MaterialTheme.typography.bodyMedium)
                        val progress = state.install.progress
                        if (state.install.step == InstallStep.DOWNLOADING && progress != null) {
                            val fallbackLabel = stringResource(R.string.onboarding_download_size)
                            LinearProgressIndicator(
                                progress = { (progress.coerceIn(0, 100)) / 100f },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                text = stringResource(
                                    R.string.onboarding_rootfs_progress,
                                    state.install.detail.ifBlank { fallbackLabel },
                                    progress.coerceIn(0, 100),
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            if (state.install.detail.isNotBlank() && state.install.step == InstallStep.EXTRACTING) {
                                Text(
                                    text = state.install.detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                        BigActionButton(
                            text = stringResource(R.string.onboarding_download_rootfs),
                            onClick = {},
                            icon = Icons.Rounded.Download,
                            loading = true,
                        )
                    }
                    state.rootfsError != null -> {
                        Text(
                            text = stringResource(R.string.onboarding_failed_rootfs),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = stringResource(R.string.error_with_reason, state.rootfsError.orEmpty()),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        BigActionButton(
                            text = stringResource(R.string.onboarding_retry),
                            onClick = { viewModel.installRootfs() },
                            icon = Icons.Rounded.Refresh,
                        )
                    }
                    state.rootfsInstalled -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.onboarding_rootfs_installed),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        OutlinedButton(
                            onClick = { viewModel.installRootfs() },
                            enabled = !state.install.running,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(text = stringResource(R.string.onboarding_redownload_rootfs))
                        }
                    }
                    else -> {
                        Text(
                            text = stringResource(R.string.onboarding_download_size),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        BigActionButton(
                            text = stringResource(R.string.onboarding_download_rootfs),
                            onClick = { viewModel.installRootfs() },
                            icon = Icons.Rounded.Download,
                            enabled = !state.install.running,
                        )
                    }
                }
            }

            // -----------------------------------------------------------------
            // Step 3: base packages
            // -----------------------------------------------------------------
            if (!packagesSkipped || state.packagesInstalled) {
                StepHeader(number = 3, done = state.packagesInstalled)
                SectionCard(
                    title = stringResource(R.string.onboarding_packages_title),
                    subtitle = stringResource(R.string.onboarding_packages_desc),
                    icon = Icons.Rounded.Extension,
                ) {
                    when {
                        state.packagesInstalled -> {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.onboarding_packages_ready),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                        installingPackages -> {
                            Text(
                                text = stringResource(R.string.onboarding_installing_packages),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        !state.rootfsInstalled -> {
                            EmptyHint(text = stringResource(R.string.onboarding_packages_hint))
                        }
                        else -> {
                            if (state.packagesError != null) {
                                Text(
                                    text = stringResource(R.string.onboarding_failed_packages),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = stringResource(R.string.error_with_reason, state.packagesError.orEmpty()),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                            Text(
                                text = stringResource(R.string.onboarding_packages_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            BigActionButton(
                                text = stringResource(R.string.onboarding_install_packages),
                                onClick = { viewModel.installPackages() },
                                icon = Icons.Rounded.Download,
                                enabled = !state.install.running,
                            )
                            TextButton(
                                onClick = { packagesSkipped = true },
                                enabled = !state.install.running,
                                modifier = Modifier.align(Alignment.CenterHorizontally),
                            ) {
                                Text(text = stringResource(R.string.onboarding_skip_packages))
                            }
                        }
                    }
                }
            } else {
                StepHeader(number = 3, done = false)
                SectionCard(
                    title = stringResource(R.string.onboarding_packages_title),
                    subtitle = stringResource(R.string.onboarding_packages_desc),
                    icon = Icons.Rounded.Extension,
                ) {
                    EmptyHint(text = stringResource(R.string.onboarding_packages_hint))
                    TextButton(onClick = { packagesSkipped = false }) {
                        Text(text = stringResource(R.string.onboarding_install_packages))
                    }
                }
            }

            // -----------------------------------------------------------------
            // Step 4: engine
            // -----------------------------------------------------------------
            StepHeader(number = 4, done = engineRunning)
            SectionCard(
                title = stringResource(R.string.onboarding_engine_title),
                subtitle = stringResource(R.string.onboarding_engine_desc),
                icon = Icons.Rounded.Memory,
            ) {
                Text(
                    text = stringResource(
                        R.string.common_colon_pair,
                        stringResource(R.string.engine_status_engine),
                        enginePhaseText(enginePhase),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (engineRunning) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.onboarding_engine_ready),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                if (enginePhase == EnginePhase.ERROR) {
                    Text(
                        text = engineErrorText(state.engine),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (engineStarting) {
                    Text(
                        text = stringResource(R.string.onboarding_engine_starting),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                if (!engineRunning) {
                    BigActionButton(
                        text = stringResource(R.string.onboarding_start_engine),
                        onClick = { viewModel.startEngine() },
                        icon = Icons.Rounded.PlayArrow,
                        enabled = state.nativeReady && state.rootfsInstalled && !state.install.running && !engineStarting,
                        loading = engineStarting,
                    )
                }
            }

            // -----------------------------------------------------------------
            // Install log
            // -----------------------------------------------------------------
            if (state.logs.isNotEmpty()) {
                SectionCard(title = stringResource(R.string.onboarding_logs), icon = Icons.Rounded.Build) {
                    MonospaceBlock(
                        text = state.logs.takeLast(80).joinToString("\n"),
                        maxHeight = 200,
                    )
                }
            }

            if (engineRunning) {
                SectionCard(
                    title = stringResource(R.string.onboarding_ready_title),
                    subtitle = stringResource(R.string.onboarding_ready_desc),
                    icon = Icons.Rounded.Check,
                ) {
                    BigActionButton(
                        text = stringResource(R.string.onboarding_finish),
                        onClick = { viewModel.finish() },
                        icon = Icons.Rounded.Check,
                        enabled = !state.install.running,
                    )
                }
            } else {
                BigActionButton(
                    text = stringResource(R.string.onboarding_finish),
                    onClick = { viewModel.finish() },
                    icon = Icons.Rounded.Check,
                    enabled = !state.install.running,
                )
                TextButton(
                    onClick = { viewModel.finish() },
                    enabled = !state.install.running,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                ) {
                    Text(text = stringResource(R.string.onboarding_finish_later))
                }
            }
            Spacer(Modifier.size(8.dp))
        }
    }
}

@Composable
private fun StepHeader(number: Int, done: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Surface(
            shape = CircleShape,
            color = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primaryContainer,
            contentColor = if (done) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.size(32.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                if (done) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                } else {
                    Text(
                        text = number.toString(),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = stringResource(R.string.onboarding_step_of, number, 4),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
