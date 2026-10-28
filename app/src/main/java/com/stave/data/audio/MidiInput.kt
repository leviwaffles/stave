package com.stave.data.audio

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiManager
import android.media.midi.MidiOutputPort
import android.media.midi.MidiReceiver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** A key pressed (velocity > 0) or released on a MIDI keyboard. [nanos] is System.nanoTime() when it arrived. */
data class MidiKey(val key: Int, val velocity: Int, val down: Boolean, val nanos: Long)

/** A Bluetooth MIDI device found by a scan. */
data class BleMidiDevice(val address: String, val name: String)

/**
 * MIDI keyboards: USB ones connect by themselves when plugged in; Bluetooth ones are found with
 * [scanBluetooth] and connected with [connectBluetooth]. While anything is listening ([attach]),
 * every connected keyboard's notes arrive on [keys].
 */
@Singleton
class MidiInput @Inject constructor(@ApplicationContext private val context: Context) {
    private val manager: MidiManager? =
        if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_MIDI)) context.getSystemService(MidiManager::class.java) else null
    private val main = Handler(Looper.getMainLooper())
    private val open = HashMap<Int, Pair<MidiDevice, List<MidiOutputPort>>>()
    private var users = 0

    /** MIDI works on this phone at all. */
    val available: Boolean get() = manager != null

    private val _connected = MutableStateFlow<List<String>>(emptyList())
    /** Names of the keyboards connected now. */
    val connected: StateFlow<List<String>> = _connected.asStateFlow()

    private val _keys = MutableSharedFlow<MidiKey>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val keys: SharedFlow<MidiKey> = _keys.asSharedFlow()

    private val callback = object : MidiManager.DeviceCallback() {
        override fun onDeviceAdded(device: MidiDeviceInfo) { if (users > 0) openDevice(device) }
        override fun onDeviceRemoved(device: MidiDeviceInfo) { closeDevice(device.id) }
    }

    /** Starts listening to every keyboard (now and as they come). Pair with [detach]. */
    @Suppress("DEPRECATION")
    fun attach() {
        val m = manager ?: return
        if (users++ > 0) return
        m.registerDeviceCallback(callback, main)
        devices(m).forEach { openDevice(it) }
    }

    fun detach() {
        val m = manager ?: return
        if (--users > 0) return
        users = 0
        m.unregisterDeviceCallback(callback)
        open.keys.toList().forEach { closeDevice(it) }
    }

    @Suppress("DEPRECATION")
    private fun devices(m: MidiManager): List<MidiDeviceInfo> =
        if (Build.VERSION.SDK_INT >= 33) m.getDevicesForTransport(MidiManager.TRANSPORT_MIDI_BYTE_STREAM).toList() else m.devices.toList()

    private fun openDevice(info: MidiDeviceInfo) {
        val m = manager ?: return
        // A keyboard sends on its output ports; Stave's own (virtual) ports aren't keyboards.
        if (info.outputPortCount == 0 || open.containsKey(info.id)) return
        m.openDevice(info, { device -> device?.let { attachPorts(info, it) } }, main)
    }

    private fun attachPorts(info: MidiDeviceInfo, device: MidiDevice) {
        val ports = (0 until info.outputPortCount).mapNotNull { i -> device.openOutputPort(i)?.also { it.connect(Parser()) } }
        open[info.id] = device to ports
        refreshNames()
    }

    private fun closeDevice(id: Int) {
        open.remove(id)?.let { (device, ports) -> ports.forEach { runCatching { it.close() } }; runCatching { device.close() } }
        refreshNames()
    }

    private fun refreshNames() {
        _connected.value = open.values.map { (d, _) ->
            d.info.properties.getString(MidiDeviceInfo.PROPERTY_NAME) ?: d.info.properties.getString(MidiDeviceInfo.PROPERTY_PRODUCT) ?: "MIDI keyboard"
        }
    }

    /** Reads note on and off from the byte stream (running status included). */
    private inner class Parser : MidiReceiver() {
        private var status = 0
        private val data = IntArray(2)
        private var count = 0

        override fun onSend(msg: ByteArray, offset: Int, length: Int, timestamp: Long) {
            for (i in offset until offset + length) {
                val b = msg[i].toInt() and 0xFF
                when {
                    b >= 0xF8 -> Unit // real-time messages (clock, active sensing) can come anywhere
                    b >= 0x80 -> { status = if (b < 0xF0) b else 0; count = 0 }
                    status != 0 -> {
                        data[count++] = b
                        val needed = if (status and 0xF0 == 0xC0 || status and 0xF0 == 0xD0) 1 else 2
                        if (count == needed) {
                            count = 0
                            val type = status and 0xF0
                            val now = System.nanoTime()
                            if (type == 0x90 && data[1] > 0) _keys.tryEmit(MidiKey(data[0], data[1], true, now))
                            else if (type == 0x80 || type == 0x90) _keys.tryEmit(MidiKey(data[0], 0, false, now))
                        }
                    }
                }
            }
        }
    }

    /** For tests: as if a keyboard sent [k]. */
    @androidx.annotation.VisibleForTesting
    fun inject(k: MidiKey) { _keys.tryEmit(k) }

    // ------------------------------------------------------------------ Bluetooth

    /** Bluetooth MIDI needs Android 12's Bluetooth permissions; older phones connect USB keyboards only. */
    val bluetoothSupported: Boolean get() = manager != null && Build.VERSION.SDK_INT >= 31 &&
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)

    private var scanner: ScanCallback? = null

    /** Looks for Bluetooth MIDI devices for ten seconds; [found] gets each one. Needs BLUETOOTH_SCAN. */
    @SuppressLint("MissingPermission")
    fun scanBluetooth(found: (BleMidiDevice) -> Unit, done: () -> Unit) {
        if (!bluetoothSupported) { done(); return }
        val le = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner ?: run { done(); return }
        stopScan()
        val seen = HashSet<String>()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val d = result.device
                if (seen.add(d.address)) found(BleMidiDevice(d.address, runCatching { d.name }.getOrNull() ?: result.scanRecord?.deviceName ?: "Bluetooth MIDI"))
            }
            override fun onScanFailed(errorCode: Int) { done() }
        }
        scanner = cb
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid.fromString(BLE_MIDI_SERVICE)).build()
        runCatching { le.startScan(listOf(filter), ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb) }
            .onFailure { done(); return }
        main.postDelayed({ stopScan(); done() }, 10_000)
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        val cb = scanner ?: return
        scanner = null
        runCatching { context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(cb) }
    }

    /** Connects to a Bluetooth MIDI device; it then plays like a USB keyboard. Needs BLUETOOTH_CONNECT. */
    @SuppressLint("MissingPermission")
    fun connectBluetooth(address: String, result: (Boolean) -> Unit) {
        val m = manager ?: return result(false)
        val device: BluetoothDevice = runCatching { context.getSystemService(BluetoothManager::class.java)!!.adapter.getRemoteDevice(address) }.getOrNull() ?: return result(false)
        stopScan()
        m.openBluetoothDevice(device, { d ->
            if (d == null) { result(false); return@openBluetoothDevice }
            attachPorts(d.info, d)
            result(true)
        }, main)
    }

    private companion object {
        /** The Bluetooth LE MIDI service, from the BLE-MIDI specification. */
        const val BLE_MIDI_SERVICE = "03B80E5A-EDE8-4B33-A751-6CE34EC4C700"
    }
}
