package io.github.pierrebog.lasermediaplayer.ext

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import io.github.pierrebog.lasermediaplayer.ui.options.OptionsMetrics
import io.github.pierrebog.lasermediaplayer.ui.options.Rows
import io.github.pierrebog.lasermediaplayer.ui.options.Section
import io.github.pierrebog.lasermediaplayer.ui.options.ValueRow

/**
 * FEAT-024 — Options › Avancé par catégories, sans toucher l'écran Options de l'amont.
 * - Arrivée : une ligne par catégorie (titre, contenu, résumé `summary`).
 * - Une catégorie ouverte : « ‹ Avancé » puis ses seuls réglages (`row`), focus sur le 1er réglage.
 * - Retour (ou « ‹ Avancé ») : retour à la liste, focus sur la catégorie quittée ; un 2e Retour ferme Options
 *   (notre BackHandler n'existe que tant qu'une catégorie est ouverte, et passe avant celui d'Options).
 */
@Composable
internal fun AdvancedCategories(
    metrics: OptionsMetrics,
    row: @Composable (AdvancedRow) -> Unit,
    summary: (AdvancedCategory) -> String,
) {
    var open by rememberSaveable { mutableStateOf<AdvancedCategory?>(null) }
    var left by rememberSaveable { mutableStateOf<AdvancedCategory?>(null) }
    val categoryFocus = remember { AdvancedCategory.entries.associateWith { FocusRequester() } }
    val firstSetting = remember { FocusRequester() }
    val current = open
    if (current == null) {
        Section("Avancé", metrics) {
            Rows(*AdvancedCategory.entries.map { c ->
                @Composable {
                    Box(Modifier.focusRequester(categoryFocus.getValue(c))) {
                        ValueRow(c.title, summary(c), metrics, detail = c.contents, onClick = { left = c; open = c })
                    }
                }
            }.toTypedArray())
        }
        // Retour d'une catégorie : le focus revient sur elle (la ligne cliquée avait disparu).
        LaunchedEffect(Unit) {
            val back = left ?: return@LaunchedEffect
            withFrameNanos { }
            runCatching { categoryFocus.getValue(back).requestFocus() }
        }
    } else {
        BackHandler { open = null }
        Section(current.pageTitle(), metrics, footer = current.footer()) {
            Rows(
                { ValueRow("‹ Avancé", "", metrics, detail = "Revenir aux catégories", onClick = { open = null }) },
                *current.rows.mapIndexed { i, r ->
                    @Composable {
                        Box(if (i == 0) Modifier.focusRequester(firstSetting) else Modifier) { row(r) }
                    }
                }.toTypedArray(),
            )
        }
        LaunchedEffect(current) {
            withFrameNanos { }
            runCatching { firstSetting.requestFocus() }
        }
    }
}
