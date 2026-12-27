package com.quittle.a11yally.analyzer

import android.os.Build
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.quittle.a11yally.BuildConfig.TAG
import com.quittle.a11yally.lifecycle.LifecycleAccessibilityService

/**
 * Generic base service class for analyzing the accessibility events.
 */
abstract class AccessibilityAnalyzer : LifecycleAccessibilityService() {
    /**
     * Holds the state of if the analyzer is paused due to focus being on a non-whitelisted app
     */
    private var mIsPaused = false

    private val mPausedListeners: MutableSet<AccessibilityItemEventListener> = mutableSetOf()

    private val activeListeners: Collection<AccessibilityItemEventListener>
        get() = listeners.minus(mPausedListeners)

    /**
     * In order to support [LinearNavigationAccessibilityOverlay], accessibility nodes cannot be
     * recycled immediately. Failing to recycle them can lead to a memory leak.
     */
    private val mCachedNodes: MutableCollection<AccessibilityNodeInfo> = mutableListOf()

    fun pauseListener(listener: AccessibilityItemEventListener) {
        if (mPausedListeners.add(listener)) {
            listener.onPause()
        }
    }

    fun resumeListener(listener: AccessibilityItemEventListener) {
        if (mPausedListeners.remove(listener)) {
            if (!mIsPaused) {
                listener.onResume()
            }
        }
    }

    /**
     * Subclasses must provide the listeners registered. This cannot be composed because the way
     * Android services work. They are started by an intent and can only be communicated via IPC.
     * The only alternative would be if the instances were serialized in some way, which is much
     * more complex and dangerous than using an inheritance-based method.
     */
    protected abstract val listeners: Collection<AccessibilityItemEventListener>

    /**
     * Returns the whitelist of apps to analyze. This is used, rather than using
     * {@link #setServiceInfo} to support non-whitelisted app accessibility events. This is a method
     * because it is evaluated on every event to enable dynamic updates, e.g. via preferences.
     * @return The list of app package names to analyze, e.g. {@code com.quittle.a11yally} or null
     *         to analyze all packages.
     */
    protected abstract fun getAppWhitelist(): Iterable<String>?

    protected fun pauseListeners() {
        activeListeners.iterator().forEach(AccessibilityItemEventListener::onPause)
    }

    protected fun resumeListeners() {
        activeListeners.iterator().forEach(AccessibilityItemEventListener::onResume)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        // Recycle and clear nodes when events start
        recycleAndClearNodes()

        val rootNode = getApplicationRootNode()
        val whitelist = getAppWhitelist()
        if (whitelist !== null && !whitelist.contains(rootNode?.packageName)) {
            activeListeners.iterator().forEach(AccessibilityItemEventListener::onNonWhitelistedApp)
            if (!mIsPaused) {
                mIsPaused = true
                pauseListeners()
            }
            // Return early if not whitelisted
            return
        }
        if (mIsPaused) {
            mIsPaused = false
            resumeListeners()
        }

        activeListeners.iterator().forEach(
            AccessibilityItemEventListener::onAccessibilityEventStart
        )

        rootNode?.let {
            iterateAccessibilityNodeInfos(it, this::onNodeEvent)
            mCachedNodes.add(it)
        }
        activeListeners.iterator().forEach(AccessibilityItemEventListener::onAccessibilityEventEnd)
    }

    override fun onInterrupt() {}

    /**
     * The active window may be one of this app's own overlays, which would fail the whitelist
     * check and hide the app underneath. Prefer the active application window's root.
     */
    private fun getApplicationRootNode(): AccessibilityNodeInfo? {
        try {
            val applicationWindows = windows.filter {
                it.type == AccessibilityWindowInfo.TYPE_APPLICATION
            }
            val window = applicationWindows.firstOrNull { it.isActive }
                ?: applicationWindows.firstOrNull()
            window?.root?.let { return it }
            return rootInActiveWindow
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Unable to get rootInActiveWindow", e)
            return null
        }
    }

    private fun recycleAndClearNodes() {
        // AccessibilityNodeInfo.recycle() was deprecated in API 33, where nodes are
        // garbage collected instead; before that it still needs to be called.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            mCachedNodes.iterator().forEach {
                try {
                    @Suppress("DEPRECATION")
                    it.recycle()
                } catch (e: IllegalStateException) {
                    Log.w(TAG, "Unable to recycle node", e)
                }
            }
        }
        mCachedNodes.clear()
    }

    private fun iterateAccessibilityNodeInfos(
        root: AccessibilityNodeInfo,
        onEachCallback: (AccessibilityNodeInfo) -> Unit
    ) {
        onEachCallback(root)
        for (i in 0 until root.childCount) {
            root.getChild(i)?.let {
                iterateAccessibilityNodeInfos(it, onEachCallback)
                mCachedNodes.add(it)
            }
        }
    }

    private fun onNodeEvent(node: AccessibilityNodeInfo) {
        listeners.iterator().forEach { listener: AccessibilityItemEventListener ->
            listener.onAccessibilityNodeInfo(node)
        }
    }
}
