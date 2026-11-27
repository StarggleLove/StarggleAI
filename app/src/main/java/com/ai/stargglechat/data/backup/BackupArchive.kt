package com.ai.stargglechat.data.backup

import java.io.BufferedOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

object BackupArchive {

    fun zipDirectory(sourceDir: File, zipFile: File) {
        val files = sourceDir.walkTopDown()
            .filter { it.isFile }
            .sortedBy { it.relativeTo(sourceDir).invariantSeparatorsPath }
            .toList()
        ZipOutputStream(BufferedOutputStream(zipFile.outputStream())).use { zip ->
            files.forEach { file ->
                val entryName = file.relativeTo(sourceDir).invariantSeparatorsPath
                zip.putNextEntry(ZipEntry(entryName))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    /** 解压到 destDir，带 zip-slip 与体积上限防护。 */
    fun unzipToDirectory(zipFile: File, destDir: File) {
        destDir.mkdirs()
        val destRoot = destDir.canonicalFile
        val destPrefix = destRoot.path + File.separator
        ZipFile(zipFile).use { zip ->
            val entries = zip.entries()
            var count = 0
            var total = 0L
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                count++
                if (count > BackupFormat.MAX_ZIP_ENTRIES) {
                    throw BackupValidationException("备份文件条目过多，可能已损坏")
                }
                val target = File(destRoot, entry.name).canonicalFile
                if (!target.path.startsWith(destPrefix) && target.path != destRoot.path) {
                    throw BackupValidationException("备份文件包含非法路径")
                }
                if (entry.isDirectory) {
                    target.mkdirs()
                    continue
                }
                target.parentFile?.mkdirs()
                zip.getInputStream(entry).use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        var entryBytes = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            entryBytes += read
                            total += read
                            if (entryBytes > BackupFormat.MAX_ENTRY_BYTES) {
                                throw BackupValidationException("备份文件内单个文件过大")
                            }
                            if (total > BackupFormat.MAX_UNCOMPRESSED_BYTES) {
                                throw BackupValidationException("备份文件解压后体积过大")
                            }
                            output.write(buffer, 0, read)
                        }
                    }
                }
            }
        }
    }
}
