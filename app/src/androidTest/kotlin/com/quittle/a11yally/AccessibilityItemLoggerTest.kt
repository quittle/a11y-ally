package com.quittle.a11yally

import android.annotation.SuppressLint
import android.app.UiAutomation
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onIdle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.core.type.TypeReference
import com.fasterxml.jackson.databind.ObjectReader
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.quittle.a11yally.RecordingService.Companion.START_RECORDING_INTENT_ACTION
import com.quittle.a11yally.RecordingService.Companion.STOP_RECORDING_INTENT_ACTION
import com.quittle.a11yally.analyzer.A11yAllyAccessibilityAnalyzer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.runner.RunWith
import java.io.File
import java.lang.Thread.sleep
import com.quittle.a11yally.test.R as TestR

data class AccessibilityOutput(
    val boundsInScreen: String,
    val nodeClassPath: List<String>,
    val packageName: String,
    val text: String?,
    val issues: List<String>,
    @JsonIgnore
    val timestamp: Int
)

@RunWith(AndroidJUnit4::class)
@SuppressLint("ApplySharedPref")
class AccessibilityItemLoggerTest {
    private lateinit var targetContext: Context
    private lateinit var testContext: Context
    private lateinit var recordingFile: File

    private val outputReader: ObjectReader =
        jacksonObjectMapper().readerFor(object : TypeReference<Set<AccessibilityOutput>>() {})

    @get:Rule
    val mPermissionsRule = PermissionsRule()

    @Before
    fun setUp() {
        targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        testContext = InstrumentationRegistry.getInstrumentation().context
        recordingFile = File(targetContext.filesDir, "recordings/recording.json")
        recordingFile.delete()
        clearSharedPreferences()
    }

    @After
    fun tearDown() {
        recordingFile.delete()
        clearSharedPreferences()
    }

    @Test
    fun testRecordingEmpty() {
        assertFalse(recordingFile.exists())

        startRecording()
        stopRecording()

        waitForJsonArrayFile(recordingFile)

        assertEquals("[]", recordingFile.readText())
    }

    @Test
    @SuppressLint("RestrictedApi", "InlinedApi") // Setting preferences of another context is considered forbidden
    fun testRecordingUnfriendlyActivity() {
        assertFalse(recordingFile.exists())

        // Enable the necessary preferences
        PreferenceManager(targetContext).sharedPreferences.edit(commit = true) {
            clear()
        }
        PreferenceManager(targetContext).sharedPreferences.edit(commit = true) {
            putBoolean(targetContext.getString(R.string.pref_service_enabled), true)
            putBoolean(targetContext.getString(R.string.pref_highlight_issues), true)
            putBoolean(targetContext.getString(R.string.pref_highlight_missing_labels), true)
            putBoolean(
                targetContext.getString(R.string.pref_highlight_small_touch_targets), true
            )
            putBoolean(targetContext.getString(R.string.pref_enable_all_apps), false)
            putStringSet(
                targetContext.getString(R.string.pref_enabled_apps),
                setOf(targetContext.packageName)
            )
            putString(targetContext.getString(R.string.pref_small_touch_target_size), "30")
        }

        onIdle()

        val scenario = ActivityScenario.launch(AccessibilityTestActivity::class.java)

        // Wait for the content to be on screen at its final position rather than assuming
        // fixed sleeps are long enough on a slow emulator. Recording only starts after
        // this, so the transient offset position while the status bar hides is not
        // captured. UiAutomation must not suppress accessibility services, or the
        // service under test would stop receiving events.
        val uiAutomation = InstrumentationRegistry.getInstrumentation()
            .getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        fun contentNode() = uiAutomation.rootInActiveWindow
            ?.findAccessibilityNodeInfosByText("text")
            ?.firstOrNull()
        val deadlineMs = System.currentTimeMillis() + 30000
        var contentSettled = false
        while (!contentSettled && System.currentTimeMillis() < deadlineMs) {
            val bounds = Rect()
            contentNode()?.getBoundsInScreen(bounds)
            contentSettled = bounds.top == 0 && bounds.height() == 50
            if (!contentSettled) {
                sleep(250)
            }
        }
        assertTrue(
            contentSettled,
            "rootPackage=" + uiAutomation.rootInActiveWindow?.packageName
        )

        startRecording()

        // Any accessibility event in the activity triggers a full scan. Click repeatedly
        // so at least one event lands after the asynchronous start-recording intent is
        // handled; duplicate scans record identical outputs.
        repeat(8) {
            contentNode()?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            sleep(500)
        }
        onIdle()

        stopRecording()

        waitForJsonArrayFile(recordingFile)

        scenario.close()

        val contents: Set<AccessibilityOutput> = outputReader.readValue(recordingFile)

        val expectedReport: Set<AccessibilityOutput> = outputReader.readValue(
            testContext.resources
                .openRawResource(TestR.raw.unfriendly_activity_report)
        )

        assertEquals(expectedReport, contents)
    }

    private fun startRecording() {
        // The accessibility service can be unbound (e.g. UiAutomation suppression) after
        // PermissionsRule enables it; recording silently does nothing without an instance.
        val deadlineMs = System.currentTimeMillis() + 30000
        while (A11yAllyAccessibilityAnalyzer.getInstance() == null &&
            System.currentTimeMillis() < deadlineMs
        ) {
            enableAccessibilityService()
            sleep(250)
        }
        assertTrue(A11yAllyAccessibilityAnalyzer.getInstance() != null)

        testContext.startService(
            Intent(
                START_RECORDING_INTENT_ACTION, null, targetContext, RecordingService::class.java
            )
        )
        onIdle()
    }

    private fun stopRecording() {
        testContext.startService(
            Intent(
                STOP_RECORDING_INTENT_ACTION, null, targetContext, RecordingService::class.java
            )
        )
        onIdle()
    }
}
