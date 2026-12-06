package com.mojrucek.app.ui.navigation

import kotlinx.coroutines.flow.first
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.background
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.core.animate
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import com.mojrucek.app.ui.components.BottomBarScrollState
import com.mojrucek.app.ui.components.HideOnScrollConnection
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.mojrucek.app.di.AppContainer
import com.mojrucek.app.ui.auth.AccountCard
import com.mojrucek.app.ui.auth.AccountViewModel
import com.mojrucek.app.ui.auth.DeleteAccountSection
import com.mojrucek.app.ui.auth.GuestExpiredDialog
import com.mojrucek.app.ui.sync.SyncCard
import com.mojrucek.app.ui.sync.SyncConflictDialog
import com.mojrucek.app.ui.auth.guestSettingsLine
import com.mojrucek.app.ui.components.FloatingPillNavBar
import com.mojrucek.app.ui.components.GenericViewModelFactory
import com.mojrucek.app.ui.components.PillNavItem
import com.mojrucek.app.ui.home.HomeScreen
import com.mojrucek.app.ui.home.HomeViewModel
import com.mojrucek.app.ui.ingredients.IngredientsScreen
import com.mojrucek.app.ui.ingredients.IngredientsViewModel
import com.mojrucek.app.ui.planner.PlannerScreen
import com.mojrucek.app.ui.planner.PlannerViewModel
import com.mojrucek.app.ui.recipes.RecipeDetailScreen
import com.mojrucek.app.ui.recipes.RecipeDetailViewModel
import com.mojrucek.app.ui.recipes.RecipeEditScreen
import com.mojrucek.app.ui.recipes.RecipeEditViewModel
import com.mojrucek.app.ui.recipes.RecipesScreen
import com.mojrucek.app.ui.recipes.RecipesViewModel
import com.mojrucek.app.ui.settings.SettingsScreen
import com.mojrucek.app.ui.settings.SettingsViewModel
import com.mojrucek.app.ui.shopping.ShoppingScreen
import com.mojrucek.app.ui.shopping.ShoppingViewModel

private const val NAV_FADE_MILLIS = 200

private val pillNavItems = bottomNavItems.map { PillNavItem(it.dest.route, it.label, it.icon) }

@Composable
fun MojRucekNavHost(container: AppContainer) {
    val navController = rememberNavController()
    var showLowStockOnly by remember { mutableStateOf(false) }
    var showNextWeekInPlanner by remember { mutableStateOf(false) }
    // One-shot: a day (1..7) of this week to choose the meal for as soon as the Planner opens (from a Home day tile).
    var pickDayInPlanner by remember { mutableStateOf<Int?>(null) }
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    // The list of one recipe group is a step below the Recipes tab: the bar stays, with Recipes marked.
    val inRecipeList = currentRoute == Dest.RecipeList.route
    val showBottomBar = inRecipeList || bottomNavItems.any { it.dest.route == currentRoute }

    // The bar slides off the bottom while a list is scrolled down and returns on a small scroll back up.
    val barScroll = remember { BottomBarScrollState() }
    LaunchedEffect(currentRoute) { barScroll.reset() }
    val barScrollConnection = remember { HideOnScrollConnection(barScroll) }

    GuestExpiredDialog(container, onOpenSettings = { navController.navigate(Dest.Settings.route) })
    SyncConflictDialog(container)

    Scaffold(
        modifier = Modifier.nestedScroll(barScrollConnection),
        // Edge-to-edge: the outer Scaffold reserves no space. Screen content draws behind the
        // floating nav bar (each tab list ends with Spacing.navBarClearance), and each screen's
        // own Scaffold/TopAppBar handles the status bar.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (showBottomBar) {
                FloatingPillNavBar(
                    modifier = Modifier
                        .onSizeChanged { barScroll.maxOffset = it.height.toFloat() }
                        .offset { IntOffset(0, barScroll.offset.roundToInt()) },
                    items = pillNavItems,
                    selectedRoute = if (inRecipeList) Dest.Recipes.route else currentRoute,
                    onSelect = { item ->
                        if (inRecipeList && item.route == Dest.Recipes.route) {
                            navController.popBackStack(Dest.Recipes.route, false)   // the Recipes tab always leads back to the groups
                        } else {
                            navController.navigate(item.route) {
                                popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        }
                    }
                )
            }
        }
    ) { _ ->
      Box(Modifier.fillMaxSize()) {
        NavHost(
            navController = navController,
            startDestination = Dest.Home.route,
            // The four tab screens draw behind the floating bar (which has its own solid strip). Every other screen
            // (recipe, settings, ...) ends above the system navigation bar, so nothing scrolls under its buttons.
            modifier = Modifier
                .fillMaxSize()
                .then(if (showBottomBar) Modifier else Modifier.windowInsetsPadding(WindowInsets.navigationBars)),
            enterTransition = { fadeIn(tween(NAV_FADE_MILLIS)) },
            exitTransition = { fadeOut(tween(NAV_FADE_MILLIS)) },
            popEnterTransition = { fadeIn(tween(NAV_FADE_MILLIS)) },
            popExitTransition = { fadeOut(tween(NAV_FADE_MILLIS)) }
        ) {
            composable(Dest.Assistant.route) {
                val vm: com.mojrucek.app.ui.assistant.AssistantViewModel = viewModel(factory = GenericViewModelFactory {
                    com.mojrucek.app.ui.assistant.AssistantViewModel(
                        container.assistantRepository, container.listPermission, { container.authRepository.currentUid }
                    )
                })
                com.mojrucek.app.ui.assistant.AssistantScreen(
                    viewModel = vm,
                    onBack = { navController.popBackStack() },
                    onOpenRecipe = { id -> navController.navigate(Dest.RecipeDetail.path(id)) },
                    onOpenPlanner = {
                        navController.navigate(Dest.Planner.route) {
                            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                )
            }

            composable(Dest.Home.route) {
                val vm: HomeViewModel = viewModel(factory = GenericViewModelFactory {
                    HomeViewModel(container.recipeRepository, container.ingredientRepository, container.plannerRepository, container.settingsRepository, container.shoppingListRepository)
                })
                HomeScreen(
                    viewModel = vm,
                    onOpenSettings = { navController.navigate(Dest.Settings.route) },
                    onOpenAssistant = { navController.navigate(Dest.Assistant.route) },
                    onOpenRecipe = { id -> navController.navigate(Dest.RecipeDetail.path(id)) },
                    onOpenPlanner = {
                        navController.navigate(Dest.Planner.route) {
                            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                    onPickMealForDay = { dayOfWeek ->
                        pickDayInPlanner = dayOfWeek
                        navController.navigate(Dest.Planner.route) {
                            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                    onOpenLowStock = {
                        showLowStockOnly = true
                        navController.navigate(Dest.Ingredients.route) {
                            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                    onOpenShopping = {
                        navController.navigate(Dest.Shopping.route) {
                            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                    onOpenNextWeekPlanner = {
                        showNextWeekInPlanner = true
                        navController.navigate(Dest.Planner.route) {
                            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                )
            }

            composable(Dest.Ingredients.route) {
                val vm: IngredientsViewModel = viewModel(factory = GenericViewModelFactory {
                    IngredientsViewModel(container.ingredientRepository, container.recipeRepository, container.catalogSyncRepository)
                })
                // One-shot: set when arriving from the Home "Намирници при крај" card.
                LaunchedEffect(showLowStockOnly) {
                    if (showLowStockOnly) {
                        vm.setLowStockOnly(true)
                        showLowStockOnly = false
                    }
                }
                IngredientsScreen(vm)
            }

            composable(Dest.Recipes.route) {
                val vm: com.mojrucek.app.ui.recipes.RecipeCollectionsViewModel = viewModel(factory = GenericViewModelFactory {
                    com.mojrucek.app.ui.recipes.RecipeCollectionsViewModel(container.catalogSyncRepository)
                })
                com.mojrucek.app.ui.recipes.RecipeCollectionsScreen(
                    viewModel = vm,
                    onOpen = { key -> navController.navigate(Dest.RecipeList.path(key)) },
                    onAddRecipe = { navController.navigate(Dest.RecipeNew.route) },
                    onSuggestRecipe = { navController.navigate(Dest.RecipeSuggest.route) }
                )
            }

            composable(Dest.RecipeList.route, arguments = listOf(navArgument("key") { type = NavType.StringType })) { entry ->
                val key = entry.arguments?.getString("key") ?: com.mojrucek.app.ui.recipes.ALL_RECIPES_KEY
                val group = key.takeIf { it != com.mojrucek.app.ui.recipes.ALL_RECIPES_KEY }
                val tiles by container.catalogSyncRepository.observeCollections().collectAsState(initial = emptyList())
                val vm: RecipesViewModel = viewModel(key = "recipes-$key", factory = GenericViewModelFactory {
                    RecipesViewModel(container.recipeRepository, container.ingredientRepository, container.catalogSyncRepository, group)
                })
                RecipesScreen(
                    viewModel = vm,
                    onOpenRecipe = { id -> navController.navigate(Dest.RecipeDetail.path(id)) },
                    onAddRecipe = { navController.navigate(Dest.RecipeNew.route) },
                    title = if (group == null) "Сите рецепти" else (tiles.firstOrNull { it.collectionKey == group }?.name ?: "Рецепти"),
                    onBack = { navController.popBackStack() }
                )
            }

            composable(Dest.Planner.route) {
                val vm: PlannerViewModel = viewModel(factory = GenericViewModelFactory {
                    PlannerViewModel(
                        container.plannerRepository, container.recipeRepository, container.ingredientRepository, container.settingsRepository,
                        container.listPermission, { container.authRepository.currentUid }
                    )
                })
                // One-shot: set when arriving from the Home "Неделен потсетник" card.
                // Reuses the Planner's own week navigation: this week, then +1 = upcoming week.
                LaunchedEffect(showNextWeekInPlanner) {
                    if (showNextWeekInPlanner) {
                        vm.goToThisWeek()
                        vm.goToNextWeek()
                        showNextWeekInPlanner = false
                    }
                }
                PlannerScreen(
                    viewModel = vm,
                    onOpenRecipe = { id -> navController.navigate(Dest.RecipeDetail.path(id)) },
                    onOpenSettings = { navController.navigate(Dest.Settings.route) },
                    requestedDay = pickDayInPlanner,
                    onRequestHandled = { pickDayInPlanner = null },
                    barScroll = barScroll
                )
            }

            composable(Dest.Shopping.route) {
                val vm: ShoppingViewModel = viewModel(factory = GenericViewModelFactory {
                    ShoppingViewModel(
                        container.shoppingListRepository, container.recipeRepository,
                        container.ingredientRepository, container.catalogSyncRepository
                    )
                })
                ShoppingScreen(vm)
            }

            composable(Dest.Settings.route) {
                val vm: SettingsViewModel = viewModel(factory = GenericViewModelFactory {
                    SettingsViewModel(
                        navController.context.applicationContext as android.app.Application,
                        container.settingsRepository,
                        container.backupRepository
                    )
                })
                val accountVm: AccountViewModel = viewModel(factory = GenericViewModelFactory {
                    AccountViewModel(container.authRepository, container.accountSwitchRepository)
                })
                SettingsScreen(
                    vm, onBack = { navController.popBackStack() },
                    themeMode = container.themePreference.mode,
                    onThemeMode = container.themePreference::set,
                    accountCard = {
                    com.mojrucek.app.ui.components.OutlinePillButton(
                        "Како работи апликацијата",
                        onClick = { navController.navigate(Dest.Guide.route) },
                        modifier = androidx.compose.ui.Modifier.fillMaxWidth()
                    )
                    AccountCard(accountVm, guestLine = guestSettingsLine(container))
                    SyncCard(container)
                    DeleteAccountSection(container)
                    }
                )
            }

            composable(Dest.Guide.route) {
                com.mojrucek.app.ui.intro.IntroGuide(onDone = { navController.popBackStack() })
            }

            composable(Dest.RecipeSuggest.route) {
                val vm: com.mojrucek.app.ui.recipes.SuggestRecipeViewModel = viewModel(factory = GenericViewModelFactory {
                    com.mojrucek.app.ui.recipes.SuggestRecipeViewModel(container.suggestionSender) {
                        (container.catalogSyncRepository.observeIngredients().first().map { it.name } +
                            container.ingredientRepository.getAllOnce().map { it.name }).distinct()
                    }
                })
                com.mojrucek.app.ui.recipes.SuggestRecipeScreen(vm, onBack = { navController.popBackStack() })
            }

            composable(Dest.RecipeNew.route) {
                val vm: RecipeEditViewModel = viewModel(factory = GenericViewModelFactory {
                    RecipeEditViewModel(null, container.recipeRepository, container.ingredientRepository, container.catalogSyncRepository)
                })
                RecipeEditScreen(
                    viewModel = vm,
                    onBack = { navController.popBackStack() },
                    onSaved = { id ->
                        navController.navigate(Dest.RecipeDetail.path(id)) {
                            popUpTo(Dest.Recipes.route)
                        }
                    }
                )
            }

            composable(
                route = Dest.RecipeEdit.route,
                arguments = listOf(navArgument("recipeId") { type = NavType.LongType })
            ) { entry ->
                val recipeId = entry.arguments?.getLong("recipeId") ?: 0L
                val vm: RecipeEditViewModel = viewModel(factory = GenericViewModelFactory {
                    RecipeEditViewModel(recipeId, container.recipeRepository, container.ingredientRepository, container.catalogSyncRepository)
                })
                RecipeEditScreen(
                    viewModel = vm,
                    onBack = { navController.popBackStack() },
                    onSaved = { id ->
                        navController.popBackStack()
                    }
                )
            }

            composable(
                route = Dest.RecipeDetail.route,
                arguments = listOf(navArgument("recipeId") { type = NavType.LongType })
            ) { entry ->
                val recipeId = entry.arguments?.getLong("recipeId") ?: 0L
                val vm: RecipeDetailViewModel = viewModel(factory = GenericViewModelFactory {
                    RecipeDetailViewModel(
                        recipeId, container.recipeRepository, container.ingredientRepository,
                        container.shoppingListRepository, container.unlockedDetailsRepository, container.favoriteCountRepository
                    )
                })
                RecipeDetailScreen(
                    viewModel = vm,
                    onBack = { navController.popBackStack() },
                    onEdit = { id -> navController.navigate(Dest.RecipeEdit.path(id)) },
                    onDuplicated = { id ->
                        navController.navigate(Dest.RecipeDetail.path(id)) {
                            popUpTo(Dest.Recipes.route)
                        }
                    },
                    // Same as tapping the Shopping tab, so the recipe is still there when you return to Recipes.
                    onOpenShopping = {
                        navController.navigate(Dest.Shopping.route) {
                            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                )
            }
        }
        // A solid strip behind the phone's own buttons: when the bar has slid away, content never shows through them.
        if (showBottomBar) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .windowInsetsBottomHeight(WindowInsets.navigationBars)
                    .background(MaterialTheme.colorScheme.background)
            )
        }
      }
    }
}
