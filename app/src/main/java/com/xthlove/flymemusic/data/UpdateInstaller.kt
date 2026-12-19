package com.xthlove.flymemusic.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.io.File

/**
 * 自更新安装器：优先 PackageInstaller 会话安装（能拿到系统回执、
 * 分类失败原因），会话建不起来/被 ROM 拦时回落旧的
 * ACTION_VIEW 拉系统安装器（[AppUpdate.install]）。
 *
 * 安全口径不变（fail-closed）：会话写入前照样验
 * SHA-256（清单给了时）+ 包名/签名/版本/ABI（[AppUpdate.verifyApk]），
 * 任一不过直接拒绝，绝不把没验过的包交给系统。
 *
 * 回执通道：[PackageInstaller.Session.commit] 的 IntentSender 指向
 * Manifest 声明的 [UpdateInstallReceiver]（exported=false，靠
 * PendingIntent 的创建者身份投递）。App 进程在自更新时可能被系统
 * 杀掉重建，所以回执除了发 [results] 流，还落一份到
 * SharedPreferences，UI 下次打开时 [consumePersistedResult] 补报
 * 失败原因（成功则新版已在跑，不再打扰）。
 */
object UpdateInstaller {

    /** 安装失败分类：UI 按分类给人话与下一步（去设置/清空间/回落安装器）。 */
    enum class FailureKind {
        /** 用户在系统确认框点了取消。 */
        USER_CANCELLED,

        /** 没给「允许安装未知应用」权限。 */
        PERMISSION_UNKNOWN_SOURCE,

        /** 签名与已装版本不一致 / 降级被拒。 */
        SIGNATURE_CONFLICT,

        /** 存储空间不足。 */
        INSUFFICIENT_STORAGE,

        /** ROM 拦截（厂商安装器策略/安全扫描拦下等）。 */
        ROM_BLOCKED,

        /** 架构/系统版本不兼容。 */
        INCOMPATIBLE,

        /** 包损坏或校验没过（本机 fail-closed 拒绝也归这里）。 */
        INVALID_APK,

        /** 与已装包冲突（同包名异签名之外的冲突）。 */
        CONFLICT,

        /** 等系统回执超时（UI 看门狗判定）。 */
        TIMEOUT,

        UNKNOWN,
    }

    data class InstallResult(
        val success: Boolean,
        /** 成功时为 null。 */
        val kind: FailureKind?,
        /** 直接给用户看的人话（已含下一步建议）。 */
        val message: String,
        /** PackageInstaller 原始状态码；本机拒绝/超时为 -1。 */
        val status: Int = -1,
        /** 是否值得再试旧 Intent 安装器（用户取消/签名冲突重试也没用）。 */
        val canFallbackIntent: Boolean = false,
        val atMs: Long = System.currentTimeMillis(),
    )

    sealed interface StartResult {
        /** 会话已提交，等系统确认框与回执（结果走 [results]）。 */
        data class Started(val sessionId: Int) : StartResult

        /** 没提交成（校验/权限/会话异常），结果已分类。 */
        data class Rejected(val result: InstallResult) : StartResult
    }

    const val ACTION_INSTALL_STATUS =
        "com.xthlove.flymemusic.action.UPDATE_INSTALL_STATUS"

    private const val PREFS = "update_install"
    private const val KEY_LAST_RESULT = "last_result"
    private const val REQUEST_CODE = 0xF17E

    private val _results = MutableSharedFlow<InstallResult>(
        replay = 0, extraBufferCapacity = 4,
    )

    /** 安装回执流（成功/失败都发；待用户确认的中间态不发）。 */
    val results: SharedFlow<InstallResult> = _results.asSharedFlow()

    @Volatile
    private var activeSessionId: Int = -1

    /** 当前是否有会话在等系统回执（UI 看门狗/防重复提交用）。 */
    val hasActiveSession: Boolean get() = activeSessionId >= 0

    /**
     * 会话安装入口。调用前 UI 应已走完未知来源权限门流程；
     * 这里再查一次，没权限直接分类拒绝（不建会话）。
     * 本函数做文件 IO（写会话），请在 IO 线程调用。
     */
    fun install(
        ctx: Context,
        file: File,
        expectedVersion: String = "",
        expectedSha256: String = "",
    ): StartResult {
        val appCtx = ctx.applicationContext
        // ---- fail-closed 校验（与下载后/旧安装路径同一口径） ----
        if (!file.isFile || file.length() <= 0L) {
            return rejected(
                FailureKind.INVALID_APK,
                "安装包文件不存在或已损坏，请重新下载",
            )
        }
        if (expectedSha256.isNotBlank() &&
            AppUpdate.sha256Of(file) != expectedSha256.lowercase()
        ) {
            return rejected(
                FailureKind.INVALID_APK,
                "安装包校验不通过（SHA-256 不符），已停止安装，请重新下载",
            )
        }
        AppUpdate.verifyApk(appCtx, file, expectedVersion)?.let { problem ->
            return rejected(FailureKind.INVALID_APK, problem)
        }
        if (!AppUpdate.canInstall(appCtx)) {
            return rejected(
                FailureKind.PERMISSION_UNKNOWN_SOURCE,
                "还没有允许 Flyme Music 安装应用，请在系统设置里允许后回来再点安装",
                canFallbackIntent = false,
            )
        }
        // 存储粗查：会话写入前先看可用空间，明显不够就人话提示，
        // 不等系统回一个含糊的失败码（系统最终判定仍以回执为准）
        val usable = try {
            android.os.StatFs(appCtx.cacheDir.absolutePath).availableBytes
        } catch (_: Exception) {
            Long.MAX_VALUE
        }
        if (usable < file.length() * 2) {
            return rejected(
                FailureKind.INSUFFICIENT_STORAGE,
                "手机存储空间可能不足（安装大约需要 ${file.length() * 2 / 1024 / 1024} MB 空闲），" +
                    "清一清空间再试",
            )
        }

        val installer = appCtx.packageManager.packageInstaller
        var sessionId = -1
        var session: PackageInstaller.Session? = null
        return try {
            val params = PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL,
            ).apply {
                setAppPackageName(appCtx.packageName)
                setSize(file.length())
                if (Build.VERSION.SDK_INT >= 31) {
                    // 自更新不是静默安装：明确要用户确认框，
                    // 否则部分 ROM 会直接以需要用户操作失败收场
                    setRequireUserAction(
                        PackageInstaller.SessionParams.USER_ACTION_REQUIRED,
                    )
                }
            }
            sessionId = installer.createSession(params)
            session = installer.openSession(sessionId)
            file.inputStream().use { input ->
                session.openWrite("flyme-music-update.apk", 0, file.length())
                    .use { out ->
                        input.copyTo(out, bufferSize = 64 * 1024)
                        session.fsync(out)
                    }
            }
            val statusIntent = Intent(appCtx, UpdateInstallReceiver::class.java)
                .setAction(ACTION_INSTALL_STATUS)
                .putExtra(PackageInstaller.EXTRA_SESSION_ID, sessionId)
            // FLAG_MUTABLE 必须：系统要往回执 Intent 里填状态 extras，
            // 不可变的话 Android 12+ 直接收不到状态
            val pending = PendingIntent.getBroadcast(
                appCtx,
                REQUEST_CODE,
                statusIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            activeSessionId = sessionId
            session.commit(pending.intentSender)
            StartResult.Started(sessionId)
        } catch (e: SecurityException) {
            abandonQuietly(installer, sessionId)
            rejected(
                FailureKind.PERMISSION_UNKNOWN_SOURCE,
                "系统拒绝了安装请求，多半是没允许安装未知应用，请在系统设置里允许后重试",
            )
        } catch (e: Exception) {
            abandonQuietly(installer, sessionId)
            // 会话路子走不通（ROM 魔改 PackageInstaller 等）：
            // 分类为 ROM 拦截，UI 可回落旧 Intent 安装器再试
            rejected(
                FailureKind.ROM_BLOCKED,
                "系统安装通道没走通（${e.message ?: e.javaClass.simpleName}），" +
                    "可以改用系统安装器再试一次",
                canFallbackIntent = true,
            )
        } finally {
            try {
                session?.close()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * 回落旧 Intent 安装器（ACTION_VIEW + FileProvider）。
     * 内部仍走 [AppUpdate.install] 的装前复验，验不过返回 false。
     */
    fun fallbackIntentInstall(ctx: Context, file: File): Boolean = try {
        AppUpdate.install(ctx, file)
    } catch (_: Exception) {
        false
    }

    /** UI 看门狗超时/用户放弃等待时放弃当前会话（不影响已装版本）。 */
    fun abandonActive(ctx: Context) {
        val id = activeSessionId
        activeSessionId = -1
        if (id >= 0) {
            abandonQuietly(ctx.applicationContext.packageManager.packageInstaller, id)
        }
    }

    private fun abandonQuietly(installer: PackageInstaller, sessionId: Int) {
        if (sessionId < 0) return
        if (activeSessionId == sessionId) activeSessionId = -1
        try {
            installer.abandonSession(sessionId)
        } catch (_: Exception) {
        }
    }

    private fun rejected(
        kind: FailureKind,
        message: String,
        canFallbackIntent: Boolean = false,
    ): StartResult = StartResult.Rejected(
        InstallResult(
            success = false,
            kind = kind,
            message = message,
            canFallbackIntent = canFallbackIntent,
        ),
    )

    // ---------- 回执处理（Receiver 转交） ----------

    /**
     * 处理系统回执。STATUS_PENDING_USER_ACTION 时拉起系统确认框
     * 并返回 null（还不是最终结果）；其余状态分类后发流+落盘。
     */
    internal fun onStatusIntent(ctx: Context, intent: Intent): InstallResult? {
        val status = intent.getIntExtra(
            PackageInstaller.EXTRA_STATUS,
            PackageInstaller.STATUS_FAILURE,
        )
        val rawMessage = intent.getStringExtra(
            PackageInstaller.EXTRA_STATUS_MESSAGE,
        ).orEmpty()
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            if (confirm != null) {
                try {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ctx.startActivity(confirm)
                    return null
                } catch (_: Exception) {
                    // 确认框拉不起来多半是 ROM 拦截/后台限制
                }
            }
            val result = InstallResult(
                success = false,
                kind = FailureKind.ROM_BLOCKED,
                message = "系统安装确认框没能弹出来（可能被系统拦截），" +
                    "可以改用系统安装器再试，或到系统设置里允许 Flyme Music 安装应用",
                status = status,
                canFallbackIntent = true,
            )
            publish(ctx, result)
            return result
        }
        activeSessionId = -1
        val result = classify(status, rawMessage)
        publish(ctx, result)
        return result
    }

    /** 状态码 + 系统原文 → 分类人话。原文只作判据，不直接甩给用户。 */
    internal fun classify(status: Int, rawMessage: String): InstallResult {
        val msg = rawMessage.lowercase()
        fun has(vararg keys: String) = keys.any { it in msg }
        return when {
            status == PackageInstaller.STATUS_SUCCESS -> InstallResult(
                success = true,
                kind = null,
                message = "新版本已安装完成",
                status = status,
            )

            // 签名冲突/降级：换通道、回落安装器都解决不了，如实说清
            has(
                "signature", "incompatible", "downgrade",
                "update_incompatible", "version_downgrade",
                "certificates do not match",
            ) -> InstallResult(
                success = false,
                kind = FailureKind.SIGNATURE_CONFLICT,
                message = "安装包签名与已装版本不一致（或版本更旧），系统拒绝覆盖安装。" +
                    "请确认下载的是官方发布包；若装的是测试版，需先卸载旧版再装（数据会清空）",
                status = status,
            )

            status == PackageInstaller.STATUS_FAILURE_STORAGE ||
                has("insufficient", "storage", "no space", "not enough space") ->
                InstallResult(
                    success = false,
                    kind = FailureKind.INSUFFICIENT_STORAGE,
                    message = "手机存储空间不足，装不下新版本。清一清空间后回来再点安装",
                    status = status,
                )

            status == PackageInstaller.STATUS_FAILURE_ABORTED ||
                has("aborted", "cancel") -> InstallResult(
                success = false,
                kind = FailureKind.USER_CANCELLED,
                message = "已取消安装，当前版本不受影响。想装时回来再点安装即可",
                status = status,
            )

            status == PackageInstaller.STATUS_FAILURE_BLOCKED ||
                has("blocked", "permission", "not allowed", "unknown source") ->
                InstallResult(
                    success = false,
                    kind = FailureKind.ROM_BLOCKED,
                    message = "安装被系统拦下了（厂商安全策略或没允许安装未知应用）。" +
                        "请在系统设置里允许 Flyme Music 安装应用，或改用系统安装器再试",
                    status = status,
                    canFallbackIntent = true,
                )

            status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ||
                has("abi", "architecture", "sdk", "incompatible") ->
                InstallResult(
                    success = false,
                    kind = FailureKind.INCOMPATIBLE,
                    message = "这个安装包与本机不兼容（架构或系统版本对不上），已停止安装",
                    status = status,
                )

            status == PackageInstaller.STATUS_FAILURE_INVALID ||
                has("invalid", "parse", "corrupt") -> InstallResult(
                success = false,
                kind = FailureKind.INVALID_APK,
                message = "安装包损坏或不完整，请重新下载后再装",
                status = status,
            )

            status == PackageInstaller.STATUS_FAILURE_CONFLICT ||
                has("conflict", "already exists") -> InstallResult(
                success = false,
                kind = FailureKind.CONFLICT,
                message = "与已装应用冲突，系统拒绝安装。可以改用系统安装器再试，" +
                    "还不行请先卸载旧版再装（数据会清空）",
                status = status,
                canFallbackIntent = true,
            )

            else -> InstallResult(
                success = false,
                kind = FailureKind.UNKNOWN,
                message = "安装失败（系统状态 $status）。可以改用系统安装器再试一次",
                status = status,
                canFallbackIntent = true,
            )
        }
    }

    private fun publish(ctx: Context, result: InstallResult) {
        _results.tryEmit(result)
        // 落盘补报：自更新成功进程会被杀、失败也可能在后台收到，
        // UI 没在听时靠这份记录下次打开补一句（只存分类与人话）
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(
                    KEY_LAST_RESULT,
                    listOf(
                        result.success.toString(),
                        result.kind?.name.orEmpty(),
                        result.status.toString(),
                        result.canFallbackIntent.toString(),
                        result.atMs.toString(),
                        result.message,
                    ).joinToString("\n"),
                )
                .apply()
        } catch (_: Exception) {
        }
    }

    /**
     * 取走上次落盘的安装结果（取后即清，只报一次）。
     * 超过 7 天的旧记录直接丢弃；成功记录也丢弃不报
     * （新版已在跑，用户不需要再听一句「装好了」）。
     */
    fun consumePersistedResult(ctx: Context): InstallResult? {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_LAST_RESULT, null) ?: return null
        prefs.edit().remove(KEY_LAST_RESULT).apply()
        val parts = raw.split("\n", limit = 6)
        if (parts.size < 6) return null
        val atMs = parts[4].toLongOrNull() ?: return null
        if (System.currentTimeMillis() - atMs > 7L * 24 * 3600 * 1000) return null
        val success = parts[0].toBooleanStrictOrNull() ?: return null
        if (success) return null
        return InstallResult(
            success = false,
            kind = FailureKind.entries.firstOrNull { it.name == parts[1] },
            message = parts[5],
            status = parts[2].toIntOrNull() ?: -1,
            canFallbackIntent = parts[3].toBooleanStrictOrNull() ?: false,
            atMs = atMs,
        )
    }
}

/**
 * PackageInstaller 回执接收器（Manifest 声明，exported=false）。
 * 只认自家 action；状态转交 [UpdateInstaller.onStatusIntent] 分类。
 */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != UpdateInstaller.ACTION_INSTALL_STATUS) return
        UpdateInstaller.onStatusIntent(context.applicationContext, intent)
    }
}
