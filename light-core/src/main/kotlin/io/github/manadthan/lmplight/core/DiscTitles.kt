package io.github.manadthan.lmplight.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * FEAT-107 — épisode ou bonus derrière chaque titre des DVD hors catalogue DBZ, relevé dans les menus des disques. Table
 * `disc-titles.json`, partagée avec la page web (`light-web/src/core/titles.ts`) ; clé = [LightDisc.discId], car des disques
 * différents portent la même étiquette. Un disque ou un titre absent garde « Titre n ».
 */
object DiscTitles {
    /** [label] : « Épisode 2 », « Bande-annonce : Fusions » ; [detail] : nom de l'épisode, ou version. */
    data class Name(val label: String, val detail: String?) {
        val full: String get() = if (detail == null) label else "$label — $detail"
    }

    /** [order] : titres dans l'ordre des épisodes, si ce n'est pas celui du DVD ; [chapters] : titre → chapitre où commence chaque épisode. */
    class Disc internal constructor(val disc: String, val titles: Map<Int, Name>, private val order: List<Int>, val chapters: Map<Int, Map<Int, Name>>) {
        /** Les titres de [order] d'abord, puis les autres comme sur le DVD. */
        fun <T> sorted(all: List<T>, title: (T) -> Int): List<T> =
            if (order.isEmpty()) all else all.sortedBy { t -> order.indexOf(title(t)).takeIf { it >= 0 } ?: order.size }
    }

    /** Chemin entier : R8 change le paquet de cette classe dans l'APK release. */
    private const val TABLE = "/io/github/manadthan/lmplight/core/disc-titles.json"

    internal val discs: Map<String, Disc> by lazy {
        val text = DiscTitles::class.java.getResourceAsStream(TABLE)!!.use { it.readBytes().decodeToString() }
        Json.parseToJsonElement(text).jsonObject.mapValues { (_, d) -> parse(d.jsonObject) }
    }

    fun of(discId: String?): Disc? = discId?.let { discs[it] }

    private fun parse(d: JsonObject): Disc {
        val episodes = (d["episodes"] as JsonArray?)?.map(::name).orEmpty()
        return Disc(
            d.getValue("disc").jsonPrimitive.content,
            d.getValue("titles").jsonObject.entries.associate { (t, n) -> t.toInt() to name(n) },
            (d["order"] as JsonArray?)?.map { it.jsonPrimitive.int }.orEmpty(),
            (d["starts"] as JsonObject?)?.entries?.associate { (t, starts) ->
                t.toInt() to starts.jsonArray.mapIndexed { i, c -> c.jsonPrimitive.int to episodes[i] }.toMap()
            }.orEmpty(),
        )
    }

    private fun name(e: JsonElement): Name = e.jsonArray.map { it.jsonPrimitive.content }.let { Name(it[0], it.getOrNull(1)) }
}
