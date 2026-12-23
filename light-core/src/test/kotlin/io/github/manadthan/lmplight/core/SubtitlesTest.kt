package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.catalog.ExternalAudioTrack
import io.github.manadthan.lmpplus.catalog.SegmentOffset
import io.github.manadthan.lmpplus.stream.CloudFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/**
 * FEAT-030d A3 — sous-titres : SRT FR / EN / JA, mal formé, Windows-1252, WebVTT ; temps des répliques = temps SRT
 * (± 1 ms) sur l'axe de l'épisode quand le lecteur avance sur l'horloge du FLAC, y compris après un saut.
 * Sous-titres réels du Vol. 18 (`./lab.sh subtitles`) : `-Plight.subtitles=<dossier>` (sinon sauté), jamais commités.
 */
class SubtitlesTest {
    private val fr = """1
00:00:01,000 --> 00:00:03,500
Bonjour, Gohan !

2
00:00:04,250 --> 00:00:06,000
<i>Il est là…</i>
Derrière toi.

3
00:23:59,999 --> 00:24:02,001
Fin.
"""

    @Test fun parsesFrEnJa() {
        val p = SrtParser.parse(fr.toByteArray(Charsets.UTF_8))
        assertEquals(0, p.ignored)
        assertEquals(listOf(SubtitleCue(1_000, 3_500, "Bonjour, Gohan !"), SubtitleCue(4_250, 6_000, "Il est là…\nDerrière toi."),
            SubtitleCue(1_439_999, 1_442_001, "Fin.")), p.cues)
        val en = SrtParser.parse("\uFEFF1\r\n00:00:01,000 --> 00:00:02,000\r\n{\\an8}Hello!\r\n".toByteArray(Charsets.UTF_8))
        assertEquals(listOf(SubtitleCue(1_000, 2_000, "Hello!")), en.cues)
        val ja = SrtParser.parse("1\n00:00:01,000 --> 00:00:02,000\nカカロット！\n".toByteArray(Charsets.UTF_8))
        assertEquals("カカロット！", ja.cues.single().text)
    }

    @Test fun malformedLinesAreSkipped() {
        val bad = """1
00:00:01,000 --> 00:00:02,000
Lisible 1

2
00:00:0x,000 --> 00:00:03,000
Ligne de temps illisible

3
00:00:05,000 --> 00:00:04,000
Fin avant le début

4
00:00:06,000 --> 00:00:07,000

n'importe quoi
5
00:00:08,000 --> 00:00:09,000
Lisible 2
6
00:00:10,000 --> 00:00:11,000
Lisible 3 (ligne vide manquante avant)
"""
        val p = SrtParser.parse(bad.toByteArray(Charsets.UTF_8))
        assertEquals(listOf("Lisible 1", "Lisible 2", "Lisible 3 (ligne vide manquante avant)"), p.cues.map { it.text })
        assertEquals(listOf(8_000L, 10_000L), p.cues.drop(1).map { it.startMs })
        assertEquals("4 blocs ignorés (temps illisible, fin < début, sans texte, texte sans temps)", 4, p.ignored)
    }

    @Test fun windows1252Accents() {
        val text = "1\r\n00:00:01,000 --> 00:00:02,000\r\nÇa va, Végéta ? « Ève » – œuvre\r\n"
        val p = SrtParser.parse(text.toByteArray(charset("windows-1252")))
        assertEquals("windows-1252", p.charset)
        assertEquals("Ça va, Végéta ? « Ève » – œuvre", p.cues.single().text)
        assertEquals("UTF-8", SrtParser.parse(text.toByteArray(Charsets.UTF_8)).charset)
    }

    @Test fun webVtt() {
        val p = SrtParser.parse("WEBVTT\n\n00:01.500 --> 00:02.250\nCourt\n\n01:00:00.000 --> 01:00:01.000 align:start\nLong\n".toByteArray())
        assertEquals(listOf(SubtitleCue(1_500, 2_250, "Court"), SubtitleCue(3_600_000, 3_601_000, "Long")), p.cues)
        assertEquals(0, p.ignored)
    }

    /** Lecteur simulé : horloge FLAC qui avance, position vidéo = `FlacTimeMap.toVideoMs` (comme `EpisodePlayer.positionMs`). */
    @Test fun cueTimesOnVideoAxisWithFlacClock() {
        val cues = (0 until 60).map { i -> SubtitleCue(5_000L + i * 23_917, 5_000L + i * 23_917 + 1_733, "R$i") }
        val track = SubtitleTrack("fr", cues)
        val maps = listOf(
            FlacTimeMap(null),
            FlacTimeMap(ExternalAudioTrack("fr_vf", "VF", "fr", "a.flac", offsetMs = 437)),
            FlacTimeMap(ExternalAudioTrack("jp_broadcast_tv", "JP", "ja", "b.flac", offsetMs = -30,
                segmentOffsets = listOf(SegmentOffset(700_000, 180), SegmentOffset(1_200_000, -95)))),
            FlacTimeMap(ExternalAudioTrack("x", "X", "fr", "c.flac", offsetMs = 120, rateFactor = 1.001)),
        )
        for (map in maps) {
            // lecture continue, au pas de 1 ms sur l'horloge FLAC : début / fin vus à ± 1 ms du temps SRT
            for (c in cues.filter { it.startMs < 1_400_000 }) {
                val shownAt = firstFlacMs(map.flacMs(c.startMs) - 50, map) { track.textAtPlayer(it, map) == c.text }
                val hiddenAt = firstFlacMs(shownAt, map) { track.textAtPlayer(it, map) != c.text }
                assertTrue("début ${c.text} piste ${map.track?.id}", abs(map.toVideoMs(shownAt) - c.startMs) <= 1)
                assertTrue("fin ${c.text} piste ${map.track?.id}", abs(map.toVideoMs(hiddenAt) - c.endMs) <= 1)
            }
            // après un saut (curseur, chapitre) : la réplique affichée tout de suite est celle de la position cible
            for (target in listOf(5_000L + 10 * 23_917 + 800, 701_500L, 1_210_000L, 3_000L)) {
                val flacAfterSeek = map.flacMs(target)                          // `EpisodePlayer.seekTo`
                assertEquals(track.textAt(target), track.textAtPlayer(flacAfterSeek, map))
            }
        }
    }

    private fun firstFlacMs(from: Long, map: FlacTimeMap, cond: (Long) -> Boolean): Long {
        var t = from.coerceAtLeast(0)
        while (!cond(t)) { t++; check(t < from + 3_000_000) }
        return t
    }

    @Test fun overlapAndNextChange() {
        val t = SubtitleTrack("fr", listOf(SubtitleCue(1_000, 3_000, "A"), SubtitleCue(2_000, 4_000, "B")))
        assertNull(t.textAt(999))
        assertEquals("A", t.textAt(1_000))
        assertEquals("A\nB", t.textAt(2_500))
        assertEquals("B", t.textAt(3_000))
        assertNull(t.textAt(4_000))
        assertEquals(1_000L, t.nextChangeAfter(0))
        assertEquals(2_000L, t.nextChangeAfter(1_000))
        assertEquals(3_000L, t.nextChangeAfter(2_999))
        assertNull(t.nextChangeAfter(4_000))
    }

    @Test fun subtitlesOfEpisode() {
        fun f(path: String) = CloudFile("k-$path", path, 10, null)
        val files = listOf(f("FLAC/DBZ_103_FR.srt"), f("FLAC/SUBTITLE/DBZ_103_EN.srt"), f("FLAC/SUBTITLE/DBZ_103_JA.srt"),
            f("FLAC/DBZ_1103_FR.srt"), f("FLAC/DBZ_104_FR.srt"), f("FLAC/DBZ_103_FR.ass"), f("FLAC/SUBTITLE/DBZ_103_FR.srt"),
            f("FLAC/DBZ_103_FR.flac"), f("FLAC/DBZ_103.srt"))
        val s = EpisodeSubtitles.forEpisode(103, files)
        assertEquals(listOf("fr", "en", "ja"), s.keys.toList())
        assertEquals("FLAC/DBZ_103_FR.srt", s["fr"]!!.path)            // .srt, chemin le plus court
        assertEquals("FLAC/SUBTITLE/DBZ_103_EN.srt", s["en"]!!.path)
        assertEquals(mapOf("fr" to "FLAC/DBZ_104_FR.srt"), EpisodeSubtitles.forEpisode(104, files).mapValues { it.value.path })
        assertTrue(EpisodeSubtitles.forEpisode(1103, files).keys == setOf("fr"))
        assertTrue(EpisodeSubtitles.forEpisode(105, files).isEmpty())
    }

    /** FEAT-057 A2 — dossier des sous-titres rangé par coffret, sans rapport avec celui des FLAC : seuls ses SRT comptent. */
    @Test fun separateFolder() {
        fun f(path: String) = CloudFile("k-$path", path, 10, null)
        val flacFolder = listOf(f("Dragon Ball Z Individual Discs/DBZ_103_FR.flac"), f("Dragon Ball Z Individual Discs/DBZ_103_JA.srt"))
        val subFolder = listOf(f("Dragon Ball Z Individual Discs/DBZ_103_FR.srt"), f("Dragon Ball Z Individual Discs/DBZ_103_EN.VTT"),
            f("Dragon Ball Z Individual Discs/notes.txt"), f("Dragon Ball Z Individual Discs/DBZ_103_JA.ass"),
            f("Dragon Box The Movies/DSSD10376_T01_FR.srt"), f("Dragon Box The Movies/DSSD10376_T02_FR.srt"))
        val subs = EpisodeSubtitles.readable(subFolder)
        assertEquals(4, subs.size)
        assertEquals(listOf("fr", "en"), EpisodeSubtitles.forEpisode(103, subs).keys.toList())
        assertEquals("Dragon Box The Movies/DSSD10376_T01_FR.srt",
            EpisodeSubtitles.forTitle("Dragon Box The Movies/DSSD10376.iso", 1, subs)["fr"]!!.path)
        assertEquals("réglage absent : SRT du dossier des FLAC, comme avant", setOf("ja"),
            EpisodeSubtitles.forEpisode(103, EpisodeSubtitles.readable(flacFolder)).keys)
        assertTrue(EpisodeSubtitles.readable(emptyList()).isEmpty())
    }

    /** Vol. 18 générés par `./lab.sh subtitles` (`DBZ_10x_<LANG>.srt`), lus tels quels, si présents. */
    @Test fun realVolume18() {
        val dir = System.getProperty("light.subtitles")?.let(::File)
        assumeTrue("light.subtitles absent", dir != null && dir.isDirectory)
        val srts = dir!!.walkTopDown().filter { it.isFile && it.name.startsWith("DBZ_") && it.name.endsWith(".srt", true) }.toList()
        assumeTrue("aucun .srt", srts.isNotEmpty())
        for (s in srts) {
            val p = SrtParser.parse(s.readBytes())
            assertTrue("${s.name} : répliques", p.cues.size > 10)
            assertEquals("${s.name} : rien d'ignoré", 0, p.ignored)
            assertTrue("${s.name} : ordre", p.cues.zipWithNext().all { (a, b) -> a.startMs <= b.startMs })
            assertTrue("${s.name} : dans l'épisode", p.cues.last().endMs < 30 * 60_000)
            println("FEAT-030d A3 réel : ${s.name} ${p.cues.size} répliques, ${p.charset}, 1re à ${p.cues.first().startMs} ms")
        }
    }
}
