package com.modu.lansync.core

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketAddress
import java.net.SocketTimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

data class FoundServer(val host: String, val port: Int, val id: String, val device: String, val fingerprint: String)

/** 主动广播询问并收单播应答，同时在固定端口上听电脑的定时广播。 */
object Discovery {
  const val PORT = 27126
  private val PROBE = "obsidian-lan-sync?".toByteArray()

  /** 持续搜索 [millis] 毫秒，[onFound] 返回 true 时提前结束。[attach] 用来把套接字绑到 Wi-Fi 上。 */
  suspend fun search(millis: Long, attach: (DatagramSocket) -> Unit = {}, onFound: (FoundServer) -> Boolean): Unit =
    withContext(Dispatchers.IO) {
      val asker = open(null, attach) ?: return@withContext
      val listener = open(PORT, attach)
      try {
        val end = System.nanoTime() + millis * 1_000_000
        var nextProbe = 0L
        while (currentCoroutineContext().isActive && System.nanoTime() < end) {
          if (System.nanoTime() >= nextProbe) {
            probe(asker)
            nextProbe = System.nanoTime() + 700_000_000
          }
          for (s in listOfNotNull(asker, listener)) {
            val f = receive(s) ?: continue
            if (onFound(f)) return@withContext
          }
        }
      } finally {
        asker.close()
        listener?.close()
      }
    }

  private fun open(port: Int?, attach: (DatagramSocket) -> Unit): DatagramSocket? =
    try {
      DatagramSocket(null as SocketAddress?).apply {
        reuseAddress = true
        broadcast = true
        soTimeout = 120
        runCatching { attach(this) }
        bind(InetSocketAddress(port ?: 0))
      }
    } catch (_: IOException) {
      null
    }

  private fun probe(s: DatagramSocket) {
    val targets = mutableSetOf<InetAddress>(InetAddress.getByAddress(byteArrayOf(-1, -1, -1, -1)))
    runCatching {
      for (n in NetworkInterface.getNetworkInterfaces()) {
        if (n.isUp && !n.isLoopback) n.interfaceAddresses.mapNotNullTo(targets) { it.broadcast }
      }
    }
    for (t in targets) runCatching { s.send(DatagramPacket(PROBE, PROBE.size, t, PORT)) }
  }

  private fun receive(s: DatagramSocket): FoundServer? {
    val p = DatagramPacket(ByteArray(1500), 1500)
    try {
      s.receive(p)
    } catch (_: SocketTimeoutException) {
      return null
    } catch (_: IOException) {
      return null
    }
    return parse(String(p.data, 0, p.length, Charsets.UTF_8), p.address.hostAddress ?: return null)
  }

  fun parse(text: String, host: String): FoundServer? {
    val b = runCatching { AppJson.decodeFromString<Beacon>(text) }.getOrNull() ?: return null
    if (b.app != APP_ID || b.port !in 1..65535) return null
    return FoundServer(host, b.port, b.id, b.device, b.fp)
  }
}
