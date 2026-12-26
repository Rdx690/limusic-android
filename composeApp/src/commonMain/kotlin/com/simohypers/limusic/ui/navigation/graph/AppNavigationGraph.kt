package com.simohypers.limusic.ui.navigation.graph

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.navigation.NavDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import com.simohypers.limusic.ui.component.limusicTabIndex
import com.simohypers.limusic.ui.navigation.destination.home.HomeDestination
import com.simohypers.limusic.ui.theme.ForceDarkContent
import com.simohypers.limusic.ui.navigation.destination.library.LibraryDestination
import com.simohypers.limusic.ui.navigation.destination.library.MixForYouDestination
import com.simohypers.limusic.ui.navigation.destination.player.FullscreenDestination
import com.simohypers.limusic.ui.navigation.destination.search.SearchDestination
import com.simohypers.limusic.ui.screen.home.HomeScreen
import com.simohypers.limusic.ui.screen.library.LibraryScreen
import com.simohypers.limusic.ui.screen.library.MixForYouScreen
import com.simohypers.limusic.ui.screen.other.SearchScreen
import com.simohypers.limusic.ui.screen.player.FullscreenPlayer

private val FluxNavigationSlide = tween<IntOffset>(280, easing = FastOutSlowInEasing)
private val FluxNavigationFade = tween<Float>(180)

@Composable
@ExperimentalMaterial3Api
@ExperimentalFoundationApi
fun AppNavigationGraph(
    innerPadding: PaddingValues,
    navController: NavHostController,
    startDestination: Any = HomeDestination,
    hideNavBar: () -> Unit = { },
    showNavBar: (shouldShowNowPlayingSheet: Boolean) -> Unit = { },
    showNowPlayingSheet: () -> Unit = {},
    onScrolling: (onTop: Boolean) -> Unit = {},
) {
    NavHost(
        navController,
        startDestination = startDestination,
        // Opening a page slides it in from the right and back slides it out the same way. Switching
        // tabs slides the way the tab bar reads; leaving a page for another tab only fades, since the
        // page has no place in the bar.
        enterTransition = {
            when (val dir = tabDirection(initialState.destination, targetState.destination)) {
                0 -> fadeIn(FluxNavigationFade) + slideInHorizontally(FluxNavigationSlide) { it / 10 }
                else -> fadeIn(FluxNavigationFade) + slideInHorizontally(FluxNavigationSlide) { it * dir / 8 }
            }
        },
        exitTransition = {
            when (val dir = tabDirection(initialState.destination, targetState.destination)) {
                0 -> fadeOut(FluxNavigationFade) + slideOutHorizontally(FluxNavigationSlide) { -it / 10 }
                else -> fadeOut(FluxNavigationFade) + slideOutHorizontally(FluxNavigationSlide) { -it * dir / 8 }
            }
        },
        popEnterTransition = {
            fadeIn(FluxNavigationFade) + slideInHorizontally(FluxNavigationSlide) { -it / 8 }
        },
        popExitTransition = {
            fadeOut(FluxNavigationFade) + slideOutHorizontally(FluxNavigationSlide) { it / 8 }
        },
    ) {
        // Bottom bar destinations
        composable<HomeDestination> {
            HomeScreen(
                onScrolling = onScrolling,
                navController = navController,
            )
        }
        composable<SearchDestination> {
            SearchScreen(
                navController = navController,
                innerPadding = innerPadding,
            )
        }
        composable<LibraryDestination> {
            LibraryScreen(
                innerPadding = innerPadding,
                navController = navController,
                onScrolling = onScrolling,
            )
        }
        // Only reachable as a tab while signed in to YouTube
        composable<MixForYouDestination> {
            MixForYouScreen(
                innerPadding = innerPadding,
                navController = navController,
                onScrolling = onScrolling,
            )
        }
        composable<FullscreenDestination> {
            ForceDarkContent {
                FullscreenPlayer(
                    navController,
                    hideNavBar = hideNavBar,
                    showNavBar = {
                        showNavBar.invoke(true)
                        showNowPlayingSheet.invoke()
                    },
                )
            }
        }
        // Home screen graph
        homeScreenGraph(
            innerPadding = innerPadding,
            navController = navController,
        )
        // Library screen graph
        libraryScreenGraph(
            innerPadding = innerPadding,
            navController = navController,
        )
        // List screen graph
        listScreenGraph(
            innerPadding = innerPadding,
            navController = navController,
        )
        // Login screen graph
        loginScreenGraph(
            innerPadding = innerPadding,
            navController = navController,
            hideBottomBar = hideNavBar,
            showBottomBar = {
                showNavBar(false)
            },
        )
    }
}

/** 1 slides forward (from the right), -1 backward, 0 fades: a tab switch that starts on a page. */
private fun tabDirection(
    from: NavDestination,
    to: NavDestination,
): Int {
    val fromTab = limusicTabIndex(from)
    val toTab = limusicTabIndex(to)
    return when {
        toTab < 0 -> 1
        fromTab < 0 -> 0
        toTab < fromTab -> -1
        else -> 1
    }
}
