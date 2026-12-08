package io.github.pierrebog.lasermediaplayer.ui.home

import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.pierrebog.lasermediaplayer.R
import io.github.pierrebog.lasermediaplayer.disc.DataEntry
import io.github.pierrebog.lasermediaplayer.disc.DiscInfo
import io.github.pierrebog.lasermediaplayer.disc.MediaType
import io.github.pierrebog.lasermediaplayer.ui.FormFactor
import io.github.pierrebog.lasermediaplayer.ui.theme.BodyFamily
import io.github.pierrebog.lasermediaplayer.ui.theme.FocusColors
import io.github.pierrebog.lasermediaplayer.ui.theme.keyNavigation
import io.github.pierrebog.lasermediaplayer.ui.theme.LaserColors
import io.github.pierrebog.lasermediaplayer.ui.theme.LaserType

/**
 * A data disc's screen - "Disque de données gravé", F6, in the mockups: its
 * label and the switch hiding the files LMP cannot play; the folder's path,
 * and the button playing its audio files one after the other; then the
 * folder's entries - its parent, its folders, its files with their sizes,
 * those LMP cannot play greyed out. A folder opens, a file plays.
 *
 * A folder is read from the disc when it is first opened (HomeViewModel);
 * Back goes up to its parent. With the remote, the focus starts on the first
 * entry, or, back in a parent, on the folder just left.
 */
@Composable
fun DataDiscPanel(
    disc: DiscInfo,
    state: HomeState,
    form: FormFactor,
    onOpen: (String) -> Unit,
    onShown: () -> Unit,
    onHide: (Boolean) -> Unit,
    onPlayFile: (DataEntry) -> Unit,
    onPlayFolder: (DataFolder) -> Unit,
) {
    LaunchedEffect(disc.key) { onShown() }
    val folder = state.folder
    if (folder == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { DiscSpinner(56.dp) }
        return
    }
    val tv = form == FormFactor.TV
    val portrait = form == FormFactor.PORTRAIT
    val parent = parentOf(folder.path)
    /* The folder left for another: focused, if it is listed there - the
     * parent's entry for it. */
    var cameFrom by remember(disc.key) { mutableStateOf<String?>(null) }
    val open: (String) -> Unit = { path ->
        cameFrom = folder.path
        onOpen(path)
    }
    BackHandler(enabled = parent != null) { parent?.let(open) }

    val title = discTitle(disc)
    val titleSize = if (tv) 60.sp else 34.sp
    /* The button plays the folder's audio files: a playlist is the audio
     * screen's alone. Only for a folder of music - two files at least, and
     * no video or disc image among what it plays. */
    val media = folder.entries.orEmpty().filter { it.media.playable }
    val playable = media.size >= 2 && media.all { it.media == MediaType.AUDIO }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(if (tv) 18.dp else 14.dp)) {
        val titleText: @Composable (Modifier) -> Unit = { modifier ->
            Text(title, style = LaserType.DiscTitle, fontSize = titleSize, lineHeight = titleSize * 0.98f,
                 maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier)
        }
        if (portrait) {
            titleText(Modifier)
            HideSwitch(state.hideUnreadable, onHide, tv)
        } else Row(verticalAlignment = Alignment.CenterVertically,
                   horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            titleText(Modifier.weight(1f))
            HideSwitch(state.hideUnreadable, onHide, tv)
        }

        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (portrait) {
                Breadcrumb(title, folder.path, tv, open, Modifier.fillMaxWidth())
                if (playable) PlayFolderButton(tv, Modifier.fillMaxWidth()) { onPlayFolder(folder) }
            } else Row(verticalAlignment = Alignment.CenterVertically,
                       horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Breadcrumb(title, folder.path, tv, open, Modifier.weight(1f))
                if (playable) PlayFolderButton(tv) { onPlayFolder(folder) }
            }
            Box(Modifier.fillMaxWidth().height(3.dp).background(LaserColors.Track))
        }

        val entries = folder.entries
        when {
            entries != null ->
                EntryList(folder, entries, state.hideUnreadable, parent, cameFrom, form, open, onPlayFile)
            folder.failed -> FolderMessage(stringResource(R.string.data_failed), tv) {
                PlayButton(stringResource(R.string.data_retry), primary = false,
                           metrics = if (tv) TvMetrics else PhoneMetrics,
                           onClick = { onOpen(folder.path) }, icon = R.drawable.ic_refresh,
                           modifier = Modifier.width(280.dp))
            }
            else -> FolderMessage(stringResource(R.string.data_loading), tv) { DiscSpinner(56.dp) }
        }
    }
}

/** The parent of folder [path] ("/a/b" -> "/a", "/a" -> "/"); null for the
 * root. */
private fun parentOf(path: String): String? {
    if (path == "/" || path.isEmpty()) return null
    return path.substringBeforeLast('/').ifEmpty { "/" }
}

/** A line under the path: the folder being read, or why it is not shown. */
@Composable
private fun FolderMessage(text: String, tv: Boolean, extra: @Composable ColumnScope.() -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(vertical = 24.dp),
           horizontalAlignment = Alignment.CenterHorizontally,
           verticalArrangement = Arrangement.spacedBy(16.dp)) {
        extra()
        Text(text, color = LaserColors.Muted, fontFamily = BodyFamily, fontSize = if (tv) 20.sp else 16.sp)
    }
}

/**
 * The folder's entries, in a card: the parent first, then laser.c's order -
 * folders, then files, by name. Files LMP cannot play are greyed out, and
 * neither take the focus nor play; hidden, with [hide].
 */
@Composable
private fun ColumnScope.EntryList(
    folder: DataFolder,
    entries: List<DataEntry>,
    hide: Boolean,
    parent: String?,
    cameFrom: String?,
    form: FormFactor,
    onOpen: (String) -> Unit,
    onPlay: (DataEntry) -> Unit,
) {
    val tv = form == FormFactor.TV
    val shown = if (hide) entries.filter { it.folder || it.media.playable } else entries
    if (shown.isEmpty() && parent == null) {
        FolderMessage(stringResource(if (entries.isEmpty()) R.string.data_empty
                                     else R.string.data_nothing_playable), tv)
        return
    }
    /* The rows: the parent's (null), then the entries. */
    val rows: List<DataEntry?> = (if (parent != null) listOf(null) else emptyList<DataEntry?>()) + shown
    val list = rememberLazyListState()
    val focus = remember { FocusRequester() }
    /* The folder just left, else the first row. */
    val target = rows.indexOfFirst { it != null && it.path == cameFrom }.takeIf { it >= 0 } ?: 0
    val keys = keyNavigation()
    LaunchedEffect(folder.path, hide) {
        list.scrollToItem(target)
        if (tv || keys) {
            withFrameNanos {}
            runCatching { focus.requestFocus() }
        }
    }

    val rowHeight = if (tv) 60.dp else 52.dp
    val textSize = if (tv) 20.sp else 16.sp
    val shape = RoundedCornerShape(12.dp)
    val context = LocalContext.current
    Box(Modifier
        .weight(1f, fill = false)
        .fillMaxWidth()
        .clip(shape)
        .background(LaserColors.Card)
        .border(1.dp, LaserColors.Track, shape)) {
        LazyColumn(state = list) {
            itemsIndexed(rows, key = { _, entry -> entry?.path ?: "..." }) { i, entry ->
                val modifier = if (i == target) Modifier.focusRequester(focus) else Modifier
                when {
                    entry == null ->
                        EntryRow(R.drawable.ic_folder_up, stringResource(R.string.data_parent), null,
                                 chevron = false, style = RowStyle.PARENT, rowHeight, textSize, modifier) {
                            parent?.let(onOpen)
                        }
                    entry.folder ->
                        EntryRow(R.drawable.ic_folder, entry.name, null, chevron = true,
                                 style = RowStyle.NORMAL, rowHeight, textSize, modifier) { onOpen(entry.path) }
                    entry.media.playable ->
                        EntryRow(iconOf(entry.media), entry.name,
                                 Formatter.formatShortFileSize(context, entry.size), chevron = false,
                                 style = RowStyle.NORMAL, rowHeight, textSize, modifier) { onPlay(entry) }
                    else ->
                        EntryRow(R.drawable.ic_file, entry.name, stringResource(R.string.data_unreadable),
                                 chevron = false, style = RowStyle.UNREADABLE, rowHeight, textSize, modifier,
                                 onClick = null)
                }
                if (i < rows.lastIndex)
                    Box(Modifier.fillMaxWidth().height(1.dp).background(LaserColors.Track))
            }
        }
    }
}

@DrawableRes
private fun iconOf(media: MediaType): Int = when (media) {
    MediaType.VIDEO -> R.drawable.ic_film
    MediaType.AUDIO -> R.drawable.ic_music
    MediaType.DISC_IMAGE -> R.drawable.ic_disc_image
    MediaType.NONE -> R.drawable.ic_file
}

private enum class RowStyle { NORMAL, PARENT, UNREADABLE }

/**
 * One row of the list: its icon, its name, and at the right a file's size,
 * "Non lisible", or a folder's chevron. Filled with the text's colour while
 * it has the focus. Without [onClick], it can be neither tapped nor focused.
 */
@Composable
private fun EntryRow(
    @DrawableRes icon: Int,
    name: String,
    detail: String?,
    chevron: Boolean,
    style: RowStyle,
    height: Dp,
    textSize: TextUnit,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)?,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Row(
        modifier
            .fillMaxWidth()
            .height(height)
            .background(if (focused) LaserColors.Text else Color.Transparent)
            .then(if (onClick != null)
                      Modifier.clickable(interactionSource = interaction, indication = null,
                                         role = Role.Button, onClick = onClick)
                  else Modifier)
            .padding(horizontal = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        FocusColors(focused) {
            val faded = LaserColors.Muted.copy(alpha = 0.6f)
            val text = when (style) {
                RowStyle.NORMAL -> LaserColors.Text
                RowStyle.PARENT -> if (focused) LaserColors.Text else LaserColors.Muted
                RowStyle.UNREADABLE -> faded
            }
            val iconTint = when {
                focused -> LaserColors.Text
                style == RowStyle.UNREADABLE -> faded
                else -> LaserColors.Muted
            }
            Icon(painterResource(icon), contentDescription = null, tint = iconTint,
                 modifier = Modifier.size(22.dp))
            Text(name, color = text, fontFamily = BodyFamily, fontSize = textSize,
                 fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Normal,
                 maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (detail != null)
                Text(detail, color = if (style == RowStyle.UNREADABLE) faded else LaserColors.Muted,
                     fontFamily = BodyFamily, fontSize = textSize * 0.85f, maxLines = 1,
                     style = LaserType.Body.copy(fontFeatureSettings = "tnum"))
            if (chevron)
                Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null,
                     tint = LaserColors.Text, modifier = Modifier.size(20.dp))
        }
    }
}

/**
 * The folder's path, from the disc's label: "VACANCES_2024 › Vidéos ›
 * Été 2024", the folder shown last, in the text's colour. Each folder above
 * it opens it. Scrolled to its end when longer than the room.
 */
@Composable
private fun Breadcrumb(title: String, path: String, tv: Boolean, onOpen: (String) -> Unit,
                       modifier: Modifier = Modifier) {
    val parts = path.split('/').filter { it.isNotEmpty() }
    val crumbs = listOf(title to "/") + parts.mapIndexed { i, part ->
        Uri.decode(part) to "/" + parts.take(i + 1).joinToString("/")
    }
    val size = if (tv) 18.sp else 14.sp
    Row(modifier.horizontalScroll(rememberScrollState(), reverseScrolling = true),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (tv) 10.dp else 6.dp)) {
        crumbs.forEachIndexed { i, (name, target) ->
            if (i > 0)
                Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null,
                     tint = LaserColors.Muted, modifier = Modifier.size(16.dp))
            val last = i == crumbs.lastIndex
            if (last)
                Text(name, color = LaserColors.Text, fontFamily = BodyFamily, fontSize = size, maxLines = 1)
            else {
                val interaction = remember { MutableInteractionSource() }
                val focused by interaction.collectIsFocusedAsState()
                Text(name, color = if (focused) LaserColors.Background else LaserColors.Muted,
                     fontFamily = BodyFamily, fontSize = size, maxLines = 1,
                     modifier = Modifier
                         .clip(RoundedCornerShape(6.dp))
                         .background(if (focused) LaserColors.Text else Color.Transparent)
                         .clickable(interactionSource = interaction, indication = null,
                                    role = Role.Button) { onOpen(target) }
                         .padding(horizontal = 4.dp, vertical = 2.dp))
            }
        }
    }
}

/** "Lire tout le dossier": the folder's audio files, one after the other. */
@Composable
private fun PlayFolderButton(tv: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier
            .height(if (tv) 52.dp else 48.dp)
            .clip(shape)
            .background(if (focused) LaserColors.Text else LaserColors.Surface)
            .border(1.dp, if (focused) Color.Transparent else LaserColors.Border, shape)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button,
                       onClick = onClick)
            .padding(start = 18.dp, end = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FocusColors(focused) {
            Icon(painterResource(R.drawable.ic_play), contentDescription = null,
                 tint = LaserColors.Text, modifier = Modifier.size(22.dp))
            Text(stringResource(R.string.data_play_folder), color = LaserColors.Text,
                 fontFamily = BodyFamily, fontSize = if (tv) 19.sp else 16.sp, maxLines = 1)
        }
    }
}

/** "Cacher les fichiers non compatibles", a switch. */
@Composable
private fun HideSwitch(checked: Boolean, onChange: (Boolean) -> Unit, tv: Boolean) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val label = stringResource(R.string.data_hide_unreadable)
    Row(
        Modifier
            .height(48.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(if (focused) LaserColors.Text else Color.Transparent)
            .toggleable(value = checked, interactionSource = interaction, indication = null,
                        role = Role.Switch, onValueChange = onChange)
            .semantics { contentDescription = label }
            .padding(start = 18.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        FocusColors(focused) {
            Text(label, color = LaserColors.Text, fontFamily = BodyFamily,
                 fontSize = if (tv) 18.sp else 15.sp, maxLines = 1)
            val track = RoundedCornerShape(14.dp)
            Box(Modifier
                .size(48.dp, 28.dp)
                .clip(track)
                .background(if (checked) LaserColors.Accent else LaserColors.Track)
                .border(1.dp, if (checked) LaserColors.Accent else LaserColors.CaseEdge, track)
                .padding(3.dp)) {
                Box(Modifier
                    .align(if (checked) Alignment.CenterEnd else Alignment.CenterStart)
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(if (checked) LaserColors.Text else LaserColors.Muted))
            }
        }
    }
}
