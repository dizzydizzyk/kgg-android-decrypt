package com.dizzydizzyk.kggdecrypt.core

import java.io.InputStream

/**
 * 模拟管道 / `CipherInputStream` / `ContentResolver` 包装流这类 `InputStream`：即使请求长度大于 0，
 * `read(buf, off, len)` 也允许返回 0。
 *
 * 为了在回归时快速失败而不是把构建挂死，连续返回 0 超过 [maxConsecutiveZeroReads] 次就直接抛错：
 * 一旦有人把「读到 0 字节」当成进展累加偏移量，测试会立刻失败；而正确实现会退化为单字节
 * `read()`，从而清零连续计数并继续推进。
 */
internal class ZeroReadInputStream(
    private val delegate: InputStream,
    private val maxConsecutiveZeroReads: Int = 2,
) : InputStream() {

    private var consecutiveZeroReads = 0

    override fun read(): Int {
        val value = delegate.read()
        if (value >= 0) consecutiveZeroReads = 0
        return value
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        consecutiveZeroReads++
        check(consecutiveZeroReads <= maxConsecutiveZeroReads) {
            "流在没有进展的情况下连续返回 0 超过 $maxConsecutiveZeroReads 次"
        }
        return 0
    }

    /** 强制走读路径而不是 `skip()`，以覆盖跳过间隔/页体的分支。 */
    override fun skip(n: Long): Long = 0L
}
