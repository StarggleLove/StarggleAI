package com.ai.stargglechat.data.backup

import com.google.gson.GsonBuilder
import java.io.File

object BackupManifestCodec {
    private val gson = GsonBuilder().setPrettyPrinting().create()

    fun write(file: File, manifest: BackupManifest) {
        file.writeText(gson.toJson(manifest), Charsets.UTF_8)
    }

    fun read(file: File): BackupManifest {
        if (!file.exists()) throw BackupValidationException("备份缺少 manifest.json")
        return try {
            gson.fromJson(file.readText(Charsets.UTF_8), BackupManifest::class.java)
                ?: throw BackupValidationException("备份清单为空")
        } catch (e: BackupValidationException) {
            throw e
        } catch (e: Exception) {
            throw BackupValidationException("备份清单解析失败")
        }
    }

    fun validate(
        manifest: BackupManifest,
        expectedFormat: String,
        currentDbVersion: Int
    ) {
        if (manifest.format != expectedFormat) {
            throw BackupValidationException("备份类型不匹配")
        }
        if (manifest.formatVersion <= 0 ||
            manifest.formatVersion > BackupFormat.FORMAT_VERSION
        ) {
            throw BackupValidationException("备份格式版本不受支持，请升级应用")
        }
        if (manifest.dbVersion <= 0) {
            throw BackupValidationException("备份缺少数据库版本信息")
        }
        if (manifest.dbVersion > currentDbVersion) {
            throw BackupValidationException("备份来自更新版本的应用，请先升级应用再恢复")
        }
        if (manifest.tables.isEmpty() && manifest.format == BackupFormat.FULL_FORMAT) {
            // 允许空库备份，但必须显式带有表结构清单为空
            return
        }
    }
}
