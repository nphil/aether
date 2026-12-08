package net.nateshome.thermal.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import net.nateshome.thermal.nativebridge.NativeThermalBridge
import net.nateshome.thermal.root.RootController

enum class UsbConnectionMode {
    DISCONNECTED_DEMO,
    AWAITING_PERMISSION,
    HARDWARE_STANDARD_USB,
    HARDWARE_ROOT_DIRECT
}

data class UsbConnectionStatus(
    val mode: UsbConnectionMode = UsbConnectionMode.DISCONNECTED_DEMO,
    val deviceName: String = "",
    val detail: String = "Demo 25 Hz thermal scene"
)

class UsbThermalCoordinator(
    private val context: Context,
    private val scope: CoroutineScope
) {
    companion object {
        private const val TAG = "UsbCoordinator"
        const val TARGET_VID = 0x04B4
        const val TARGET_PID = 0x000A
        private const val ACTION_USB_PERMISSION = "net.nateshome.thermal.USB_PERMISSION"
    }

    private val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
    private var activeConnection: UsbDeviceConnection? = null
    private var registered = false

    private val _status = MutableStateFlow(UsbConnectionStatus())
    val status: StateFlow<UsbConnectionStatus> = _status.asStateFlow()

    private var preferRootZeroTap = true
    private var preferRtPriority = true

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val dev: UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            }
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    if (dev == null || isRt256(dev)) {
                        refreshConnection(preferRootZeroTap, preferRtPriority)
                    }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    if (dev == null || isRt256(dev)) {
                        disconnectHardwareAndStartDemo("R-T256 disconnected — Demo 25 Hz active")
                    }
                }
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    if (granted && dev != null && isRt256(dev)) {
                        openStandardUsb(dev)
                    } else {
                        disconnectHardwareAndStartDemo("USB permission declined — Demo 25 Hz active")
                    }
                }
            }
        }
    }

    fun isRt256(dev: UsbDevice): Boolean = dev.vendorId == TARGET_VID && dev.productId == TARGET_PID

    fun startMonitoring(rootZeroTap: Boolean, rtPriority: Boolean) {
        preferRootZeroTap = rootZeroTap
        preferRtPriority = rtPriority
        if (!registered) {
            val filter = IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
                addAction(ACTION_USB_PERMISSION)
            }
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            registered = true
        }
        refreshConnection(rootZeroTap, rtPriority)
    }

    fun updateOptions(rootZeroTap: Boolean, rtPriority: Boolean) {
        preferRootZeroTap = rootZeroTap
        preferRtPriority = rtPriority
    }

    fun refreshConnection(rootZeroTap: Boolean, rtPriority: Boolean) {
        preferRootZeroTap = rootZeroTap
        preferRtPriority = rtPriority

        if (!NativeThermalBridge.isLoaded) return

        val um = usbManager
        val rtDevice = um?.deviceList?.values?.firstOrNull(::isRt256)
        if (rtDevice != null) {
            if (um.hasPermission(rtDevice)) {
                if (_status.value.mode != UsbConnectionMode.HARDWARE_STANDARD_USB &&
                    _status.value.mode != UsbConnectionMode.HARDWARE_ROOT_DIRECT
                ) {
                    openStandardUsb(rtDevice)
                }
                return
            }

            if (rootZeroTap) {
                scope.launch(Dispatchers.IO) {
                    val pfd = RootController.openRt256ViaRootHelper(context)
                    if (pfd != null) {
                        activeConnection?.close()
                        activeConnection = null
                        val detachedFd = pfd.detachFd()
                        val ok = NativeThermalBridge.nativeStartUsbFd(
                            fd = detachedFd,
                            claimOwnership = true,
                            preferRtPriority = preferRtPriority
                        )
                        if (ok) {
                            _status.value = UsbConnectionStatus(
                                mode = UsbConnectionMode.HARDWARE_ROOT_DIRECT,
                                deviceName = rtDevice.productName ?: "Revasri R-T256",
                                detail = "Direct root usbfs"
                            )
                            return@launch
                        }
                    }
                    requestStandardPermission(rtDevice)
                }
                return
            }

            requestStandardPermission(rtDevice)
            return
        }

        // Fallback check: even if Android UsbManager hides enumeration momentarily, root helper can still find 04b4:000a
        if (rootZeroTap && RootController.hasRootSync()) {
            scope.launch(Dispatchers.IO) {
                val pfd = RootController.openRt256ViaRootHelper(context)
                if (pfd != null) {
                    val ok = NativeThermalBridge.nativeStartUsbFd(
                        fd = pfd.detachFd(),
                        claimOwnership = true,
                        preferRtPriority = preferRtPriority
                    )
                    if (ok) {
                        _status.value = UsbConnectionStatus(
                            mode = UsbConnectionMode.HARDWARE_ROOT_DIRECT,
                            deviceName = "Revasri R-T256",
                            detail = "Direct root usbfs"
                        )
                        return@launch
                    }
                }
                startDemoIfNeeded("Demo 25 Hz thermal scene")
            }
        } else {
            startDemoIfNeeded("Demo 25 Hz thermal scene")
        }
    }

    private fun requestStandardPermission(device: UsbDevice) {
        val um = usbManager ?: return
        _status.value = UsbConnectionStatus(
            mode = UsbConnectionMode.AWAITING_PERMISSION,
            deviceName = device.productName ?: "Revasri R-T256",
            detail = "Approve USB permission"
        )
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        val pi = PendingIntent.getBroadcast(context, 1001, Intent(ACTION_USB_PERMISSION).setPackage(context.packageName), flags)
        um.requestPermission(device, pi)
    }

    private fun openStandardUsb(device: UsbDevice) {
        val um = usbManager ?: return
        val conn = um.openDevice(device)
        if (conn == null) {
            Log.w(TAG, "openDevice returned null")
            disconnectHardwareAndStartDemo("Unable to open USB device — Demo 25 Hz active")
            return
        }
        activeConnection?.close()
        activeConnection = conn

        val ok = NativeThermalBridge.nativeStartUsbFd(
            fd = conn.fileDescriptor,
            claimOwnership = false,
            preferRtPriority = preferRtPriority
        )
        if (ok) {
            _status.value = UsbConnectionStatus(
                mode = UsbConnectionMode.HARDWARE_STANDARD_USB,
                deviceName = device.productName ?: "Revasri R-T256",
                detail = "USB Host 25 Hz"
            )
        } else {
            conn.close()
            activeConnection = null
            disconnectHardwareAndStartDemo("USB interface claim failed — Demo 25 Hz active")
        }
    }

    fun startDemoIfNeeded(detail: String = "Demo 25 Hz thermal scene") {
        if (!NativeThermalBridge.isLoaded) return
        if (_status.value.mode == UsbConnectionMode.DISCONNECTED_DEMO && activeConnection == null) {
            NativeThermalBridge.nativeStartDemoMode()
            return
        }
        NativeThermalBridge.nativeStartDemoMode()
        _status.value = UsbConnectionStatus(
            mode = UsbConnectionMode.DISCONNECTED_DEMO,
            deviceName = "Live Demo",
            detail = detail
        )
    }

    fun disconnectHardwareAndStartDemo(reason: String) {
        if (NativeThermalBridge.isLoaded) {
            NativeThermalBridge.nativeStopStream()
        }
        activeConnection?.close()
        activeConnection = null
        startDemoIfNeeded(reason)
    }

    fun stopAll() {
        if (registered) {
            runCatching { context.unregisterReceiver(receiver) }
            registered = false
        }
        if (NativeThermalBridge.isLoaded) {
            NativeThermalBridge.nativeStopStream()
        }
        activeConnection?.close()
        activeConnection = null
    }
}
