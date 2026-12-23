package io.github.c0ffiz.gamenap

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import io.github.c0ffiz.gamenap.core.SecretStore
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Login tokens, encrypted with a key that never leaves the phone's Keystore. */
class KeystoreSecrets(context: Context) : SecretStore {
    private val prefs = context.getSharedPreferences("secrets", Context.MODE_PRIVATE)
    private val cache = HashMap<String, String?>()

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build(),
            )
        }.generateKey()
    }

    @Synchronized
    override fun get(name: String): String? = cache.getOrPut(name) {
        val saved = prefs.getString(name, null) ?: return@getOrPut null
        if (saved.startsWith(PLAIN)) return@getOrPut saved.removePrefix(PLAIN)
        runCatching {
            val bytes = Base64.decode(saved, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(MODE).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV)) }
            String(cipher.doFinal(bytes, IV, bytes.size - IV))
        }.getOrNull() // the key is gone (restored backup, wiped Keystore): just sign in again
    }

    @Synchronized
    override fun set(name: String, value: String?) {
        cache[name] = value
        if (value == null) return prefs.edit().remove(name).apply()
        val saved = runCatching {
            val cipher = Cipher.getInstance(MODE).apply { init(Cipher.ENCRYPT_MODE, key()) }
            Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray()), Base64.NO_WRAP)
        }.getOrElse { PLAIN + value } // some phones ship a broken Keystore: app-private storage beats crashing
        prefs.edit().putString(name, saved).apply()
    }

    private companion object {
        const val ALIAS = "gamenap-secrets"
        const val MODE = "AES/GCM/NoPadding"
        const val IV = 12
        const val PLAIN = "plain:"
    }
}
