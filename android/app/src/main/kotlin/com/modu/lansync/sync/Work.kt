package com.modu.lansync.sync

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.modu.lansync.App
import com.modu.lansync.MainActivity
import com.modu.lansync.R
import java.util.concurrent.TimeUnit

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    val trigger = Trigger.entries.firstOrNull { it.name == inputData.getString(TRIGGER) } ?: Trigger.PERIODIC
    // 手动同步挂前台服务，锁屏后也能把首次的大批下载跑完；后台触发时系统不允许，也不需要
    if (trigger == Trigger.MANUAL) runCatching { setForeground(getForegroundInfo()) }
    (applicationContext as App).runner.run(trigger, inputData.getBoolean(MASS_DELETE, false))
    return Result.success() // 失败也不重试，等下一次触发
  }

  override suspend fun getForegroundInfo(): ForegroundInfo {
    val nm = applicationContext.getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(NotificationChannel(CHANNEL, "同步进行中", NotificationManager.IMPORTANCE_LOW))
    val open = PendingIntent.getActivity(applicationContext, 0, Intent(applicationContext, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    val n =
      NotificationCompat.Builder(applicationContext, CHANNEL)
        .setSmallIcon(R.drawable.ic_flower).setContentTitle("正在同步笔记").setContentIntent(open)
        .setOngoing(true).setProgress(0, 0, true).build()
    return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(1, n)
  }

  companion object {
    const val TRIGGER = "trigger"
    const val MASS_DELETE = "mass"
    private const val CHANNEL = "sync"
  }
}

object Scheduler {
  private const val PERIODIC = "periodic"
  private const val NOW = "now"
  private const val WIFI = "wifi"
  private val wifiOnly = Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build()

  private fun input(t: Trigger, mass: Boolean = false) =
    Data.Builder().putString(SyncWorker.TRIGGER, t.name).putBoolean(SyncWorker.MASS_DELETE, mass).build()

  fun now(c: Context, trigger: Trigger, allowMassDelete: Boolean = false) {
    val req = OneTimeWorkRequestBuilder<SyncWorker>().setInputData(input(trigger, allowMassDelete)).build()
    WorkManager.getInstance(c).enqueueUniqueWork(NOW, if (trigger == Trigger.MANUAL) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, req)
  }

  /** 按设置重建定时任务和 Wi-Fi 监听；间隔为 0 时全部关闭。 */
  fun apply(c: Context, intervalMin: Int) {
    val wm = WorkManager.getInstance(c)
    val cm = c.getSystemService(ConnectivityManager::class.java)
    if (intervalMin <= 0) {
      wm.cancelUniqueWork(PERIODIC)
      runCatching { cm.unregisterNetworkCallback(wifiIntent(c)) }
      return
    }
    val req =
      PeriodicWorkRequestBuilder<SyncWorker>(intervalMin.toLong(), TimeUnit.MINUTES)
        .setConstraints(wifiOnly).setInputData(input(Trigger.PERIODIC)).build()
    wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, req)
    // 用 PendingIntent 登记，App 进程不在时系统也会通知；相同的登记会自动替换
    val wifi = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
    runCatching { cm.registerNetworkCallback(wifi, wifiIntent(c)) }
  }

  fun onWifi(c: Context) {
    val req =
      OneTimeWorkRequestBuilder<SyncWorker>().setInputData(input(Trigger.WIFI))
        .setConstraints(wifiOnly).setInitialDelay(3, TimeUnit.SECONDS).build() // 等拿到 IP
    WorkManager.getInstance(c).enqueueUniqueWork(WIFI, ExistingWorkPolicy.KEEP, req)
  }

  private fun wifiIntent(c: Context): PendingIntent {
    // 系统要往里面填网络信息，所以必须可变；目标是本应用未导出的接收器
    val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
    return PendingIntent.getBroadcast(c, 1, Intent(c, WifiReceiver::class.java), flags)
  }
}

class WifiReceiver : BroadcastReceiver() {
  override fun onReceive(c: Context, i: Intent) = Scheduler.onWifi(c)
}

/** 重启或升级后系统会清掉网络登记，这里补上。 */
class BootReceiver : BroadcastReceiver() {
  override fun onReceive(c: Context, i: Intent) {
    val cfg = (c.applicationContext as App).config.value
    if (cfg.paired && cfg.folder.isNotEmpty()) Scheduler.apply(c, cfg.intervalMin)
  }
}
