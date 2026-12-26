package com.modu.lansync.core

import java.util.Locale

/** 与电脑端 ignore.go 逐条对应，两边共用 shared/ignore_vectors.json 测试。语法说明见 ignore.go。 */
class IgnoreMatcher(patterns: List<String>) {
  private class Rule(val segs: List<String>, val anchored: Boolean, val dirOnly: Boolean)

  private val rules =
    (BUILTIN + patterns).mapNotNull { raw ->
      var p = raw.trim().replace('\\', '/').lowercase(Locale.ROOT)
      if (p.isEmpty() || p.startsWith("#")) return@mapNotNull null
      val dirOnly = p.endsWith("/")
      p = p.removeSuffix("/")
      val anchored = '/' in p
      p = p.removePrefix("/")
      if (p.isEmpty()) null else Rule(p.split('/'), anchored, dirOnly)
    }

  fun matches(rel: String, isDir: Boolean): Boolean {
    val segs = rel.lowercase(Locale.ROOT).split('/')
    return rules.any { r ->
      if (r.anchored) {
        segs.size >= r.segs.size &&
          !(r.dirOnly && !isDir && segs.size == r.segs.size) &&
          r.segs.indices.all { glob(r.segs[it], segs[it]) }
      } else {
        segs.indices.any { i -> !(r.dirOnly && !isDir && i == segs.lastIndex) && glob(r.segs[0], segs[i]) }
      }
    }
  }

  private fun glob(p: String, s: String): Boolean {
    var pi = 0
    var si = 0
    var star = -1
    var mark = 0
    while (si < s.length) {
      when {
        pi < p.length && p[pi] == '*' -> { star = pi++; mark = si }
        pi < p.length && (p[pi] == '?' || p[pi] == s[si]) -> { pi++; si++ }
        star >= 0 -> { pi = star + 1; si = ++mark }
        else -> return false
      }
    }
    while (pi < p.length && p[pi] == '*') pi++
    return pi == p.length
  }

  companion object {
    const val TMP_DIR = ".sync_tmp"
    const val MARKER = ".modu-mirror"
    /** 平板自己的文件，任何情况下都不参与比对和删除。.nomedia 用来防止笔记图片灌进相册。 */
    val BUILTIN = listOf("/$TMP_DIR/", "/$MARKER", "/.nomedia")
  }
}
