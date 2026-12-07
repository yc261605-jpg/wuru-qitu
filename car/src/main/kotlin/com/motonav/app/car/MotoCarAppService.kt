package com.motonav.app.car

import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Template
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner

/**
 * Android Auto NAVIGATION 類別車機服務入口。
 */
class MotoCarAppService : CarAppService() {

    override fun createHostValidator(): HostValidator {
        val isDebuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        return if (isDebuggable) {
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
                .build()
        }
    }

    override fun onCreateSession(): Session = MotoCarSession()
}

class MotoCarSession : Session() {

    override fun onCreateScreen(intent: Intent): Screen {
        val deps = carContext.applicationContext as? CarAppDependencyProvider
            ?: error("Application 必須實作 CarAppDependencyProvider")
        if (deps.requiresPhoneSetup) {
            return object : Screen(carContext) {
                override fun onGetTemplate(): Template =
                    MessageTemplate.Builder("請先在手機上的誤入騎圖設定 Google API 金鑰。").build()
            }
        }

        // 註冊 NavigationManagerCallback：遵守 onStopNavigation（靜音＋停導航，CarMapScreen 自動回 IDLE）與 NF-7 AUTO_DRIVE
        val navManager = carContext.getCarService(NavigationManager::class.java)
        navManager.setNavigationManagerCallback(
            object : NavigationManagerCallback {
                override fun onStopNavigation() {
                    deps.speechArbiter.setSuppressed(true)
                    deps.stopTrip()
                }

                override fun onAutoDriveEnabled() {
                    deps.navigationEngine.setSimulation(true)
                }
            },
        )

        // M14 / m4 / M2.1-T1：車機 Session 結束時僅停止「車機發起」的行程；手機發起的導航／巡航維持運作
        lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onDestroy(owner: LifecycleOwner) {
                    deps.stopCarInitiatedTrip()
                }
            },
        )

        return CarMapScreen(carContext, deps)
    }
}
