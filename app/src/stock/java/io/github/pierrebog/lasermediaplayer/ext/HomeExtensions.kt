package io.github.pierrebog.lasermediaplayer.ext

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import io.github.pierrebog.lasermediaplayer.ui.home.PlaybackRequest

/** Laser Media Player itself: nothing more than "no drive detected" (FEAT-001, Q3). */
@Composable
internal fun rememberNoDriveAction(@Suppress("UNUSED_PARAMETER") onPlay: (PlaybackRequest) -> Unit): HomeAction? = null

/** Laser Media Player itself: no extra button in the home header (FEAT-012). */
@Composable
@Suppress("UNUSED_PARAMETER")
internal fun HeaderExtras(onPlay: (PlaybackRequest) -> Unit, buttonSize: Dp) {}
