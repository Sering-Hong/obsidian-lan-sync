package com.modu.lansync.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.modu.lansync.core.FoundServer
import com.modu.lansync.core.Phase
import com.modu.lansync.core.SyncProgress
import com.modu.lansync.data.Config
import com.modu.lansync.data.FolderCheck
import com.modu.lansync.data.LogEntry
import com.modu.lansync.data.RecentNote
import com.modu.lansync.sync.RunState

// 预览用示意数据
private const val NOW = 1_798_287_300_000L
private const val H = 3_600_000L
private const val WIDE = "spec:width=1280dp,height=800dp,dpi=240"
private const val TALL = "spec:width=800dp,height=1280dp,dpi=240"

private val demo =
  Config(
    deviceId = "x", host = "192.168.1.8", port = 27125, token = "t", serverId = "s", serverName = "书房电脑", folder = "/storage/emulated/0/Documents/ObsidianMirror",
    lastSyncAt = NOW, lastTotal = 2236,
    recent = listOf("课程/操作系统/进程与线程.md", "读书/设计心理学 摘录.md", "项目/毕业设计/开题计划.md", "日记/本周回顾.md").mapIndexed { i, p -> RecentNote(p, NOW - i * 9 * H) },
    logs = listOf(LogEntry(NOW, "手动", "更新 6 个（1.2 MB），删除 1 个", true), LogEntry(NOW - 20 * H, "定时", "同步途中断开了，下次会接着同步", false), LogEntry(NOW - 26 * H, "连上 Wi-Fi", "更新 3 个（48 KB）", true)),
  )
private val syncing = RunState(true, true, SyncProgress(Phase.DOWNLOADING, 2236, 2236, 2236, 812, 964_000_000, 356_000_000, 3), 42_000_000)

@Preview(name = "home", device = WIDE) @Composable fun HomeWide() = ModuTheme { HomeScreen(HomeState(demo, online = true, now = NOW)) {} }
@Preview(name = "home-tall", device = TALL) @Composable fun HomeTall() = ModuTheme { HomeScreen(HomeState(demo, online = true, now = NOW)) {} }
@Preview(name = "home-big", device = WIDE, fontScale = 1.5f) @Composable fun HomeBigFont() = ModuTheme { HomeScreen(HomeState(demo, online = true, now = NOW)) {} }
@Preview(name = "sync", device = WIDE) @Composable fun Syncing() = ModuTheme { HomeScreen(HomeState(demo, syncing, true, now = NOW)) {} }
@Preview(name = "offline", device = WIDE) @Composable fun Offline() = ModuTheme { HomeScreen(HomeState(demo, online = false, now = NOW + 30 * H)) {} }
@Preview(name = "held", device = WIDE) @Composable fun Held() = ModuTheme { HomeScreen(HomeState(demo.copy(heldDeletes = 812), online = true, now = NOW)) {} }
@Preview(name = "find", device = WIDE) @Composable fun Find() = ModuTheme { PairScreen(PairState(listOf(FoundServer("192.168.1.8", 27125, "s", "书房电脑", "")))) {} }
@Preview(name = "pin", device = WIDE) @Composable fun Pin() = ModuTheme { PairScreen(PairState(target = PairTarget("192.168.1.8", 27125, "书房电脑", ""), pin = "95", error = "")) {} }
@Preview(name = "folder", device = WIDE) @Composable fun Folder() = ModuTheme { FolderScreen("/storage/emulated/0/Documents/旧笔记", FolderCheck.HasFiles(37), false, {}, {}, {}, {}) }
@Preview(name = "settings", widthDp = 640) @Composable fun Settings() = ModuTheme { androidx.compose.material3.Surface { SettingsPanel(HomeState(demo, online = true, batteryFree = false, now = NOW)) {} } }
@Preview(name = "logs", widthDp = 640) @Composable fun Logs() = ModuTheme { androidx.compose.material3.Surface { LogsPanel(HomeState(demo, online = true, now = NOW)) } }
