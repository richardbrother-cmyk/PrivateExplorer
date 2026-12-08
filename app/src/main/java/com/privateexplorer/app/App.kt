package com.privateexplorer.app

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.privateexplorer.app.vault.VaultManager

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        VaultManager.init(this)
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = VaultManager.onForeground()
            override fun onStop(owner: LifecycleOwner) = VaultManager.onBackground()
        })
    }
}
