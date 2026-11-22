package com.example.y29health

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.UUID

fun hex(b: ByteArray): String = b.joinToString(" ") { "%02X".format(it) }

/** BLE link to the HOCO Y29 (Fere Fit "ZK" protocol): write 6e40fc20, notify 6e40fc21. Auto-reconnects. */
@SuppressLint("MissingPermission")
class Y29Ble(
    private val ctx: Context,
    private val log: (String) -> Unit,
    private val onPacket: (ByteArray) -> Unit,
    private val onState: (String, Boolean) -> Unit,
) {
    companion object {
        val SERVICE: UUID = UUID.fromString("6e40fc00-b5a3-f393-e0a9-e50e24dcca9e")
        val WRITE: UUID = UUID.fromString("6e40fc20-b5a3-f393-e0a9-e50e24dcca9e")
        val NOTIFY: UUID = UUID.fromString("6e40fc21-b5a3-f393-e0a9-e50e24dcca9e")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val GAP_MS = 350L
    }

    var onReady: (() -> Unit)? = null
    var onAddress: ((String) -> Unit)? = null
    var onWriteDone: (() -> Unit)? = null
    var savedAddress: String? = null

    private val main = Handler(Looper.getMainLooper())
    private val adapter: BluetoothAdapter? = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private class Cmd(val data: ByteArray, val before: Long, val after: Long)
    private val queue = ArrayDeque<Cmd>()
    private var quietUntil = 0L
    private var lastSendAt = 0L
    private var sending = false
    private var scanning = false
    private var want = false
    private val seen = HashSet<String>()

    @Volatile var ready = false
        private set
    @Volatile var mtu = 23
        private set
    private var notifyChar: BluetoothGattCharacteristic? = null
    private var notifyEnabled = false

    fun start() {
        want = true
        attempt()
    }

    fun stop() {
        want = false
        main.removeCallbacksAndMessages(null)
        stopScan()
        ready = false
        queue.clear()
        sending = false
        try { gatt?.disconnect(); gatt?.close() } catch (_: Exception) {}
        gatt = null
        onState("متوقف", false)
    }

    private fun attempt() {
        if (!want || gatt != null || scanning) return
        val a = adapter
        if (a == null || !a.isEnabled) {
            onState("بلوتوث خاموشه", false)
            main.postDelayed({ attempt() }, 10000)
            return
        }
        val addr = savedAddress
        if (addr != null && BluetoothAdapter.checkBluetoothAddress(addr)) {
            onState("در حال اتصال…", false)
            gatt = a.getRemoteDevice(addr).connectGatt(ctx, true, cb, BluetoothDevice.TRANSPORT_LE)
        } else {
            scan()
        }
    }

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val name = result.scanRecord?.deviceName ?: result.device.name
            if (seen.add(result.device.address)) log("دیده شد: ${name ?: "(بدون نام)"} ${result.device.address} ${result.rssi}dBm")
            if (name != null && (name.contains("HOCO", true) || name.contains("Y29", true))) {
                stopScan()
                log("ساعت پیدا شد: $name ${result.device.address}")
                savedAddress = result.device.address
                gatt = result.device.connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE)
            }
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            log("اسکن ناموفق: $errorCode")
            main.postDelayed({ attempt() }, 15000)
        }
    }

    private fun scan() {
        onState("در حال جستجوی ساعت…", false)
        seen.clear()
        scanning = true
        val st = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        adapter?.bluetoothLeScanner?.startScan(null, st, scanCb)
        main.postDelayed({
            if (scanning) {
                stopScan()
                log("ساعت پیدا نشد؛ ۳۰ ثانیه دیگه دوباره تلاش می‌کنم")
                main.postDelayed({ attempt() }, 30000)
            }
        }, 20000)
    }

    private fun stopScan() {
        if (scanning) {
            scanning = false
            try { adapter?.bluetoothLeScanner?.stopScan(scanCb) } catch (_: Exception) {}
        }
    }

    fun send(vararg bytes: Int) = sendRaw(ByteArray(bytes.size) { bytes[it].toByte() })

    /** before: min idle ms since the previous command; after: quiet ms during which nothing else is sent. */
    fun sendRaw(b: ByteArray, before: Long = 0, after: Long = 0) {
        queue.addLast(Cmd(b, before, after))
        pump()
    }

    /** Immediate write bypassing the queue (used for bulk dial transfer; caller handles flow control). */
    fun writeDirect(data: ByteArray): Boolean {
        if (!ready) return false
        val c = writeChar ?: return false
        return if (Build.VERSION.SDK_INT >= 33) {
            gatt?.writeCharacteristic(c, data, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == 0
        } else {
            @Suppress("DEPRECATION")
            run {
                c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                c.value = data
                gatt?.writeCharacteristic(c) == true
            }
        }
    }

    private fun pump() {
        if (sending || queue.isEmpty() || !ready) return
        val c = queue.first()
        val now = System.currentTimeMillis()
        val wait = maxOf(quietUntil - now, c.before - (now - lastSendAt), 0L)
        if (wait > 0) {
            sending = true
            main.postDelayed({ sending = false; pump() }, wait)
            return
        }
        queue.removeFirst()
        sending = true
        write(c.data)
        lastSendAt = now
        if (c.after > 0) quietUntil = now + c.after
        main.postDelayed({ sending = false; pump() }, GAP_MS)
    }

    private fun write(data: ByteArray, quiet: Boolean = false) {
        val c = writeChar ?: return
        if (!quiet) log("→ " + hex(data))
        if (Build.VERSION.SDK_INT >= 33) {
            gatt?.writeCharacteristic(c, data, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
        } else {
            @Suppress("DEPRECATION")
            run {
                c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                c.value = data
                gatt?.writeCharacteristic(c)
            }
        }
    }

    private fun enableNotify(g: BluetoothGatt) {
        if (notifyEnabled) return
        val n = notifyChar ?: return
        notifyEnabled = true
        g.setCharacteristicNotification(n, true)
        val d = n.getDescriptor(CCCD)
        if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        } else {
            @Suppress("DEPRECATION")
            run {
                d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                g.writeDescriptor(d)
            }
        }
    }

    private val cb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                main.post { log("متصل شد، کشف سرویس‌ها…"); g.discoverServices() }
            } else {
                main.post {
                    ready = false
                    sending = false
                    queue.clear()
                    onState("قطع شد؛ تلاش مجدد…", false)
                    try { g.close() } catch (_: Exception) {}
                    if (gatt === g) gatt = null
                    if (want) main.postDelayed({ attempt() }, 5000)
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val s = g.getService(SERVICE)
            val n = s?.getCharacteristic(NOTIFY)
            writeChar = s?.getCharacteristic(WRITE)
            if (n == null || writeChar == null) {
                main.post { log("سرویس Y29 پیدا نشد") }
                return
            }
            notifyChar = n
            notifyEnabled = false
            // larger MTU is needed for watch-face transfer (packets of ~240 bytes)
            val asked = try { g.requestMtu(247) } catch (_: Exception) { false }
            if (!asked) main.post { enableNotify(g) } else main.postDelayed({ enableNotify(g) }, 3000)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            main.post { onWriteDone?.invoke() }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            this@Y29Ble.mtu = mtu
            main.post { log("MTU = $mtu"); enableNotify(g) }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            ready = true
            main.post {
                onAddress?.invoke(g.device.address)
                onState("متصل", true)
                onReady?.invoke()
                pump()
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            main.post { onPacket(value) }
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) {
                @Suppress("DEPRECATION")
                val v = c.value
                if (v != null) main.post { onPacket(v) }
            }
        }
    }
}
