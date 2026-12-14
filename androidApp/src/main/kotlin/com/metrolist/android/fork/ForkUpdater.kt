/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.android.fork

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import com.metrolist.shared.network.sharedOkHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Request
import timber.log.Timber
import java.io.File
import java.io.IOException
import android.provider.Settings as AndroidSettings

/**
 * Updates for this fork's own builds, published as GitHub releases by the fork's workflow.
 *
 * The workflow writes `fork_release.json` (repository and release tag) into the APK's assets.
 * Builds without that file, such as local builds, never check.
 */
object ForkUpdater {
    private const val TAG = "ForkUpdater"
    private const val BUILD_INFO_ASSET = "fork_release.json"
    private const val PREFS = "fork_updater"
    private const val KEY_LAST_CHECK = "last_check"
    private const val CHECK_INTERVAL_MILLIS = 6L * 60 * 60 * 1000
    private const val APK_DIRECTORY = "shared_apks"
    private const val APK_FILE = "metrolist-fork-update.apk"
    private const val APK_MIME = "application/vnd.android.package-archive"

    @Serializable
    data class BuildInfo(
        val repo: String,
        val tag: String,
    )

    @Serializable
    private data class Release(
        @SerialName("tag_name") val tagName: String,
        val name: String? = null,
        val draft: Boolean = false,
        val assets: List<Asset> = emptyList(),
    )

    @Serializable
    private data class Asset(
        val name: String,
        val size: Long = 0L,
        @SerialName("browser_download_url") val downloadUrl: String,
    )

    data class Update(
        val tag: String,
        val title: String,
        val apkUrl: String,
        val sizeBytes: Long,
    )

    sealed interface State {
        data object Idle : State

        data object Checking : State

        data object UpToDate : State

        data object CheckFailed : State

        data class Available(
            val update: Update,
        ) : State

        data class Downloading(
            val update: Update,
            val progress: Float?,
        ) : State

        data class DownloadFailed(
            val update: Update,
        ) : State

        data class ReadyToInstall(
            val update: Update,
            val file: File,
        ) : State
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Mutex()
    private val mutableState = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = mutableState.asStateFlow()
    private val mutableCheckRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Manual checks; the app-wide prompt runs them so their result shows in one place. */
    val checkRequests: SharedFlow<Unit> = mutableCheckRequests.asSharedFlow()

    fun requestCheck() {
        mutableCheckRequests.tryEmit(Unit)
    }

    @Volatile private var buildInfoLoaded = false

    @Volatile private var cachedBuildInfo: BuildInfo? = null

    fun buildInfo(context: Context): BuildInfo? {
        if (!buildInfoLoaded) {
            cachedBuildInfo =
                runCatching {
                    context.assets
                        .open(BUILD_INFO_ASSET)
                        .bufferedReader()
                        .use { json.decodeFromString<BuildInfo>(it.readText()) }
                }.getOrNull()?.takeIf { it.repo.isNotBlank() && it.tag.isNotBlank() }
            buildInfoLoaded = true
        }
        return cachedBuildInfo
    }

    fun isEnabled(context: Context): Boolean = buildInfo(context) != null

    fun isCheckDue(context: Context): Boolean {
        val last = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_LAST_CHECK, 0L)
        val now = System.currentTimeMillis()
        return last !in 1..now || now - last >= CHECK_INTERVAL_MILLIS
    }

    /** Asks GitHub for the fork's latest release; returns it when it differs from the installed build. */
    suspend fun check(context: Context): Update? =
        lock.withLock {
            val info = buildInfo(context) ?: return@withLock null
            when (val current = mutableState.value) {
                is State.Downloading -> return@withLock current.update
                is State.ReadyToInstall -> if (current.file.isFile) return@withLock current.update
                else -> Unit
            }
            mutableState.value = State.Checking
            context
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_LAST_CHECK, System.currentTimeMillis())
                .apply()
            val result =
                withContext(Dispatchers.IO) {
                    runCatching {
                        val request =
                            Request
                                .Builder()
                                .url("https://api.github.com/repos/${info.repo}/releases/latest")
                                .header("Accept", "application/vnd.github+json")
                                .header("X-GitHub-Api-Version", "2022-11-28")
                                .build()
                        sharedOkHttpClient.newCall(request).execute().use { response ->
                            if (!response.isSuccessful) throw IOException("GitHub returned ${response.code}")
                            json.decodeFromString<Release>(checkNotNull(response.body).string())
                        }
                    }
                }
            val release =
                result.getOrElse {
                    Timber.tag(TAG).w(it, "Update check failed")
                    mutableState.value = State.CheckFailed
                    return@withLock null
                }
            val apk = release.assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) }
            if (release.draft || apk == null || release.tagName == info.tag) {
                mutableState.value = State.UpToDate
                return@withLock null
            }
            val update = Update(release.tagName, release.name ?: release.tagName, apk.downloadUrl, apk.size)
            mutableState.value = State.Available(update)
            update
        }

    suspend fun download(
        context: Context,
        update: Update,
    ) {
        val directory = File(context.cacheDir, APK_DIRECTORY)
        val target = File(directory, APK_FILE)
        val partial = File(directory, "$APK_FILE.part")
        mutableState.value = State.Downloading(update, null)
        val ok =
            withContext(Dispatchers.IO) {
                runCatching {
                    directory.mkdirs()
                    val request = Request.Builder().url(update.apkUrl).build()
                    sharedOkHttpClient.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) throw IOException("Download returned ${response.code}")
                        val body = checkNotNull(response.body)
                        val total = body.contentLength().takeIf { it > 0L } ?: update.sizeBytes.takeIf { it > 0L }
                        var written = 0L
                        var lastReported = -1
                        body.byteStream().use { input ->
                            partial.outputStream().use { output ->
                                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    output.write(buffer, 0, count)
                                    written += count
                                    if (total != null) {
                                        val percent = (written * 100 / total).toInt()
                                        if (percent != lastReported) {
                                            lastReported = percent
                                            mutableState.value = State.Downloading(update, percent / 100f)
                                        }
                                    }
                                }
                            }
                        }
                        if (update.sizeBytes > 0L && written != update.sizeBytes) throw IOException("Incomplete download")
                    }
                    if (!partial.renameTo(target)) {
                        partial.copyTo(target, overwrite = true)
                        partial.delete()
                    }
                }.onFailure {
                    Timber.tag(TAG).w(it, "Update download failed")
                    partial.delete()
                }.isSuccess
            }
        mutableState.value = if (ok) State.ReadyToInstall(update, target) else State.DownloadFailed(update)
    }

    /** Android needs a per-app "install unknown apps" grant before it shows the installer. */
    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    fun installPermissionIntent(context: Context): Intent =
        Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun installIntent(
        context: Context,
        file: File,
    ): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, APK_MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun dismiss() {
        if (mutableState.value !is State.Downloading) mutableState.value = State.Idle
    }
}
