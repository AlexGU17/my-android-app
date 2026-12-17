package com.horchestra.security

import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class SharedPreferencesSecretStoreTest {
    private val context: Context
        get() = RuntimeEnvironment.getApplication()

    @Before fun clearStore() {
        context.getSharedPreferences("horchestra_secrets", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @After fun clearAfterTest() {
        context.getSharedPreferences("horchestra_secrets", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @Test fun encryptedSecretAndKeyVersionSurviveStoreRecreation() {
        val firstProcessStore = SharedPreferencesSecretStore(context)
        val secret = EncryptedSecret(
            keyVersion = 3,
            iv = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12),
            ciphertext = byteArrayOf(21, 22, 23, 24, 25, 26, 27, 28)
        )

        firstProcessStore.setCurrentKeyVersion(3)
        firstProcessStore.write("provider_secret.deepseek.api_key", secret)

        // Recreate the store as a new process would; no in-memory state is shared.
        val restoredProcessStore = SharedPreferencesSecretStore(context)
        assertEquals(3, restoredProcessStore.getCurrentKeyVersion())
        assertEquals(secret, restoredProcessStore.read("provider_secret.deepseek.api_key"))
        assertEquals(listOf("provider_secret.deepseek.api_key"), restoredProcessStore.listIds())
    }

    @Test fun concurrentSecretWritesKeepEveryKnownSecretId() {
        val store = SharedPreferencesSecretStore(context)
        val writers = (0 until 12).map { index ->
            Thread {
                val id = "provider_secret.test_$index"
                store.write(id, EncryptedSecret(1, byteArrayOf(index.toByte()), byteArrayOf((index + 1).toByte())))
            }
        }
        writers.forEach(Thread::start)
        writers.forEach(Thread::join)

        val restored = SharedPreferencesSecretStore(context)
        assertEquals((0 until 12).map { "provider_secret.test_$it" }.toSet(), restored.listIds().toSet())
        (0 until 12).forEach { index ->
            assertNotNull(restored.read("provider_secret.test_$index"))
        }
    }

    @Test fun deleteIsDurableAcrossStoreRecreation() {
        val first = SharedPreferencesSecretStore(context)
        first.write("provider_secret.openai.api_key", EncryptedSecret(1, byteArrayOf(1), byteArrayOf(2)))
        assertNotNull(first.read("provider_secret.openai.api_key"))

        first.delete("provider_secret.openai.api_key")

        val restored = SharedPreferencesSecretStore(context)
        assertNull(restored.read("provider_secret.openai.api_key"))
        assertEquals(emptyList<String>(), restored.listIds())
    }
}
