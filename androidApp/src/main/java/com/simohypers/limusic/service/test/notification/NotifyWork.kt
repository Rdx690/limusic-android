package com.simohypers.limusic.service.test.notification

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.simohypers.limusic.domain.data.entities.FollowedArtistSingleAndAlbum
import com.simohypers.limusic.domain.data.entities.NotificationEntity
import com.simohypers.limusic.domain.data.model.searchResult.albums.AlbumsResult
import com.simohypers.limusic.extension.isNewRelease
import com.simohypers.limusic.domain.extension.now
import com.simohypers.limusic.domain.repository.AlbumRepository
import com.simohypers.limusic.domain.repository.ArtistRepository
import com.simohypers.limusic.domain.repository.CommonRepository
import com.simohypers.limusic.logger.Logger
import com.simohypers.limusic.viewModel.MoreAlbumsViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

private const val TAG = "NotifyWork"
private const val ARTIST_TIMEOUT_MS = 15_000L
private const val MAX_CONCURRENT_ARTISTS = 3

class NotifyWork(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params),
    KoinComponent {
    private val albumRepository: AlbumRepository by inject()
    private val artistRepository: ArtistRepository by inject()
    private val commonRepository: CommonRepository by inject()

    override suspend fun doWork(): Result =
        withContext(Dispatchers.IO) {
            Logger.d(TAG, "doWork: checking followed artists")
            val artistList =
                try {
                    artistRepository.getFollowedArtists().lastOrNull().orEmpty()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.e(TAG, "Could not read followed artists", e)
                    return@withContext Result.retry()
                }
            val savedReleases =
                try {
                    albumRepository.getAllFollowedArtistSingleAndAlbums().lastOrNull().orEmpty()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.e(TAG, "Could not read saved release state", e)
                    return@withContext Result.retry()
                }

            // A slow artist must not hold up every other artist (or the whole WorkManager job).
            // Each result is returned to one coroutine, so the notification list needs no shared
            // mutable state and a failed artist cannot cancel its neighbours.
            val semaphore = Semaphore(MAX_CONCURRENT_ARTISTS)
            val checks =
                supervisorScope {
                    artistList.map { art ->
                        async {
                            semaphore.withPermit {
                                try {
                                    val pair =
                                        withTimeout(ARTIST_TIMEOUT_MS) {
                                            combine(
                                                albumRepository.getAlbumMore("MPAD${art.channelId}", MoreAlbumsViewModel.ALBUM_PARAM),
                                                albumRepository.getAlbumMore("MPAD${art.channelId}", MoreAlbumsViewModel.SINGLE_PARAM),
                                            ) { album, single -> Pair(album, single) }
                                                .first()
                                        }
                                    val albumItem = pair.first?.second
                                    val singleItem = pair.second?.second
                                    val saved = savedReleases.find { it.channelId == art.channelId }
                                    // YouTube moves EPs between grids and only returns the first
                                    // page. Keep the union of everything seen in BOTH grids so old
                                    // releases are not announced again after a re-key or pagination.
                                    val known =
                                        saved
                                            ?.let { it.album + it.single }
                                            .orEmpty()
                                            .mapNotNull { it["browseId"] }
                                            .toSet()
                                    // An existing row means this artist was initialized even when
                                    // the first fetch returned no releases. Using known.isNotEmpty()
                                    // here would suppress the artist's very first later release.
                                    val newAlbums =
                                        if (saved != null) {
                                            albumItem.orEmpty().filter { isNewRelease(it.browseId, it.year, known) }
                                        } else {
                                            emptyList()
                                        }
                                    val newSingles =
                                        if (saved != null) {
                                            singleItem.orEmpty().filter { isNewRelease(it.browseId, it.year, known) }
                                        } else {
                                            emptyList()
                                        }

                                    // Save first. If this write fails, do not announce releases that
                                    // will be seen as new again on the next retry.
                                    albumRepository.insertFollowedArtistSingleAndAlbum(
                                        FollowedArtistSingleAndAlbum(
                                            channelId = art.channelId,
                                            name = art.name,
                                            single = (saved?.single.orEmpty() + singleItem.toMap()).distinctBy { it["browseId"] },
                                            album = (saved?.album.orEmpty() + albumItem.toMap()).distinctBy { it["browseId"] },
                                        ),
                                    )
                                    if (newAlbums.isEmpty() && newSingles.isEmpty()) {
                                        ArtistCheck()
                                    } else {
                                        // One model per artist prevents the album and single
                                        // notifications from overwriting each other.
                                        ArtistCheck(
                                            notification =
                                                NotificationModel(
                                                    name = art.name,
                                                    channelId = art.channelId,
                                                    single = newSingles,
                                                    album = newAlbums,
                                                ),
                                        )
                                    }
                                } catch (e: TimeoutCancellationException) {
                                    Logger.w(TAG, "${art.name}: release check timed out")
                                    ArtistCheck(error = "${art.name}: timed out")
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    Logger.e(TAG, "Release check failed for ${art.name}", e)
                                    ArtistCheck(error = "${art.name}: ${e.message}")
                                }
                            }
                        }
                    }.awaitAll()
                }

            val failed = checks.mapNotNull { it.error }.toMutableList()
            val notifications = checks.mapNotNull { it.notification }
            NotificationHandler.createNotificationChannel(applicationContext)
            notifications.forEach { noti ->
                try {
                    // Persist the notification center row before posting. A crash between the two
                    // operations must not produce a duplicate alert on the next worker run.
                    commonRepository.insertNotification(
                        NotificationEntity(
                            channelId = noti.channelId,
                            thumbnail = artistList.find { it.channelId == noti.channelId }?.thumbnails,
                            name = noti.name,
                            single = noti.single.toMap(),
                            album = noti.album.toMap(),
                            time = now(),
                        ),
                    )
                    NotificationHandler.createReminderNotification(applicationContext, noti)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.e(TAG, "Could not publish release notification for ${noti.name}", e)
                    failed += noti.name
                }
            }
            Logger.d(TAG, "doWork: ${notifications.size} notifications, ${failed.size} failures")
            if (failed.isEmpty()) Result.success() else Result.retry()
        }
}

private data class ArtistCheck(
    val notification: NotificationModel? = null,
    val error: String? = null,
)

private fun List<AlbumsResult>?.toMap(): List<Map<String, String>> =
    this?.map { single ->
        mapOf(
            "browseId" to single.browseId,
            "title" to single.title,
            "thumbnails" to (single.thumbnails.lastOrNull()?.url ?: ""),
        )
    } ?: emptyList()

data class NotificationModel(
    val name: String,
    val channelId: String,
    val single: List<AlbumsResult>,
    val album: List<AlbumsResult>,
)
