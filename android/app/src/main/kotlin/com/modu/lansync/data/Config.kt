package com.modu.lansync.data

import android.content.Context
import com.modu.lansync.core.AppJson
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

@Serializable
data class LogEntry(val time: Long, val trigger: String, val text: String, val ok: Boolean)

@Serializable data class RecentNote(val path: String, val time: Long)

@Serializable
data class Config(
  val deviceId: String,
  val host: String = "",
  val port: Int = 0,
  val token: String = "",
  val fingerprint: String = "",
  val serverId: String = "",
  val serverName: String = "",
  val folder: String = "",
  /** 自动同步间隔（分钟），0 表示关闭。 */
  val intervalMin: Int = 30,
  val lastSyncAt: Long = 0,
  val lastTotal: Int = 0,
  /** 等用户确认的大批量删除数，0 表示没有。 */
  val heldDeletes: Int = 0,
  val needRepair: Boolean = false,
  /** 上次同步出的、需要用户知道的问题；连不上电脑不算。 */
  val problem: String = "",
  val logs: List<LogEntry> = emptyList(),
  val recent: List<RecentNote> = emptyList(),
) {
  val paired get() = token.isNotEmpty() && !needRepair
}

class ConfigStore(context: Context) {
  private val prefs = context.getSharedPreferences("config", Context.MODE_PRIVATE)

  private val flow =
    MutableStateFlow(
      prefs.getString("json", null)?.let { runCatching { AppJson.decodeFromString<Config>(it) }.getOrNull() }
        ?: Config(deviceId = UUID.randomUUID().toString())
    )

  val state: StateFlow<Config> = flow
  val value get() = flow.value

  @Synchronized
  fun update(fn: (Config) -> Config) {
    flow.value = fn(flow.value)
    prefs.edit().putString("json", AppJson.encodeToString(flow.value)).apply()
  }

  fun log(trigger: String, text: String, ok: Boolean) = update {
    it.copy(logs = (listOf(LogEntry(System.currentTimeMillis(), trigger, text, ok)) + it.logs).take(12))
  }
}
