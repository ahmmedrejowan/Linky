package com.rejowan.linky.presentation.navigation

import androidx.compose.runtime.SideEffect
import androidx.activity.compose.LocalActivity
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import org.koin.compose.koinInject
import com.rejowan.linky.domain.repository.VaultRepository
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import com.rejowan.linky.presentation.feature.addlink.AddEditLinkScreen
import com.rejowan.linky.presentation.feature.batchimport.BatchImportScreen
import com.rejowan.linky.presentation.feature.collectiondetail.CollectionDetailScreen
import com.rejowan.linky.presentation.feature.linkdetail.LinkDetailScreen
import com.rejowan.linky.presentation.feature.onboarding.OnboardingScreen
import com.rejowan.linky.presentation.feature.search.SearchScreen
import com.rejowan.linky.presentation.feature.settings.AppFeaturesScreen
import com.rejowan.linky.presentation.feature.settings.about.AboutScreen
import com.rejowan.linky.presentation.feature.settings.appearance.AppearanceScreen
import com.rejowan.linky.presentation.feature.settings.data_storage.DataStorageScreen
import com.rejowan.linky.presentation.feature.settings.duplicates.DuplicateDetectionScreen
import com.rejowan.linky.presentation.feature.settings.healthcheck.LinkHealthCheckScreen
import com.rejowan.linky.presentation.feature.settings.dangerzone.DangerZoneScreen
import com.rejowan.linky.presentation.feature.settings.importexport.ImportExportScreen
import com.rejowan.linky.presentation.feature.settings.privacy.PrivacySecurityScreen
import com.rejowan.linky.presentation.feature.snapshotviewer.SnapshotViewerScreen
import com.rejowan.linky.presentation.feature.trash.TrashScreen
import com.rejowan.linky.presentation.feature.vault.VaultAddEditLinkScreen
import com.rejowan.linky.presentation.feature.vault.VaultIntroScreen
import com.rejowan.linky.presentation.feature.vault.VaultLinkDetailScreen
import com.rejowan.linky.presentation.feature.vault.VaultScreen
import com.rejowan.linky.presentation.feature.vault.VaultSetupCompleteScreen
import com.rejowan.linky.presentation.feature.vault.VaultSetupScreen
import com.rejowan.linky.presentation.feature.vault.VaultSettingsScreen
import com.rejowan.linky.presentation.feature.vault.VaultUnlockScreen

/**
 * Parent navigation host for the Linky app
 * Contains all app-level navigation EXCEPT the bottom nav screens
 * Bottom nav screens (Home/Collections/Settings) are in BottomNavHost within MainScreen
 *
 * @param navController The NavHostController for app-level navigation
 * @param showOnboarding Whether to show onboarding flow
 * @param onOnboardingComplete Callback when onboarding is completed
 * @param sharedContent Content shared from another app via ACTION_SEND intent
 * @param onSharedContentHandled Callback when shared content has been handled
 */
@Composable
fun LinkyNavHost(
    navController: NavHostController,
    showOnboarding: Boolean = false,
    onOnboardingComplete: () -> Unit = {},
    sharedContent: SharedContent? = null,
    onSharedContentHandled: () -> Unit = {}
) {
    val startDestination: Route = when {
        showOnboarding -> Route.Onboarding
        else -> Route.Main()
    }

    // A locked vault's screens are not drawn, and the unlock screen is put over them. The
    // screens on top of the vault's list stay underneath, with whatever was being typed.
    val vault: VaultRepository = koinInject()
    val unlocked by vault.isUnlocked.collectAsState()
    val current by navController.currentBackStackEntryAsState()
    val screen = current?.destination
    val onVaultList = screen?.hasRoute<Route.Vault>() == true
    val onTopOfList = screen?.hasRoute<Route.VaultLinkDetail>() == true ||
        screen?.hasRoute<Route.VaultAddEditLink>() == true ||
        screen?.hasRoute<Route.VaultSettings>() == true
    LaunchedEffect(unlocked, current) {
        if (unlocked || !vault.isPinSetup()) return@LaunchedEffect
        if (onVaultList) {
            navController.navigate(Route.VaultUnlock) {
                popUpTo<Route.Vault> { inclusive = true }
            }
        } else if (onTopOfList) {
            navController.navigate(Route.VaultUnlock)
        }
    }

    // Keep the vault and its PIN out of screenshots and the Recents preview
    val secret = onVaultList || onTopOfList ||
        screen?.hasRoute<Route.VaultUnlock>() == true ||
        screen?.hasRoute<Route.VaultSetup>() == true
    val window = LocalActivity.current?.window
    SideEffect {
        if (secret) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    NavHost(
        navController = navController,
        startDestination = startDestination,
    ) {
        // ============ ONBOARDING ============
        composable<Route.Onboarding> {
            OnboardingScreen(
                onComplete = {
                    onOnboardingComplete()
                    navController.navigate(Route.Main()) {
                        popUpTo<Route.Onboarding> { inclusive = true }
                    }
                }
            )
        }

        // ============ MAIN SCREEN (Container for Bottom Nav) ============
        composable<Route.Main> { backStackEntry ->
            val mainRoute = backStackEntry.toRoute<Route.Main>()
            MainScreen(
                parentNavController = navController,
                initialTab = mainRoute.initialTab,
                navigateToCollectionId = mainRoute.navigateToCollectionId,
                sharedContent = sharedContent,
                onSharedContentHandled = onSharedContentHandled
            )
        }

        // ============ SEARCH SCREEN ============
        composable<Route.Search> {
            val snackbarHostState = remember { SnackbarHostState() }
            SearchScreen(
                onLinkClick = { linkId ->
                    navController.navigate(Route.LinkDetail(linkId))
                },
                onCollectionClick = { collectionId ->
                    navController.navigate(Route.CollectionDetail(collectionId))
                },
                snackbarHostState = snackbarHostState,
                onBackClick = { navController.popBackStack() }
            )
        }

        // ============ APP-LEVEL SCREENS ============

        composable<Route.LinkDetail> { backStackEntry ->
            val linkDetail = backStackEntry.toRoute<Route.LinkDetail>()

            LinkDetailScreen(
                linkId = linkDetail.linkId,
                onNavigateBack = { navController.popBackStack() },
                onEditClick = { linkId ->
                    navController.navigate(Route.AddEditLink(linkId))
                },
                onOpenSnapshot = { snapshotId ->
                    navController.navigate(Route.SnapshotViewer(snapshotId))
                },
                onNavigateToCollection = { collectionId ->
                    navController.navigate(Route.CollectionDetail(collectionId))
                }
            )
        }

        composable<Route.SnapshotViewer> { backStackEntry ->
            val snapshotViewer = backStackEntry.toRoute<Route.SnapshotViewer>()

            SnapshotViewerScreen(
                snapshotId = snapshotViewer.snapshotId,
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable<Route.AddEditLink> { backStackEntry ->
            val addEditLink = backStackEntry.toRoute<Route.AddEditLink>()

            AddEditLinkScreen(
                linkId = addEditLink.linkId, // null for new link
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable<Route.CollectionDetail> { backStackEntry ->
            val collectionDetail = backStackEntry.toRoute<Route.CollectionDetail>()

            CollectionDetailScreen(
                onNavigateBack = { navController.popBackStack() },
                onLinkClick = { linkId ->
                    navController.navigate(Route.LinkDetail(linkId))
                },
                onFavoriteClick = { /* Handled internally via ViewModel */ },
                onAddLinkClick = { collectionId ->
                    navController.navigate(Route.AddEditLink(collectionId = collectionId))
                }
            )
        }

        composable<Route.Trash> {
            TrashScreen(
                onNavigateBack = {
                    navController.navigate(Route.Main(initialTab = 0)) {
                        popUpTo<Route.Trash> { inclusive = true }
                    }
                },
                onLinkClick = { linkId ->
                    navController.navigate(Route.LinkDetail(linkId))
                }
            )
        }

        // ============ SETTINGS DETAIL SCREENS ============

        composable<Route.AppFeatures> {
            AppFeaturesScreen(
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable<Route.DataStorage> {
            DataStorageScreen(
                onNavigateToTrash = { navController.navigate(Route.Trash) },
                onNavigateToDuplicateDetection = { navController.navigate(Route.DuplicateDetection) },
                onNavigateToHealthCheck = { navController.navigate(Route.LinkHealthCheck) },
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable<Route.Appearance> {
            AppearanceScreen(
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable<Route.PrivacySecurity> {
            PrivacySecurityScreen(
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable<Route.About> {
            AboutScreen(
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable<Route.DuplicateDetection> {
            DuplicateDetectionScreen(
                onNavigateBack = {
                    navController.navigate(Route.Main(initialTab = 0)) {
                        popUpTo<Route.DuplicateDetection> { inclusive = true }
                    }
                }
            )
        }

        composable<Route.LinkHealthCheck> {
            LinkHealthCheckScreen(
                onNavigateBack = {
                    navController.navigate(Route.Main(initialTab = 0)) {
                        popUpTo<Route.LinkHealthCheck> { inclusive = true }
                    }
                }
            )
        }

        composable<Route.ImportExport> {
            ImportExportScreen(
                onNavigateBack = {
                    navController.navigate(Route.Main(initialTab = 0)) {
                        popUpTo<Route.ImportExport> { inclusive = true }
                    }
                }
            )
        }

        composable<Route.DangerZone> {
            DangerZoneScreen(
                onNavigateBack = {
                    navController.navigate(Route.Main(initialTab = 0)) {
                        popUpTo<Route.DangerZone> { inclusive = true }
                    }
                }
            )
        }

        composable<Route.BatchImport> { backStackEntry ->
            val batchImportRoute = backStackEntry.toRoute<Route.BatchImport>()
            BatchImportScreen(
                prefillText = batchImportRoute.prefillText,
                onNavigateBack = { navController.popBackStack() },
                onNavigateToHome = {
                    // Navigate to Main with Home tab (0) and clear BatchImport from back stack
                    navController.navigate(Route.Main(initialTab = 0)) {
                        popUpTo<Route.BatchImport> { inclusive = true }
                    }
                },
                onNavigateToCollectionDetail = { collectionId ->
                    // Navigate to Main with Collections tab (1) and set to navigate to collection detail
                    // This ensures the Collections tab is active when backing from collection detail
                    navController.navigate(
                        Route.Main(
                            initialTab = 1,
                            navigateToCollectionId = collectionId
                        )
                    ) {
                        popUpTo<Route.BatchImport> { inclusive = true }
                    }
                }
            )
        }

        // ============ VAULT SCREENS ============

        composable<Route.VaultIntro> {
            VaultIntroScreen(
                onNavigateBack = { navController.popBackStack() },
                onGetStarted = {
                    // Go to PIN setup
                    navController.navigate(Route.VaultSetup) {
                        popUpTo<Route.VaultIntro> { inclusive = true }
                    }
                }
            )
        }

        composable<Route.VaultSetup> {
            VaultSetupScreen(
                onNavigateBack = { navController.popBackStack() },
                onSetupComplete = {
                    // After setup, show completion screen
                    navController.navigate(Route.VaultSetupComplete) {
                        popUpTo<Route.VaultSetup> { inclusive = true }
                    }
                }
            )
        }

        composable<Route.VaultSetupComplete> {
            VaultSetupCompleteScreen(
                onContinue = {
                    // Go directly to vault (PIN was just set, so auto-unlock)
                    navController.navigate(Route.Vault) {
                        popUpTo<Route.VaultSetupComplete> { inclusive = true }
                    }
                }
            )
        }

        composable<Route.VaultUnlock> {
            // True when this screen is covering a vault screen rather than leading to the vault
            val covering = navController.previousBackStackEntry?.destination?.let { below ->
                below.hasRoute<Route.VaultLinkDetail>() ||
                    below.hasRoute<Route.VaultAddEditLink>() ||
                    below.hasRoute<Route.VaultSettings>()
            } == true
            val leave = {
                // Going back must not uncover a locked screen
                if (!covering || !navController.popBackStack<Route.Vault>(inclusive = true)) {
                    navController.popBackStack()
                }
                Unit
            }
            BackHandler(enabled = covering, onBack = leave)
            VaultUnlockScreen(
                onNavigateBack = leave,
                onUnlockSuccess = {
                    if (covering) {
                        navController.popBackStack()
                    } else {
                        navController.navigate(Route.Vault) {
                            popUpTo<Route.VaultUnlock> { inclusive = true }
                        }
                    }
                },
                onNavigateToSetup = {
                    // Vault not setup yet, show intro first
                    navController.navigate(Route.VaultIntro) {
                        popUpTo<Route.VaultUnlock> { inclusive = true }
                    }
                }
            )
        }

        composable<Route.Vault> {
            if (unlocked) {
                VaultScreen(
                    onNavigateBack = { navController.popBackStack() },
                    onNavigateToSettings = { navController.navigate(Route.VaultSettings) },
                    onNavigateToLinkDetail = { linkId ->
                        navController.navigate(Route.VaultLinkDetail(linkId))
                    },
                    onNavigateToAddLink = {
                        navController.navigate(Route.VaultAddEditLink())
                    },
                    onNavigateToEditLink = { linkId ->
                        navController.navigate(Route.VaultAddEditLink(linkId = linkId))
                    },
                    onLocked = {
                        // When vault is locked, go back to unlock screen
                        navController.navigate(Route.VaultUnlock) {
                            popUpTo<Route.Vault> { inclusive = true }
                        }
                    }
                )
            }
        }

        composable<Route.VaultLinkDetail> { backStackEntry ->
            val vaultLinkDetail = backStackEntry.toRoute<Route.VaultLinkDetail>()
            if (unlocked) {
                VaultLinkDetailScreen(
                    onNavigateBack = { navController.popBackStack() },
                    onEditClick = { linkId ->
                        navController.navigate(Route.VaultAddEditLink(linkId = linkId))
                    }
                )
            }
        }

        composable<Route.VaultAddEditLink> { backStackEntry ->
            val vaultAddEditLink = backStackEntry.toRoute<Route.VaultAddEditLink>()
            if (unlocked) {
                VaultAddEditLinkScreen(
                    onNavigateBack = { navController.popBackStack() }
                )
            }
        }

        composable<Route.VaultSettings> {
            if (unlocked || !vault.isPinSetup()) {
                VaultSettingsScreen(
                    onNavigateBack = { navController.popBackStack() },
                    onVaultCleared = {
                        // After clearing vault, go back to main
                        navController.navigate(Route.Main(initialTab = 2)) {
                            popUpTo<Route.VaultSettings> { inclusive = true }
                        }
                    }
                )
            }
        }
    }
}
