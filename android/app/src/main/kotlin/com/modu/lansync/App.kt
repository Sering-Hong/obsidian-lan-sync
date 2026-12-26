package com.modu.lansync

import android.app.Application
import com.modu.lansync.data.ConfigStore
import com.modu.lansync.sync.Lan
import com.modu.lansync.sync.SyncRunner

class App : Application() {
  lateinit var config: ConfigStore private set
  lateinit var lan: Lan private set
  lateinit var runner: SyncRunner private set

  override fun onCreate() {
    super.onCreate()
    config = ConfigStore(this)
    lan = Lan(this, config)
    runner = SyncRunner(this, config, lan)
  }
}
