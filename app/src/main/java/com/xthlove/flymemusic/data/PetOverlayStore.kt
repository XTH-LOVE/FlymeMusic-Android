package com.xthlove.flymemusic.data

/**
 * 宠物悬浮窗设置（与桌面歌词悬浮窗合并管理、共存不互斥）。
 *
 * 全部挂在 Store 通用 settings 通道上（扩展属性，与
 * ExperienceStore / Batch5Store 同套路），不改 Store 本体；
 * 写入 bump settingsVersion，设置页靠它感知变化。
 *
 * 共存口径：宠物与桌面歌词是两个独立开关、两个独立悬浮窗，
 * 共用同一项系统悬浮窗权限（SYSTEM_ALERT_WINDOW）与同一套
 * 首次确认门禁（SystemGates.OVERLAY）；可以只开一个，也可以
 * 两个同时开，关掉一个不影响另一个。统一启停收敛在
 * widget/OverlayWindows，设置页只改开关后调 sync。
 */

/** 宠物悬浮窗开关（实际显示还需系统悬浮窗权限）。 */
var Store.petOverlayEnabled: Boolean
    get() = getBoolean("petOverlayEnabled", false)
    set(v) = putBoolean("petOverlayEnabled", v)

/** 宠物大小 dp，48..88（原图主体等比缩放，不改形不改色）。 */
var Store.petOverlaySizeDp: Int
    get() = getInt("petOverlaySizeDp", 64).coerceIn(48, 88)
    set(v) = putInt("petOverlaySizeDp", v.coerceIn(48, 88))

/** 拖动后记住的位置（px，-1 = 默认右侧中部）。 */
var Store.petOverlayPosX: Int
    get() = getInt("petOverlayPosX", -1)
    set(v) = putInt("petOverlayPosX", v)

var Store.petOverlayPosY: Int
    get() = getInt("petOverlayPosY", -1)
    set(v) = putInt("petOverlayPosY", v)

/**
 * 贴边收起状态：-1 = 未收起（自由位置）；0 = 收在左边缘；
 * 1 = 收在右边缘。收起时只露出一部分主体，点一下展开并
 * 打开小面板，关面板后自动收回同一边。
 */
var Store.petOverlayDockSide: Int
    get() = getInt("petOverlayDockSide", -1).coerceIn(-1, 1)
    set(v) = putInt("petOverlayDockSide", v.coerceIn(-1, 1))
