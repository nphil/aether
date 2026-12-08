package net.nateshome.thermal.xposed

import android.app.Activity
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import java.lang.reflect.Method

/**
 * Self-check marker hooked by [ThermalXposedEntry] when running inside the app's own process.
 */
object XposedBridgeStatus {
    @JvmStatic
    fun isModuleActive(): Boolean = false

    @JvmStatic
    fun activeFrameworkLabel(): String = "Not active"
}

/**
 * Optional LSPosed / libxposed API 102 module entry.
 *
 * Scoped cleanly to:
 *  - Own package: flips [XposedBridgeStatus.isModuleActive] and [activeFrameworkLabel].
 *  - `com.android.systemui`: auto-confirms USB host permission prompts for the Revasri R-T256
 *    (VID=0x04B4, PID=0x000A) when launched by this app.
 *  - `com.miui.powerkeeper`: exempts this app from HyperOS 60 Hz frame-rate caps.
 *
 * All hooks use [ExceptionMode.PROTECTIVE] and guard reflection with `runCatching` so ROM updates
 * never impact SystemUI or framework stability.
 */
class ThermalXposedEntry : XposedModule() {

    companion object {
        private const val TARGET_VID = 0x04B4
        private const val TARGET_PID = 0x000A
        private const val APP_PREFIX = "net.nateshome.thermal"
    }

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        log(android.util.Log.INFO, "ThermalXposedEntry", "Loaded in process=${param.processName}")
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (!param.isFirstPackage) return
        when {
            param.packageName.startsWith(APP_PREFIX) -> hookSelfStatus(param.classLoader)
            param.packageName == "com.android.systemui" -> hookSystemUiUsbDialog(param.classLoader)
            param.packageName == "com.miui.powerkeeper" -> hookPowerKeeperRefresh(param.classLoader)
        }
    }

    private fun hookSelfStatus(cl: ClassLoader) {
        runCatching {
            val statusCls = cl.loadClass("net.nateshome.thermal.xposed.XposedBridgeStatus")
            statusCls.declaredMethods.firstOrNull { it.name == "isModuleActive" }?.let { m ->
                hook(m).setExceptionMode(ExceptionMode.PROTECTIVE).intercept { true }
            }
            statusCls.declaredMethods.firstOrNull { it.name == "activeFrameworkLabel" }?.let { m ->
                hook(m).setExceptionMode(ExceptionMode.PROTECTIVE).intercept { "LSPosed API 102 ($frameworkName)" }
            }
        }
    }

    private fun hookSystemUiUsbDialog(cl: ClassLoader) {
        runCatching {
            val actCls = cl.loadClass("com.android.systemui.usb.UsbPermissionActivity")
            val onCreate: Method = actCls.declaredMethods.firstOrNull { it.name == "onCreate" } ?: return@runCatching
            hook(onCreate).setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                val result = chain.proceed()
                val activity = chain.thisObject as? Activity ?: return@intercept result
                runCatching {
                    val intent = activity.intent ?: return@runCatching
                    val dev: UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                    }
                    if (dev != null && dev.vendorId == TARGET_VID && dev.productId == TARGET_PID) {
                        val pkg = intent.getStringExtra("package")
                            ?: intent.getStringExtra(Intent.EXTRA_PACKAGE_NAME)
                            ?: findStringField(activity, "mPackageName")
                        if (pkg == null || pkg.startsWith(APP_PREFIX)) {
                            // Invoke internal mPermissionGranted / confirm path safely if present
                            setBooleanField(activity, "mPermissionGranted", true)
                            val confirm = actCls.declaredMethods.firstOrNull {
                                it.name == "onClick" && it.parameterCount == 2
                            }
                            if (confirm != null) {
                                confirm.isAccessible = true
                                confirm.invoke(activity, null, Activity.RESULT_OK)
                            } else {
                                activity.setResult(Activity.RESULT_OK)
                                activity.finish()
                            }
                        }
                    }
                }
                result
            }
        }
    }

    private fun hookPowerKeeperRefresh(cl: ClassLoader) {
        runCatching {
            val candidates = listOf(
                "com.miui.powerkeeper.statemachine.DisplayFrameSetting",
                "com.miui.powerkeeper.statemachine.PowerStateMachine",
                "com.miui.powerkeeper.fps.FpsController"
            )
            for (name in candidates) {
                val cls = runCatching { cl.loadClass(name) }.getOrNull() ?: continue
                cls.declaredMethods
                    .filter { m ->
                        val n = m.name.lowercase()
                        (n.contains("framerate") || n.contains("refreshrate") || n.contains("fps")) &&
                            m.parameterTypes.any { it == String::class.java }
                    }
                    .forEach { method ->
                        hook(method).setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                            val pkgArg = chain.args.firstOrNull { it is String } as? String
                            if (pkgArg != null && pkgArg.startsWith(APP_PREFIX)) {
                                when (method.returnType) {
                                    java.lang.Boolean.TYPE -> return@intercept false
                                    java.lang.Integer.TYPE -> return@intercept 144
                                    java.lang.Float.TYPE -> return@intercept 144f
                                }
                            }
                            chain.proceed()
                        }
                    }
            }
        }
    }

    private fun findStringField(target: Any, name: String): String? {
        var c: Class<*>? = target.javaClass
        while (c != null) {
            runCatching {
                val f = c.getDeclaredField(name)
                f.isAccessible = true
                return f.get(target) as? String
            }
            c = c.superclass
        }
        return null
    }

    private fun setBooleanField(target: Any, name: String, value: Boolean) {
        var c: Class<*>? = target.javaClass
        while (c != null) {
            val done = runCatching {
                val f = c.getDeclaredField(name)
                f.isAccessible = true
                f.setBoolean(target, value)
                true
            }.getOrDefault(false)
            if (done) return
            c = c.superclass
        }
    }
}
