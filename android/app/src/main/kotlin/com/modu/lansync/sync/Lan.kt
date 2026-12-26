package com.modu.lansync.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import com.modu.lansync.core.ApiClient
import com.modu.lansync.core.Discovery
import com.modu.lansync.core.FoundServer
import com.modu.lansync.data.ConfigStore

/** 找电脑、连电脑。请求一律走 Wi-Fi 网卡，平板开着 VPN 或代理也不受影响。 */
class Lan(context: Context, private val config: ConfigStore) {
  private val cm = context.getSystemService(ConnectivityManager::class.java)
  private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)

  @Suppress("DEPRECATION") // 要列出全部网络，新接口只有回调形式
  private fun lanNetwork(): Network? =
    cm.allNetworks.firstOrNull { n ->
      cm.getNetworkCapabilities(n)?.let {
        !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
          (it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
      } == true
    }

  fun client(host: String, port: Int, token: String = "", fingerprint: String? = null): ApiClient {
    val net = if (host == "localhost" || host.startsWith("127.")) null else lanNetwork()
    return ApiClient(host, port, token, fingerprint, config.value.deviceId, net?.socketFactory)
  }

  suspend fun search(millis: Long, onFound: (FoundServer) -> Boolean) {
    // 不少机型默认丢弃广播包，要先拿这把锁
    val lock = runCatching { wifi.createMulticastLock("modu").apply { setReferenceCounted(false); acquire() } }.getOrNull()
    try {
      val net = lanNetwork()
      Discovery.search(millis, { s -> net?.bindSocket(s) }, onFound)
    } finally {
      runCatching { lock?.release() }
    }
  }

  /** 先试上次的地址（1 秒），不通再广播找 1 秒。找不到返回 null，不抛错。 */
  suspend fun locate(): ApiClient? {
    val c = config.value
    if (!c.paired) return null
    client(c.host, c.port, c.token, c.fingerprint).let { if (it.ping()?.id == c.serverId) return it }
    var hit: FoundServer? = null
    search(1000) { f -> (f.id == c.serverId).also { if (it) hit = f } }
    val f = hit ?: return null
    // 广播谁都能伪造；证书指纹必须和配对时一致，否则 ping 会失败
    val api = client(f.host, f.port, c.token, c.fingerprint)
    if (api.ping()?.id != c.serverId) return null
    config.update { it.copy(host = f.host, port = f.port, serverName = f.device) }
    return api
  }
}
