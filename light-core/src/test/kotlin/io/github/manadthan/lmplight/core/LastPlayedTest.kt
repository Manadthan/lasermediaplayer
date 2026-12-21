package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.CloudIso
import io.github.manadthan.lmpplus.stream.CloudObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** FEAT-039 A1 / S4 / S6 — tests unitaires de `LastPlayedStore` (carte « Reprendre la lecture » en 1 tap). */
class LastPlayedTest {

    private class MapStore : KeyValueStore {
        private val map = HashMap<String, String>()
        override fun get(key: String): String? = map[key]
        override fun put(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
    }

    @Test
    fun feat039A1SaveLoadAndMatchAvailableIso() {
        val store = LastPlayedStore(MapStore())
        val item = LastPlayed(
            isoKey = "iso-18",
            isoName = "DRAGONBALL_Z_18.iso",
            volume = 18,
            discId = "disc-18",
            episode = 103,
            title = "Épisode 103",
            positionMs = 600_000L,
            durationMs = 1_200_000L,
            trackId = "fr_vf",
            updatedAtMs = 1_700_000_000_000L,
        )
        store.save(item)
        val loaded = store.get()
        assertEquals(item, loaded)
        assertEquals(0.5f, loaded!!.progressFraction, 0.001f)
        assertEquals("Vol. 18 · Épisode 103 · 10:00 / 20:00", loaded.subtitle)

        val iso18 = CloudIso(CloudObject("iso-18", 7_000_000_000L, null), "DRAGONBALL_Z_18.iso", null, null)
        val iso21 = CloudIso(CloudObject("iso-21", 7_000_000_000L, null), "DRAGONBALL_Z_21.iso", null, null)

        // ISO présent → match trouvé
        assertEquals(item to iso18, store.match(listOf(iso21, iso18)))
        // S6 : ISO absent → masqué proprement (null)
        assertNull(store.match(listOf(iso21)))
    }

    @Test
    fun feat039A1IgnoresTooEarlyPositionAndCorruptData() {
        val backing = MapStore()
        val store = LastPlayedStore(backing)
        store.save(
            LastPlayed("iso-18", "Vol18.iso", 18, "d", 103, "Épisode 103", 5_000L, 1_200_000L, null, 1L)
        )
        assertNull(store.get())
        backing.put(LastPlayedStore.KEY, "corrupt")
        assertNull(store.get())
    }
}
