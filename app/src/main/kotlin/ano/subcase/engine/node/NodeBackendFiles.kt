package ano.subcase.engine.node

import android.content.Context
import ano.subcase.util.ConfigStore
import timber.log.Timber
import java.io.File

/**
 * 管理 Node 后端的 `sub-store.bundle.js`：APK 内置一份作为离线兜底，
 * 运行时由 SubStore 更新流程下载到 `filesDir/backend-node/<version>/`。
 */
object NodeBackendFiles {
    const val BUNDLE_NAME = "sub-store.bundle.js"
    const val ASSET_PATH = "backend-node/$BUNDLE_NAME"

    /** 与 assets/backend-node/sub-store.bundle.js 首行注释保持一致。 */
    const val BUNDLED_VERSION = "2.44.8"

    /** 官方 bundle 约 2.4~3.4MB，低于该值视为下载/复制不完整。 */
    private const val MIN_BUNDLE_BYTES = 1_000_000L

    private val safeVersion = Regex("[A-Za-z0-9._-]+")

    /** 校验标记：记录当前 Javet 已编译通过的文件指纹。 */
    private const val VALIDATION_MARKER = ".validated-javet-5"

    fun directory(context: Context): File = File(context.filesDir, "backend-node")

    fun versionDir(context: Context, version: String = ConfigStore.localNodeBackendVersion): File =
        File(directory(context), version)

    fun bundleFile(context: Context, version: String = ConfigStore.localNodeBackendVersion): File =
        File(versionDir(context, version), BUNDLE_NAME)

    /** 确保当前配置版本的 bundle 可用；缺失或无法被当前 V8 解析时回退到 APK 内置版本。 */
    fun ensureInstalled(context: Context): File {
        val configuredVersion = ConfigStore.localNodeBackendVersion
        if (isSafeVersion(configuredVersion)) {
            val configured = bundleFile(context, configuredVersion)
            if (hasBundle(configured.parentFile!!)) {
                if (isValidated(configured)) return configured
                val prepared = prepareAndValidate(configured)
                if (prepared.isSuccess) return configured
                Timber.w(
                    prepared.exceptionOrNull(),
                    "Node 后端 v%s 无法被当前运行时解析，回退到内置版本 %s",
                    configuredVersion,
                    BUNDLED_VERSION,
                )
            }
        }

        val targetDir = versionDir(context, BUNDLED_VERSION).apply { mkdirs() }
        val target = File(targetDir, BUNDLE_NAME)
        if (!hasBundle(targetDir)) {
            copyBundledAsset(context, target)
        }
        check(hasBundle(targetDir)) { "APK 内置 Node 后端脚本不完整" }
        val prepared = prepareAndValidate(target)
        if (prepared.isFailure) {
            // 内置文件若被破坏，重新释放一次资产再校验。
            target.delete()
            copyBundledAsset(context, target)
            prepareAndValidate(target).getOrThrow()
        }
        ConfigStore.localNodeBackendVersion = BUNDLED_VERSION
        if (ConfigStore.lastNodeBackendInstalledAt <= 0L) {
            ConfigStore.lastNodeBackendInstalledAt = System.currentTimeMillis()
        }
        return target
    }

    private fun copyBundledAsset(context: Context, target: File) {
        context.assets.open(ASSET_PATH).use { input ->
            target.outputStream().use(input::copyTo)
        }
    }

    /** 应用兼容替换并用当前 Javet 实际编译一次，成功后写入校验标记。 */
    fun prepareAndValidate(bundle: File): Result<Unit> = runCatching {
        validate(bundle).getOrThrow()
        val original = bundle.readText()
        val patched = NodeBundleCompat.patch(original)
        if (patched.replacements > 0) {
            bundle.writeText(patched.text)
            Timber.i("Node 后端做了 %d 处 Javet V8 兼容替换", patched.replacements)
        }
        NodeBundleCompat.validateCompiles(bundle).getOrThrow()
        markValidated(bundle)
    }

    fun markValidated(bundle: File) {
        File(bundle.parentFile, VALIDATION_MARKER).writeText(signature(bundle))
    }

    private fun isValidated(bundle: File): Boolean {
        val marker = File(bundle.parentFile, VALIDATION_MARKER)
        return marker.isFile && marker.readText() == signature(bundle)
    }

    private fun signature(bundle: File): String = "${bundle.length()}:${bundle.lastModified()}"

    fun hasBundle(directory: File): Boolean =
        File(directory, BUNDLE_NAME).let { it.isFile && it.length() >= MIN_BUNDLE_BYTES }

    fun isSafeVersion(version: String): Boolean =
        version.isNotBlank() && !version.contains("..") && safeVersion.matches(version)

    /** 校验下载结果，避免把 GitHub HTML 错误页当成后端脚本。 */
    fun validate(bundle: File): Result<Unit> = runCatching {
        check(bundle.isFile) { "Node 后端脚本不存在" }
        check(bundle.length() >= MIN_BUNDLE_BYTES) { "Node 后端脚本大小异常：${bundle.length()}" }
        val text = bundle.readText()
        check(text.contains("SUB_STORE_BACKEND_API_PORT")) { "Node 后端脚本内容异常" }
    }

    /** 删除旧版本目录，只保留 [keepVersion]。 */
    fun deleteOtherVersions(context: Context, keepVersion: String) {
        versionDir(context).listFiles()
            ?.filter { it.isDirectory && it.name != keepVersion && hasBundle(it) }
            ?.forEach(File::deleteRecursively)
    }
}
