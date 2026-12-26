package com.modu.lansync.core

import android.annotation.SuppressLint
import java.io.IOException
import java.io.OutputStream
import java.net.Proxy
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * 电脑端用自签名证书，身份靠指纹认定：配对时记下指纹，之后只接受这一张证书，
 * 所以不校验证书链和主机名（局域网 IP 会变，本来也没法校验）。
 */
@SuppressLint("CustomX509TrustManager")
private class PinnedTrust(private val expected: String?) : X509TrustManager {
  @Volatile var seen: String = ""

  @SuppressLint("TrustAllX509TrustManager")
  override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = throw CertificateException()

  override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String?) {
    val fp = MessageDigest.getInstance("SHA-256").digest(chain[0].encoded).hex()
    if (!expected.isNullOrEmpty() && !expected.equals(fp, ignoreCase = true)) throw CertificateException("证书指纹不符")
    seen = fp
  }

  override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

data class PairOutcome(val token: String, val serverId: String, val device: String, val fingerprint: String)

class PairFailed(val code: String, message: String, val attemptsLeft: Int?) : Exception(message)

class ApiClient(
  private val host: String,
  private val port: Int,
  private val token: String = "",
  fingerprint: String? = null,
  private val deviceId: String = "",
  sockets: SocketFactory? = null,
) : MirrorSource {
  private val trust = PinnedTrust(fingerprint)

  private val http: OkHttpClient = run {
    val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }
    OkHttpClient.Builder()
      .apply { if (sockets != null) socketFactory(sockets) }
      .proxy(Proxy.NO_PROXY) // 平板上开着代理软件时，局域网请求也要直连
      .sslSocketFactory(tls.socketFactory, trust)
      .hostnameVerifier { _, _ -> true }
      .connectTimeout(4, TimeUnit.SECONDS)
      .readTimeout(15, TimeUnit.SECONDS)
      .build()
  }

  private val probe = http.newBuilder().callTimeout(1, TimeUnit.SECONDS).build()

  private fun url(path: String, block: HttpUrl.Builder.() -> Unit = {}) =
    HttpUrl.Builder().scheme("https").host(host).port(port).addPathSegments(path).apply(block).build()

  private fun request(url: HttpUrl) =
    Request.Builder().url(url).header("Authorization", "Bearer $token").header("X-Device-Id", deviceId)

  /** 1 秒内没有应答就返回 null。 */
  suspend fun ping(): Ping? =
    try {
      probe.newCall(Request.Builder().url(url("api/ping")).build()).run { r ->
        if (r.isSuccessful) AppJson.decodeFromString<Ping>(r.body.string()).takeIf { it.app == APP_ID } else null
      }
    } catch (_: IOException) {
      null
    } catch (_: IllegalArgumentException) { // 端口上是别的程序
      null
    }

  suspend fun pair(pin: String, deviceName: String): PairOutcome {
    val body = AppJson.encodeToString(PairRequest(pin, deviceName, deviceId)).toRequestBody("application/json".toMediaType())
    return http.newCall(Request.Builder().url(url("api/pair")).post(body).build()).run { r ->
      if (!r.isSuccessful) {
        val e = r.apiError()
        throw PairFailed(e.error, e.message.ifEmpty { "配对失败（${r.code}）" }, e.attemptsLeft)
      }
      val p = AppJson.decodeFromString<PairResponse>(r.body.string())
      PairOutcome(p.token, p.id, p.device, trust.seen)
    }
  }

  override suspend fun manifest(): Manifest =
    try {
      http.newCall(request(url("api/manifest")).build()).run { r ->
        if (!r.isSuccessful) throw r.toFailure()
        AppJson.decodeFromString<Manifest>(r.body.string())
      }
    } catch (e: IOException) {
      throw SyncException.Offline(e)
    }

  override suspend fun download(path: String, out: OutputStream, onBytes: (Int) -> Unit) {
    // addQueryParameter 按 UTF-8 编码，中文、空格、#、&、%、+ 都能原样还原
    val req = request(url("api/file") { addQueryParameter("path", path) }).header("Accept-Encoding", "identity").build()
    http.newCall(req).run { r ->
      if (!r.isSuccessful) throw r.toFailure()
      val buf = ByteArray(64 * 1024)
      r.body.byteStream().use { input ->
        while (true) {
          val n = input.read(buf)
          if (n < 0) break
          out.write(buf, 0, n)
          onBytes(n)
        }
      }
    }
  }

  private fun Response.apiError(): ApiError =
    runCatching { AppJson.decodeFromString<ApiError>(body.string()) }.getOrDefault(ApiError())

  private fun Response.toFailure(): Exception {
    val e = apiError()
    return when (code) {
      401 -> SyncException.Unauthorized()
      404, 409 -> FileChangedException(e.message)
      else -> SyncException.ServerNotReady(e.message.ifEmpty { "电脑端返回错误 $code" })
    }
  }

  /** 在 IO 线程执行；协程取消时立即掐断连接。 */
  private suspend fun <T> Call.run(block: (Response) -> T): T =
    withContext(Dispatchers.IO) {
      suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        try {
          val v = execute().use(block)
          cont.resume(v)
        } catch (e: Throwable) {
          cont.resumeWithException(e)
        }
      }
    }
}
