package io.github.manadthan.lmpplus.library

import io.github.manadthan.lmpplus.library.CloudLibrary.Focus
import io.github.manadthan.lmpplus.library.CloudLibrary.Problem.Kind
import io.github.manadthan.lmpplus.library.CloudLibrary.Screen
import io.github.manadthan.lmpplus.stream.Cancellation
import io.github.manadthan.lmpplus.stream.CancelledException
import io.github.manadthan.lmpplus.stream.CloudIso
import io.github.manadthan.lmpplus.stream.CloudObject
import io.github.manadthan.lmpplus.stream.CloudOpener
import io.github.manadthan.lmpplus.stream.NotDvdVideoException
import io.github.manadthan.lmpplus.stream.S3Client
import io.github.manadthan.lmpplus.stream.S3Config
import io.github.manadthan.lmpplus.stream.S3Exception
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.UnknownHostException

/** FEAT-006a2 A1 — logique des écrans de la bibliothèque cloud (S2, S3, S4, S6), hors Compose. */
class CloudLibraryTest {

    private fun iso(name: String, cover: Boolean = false) = CloudIso(
        CloudObject("lib/$name", 7_000_000_000, "e-$name"), name,
        if (cover) CloudObject("lib/${name.dropLast(4)}.jpg", 1000, "c") else null, null,
    )

    private class Opened(override val encrypted: Boolean = false) : CloudLibrary.Opened {
        var closed = false
        override fun close() { closed = true }
    }

    /** Backend factice ; les opérations « réseau » sont mises en file ([pending]) et rejouées par [runAll]. */
    private class Fake : CloudLibrary.Backend {
        var saved: S3Config? = null
        var testError: Throwable? = null
        var listError: Throwable? = null
        var openError: Throwable? = null
        var openResult: () -> CloudLibrary.Opened = { Opened() }
        var isos = listOf<CloudIso>()
        val tested = ArrayList<S3Config>()
        var cancel: Cancellation? = null
        val steps = ArrayList<CloudOpener.Step>()
        override fun loadSource() = saved
        override fun saveSource(config: S3Config) { saved = config }
        override fun test(config: S3Config) { tested += config; testError?.let { throw it } }
        override fun list(config: S3Config): List<CloudIso> { listError?.let { throw it }; return isos }
        override fun open(config: S3Config, iso: CloudIso, cancel: Cancellation, progress: (CloudOpener.Step) -> Unit): CloudLibrary.Opened {
            this.cancel = cancel
            progress(CloudOpener.Step.INDEXING)
            steps += CloudOpener.Step.INDEXING
            openError?.let { throw it }
            cancel.check()
            return openResult()
        }
    }

    private val fake = Fake()
    private val pending = ArrayList<() -> Unit>()
    private var now = 1_000L
    private val lib = CloudLibrary(fake, background = { pending += it }, post = { it() }, clock = { now })
    private fun runAll() { while (pending.isNotEmpty()) pending.removeAt(0)() }

    private val good = SourceForm("https://s3.eu-central-003.backblazeb2.com", "", "bucket-1", "dvd", "key", "secret")

    private fun fill(form: SourceForm) = Field.entries.forEach { lib.edit(it, form.value(it)) }

    private fun configured(vararg isos: CloudIso): Screen.Grid {
        fake.saved = good.toConfig()
        fake.isos = isos.toList()
        lib.start(); runAll()
        return lib.screen as Screen.Grid
    }

    // ---- S2 : 1re configuration ---------------------------------------------------------------------------------

    @Test fun `S2 sans source - ecran Source, focus sur le 1er champ vide, Retour sans rien enregistrer`() {
        lib.start()
        val s = lib.screen as Screen.Setup
        assertEquals(Field.ENDPOINT, s.focusField)
        assertEquals(Focus.FIELD, s.focus)
        lib.edit(Field.ENDPOINT, "https://s3.us-west-004.backblazeb2.com")
        lib.back()
        assertSame(Screen.Closed, lib.screen)
        assertNull(fake.saved)
    }

    @Test fun `S2 1er champ vide - obligatoires seulement, dans l'ordre, sinon le bouton`() {
        assertEquals(Field.ENDPOINT, SourceForm().firstEmpty())
        assertEquals(Field.BUCKET, SourceForm(endpoint = "s3.example.com").firstEmpty())           // région facultative
        assertEquals(Field.KEY_ID, good.copy(keyId = " ").firstEmpty())                              // préfixe facultatif
        assertEquals(Field.SECRET, good.copy(secret = "").firstEmpty())
        assertNull(good.copy(region = "", prefix = "").firstEmpty())
        // champs déjà remplis à l'arrivée (Modifier la source) : focus sur « Tester et enregistrer »
        fake.saved = good.toConfig(); fake.isos = listOf(iso("A.iso")); lib.start(); runAll()
        lib.editSource()
        val s = lib.screen as Screen.Setup
        assertNull(s.focusField); assertEquals(Focus.SUBMIT, s.focus); assertTrue(s.fromLibrary)
        assertEquals(good.secret, s.form.secret)
    }

    @Test fun `S2 validation - champ manquant ou mal forme, focus dessus, aucun test lance`() {
        lib.start()
        fill(good.copy(bucket = ""))
        lib.submit()
        var s = lib.screen as Screen.Setup
        assertEquals(Kind.MISSING_FIELD, s.problem!!.kind); assertEquals(Field.BUCKET, s.focusField)
        lib.edit(Field.BUCKET, "bucket-1"); lib.edit(Field.ENDPOINT, "pas une url")
        lib.submit()
        s = lib.screen as Screen.Setup
        assertEquals(Kind.INVALID_FIELD, s.problem!!.kind); assertEquals(Field.ENDPOINT, s.focusField)
        lib.edit(Field.ENDPOINT, "ftp://s3.example.com"); lib.submit()
        assertEquals(Field.ENDPOINT, (lib.screen as Screen.Setup).focusField)
        lib.edit(Field.ENDPOINT, "s3.example.com"); lib.edit(Field.BUCKET, "a b"); lib.submit()
        assertEquals(Field.BUCKET, (lib.screen as Screen.Setup).focusField)
        assertTrue(fake.tested.isEmpty())
        assertTrue(pending.isEmpty())
    }

    @Test fun `S2 region deduite du point d'acces, https ajoute s'il manque`() {
        assertEquals("eu-central-003", good.deducedRegion())
        assertEquals("us-east-2", SourceForm(endpoint = "s3.us-east-2.amazonaws.com").deducedRegion())
        assertNull(SourceForm(endpoint = "https://minio.example.com").deducedRegion())
        assertEquals("https://s3.example.com", SourceForm(endpoint = " s3.example.com ").toConfig().endpoint)
        assertNull(good.toConfig().region)                         // vide : déduite par S3Config
    }

    @Test fun `S2 succes - enregistre puis grille, focus sur la 1re jaquette`() {
        fake.isos = listOf(iso("B.iso"), iso("a.iso"))
        lib.start(); fill(good); lib.submit()
        assertTrue((lib.screen as Screen.Setup).testing)
        assertNull(fake.saved)                                     // rien avant le test
        runAll()
        val g = lib.screen as Screen.Grid
        assertEquals(good.toConfig(), fake.saved)
        assertEquals(listOf("a", "B"), g.items.map { it.title })
        assertEquals(0, g.focusIndex); assertEquals(Focus.FIRST_COVER, g.focus)
    }

    @Test fun `S2 echec - message par type d'erreur, champs conserves, rien d'enregistre`() {
        val cases = listOf(
            S3Exception(S3Exception.Kind.CREDENTIALS, 403, "InvalidAccessKeyId", "x") to (Kind.CREDENTIALS to Field.KEY_ID),
            S3Exception(S3Exception.Kind.BUCKET_NOT_FOUND, 404, "NoSuchBucket", "x") to (Kind.BUCKET_NOT_FOUND to Field.BUCKET),
            S3Exception(S3Exception.Kind.NETWORK, null, null, "x") to (Kind.NETWORK to Field.ENDPOINT),
            S3Exception(S3Exception.Kind.OTHER, 500, "InternalError", "x") to (Kind.OTHER to Field.ENDPOINT),
        )
        for ((e, want) in cases) {
            fake.testError = e
            lib.start(); fill(good); lib.submit(); runAll()
            val s = lib.screen as Screen.Setup
            assertEquals(want.first, s.problem!!.kind)
            assertEquals(want.second, s.focusField)
            assertFalse(s.testing)
            assertEquals(good, s.form)
            assertNull(fake.saved)
            lib.back()
        }
        assertEquals("500 InternalError", CloudLibrary.problemOf(cases.last().first).code)   // « autre (code) »
    }

    // ---- S3 : grille ------------------------------------------------------------------------------------------

    @Test fun `S3 titres et tri - nom sans dossier ni extension, casse ignoree`() {
        val items = CloudLibrary.itemsOf(listOf(iso("Vol42/Z.ISO"), iso("dbz/b.iso"), iso("A.iso")))
        assertEquals(listOf("A", "b", "Z"), items.map { it.title })
    }

    @Test fun `S3 Retour - accueil, source enregistree - grille directement`() {
        configured(iso("A.iso"))
        lib.back()
        assertSame(Screen.Closed, lib.screen)
    }

    @Test fun `S3 jaquette - a cote, puis dossier par nom, puis par etiquette ou discId, sinon generee`() {
        val withCover = CloudLibrary.Item(iso("V18.iso", cover = true), "V18")
        val without = CloudLibrary.Item(iso("V42.iso"), "V42")
        val folder = mapOf("V42" to "nom.jpg", "DBZ_42" to "label.jpg", "d42" to "id.jpg")
        val lookups = ArrayList<Pair<String?, String?>>()
        fun inFolder(label: String?, id: String?): String? { lookups += label to id; return folder[id] ?: folder[label] }

        assertEquals(CloudLibrary.Cover(CloudLibrary.CoverSource.BESIDE, "beside"),
            CloudLibrary.chooseCover(withCover, null, { "beside" }, ::inFolder))
        assertTrue(lookups.isEmpty())                                   // à côté : le dossier n'est pas lu
        assertEquals(CloudLibrary.CoverSource.FOLDER_NAME, CloudLibrary.chooseCover(without, null, { null }, ::inFolder).source)
        val unknownName = without.copy(title = "autre")
        assertEquals(CloudLibrary.Cover(CloudLibrary.CoverSource.FOLDER_DISC, "id.jpg"),
            CloudLibrary.chooseCover(unknownName, "DBZ_42" to "d42", { null }, ::inFolder))
        assertEquals(CloudLibrary.Cover(CloudLibrary.CoverSource.GENERATED, null),
            CloudLibrary.chooseCover(unknownName, null, { null }, ::inFolder))   // jamais indexé : pas d'étiquette
        // image à côté illisible, dossier en erreur : étape suivante, jamais d'exception
        assertEquals(CloudLibrary.CoverSource.GENERATED,
            CloudLibrary.chooseCover(withCover, null, { throw IOException("x") }, { _, _ -> throw IOException("y") }).source)
    }

    // ---- S4 : ouvrir --------------------------------------------------------------------------------------------

    @Test fun `S4 ouverture - attente affichee apres 1 s seulement, etape publiee, puis lecture`() {
        configured(iso("A.iso"), iso("B.iso"))
        lib.open(1)
        val o = lib.screen as Screen.Opening
        assertEquals("B", o.item.title)
        assertFalse(o.waitShown(now + 999))
        assertTrue(o.waitShown(now + 1000))
        assertEquals(Focus.CANCEL, o.focus)
        runAll()
        val r = lib.screen as Screen.Ready
        lib.handedOff()
        val g = lib.screen as Screen.Grid
        assertEquals(1, g.focusIndex)                                   // retour du lecteur : focus sur l'ISO lu
        assertFalse((r.opened as Opened).closed)
    }

    @Test fun `S4 etape d'ouverture publiee pendant l'attente`() {
        configured(iso("A.iso"))
        val seen = ArrayList<CloudOpener.Step?>()
        lib.listener = { (it as? Screen.Opening)?.let { o -> seen += o.step } }
        lib.open(0); runAll()
        assertEquals(listOf(null, CloudOpener.Step.INDEXING), seen)
    }

    @Test fun `S4 Retour pendant l'attente - annule, aucune lecture, retour a la grille`() {
        configured(iso("A.iso"))
        val opened = Opened()
        fake.openResult = { opened }
        lib.open(0)
        lib.back()
        assertTrue(lib.screen is Screen.Grid)
        runAll()                                                        // l'ouverture finit (ou échoue) après le Retour
        assertTrue(lib.screen is Screen.Grid)
        assertTrue(fake.cancel!!.cancelled)
        // si l'ouverture avait abouti malgré tout, la lecture est fermée
        val late = Opened()
        fake.openResult = { late }
        val gen = ArrayList<() -> Unit>()
        val lib2 = CloudLibrary(fake, background = { gen += it }, post = { it() }, clock = { now })
        fake.isos = listOf(iso("A.iso")); lib2.start(); gen.removeAt(0)(); lib2.open(0)
        val job = gen.removeAt(0)
        fake.openResult = { late }
        lib2.back()
        // l'annulation est vue par le backend : l'ouverture lève CancelledException
        job()
        assertTrue(lib2.screen is Screen.Grid)
    }

    @Test fun `S4 ouverture aboutie apres un Retour - lecture fermee aussitot`() {
        configured(iso("A.iso"))
        val late = Opened()
        // backend qui ignore l'annulation
        val ignoring = object : CloudLibrary.Backend by fake {
            override fun open(config: S3Config, iso: CloudIso, cancel: Cancellation, progress: (CloudOpener.Step) -> Unit) = late
        }
        val jobs = ArrayList<() -> Unit>()
        val l = CloudLibrary(ignoring, background = { jobs += it }, post = { it() }, clock = { now })
        l.start(); jobs.removeAt(0)()
        l.open(0); l.back()
        jobs.removeAt(0)()
        assertTrue(late.closed)
        assertTrue(l.screen is Screen.Grid)
    }

    @Test fun `Q8 ISO chiffre - message de 1re ouverture longue, Continuer a le focus, puis lecture`() {
        configured(iso("A.iso"))
        fake.openResult = { Opened(encrypted = true) }
        lib.open(0); runAll()
        val n = lib.screen as Screen.EncryptedNotice
        assertEquals(Focus.CONTINUE, n.focus)
        lib.confirmEncrypted()
        assertTrue(lib.screen is Screen.Ready)
        // Retour sur le message : lecture fermée
        lib.handedOff(); lib.open(0); runAll()
        val o = (lib.screen as Screen.EncryptedNotice).opened as Opened
        lib.back()
        assertTrue(o.closed); assertTrue(lib.screen is Screen.Grid)
    }

    // ---- S6 : erreurs ---------------------------------------------------------------------------------------

    @Test fun `S6 liste illisible - message distinct, Modifier la source a le focus`() {
        val cases = mapOf(
            S3Exception(S3Exception.Kind.CREDENTIALS, 403, null, "x") to Kind.CREDENTIALS,
            S3Exception(S3Exception.Kind.BUCKET_NOT_FOUND, 404, "NoSuchBucket", "x") to Kind.BUCKET_NOT_FOUND,
            S3Exception(S3Exception.Kind.NETWORK, null, null, "x") to Kind.NETWORK,
            S3Exception(S3Exception.Kind.OTHER, 503, null, "x") to Kind.OTHER,
        )
        for ((e, kind) in cases) {
            fake.saved = good.toConfig(); fake.listError = e
            val l = CloudLibrary(fake, background = { it() }, post = { it() })
            l.start()
            val f = l.screen as Screen.Failure
            assertEquals(kind, f.problem.kind)
            assertEquals(Focus.EDIT_SOURCE, f.focus)
            l.editSource()
            assertTrue((l.screen as Screen.Setup).fromLibrary)
        }
    }

    @Test fun `S6 bucket sans iso - Aucune image ISO dans ce stockage`() {
        fake.saved = good.toConfig(); fake.isos = emptyList()
        lib.start(); runAll()
        assertEquals(Kind.EMPTY, (lib.screen as Screen.Failure).problem.kind)
    }

    @Test fun `S6 ISO qui n'est pas un DVD-Video - message puis retour a la liste`() {
        configured(iso("A.iso"), iso("N.iso"))
        fake.openError = NotDvdVideoException("pas de VIDEO_TS")
        lib.open(1); runAll()
        val g = lib.screen as Screen.Grid
        assertEquals(Kind.NOT_DVD, g.notice!!.kind)
        assertEquals(1, g.focusIndex)
        lib.back()                                                     // Retour ferme d'abord le message
        assertNull((lib.screen as Screen.Grid).notice)
    }

    @Test fun `S6 ouverture sans reseau - message reseau, Modifier la source`() {
        configured(iso("A.iso"))
        fake.openError = IOException("connexion", UnknownHostException("s3"))
        lib.open(0); runAll()
        assertEquals(Kind.NETWORK, (lib.screen as Screen.Failure).problem.kind)
        assertEquals(Kind.NETWORK, CloudLibrary.problemOf(IOException("source muette depuis 15 s (bloc 3)")).kind)
        assertEquals(Kind.OTHER, CloudLibrary.problemOf(IOException("taille 1 ≠ 2 : ISO remplacé ?")).kind)
        assertEquals(Kind.OTHER, CloudLibrary.problemOf(CancelledException()).kind)
    }

    @Test fun `erreur de lecture - plafond B2 nomme, autre cause visible sans URL ni signature`() {
        configured(iso("A.iso"))
        fake.openError = S3Client.readFailure(403, S3Client.codeOf("AccessDenied", "download bandwidth or transaction (Class B) cap exceeded"))
        lib.open(0); runAll()
        val p = (lib.screen as Screen.Failure).problem
        assertEquals(Kind.CAP_EXCEEDED, p.kind); assertEquals("DownloadCapExceeded", p.code)
        // avant : « IOException » seul ; la cause est maintenant affichée…
        assertEquals("IOException: taille 1 ≠ 2 : ISO remplacé ?", CloudLibrary.problemOf(IOException("taille 1 ≠ 2 : ISO remplacé ?")).code)
        // …sauf un message qui porte une URL présignée (FileNotFoundException de HttpURLConnection)
        val url = "https://s3.example/b/iso/A.iso?X-Amz-Credential=K%2F1&X-Amz-Signature=abc"
        assertEquals("FileNotFoundException", CloudLibrary.problemOf(java.io.FileNotFoundException(url)).code)
        assertEquals("IOException", CloudLibrary.describe(IOException("")))
    }

    @Test fun `S7 reseau perdu pendant la lecture - retour a la grille avec le message reseau`() {
        configured(iso("A.iso"), iso("B.iso"))
        lib.open(1); runAll(); lib.handedOff()
        lib.playbackEnded(networkLost = true)
        val g = lib.screen as Screen.Grid
        assertEquals(Kind.NETWORK_LOST, g.notice!!.kind); assertEquals(1, g.focusIndex)
        lib.dismissNotice()
        lib.open(0); runAll(); lib.handedOff(); lib.playbackEnded(networkLost = false)
        assertNull((lib.screen as Screen.Grid).notice)
    }
}
