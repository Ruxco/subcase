package ano.subcase.engine.node

import com.caoccao.javet.interop.NodeRuntime
import com.caoccao.javet.interop.V8Host
import com.caoccao.javet.interop.options.NodeRuntimeOptions
import timber.log.Timber
import java.io.File

/**
 * Javet 内置的 V8 没有启用 ICU，不支持 `\p{...}` 形式的 Unicode 属性转义。
 * 这里只替换语义完全确定的已知类别，其他不兼容语法由 [validateCompiles] 拦截，
 * 避免把无法启动的后端装成当前版本。
 */
object NodeBundleCompat {
    data class PatchResult(val text: String, val replacements: Int)

    private val replacements = listOf(
        // Unicode General Category Cc = C0 controls + DEL + C1 controls.
        "\\p{Cc}" to "\\u0000-\\u001F\\u007F-\\u009F",
    )

    fun patch(text: String): PatchResult {
        var result = text
        var total = 0
        for ((from, to) in replacements) {
            val count = result.split(from).size - 1
            if (count > 0) {
                total += count
                result = result.replace(from, to)
            }
        }
        return PatchResult(result, total)
    }

    /** 仅编译、不执行，确认当前 Javet 的 V8 能解析该脚本。 */
    fun validateCompiles(bundle: File): Result<Unit> = runCatching {
        val runtime: NodeRuntime = V8Host.getNodeInstance().createV8Runtime(NodeRuntimeOptions())
        try {
            runtime.getExecutor(bundle).compileV8ScriptVoid()
        } finally {
            runCatching { runtime.close() }.onFailure { Timber.w(it, "关闭 Node 校验运行时失败") }
        }
    }
}
