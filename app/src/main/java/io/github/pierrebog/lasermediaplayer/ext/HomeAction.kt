package io.github.pierrebog.lasermediaplayer.ext

import androidx.annotation.DrawableRes

/**
 * A button a flavor adds to a home screen message (FEAT-001: "no drive detected" -> open an ISO image in
 * Laser Media Player Plus). Given by `rememberNoDriveAction` in `app/src/<flavor>/.../ext/`; `stock` gives none.
 */
class HomeAction(val label: String, @DrawableRes val icon: Int, val run: () -> Unit)
