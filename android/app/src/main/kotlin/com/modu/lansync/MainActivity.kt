package com.modu.lansync

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.modu.lansync.data.Folders
import com.modu.lansync.data.RecentNote
import com.modu.lansync.ui.FolderScreen
import com.modu.lansync.ui.HomeAction
import com.modu.lansync.ui.HomeScreen
import com.modu.lansync.ui.MainViewModel
import com.modu.lansync.ui.ModuTheme
import com.modu.lansync.ui.PairAction
import com.modu.lansync.ui.PairScreen
import com.modu.lansync.ui.PermissionScreen
import java.io.File

class MainActivity : ComponentActivity() {
  private val vm: MainViewModel by viewModels()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge(SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT), SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT))
    if (savedInstanceState == null) intent?.data?.let(vm::onDeepLink)
    setContent { ModuTheme { Root() } }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    intent.data?.let(vm::onDeepLink)
  }

  @Composable
  private fun Root() {
    LifecycleStartEffect(Unit) {
      vm.onForeground()
      onStopOrDispose { vm.onBackground() }
    }
    val config by vm.config.collectAsStateWithLifecycle()
    val permitted by vm.permitted.collectAsStateWithLifecycle()
    val draft by vm.folderDraft.collectAsStateWithLifecycle()
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val askStorage = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.onForeground() }
    val browse = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
      if (uri != null) Folders.pathOf(uri)?.let { vm.folderDraft.value = it } ?: toast("这个位置不能用，请选平板存储里的文件夹")
    }
    when {
      !config.paired -> {
        val s by vm.pair.collectAsStateWithLifecycle()
        BackHandler(s.target != null) { vm.onPair(PairAction.Back) }
        PairScreen(s, vm::onPair)
      }
      !permitted -> PermissionScreen {
        if (Build.VERSION.SDK_INT >= 30) openFirst(
          Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, packageUri()),
          Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
        ) else askStorage.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
      }
      config.folder.isEmpty() || draft != null -> {
        val path = draft ?: Folders.default
        val check = remember(path) { vm.checkFolder(path) }
        val canCancel = config.folder.isNotEmpty()
        BackHandler(canCancel) { vm.folderDraft.value = null }
        FolderScreen(path, check, canCancel, { vm.folderDraft.value = it }, { launchSafely { browse.launch(null) } }, {
          if (Build.VERSION.SDK_INT >= 33) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
          vm.confirmFolder(path)
        }, { vm.folderDraft.value = null })
      }
      else -> {
        val s by vm.home.collectAsStateWithLifecycle()
        HomeScreen(s) { act ->
          when (act) {
            HomeAction.Sync -> vm.sync()
            HomeAction.Stop -> vm.stop()
            HomeAction.ConfirmDeletes -> vm.confirmDeletes()
            is HomeAction.Interval -> vm.setInterval(act.minutes)
            HomeAction.Battery -> askBattery()
            HomeAction.AppDetails -> openFirst(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri()))
            HomeAction.ChangeFolder -> vm.folderDraft.value = s.config.folder
            HomeAction.Repair -> vm.repair()
            is HomeAction.OpenNote -> openInObsidian(s.config.folder, act.note)
          }
        }
      }
    }
  }

  private fun packageUri() = Uri.fromParts("package", packageName, null)

  @SuppressLint("BatteryLife") // 自用侧载应用，定时同步依赖它
  private fun askBattery() =
    openFirst(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri()), Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))

  /** Obsidian 用“库名 + 相对路径”定位笔记，库名就是镜像文件夹的名字。 */
  private fun openInObsidian(folder: String, n: RecentNote) {
    val uri = Uri.Builder().scheme("obsidian").authority("open").appendQueryParameter("vault", File(folder).name).appendQueryParameter("file", n.path).build()
    try { startActivity(Intent(Intent.ACTION_VIEW, uri)) } catch (_: ActivityNotFoundException) { toast("平板上还没有安装 Obsidian") }
  }

  private fun openFirst(vararg intents: Intent) {
    for (i in intents) try { startActivity(i); return } catch (_: ActivityNotFoundException) {} catch (_: SecurityException) {}
    toast("系统没有这个设置页，请到系统设置里手动找")
  }

  private fun launchSafely(f: () -> Unit) = try { f() } catch (_: ActivityNotFoundException) { toast("系统没有文件夹选择器，请直接填写路径") }

  private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()
}
