package com.tuxundown.android

import android.app.Application
import com.tuxundown.android.core.ConnectionPoolPolicy

/**
 * v9.7.0: the app's Application class exists for exactly one
 * reason — sizing HttpURLConnection's idle keep-alive pool
 * before this process issues any HTTP request (see
 * ConnectionPoolPolicy for why the platform default of 5 idle
 * connections per host churns against a 128-connection
 * downloader, and why the property must be set before first
 * use). Application.onCreate runs before every Activity,
 * Service and Receiver in the process, so no entry point —
 * launcher, tile, boot receiver, scheduled wake — can make a
 * request ahead of it. Nothing else is initialised here on
 * purpose: process start stays as light as it was.
 */
class TuxunDownApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ConnectionPoolPolicy.apply()
    }
}
