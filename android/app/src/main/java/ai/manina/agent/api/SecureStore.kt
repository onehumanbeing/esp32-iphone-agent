// Secrets (the sign-in refresh token, a pasted Manina key) encrypted with an AES key that never leaves the Android
// Keystore; plain settings in the same small prefs file.
package ai.manina.agent.api

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SecureStore(context: Context) {
    private val prefs = context.getSharedPreferences("manina", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    fun putSecret(name: String, value: String?) {
        editSecret(name, value).apply()
    }

    /** Persist a lease transition before starting asynchronous work. */
    @Suppress("ApplySharedPref")
    fun commitSecret(name: String, value: String?) = editSecret(name, value).commit()

    private fun editSecret(name: String, value: String?): android.content.SharedPreferences.Editor {
        if (value.isNullOrEmpty()) return prefs.edit().remove(name)
        val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val sealed = c.iv + c.doFinal(value.toByteArray(Charsets.UTF_8))
        return prefs.edit().putString(name, Base64.encodeToString(sealed, Base64.NO_WRAP))
    }

    /** Null when missing or unreadable (e.g. the Keystore key was wiped): the person signs in again. */
    fun secret(name: String): String? = runCatching {
        val sealed = Base64.decode(prefs.getString(name, null) ?: return null, Base64.NO_WRAP)
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, 12))
        String(c.doFinal(sealed, 12, sealed.size - 12), Charsets.UTF_8)
    }.getOrNull()

    fun get(name: String): String? = prefs.getString(name, null)
    fun put(name: String, value: String?) = prefs.edit().apply { if (value == null) remove(name) else putString(name, value) }.apply()
    fun flag(name: String) = prefs.getBoolean(name, false)
    fun setFlag(name: String, on: Boolean) = prefs.edit().putBoolean(name, on).apply()

    private companion object {
        const val ALIAS = "manina-secrets"
        const val TRANSFORM = "AES/GCM/NoPadding"
    }
}
