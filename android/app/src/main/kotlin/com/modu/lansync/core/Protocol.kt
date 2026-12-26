package com.modu.lansync.core

import java.io.OutputStream
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val AppJson = Json { ignoreUnknownKeys = true }

const val APP_ID = "obsidian-lan-sync"

@Serializable data class RemoteFile(val path: String, val size: Long, val mtime: Long, val sha256: String)

@Serializable
data class Manifest(
  val id: String,
  val vault: String = "",
  val ignore: List<String> = emptyList(),
  val unreadable: List<String> = emptyList(),
  val files: List<RemoteFile>,
)

@Serializable data class Ping(val app: String, val device: String = "", val version: String = "", val id: String = "", val state: String = "")

@Serializable
data class PairRequest(val pin: String, @SerialName("device_name") val deviceName: String, @SerialName("device_id") val deviceId: String)

@Serializable data class PairResponse(val token: String, val id: String, val device: String)

@Serializable
data class ApiError(val error: String = "", val message: String = "", @SerialName("attempts_left") val attemptsLeft: Int? = null)

/** 局域网广播内容。fp 是电脑端证书指纹。 */
@Serializable
data class Beacon(val app: String, val id: String, val device: String, val port: Int, val fp: String = "", val version: String = "")

/** 会让整次同步停下的问题；单个文件的问题不走这里。 */
sealed class SyncException(message: String, cause: Throwable? = null) : Exception(message, cause) {
  class Offline(cause: Throwable? = null) : SyncException("连不上电脑", cause)
  class ConnectionLost(cause: Throwable? = null) : SyncException("同步途中断开了，下次会接着同步", cause)
  class Unauthorized : SyncException("配对已失效，请重新配对")
  class ServerNotReady(message: String) : SyncException(message)
  class Folder(message: String) : SyncException(message)
  class NoSpace(val needBytes: Long) : SyncException("平板空间不够")
}

/** 单个文件在电脑上刚好变了、没了或被占用，等清单更新后重取即可。 */
class FileChangedException(message: String) : Exception(message)

interface MirrorSource {
  suspend fun manifest(): Manifest

  /** 把文件写进 [out]，[onBytes] 汇报新增字节数。 */
  suspend fun download(path: String, out: OutputStream, onBytes: (Int) -> Unit)
}
