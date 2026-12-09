package com.makriq.iris.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface SecretStore {
    fun write(plain: String)
    fun read(): String?
    fun clear()
}

/**
 * Hardware-backed AES-256-GCM encrypted file store with atomic temp-file swap.
 */
class SecureStore(context: Context, fileName: String = "session_v2.bin") : SecretStore {

    private val file = File(context.filesDir, fileName)
    private val tempFile = File(context.filesDir, "$fileName.tmp")
    private val lock = Any()

    override fun write(plain: String) = synchronized(lock) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = cipher.iv
        val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))

        FileOutputStream(tempFile).use { out ->
            out.write(iv.size)
            out.write(iv)
            out.write(body)
            out.flush()
            runCatching { out.fd.sync() }
        }
        if (!tempFile.renameTo(file)) {
            file.writeBytes(tempFile.readBytes())
            runCatching { tempFile.delete() }
        }
    }

    override fun read(): String? = synchronized(lock) {
        if (!file.exists()) return null
        return try {
            val raw = file.readBytes()
            if (raw.size < 2) return null
            val ivSize = raw[0].toInt() and 0xFF
            if (raw.size < 1 + ivSize) return null
            val iv = raw.copyOfRange(1, 1 + ivSize)
            val body = raw.copyOfRange(1 + ivSize, raw.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(body), Charsets.UTF_8)
        } catch (cryptoErr: GeneralSecurityException) {
            Log.w(TAG, "Encrypted session is unreadable (key reset?), clearing", cryptoErr)
            clear()
            null
        } catch (ioErr: Exception) {
            Log.w(TAG, "Failed reading session file", ioErr)
            null
        }
    }

    override fun clear() {
        synchronized(lock) {
            runCatching { file.delete() }
            runCatching { tempFile.delete() }
        }
    }

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val TAG = "SecureStore"
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "iris_session_v2_key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
