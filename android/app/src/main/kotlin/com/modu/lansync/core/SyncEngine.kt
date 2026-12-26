package com.modu.lansync.core

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Collections
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Phase { CONNECTING, COMPARING, DOWNLOADING, CLEANING }

data class SyncProgress(
  val phase: Phase = Phase.CONNECTING,
  val scanned: Int = 0,
  val scanTotal: Int = 0,
  val toDownload: Int = 0,
  val downloaded: Int = 0,
  val bytesTotal: Long = 0,
  val bytesDone: Long = 0,
  val toDelete: Int = 0,
  val deleted: Int = 0,
)

data class SyncResult(
  val total: Int,
  val downloaded: Int,
  val deleted: Int,
  val bytes: Long,
  val failed: List<String>,
  /** 大于 0：要删的文件异常多，已先跳过删除，等用户确认。 */
  val heldDeletes: Int,
  /** 电脑上最近改过的笔记，新的在前。 */
  val recent: List<RemoteFile> = emptyList(),
)

/**
 * 单向镜像：让 [root] 和电脑端清单保持一致。只读电脑，只写 [root]。
 *
 * 安全约定：
 * - 新内容先写进 .sync_tmp，大小和 SHA-256 都对上才原子替换；任何时刻断网、断电，原笔记都是完整的。
 * - 全部下载完成后才删除多余文件；途中断开则一个都不删。
 * - 文件夹里没有镜像标记且不为空时拒绝工作，防止误选文件夹后清空别的资料。
 */
class SyncEngine(
  private val root: File,
  private val source: MirrorSource,
  private val store: StateStore,
  private val serverId: String,
  private val parallel: Int = 4,
  private val onProgress: (SyncProgress) -> Unit = {},
) {
  private class Local(val rel: String, val file: File)

  private val tmpDir = File(root, IgnoreMatcher.TMP_DIR)

  suspend fun sync(allowMassDelete: Boolean = false): SyncResult =
    withContext(Dispatchers.IO) {
      val first = round(allowMassDelete)
      if (first.failed.isEmpty()) return@withContext first
      // 失败的多半是电脑上正在编辑的文件：等它更新完清单，再来一轮
      delay(RETRY_DELAY_MS)
      val second = round(allowMassDelete)
      second.copy(
        downloaded = first.downloaded + second.downloaded,
        deleted = first.deleted + second.deleted,
        bytes = first.bytes + second.bytes,
      )
    }

  private suspend fun round(allowMassDelete: Boolean): SyncResult {
    var p = SyncProgress()
    onProgress(p)
    prepareRoot()
    val manifest = source.manifest()
    if (manifest.id != serverId) throw SyncException.Unauthorized()
    val matcher = IgnoreMatcher(manifest.ignore)
    store.load(root.path)

    // —— 比对 ——
    val failed = Collections.synchronizedList(mutableListOf<String>())
    val remote = LinkedHashMap<String, RemoteFile>(manifest.files.size * 2)
    for (f in manifest.files) {
      if (!isSafe(f.path)) failed += f.path
      else if (!matcher.matches(f.path, false)) remote[key(f.path)] = f // 平板自己的文件即使清单里有也不碰
    }

    val dirs = mutableListOf<Pair<String, File>>()
    val local = LinkedHashMap<String, Local>()
    scan(root, "", matcher, local, dirs)

    p = p.copy(phase = Phase.COMPARING, scanTotal = remote.size)
    onProgress(p)
    val todo = mutableListOf<RemoteFile>()
    var scanned = 0
    for ((k, r) in remote) {
      currentCoroutineContext().ensureActive()
      val l = local[k]
      if (l == null || !sameContent(k, l.file, r)) todo += r else if (l.rel != r.path) fixCase(l, r.path)
      if (++scanned % 50 == 0) onProgress(p.copy(scanned = scanned))
    }
    val held = manifest.unreadable.map(::key)
    val extra = local.filter { (k, _) -> k !in remote && held.none { h -> k == h || (h.endsWith("/") && k.startsWith(h)) } }
    // 电脑上只是挪了位置或改了名的不算丢失
    val remoteHashes = remote.values.mapTo(HashSet()) { it.sha256 }
    val lost = extra.keys.count { store[it]?.h !in remoteHashes }
    val massDelete = !allowMassDelete && lost > MASS_DELETE_MIN && lost > local.size * MASS_DELETE_RATIO
    val doomed = if (massDelete) emptyMap() else extra

    val bytesTotal = todo.sumOf { it.size }
    p = p.copy(scanned = remote.size, toDownload = todo.size, bytesTotal = bytesTotal, toDelete = doomed.size)
    onProgress(p)
    if (bytesTotal > 0 && root.usableSpace < bytesTotal + SPACE_MARGIN) throw SyncException.NoSpace(bytesTotal + SPACE_MARGIN)

    val deleted = AtomicInteger()
    fun remove(k: String, l: Local) {
      if (l.file.delete() || !l.file.exists()) { store.remove(k); deleted.incrementAndGet() } else failed += l.rel
    }

    val done = AtomicInteger()
    val bytes = AtomicLong()
    try {
      // 名字冲突（文件变成了文件夹，或反过来）必须先让路，其余删除放到最后
      val needDirs = todo.flatMapTo(HashSet()) { parents(key(it.path)) }
      val needFiles = todo.mapTo(HashSet()) { key(it.path) }
      val blockers = doomed.filter { (k, _) -> k in needDirs || parents(k).any { it in needFiles } }
      blockers.forEach { (k, l) -> remove(k, l) }
      if (blockers.isNotEmpty()) pruneEmpty(dirs, held)

      // —— 下载 ——
      if (todo.isNotEmpty()) {
        p = p.copy(phase = Phase.DOWNLOADING)
        val base = p
        val report = { onProgress(base.copy(downloaded = done.get(), bytesDone = bytes.get(), deleted = deleted.get())) }
        report()
        tmpDir.mkdirs()
        val next = AtomicInteger()
        coroutineScope {
          repeat(minOf(parallel, todo.size)) { worker ->
            launch {
              while (true) {
                val f = todo.getOrNull(next.getAndIncrement()) ?: break
                try {
                  fetch(f, File(tmpDir, "$worker.part"), bytes, report)
                  done.incrementAndGet()
                } catch (_: FileChangedException) {
                  failed += f.path
                }
                report()
              }
            }
          }
        }
        p = p.copy(downloaded = done.get(), bytesDone = bytes.get())
      }

      // —— 清理 ——
      p = p.copy(phase = Phase.CLEANING)
      onProgress(p)
      for ((k, l) in doomed - blockers.keys) {
        currentCoroutineContext().ensureActive()
        remove(k, l)
      }
      if (!massDelete) pruneEmpty(dirs, held)
      onProgress(p.copy(deleted = deleted.get()))
    } finally {
      withContext(NonCancellable) {
        tmpDir.deleteRecursively()
        store.save(root.path) // 中断后已完成的部分不用重来
      }
    }
    return SyncResult(remote.size, done.get(), deleted.get(), bytes.get(), failed.toList(), if (massDelete) extra.size else 0, recentNotes(remote.values))
  }

  private fun prepareRoot() {
    if (!root.isDirectory && !root.mkdirs()) throw SyncException.Folder("无法创建文件夹，请检查存储权限")
    val marker = File(root, IgnoreMatcher.MARKER)
    if (!marker.exists()) {
      val names = root.list() ?: throw SyncException.Folder("读不了镜像文件夹，请检查存储权限")
      if (names.any { it != IgnoreMatcher.TMP_DIR && it != ".nomedia" }) throw SyncException.Folder("镜像文件夹里有其他文件，请重新选择")
      claim(root, serverId)
    } else if (marker.readText().trim() != serverId) {
      throw SyncException.Folder("这个文件夹属于另一台电脑的镜像，请重新选择")
    }
    tmpDir.deleteRecursively()
  }

  /** 读不出目录内容时必须报错，不能当成空目录。 */
  private fun scan(dir: File, prefix: String, m: IgnoreMatcher, files: MutableMap<String, Local>, dirs: MutableList<Pair<String, File>>) {
    val children = dir.listFiles() ?: throw SyncException.Folder("读不了文件夹 ${prefix.ifEmpty { root.name }}")
    for (f in children) {
      val rel = prefix + f.name
      val isDir = f.isDirectory
      if (m.matches(rel, isDir)) continue
      if (isDir) {
        scan(f, "$rel/", m, files, dirs)
        dirs += rel to f // 子目录先入列，后面可以按顺序自底向上清理
      } else {
        files[key(rel)] = Local(rel, f)
      }
    }
  }

  private fun sameContent(k: String, f: File, r: RemoteFile): Boolean {
    val size = f.length()
    if (size != r.size) return false
    val rec = store[k]
    if (rec != null && rec.s == size && rec.m == f.lastModified()) return rec.h == r.sha256
    val sha = try { sha256(f) } catch (_: IOException) { return false }
    store.put(k, f, sha)
    return sha == r.sha256
  }

  private suspend fun fetch(f: RemoteFile, tmp: File, bytes: AtomicLong, report: () -> Unit) {
    var attempt = 0
    while (true) {
      var got = 0L
      try {
        val md = MessageDigest.getInstance("SHA-256")
        DigestOutputStream(BufferedOutputStream(LocalFileStream(tmp), 128 * 1024), md).use { out ->
          source.download(f.path, out) { n -> got += n; bytes.addAndGet(n.toLong()); report() }
        }
        if (got != f.size || md.digest().hex() != f.sha256) throw FileChangedException("内容校验不符")
        commit(f, tmp)
        return
      } catch (e: LocalWriteException) {
        bytes.addAndGet(-got)
        if (root.usableSpace < SPACE_MARGIN) throw SyncException.NoSpace(f.size)
        throw FileChangedException("写入失败：${e.message}")
      } catch (e: FileChangedException) {
        bytes.addAndGet(-got)
        throw e
      } catch (e: IOException) {
        bytes.addAndGet(-got)
        if (++attempt >= MAX_ATTEMPTS) throw SyncException.ConnectionLost(e)
        delay(400L * attempt)
      }
    }
  }

  private fun commit(f: RemoteFile, tmp: File) {
    val target = File(root, f.path)
    val dir = target.parentFile!!
    try {
      if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("无法创建文件夹")
      tmp.setLastModified(f.mtime * 1000)
      Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } catch (e: IOException) {
      throw LocalWriteException(e)
    }
    store.put(key(f.path), target, f.sha256)
  }

  /** 电脑上只改了文件名大小写：共享存储不分大小写，借临时名中转一次。 */
  private fun fixCase(l: Local, want: String) {
    if (l.rel.substringBeforeLast('/', "") != want.substringBeforeLast('/', "")) return
    val mid = File(l.file.parentFile, ".modu-rename.tmp")
    if (l.file.renameTo(mid) && !mid.renameTo(File(root, want))) mid.renameTo(l.file)
  }

  private fun pruneEmpty(dirs: List<Pair<String, File>>, held: List<String>) {
    for ((rel, d) in dirs) {
      val k = key(rel) + "/"
      if (held.none { it.startsWith(k) || k.startsWith(it) } && d.list()?.isEmpty() == true) d.delete()
    }
  }

  private class LocalWriteException(cause: IOException) : IOException(cause.message, cause)

  /** 把“写平板失败”和“网络断了”区分开。 */
  private class LocalFileStream(f: File) : java.io.OutputStream() {
    private val out = try { FileOutputStream(f) } catch (e: IOException) { throw LocalWriteException(e) }
    override fun write(b: Int) = guard { out.write(b) }
    override fun write(b: ByteArray, off: Int, len: Int) = guard { out.write(b, off, len) }
    override fun close() = guard { out.close() }
    private inline fun guard(f: () -> Unit) = try { f() } catch (e: IOException) { throw LocalWriteException(e) }
  }

  companion object {
    const val MASS_DELETE_MIN = 30
    const val MASS_DELETE_RATIO = 0.3
    private const val SPACE_MARGIN = 50L * 1024 * 1024
    private const val RETRY_DELAY_MS = 1500L
    private const val MAX_ATTEMPTS = 3

    /** 把文件夹登记为 [serverId] 的镜像。只应在用户确认过或文件夹为空时调用。 */
    fun claim(root: File, serverId: String) {
      if (!root.isDirectory && !root.mkdirs()) throw SyncException.Folder("无法创建文件夹，请检查存储权限")
      try {
        File(root, IgnoreMatcher.MARKER).writeText(serverId)
        File(root, ".nomedia").createNewFile()
      } catch (e: IOException) {
        throw SyncException.Folder("无法写入镜像文件夹，请检查存储权限")
      }
    }

    /** 比较用的键：安卓共享存储和 Windows 一样不分大小写。 */
    fun key(path: String): String = Normalizer.normalize(path, Normalizer.Form.NFC).lowercase(Locale.ROOT)

    private fun recentNotes(files: Collection<RemoteFile>): List<RemoteFile> =
      files.filter { f -> f.path.substringAfterLast('.').lowercase() in NOTE_TYPES && f.path.split('/').none { it.startsWith(".") } }
        .sortedByDescending { it.mtime }.take(20)

    private val NOTE_TYPES = setOf("md", "canvas", "pdf")

    private fun parents(k: String): List<String> = k.indices.filter { k[it] == '/' }.map { k.substring(0, it) }

    /** 清单来自网络，落盘前再查一遍，绝不写到镜像文件夹外面。 */
    fun isSafe(path: String): Boolean =
      path.isNotEmpty() && '\\' !in path && '\u0000' !in path && path.split('/').none { it.isEmpty() || it == "." || it == ".." }

    fun sha256(f: File): String {
      val md = MessageDigest.getInstance("SHA-256")
      f.inputStream().use { s ->
        val buf = ByteArray(128 * 1024)
        while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) }
      }
      return md.digest().hex()
    }
  }
}
