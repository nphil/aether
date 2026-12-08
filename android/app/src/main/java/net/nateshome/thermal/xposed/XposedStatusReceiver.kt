package net.nateshome.thermal.xposed

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class XposedStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Reserved for external module heartbeat queries when running under LSPosed.
    }
}
