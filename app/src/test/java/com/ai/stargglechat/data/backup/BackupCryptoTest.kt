package com.ai.stargglechat.data.backup

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BackupCryptoTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sourceFile(content: ByteArray): File {
        val file = tempFolder.newFile("source.bin")
        file.writeBytes(content)
        return file
    }

    @Test
    fun `password round trip restores original bytes`() {
        val original = ByteArray(4096) { (it * 31 % 251).toByte() }
        val source = sourceFile(original)
        val encrypted = tempFolder.newFile("backup.scbak")
        val decrypted = File(tempFolder.root, "restored.bin")
        val password = "正确密码-123".toCharArray()

        BackupCrypto.encrypt(source, encrypted.outputStream(), password)
        assertTrue(BackupCrypto.isEncrypted(encrypted))

        BackupCrypto.decrypt(encrypted, decrypted, password)
        assertArrayEquals(original, decrypted.readBytes())
    }

    @Test
    fun `wrong password fails and leaves no output`() {
        val source = sourceFile("hello starggle".toByteArray())
        val encrypted = tempFolder.newFile("backup.scbak")
        val decrypted = File(tempFolder.root, "restored.bin")
        BackupCrypto.encrypt(source, encrypted.outputStream(), "right".toCharArray())

        try {
            BackupCrypto.decrypt(encrypted, decrypted, "wrong".toCharArray())
            fail("应因 GCM 校验失败而抛异常")
        } catch (e: BackupValidationException) {
            assertFalse(decrypted.exists())
        }
    }

    @Test
    fun `tampered ciphertext fails`() {
        val source = sourceFile("0123456789abcdef".toByteArray())
        val encrypted = tempFolder.newFile("backup.scbak")
        val password = "secret".toCharArray()
        BackupCrypto.encrypt(source, encrypted.outputStream(), password)

        val bytes = encrypted.readBytes()
        bytes[bytes.size - 1] = (bytes.last().toInt() xor 0x01).toByte()
        encrypted.writeBytes(bytes)

        try {
            BackupCrypto.decrypt(encrypted, File(tempFolder.root, "out.bin"), password)
            fail("篡改后的密文不应通过校验")
        } catch (e: BackupValidationException) {
            // expected
        }
    }

    @Test
    fun `plain zip is not treated as encrypted`() {
        val plain = tempFolder.newFile("plain.zip")
        plain.writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00))
        assertFalse(BackupCrypto.isEncrypted(plain))
    }
}
