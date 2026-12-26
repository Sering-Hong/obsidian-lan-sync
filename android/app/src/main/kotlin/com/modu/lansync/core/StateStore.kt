package com.modu.lansync.core

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.Serializable

/**
 * 记住每个已同步文件“落盘那一刻”的大小、修改时间和哈希。
 * 下次扫描时三者没变就不必重算哈希；被别的程序改过则会重新核对。
 * 不依赖系统能否把修改时间设成和电脑一致（部分机型的共享存储做不到）。
 */
class StateStore(private val file: File) {
  @Serializable data class Rec(val s: Long, val m: Long, val h: String)

  @Serializable private data class Saved(val root: String, val files: Map<String, Rec>)

  private val map = ConcurrentHashMap<String, Rec>()

  fun load(root: String) {
    map.clear()
    val saved = runCatching { AppJson.decodeFromString<Saved>(file.readText()) }.getOrNull() ?: return
    if (saved.root == root) map.putAll(saved.files)
  }

  operator fun get(key: String): Rec? = map[key]

  fun put(key: String, f: File, sha: String) { map[key] = Rec(f.length(), f.lastModified(), sha) }

  fun remove(key: String) { map.remove(key) }

  @Synchronized
  fun save(root: String) {
    val tmp = File(file.path + ".new")
    tmp.writeText(AppJson.encodeToString(Saved(root, map.toMap())))
    tmp.renameTo(file) || (file.delete() && tmp.renameTo(file))
  }

  fun clear() { map.clear(); file.delete() }
}
