package com.horchestra.providers.gigachat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GigaChatCertificateStoreTest {
    @Test
    fun acceptsPemBundleAndPreservesPreviousCertificateWhenReplacementIsInvalid() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = GigaChatCertificateStore(context)
        store.remove()
        val certificate = """-----BEGIN CERTIFICATE-----
MIIDSTCCAjGgAwIBAgIUYHRNjbwaanwj/QwkVcPeM6rs22kwDQYJKoZIhvcNAQEL
BQAwNDEcMBoGA1UEAwwTSC1PcmNoZXN0cmEgVGVzdCBDQTEUMBIGA1UECgwLT3Bl
bkFJIFRlc3QwHhcNMjYxMjIyMDUwNjA1WhcNMzYxMjE5MDUwNjA1WjA0MRwwGgYD
VQQDDBNILU9yY2hlc3RyYSBUZXN0IENBMRQwEgYDVQQKDAtPcGVuQUkgVGVzdDCC
ASIwDQYJKoZIhvcNAQEBBQADggEPADCCAQoCggEBAJkROQ4p/w3mvRB7w1QlXAt1
fPXrll9yy6B3bjQ4Jls2oOXOeHj9n9CsRmBAXgli902/pAwfIJbZJl5ss3BOZX6F
Dg4pKv18QvcHG8kUqN8gujhCagE4YtJA/1FwGsgGNPSm5DKvOY3hJ5Yeq2g6sFni
jZhEfyigdNk2BoIW86tszvgRyJy3RpyMtMVzRERt3y7Zf1wzhZn/qotxEvs4lJe3
dGcB0qdcZGCJAdxJ+eLSNNkz1xxNRDlWOJ58nvwnjlaJE/Bc1l8W2o1ZUBuI2OQ7
pi80rhbGak3u1LDLfgTGs0S/wfMpEhB+pUOJgSDWcHRkd7At1U8Xeje2BDvwd/cC
AwEAAaNTMFEwHQYDVR0OBBYEFHCC/ozgS8th69XfcLoJcr3w+Ua2MB8GA1UdIwQY
MBaAFHCC/ozgS8th69XfcLoJcr3w+Ua2MA8GA1UdEwEB/wQFMAMBAf8wDQYJKoZI
hvcNAQELBQADggEBAJJJW6I5H7fRXD1k+118oFMBRtm1koloGLhYA6pfP5JIZP0M
xcVXLXPmHTbysFrLNSg6fXwnpb7bLJ0N4IWk2KBH2+pN+4vzV2rd4R6VarKGRvTe
03WgFzAG/cqi5WfreD/pkjKhTnGgsfYkaGH5Eq+M9/2rb5gjc0Mhq6gQPDGR0QvQ
OSWxEzLpcxNfMdtpEqCSTevke7qp6QIr+CFpypv6vRn8CimKf/jHnG7KwXc7/aBB
5w2lQpJ9wO3b5yycBKjFivAFLBEmgFgZfAgVI8gyvYAiWeStxOWe7oa7n/PY+Xer
0ZTUnQIggFL1RSQekcKlSxXNygUU71ud1J8eCb4=
-----END CERTIFICATE-----"""
        val bundle = (certificate + "\n" + certificate + "\n").toByteArray()

        try {
            store.install(bundle)
            assertTrue(store.isInstalled())
            val storedBefore = store.openInputStream()?.use { it.readBytes() }
            assertNotNull(storedBefore)
            assertArrayEquals(bundle, storedBefore)

            val failure = runCatching { store.install("not-an-x509-certificate".toByteArray()) }.exceptionOrNull()
            assertNotNull("Invalid certificate input must be rejected", failure)
            val storedAfter = store.openInputStream()?.use { it.readBytes() }
            assertArrayEquals("Failed import must not destroy the previous certificate", storedBefore, storedAfter)
        } finally {
            store.remove()
        }
        assertFalse(store.isInstalled())
    }
}
