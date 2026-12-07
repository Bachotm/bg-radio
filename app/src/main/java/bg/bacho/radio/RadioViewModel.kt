package bg.bacho.radio

import android.app.Application
import android.content.ComponentName
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import java.util.UUID

data class NowPlaying(
    val station: Station? = null,
    val title: String? = null,
    val artist: String? = null,
    val artwork: String? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val hasError: Boolean = false,
)

class RadioViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = Prefs(app)
    private val connected = CompletableDeferred<MediaController>()
    private var controller: MediaController? = null

    val nowPlaying = MutableStateFlow(NowPlaying())
    val allStations = MutableStateFlow<List<Station>>(emptyList())
    val loading = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    val volume = MutableStateFlow(1f)

    val favorites: StateFlow<List<Station>> =
        prefs.favorites.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val settings: StateFlow<AppSettings> =
        prefs.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    init {
        viewModelScope.launch { volume.value = prefs.volume.first() }
        viewModelScope.launch {
            val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
            val c = MediaController.Builder(app, token).buildAsync().await()
            c.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = update(player)
            })
            update(c)
            controller = c
            connected.complete(c)
        }
        loadStations()
    }

    override fun onCleared() {
        controller?.release()
    }

    private fun update(p: Player) {
        val item = p.currentMediaItem
        val station = Station.fromMediaItem(item)
        val md = p.mediaMetadata
        val raw = md.title?.toString() ?: item?.mediaMetadata?.title?.toString()
        val (parsedArtist, parsedTitle) = raw?.let { TrackInfo.parse(it) } ?: (null to null)
        val artist = md.artist?.toString() ?: item?.mediaMetadata?.artist?.toString() ?: parsedArtist
        val title = (if (parsedArtist != null) parsedTitle else raw)
            ?.takeUnless { station != null && it.equals(station.name, ignoreCase = true) }
        nowPlaying.value = NowPlaying(
            station = station,
            title = title,
            artist = artist,
            artwork = (md.artworkUri ?: item?.mediaMetadata?.artworkUri)?.toString()
                ?: station?.favicon?.takeIf { it.isNotBlank() },
            isPlaying = p.isPlaying,
            isBuffering = p.playWhenReady && p.playbackState == Player.STATE_BUFFERING,
            hasError = p.playerError != null,
        )
    }

    fun loadStations() {
        viewModelScope.launch {
            if (allStations.value.isEmpty()) allStations.value = prefs.cachedStations.first()
            loading.value = true
            error.value = null
            try {
                val list = RadioBrowser.bulgarianStations()
                allStations.value = list
                prefs.setCache(list)
            } catch (e: Exception) {
                error.value = "Списъкът не се зареди: ${e.message ?: "няма връзка"}"
            } finally {
                loading.value = false
            }
        }
    }

    fun play(station: Station) {
        viewModelScope.launch {
            prefs.setLastStation(station)
            val c = connected.await()
            c.setMediaItem(station.toMediaItem())
            c.prepare()
            c.play()
        }
    }

    fun togglePlay() {
        viewModelScope.launch {
            val c = connected.await()
            when {
                c.playWhenReady && c.playbackState != Player.STATE_IDLE -> c.stop()
                c.mediaItemCount > 0 -> {
                    // при живо радио започваме отначало, а не от стария буфер
                    c.seekToDefaultPosition()
                    c.prepare()
                    c.play()
                }
                else -> prefs.lastStation.first()?.let { play(it) }
            }
        }
    }

    /** Пуска последната станция при отваряне на приложението или след рестарт (Android 15+). */
    fun autoplay(fromBoot: Boolean) {
        viewModelScope.launch {
            val s = prefs.settings.first()
            if (!(if (fromBoot) s.autoplayBoot else s.autoplayOpen)) return@launch
            val st = prefs.lastStation.first() ?: return@launch
            val c = connected.await()
            if (c.playWhenReady && c.playbackState != Player.STATE_IDLE) return@launch
            play(st)
        }
    }

    fun setVolumeLive(v: Float) {
        volume.value = v
        controller?.volume = v
    }

    fun saveVolume() {
        viewModelScope.launch { prefs.setVolume(volume.value) }
    }

    fun toggleFavorite(s: Station) {
        viewModelScope.launch { prefs.toggleFavorite(s) }
    }

    fun addCustom(name: String, url: String) {
        val st = Station("custom-" + UUID.randomUUID(), name.trim(), url.trim())
        viewModelScope.launch { prefs.addFavorite(st) }
    }

    fun setAutoplayBoot(v: Boolean) {
        viewModelScope.launch { prefs.setAutoplayBoot(v) }
    }

    fun setAutoplayOpen(v: Boolean) {
        viewModelScope.launch { prefs.setAutoplayOpen(v) }
    }
}
