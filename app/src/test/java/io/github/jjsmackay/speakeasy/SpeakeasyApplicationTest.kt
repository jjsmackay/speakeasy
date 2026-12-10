package io.github.jjsmackay.speakeasy

import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.jjsmackay.speakeasy.sync.SyncWorkNames
import java.io.File
import java.util.Properties
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Element

/** The app's own start path: the Application in the manifest arms both triggers. */
@RunWith(RobolectricTestRunner::class)
@Config(application = SpeakeasyApplicationTest.WithTestWorkManager::class)
class SpeakeasyApplicationTest {
    /** The real Application, with WorkManager's test driver set up before its onCreate runs. */
    class WithTestWorkManager : SpeakeasyApplication() {
        override fun onCreate() {
            WorkManagerTestInitHelper.initializeTestWorkManager(
                this,
                Configuration.Builder()
                    .setExecutor(SynchronousExecutor())
                    .setTaskExecutor(SynchronousExecutor())
                    .build(),
            )
            super.onCreate()
        }
    }

    private val app = ApplicationProvider.getApplicationContext<SpeakeasyApplication>()

    @Test
    fun startArmsBothTriggers() = runBlocking {
        app.arming.join()

        val workManager = WorkManager.getInstance(app)
        for (name in listOf(SyncWorkNames.ON_AUDIO, SyncWorkNames.PERIODIC)) {
            val info = workManager.getWorkInfosForUniqueWork(name).get().single()
            assertEquals(name, WorkInfo.State.ENQUEUED, info.state)
            assertEquals(name, true, SyncWorkNames.TRIGGER in info.tags)
        }
    }

    /**
     * Read from the merged manifest the build packages, because Robolectric reports the
     * [Config.application] in its place.
     */
    @Test
    fun manifestRegistersTheApplication() {
        val config = Properties()
        checkNotNull(javaClass.classLoader!!.getResourceAsStream("com/android/tools/test_config.properties"))
            .use { config.load(it) }
        val manifest = File(checkNotNull(config.getProperty("android_merged_manifest")))
        val application = DocumentBuilderFactory.newInstance()
            .apply { isNamespaceAware = true }
            .newDocumentBuilder()
            .parse(manifest)
            .getElementsByTagName("application")
            .item(0) as Element
        assertEquals(
            SpeakeasyApplication::class.java.name,
            application.getAttributeNS("http://schemas.android.com/apk/res/android", "name"),
        )
    }
}
