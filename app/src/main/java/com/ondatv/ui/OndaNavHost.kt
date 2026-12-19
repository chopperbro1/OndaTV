package com.ondatv.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.ondatv.AppContainer
import com.ondatv.data.model.ContentKind
import com.ondatv.data.model.Playlist
import com.ondatv.data.repo.CatalogRepository
import com.ondatv.data.repo.PlaybackKeys
import com.ondatv.data.remote.xtream.XtreamUrls
import com.ondatv.data.settings.resolveActivePlaylist
import com.ondatv.ui.common.StatusMessage
import com.ondatv.ui.common.ambientBackground
import com.ondatv.ui.detail.DetailScreen
import com.ondatv.ui.detail.DetailTarget
import com.ondatv.ui.detail.DetailViewModel
import com.ondatv.ui.home.BrowseDestination
import com.ondatv.ui.home.BrowseViewModel
import com.ondatv.ui.home.HomeScreen
import com.ondatv.ui.onboarding.OnboardingScreen
import com.ondatv.ui.onboarding.OnboardingViewModel
import com.ondatv.ui.player.PlaybackHandoff
import com.ondatv.ui.player.PlaybackRequest
import com.ondatv.ui.player.PlayerScreen
import com.ondatv.ui.player.PlayerViewModel
import com.ondatv.ui.search.SearchScreen
import com.ondatv.ui.search.SearchViewModel
import com.ondatv.ui.settings.SettingsScreen
import com.ondatv.ui.settings.SettingsViewModel

private object Routes {
    const val LOADING = "loading"
    const val ONBOARDING = "onboarding"
    const val HOME = "home/{playlistId}"
    const val SEARCH = "search/{playlistId}"
    const val SETTINGS = "settings/{playlistId}"
    const val CHANNEL = "channel/{playlistId}/{streamId}"
    const val MOVIE = "movie/{playlistId}/{streamId}"
    const val SERIES = "series/{playlistId}/{seriesId}"
    const val PLAYER = "player"

    fun home(id: Long) = "home/$id"
    fun search(id: Long) = "search/$id"
    fun settings(id: Long) = "settings/$id"
    fun channel(playlistId: Long, streamId: Int) = "channel/$playlistId/$streamId"
    fun movie(playlistId: Long, streamId: Int) = "movie/$playlistId/$streamId"
    fun series(playlistId: Long, seriesId: Int) = "series/$playlistId/$seriesId"
}

/**
 * The app's navigation graph.
 *
 * The start destination is decided asynchronously — whether a playlist exists
 * is a database read — so the graph opens on a loading route and replaces it,
 * rather than guessing and then flashing the wrong screen.
 */
@Composable
fun OndaNavHost(container: AppContainer) {
    val navController = rememberNavController()
    val handoff = container.playbackHandoff
    // Some destinations (a Continue Watching episode) have to be resolved
    // against the local catalogue before they can be navigated to, so
    // navigation happens on a scope rather than in the click handler itself.
    val navScope = rememberCoroutineScope()

    // A detail navigation suspends on Room reads before it navigates. A
    // second OK press in that gap — or on the same screen before the
    // transition lands — must not stack a second detail or player on top.
    var detailNavPending by remember { mutableStateOf(false) }
    val openDetail: (NavBackStackEntry, Long, BrowseDestination) -> Unit = { origin, playlistId, destination ->
        // Only from the screen that is current: a press still delivered to
        // Home while it animates out must not navigate a second time.
        if (!detailNavPending && navController.currentBackStackEntry == origin) {
            detailNavPending = true
            navScope.launch {
                try {
                    navController.navigateToDetail(container.catalog, playlistId, destination, handoff) {
                        // Still where the press happened, or the viewer has
                        // already moved on and this navigation is stale.
                        navController.currentBackStackEntry == origin
                    }
                } finally {
                    detailNavPending = false
                }
            }
        }
    }
    var startResolved by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (navController.currentDestination?.route != Routes.LOADING) {
            startResolved = true
            return@LaunchedEffect
        }
        val existing = container.openingPlaylist()
        startResolved = true
        if (navController.currentDestination?.route != Routes.LOADING) return@LaunchedEffect
        navController.navigate(
            if (existing != null) Routes.home(existing.id) else Routes.ONBOARDING
        ) {
            popUpTo(Routes.LOADING) { inclusive = true }
        }
    }

    // Guide data ages out a day or so after a sync, so refresh it on every
    // return to the foreground (ON_START is re-delivered when the observer is
    // added, which covers the first open too) and every 30 minutes while the
    // app stays open. Each check is one Room read; see AutoSyncPolicy.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START &&
                navController.currentDestination?.route != Routes.PLAYER
            ) {
                navScope.launch { container.autoSyncIfNeeded() }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(30 * 60 * 1000L)
                if (navController.currentDestination?.route != Routes.PLAYER) {
                    container.autoSyncIfNeeded()
                }
            }
        }
    }

    NavHost(
        navController = navController,
        startDestination = Routes.LOADING,
        enterTransition = {
            fadeIn(tween(durationMillis = 180, easing = FastOutSlowInEasing)) +
                scaleIn(
                    initialScale = 0.985f,
                    animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                )
        },
        exitTransition = {
            fadeOut(tween(durationMillis = 140, easing = FastOutSlowInEasing))
        },
        popEnterTransition = {
            fadeIn(tween(durationMillis = 160, easing = FastOutSlowInEasing))
        },
        popExitTransition = {
            fadeOut(tween(durationMillis = 150, easing = FastOutSlowInEasing)) +
                scaleOut(
                    targetScale = 0.985f,
                    animationSpec = tween(durationMillis = 150, easing = FastOutSlowInEasing),
                )
        },
    ) {

        composable(Routes.LOADING) {
            Box(Modifier.fillMaxSize().ambientBackground()) {
                StatusMessage(text = if (startResolved) "" else "OndaTV")
            }
        }

        composable(Routes.ONBOARDING) {
            val viewModel: OnboardingViewModel = viewModel(
                factory = factory {
                    OnboardingViewModel(
                        container.playlists,
                        container.sync,
                        container.settings,
                        container.metadata,
                    )
                }
            )
            OnboardingScreen(
                viewModel = viewModel,
                onDone = { playlistId ->
                    navScope.launch {
                        // Stored before leaving, so that being closed right
                        // after still opens on the new playlist next time.
                        container.settings.setActivePlaylistId(playlistId)
                        navController.navigate(Routes.home(playlistId)) {
                            popUpTo(Routes.ONBOARDING) { inclusive = true }
                        }
                    }
                },
            )
        }

        composable(
            Routes.HOME,
            arguments = listOf(navArgument("playlistId") { type = NavType.LongType }),
        ) { entry ->
            val playlistId = entry.arguments?.getLong("playlistId") ?: return@composable
            val viewModel: BrowseViewModel = viewModel(
                factory = factory {
                    BrowseViewModel(container.catalog, container.sync, container.metadata, container.settings)
                }
            )
            HomeScreen(
                viewModel = viewModel,
                playlistId = playlistId,
                onOpenSearch = { navController.navigate(Routes.search(playlistId)) },
                onOpenSettings = { navController.navigate(Routes.settings(playlistId)) },
                onNavigate = { destination -> openDetail(entry, playlistId, destination) },
            )
        }

        composable(
            Routes.SEARCH,
            arguments = listOf(navArgument("playlistId") { type = NavType.LongType }),
        ) { entry ->
            val playlistId = entry.arguments?.getLong("playlistId") ?: return@composable
            val viewModel: SearchViewModel = viewModel(
                factory = factory { SearchViewModel(container.catalog, container.metadata, container.settings) }
            )
            SearchScreen(
                viewModel = viewModel,
                playlistId = playlistId,
                onNavigate = { destination -> openDetail(entry, playlistId, destination) },
            )
        }

        composable(
            Routes.SETTINGS,
            arguments = listOf(navArgument("playlistId") { type = NavType.LongType }),
        ) { entry ->
            val playlistId = entry.arguments?.getLong("playlistId") ?: return@composable
            val viewModel: SettingsViewModel = viewModel(
                factory = factory {
                    SettingsViewModel(
                        container.catalog,
                        container.playlists,
                        container.sync,
                        container.settings,
                        container.metadata,
                    )
                }
            )
            SettingsScreen(
                viewModel = viewModel,
                playlistId = playlistId,
                onPlaylistRemoved = {
                    navScope.launch {
                        val next = container.openingPlaylist()
                        navController.navigate(
                            if (next != null) Routes.home(next.id) else Routes.ONBOARDING
                        ) {
                            popUpTo(0) { inclusive = true }
                        }
                    }
                },
                // The whole stack goes: every screen on it belongs to the
                // playlist being left.
                onSwitchPlaylist = { id ->
                    navController.navigate(Routes.home(id)) {
                        popUpTo(0) { inclusive = true }
                    }
                },
            )
        }

        composable(
            Routes.CHANNEL,
            arguments = listOf(
                navArgument("playlistId") { type = NavType.LongType },
                navArgument("streamId") { type = NavType.IntType },
            ),
        ) { entry ->
            val playlistId = entry.arguments?.getLong("playlistId") ?: return@composable
            val streamId = entry.arguments?.getInt("streamId") ?: return@composable
            DetailRoute(
                container = container,
                target = DetailTarget.Channel(playlistId, streamId),
                handoff = handoff,
                onPlay = { navController.navigate(Routes.PLAYER) { launchSingleTop = true } },
                onBack = { navController.safePopBackStack(entry) },
            )
        }

        composable(
            Routes.MOVIE,
            arguments = listOf(
                navArgument("playlistId") { type = NavType.LongType },
                navArgument("streamId") { type = NavType.IntType },
            ),
        ) { entry ->
            val playlistId = entry.arguments?.getLong("playlistId") ?: return@composable
            val streamId = entry.arguments?.getInt("streamId") ?: return@composable
            DetailRoute(
                container = container,
                target = DetailTarget.MovieTarget(playlistId, streamId),
                handoff = handoff,
                onPlay = { navController.navigate(Routes.PLAYER) { launchSingleTop = true } },
                onBack = { navController.safePopBackStack(entry) },
            )
        }

        composable(
            Routes.SERIES,
            arguments = listOf(
                navArgument("playlistId") { type = NavType.LongType },
                navArgument("seriesId") { type = NavType.IntType },
            ),
        ) { entry ->
            val playlistId = entry.arguments?.getLong("playlistId") ?: return@composable
            val seriesId = entry.arguments?.getInt("seriesId") ?: return@composable
            DetailRoute(
                container = container,
                target = DetailTarget.SeriesTarget(playlistId, seriesId),
                handoff = handoff,
                onPlay = { navController.navigate(Routes.PLAYER) { launchSingleTop = true } },
                onBack = { navController.safePopBackStack(entry) },
            )
        }

        composable(
            Routes.PLAYER,
            enterTransition = { EnterTransition.None },
            exitTransition = { ExitTransition.None },
            popEnterTransition = { EnterTransition.None },
            popExitTransition = { ExitTransition.None },
        ) { entry ->
            // Peeked rather than taken: a recomposition of this route must not
            // find the request already consumed and show an error instead of
            // the video. After process death, handoff is empty — pop back
            // instead of leaving the viewer on a dead player.
            val request = handoff.peek()
            if (request == null) {
                LaunchedEffect(Unit) {
                    if (navController.previousBackStackEntry != null &&
                        navController.currentBackStackEntry == entry
                    ) {
                        navController.popBackStack()
                    }
                }
                return@composable
            }
            val viewModel: PlayerViewModel = viewModel(
                factory = factory {
                    PlayerViewModel(container.catalog, container.settings, container.appScope)
                }
            )
            PlayerScreen(
                viewModel = viewModel,
                request = request,
                onExit = { navController.safePopBackStack(entry) },
            )
        }
    }
}

/**
 * Pops [entry] only when it is still the active, resumed destination and there
 * is a previous entry to return to, preventing double-Back or held Back from
 * popping HOME into a blank screen.
 */
private fun NavController.safePopBackStack(entry: NavBackStackEntry) {
    if (previousBackStackEntry != null &&
        currentBackStackEntry == entry &&
        entry.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    ) {
        popBackStack()
    }
}

/** The playlist to open now, or null when there is none and onboarding is due. */
private suspend fun AppContainer.openingPlaylist(): Playlist? =
    resolveActivePlaylist(settings.currentActivePlaylistId(), catalog.playlists().first())

@Composable
private fun DetailRoute(
    container: AppContainer,
    target: DetailTarget,
    handoff: PlaybackHandoff,
    onPlay: () -> Unit,
    onBack: () -> Unit,
) {
    val viewModel: DetailViewModel = viewModel(
        key = target.toString(),
        factory = factory { DetailViewModel(container.catalog, container.metadata, container.settings) },
    )
    DetailScreen(
        viewModel = viewModel,
        target = target,
        onPlay = { request ->
            handoff.offer(request)
            onPlay()
        },
        onBack = onBack,
    )
}

/**
 * Routes a tile press.
 *
 * A Continue Watching tile carries only its media key, so it is resolved back
 * into the title it points at here rather than storing a second copy of the
 * destination alongside the progress row.
 *
 * Episode keys are the interesting case: the progress row is per episode, so
 * landing on the series page would lose the resume point. The episode is read
 * back from the local cache and handed straight to the player, resuming where
 * the viewer stopped. Anything unresolvable is a no-op rather than a wrong
 * destination — but a key the app itself wrote should always resolve.
 */
private suspend fun androidx.navigation.NavController.navigateToDetail(
    catalog: CatalogRepository,
    playlistId: Long,
    destination: BrowseDestination,
    handoff: PlaybackHandoff,
    stillCurrent: () -> Boolean = { true },
) {
    fun go(route: String) {
        if (!stillCurrent()) return
        this.navigate(route) { if (route == Routes.PLAYER) launchSingleTop = true }
    }
    when (destination) {
        is BrowseDestination.Channel -> go(Routes.channel(playlistId, destination.streamId))
        is BrowseDestination.ChannelNow -> {
            val stream = catalog.liveStream(playlistId, destination.streamId) ?: return
            val playlist = catalog.playlist(playlistId) ?: return
            // The stored guide only: asking the panel (get_short_epg) here
            // would hold the press on a network round trip. Without a stored
            // programme the player opens with just the channel name.
            val now = catalog.onNow(playlistId, listOf(stream)).values
                .firstOrNull { it.isLiveAt(System.currentTimeMillis()) }
            if (!stillCurrent()) return
            handoff.offer(
                PlaybackRequest(
                    url = XtreamUrls.live(playlist, stream),
                    title = stream.name,
                    subtitle = now?.title,
                    mediaKey = PlaybackKeys.of(stream),
                    playlistId = playlistId,
                    kind = ContentKind.LIVE,
                    posterUrl = stream.logoUrl,
                ),
            )
            go(Routes.PLAYER)
        }
        is BrowseDestination.Movie -> go(Routes.movie(playlistId, destination.streamId))
        is BrowseDestination.Series -> go(Routes.series(playlistId, destination.seriesId))
        is BrowseDestination.ResumeKey -> {
            // `kind:playlistId:id` — the id is the remainder of the key, and
            // is only parsed as a number for the kinds whose routes take one:
            // an episode id is a provider string, and rejecting a key for not
            // being numeric would strand exactly the rows this branch exists
            // to resume.
            val parts = destination.mediaKey.split(":", limit = 3)
            if (parts.size != 3) return
            val rawId = parts[2]
            when (parts[0]) {
                "movie" -> rawId.toIntOrNull()?.let { go(Routes.movie(playlistId, it)) }
                "live" -> rawId.toIntOrNull()?.let { go(Routes.channel(playlistId, it)) }
                "series" -> rawId.toIntOrNull()?.let { go(Routes.series(playlistId, it)) }
                "episode" -> {
                    val episode = catalog.episode(playlistId, rawId) ?: return
                    val playlist = catalog.playlist(playlistId) ?: return
                    val series = catalog.seriesById(playlistId, episode.seriesId)
                    val resume = catalog.progressFor(destination.mediaKey)?.positionMs ?: 0L
                    if (!stillCurrent()) return
                    handoff.offer(
                        PlaybackRequest(
                            url = XtreamUrls.episode(playlist, episode),
                            title = series?.name?.let { "$it — ${episode.title}" } ?: episode.title,
                            subtitle = "Season ${episode.season}, episode ${episode.episodeNum}",
                            mediaKey = destination.mediaKey,
                            playlistId = playlistId,
                            kind = ContentKind.SERIES,
                            posterUrl = episode.stillUrl ?: series?.posterUrl,
                            startPositionMs = resume,
                        ),
                    )
                    go(Routes.PLAYER)
                }
                else -> Unit
            }
        }
    }
}

/** Minimal ViewModel factory, since the graph is wired by hand. */
private inline fun <reified VM : ViewModel> factory(
    crossinline provider: () -> VM,
): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = provider() as T
}
