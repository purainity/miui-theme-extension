package me.purainity.miuithemeextension.hook.core

/**
 * 进程内诊断日志（5.2）：
 * 统一输出 `[MIUIThemeExtension][I/W/E][宿主包名]` 前缀，对异常按 `(host, point, phase, type)` 去重，
 * 不输出异常消息、商品 ID 与敏感路径。
 */
class DiagnosticLog(private val sink: (String) -> Unit, private val maxErrors: Int = 128) {
    private data class ErrorKey(val host: String, val point: String, val phase: String, val type: String)

    private val seen = HashSet<ErrorKey>()
    private var overflowReported = false

    fun info(host: String, message: String) = emit(host, "I", message)

    fun warn(host: String, message: String) = emit(host, "W", message)

    fun error(host: String, point: String, phase: String, error: Throwable) {
        if (error is VirtualMachineError || error is ThreadDeath) throw error
        val key = ErrorKey(host, point, phase, error.javaClass.name)
        val decision = synchronized(seen) {
            when {
                key in seen -> 0
                seen.size < maxErrors -> {
                    seen += key
                    1
                }
                !overflowReported -> {
                    overflowReported = true
                    2
                }
                else -> 0
            }
        }
        when (decision) {
            1 -> emit(host, "E", "Failure: phase=$phase point=$point type=${error.javaClass.name}${formatTrace(error)}")
            2 -> warn(host, "Additional distinct errors suppressed: limit=$maxErrors")
        }
    }

    private fun emit(host: String, level: String, message: String) {
        try {
            sink("[MIUIThemeExtension][$level][$host] $message")
        } catch (error: Throwable) {
            if (error is VirtualMachineError || error is ThreadDeath) throw error
        }
    }

    private fun formatTrace(error: Throwable): String {
        val frames = error.stackTrace.take(12)
        if (frames.isEmpty()) return ""
        return buildString {
            frames.forEach { frame ->
                append("\n    at ").append(frame.className).append('.').append(frame.methodName)
                if (frame.lineNumber >= 0) append(':').append(frame.lineNumber)
            }
            if (error.stackTrace.size > frames.size) append("\n    ... truncated")
        }
    }
}

/** 单个功能组的 Hook 挂载统计 */
class HookGroupStats(val name: String, val optional: Boolean = false) {
    var installed = 0
    var failed = 0
    var aborted = false

    fun state(): String = when {
        aborted -> "aborted(installed=$installed)"
        failed > 0 -> "${if (installed > 0) "partial" else "failed"}(installed=$installed,failed=$failed)"
        installed > 0 -> "installed($installed)"
        optional -> "optional_not_found"
        else -> "not_found"
    }

    fun unavailable(): Boolean = !optional && installed == 0
}

/** DEX 混淆方法发现统计 */
class DiscoveryStats(var source: String = "unknown") {
    class Counts(var candidates: Int = 0, var resolved: Int = 0, var installed: Int = 0) {
        override fun toString(): String = "$candidates/$resolved/$installed"
    }

    val drm = Counts()
    val large = Counts()
    var scanErrors = 0
    var failedPhase: String? = null

    fun summary(): String = "DEX discovery: source=$source candidates/resolved/installed " +
        "drm=$drm large_icon=$large scan_errors=$scanErrors" +
        (failedPhase?.let { " failed_phase=$it" } ?: "")

    fun hasIssues(): Boolean = failedPhase != null || scanErrors > 0 || drm.installed == 0 || large.installed == 0
}
