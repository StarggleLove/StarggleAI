package com.ai.stargglechat.data.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BackupManifestTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun manifest(
        format: String = BackupFormat.FULL_FORMAT,
        formatVersion: Int = BackupFormat.FORMAT_VERSION,
        dbVersion: Int = 4
    ) = BackupManifest(
        format = format,
        formatVersion = formatVersion,
        createdAt = 1_760_000_000_000L,
        appVersionName = "1.0",
        appVersionCode = 1,
        dbVersion = dbVersion,
        identity = BackupIdentity(
            kind = "guest",
            activeUserId = "local_1",
            localUserId = "local_1"
        ),
        tables = listOf(
            BackupTableMeta("room_card", listOf("room_id", "user_id"), listOf("room_id"), 1)
        )
    )

    @Test
    fun `manifest round trip keeps fields`() {
        val file = File(tempFolder.root, BackupFormat.MANIFEST_ENTRY)
        BackupManifestCodec.write(file, manifest())
        val restored = BackupManifestCodec.read(file)

        assertEquals(BackupFormat.FULL_FORMAT, restored.format)
        assertEquals("local_1", restored.identity.activeUserId)
        assertEquals(1, restored.tables.size)
    }

    @Test
    fun `future db version is rejected`() {
        try {
            BackupManifestCodec.validate(manifest(dbVersion = 99), BackupFormat.FULL_FORMAT, 4)
            fail("未来版本备份应被拒绝")
        } catch (e: BackupValidationException) {
            // expected
        }
    }

    @Test
    fun `older db version is accepted`() {
        BackupManifestCodec.validate(manifest(dbVersion = 3), BackupFormat.FULL_FORMAT, 4)
    }

    @Test
    fun `wrong format is rejected`() {
        try {
            BackupManifestCodec.validate(manifest(format = BackupFormat.WORK_FORMAT), BackupFormat.FULL_FORMAT, 4)
            fail("格式不匹配应被拒绝")
        } catch (e: BackupValidationException) {
            // expected
        }
    }

    @Test
    fun `future format version is rejected`() {
        try {
            BackupManifestCodec.validate(
                manifest(formatVersion = BackupFormat.FORMAT_VERSION + 1),
                BackupFormat.FULL_FORMAT,
                4
            )
            fail("未来格式版本应被拒绝")
        } catch (e: BackupValidationException) {
            // expected
        }
    }
}
