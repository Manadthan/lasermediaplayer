package io.github.manadthan.lmpplus.library

import io.github.manadthan.lmpplus.library.CloudLibrary.Focus
import io.github.manadthan.lmpplus.library.CloudLibrary.Problem.Kind
import io.github.manadthan.lmpplus.library.CloudLibrary.Screen
import io.github.manadthan.lmpplus.library.CloudLibrary.SourceKind
import io.github.manadthan.lmpplus.stream.Cancellation
import io.github.manadthan.lmpplus.stream.CloudIso
import io.github.manadthan.lmpplus.stream.CloudObject
import io.github.manadthan.lmpplus.stream.CloudOpener
import io.github.manadthan.lmpplus.stream.DriveConfig
import io.github.manadthan.lmpplus.stream.DriveException
import io.github.manadthan.lmpplus.stream.S3Config
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-006b S1, S3 (Q3 : choix de la source au lancement), S4, S5 — bibliothèque à deux sources, hors Compose. */
class CloudLibraryDriveTest {
    private fun s3iso(name: String, size: Long = 7_000_000_000) = CloudIso(CloudObject("lib/$name", size, "e-$name"), name, null, null)
    private fun driso(name: String, size: Long = 7_000_000_000) = CloudIso(CloudObject("drv-$name", size, "md5-$name"), name, null, null)

    private class Opened(val from: String) : CloudLibrary.Opened {
        override val encrypted = false
        override fun close() {}
    }

    private class Fake : CloudLibrary.Backend, CloudLibrary.DriveBackend {
        var s3: S3Config? = null
        var s3Isos = listOf<CloudIso>()
        var driveSaved: DriveConfig? = null
        var driveIsos = listOf<CloudIso>()
        var driveError: Throwable? = null
        var driveTestError: Throwable? = null
        val discIds = HashMap<String, String>()
        val opened = ArrayList<String>()
        override val drive: CloudLibrary.DriveBackend get() = this
        override fun loadSource() = s3
        override fun saveSource(config: S3Config) { s3 = config }
        override fun test(config: S3Config) {}
        override fun list(config: S3Config) = s3Isos
        override fun open(config: S3Config, iso: CloudIso, cancel: Cancellation, progress: (CloudOpener.Step) -> Unit): CloudLibrary.Opened =
            Opened("s3:${iso.key}").also { opened += it.from }
        override fun discIdOf(kind: CloudLibrary.SourceKind, iso: CloudIso) = discIds[iso.key]
        override fun loadDrive() = driveSaved
        override fun saveDrive(config: DriveConfig?) { driveSaved = config }
        override fun test(config: DriveConfig) { driveTestError?.let { throw it } }
        override fun list(config: DriveConfig): List<CloudIso> { driveError?.let { throw it }; return driveIsos }
        override fun open(config: DriveConfig, iso: CloudIso, cancel: Cancellation, progress: (CloudOpener.Step) -> Unit): CloudLibrary.Opened {
            driveError?.let { throw it }
            return Opened("drive:${iso.key}").also { opened += it.from }
        }
    }

    private val fake = Fake()
    private val pending = ArrayList<() -> Unit>()
    private val lib = CloudLibrary(fake, background = { pending += it }, post = { it() })
    private fun runAll() { while (pending.isNotEmpty()) pending.removeAt(0)() }
    private val s3config = SourceForm("https://s3.eu-central-003.backblazeb2.com", "", "bucket-1", "", "key", "secret").toConfig()

    @Test fun `S1 1re connexion Drive - onglet Google Drive, dossier, grille, rien enregistre si le test echoue`() {
        lib.start()
        assertTrue(lib.screen is Screen.Setup)
        lib.chooseKind(SourceKind.DRIVE)
        var d = lib.screen as Screen.DriveSetup
        assertEquals("", d.folder); assertEquals(Focus.SUBMIT, d.focus); assertFalse(d.saved)
        lib.editFolder("Films/Absent")
        fake.driveTestError = DriveException(DriveException.Kind.NOT_FOUND, 404, "notFound", "dossier introuvable")
        lib.submitDrive(); runAll()
        d = lib.screen as Screen.DriveSetup
        assertEquals(Kind.FOLDER_NOT_FOUND, d.problem!!.kind); assertNull(fake.driveSaved)
        // connexion Google refusée / annulée par l'utilisateur
        lib.googleSignInFailed("12501")
        assertEquals(Focus.RECONNECT, (lib.screen as Screen.DriveSetup).focus)
        fake.driveTestError = null
        fake.driveIsos = listOf(driso("B.iso"), driso("A.iso"))
        lib.editFolder("Films/DVD")
        lib.googleConnected(); runAll()                                     // connexion réussie → test, enregistrement
        val g = lib.screen as Screen.Grid
        assertEquals(DriveConfig("Films/DVD"), fake.driveSaved)
        assertEquals(listOf("A", "B"), g.items.map { it.title }); assertEquals(Focus.FIRST_COVER, g.focus)
        assertEquals(SourceKind.DRIVE, g.items[0].kind)
        lib.open(0); runAll()
        assertEquals(listOf("drive:drv-A.iso"), fake.opened)               // S2 : directement, sans choix
        // retour à l'onglet S3 : le formulaire vide ; Retour → la grille
        lib.handedOff(); lib.editSource()
        assertTrue(lib.screen is Screen.DriveSetup)
        lib.chooseKind(SourceKind.S3)
        assertTrue((lib.screen as Screen.Setup).fromLibrary)
        lib.back()
        assertTrue(lib.screen is Screen.Grid)
    }

    @Test fun `S3 Q3 deux sources - une jaquette par DVD, choix de la source au lancement, focus sur la derniere choisie`() {
        fake.s3 = s3config; fake.driveSaved = DriveConfig("")
        fake.s3Isos = listOf(s3iso("DBZ_Vol18.iso"), s3iso("Seul S3.iso", 5), s3iso("Vol 19.iso", 9))
        fake.driveIsos = listOf(driso("DBZ Vol18.iso"), driso("Seul Drive.iso", 6), driso("Autre 19.iso", 9))
        fake.discIds["lib/Vol 19.iso"] = "ID19"; fake.discIds["drv-Autre 19.iso"] = "ID19"   // indexés : même discId
        lib.start(); runAll()
        val g = lib.screen as Screen.Grid
        assertEquals(listOf("DBZ_Vol18", "Seul Drive", "Seul S3", "Vol 19"), g.items.map { it.title })
        assertEquals(listOf(SourceKind.S3, SourceKind.DRIVE), g.items[0].copies.map { it.kind })
        assertEquals(2, g.items[3].copies.size)                             // titres différents, même discId
        assertNull(g.notice)

        lib.open(0)
        var c = lib.screen as Screen.ChooseSource
        assertEquals(Focus.SOURCE_S3, c.focus)                              // S3 par défaut
        lib.back()
        assertTrue(lib.screen is Screen.Grid); assertTrue(fake.opened.isEmpty())
        lib.open(0); lib.chooseSource(SourceKind.DRIVE); runAll()
        assertEquals("drive:drv-DBZ Vol18.iso", fake.opened.last())
        lib.handedOff()
        lib.open(3)
        c = lib.screen as Screen.ChooseSource
        assertEquals(Focus.SOURCE_DRIVE, c.focus)                           // la dernière source choisie
        lib.chooseSource(SourceKind.S3); runAll()
        assertEquals("s3:lib/Vol 19.iso", fake.opened.last())
        lib.handedOff()
        lib.open(2); runAll()                                               // une seule source : pas de choix
        assertEquals("s3:lib/Seul S3.iso", fake.opened.last())
    }

    @Test fun `S3 meme taille mais titres differents sans discId - deux jaquettes`() {
        val merged = CloudLibrary.merge(
            CloudLibrary.itemsOf(listOf(s3iso("Vol 18.iso", 100))),
            CloudLibrary.itemsOf(listOf(driso("Vol 20.iso", 100), driso("vol-18.ISO", 100)), SourceKind.DRIVE),
        )
        assertEquals(listOf(2, 1), merged.map { it.copies.size })
    }

    @Test fun `S4 acces Google retire - grille S3 intacte avec message, Se reconnecter relit la liste`() {
        fake.s3 = s3config; fake.driveSaved = DriveConfig("")
        fake.s3Isos = listOf(s3iso("A.iso")); fake.driveIsos = listOf(driso("B.iso"))
        fake.driveError = DriveException(DriveException.Kind.AUTH, 401, "authError", "HTTP 401")
        lib.start(); runAll()
        val g = lib.screen as Screen.Grid
        assertEquals(listOf("A"), g.items.map { it.title })
        assertEquals(Kind.GOOGLE_AUTH, g.notice!!.kind)
        fake.driveError = null
        lib.googleConnected(); runAll()
        assertEquals(listOf("A", "B"), (lib.screen as Screen.Grid).items.map { it.title })
        assertNull((lib.screen as Screen.Grid).notice)
        assertEquals(s3config, fake.s3)                                     // aucune autre source touchée

        // Drive seul, accès retiré à l'ouverture : message, focus sur « Se reconnecter »
        fake.driveError = DriveException(DriveException.Kind.AUTH, 401, "authError", "HTTP 401")
        lib.open(1); runAll()
        val f = lib.screen as Screen.Failure
        assertEquals(Kind.GOOGLE_AUTH, f.problem.kind); assertEquals(Focus.RECONNECT, f.focus)
    }

    @Test fun `S5 quota Drive - message distinct du reseau, retirer Google Drive garde S3`() {
        fake.driveSaved = DriveConfig("")
        fake.driveError = DriveException(DriveException.Kind.QUOTA, 403, "downloadQuotaExceeded", "HTTP 403")
        lib.start(); runAll()
        val f = lib.screen as Screen.Failure
        assertEquals(Kind.DRIVE_QUOTA, f.problem.kind); assertEquals("downloadQuotaExceeded", f.problem.code)
        assertEquals(Focus.EDIT_SOURCE, f.focus)

        fake.s3 = s3config; fake.s3Isos = listOf(s3iso("A.iso")); fake.driveError = null
        lib.start(); runAll()
        lib.editSource(); lib.chooseKind(SourceKind.DRIVE)
        assertTrue((lib.screen as Screen.DriveSetup).saved)
        lib.removeDrive(); runAll()
        assertNull(fake.driveSaved)
        assertEquals(listOf("A"), (lib.screen as Screen.Grid).items.map { it.title })
        // sans S3 ni Drive : retour à l'écran Source
        lib.editSource(); lib.chooseKind(SourceKind.DRIVE)
        assertSame(null, fake.driveSaved)
    }
}
