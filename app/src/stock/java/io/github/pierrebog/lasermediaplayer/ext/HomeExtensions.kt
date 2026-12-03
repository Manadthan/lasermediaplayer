package io.github.pierrebog.lasermediaplayer.ext

import androidx.compose.runtime.Composable
import io.github.pierrebog.lasermediaplayer.ui.home.PlaybackRequest

/** Laser Media Player itself: nothing more than "no drive detected" (FEAT-001, Q3). */
@Composable
internal fun rememberNoDriveAction(@Suppress("UNUSED_PARAMETER") onPlay: (PlaybackRequest) -> Unit): HomeAction? = null
