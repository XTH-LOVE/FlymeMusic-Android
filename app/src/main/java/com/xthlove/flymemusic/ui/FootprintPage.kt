package com.xthlove.flymemusic.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.CityLocator
import com.xthlove.flymemusic.data.FootprintEngine
import com.xthlove.flymemusic.data.FootprintEntry
import kotlinx.coroutines.launch

/**
 * 32 听歌足迹：记录在哪些城市听过歌。
 * - 定位可选：只申请粗略定位，反查出城市名就丢弃坐标；
 * - 无权限/不想给：手动输入城市同样能记；
 * - 不引地图 SDK，明说用城市卡片墙 + 时间线呈现；
 * - 数据只存本机 flyme-batch3b.json，可逐条删、一键清空。
 */
@Composable
fun FootprintPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val store = rememberBatch3BEngines(vm)
    val scope = rememberCoroutineScope()
    val footprints by store.footprints.collectAsState()
    val prefsVer by store.prefsVersion.collectAsState()
    val playerState by vm.player.state.collectAsState()

    var hasPermission by remember { mutableStateOf(CityLocator.hasPermission(context)) }
    var locating by remember { mutableStateOf(false) }
    var manualCity by remember { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    val autoRecord = remember(prefsVer) { store.footprintAutoRecord }

    fun recordCurrentCity() {
        if (locating) return
        locating = true
        scope.launch {
            val city = FootprintEngine.recordCurrentCity(
                context, store, playerState.current,
            )
            locating = false
            vm.toast(
                if (city != null) "已记录：$city"
                else "没定位到城市（可能定位服务关着或信号弱），可以手动添加",
            )
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasPermission = granted
        if (granted) {
            vm.toast("已获得粗略定位权限，只用来反查城市名")
            recordCurrentCity()
        } else {
            vm.toast("没给定位权限也没关系，下面手动添加城市一样能记")
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "听歌足迹")
            Text(
                "把听歌的城市一座座点亮。这里没有地图 SDK，" +
                    "用城市卡片墙加时间线呈现你的足迹。",
                fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))

            // 概览数字
            FlymeCard(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 18.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    FootprintStat("${footprints.size}", "座城市")
                    FootprintStat("${footprints.sumOf { it.count }}", "次记录")
                    FootprintStat(
                        footprints.firstOrNull()?.city ?: "—", "最近一座",
                    )
                }
            }
            Spacer(Modifier.height(14.dp))

            // 记录方式
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        "记录当前城市", fontSize = 16.sp, lineHeight = 20.sp,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (hasPermission) {
                            "已获得粗略定位权限：点下面按钮反查当前城市名并记录" +
                                (playerState.current?.let { "，带上正在听的《${it.name}》" } ?: "")
                        } else {
                            "需要粗略定位权限（只到城市级，不要精确位置）。" +
                                "坐标只在内存里反查城市名，不保存、不上传。"
                        },
                        fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                    )
                    Spacer(Modifier.height(12.dp))
                    InkPillButton(
                        when {
                            locating -> "定位中…"
                            hasPermission -> "记录当前城市"
                            else -> "授权粗略定位并记录"
                        },
                    ) {
                        scope.launch {
                            if (vm.confirmSystemFirstUse(
                                    SystemGates.LOCATION, hasPermission)
                            ) {
                                if (hasPermission) recordCurrentCity()
                                else permissionLauncher.launch(
                                    Manifest.permission.ACCESS_COARSE_LOCATION)
                            } else vm.toast(systemGateDeclinedText(SystemGates.LOCATION))
                        }
                    }
                }
                Batch3BSwitchRow(
                    title = "听歌时自动记录城市",
                    hint = "打开且有定位权限时，切歌会顺手记一笔当前城市（15 分钟最多一次）。默认关。",
                    checked = autoRecord,
                ) { on ->
                    if (on && !hasPermission) {
                        scope.launch {
                            if (vm.confirmSystemFirstUse(SystemGates.LOCATION)) {
                                store.footprintAutoRecord = true
                                permissionLauncher.launch(
                                    Manifest.permission.ACCESS_COARSE_LOCATION)
                            } else vm.toast(systemGateDeclinedText(SystemGates.LOCATION))
                        }
                    } else {
                        store.footprintAutoRecord = on
                    }
                }
                Column(Modifier.padding(16.dp)) {
                    Text(
                        "手动添加城市", fontSize = 16.sp, lineHeight = 20.sp,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "没权限或想补记去过的城市，直接输入城市名。",
                        fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.weight(1f).height(48.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(c.inset)
                                .border(0.5.dp, c.hairline, RoundedCornerShape(16.dp))
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (manualCity.isEmpty()) {
                                Text(
                                    "例如：贵德 / 公主岭 / 成都",
                                    fontSize = 15.sp, lineHeight = 20.sp, color = c.ink3,
                                )
                            }
                            BasicTextField(
                                value = manualCity,
                                onValueChange = { manualCity = it.take(40) },
                                singleLine = true,
                                textStyle = TextStyle(
                                    fontSize = 15.sp, lineHeight = 20.sp, color = c.ink,
                                ),
                                cursorBrush = SolidColor(c.ink),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Box(
                            Modifier.height(48.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(c.inset)
                                .flymeClickable("添加城市到足迹") {
                                    val entry = store.recordFootprint(
                                        manualCity, source = "manual",
                                        track = playerState.current,
                                    )
                                    if (entry != null) {
                                        vm.toast("已添加：${entry.city}")
                                        manualCity = ""
                                    } else {
                                        vm.toast("先输入城市名")
                                    }
                                }
                                .padding(horizontal = 20.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "添加", fontSize = 15.sp, lineHeight = 19.sp,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                        }
                    }
                }
            }
        }

        if (footprints.isEmpty()) {
            item {
                Spacer(Modifier.height(16.dp))
                EmptyState(
                    "还没有足迹",
                    "记录当前城市，或手动添加一座你听过歌的城市，第一张卡片就会点亮。",
                    icon = Icons.Outlined.Place,
                )
            }
        } else {
            item { SectionTitle("城市卡片墙") }
            items(
                footprints.chunked(2),
                key = { row -> row.joinToString("|") { it.id } },
                contentType = { "footprint-row" },
            ) { row ->
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    row.forEach { entry ->
                        FootprintCityCard(
                            entry = entry,
                            modifier = Modifier.weight(1f),
                            onDelete = {
                                store.removeFootprint(entry.id)
                                vm.toast("已删除${entry.city}的足迹")
                            },
                        )
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }

            item { SectionTitle("时间线") }
            item {
                FlymeCard(Modifier.fillMaxWidth()) {
                    footprints.forEachIndexed { i, entry ->
                        Row(
                            Modifier.fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(
                                    Modifier.size(10.dp).clip(CircleShape)
                                        .background(c.emerald),
                                )
                                if (i < footprints.lastIndex) {
                                    Box(
                                        Modifier.width(2.dp).height(34.dp)
                                            .background(c.hairline),
                                    )
                                }
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    buildString {
                                        append(entry.city)
                                        if (entry.region.isNotBlank()) append(" · ${entry.region}")
                                        append(" · 第 ${entry.count} 次")
                                    },
                                    fontSize = 15.sp, lineHeight = 20.sp,
                                    fontWeight = FontWeight.SemiBold, color = c.ink,
                                )
                                Text(
                                    buildString {
                                        append("最近 ${batch3BDateTimeText(entry.lastAt)}")
                                        append(
                                            if (entry.source == "location") " · 定位记录"
                                            else " · 手动添加",
                                        )
                                        if (entry.lastTrackName.isNotBlank()) {
                                            append(" · 在听《${entry.lastTrackName}》")
                                        }
                                    },
                                    fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(16.dp))
            Batch3BNote(
                "隐私：足迹只存城市名、地区名、记录次数和最近听的歌，" +
                    "保存在本机 flyme-batch3b.json，不上传任何服务器；" +
                    "定位坐标只在内存里反查城市名，查完即弃，不落盘。" +
                    "自动记录默认关，打开也只在切歌时节流记录。",
            )
            if (footprints.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Box(
                    Modifier.height(44.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(c.inset)
                        .flymeClickable("清空全部足迹") { confirmClear = true }
                        .padding(horizontal = 20.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "清空全部足迹", fontSize = 14.sp, lineHeight = 18.sp,
                        fontWeight = FontWeight.SemiBold, color = c.warn,
                    )
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空全部足迹？") },
            text = { Text("${footprints.size} 座城市的记录会全部删除，删了找不回来。") },
            confirmButton = {
                TextButton(onClick = {
                    store.clearFootprints()
                    confirmClear = false
                    vm.toast("足迹已清空")
                }) { Text("清空", color = c.warn) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun FootprintStat(value: String, label: String) {
    val c = LocalFlyme.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            value, fontSize = 22.sp, lineHeight = 28.sp,
            fontWeight = FontWeight.Bold, color = c.ink,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Text(label, fontSize = 12.sp, lineHeight = 16.sp, color = c.ink2)
    }
}

@Composable
private fun FootprintCityCard(
    entry: FootprintEntry,
    modifier: Modifier = Modifier,
    onDelete: () -> Unit,
) {
    val c = LocalFlyme.current
    FlymeCard(modifier) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (entry.source == "location") Icons.Outlined.MyLocation
                    else Icons.Outlined.Place,
                    null, tint = c.emerald, modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    entry.city, fontSize = 19.sp, lineHeight = 24.sp,
                    fontWeight = FontWeight.Bold, color = c.ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    Modifier.size(36.dp)
                        .flymeClickable("删除${entry.city}的足迹") { onDelete() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Outlined.DeleteOutline, null,
                        tint = c.ink3, modifier = Modifier.size(19.dp),
                    )
                }
            }
            if (entry.region.isNotBlank()) {
                Text(
                    entry.region, fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "听过 ${entry.count} 次 · 最近 ${batch3BDateText(entry.lastAt)}",
                fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
            )
            if (entry.lastTrackName.isNotBlank()) {
                Text(
                    "在听《${entry.lastTrackName}》" +
                        if (entry.lastArtist.isNotBlank()) " · ${entry.lastArtist}" else "",
                    fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
