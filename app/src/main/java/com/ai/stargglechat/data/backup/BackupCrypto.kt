package com.ai.stargglechat.data.backup

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.CipherOutputStream
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * 备份加密容器（不引入第三方依赖）：
 *
 *   "SGBK"(4B) | version(1B) | salt(16B) | iv(12B) | AES-256-GCM 密文
 *
 * 口令经 PBKDF2 派生；GCM 自带完整性校验，密码错误/文件损坏会直接失败。
 */
object BackupCrypto {
    private const val MAGIC = "SGBK"
    private const val VERSION: Byte = 1
    private const val SALT_LEN = 16
    private const val IV_LEN = 12
    private const val TAG_BITS = 128
    private const val ITERATIONS = 120_000
    private const val KEY_BITS = 256

    /** 头部记录 KDF 算法，保证 API 24/25 生成的备份能在新系统解密，反之亦然。 */
    private const val KDF_SHA256: Byte = 1
    private const val KDF_SHA1: Byte = 2

    private val random = SecureRandom()

    fun isEncrypted(file: File): Boolean {
        if (!file.exists() || file.length() < 4) return false
        return file.inputStream().use { input ->
            val header = ByteArray(4)
            val read = input.read(header)
            read == 4 && header.contentEquals(MAGIC.toByteArray(Charsets.US_ASCII))
        }
    }

    fun isEncrypted(input: InputStream): Boolean {
        return try {
            if (!input.markSupported()) return false
            input.mark(4)
            val header = ByteArray(4)
            val read = input.read(header)
            input.reset()
            read == 4 && header.contentEquals(MAGIC.toByteArray(Charsets.US_ASCII))
        } catch (e: Exception) {
            false
        }
    }

    /** 加密 source 并写入 dest；本方法会关闭 dest。 */
    fun encrypt(source: File, dest: OutputStream, password: CharArray) {
        val salt = ByteArray(SALT_LEN).also { random.nextBytes(it) }
        val iv = ByteArray(IV_LEN).also { random.nextBytes(it) }
        val (factory, kdfId) = createKeyFactory()
        val key = deriveKey(password, salt, factory)
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(key, "AES"),
                GCMParameterSpec(TAG_BITS, iv)
            )
            dest.write(MAGIC.toByteArray(Charsets.US_ASCII))
            dest.write(VERSION.toInt())
            dest.write(kdfId.toInt())
            dest.write(salt)
            dest.write(iv)
            CipherOutputStream(dest, cipher).use { cipherOut ->
                source.inputStream().use { input -> input.copyTo(cipherOut) }
            }
        } catch (e: Exception) {
            throw BackupValidationException("加密备份失败: ${e.message}")
        }
    }

    /**
     * 解密 source 到 dest。密码错误或文件被篡改时抛 BackupValidationException。
     * 本方法会关闭 source 的读取流（由调用方打开的流需自行传入）。
     */
    fun decrypt(source: File, dest: File, password: CharArray) {
        dest.delete()
        try {
            source.inputStream().use { raw ->
                val magic = ByteArray(4)
                if (raw.read(magic) != 4 || !magic.contentEquals(MAGIC.toByteArray(Charsets.US_ASCII))) {
                    throw BackupValidationException("不是有效的加密备份文件")
                }
                val version = raw.read()
                if (version != VERSION.toInt()) {
                    throw BackupValidationException("备份加密版本不受支持")
                }
                val kdfId = raw.read().toByte()
                val factory = keyFactoryFor(kdfId)
                val salt = ByteArray(SALT_LEN).also { readFully(raw, it) }
                val iv = ByteArray(IV_LEN).also { readFully(raw, it) }
                val key = deriveKey(password, salt, factory)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(
                    Cipher.DECRYPT_MODE,
                    SecretKeySpec(key, "AES"),
                    GCMParameterSpec(TAG_BITS, iv)
                )
                // 不用 CipherInputStream：部分 Android 版本在 GCM tag 校验失败时不抛异常。
                // 流式 update + doFinal 能保证 AEADBadTagException 被触发。
                dest.outputStream().use { out ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val read = raw.read(buffer)
                        if (read < 0) break
                        val chunk = cipher.update(buffer, 0, read)
                        if (chunk != null) out.write(chunk)
                    }
                    val tail = cipher.doFinal()
                    if (tail != null) out.write(tail)
                }
            }
        } catch (e: BackupValidationException) {
            dest.delete()
            throw e
        } catch (e: Exception) {
            dest.delete()
            throw BackupValidationException("密码错误或备份文件已损坏")
        }
    }

    private fun readFully(input: InputStream, target: ByteArray) {
        var offset = 0
        while (offset < target.size) {
            val read = input.read(target, offset, target.size - offset)
            if (read <= 0) throw BackupValidationException("加密备份文件不完整")
            offset += read
        }
    }

    private fun createKeyFactory(): Pair<SecretKeyFactory, Byte> {
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256") to KDF_SHA256
        } catch (e: Exception) {
            // minSdk 24/25 部分设备没有 SHA256 变体；算法 id 会写入头部，旧系统备份仍可在新系统解密
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1") to KDF_SHA1
        }
    }

    private fun keyFactoryFor(kdfId: Byte): SecretKeyFactory = when (kdfId) {
        KDF_SHA256 -> try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        } catch (e: Exception) {
            throw BackupValidationException("当前设备不支持该备份的加密算法")
        }
        KDF_SHA1 -> SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
        else -> throw BackupValidationException("备份使用了未知的加密算法")
    }

    private fun deriveKey(
        password: CharArray,
        salt: ByteArray,
        factory: SecretKeyFactory
    ): ByteArray {
        val spec = PBEKeySpec(password, salt, ITERATIONS, KEY_BITS)
        return factory.generateSecret(spec).encoded
    }
}
