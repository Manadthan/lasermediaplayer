package io.github.pierrebog.lasermediaplayer.ext

import android.content.Context
import android.net.Uri
import io.github.manadthan.lmpplus.stream.CloudOpener
import io.github.manadthan.lmpplus.stream.CloudPlayback
import io.github.manadthan.lmpplus.stream.S3Client
import io.github.pierrebog.lasermediaplayer.disc.DiscInfo
import io.github.pierrebog.lasermediaplayer.disc.DiscKind
import io.github.pierrebog.lasermediaplayer.disc.DiscRow
import io.github.pierrebog.lasermediaplayer.disc.PlayMode
import io.github.pierrebog.lasermediaplayer.resume.TrackChoice
import io.github.pierrebog.lasermediaplayer.ui.home.PlaybackRequest
import java.io.File

/**
 * FEAT-006a1 — un ISO du cloud ouvert par le moteur (`plus-stream`, [CloudOpener]) lu comme une image ISO locale
 * (FEAT-001) : menus du DVD (dvdnav), sans lecteur USB. Le lecteur lit l'URL du serveur local telle quelle
 * (`DiscImage.streamMrl`) avec les options du moteur ; l'étiquette et le `discId` de l'index font reconnaître le disque
 * (catalogue DBZ, VF FLAC) comme le disque physique (FEAT-006a Q5). Le serveur est fermé avec le lecteur ([Extension]).
 */
object CloudImage {
    private val playbacks = HashMap<String, CloudPlayback>()

    /** L'ouvreur de l'appli : index et blocs dans son stockage privé, clés libdvdcss dans `DVDCSS_CACHE`. */
    fun opener(context: Context, client: S3Client): CloudOpener =
        CloudOpener(client, File(context.filesDir, "cloud"), dvdcssRoot = File(context.cacheDir, "dvdcss"))

    /** La lecture de [playback] ; [playback] est fermé avec le lecteur qui l'ouvre. */
    fun request(playback: CloudPlayback): PlaybackRequest {
        synchronized(playbacks) { playbacks[playback.url] = playback }
        val row = DiscRow("dvd://", DiscKind.DVD_VIDEO, PlayMode.MENUS)
        val disc = DiscInfo(
            deviceName = "",
            title = playback.label,
            rows = listOf(row),
            audioTracks = emptyList(),
            subtitleTracks = emptyList(),
            discId = playback.discId,
        )
        return PlaybackRequest(disc, row, playback.options, resume = null,
                               tracks = TrackChoice(audioId = null, subtitleId = null), image = Uri.parse(playback.url))
    }

    /** Ferme le serveur quand le lecteur se ferme (FEAT-006a1 S5). */
    object Extension : PlaybackExtension {
        override fun open(request: PlaybackRequest, player: PlayerAccess): PlaybackSession? {
            val url = request.image?.toString() ?: return null
            val playback = synchronized(playbacks) { playbacks.remove(url) } ?: return null
            return object : PlaybackSession {
                override fun close() = playback.close()
            }
        }
    }
}
