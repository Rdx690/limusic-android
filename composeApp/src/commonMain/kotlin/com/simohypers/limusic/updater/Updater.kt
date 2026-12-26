package com.simohypers.limusic.updater

import com.simohypers.limusic.BuildKonfig
import com.simohypers.limusic.common.AppIdentity
import com.simohypers.limusic.domain.manager.DataStoreManager
import com.simohypers.limusic.expect.downloadAndInstallApk
import com.simohypers.limusic.expect.preferredAbi
import com.simohypers.limusic.logger.Logger
import com.simohypers.limusic.utils.VersionManager
import com.simohypers.limusic.utils.compareVersions
import com.simohypers.limusic.utils.isPrerelease
import com.simohypers.limusic.utils.isVersion
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import limusic.composeapp.generated.resources.Res
import limusic.composeapp.generated.resources.update_failed
import multiplatform.network.cmptoast.ToastDuration
import multiplatform.network.cmptoast.ToastGravity
import multiplatform.network.cmptoast.showToast
import org.jetbrains.compose.resources.getString
import org.koin.mp.KoinPlatform.getKoin
import kotlin.time.Duration.Companion.hours

private const val TAG = "Updater"
private const val GITHUB = "https://api.github.com/repos/Rdx690/limusic-android"

/** A release newer than this build, with the APK picked for this phone. */
data class AvailableUpdate(
    val version: String,
    val apkUrl: String,
    val sha256: String,
    /** True when the APK is a debug/fresh-install build, not an in-place update candidate. */
    val freshInstall: Boolean = false,
    val releaseUrl: String? = null,
)

data class UpdateState(
    val available: AvailableUpdate? = null,
    /** 0..1 while the APK downloads, 1 while the system installs it, null otherwise. */
    val progress: Float? = null,
)

/** One release in What's new: its version, its day ("2026-11-05") and its notes as written on GitHub. */
data class ReleaseNote(
    val version: String,
    val date: String,
    val body: String,
)

@Serializable
private data class Release(
    @SerialName("tag_name") val tag: String,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    val body: String? = null,
    @SerialName("published_at") val publishedAt: String? = null,
    @SerialName("html_url") val htmlUrl: String? = null,
    val assets: List<Asset> = emptyList(),
)

@Serializable
private data class Asset(
    val name: String,
    @SerialName("browser_download_url") val url: String,
    /** "sha256:<hex>", which GitHub computes on upload. */
    val digest: String? = null,
)

/**
 * Desktop's updater on GitHub releases: a quiet check on launch and every [INTERVAL], a banner
 * above the mini player, and an install through the system's package installer. Android can't
 * downgrade, so unlike desktop there is no rollback: only a newer version is offered.
 */
object Updater {
    val INTERVAL = 6.hours

    private val _state = MutableStateFlow(UpdateState())
    val state = _state.asStateFlow()

    private val json = Json { ignoreUnknownKeys = true }

    // ponytail: lives as long as the process, like artworkTintHttpClient
    private val http by lazy { HttpClient(CIO) }

    private val identity get() = getKoin().get<AppIdentity>()

    private val settings get() = getKoin().get<DataStoreManager>()

    /** Debug builds can read a local test server instead (`limusic.updateBase` in local.properties). */
    private val base get() = BuildKonfig.updateBase.takeIf { identity.isDevBuild && it.isNotBlank() } ?: GITHUB

    /** The body, or null for a 404: /releases/latest answers that while only prereleases exist. */
    private suspend fun fetch(path: String): String? {
        val response =
            http.get("$base$path") {
                header("Accept", "application/vnd.github+json")
                header("User-Agent", identity.userAgent)
            }
        if (response.status.value == 404) return null
        check(response.status.value == 200) { "HTTP ${response.status.value}" }
        return response.bodyAsText()
    }

    /** Settings > About > Beta versions; until it is touched, on for an RC build and off otherwise. */
    suspend fun isBeta(): Boolean =
        when (settings.betaUpdates.first()) {
            DataStoreManager.TRUE -> true
            DataStoreManager.FALSE -> false
            else -> isPrerelease(VersionManager.getVersionName())
        }

    /**
     * The newest release above this build that has an APK for this phone, or null.
     *
     * [includeFreshInstall] is intended for background release alerts. It also admits public
     * fresh-install prereleases, but marks them so callers never attempt an in-place install.
     */
    suspend fun findUpdate(includeFreshInstall: Boolean = false): AvailableUpdate? {
        val current = VersionManager.getVersionName()
        // Beta takes the highest of every release, prereleases included. Turned off on an RC, it
        // keeps that RC until a release passes it, as on desktop.
        val beta = isBeta()
        // Read the release list for both channels. A newest release can be fresh-install-only or
        // still waiting for its signed APKs; an older compatible release may still be an update.
        val releases =
            fetch("/releases?per_page=20")?.let { json.decodeFromString<List<Release>>(it) }.orEmpty()
        val abi = preferredAbi()
        return releases
            .filter { release ->
                !release.draft &&
                    (beta || !release.prerelease ||
                        (includeFreshInstall && release.assets.any { it.name.contains("fresh-install") }))
            }
            .mapNotNull { release ->
                val version = release.tag.removePrefix("v").takeIf(::isVersion) ?: return@mapNotNull null
                // Fresh-install APKs are intentionally never offered as in-place updates. They are
                // debug/fallback builds and may not share the certificate of the installed app.
                // New limusic-* assets come from the signing workflow; older VFX MUSIC assets are
                // accepted only when they are not fresh-install builds. The installer still checks
                // the actual signing certificate before handing the APK to Android.
                val installableApk =
                    release.assets.firstOrNull {
                        !it.name.contains("fresh-install") &&
                            it.name.startsWith("limusic-") &&
                            (it.name.endsWith("-$abi.apk") || it.name.endsWith("-universal.apk"))
                    } ?: release.assets.firstOrNull {
                        // Older VFX MUSIC releases used this signed universal/ABI naming.
                        it.name.startsWith("VFX-MUSIC-v") &&
                            !it.name.contains("fresh-install") &&
                            (it.name.endsWith("-$abi.apk") || it.name.endsWith("-universal.apk"))
                    }
                val freshInstallApk =
                    if (includeFreshInstall) {
                        release.assets.firstOrNull {
                            it.name.contains("fresh-install") &&
                                (it.name.startsWith("limusic-") || it.name.startsWith("VFX-MUSIC-v")) &&
                                it.name.endsWith(".apk") &&
                                !it.digest.isNullOrBlank()
                        }
                    } else {
                        null
                    }
                val apk = installableApk ?: freshInstallApk ?: return@mapNotNull null
                // No digest, no install/alert: it is the only check on the download besides the signature.
                val digest = apk.digest
                val sha256 = digest?.removePrefix("sha256:")?.takeIf { it != digest } ?: return@mapNotNull null
                AvailableUpdate(
                    version = version,
                    apkUrl = apk.url,
                    sha256 = sha256.lowercase(),
                    freshInstall = apk.name.contains("fresh-install"),
                    releaseUrl = release.htmlUrl,
                )
            }.maxWithOrNull { a, b -> compareVersions(a.version, b.version) }
            ?.takeIf { compareVersions(it.version, current) > 0 }
    }

    /**
     * Shows the banner when a newer version exists; says nothing otherwise, failures included. With
     * Update notifications off it asks nothing, leaving Check for updates as the only way to find one.
     */
    suspend fun checkQuiet() {
        if (_state.value.available != null) return
        if (settings.updateBanner.first() == DataStoreManager.FALSE) return
        runCatching { findUpdate() }
            .onSuccess { found -> if (found != null) _state.update { it.copy(available = found) } }
            .onFailure { Logger.w(TAG, "Update check failed: ${it.message}") }
    }

    /** Settings > About > Check for updates. Network failures are non-fatal and never escape UI/deep-link callers. */
    suspend fun checkNow(): AvailableUpdate? {
        val found =
            runCatching { findUpdate() }
                .onFailure { Logger.w(TAG, "Manual update check failed: ${it.message}") }
                .getOrNull()
        if (_state.value.progress == null) _state.value = UpdateState(available = found)
        return found
    }

    // ponytail: fetched once per process, as desktop does; reopen the app for newer notes
    private var notes: List<Release>? = null

    /** What's new: the 20 newest releases, RCs only while Beta versions is on. */
    suspend fun releaseNotes(): List<ReleaseNote> {
        val releases =
            notes ?: fetch("/releases?per_page=20")
                ?.let { json.decodeFromString<List<Release>>(it) }
                .orEmpty()
                .also { notes = it }
        val beta = isBeta()
        return releases
            .filter { !it.draft && (beta || !it.prerelease) }
            .map { ReleaseNote(it.tag.removePrefix("v"), it.publishedAt?.substringBefore('T').orEmpty(), it.body.orEmpty()) }
    }

    /** After the channel changes: drop what the old one offered and ask the new one. */
    suspend fun recheck() {
        dismiss()
        checkQuiet()
    }

    fun dismiss() = _state.update { if (it.progress == null) UpdateState() else it }

    // Not the banner's scope: leaving the screen it sits on must not cancel a download.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun install() {
        val offered = _state.value.available ?: return
        if (_state.value.progress != null) return
        _state.update { it.copy(progress = 0f) }
        scope.launch { install(offered) }
    }

    private suspend fun install(offered: AvailableUpdate) {
        // The banner can sit for hours; a release whose APK was replaced since has a new digest.
        val update = runCatching { findUpdate() }.getOrNull() ?: offered
        _state.value = UpdateState(available = update, progress = 0f)
        val error =
            downloadAndInstallApk(update.apkUrl, update.sha256, identity.userAgent) { p ->
                _state.update { it.copy(progress = p) }
            }
        // Only reached when the update didn't happen: a successful one ends this process.
        _state.update { it.copy(progress = null) }
        if (error != null) {
            Logger.e(TAG, "Update to ${update.version} failed: $error")
            showToast(message = getString(Res.string.update_failed, error), duration = ToastDuration.Long, gravity = ToastGravity.Bottom)
        }
    }
}
