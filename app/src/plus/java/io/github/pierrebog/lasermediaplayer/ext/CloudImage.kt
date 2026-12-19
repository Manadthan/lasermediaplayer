package io.github.pierrebog.lasermediaplayer.ext

import android.content.Context
import android.net.Uri
import io.github.manadthan.lmpplus.storage.UserPrefsStore
import io.github.manadthan.lmpplus.stream.CloudOpener
import io.github.manadthan.lmpplus.stream.CloudPlayback
import io.github.manadthan.lmpplus.stream.LaunchPreload
import io.github.manadthan.lmpplus.stream.LinkWatch
import io.github.manadthan.lmpplus.stream.RemoteStore
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import io.github.pierrebog.lasermediaplayer.LaserApp
import io.github.pierrebog.lasermediaplayer.resume.ResumePoint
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
    /** Contexte de l'appli, gardé à l'ouverture de l'ISO ([opener]) : le réglage des annonces est lu au lancement. */
    @Volatile private var appContext: Context? = null

    /** L'ouvreur de l'appli : index et blocs dans son stockage privé, clés libdvdcss dans `DVDCSS_CACHE`. */
    fun opener(context: Context, client: RemoteStore): CloudOpener {
        appContext = context.applicationContext
        return CloudOpener(
            client,
            File(context.filesDir, "cloud"),
            cacheMaxBytes = CloudMediaHost.isoCacheMaxMb(context) * 1024L * 1024L,
            dvdcssRoot = File(context.cacheDir, "dvdcss"),
        )
    }

    private val row = DiscRow("dvd://", DiscKind.DVD_VIDEO, PlayMode.MENUS)

    /** Le disque de [playback], reconnu comme le disque physique (même `discId` : même reprise, FEAT-006a2 S5). */
    fun disc(playback: CloudPlayback) = DiscInfo(
        deviceName = "",
        title = playback.label,
        rows = listOf(row),
        audioTracks = emptyList(),
        subtitleTracks = emptyList(),
        discId = playback.discId,
    )

    /** Le point de reprise de [playback] (menus du DVD, comme un disque lu avec ses menus) ; null s'il n'y en a pas. */
    fun resumePoint(context: Context, playback: CloudPlayback): ResumePoint? =
        (context.applicationContext as LaserApp).resume.resumePoint(disc(playback))?.takeIf { it.mode == PlayMode.MENUS && it.title >= 0 }

    /** La lecture de [playback] ([resume] : reprise choisie, S5) ; [playback] est fermé avec le lecteur qui l'ouvre. */
    fun request(playback: CloudPlayback, resume: ResumePoint? = null): PlaybackRequest {
        synchronized(playbacks) { playbacks[playback.url] = playback }
        return PlaybackRequest(disc(playback), row, playback.options, resume = resume,
                               tracks = TrackChoice(audioId = null, subtitleId = null), image = Uri.parse(playback.url))
    }

    /**
     * Annonces d'avant-menu : le démuxeur dvdnav de libVLC saute par défaut (`dvdnav-menu`) le programme « first
     * play » du disque (avertissements, bandes-annonces) pour ouvrir le menu principal. Lancé depuis le début, l'ISO
     * cloud le joue comme un lecteur de salon (et VLC iOS) ; repris ou ouvert sur un épisode, on garde le saut direct
     * (sinon les annonces s'afficheraient un instant avant le titre repris). Réglage Options › Avancé ›
     * Bibliothèque et cloud › « Annonces avant le menu » ([intros], activé par défaut).
     */
    internal fun firstPlayOptions(resume: ResumePoint?, intros: Boolean): List<String> =
        if (intros && resume == null) listOf(NO_DVDNAV_MENU) else emptyList()

    internal const val NO_DVDNAV_MENU = ":no-dvdnav-menu"

    /**
     * Préchargement au lancement (Tab S3, 2026-12-19) : au 1er titre lu (pas un menu), 1,5 s après son début (reprise
     * appliquée, épisode reconnu), la lecture est mise en pause jusqu'à ~10 s d'ISO en cache et le FLAC de l'épisode
     * téléchargé — au plus 10 s ([LaunchPreload]) —, avec « Préchargement… » à l'écran. Une seule fois par lecture.
     */
    private class LaunchPreloader(private val playback: CloudPlayback, private val player: PlayerAccess, private val main: Handler) {
        val showing = mutableStateOf(false)
        private val plan = LaunchPreload()
        private var state = 0            // 0 : à faire, 1 : programmé, 2 : en cours, 3 : fait
        private var startedAt = 0L
        private val tick = object : Runnable {
            override fun run() {
                if (state != 2) return
                val elapsed = android.os.SystemClock.elapsedRealtime() - startedAt
                val ahead = try { playback.fillAhead(plan.targetBlocks) } catch (e: Exception) { 0 }
                val flac = CloudMediaHost.flacDownloads.get() > 0
                val end = plan.end(elapsed, ahead, flac)
                if (end == null) { main.postDelayed(this, 250); return }
                state = 3
                showing.value = false
                player.setPaused(false)
                appContext?.let { io.github.manadthan.lmpplus.storage.SessionLog.i(it, plan.line(end, elapsed, ahead, flac)) }
            }
        }
        private val begin = Runnable {
            if (state != 1) return@Runnable
            state = 2
            startedAt = android.os.SystemClock.elapsedRealtime()
            player.setPaused(true)
            showing.value = true
            tick.run()
        }

        fun titleStarted() { if (state == 0) { state = 1; main.postDelayed(begin, 1_500) } }

        fun cancel() {
            main.removeCallbacks(begin); main.removeCallbacks(tick)
            if (state == 2) showing.value = false
            state = 3
        }
    }

    /**
     * Ferme le serveur quand le lecteur se ferme (FEAT-006a1 S5). FEAT-006a2 S7 : réseau perdu → « Connexion perdue,
     * nouvel essai… » par-dessus le lecteur ; pas revenu en 30 s → le lecteur se ferme, la grille affiche le message.
     */
    object Extension : PlaybackExtension {
        override fun open(request: PlaybackRequest, player: PlayerAccess): PlaybackSession? {
            val url = request.image?.toString() ?: return null
            val playback = synchronized(playbacks) { playbacks.remove(url) } ?: return null
            val main = Handler(Looper.getMainLooper())
            val link = mutableStateOf(playback.link.state)
            val listener: (LinkWatch.State) -> Unit = { s ->
                main.post {
                    link.value = s
                    if (s == LinkWatch.State.LOST) player.exit()
                }
            }
            playback.link.listen(listener)
            val preload = LaunchPreloader(playback, player, main)
            return object : PlaybackSession {
                override val mediaOptions: List<String> = firstPlayOptions(request.resume, appContext?.let { UserPrefsStore(it).discIntros } ?: true)
                override val screen: (@Composable () -> Unit) = {
                    if (link.value == LinkWatch.State.RETRYING) RetryBanner() else if (preload.showing.value) PreloadBanner()
                }
                override fun onTitle(title: Int, inMenu: Boolean) { if (!inMenu) preload.titleStarted() }
                override fun close() {
                    preload.cancel()
                    playback.link.unlisten(listener)
                    val lost = playback.link.state == LinkWatch.State.LOST
                    playback.close()
                    CloudLibraryHost.playbackEnded(lost)
                }
            }
        }
    }
}
