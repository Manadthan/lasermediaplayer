package io.github.pierrebog.lasermediaplayer.ext

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.TextUnit
import io.github.pierrebog.lasermediaplayer.disc.DiscInfo
import java.io.File

/** Laser Media Player itself: no local covers (FEAT-002, Q5). */
@Suppress("UNUSED_PARAMETER")
internal fun localCover(context: Context, disc: DiscInfo): File? = null

/** Laser Media Player itself: nothing under the disc's title (FEAT-002, Q5). */
@Composable
@Suppress("UNUSED_PARAMETER")
internal fun DiscCoverHint(disc: DiscInfo, textSize: TextUnit) {}
