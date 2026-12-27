package io.github.manadthan.lmpplus.cd

import io.github.manadthan.lmpplus.library.CloudLibrary
import io.github.manadthan.lmpplus.library.DiscCopyFlow
import io.github.manadthan.lmpplus.stream.CloudCopy
import io.github.manadthan.lmpplus.stream.CloudMediaCache
import io.github.manadthan.lmpplus.stream.CopyCancelledException
import io.github.manadthan.lmpplus.stream.CopyPausedException
import io.github.manadthan.lmpplus.stream.DiscGoneException
import io.github.manadthan.lmpplus.stream.DriveClient
import io.github.manadthan.lmpplus.stream.DriveConfig
import io.github.manadthan.lmpplus.stream.DriveException
import io.github.manadthan.lmpplus.stream.FakeDrive
import io.github.manadthan.lmpplus.stream.NetworkRetry
import io.github.manadthan.lmpplus.stream.TooManyUnreadableException
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Random
import kotlin.math.PI
import kotlin.math.sin

/** FEAT-060 — copie d'un CD audio vers un faux Google Drive (A1 à A6, A9) ; les FLAC sont relus par l'outil `flac`. */
class CdCopyTest {
    private val drive = FakeDrive(pageSize = 3)
    private val token = drive.Token()
    private val dir: File = Files.createTempDirectory("cdcopy").toFile()
    private val library = drive.folder("Films")
    private val logs = ArrayList<String>()

    @After fun close() { drive.close(); dir.deleteRecursively() }

    // --- faux CD ---------------------------------------------------------------------------------------------------

    private val toc = CdToc(listOf(CdTrack(1, 0, 400), CdTrack(2, 400, 333), CdTrack(3, 733, 250)), 0)
    private val sound = music(983)
    private val names = CdNames("Album: un", "Artiste", "1999",
        listOf("Début", "Suite/fin", null).map { CdNames.TrackName(it, null) })

    /** Son varié : sinus, bruit, silence, valeurs extrêmes. */
    private fun music(sectors: Int): ByteArray {
        val r = Random(7)
        val out = ByteArray(sectors * CdCopy.CD_SECTOR)
        for (i in 0 until out.size / 4) {
            val (a, b) = when (i / 30_000 % 5) {
                0 -> (9000 * sin(i * 2 * PI / 100)).toInt() to (9000 * sin(i * 2 * PI / 100)).toInt() + r.nextInt(5)
                1 -> r.nextInt(65536) - 32768 to r.nextInt(65536) - 32768
                2 -> 0 to 0
                3 -> (if (i % 2 == 0) 32767 else -32768) to (if (i % 2 == 0) -32768 else 32767)
                else -> (20000 * sin(i / 40.0)).toInt() + r.nextInt(300) to (-12000 * sin(i / 55.0)).toInt()
            }
            out[4 * i] = a.toByte(); out[4 * i + 1] = (a shr 8).toByte(); out[4 * i + 2] = b.toByte(); out[4 * i + 3] = (b shr 8).toByte()
        }
        return out
    }

    private inner class Cd(val bad: Set<Int> = emptySet(), val goneAt: Int = Int.MAX_VALUE) : CdDevice {
        val reads = ArrayList<Int>()
        override fun read(lba: Int, count: Int, out: ByteArray): Int {
            reads += lba
            if (lba + count > goneAt) return -3
            if ((lba until lba + count).any { it in bad }) return -2
            System.arraycopy(sound, lba * CdCopy.CD_SECTOR, out, 0, count * CdCopy.CD_SECTOR)
            return count
        }
        override fun close() {}
    }

    private fun client() = DriveClient(DriveConfig("Films"), token, drive.api, timeoutMs = 5_000)
    private fun copy(names: CdNames = this.names, cover: File? = null, toc: CdToc = this.toc, retry: NetworkRetry = NetworkRetry.none()) =
        CdCopy(client(), File(dir, "state"), File(dir, "work"), toc, names, cover, DriveClient.UPLOAD_UNIT, retry = retry) { logs += it }

    private fun children(parent: String) = drive.nodes.values.filter { it.parent == parent }
    private fun cdRoot() = children(library).single { it.name == "CD" }
    private fun albumFolder() = children(cdRoot().id).single()
    private fun files(folder: String = albumFolder().id) = children(folder).associateBy { it.name }

    private fun decode(flac: ByteArray): ByteArray {
        assumeTrue("outil flac absent", runCatching { ProcessBuilder("flac", "--version").start().waitFor() == 0 }.getOrDefault(false))
        val f = File(dir, "x.flac").apply { writeBytes(flac) }
        val raw = File(dir, "x.raw")
        fun run(vararg a: String) = ProcessBuilder(*a).redirectErrorStream(true).start().let { p ->
            val text = p.inputStream.bufferedReader().readText()
            assertEquals(text, 0, p.waitFor()); text
        }
        val said = run("flac", "-t", "-w", "-s", f.path)                    // -w : un avertissement est un échec
        assertEquals("", said.trim())
        run("flac", "-d", "-f", "-s", "--force-raw-format", "--endian=little", "--sign=signed", "-o", raw.path, f.path)
        return raw.readBytes()
    }

    private fun part(t: CdTrack) = sound.copyOfRange(t.start * CdCopy.CD_SECTOR, (t.start + t.sectors) * CdCopy.CD_SECTOR)

    // --- A1 : table des matières -------------------------------------------------------------------------------------

    private fun rawToc(vararg e: Triple<Int, Boolean, Int>): ByteArray {
        val b = ByteArray(4 + e.size * 8)
        b[0] = ((b.size - 2) shr 8).toByte(); b[1] = (b.size - 2).toByte(); b[2] = 1; b[3] = (e.size - 1).toByte()
        e.forEachIndexed { i, (n, data, lba) ->
            val o = 4 + i * 8
            b[o + 1] = if (data) 0x14 else 0x10; b[o + 2] = n.toByte()
            for (k in 0..3) b[o + 4 + k] = (lba shr (24 - 8 * k)).toByte()
        }
        return b
    }
    private fun sessions(count: Int, first: Int) = ByteArray(12).also { it[1] = 10; it[2] = 1; it[3] = count.toByte(); it[6] = first.toByte() }

    @Test fun `A1 - CD ordinaire, pistes sans trou ni recouvrement, identifiant MusicBrainz documente`() {
        // exemple de la documentation MusicBrainz « Disc ID Calculation »
        val t = CdToc.parse(rawToc(Triple(1, false, 0), Triple(2, false, 15213), Triple(3, false, 32164), Triple(4, false, 46442),
                                   Triple(5, false, 63264), Triple(6, false, 80339), Triple(0xAA, false, 95312)), sessions(1, 1))!!
        assertEquals("49HHV7Eb8UKF3aQiNmu1GR8vKTY-", t.id)
        t.tracks.zipWithNext().forEach { (a, b) -> assertEquals(b.start, a.start + a.sectors) }
        assertEquals(95312, t.sectors)
        assertEquals(0, t.dataTracks)
    }

    @Test fun `A1 - CD mixtes, seules les pistes audio, sans l'intervalle entre sessions`() {
        val enhanced = CdToc.parse(rawToc(Triple(1, false, 0), Triple(2, false, 10_000), Triple(3, true, 40_000), Triple(0xAA, true, 60_000)), sessions(2, 3))!!
        assertEquals(listOf(CdTrack(1, 0, 10_000), CdTrack(2, 10_000, 18_600)), enhanced.tracks)
        assertEquals(1, enhanced.dataTracks)
        val dataFirst = CdToc.parse(rawToc(Triple(1, true, 0), Triple(2, false, 9_000), Triple(0xAA, false, 20_000)), null)!!
        assertEquals(listOf(CdTrack(2, 9_000, 11_000)), dataFirst.tracks)
        assertNull(CdToc.parse(rawToc(Triple(1, true, 0), Triple(0xAA, true, 9_000)), null))
        assertNull(CdToc.parse(ByteArray(3), null))
        assertNull(CdToc.parse(rawToc(Triple(1, false, 0)), null))
    }

    // --- A2 : sans perte -----------------------------------------------------------------------------------------------

    @Test fun `A2 S1 - FLAC sans perte, pistes bout a bout egales au disque, album json en dernier`() {
        val cover = File(dir, "c.jpg").apply { writeBytes(ByteArray(3000) { 5 }) }
        val c = copy(cover = cover)
        val plan = c.plan()
        assertEquals(CloudCopy.Plan.Fresh("Artiste - Album_ un"), plan)
        assertTrue("plan ne crée rien", children(library).isEmpty())
        val seen = ArrayList<Long>()
        val r = c.run(Cd(), plan, progress = { d, t, _ -> seen += d; assertEquals(sound.size.toLong(), t) })
        assertEquals(seen.sorted(), seen)
        assertEquals(sound.size.toLong(), seen.last())
        assertEquals(3 to 3, c.track)
        val f = files()
        assertEquals(listOf("01 - Début.flac", "02 - Suite_fin.flac", "03 - Piste 3.flac", "cover.jpg", "album.json"), f.keys.toList())
        assertArrayEquals(sound, r.album.tracks.map { decode(f.getValue(it.file).bytes!!) }.reduce { a, b -> a + b })
        assertEquals(r.album, CdAlbum.fromJson(String(f.getValue("album.json").bytes!!)))
        assertEquals(toc.id, r.album.id)
        assertEquals(5333L, r.album.tracks[0].durationMs)
        assertEquals("Suite/fin", r.album.tracks[1].title)
        assertFalse(r.dataSkipped)
        assertTrue(File(dir, "state").listFiles().isNullOrEmpty())
        assertTrue(File(dir, "work").listFiles().isNullOrEmpty())
        assertTrue("aucun jeton dans une URL", drive.urls.none { "SECRET" in it })
    }

    @Test fun `A2 - longueurs quelconques et titres dans le fichier`() {
        for (n in listOf(588L, 4096L, 4097L, 4100L, 8191L, 44100L * 25)) {
            val f = File(dir, "n.flac")
            val pcm = ByteArray((n * 4).toInt()) { sound[it % sound.size] }
            FlacWriter(f, n, mapOf("TITLE" to "Été")).use { w ->
                var o = 0
                while (o < pcm.size) { val k = minOf(997, pcm.size - o); w.write(pcm, o, k); o += k }
                w.finish()
            }
            assertArrayEquals("$n", pcm, decode(f.readBytes()))
            assertTrue("TITLE=Été" in f.readBytes().toString(Charsets.UTF_8))
        }
    }

    // --- A3 : noms, reprise, doublons, annulation -------------------------------------------------------------------------

    @Test fun `A3 S2 - CD inconnu`() {
        val c = copy(CdNames())
        c.run(Cd(), c.plan())
        assertEquals("CD inconnu ${CdNames.shortId(toc.id)}", albumFolder().name)
        assertTrue("01 - Piste 1.flac" in files())
    }

    @Test fun `A3 S3 - coupure, reprise a la premiere piste non envoyee, titres gardes`() {
        val c = copy()
        val cd = Cd()
        val firstOfTrack2 = { drive.nodes.values.any { it.name.startsWith("01") } }
        drive.cutChunk = { firstOfTrack2() }
        try { c.run(cd, c.plan()); fail("coupure non vue") } catch (e: DriveException) { assertEquals(DriveException.Kind.NETWORK, e.kind) }
        drive.cutChunk = { false }
        assertFalse("copie inachevée sans album.json", "album.json" in files())

        val again = copy(CdNames())                                          // titres introuvables à la reprise
        val plan = again.plan() as CloudCopy.Plan.Resume
        assertEquals(400L * CdCopy.CD_SECTOR, plan.doneBytes)
        val cd2 = Cd()
        val r = again.run(cd2, plan)
        assertTrue(r.resumed)
        assertEquals("piste 1 non relue", 400, cd2.reads.first())
        assertEquals(5 - 1, files().size)
        assertArrayEquals(sound, r.album.tracks.map { decode(files().getValue(it.file).bytes!!) }.reduce { a, b -> a + b })
        assertEquals("Album: un", r.album.title)
    }

    @Test fun `A3 S3 - pause pendant l'envoi, piste effacee de Drive entre-temps recopiee`() {
        var stop = false
        val c = copy()
        try { c.run(Cd(), c.plan(), progress = { d, _, _ -> if (d > 420L * CdCopy.CD_SECTOR) stop = true }, paused = { stop }); fail() }
        catch (e: CopyPausedException) { }
        drive.nodes.remove(files().getValue("01 - Début.flac").id)
        val plan = copy().plan() as CloudCopy.Plan.Resume
        assertEquals(0L, plan.doneBytes)
        assertEquals(3, copy().run(Cd(), plan).album.tracks.size)
    }

    @Test fun `FEAT-063 - coupures pendant l'envoi puis panne, CD copie sans intervention ni doublon`() {
        var now = 0L
        drive.cutChunk = { it == 2 }
        drive.cutKeeps = 1000
        val retry = NetworkRetry(sleep = { now += it; if (now > 90_000) drive.down = false }, clock = { now })
        var once = false
        val c = copy(retry = retry)
        val r = c.run(Cd(), c.plan(), progress = { d, _, _ ->
            if (!once && d >= 400L * CdCopy.CD_SECTOR) { once = true; drive.down = true }
        })
        assertTrue(once && now > 90_000)
        assertFalse(r.resumed)
        assertEquals(4, children(albumFolder().id).size)
        assertArrayEquals(sound, r.album.tracks.map { decode(files().getValue(it.file).bytes!!) }.reduce { a, b -> a + b })
    }

    @Test fun `FEAT-063 - annulation hors ligne, l'etat reste pour effacer les fichiers`() {
        var stop = false
        val c = copy(retry = NetworkRetry(sleep = { stop = true }, clock = { 0L }))
        try {
            c.run(Cd(), c.plan(), progress = { d, _, _ -> if (d >= 400L * CdCopy.CD_SECTOR) drive.down = true }, cancelled = { stop }); fail()
        } catch (_: CopyCancelledException) { }
        drive.down = false
        val again = copy()
        assertTrue(again.plan() is CloudCopy.Plan.Resume)
        again.discard()
        assertTrue(children(cdRoot().id).isEmpty())
    }

    @Test fun `A3 S3 - reponse finale perdue, pas de doublon`() {
        drive.cutFinalResponse = true
        val c = copy()
        c.run(Cd(), c.plan())
        assertEquals(4, children(albumFolder().id).size)
    }

    @Test fun `A3 S4 - deja copie meme renomme, recopie sans doublon, autre CD du meme nom a part`() {
        val c = copy(); c.run(Cd(), c.plan())
        val old = albumFolder()
        drive.nodes[old.id] = FakeDrive.Node(old.id, "Mon rangement", old.parent, true, null)
        val plan = copy().plan()
        assertEquals(CloudCopy.Plan.AlreadyCopied("Mon rangement"), plan)
        val ids = files().mapValues { it.value.id }
        copy(names.copy(tracks = emptyList())).run(Cd(), plan)
        assertEquals(setOf("01 - Piste 1.flac", "02 - Piste 2.flac", "03 - Piste 3.flac", "album.json"), files().keys)
        assertEquals(ids["album.json"], files().getValue("album.json").id)

        val disc2 = CdToc(listOf(CdTrack(1, 0, 100)), 0)
        drive.nodes[old.id] = FakeDrive.Node(old.id, "Artiste - Album_ un", old.parent, true, null)
        val c2 = copy(toc = disc2)
        c2.run(Cd(), c2.plan())
        assertEquals(setOf("Artiste - Album_ un", "Artiste - Album_ un (${CdNames.shortId(disc2.id)})"), children(cdRoot().id).map { it.name }.toSet())
    }

    // --- FEAT-067 : numéro du disque ---------------------------------------------------------------------------------------

    @Test fun `FEAT-067 A1 - disque d'un album de plusieurs, dossier et album json numerotes`() {
        val c = copy(names.copy(discNumber = 2, discCount = 2, discTitle = "Live"))
        val r = c.run(Cd(), c.plan())
        assertEquals("Artiste - Album_ un (Disque 2)", albumFolder().name)
        val json = String(files().getValue("album.json").bytes!!)
        assertEquals(r.album, CdAlbum.fromJson(json))
        assertEquals(listOf(1, "Album: un", 2, 2, "Live"), CdAlbum.fromJson(json).run { listOf(format, title, discNumber, discCount, discTitle) })
        val long = names.copy(title = "x".repeat(200), discNumber = 12, discCount = 16).folder("id")
        assertEquals(120, long.length)
        assertTrue(long, long.endsWith("x (Disque 12)"))
    }

    @Test fun `FEAT-067 A1 - album simple ou disque inconnu, rien de plus qu'avant`() {
        val c = copy(); c.run(Cd(), c.plan())
        assertEquals("Artiste - Album_ un", albumFolder().name)
        assertFalse("disc" in String(files().getValue("album.json").bytes!!))
        assertEquals("CD inconnu abc", CdNames(discNumber = 2, discCount = 2).folder("abc"))
    }

    @Test fun `FEAT-067 - numero ou titre de disque mal ecrit ignore, l'album reste lisible`() {
        val good = CdAlbum(id = "i", title = "T", discNumber = 2, discCount = 3, discTitle = "Live")
        assertEquals(good, CdAlbum.fromJson(good.toJson()))
        val bad = """{"id":"i","title":"T","discNumber":"x","discCount":{},"discTitle":[1]}"""
        assertEquals(CdAlbum(id = "i", title = "T"), CdAlbum.fromJson(bad))
        assertEquals(CdAlbum(id = "i"), CdAlbum.fromJson("""{"id":"i","discNumber":null,"discCount":null,"discTitle":null}"""))
    }

    @Test fun `FEAT-067 A2 - CD copie avant la mise a jour reconnu, son dossier garde son nom`() {
        val c = copy(); c.run(Cd(), c.plan())
        val numbered = names.copy(discNumber = 2, discCount = 2)
        val plan = copy(numbered).plan()
        assertEquals(CloudCopy.Plan.AlreadyCopied("Artiste - Album_ un"), plan)
        copy(numbered).run(Cd(), plan)                                       // « Recopier » demandé : même dossier, numéro ajouté
        assertEquals("Artiste - Album_ un", albumFolder().name)
        assertEquals(2, CdAlbum.fromJson(String(files().getValue("album.json").bytes!!)).discNumber)
    }

    @Test fun `FEAT-067 A2 - copie interrompue avant la mise a jour, reprise dans son dossier`() {
        val c = copy()
        drive.cutChunk = { drive.nodes.values.any { it.name.startsWith("01") } }
        try { c.run(Cd(), c.plan()); fail("coupure non vue") } catch (e: DriveException) { }
        drive.cutChunk = { false }
        // état écrit par une version sans numéro : aucun des nouveaux champs
        assertFalse("disc" in File(dir, "state").listFiles()!!.single().readText())
        val again = copy(names.copy(discNumber = 2, discCount = 2))
        val plan = again.plan()
        assertTrue(plan is CloudCopy.Plan.Resume)
        again.run(Cd(), plan)
        assertEquals("Artiste - Album_ un", albumFolder().name)
        assertNull(CdAlbum.fromJson(String(files().getValue("album.json").bytes!!)).discNumber)
    }

    @Test fun `dossier des CD choisi - le dossier CD lui-meme ou celui qui le contient, jamais CD dans CD`() {
        val media = drive.folder("Media")
        fun at(folder: String) = CdCopy(DriveClient(DriveConfig(folder), token, drive.api, timeoutMs = 5_000), File(dir, "state"),
            File(dir, "work"), toc, names, null, DriveClient.UPLOAD_UNIT)
        at("Media").let { it.run(Cd(), it.plan()) }
        val cd = children(media).single { it.name == "CD" }
        assertEquals(listOf("Artiste - Album_ un"), children(cd.id).map { it.name })
        assertTrue(children(library).isEmpty())
        for (f in listOf("Media/CD", cd.id, "https://drive.google.com/drive/folders/${cd.id}", "Media"))
            assertEquals(f, CloudCopy.Plan.AlreadyCopied("Artiste - Album_ un"), at(f).plan())
        val autre = CdCopy(DriveClient(DriveConfig("Media/CD"), token, drive.api, timeoutMs = 5_000), File(dir, "state"), File(dir, "work"),
            CdToc(listOf(CdTrack(1, 0, 100)), 0), CdNames("Deux", "Artiste"), null, DriveClient.UPLOAD_UNIT)
        autre.run(Cd(), autre.plan())
        assertEquals(setOf("Artiste - Album_ un", "Artiste - Deux"), children(cd.id).map { it.name }.toSet())
    }

    @Test fun `A3 S7 - annulation, tout ce qui a ete envoye disparait`() {
        var stop = false
        val c = copy()
        try { c.run(Cd(), c.plan(), progress = { d, _, _ -> if (d > 500L * CdCopy.CD_SECTOR) stop = true }, cancelled = { stop }); fail() }
        catch (e: CopyCancelledException) { }
        assertTrue(children(cdRoot().id).isEmpty())
        assertTrue(drive.nodes.values.none { !it.folder })
        assertTrue(copy().plan() is CloudCopy.Plan.Fresh)
    }

    @Test fun `A3 S7 - disque retire, reprise possible, quota et espace types`() {
        val c = copy()
        try { c.run(Cd(goneAt = 500), c.plan()); fail() }
        catch (e: DiscGoneException) { assertEquals(DiscCopyFlow.Kind.DISC_GONE, DiscCopyFlow.problemOf(e).kind) }
        assertTrue(copy().plan() is CloudCopy.Plan.Resume)
        drive.force = 403 to "storageQuotaExceeded"
        try { copy().plan(); fail() } catch (e: IOException) { assertEquals(DiscCopyFlow.Kind.NO_SPACE, DiscCopyFlow.problemOf(e).kind) }
    }

    // --- A4 : disque abîmé ---------------------------------------------------------------------------------------------

    @Test fun `A4 S5 - silence a la bonne place, une seule question, total par piste`() {
        val bad = (10..18).toSet() + (400..404)                              // 14 secteurs sur 983 : plus de 1 %
        var asked = 0
        val c = copy()
        val r = c.run(Cd(bad), c.plan(), onLimit = { asked++; true })
        assertEquals(1, asked)
        assertEquals(listOf(9, 5, 0), r.album.tracks.map { it.unreadable })
        assertEquals(14L, r.unreadableSectors)
        val expected = sound.copyOf().also { for (s in bad) it.fill(0, s * CdCopy.CD_SECTOR, (s + 1) * CdCopy.CD_SECTOR) }
        assertArrayEquals(expected, r.album.tracks.map { decode(files().getValue(it.file).bytes!!) }.reduce { a, b -> a + b })
    }

    @Test fun `A4 S5 - arreter abandonne la copie`() {
        val c = copy()
        try { c.run(Cd((0..20).toSet()), c.plan()); fail() } catch (e: TooManyUnreadableException) { }
        assertTrue(children(cdRoot().id).isEmpty())
    }

    // --- A5, A6, A9 --------------------------------------------------------------------------------------------------

    @Test fun `A5 S8 - fichiers d'un CD absents des medias de DVD`() {
        val vf = drive.folder("VF", library)
        drive.file("DBZ_003_FR.flac", ByteArray(9), vf)
        drive.file("pony_canyon_catalog.json", ByteArray(9), library)
        val c = copy(); c.run(Cd(), c.plan())
        assertEquals(listOf("pony_canyon_catalog.json", "VF/DBZ_003_FR.flac"), client().listFiles("", CloudMediaCache.ALL_EXT).map { it.path })
        assertTrue(CdFiles.isInCd("CD/X/03 - Titre.flac"))
        assertTrue(CdFiles.isInCd("Films/CD/X/album.json"))
        assertFalse(CdFiles.isInCd("VCD/X/03.flac"))
        assertFalse(CdFiles.isInCd("CD/DBZ_003_FR.flac"))
    }

    @Test fun `A6 S9 - journal sans titre, nom de fichier ni jeton`() {
        val c = copy(); c.run(Cd(setOf(3)), c.plan())
        assertEquals(3, logs.size)
        assertTrue(logs[0], logs[0].startsWith("piste 1/3 : 400 secteurs") && logs[0].endsWith("1 illisibles"))
        for (l in logs) for (secret in listOf("Artiste", "Album", "Début", "Suite", ".flac", "SECRET", "http", toc.id)) assertFalse(l, secret in l)
        try { drive.force = 404 to "notFound"; copy().plan(); fail() }
        catch (e: IOException) { for (secret in listOf("Artiste", "SECRET", "http")) assertFalse(secret in CloudLibrary.describe(e)) }
    }

    @Test fun `A9 S10 - illustrations intactes apres recopie, reprise et annulation`() {
        val root = drive.folder("CD", library)
        val folder = drive.folder("Artiste - Album_ un", root)               // dossier préparé d'avance par l'utilisateur
        val mine = listOf("front.jpg", "back.png", "disc.jpg", "cover.jpg").associateWith { drive.file(it, it.toByteArray(), folder) }
        fun intact() = mine.forEach { (n, id) -> assertArrayEquals(n.toByteArray(), drive.nodes.getValue(id).bytes) }
        val cover = File(dir, "c.jpg").apply { writeBytes(ByteArray(30)) }

        var stop = false
        val c = copy(cover = cover)
        try { c.run(Cd(), c.plan(), progress = { d, _, _ -> if (d > 500L * CdCopy.CD_SECTOR) stop = true }, cancelled = { stop }); fail() }
        catch (e: CopyCancelledException) { }
        intact()
        assertEquals(mine.keys, files().keys)

        val c2 = copy(cover = cover); c2.run(Cd(), c2.plan())
        intact()
        assertEquals(4 + 4, children(folder).size)

        // recopie annulée : le CD complet reste complet
        stop = false
        val c3 = copy(cover = cover)
        try { c3.run(Cd(), c3.plan(), progress = { d, _, _ -> if (d > 500L * CdCopy.CD_SECTOR) stop = true }, cancelled = { stop }); fail() }
        catch (e: CopyCancelledException) { }
        intact()
        assertEquals(4 + 4, children(folder).size)
        assertTrue(copy().plan() is CloudCopy.Plan.AlreadyCopied)
    }
}
