package com.snipsearch.storage

import android.content.Context
import com.snipsearch.security.KeystoreSecretCipher
import com.snipsearch.security.SecretBytes
import com.snipsearch.security.SecretCipherException

/**
 * Stores the user's DeepL API key encrypted under [KeystoreSecretCipher].
 * Only the ciphertext envelope is persisted; plaintext stays in RAM as [SecretBytes].
 */
internal class DeepLKeyStore(
    context: Context,
    private val cipher: KeystoreSecretCipher = KeystoreSecretCipher.create(context.applicationContext),
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val saved: Boolean
        get() = !prefs.getString(KEY_ENVELOPE, null).isNullOrEmpty()

    fun save(secret: SecretBytes) {
        val envelope = cipher.encrypt(secret, ASSOCIATED_DATA)
        check(prefs.edit().putString(KEY_ENVELOPE, envelope).commit()) { "Could not save DeepL key" }
    }

    fun read(): SecretBytes {
        val envelope = prefs.getString(KEY_ENVELOPE, null)?.takeIf { it.isNotEmpty() }
            ?: throw SecretCipherException.KeyUnavailable()
        return cipher.decrypt(envelope, ASSOCIATED_DATA)
    }

    fun remove() {
        prefs.edit().remove(KEY_ENVELOPE).commit()
        TranslationStore(appContext).withdraw(PROVIDER_ID)
    }

    private companion object {
        const val PREFS_NAME = "translation_keys"
        const val KEY_ENVELOPE = "deepl_api_key"
        const val PROVIDER_ID = "deepl"
        val ASSOCIATED_DATA = "snipsearch:translation_keys:deepl_api_key:v1".encodeToByteArray()
    }
}
