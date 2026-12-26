package com.modu.lansync.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import com.modu.lansync.core.IgnoreMatcher
import java.io.File
import java.io.IOException

sealed interface FolderCheck {
  data object Ok : FolderCheck
  /** 里面已有别的文件，成为镜像后会被清掉，需要用户确认。 */
  data class HasFiles(val count: Int) : FolderCheck
  data class Bad(val reason: String) : FolderCheck
}

object Folders {
  val storage: File get() = Environment.getExternalStorageDirectory()
  val default: String get() = File(storage, "Documents/ObsidianMirror").path

  fun hasPermission(c: Context): Boolean =
    if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
    else c.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

  /** 系统文件夹选择器给的是 URI，这里换算成真实路径；换算不了返回 null。 */
  fun pathOf(uri: Uri): String? {
    if (uri.authority != "com.android.externalstorage.documents") return null
    val id = DocumentsContract.getTreeDocumentId(uri)
    val volume = id.substringBefore(':')
    val rel = id.substringAfter(':', "")
    val base = if (volume == "primary") storage else File("/storage/$volume")
    return File(base, rel).path.trimEnd('/')
  }

  /** 显示用：去掉 /storage/emulated/0 前缀。 */
  fun pretty(path: String): String = path.removePrefix("/storage/emulated/0/")

  fun check(path: String, serverId: String): FolderCheck {
    val f = File(path.trim())
    if (!f.isAbsolute) return FolderCheck.Bad("请填写完整路径")
    val dir = try { f.canonicalFile } catch (_: IOException) { return FolderCheck.Bad("路径不对") }
    val root = storage.canonicalFile
    val rel = dir.path.removePrefix(root.path).trim('/')
    if (dir == root || root.path.startsWith(dir.path + "/")) return FolderCheck.Bad("不能用整个存储空间，请选一个单独的文件夹")
    if ('/' !in rel && rel.lowercase() in SYSTEM_DIRS) return FolderCheck.Bad("不能直接用系统文件夹 $rel，请在里面新建一个")
    if (rel.lowercase().startsWith("android/")) return FolderCheck.Bad("系统不允许使用 Android 文件夹")
    if (dir.exists() && !dir.isDirectory) return FolderCheck.Bad("这是一个文件，不是文件夹")
    if (!dir.isDirectory) return FolderCheck.Ok
    val names = dir.list() ?: return FolderCheck.Bad("读不了这个文件夹")
    val marker = File(dir, IgnoreMatcher.MARKER)
    if (marker.exists() && runCatching { marker.readText().trim() }.getOrNull() == serverId) return FolderCheck.Ok
    val others = names.count { it != IgnoreMatcher.MARKER && it != IgnoreMatcher.TMP_DIR && it != ".nomedia" }
    return if (others == 0) FolderCheck.Ok else FolderCheck.HasFiles(others)
  }

  private val SYSTEM_DIRS =
    setOf("documents", "download", "downloads", "dcim", "pictures", "music", "movies", "android", "podcasts", "alarms", "ringtones", "notifications", "recordings", "audiobooks")
}
