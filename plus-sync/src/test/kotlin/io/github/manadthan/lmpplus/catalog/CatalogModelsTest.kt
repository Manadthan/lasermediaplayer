package io.github.manadthan.lmpplus.catalog

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class CatalogModelsTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun parsesMultiFlacCatalogAndResolvesDiscAndEpisodes() {
        val raw = """
            {
              "schema_version": 1,
              "discs": [
                {
                  "disc_id": "abc123",
                  "volume_id": "DRAGON_BALL_Z_1",
                  "volume_number": 1,
                  "episodes": [
                    {
                      "episode": 1,
                      "dvd_title": 1,
                      "title_start_ms": 0,
                      "title_end_ms": 1440000,
                      "external_audio_tracks": [
                        { "id": "fr_vf", "label": "VF", "lang": "fr", "audio_file": "FR/001.flac", "offset_ms": 50 },
                        { "id": "jp_broadcast_tv", "label": "JP TV", "lang": "ja", "audio_file": "JP/001.flac", "offset_ms": -30 }
                      ]
                    },
                    {
                      "episode": 2,
                      "dvd_title": 1,
                      "title_start_ms": 1440000,
                      "title_end_ms": 2880000,
                      "external_audio_tracks": [
                        { "id": "fr_vf", "label": "VF", "lang": "fr", "audio_file": "FR/002.flac" }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val catalog = json.decodeFromString<DvdCatalog>(raw)
        val discById = catalog.findDisc("ABC123", null)
        assertNotNull(discById)
        assertEquals(1, discById!!.volumeNumber)

        val discByVol = catalog.findDisc(null, "DRAGON_BALL_Z_1")
        assertNotNull(discByVol)

        val ep1 = discByVol!!.resolveEpisode(dvdTitle = 1, timeMs = 300_000L)
        assertEquals(1, ep1?.episode)
        assertEquals(2, ep1?.externalAudioTracks?.size)

        val ep2 = discByVol.resolveEpisode(dvdTitle = 1, timeMs = 1_500_000L)
        assertEquals(2, ep2?.episode)
    }

    /** Débuts des 32 chapitres du Title 1 (Play All) du Vol. 18 réel (lsdvd sur l'ISO de référence). */
    private val vol18PlayAll = listOf(0L, 109000L, 760667L, 1351334L, 1447334L, 1478001L, 1587001L, 2247668L, 2829001L, 2925001L, 2955668L, 3064668L, 3649668L, 4307335L, 4403335L, 4434002L, 4543002L, 5121669L, 5785336L, 5881336L, 5912003L, 6021003L, 6572670L, 7263337L, 7359337L, 7390004L, 7499004L, 8076671L, 8741338L, 8837338L, 8868005L, 8878638L)

    @Test
    fun playAllEpisodeFollowsChaptersOfVolume18() {
        val first = PonyCanyonLayout.playAllEpisode(18, vol18PlayAll, 0L)!!
        assertEquals(103, first.episode)
        assertEquals(1, first.dvdTitle)
        assertEquals(0L, first.titleStartMs)
        assertEquals(vol18PlayAll[5], first.titleEndMs)
        val second = PonyCanyonLayout.playAllEpisode(18, vol18PlayAll, vol18PlayAll[5] + 10_000L)!!
        assertEquals(104, second.episode)
        assertEquals(vol18PlayAll[5], second.titleStartMs)
        val last = PonyCanyonLayout.playAllEpisode(18, vol18PlayAll, vol18PlayAll[31] + 100L)!!
        assertEquals(108, last.episode)
        assertEquals(vol18PlayAll[25], last.titleStartMs)
        assertEquals(null, last.titleEndMs)
    }

    @Test
    fun playAllEpisodeNeedsPonyCanyonChapters() {
        assertEquals(null, PonyCanyonLayout.playAllEpisode(18, emptyList(), 0L))
        assertEquals(null, PonyCanyonLayout.playAllEpisode(18, vol18PlayAll.take(13), 0L))
        assertEquals(null, PonyCanyonLayout.playAllEpisode(0, vol18PlayAll, 0L))
    }
}
