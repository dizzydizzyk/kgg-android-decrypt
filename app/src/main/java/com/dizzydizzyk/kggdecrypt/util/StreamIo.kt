package com.dizzydizzyk.kggdecrypt.util

import java.io.EOFException
import java.io.InputStream

/**
 * 面向 [InputStream] 的批量读取辅助函数。
 *
 * `InputStream.read(ByteArray, Int, Int)` 的契约允许在请求长度大于 0 时返回 **0**（管道流、
 * `CipherInputStream`、`ContentResolver` 包装流、部分 `InflaterInputStream` 实现都会这样）。
 * 若把 0 当成“已进展”累加偏移量，内层循环就会永远停在同一位置 —— 表现为解密/解析任务卡死无输出。
 *
 * 这里的统一策略是：批量读返回 0 时不视为 EOF，也不视为进展，而是退化到单字节 `read()`。
 * 单字节重载会阻塞到至少 1 字节可读或到达流末尾，因此每轮循环要么推进要么结束。
 */
internal object StreamIo {

    /**
     * 读取一次，但只返回“没有进展”以外的结果。
     *
     * @return 实际读取的字节数（恒大于 0），或 -1 表示到达流末尾。
     */
    private fun readNonEmpty(stream: InputStream, dest: ByteArray, offset: Int, length: Int): Int {
        if (length <= 0) return 0
        val bulk = stream.read(dest, offset, length)
        if (bulk != 0) return bulk
        val single = stream.read()
        if (single < 0) return -1
        dest[offset] = single.toByte()
        return 1
    }

    /**
     * 读满 [length] 字节，读不满就抛 [EOFException]。
     */
    fun readExact(stream: InputStream, dest: ByteArray, offset: Int = 0, length: Int = dest.size) {
        var read = 0
        while (read < length) {
            val n = readNonEmpty(stream, dest, offset + read, length - read)
            if (n < 0) {
                throw EOFException("文件读取提前结束，期望 $length 字节，实际 $read 字节")
            }
            read += n
        }
    }

    /**
     * 尽力读满 [length] 字节。
     *
     * @return true 表示读满；false 表示中途到达流末尾。
     */
    fun readFullyOrEof(stream: InputStream, dest: ByteArray, offset: Int = 0, length: Int = dest.size): Boolean {
        var read = 0
        while (read < length) {
            val n = readNonEmpty(stream, dest, offset + read, length - read)
            if (n < 0) return false
            read += n
        }
        return true
    }

    /**
     * 累积读取直到填满 [length] 字节或到达流末尾。
     *
     * @return 实际读到的字节数，可能小于 [length]（文件尾部）。
     */
    fun fill(stream: InputStream, dest: ByteArray, offset: Int = 0, length: Int = dest.size): Int {
        var filled = 0
        while (filled < length) {
            val n = readNonEmpty(stream, dest, offset + filled, length - filled)
            if (n < 0) break
            filled += n
        }
        return filled
    }

    /**
     * 精确跳过 [count] 字节；[InputStream.skip] 不生效时改用 [scratch] 读取并丢弃。
     *
     * @return true 表示跳过成功；false 表示中途到达流末尾（即剩余数据不足 [count] 字节）。
     */
    fun skipFully(stream: InputStream, count: Long, scratch: ByteArray): Boolean {
        if (count <= 0L) return true
        require(scratch.isNotEmpty()) { "跳过缓冲区不能为空" }
        var left = count
        while (left > 0L) {
            val skipped = stream.skip(left)
            if (skipped > 0L) {
                left -= skipped
                continue
            }
            val toRead = minOf(left, scratch.size.toLong()).toInt()
            val n = readNonEmpty(stream, scratch, 0, toRead)
            if (n < 0) return false
            left -= n
        }
        return true
    }
}
