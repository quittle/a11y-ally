package com.quittle.a11yally.activity.welcome

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.transition.Scene
import android.transition.TransitionInflater
import android.transition.TransitionManager
import android.view.View
import android.widget.Button
import androidx.activity.addCallback
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.quittle.a11yally.R
import com.quittle.a11yally.activity.FixedContentActivity
import com.quittle.a11yally.activity.LearnMoreActivity
import com.quittle.a11yally.activity.PermissionsActivity
import com.quittle.a11yally.analytics.AnalyticsSelectItem
import com.quittle.a11yally.analytics.ContentType
import com.quittle.a11yally.analytics.firebaseAnalytics
import com.quittle.a11yally.analytics.logSelectItems
import com.quittle.a11yally.base.RefreshableWeakReference
import com.quittle.a11yally.base.flaggedHasCode
import com.quittle.a11yally.base.getInstalledApplicationsCompat
import com.quittle.a11yally.base.getParcelableArrayCompat
import com.quittle.a11yally.base.ifElse
import com.quittle.a11yally.base.orElse
import com.quittle.a11yally.base.time
import com.quittle.a11yally.preferences.withPreferenceProvider
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Suppress("LargeClass")
class Welcome2Activity : FixedContentActivity() {
    companion object {
        const val INTENT_LAUNCH_IN_LIST_VIEW = "LAUNCH_IN_LIST_VIEW"
        private const val BUNDLE_IS_IN_LIST_VIEW = "IS_IN_LIST_VIEW"
        private val TAG = Welcome2Activity::class.simpleName
    }

    override val layoutId = R.layout.welcome2_activity

    private var mIsInListView = false
    private var mApps: List<CheckableAppInfo>? = null

    private val mFallbackAppIconDrawable = RefreshableWeakReference {
        ContextCompat.getDrawable(applicationContext, android.R.drawable.sym_def_app_icon)!!
    }

    private suspend fun getApps(): List<CheckableAppInfo> {
        return withContext(Dispatchers.Default) {
            time(TAG, "Time to initialize app list: %dms") {
                // Only show apps with code
                // Also sort
                // 1. "debuggable" apps first (e.g. debug builds installed by developers)
                // 2. System apps last (most won't be testing a non-debuggable system app)
                // 3. Then sort by friendly app name
                // 4. Finally fallback to sort by package name.
                packageManager.getInstalledApplicationsCompat().filter { app ->
                    app.flaggedHasCode()
                }.map {
                    AppInfo(
                        packageManager.getApplicationLabel(it).toString(),
                        it.packageName,
                        it.flags,
                        RefreshableWeakReference {
                            packageManager.getApplicationIcon(it.packageName)
                        }
                    )
                }.sortedWith(
                    compareBy(
                        { it.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0 },
                        { it.flags and ApplicationInfo.FLAG_SYSTEM != 0 },
                        { it.label },
                        { it.packageName }
                    )
                ).map {
                    CheckableAppInfo(it, false)
                }.toList()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(BUNDLE_IS_IN_LIST_VIEW, mIsInListView)
        time(TAG, { "Serializing in ${it}ms" }) {
            outState.putParcelableArray(
                "mApps",
                (
                    mApps?.map {
                        ParcelableCheckableAppInfo(
                            it.appInfo.let {
                                ParcelableAppInfo(it.label, it.packageName, it.flags)
                            },
                            it.isChecked
                        )
                    }
                    )?.toTypedArray()
            )
        }
    }

    private fun onCreateInitialState(savedInstanceState: Bundle?) {
        val appsGenerator = getAppListAsync(savedInstanceState)

        findViewById<View>(R.id.get_started).setOnClickListener {
            mIsInListView = true
            val sceneList = Scene.getSceneForLayout(
                findViewById(R.id.wrapper), R.layout.welcome2_activity_list_scene, this
            )
            val transition = TransitionInflater.from(this)
                .inflateTransition(R.transition.welcome_transition)
            TransitionManager.go(sceneList, transition)

            onDisplayAppList(appsGenerator, sceneList)
        }

        findViewById<View>(R.id.learn_more)?.setOnClickListener {
            startActivity(Intent(this, LearnMoreActivity::class.java))
        }
    }

    private fun onCreateListState(savedInstanceState: Bundle?) {
        val appsGenerator = getAppListAsync(savedInstanceState)

        mIsInListView = true
        val sceneList = Scene.getSceneForLayout(
            findViewById(R.id.wrapper), R.layout.welcome2_activity_list_scene, this
        )
        val transition = TransitionInflater.from(this)
            .inflateTransition(R.transition.welcome_transition)
            .setDuration(0)
        TransitionManager.go(sceneList, transition)

        onDisplayAppList(appsGenerator, sceneList)
    }

    private fun onDisplayAppList(
        appsGenerator: Deferred<List<CheckableAppInfo>>,
        sceneList: Scene
    ) {
        onBackPressedDispatcher.addCallback(this@Welcome2Activity) {
            mIsInListView = false
            this@Welcome2Activity.intent.removeExtra(INTENT_LAUNCH_IN_LIST_VIEW)
            this@Welcome2Activity.recreate()
        }

        val nextButton = findViewById<Button>(R.id.next)
        nextButton.isEnabled = false

        sceneList.sceneRoot.findViewById<RecyclerView>(R.id.app_list).apply {
            layoutManager = LinearLayoutManager(this@Welcome2Activity)

            if (!appsGenerator.isCompleted) {
                val loadingString = getString(R.string.welcome2_activity_loading)
                val apps = listOf(
                    CheckableAppInfo(
                        AppInfo(
                            loadingString,
                            loadingString,
                            0,
                            mFallbackAppIconDrawable
                        ),
                        false
                    )
                )

                adapter = AppInfoRecyclerViewAdapter(this@Welcome2Activity, apps)
            }

            lifecycleScope.launch {
                val generatedApps = appsGenerator.await()

                var checkedCount = 0
                adapter = AppInfoRecyclerViewAdapter(this@Welcome2Activity, generatedApps) {
                    _, _, isChecked ->
                    checkedCount += isChecked.ifElse(1, -1)
                    nextButton.isEnabled = checkedCount > 0
                }

                nextButton.isEnabled = false
                nextButton.setOnClickListener {
                    val enabledAppPackages = generatedApps
                        .filter { it.isChecked }
                        .map { it.appInfo.packageName }
                        .toSet()
                    withPreferenceProvider(this@Welcome2Activity) {
                        setAppsToInspect(enabledAppPackages)
                        setInspectAllAppsEnabled(false)
                        setShowTutorial(false)
                    }

                    generatedApps.forEachIndexed { index, checkableAppInfo ->
                        if (!checkableAppInfo.isChecked) {
                            return@forEachIndexed
                        }
                        val app = checkableAppInfo.appInfo

                        firebaseAnalytics.logSelectItems(
                            items = arrayOf(
                                AnalyticsSelectItem(
                                    itemId = app.packageName,
                                    itemName = app.label,
                                    index = index
                                )
                            ),
                            listName = "FirstTimeAppPicker",
                            contentType = ContentType.APP_TO_ANALYZE
                        )
                    }

                    startActivity(Intent(this@Welcome2Activity, PermissionsActivity::class.java))
                    // Prevents the activity from appearing in the backstack
                    finish()
                }
            }
        }
    }

    private fun getAppListAsync(savedInstanceState: Bundle?): Deferred<List<CheckableAppInfo>> {
        val cachedAppList = getCachedAppListFromBundle(savedInstanceState)
        return lifecycleScope.async {
            val ret = cachedAppList.orElse(suspend { getApps() })
            mApps = ret
            ret
        }
    }

    private fun getCachedAppListFromBundle(savedInstanceState: Bundle?): List<CheckableAppInfo>? {
        return time(TAG, "Deserializing in %dms") {
            savedInstanceState
                ?.getParcelableArrayCompat<ParcelableCheckableAppInfo>("mApps")
                ?.map {
                    it.let {
                        CheckableAppInfo(
                            it.appInfo.let {
                                AppInfo(
                                    it.label, it.packageName, it.flags,
                                    RefreshableWeakReference {
                                        packageManager.getApplicationIcon(it.packageName)
                                    }
                                )
                            },
                            it.isChecked
                        )
                    }
                }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val launchInListView = intent.getBooleanExtra(INTENT_LAUNCH_IN_LIST_VIEW, false)

        mIsInListView = launchInListView ||
            savedInstanceState?.getBoolean(BUNDLE_IS_IN_LIST_VIEW, mIsInListView) == true

        if (!mIsInListView) {
            onCreateInitialState(savedInstanceState)
        } else {
            onCreateListState(savedInstanceState)
        }
    }
}
