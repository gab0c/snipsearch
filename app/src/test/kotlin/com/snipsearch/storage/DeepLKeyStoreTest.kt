package com.snipsearch.storage

import android.content.Context
import com.snipsearch.search.TranslationProviders
import com.snipsearch.security.KeystoreSecretCipher
import com.snipsearch.security.SecretBytes
import com.snipsearch.security.SecretTestKeyBackend
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class DeepLKeyStoreTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test fun roundTripEncryptsPreferenceAndRemoveWithdrawsConsent() {
        val cipher = KeystoreSecretCipher(SecretTestKeyBackend(), strongBoxAvailable = { false })
        val keys = DeepLKeyStore(context, cipher)
        val consent = TranslationStore(context)
        val plain = "deepl-secret-key:fx"

        assertFalse(keys.saved)
        assertEquals(listOf("google"), TranslationProviders.remote(context).map { it.id })
        assertEquals(listOf("on-device", "google"), TranslationProviders.available(context).map { it.id })

        SecretBytes.adopt(plain.toByteArray(Charsets.US_ASCII)).use { keys.save(it) }
        assertTrue(keys.saved)
        val rawPrefs = context.getSharedPreferences("translation_keys", Context.MODE_PRIVATE).all.values.joinToString()
        assertFalse(rawPrefs.contains(plain))
        assertTrue(rawPrefs.isNotEmpty())

        keys.read().use { readBack ->
            assertArrayEquals(plain.toByteArray(Charsets.US_ASCII), readBack.copyOf())
        }

        assertEquals(listOf("google", "deepl"), TranslationProviders.remote(context).map { it.id })
        assertEquals(listOf("on-device", "google", "deepl"), TranslationProviders.available(context).map { it.id })

        consent.confirm("deepl")
        assertTrue(consent.confirmed("deepl"))
        keys.remove()
        assertFalse(keys.saved)
        assertFalse(consent.confirmed("deepl"))
        assertEquals(listOf("google"), TranslationProviders.remote(context).map { it.id })
    }
}
