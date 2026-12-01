package com.mojrucek.app.ui.intro

import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Kitchen
import androidx.compose.material.icons.outlined.Restaurant
import androidx.compose.material.icons.outlined.ShoppingCart
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mojrucek.app.ui.components.PrimaryPillButton
import com.mojrucek.app.ui.theme.MojRucekTheme
import com.mojrucek.app.ui.theme.Spacing
import kotlinx.coroutines.launch

/** One page of the guide: a picture (an icon on a soft circle), a title, and a few short lines. */
data class GuidePage(val icon: ImageVector, val title: String, val lines: List<String>)

object IntroContent {
    val pages: List<GuidePage> = listOf(
        GuidePage(
            Icons.Outlined.Restaurant, "Добредојдовте во Мој ручек",
            listOf("Планирајте го секојдневното јадење, следете ги потребните намирници и составете листа за купување – сѐ на едно место.",
                "Ова кратко упатство ќе ве воведе во начинот на функционирање на апликацијата. Слободно можете да го прескокнете.")
        ),
        GuidePage(
            Icons.AutoMirrored.Outlined.MenuBook, "1. Рецепти",
            listOf("Прелистувајте ги достапните рецепти, пребарувајте по име или користете филтри.",
                "Отворете рецепт за да ги видите состојките и чекорите на подготовка, а омилените означете ги за полесен пристап.",
                "Имате свој рецепт? Допрете „Предложи рецепт“ и испратете ни го.")
        ),
        GuidePage(
            Icons.Outlined.Kitchen, "2. Вашите намирници",
            listOf("Евидентирајте ги намирниците што ги поседувате и нивниот рок на траење.",
                "Врз основа на тоа, апликацијата ќе ве извести кои состојки ви недостасуваат за избраните рецепти, како и кои намирници наскоро ќе истечат.")
        ),
        GuidePage(
            Icons.Outlined.CalendarMonth, "3. Неделен план",
            listOf("Организирајте ги рецептите во неделен распоред, ден по ден.",
                "Распоредот е целосно флексибилен – во секој момент можете да го прилагодувате според вашите потреби.")
        ),
        GuidePage(
            Icons.Outlined.ShoppingCart, "4. Листа за купување",
            listOf("Пренесете ги на листата за купување само состојките што навистина ви недостасуваат за одреден рецепт.",
                "При пазарувањето, едноставно означете ги набавените артикли.")
        ),
        GuidePage(
            Icons.Outlined.AutoAwesome, "5. Помошник",
            listOf("Обратете се со прашање до помошникот – на пример, кое јадење можете да го подготвите од намирниците што веќе ги поседувате.",
                "Помошникот ќе ви понуди предлози, додека конечната одлука за вашиот план останува целосно на вас.")
        )
    )
}

/** Remembers on this phone that the guide has been shown. */
class IntroPreference(private val prefs: SharedPreferences) {
    fun seen(): Boolean = prefs.getBoolean(KEY, false)
    fun markSeen() { prefs.edit().putBoolean(KEY, true).apply() }

    private companion object { const val KEY = "intro_seen" }
}

/** Full-screen swipeable guide. [onDone] is called by "Прескокни" and by the last page's button. */
@Composable
fun IntroGuide(onDone: () -> Unit, pages: List<GuidePage> = IntroContent.pages) {
    val pager = rememberPagerState(pageCount = { pages.size })
    val scope = rememberCoroutineScope()
    val last = pager.currentPage == pages.lastIndex

    Scaffold { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = Spacing.screenHorizontal, vertical = 16.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (!last) TextButton(onClick = onDone) { Text("Прескокни") } else Spacer(Modifier.height(48.dp))
            }
            HorizontalPager(pager, modifier = Modifier.weight(1f)) { index -> GuidePageView(pages[index]) }
            Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalArrangement = Arrangement.Center) {
                repeat(pages.size) { i ->
                    val color = if (i == pager.currentPage) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                    Box(Modifier.padding(4.dp).size(if (i == pager.currentPage) 10.dp else 8.dp).clip(CircleShape).background(color))
                }
            }
            PrimaryPillButton(
                if (last) "Започни" else "Следно",
                onClick = { if (last) onDone() else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun GuidePageView(page: GuidePage) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            Modifier.size(180.dp).clip(CircleShape).background(MojRucekTheme.colors.greenContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(page.icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(88.dp))
        }
        Spacer(Modifier.height(32.dp))
        Text(
            page.title, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() }
        )
        Spacer(Modifier.height(16.dp))
        page.lines.forEach { line ->
            Text(
                line, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = 10.dp)
            )
        }
    }
}
