package io.github.manadthan.lmplight.mpeg2

import io.github.manadthan.lmplight.core.DeinterlaceAction
import io.github.manadthan.lmplight.core.DeinterlaceRule
import io.github.manadthan.lmplight.core.FieldChooser
import io.github.manadthan.lmplight.core.FieldVotes
import io.github.manadthan.lmplight.core.FrameFlags
import io.github.manadthan.lmplight.core.SoftEdges
import io.github.manadthan.lmplight.core.VideoFrame
import io.github.manadthan.lmplight.core.WholeFrames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.util.Random
import java.util.zip.CRC32
import kotlin.math.abs

/**
 * FEAT-045 A3 / A4 — choix de trame de bout en bout : vrai code natif (décodage, comparaison) et [FieldChooser], avec l'avance
 * qu'a l'appli. Images inventées encodées en MPEG-2 entrelacé ; extraits réels du dossier `-Plight.fieldclips` (hors dépôt).
 */
class FieldChoiceTest {
    private val ffmpeg = System.getProperty("light.ffmpeg") ?: "ffmpeg"
    private val w = 720; private val h = 576

    private class Choice(val bottom: Boolean, val crc: Long, val whole: Boolean, val sharp: Float)

    private fun choose(es: ByteArray): Pair<List<Choice>, String?> {
        val frames = Mpeg2Host.split(es)
        val chooser = FieldChooser()
        val crcs = ArrayList<Long>(); val out = ArrayList<Choice>()
        val info = LongArray(Mpeg2Native.INFO)
        val input = ByteBuffer.allocateDirect(1 shl 20); val image = ByteBuffer.allocateDirect(w * h * 3 / 2)
        val luma = ByteArray(w * h)
        val source = ArrayList<VideoFrame>()                                     // image d'origine : drapeaux du parseur, comme l'appli
        fun show(i: Int) {
            val f = source[i]
            val action = DeinterlaceRule.decide(FrameFlags(f.progressiveFrame, f.topFieldFirst, f.repeatFirstField), { chooser.wholeFrames.whole(i * 40_000L) }) { chooser.keepBottom(i * 40_000L) }
            out += Choice(action == DeinterlaceAction.BOTTOM_FIELD, crcs[i], action == DeinterlaceAction.NONE, chooser.softEdges.run { onImage(action == DeinterlaceAction.NONE); strength })
        }
        Mpeg2Host(2).use { host ->
            fun take() {
                source += frames[info[2].toInt()]
                val v = if (info[10] >= 0) FieldVotes(info[8].toInt(), info[9].toInt(), info[10].toInt(),
                    info[12].toInt(), info[13].toInt(), info[14].toInt()) else null
                chooser.onDecoded(crcs.size * 40_000L, v, info[11] / 1e6)
                if (info[3] and Mpeg2Native.FLAG_INTERLACED == 0L || chooser.wholeFrames.proven) {
                    val edges = IntArray(2 * SoftEdges.BUCKETS); val ns = Mpeg2Native.nativeEdges(host.handle, edges)
                    check(ns >= 0); chooser.softEdges.onDecoded(edges, ns / 1e6)
                }
                check(Mpeg2Native.nativeCopy(host.handle, image, w, w / 2) == 0)
                image.clear(); image.get(luma)
                crcs += CRC32().apply { update(luma) }.value
                // l'écran suit le décodeur avec les images que tient l'appli (à l'écran, en cours de décodage et 3 de marge ôtées)
                if (crcs.size > FieldChooser.AHEAD) show(crcs.size - 1 - FieldChooser.AHEAD)
            }
            for ((n, f) in frames.withIndex()) {
                input.clear(); input.put(f.data); input.flip()
                if (Mpeg2Native.nativeDecode(host.handle, input, 0, f.data.size, n.toLong(), info) == 1) take()
            }
            while (Mpeg2Native.nativeDrain(host.handle, info) == 1) take()
        }
        for (i in out.size until crcs.size) show(i)
        chooser.softEdges.take()?.let { println("FEAT-065 $it") }
        return out to chooser.take()
    }

    /** Encode [n] images entrelacées dont la trame k (haute : k pair) vient de [line]`(k, ligne de l'écran, tampon)`. */
    private fun encode(n: Int, line: (Int, Int, ByteArray) -> Unit): ByteArray {
        val p = ProcessBuilder(ffmpeg, "-v", "error", "-y", "-f", "rawvideo", "-pix_fmt", "gray", "-s", "${w}x$h", "-r", "25",
            "-i", "-", "-pix_fmt", "yuv420p", "-c:v", "mpeg2video", "-b:v", "8M", "-maxrate", "9M", "-bufsize", "1835k", "-g", "12", "-bf", "2",
            "-flags", "+ildct+ilme", "-field_order", "tt", "-top", "1", "-f", "mpeg2video", "-")
            .redirectError(File("/dev/null")).start()
        val feed = Thread {
            val img = ByteArray(w * h); val row = ByteArray(w)
            runCatching {
                p.outputStream.buffered(1 shl 20).use { o ->
                    for (i in 0 until n) {
                        for (y in 0 until h) { line(2 * i + (y and 1), y, row); System.arraycopy(row, 0, img, y * w, w) }
                        o.write(img)
                    }
                }
            }
        }.apply { start() }
        val es = p.inputStream.readBytes(); feed.join()
        assertEquals("code de sortie de ffmpeg", 0, p.waitFor())
        return es
    }

    /** Décor inventé : aplats et traits, 2 × plus large que l'écran, répété. */
    private fun scene(seed: Long): Array<ByteArray> {
        val r = Random(seed); val pw = 1440; val a = Array(h) { ByteArray(pw) { 90 } }
        repeat(260) {
            val x = r.nextInt(pw); val y = r.nextInt(h); val bw = 10 + r.nextInt(120); val bh = 8 + r.nextInt(90); val v = (30 + r.nextInt(190)).toByte()
            for (j in y until minOf(h, y + bh)) for (i in x until x + bw) a[j][i % pw] = v
        }
        return a
    }

    private fun copy(s: Array<ByteArray>, y: Int, x: Int, row: ByteArray) {
        val l = s[y]; val o = Math.floorMod(x, l.size); val n = minOf(row.size, l.size - o)
        System.arraycopy(l, o, row, 0, n); if (n < row.size) System.arraycopy(l, 0, row, n, row.size - n)
    }

    private fun changes(c: List<Choice>) = c.zipWithNext().count { (a, b) -> a.bottom != b.bottom }

    /** Dessin montré par la trame k d'un film de 24 dessins/s converti en 50 trames/s. */
    private fun drawing(k: Int) = k * 24 / 50

    private fun ready() {
        assumeTrue("ffmpeg absent", runCatching { ProcessBuilder(ffmpeg, "-version").redirectErrorStream(true).start().let { it.inputStream.readBytes(); it.waitFor() } == 0 }.getOrDefault(false))
        Mpeg2Host.ensureLoaded()
    }

    @Test fun convertedFilmMovesRegularly() {
        ready(); val s = scene(1); val n = 750                                             // 30 s, 6 px par dessin
        val (c, line) = choose(encode(n) { k, y, row -> copy(s, y, drawing(k) * 6, row) })
        assertEquals(n, c.size)
        fun irregular(f: (Int) -> Int) = (0 until n - 1).count { drawing(f(it + 1)) - drawing(f(it)) != 1 }
        val rule = irregular { 2 * it + if (c[it].bottom) 1 else 0 }
        println("FEAT-045 film converti : pas irréguliers $rule en 30 s (haute ${irregular { 2 * it }}) ; $line")
        assertTrue("$rule pas irréguliers en 30 s", rule <= 60)
        Mpeg2Host.report("FEAT-045 film converti", "irréguliers=$rule/30s")
    }

    /**
     * Même film passé d'abord en vidéo NTSC (dessins sur 3 puis 2 trames, 59,94 par seconde), puis converti en 50 trames/s : une
     * trame sur cinq environ mélange deux dessins, comme sur un vrai DVD PAL de ce type. Rend (1er dessin, part du suivant).
     */
    private fun ntscDrawing(k: Int): Pair<Int, Double> {
        fun of(j: Int) = j / 5 * 2 + if (j % 5 < 3) 0 else 1
        val u = k * 59.94 / 50; val j = u.toInt(); val f = u - j
        val a = of(j); val b = of(j + 1)
        return if (a == b || f <= .25) a to 0.0 else if (f >= .75) b to 0.0 else a to f
    }

    @Test fun convertedNtscFilmMovesMoreRegularly() {
        ready(); val s = scene(6); val n = 750; val next = ByteArray(w)
        val (c, line) = choose(encode(n) { k, y, row ->
            val (d, f) = ntscDrawing(k); copy(s, y, d * 6, row)
            if (f > 0) { copy(s, y, (d + 1) * 6, next); for (x in row.indices) row[x] = ((row[x].toInt() and 255) * (1 - f) + (next[x].toInt() and 255) * f).toInt().toByte() }
        })
        fun at(k: Int) = ntscDrawing(k).let { it.first + it.second }
        fun irregular(f: (Int) -> Int) = (0 until n - 1).count { abs(at(f(it + 1)) - at(f(it)) - 0.96) > 0.3 }
        val rule = irregular { 2 * it + if (c[it].bottom) 1 else 0 }; val top = irregular { 2 * it }; val low = irregular { 2 * it + 1 }
        println("FEAT-045 film NTSC converti : pas irréguliers $rule en 30 s (haute $top, basse $low) ; $line")
        Mpeg2Host.report("FEAT-045 film NTSC converti", "irréguliers=$rule/30s haute=$top basse=$low")
        assertTrue("$rule pas irréguliers en 30 s", rule <= 60)
        assertTrue("au moins 3 fois moins qu'avec la trame haute ($rule contre $top)", rule * 3 <= top)
    }

    @Test fun nothingToChooseMeansNoChange() {
        ready(); val s = scene(2); val n = 1500; val r = Random(3)
        val cases = listOf<Pair<String, (Int, Int, ByteArray) -> Unit>>(
            "vidéo entrelacée" to { k, y, row -> copy(s, y, k * 3, row) },
            "scène fixe" to { _, y, row -> copy(s, y, 0, row) },
            "scène fixe et bruit" to { _, y, row -> copy(s, y, 0, row); for (x in row.indices) row[x] = (row[x] + r.nextInt(13) - 6).toByte() },
            "personnage sur décor fixe" to { k, y, row ->
                copy(s, y, 0, row); if (y in 150..420) for (x in 0 until 180) row[250 + x] = s[y][(x + drawing(k) * 6) % 1440] },
        )
        val res = cases.parallelStream().map { (name, f) -> val (c, l) = choose(encode(n, f)); Triple(name, changes(c), l) }.toList()
        res.forEach { println("FEAT-045 ${it.first} : ${it.second} changement(s) en 60 s ; ${it.third}") }
        for ((name, ch, _) in res) assertEquals("$name : changements de trame en 60 s", 0, ch)
    }

    @Test fun ruleIsBackSoonAfterACut() {
        ready(); val a = scene(4); val b = scene(5); val n = 200; val cut = 100
        val (c, _) = choose(encode(n) { k, y, row -> copy(if (k < 2 * cut) a else b, y, drawing(k) * if (k < 2 * cut) 6 else -8, row) })
        val f = { i: Int -> 2 * i + if (c[i].bottom) 1 else 0 }
        val late = (cut + 25 until n - 1).count { abs(drawing(f(it + 1)) - drawing(f(it)) - 1) > 0 }
        println("FEAT-045 changement de plan : $late pas irréguliers de 1 à 4 s après")
        assertTrue("$late pas irréguliers en 3 s, dès 1 s après la coupe", late <= 6)
    }

    /** FEAT-064 A2 / S3 : aucune image de vrai entrelacé affichée entière, même après 12 s de faux entrelacé (nature du disque établie). */
    @Test fun trueInterlacedIsNeverShownWhole() {
        ready(); val s = scene(7); val part = WholeFrames.SETTLED + 50; val n = 4 * part
        fun mixed(motion: (Int, Int, ByteArray) -> Unit) = { k: Int, y: Int, row: ByteArray ->
            if (k / 2 / part % 2 == 0) motion(k / 2 * 2, y, row) else motion(k, y, row)
        }
        fun character(px: Int) = { k: Int, y: Int, row: ByteArray ->
            copy(s, y, 0, row); if (y in 150..420) for (x in 0 until 180) row[250 + x] = s[y][Math.floorMod(x + k * px, 1440)] }
        val cases = listOf<Pair<String, (Int, Int, ByteArray) -> Unit>>(
            "travelling" to mixed { k, y, row -> copy(s, y, k * 3, row) },
            "travelling lent" to mixed { k, y, row -> copy(s, y, k, row) },
            "personnage" to mixed(character(3)),
            "film converti" to { k, y, row -> copy(s, y, (if (k / 2 / part % 2 == 0) k / 2 else drawing(k)) * 6, row) },
        )
        val res = cases.parallelStream().map { (name, f) -> name to choose(encode(n, f)).first }.toList()
        for ((name, c) in res) {
            val real = c.indices.count { it / part % 2 == 1 && c[it].whole }; val fake = c.indices.count { it / part % 2 == 0 && c[it].whole }
            println("FEAT-064 $name : entières $real/${2 * part} en vrai entrelacé, $fake/${2 * part} en faux")
            Mpeg2Host.report("FEAT-064 $name", "vrai=$real faux=$fake sur ${2 * part}")
            // film converti : les images dont les deux trames portent le même dessin n'ont pas de peigne
            val combed = c.indices.count { it / part % 2 == 1 && c[it].whole && (name != "film converti" || drawing(2 * it) != drawing(2 * it + 1)) }
            assertEquals("$name : images à peigne affichées entières", 0, combed)
            assertTrue("$name : faux entrelacé affiché entier ($fake)", fake > part)
        }
    }

    /** FEAT-065 A5 : noir 5 s, aplat 5 s, net 10 s, mou en hauteur 10 s, net 10 s, avec le vrai décodeur. */
    @Test fun onlyTheVerticallySoftPartIsSharpened() {
        ready(); val s = scene(8); val s2 = Array(h) { y -> ByteArray(1440) { x ->
            var v = 0; for ((j, k) in SOFT.withIndex()) v += k * (s[(y + j - SOFT.size / 2).coerceIn(0, h - 1)][x].toInt() and 255); (v / SOFT.sum()).toByte() } }
        val (c, _) = choose(encode(1000) { k, y, row -> val i = k / 2
            if (i < 125) row.fill(16) else if (i < 250) row.fill(110) else copy(if (i in 500 until 750) s2 else s, y, i * 4, row) })
        val on = c.indices.filter { c[it].sharp > 0 }
        println("FEAT-065 film inventé : accentué de ${on.firstOrNull()} à ${on.lastOrNull()} (mou de 500 à 749), maximum ${c.maxOf { it.sharp }}")
        assertTrue("rien hors du passage mou, à 3 s près : ${on.first()} à ${on.last()}", on.first() >= 500 && on.first() <= 575 && on.last() < 825)
        assertEquals("pleine force", 1f, c.maxOf { it.sharp }, 1e-6f)
        for ((a, b) in c.zipWithNext()) assertTrue("force progressive", abs(a.sharp - b.sharp) <= 0.0501f)
    }

    /** A3 : trames choisies sur de vrais extraits, relues par `tools/field_cadence.py` du labo (`<extrait>.choix`). */
    @Test fun realClips() {
        val dir = System.getProperty("light.fieldclips")?.let(::File)?.takeIf { it.isDirectory }
        assumeTrue("extraits absents (-Plight.fieldclips)", dir != null)
        ready()
        dir!!.listFiles { f -> f.extension == "vob" }!!.sorted().parallelStream().forEach { v ->
            val p = ProcessBuilder(ffmpeg, "-v", "quiet", "-nostdin", "-i", v.path, "-map", "0:v:0", "-c", "copy", "-f", "mpeg2video", "-")
                .redirectError(File("/dev/null")).start()
            val (c, l) = choose(p.inputStream.readBytes())
            File(dir, v.name + ".choix").writeText(c.joinToString("\n") { "${it.crc} ${if (it.bottom) "B" else "H"}" } + "\n")
            val whole = c.count { it.whole }; val after2s = c.drop(50); val first = c.indexOfFirst { it.whole }
            println("FEAT-064 ${v.name} : entières $whole/${c.size}, 1re à $first, après 2 s ${after2s.count { it.whole }}/${after2s.size}")
            val sharp = c.count { it.sharp > 0 }
            println("FEAT-065 ${v.name} : accentuées $sharp/${c.size}, à pleine force ${c.count { it.sharp == 1f }}, 1re à ${c.indexOfFirst { it.sharp > 0 }}")
            if (v.name.startsWith("kaisuite")) {                  // résumé (0 à 599), générique de début net (600 à 2635), épisode, d'un seul tenant
                val titles = c.subList(600, 2636).count { it.sharp > 0 }
                println("FEAT-065 ${v.name} : générique accentué sur $titles images")
                assertTrue("${v.name} : ${after2s.count { it.whole }} entières", after2s.count { it.whole } >= 0.95 * after2s.size)
                assertTrue("${v.name} : générique accentué sur $titles images", titles <= 100)
                assertTrue("${v.name} : épisode accentué", c.drop(2636).count { it.sharp > 0 } > 300)
            } else if (v.name.startsWith("kai")) assertTrue("${v.name} : disque mou reconnu", sharp > c.size / 2) else assertEquals("${v.name} : disque net", 0, sharp)
            if (v.name.startsWith("seiya")) assertEquals("${v.name} : vrai entrelacé", 0, whole)
            println("FEAT-045 ${v.name} : $l")
        }
    }

    /** FEAT-093 A3 — film NTSC converti en PAL encodé en BFF (trame basse d'abord) : vote() et DeinterlaceRule symétriques. */
    @Test fun convertedBffFilmMovesRegularly() {
        ready(); val s = scene(9); val n = 500; val next = ByteArray(w)
        val p = ProcessBuilder(ffmpeg, "-v", "error", "-y", "-f", "rawvideo", "-pix_fmt", "gray", "-s", "${w}x$h", "-r", "25",
            "-i", "-", "-pix_fmt", "yuv420p", "-c:v", "mpeg2video", "-b:v", "8M", "-maxrate", "9M", "-bufsize", "1835k", "-g", "12", "-bf", "2",
            "-flags", "+ildct+ilme", "-field_order", "bb", "-top", "0", "-f", "mpeg2video", "-")
            .redirectError(File("/dev/null")).start()
        val feed = Thread {
            val img = ByteArray(w * h); val row = ByteArray(w)
            runCatching {
                p.outputStream.buffered(1 shl 20).use { o ->
                    for (i in 0 until n) {
                        // BFF : la trame chronologique 2*i est la basse (y impair), 2*i+1 est la haute (y pair)
                        for (y in 0 until h) {
                            val k = 2 * i + if ((y and 1) == 1) 0 else 1
                            val (d, f) = ntscDrawing(k); copy(s, y, d * 6, row)
                            if (f > 0) {
                                copy(s, y, (d + 1) * 6, next)
                                for (x in row.indices) row[x] = ((row[x].toInt() and 255) * (1 - f) + (next[x].toInt() and 255) * f).toInt().toByte()
                            }
                            System.arraycopy(row, 0, img, y * w, w)
                        }
                        o.write(img)
                    }
                }
            }
        }.apply { start() }
        val es = p.inputStream.readBytes(); feed.join()
        assertEquals("code de sortie de ffmpeg (BFF)", 0, p.waitFor())
        val (c, line) = choose(es)
        assertEquals(n, c.size)
        // En BFF : bottom=true signifie 1re trame chronologique (2*i), bottom=false signifie 2e trame (2*i+1)
        fun at(k: Int) = ntscDrawing(k).let { it.first + it.second }
        fun irregular(f: (Int) -> Int) = (0 until n - 1).count { abs(at(f(it + 1)) - at(f(it)) - 0.96) > 0.3 }
        val rule = irregular { 2 * it + if (c[it].bottom) 0 else 1 }
        val fixed = irregular { 2 * it }
        println("FEAT-093 film NTSC converti BFF : pas irréguliers $rule en 20 s (basse fixe $fixed) ; $line")
        assertTrue("BFF : $rule pas irréguliers (≤ 45) vs fixe $fixed", rule <= 45 && rule * 3 <= fixed)
    }

    private companion object { val SOFT = intArrayOf(1, 2, 3, 2, 1) }
}
