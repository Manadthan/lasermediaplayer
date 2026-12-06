package io.github.manadthan.lmpplus.stream

import java.io.File
import kotlin.system.exitProcess

internal const val CLOUD_USAGE = """usage : plus-stream cloud list
        plus-stream cloud serve <NOM> --root DOSSIER [--cache DOSSIER] [--cache-max-mb N] [--dvdcss-cache DOSSIER]
                               [--port N] [--stats FICHIER] [--close-on-stdin]
        plus-stream cloud upload <IMAGE_BRUTE> --keys DOSSIER --state DOSSIER [--stop-after-mb N]
  FEAT-006a1 — le moteur de l'appli sur une source compatible S3 (S3, Backblaze B2) : « list » affiche les ISO
  (nom, taille, jaquette, index voisin) ; « serve » ouvre l'ISO NOM de la liste comme l'appli (index local sous --root,
  sinon index posé à côté dans le bucket, sinon indexation ; cache par blocs ; serveur local) et affiche « url=… ».
  FEAT-007b — « upload » copie un disque (image brute chiffrée = le lecteur ; clés : cache libdvdcss) dans la source
  comme l'appli (ISO déchiffré en envoi multipart + .idx voisin ; reprise de l'envoi interrompu de ce disque, état sous
  --state) ; --stop-after-mb simule une coupure (sortie 5, état gardé).
  Source : variables d'environnement LMP_S3_ENDPOINT, LMP_S3_REGION (facultative), LMP_S3_BUCKET, LMP_S3_PREFIX,
  LMP_S3_KEY_ID, LMP_S3_SECRET — la clé secrète n'est jamais lue sur la ligne de commande ni affichée.
  Codes de sortie : 0 ok, 1 usage, 2 pas un DVD-Video, 3 source (identifiants, bucket, réseau), 4 ISO absent ou clé
  CSS manquante, 5 coupure simulée."""

internal fun cloudMain(args: List<String>) {
    fun fail(msg: String, code: Int = 1): Nothing { System.err.println(if (code == 1) "$msg\n$CLOUD_USAGE" else msg); exitProcess(code) }
    fun env(n: String, required: Boolean = true) = System.getenv(n)?.takeIf { it.isNotBlank() }
        ?: if (required) fail("variable $n absente") else null
    val cmd = args.firstOrNull() ?: fail("commande manquante")
    if (cmd == "-h" || cmd == "--help") { println(CLOUD_USAGE); return }
    val client = S3Client(S3Config(env("LMP_S3_ENDPOINT")!!, env("LMP_S3_REGION", false), env("LMP_S3_BUCKET")!!,
        env("LMP_S3_PREFIX", false).orEmpty(), env("LMP_S3_KEY_ID")!!, env("LMP_S3_SECRET")!!))
    val isos = try { client.listIsos() } catch (e: S3Exception) { fail("source : ${e.kind} ${e.message}", 3) }
    when (cmd) {
        "list" -> isos.forEach { println("${it.name}\t${it.size}\tjaquette=${it.cover != null}\tindex=${it.index != null}") }
        "serve" -> serve(args.drop(1), isos, client, ::fail)
        "upload" -> upload(args.drop(1), client, ::fail)
        else -> fail("commande inconnue : $cmd")
    }
}

private class SimulatedCut : RuntimeException("coupure simulée")

private fun upload(args: List<String>, client: S3Client, fail: (String, Int) -> Nothing) {
    var input: String? = null
    var keysDir: File? = null
    var stateDir: File? = null
    var stopAfter = Long.MAX_VALUE
    val it = args.iterator()
    fun value(opt: String) = if (it.hasNext()) it.next() else fail("$opt sans valeur", 1)
    while (it.hasNext()) {
        when (val a = it.next()) {
            "--keys" -> keysDir = File(value(a))
            "--state" -> stateDir = File(value(a))
            "--stop-after-mb" -> stopAfter = (value(a).toLongOrNull() ?: fail("--stop-after-mb : nombre attendu", 1)) * 1_000_000
            else -> if (a.startsWith("--") || input != null) fail("argument inattendu : $a", 1) else input = a
        }
    }
    val raw = File(input ?: fail("image brute manquante", 1)).takeIf { it.isFile } ?: fail("fichier introuvable", 1)
    val keys = TitleKeys.fromDvdcssDir(keysDir?.takeIf { it.isDirectory } ?: fail("--keys : dossier introuvable", 1))
    val copy = CloudCopy(client, stateDir ?: fail("--state manquant", 1))
    val rt = Runtime.getRuntime()
    var peak = 0L
    FileByteSource(raw).use { src ->
        val t0 = System.nanoTime()
        val r = try {
            val index = DvdIndexer.index(DecryptingSource(src, keys))
            val plan = copy.plan(index)
            System.err.println("plan=${plan.javaClass.simpleName}" + ((plan as? CloudCopy.Plan.Resume)?.let { " deja=${it.doneBytes}" } ?: ""))
            copy.run(src, keys, index, plan, progress = { done, _, _ ->
                peak = maxOf(peak, rt.totalMemory() - rt.freeMemory())
                if (done >= stopAfter) throw SimulatedCut()
            })
        } catch (e: SimulatedCut) { System.err.println("coupure simulée"); exitProcess(5)
        } catch (e: NotDvdVideoException) { fail("pas un DVD-Video : ${e.message}", 2)
        } catch (e: MissingTitleKeyException) { fail(e.message ?: "clé CSS manquante", 4)
        } catch (e: S3Exception) { fail("source : ${e.kind} ${e.message}", 3) }
        val s = (System.nanoTime() - t0) / 1e9
        System.err.println("envoi : objet=${r.key.substringAfterLast('/')} parties=${r.parts} reprise=${r.resumed} " +
            "secteurs=${r.report.sectors} dechiffres=${r.report.decryptedSectors} discId=${r.report.index.discId} " +
            "duree=%.1f s debit=%.1f Mo/s tas_max=%d Mo".format(s, r.report.sectors * SECTOR / 1e6 / s, peak / 1_000_000) +
            (r.report.sha256?.let { " sha256=$it" } ?: ""))
    }
}

private fun serve(args: List<String>, isos: List<CloudIso>, client: S3Client, fail: (String, Int) -> Nothing) {
    var name: String? = null
    var root: File? = null
    var cache: File? = null
    var css: File? = null
    var cacheMax = 2000L
    var port = 0
    var stats: File? = null
    var closeOnStdin = false
    val it = args.iterator()
    fun value(opt: String) = if (it.hasNext()) it.next() else fail("$opt sans valeur", 1)
    while (it.hasNext()) {
        when (val a = it.next()) {
            "--root" -> root = File(value(a))
            "--cache" -> cache = File(value(a))
            "--dvdcss-cache" -> css = File(value(a))
            "--cache-max-mb" -> cacheMax = value(a).toLongOrNull() ?: fail("--cache-max-mb : nombre attendu", 1)
            "--port" -> port = value(a).toIntOrNull() ?: fail("--port : nombre attendu", 1)
            "--stats" -> stats = File(value(a))
            "--close-on-stdin" -> closeOnStdin = true
            else -> if (a.startsWith("--") || name != null) fail("argument inattendu : $a", 1) else name = a
        }
    }
    val r = root ?: fail("--root manquant", 1)
    val iso = isos.firstOrNull { it.name == name } ?: fail("ISO absent de la source : $name", 4)
    val opener = CloudOpener(client, r, cacheMax * 1024 * 1024, css, cache ?: File(r, "blocks"), port)
    val t0 = System.nanoTime()
    val playback = try {
        opener.open(iso) { step -> System.err.println("étape=$step t=${(System.nanoTime() - t0) / 1_000_000} ms") }
    } catch (e: NotDvdVideoException) { fail("pas un DVD-Video : ${e.message}", 2) }
    catch (e: S3Exception) { fail("source : ${e.kind} ${e.message}", 3) }
    System.err.println("index=${playback.indexOrigin} label=${playback.label} chiffré=${playback.encrypted} " +
        "ouvert en ${(System.nanoTime() - t0) / 1_000_000} ms")
    Runtime.getRuntime().addShutdownHook(Thread {
        val json = playback.statsJson()
        stats?.writeText(json + "\n")
        System.err.println("stats : $json")
        playback.close()
    })
    if (closeOnStdin) Thread {
        readLine()
        playback.close()
        System.err.println("fermé")
    }.apply { isDaemon = true }.start()
    println("url=${playback.url}")
    System.out.flush()
    Thread.currentThread().join()
}
