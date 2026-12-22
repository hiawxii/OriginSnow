package com.originsnow.xposed

import android.app.Activity
import android.content.SharedPreferences
import android.util.Log
import android.view.MotionEvent
import com.originsnow.config.ConfigKeys
import com.originsnow.config.SnowConfig
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

class OriginSnowModule : XposedModule() {

    private var remotePrefs: SharedPreferences? = null
    private var prefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var controller: LauncherHookController? = null
    private val hooksInstalled = AtomicBoolean(false)

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        try {
            Log.i(
                ConfigKeys.LOG_TAG,
                "OriginSnow module loaded in process=${param.processName}, " +
                    "framework=$frameworkName $frameworkVersion (api=$apiVersion)"
            )
        } catch (t: Throwable) {
            Log.w(ConfigKeys.LOG_TAG, "Non-fatal error in onModuleLoaded", t)
        }
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (param.packageName != ConfigKeys.TARGET_LAUNCHER_PACKAGE) {
            return
        }
        if (!hooksInstalled.compareAndSet(false, true)) {
            return
        }

        try {
            Log.i(
                ConfigKeys.LOG_TAG,
                "Target launcher ready: ${param.packageName} (firstPackage=${param.isFirstPackage})"
            )

            val initialConfig = initRemotePreferences()
            val hookController = LauncherHookController(
                initialConfig = initialConfig,
                originInvoker = { method, receiver, args ->
                    invokeOriginalSafe(method, receiver, args)
                }
            )
            controller = hookController

            installActivityLifecycleHooks(param.classLoader, hookController)
            installNonInvasiveTouchHook(param.classLoader, hookController)

            Log.i(ConfigKeys.LOG_TAG, "All OriginSnow hooks installed safely for ${param.packageName}")
        } catch (t: Throwable) {
            hooksInstalled.set(false)
            Log.w(ConfigKeys.LOG_TAG, "Failed to initialize OriginSnow hooks", t)
        }
    }

    private fun initRemotePreferences(): SnowConfig {
        return try {
            val prefs = getRemotePreferences(ConfigKeys.PREFS_GROUP)
            remotePrefs = prefs
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { sp, _ ->
                try {
                    val updated = SnowConfig.fromPreferences(sp)
                    controller?.updateConfig(updated)
                } catch (t: Throwable) {
                    Log.w(ConfigKeys.LOG_TAG, "Failed to apply live preference update", t)
                }
            }
            prefsListener = listener
            prefs.registerOnSharedPreferenceChangeListener(listener)
            SnowConfig.fromPreferences(prefs)
        } catch (t: Throwable) {
            Log.w(ConfigKeys.LOG_TAG, "RemotePreferences unavailable; falling back to default SnowConfig", t)
            SnowConfig()
        }
    }

    private fun installActivityLifecycleHooks(
        classLoader: ClassLoader,
        hookController: LauncherHookController
    ) {
        val activityClass = try {
            Class.forName("android.app.Activity", false, classLoader)
        } catch (t: Throwable) {
            Activity::class.java
        }

        hookDeclaredMethod(activityClass, "onResume", emptyArray(), "originsnow.activity.onResume") { chain ->
            val result = chain.proceed()
            val activity = chain.thisObject as? Activity
            if (activity != null && isTargetLauncherActivity(activity)) {
                runSafely("onResume") { hookController.onActivityResumed(activity) }
            }
            result
        }

        hookDeclaredMethod(activityClass, "onPause", emptyArray(), "originsnow.activity.onPause") { chain ->
            val activity = chain.thisObject as? Activity
            if (activity != null && isTargetLauncherActivity(activity)) {
                runSafely("onPause") { hookController.onActivityPaused(activity) }
            }
            chain.proceed()
        }

        hookDeclaredMethod(
            activityClass,
            "onWindowFocusChanged",
            arrayOf(Boolean::class.javaPrimitiveType!!),
            "originsnow.activity.onWindowFocusChanged"
        ) { chain ->
            val result = chain.proceed()
            val activity = chain.thisObject as? Activity
            val hasFocus = (chain.args.firstOrNull() as? Boolean) ?: false
            if (activity != null && isTargetLauncherActivity(activity)) {
                runSafely("onWindowFocusChanged") {
                    hookController.onActivityWindowFocusChanged(activity, hasFocus)
                }
            }
            result
        }

        hookDeclaredMethod(activityClass, "onDestroy", emptyArray(), "originsnow.activity.onDestroy") { chain ->
            val activity = chain.thisObject as? Activity
            if (activity != null && isTargetLauncherActivity(activity)) {
                runSafely("onDestroy") { hookController.onActivityDestroyed(activity) }
            }
            chain.proceed()
        }
    }

    private fun installNonInvasiveTouchHook(
        classLoader: ClassLoader,
        hookController: LauncherHookController
    ) {
        val activityClass = try {
            Class.forName("android.app.Activity", false, classLoader)
        } catch (t: Throwable) {
            Activity::class.java
        }

        hookDeclaredMethod(
            activityClass,
            "dispatchTouchEvent",
            arrayOf(MotionEvent::class.java),
            "originsnow.activity.dispatchTouchEvent"
        ) { chain ->
            val activity = chain.thisObject as? Activity
            val event = chain.args.firstOrNull() as? MotionEvent
            if (activity != null && event != null && isTargetLauncherActivity(activity)) {
                runSafely("dispatchTouchEvent") {
                    hookController.onActivityTouchObserved(activity, event)
                }
            }
            // Never alter or consume launcher MotionEvents
            chain.proceed()
        }
    }

    private fun hookDeclaredMethod(
        clazz: Class<*>,
        methodName: String,
        paramTypes: Array<Class<*>>,
        hookId: String,
        interceptor: XposedInterface.Hooker
    ) {
        try {
            val method = clazz.getDeclaredMethod(methodName, *paramTypes)
            val builder = hook(method)
            if (apiVersion >= 102) {
                applyApi102HookId(builder, hookId)
            }
            builder.intercept(interceptor)
            Log.i(ConfigKeys.LOG_TAG, "Hooked ${clazz.name}#$methodName")
        } catch (t: Throwable) {
            Log.w(ConfigKeys.LOG_TAG, "Failed to hook ${clazz.name}#$methodName", t)
        }
    }

    /**
     * Guards API 102 HookBuilder.setId calls behind apiVersion >= 102 so the module
     * remains fully compatible with minApiVersion=101 frameworks.
     */
    private fun applyApi102HookId(builder: XposedInterface.HookBuilder, hookId: String) {
        try {
            val setIdMethod = builder.javaClass.methods.firstOrNull { m ->
                m.name == "setId" && m.parameterCount == 1
            }
            if (setIdMethod != null) {
                val paramType = setIdMethod.parameterTypes[0]
                when {
                    paramType == String::class.java -> setIdMethod.invoke(builder, hookId)
                    paramType == Int::class.javaPrimitiveType || paramType == Int::class.javaObjectType ->
                        setIdMethod.invoke(builder, hookId.hashCode())
                }
            }
        } catch (t: Throwable) {
            Log.w(ConfigKeys.LOG_TAG, "Optional API 102 HookBuilder.setId skipped for $hookId", t)
        }
    }

    /**
     * Safely bypasses hooks when calling an original method via libxposed Invoker.Type.ORIGIN.
     */
    private fun invokeOriginalSafe(method: Method, receiver: Any?, args: Array<Any?>): Any? {
        return try {
            val invoker = getInvoker(method)
            invoker.setType(XposedInterface.Invoker.Type.ORIGIN)
            invoker.invoke(receiver, *args)
        } catch (t: Throwable) {
            Log.w(ConfigKeys.LOG_TAG, "Origin invoker fallback failed for ${method.name}", t)
            null
        }
    }

    private fun isTargetLauncherActivity(activity: Activity): Boolean {
        return try {
            activity.packageName == ConfigKeys.TARGET_LAUNCHER_PACKAGE
        } catch (_: Throwable) {
            false
        }
    }

    private inline fun runSafely(stage: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            Log.w(ConfigKeys.LOG_TAG, "Guarded failure in $stage", t)
        }
    }
}
