package io.github.manadthan.lmpplus.stream

import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * FEAT-006a1 — signature AWS « Signature Version 4 » des requêtes S3 (et compatibles S3 : Backblaze B2), sans SDK
 * (FEAT-006a Q2) : en-tête `Authorization` ([headers]) ou URL présignée ([presign]). Vérifiée sur les exemples publiés
 * par AWS (`SigV4Test`). La clé secrète ne sort jamais de cette classe, et [toString] ne la montre pas.
 *
 * Chemin canonique S3 : chaque segment encodé une seule fois (RFC 3986, `/` gardé), comme botocore pour `s3`.
 */
class SigV4(
    private val accessKey: String,
    private val secretKey: String,
    val region: String,
    private val service: String = "s3",
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * En-têtes à ajouter à une requête : `x-amz-date`, `x-amz-content-sha256` et `Authorization`. [host] : `hôte[:port]`
     * tel que dans l'URL ; [path] : chemin **non encodé** (ex. `/bucket/iso/Mon DVD.iso`) ; [extra] : autres en-têtes,
     * tous signés (ex. `Range`).
     */
    fun headers(
        method: String,
        host: String,
        path: String,
        query: List<Pair<String, String>> = emptyList(),
        extra: Map<String, String> = emptyMap(),
        payloadHash: String = EMPTY_SHA256,
    ): Map<String, String> {
        val now = Date(clock())
        val amzDate = format(now, "yyyyMMdd'T'HHmmss'Z'")
        val day = amzDate.substring(0, 8)
        val all = sortedMapOf<String, String>()
        extra.forEach { (k, v) -> all[k.lowercase(Locale.ROOT)] = v.trim() }
        all["host"] = host
        all["x-amz-date"] = amzDate
        all["x-amz-content-sha256"] = payloadHash
        val signed = all.keys.joinToString(";")
        val canonical = listOf(method, canonicalPath(path), canonicalQuery(query),
            all.entries.joinToString("") { "${it.key}:${it.value}\n" }, signed, payloadHash).joinToString("\n")
        val scope = "$day/$region/$service/aws4_request"
        val signature = sign(day, "AWS4-HMAC-SHA256\n$amzDate\n$scope\n${hex(sha256(canonical.toByteArray()))}")
        return linkedMapOf(
            "x-amz-date" to amzDate,
            "x-amz-content-sha256" to payloadHash,
            "Authorization" to "AWS4-HMAC-SHA256 Credential=$accessKey/$scope, SignedHeaders=$signed, Signature=$signature",
        )
    }

    /**
     * Chaîne de requête d'une URL présignée (GET, en-tête `host` seul signé, `Range` libre) valable [expiresS]
     * secondes (≤ 7 jours) : à placer après `?` sur `https://host` + chemin encodé ([encodePath]).
     */
    fun presign(host: String, path: String, expiresS: Long, method: String = "GET"): String {
        require(expiresS in 1..MAX_PRESIGN_S) { "durée de validité hors de 1..$MAX_PRESIGN_S s" }
        val amzDate = format(Date(clock()), "yyyyMMdd'T'HHmmss'Z'")
        val day = amzDate.substring(0, 8)
        val scope = "$day/$region/$service/aws4_request"
        val q = listOf(
            "X-Amz-Algorithm" to "AWS4-HMAC-SHA256",
            "X-Amz-Credential" to "$accessKey/$scope",
            "X-Amz-Date" to amzDate,
            "X-Amz-Expires" to expiresS.toString(),
            "X-Amz-SignedHeaders" to "host",
        )
        val canonical = listOf(method, canonicalPath(path), canonicalQuery(q), "host:$host\n", "host", "UNSIGNED-PAYLOAD")
            .joinToString("\n")
        val signature = sign(day, "AWS4-HMAC-SHA256\n$amzDate\n$scope\n${hex(sha256(canonical.toByteArray()))}")
        return canonicalQuery(q) + "&X-Amz-Signature=" + signature
    }

    private fun sign(day: String, stringToSign: String): String {
        var k = hmac("AWS4$secretKey".toByteArray(), day)
        k = hmac(k, region)
        k = hmac(k, service)
        k = hmac(k, "aws4_request")
        return hex(hmac(k, stringToSign))
    }

    override fun toString() = "SigV4(accessKey=$accessKey, region=$region, service=$service)"

    companion object {
        const val EMPTY_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        const val MAX_PRESIGN_S = 7L * 24 * 3600

        /** Encodage RFC 3986 d'AWS : seuls `A-Z a-z 0-9 - _ . ~` restent tels quels ([keepSlash] : `/` aussi). */
        fun encode(s: String, keepSlash: Boolean = false): String {
            val out = StringBuilder()
            for (b in s.toByteArray(Charsets.UTF_8)) {
                val c = b.toInt() and 0xFF
                val ch = c.toChar()
                if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '_' || ch == '.' || ch == '~' ||
                    (keepSlash && ch == '/')) out.append(ch)
                else out.append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
            }
            return out.toString()
        }

        /** Chemin encodé tel qu'il est envoyé et signé. */
        fun encodePath(path: String) = encode(path, keepSlash = true)

        private fun canonicalPath(path: String) = encodePath(path.ifEmpty { "/" })

        private fun canonicalQuery(q: List<Pair<String, String>>) =
            q.map { encode(it.first) to encode(it.second) }.sortedWith(compareBy({ it.first }, { it.second }))
                .joinToString("&") { "${it.first}=${it.second}" }

        fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)

        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

        private fun hmac(key: ByteArray, data: String): ByteArray =
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data.toByteArray())

        private fun format(d: Date, pattern: String) =
            SimpleDateFormat(pattern, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(d)
    }
}
