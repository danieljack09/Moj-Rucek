package com.mojrucek.app.ui.recipes

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mojrucek.app.data.entity.RecipeCategory
import com.mojrucek.app.domain.suggest.SuggestionDraft
import com.mojrucek.app.domain.suggest.SuggestionTexts
import com.mojrucek.app.domain.unit.MeasurementUnit
import com.mojrucek.app.ui.components.AppChip
import com.mojrucek.app.ui.components.CircleIconButton
import com.mojrucek.app.ui.components.OutlinePillButton
import com.mojrucek.app.ui.components.PillDropdownField
import com.mojrucek.app.ui.components.PillTextField
import com.mojrucek.app.ui.components.PrimaryPillButton
import com.mojrucek.app.ui.components.ScreenHeader
import com.mojrucek.app.ui.theme.MojRucekTheme
import com.mojrucek.app.ui.theme.Spacing

private val categoryOptions: List<RecipeCategory?> = listOf<RecipeCategory?>(null) + RecipeCategory.entries

/** "Предложи рецепт": the admin panel's recipe form, sent to the owner's inbox instead of being saved. */
@Composable
fun SuggestRecipeScreen(viewModel: SuggestRecipeViewModel, onBack: () -> Unit) {
    val state by viewModel.ui.collectAsState()
    val d = state.draft
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) viewModel.setPhoto(PhotoShrinker.toJpeg(context.contentResolver, uri))
    }
    val pickPhoto = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }

    Scaffold { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
            ScreenHeader(title = "Предложи рецепт", onBack = onBack, modifier = Modifier.padding(horizontal = Spacing.screenHorizontal))
            if (state.sent) {
                Column(Modifier.padding(Spacing.screenHorizontal), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(state.message ?: SuggestionTexts.SENT, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
                    PrimaryPillButton("Назад", onClick = onBack, modifier = Modifier.fillMaxWidth())
                }
                return@Column
            }
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(Spacing.screenHorizontal, 8.dp, Spacing.screenHorizontal, Spacing.betweenSections),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Text(
                        "Имаш рецепт што би сакал да го има во апликацијата? Испрати го и ќе го прегледам.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onBackground
                    )
                }
                item {
                    val bmp = remember(state.photo) { state.photo?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }
                    if (bmp != null) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Image(
                                bmp, contentDescription = "Избрана слика", contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxWidth().height(200.dp).clip(MaterialTheme.shapes.large)
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinePillButton("Друга слика", onClick = { pickPhoto() })
                                OutlinePillButton("Отстрани", onClick = viewModel::clearPhoto)
                            }
                        }
                    } else {
                        OutlinePillButton("Додади слика (опционално)", onClick = { pickPhoto() }, modifier = Modifier.fillMaxWidth())
                    }
                }
                item { PillTextField(d.name, viewModel::setName, "Име на рецептот", isError = state.showProblems && d.name.isBlank()) }
                item { PillTextField(d.description, viewModel::setDescription, "Опис (опционално)", singleLine = false, minLines = 2) }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        PillTextField(
                            d.servingsText, viewModel::setServings, "Порции", modifier = Modifier.weight(1f),
                            isError = d.servingsText.trim().toIntOrNull()?.let { it in 1..100 } != true
                        )
                        PillDropdownField(
                            label = "Категорија", selectedText = d.category?.displayName ?: "Без категорија",
                            options = categoryOptions, optionLabel = { it?.displayName ?: "Без категорија" },
                            isSelected = { it == d.category }, onSelect = viewModel::setCategory, modifier = Modifier.weight(1.6f)
                        )
                    }
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        PillTextField(d.prepTimeText, viewModel::setPrep, "Подготовка (мин)", modifier = Modifier.weight(1f))
                        PillTextField(d.cookTimeText, viewModel::setCook, "Готвење (мин)", modifier = Modifier.weight(1f))
                    }
                }
                item { PillTextField(d.tagsText, viewModel::setTags, "Ознаки, одделени со запирка (опционално)") }

                item { Section("Намирници") }
                itemsIndexed(d.ingredients) { i, line ->
                    val fieldColor = MaterialTheme.colorScheme.background
                    Column(
                        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(MojRucekTheme.colors.greenContainer)
                            .padding(start = Spacing.rowPadding, top = Spacing.rowPadding, end = 4.dp, bottom = Spacing.rowPadding),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            PillTextField(
                                line.name, { v -> viewModel.updateLine(i) { it.copy(name = v) } }, "Намирница",
                                containerColor = fieldColor, modifier = Modifier.weight(1f)
                            )
                            CircleIconButton(
                                Icons.Outlined.DeleteOutline, contentDescription = "Избриши намирница",
                                onClick = { viewModel.removeLine(i) }, containerColor = fieldColor
                            )
                        }
                        val hints = viewModel.namesFor(line.name)
                        if (hints.isNotEmpty()) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                hints.take(3).forEach { h -> AppChip(h, selected = false, onClick = { viewModel.updateLine(i) { it.copy(name = h) } }) }
                            }
                        }
                        Row(modifier = Modifier.padding(end = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PillTextField(
                                line.quantityText, { v -> viewModel.updateLine(i) { it.copy(quantityText = v) } }, "Количина",
                                containerColor = fieldColor, modifier = Modifier.weight(1f),
                                isError = line.name.isNotBlank() && SuggestionDraft.parseQuantity(line.quantityText) == null
                            )
                            PillDropdownField(
                                label = "Единица", selectedText = line.unit.displayName, options = MeasurementUnit.entries,
                                optionLabel = { it.displayName }, isSelected = { it == line.unit },
                                onSelect = { u -> viewModel.updateLine(i) { it.copy(unit = u) } },
                                containerColor = fieldColor, modifier = Modifier.weight(1f)
                            )
                        }
                        PillTextField(
                            line.notes, { v -> viewModel.updateLine(i) { it.copy(notes = v) } }, "Забелешка (опционално)",
                            containerColor = fieldColor, modifier = Modifier.padding(end = 8.dp)
                        )
                    }
                }
                item { OutlinePillButton("+ Додади намирница", onClick = viewModel::addLine, modifier = Modifier.fillMaxWidth()) }

                item { Section("Чекори на подготовка") }
                itemsIndexed(d.steps) { i, step ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PillTextField(step, { viewModel.setStep(i, it) }, "Чекор ${i + 1}", singleLine = false, modifier = Modifier.weight(1f))
                        CircleIconButton(Icons.Outlined.DeleteOutline, contentDescription = "Избриши чекор", onClick = { viewModel.removeStep(i) })
                    }
                }
                item { OutlinePillButton("+ Додади чекор", onClick = viewModel::addStep, modifier = Modifier.fillMaxWidth()) }

                item { PillTextField(d.notes, viewModel::setNotes, "Белешки (опционално)", singleLine = false, minLines = 2) }
                item { PillTextField(d.senderName, viewModel::setSender, "Твоето име (опционално)") }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = d.consent, onCheckedChange = viewModel::setConsent)
                        Text(SuggestionTexts.CONSENT, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onBackground)
                    }
                }
                state.message?.let { m -> item { Text(m, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) } }
                item {
                    PrimaryPillButton(
                        if (state.sending) "Се испраќа…" else "Испрати предлог",
                        onClick = viewModel::send, enabled = !state.sending, modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
private fun Section(text: String) {
    Text(
        text, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.padding(top = Spacing.betweenSections - 12.dp).semantics { heading() }
    )
}
