package cn.helilab.remeet.app

import android.app.Application

/**
 * 应用入口：进程启动时初始化 [AppGraph]（创建进程级 AppController 与平台服务）。
 */
class ReMeetApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        AppGraph.init(this)
    }
}
