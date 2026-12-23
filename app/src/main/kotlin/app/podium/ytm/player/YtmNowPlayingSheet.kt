package app.podium.ytm.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.podium.AppGraph
import app.podium.core.common.Outcome
import app.podium.core.designsystem.artwork.LocalArtworkLoader
import app.podium.core.designsystem.tonal.TonePalette
import app.podium.core.model.ArtistId
import app.podium.core.model.PlaylistId
import app.podium.core.model.Track
import app.podium.feature.online.OnlineActions
import app.podium.player.api.PlayIntent
import app.podium.player.api.PlaybackStatus
import app.podium.player.api.RepeatMode
import app.podium.ytm.YtmArtworkImage
import app.podium.ytm.YtmTheme
import app.podium.ytm.formatDurationMs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
fun YtmNowPlayingSheet(
    graph: AppGraph,
    actions: OnlineActions,
    onDismiss: () -> Unit,
    onOpenArtist: (ArtistId, String) -> Unit = { _, _ -> },
    onOpenCollection: (PlaylistId, String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    val colors = YtmTheme.colors
    val controller = graph.playbackController
    val snapshot by controller.snapshot.collectAsStateWithLifecycle()
    val item = snapshot.item
    val likedIds by graph.favorites.favorites.collectAsStateWithLifecycle()
    val artworkLoader = LocalArtworkLoader.current

    // Dynamic color extraction from album art (using Podium's TonePalette)
    var palette by remember { mutableStateOf(TonePalette.Neutral) }
    val artworkUri = item?.artworkUri
    LaunchedEffect(artworkUri) {
        if (artworkUri == null) {
            palette = TonePalette.Neutral
            return@LaunchedEffect
        }
        val extracted = withContext(Dispatchers.Default) {
            val bmp = artworkLoader.load(artworkUri, 96)?.asAndroidBitmap() ?: return@withContext TonePalette.Neutral
            val w = bmp.width
            val h = bmp.height
            if (w <= 0 || h <= 0) return@withContext TonePalette.Neutral
            val pixels = IntArray(w * h)
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)
            TonePalette.fromPixels(pixels)
        }
        palette = extracted
    }

    val topBg by animateColorAsState(
        targetValue = palette.surfaceHigh,
        animationSpec = tween(550),
        label = "ytm_np_top",
    )
    val midBg by animateColorAsState(
        targetValue = palette.surfaceLow,
        animationSpec = tween(550),
        label = "ytm_np_mid",
    )

    // 0 = Player, 1 = Up Next, 2 = Lyrics, 3 = Related
    var activeTab by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val dismissThresholdPx = with(density) { 140.dp.toPx() }
    val dismissOffsetY = remember { Animatable(0f) }

    var currentTrack by remember(item?.trackId) {
        mutableStateOf<Track?>(item?.trackId?.let { graph.catalog.cached(it) })
    }
    var resolvingLink by remember(item?.trackId) { mutableStateOf(false) }

    LaunchedEffect(item?.trackId) {
        val id = item?.trackId ?: return@LaunchedEffect
        if (currentTrack == null) {
            currentTrack = withContext(Dispatchers.IO) {
                (graph.catalog.get(id) as? Outcome.Success)?.value
            }
        }
    }

    fun openCurrentArtist() {
        val playing = item ?: return
        val knownArtist = currentTrack?.primaryArtists?.firstOrNull { it.id != null }
        val knownId = knownArtist?.id
        if (knownId != null) {
            onDismiss()
            onOpenArtist(knownId, knownArtist.name.ifBlank { playing.artistDisplay })
            return
        }
        val query = playing.artistDisplay.substringBefore(",").substringBefore(" feat.").substringBefore(" ft.").trim()
        if (query.isEmpty() || resolvingLink) return
        scope.launch {
            resolvingLink = true
            try {
                val res = graph.online.search(query, offset = 0, limit = 5)
                    .firstOrNull { it is Outcome.Success } as? Outcome.Success
                val artists = res?.value?.artists.orEmpty()
                val match = artists.firstOrNull { it.name.equals(query, ignoreCase = true) }
                    ?: artists.firstOrNull()
                if (match != null) {
                    onDismiss()
                    onOpenArtist(match.id, match.name)
                }
            } finally {
                resolvingLink = false
            }
        }
    }

    fun openCurrentAlbum() {
        val playing = item ?: return
        val knownAlbum = currentTrack?.album
        val knownId = knownAlbum?.id
        if (knownId != null) {
            onDismiss()
            onOpenCollection(PlaylistId(knownId.value), knownAlbum.title)
            return
        }
        val albumTitle = playing.albumTitle?.trim().orEmpty()
        if (albumTitle.isEmpty() || resolvingLink) return
        scope.launch {
            resolvingLink = true
            try {
                val query = "$albumTitle ${playing.artistDisplay}".trim()
                val res = graph.online.search(query, offset = 0, limit = 5)
                    .firstOrNull { it is Outcome.Success } as? Outcome.Success
                val albums = res?.value?.albums.orEmpty()
                val match = albums.firstOrNull { it.title.equals(albumTitle, ignoreCase = true) }
                    ?: albums.firstOrNull()
                if (match != null) {
                    onDismiss()
                    onOpenCollection(PlaylistId(match.id.value), match.title)
                }
            } finally {
                resolvingLink = false
            }
        }
    }

    val swipeDownModifier = Modifier.pointerInput(Unit) {
        detectVerticalDragGestures(
            onDragStart = { scope.launch { dismissOffsetY.stop() } },
            onVerticalDrag = { _, dragAmount ->
                scope.launch {
                    dismissOffsetY.snapTo((dismissOffsetY.value + dragAmount).coerceAtLeast(0f))
                }
            },
            onDragEnd = {
                scope.launch {
                    if (dismissOffsetY.value >= dismissThresholdPx) {
                        dismissOffsetY.snapTo(0f)
                        onDismiss()
                    } else {
                        dismissOffsetY.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow))
                    }
                }
            },
            onDragCancel = {
                scope.launch {
                    dismissOffsetY.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow))
                }
            },
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .offset { IntOffset(0, dismissOffsetY.value.roundToInt()) }
            .background(
                Brush.verticalGradient(
                    colors = listOf(topBg, midBg, colors.background),
                ),
            )
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top bar (swipe down handle)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(swipeDownModifier)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowDown,
                        contentDescription = "Collapse",
                        tint = colors.onSurface,
                        modifier = Modifier.size(30.dp),
                    )
                }
                val canClickAlbum = !item?.albumTitle.isNullOrBlank()
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(enabled = canClickAlbum) { openCurrentAlbum() }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = item?.albumTitle ?: "Now playing",
                        style = YtmTheme.type.labelMedium,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (canClickAlbum) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = "Open album",
                            tint = colors.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                Spacer(Modifier.width(48.dp))
            }

            if (item == null) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "Nothing playing",
                        style = YtmTheme.type.titleLarge,
                        color = colors.onSurfaceVariant,
                    )
                }
            } else {
                AnimatedContent(
                    targetState = activeTab,
                    transitionSpec = {
                        (fadeIn(tween(190)) + slideInVertically(tween(190)) { it / 20 }) togetherWith
                            fadeOut(tween(130))
                    },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    label = "ytm_np_tab_content",
                ) { tab ->
                    if (tab == 0) {
                        // Full player view
                        val isPlaying = snapshot.intent == PlayIntent.PLAY
                        val isLiked = item.trackId in likedIds

                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.SpaceEvenly,
                        ) {
                            Box(modifier = swipeDownModifier) {
                                YtmArtworkImage(
                                    uri = item.artworkUri,
                                    size = 300.dp,
                                    fallbackText = item.title,
                                    cornerRadius = 12.dp,
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.title,
                                        style = YtmTheme.type.headlineLarge,
                                        color = colors.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    val canClickArtist = item.artistDisplay.isNotBlank()
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable(enabled = canClickArtist) { openCurrentArtist() }
                                            .padding(vertical = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = item.artistDisplay,
                                            style = YtmTheme.type.bodyLarge,
                                            color = colors.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        if (canClickArtist) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                                contentDescription = "Open artist",
                                                tint = colors.onSurfaceVariant,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                }
                                IconButton(onClick = { graph.favorites.toggle(item.trackId) }) {
                                    Icon(
                                        imageVector = if (isLiked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                                        contentDescription = "Like",
                                        tint = if (isLiked) colors.primary else colors.onSurface,
                                    )
                                }
                            }

                            // Seekbar
                            val durationMs = item.durationMs ?: 0L
                            var isDragging by remember(item.uid) { mutableStateOf(false) }
                            var sliderPos by remember(item.uid) { mutableFloatStateOf(0f) }
                            var positionMs by remember(item.uid) { mutableLongStateOf(0L) }

                            LaunchedEffect(item.uid, durationMs, isPlaying, isDragging) {
                                while (isActive && !isDragging) {
                                    val currentPos = controller.positionMs().coerceAtLeast(0L)
                                    positionMs = currentPos
                                    sliderPos = if (durationMs > 0L) {
                                        (currentPos.toFloat() / durationMs).coerceIn(0f, 1f)
                                    } else 0f
                                    delay(if (isPlaying) 250L else 800L)
                                }
                            }

                            Column(modifier = Modifier.fillMaxWidth()) {
                                Slider(
                                    value = sliderPos,
                                    onValueChange = {
                                        isDragging = true
                                        sliderPos = it
                                    },
                                    onValueChangeFinished = {
                                        if (durationMs > 0L && snapshot.controls.seek) {
                                            val targetMs = (sliderPos * durationMs).toLong()
                                            positionMs = targetMs
                                            controller.seekTo(targetMs)
                                        }
                                        isDragging = false
                                    },
                                    enabled = snapshot.controls.seek && durationMs > 0L,
                                    colors = SliderDefaults.colors(
                                        thumbColor = colors.onSurface,
                                        activeTrackColor = colors.onSurface,
                                        inactiveTrackColor = Color.White.copy(alpha = 0.25f),
                                    ),
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    val displayPosMs = if (isDragging && durationMs > 0L) {
                                        (sliderPos * durationMs).toLong()
                                    } else positionMs
                                    Text(
                                        text = formatDurationMs(displayPosMs),
                                        style = YtmTheme.type.labelSmall,
                                        color = colors.onSurfaceVariant,
                                    )
                                    Text(
                                        text = if (durationMs > 0L) formatDurationMs(durationMs) else "--:--",
                                        style = YtmTheme.type.labelSmall,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                            }

                            // Transport controls
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconButton(
                                    onClick = { controller.setShuffle(!snapshot.shuffleEnabled) },
                                    enabled = snapshot.controls.shuffle,
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Shuffle,
                                        contentDescription = "Shuffle",
                                        tint = if (snapshot.shuffleEnabled) colors.onSurface else colors.onSurfaceMuted,
                                    )
                                }
                                IconButton(
                                    onClick = { controller.previous() },
                                    enabled = snapshot.controls.previous,
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.SkipPrevious,
                                        contentDescription = "Previous",
                                        tint = colors.onSurface,
                                        modifier = Modifier.size(36.dp),
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .size(68.dp)
                                        .clip(CircleShape)
                                        .background(colors.onSurface)
                                        .clickable(enabled = snapshot.controls.playPause) {
                                            controller.togglePlayPause()
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    val isBuffering = snapshot.status is PlaybackStatus.Loading ||
                                        snapshot.status is PlaybackStatus.Buffering
                                    if (isBuffering) {
                                        CircularProgressIndicator(
                                            color = colors.background,
                                            strokeWidth = 3.dp,
                                            modifier = Modifier.size(30.dp),
                                        )
                                    } else {
                                        Icon(
                                            imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                            contentDescription = if (isPlaying) "Pause" else "Play",
                                            tint = colors.background,
                                            modifier = Modifier.size(36.dp),
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = { controller.next() },
                                    enabled = snapshot.controls.next,
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.SkipNext,
                                        contentDescription = "Next",
                                        tint = colors.onSurface,
                                        modifier = Modifier.size(36.dp),
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        val nextRepeat = when (snapshot.repeatMode) {
                                            RepeatMode.OFF -> RepeatMode.ALL
                                            RepeatMode.ALL -> RepeatMode.ONE
                                            RepeatMode.ONE -> RepeatMode.OFF
                                        }
                                        controller.setRepeat(nextRepeat)
                                    },
                                    enabled = snapshot.controls.repeat,
                                ) {
                                    Icon(
                                        imageVector = if (snapshot.repeatMode == RepeatMode.ONE) {
                                            Icons.Filled.RepeatOne
                                        } else {
                                            Icons.Filled.Repeat
                                        },
                                        contentDescription = "Repeat",
                                        tint = if (snapshot.repeatMode != RepeatMode.OFF) {
                                            colors.onSurface
                                        } else {
                                            colors.onSurfaceMuted
                                        },
                                    )
                                }
                            }
                        }
                    } else {
                        // Tab content (Up Next / Lyrics / Related)
                        Box(modifier = Modifier.fillMaxSize()) {
                            when (tab) {
                                1 -> YtmUpNextTab(graph = graph)
                                2 -> YtmLyricsTab(graph = graph)
                                3 -> YtmRelatedTab(graph = graph, actions = actions)
                            }
                        }
                    }
                }
            }

            // Bottom 3-tab switcher (plus Player toggle if currently in a sub-tab)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                val tabs = listOf(1 to "UP NEXT", 2 to "LYRICS", 3 to "RELATED")
                tabs.forEach { (tabIndex, label) ->
                    val selected = activeTab == tabIndex
                    val tabBg by animateColorAsState(
                        targetValue = if (selected) Color.White.copy(alpha = 0.16f) else Color.Transparent,
                        animationSpec = tween(180),
                        label = "np_tab_bg",
                    )
                    val tabFg by animateColorAsState(
                        targetValue = if (selected) colors.onSurface else colors.onSurfaceVariant,
                        animationSpec = tween(180),
                        label = "np_tab_fg",
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(tabBg)
                            .clickable { activeTab = if (selected) 0 else tabIndex }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Text(
                            text = label,
                            style = YtmTheme.type.labelMedium.copy(
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            ),
                            color = tabFg,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}
