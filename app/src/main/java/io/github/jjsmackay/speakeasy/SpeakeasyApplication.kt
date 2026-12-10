package io.github.jjsmackay.speakeasy

import android.app.Application
import io.github.jjsmackay.speakeasy.sync.SyncScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Arms the background sync triggers whenever the process starts. WorkManager keeps them across a
 * reboot; this covers the first start, an update, and a trigger lost to a crash. Open so a test can
 * set up WorkManager before [onCreate] runs.
 */
open class SpeakeasyApplication : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The arming started in [onCreate], for tests to wait on. */
    internal lateinit var arming: Job
        private set

    override fun onCreate() {
        super.onCreate()
        arming = scope.launch { SyncScheduler.from(this@SpeakeasyApplication).armAtStart() }
    }
}
