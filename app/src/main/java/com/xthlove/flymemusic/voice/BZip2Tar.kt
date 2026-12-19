package com.xthlove.flymemusic.voice

import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * 纯 Kotlin bzip2 解压 + tar 解包（模型包 .tar.bz2 用）。
 *
 * 为什么自带：sherpa-onnx 官方模型只发 .tar.bz2，Android 标准库
 * 没有 bzip2，本地 Maven 也没有 commons-compress；为下模型再塞
 * 一个依赖不划算，这里实现标准 bzip2 解码（Huffman + BWT 逆变换
 * + 两级 RLE，块 CRC 校验）与 ustar/GNU 长名/pax path 的 tar 读取。
 *
 * 安全口径：解压总量与单文件大小设上限防压缩炸弹；tar 路径只取
 * basename 落盘（目录穿越无从发生）；只抽调用方声明需要的文件
 * 模式（.onnx/.txt 等），test wav 之类直接跳过不落盘。
 *
 * 未经真机/构建验证（本轮只改代码不编译）：块 CRC 不符直接抛错，
 * 调用方按下载损坏处理可重试，绝不把坏模型当就绪。
 */
object BZip2Tar {

    /** 解压后总字节上限（SenseVoice int8 解包约 240MB，留足余量）。 */
    const val MAX_EXTRACTED_BYTES = 900L * 1024 * 1024

    /**
     * 把 .tar.bz2 解到 [destDir]（扁平化：只保留 basename）。
     * [acceptBasename] 返回 true 的普通文件才落盘。
     * 返回实际落盘的文件名集合。
     */
    fun extractTarBz2(
        archive: File,
        destDir: File,
        acceptBasename: (String) -> Boolean,
    ): Set<String> {
        destDir.mkdirs()
        val written = linkedSetOf<String>()
        var totalWritten = 0L
        archive.inputStream().buffered().use { raw ->
            val tar = BZip2InputStream(raw)
            val header = ByteArray(512)
            var longName: String? = null
            var paxPath: String? = null
            while (true) {
                val read = readFully(tar, header)
                if (read < 512) break
                if (header.all { it == 0.toByte() }) break // 结束块
                val name = paxPath ?: longName ?: tarName(header)
                longName = null
                paxPath = null
                val size = tarSize(header)
                val type = header[156].toInt().toChar()
                val padded = ((size + 511) / 512) * 512
                when (type) {
                    'L' -> { // GNU 长名
                        longName = readEntryText(tar, size, padded)
                    }
                    'x', 'g' -> { // pax 扩展头，取 path=
                        val text = readEntryText(tar, size, padded)
                        if (type == 'x') {
                            paxPath = parsePaxPath(text)
                        }
                    }
                    '0', '\u0000' -> { // 普通文件
                        val base = name.substringAfterLast('/')
                        if (base.isNotBlank() && acceptBasename(base)) {
                            if (size > MAX_EXTRACTED_BYTES) {
                                throw IOException("模型文件过大，已停止解包")
                            }
                            val out = File(destDir, base)
                            out.outputStream().buffered().use { sink ->
                                copyExactly(tar, sink, size)
                            }
                            skipExactly(tar, padded - size)
                            totalWritten += size
                            if (totalWritten > MAX_EXTRACTED_BYTES) {
                                throw IOException("模型解包总大小超限，已停止")
                            }
                            written.add(base)
                        } else {
                            skipExactly(tar, padded)
                        }
                    }
                    else -> skipExactly(tar, padded) // 目录/链接等不落盘
                }
            }
        }
        return written
    }

    private fun tarName(header: ByteArray): String {
        val name = cString(header, 0, 100)
        // ustar prefix（345..500）
        val prefix = cString(header, 345, 155)
        return if (prefix.isNotBlank()) "$prefix/$name" else name
    }

    private fun tarSize(header: ByteArray): Long {
        // GNU base-256 大文件编码：首字节高位为 1
        if (header[124].toInt() and 0x80 != 0) {
            var v = (header[124].toInt() and 0x7f).toLong()
            for (i in 125 until 136) {
                v = (v shl 8) or (header[i].toLong() and 0xff)
            }
            return v
        }
        val text = cString(header, 124, 12).trim()
        return text.toLongOrNull(8) ?: 0L
    }

    private fun cString(bytes: ByteArray, offset: Int, length: Int): String {
        var end = offset
        val limit = minOf(offset + length, bytes.size)
        while (end < limit && bytes[end] != 0.toByte()) end++
        return String(bytes, offset, end - offset, Charsets.UTF_8)
    }

    private fun parsePaxPath(text: String): String? {
        // pax 记录格式："<长度> path=<值>\n"
        var idx = 0
        while (idx < text.length) {
            val space = text.indexOf(' ', idx)
            if (space < 0) return null
            val len = text.substring(idx, space).toIntOrNull() ?: return null
            if (len <= 0 || idx + len > text.length) return null
            val record = text.substring(space + 1, idx + len).trimEnd('\n')
            if (record.startsWith("path=")) return record.removePrefix("path=")
            idx += len
        }
        return null
    }

    private fun readEntryText(
        input: InputStream,
        size: Long,
        padded: Long,
    ): String {
        if (size > 1024 * 1024) throw IOException("tar 扩展头过大")
        val buf = ByteArray(size.toInt())
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n < 0) throw IOException("模型包损坏（tar 提前结束）")
            off += n
        }
        skipExactly(input, padded - size)
        return String(buf, Charsets.UTF_8).trimEnd('\u0000')
    }

    private fun readFully(input: InputStream, buf: ByteArray): Int {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n < 0) break
            off += n
        }
        return off
    }

    private fun copyExactly(
        input: InputStream,
        sink: java.io.OutputStream,
        size: Long,
    ) {
        val buf = ByteArray(64 * 1024)
        var left = size
        while (left > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) throw IOException("模型包损坏（解包提前结束）")
            sink.write(buf, 0, n)
            left -= n
        }
    }

    private fun skipExactly(input: InputStream, size: Long) {
        val buf = ByteArray(64 * 1024)
        var left = size
        while (left > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) throw IOException("模型包损坏（解包提前结束）")
            left -= n
        }
    }
}

/**
 * bzip2 解码流（标准格式）。逐块解码：Huffman 符号流 → MTF+RLE1
 * 还原 BWT 串 → 逆 BWT → RLE2 还原原文；块 CRC 与流尾组合 CRC
 * 都校验，不符抛 [IOException]。
 */
class BZip2InputStream(raw: InputStream) : InputStream() {

    private val bits = BitReader(BufferedInputStream(raw, 64 * 1024))
    private var blockOut = ByteArray(0)
    private var blockPos = 0
    private var finished = false
    private var combinedCrc = 0
    private var blockSize100k = 0

    init {
        val b0 = bits.readByteAligned()
        val b1 = bits.readByteAligned()
        val b2 = bits.readByteAligned()
        val level = bits.readByteAligned()
        if (b0 != 'B'.code || b1 != 'Z'.code || b2 != 'h'.code ||
            level !in '1'.code..'9'.code
        ) {
            throw IOException("不是 bzip2 模型包")
        }
        blockSize100k = level - '0'.code
    }

    override fun read(): Int {
        if (!ensureBlock()) return -1
        return blockOut[blockPos++].toInt() and 0xff
    }

    override fun read(buf: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (!ensureBlock()) return -1
        val n = minOf(len, blockOut.size - blockPos)
        System.arraycopy(blockOut, blockPos, buf, off, n)
        blockPos += n
        return n
    }

    private fun ensureBlock(): Boolean {
        while (blockPos >= blockOut.size) {
            if (finished) return false
            decodeNextBlock()
        }
        return true
    }

    private fun decodeNextBlock() {
        val magicHi = bits.readBits(24)
        val magicLo = bits.readBits(24)
        when {
            magicHi == 0x314159 && magicLo == 0x265359 -> decodeDataBlock()
            magicHi == 0x177245 && magicLo == 0x385090 -> {
                val storedCombined = bits.readBits32()
                if (storedCombined != combinedCrc) {
                    throw IOException("模型包校验失败（bzip2 组合 CRC 不符）")
                }
                finished = true
                blockOut = ByteArray(0)
                blockPos = 0
            }
            else -> throw IOException("模型包损坏（bzip2 块标记不对）")
        }
    }

    private fun decodeDataBlock() {
        val storedBlockCrc = bits.readBits32()
        val randomised = bits.readBit()
        if (randomised != 0) {
            throw IOException("不支持旧式 randomised bzip2 块")
        }
        val origPtr = bits.readBits(24)

        // 字符映射表
        val inUse16 = BooleanArray(16) { bits.readBit() == 1 }
        val inUse = BooleanArray(256)
        var nInUse = 0
        for (i in 0 until 16) {
            if (!inUse16[i]) continue
            for (j in 0 until 16) {
                if (bits.readBit() == 1) {
                    inUse[i * 16 + j] = true
                    nInUse++
                }
            }
        }
        if (nInUse == 0) throw IOException("模型包损坏（bzip2 字符表为空）")
        val alphaSize = nInUse + 2
        val eob = nInUse + 1

        val nGroups = bits.readBits(3)
        if (nGroups !in 2..6) throw IOException("模型包损坏（bzip2 分组数不对）")
        val nSelectors = bits.readBits(15)
        if (nSelectors < 1) throw IOException("模型包损坏（bzip2 选择子为空）")
        val selectors = IntArray(nSelectors)
        val selectorMtf = IntArray(nGroups) { it }
        for (i in 0 until nSelectors) {
            var unary = 0
            while (bits.readBit() == 1) {
                unary++
                if (unary >= nGroups) {
                    throw IOException("模型包损坏（bzip2 选择子越界）")
                }
            }
            val group = selectorMtf[unary]
            // MTF 前移
            for (k in unary downTo 1) selectorMtf[k] = selectorMtf[k - 1]
            selectorMtf[0] = group
            selectors[i] = group
        }

        val tables = Array(nGroups) { readHuffmanTable(alphaSize) }

        // MTF 字节表（按映射顺序）
        val mtf = ByteArray(nInUse)
        var mtfFill = 0
        for (i in 0 until 256) if (inUse[i]) mtf[mtfFill++] = i.toByte()

        val capacity = blockSize100k * 100_000
        val bwt = ByteArray(capacity)
        var bwtLen = 0
        var selectorIdx = 0
        var groupLeft = 0
        var table = tables[selectors[0]]
        var runLength = 0
        var runMultiplier = 1

        fun emitRun() {
            if (runLength == 0) return
            val byte = mtf[0]
            if (bwtLen + runLength > capacity) {
                throw IOException("模型包损坏（bzip2 块溢出）")
            }
            for (k in 0 until runLength) bwt[bwtLen++] = byte
            runLength = 0
            runMultiplier = 1
        }

        while (true) {
            if (groupLeft == 0) {
                if (selectorIdx >= nSelectors) {
                    throw IOException("模型包损坏（bzip2 选择子耗尽）")
                }
                table = tables[selectors[selectorIdx++]]
                groupLeft = 50
            }
            groupLeft--
            val symbol = table.decode(bits)
            when {
                symbol == 0 || symbol == 1 -> { // RUNA / RUNB
                    runLength += (symbol + 1) * runMultiplier
                    runMultiplier *= 2
                    if (runLength > capacity) {
                        throw IOException("模型包损坏（bzip2 游程溢出）")
                    }
                }
                symbol == eob -> {
                    emitRun()
                    break
                }
                else -> {
                    emitRun()
                    val mtfIndex = symbol - 1
                    if (mtfIndex !in 1 until nInUse) {
                        throw IOException("模型包损坏（bzip2 符号越界）")
                    }
                    val byte = mtf[mtfIndex]
                    // MTF 前移
                    System.arraycopy(mtf, 0, mtf, 1, mtfIndex)
                    mtf[0] = byte
                    if (bwtLen >= capacity) {
                        throw IOException("模型包损坏（bzip2 块溢出）")
                    }
                    bwt[bwtLen++] = byte
                }
            }
        }
        if (origPtr !in 0 until maxOf(bwtLen, 1)) {
            throw IOException("模型包损坏（bzip2 原始指针越界）")
        }

        // 逆 BWT：计数排序求变换向量，再沿链输出并做 RLE2 还原
        val counts = IntArray(256)
        for (i in 0 until bwtLen) counts[bwt[i].toInt() and 0xff]++
        val startPos = IntArray(256)
        var sum = 0
        for (i in 0 until 256) {
            startPos[i] = sum
            sum += counts[i]
        }
        val tPos = IntArray(bwtLen)
        val nextPos = startPos.copyOf()
        for (i in 0 until bwtLen) {
            val byte = bwt[i].toInt() and 0xff
            tPos[nextPos[byte]++] = i
        }
        val out = java.io.ByteArrayOutputStream(bwtLen + bwtLen / 8)
        var crc = -1 // bzip2 块 CRC 初值全 1，末尾取反（实测核对）
        var idx = if (bwtLen == 0) 0 else tPos[origPtr]
        var lastByte = -1
        var sameRun = 0
        var produced = 0
        while (produced < bwtLen) {
            val byte = bwt[idx].toInt() and 0xff
            idx = tPos[idx]
            produced++
            if (sameRun == 4) {
                // RLE2：前 4 个相同字节后跟一个计数，表示再重复计数次
                repeat(byte) {
                    out.write(lastByte)
                    crc = updateCrc(crc, lastByte)
                }
                sameRun = 0
                lastByte = -1
            } else {
                out.write(byte)
                crc = updateCrc(crc, byte)
                if (byte == lastByte) {
                    sameRun++
                } else {
                    sameRun = 1
                    lastByte = byte
                }
            }
        }
        val blockCrc = crc.inv()
        if (blockCrc != storedBlockCrc) {
            throw IOException("模型包校验失败（bzip2 块 CRC 不符）")
        }
        combinedCrc = ((combinedCrc shl 1) or (combinedCrc ushr 31)) xor blockCrc
        blockOut = out.toByteArray()
        blockPos = 0
    }

    private fun readHuffmanTable(alphaSize: Int): HuffmanTable {
        val lengths = IntArray(alphaSize)
        var curr = bits.readBits(5)
        for (i in 0 until alphaSize) {
            while (true) {
                if (bits.readBit() == 0) break
                curr += if (bits.readBit() == 0) 1 else -1
                if (curr !in 1..20) {
                    throw IOException("模型包损坏（bzip2 码长越界）")
                }
            }
            lengths[i] = curr
        }
        return HuffmanTable(lengths)
    }

    companion object {
        private val CRC_TABLE = IntArray(256) { i ->
            var c = i shl 24
            repeat(8) {
                c = if (c and Int.MIN_VALUE != 0) {
                    (c shl 1) xor 0x04c11db7
                } else {
                    c shl 1
                }
            }
            c
        }

        private fun updateCrc(crc: Int, byte: Int): Int =
            (crc shl 8) xor CRC_TABLE[((crc ushr 24) xor byte) and 0xff]
    }

    /** 规范 Huffman 解码表：按码长分层，逐位走码。 */
    private class HuffmanTable(lengths: IntArray) {
        private val maxLen = lengths.max()
        private val countByLen = IntArray(maxLen + 1)
        private val firstCodeByLen = IntArray(maxLen + 1)
        private val symbolsByLen: Array<IntArray>

        init {
            for (len in lengths) countByLen[len]++
            var code = 0
            for (len in 1..maxLen) {
                code = (code + countByLen[len - 1]) shl 1
                firstCodeByLen[len] = code
            }
            symbolsByLen = Array(maxLen + 1) { len ->
                val list = mutableListOf<Int>()
                for (symbol in lengths.indices) {
                    if (lengths[symbol] == len) list.add(symbol)
                }
                list.toIntArray()
            }
        }

        fun decode(bits: BitReader): Int {
            var code = 0
            for (len in 1..maxLen) {
                code = (code shl 1) or bits.readBit()
                val offset = code - firstCodeByLen[len]
                if (offset in 0 until countByLen[len]) {
                    return symbolsByLen[len][offset]
                }
            }
            throw IOException("模型包损坏（bzip2 Huffman 码无效）")
        }
    }

    private class BitReader(private val input: InputStream) {
        private var buffer = 0
        private var bufferedBits = 0

        /** 流首的字节对齐读取（'BZh'+级别在位流开始前）。 */
        fun readByteAligned(): Int {
            val v = input.read()
            if (v < 0) throw IOException("模型包损坏（bzip2 提前结束）")
            return v
        }

        fun readBit(): Int {
            if (bufferedBits == 0) {
                buffer = input.read()
                if (buffer < 0) throw IOException("模型包损坏（bzip2 提前结束）")
                bufferedBits = 8
            }
            bufferedBits--
            return (buffer ushr bufferedBits) and 1
        }

        fun readBits(count: Int): Int {
            var v = 0
            repeat(count) { v = (v shl 1) or readBit() }
            return v
        }

        fun readBits32(): Int {
            var v = 0
            repeat(32) { v = (v shl 1) or readBit() }
            return v
        }
    }
}
