package com.eayd.arkive.navigation

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.eayd.arkive.ai.AiSummarizer
import com.eayd.arkive.data.SharedFiles
import com.eayd.arkive.i18n.Txt
import com.eayd.arkive.screens.assistant.AssistantScreen
import com.eayd.arkive.screens.auth.LoginScreen
import com.eayd.arkive.screens.auth.RegisterScreen
import com.eayd.arkive.screens.auth.SplashScreen
import com.eayd.arkive.screens.folders.FolderScreen
import com.eayd.arkive.screens.home.HomeScreen
import com.eayd.arkive.screens.preview.PreviewScreen
import com.eayd.arkive.screens.search.SearchScreen
import com.eayd.arkive.screens.trash.TrashScreen
import com.eayd.arkive.ui.components.AiSummaryDialogHost
import com.eayd.arkive.ui.components.MoveFolderDialog
import com.eayd.arkive.ui.components.PlusOfferHost
import com.eayd.arkive.viewmodel.AuthViewModel
import com.eayd.arkive.viewmodel.TrashViewModel

/**
 * Ekran geçişinin süresi (ms). Navigation'ın varsayılanı 700 ms; geçiş boyunca çıkılan ekran yeni ekranın üstünde
 * kalıp dokunuşları yutuyordu (ör. klasörden dönünce aynı köşedeki menü düğmesi çalışmıyordu). Kısa geçişte bu
 * süre fark edilmez.
 */
private const val SCREEN_FADE_MILLIS = 150

/** Uygulamanın ekranları ve aralarındaki geçişler. */
@Composable
fun ArkiveNavHost(navController: NavHostController = rememberNavController()) {
    SummaryNavigation(navController)
    ShareTargetHost(navController)
    PlusOfferHost()
    NavHost(
        navController = navController,
        startDestination = Routes.SPLASH,
        enterTransition = { fadeIn(tween(SCREEN_FADE_MILLIS)) },
        exitTransition = { fadeOut(tween(SCREEN_FADE_MILLIS)) },
        popEnterTransition = { fadeIn(tween(SCREEN_FADE_MILLIS)) },
        popExitTransition = { fadeOut(tween(SCREEN_FADE_MILLIS)) },
    ) {

        composable(Routes.SPLASH) { entry ->
            SplashScreen(
                onNavigateToLogin = { navController.navigateClearing(entry, Routes.LOGIN, popUpTo = Routes.SPLASH) },
                onNavigateToHome = { navController.navigateClearing(entry, Routes.HOME, popUpTo = Routes.SPLASH) },
            )
        }

        composable(Routes.LOGIN) { entry ->
            LoginScreen(
                onLoginSuccess = { navController.navigateClearing(entry, Routes.HOME, popUpTo = Routes.LOGIN) },
                onNavigateToRegister = { navController.goFrom(entry, Routes.REGISTER) },
            )
        }

        composable(Routes.REGISTER) { entry ->
            RegisterScreen(
                onRegisterSuccess = { navController.navigateClearing(entry, Routes.HOME, popUpTo = Routes.LOGIN) },
                onNavigateToLogin = { navController.popFrom(entry) },
            )
        }

        composable(Routes.HOME) { entry ->
            val authViewModel: AuthViewModel = viewModel()
            val context = LocalContext.current
            HomeScreen(
                onOpenFolder = { navController.goFrom(entry, Routes.folder(it)) },
                onOpenFile = { navController.goFrom(entry, Routes.preview(it)) },
                onOpenTrashFolder = { navController.goFrom(entry, Routes.trashFolder(it)) },
                onOpenTrashFile = { navController.goFrom(entry, Routes.preview(it, readOnly = true)) },
                onOpenSearch = { navController.goFrom(entry, Routes.SEARCH) },
                onOpenAssistant = { navController.goFrom(entry, Routes.ASSISTANT) },
                onLogout = {
                    authViewModel.logout(context) {
                        navController.navigateClearing(entry, Routes.LOGIN, popUpTo = Routes.HOME)
                    }
                },
            )
        }

        composable(Routes.SEARCH) { entry ->
            SearchScreen(
                onBack = { navController.popFrom(entry) },
                onOpenFolder = { navController.goFrom(entry, Routes.folder(it)) },
                onOpenFile = { navController.goFrom(entry, Routes.preview(it)) },
            )
        }

        composable(Routes.ASSISTANT) { entry ->
            // Sohbet ana ekrana bağlı tutulur: asistandan çıkınca silinmez, çıkış yapınca silinir.
            val owner = remember(entry) { runCatching { navController.getBackStackEntry(Routes.HOME) }.getOrDefault(entry) }
            AssistantScreen(
                onBack = { navController.popFrom(entry) },
                onOpenFile = { navController.goFrom(entry, Routes.preview(it)) },
                viewModel = viewModel(viewModelStoreOwner = owner),
            )
        }

        composable(
            route = Routes.FOLDER,
            arguments = listOf(navArgument(Routes.ARG_FOLDER_ID) { type = NavType.StringType }),
        ) { entry ->
            FolderScreen(
                folderId = entry.arguments?.getString(Routes.ARG_FOLDER_ID).orEmpty(),
                onBack = { navController.popFrom(entry) },
                onOpenFolder = { navController.goFrom(entry, Routes.folder(it)) },
                onOpenFile = { navController.goFrom(entry, Routes.preview(it)) },
            )
        }

        composable(
            route = Routes.PREVIEW,
            arguments = listOf(
                navArgument(Routes.ARG_FILE_ID) { type = NavType.StringType },
                navArgument(Routes.ARG_READ_ONLY) { type = NavType.BoolType; defaultValue = false },
            ),
        ) { entry ->
            PreviewScreen(
                fileId = entry.arguments?.getString(Routes.ARG_FILE_ID).orEmpty(),
                readOnly = entry.arguments?.getBoolean(Routes.ARG_READ_ONLY) ?: false,
                onBack = { navController.popFrom(entry) },
            )
        }

        composable(
            route = Routes.TRASH_FOLDER,
            arguments = listOf(navArgument(Routes.ARG_FOLDER_ID) { type = NavType.StringType }),
        ) { entry ->
            val folderId = entry.arguments?.getString(Routes.ARG_FOLDER_ID).orEmpty()
            TrashScreen(
                viewModel = viewModel(
                    key = "trash-folder-$folderId",
                    factory = TrashViewModel.factory(folderId),
                ),
                onBack = { navController.popFrom(entry) },
                onOpenFolder = { navController.goFrom(entry, Routes.trashFolder(it)) },
                onOpenFile = { navController.goFrom(entry, Routes.preview(it, readOnly = true)) },
            )
        }
    }
}

/** Her ekranda çalışan özet pencereleri ve bildirimden gelen "özeti aç" isteği. */
@Composable
private fun SummaryNavigation(navController: NavHostController) {
    val route = navController.currentBackStackEntryAsState().value?.destination?.route
    val pending by AiSummarizer.pendingOpen.collectAsState()
    val signedInScreen = route != null && route != Routes.SPLASH && route != Routes.LOGIN && route != Routes.REGISTER

    LaunchedEffect(pending, signedInScreen) {
        if (pending != null && signedInScreen) {
            AiSummarizer.takePendingOpen()?.let { AiSummarizer.openSummary(it.fileId, it.fileName) }
        }
    }
    AiSummaryDialogHost()
}

/**
 * "Paylaş > Arkive" ile gelen dosyalar için hedef klasörü sorar (oturum açık her ekranda). Seçilen klasör açılır ve
 * dosyalar onun yükleme sırasına eklenir; Ana Sayfa seçilirse ana ekrana dönülür.
 */
@Composable
private fun ShareTargetHost(navController: NavHostController) {
    val entry = navController.currentBackStackEntryAsState().value
    val route = entry?.destination?.route
    val shared by SharedFiles.pending.collectAsState()
    val signedInScreen = route != null && route != Routes.SPLASH && route != Routes.LOGIN && route != Routes.REGISTER
    if (shared.isEmpty() || !signedInScreen) return
    MoveFolderDialog(
        summary = Txt.browser.sharedFiles(shared.size),
        currentParentIds = emptyList(),
        excludedFolderIds = emptySet(),
        moving = false,
        error = null,
        uploading = true,
        onMove = { folderId, _ ->
            SharedFiles.uploadTo(folderId)
            val openFolderId = if (route == Routes.FOLDER) entry?.arguments?.getString(Routes.ARG_FOLDER_ID) else null
            when {
                folderId == null -> navController.popBackStack(Routes.HOME, inclusive = false)
                folderId != openFolderId -> navController.navigate(Routes.folder(folderId))
            }
        },
        onDismiss = SharedFiles::dismiss,
        viewModel = viewModel(key = "share-target"),
    )
}

/** [entry] yığının en üstündeki ekran mı. */
private fun NavHostController.isTop(entry: NavBackStackEntry): Boolean = currentBackStackEntry?.id == entry.id

/** [entry] ekranından [route]'a gider; ekran artık üstte değilse (çift dokunuş) bir şey yapmaz. */
private fun NavHostController.goFrom(entry: NavBackStackEntry, route: String) {
    if (isTop(entry)) navigate(route)
}

/** [entry] ekranından geri döner; yığındaki son ekran silinmez. */
private fun NavHostController.popFrom(entry: NavBackStackEntry) {
    if (isTop(entry) && previousBackStackEntry != null) popBackStack()
}

/** [route]'a gider ve [popUpTo]'ya kadar olan ekranları yığından siler. */
private fun NavHostController.navigateClearing(entry: NavBackStackEntry, route: String, popUpTo: String) {
    if (!isTop(entry)) return
    navigate(route) { popUpTo(popUpTo) { inclusive = true } }
}
