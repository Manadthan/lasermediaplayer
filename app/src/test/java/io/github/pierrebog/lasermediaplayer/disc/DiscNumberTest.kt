package io.github.pierrebog.lasermediaplayer.disc

import android.content.Context
import android.content.ContextWrapper
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** FEAT-067 — place d'un CD dans un album de plusieurs disques : réponse MusicBrainz (A3) et album gardé en cache (A4). */
class DiscNumberTest {
    @get:Rule val temp = TemporaryFolder()

    private val lengths = listOf(200_000L, 180_000L)

    private fun medium(position: Int, id: String?, title: String = "", ms: List<Long> = listOf(100_000L, 100_000L)) = JSONObject()
        .put("position", position).put("title", title).put("track-count", ms.size)
        .put("discs", JSONArray().apply { id?.let { put(JSONObject().put("id", it)) } })
        .put("tracks", JSONArray(ms.map { JSONObject().put("title", "t").put("length", it) }))

    private fun release(title: String, vararg media: JSONObject) =
        JSONObject().put("id", title).put("title", title).put("media", JSONArray(media.toList()))

    private fun find(vararg releases: JSONObject) =
        MusicBrainz.matchOf(JSONObject(JSONObject().put("releases", JSONArray(releases.toList())).toString()), "ID", lengths)!!.album

    private fun numbers(a: AlbumInfo) = listOf(a.discNumber, a.discCount, a.discTitle)

    @Test fun `A3 - album de deux disques reedite dans un coffret de seize, sa place dans l'album`() {
        val big = release("Coffret", *(1..16).map { medium(it, if (it == 13) "ID" else null, ms = lengths) }.toTypedArray())
        val album = release("Album", medium(1, "AUTRE"), medium(2, "ID", "Live", lengths))
        val a = find(big, album)
        assertEquals("Album", a.title)
        assertEquals(listOf(2, 2, "Live"), numbers(a))
    }

    @Test fun `A3 - reponse enregistree de MusicBrainz, The Wall`() {
        val json = JSONObject(javaClass.getResource("/musicbrainz-the-wall.json")!!.readText())
        for ((n, id) in json.getJSONObject("discs").let { d -> listOf(1 to d.getString("1"), 2 to d.getString("2")) }) {
            val answer = json.getJSONObject("answers").getJSONObject(id)
            val ms = json.getJSONObject("lengths").getJSONArray(id).let { l -> (0 until l.length()).map { l.getLong(it) } }
            val a = MusicBrainz.matchOf(answer, id, ms)!!.album
            assertEquals("The Wall", a.title)
            assertEquals(n, a.discNumber)
            assertEquals(2, a.discCount)
        }
    }

    @Test fun `A3 - album simple ou position absente, aucun numero`() {
        assertEquals(listOf(null, null, null), numbers(find(release("Seul", medium(1, "ID", "x", lengths)))))
        val unnamed = medium(2, "ID", "x", lengths).apply { remove("position") }
        assertEquals(listOf(null, null, null), numbers(find(release("Deux", medium(1, null), unnamed))))
    }

    private fun store() = AlbumStore(object : ContextWrapper(null) {
        override fun getCacheDir(): File = temp.root
        override fun getFilesDir(): File = File(temp.root, "files")
        override fun getApplicationContext(): Context = this
    })

    @Test fun `A4 - album garde avant la mise a jour lu sans numero, numero garde ensuite`() {
        File(temp.root, "albums").mkdirs()
        File(temp.root, "albums/old.json").writeText("""{"title":"T","artist":"A","year":null,"tracks":[{"title":"a","artist":null}]}""")
        val old = store().load("old")!!
        assertEquals("T", old.title)
        assertEquals(1, old.tracks.size)
        assertNull(old.discNumber)
        val new = old.copy(discNumber = 2, discCount = 3, discTitle = "Live")
        store().save("new", new)
        assertEquals(new, store().load("new"))
        store().save("old", old)
        assertEquals(old, store().load("old"))
    }
}
