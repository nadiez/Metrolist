/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.android.fork

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.metrolist.android.extensions.isInternetConnected
import com.metrolist.android.utils.startActivitySafely
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.fork_update_allow
import com.metrolist.shared.generated.resources.fork_update_allow_install
import com.metrolist.shared.generated.resources.fork_update_available_message
import com.metrolist.shared.generated.resources.fork_update_available_title
import com.metrolist.shared.generated.resources.fork_update_download_failed
import com.metrolist.shared.generated.resources.fork_update_downloading
import com.metrolist.shared.generated.resources.fork_update_later
import com.metrolist.shared.generated.resources.fork_update_up_to_date
import com.metrolist.shared.generated.resources.updates_check
import com.metrolist.shared.generated.resources.updates_checking
import com.metrolist.shared.generated.resources.updates_error
import com.metrolist.shared.generated.resources.updates_install
import com.metrolist.shared.generated.resources.updates_retry
import com.metrolist.shared.generated.resources.updates_title
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** App-wide prompt for this fork's own updates: checks at startup and handles manual checks. */
@Composable
fun ForkUpdatePrompt() {
    val context = LocalContext.current
    if (!remember(context) { ForkUpdater.isEnabled(context) }) return
    val scope = rememberCoroutineScope()
    val state by ForkUpdater.state.collectAsState()
    var visible by remember { mutableStateOf(false) }
    var canInstall by remember { mutableStateOf(ForkUpdater.canInstall(context)) }
    val lifecycleOwner = LocalLifecycleOwner.current

    // The install grant is given in system settings; read it again whenever Metrolist comes back.
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            canInstall = ForkUpdater.canInstall(context)
        }
    }

    LaunchedEffect(Unit) {
        if (context.isInternetConnected() && ForkUpdater.isCheckDue(context) && ForkUpdater.check(context) != null) {
            visible = true
        }
    }
    LaunchedEffect(Unit) {
        ForkUpdater.checkRequests.collect {
            visible = true
            ForkUpdater.check(context)
        }
    }

    if (!visible || state == ForkUpdater.State.Idle) return

    fun close() {
        visible = false
        ForkUpdater.dismiss()
    }

    fun install(current: ForkUpdater.State.ReadyToInstall) {
        canInstall = ForkUpdater.canInstall(context)
        if (canInstall) {
            context.startActivitySafely(ForkUpdater.installIntent(context, current.file))
        } else {
            context.startActivitySafely(ForkUpdater.installPermissionIntent(context))
        }
    }

    val current = state
    LaunchedEffect(current) {
        // Go straight to Android's installer once the download finishes, when the app may install.
        if (current is ForkUpdater.State.ReadyToInstall && canInstall) install(current)
    }

    AlertDialog(
        onDismissRequest = ::close,
        title = {
            Text(
                stringResource(
                    when (current) {
                        is ForkUpdater.State.Available,
                        is ForkUpdater.State.Downloading,
                        is ForkUpdater.State.ReadyToInstall,
                        is ForkUpdater.State.DownloadFailed,
                        -> Res.string.fork_update_available_title

                        ForkUpdater.State.Checking -> Res.string.updates_check

                        else -> Res.string.updates_title
                    },
                ),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (current) {
                    ForkUpdater.State.Checking -> {
                        Text(stringResource(Res.string.updates_checking))
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }

                    ForkUpdater.State.UpToDate -> {
                        Text(stringResource(Res.string.fork_update_up_to_date))
                    }

                    ForkUpdater.State.CheckFailed -> {
                        Text(stringResource(Res.string.updates_error))
                    }

                    is ForkUpdater.State.Available -> {
                        Text(current.update.title, style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(Res.string.fork_update_available_message))
                    }

                    is ForkUpdater.State.Downloading -> {
                        Text(stringResource(Res.string.fork_update_downloading))
                        val progress = current.progress
                        if (progress == null) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        } else {
                            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                        }
                    }

                    is ForkUpdater.State.DownloadFailed -> {
                        Text(stringResource(Res.string.fork_update_download_failed))
                    }

                    is ForkUpdater.State.ReadyToInstall -> {
                        Text(current.update.title, style = MaterialTheme.typography.titleSmall)
                        if (!canInstall) Text(stringResource(Res.string.fork_update_allow_install))
                    }

                    ForkUpdater.State.Idle -> {
                        Unit
                    }
                }
            }
        },
        confirmButton = {
            when (current) {
                is ForkUpdater.State.Available -> {
                    TextButton(onClick = { scope.launch { ForkUpdater.download(context, current.update) } }) {
                        Text(stringResource(Res.string.updates_install))
                    }
                }

                is ForkUpdater.State.DownloadFailed -> {
                    TextButton(onClick = { scope.launch { ForkUpdater.download(context, current.update) } }) {
                        Text(stringResource(Res.string.updates_retry))
                    }
                }

                ForkUpdater.State.CheckFailed -> {
                    TextButton(onClick = { scope.launch { ForkUpdater.check(context) } }) {
                        Text(stringResource(Res.string.updates_retry))
                    }
                }

                is ForkUpdater.State.ReadyToInstall -> {
                    TextButton(onClick = { install(current) }) {
                        Text(
                            stringResource(
                                if (canInstall) Res.string.updates_install else Res.string.fork_update_allow,
                            ),
                        )
                    }
                }

                else -> {
                    Unit
                }
            }
        },
        dismissButton = {
            TextButton(onClick = ::close) {
                Text(stringResource(Res.string.fork_update_later))
            }
        },
    )
}
