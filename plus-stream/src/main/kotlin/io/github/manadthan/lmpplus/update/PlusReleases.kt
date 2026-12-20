package io.github.manadthan.lmpplus.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * FEAT-017 — une release Plus publiée par la CI `dbz-android-ci.yml` : pré-release `plus-<versionName>` de
 * `Manadthan/lasermediaplayer`, avec l'APK arm64 et son `.sha256` (docs/dbz/VERSIONING.md).
 *
 * @property build numéro de build (`plus.<N>` du tag) = `versionCode` de l'APK.
 */
data class PlusRelease(
    val tag: String,
    val build: Int,
    val pageUrl: String,
    val apkName: String,
    val apkUrl: String,
    val apkSize: Long,
    val sha256Url: String?,
)

/** FEAT-017 — lecture de l'API des releases GitHub et du fichier `.sha256`, sans dépendance Android. */
object PlusReleases {

    /** Liste des releases du fork, pré-releases comprises (`releases/latest` les exclut). */
    const val RELEASES_URL = "https://api.github.com/repos/Manadthan/lasermediaplayer/releases?per_page=30"

    private val json = Json { ignoreUnknownKeys = true }
    private val TAG = Regex("""^plus-.+-plus\.(\d+)-[0-9a-f]{7,40}(-.+)?$""")
    private val LIGHT_TAG = Regex("""^light-.+-light\.(\d+)-[0-9a-f]{7,40}(-.+)?$""")
    private val HEX64 = Regex("^[0-9a-fA-F]{64}$")

    /** Numéro de build d'un tag `plus-0.2.2-plus.209-cc3b96b-debug` (209), ou null s'il n'est pas de cette forme. */
    fun buildOf(tag: String): Int? = TAG.matchEntire(tag.trim())?.groupValues?.get(1)?.toIntOrNull()

    /** FEAT-032 — numéro de build d'un tag `light-0.1.0-light.283-bba979e-debug` (283), ou null sinon. */
    fun lightBuildOf(tag: String): Int? = LIGHT_TAG.matchEntire(tag.trim())?.groupValues?.get(1)?.toIntOrNull()

    /**
     * Releases Plus installables lues dans la réponse de l'API : brouillons, tags d'une autre forme (AAR libVLC…)
     * et releases sans APK ignorés. Une réponse illisible donne une liste vide.
     */
    fun parse(body: String): List<PlusRelease> = parseWith(body, ::buildOf) { it.endsWith(".apk") }

    /**
     * FEAT-032 — releases Light installables (`light-*`) correspondant à la variante installée ([debug] = `-debug.apk`,
     * sinon `.apk` sans `-debug.apk`). Les releases `plus-*`, brouillons et autres tags sont ignorés.
     */
    fun parseLight(body: String, debug: Boolean): List<PlusRelease> = parseWith(body, ::lightBuildOf) { name ->
        if (debug) name.endsWith("-debug.apk") else name.endsWith(".apk") && !name.endsWith("-debug.apk")
    }

    private fun parseWith(body: String, buildOfTag: (String) -> Int?, matchApk: (String) -> Boolean): List<PlusRelease> {
        val array = runCatching { json.parseToJsonElement(body) as? JsonArray }.getOrNull() ?: return emptyList()
        return array.mapNotNull { element -> runCatching { release(element.jsonObject, buildOfTag, matchApk) }.getOrNull() }
    }

    private fun release(o: JsonObject, buildOfTag: (String) -> Int?, matchApk: (String) -> Boolean): PlusRelease? {
        if (o["draft"]?.jsonPrimitive?.booleanOrNull == true) return null
        val tag = o["tag_name"]?.jsonPrimitive?.content ?: return null
        val build = buildOfTag(tag) ?: return null
        val assets = o["assets"]?.jsonArray?.map { it.jsonObject } ?: return null
        fun name(a: JsonObject) = a["name"]?.jsonPrimitive?.content.orEmpty()
        val apk = assets.firstOrNull { matchApk(name(it)) } ?: return null
        val sha = assets.firstOrNull { name(it) == name(apk) + ".sha256" }
        val apkUrl = apk["browser_download_url"]?.jsonPrimitive?.content ?: return null
        if (!apkUrl.startsWith("https://")) return null
        return PlusRelease(
            tag = tag,
            build = build,
            pageUrl = o["html_url"]?.jsonPrimitive?.content.orEmpty(),
            apkName = name(apk),
            apkUrl = apkUrl,
            apkSize = apk["size"]?.jsonPrimitive?.longOrNull ?: -1L,
            sha256Url = sha?.get("browser_download_url")?.jsonPrimitive?.content?.takeIf { it.startsWith("https://") },
        )
    }

    /** La release au plus haut numéro de build strictement supérieur à [installedBuild], ou null (S2, S3). */
    fun newest(releases: List<PlusRelease>, installedBuild: Int): PlusRelease? =
        releases.filter { it.build > installedBuild }.maxByOrNull { it.build }

    /**
     * Empreinte attendue lue dans un fichier `.sha256` (`<64 hex>  <nom>` ou `<64 hex>` seul), en minuscules ;
     * null si le fichier est vide, mal formé, ou nomme un autre fichier que [apkName].
     */
    fun parseSha256(text: String, apkName: String? = null): String? {
        val line = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
        val parts = line.split(Regex("\\s+"), limit = 2)
        val hex = parts[0]
        if (!HEX64.matches(hex)) return null
        val named = parts.getOrNull(1)?.trim()?.removePrefix("*")
        if (apkName != null && !named.isNullOrEmpty() && named.substringAfterLast('/') != apkName) return null
        return hex.lowercase()
    }

    /** SHA-256 d'un flux, en hexadécimal minuscule. */
    fun sha256(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    @Throws(IOException::class)
    fun sha256(file: File): String = file.inputStream().use { sha256(it) }

    /** Vrai si le SHA-256 de [file] égale [expected] (insensible à la casse). */
    fun matches(file: File, expected: String): Boolean = sha256(file).equals(expected, ignoreCase = true)
}

/** FEAT-017 — vérification réseau : la release Plus la plus récente au-delà de [installedBuild], ou null (S1-S3). */
@Throws(java.io.IOException::class)
fun UpdateHttp.newestPlusRelease(installedBuild: Int): PlusRelease? =
    PlusReleases.newest(PlusReleases.parse(text(PlusReleases.RELEASES_URL)), installedBuild)

/** FEAT-032 — vérification réseau : la release Light la plus récente au-delà de [installedBuild], ou null. */
@Throws(java.io.IOException::class)
fun UpdateHttp.newestLightRelease(installedBuild: Int, debug: Boolean): PlusRelease? =
    PlusReleases.newest(PlusReleases.parseLight(text(PlusReleases.RELEASES_URL), debug), installedBuild)

/** FEAT-017 — empreinte attendue d'une release, lue dans son `.sha256` (null : absent ou illisible). */
@Throws(java.io.IOException::class)
fun UpdateHttp.expectedSha256(release: PlusRelease): String? =
    release.sha256Url?.let { PlusReleases.parseSha256(text(it, maxBytes = 4096), release.apkName) }
