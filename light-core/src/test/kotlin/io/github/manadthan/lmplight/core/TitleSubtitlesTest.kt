package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.CloudFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** FEAT-049 — sous-titres externes des DVD hors volumes DBZ (`<ISO>_T<nn>_<LANGUE>.srt`). Noms inventés, de même forme. */
class TitleSubtitlesTest {
    private fun files(vararg paths: String) = paths.map { CloudFile("k-$it", it, 100, null) }
    private fun paths(m: Map<String, CloudFile>) = m.mapValues { it.value.path }

    private val folder = files("FLAC/FILM10371_T01_FR.srt", "FLAC/SUBTITLE/FILM10371_T01_EN.srt", "FLAC/SUBTITLE/FILM10371_T01_JA.srt",
        "FLAC/FILM10371_T02_FR.srt", "FLAC/FILM10371_T10_FR.srt", "FLAC/FILM10372_T01_FR.srt", "FLAC/XFILM10371_T01_EN.srt",
        "FLAC/DBZ_001_FR.srt", "FLAC/DBZ_103_FR.srt")

    @Test fun titleOfTheDisc() {
        assertEquals(mapOf("fr" to "FLAC/FILM10371_T01_FR.srt", "en" to "FLAC/SUBTITLE/FILM10371_T01_EN.srt",
            "ja" to "FLAC/SUBTITLE/FILM10371_T01_JA.srt"), paths(EpisodeSubtitles.forTitle("ISO/FILM10371.iso", 1, folder)))
        assertEquals(listOf("fr", "en", "ja"), EpisodeSubtitles.forTitle("FILM10371.iso", 1, folder).keys.toList())
        assertEquals(mapOf("fr" to "FLAC/FILM10371_T02_FR.srt"), paths(EpisodeSubtitles.forTitle("FILM10371.iso", 2, folder)))
        assertEquals(mapOf("fr" to "FLAC/FILM10371_T10_FR.srt"), paths(EpisodeSubtitles.forTitle("FILM10371.ISO", 10, folder)))
        assertEquals(mapOf("fr" to "FLAC/FILM10372_T01_FR.srt"), paths(EpisodeSubtitles.forTitle("FILM10372.iso", 1, folder)))
    }

    @Test fun nothingForAnotherTitleOrDisc() {
        assertTrue(EpisodeSubtitles.forTitle("FILM10371.iso", 3, folder).isEmpty())
        assertTrue(EpisodeSubtitles.forTitle("FILM1037.iso", 1, folder).isEmpty())
        assertTrue(EpisodeSubtitles.forTitle("FILM.iso", 1, folder).isEmpty())
        assertTrue(EpisodeSubtitles.forTitle(".iso", 1, folder).isEmpty())
        assertTrue(EpisodeSubtitles.forTitle("FILM10371.iso", 1, files("FILM10371_T01_FR.ass", "FILM10371_T01.srt", "FILM10371_T01_FR.txt")).isEmpty())
    }

    @Test fun separatorsCaseAndLanguage() {
        val f = files("S/Ma Serie Saison 1 Disc 2 - t3 - fr.srt", "VF/MA_SERIE_SAISON_1_DISC_2_T03_EN.srt")
        assertEquals(mapOf("fr" to f[0].path, "en" to f[1].path), paths(EpisodeSubtitles.forTitle("MA_SERIE_SAISON_1_DISC_2.iso", 3, f)))
        // mot de langue dans le nom du disque : la langue est celle écrite après le numéro de titre
        val jp = files("CONCERT_JP_T01_EN.srt")
        assertEquals(setOf("en"), EpisodeSubtitles.forTitle("CONCERT_JP.iso", 1, jp).keys)
        // caractères spéciaux du nom de l'ISO pris tels quels
        assertEquals(setOf("fr"), EpisodeSubtitles.forTitle("Film (1986) [R2].iso", 1, files("Film (1986) [R2]_T01_FR.srt")).keys)
    }

    @Test fun titleFilesNeverGoToAnEpisode() {
        val f = files("MA_SERIE_SAISON_1_DISC_2_T03_FR.srt") + folder
        assertEquals(mapOf("fr" to "FLAC/DBZ_001_FR.srt"), paths(EpisodeSubtitles.forEpisode(1, f)))
        assertTrue(EpisodeSubtitles.forEpisode(2, f).isEmpty())
        assertEquals(mapOf("fr" to "FLAC/DBZ_103_FR.srt"), paths(EpisodeSubtitles.forEpisode(103, f)))
    }

    /** Films générés par `./lab.sh subtitles` (`<ISO>_T<nn>_<LANG>.srt`), jamais commités : `-Plight.subtitles=<dossier>`. */
    @Test fun realFiles() {
        val dir = System.getProperty("light.subtitles")?.let(::File)
        assumeTrue("light.subtitles absent", dir != null && dir.isDirectory)
        val name = Regex("""^(.+)_T(\d{2})_(FR|EN|JA)\.srt$""")
        val all = dir!!.walkTopDown().filter { it.isFile && name.matches(it.name) }.associateBy { it.name }
        assumeTrue("aucun film", all.isNotEmpty())
        val cloud = all.values.map { CloudFile(it.name, "FLAC/SUBTITLE/${it.name}", it.length(), null) }
        val titles = all.keys.map { name.matchEntire(it)!!.destructured.let { (disc, t, _) -> disc to t.toInt() } }.distinct()
        var read = 0
        for ((disc, t) in titles) {
            val found = EpisodeSubtitles.forTitle("ISO/$disc.iso", t, cloud)
            assertEquals("$disc titre $t", EpisodeSubtitles.LANGS, found.keys.toList())
            for ((lang, f) in found) {
                assertEquals("%s_T%02d_%s.srt".format(disc, t, lang.uppercase()), f.path.substringAfterLast('/'))
                val bytes = all.getValue(f.path.substringAfterLast('/')).readBytes()
                val p = SrtParser.parse(bytes)
                assertEquals("${f.path} : rien d'ignoré", 0, p.ignored)
                assertEquals("${f.path} : répliques", Regex(" --> ").findAll(String(bytes, Charsets.UTF_8)).count(), p.cues.size)
                read++
            }
        }
        assertEquals("chaque fichier est trouvé", all.size, read)
        println("FEAT-049 réel : $read fichiers, ${titles.size} titres")
    }
}
