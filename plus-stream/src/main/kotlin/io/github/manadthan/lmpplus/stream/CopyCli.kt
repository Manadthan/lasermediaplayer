package io.github.manadthan.lmpplus.stream

import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import kotlin.system.exitProcess

private const val COPY_USAGE = """usage : plus-stream copy <IMAGE-BRUTE> --keys DOSSIER --out ISO [--index FICHIER.json]
  FEAT-007a — banc du moteur de copie : l'image brute (chiffrée) joue le lecteur, secteur par secteur ; DOSSIER est
  le dossier de clés libdvdcss du disque (DVDCSS_CACHE/<disque>/, un fichier par ensemble de VOB). Écrit l'ISO
  déchiffré et, avec --index, son index FEAT-004. Rapport (secteurs, déchiffrés, illisibles, SHA-256, débit, mémoire)
  sur la sortie d'erreur ; aucune clé n'est affichée.
  Codes de sortie : 0 ok, 1 usage, 2 pas un DVD-Video, 3 erreur de lecture, 4 clé CSS introuvable."""

fun copyMain(args: List<String>) {
    var input: String? = null
    var keysDir: File? = null
    var out: File? = null
    var indexOut: File? = null
    val it = args.iterator()
    fun value(opt: String): String = if (it.hasNext()) it.next() else copyUsage("$opt sans valeur")
    while (it.hasNext()) {
        when (val a = it.next()) {
            "--keys" -> keysDir = File(value(a))
            "--out" -> out = File(value(a))
            "--index" -> indexOut = File(value(a))
            "-h", "--help" -> { println(COPY_USAGE); return }
            else -> if (a.startsWith("--") || input != null) copyUsage("argument inattendu : $a") else input = a
        }
    }
    val raw = File(input ?: copyUsage("image brute manquante")).takeIf { it.isFile } ?: copyUsage("fichier introuvable : $input")
    val keys = TitleKeys.fromDvdcssDir(keysDir?.takeIf { it.isDirectory } ?: copyUsage("--keys : dossier introuvable"))
    val dest = out ?: copyUsage("--out manquant")
    val rt = Runtime.getRuntime()
    var peak = 0L
    val t0 = System.nanoTime()
    val report = try {
        FileByteSource(raw).use { src ->
            BufferedOutputStream(dest.outputStream(), 1 shl 20).use { os ->
                DiscCopier().copy(src, keys, os, progress = { _, _, _ -> peak = maxOf(peak, rt.totalMemory() - rt.freeMemory()) })
            }
        }
    } catch (e: NotDvdVideoException) {
        System.err.println("pas un DVD-Video : ${e.message}"); exitProcess(2)
    } catch (e: MissingTitleKeyException) {
        System.err.println(e.message); exitProcess(4)
    } catch (e: IOException) {
        System.err.println("erreur de lecture : ${e.message}"); exitProcess(3)
    }
    val s = (System.nanoTime() - t0) / 1e9
    indexOut?.writeText(report.index.toJson() + "\n")
    val mb = report.sectors * SECTOR / 1e6
    System.err.println(
        "copie : secteurs=${report.sectors} dechiffres=${report.decryptedSectors} illisibles=${report.unreadable.sumOf { it.count }}" +
            " cles=${keys.size} discId=${report.index.discId} region=0x%02x".format(report.regionMask) +
            " sha256=${report.sha256} duree_s=%.1f debit_mo_s=%.1f memoire_max_mo=%d".format(s, mb / s, peak / 1_000_000)
    )
}

private fun copyUsage(msg: String): Nothing {
    System.err.println("$msg\n$COPY_USAGE")
    exitProcess(1)
}
