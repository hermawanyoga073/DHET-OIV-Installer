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

data class BackupRecord(
    val folder: File,
    val modName: String,
    val date: String,
    val gameRoot: String,
    val entriesCount: Int,
    val totalSize: Long
)

object BackupManager {
    val BACKUP_ROOT = File("/storage/emulated/0/DHET_OIV_Backups")

    fun listBackups(): List<BackupRecord> {
        if (!BACKUP_ROOT.isDirectory) return emptyList()
        return BACKUP_ROOT.listFiles()
            ?.filter { it.isDirectory && File(it, "manifest.txt").isFile }
            ?.sortedByDescending { it.lastModified() }
            ?.map { dir ->
                val lines = File(dir, "manifest.txt").readLines()
                val modName = lines.firstOrNull { it.startsWith("MOD=") }?.substringAfter("MOD=") ?: dir.name
                val date = lines.firstOrNull { it.startsWith("DATE=") }?.substringAfter("DATE=") ?: "-"
                val gameRoot = lines.firstOrNull { it.startsWith("ROOT=") }?.substringAfter("ROOT=") ?: "-"
                val entries = lines.count { it.startsWith("RESTORE|") || it.startsWith("CREATED|") }
                val totalSz = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                BackupRecord(dir, modName, date, gameRoot, entries, totalSz)
            } ?: emptyList()
    }

    fun restoreBackup(record: BackupRecord, log: (String) -> Unit) {
        val manifest = File(record.folder, "manifest.txt")
        if (!manifest.isFile) throw IllegalStateException("manifest.txt tidak ditemukan.")
        val lines = manifest.readLines()
        log("=== RESTORE: ${record.modName} ===")
        for (ln in lines) {
            when {
                ln.startsWith("RESTORE|") -> {
                    val parts = ln.split("|")
                    if (parts.size >= 3) {
                        val orig = File(parts[1])
                        val bak = File(record.folder, parts[2])
                        if (bak.isFile) {
                            orig.parentFile?.mkdirs()
                            bak.copyTo(orig, overwrite = true)
                            log("[RESTORE] ${orig.name} -> ${orig.parent}")
                        } else {
                            log("[SKIP] File backup hilang: ${bak.name}")
                        }
                    }
                }
                ln.startsWith("CREATED|") -> {
                    val created = File(ln.substringAfter("CREATED|"))
                    if (created.exists()) {
                        created.deleteRecursively()
                        log("[HAPUS BARU] ${created.absolutePath}")
                    }
                }
            }
        }
        log("[SELESAI] Restore berhasil dijalankan.")
    }

    fun deleteBackup(record: BackupRecord): Boolean = record.folder.deleteRecursively()
}

object OivEngine {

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

        val manifestLines = mutableListOf<String>()
        val backedUpTargets = mutableSetOf<String>()
        var backupFolder: File? = null

        if (autoBackup) {
            val slug = pkg.metadata.name.lowercase(Locale.US)
                .replace(Regex("[^a-z0-9]+"), "_")
                .trim('_')
                .ifBlank { "mod" }
            val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            backupFolder = File(BackupManager.BACKUP_ROOT, "${slug}_$ts").apply { mkdirs() }
            manifestLines.add("MOD=${pkg.metadata.name}")
            manifestLines.add("DATE=${SimpleDateFormat("dd-MM-yyyy HH:mm", Locale.US).format(Date())}")
            manifestLines.add("ROOT=${gameRoot.absolutePath}")
            log("[BACKUP] Folder backup: ${backupFolder.name}")
        }

        fun backupTargetFile(targetFile: File) {
            if (!autoBackup || backupFolder == null) return
            val key = targetFile.absolutePath
            if (key in backedUpTargets) return
            if (targetFile.isFile) {
                val need = targetFile.length() + 100L * 1024L * 1024L
                if (backupFolder.usableSpace < need) {
                    throw IllegalStateException(
                        "Penyimpanan tidak cukup untuk backup ${targetFile.name} " +
                            "(butuh ${Rpf7Engine.formatBytes(targetFile.length())}, " +
                            "sisa ${Rpf7Engine.formatBytes(backupFolder.usableSpace)})."
                    )
                }
                val bakName = "${backedUpTargets.size}_${targetFile.name}"
                log("[BACKUP] Menyalin ${targetFile.name} (${Rpf7Engine.formatBytes(targetFile.length())})...")
                targetFile.copyTo(File(backupFolder, bakName), overwrite = true)
                manifestLines.add("RESTORE|${targetFile.absolutePath}|$bakName")
                backedUpTargets.add(key)
            } else {
                manifestLines.add("CREATED|${targetFile.absolutePath}")
                backedUpTargets.add(key)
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
                            throw IllegalStateException("Nested RPF $nestedInternal terenkripsi, tidak dapat diedit.")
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

                if (autoBackup && backupFolder != null) {
                    File(backupFolder, "manifest.txt").writeText(manifestLines.joinToString("\n"))
                }
                log("\n[SUKSES] ${pkg.metadata.name} berhasil dipasang!")
            }
        } finally {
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
