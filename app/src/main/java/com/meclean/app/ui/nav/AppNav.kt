package com.meclean.app.ui.nav

import androidx.core.app.ActivityCompat
import android.content.ContextWrapper
import android.content.Context
import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.meclean.app.ui.MainViewModel
import com.meclean.app.ui.PeopleViewModel
import com.meclean.app.ui.screens.AskPeopleScreen
import com.meclean.app.ui.screens.GuessPeopleScreen
import com.meclean.app.ui.screens.PeopleScreen
import com.meclean.app.ui.screens.PickFacesScreen
import com.meclean.app.ui.screens.PersonScreen
import com.meclean.app.ui.screens.UnsurePeopleScreen
import com.meclean.app.ui.screens.WhoIsScreen
import com.meclean.app.ui.Permissions
import com.meclean.app.ui.UiEvent
import com.meclean.app.clean.CleanKind
import com.meclean.app.ui.screens.AppsScreen
import com.meclean.app.ui.screens.CleanDoneScreen
import com.meclean.app.ui.screens.CleanScreen
import com.meclean.app.ui.screens.CleanSectionScreen
import com.meclean.app.ui.screens.CrashReportDialog
import com.meclean.app.ui.screens.DoneScreen
import com.meclean.app.ui.screens.GroupsScreen
import com.meclean.app.ui.screens.HomeScreen
import com.meclean.app.ui.screens.PermissionScreen
import com.meclean.app.ui.screens.ReviewScreen
import com.meclean.app.ui.screens.ScanningScreen
import com.meclean.app.ui.screens.SettingsScreen
import com.meclean.app.ui.screens.TrashScreen
import com.meclean.app.ui.screens.ViewerScreen

/** Says what is missing; once Android stops showing the dialog, opens the settings page instead. */
private fun explainDenied(ctx: Context) {
    if (Permissions.onlySelectedPhotos(ctx)) {
        Toast.makeText(ctx, "ตอนนี้อนุญาตแค่บางรูป จึงหารูปซ้ำไม่ได้ เลือก \"อนุญาตทั้งหมด\" ในหน้าสิทธิ์รูปภาพและวิดีโอ", Toast.LENGTH_LONG).show()
        Permissions.openAppSettings(ctx)
        return
    }
    var c: Context? = ctx
    while (c is ContextWrapper && c !is Activity) c = c.baseContext
    val activity = c as? Activity
    val canAsk = activity != null && Permissions.required()
        .filter { it != android.Manifest.permission.POST_NOTIFICATIONS && it != "android.permission.READ_MEDIA_VISUAL_USER_SELECTED" }
        .any { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
    if (canAsk) {
        Toast.makeText(ctx, "ยังไม่ได้รับอนุญาต จึงสแกนหมวดนี้ไม่ได้", Toast.LENGTH_LONG).show()
    } else {
        Toast.makeText(ctx, "เปิดสิทธิ์รูปภาพและวิดีโอที่หน้านี้ > สิทธิ์", Toast.LENGTH_LONG).show()
        Permissions.openAppSettings(ctx)
    }
}

@Composable
fun AppNav() {
    val vm: MainViewModel = viewModel()
    val people: PeopleViewModel = viewModel()
    val ctx = LocalContext.current
    val nav = rememberNavController()
    val start = remember { if (Permissions.mediaGranted(ctx)) "home" else "permission" }

    val deleteLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        vm.onSystemResult(res.resultCode == Activity.RESULT_OK)
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
        if (Permissions.mediaGranted(ctx)) {
            vm.refreshBuckets()
            nav.navigate("home") { popUpTo("permission") { inclusive = true } }
        } else {
            explainDenied(ctx)
        }
    }

    // permission dialog opened from a home category card (stays on the home screen)
    val catPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
        vm.refreshBuckets()
            vm.refreshStorage()
            if (!Permissions.mediaGranted(ctx) || !Permissions.videoGranted(ctx)) explainDenied(ctx)
        }

    // refresh the free-space numbers whenever the result changes (deleting items changes free space)
    val result by vm.result.collectAsStateWithLifecycle()
    LaunchedEffect(result) { vm.refreshStorage() }

    LaunchedEffect(Unit) {
        vm.events.collect { e ->
            when (e) {
                is UiEvent.LaunchSystem -> try {
                    deleteLauncher.launch(IntentSenderRequest.Builder(e.sender).build())
                } catch (ex: Exception) {
                    vm.onSystemResult(false)
                }
                is UiEvent.Message -> Toast.makeText(ctx, e.text, Toast.LENGTH_LONG).show()
                UiEvent.GoDone -> nav.navigate("done") { popUpTo("groups") }
                UiEvent.GoCleanDone -> nav.navigate("cleanDone") {
                    popUpTo("clean")
                    launchSingleTop = true
                }
            }
        }
    }

    val onTab: (String) -> Unit = { route ->
        if (route == "home") {
            // Going "home" must pop back to it. Navigating with restoreState would bring back the
            // stack saved for home (e.g. the results screen) instead, so the tab looked dead.
            if (!nav.popBackStack("home", false)) {
                nav.navigate("home") { launchSingleTop = true }
            }
        } else {
            nav.navigate(route) {
                popUpTo("home") { saveState = true }
                launchSingleTop = true
                restoreState = true
            }
        }
    }

    NavHost(navController = nav, startDestination = start) {
        composable("permission") {
            PermissionScreen(
                onAllow = { permLauncher.launch(Permissions.required()) },
                onLater = { nav.navigate("home") { popUpTo("permission") { inclusive = true } } },
            )
        }
        composable("home") {
            HomeScreen(
                vm = vm,
                onTab = onTab,
                onScan = { allowed ->
                    if (vm.startScan(allowed)) nav.navigate("scanning")
                },
                onOpenScanning = { nav.navigate("scanning") },
                onRequestPermission = { catPermLauncher.launch(Permissions.required()) },
                onClean = { nav.navigate("clean") { launchSingleTop = true } },
                people = people,
                onPeople = { nav.navigate("people") { launchSingleTop = true } },
            )
        }
        composable("people") {
            PeopleScreen(
                vm = people,
                onBack = { nav.popBackStack("home", false) },
                onPeople = { ids -> if (ids.isNotEmpty()) nav.navigate("person/${ids.joinToString(",")}") { launchSingleTop = true } },
                onAsk = { nav.navigate("peopleAsk") { launchSingleTop = true } },
                onUnsure = { nav.navigate("peopleUnsure") { launchSingleTop = true } },
                onRequestPermission = { catPermLauncher.launch(Permissions.required()) },
            )
        }
        composable("person/{ids}", arguments = listOf(navArgument("ids") { type = NavType.StringType })) { entry ->
            val ids = remember(entry) { entry.arguments?.getString("ids").orEmpty().split(",").mapNotNull { it.toLongOrNull() } }
            PersonScreen(
                vm = people, ids = ids, onBack = { nav.popBackStack("people", false) },
                onGuess = { id -> nav.navigate("peopleGuess/$id") { launchSingleTop = true } },
            )
        }
        composable("peopleAsk") { AskPeopleScreen(vm = people, onBack = { nav.popBackStack("people", false) }) }
        composable("peopleUnsure") {
            UnsurePeopleScreen(
                vm = people, onBack = { nav.popBackStack("people", false) },
                onGuess = { id -> nav.navigate("peopleGuess/$id") { launchSingleTop = true } },
                onPick = { which -> nav.navigate("peoplePick/$which") { launchSingleTop = true } },
            )
        }
        // opened from two places: goes back to where it came from, and only once
        composable("peopleGuess/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
            GuessPeopleScreen(vm = people, person = entry.arguments?.getLong("id") ?: 0L, onBack = { nav.popBackStack("peopleGuess/{id}", true) })
        }
        composable("peoplePick/{which}", arguments = listOf(navArgument("which") { type = NavType.StringType })) { entry ->
            PickFacesScreen(
                vm = people, which = entry.arguments?.getString("which").orEmpty(), onBack = { nav.popBackStack("peopleUnsure", false) },
                onWho = { nav.navigate("peopleWho") { launchSingleTop = true } },
            )
        }
        composable("peopleWho") { WhoIsScreen(vm = people, onBack = { nav.popBackStack("peopleWho", true) }) }
        composable("clean") {
            CleanScreen(
                vm = vm,
                onTab = onTab,
                onBack = { if (!nav.popBackStack()) nav.navigate("home") },
                onRequestPermission = { catPermLauncher.launch(Permissions.required()) },
                onSection = { kind -> nav.navigate("clean/${kind.name}") },
                onApps = { nav.navigate("apps") { launchSingleTop = true } },
            )
        }
        composable(
            route = "clean/{kind}",
            arguments = listOf(navArgument("kind") { type = NavType.StringType }),
        ) { entry ->
            val kind = CleanKind.values().firstOrNull { it.name == entry.arguments?.getString("kind") } ?: CleanKind.TEMP
            CleanSectionScreen(vm = vm, kind = kind, onTab = onTab, onBack = { nav.popBackStack() })
        }
        composable("apps") {
            AppsScreen(vm = vm, onTab = onTab, onBack = { if (!nav.popBackStack()) nav.navigate("home") })
        }
        composable("cleanDone") {
            CleanDoneScreen(
                vm = vm,
                onTab = onTab,
                onHome = { nav.popBackStack("home", false) },
                onApps = { nav.navigate("apps") { launchSingleTop = true } },
            )
        }
        composable("scanning") {
            ScanningScreen(
                vm = vm,
                onBackHome = { nav.popBackStack("home", false) },
                onFinished = {
                    nav.navigate("groups") {
                        popUpTo("home")
                        launchSingleTop = true
                    }
                },
            )
        }
        composable("groups") {
            GroupsScreen(vm = vm, onTab = onTab, onReview = { id -> nav.navigate("review/$id") })
        }
        composable(
            route = "review/{groupId}",
            arguments = listOf(navArgument("groupId") { type = NavType.LongType }),
        ) { entry ->
            val id = entry.arguments?.getLong("groupId") ?: 0L
            ReviewScreen(
                vm = vm,
                groupId = id,
                onOpenViewer = { index -> nav.navigate("viewer/$id/$index") },
                onBack = { nav.popBackStack() },
                onNext = { next ->
                    if (next == null) nav.popBackStack()
                    else nav.navigate("review/$next") { popUpTo("groups") }
                },
            )
        }
        composable(
            route = "viewer/{groupId}/{index}",
            arguments = listOf(
                navArgument("groupId") { type = NavType.LongType },
                navArgument("index") { type = NavType.IntType },
            ),
        ) { entry ->
            ViewerScreen(
                vm = vm,
                groupId = entry.arguments?.getLong("groupId") ?: 0L,
                startIndex = entry.arguments?.getInt("index") ?: 0,
                onBack = { nav.popBackStack() },
            )
        }
        composable("trash") { TrashScreen(vm = vm, onTab = onTab) }
        composable("settings") { SettingsScreen(vm = vm, people = people, onTab = onTab) }
        composable("done") {
            DoneScreen(
                vm = vm,
                onHome = { nav.popBackStack("home", false) },
                onTrash = { onTab("trash") },
            )
        }
    }

    val crash by vm.crashReport.collectAsStateWithLifecycle()
    crash?.let { CrashReportDialog(it, onDismiss = { vm.dismissCrashReport() }) }
}
