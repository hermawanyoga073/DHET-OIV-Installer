package com.dhet.oivinstaller.engine

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.Deflater
import java.util.zip.Inflater

sealed class PayloadSource {
    data class Bytes(val data: ByteArray) : PayloadSource()
    data class FileRef(val file: File) : PayloadSource()

    fun length(): Long = when (this) {
        is Bytes -> data.size.toLong()
        is FileRef -> file.length()
    }

    fun readAllBytes(): ByteArray = when (this) {
        is Bytes -> data
        is FileRef -> file.readBytes()
    }
}

data class RpfEntry(
    val index: Int,
    val name: String,
    val path: String,
    val nameOffset: Int,
    val isDir: Boolean,
    val isResource: Boolean,
    val fileSize: Int,
    val offsetSectors: Long,
    val f1: Long,
    val f2: Long
)

object Rpf7Engine {
    const val SECTOR_SIZE = 512L
    private const val MAGIC = "7FPR"
    private const val ENC_OPEN = "OPEN"

    fun isRpf7Open(file: File): Boolean {
        if (!file.isFile || file.length() < 16L) return false
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val hdr = ByteArray(16)
                if (raf.read(hdr) != 16) return false
                val magic = String(hdr, 0, 4, StandardCharsets.US_ASCII)
                val enc = String(hdr, 12, 4, StandardCharsets.US_ASCII)
                magic == MAGIC && enc == ENC_OPEN
            }
        } catch (_: Exception) {
            false
        }
    }

    fun createEmptyRpf7(file: File) {
        file.parentFile?.mkdirs()
        RandomAccessFile(file, "rw").use { raf ->
            raf.setLength(0)
            val hdr = ByteArray(16)
            "7FPR".toByteArray(StandardCharsets.US_ASCII).copyInto(hdr, 0)
            putU32(hdr, 4, 1L)
            putU32(hdr, 8, 1L)
            "OPEN".toByteArray(StandardCharsets.US_ASCII).copyInto(hdr, 12)
            raf.write(hdr)

            // Root directory entry
            val root = ByteArray(16)
            putU16(root, 0, 0)
            root[5] = 0xFF.toByte()
            root[6] = 0xFF.toByte()
            root[7] = 0x7F.toByte()
            putU32(root, 8, 1L)
            putU32(root, 12, 0L)
            raf.write(root)

            // Root name "\0"
            raf.writeByte(0)
            val pad = (2048 - (raf.filePointer % 2048)) % 2048
            if (pad > 0) raf.write(ByteArray(pad.toInt()))
        }
    }

    fun listEntries(file: File): List<RpfEntry> {
        RandomAccessFile(file, "r").use { raf ->
            val hdr = ByteArray(16)
            if (raf.read(hdr) != 16) throw IllegalStateException("File RPF terlalu pendek: ${file.name}")
            val magic = String(hdr, 0, 4, StandardCharsets.US_ASCII)
            val enc = String(hdr, 12, 4, StandardCharsets.US_ASCII)
            if (magic != MAGIC || enc != ENC_OPEN) {
                throw IllegalStateException("${file.name} bukan RPF7 OPEN ($magic/$enc) — terenkripsi, tidak bisa diedit.")
            }
            val count = getU32(hdr, 4).toInt()
            val namesLen = getU32(hdr, 8).toInt()
            if (count <= 0 || count > 100_000 || namesLen <= 0) {
                throw IllegalStateException("Header TOC tidak valid pada ${file.name}")
            }
            val rawToc = ByteArray(count * 16)
            raf.readFully(rawToc)
            val names = ByteArray(namesLen)
            raf.readFully(names)

            val rawList = ArrayList<RpfEntry>(count)
            for (i in 0 until count) {
                val base = i * 16
                val no = getU16(rawToc, base)
                val fs = getU24(rawToc, base + 2)
                val of24 = getU24(rawToc, base + 5)
                val isRes = (of24 and 0x800000) != 0
                val off = (of24 and 0x7FFFFF).toLong()
                val isDir = (!isRes) && off == 0x7FFFFFL
                val f1 = getU32(rawToc, base + 8)
                val f2 = getU32(rawToc, base + 12)
                val nm = readCString(names, no)
                rawList.add(RpfEntry(i, nm, "", no, isDir, isRes, fs, off, f1, f2))
            }

            val result = ArrayList<RpfEntry>(count)
            fun walk(idx: Int, prefix: String) {
                if (idx !in rawList.indices) return
                val e = rawList[idx]
                val curPath = if (prefix.isEmpty()) e.name else "$prefix/${e.name}"
                result.add(e.copy(path = curPath))
                if (e.isDir) {
                    val start = e.f1.toInt()
                    val cnt = e.f2.toInt()
                    for (c in start until (start + cnt)) {
                        walk(c, curPath)
                    }
                }
            }
            walk(0, "")
            return result
        }
    }

    fun getEntryStoredSize(raf: RandomAccessFile, e: RpfEntry): Long {
        if (e.isResource) {
            if (e.fileSize == 0xFFFFFF) {
                raf.seek(e.offsetSectors * SECTOR_SIZE)
                val b = ByteArray(16)
                raf.readFully(b)
                return ((b[7].toLong() and 0xFF)
                    or ((b[14].toLong() and 0xFF) shl 8)
                    or ((b[5].toLong() and 0xFF) shl 16)
                    or ((b[2].toLong() and 0xFF) shl 24))
            }
            return e.fileSize.toLong()
        }
        return if (e.fileSize > 0) e.fileSize.toLong() else e.f1
    }

    fun extractEntryToFile(rpfFile: File, internalPath: String, outFile: File): Boolean {
        val norm = normalizePath(internalPath)
        val entries = listEntries(rpfFile)
        val target = entries.firstOrNull { !it.isDir && it.path.equals(norm, ignoreCase = true) }
            ?: return false
        outFile.parentFile?.mkdirs()
        RandomAccessFile(rpfFile, "r").use { raf ->
            val storedSize = getEntryStoredSize(raf, target)
            raf.seek(target.offsetSectors * SECTOR_SIZE)
            if (!target.isResource && target.fileSize > 0 && target.f2 == 0L) {
                val raw = ByteArray(storedSize.toInt())
                raf.readFully(raw)
                val plain = tryDecompress(raw) ?: raw
                outFile.writeBytes(plain)
            } else {
                outFile.outputStream().use { os ->
                    copyStream(raf, os, storedSize)
                }
            }
        }
        return true
    }

    fun readTextFile(rpfFile: File, internalPath: String): Pair<String, Boolean>? {
        val norm = normalizePath(internalPath)
        val entries = listEntries(rpfFile)
        val target = entries.firstOrNull { !it.isDir && it.path.equals(norm, ignoreCase = true) }
            ?: return null
        if (target.isResource || target.f2 != 0L) return null
        RandomAccessFile(rpfFile, "r").use { raf ->
            val storedSize = getEntryStoredSize(raf, target)
            if (storedSize <= 0 || storedSize > 32L * 1024L * 1024L) return null
            val raw = ByteArray(storedSize.toInt())
            raf.seek(target.offsetSectors * SECTOR_SIZE)
            raf.readFully(raw)
            return if (target.fileSize > 0) {
                val plain = tryDecompress(raw) ?: return null
                Pair(String(plain, StandardCharsets.UTF_8), true)
            } else {
                Pair(String(raw, StandardCharsets.UTF_8), false)
            }
        }
    }

    fun applyChanges(
        rpfFile: File,
        upserts: Map<String, PayloadSource>,
        deletes: Set<String> = emptySet(),
        log: (String) -> Unit = {}
    ) {
        if (upserts.isEmpty() && deletes.isEmpty()) return

        val entries = listEntries(rpfFile)
        val existingFiles = entries
            .filter { !it.isDir && it.offsetSectors > 0 }
            .associateBy { it.path.lowercase(Locale.US) }

        val normUpserts = linkedMapOf<String, PayloadSource>()
        for ((k, v) in upserts) {
            normUpserts[normalizePath(k)] = v
        }
        val normDeletes = deletes.map { normalizePath(it).lowercase(Locale.US) }.toSet()

        val allExist = normDeletes.isEmpty() && normUpserts.keys.all {
            existingFiles.containsKey(it.lowercase(Locale.US))
        }

        if (allExist) {
            applyInPlaceOrAppend(rpfFile, existingFiles, normUpserts, log)
        } else {
            rebuildRpf7(rpfFile, entries, normUpserts, normDeletes, log)
        }
    }

    private fun applyInPlaceOrAppend(
        rpfFile: File,
        existingFiles: Map<String, RpfEntry>,
        upserts: Map<String, PayloadSource>,
        log: (String) -> Unit
    ) {
        RandomAccessFile(rpfFile, "rw").use { raf ->
            for ((path, src) in upserts) {
                val ent = existingFiles[path.lowercase(Locale.US)]!!
                val oldSz = getEntryStoredSize(raf, ent)
                val oldAlloc = ((oldSz + SECTOR_SIZE - 1) / SECTOR_SIZE) * SECTOR_SIZE
                val packed = packPayload(path, src, preferCompressed = (!ent.isResource && ent.fileSize > 0))
                val newLen = packed.storedSize
                val align = packed.align

                val newSector: Long
                val modeStr: String
                if (newLen <= oldAlloc && (ent.offsetSectors * SECTOR_SIZE) % align == 0L) {
                    newSector = ent.offsetSectors
                    raf.seek(newSector * SECTOR_SIZE)
                    writePackedPayload(raf, packed)
                    val rem = oldAlloc - newLen
                    if (rem > 0) writeZeros(raf, rem)
                    modeStr = "IN-PLACE"
                } else {
                    var endPos = raf.length()
                    raf.seek(endPos)
                    val padStart = (align - (endPos % align)) % align
                    if (padStart > 0) {
                        writeZeros(raf, padStart)
                        endPos += padStart
                    }
                    newSector = endPos / SECTOR_SIZE
                    writePackedPayload(raf, packed)
                    val padEnd = (SECTOR_SIZE - (newLen % SECTOR_SIZE)) % SECTOR_SIZE
                    if (padEnd > 0) writeZeros(raf, padEnd)
                    modeStr = "APPEND"
                }

                val rec = buildEntryRecord(
                    nameOffset = ent.nameOffset,
                    isResource = packed.isResource,
                    tocFileSize = packed.tocFileSize,
                    offsetSectors = newSector,
                    f1 = packed.f1,
                    f2 = packed.f2
                )
                raf.seek(16L + ent.index.toLong() * 16L)
                raf.write(rec)
                log("  [$modeStr] $path (${formatBytes(newLen)})")
            }
        }
    }

    private sealed class TreeNode(var name: String)
    private class DirNode(name: String) : TreeNode(name) {
        val children = linkedMapOf<String, TreeNode>()
        var assignedIndex = 0
        var firstChildIndex = 0
    }
    private class FileNode(
        name: String,
        val existing: RpfEntry?,
        val newPayload: PayloadSource?
    ) : TreeNode(name) {
        var assignedIndex = 0
        var writtenSector = 0L
        var writtenTocFs = 0
        var writtenIsRes = false
        var writtenF1 = 0L
        var writtenF2 = 0L
    }

    private fun rebuildRpf7(
        rpfFile: File,
        oldEntries: List<RpfEntry>,
        upserts: Map<String, PayloadSource>,
        deletes: Set<String>,
        log: (String) -> Unit
    ) {
        log("  [REBUILD TOC] Memperbarui struktur ${rpfFile.name}...")
        val root = DirNode("")

        fun ensureDir(parts: List<String>): DirNode {
            var cur = root
            for (p in parts) {
                val key = p.lowercase(Locale.US)
                val next = cur.children[key]
                cur = if (next is DirNode) {
                    next
                } else {
                    val created = DirNode(p)
                    cur.children[key] = created
                    created
                }
            }
            return cur
        }

        // 1. Masukkan semua entri lama yang tidak dihapus
        for (e in oldEntries) {
            if (e.index == 0) continue
            val low = e.path.lowercase(Locale.US)
            if (low in deletes || deletes.any { low.startsWith("$it/") }) continue
            val parts = e.path.split("/").filter { it.isNotEmpty() }
            if (parts.isEmpty()) continue
            if (e.isDir) {
                ensureDir(parts)
            } else {
                val parent = ensureDir(parts.dropLast(1))
                val fn = parts.last()
                parent.children[fn.lowercase(Locale.US)] = FileNode(fn, e, null)
            }
        }

        // 2. Masukkan/timpa entri baru dari upserts
        for ((path, src) in upserts) {
            val parts = path.split("/").filter { it.isNotEmpty() }
            if (parts.isEmpty()) continue
            val parent = ensureDir(parts.dropLast(1))
            val fn = parts.last()
            val prev = parent.children[fn.lowercase(Locale.US)] as? FileNode
            parent.children[fn.lowercase(Locale.US)] = FileNode(fn, prev?.existing, src)
        }

        // 3. Breadth-first flatten + sort alfabetis per folder (wajib GTA V)
        val flat = ArrayList<TreeNode>()
        val queue = ArrayDeque<DirNode>()
        root.assignedIndex = 0
        flat.add(root)
        queue.add(root)

        while (queue.isNotEmpty()) {
            val dir = queue.removeFirst()
            val sortedChildren = dir.children.values.sortedBy { it.name.lowercase(Locale.US) }
            dir.firstChildIndex = flat.size
            for (ch in sortedChildren) {
                val idx = flat.size
                flat.add(ch)
                when (ch) {
                    is DirNode -> {
                        ch.assignedIndex = idx
                        queue.add(ch)
                    }
                    is FileNode -> ch.assignedIndex = idx
                }
            }
        }

        // 4. Bangun tabel nama
        val namesOut = ByteArrayOutputStream()
        val nameOffsets = HashMap<String, Int>()
        fun getNameOff(name: String): Int {
            return nameOffsets.getOrPut(name) {
                val off = namesOut.size()
                namesOut.write(name.toByteArray(StandardCharsets.US_ASCII))
                namesOut.write(0)
                off
            }
        }
        getNameOff("") // Root "" di offset 0
        for (node in flat) {
            getNameOff(node.name)
        }
        val namesBytes = namesOut.toByteArray()

        val metaSize = 16L + flat.size.toLong() * 16L + namesBytes.size.toLong()
        val dataStart = ((metaSize + 2047L) / 2048L) * 2048L

        val tmpFile = File(rpfFile.parentFile, ".${rpfFile.name}.dhet_tmp")
        if (tmpFile.exists()) tmpFile.delete()

        try {
            RandomAccessFile(rpfFile, "r").use { srcRaf ->
                RandomAccessFile(tmpFile, "rw").use { dstRaf ->
                    dstRaf.setLength(0)
                    writeZeros(dstRaf, dataStart)

                    // 5. Tulis semua payload file
                    for (node in flat) {
                        if (node !is FileNode) continue
                        val align = if (node.name.lowercase(Locale.US).endsWith(".rpf")) 2048L else SECTOR_SIZE
                        var pos = dstRaf.filePointer
                        val padStart = (align - (pos % align)) % align
                        if (padStart > 0) {
                            writeZeros(dstRaf, padStart)
                            pos += padStart
                        }
                        node.writtenSector = pos / SECTOR_SIZE

                        if (node.newPayload != null) {
                            val packed = packPayload(
                                node.name,
                                node.newPayload,
                                preferCompressed = (node.existing?.let { !it.isResource && it.fileSize > 0 } ?: true)
                            )
                            writePackedPayload(dstRaf, packed)
                            val padEnd = (SECTOR_SIZE - (packed.storedSize % SECTOR_SIZE)) % SECTOR_SIZE
                            if (padEnd > 0) writeZeros(dstRaf, padEnd)
                            node.writtenIsRes = packed.isResource
                            node.writtenTocFs = packed.tocFileSize
                            node.writtenF1 = packed.f1
                            node.writtenF2 = packed.f2
                            log("  [TAMBAH/GANTI] ${node.name} (${formatBytes(packed.storedSize)})")
                        } else {
                            val old = node.existing!!
                            val sz = getEntryStoredSize(srcRaf, old)
                            srcRaf.seek(old.offsetSectors * SECTOR_SIZE)
                            copyRafToRaf(srcRaf, dstRaf, sz)
                            val padEnd = (SECTOR_SIZE - (sz % SECTOR_SIZE)) % SECTOR_SIZE
                            if (padEnd > 0) writeZeros(dstRaf, padEnd)
                            node.writtenIsRes = old.isResource
                            node.writtenTocFs = old.fileSize
                            node.writtenF1 = old.f1
                            node.writtenF2 = old.f2
                        }
                    }

                    // 6. Tulis Header + TOC + Names di awal file
                    dstRaf.seek(0)
                    val hdr = ByteArray(16)
                    MAGIC.toByteArray(StandardCharsets.US_ASCII).copyInto(hdr, 0)
                    putU32(hdr, 4, flat.size.toLong())
                    putU32(hdr, 8, namesBytes.size.toLong())
                    ENC_OPEN.toByteArray(StandardCharsets.US_ASCII).copyInto(hdr, 12)
                    dstRaf.write(hdr)

                    for (node in flat) {
                        val no = getNameOff(node.name)
                        val rec = when (node) {
                            is DirNode -> buildEntryRecord(
                                nameOffset = no,
                                isResource = false,
                                tocFileSize = 0,
                                offsetSectors = 0x7FFFFFL,
                                f1 = node.firstChildIndex.toLong(),
                                f2 = node.children.size.toLong()
                            )
                            is FileNode -> buildEntryRecord(
                                nameOffset = no,
                                isResource = node.writtenIsRes,
                                tocFileSize = node.writtenTocFs,
                                offsetSectors = node.writtenSector,
                                f1 = node.writtenF1,
                                f2 = node.writtenF2
                            )
                        }
                        dstRaf.write(rec)
                    }
                    dstRaf.write(namesBytes)
                }
            }

            // Atomic-ish swap
            val oldBackup = File(rpfFile.parentFile, ".${rpfFile.name}.dhet_old")
            if (oldBackup.exists()) oldBackup.delete()
            if (!rpfFile.renameTo(oldBackup)) {
                throw IllegalStateException("Gagal memindahkan ${rpfFile.name} sementara.")
            }
            if (!tmpFile.renameTo(rpfFile)) {
                oldBackup.renameTo(rpfFile)
                throw IllegalStateException("Gagal menyimpan hasil rebuild ${rpfFile.name}.")
            }
            oldBackup.delete()
        } catch (t: Throwable) {
            if (tmpFile.exists()) tmpFile.delete()
            throw t
        }
    }

    /**
     * Auto-port dlc.rpf PC ke Android:
     * Jika content.xml memakai %PLATFORM% dan di dalam RPF ada nama x64,
     * ubah x64 -> android secara aman + urutkan ulang TOC alfabetis.
     */
    fun smartPortDlcRpf(dlcFile: File, log: (String) -> Unit = {}): Boolean {
        if (!isRpf7Open(dlcFile)) return false
        val entries = listEntries(dlcFile)
        val hasX64 = entries.any { it.name.contains("x64", ignoreCase = true) }
        if (!hasX64) return false

        val contentXml = readTextFile(dlcFile, "content.xml")?.first ?: return false
        if (!contentXml.contains("%platform%", ignoreCase = true)) return false

        val regexX64 = Regex("x64", RegexOption.IGNORE_CASE)
        val minDataSector = entries.filter { !it.isDir && it.offsetSectors > 0 }.minOfOrNull { it.offsetSectors }
            ?: return false

        // Bangun nama baru dan urutan alfabetis per folder
        val namesOut = ByteArrayOutputStream()
        val nameMap = HashMap<String, Int>()
        fun intern(s: String): Int = nameMap.getOrPut(s) {
            val off = namesOut.size()
            namesOut.write(s.toByteArray(StandardCharsets.US_ASCII))
            namesOut.write(0)
            off
        }
        intern("")

        data class RenameEntry(val orig: RpfEntry, val newName: String, val newNo: Int)
        val byIdx = Array<RenameEntry?>(entries.size) { null }
        for (e in entries) {
            val nn = if (e.index == 0) "" else regexX64.replace(e.name, "android")
            byIdx[e.index] = RenameEntry(e, nn, intern(nn))
        }

        val ordered = byIdx.map { it!! }.toMutableList()
        for (e in entries) {
            if (e.isDir && e.f2 > 1) {
                val s = e.f1.toInt()
                val end = s + e.f2.toInt()
                if (s >= 0 && end <= ordered.size) {
                    val slice = ordered.subList(s, end).sortedBy { it.newName.lowercase(Locale.US) }
                    for (k in slice.indices) {
                        ordered[s + k] = slice[k]
                    }
                }
            }
        }

        val namesBytes = namesOut.toByteArray()
        val newMetaEnd = 16L + ordered.size.toLong() * 16L + namesBytes.size.toLong()
        if (newMetaEnd > minDataSector * SECTOR_SIZE) {
            log("  [PORT] Metadata dlc.rpf butuh rebuild penuh (dilewati otomatis).")
            return false
        }

        RandomAccessFile(dlcFile, "rw").use { raf ->
            raf.seek(0)
            val hdr = ByteArray(16)
            MAGIC.toByteArray(StandardCharsets.US_ASCII).copyInto(hdr, 0)
            putU32(hdr, 4, ordered.size.toLong())
            putU32(hdr, 8, namesBytes.size.toLong())
            ENC_OPEN.toByteArray(StandardCharsets.US_ASCII).copyInto(hdr, 12)
            raf.write(hdr)

            for (item in ordered) {
                val e = item.orig
                val rec = buildEntryRecord(
                    nameOffset = item.newNo,
                    isResource = e.isResource,
                    tocFileSize = e.fileSize,
                    offsetSectors = if (e.isDir) 0x7FFFFFL else e.offsetSectors,
                    f1 = e.f1,
                    f2 = e.f2
                )
                raf.write(rec)
            }
            raf.write(namesBytes)
            val rem = minDataSector * SECTOR_SIZE - newMetaEnd
            if (rem > 0) writeZeros(raf, rem)
        }
        log("  [AUTO-PORT] ${dlcFile.name}: x64 -> android (TOC disortir)")
        return true
    }

    private data class PackedPayload(
        val bytes: ByteArray?,
        val fileRef: File?,
        val headerOverride: ByteArray?,
        val storedSize: Long,
        val isResource: Boolean,
        val tocFileSize: Int,
        val f1: Long,
        val f2: Long,
        val align: Long
    )

    private fun packPayload(path: String, src: PayloadSource, preferCompressed: Boolean): PackedPayload {
        val low = path.lowercase(Locale.US)
        if (low.endsWith(".rpf")) {
            val len = src.length()
            return PackedPayload(
                bytes = (src as? PayloadSource.Bytes)?.data,
                fileRef = (src as? PayloadSource.FileRef)?.file,
                headerOverride = null,
                storedSize = len,
                isResource = false,
                tocFileSize = 0,
                f1 = len,
                f2 = 0L,
                align = 2048L
            )
        }

        // Cek apakah file RAGE Resource (RSC7)
        val first16 = ByteArray(16)
        val len = src.length()
        val has16 = if (len >= 16L) {
            when (src) {
                is PayloadSource.Bytes -> {
                    src.data.copyInto(first16, 0, 0, 16)
                    true
                }
                is PayloadSource.FileRef -> {
                    RandomAccessFile(src.file, "r").use { it.readFully(first16) }
                    true
                }
            }
        } else false

        if (has16 && String(first16, 0, 4, StandardCharsets.US_ASCII) == "RSC7") {
            val sysFlags = getU32(first16, 8)
            val gfxFlags = getU32(first16, 12)
            return if (len >= 0xFFFFFFL) {
                val ext = ByteArray(16)
                ext[7] = (len and 0xFF).toByte()
                ext[14] = ((len shr 8) and 0xFF).toByte()
                ext[5] = ((len shr 16) and 0xFF).toByte()
                ext[2] = ((len shr 24) and 0xFF).toByte()
                PackedPayload(
                    bytes = (src as? PayloadSource.Bytes)?.data,
                    fileRef = (src as? PayloadSource.FileRef)?.file,
                    headerOverride = ext,
                    storedSize = len,
                    isResource = true,
                    tocFileSize = 0xFFFFFF,
                    f1 = sysFlags,
                    f2 = gfxFlags,
                    align = SECTOR_SIZE
                )
            } else {
                PackedPayload(
                    bytes = (src as? PayloadSource.Bytes)?.data,
                    fileRef = (src as? PayloadSource.FileRef)?.file,
                    headerOverride = null,
                    storedSize = len,
                    isResource = true,
                    tocFileSize = len.toInt(),
                    f1 = sysFlags,
                    f2 = gfxFlags,
                    align = SECTOR_SIZE
                )
            }
        }

        // File biner / teks biasa
        if (preferCompressed && len > 64L && len < 16L * 1024L * 1024L) {
            val plain = src.readAllBytes()
            val comp = compressRawDeflate(plain)
            if (comp.size < plain.size && comp.size < 0xFFFFFE) {
                return PackedPayload(
                    bytes = comp,
                    fileRef = null,
                    headerOverride = null,
                    storedSize = comp.size.toLong(),
                    isResource = false,
                    tocFileSize = comp.size,
                    f1 = plain.size.toLong(),
                    f2 = 0L,
                    align = SECTOR_SIZE
                )
            }
            return PackedPayload(
                bytes = plain,
                fileRef = null,
                headerOverride = null,
                storedSize = plain.size.toLong(),
                isResource = false,
                tocFileSize = 0,
                f1 = plain.size.toLong(),
                f2 = 0L,
                align = SECTOR_SIZE
            )
        }

        return PackedPayload(
            bytes = (src as? PayloadSource.Bytes)?.data,
            fileRef = (src as? PayloadSource.FileRef)?.file,
            headerOverride = null,
            storedSize = len,
            isResource = false,
            tocFileSize = 0,
            f1 = len,
            f2 = 0L,
            align = SECTOR_SIZE
        )
    }

    private fun writePackedPayload(raf: RandomAccessFile, p: PackedPayload) {
        if (p.bytes != null) {
            if (p.headerOverride != null && p.bytes.size >= 16) {
                raf.write(p.headerOverride)
                raf.write(p.bytes, 16, p.bytes.size - 16)
            } else {
                raf.write(p.bytes)
            }
        } else if (p.fileRef != null) {
            RandomAccessFile(p.fileRef, "r").use { src ->
                if (p.headerOverride != null && p.storedSize >= 16) {
                    raf.write(p.headerOverride)
                    src.seek(16)
                    copyRafToRaf(src, raf, p.storedSize - 16)
                } else {
                    copyRafToRaf(src, raf, p.storedSize)
                }
            }
        }
    }

    private fun buildEntryRecord(
        nameOffset: Int,
        isResource: Boolean,
        tocFileSize: Int,
        offsetSectors: Long,
        f1: Long,
        f2: Long
    ): ByteArray {
        val rec = ByteArray(16)
        putU16(rec, 0, nameOffset)
        rec[2] = (tocFileSize and 0xFF).toByte()
        rec[3] = ((tocFileSize shr 8) and 0xFF).toByte()
        rec[4] = ((tocFileSize shr 16) and 0xFF).toByte()
        val off = offsetSectors.toInt()
        rec[5] = (off and 0xFF).toByte()
        rec[6] = ((off shr 8) and 0xFF).toByte()
        rec[7] = (((off shr 16) and 0x7F) or (if (isResource) 0x80 else 0)).toByte()
        putU32(rec, 8, f1)
        putU32(rec, 12, f2)
        return rec
    }

    private fun tryDecompress(raw: ByteArray): ByteArray? {
        for (nowrap in listOf(true, false)) {
            val inf = Inflater(nowrap)
            try {
                inf.setInput(raw)
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16384)
                while (!inf.finished()) {
                    val n = inf.inflate(buf)
                    if (n == 0) {
                        if (inf.needsInput() || inf.needsDictionary()) break
                    } else {
                        out.write(buf, 0, n)
                    }
                }
                if (out.size() > 0) return out.toByteArray()
            } catch (_: Exception) {
            } finally {
                inf.end()
            }
        }
        return null
    }

    private fun compressRawDeflate(plain: ByteArray): ByteArray {
        val def = Deflater(6, true)
        return try {
            def.setInput(plain)
            def.finish()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16384)
            while (!def.finished()) {
                val n = def.deflate(buf)
                if (n > 0) out.write(buf, 0, n) else break
            }
            out.toByteArray()
        } finally {
            def.end()
        }
    }

    private fun copyStream(raf: RandomAccessFile, out: java.io.OutputStream, total: Long) {
        val buf = ByteArray(65536)
        var rem = total
        while (rem > 0) {
            val toRead = minOf(buf.size.toLong(), rem).toInt()
            val r = raf.read(buf, 0, toRead)
            if (r <= 0) break
            out.write(buf, 0, r)
            rem -= r
        }
    }

    private fun copyRafToRaf(src: RandomAccessFile, dst: RandomAccessFile, total: Long) {
        val buf = ByteArray(65536)
        var rem = total
        while (rem > 0) {
            val toRead = minOf(buf.size.toLong(), rem).toInt()
            val r = src.read(buf, 0, toRead)
            if (r <= 0) break
            dst.write(buf, 0, r)
            rem -= r
        }
    }

    private fun writeZeros(raf: RandomAccessFile, count: Long) {
        val zeros = ByteArray(minOf(65536L, count).toInt())
        var rem = count
        while (rem > 0) {
            val n = minOf(zeros.size.toLong(), rem).toInt()
            raf.write(zeros, 0, n)
            rem -= n
        }
    }

    fun normalizePath(p: String): String =
        p.replace("\\", "/").trim().trimStart('/').replace(Regex("/+"), "/")

    private fun readCString(bytes: ByteArray, offset: Int): String {
        if (offset < 0 || offset >= bytes.size) return ""
        var end = offset
        while (end < bytes.size && bytes[end] != 0.toByte()) end++
        return String(bytes, offset, end - offset, StandardCharsets.US_ASCII)
    }

    private fun getU16(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    private fun getU24(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or ((b[o + 2].toInt() and 0xFF) shl 16)

    private fun getU32(b: ByteArray, o: Int): Long =
        (b[o].toLong() and 0xFF) or
            ((b[o + 1].toLong() and 0xFF) shl 8) or
            ((b[o + 2].toLong() and 0xFF) shl 16) or
            ((b[o + 3].toLong() and 0xFF) shl 24)

    private fun putU16(b: ByteArray, o: Int, v: Int) {
        b[o] = (v and 0xFF).toByte()
        b[o + 1] = ((v shr 8) and 0xFF).toByte()
    }

    private fun putU32(b: ByteArray, o: Int, v: Long) {
        b[o] = (v and 0xFF).toByte()
        b[o + 1] = ((v shr 8) and 0xFF).toByte()
        b[o + 2] = ((v shr 16) and 0xFF).toByte()
        b[o + 3] = ((v shr 24) and 0xFF).toByte()
    }

    fun formatBytes(bytes: Long): String {
        return when {
            bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
            bytes >= 1024L * 1024L -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
            bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
            else -> "$bytes B"
        }
    }
}
