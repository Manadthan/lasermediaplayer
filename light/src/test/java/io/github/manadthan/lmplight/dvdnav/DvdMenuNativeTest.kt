package io.github.manadthan.lmplight.dvdnav

import io.github.manadthan.lmplight.core.RangeFetcher
import io.github.manadthan.lmplight.mpeg2.Mpeg2Native
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * FEAT-031a A1/A2 — tests JVM sur la bibliothèque hôte `liblmplight.so` (`libdvdread 6.1.3` + `libdvdnav 6.1.1`)
 * avec le vrai ISO Vol. 18 : menu racine ≤ 2 s, boutons non vides, activation → titre du catalogue, ≤ 15 Mo lus,
 * 0 fuite native sur 5 cycles ouvrir/fermer.
 */
class DvdMenuNativeTest {

    private fun vol18Iso(): File {
        val prop = System.getProperty("light.iso")
        if (!prop.isNullOrBlank()) return File(prop)
        val mediaDir = System.getenv("MEDIA_DIR") ?: "${System.getProperty("user.home")}/lab-media"
        return File(mediaDir, "dvd/DBZ_Vol18.iso")
    }

    private fun fileFetcher(file: File): Pair<RangeFetcher, AutoCloseable> {
        val raf = RandomAccessFile(file, "r")
        val ch = raf.channel
        val f = RangeFetcher { pos, len, sink ->
            val avail = (file.length() - pos).coerceAtLeast(0L)
            var rem = minOf(len, avail)
            val arr = ByteArray(65536)
            var cur = pos
            while (rem > 0L) {
                val want = minOf(rem, arr.size.toLong()).toInt()
                val bb = ByteBuffer.wrap(arr, 0, want)
                var got = 0
                while (got < want) {
                    val n = ch.read(bb, cur + got)
                    if (n <= 0) break
                    got += n
                }
                if (got <= 0) break
                sink(arr, 0, got)
                cur += got
                rem -= got
            }
        }
        return f to raf
    }

    /** A1 — Vol. 18 réel : ouverture sans erreur, menu racine ≤ 2 s, boutons non vides, activation → titre catalogue. */
    @Test fun a1Vol18RootMenuButtonsAndTitleHandoff() {
        assumeTrue("liblmplight.so hôte absente", DvdNavNative.available)
        val iso = vol18Iso()
        assumeTrue("ISO Vol. 18 absent : $iso", iso.isFile)
        assertTrue(DvdNavNative.version().contains("libdvdnav"))

        val (fetcher, closeable) = fileFetcher(iso)
        closeable.use {
            val reader = BlockCachedReader(fetcher, iso.length())
            val menuReady = CountDownLatch(1)
            val titleLatch = CountDownLatch(1)
            val frames = AtomicInteger(0)
            val entered = AtomicReference<Pair<Int, Int>?>(null)
            val err = AtomicReference<String?>(null)
            val t0 = System.nanoTime()
            var menuMs = -1L

            val session = DvdMenuSession(
                reader = reader,
                onFrame = { _, w, h ->
                    if (w > 0 && h > 0) frames.incrementAndGet()
                },
                onButtons = { btns, _ ->
                    if (btns.isNotEmpty() && menuReady.count > 0) {
                        menuMs = (System.nanoTime() - t0) / 1_000_000L
                        menuReady.countDown()
                    }
                },
                onTitleEntered = { title, part ->
                    entered.set(title to part)
                    titleLatch.countDown()
                },
                onError = { err.set(it) },
                playPreMenuIntros = false,
                pacePlayback = false,
            )
            session.start()
            try {
                assertTrue("menu racine atteint en ≤ 2 s (err=${err.get()})", menuReady.await(2500, TimeUnit.MILLISECONDS))
                assertTrue("temps menu racine ≤ 2000 ms (mesuré ${menuMs} ms)", menuMs <= 2000L)
                val btns = session.buttons
                assertTrue("liste de boutons non vide (${btns.size})", btns.isNotEmpty())
                // A2 contrôle volume : ≤ 15 Mo lus avant le 1er affichage du menu
                val bytesBeforeMenu = reader.fetchedBytes.get()
                assertTrue(
                    "octets lus avant 1er menu ≤ 15 Mo (mesuré ${bytesBeforeMenu shr 20} Mo, ${reader.fetchCount.get()} requêtes)",
                    bytesBeforeMenu <= 15L * 1024 * 1024,
                )
                // Un clic hors bouton ne doit pas quitter le menu
                session.tap(0, 0)
                // Active le 1er bouton (Play All ou épisode 103 selon le menu Vol. 18)
                session.activateButton(btns.first().id)
                assertTrue("bascule vers un titre après clic bouton", titleLatch.await(3000, TimeUnit.MILLISECONDS))
                val (title, _) = entered.get()!!
                assertTrue("titre DVD valide (1..8), obtenu $title", title in 1..8)
            } finally {
                session.close()
            }
            assertEquals("0 session libdvdnav ouverte après close()", 0, DvdNavNative.nativeOpenCount())
        }
    }

    /**
     * FEAT-062 — vrais menus d'un disque aux boutons invisibles avant les bandes-annonces (ISO creuse, séquences raccourcies, hors Git) :
     * même si une bande-annonce compte comme titre principal, le menu s'affiche et rien ne part dans le lecteur sans un choix.
     */
    @Test fun feat062HiddenButtonsBeforeTrailers() {
        assumeTrue("liblmplight.so hôte absente", DvdNavNative.available)
        val iso = File(System.getenv("MEDIA_DIR") ?: "${System.getProperty("user.home")}/lab-media", "us/DRAGON_BOX_S1_D1.menus.iso")
        assumeTrue("menus du disque US absents", iso.isFile)
        for (mains in listOf((25..26).toSet(), (3..26).toSet())) {
            val (fetcher, closeable) = fileFetcher(iso)
            closeable.use {
                val menu = CountDownLatch(1); val title = CountDownLatch(1)
                val entered = AtomicReference<Pair<Int, Int>?>(null)
                val s = DvdMenuSession(BlockCachedReader(fetcher, iso.length()), onButtons = { b, _ -> if (b.size == 3) menu.countDown() },
                    shouldHandoffToEpisode = { t, _ -> t in mains }, onTitleEntered = { t, p -> entered.set(t to p); title.countDown() }, pacePlayback = false)
                s.start()
                try {
                    assertTrue("menu affiché ($mains)", menu.await(5, TimeUnit.SECONDS))
                    assertEquals("rien ne s'ouvre sans choix", null, entered.get())
                    s.activateButton(1)
                    assertTrue(title.await(5, TimeUnit.SECONDS)); assertEquals(25 to 1, entered.get())
                } finally { s.close() }
            }
        }
    }

    /** A2 — 5 cycles ouvrir/fermer sur Vol. 18 : 0 session restante et 0 fuite mémoire native significative. */
    @Test fun a2FiveOpenCloseCyclesNoNativeLeak() {
        assumeTrue("liblmplight.so hôte absente", DvdNavNative.available)
        val iso = vol18Iso()
        assumeTrue("ISO Vol. 18 absent : $iso", iso.isFile)

        val (fetcher, closeable) = fileFetcher(iso)
        closeable.use {
            val reader = BlockCachedReader(fetcher, iso.length())
            try {
                // 1er cycle d'échauffement
                val err = arrayOfNulls<String>(1)
                val h0 = DvdNavNative.nativeOpen(reader, err)
                assertTrue("nativeOpen failed: ${err[0]}", h0 != 0L)
                DvdNavNative.nativeClose(h0)
                val memBefore = Mpeg2Native.nativeMallocBytes()

                repeat(5) {
                    val h = DvdNavNative.nativeOpen(reader, null)
                    assertTrue("handle != 0 au cycle $it", h != 0L)
                    val buf = ByteArray(2048)
                    val meta = IntArray(6)
                    repeat(20) { DvdNavNative.nativeNextBlock(h, buf, meta) }
                    DvdNavNative.nativeClose(h)
                }
                assertEquals("0 session libdvdnav ouverte après 5 cycles", 0, DvdNavNative.nativeOpenCount())
                val memAfter = Mpeg2Native.nativeMallocBytes()
                if (memBefore >= 0L && memAfter >= 0L) {
                    val deltaKb = (memAfter - memBefore) / 1024L
                    assertTrue("fuite mémoire native ≤ 4096 Kio sur 5 cycles (mesuré ${deltaKb} Kio)", deltaKb <= 4096L)
                }
            } finally {
                reader.close()
            }
        }
    }

    /** Régression : annonces d'avant-menu jouées (images décodées avant le menu) puis arrivée automatique au menu racine. */
    @Test fun a3Vol18PreMenuAnnouncementsThenRootMenu() {
        assumeTrue("liblmplight.so hôte absente", DvdNavNative.available)
        val iso = vol18Iso()
        assumeTrue("ISO Vol. 18 absent : $iso", iso.isFile)

        val (fetcher, closeable) = fileFetcher(iso)
        closeable.use {
            val reader = BlockCachedReader(fetcher, iso.length())
            val menuReady = CountDownLatch(1)
            val titleLatch = CountDownLatch(1)
            val preMenuFrames = AtomicInteger(0)
            val totalFrames = AtomicInteger(0)
            val entered = AtomicReference<Pair<Int, Int>?>(null)
            val err = AtomicReference<String?>(null)

            val session = DvdMenuSession(
                reader = reader,
                onFrame = { _, w, h ->
                    if (w > 0 && h > 0) {
                        totalFrames.incrementAndGet()
                        if (menuReady.count > 0) preMenuFrames.incrementAndGet()
                    }
                },
                onButtons = { btns, _ ->
                    if (btns.isNotEmpty()) menuReady.countDown()
                },
                onTitleEntered = { title, part ->
                    entered.set(title to part)
                    titleLatch.countDown()
                },
                onError = { err.set(it) },
                playPreMenuIntros = true,
                pacePlayback = false,
            )
            session.start()
            try {
                assertTrue("menu racine atteint après les annonces (err=${err.get()})", menuReady.await(15, TimeUnit.SECONDS))
                assertTrue("annonces d'avant-menu décodées (${preMenuFrames.get()} images)", preMenuFrames.get() >= 50)
                val btns = session.buttons
                assertTrue("boutons du menu racine présents (${btns.size})", btns.isNotEmpty())
                // Un clic hors bouton ne doit pas quitter le menu
                session.tap(0, 0)
                // Un clic tactile au centre du bouton 1 active bien le bouton via dvdnav_mouse_activate
                val b0 = btns.first()
                session.tap((b0.x1 + b0.x2) / 2, (b0.y1 + b0.y2) / 2)
                assertTrue("bascule vers un titre après clic tactile sur bouton #${b0.id}", titleLatch.await(3000, TimeUnit.MILLISECONDS))
                val (title, _) = entered.get()!!
                assertTrue("titre DVD valide (1..8), obtenu $title", title in 1..8)
            } finally {
                session.close()
            }
            assertEquals("0 session libdvdnav ouverte après close()", 0, DvdNavNative.nativeOpenCount())
        }
    }

    /**
     * Régression Tab S3 (APK 314) : menu principal (3 boutons) → clic bouton #3 (sous-menu Épisodes, image fixe
     * 5 boutons) → vérifie que l'image vidéo du sous-menu est bien affichée puis qu'un clic sur un épisode bascule
     * bien vers le titre attendu (sans saut prématuré vers DVDNAV_STOP).
     */
    @Test fun a4Vol18RootToEpisodesMenuStillFrameAndEpisodeTap() {
        assumeTrue("liblmplight.so hôte absente", DvdNavNative.available)
        val iso = vol18Iso()
        assumeTrue("ISO Vol. 18 absent : $iso", iso.isFile)

        val (fetcher, closeable) = fileFetcher(iso)
        closeable.use {
            val reader = BlockCachedReader(fetcher, iso.length())
            val rootReady = CountDownLatch(1)
            val epMenuReady = CountDownLatch(1)
            val epMenuFrame = CountDownLatch(1)
            val titleLatch = CountDownLatch(1)
            val framesBeforeClick3 = AtomicInteger(0)
            val framesAfterClick3 = AtomicInteger(0)
            val clicked3 = AtomicBoolean(false)
            val entered = AtomicReference<Pair<Int, Int>?>(null)
            val err = AtomicReference<String?>(null)

            val session = DvdMenuSession(
                reader = reader,
                onFrame = { _, w, h ->
                    if (w > 0 && h > 0) {
                        if (clicked3.get()) {
                            framesAfterClick3.incrementAndGet()
                            epMenuFrame.countDown()
                        } else {
                            framesBeforeClick3.incrementAndGet()
                        }
                    }
                },
                onButtons = { btns, _ ->
                    if (btns.size == 3 && rootReady.count > 0) rootReady.countDown()
                    if (clicked3.get() && btns.size >= 4 && epMenuReady.count > 0) epMenuReady.countDown()
                },
                onTitleEntered = { title, part ->
                    entered.set(title to part)
                    titleLatch.countDown()
                },
                onError = { err.set(it) },
                playPreMenuIntros = false,
                pacePlayback = false,
            )
            session.start()
            try {
                assertTrue("menu racine atteint (err=${err.get()})", rootReady.await(5, TimeUnit.SECONDS))
                val rootBtns = session.buttons
                assertEquals("3 boutons sur le menu racine Vol. 18", 3, rootBtns.size)
                val b3 = rootBtns[2]
                clicked3.set(true)
                session.tap((b3.x1 + b3.x2) / 2, (b3.y1 + b3.y2) / 2)
                assertTrue("sous-menu épisodes atteint (err=${err.get()})", epMenuReady.await(5, TimeUnit.SECONDS))
                assertTrue(
                    "image vidéo du sous-menu épisodes décodée et affichée (${framesAfterClick3.get()})",
                    epMenuFrame.await(3, TimeUnit.SECONDS) && framesAfterClick3.get() >= 1,
                )
                val epBtns = session.buttons
                assertTrue("≥ 4 boutons sur le sous-menu épisodes (${epBtns.size})", epBtns.size >= 4)
                val ep2 = epBtns[1]
                session.tap((ep2.x1 + ep2.x2) / 2, (ep2.y1 + ep2.y2) / 2)
                assertTrue(
                    "bascule vers un titre après clic épisode #2 (err=${err.get()})",
                    titleLatch.await(3, TimeUnit.SECONDS),
                )
                val (title, _) = entered.get()!!
                assertTrue("titre d'épisode valide (1..8), obtenu $title", title in 1..8)
            } finally {
                session.close()
            }
            assertEquals("0 session libdvdnav ouverte après close()", 0, DvdNavNative.nativeOpenCount())
        }
    }

    /** Régression fluidité annonces : prélecture parallèle multi-blocs en lecture séquentielle, zéro spéculation en accès aléatoire. */
    @Test fun a5BlockCachedReaderParallelPrefetch() {
        val blockSize = 64 * 1024
        val totalSize = 16L * blockSize
        val rttMs = 60L
        val fetcher = RangeFetcher { pos, len, sink ->
            Thread.sleep(rttMs)
            val data = ByteArray(len.toInt()) { ((pos + it) and 0xFF).toByte() }
            sink(data, 0, data.size)
        }
        val reader = BlockCachedReader(fetcher, totalSize, blockSize = blockSize, maxBlocks = 16, prefetchAhead = 4, workers = 3)
        reader.use {
            val dst = ByteArray(blockSize)
            // 1er accès aléatoire : 1 seule requête HTTP (aucune prélecture spéculative)
            assertEquals(blockSize, it.readAt(0L, dst, blockSize))
            Thread.sleep(20)
            assertEquals("pas de prélecture sur accès isolé", 1L, it.fetchCount.get())

            // Lecture séquentielle de 8 blocs (512 Kio) : 3 travailleurs en parallèle -> bien plus rapide que 8 × 60 ms
            val t0 = System.nanoTime()
            for (i in 1..8) {
                assertEquals(blockSize, it.readAt(i.toLong() * blockSize, dst, blockSize))
            }
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            assertTrue(
                "prélecture parallèle plus rapide que séquentiel pur (mesuré ${elapsedMs} ms vs ${8 * rttMs} ms)",
                elapsedMs < 8 * rttMs,
            )
        }
    }

    /** FEAT-091 A2 : un bloc réseau en erreur transitoire est retenté et journalisé via onWarn au lieu de tuer la session. */
    @Test fun feat091BlockCachedReaderRetriesTransientError() {
        val blockSize = 4096
        val totalSize = 2L * blockSize
        val attempts = java.util.concurrent.atomic.AtomicInteger(0)
        val warnings = java.util.Collections.synchronizedList(ArrayList<String>())
        val fetcher = RangeFetcher { pos, len, sink ->
            if (attempts.incrementAndGet() == 1) throw java.io.IOException("coupure réseau simulée")
            val data = ByteArray(len.toInt()) { ((pos + it) and 0xFF).toByte() }
            sink(data, 0, data.size)
        }
        val reader = BlockCachedReader(
            fetcher = fetcher,
            totalSize = totalSize,
            blockSize = blockSize,
            maxBlocks = 4,
            prefetchAhead = 1,
            workers = 1,
            retries = 2,
            retryDelayMs = 10L,
            onWarn = { warnings += it },
        )
        reader.use {
            val dst = ByteArray(blockSize)
            val got = it.readAt(0L, dst, blockSize)
            assertEquals("lecture réussie après réessai", blockSize, got)
            assertEquals("au moins 2 tentatives effectuées", 2, attempts.get())
            assertTrue("avertissement journalisé via onWarn", warnings.any { w -> w.contains("bloc 0") })
        }
    }

    /** FEAT-092 A1 : close(waitMs = 0L) ne bloque pas le fil appelant même si le lecteur réseau est lent. */
    @Test fun feat092CloseAsyncDoesNotBlockCallingThread() {
        val slowReader = object : DvdNavReader, AutoCloseable {
            @Volatile var closed = false
            override fun readAt(offset: Long, dst: ByteArray, len: Int): Int {
                // Simule une requête HTTP lente de 1,5 s
                val deadline = System.nanoTime() + 1_500_000_000L
                while (!closed && System.nanoTime() < deadline) {
                    runCatching { Thread.sleep(20) }
                }
                return 0
            }
            override fun close() { closed = true }
        }
        val session = DvdMenuSession(slowReader)
        session.start()
        Thread.sleep(30)
        val t0 = System.nanoTime()
        session.close(waitMs = 0L)
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        assertTrue("close(0) doit rendre la main en < 100 ms (mesuré ${elapsedMs} ms)", elapsedMs < 100L)
        // Laisser le fil de fond finir proprement
        Thread.sleep(80)
    }
}
