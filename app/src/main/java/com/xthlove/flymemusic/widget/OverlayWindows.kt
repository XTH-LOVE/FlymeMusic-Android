package com.xthlove.flymemusic.widget

import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.xthlove.flymemusic.data.Store
import com.xthlove.flymemusic.data.floatingLyricEnabled
import com.xthlove.flymemusic.data.petOverlayEnabled

/**
 * 悬浮窗统一管理（桌面歌词 + 宠物，合并管理、共存不互斥）。
 *
 * 口径（设置页文案与此一致）：
 * - 两个独立开关、两个独立悬浮窗，可以只开一个，也可以
 *   两个同时开；关掉一个不影响另一个；
 * - 共用同一项系统悬浮窗权限与同一套首次确认门禁
 *   （SystemGates.OVERLAY，确认过一次两个都不再弹）；
 * - 所有启停都收敛到这里：调用方只改 Store 开关，再调
 *   [sync] 按开关对账启停，不再各页直连某个 Service，
 *   避免「关歌词把宠物一起关了」这类串扰；
 * - 无权限时 sync 不硬闯、也不清开关（保留用户意图），
 *   返回 false 由调用方走授权引导；授权回来再 sync 即拉起。
 */
object OverlayWindows {

    fun canDraw(context: Context): Boolean =
        Settings.canDrawOverlays(context)

    /** 跳转系统悬浮窗授权页（本 App 的那一页，两个窗共用）。 */
    fun overlayPermissionIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            android.net.Uri.parse("package:${context.packageName}"),
        )

    /** 任一悬浮窗开关开着（不代表正在显示，还需权限）。 */
    fun anyEnabled(context: Context): Boolean = try {
        val s = Store.get(context)
        s.floatingLyricEnabled || s.petOverlayEnabled
    } catch (e: Exception) {
        false
    }

    /**
     * 按开关对账：开着的拉起（已在跑则刷新外观）、关着的停掉。
     * 返回「开关开着的窗是否都已成功拉起」；无权限且有开关
     * 开着时返回 false（调用方引导授权），全关时返回 true。
     */
    fun sync(context: Context): Boolean {
        val store = try {
            Store.get(context)
        } catch (e: Exception) {
            return false
        }
        val lyricOn = store.floatingLyricEnabled
        val petOn = store.petOverlayEnabled
        if (!lyricOn && FloatingLyricService.isRunning) {
            FloatingLyricService.stop(context)
        }
        if (!petOn && PetOverlayService.isRunning) {
            PetOverlayService.stop(context)
        }
        if (!lyricOn && !petOn) return true
        if (!canDraw(context)) return false
        var ok = true
        if (lyricOn) {
            val lyricOk = if (FloatingLyricService.isRunning) {
                FloatingLyricService.refresh(context)
                true
            } else {
                FloatingLyricService.start(context)
            }
            ok = lyricOk && ok
        }
        if (petOn) {
            val petOk = if (PetOverlayService.isRunning) {
                PetOverlayService.refresh(context)
                true
            } else {
                PetOverlayService.start(context)
            }
            ok = petOk && ok
        }
        return ok
    }

    /** 设置改动后刷新正在运行的两个窗（未运行的无事发生）。 */
    fun refreshAll(context: Context) {
        FloatingLyricService.refresh(context)
        PetOverlayService.refresh(context)
    }
}
