package io.github.manadthan.lmpplus.session

import android.content.Context
import android.media.AudioManager
import android.media.audiofx.DynamicsProcessing
import android.os.Build

/**
 * Sortie audio de libVLC pour une session Plus.
 *
 * Quand une piste FLAC externe joue, le son du DVD est coupé par le volume de libVLC (`setVolume(0)`,
 * le flux audio restant actif pour l'horloge). Sur Android ≥ 9, libVLC 4 choisit par défaut **AAudio**,
 * dont le volume passe par l'effet `DynamicsProcessing` attaché à la session audio du flux : s'il ne
 * s'attache pas (« failed to attach DynamicsProcessing » dans le journal de libVLC), le volume est
 * **ignoré sans erreur** et la VO japonaise se superpose à la VF (constat Galaxy Tab S3, Android 9).
 * La sortie **AudioTrack** applique le volume par `AudioTrack.setVolume`, fiable partout.
 */
object AudioOutputChoice {
    const val AUDIOTRACK = "audiotrack"

    /**
     * Module à imposer, ou null pour garder le choix de libVLC (AAudio).
     * Android 9-10 (API 28-29) : AudioTrack d'office (AAudio + effets peu fiables, Tab S3) ;
     * au-delà : AudioTrack seulement si l'effet de volume d'AAudio n'est pas utilisable.
     */
    fun choose(sdkInt: Int, volumeEffectUsable: Boolean): String? = when {
        sdkInt < 28 -> null // libVLC prend déjà AudioTrack ou OpenSL ES
        sdkInt < 30 -> AUDIOTRACK
        !volumeEffectUsable -> AUDIOTRACK
        else -> null
    }

    /** Essaie d'attacher un `DynamicsProcessing` à une session audio neuve, comme le fait libVLC avec AAudio. */
    fun volumeEffectUsable(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 28) return false
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val session = am.generateAudioSessionId()
            if (session <= 0) return false
            val dp = DynamicsProcessing(0, session, null)
            dp.release()
            true
        } catch (e: Throwable) {
            false
        }
    }

    fun choose(context: Context): String? {
        val sdk = Build.VERSION.SDK_INT
        if (sdk < 28) return null
        return choose(sdk, if (sdk < 30) true else volumeEffectUsable(context))
    }
}
