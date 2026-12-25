package com.example.relaynet.data

import android.content.Context
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * Encrypt private traffic with AES-GCM and RSA-OAEP. Fail closed on an unavailable or invalid key.
 * Existing key preferences are retained for this upgrade; Android Keystore migration is future work.
 * First-seen peer keys are pinned (TOFU), not independently verified identities.
 */
class CryptoEngine(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("relaynet_crypto_prefs", Context.MODE_PRIVATE)
    private val encoder = Base64.getEncoder()
    private val decoder = Base64.getDecoder()

    init {
        synchronized(keyLock) {
            if (!prefs.contains("my_public_key") || !prefs.contains("my_private_key")) {
                val generator = KeyPairGenerator.getInstance("RSA")
                generator.initialize(2048)
                val pair = generator.generateKeyPair()
                check(prefs.edit()
                    .putString("my_public_key", encoder.encodeToString(pair.public.encoded))
                    .putString("my_private_key", encoder.encodeToString(pair.private.encoded))
                    .commit()) { "Unable to persist mesh identity keys" }
            }
        }
    }

    fun getMyPublicKeyBase64(): String = prefs.getString("my_public_key", "") ?: ""

    fun getPeerPublicKey(peerId: String): String = prefs.getString("peer_pub_$peerId", "") ?: ""

    fun savePeerPublicKey(peerId: String, encoded: String): Boolean = synchronized(keyLock) {
        try {
            val publicKey = KeyFactory.getInstance("RSA")
                .generatePublic(X509EncodedKeySpec(decoder.decode(encoded))) as RSAPublicKey
            if (publicKey.modulus.bitLength() < 2048 || peerId.isBlank()) return@synchronized false
            val canonical = encoder.encodeToString(publicKey.encoded)
            val existing = getPeerPublicKey(peerId)
            if (existing.isNotEmpty()) return@synchronized existing == canonical
            prefs.edit().putString("peer_pub_$peerId", canonical).commit()
        } catch (_: Exception) {
            false
        }
    }

    fun encryptForPeer(plainText: String, peerId: String, associatedData: String): String? = try {
        val publicKey = KeyFactory.getInstance("RSA")
            .generatePublic(X509EncodedKeySpec(decoder.decode(getPeerPublicKey(peerId))))
        AuthenticatedPayload.encrypt(plainText, publicKey, associatedData)
    } catch (_: Exception) {
        null
    }

    fun decryptMessage(encryptedPayload: String, associatedData: String): String? = try {
        val privateKey = KeyFactory.getInstance("RSA").generatePrivate(
            PKCS8EncodedKeySpec(decoder.decode(prefs.getString("my_private_key", "") ?: ""))
        )
        AuthenticatedPayload.decrypt(encryptedPayload, privateKey, associatedData)
    } catch (_: Exception) {
        null
    }

    companion object {
        private val keyLock = Any()
    }
}
