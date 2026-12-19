package bg.bacho.radio

import android.app.PendingIntent
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.util.concurrent.atomic.AtomicLong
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
import androidx.media3.extractor.metadata.id3.TextInformationFrame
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

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private lateinit var player: ExoPlayer
    private lateinit var prefs: Prefs
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var currentId: String? = null
    private var lastTitle: String? = null
    private var artJob: Job? = null
    private var retries = 0

    // връзка: watchdog при дълго буфериране и повторно свързване при нова мрежа
    private var watchdog: Job? = null
    private var retryJob: Job? = null
    private var connectivity: ConnectivityManager? = null
    private val netCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            scope.launch {
                delay(1500)
                if (player.playerError != null || stuckBuffering()) reconnect()
            }
        }
    }

    // измерване на битрейта по изтеглените байтове, когато потокът не го праща
    private val bytesLoaded = AtomicLong()
    private var headerKbps = 0
    private var measureJob: Job? = null
    private var bufferEvents = 0
    private val transferListener = object : TransferListener {
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
        override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
            if (isNetwork) bytesLoaded.addAndGet(bytesTransferred.toLong())
        }
        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
    }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true) // http <-> https пренасочвания на потоците
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(10_000)
            .setUserAgent("BgRadio/1.5 (Android)")
        val dataSource = DefaultDataSource.Factory(this, http).setTransferListener(transferListener)
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource))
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

        connectivity = getSystemService(ConnectivityManager::class.java)
        runCatching { connectivity?.registerDefaultNetworkCallback(netCallback) }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        runCatching { connectivity?.unregisterNetworkCallback(netCallback) }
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
            // HLS/AAC потоци пращат изпълнител и песен като ID3 тагове (TPE1 / TIT2)
            var id3Artist: String? = null
            var id3Title: String? = null
            for (i in 0 until metadata.length()) {
                val e = metadata[i]
                if (e is TextInformationFrame) {
                    val v = e.values.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                    when (e.id) {
                        "TPE1" -> id3Artist = v
                        "TIT2" -> id3Title = v
                    }
                }
            }
            if (id3Artist != null || id3Title != null) {
                if (id3Artist == null) onStreamTitle(id3Title) // може да е "Изпълнител - Песен"
                else onTrack(id3Artist, id3Title)
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // replaceMediaItem (нова обложка) също вика това – нулираме само при смяна на станция
            if (mediaItem?.mediaId != currentId) {
                currentId = mediaItem?.mediaId
                lastTitle = null
                artJob?.cancel()
                retries = 0
                headerKbps = 0
                measureJob?.cancel()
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
            if (kbps in 8..2000) {
                headerKbps = kbps
                measureJob?.cancel()
                scope.launch { prefs.setBitrate(id, kbps) }
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            watchdog?.cancel()
            when (playbackState) {
                Player.STATE_READY -> {
                    retries = 0
                    if (headerKbps == 0 && measureJob?.isActive != true) startMeasure()
                }
                Player.STATE_BUFFERING -> {
                    bufferEvents++
                    // ако виси над 20 s (смяна на клетка, лош сигнал) – свързваме наново
                    if (player.playWhenReady) watchdog = scope.launch {
                        delay(20_000)
                        if (stuckBuffering()) reconnect()
                    }
                }
                Player.STATE_ENDED -> {
                    // живо радио не трябва да "свършва" – сървърът е затворил връзката
                    if (player.playWhenReady) {
                        val wait = minOf(1000L * (retries + 1), 10_000L)
                        retries++
                        scope.launch { delay(wait); if (player.playbackState == Player.STATE_ENDED) reconnect() }
                    }
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            // опитваме отново без ограничение, докато потребителят не спре
            retryJob?.cancel()
            val wait = minOf(2000L * (retries + 1), 10_000L)
            retries++
            retryJob = scope.launch {
                delay(wait)
                if (player.playerError != null) reconnect()
            }
        }
    }

    private fun stuckBuffering() = player.playWhenReady && player.playbackState == Player.STATE_BUFFERING

    private fun reconnect() {
        if (player.mediaItemCount == 0) return
        player.stop()
        player.seekToDefaultPosition()
        player.prepare()
        player.play()
    }

    /** Мери изтеглените данни 30 s, след като буферът се е напълнил. */
    private fun startMeasure() {
        val id = player.currentMediaItem?.mediaId ?: return
        measureJob = scope.launch {
            delay(45_000)
            val events = bufferEvents
            val b0 = bytesLoaded.get()
            val t0 = SystemClock.elapsedRealtime()
            delay(30_000)
            if (player.currentMediaItem?.mediaId != id || !player.isPlaying || events != bufferEvents) return@launch
            val ms = SystemClock.elapsedRealtime() - t0
            val kbps = ((bytesLoaded.get() - b0) * 8 / ms).toInt() // bit/ms = kbit/s
            if (kbps in 8..2000 && headerKbps == 0) prefs.setBitrate(id, roundKbps(kbps))
        }
    }

    private fun roundKbps(k: Int): Int {
        val std = listOf(24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
        val n = std.minBy { kotlin.math.abs(it - k) }
        return if (kotlin.math.abs(n - k) <= k * 0.12) n else k
    }

    private fun onStreamTitle(raw: String?) {
        if (raw == null) return
        val (artist, title) = TrackInfo.parse(raw)
        if (artist == null) onTrack(null, title) else onTrack(artist, title)
    }

    /** Изпълнител + песен, или само едно име (тогава го третираме като изпълнител). */
    private fun onTrack(artistIn: String?, titleIn: String?) {
        val artist = artistIn?.trim()?.takeIf { it.isNotEmpty() }
        val title = titleIn?.trim()?.trimEnd('-', ' ')?.takeIf { it.isNotEmpty() }
        val key = "${artist.orEmpty()}|${title.orEmpty()}"
        if ((artist == null && title == null) || key == lastTitle) return
        val station = Station.fromMediaItem(player.currentMediaItem) ?: return
        if (artist == null && title.equals(station.name, ignoreCase = true)) return
        lastTitle = key

        val onlyName = if (artist == null || title == null) artist ?: title else null
        if (onlyName != null) updateCurrentItem(null, onlyName, station.favicon)
        else updateCurrentItem(title, artist, station.favicon)

        artJob?.cancel()
        artJob = scope.launch {
            val art = if (onlyName != null) {
                ArtworkFinder.findArtistOnly(onlyName)
            } else {
                ArtworkFinder.find(artist!!, title!!)
            }
            if (art != null && lastTitle == key) {
                if (onlyName != null) updateCurrentItem(null, onlyName, art)
                else updateCurrentItem(title, artist, art)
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
