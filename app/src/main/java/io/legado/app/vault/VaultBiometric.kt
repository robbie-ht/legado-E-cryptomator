package io.legado.app.vault

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import io.legado.app.utils.getPrefString
import io.legado.app.utils.putPrefString
import io.legado.app.utils.removePref
import splitties.init.appCtx
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 指纹解锁用的主密钥封装
 *
 * 主密钥用 AndroidKeyStore 里的 AES 密钥加密后存 SharedPreferences。
 * 该 Keystore 密钥要求「用户认证」才能使用, 所以:
 * - 不开指纹/没过指纹验证, 拿不到可用的 Keystore 密钥, 解不出主密钥
 * - 没有密码也没有指纹时, 磁盘上只有密文
 */
object VaultBiometric {

    private const val KEY_ALIAS = "legado_vault_biometric_key"
    private const val PREF_WRAPPED = "vaultBiometricKey"
    private const val PREF_IV = "vaultBiometricIv"
    private const val PREF_ENABLED = "vaultBiometricEnabled"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val TAG_BITS = 128

    /** 是否启用过指纹解锁 */
    fun isEnabled(): Boolean =
        appCtx.getPrefString(PREF_ENABLED) == "1" && !appCtx.getPrefString(PREF_WRAPPED).isNullOrEmpty()

    /**
     * 初始化: 生成(或复用)Keystore 密钥并返回待认证的 Cipher.
     * 加密时用于包裹主密钥, 解密时用于取出主密钥.
     */
    fun createEncryptCipher(): Cipher? = runCatching {
        val key = getOrCreateKey()
        Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, key)
        }
    }.getOrNull()

    fun createDecryptCipher(): Cipher? = runCatching {
        val key = getOrCreateKey()
        val iv = appCtx.getPrefString(PREF_IV)?.let {
            Base64.decode(it, Base64.NO_WRAP)
        } ?: return null
        Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        }
    }.getOrNull()

    /** 指纹验证成功后, 用 cipher 加密主密钥并保存 */
    fun saveKey(cipher: Cipher, masterKey: ByteArray): Boolean = runCatching {
        val encrypted = cipher.doFinal(masterKey)
        val iv = cipher.iv
        appCtx.putPrefString(PREF_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
        appCtx.putPrefString(PREF_WRAPPED, Base64.encodeToString(encrypted, Base64.NO_WRAP))
        appCtx.putPrefString(PREF_ENABLED, "1")
        true
    }.getOrDefault(false)

    /** 指纹验证成功后, 取出主密钥 */
    fun loadKey(cipher: Cipher): ByteArray? = runCatching {
        val encrypted = appCtx.getPrefString(PREF_WRAPPED)?.let {
            Base64.decode(it, Base64.NO_WRAP)
        } ?: return null
        cipher.doFinal(encrypted).takeIf { it.size == VaultCrypto.KEY_SIZE }
    }.getOrElse { e ->
        // 录入了新指纹/锁屏方式变化, Keystore 密钥会失效, 清掉让用户重新用密码启用
        if (e is KeyPermanentlyInvalidatedException) {
            disable()
        }
        null
    }

    fun disable() {
        appCtx.removePref(PREF_WRAPPED)
        appCtx.removePref(PREF_IV)
        appCtx.removePref(PREF_ENABLED)
        runCatching {
            KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }.deleteEntry(KEY_ALIAS)
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let {
            return it.secretKey
        }
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE
        )
        val builder = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setUserAuthenticationParameters(
                0,
                KeyProperties.AUTH_BIOMETRIC_STRONG
            )
        } else {
            @Suppress("DEPRECATION")
            builder.setUserAuthenticationValidityDurationSeconds(-1)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            builder.setInvalidatedByBiometricEnrollment(true)
        }
        generator.init(builder.build())
        return generator.generateKey()
    }
}