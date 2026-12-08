package net.nateshome.thermal

import android.app.Application
import com.topjohnwu.superuser.Shell

class ThermalApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Shell.enableVerboseLogging = BuildConfig.DEBUG
        Shell.setDefaultBuilder(
            Shell.Builder.create()
                .setTimeout(5)
        )
    }
}
