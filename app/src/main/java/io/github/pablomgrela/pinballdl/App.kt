package io.github.pablomgrela.pinballdl

import android.app.Application
import io.github.pablomgrela.pinballdl.dl.DownloadService
import io.github.pablomgrela.pinballdl.dl.Jobs
import io.github.pablomgrela.pinballdl.net.Credentials
import io.github.pablomgrela.pinballdl.net.Http

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Http.init(this)
        Credentials.init(this)
        Jobs.init(this)
        DownloadService.createChannels(this)
    }
}
