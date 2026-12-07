package bg.bacho.radio

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest

class MainActivity : ComponentActivity() {

    private val vm: RadioViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) vm.autoplay(fromBoot = intent.getBooleanExtra(EXTRA_BOOT, false))
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF66BB6A),
                    secondary = Color(0xFFEF5350),
                    background = Color(0xFF121212),
                    surface = Color(0xFF121212),
                )
            ) { RadioScreen(vm) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_BOOT, false)) vm.autoplay(fromBoot = true)
    }

    companion object {
        const val EXTRA_BOOT = "from_boot"
    }
}

// ================================================================ Екран

@Composable
fun RadioScreen(vm: RadioViewModel) {
    val np by vm.nowPlaying.collectAsState()
    val favorites by vm.favorites.collectAsState()
    val all by vm.allStations.collectAsState()
    val loading by vm.loading.collectAsState()
    val error by vm.error.collectAsState()
    val volume by vm.volume.collectAsState()
    val settings by vm.settings.collectAsState()
    var showSettings by remember { mutableStateOf(false) }

    val favIds = favorites.map { it.id }.toSet()
    val isFav = np.station?.id in favIds

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            val landscape = maxWidth > maxHeight
            val player: @Composable (Modifier) -> Unit = { mod ->
                NowPlayingPane(
                    np = np, volume = volume, isFav = isFav, landscape = landscape,
                    onToggle = vm::togglePlay,
                    onVolume = vm::setVolumeLive,
                    onVolumeDone = vm::saveVolume,
                    onFav = { np.station?.let(vm::toggleFavorite) },
                    onSettings = { showSettings = true },
                    modifier = mod,
                )
            }
            val list: @Composable (Modifier) -> Unit = { mod ->
                StationsPane(
                    favorites = favorites, all = all, favIds = favIds,
                    currentId = np.station?.id, loading = loading, error = error,
                    onPlay = vm::play, onFav = vm::toggleFavorite, onReload = vm::loadStations,
                    modifier = mod,
                )
            }
            if (landscape) {
                // напр. мултимедия в кола
                Row(Modifier.fillMaxSize()) {
                    player(Modifier.weight(1f).fillMaxHeight())
                    list(Modifier.weight(1.2f).fillMaxHeight())
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    player(Modifier.fillMaxWidth())
                    list(Modifier.weight(1f).fillMaxWidth())
                }
            }
        }
    }

    if (showSettings) {
        SettingsDialog(
            settings = settings,
            onBoot = vm::setAutoplayBoot,
            onOpen = vm::setAutoplayOpen,
            onAdd = vm::addCustom,
            onDismiss = { showSettings = false },
        )
    }
}

// ================================================================ Сега свири

@Composable
fun NowPlayingPane(
    np: NowPlaying,
    volume: Float,
    isFav: Boolean,
    landscape: Boolean,
    onToggle: () -> Unit,
    onVolume: (Float) -> Unit,
    onVolumeDone: () -> Unit,
    onFav: () -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    Column(
        modifier
            .background(Brush.verticalGradient(listOf(Color(0xFF1B3A1E), MaterialTheme.colorScheme.background)))
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .let { if (landscape) it.verticalScroll(rememberScrollState()) else it },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                np.station?.name ?: "BG Радио",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, contentDescription = "Настройки") }
        }

        // Обложка
        Box(
            Modifier
                .widthIn(max = if (landscape) 220.dp else 260.dp)
                .fillMaxWidth(if (landscape) 0.7f else 0.62f)
                .aspectRatio(1f)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.Radio, null, Modifier.size(72.dp), tint = Color.Gray)
            if (np.artwork != null) {
                AsyncImage(
                    model = ImageRequest.Builder(context).data(np.artwork).crossfade(600).build(),
                    contentDescription = "Обложка",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        Text(
            np.title ?: if (np.station == null) "Изберете станция" else "",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        Text(
            np.artist ?: "",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (np.hasError) {
            Text("Няма връзка със станцията – опитвам отново…", color = MaterialTheme.colorScheme.secondary,
                style = MaterialTheme.typography.bodySmall)
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            IconButton(onClick = onFav, enabled = np.station != null) {
                Icon(
                    if (isFav) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                    contentDescription = "Любима",
                    tint = if (isFav) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface,
                )
            }
            FilledIconButton(onClick = onToggle, modifier = Modifier.size(64.dp)) {
                when {
                    np.isBuffering -> CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp,
                        color = MaterialTheme.colorScheme.onPrimary)
                    np.isPlaying -> Icon(Icons.Filled.Stop, "Спри", Modifier.size(36.dp))
                    else -> Icon(Icons.Filled.PlayArrow, "Пусни", Modifier.size(36.dp))
                }
            }
            Spacer(Modifier.width(48.dp))
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.AutoMirrored.Filled.VolumeDown, null)
            Slider(
                value = volume,
                onValueChange = onVolume,
                onValueChangeFinished = onVolumeDone,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            )
            Icon(Icons.AutoMirrored.Filled.VolumeUp, null)
        }
    }
}

// ================================================================ Списъци

@Composable
fun StationsPane(
    favorites: List<Station>,
    all: List<Station>,
    favIds: Set<String>,
    currentId: String?,
    loading: Boolean,
    error: String?,
    onPlay: (Station) -> Unit,
    onFav: (Station) -> Unit,
    onReload: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }

    Column(modifier) {
        TabRow(selectedTabIndex = tab) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Любими (${favorites.size})") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Всички (${all.size})") })
        }
        if (tab == 0) {
            if (favorites.isEmpty()) {
                Text(
                    "Още нямате любими станции.\nНатиснете ♡ до станция в „Всички“.",
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(32.dp),
                )
            } else {
                StationList(favorites, favIds, currentId, onPlay, onFav)
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp, top = 8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Търси станция или стил…") },
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onReload, enabled = !loading) { Icon(Icons.Filled.Refresh, "Обнови") }
            }
            if (loading && all.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
            if (error != null && all.isEmpty()) {
                Text(error, color = MaterialTheme.colorScheme.secondary, modifier = Modifier.padding(16.dp))
            }
            val q = query.trim()
            val filtered = if (q.isEmpty()) all else all.filter {
                it.name.contains(q, ignoreCase = true) || it.tags.contains(q, ignoreCase = true)
            }
            StationList(filtered, favIds, currentId, onPlay, onFav)
        }
    }
}

@Composable
fun StationList(
    stations: List<Station>,
    favIds: Set<String>,
    currentId: String?,
    onPlay: (Station) -> Unit,
    onFav: (Station) -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize()) {
        items(stations.distinctBy { it.id }, key = { it.id }) { st ->
            val current = st.id == currentId
            val fav = st.id in favIds
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { onPlay(st) }
                    .background(if (current) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f) else Color.Transparent)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.Radio, null, tint = Color.Gray)
                    if (st.favicon.isNotBlank()) {
                        AsyncImage(model = st.favicon, contentDescription = null,
                            contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        st.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
                        color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                    if (st.tags.isNotBlank()) {
                        Text(
                            st.tags.replace(",", ", "), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(onClick = { onFav(st) }) {
                    Icon(
                        if (fav) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                        contentDescription = "Любима",
                        tint = if (fav) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

// ================================================================ Настройки

@Composable
fun SettingsDialog(
    settings: AppSettings,
    onBoot: (Boolean) -> Unit,
    onOpen: (Boolean) -> Unit,
    onAdd: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var overlayGranted by remember { mutableStateOf(canDrawOverlays(context)) }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Затвори") } },
        title = { Text("Настройки") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SwitchRow("Пускане на последната станция при стартиране на устройството", settings.autoplayBoot, onBoot)
                SwitchRow("Пускане на последната станция при отваряне на приложението", settings.autoplayOpen, onOpen)

                if (Build.VERSION.SDK_INT >= 35 && settings.autoplayBoot) {
                    Text(
                        "На Android 15+ пускането след рестарт изисква разрешение „Показване върху други приложения“.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(
                        onClick = {
                            context.startActivity(
                                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.packageName))
                            )
                            overlayGranted = canDrawOverlays(context)
                        },
                        enabled = !overlayGranted,
                    ) { Text(if (overlayGranted) "Разрешението е дадено ✓" else "Дай разрешение") }
                }

                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                Text("Добави станция ръчно", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(name, { name = it }, label = { Text("Име") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth())
                OutlinedTextField(url, { url = it }, label = { Text("Адрес на потока (http…)") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { onAdd(name, url); name = ""; url = "" },
                    enabled = name.isNotBlank() && url.trim().startsWith("http"),
                ) { Text("Добави в любими") }
            }
        },
    )
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f).padding(end = 8.dp), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private fun canDrawOverlays(context: Context) = Settings.canDrawOverlays(context)
