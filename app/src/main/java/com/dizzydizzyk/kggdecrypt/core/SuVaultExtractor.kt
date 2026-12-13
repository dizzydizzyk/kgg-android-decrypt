package com.dizzydizzyk.kggdecrypt.core

import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Extracts Kugou's MMKV key vault via Root shell (`su -M -c` with fallback to `su -c`).
 */
class SuVaultExtractor(
    private val scratchDir: File,
    private val builderFactory: (List<String>) -> ProcessBuilder = { ProcessBuilder(it) },
) {
    companion object {
        const val DEFAULT_VAULT_PATH = "/data/data/com.kugou.android/files/mmkv/mggkey_multi_process"
        private const val RELATIVE_VAULT_PATH = "com.kugou.android/files/mmkv/mggkey_multi_process"
        private const val SU_TIMEOUT_SECONDS = 30L
        private val INVALID_FLAG_REGEX = Regex("(?i)(unknown|unrecognized|invalid|illegal|unsupported) option")
    }

    fun extractSnapshot(): ByteArray {
        val script = buildLookupScript()
        val mountMasterRun = runSuProcess(builderFactory(listOf("su", "-M", "-c", script)))
        val outcome = if (
            mountMasterRun.code != 0 &&
            INVALID_FLAG_REGEX.containsMatchIn(
                mountMasterRun.stderrText + mountMasterRun.stdoutBytes.decodeToString(
                    endIndex = minOf(1024, mountMasterRun.stdoutBytes.size),
                ),
            )
        ) {
            runSuProcess(builderFactory(listOf("su", "-c", script)))
        } else {
            mountMasterRun
        }
        return verifySnapshot(outcome)
    }

    private fun buildLookupScript(): String {
        val candidates = listOfNotNull(
            scratchDir.absoluteFile.parentFile?.parentFile
                ?.resolve(RELATIVE_VAULT_PATH)?.invariantSeparatorsPath,
            "/data/user/0/$RELATIVE_VAULT_PATH",
            DEFAULT_VAULT_PATH,
        ).distinct().joinToString(" ", transform = ::quoteArg)
        return """
            for target in $candidates /data/user/[0-9]*/$RELATIVE_VAULT_PATH; do
                if [ -f "${'$'}target" ] && [ ! -L "${'$'}target" ]; then
                    printf '读取 MMKV: %s\n' "${'$'}target" >&2
                    exec cat "${'$'}target"
                fi
            done
            printf '%s\n' 'Root shell 中未找到酷狗 MMKV 文件，请检查酷狗数据目录或 Root 隔离设置' >&2
            exit 44
        """.trimIndent()
    }

    private fun quoteArg(raw: String): String = "'" + raw.replace("'", "'\\''") + "'"

    private fun verifySnapshot(outcome: SuOutcome): ByteArray {
        if (outcome.code != 0) {
            throw IllegalStateException(
                "Root 读取 MMKV 失败 (exit=${outcome.code})" +
                    if (outcome.stderrText.isEmpty()) "，请确认已授予 Root 权限" else ": ${outcome.stderrText}",
            )
        }
        check(outcome.stdoutBytes.size >= 8) {
            "Root 读取到的 MMKV 数据为空或不完整: " + outcome.stderrText.ifEmpty { DEFAULT_VAULT_PATH }
        }
        return outcome.stdoutBytes
    }

    private data class SuOutcome(val stdoutBytes: ByteArray, val code: Int, val stderrText: String)

    private fun runSuProcess(builder: ProcessBuilder): SuOutcome {
        val stderrFile = File.createTempFile("su-vault-", ".err", scratchDir)
        try {
            builder.redirectErrorStream(false).redirectError(stderrFile)
            val proc = try {
                builder.start()
            } catch (error: IOException) {
                throw IllegalStateException("无法启动 su，请确认设备已 Root", error)
            }
            var rawOut = ByteArray(0)
            var readError: Throwable? = null
            val stdoutThread = Thread({
                try {
                    rawOut = proc.inputStream.use { it.readBytes() }
                } catch (err: Throwable) {
                    readError = err
                }
            }, "su-vault-stdout").apply {
                isDaemon = true
                start()
            }
            try {
                proc.outputStream.close()
                val completed = proc.waitFor(SU_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                if (!completed) {
                    proc.destroyForcibly()
                    stdoutThread.join(1_000)
                    throw IllegalStateException("Root 读取 MMKV 超时（超过 ${SU_TIMEOUT_SECONDS} 秒），请确认 Root 授权状态")
                }
                stdoutThread.join(2_000)
                readError?.let { err ->
                    throw IllegalStateException("读取 Root 输出失败: ${err.message}", err)
                }
                val exitCode = proc.exitValue()
                val errMsg = stderrFile.bufferedReader(Charsets.UTF_8).use { reader ->
                    val buf = CharArray(4096)
                    val read = reader.read(buf)
                    if (read > 0) String(buf, 0, read).trim() else ""
                }
                return SuOutcome(rawOut, exitCode, errMsg)
            } catch (interrupted: InterruptedException) {
                proc.destroyForcibly()
                Thread.currentThread().interrupt()
                throw IllegalStateException("Root 读取操作被中断", interrupted)
            } finally {
                proc.destroy()
            }
        } finally {
            stderrFile.delete()
        }
    }
}
