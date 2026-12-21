package com.mudlej.bareed.internal

import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID

internal data class StoredReport(val id: String, val lastModified: Long)

internal sealed class ReportRead {
    data class Text(val text: String) : ReportRead()
    object Missing : ReportRead()
    object Failed : ReportRead()
}

internal open class ReportStore(
    root: File,
    private val maxStored: Int,
    private val maxAgeMillis: Long,
    private val now: () -> Long,
) {
    private val pendingDir = File(root, "pending")
    private val approvedDir = File(root, "approved")

    open fun newId(): String = UUID.randomUUID().toString().lowercase(Locale.ROOT)

    open fun savePending(id: String, json: String): Boolean {
        if (!isValidId(id)) return false
        return try {
            if (!ensureDir(pendingDir)) return false
            val target = File(pendingDir, "$id.json")
            val temp = File(pendingDir, "$id.json.tmp")
            var output: FileOutputStream? = null
            try {
                output = FileOutputStream(temp)
                output.write(json.toByteArray(Charsets.UTF_8))
                output.flush()
                output.fd.sync()
                output.close()
                output = null
                if (temp.renameTo(target)) {
                    true
                } else {
                    deleteQuietly(temp)
                    false
                }
            } catch (_: Throwable) {
                try {
                    output?.close()
                } catch (_: Throwable) {
                }
                deleteQuietly(temp)
                false
            }
        } catch (_: Throwable) {
            false
        }
    }

    open fun readPending(id: String): String? {
        return when (val result = readReport(pendingDir, id)) {
            is ReportRead.Text -> result.text
            else -> null
        }
    }

    open fun readApproved(id: String): ReportRead = readReport(approvedDir, id)

    open fun approve(id: String): Boolean {
        if (!isValidId(id)) return false
        return try {
            val source = File(pendingDir, "$id.json")
            if (!source.isFile) return false
            if (!ensureDir(approvedDir)) return false
            source.renameTo(File(approvedDir, "$id.json"))
        } catch (_: Throwable) {
            false
        }
    }

    open fun discardPending(id: String): Boolean = discard(pendingDir, id)

    open fun discardApproved(id: String): Boolean = discard(approvedDir, id)

    open fun pending(): List<StoredReport> = listReports(pendingDir)

    open fun approved(): List<StoredReport> = listReports(approvedDir)

    open fun sweep() {
        try {
            val current = now()
            val keptPending = sweepDir(pendingDir, current)
            val keptApproved = sweepDir(approvedDir, current)
            applyStoredLimit(keptPending, keptApproved)
        } catch (_: Throwable) {
        }
    }

    private fun readReport(dir: File, id: String): ReportRead {
        if (!isValidId(id)) return ReportRead.Missing
        return try {
            val file = File(dir, "$id.json")
            when {
                !file.exists() -> ReportRead.Missing
                !file.isFile -> ReportRead.Failed
                else -> ReportRead.Text(file.readText(Charsets.UTF_8))
            }
        } catch (_: Throwable) {
            ReportRead.Failed
        }
    }

    private fun discard(dir: File, id: String): Boolean {
        if (!isValidId(id)) return false
        return try {
            val file = File(dir, "$id.json")
            file.isFile && file.delete()
        } catch (_: Throwable) {
            false
        }
    }

    private fun listReports(dir: File): List<StoredReport> {
        return try {
            val files = dir.listFiles() ?: return emptyList()
            files.asSequence()
                .filter { it.isFile }
                .mapNotNull { file ->
                    val id = idFromName(file.name) ?: return@mapNotNull null
                    StoredReport(id, file.lastModified())
                }
                .sortedBy { it.lastModified }
                .toList()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun applyStoredLimit(pending: List<File>, approved: List<File>) {
        if (maxStored <= 0) {
            pending.forEach { deleteQuietly(it) }
            approved.forEach { deleteQuietly(it) }
            return
        }
        var excess = pending.size + approved.size - maxStored
        if (excess <= 0) return
        for (file in pending) {
            if (excess <= 0) break
            deleteQuietly(file)
            excess--
        }
        for (file in approved) {
            if (excess <= 0) break
            deleteQuietly(file)
            excess--
        }
    }

    private fun sweepDir(dir: File, current: Long): List<File> {
        return try {
            val files = dir.listFiles() ?: return emptyList()
            files.filter { it.isFile && it.name.endsWith(".json.tmp") }.forEach { file ->
                if (current - file.lastModified() > 60000L) {
                    deleteQuietly(file)
                }
            }
            val reports = files
                .filter { it.isFile && idFromName(it.name) != null }
                .sortedBy { it.lastModified() }
            val kept = mutableListOf<File>()
            reports.forEach { file ->
                if (current - file.lastModified() > maxAgeMillis) {
                    deleteQuietly(file)
                } else {
                    kept.add(file)
                }
            }
            kept
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun idFromName(name: String): String? {
        if (!name.endsWith(".json")) return null
        val id = name.substring(0, name.length - 5)
        return if (isValidId(id)) id else null
    }

    private fun isValidId(id: String): Boolean = ID_PATTERN.matches(id)

    private fun ensureDir(dir: File): Boolean {
        return try {
            dir.isDirectory || dir.mkdirs()
        } catch (_: Throwable) {
            false
        }
    }

    private fun deleteQuietly(file: File) {
        try {
            file.delete()
        } catch (_: Throwable) {
        }
    }

    private companion object {
        val ID_PATTERN = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    }
}
