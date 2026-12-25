package io.github.manadthan.lmpplus.storage

import android.content.Context
import android.net.Uri
import io.github.manadthan.lmpplus.video.Anime4kMemory
import io.github.manadthan.lmpplus.video.VideoFilterPreset

/**
 * Stockage léger et synchrone des préférences utilisateur :
 *  - Dossier SAF racine contenant les FLAC (FR / JP Broadcast TV) et un éventuel catalogue JSON
 *  - Dossier SAF des jaquettes locales (FEAT-002)
 *  - Piste audio préférée ("fr_vf", "jp_broadcast_tv", "dvd_original")
 *  - Ajustements manuels d'offset calibrés par (discKey, episode, trackId)
 *  - Preset vidéo actif et activation du shader OpenGL ES 3.0
 */
class UserPrefsStore(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var flacTreeUri: Uri?
        get() = prefs.getString(KEY_FLAC_TREE_URI, null)?.let(Uri::parse)
        set(value) {
            prefs.edit().putString(KEY_FLAC_TREE_URI, value?.toString()).apply()
        }

    /** FEAT-002 : dossier SAF des jaquettes locales (images nommées d'après l'étiquette ou l'identifiant du DVD). */
    var coverTreeUri: Uri?
        get() = prefs.getString(KEY_COVER_TREE_URI, null)?.let(Uri::parse)
        set(value) {
            prefs.edit().putString(KEY_COVER_TREE_URI, value?.toString()).apply()
        }

    var preferredTrackId: String
        get() = prefs.getString(KEY_PREFERRED_TRACK, "fr_vf") ?: "fr_vf"
        set(value) {
            prefs.edit().putString(KEY_PREFERRED_TRACK, value).apply()
        }

    var videoPreset: VideoFilterPreset
        get() {
            val raw = prefs.getString(KEY_VIDEO_PRESET, null)
            return VideoFilterPreset.fromStorageName(raw)
                ?: VideoFilterPreset.defaultFor(isDbz = true)
        }
        set(value) {
            // FEAT-025 (§8 Q2) : un changement de profil par l'utilisateur efface la chaîne Anime4K mémorisée
            if (value != videoPreset) Anime4kMemory.clear(appContext)
            prefs.edit().putString(KEY_VIDEO_PRESET, value.name).apply()
        }

    var useGlShader: Boolean
        get() = prefs.getBoolean(KEY_USE_GL_SHADER, true)
        set(value) {
            prefs.edit().putBoolean(KEY_USE_GL_SHADER, value).apply()
        }

    /**
     * Filtre de la position vidéo avant la synchro FLAC (VideoClockFilter, gigue des lecteurs USB) : activé par
     * défaut ; désactivable dans Options › Avancé pour comparer. Pris en compte à la lecture suivante.
     */
    var videoClockFilter: Boolean
        get() = prefs.getBoolean(KEY_VIDEO_CLOCK_FILTER, true)
        set(value) {
            prefs.edit().putBoolean(KEY_VIDEO_CLOCK_FILTER, value).apply()
        }

    var limitDriveSpeed2x: Boolean
        get() = prefs.getBoolean(KEY_LIMIT_SPEED_2X, true)
        set(value) {
            prefs.edit().putBoolean(KEY_LIMIT_SPEED_2X, value).apply()
        }

    /** FEAT-015 : copier automatiquement les DVD-Vidéo dans le cloud pendant la lecture (désactivé par défaut). */
    var autoBackgroundCopy: Boolean
        get() = prefs.getBoolean(KEY_AUTO_BG_COPY, false)
        set(value) {
            prefs.edit().putBoolean(KEY_AUTO_BG_COPY, value).apply()
        }

    /** ISO cloud lancé depuis le début : jouer les annonces d'avant-menu du disque (first play) ; activé par défaut. */
    var discIntros: Boolean
        get() = prefs.getBoolean(KEY_DISC_INTROS, true)
        set(value) {
            prefs.edit().putBoolean(KEY_DISC_INTROS, value).apply()
        }

    /** FEAT-015 : destination préférée pour la copie en fond ("S3" ou "DRIVE" ; null = défaut). */
    var backgroundCopyDestination: String?
        get() = prefs.getString(KEY_BG_COPY_DEST, null)
        set(value) {
            prefs.edit().putString(KEY_BG_COPY_DEST, value).apply()
        }

    /** Sous-dossier optionnel dans la source cloud (Drive ou S3) où enregistrer les DVD copiés (ex. "iso"). */
    var copySubfolder: String
        get() = prefs.getString(KEY_COPY_SUBFOLDER, "") ?: ""
        set(value) {
            val clean = value.trim().trim('/')
            prefs.edit().putString(KEY_COPY_SUBFOLDER, clean).apply()
        }

    /** Dossier Google Drive des CD audio copiés (lien, identifiant ou chemin depuis « Mon Drive ») ; vide : celui de la bibliothèque. */
    var cdFolder: String
        get() = prefs.getString(KEY_CD_FOLDER, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_CD_FOLDER, value.trim().trim('/')).apply()
        }

    fun getUserOffsetMs(discKey: String, episode: Int, trackId: String): Long =
        prefs.getLong(offsetKey(discKey, episode, trackId), 0L)

    fun saveUserOffsetMs(discKey: String, episode: Int, trackId: String, offsetMs: Long) {
        prefs.edit().putLong(offsetKey(discKey, episode, trackId), offsetMs).apply()
    }

    private fun offsetKey(discKey: String, episode: Int, trackId: String): String =
        "offset_${discKey}_${episode}_${trackId}"

    companion object {
        private const val PREFS_NAME = "dbz_dvd_prefs"
        private const val KEY_FLAC_TREE_URI = "flac_tree_uri"
        private const val KEY_COVER_TREE_URI = "cover_tree_uri"
        private const val KEY_PREFERRED_TRACK = "preferred_track_id"
        private const val KEY_VIDEO_PRESET = "video_preset"
        private const val KEY_USE_GL_SHADER = "use_gl_shader"
        private const val KEY_LIMIT_SPEED_2X = "limit_drive_speed_2x"
        private const val KEY_VIDEO_CLOCK_FILTER = "video_clock_filter"
        private const val KEY_AUTO_BG_COPY = "auto_bg_copy"
        private const val KEY_DISC_INTROS = "disc_intros"
        private const val KEY_BG_COPY_DEST = "bg_copy_dest"
        private const val KEY_CD_FOLDER = "cd_folder"
        private const val KEY_COPY_SUBFOLDER = "copy_subfolder"
    }
}
