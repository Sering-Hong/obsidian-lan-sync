package com.modu.lansync.core

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SyncEngineTest {
  @get:Rule val tmp = TemporaryFolder()
  private lateinit var root: File
  private lateinit var store: StateStore
  private val pc = FakePc()

  private class FakePc : MirrorSource {
    val files = sortedMapOf<String, ByteArray>()
    var unreadable = emptyList<String>()
    var ignore = listOf(".obsidian/workspace.json", ".git/")
    val served = mutableListOf<String>()
    var onDownload: suspend (String, OutputStream) -> Boolean = { _, _ -> false }

    override suspend fun manifest() =
      Manifest("pc1", "库", ignore, unreadable, files.map { (p, b) -> RemoteFile(p, b.size.toLong(), 1_700_000_000, sha(b)) })

    override suspend fun download(path: String, out: OutputStream, onBytes: (Int) -> Unit) {
      synchronized(served) { served += path }
      if (onDownload(path, out)) return
      val b = files[path] ?: throw FileChangedException("没了")
      out.write(b)
      onBytes(b.size)
    }
  }

  @Before fun setUp() {
    root = File(tmp.root, "镜像")
    store = StateStore(File(tmp.root, "state.json"))
  }

  private fun engine(onProgress: (SyncProgress) -> Unit = {}) = SyncEngine(root, pc, store, "pc1", onProgress = onProgress)
  private fun sync(mass: Boolean = false) = runBlocking { engine().sync(mass) }
  private fun put(path: String, text: String) { pc.files[path] = text.toByteArray() }
  private fun local(path: String) = File(root, path)

  private fun assertMirrored() {
    val got = root.walk().filter { it.isFile }.map { it.relativeTo(root).invariantSeparatorsPath }.filter { it != ".modu-mirror" && it != ".nomedia" }.toSortedSet()
    assertEquals(pc.files.keys.toSortedSet(), got)
    for ((p, b) in pc.files) assertArrayEquals(p, b, local(p).readBytes())
    assertFalse(local(".sync_tmp").exists())
  }

  @Test fun fullThenIncremental() {
    put("笔记/线性代数 #1 & 100%+.md", "一"); put("空.md", ""); put("a/b/c/深.md", "深"); put("emoji 😀.md", "x")
    assertEquals(4, sync().downloaded)
    assertMirrored()
    pc.served.clear()
    assertEquals(0, sync().downloaded)
    assertEquals(emptyList<String>(), pc.served)

    put("空.md", "有了"); put("新.md", "新"); pc.files.remove("a/b/c/深.md")
    val r = sync()
    assertEquals(2, r.downloaded); assertEquals(1, r.deleted)
    assertMirrored()
    assertFalse("空目录要一并清掉", local("a").exists())
  }

  @Test fun localEditIsOverwrittenEvenWithSameSize() {
    put("a.md", "电脑版本"); sync()
    local("a.md").writeText("平板版本"); local("a.md").setLastModified(1_800_000_000_000)
    assertEquals(1, sync().downloaded)
    assertMirrored()
  }

  @Test fun ignoredFilesOnTabletSurvive() {
    put("a.md", "1"); sync()
    local(".obsidian").mkdirs(); local(".obsidian/workspace.json").writeText("平板布局")
    sync()
    assertEquals("平板布局", local(".obsidian/workspace.json").readText())
  }

  @Test fun ownFilesInManifestAreSkipped() {
    put("a.md", "1"); put(".nomedia", ""); put(".modu-mirror", "别的电脑"); sync()
    assertEquals(0, sync().downloaded)
    assertEquals("pc1", local(".modu-mirror").readText())
  }

  @Test fun unreadableOnPcIsNotDeleted() {
    put("a.md", "1"); put("锁/b.md", "2"); put("c.md", "3"); sync()
    pc.files.remove("a.md"); pc.files.remove("锁/b.md"); pc.files.remove("c.md")
    pc.unreadable = listOf("a.md", "锁/")
    assertEquals(1, sync().deleted)
    assertTrue(local("a.md").exists()); assertTrue(local("锁/b.md").exists()); assertFalse(local("c.md").exists())
  }

  @Test fun connectionLostKeepsOldContentAndDeletesNothing() {
    put("旧.md", "完整的旧内容"); put("要删.md", "x"); sync()
    put("旧.md", "新内容新内容"); pc.files.remove("要删.md")
    pc.onDownload = { _, out -> out.write("新内".toByteArray()); throw IOException("断网") }
    try { sync(); fail() } catch (_: SyncException.ConnectionLost) {}
    assertEquals("完整的旧内容", local("旧.md").readText())
    assertTrue(local("要删.md").exists()); assertFalse(local(".sync_tmp").exists())
    pc.onDownload = { _, _ -> false }
    sync(); assertMirrored()
  }

  @Test fun resumeSkipsFinishedFiles() {
    repeat(20) { put("%02d.md".format(it), "内容$it") }
    pc.onDownload = { p, _ -> if (p == "15.md") throw IOException("断") else false }
    try { sync(); fail() } catch (_: SyncException.ConnectionLost) {}
    val have = root.listFiles()!!.count { it.name.endsWith(".md") }
    assertTrue(have > 0)
    pc.served.clear(); pc.onDownload = { _, _ -> false }
    assertEquals(20 - have, sync().downloaded)
    assertMirrored()
  }

  @Test fun corruptedDownloadIsRejected() {
    put("a.md", "正确"); sync(); put("a.md", "更新")
    pc.onDownload = { _, out -> out.write("坏掉".toByteArray()); true }
    assertEquals(listOf("a.md"), sync().failed)
    assertEquals("正确", local("a.md").readText())
  }

  @Test fun fileChangedMidSyncIsRetriedWithNewManifest() {
    put("a.md", "v1")
    var first = true
    pc.onDownload = { _, _ -> if (first) { first = false; put("a.md", "v2!"); throw FileChangedException("变了") } else false }
    val r = sync()
    assertEquals(0, r.failed.size); assertMirrored()
  }

  @Test fun massDeleteNeedsConfirmation() {
    repeat(100) { put("$it.md", "内容$it") }; sync()
    repeat(60) { pc.files.remove("$it.md") }; put("新.md", "照常下载")
    val r = sync()
    assertEquals(60, r.heldDeletes); assertEquals(0, r.deleted); assertEquals(1, r.downloaded)
    assertTrue(local("0.md").exists())
    assertEquals(60, sync(mass = true).deleted)
    assertMirrored()
  }

  @Test fun renamedFolderIsNotMassDelete() {
    repeat(100) { put("旧名/$it.md", "内容$it") }; sync()
    val moved = pc.files.mapKeys { it.key.replace("旧名", "新名") }
    pc.files.clear(); pc.files.putAll(moved)
    assertEquals(0, sync().heldDeletes); assertMirrored()
  }

  @Test fun refusesFolderWithOtherFiles() {
    root.mkdirs(); local("照片.jpg").writeText("重要"); put("a.md", "1")
    try { sync(); fail() } catch (_: SyncException.Folder) {}
    assertTrue(local("照片.jpg").exists())
    SyncEngine.claim(root, "pc1"); sync(); assertMirrored()
    SyncEngine.claim(root, "另一台")
    try { sync(); fail() } catch (_: SyncException.Folder) {}
  }

  @Test fun hostilePathsNeverEscape() {
    put("ok.md", "1"); put("../逃.md", "x"); put("a/../../逃.md", "x"); put("/abs.md", "x"); put("b\\..\\c.md", "x")
    assertEquals(4, sync().failed.size)
    assertTrue(local("ok.md").exists()); assertFalse(File(tmp.root, "逃.md").exists())
  }

  @Test fun fileAndFolderSwap() {
    put("甲", "文件"); put("乙/x.md", "1"); sync()
    pc.files.clear(); put("甲/y.md", "2"); put("乙", "变文件")
    sync(); assertMirrored()
  }

  @Test fun caseOnlyRename() {
    put("dir/Note.md", "1"); sync()
    pc.files.clear(); put("dir/note.md", "1")
    assertEquals(0, sync().deleted)
    assertEquals("note.md", local("dir").list()!!.single())
  }

  @Test fun cancelLeavesNoPartialFiles() = runBlocking {
    put("大.bin", "旧"); engine().sync()
    put("大.bin", "新的内容")
    pc.onDownload = { _, out -> out.write(1); delay(60_000); true }
    val job = async { engine().sync() }
    delay(300); job.cancel()
    try { job.await(); fail() } catch (_: CancellationException) {}
    assertEquals("旧", local("大.bin").readText()); assertFalse(local(".sync_tmp").exists())
  }

  @Test fun beaconParsing() {
    val ok = """{"app":"obsidian-lan-sync","id":"x","device":"书房电脑","port":27125,"fp":"ab"}"""
    assertEquals(FoundServer("10.0.0.2", 27125, "x", "书房电脑", "ab"), Discovery.parse(ok, "10.0.0.2"))
    assertEquals(null, Discovery.parse("垃圾", "10.0.0.2")); assertEquals(null, Discovery.parse(ok.replace("27125", "0"), "10.0.0.2"))
  }

  companion object {
    fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).hex()
  }
}
