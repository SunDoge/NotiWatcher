package com.example.notiwatcher

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** One non-exportable wrapping key per app installation. The provider generates a new IV per write. */
internal object LocalCipher {
  private const val ALIAS = "notiwatcher.local.v1"
  private const val IV_BYTES = 12
  private val key: SecretKey by lazy {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    store.getKey(ALIAS, null) as? SecretKey ?: KeyGenerator
      .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
      .apply {
        init(
          KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build(),
        )
      }.generateKey()
  }

  fun encrypt(value: String, purpose: String): ByteArray {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, key)
    check(cipher.iv.size == IV_BYTES)
    cipher.updateAAD(purpose.encodeToByteArray())
    return cipher.iv + cipher.doFinal(value.encodeToByteArray())
  }

  fun decrypt(bytes: ByteArray, purpose: String): String {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, IV_BYTES))
    cipher.updateAAD(purpose.encodeToByteArray())
    return cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).decodeToString()
  }
}
