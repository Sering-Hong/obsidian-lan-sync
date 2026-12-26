package com.modu.lansync

import com.modu.lansync.core.Phase
import com.modu.lansync.core.SyncProgress
import com.modu.lansync.data.Config
import com.modu.lansync.sync.RunState
import com.modu.lansync.ui.HomeState
import com.modu.lansync.ui.headline
import org.junit.Assert.assertEquals
import org.junit.Test

/** 标题必须和实际状态一致：离线、出错、待确认时都不能说“已同步”。 */
class HeadlineTest {
  private val ok = Config("d", serverName = "电脑", lastSyncAt = 1_798_287_300_000, lastTotal = 3)

  private fun title(c: Config, online: Boolean? = true, run: RunState = RunState()) = headline(HomeState(c, run, online, now = c.lastSyncAt + 1)).title

  @Test fun titles() {
    assertEquals("笔记已同步", title(ok))
    assertEquals("电脑不在线", title(ok, online = false))
    assertEquals("可以开始了", title(ok.copy(lastSyncAt = 0)))
    assertEquals("没有同步完", title(ok.copy(problem = "x"), online = false))
    assertEquals("需要你确认", title(ok.copy(heldDeletes = 9, problem = "x")))
    val r = RunState(true, progress = SyncProgress(Phase.DOWNLOADING, toDownload = 2, bytesTotal = 200, bytesDone = 74))
    assertEquals("正在同步 37%", title(ok.copy(problem = "x"), run = r))
  }
}
