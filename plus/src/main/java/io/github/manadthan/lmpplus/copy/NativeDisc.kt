package io.github.manadthan.lmpplus.copy

import io.github.manadthan.lmpplus.stream.DriveDisc
import io.github.manadthan.lmpplus.stream.DriveReadException
import io.github.manadthan.lmpplus.stream.SectorDevice

/**
 * FEAT-007b — pont vers la bibliothèque native `plusdisc` (`plus/src/main/cpp/plusdisc.c`) : secteurs du lecteur USB
 * lus par liblaser, clés de titre et déchiffrement par le libdvdcss du fork (session CSS sur le jeton du lecteur), tous
 * deux trouvés dans le `libvlc.so` de l'AAR. Un objet = un disque ouvert ; à fermer ([close]).
 */
internal class NativeDisc private constructor(private var handle: Long) : SectorDevice {
    /** Taille du disque en secteurs de 2 048 octets. */
    override fun capacity(): Long = nativeCapacity(handle).also { if (it < 0) throw DriveReadException(it.toInt()) }

    /** Le disque est-il chiffré CSS ? */
    fun scrambled(): Boolean = nativeScrambled(handle)

    /**
     * [count] secteurs à [lba] dans [out] ; [keyAt] ≥ 0 : clé de l'ensemble de VOB commençant à ce secteur, demandée
     * avant ; [decrypt] : déchiffrés par libdvdcss. Renvoie le nombre de secteurs lus (lecture courte possible) ou un
     * statut négatif (liblaser `laser_status_t`, ou -1).
     */
    override fun read(lba: Int, count: Int, out: ByteArray, keyAt: Int, decrypt: Boolean): Int =
        nativeRead(handle, lba, count, out, keyAt, decrypt)

    @Synchronized override fun close() {
        if (handle != 0L) { nativeClose(handle); handle = 0L }
    }

    companion object {
        private val loaded: Boolean by lazy { runCatching { System.loadLibrary("plusdisc") }.isSuccess }

        /** Ouvre le disque du lecteur au jeton liblaser [token] (le descripteur USB que l'appli a réclamé), ou null. */
        fun open(token: Int): NativeDisc? {
            if (!loaded) return null
            val h = nativeOpen(token)
            return if (h == 0L) null else NativeDisc(h)
        }

        @JvmStatic private external fun nativeOpen(token: Int): Long
        @JvmStatic private external fun nativeCapacity(h: Long): Long
        @JvmStatic private external fun nativeScrambled(h: Long): Boolean
        @JvmStatic private external fun nativeRead(h: Long, lba: Int, count: Int, out: ByteArray, keyAt: Int, decrypt: Boolean): Int
        @JvmStatic private external fun nativeClose(h: Long)
    }
}

/** Le disque du lecteur au jeton liblaser [token] comme source de copie, ou null (bibliothèque native ou lecteur absent). */
fun openDriveDisc(token: Int): DriveDisc? = NativeDisc.open(token)?.let { d ->
    runCatching { DriveDisc(d) }.onFailure { d.close() }.getOrNull()
}
