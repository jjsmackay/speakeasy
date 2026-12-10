package io.github.jjsmackay.speakeasy

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.robolectric.Shadows.shadowOf

/**
 * Registers `ComponentActivity` with Robolectric's package manager so `createComposeRule()` can
 * host content. Chain it outside the compose rule. It stands in for `ui-test-manifest`, which would
 * put an exported, empty activity into the debug APK people sideload.
 */
class RegisterComposeHost : TestWatcher() {
    override fun starting(description: Description) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val info = ActivityInfo().apply {
            name = ComponentActivity::class.java.name
            packageName = app.packageName
        }
        shadowOf(app.packageManager).addOrUpdateActivity(info)
    }
}
