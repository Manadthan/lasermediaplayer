package io.github.manadthan.lmpplus.stream

import java.io.File
import kotlin.system.exitProcess

internal const val SERVE_USAGE = """usage : plus-stream serve <ISO|URL> [--index INDEX.json] [--cache DOSSIER] [--cache-max-mb N]
                        [--header 'Nom: valeur']... [--source-version V] [--port N] [--stats FICHIER] [--close-on-stdin]
  Sert l'ISO à VLC sur http://127.0.0.1:PORT/disc.iso à travers le cache par blocs (FEAT-005) : plages bornées,
  cache mémoire 32 Mo + disque (--cache, 2 Go par défaut), tête de l'index préchargée dès le démarrage.
  Affiche « url=… » sur la sortie standard, puis sert jusqu'à l'arrêt ; statistiques : GET /stats, et --stats à l'arrêt.
  --close-on-stdin : ferme le serveur et la source (fin de lecture, FEAT-005b S3) à la 1re ligne lue sur l'entrée
  standard, puis attend l'arrêt du processus."""

internal fun serveMain(args: List<String>) {
    var input: String? = null
    var index: File? = null
    var cache: File? = null
    var cacheMax = 2000L
    var version: String? = null
    var port = 0
    var stats: File? = null
    val headers = linkedMapOf<String, String>()
    var closeOnStdin = false
    val it = args.iterator()
    fun fail(msg: String): Nothing { System.err.println("$msg\n$SERVE_USAGE"); exitProcess(1) }
    fun value(opt: String) = if (it.hasNext()) it.next() else fail("$opt sans valeur")
    while (it.hasNext()) {
        when (val a = it.next()) {
            "--index" -> index = File(value(a))
            "--cache" -> cache = File(value(a))
            "--cache-max-mb" -> cacheMax = value(a).toLongOrNull() ?: fail("--cache-max-mb : nombre attendu")
            "--source-version" -> version = value(a)
            "--port" -> port = value(a).toIntOrNull() ?: fail("--port : nombre attendu")
            "--stats" -> stats = File(value(a))
            "--header" -> value(a).split(":", limit = 2).let { h ->
                if (h.size != 2) fail("en-tête invalide"); headers[h[0].trim()] = h[1].trim()
            }
            "--close-on-stdin" -> closeOnStdin = true
            "-h", "--help" -> { println(SERVE_USAGE); return }
            else -> if (a.startsWith("--") || input != null) fail("argument inattendu : $a") else input = a
        }
    }
    val src = input ?: fail("ISO ou URL manquant")
    val idx = index?.let { DvdIndex.fromJson(it.readText()) }
    // avec un index, la taille est connue : aucune requête de plus à l'ouverture (S1)
    val remote: ByteSource = if (src.startsWith("http://") || src.startsWith("https://")) HttpByteSource(src, headers, knownSize = idx?.size)
    else File(src).takeIf { it.isFile }?.let { FileByteSource(it) } ?: fail("fichier introuvable : $src")
    if (idx != null && !idx.matches(remote.size, version)) {
        System.err.println("index ignoré : il ne correspond pas à cet ISO (taille ou version)")
    }
    val useIdx = idx?.takeIf { it.matches(remote.size, version) }
    val disk = cache?.let { DiskCache(it, cacheMax * 1024 * 1024) }
    val key = CacheKey.of(remote.size, version, useIdx)
    if (disk != null && key != null && useIdx != null) disk.dropOtherVersions(CacheKey.prefix(remote.size, useIdx), key)
    val cached = CachedSource(remote, disk, key, titleBlocks = useIdx?.titleBlocks().orEmpty())
    val server = LocalIsoServer(cached, useIdx?.head.orEmpty(), port, useIdx?.menuCritical().orEmpty(),
        useIdx?.chapterBlocks().orEmpty()).start()
    Runtime.getRuntime().addShutdownHook(Thread {
        val json = cached.statsJson()
        stats?.writeText(json + "\n")
        System.err.println("stats : $json")
        server.close()
    })
    if (closeOnStdin) Thread {
        readLine()
        server.close()
        System.err.println("fermé")
    }.apply { isDaemon = true }.start()
    println("url=${server.url}")
    System.out.flush()
    Thread.currentThread().join()
}
