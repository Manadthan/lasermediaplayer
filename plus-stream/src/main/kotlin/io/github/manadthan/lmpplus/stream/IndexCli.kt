package io.github.manadthan.lmpplus.stream

import java.io.File
import java.io.IOException
import kotlin.system.exitProcess

private const val USAGE = """usage : plus-stream <ISO|URL> [--out FICHIER.json] [--dvdcss-cache DOSSIER]
                  [--header 'Nom: valeur']... [--source-version V]
  Indexe un ISO de DVD-Video local ou servi en HTTP(S) par plages (FEAT-004) et écrit l'index JSON
  (sortie standard par défaut). --dvdcss-cache : préremplit le cache de clés libdvdcss (DVDCSS_CACHE) si l'ISO
  est déchiffré. Statistiques (requêtes, octets, durée) sur la sortie d'erreur.
  Codes de sortie : 0 ok, 1 usage, 2 pas un DVD-Video, 3 erreur de lecture.
       plus-stream serve … : serveur local à cache (FEAT-005), voir plus-stream serve --help.
       plus-stream cloud … : source compatible S3 comme l'appli (FEAT-006a1), voir plus-stream cloud --help.
       plus-stream copy … : copie déchiffrée d'un disque (FEAT-007a), voir plus-stream copy --help."""

fun main(args: Array<String>) {
    if (args.firstOrNull() == "serve") return serveMain(args.drop(1))     // FEAT-005
    if (args.firstOrNull() == "cloud") return cloudMain(args.drop(1))     // FEAT-006a1
    if (args.firstOrNull() == "copy") return copyMain(args.drop(1))       // FEAT-007a
    var input: String? = null
    var out: File? = null
    var cache: File? = null
    var version: String? = null
    val headers = linkedMapOf<String, String>()
    val it = args.iterator()
    fun value(opt: String): String = if (it.hasNext()) it.next() else usage("$opt sans valeur")
    while (it.hasNext()) {
        when (val a = it.next()) {
            "--out" -> out = File(value(a))
            "--dvdcss-cache" -> cache = File(value(a))
            "--source-version" -> version = value(a)
            "--header" -> value(a).split(":", limit = 2).let {
                if (it.size != 2) usage("en-tête invalide")
                headers[it[0].trim()] = it[1].trim()
            }
            "-h", "--help" -> { println(USAGE); return }
            else -> if (a.startsWith("--") || input != null) usage("argument inattendu : $a") else input = a
        }
    }
    val src = input ?: usage("ISO ou URL manquant")
    val raw: ByteSource = if (src.startsWith("http://") || src.startsWith("https://")) HttpByteSource(src, headers)
    else File(src).takeIf { it.isFile }?.let { FileByteSource(it) } ?: usage("fichier introuvable : $src")
    val counting = CountingByteSource(raw)
    val t0 = System.nanoTime()
    val index = try {
        counting.use { DvdIndexer.index(it, version) }
    } catch (e: NotDvdVideoException) {
        System.err.println("pas un DVD-Video : ${e.message}"); exitProcess(2)
    } catch (e: IOException) {
        System.err.println("erreur de lecture : ${e.message}"); exitProcess(3)
    }
    val ms = (System.nanoTime() - t0) / 1_000_000
    val json = index.toJson()
    out?.writeText(json + "\n") ?: println(json)
    val keys = cache?.let { DvdcssCache.write(index, it) }.orEmpty()
    System.err.println(
        "index : discId=${index.discId} titres=${index.titles.size} css=${index.css.joinToString(",") { it.status.name.lowercase() }}" +
            " requetes=${counting.requests} octets=${counting.bytes} duree_ms=$ms" +
            (cache?.let { " cles_dvdcss=${keys.size}" } ?: "")
    )
}

private fun usage(msg: String): Nothing {
    System.err.println("$msg\n$USAGE")
    exitProcess(1)
}
