package io.github.pierrebog.lasermediaplayer.ext

import androidx.compose.runtime.Composable
import io.github.pierrebog.lasermediaplayer.LaserApp
import io.github.pierrebog.lasermediaplayer.ui.options.OptionsMetrics

/** Laser Media Player itself: no extension. */
fun playbackExtensions(@Suppress("UNUSED_PARAMETER") app: LaserApp): List<PlaybackExtension> = emptyList()

/** No settings of its own either. */
internal fun optionsSections(): List<@Composable (OptionsMetrics) -> Unit> = emptyList()
