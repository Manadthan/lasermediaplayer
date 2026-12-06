package io.github.manadthan.lmpplus.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * FEAT-006a1 A1 — signatures comparées aux exemples publiés par AWS (documentation S3 « Signature Version 4 », clé
 * d'exemple `AKIAIOSFODNN7EXAMPLE`, 2013-05-24) et, pour les chemins et requêtes encodés (style chemin de B2, accents,
 * jeton de pagination), à botocore 1.44 (`S3SigV4Auth`, `S3SigV4QueryAuth`), calculés hors de ce dépôt.
 */
class SigV4Test {
    private val now = { FakeS3.NOW }
    private val aws = SigV4("AKIAIOSFODNN7EXAMPLE", "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY", "us-east-1", clock = now)
    private val b2 = SigV4("AKIDEXAMPLE", "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY", "eu-central-003", clock = now)

    private fun sig(h: Map<String, String>) = h.getValue("Authorization").substringAfter("Signature=")

    @Test fun `GET d'un objet avec plage - exemple AWS`() {
        val h = aws.headers("GET", "examplebucket.s3.amazonaws.com", "/test.txt", extra = mapOf("Range" to "bytes=0-9"))
        assertEquals("AWS4-HMAC-SHA256 Credential=AKIAIOSFODNN7EXAMPLE/20130524/us-east-1/s3/aws4_request, " +
            "SignedHeaders=host;range;x-amz-content-sha256;x-amz-date, " +
            "Signature=f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41", h["Authorization"])
        assertEquals("20130524T000000Z", h["x-amz-date"])
    }

    @Test fun `GET avec paramètres (liste) - exemple AWS`() {
        val h = aws.headers("GET", "examplebucket.s3.amazonaws.com", "/", listOf("max-keys" to "2", "prefix" to "J"))
        assertEquals("34b48302e7b5fa45bde8084f4b7868a86f0a534bc59db6670ed5711ef69dc6f7", sig(h))
    }

    @Test fun `URL présignée - exemple AWS`() {
        val q = aws.presign("examplebucket.s3.amazonaws.com", "/test.txt", 86400)
        assertEquals("X-Amz-Algorithm=AWS4-HMAC-SHA256&X-Amz-Credential=AKIAIOSFODNN7EXAMPLE%2F20130524%2Fus-east-1%2Fs3%2Faws4_request" +
            "&X-Amz-Date=20130524T000000Z&X-Amz-Expires=86400&X-Amz-SignedHeaders=host" +
            "&X-Amz-Signature=aeeed9bbccd4d02ee5c0109b86d86835f995330da4c265957d157751f604d404", q)
    }

    @Test fun `chemin avec espaces, accents et parenthèses - botocore`() {
        val h = b2.headers("GET", "s3.eu-central-003.backblazeb2.com", "/my-bucket/iso/Mon DVD été (1).iso")
        assertEquals("f1b23c76128c695af208fd100a2045e8d4886f5dc62bda72c0c86a7576d66fb4", sig(h))
        val q = b2.presign("s3.eu-central-003.backblazeb2.com", "/my-bucket/iso/Mon DVD été (1).iso", 604800)
        assertEquals("64d6e34fcd760c1ef35a95217405498bed34b6f665a48d9ae29066475cf75adf", q.substringAfter("X-Amz-Signature="))
    }

    @Test fun `liste avec jeton de pagination à encoder - botocore`() {
        val h = b2.headers("GET", "s3.eu-central-003.backblazeb2.com", "/my-bucket",
            listOf("list-type" to "2", "prefix" to "iso/", "continuation-token" to "1a+b/c=="))
        assertEquals("21f8e8182f4064da7d67c23ddb8ac520688f9f45f5bd518e48f83057174d09be", sig(h))
    }

    @Test fun `encodage et validité bornée`() {
        assertEquals("/b/Mon%20DVD%20%C3%A9t%C3%A9%20%281%29.iso", SigV4.encodePath("/b/Mon DVD été (1).iso"))
        assertEquals("a%2Bb%2Fc%3D", SigV4.encode("a+b/c="))
        assertEquals(true, runCatching { aws.presign("h", "/k", SigV4.MAX_PRESIGN_S + 1) }.isFailure)
    }

    @Test fun `la clé secrète n'apparaît nulle part`() {
        val secret = "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY"
        val all = aws.toString() + aws.headers("GET", "h", "/k").toString() + aws.presign("h", "/k", 60) +
            S3Config("https://s3.eu-central-003.backblazeb2.com", null, "b", "", "id", secret).toString()
        assertFalse(all.contains(secret))
        assertFalse(all.contains(SigV4.encode(secret)))
    }

    @Test fun `région déduite du point d'accès`() {
        assertEquals("eu-central-003", S3Config("https://s3.eu-central-003.backblazeb2.com", null, "b", "", "i", "s").effectiveRegion)
        assertEquals("eu-west-3", S3Config("https://s3.eu-west-3.amazonaws.com/", "", "b", "", "i", "s").effectiveRegion)
        assertEquals("us-east-1", S3Config("http://127.0.0.1:9000", null, "b", "", "i", "s").effectiveRegion)
        assertEquals("auto", S3Config("https://x.r2.cloudflarestorage.com", "auto", "b", "", "i", "s").effectiveRegion)
        assertEquals("iso/", S3Config("http://h", null, "b", "/iso", "i", "s").folder)
        assertEquals("", S3Config("http://h", null, "b", " ", "i", "s").folder)
    }
}
