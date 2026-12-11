package io.github.manadthan.lmpplus.library

import io.github.manadthan.lmpplus.stream.CloudFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** FEAT-016 — tests JVM d'[OfflineStore] : partiels, reprise, purge sélective, pistes de catalogues génériques. */
class OfflineStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test fun `writePartial et readPartial calculent le pourcentage exact et disparaissent après finalisation`() {
        val root = tmp.newFolder("offline")
        val dir = File(root, "abc123").apply { mkdirs() }
        val part = File(dir, "Vol18.iso.part").apply { writeBytes(ByteArray(2500)) }
        OfflineStore.writePartial(dir, "iso/Vol18.iso", "DBZ Vol 18", part.name, 10_000L)

        val partial = OfflineStore.readPartial(dir)
        assertNotNull(partial)
        assertEquals("iso/Vol18.iso", partial!!.isoKey)
        assertEquals("DBZ Vol 18", partial.title)
        assertEquals(2500L, partial.bytesDone)
        assertEquals(10_000L, partial.bytesTotal)
        assertEquals(25, partial.percent)

        // Finalisation : meta.tsv écrit + clearPartialMeta -> n'apparaît plus comme partiel
        File(dir, OfflineStore.META_FILE).writeText("isoKey\tiso/Vol18.iso\n")
        OfflineStore.clearPartialMeta(dir)
        assertNull(OfflineStore.readPartial(dir))
        assertFalse(File(dir, OfflineStore.PARTIAL_FILE).exists())
    }

    @Test fun `purgePartials supprime les partiels et orphelins sans toucher aux volumes complets`() {
        val root = tmp.newFolder("offline")

        // 1. Volume complet
        val complete = File(root, "complete1").apply { mkdirs() }
        File(complete, "Vol01.iso").writeBytes(ByteArray(1000))
        File(complete, OfflineStore.META_FILE).writeText("isoKey\tiso/Vol01.iso\n")

        // 2. Téléchargement partiel déclaré
        val partial1 = File(root, "part1").apply { mkdirs() }
        File(partial1, "Vol02.iso.part").writeBytes(ByteArray(4000))
        OfflineStore.writePartial(partial1, "iso/Vol02.iso", "Vol 02", "Vol02.iso.part", 8000L)

        // 3. Partiel orphelin (.iso.part sans partial.tsv)
        val orphan = File(root, "orphan1").apply { mkdirs() }
        File(orphan, "Vol03.iso.part").writeBytes(ByteArray(2000))

        val listed = OfflineStore.listPartials(listOf(root))
        assertEquals(2, listed.size)
        assertTrue(OfflineStore.partialBytes(listOf(root)) >= 6000L)

        // deletePartial refuse de supprimer un volume complet
        assertFalse(OfflineStore.deletePartial(listOf(root), "complete1"))
        assertTrue(complete.exists())

        // purgePartials avec skipIds protège un téléchargement actif
        val purged = OfflineStore.purgePartials(listOf(root), skipIds = setOf("part1"))
        assertEquals(1, purged)
        assertFalse(orphan.exists())
        assertTrue(partial1.exists())
        assertTrue(complete.exists())

        // purgePartials sans skipIds supprime le partiel restant mais garde le complet
        assertEquals(1, OfflineStore.purgePartials(listOf(root)))
        assertFalse(partial1.exists())
        assertTrue(complete.exists())
        assertEquals(0, OfflineStore.listPartials(listOf(root)).size)
    }

    @Test fun `catalogAudioTargets apparie les pistes audio d'un catalogue générique par chemin ou nom`() {
        val cloud = listOf(
            CloudFile(key = "k1", path = "Akira/Akira_VF.flac", size = 50_000, etag = "e1"),
            CloudFile(key = "k2", path = "Other/Bonus.flac", size = 10_000, etag = "e2"),
            CloudFile(key = "k3", path = "FR/SaintSeiya_01_VF.flac", size = 40_000, etag = "e3"),
        )
        val targets = OfflineStore.catalogAudioTargets(
            audioFiles = listOf("Akira/Akira_VF.flac", "SaintSeiya_01_VF.flac", "SaintSeiya_01_VF.flac", "Absent.flac"),
            cloudFiles = cloud,
        )
        assertEquals(listOf("k1", "k3"), targets.map { it.key })
    }
}
