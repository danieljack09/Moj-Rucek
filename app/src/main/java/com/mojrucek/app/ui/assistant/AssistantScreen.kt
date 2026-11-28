package com.mojrucek.app.ui.assistant

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Restaurant
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mojrucek.app.domain.assistant.AssistantMenuItem
import com.mojrucek.app.domain.assistant.AssistantTexts
import com.mojrucek.app.domain.assistant.RankedOption
import com.mojrucek.app.domain.assistant.SubstitutionEntry
import com.mojrucek.app.domain.assistant.Substitutions
import com.mojrucek.app.ui.components.CategoryIconCircle
import com.mojrucek.app.ui.components.EmptyState
import com.mojrucek.app.ui.components.MacedonianDayNames
import com.mojrucek.app.ui.components.OutlinePillButton
import com.mojrucek.app.ui.components.PillListRow
import com.mojrucek.app.ui.components.PillSearchField
import com.mojrucek.app.ui.components.PillTextButton
import com.mojrucek.app.ui.components.PrimaryPillButton
import com.mojrucek.app.ui.components.ScreenHeader
import com.mojrucek.app.ui.components.SectionCard
import com.mojrucek.app.ui.recipes.RecipeThumb
import com.mojrucek.app.ui.theme.Spacing
import kotlinx.coroutines.delay

/** The "Помошник": four ready-made questions, answered from the app's own data (no AI, no internet). */
@Composable
fun AssistantScreen(
    viewModel: AssistantViewModel,
    onBack: () -> Unit,
    onOpenRecipe: (Long) -> Unit,
    onOpenPlanner: () -> Unit
) {
    val ui by viewModel.state.collectAsState()
    val goBack = { if (!viewModel.back()) onBack() }
    BackHandler(onBack = goBack)

    LaunchedEffect(ui.message) {
        if (ui.message != null) {
            delay(3000)
            viewModel.dismissMessage()
        }
    }

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
            ScreenHeader(
                title = "Помошник",
                modifier = Modifier.padding(horizontal = Spacing.screenHorizontal),
                onBack = goBack
            )
            ui.message?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = Spacing.screenHorizontal, vertical = 4.dp)
                )
            }
            when (val stage = ui.stage) {
                AssistantStage.Menu -> MenuStage(viewModel)
                AssistantStage.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                is AssistantStage.CookNow -> RecipeListStage(
                    stage.rows, onOpenRecipe,
                    emptyTitle = AssistantTexts.NOTHING_TO_COOK,
                    heading = "Можеш да сготвиш"
                )
                is AssistantStage.Expiring -> RecipeListStage(
                    stage.rows, onOpenRecipe,
                    emptyTitle = if (stage.anyExpiring) AssistantTexts.EXPIRING_NO_RECIPE else AssistantTexts.NOTHING_EXPIRING,
                    heading = "Искористи ги наскоро"
                )
                is AssistantStage.WeekAsk -> WeekAskStage(stage, viewModel)
                is AssistantStage.Week -> WeekStage(stage, viewModel, onOpenRecipe)
                is AssistantStage.WeekSaved -> EmptyState(
                    icon = Icons.Outlined.CheckCircle,
                    title = if (stage.saved > 0) "Планот е зачуван (${stage.saved} ${if (stage.saved == 1) "ден" else "дена"})."
                    else "Нема што да се зачува: деновите веќе се пополнети.",
                    actionLabel = "Отвори планер",
                    onAction = onOpenPlanner,
                    modifier = Modifier.fillMaxSize()
                )
                is AssistantStage.SubstitutePick -> SubstitutePickStage(stage, viewModel)
                is AssistantStage.SubstituteAnswer -> SubstituteAnswerStage(stage, viewModel)
            }
        }
    }
}

@Composable
private fun MenuStage(viewModel: AssistantViewModel) {
    LazyColumn(
        contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item { QuestionRow(AssistantTexts.MENU_COOK_NOW, Icons.Outlined.Restaurant, viewModel::askCookNow) }
        item { QuestionRow(AssistantTexts.MENU_EXPIRING, Icons.Outlined.Timer, viewModel::askExpiring) }
        item { QuestionRow(AssistantTexts.MENU_WEEK_PLAN, Icons.Outlined.CalendarMonth, viewModel::askWeek) }
        item { QuestionRow(AssistantTexts.MENU_SUBSTITUTE, Icons.Outlined.SwapHoriz, viewModel::askSubstitute) }
    }
}

@Composable
private fun QuestionRow(item: AssistantMenuItem, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    PillListRow(
        title = item.title,
        subtitle = item.description,
        leading = { CategoryIconCircle(icon) },
        onClick = onClick,
        titleMaxLines = 2,
        subtitleMaxLines = 3
    )
}

@Composable
private fun RecipeListStage(
    rows: List<AssistantRecipeRow>,
    onOpenRecipe: (Long) -> Unit,
    emptyTitle: String,
    heading: String
) {
    if (rows.isEmpty()) {
        EmptyState(icon = Icons.Outlined.Restaurant, title = emptyTitle, modifier = Modifier.fillMaxSize())
        return
    }
    LazyColumn(
        contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Text(heading, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
        }
        items(rows, key = { it.recipeId }) { r -> RecipeRowItem(r, onOpenRecipe) }
    }
}

@Composable
private fun RecipeRowItem(r: AssistantRecipeRow, onOpenRecipe: (Long) -> Unit, trailing: (@Composable () -> Unit)? = null) {
    PillListRow(
        title = r.name,
        subtitle = r.subtitle,
        leading = { RecipeThumb(r.imageUri, r.category) },
        trailing = trailing,
        onClick = { onOpenRecipe(r.recipeId) },
        subtitleMaxLines = 2,
        supportingContent = r.detail?.let { d ->
            { Text(d, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2) }
        }
    )
}

@Composable
private fun WeekAskStage(stage: AssistantStage.WeekAsk, viewModel: AssistantViewModel) {
    if (stage.daysToFill == 0) {
        EmptyState(icon = Icons.Outlined.CheckCircle, title = "Неделата е веќе пополнета.", modifier = Modifier.fillMaxSize())
        return
    }
    Column(
        Modifier.padding(horizontal = Spacing.screenHorizontal, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            "Колку време имаш за готвење? Ќе предложам јадења за ${stage.daysToFill} ${if (stage.daysToFill == 1) "ден" else "дена"}.",
            style = MaterialTheme.typography.bodyLarge
        )
        OutlinePillButton("До 30 мин", { viewModel.planWeek(30) }, Modifier.fillMaxWidth())
        OutlinePillButton("До 60 мин", { viewModel.planWeek(60) }, Modifier.fillMaxWidth())
        OutlinePillButton("Без ограничување", { viewModel.planWeek(null) }, Modifier.fillMaxWidth())
    }
}

@Composable
private fun WeekStage(stage: AssistantStage.Week, viewModel: AssistantViewModel, onOpenRecipe: (Long) -> Unit) {
    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Text(
                    "Мој предлог. Ништо не се менува додека не го прифатиш.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            stage.limitNote?.let { note ->
                item { Text(note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
            }
            items(stage.rows, key = { it.day }) { row ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(MacedonianDayNames[row.day - 1], style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val recipe = row.recipe
                    if (recipe != null) {
                        RecipeRowItem(recipe, onOpenRecipe, trailing = { PillTextButton("Замени", { viewModel.swapDay(row.day) }) })
                    } else {
                        Text(row.reason ?: "Нема предлог.", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Spacing.screenHorizontal, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinePillButton("Назад", { viewModel.toMenu() }, Modifier.weight(1f))
            PrimaryPillButton("Прифати", { viewModel.acceptWeek() }, Modifier.weight(1f), enabled = stage.canAccept)
        }
    }
}

@Composable
private fun SubstitutePickStage(stage: AssistantStage.SubstitutePick, viewModel: AssistantViewModel) {
    Column(Modifier.fillMaxSize()) {
        PillSearchField(
            value = stage.query,
            onValueChange = viewModel::showSubstitutePick,
            placeholder = "Која состојка ти недостига?",
            modifier = Modifier.padding(horizontal = Spacing.screenHorizontal, vertical = 8.dp)
        )
        if (stage.results.isEmpty()) {
            Text(
                Substitutions.NOT_FOUND,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(horizontal = Spacing.screenHorizontal, vertical = 12.dp)
            )
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(stage.results, key = { it.names.first() }) { entry ->
                    PillListRow(title = entry.displayName, onClick = { viewModel.pickSubstitute(entry) })
                }
            }
        }
    }
}

@Composable
private fun SubstituteAnswerStage(stage: AssistantStage.SubstituteAnswer, viewModel: AssistantViewModel) {
    LazyColumn(
        contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item { Text("Наместо: ${stage.entry.displayName.lowercase()}", style = MaterialTheme.typography.titleMedium) }
        stage.entry.note?.let { note ->
            item { Text(note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
        }
        items(stage.options, key = { it.option.what }) { ranked -> OptionCard(ranked) }
        item { Text(Substitutions.DISCLAIMER, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        item { OutlinePillButton("Друга состојка", { viewModel.showSubstitutePick("") }, Modifier.fillMaxWidth()) }
    }
}

@Composable
private fun OptionCard(ranked: RankedOption) {
    SectionCard {
        Text(ranked.option.what.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Text(ranked.option.amount, style = MaterialTheme.typography.bodyMedium)
        if (ranked.inPantry) {
            Spacer(Modifier.height(6.dp))
            Text("Го имаш дома", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
}
