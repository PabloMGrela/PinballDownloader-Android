package io.github.pablomgrela.pinballdl.net

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The user's own site accounts. Passwords are encrypted with an Android Keystore key
 * that never leaves the device; nothing is sent anywhere except to the site itself.
 */
object Credentials {
    data class Cred(val user: String, val password: String)

    private const val ALIAS = "pinballdl_credentials"
    private lateinit var prefs: SharedPreferences

    fun init(ctx: Context) {
        prefs = ctx.getSharedPreferences("credentials", Context.MODE_PRIVATE)
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return gen.generateKey()
    }

    private fun encrypt(s: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val ct = c.doFinal(s.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(ct, Base64.NO_WRAP)
    }

    private fun decrypt(s: String): String? = runCatching {
        val (iv, ct) = s.split(":").map { Base64.decode(it, Base64.NO_WRAP) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        String(c.doFinal(ct), Charsets.UTF_8)
    }.getOrNull()

    fun user(site: String): String = prefs.getString("$site.user", "") ?: ""

    /** Replaces the encrypted store (tests on the JVM, where there is no Keystore). */
    var source: ((String) -> Cred?)? = null

    fun get(site: String): Cred? {
        source?.let { return it(site) }
        val u = user(site)
        val p = prefs.getString("$site.pass", null)?.let(::decrypt) ?: return null
        if (u.isBlank() || p.isEmpty()) return null
        return Cred(u, p)
    }

    fun has(site: String): Boolean = get(site) != null

    fun set(site: String, user: String, password: String) {
        val e = prefs.edit()
        if (user.isBlank() || password.isEmpty()) {
            e.remove("$site.user").remove("$site.pass")
        } else {
            e.putString("$site.user", user.trim()).putString("$site.pass", encrypt(password))
        }
        e.apply()
    }
}
