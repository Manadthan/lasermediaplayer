package io.github.pierrebog.lasermediaplayer.ui.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.ViewTreeObserver
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import io.github.pierrebog.lasermediaplayer.R
import io.github.pierrebog.lasermediaplayer.disc.DiscKind
import io.github.pierrebog.lasermediaplayer.ui.FormFactor
import io.github.pierrebog.lasermediaplayer.ui.home.DiscSpinner
import io.github.pierrebog.lasermediaplayer.ui.home.FileTrackSheets
import io.github.pierrebog.lasermediaplayer.ui.home.PlaybackRequest
import io.github.pierrebog.lasermediaplayer.ui.home.TrackSheetKind
import io.github.pierrebog.lasermediaplayer.ui.home.TrackSheets
import io.github.pierrebog.lasermediaplayer.ui.home.discTitle
import io.github.pierrebog.lasermediaplayer.ui.home.fileTrackButtonTexts
import io.github.pierrebog.lasermediaplayer.ui.home.formatTime
import io.github.pierrebog.lasermediaplayer.ui.home.trackButtonTexts
import io.github.pierrebog.lasermediaplayer.ui.theme.BodyFamily
import io.github.pierrebog.lasermediaplayer.ui.theme.DisplayFamily
import io.github.pierrebog.lasermediaplayer.ui.theme.LaserColors
import io.github.pierrebog.lasermediaplayer.ui.theme.LaserType
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds
import org.videolan.libvlc.util.VLCVideoLayout

/**
 * The video player: DVD-Video, Blu-ray, VCD, and a data disc's video file
 * or disc image, one at a time. "Lecture vidéo" in the C′ mockups.
 *
 * TV and landscape: the picture full screen, the controls over it - title and
 * chapter on top, and the time of day at the right (an option); seek bar
 * with the chapters, transport, and the fill,
 * audio, subtitle and disc menu buttons at the bottom - hidden after a few
 * seconds of playback. Portrait: the picture in a band at the top, the
 * controls below, always shown.
 *
 * "Remplir l'écran" crops the picture to the screen. It is offered only
 * full screen, when the picture's shape is not the screen's, and the choice
 * is remembered for the disc, like its tracks.
 *
 * The remote: while the controls are hidden, left/right seek, the controls
 * staying hidden, and OK, up and down show them; while they show, the arrows
 * move between them; while a disc menu shows, the arrows and OK go to it.
 * Media keys work at any time, and so do the Menu key (see
 * PlayerController.menuKey()), the audio track and captions keys, which
 * open the audio and subtitle choices. Pausing with the remote brings the
 * controls up, as a tap does - a Blu-ray's own pause bar is never shown,
 * see bluray.c.
 *
 * The menu button opens a DVD's root menu, a Blu-ray's pop-up. Back closes
 * the pop-up, and in a DVD's menu opened over the film goes back to it.
 *
 * A first picture long in coming is waited for with the disc turning, as
 * when it is identified, and what it waits for when that is known (Wait).
 */
@Composable
fun VideoPlayer(
    request: PlaybackRequest,
    ui: PlayerUi,
    controller: PlayerController,
    form: FormFactor,
    driveLabel: String?,
    onBack: () -> Unit,
) {
    val overlay = form != FormFactor.PORTRAIT
    var controls by remember { mutableStateOf(true) }
    var sheet by remember { mutableStateOf<TrackSheetKind?>(null) }
    /* Bumped on every key or tap: the controls stay while the user acts. */
    var activity by remember { mutableIntStateOf(0) }
    val rootFocus = remember { FocusRequester() }
    val playFocus = remember { FocusRequester() }

    if (overlay) FullScreen()
    /* Out of sight - Home - the picture stops and the sound plays on; back,
     * the picture comes back. See PlayerController.toBackground(). */
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> controller.toBackground()
                Lifecycle.Event.ON_START -> controller.toForeground()
                else -> {}
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    BackHandler {
        when {
            sheet != null -> sheet = null
            /* A Blu-ray's pop-up, over the film: closed, the film goes on. */
            ui.popup -> controller.openDiscMenu()
            /* A DVD's menu, opened over its film: back to it. */
            ui.filmBehind -> controller.resumeFilm()
            overlay && controls && form == FormFactor.TV && ui.playing -> controls = false
            else -> onBack()
        }
    }
    /* A disc's menu takes the screen: the controls, not drawn over it, are
     * hidden - else the first Back would only hide them. They do not come
     * back with the film. */
    LaunchedEffect(ui.inMenu) {
        if (ui.inMenu) controls = false
    }
    /* Controls hide themselves while playing, in the overlay only. */
    LaunchedEffect(controls, ui.playing, activity, sheet, overlay) {
        if (overlay && controls && ui.playing && sheet == null) {
            delay(CONTROLS_TIMEOUT)
            controls = false
        }
    }
    /* The remote's focus: on play/pause with the controls, else on the screen
     * itself, which takes the keys. Asked again when the input mode changes:
     * after a touch or a mouse click - the controls brought up that way -
     * nothing takes the focus, the buttons not being focusable in touch
     * mode, and the first key ends that mode. */
    val inputMode = LocalInputModeManager.current.inputMode
    /* The screen itself has the focus, not one of the controls. */
    var rootFocused by remember { mutableStateOf(false) }
    LaunchedEffect(controls, ui.inMenu, inputMode) {
        runCatching {
            if (controls && !ui.inMenu) playFocus.requestFocus() else rootFocus.requestFocus()
        }
    }

    /* One picture view for both layouts: a new view on rotation loses the
     * video. In portrait, it is placed over the band's slot. */
    var rootAt by remember { mutableStateOf<Offset?>(null) }
    var rootSize by remember { mutableStateOf(IntSize.Zero) }
    var slot by remember { mutableStateOf<Rect?>(null) }
    val root = rootAt
    val at = slot
    val band = if (!overlay && root != null && at != null) at.translate(-root) else null
    val density = LocalDensity.current
    val videoModifier = when {
        overlay -> Modifier.fillMaxSize()
        band != null -> with(density) {
            Modifier.offset { IntOffset(band.left.roundToInt(), band.top.roundToInt()) }
                .size(band.width.toDp(), band.height.toDp())
        }
        else -> Modifier.fillMaxWidth().aspectRatio(16f / 9f)
    }

    /* Black bars to fill: full screen, a picture of another shape. Never in
     * a disc menu, which has no control to undo it and whose buttons may be
     * cropped away: the film's choice comes back with the film. */
    val canFill = overlay && ui.videoAspect > 0f && rootSize.width > 0 && rootSize.height > 0 &&
        abs(ui.videoAspect * rootSize.height / rootSize.width - 1f) > FILL_THRESHOLD
    val cropped = canFill && ui.fill && !ui.inMenu
    LaunchedEffect(cropped) { controller.setCropped(cropped) }

    val showControls: () -> Unit = { controls = true; activity++ }
    /* The remote's audio track and captions keys: the choices their buttons
     * open, when the buttons are there. Whether the key was used. */
    val openSheet: (TrackSheetKind) -> Boolean = { kind ->
        val fileTracks = ui.fileTracks
        val there = when {
            ui.inMenu || ui.error -> false
            fileTracks != null ->
                if (kind == TrackSheetKind.AUDIO) fileTracks.audio.isNotEmpty()
                else fileTracks.subtitles.isNotEmpty()
            kind == TrackSheetKind.AUDIO ->
                request.disc.kind == DiscKind.VIDEO_CD || request.disc.audioTracks.isNotEmpty()
            else -> request.disc.kind != DiscKind.VIDEO_CD && request.disc.subtitleTracks.isNotEmpty()
        }
        if (there) sheet = kind
        there
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(if (overlay) Color.Black else LaserColors.Background)
            .onGloballyPositioned { rootAt = it.positionInRoot(); rootSize = it.size }
            /* Any touch - on the seek bar, a button, a drag - keeps the
             * controls up for another while, as a key does: seen before the
             * controls take it, and left to them. */
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial)
                        activity++
                    }
                }
            }
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown || sheet != null) return@onPreviewKeyEvent false
                activity++
                val controlsShown = controls || !overlay
                /* The controls are up but the focus is not on them - as at
                 * the start of playback: an arrow puts it on play/pause, from
                 * where the next ones move it. */
                if (controlsShown && rootFocused && !ui.inMenu && event.key in ARROWS) {
                    runCatching { playFocus.requestFocus() }
                    return@onPreviewKeyEvent true
                }
                handleKey(event.key, ui, controller, controlsShown = controlsShown,
                          showControls = showControls, openSheet = openSheet)
            }
            .onFocusChanged { rootFocused = it.isFocused }
            .focusRequester(rootFocus)
            .focusable(),
    ) {
        Video(controller, videoModifier)
        /* Where the picture will be, under the controls. */
        ui.waiting?.let { wait ->
            Box(videoModifier, contentAlignment = Alignment.Center) {
                WaitMessage(wait, compact = !overlay)
            }
        }
        if (overlay) {
            /* A tap shows or hides the controls, or in a disc menu presses
             * its button; over the picture, whose view would take the
             * touches. */
            if (ui.inMenu)
                MenuTouch(controller, Modifier.fillMaxSize())
            else
                Box(Modifier.fillMaxSize().clickable(
                    interactionSource = remember { MutableInteractionSource() }, indication = null) {
                    if (controls) controls = false else showControls()
                })
            if (ui.inMenu && form != FormFactor.TV && controller.menuArrows) {
                MenuPad(controller, Modifier.align(Alignment.BottomEnd).padding(24.dp))
                /* The controls, and their back button, do not show over a
                 * menu: its own, where the controls' would be, with the
                 * arrows - both off, the menu is left alone. */
                CircleButton(R.drawable.ic_chevron_left, stringResource(R.string.back), 44.dp,
                             onClick = onBack, translucent = true,
                             modifier = Modifier.align(Alignment.TopStart).safeDrawingPadding()
                                 .padding(horizontal = 24.dp, vertical = 16.dp))
            }
            if (controls && !ui.error && !ui.inMenu)
                Overlay(request, ui, controller, form, playFocus, onBack, canFill,
                        onAudio = { sheet = TrackSheetKind.AUDIO }, onSubtitles = { sheet = TrackSheetKind.SUBTITLES })
        } else {
            Portrait(request, ui, controller, driveLabel, playFocus, onBack,
                     onAudio = { sheet = TrackSheetKind.AUDIO }, onSubtitles = { sheet = TrackSheetKind.SUBTITLES },
                     onBand = { slot = it.boundsInRoot() })
            if (ui.inMenu) MenuTouch(controller, videoModifier)
        }

        if (ui.error)
            Text(stringResource(if (ui.aacsError) R.string.player_error_aacs else R.string.player_error),
                 style = LaserType.Body, textAlign = TextAlign.Center,
                 modifier = Modifier.align(Alignment.Center).padding(horizontal = 32.dp))

        /* As on the disc screen; a choice applies at once and is saved for
         * the disc. A data disc's file's, from libVLC's tracks and the files
         * accompanying it, is not saved. */
        sheet?.let { open ->
            val fileTracks = ui.fileTracks
            if (fileTracks != null)
                FileTrackSheets(fileTracks, open, form,
                                onAudio = { controller.chooseFileAudio(it); sheet = null },
                                onSubtitles = { controller.chooseFileSubtitles(it); sheet = null },
                                onDismiss = { sheet = null })
            else
                TrackSheets(request.disc, ui.selected, open, form,
                            onChoice = { controller.chooseTracks(it); sheet = null },
                            onDismiss = { sheet = null })
        }
        /* Extensions' screens - a dialog - outside the controls that hide
         * (docs/dbz/SOCLE-PATCHES.md). */
        controller.extensionScreens.forEach { it() }
    }
}

/** The remote's keys. Returns whether the key was used. */
private fun handleKey(key: Key, ui: PlayerUi, controller: PlayerController,
                      controlsShown: Boolean, showControls: () -> Unit,
                      openSheet: (TrackSheetKind) -> Boolean): Boolean {
    when (key) {
        Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause -> {
            /* Paused, the controls show; not over a disc's menu. */
            val pausing = ui.playing && !ui.inMenu
            controller.togglePause()
            if (pausing) showControls()
            return true
        }
        Key.MediaNext -> { controller.nextChapter(); return true }
        Key.MediaPrevious -> { controller.previousChapter(); return true }
        Key.MediaFastForward -> { controller.seekBy(SEEK_STEP_MS); showControls(); return true }
        Key.MediaRewind -> { controller.seekBy(-SEEK_STEP_MS); showControls(); return true }
        Key.Menu -> if (controller.menuKey()) return true
        Key.MediaAudioTrack -> if (openSheet(TrackSheetKind.AUDIO)) return true
        Key.Captions -> if (openSheet(TrackSheetKind.SUBTITLES)) return true
    }
    if (ui.inMenu) {
        val action = when (key) {
            Key.DirectionUp -> NavAction.UP
            Key.DirectionDown -> NavAction.DOWN
            Key.DirectionLeft -> NavAction.LEFT
            Key.DirectionRight -> NavAction.RIGHT
            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> NavAction.ACTIVATE
            else -> null
        }
        if (action != null) {
            controller.navigate(action)
            return true
        }
        return false
    }
    /* The controls are up: the focus moves between them. */
    if (controlsShown) return false
    when (key) {
        /* A seek leaves the picture alone: the controls stay hidden. */
        Key.DirectionLeft -> { controller.seekBy(-SEEK_STEP_MS); return true }
        Key.DirectionRight -> { controller.seekBy(SEEK_STEP_MS); return true }
        Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.DirectionUp, Key.DirectionDown -> {}
        else -> return false
    }
    showControls()
    return true
}

/** The picture. The black is drawn under the view, which shows through it. */
@Composable
private fun Video(controller: PlayerController, modifier: Modifier) {
    /* An extension's video output instead (docs/dbz/SOCLE-PATCHES.md). */
    controller.extensionVideo?.let { output ->
        AndroidView(
            factory = { context -> output.createView(context, controller.videoOutputHost).also { it.keepScreenOn = true } },
            onRelease = { output.releaseView(it) },
            modifier = modifier.background(Color.Black),
        )
        return
    }
    AndroidView(
        factory = { context ->
            VLCVideoLayout(context).also {
                it.keepScreenOn = true
                controller.attach(it)
                controller.start(it)
            }
        },
        onRelease = { controller.detach(it) },
        modifier = modifier.background(Color.Black),
    )
}

/**
 * What playback waits for, under the disc turning - as on the home screen
 * while a disc is identified. [compact] for the portrait band.
 */
@Composable
private fun WaitMessage(wait: Wait, compact: Boolean) {
    val (title, hint) = when (wait) {
        Wait.LOADING -> R.string.player_wait_loading to null
        Wait.UNREADABLE -> R.string.player_wait_unreadable to R.string.player_wait_unreadable_hint
        Wait.WAKING -> R.string.state_waking to null
    }
    Column(
        Modifier.padding(horizontal = if (compact) 20.dp else 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 16.dp),
    ) {
        DiscSpinner(if (compact) 56.dp else 112.dp)
        Text(stringResource(title), color = LaserColors.Text, fontFamily = DisplayFamily,
             fontSize = if (compact) 20.sp else 30.sp, textAlign = TextAlign.Center)
        if (hint != null)
            Text(stringResource(hint), color = LaserColors.Muted, fontFamily = BodyFamily,
                 fontSize = if (compact) 13.sp else 16.sp, textAlign = TextAlign.Center)
    }
}

/** Where the touch layer is, for its taps' window coordinates: not state,
 * nothing is drawn from it. */
private class Placement { var coordinates: LayoutCoordinates? = null }

/** Over the picture while a disc menu shows: a tap presses the button under
 * it. */
@Composable
private fun MenuTouch(controller: PlayerController, modifier: Modifier) {
    val placement = remember { Placement() }
    Box(
        modifier
            .onGloballyPositioned { placement.coordinates = it }
            .pointerInput(controller) {
                detectTapGestures { tap ->
                    val coordinates = placement.coordinates?.takeIf { it.isAttached }
                        ?: return@detectTapGestures
                    val at = coordinates.localToWindow(tap)
                    controller.tapMenu(at.x, at.y)
                }
            },
    )
}

/* ---- TV and landscape ------------------------------------------------------ */

@Composable
private fun BoxScope.Overlay(
    request: PlaybackRequest, ui: PlayerUi, controller: PlayerController, form: FormFactor,
    playFocus: FocusRequester, onBack: () -> Unit, canFill: Boolean,
    onAudio: () -> Unit, onSubtitles: () -> Unit,
) {
    val tv = form == FormFactor.TV
    val scrim = Color(0xFF05070A)
    Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(if (tv) 160.dp else 100.dp)
            .background(Brush.verticalGradient(listOf(scrim.copy(alpha = 0.8f), Color.Transparent))))
    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(if (tv) 320.dp else 190.dp)
            .background(Brush.verticalGradient(listOf(Color.Transparent, scrim.copy(alpha = 0.7f),
                                                     scrim.copy(alpha = 0.95f)))))
    Column(
        Modifier
            .fillMaxSize()
            .then(if (tv) Modifier else Modifier.safeDrawingPadding())
            .padding(horizontal = if (tv) 72.dp else 24.dp, vertical = if (tv) 40.dp else 16.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (tv) 24.dp else 14.dp)) {
            CircleButton(R.drawable.ic_chevron_left, stringResource(R.string.back),
                         if (tv) 56.dp else 44.dp, onClick = onBack, translucent = true)
            /* A long title gives way to the clock. */
            Box(Modifier.weight(1f)) {
                Titles(request, ui, if (tv) 40.sp else 24.sp, if (tv) 19.sp else 13.sp)
            }
            if (controller.clock) Clock(if (tv) 30.sp else 20.sp, shadow = true)
        }
        Spacer(Modifier.weight(1f))
        Column(verticalArrangement = Arrangement.spacedBy(if (tv) 24.dp else 14.dp)) {
            TimeRow(ui, controller, if (tv) 19.sp else 13.sp, Color(0xFFC2C8CF),
                    trackColor = LaserColors.Text.copy(alpha = 0.25f))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                ChapterTransport(ui, controller, if (tv) 56.dp else 46.dp, if (tv) 68.dp else 56.dp,
                                 if (tv) 18.dp else 14.dp, playFocus, translucent = true)
                Row(horizontalArrangement = Arrangement.spacedBy(if (tv) 12.dp else 8.dp)) {
                    if (canFill) {
                        val fill = stringResource(R.string.fill_screen)
                        PillButton(R.drawable.ic_fill_screen, fill, fill, if (tv) 52.dp else 44.dp,
                                   if (tv) 18.sp else 14.sp, onClick = { controller.chooseFill(!ui.fill) },
                                   translucent = true, selected = ui.fill)
                    }
                    /* Extensions' buttons (docs/dbz/SOCLE-PATCHES.md). */
                    controller.extensionControls.forEach { it(if (tv) 52.dp else 44.dp, if (tv) 18.sp else 14.sp) }
                    TrackButtons(request, ui, controller, if (tv) 52.dp else 44.dp,
                                 if (tv) 18.sp else 14.sp, onAudio, onSubtitles, translucent = true)
                }
            }
        }
    }
}

/* ---- Portrait ----------------------------------------------------------------- */

@Composable
private fun Portrait(
    request: PlaybackRequest, ui: PlayerUi, controller: PlayerController, driveLabel: String?,
    playFocus: FocusRequester, onBack: () -> Unit,
    onAudio: () -> Unit, onSubtitles: () -> Unit,
    onBand: (LayoutCoordinates) -> Unit,
) {
    /* The picture spans the screen's width; the rest has margins. */
    val margins = Modifier.padding(horizontal = 20.dp)
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(top = 12.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        /* No time of day in a disc's menu either: the controls are gone. */
        PlayerHeader(onBack, driveLabel, tv = false, modifier = margins,
                     clock = controller.clock && !ui.inMenu)
        /* The picture's slot: empty, the view is placed over it. */
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).onGloballyPositioned(onBand))
        Box(margins) { Titles(request, ui, 30.sp, 15.sp) }
        /* No time in a disc's menu. */
        if (!ui.inMenu)
            Box(margins) { TimeRow(ui, controller, 14.sp, LaserColors.Muted, below = true) }
        Spacer(Modifier.weight(1f))
        if (ui.inMenu) {
            if (controller.menuArrows)
                MenuPad(controller, Modifier.align(Alignment.CenterHorizontally))
        } else {
            Column(margins, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    ChapterTransport(ui, controller, 52.dp, 64.dp, 28.dp, playFocus)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    /* Extensions' buttons (docs/dbz/SOCLE-PATCHES.md). */
                    controller.extensionControls.forEach { it(48.dp, 15.sp) }
                    TrackButtons(request, ui, controller, 48.dp, 15.sp, onAudio, onSubtitles,
                                 weighted = true, withMenu = false)
                }
                if (controller.hasDiscMenu)
                    PillButton(R.drawable.ic_menu, stringResource(R.string.disc_menu),
                               stringResource(R.string.disc_menu), 48.dp, 15.sp,
                               onClick = controller::openDiscMenu, modifier = Modifier.fillMaxWidth(),
                               translucent = true)
            }
        }
    }
}

/* ---- shared pieces ----------------------------------------------------------- */

/** The disc's title - a data disc's file's name - and the chapter's name -
 * "Le phare" - or, for a chapter without one, "Chapitre 9 sur 18". None in
 * a menu. */
@Composable
private fun Titles(request: PlaybackRequest, ui: PlayerUi, titleSize: TextUnit, lineSize: TextUnit) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        OneLine(request.files.firstOrNull()?.name ?: discTitle(request.disc),
                titleSize)
        if (!ui.inMenu && ui.chapters.size > 1 && ui.chapter >= 0) {
            val name = ui.chapters[ui.chapter].name
            /* A VCD's chapters are its tracks. */
            val line = name ?: stringResource(
                if (request.row.kind == DiscKind.VIDEO_CD) R.string.track_n_of else R.string.chapter_n_of,
                ui.chapter + 1, ui.chapters.size)
            OneLine(line, lineSize, Color(0xFFC2C8CF))
        }
    }
}

/** Elapsed time, seek bar with the chapters, total time - side by side, or
 * the times below the bar. */
@Composable
private fun TimeRow(ui: PlayerUi, controller: PlayerController, size: TextUnit, color: Color,
                    below: Boolean = false, trackColor: Color = LaserColors.Track) {
    val ticks = ui.chapters.map { it.startMs }
    if (below) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SeekBar(ui.timeMs, ui.lengthMs, controller::seekTo, Modifier.fillMaxWidth(), ticks,
                    trackColor = trackColor)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                OneLine(formatTime(ui.timeMs), size, color, tabular = true)
                if (ui.lengthMs > 0) OneLine(formatTime(ui.lengthMs), size, color, tabular = true)
            }
        }
    } else {
        /* The elapsed time takes the room of the longest it can be, the
         * length's: the bar between keeps its width, and its chapter ticks
         * their place, as the seconds change. */
        val measurer = rememberTextMeasurer()
        val timeWidth = with(LocalDensity.current) {
            measurer.measure(formatTime(maxOf(ui.timeMs, ui.lengthMs)),
                             LaserType.Body.copy(fontSize = size, fontFeatureSettings = "tnum"))
                .size.width.toDp()
        }
        Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Box(Modifier.width(timeWidth), contentAlignment = Alignment.CenterEnd) {
                OneLine(formatTime(ui.timeMs), size, color, tabular = true)
            }
            SeekBar(ui.timeMs, ui.lengthMs, controller::seekTo, Modifier.weight(1f), ticks,
                    trackColor = trackColor)
            if (ui.lengthMs > 0) OneLine(formatTime(ui.lengthMs), size, color, tabular = true)
        }
    }
}

@Composable
private fun ChapterTransport(ui: PlayerUi, controller: PlayerController, small: Dp, big: Dp, gap: Dp,
                             playFocus: FocusRequester, translucent: Boolean = false) {
    val vcd = controller.isVcd
    /* Chapter buttons only when there are chapters to go to. */
    val chapters = ui.chapters.size > 1
    Transport(
        ui.playing, controller::togglePause,
        previous = if (chapters) Skip(stringResource(if (vcd) R.string.previous_track else R.string.previous_chapter),
                                      ui.chapter > 0 || canRestartChapter(ui), controller::previousChapter)
                   else null,
        next = if (chapters) Skip(stringResource(if (vcd) R.string.next_track else R.string.next_chapter),
                                  ui.chapter + 1 < ui.chapters.size, controller::nextChapter)
               else null,
        small, big, Arrangement.spacedBy(gap), playFocus, translucent = translucent,
    )
}

/** Far enough into the chapter for "previous" to go back to its start. */
private fun canRestartChapter(ui: PlayerUi): Boolean {
    val chapter = ui.chapters.getOrNull(ui.chapter) ?: return false
    return ui.timeMs - chapter.startMs > RESTART_THRESHOLD_MS
}

/**
 * Audio, subtitles, disc menu - each only when the disc has some. A VCD's
 * audio button is the channel choice. A data disc's file's, its tracks.
 */
@Composable
private fun RowScope.TrackButtons(
    request: PlaybackRequest, ui: PlayerUi, controller: PlayerController,
    height: Dp, fontSize: TextUnit, onAudio: () -> Unit, onSubtitles: () -> Unit,
    translucent: Boolean = false, weighted: Boolean = false, withMenu: Boolean = true,
) {
    val audioLabel = stringResource(R.string.audio_track)
    val subtitlesLabel = stringResource(R.string.subtitles)
    val each = if (weighted) Modifier.weight(1f) else Modifier
    val fileTracks = ui.fileTracks
    val (audioText, subtitleText) = if (fileTracks != null) fileTrackButtonTexts(fileTracks)
                                    else trackButtonTexts(request.disc, ui.selected)

    if (audioText != null)
        PillButton(R.drawable.ic_audio, audioText, "$audioLabel, $audioText", height, fontSize,
                   onAudio, each, translucent)
    if (subtitleText != null)
        PillButton(R.drawable.ic_subtitles, subtitleText, "$subtitlesLabel, $subtitleText", height,
                   fontSize, onSubtitles, each, translucent)
    if (withMenu && controller.hasDiscMenu)
        PillButton(R.drawable.ic_menu, stringResource(R.string.disc_menu),
                   stringResource(R.string.disc_menu), height, fontSize,
                   controller::openDiscMenu, translucent = translucent)
}

/** Arrow pad for a disc menu on a touch screen. */
@Composable
private fun MenuPad(controller: PlayerController, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally,
           verticalArrangement = Arrangement.spacedBy(4.dp)) {
        CircleButton(R.drawable.ic_chevron_up, stringResource(R.string.nav_up), 52.dp,
                     onClick = { controller.navigate(NavAction.UP) }, translucent = true)
        Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            CircleButton(R.drawable.ic_chevron_left, stringResource(R.string.nav_left), 52.dp,
                         onClick = { controller.navigate(NavAction.LEFT) }, translucent = true)
            CircleButton(R.drawable.ic_ok, stringResource(R.string.nav_ok), 52.dp,
                         onClick = { controller.navigate(NavAction.ACTIVATE) }, translucent = true)
            CircleButton(R.drawable.ic_chevron_right, stringResource(R.string.nav_right), 52.dp,
                         onClick = { controller.navigate(NavAction.RIGHT) }, translucent = true)
        }
        CircleButton(R.drawable.ic_chevron_down, stringResource(R.string.nav_down), 52.dp,
                     onClick = { controller.navigate(NavAction.DOWN) }, translucent = true)
    }
}

/** Hides the system bars while the full-screen player is shown. */
@Composable
private fun FullScreen() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = view.context.findActivity()?.window
        val insets = window?.let { WindowCompat.getInsetsController(it, view) }
        insets?.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insets?.hide(WindowInsetsCompat.Type.systemBars())
        /* A window over the player - a dialog, a system prompt - takes the focus:
        the bars then come back and stay. Hidden again once the player has the focus back. */
        val refocus = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (focused) insets?.hide(WindowInsetsCompat.Type.systemBars())
        }
        view.viewTreeObserver.addOnWindowFocusChangeListener(refocus)
        onDispose {
            view.viewTreeObserver.removeOnWindowFocusChangeListener(refocus)
            insets?.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private const val SEEK_STEP_MS = 30_000L

private val ARROWS = setOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight)
private val CONTROLS_TIMEOUT = 4.seconds
/* Shapes closer than this are the same: a DVD's 720 pixels hold a few
 * columns of margin. */
private const val FILL_THRESHOLD = 0.03f
