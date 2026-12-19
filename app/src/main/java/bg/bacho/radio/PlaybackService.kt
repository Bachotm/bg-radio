package bg.bacho.radio

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.extractor.metadata.icy.IcyHeaders
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.extractor.metadata.icy.IcyInfo
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private lateinit var player: ExoPlayer
    private lateinit var prefs: Prefs
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var currentId: String? = null
    private var lastTitle: String? = null
    private var artJob: Job? = null
    private var retries = 0

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.addListener(listener)

        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(open)
            .setCallback(SessionCallback())
            .build()

        // силата се управлява от системата (STREAM_MUSIC), плейърът е винаги на 100%
        player.volume = 1f
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        scope.cancel()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    // ------------------------------------------------------------ Слушател

    private val listener = object : Player.Listener {
        override fun onMetadata(metadata: Metadata) {
            for (i in 0 until metadata.length()) {
                val entry = metadata[i]
                if (entry is IcyInfo) onStreamTitle(TrackInfo.fromIcy(entry))
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // replaceMediaItem (нова обложка) също вика това – нулираме само при смяна на станция
            if (mediaItem?.mediaId != currentId) {
                currentId = mediaItem?.mediaId
                lastTitle = null
                artJob?.cancel()
                retries = 0
            }
        }

        /** Записва реалния битрейт на потока (от icy-br или от формата). */
        override fun onTracksChanged(tracks: Tracks) {
            val id = player.currentMediaItem?.mediaId ?: return
            var kbps = 0
            for (g in tracks.groups) {
                for (i in 0 until g.length) {
                    val f = g.getTrackFormat(i)
                    f.metadata?.let { md ->
                        for (j in 0 until md.length()) {
                            val e = md[j]
                            if (e is IcyHeaders && e.bitrate > 0) kbps = e.bitrate / 1000
                        }
                    }
                    if (kbps == 0) {
                        val b = if (f.averageBitrate > 0) f.averageBitrate else f.bitrate
                        if (b > 0) kbps = b / 1000
                    }
                }
            }
            if (kbps in 8..2000) scope.launch { prefs.setBitrate(id, kbps) }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) retries = 0
        }

        override fun onPlayerError(error: PlaybackException) {
            // Радио потоците понякога прекъсват – опитваме отново
            if (retries >= 10) return
            retries++
            val wait = 2000L * retries.coerceAtMost(5)
            scope.launch {
                delay(wait)
                if (player.playerError != null && player.mediaItemCount > 0) {
                    player.prepare()
                    player.play()
                }
            }
        }
    }

    private fun onStreamTitle(raw: String?) {
        if (raw == null || raw == lastTitle) return
        val station = Station.fromMediaItem(player.currentMediaItem) ?: return
        if (raw.equals(station.name, ignoreCase = true)) return
        lastTitle = raw

        val (artist, title) = TrackInfo.parse(raw)
        updateCurrentItem(title, artist, station.favicon)

        artJob?.cancel()
        artJob = scope.launch {
            if (artist != null) {
                val art = ArtworkFinder.find(artist, title)
                if (art != null && lastTitle == raw) updateCurrentItem(title, artist, art)
            } else {
                // само едно име – ако е изпълнител, показваме снимката му
                val art = ArtworkFinder.findArtistOnly(title)
                if (art != null && lastTitle == raw) updateCurrentItem(null, title, art)
            }
        }
    }

    /** Обновява заглавие/изпълнител/обложка – видими в приложението, известието и колата. */
    private fun updateCurrentItem(title: String?, artist: String?, artwork: String?) {
        val item = player.currentMediaItem ?: return
        val md = item.mediaMetadata.buildUpon()
            .setTitle(title)
            .setArtist(artist)
            .setArtworkUri(artwork?.takeIf { it.isNotBlank() }?.let(Uri::parse))
            .build()
        player.replaceMediaItem(player.currentMediaItemIndex, item.buildUpon().setMediaMetadata(md).build())
    }

    // ------------------------------------------------------------ Сесия

    private inner class SessionCallback : MediaSession.Callback {
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>
        ): ListenableFuture<MutableList<MediaItem>> {
            val resolved = mediaItems.map { item ->
                val uri = item.requestMetadata.mediaUri ?: item.localConfiguration?.uri
                if (uri != null) item.buildUpon().setUri(uri).build() else item
            }.toMutableList()
            return Futures.immediateFuture(resolved)
        }

        /** Play от Bluetooth/волана, когато нищо не свири – пуска последната станция. */
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            scope.launch {
                val st = prefs.lastStation.first()
                if (st == null) future.setException(UnsupportedOperationException("Няма последна станция"))
                else future.set(MediaSession.MediaItemsWithStartPosition(listOf(st.toMediaItem()), 0, C.TIME_UNSET))
            }
            return future
        }
    }
}
