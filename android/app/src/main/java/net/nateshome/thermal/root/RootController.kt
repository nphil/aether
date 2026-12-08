package net.nateshome.thermal.root

import android.content.Context
import android.net.LocalServerSocket
import android.os.ParcelFileDescriptor
import android.os.Process
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import net.nateshome.thermal.xposed.XposedBridgeStatus
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

data class RootCapabilities(
    val rootGranted: Boolean = false,
    val suVersion: String = "Unavailable",
    val selinuxMode: String = "Unknown",
    val helperBinaryPresent: Boolean = false,
    val xposedActive: Boolean = false,
    val xposedLabel: String = "Not active",
    val qnnHtpPresent: Boolean = false,
    val rootSoftTorchPresent: Boolean = false
)

data class SocTelemetry(
    val socMaxTempC: Float = Float.NaN,
    val batteryTempC: Float = Float.NaN,
    val batteryPowerW: Float = Float.NaN,
    val activeRefreshHz: Int = 60
)

object RootController {

    private var helperSocketSeq = 0L

    fun hasRootSync(): Boolean = runCatching { Shell.getShell().isRoot }.getOrDefault(false)

    suspend fun probeCapabilities(context: Context): RootCapabilities = withContext(Dispatchers.IO) {
        val shell = runCatching { Shell.getShell() }.getOrNull()
        val isRoot = shell?.isRoot == true
        val suVer = if (isRoot) {
            Shell.cmd("su -v").exec().out.firstOrNull()?.trim().orEmpty().ifEmpty { "libsu Root" }
        } else {
            "Not granted"
        }
        val selinux = runCatching {
            Shell.cmd("getenforce").exec().out.firstOrNull()?.trim().orEmpty().ifEmpty { "Unknown" }
        }.getOrDefault("Unknown")

        val nativeDir = context.applicationInfo.nativeLibraryDir
        val helperPresent = File(nativeDir, "libthermal_usbfd.so").exists()
        val qnnPresent = File(nativeDir, "libQnnHtp.so").exists() ||
            File("/vendor/lib64/libQnnHtp.so").exists()
        val torchSysfs = File("/sys/class/leds/led:torch_0/brightness").exists() ||
            (isRoot && Shell.cmd("test -e /sys/class/leds/led:torch_0/brightness && echo 1").exec().out.firstOrNull() == "1")

        RootCapabilities(
            rootGranted = isRoot,
            suVersion = suVer,
            selinuxMode = selinux,
            helperBinaryPresent = helperPresent,
            xposedActive = XposedBridgeStatus.isModuleActive(),
            xposedLabel = XposedBridgeStatus.activeFrameworkLabel(),
            qnnHtpPresent = qnnPresent,
            rootSoftTorchPresent = torchSysfs
        )
    }

    /**
     * Zero-tap root attach for Revasri R-T256 (`04b4:000a`): launches `libthermal_usbfd.so` via `su`
     * which opens the matching `/dev/bus/usb/BBB/DDD` node and passes the open FD over an abstract
     * Unix domain socket (`SCM_RIGHTS`) back into our unprivileged app process.
     */
    suspend fun openRt256ViaRootHelper(context: Context): ParcelFileDescriptor? = withContext(Dispatchers.IO) {
        if (!hasRootSync()) return@withContext null
        val helper = File(context.applicationInfo.nativeLibraryDir, "libthermal_usbfd.so")
        if (!helper.exists()) return@withContext null

        val seq = synchronized(this@RootController) { ++helperSocketSeq }
        val sockName = "thermal_usbfd_${Process.myPid()}_$seq"

        var server: LocalServerSocket? = null
        try {
            server = LocalServerSocket(sockName)
            coroutineScope {
                val cmdJob = async(Dispatchers.IO) {
                    Shell.cmd("chmod 755 ${helper.absolutePath} 2>/dev/null; ${helper.absolutePath} $sockName").exec()
                }
                val client = runCatching {
                    withContext(Dispatchers.IO) {
                        val acceptFuture = java.util.concurrent.Executors.newSingleThreadExecutor()
                        try {
                            val fut = acceptFuture.submit<android.net.LocalSocket> { server.accept() }
                            fut.get(1800, TimeUnit.MILLISECONDS)
                        } finally {
                            acceptFuture.shutdownNow()
                        }
                    }
                }.getOrNull()

                if (client == null) {
                    cmdJob.cancel()
                    return@coroutineScope null
                }
                client.use { s ->
                    val buf = ByteArray(16)
                    s.inputStream.read(buf)
                    val fds = s.ancillaryFileDescriptors
                    val rawFd = fds?.firstOrNull() ?: return@coroutineScope null
                    return@coroutineScope ParcelFileDescriptor.dup(rawFd)
                }
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { server?.close() }
        }
    }

    /**
     * Software USB port power/authorization bounce for hung R-T256 transfers.
     */
    suspend fun hardResetRt256UsbPort(): Result<String> = withContext(Dispatchers.IO) {
        if (!hasRootSync()) {
            return@withContext Result.failure(IllegalStateException("Root access is required for USB port hard-reset"))
        }
        val script = """
            found=0
            for d in /sys/bus/usb/devices/*; do
              if [ -f "${'$'}d/idVendor" ] && [ -f "${'$'}d/idProduct" ]; then
                v=${'$'}(cat "${'$'}d/idVendor" 2>/dev/null)
                p=${'$'}(cat "${'$'}d/idProduct" 2>/dev/null)
                if [ "${'$'}v" = "04b4" ] && [ "${'$'}p" = "000a" ]; then
                  echo 0 > "${'$'}d/authorized"
                  sleep 0.35
                  echo 1 > "${'$'}d/authorized"
                  echo "Reset ${'$'}d"
                  found=1
                fi
              fi
            done
            [ "${'$'}found" = "1" ] || echo "R-T256 not found on USB bus"
        """.trimIndent()
        val res = Shell.cmd(script).exec()
        val msg = res.out.joinToString("\n").ifBlank { "Done" }
        if (res.isSuccess && msg.startsWith("Reset")) Result.success(msg)
        else Result.failure(IllegalStateException(msg))
    }

    suspend fun applyHyperOsRefreshLock(enabled: Boolean) = withContext(Dispatchers.IO) {
        if (!hasRootSync()) return@withContext
        if (enabled) {
            Shell.cmd(
                "settings put system min_refresh_rate 120.0",
                "settings put system peak_refresh_rate 144.0"
            ).exec()
        } else {
            Shell.cmd(
                "settings delete system min_refresh_rate"
            ).exec()
        }
    }

    /**
     * Fine-grained PM8550 4-channel rear torch dimmer (0..400) for close-up PCB/panel illumination
     * without harsh specular blowout on MSX fusion. Returns true if sysfs write succeeded.
     */
    suspend fun setRootSoftTorch(level01: Float): Boolean = withContext(Dispatchers.IO) {
        if (!hasRootSync()) return@withContext false
        val probe = Shell.cmd("test -e /sys/class/leds/led:torch_0/brightness && echo ok").exec()
        if (probe.out.firstOrNull() != "ok") return@withContext false

        val clamped = level01.coerceIn(0f, 1f)
        if (clamped <= 0.005f) {
            val r = Shell.cmd(
                "echo 0 > /sys/class/leds/led:torch_0/brightness",
                "echo 0 > /sys/class/leds/led:torch_1/brightness",
                "echo 0 > /sys/class/leds/led:switch_2/brightness"
            ).exec()
            return@withContext r.isSuccess
        }
        val raw = (clamped * 400f).roundToInt().coerceIn(1, 400)
        val r = Shell.cmd(
            "echo 0 > /sys/class/leds/led:switch_2/brightness",
            "echo $raw > /sys/class/leds/led:torch_0/brightness",
            "echo $raw > /sys/class/leds/led:torch_1/brightness",
            "echo 1 > /sys/class/leds/led:switch_2/brightness"
        ).exec()
        r.isSuccess
    }

    suspend fun readSocTelemetry(displayHz: Int): SocTelemetry = withContext(Dispatchers.IO) {
        val isRoot = hasRootSync()
        val cmd = """
            maxT=0
            for z in /sys/class/thermal/thermal_zone*/temp; do
              t=${'$'}(cat "${'$'}z" 2>/dev/null)
              if [ -n "${'$'}t" ] && [ "${'$'}t" -gt "${'$'}maxT" ] 2>/dev/null && [ "${'$'}t" -lt 130000 ] 2>/dev/null; then
                maxT="${'$'}t"
              fi
            done
            bt=${'$'}(cat /sys/class/power_supply/battery/temp 2>/dev/null)
            bv=${'$'}(cat /sys/class/power_supply/battery/voltage_now 2>/dev/null)
            bi=${'$'}(cat /sys/class/power_supply/battery/current_now 2>/dev/null)
            echo "${'$'}maxT|${'$'}bt|${'$'}bv|${'$'}bi"
        """.trimIndent()
        val res = Shell.cmd(cmd).exec()
        val parts = res.out.firstOrNull()?.split("|") ?: return@withContext SocTelemetry(activeRefreshHz = displayHz)
        val maxMilliC = parts.getOrNull(0)?.trim()?.toFloatOrNull() ?: 0f
        val batTenthsC = parts.getOrNull(1)?.trim()?.toFloatOrNull() ?: Float.NaN
        val uV = parts.getOrNull(2)?.trim()?.toFloatOrNull() ?: Float.NaN
        val uA = parts.getOrNull(3)?.trim()?.toFloatOrNull() ?: Float.NaN
        val watts = if (!uV.isNaN() && !uA.isNaN()) abs((uV * 1e-6f) * (uA * 1e-6f)) else Float.NaN

        SocTelemetry(
            socMaxTempC = if (maxMilliC > 1000f) maxMilliC / 1000f else Float.NaN,
            batteryTempC = if (!batTenthsC.isNaN()) batTenthsC / 10f else Float.NaN,
            batteryPowerW = watts,
            activeRefreshHz = displayHz
        )
    }
}
