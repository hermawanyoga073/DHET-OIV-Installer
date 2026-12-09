package com.dhet.oivinstaller.oiv

import com.dhet.oivinstaller.engine.PayloadSource
import com.dhet.oivinstaller.engine.Rpf7Engine
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.File
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

data class OivMetadata(
    val name: String,
    val version: String,
    val author: String,
    val description: String,
    val iconBytes: ByteArray?
)

sealed class OivOp {
    abstract val archiveStack: List<String>

    data class AddFile(
        override val archiveStack: List<String>,
        val sourceInZip: String,
        val targetPath: String
    ) : OivOp()

    data class DeleteFile(
        override val archiveStack: List<String>,
        val targetPath: String
    ) : OivOp()

    data class XmlEdit(
        override val archiveStack: List<String>,
        val targetPath: String,
        val action: String, // "add" | "remove" | "replace"
        val xpath: String,
        val snippet: String
    ) : OivOp()

    data class TextEdit(
        override val archiveStack: List<String>,
        val targetPath: String,
        val action: String, // "add" | "replace" | "delete"
        val content: String,
        val replaceTarget: String = ""
    ) : OivOp()
}

data class OivPackage(
    val file: File,
    val metadata: OivMetadata,
    val operations: List<OivOp>,
    val warnings: List<String>
)

data class MasterBackupInfo(
    val folder: File,
    val createdDate: String,
    val gameRoot: String,
    val fileCount: Int,
    val totalSize: Long
)

data class InstalledModRecord(
    val file: File,
    val modName: String,
    val date: String,
    val gameRoot: String,
    val createdPaths: List<String>,
    val modifiedPaths: List<String>
)

object BackupManager {
    val BACKUP_ROOT = File("/storage/emulated/0/DHET_OIV_Backups")
    val MASTER_DIR = File(BACKUP_ROOT, "master_ori")
    val MASTER_FILES_DIR = File(MASTER_DIR, "files")
    val MASTER_MANIFEST = File(MASTER_DIR, "manifest.txt")
    val MODS_DIR = File(BACKUP_ROOT, "installed_mods")

    private fun normalizeAbs(path: String): String = File(path).absolutePath

    private fun readMasterMap(): LinkedHashMap<String, String> {
        val map = LinkedHashMap<String, String>()
        if (!MASTER_MANIFEST.isFile) return map
        MASTER_MANIFEST.readLines().forEach { line ->
            if (line.startsWith("RESTORE|")) {
                val p = line.split("|")
                if (p.size >= 3) map[normalizeAbs(p[1])] = p[2]
            }
        }
        return map
    }

    fun getMasterBackup(): MasterBackupInfo? {
        if (!MASTER_MANIFEST.isFile) return null
        val lines = MASTER_MANIFEST.readLines()
        var date = "-"
        var gameRoot = ""
        val relFiles = mutableListOf<String>()
        for (l in lines) {
            when {
                l.startsWith("DATE=") -> date = l.removePrefix("DATE=")
                l.startsWith("GAME_ROOT=") -> gameRoot = l.removePrefix("GAME_ROOT=")
                l.startsWith("RESTORE|") -> {
                    val p = l.split("|")
                    if (p.size >= 3) relFiles.add(p[2])
                }
            }
        }
        if (relFiles.isEmpty()) return null
        var totalSize = 0L
        var validCount = 0
        for (rf in relFiles) {
            val f = File(MASTER_FILES_DIR, rf)
            if (f.isFile) {
                totalSize += f.length()
                validCount++
            }
        }
        if (validCount == 0) return null
        return MasterBackupInfo(MASTER_DIR, date, gameRoot, validCount, totalSize)
    }

    fun isPathBackedUpInMaster(absPath: String): Boolean {
        val norm = normalizeAbs(absPath)
        val map = readMasterMap()
        val rel = map[norm] ?: return false
        return File(MASTER_FILES_DIR, rel).isFile
    }

    fun isPathCreatedByAnyMod(absPath: String): Boolean {
        val norm = normalizeAbs(absPath)
        return listInstalledMods().any { mod ->
            mod.createdPaths.any { normalizeAbs(it).equals(norm, ignoreCase = true) }
        }
    }

    fun backupOriginalOnce(targetFile: File, gameRoot: File, log: (String) -> Unit): Boolean {
        if (!targetFile.isFile) return false
        val norm = normalizeAbs(targetFile.absolutePath)
        if (isPathBackedUpInMaster(norm)) {
            log("[BACKUP] Lewati (ori sudah ada di Master Backup): ${targetFile.name}")
            return false
        }
        if (isPathCreatedByAnyMod(norm)) {
            log("[BACKUP] Lewati (file buatan mod, tidak dibackup): ${targetFile.name}")
            return false
        }

        MASTER_FILES_DIR.mkdirs()
        val rootNorm = gameRoot.absolutePath.trimEnd('/') + "/"
        val relPath = if (norm.startsWith(rootNorm, ignoreCase = true)) {
            norm.substring(rootNorm.length)
        } else {
            "ext_${norm.hashCode().toUInt()}/${targetFile.name}"
        }

        val dstFile = File(MASTER_FILES_DIR, relPath)
        dstFile.parentFile?.mkdirs()

        val needBytes = targetFile.length() + 128L * 1024L * 1024L
        if (BACKUP_ROOT.usableSpace < needBytes) {
            throw IllegalStateException("Ruang penyimpanan tidak cukup untuk Master Backup ${targetFile.name}.")
        }

        log("[MASTER BACKUP] Menyimpan ori: $relPath (${Rpf7Engine.formatBytes(targetFile.length())})")
        targetFile.copyTo(dstFile, overwrite = true)

        val isNewManifest = !MASTER_MANIFEST.isFile
        if (isNewManifest) {
            val now = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date())
            MASTER_MANIFEST.writeText("DATE=$now\nGAME_ROOT=${gameRoot.absolutePath}\n")
        }
        MASTER_MANIFEST.appendText("RESTORE|$norm|$relPath\n")
        return true
    }

    fun saveInstalledMod(
        modName: String,
        gameRoot: File,
        createdPaths: List<String>,
        modifiedPaths: List<String>
    ): File {
        MODS_DIR.mkdirs()
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val safeName = modName.replace(Regex("[^A-Za-z0-9._-]"), "_").take(40).ifBlank { "mod" }
        val modFile = File(MODS_DIR, "${ts}_${safeName}.mod")
        val now = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date())

        val lines = mutableListOf<String>()
        lines.add("NAME=$modName")
        lines.add("DATE=$now")
        lines.add("GAME_ROOT=${gameRoot.absolutePath}")
        createdPaths.distinct().forEach { lines.add("CREATED|${normalizeAbs(it)}") }
        modifiedPaths.distinct().forEach { lines.add("MODIFIED|${normalizeAbs(it)}") }
        modFile.writeText(lines.joinToString("\n"))
        return modFile
    }

    fun listInstalledMods(): List<InstalledModRecord> {
        if (!MODS_DIR.isDirectory) return emptyList()
        return MODS_DIR.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".mod", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() }
            ?.mapNotNull { f ->
                val lines = runCatching { f.readLines() }.getOrNull() ?: return@mapNotNull null
                val name = lines.firstOrNull { it.startsWith("NAME=") }?.removePrefix("NAME=") ?: f.nameWithoutExtension
                val date = lines.firstOrNull { it.startsWith("DATE=") }?.removePrefix("DATE=") ?: "-"
                val gRoot = lines.firstOrNull { it.startsWith("GAME_ROOT=") }?.removePrefix("GAME_ROOT=") ?: ""
                val created = lines.filter { it.startsWith("CREATED|") }.map { it.removePrefix("CREATED|") }
                val modified = lines.filter { it.startsWith("MODIFIED|") }.map { it.removePrefix("MODIFIED|") }
                InstalledModRecord(f, name, date, gRoot, created, modified)
            } ?: emptyList()
    }

    private fun pruneEmptyParents(startDir: File?, stopDir: File) {
        val protectedNames = setOf("game", "mods", "update", "android", "x64", "dlcpacks", "levels", "gta5")
        var cur = startDir
        val stopAbs = stopDir.absolutePath.trimEnd('/')
        while (cur != null && cur.isDirectory) {
            val curAbs = cur.absolutePath.trimEnd('/')
            if (curAbs.equals(stopAbs, ignoreCase = true) || !curAbs.startsWith(stopAbs, ignoreCase = true)) break
            if (cur.name.lowercase() in protectedNames) break
            val children = cur.listFiles()
            if (children == null || children.isEmpty()) {
                val parent = cur.parentFile
                cur.delete()
                cur = parent
            } else {
                break
            }
        }
    }

    private fun tryFallbackVanilla(absPath: String, gameRoot: File): Boolean {
        val modsPrefix = File(gameRoot, "mods").absolutePath.trimEnd('/') + "/"
        if (!absPath.startsWith(modsPrefix, ignoreCase = true)) return false
        val rel = absPath.substring(modsPrefix.length)
        val vanilla = File(gameRoot, rel)
        return vanilla.isFile
    }

    fun uninstallMod(mod: InstalledModRecord, log: (String) -> Unit) {
        log("=== UNINSTALL MOD: ${mod.modName} ===")
        val gameRoot = File(mod.gameRoot.ifBlank { "/storage/emulated/0/com.thegwchr.fuzzy/files/game" })
        val others = listInstalledMods().filter { it.file.absolutePath != mod.file.absolutePath }
        val otherCreated = others.flatMap { it.createdPaths }.map { normalizeAbs(it).lowercase() }.toSet()
        val otherModified = others.flatMap { it.modifiedPaths }.map { normalizeAbs(it).lowercase() }.toSet()
        val masterMap = readMasterMap()

        var deletedCount = 0
        var restoredCount = 0
        var sharedCount = 0

        for (rawPath in mod.createdPaths) {
            val norm = normalizeAbs(rawPath)
            val f = File(norm)
            if (norm.lowercase() in otherCreated || norm.lowercase() in otherModified) {
                log("[LEWATI] ${f.name} masih dipakai mod lain.")
                sharedCount++
                continue
            }
            if (f.exists()) {
                if (f.delete()) {
                    log("[HAPUS] ${f.name}")
                    deletedCount++
                    pruneEmptyParents(f.parentFile, gameRoot)
                }
            }
        }

        for (rawPath in mod.modifiedPaths) {
            val norm = normalizeAbs(rawPath)
            val f = File(norm)
            if (norm.lowercase() in otherModified || norm.lowercase() in otherCreated) {
                log("[INFO] ${f.name} juga diubah oleh mod lain — pakai 'Restore Semua ke Ori' untuk reset total.")
                sharedCount++
                continue
            }
            val relBak = masterMap[norm]
            val bakFile = if (relBak != null) File(MASTER_FILES_DIR, relBak) else null
            if (bakFile != null && bakFile.isFile) {
                f.parentFile?.mkdirs()
                bakFile.copyTo(f, overwrite = true)
                log("[RESTORE ORI] ${f.name} dikembalikan dari Master Backup.")
                restoredCount++
            } else if (f.exists() && tryFallbackVanilla(norm, gameRoot)) {
                if (f.delete()) {
                    log("[HAPUS SALINAN MOD] ${f.name} dihapus (kembali ke file ori game).")
                    deletedCount++
                    pruneEmptyParents(f.parentFile, gameRoot)
                }
            }
        }

        mod.file.delete()
        log("[SELESAI] Uninstall '${mod.modName}': $deletedCount file dihapus, $restoredCount file ori dipulihkan" +
            if (sharedCount > 0) ", $sharedCount file dibagi mod lain." else ".")
    }

    fun restoreMasterAll(log: (String) -> Unit) {
        log("=== RESTORE SEMUA KE ORI ===")
        val allMods = listInstalledMods()
        var removedModsFiles = 0
        for (mod in allMods) {
            val gRoot = File(mod.gameRoot.ifBlank { "/storage/emulated/0/com.thegwchr.fuzzy/files/game" })
            for (cp in mod.createdPaths) {
                val f = File(cp)
                if (f.exists() && f.delete()) {
                    removedModsFiles++
                    log("[HAPUS FILE MOD] ${f.name}")
                    pruneEmptyParents(f.parentFile, gRoot)
                }
            }
            mod.file.delete()
        }

        val masterMap = readMasterMap()
        var restored = 0
        for ((absTarget, relBak) in masterMap) {
            val src = File(MASTER_FILES_DIR, relBak)
            val dst = File(absTarget)
            if (src.isFile) {
                dst.parentFile?.mkdirs()
                src.copyTo(dst, overwrite = true)
                restored++
                log("[RESTORE ORI] ${dst.name}")
            } else {
                log("[PERINGATAN] File cadangan hilang: $relBak")
            }
        }
        log("[SELESAI] $removedModsFiles file mod dihapus, $restored file ori dipulihkan ke kondisi awal.")
    }

    fun deleteMasterBackup(): Boolean = MASTER_DIR.deleteRecursively()

    fun listLegacyBackups(): List<File> {
        if (!BACKUP_ROOT.isDirectory) return emptyList()
        return BACKUP_ROOT.listFiles()
            ?.filter { it.isDirectory && it.name != "master_ori" && it.name != "installed_mods" }
            ?: emptyList()
    }

    fun deleteLegacyBackups(): Int {
        var cnt = 0
        for (dir in listLegacyBackups()) {
            if (dir.deleteRecursively()) cnt++
        }
        return cnt
    }
}

object OivEngine {
    private var onVanillaCloned: ((File) -> Unit)? = null

    fun parseOiv(oivFile: File): OivPackage {
        val ops = mutableListOf<OivOp>()
        val warnings = mutableListOf<String>()

        ZipFile(oivFile).use { zip ->
            val entries = zip.entries().toList()
            val asmEntry = entries.firstOrNull {
                it.name.replace("\\", "/").equals("assembly.xml", ignoreCase = true)
            } ?: throw IllegalStateException("File assembly.xml tidak ditemukan di dalam ${oivFile.name}.")

            val iconEntry = entries.firstOrNull {
                it.name.replace("\\", "/").equals("icon.png", ignoreCase = true)
            }
            val iconBytes = iconEntry?.let { zip.getInputStream(it).readBytes() }

            val dbf = DocumentBuilderFactory.newInstance()
            val doc = zip.getInputStream(asmEntry).use { dbf.newDocumentBuilder().parse(it) }
            doc.documentElement.normalize()

            val metaEl = firstChildElement(doc.documentElement, "metadata")
            val name = childText(metaEl, "name").ifBlank { oivFile.nameWithoutExtension }
            val verEl = firstChildElement(metaEl, "version")
            val vMaj = childText(verEl, "major").ifBlank { "1" }
            val vMin = childText(verEl, "minor").ifBlank { "0" }
            val authEl = firstChildElement(metaEl, "author")
            val author = childText(authEl, "displayName").ifBlank { "Unknown" }
            val desc = childText(metaEl, "description").trim()

            val contentEl = firstChildElement(doc.documentElement, "content")
            if (contentEl != null) {
                walkContent(contentEl, emptyList(), ops, warnings)
            }

            return OivPackage(
                file = oivFile,
                metadata = OivMetadata(name, "$vMaj.$vMin", author, desc, iconBytes),
                operations = ops,
                warnings = warnings
            )
        }
    }

    private fun walkContent(
        el: Element,
        stack: List<String>,
        ops: MutableList<OivOp>,
        warnings: MutableList<String>
    ) {
        val nodes = el.childNodes
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            if (node.nodeType != Node.ELEMENT_NODE) continue
            val ch = node as Element
            when (ch.tagName.lowercase(Locale.US)) {
                "archive" -> {
                    val path = Rpf7Engine.normalizePath(ch.getAttribute("path"))
                    if (path.isNotEmpty()) {
                        walkContent(ch, stack + path, ops, warnings)
                    }
                }
                "add" -> {
                    val src = Rpf7Engine.normalizePath(ch.getAttribute("source"))
                    val dst = Rpf7Engine.normalizePath(ch.textContent ?: "")
                    if (src.isNotEmpty() && dst.isNotEmpty()) {
                        ops.add(OivOp.AddFile(stack, src, dst))
                    }
                }
                "delete" -> {
                    val dst = Rpf7Engine.normalizePath(ch.textContent ?: "")
                    if (dst.isNotEmpty()) {
                        ops.add(OivOp.DeleteFile(stack, dst))
                    }
                }
                "xml" -> {
                    val target = Rpf7Engine.normalizePath(ch.getAttribute("path"))
                    val xNodes = ch.childNodes
                    for (j in 0 until xNodes.length) {
                        val xn = xNodes.item(j)
                        if (xn.nodeType != Node.ELEMENT_NODE) continue
                        val xel = xn as Element
                        val act = xel.tagName.lowercase(Locale.US)
                        val xpath = xel.getAttribute("xpath")
                        val snippet = serializeInnerXml(xel).trim()
                        if (act in setOf("add", "remove", "replace")) {
                            ops.add(OivOp.XmlEdit(stack, target, act, xpath, snippet))
                        }
                    }
                }
                "text" -> {
                    val target = Rpf7Engine.normalizePath(ch.getAttribute("path"))
                    val tNodes = ch.childNodes
                    for (j in 0 until tNodes.length) {
                        val tn = tNodes.item(j)
                        if (tn.nodeType != Node.ELEMENT_NODE) continue
                        val tel = tn as Element
                        val act = tel.tagName.lowercase(Locale.US)
                        if (act in setOf("add", "replace", "delete")) {
                            ops.add(
                                OivOp.TextEdit(
                                    archiveStack = stack,
                                    targetPath = target,
                                    action = act,
                                    content = tel.textContent ?: "",
                                    replaceTarget = tel.getAttribute("line")
                                )
                            )
                        }
                    }
                }
                else -> {
                    warnings.add("Tag tidak standar dilewati: <${ch.tagName}>")
                }
            }
        }
    }

    fun installOiv(
        pkg: OivPackage,
        gameRoot: File,
        useModsFolder: Boolean,
        autoBackup: Boolean,
        autoPortAndroid: Boolean,
        cacheDir: File,
        log: (String) -> Unit,
        onProgress: (Float) -> Unit
    ) {
        if (!gameRoot.isDirectory) {
            throw IllegalStateException("Folder game tidak ditemukan: ${gameRoot.absolutePath}")
        }

        val workTmp = File(cacheDir, "dhet_work_${System.currentTimeMillis()}")
        workTmp.mkdirs()

        if (useModsFolder) {
            File(gameRoot, "mods").mkdirs()
        }
        val createdFiles = linkedSetOf<String>()
        val modifiedFiles = linkedSetOf<String>()
        val clonedFromVanilla = mutableSetOf<String>()
        val handledTargets = mutableSetOf<String>()

        onVanillaCloned = { f -> clonedFromVanilla.add(f.absolutePath) }

        if (autoBackup) {
            log("[BACKUP] Mode 1 Master Backup Ori aktif (file mod tidak akan menimpa backup).")
        } else {
            log("[BACKUP] Master Backup dimatikan; file mod tetap dicatat untuk Uninstall.")
        }

        fun backupTargetFile(targetFile: File) {
            val key = targetFile.absolutePath
            if (key in handledTargets) return
            handledTargets.add(key)

            if (!targetFile.exists() || key in clonedFromVanilla) {
                createdFiles.add(key)
                return
            }

            if (BackupManager.isPathCreatedByAnyMod(key)) {
                modifiedFiles.add(key)
                log("[BACKUP] Lewati (file hasil mod sebelumnya): ${targetFile.name}")
                return
            }

            modifiedFiles.add(key)
            if (autoBackup) {
                BackupManager.backupOriginalOnce(targetFile, gameRoot, log)
            }
        }

        try {
            ZipFile(pkg.file).use { zip ->
                val zipMap = zip.entries().toList().associateBy {
                    Rpf7Engine.normalizePath(it.name).lowercase(Locale.US)
                }

                fun extractZipSource(source: String, destFile: File) {
                    val norm = Rpf7Engine.normalizePath(source).lowercase(Locale.US)
                    val entry = zipMap["content/$norm"] ?: zipMap[norm]
                        ?: throw IllegalStateException("File sumber tidak ditemukan di .oiv: $source")
                    destFile.parentFile?.mkdirs()
                    zip.getInputStream(entry).use { ins ->
                        destFile.outputStream().use { outs -> ins.copyTo(outs, 65536) }
                    }
                }

                val looseOps = pkg.operations.filter { it.archiveStack.isEmpty() }
                val archiveGroups = pkg.operations
                    .filter { it.archiveStack.isNotEmpty() }
                    .groupBy { it.archiveStack.first() }

                val totalSteps = maxOf(1, looseOps.size + archiveGroups.size)
                var doneSteps = 0

                // === 1. PROSES FILE LEPAS (seperti dlcpacks/xxx/dlc.rpf) ===
                for (op in looseOps) {
                    when (op) {
                        is OivOp.AddFile -> {
                            val resolved = resolveDiskTarget(gameRoot, op.targetPath, useModsFolder, autoPortAndroid, isArchive = false)
                            backupTargetFile(resolved)
                            resolved.parentFile?.mkdirs()
                            extractZipSource(op.sourceInZip, resolved)
                            log("[PASANG FILE] ${resolved.relativeToOrSelf(gameRoot).path} (${Rpf7Engine.formatBytes(resolved.length())})")
                            if (autoPortAndroid && resolved.name.lowercase(Locale.US).endsWith(".rpf")) {
                                Rpf7Engine.smartPortDlcRpf(resolved, log)
                            }
                        }
                        is OivOp.DeleteFile -> {
                            val resolved = resolveDiskTarget(gameRoot, op.targetPath, useModsFolder, autoPortAndroid, isArchive = false)
                            if (resolved.exists()) {
                                backupTargetFile(resolved)
                                resolved.delete()
                                log("[HAPUS FILE] ${resolved.relativeToOrSelf(gameRoot).path}")
                            }
                        }
                        else -> log("[SKIP] Operasi teks/xml lepas dilewati.")
                    }
                    doneSteps++
                    onProgress(doneSteps.toFloat() / totalSteps.toFloat())
                }

                // === 2. PROSES ARSIP RPF (termasuk nested RPF) ===
                for ((topArchiveRaw, groupOps) in archiveGroups) {
                    val targetRpf = resolveDiskTarget(gameRoot, topArchiveRaw, useModsFolder, autoPortAndroid, isArchive = true)
                    log("\n=== ARSIP: ${targetRpf.relativeToOrSelf(gameRoot).path} ===")

                    // Jika pakai folder mods/ dan file belum ada di mods/, salin dulu dari base game
                    if (useModsFolder && !targetRpf.isFile) {
                        val baseRpf = resolveDiskTarget(gameRoot, topArchiveRaw, useModsFolder = false, autoPortAndroid = autoPortAndroid, isArchive = true)
                        if (baseRpf.isFile) {
                            val need = baseRpf.length() + 100L * 1024L * 1024L
                            if (gameRoot.usableSpace < need) {
                                throw IllegalStateException("Ruang kosong tidak cukup untuk menyalin ${baseRpf.name} ke mods/.")
                            }
                            log("[COPY TO MODS] Menyalin ${baseRpf.name} (${Rpf7Engine.formatBytes(baseRpf.length())})...")
                            targetRpf.parentFile?.mkdirs()
                            baseRpf.copyTo(targetRpf, overwrite = true)
                        } else {
                            log("[BUAT BARU] Membuat arsip RPF7 baru: ${targetRpf.name}")
                            Rpf7Engine.createEmptyRpf7(targetRpf)
                        }
                    }

                    if (!targetRpf.isFile) {
                        throw IllegalStateException("Arsip target tidak ditemukan: ${targetRpf.absolutePath}")
                    }
                    if (!Rpf7Engine.isRpf7Open(targetRpf)) {
                        throw IllegalStateException(
                            "${targetRpf.name} bukan format RPF7 OPEN (terenkripsi). " +
                                "Demi keamanan, pemasangan ke arsip ini dibatalkan."
                        )
                    }

                    backupTargetFile(targetRpf)

                    val directOps = groupOps.filter { it.archiveStack.size == 1 }
                    val nestedGroups = groupOps
                        .filter { it.archiveStack.size > 1 }
                        .groupBy { it.archiveStack[1] }

                    val outerEntries = Rpf7Engine.listEntries(targetRpf)
                    val outerUpserts = linkedMapOf<String, PayloadSource>()
                    val outerDeletes = linkedSetOf<String>()

                    // 2a. Tangani nested RPF di dalam targetRpf
                    for ((nestedRaw, nOps) in nestedGroups) {
                        val nestedInternal = resolveInternalRpfPath(outerEntries, nestedRaw, autoPortAndroid)
                        log("  -> Nested RPF: $nestedInternal")
                        val tmpNested = File(workTmp, "nested_${System.nanoTime()}_${File(nestedInternal).name}")
                        val extracted = Rpf7Engine.extractEntryToFile(targetRpf, nestedInternal, tmpNested)
                        if (!extracted) {
                            log("  [BUAT NESTED] $nestedInternal belum ada, membuat baru...")
                            Rpf7Engine.createEmptyRpf7(tmpNested)
                        }
                        if (!Rpf7Engine.isRpf7Open(tmpNested)) {
                            log("[SKIP] Nested RPF $nestedInternal terenkripsi, dilewati (skip).")
                            tmpNested.delete()
                            continue
                        }
                        val nEntries = Rpf7Engine.listEntries(tmpNested)
                        val nUpserts = linkedMapOf<String, PayloadSource>()
                        val nDeletes = linkedSetOf<String>()
                        applyOpBatchToMap(
                            rpfFile = tmpNested,
                            entries = nEntries,
                            ops = nOps,
                            autoPortAndroid = autoPortAndroid,
                            extractZip = ::extractZipSource,
                            workTmp = workTmp,
                            upserts = nUpserts,
                            deletes = nDeletes,
                            log = log
                        )
                        Rpf7Engine.applyChanges(tmpNested, nUpserts, nDeletes, log)
                        outerUpserts[nestedInternal] = PayloadSource.FileRef(tmpNested)
                    }

                    // 2b. Tangani file langsung di dalam targetRpf
                    applyOpBatchToMap(
                        rpfFile = targetRpf,
                        entries = outerEntries,
                        ops = directOps,
                        autoPortAndroid = autoPortAndroid,
                        extractZip = ::extractZipSource,
                        workTmp = workTmp,
                        upserts = outerUpserts,
                        deletes = outerDeletes,
                        log = log
                    )

                    Rpf7Engine.applyChanges(targetRpf, outerUpserts, outerDeletes, log)
                    doneSteps++
                    onProgress(doneSteps.toFloat() / totalSteps.toFloat())
                }

                val modLabel = pkg.metadata.name.ifBlank { pkg.file.nameWithoutExtension }
            if (createdFiles.isNotEmpty() || modifiedFiles.isNotEmpty()) {
                BackupManager.saveInstalledMod(
                    modName = modLabel,
                    gameRoot = gameRoot,
                    createdPaths = createdFiles.toList(),
                    modifiedPaths = modifiedFiles.toList()
                )
                log("[UNINSTALL READY] Mod '$modLabel' dicatat (${createdFiles.size} file baru, ${modifiedFiles.size} file diubah).")
            }
                log("\n[SUKSES] ${pkg.metadata.name} berhasil dipasang!")
            }
        } finally {
            onVanillaCloned = null
            workTmp.deleteRecursively()
        }
    }

    private fun applyOpBatchToMap(
        rpfFile: File,
        entries: List<com.dhet.oivinstaller.engine.RpfEntry>,
        ops: List<OivOp>,
        autoPortAndroid: Boolean,
        extractZip: (String, File) -> Unit,
        workTmp: File,
        upserts: MutableMap<String, PayloadSource>,
        deletes: MutableSet<String>,
        log: (String) -> Unit
    ) {
        val textBuffers = linkedMapOf<String, String>()

        fun getTextBuffer(internalPath: String): String {
            return textBuffers.getOrPut(internalPath) {
                Rpf7Engine.readTextFile(rpfFile, internalPath)?.first ?: ""
            }
        }

        for (op in ops) {
            when (op) {
                is OivOp.AddFile -> {
                    val dst = resolveInternalRpfPath(entries, op.targetPath, autoPortAndroid)
                    val tmpOut = File(workTmp, "add_${System.nanoTime()}_${File(dst).name}")
                    extractZip(op.sourceInZip, tmpOut)
                    if (autoPortAndroid && tmpOut.name.lowercase(Locale.US).endsWith(".rpf")) {
                        Rpf7Engine.smartPortDlcRpf(tmpOut, log)
                    }
                    upserts[dst] = PayloadSource.FileRef(tmpOut)
                }
                is OivOp.DeleteFile -> {
                    val dst = resolveInternalRpfPath(entries, op.targetPath, autoPortAndroid)
                    deletes.add(dst)
                }
                is OivOp.XmlEdit -> {
                    val dst = resolveInternalRpfPath(entries, op.targetPath, autoPortAndroid)
                    val cur = getTextBuffer(dst)
                    val updated = applyXmlSnippet(cur, op.action, op.xpath, op.snippet, log, dst)
                    textBuffers[dst] = updated
                }
                is OivOp.TextEdit -> {
                    val dst = resolveInternalRpfPath(entries, op.targetPath, autoPortAndroid)
                    val cur = getTextBuffer(dst)
                    val updated = when (op.action) {
                        "add" -> if (cur.contains(op.content.trim())) cur else "$cur\n${op.content}"
                        "delete" -> cur.replace(op.content, "")
                        "replace" -> if (op.replaceTarget.isNotEmpty()) cur.replace(op.replaceTarget, op.content) else op.content
                        else -> cur
                    }
                    textBuffers[dst] = updated
                    log("  [TEXT ${op.action.uppercase()}] $dst")
                }
            }
        }

        for ((path, txt) in textBuffers) {
            upserts[path] = PayloadSource.Bytes(txt.toByteArray(StandardCharsets.UTF_8))
        }
    }

    private fun applyXmlSnippet(
        xmlText: String,
        action: String,
        xpath: String,
        snippet: String,
        log: (String) -> Unit,
        targetName: String
    ): String {
        if (snippet.isBlank()) return xmlText
        val parentTag = xpath.trim().split("/").lastOrNull { it.isNotBlank() }
            ?.substringBefore("[")
            ?: return xmlText

        return when (action) {
            "add" -> {
                val cleanSnippet = snippet.trim()
                if (xmlText.contains(cleanSnippet, ignoreCase = true)) {
                    log("  [XML SKIP] Sudah ada di $targetName: $cleanSnippet")
                    xmlText
                } else {
                    val closeRegex = Regex("</$parentTag\\s*>", RegexOption.IGNORE_CASE)
                    val match = closeRegex.find(xmlText)
                    if (match != null) {
                        log("  [XML ADD] $targetName -> $cleanSnippet")
                        xmlText.substring(0, match.range.first) +
                            "\t\t$cleanSnippet\n\t" +
                            xmlText.substring(match.range.first)
                    } else {
                        log("  [XML WARN] Tag </$parentTag> tidak ditemukan di $targetName")
                        xmlText
                    }
                }
            }
            "remove" -> {
                val clean = snippet.trim()
                if (xmlText.contains(clean, ignoreCase = true)) {
                    log("  [XML REMOVE] $targetName -> $clean")
                    xmlText.replace(clean, "")
                } else xmlText
            }
            else -> xmlText
        }
    }

    private fun resolveDiskTarget(
        gameRoot: File,
        rawPath: String,
        useModsFolder: Boolean,
        autoPortAndroid: Boolean,
        isArchive: Boolean
    ): File {
        var p = Rpf7Engine.normalizePath(rawPath)
        if (p.startsWith("mods/", ignoreCase = true)) {
            p = p.substring(5)
        }
        val baseDir = if (useModsFolder) File(gameRoot, "mods") else gameRoot

        if (autoPortAndroid) {
            val ported = portX64ToAndroidPath(p)
            val fPorted = File(baseDir, ported)
            val fOrig = File(baseDir, p)
            if (isArchive) {
                if (fPorted.isFile) return fPorted
                if (File(gameRoot, ported).isFile) return fPorted
                if (fOrig.isFile || File(gameRoot, p).isFile) return fOrig
                return fPorted
            }
            return fPorted
        }
        return File(baseDir, p)
    }

    private fun resolveInternalRpfPath(
        entries: List<com.dhet.oivinstaller.engine.RpfEntry>,
        rawPath: String,
        autoPortAndroid: Boolean
    ): String {
        val norm = Rpf7Engine.normalizePath(rawPath)
        val byLow = entries.associateBy { it.path.lowercase(Locale.US) }
        if (autoPortAndroid) {
            val ported = portX64ToAndroidPath(norm)
            byLow[ported.lowercase(Locale.US)]?.let { return it.path }
            byLow[norm.lowercase(Locale.US)]?.let { return it.path }
            return ported
        }
        return byLow[norm.lowercase(Locale.US)]?.path ?: norm
    }

    private fun portX64ToAndroidPath(path: String): String {
        val parts = path.split("/")
        return parts.joinToString("/") { seg ->
            when {
                seg.equals("x64", ignoreCase = true) -> "android"
                seg.matches(Regex("^x64[a-z0-9_]*\\.rpf$", RegexOption.IGNORE_CASE)) ->
                    "android" + seg.substring(3)
                else -> seg
            }
        }
    }

    private fun firstChildElement(parent: Element?, name: String): Element? {
        if (parent == null) return null
        val nodes = parent.childNodes
        for (i in 0 until nodes.length) {
            val n = nodes.item(i)
            if (n.nodeType == Node.ELEMENT_NODE && (n as Element).tagName.equals(name, ignoreCase = true)) {
                return n
            }
        }
        return null
    }

    private fun childText(parent: Element?, name: String): String =
        firstChildElement(parent, name)?.textContent?.trim() ?: ""

    private fun serializeInnerXml(el: Element): String {
        val sb = StringBuilder()
        val nodes = el.childNodes
        for (i in 0 until nodes.length) {
            serializeNode(nodes.item(i), sb)
        }
        return sb.toString()
    }

    private fun serializeNode(node: Node, sb: StringBuilder) {
        when (node.nodeType) {
            Node.TEXT_NODE -> sb.append(node.textContent)
            Node.ELEMENT_NODE -> {
                val e = node as Element
                sb.append("<").append(e.tagName)
                val attrs = e.attributes
                for (i in 0 until attrs.length) {
                    val a = attrs.item(i)
                    sb.append(" ").append(a.nodeName).append("=\"").append(a.nodeValue).append("\"")
                }
                val ch = e.childNodes
                if (ch.length == 0) {
                    sb.append("/>")
                } else {
                    sb.append(">")
                    for (i in 0 until ch.length) serializeNode(ch.item(i), sb)
                    sb.append("</").append(e.tagName).append(">")
                }
            }
        }
    }
}
