package com.bodex.browser

import android.app.Application
import android.content.Context
import com.cefrium.Cefrium
import org.chromium.base.CommandLine

class BodexApplication : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)

        // Set Cefrium options before its first browser/engine initialization.
        Cefrium.setComponentUpdatesEnabled(false)
        Cefrium.setNetworkTimeQueriesEnabled(false)

        // Chromium reads QUIC policy from its process command line. Cefrium 0.19.0
        // exposes the engine switch point through Chromium's bundled CommandLine;
        // do this before any Cefrium browser is created.
        if (!CommandLine.isInitialized()) {
            CommandLine.init(null)
        }
        CommandLine.getInstance().appendSwitch("disable-quic")
    }
}
