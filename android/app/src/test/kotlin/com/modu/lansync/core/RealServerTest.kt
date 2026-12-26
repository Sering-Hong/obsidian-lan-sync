package com.modu.lansync.core

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test

/** 对着真的电脑端跑。平时跳过；设置环境变量 LANSYNC_E2E=端口|PIN|目标文件夹 后启用。 */
class RealServerTest {
  @Test fun pairAndMirror() = runBlocking {
    val env = System.getenv("LANSYNC_E2E")
    assumeTrue(env != null)
    val (port, pin, dir) = env!!.split('|')
    val wrong = if (pin == "0000") "0001" else "0000"
    try { ApiClient("127.0.0.1", port.toInt()).pair(wrong, "测试机"); fail() } catch (e: PairFailed) { assertEquals(4, e.attemptsLeft) }
    val p = ApiClient("127.0.0.1", port.toInt(), deviceId = "e2e").pair(pin, "测试机")
    assertTrue(p.fingerprint.length == 64)
    assertNull("指纹不符必须拒绝连接", ApiClient("127.0.0.1", port.toInt(), fingerprint = "00".repeat(32)).ping())
    try { ApiClient("127.0.0.1", port.toInt(), "bad", p.fingerprint).manifest(); fail() } catch (_: SyncException.Unauthorized) {}

    val api = ApiClient("127.0.0.1", port.toInt(), p.token, p.fingerprint, "e2e")
    val store = StateStore(File(dir, "state.json"))
    val engine = SyncEngine(File(dir, "镜像"), api, store, p.serverId)
    var t = System.currentTimeMillis()
    val r = engine.sync()
    println("首次：${r.total} 个，下载 ${r.downloaded}，${r.bytes / 1_000_000} MB，${System.currentTimeMillis() - t} ms，失败 ${r.failed}")
    t = System.currentTimeMillis()
    val again = engine.sync()
    println("再次：下载 ${again.downloaded}，删除 ${again.deleted}，${System.currentTimeMillis() - t} ms")
    assertEquals(0, r.failed.size); assertEquals(0, again.downloaded); assertEquals(r.total, r.downloaded)
  }
}
