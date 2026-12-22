package com.bulusky.tv.mobile

import android.app.Application
import com.bulusky.tv.core.StartupOptimizer

class BuluskyApp : Application() {
    override fun onCreate() {
        StartupOptimizer.markAppStart()
        super.onCreate()
        // 禁止在此执行网络请求、数据库扫描、文件遍历或第三方 SDK 同步初始化
    }
}
