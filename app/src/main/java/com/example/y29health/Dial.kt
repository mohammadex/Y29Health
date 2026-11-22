package com.example.y29health

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.os.Handler
import kotlin.math.roundToInt

data class DialInfo(
    val dialType: Int, val mtu: Int, val screenW: Int, val screenH: Int, val w: Int, val h: Int, val corner: Int, val rot: Int,
    val jpegW: Int, val jpegH: Int, val jpegMax: Int, val hideDate: Int, val raw: String,
) {
    fun text() = "نوع=$dialType  صفحه=${screenW}×$screenH  تصویر کوچک=${w}×$h  گوشه=$corner  چرخش=$rot°  MTU=$mtu\n" +
        "JPEG: ${jpegW}×$jpegH حداکثر $jpegMax بایت  hideDate=$hideDate"
}

/**
 * Fere Fit "ZK" watch-face protocol (E4 xx), reverse engineered:
 *  E4 53 01 00  -> info;  E4 56 01 00 -> list ids;  E4 56 01 03 len name -> delete
 *  E4 51 01 00 <pkts2> <size4> 00 <D2> <type> 01 <pos> 00 <color2> ...  -> start transfer (wait for E4 51 ack)
 *  E4 52 01 02 <idx2> <offset4> <pct> <last> <sum2> <data...> -> one packet per ack (E4 52 .. byte9 == 0 = ok)
 */
class DialManager(private val ble: Y29Ble, private val main: Handler) {
    var info: DialInfo? = null
        private set
    /** DEVICE_MODE_DIAL: 0 = legacy raw image, 2/3 = jpeg/bin modes, others = "wf_d_s" package. -1 = unknown. */
    var mode: Int = -1
        private set
    private var data: ByteArray = ByteArray(0)
    private var m = 240      // full packet length
    private var d = 226      // payload per packet
    private var total = 0
    private var idx = 0
    private var active = false
    private val timeoutRun = Runnable { fail("ساعت پاسخ نداد (timeout)") }

    // block mode (watch reports a non-zero mode): 4096-byte blocks, one ack per block
    private var blockMode = false
    private var streaming = false
    private var blocks = 0
    private var block = 0
    private var oneCount = 0
    private var cumSum = 0L
    private val pending = ArrayDeque<ByteArray>()
    private val pumpRun = Runnable { pumpBlock() }

    val busy: Boolean get() = active

    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    private fun u16(b: ByteArray, i: Int) = (u8(b, i) shl 8) or u8(b, i + 1)

    private fun frame20(vararg v: Int): ByteArray {
        val f = ByteArray(20)
        v.forEachIndexed { i, x -> f[i] = x.toByte() }
        return f
    }

    fun requestInfo() {
        ble.send(0x03, 0x00)   // supported functions (contains the dial mode)
        ble.sendRaw(frame20(0xE4, 0x53, 1, 0))
    }

    fun onSupport(b: ByteArray) {
        mode = if (b.size > 12) u8(b, 12) else 0
        AppBus.log("حالت واچ‌فیس (DEVICE_MODE_DIAL) = $mode  [${hex(b)}]")
        publishInfo()
    }

    private fun publishInfo() {
        val i = info
        val t = (i?.text() ?: "") + "\nحالت ارسال=" + (if (mode < 0) "نامعلوم" else mode.toString())
        AppBus.update { it.copy(dialInfo = t) }
    }
    fun requestList() = ble.sendRaw(frame20(0xE4, 0x56, 1, 0))

    fun delete(id: String) {
        val n = id.toByteArray(Charsets.UTF_8)
        val f = ByteArray(n.size + 5)
        f[0] = 0xE4.toByte(); f[1] = 0x56; f[2] = 1; f[3] = 3; f[4] = (n.size + 5).toByte()
        n.copyInto(f, 5)
        ble.sendRaw(f)
        AppBus.log("درخواست حذف: $id")
    }

    private fun status(s: String) { AppBus.update { it.copy(dialStatus = s) }; AppBus.log("واچ‌فیس: $s") }

    private fun fail(why: String) {
        main.removeCallbacks(timeoutRun)
        main.removeCallbacks(pumpRun)
        streaming = false
        pending.clear()
        active = false
        status("ناموفق: $why")
    }

    fun abort(why: String) { if (active) fail(why) }

    private fun be32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())

    private fun prepare(forBin: Boolean = false): Boolean {
        val i = info
        if (i == null || mode < 0) { status("اول «خواندن اطلاعات ساعت» را بزن و چند ثانیه صبر کن"); return false }
        if (active) { status("یک انتقال در جریان است"); return false }
        if (!ble.ready) { status("ساعت متصل نیست"); return false }
        if ((mode == 2 || mode == 3) && !forBin) { status("ساخت واچ‌فیس از عکس برای این ساعت (حالت $mode) هنوز پشتیبانی نمی‌شود. فعلاً فقط فایل‌های کامل واچ‌فیس را نصب کن."); return false }
        var mm = if (i.mtu < 20) 240 else i.mtu
        mm = minOf(mm, ble.mtu - 3)
        if (mm < 40) { status("MTU بلوتوث خیلی کوچک است (${ble.mtu})"); return false }
        m = mm; d = mm - 14
        return true
    }

    /** Custom photo background (RGB565 big-endian, w*h*2 bytes). */
    fun sendImage(rgb565: ByteArray, type: Int, position: Int, color565: ByteArray) {
        if (!prepare()) return
        blockMode = false
        data = rgb565
        total = (data.size + d - 1) / d
        val h = ByteArray(20)
        h[0] = 0xE4.toByte(); h[1] = 0x51; h[2] = 1; h[3] = 0
        h[4] = (total shr 8).toByte(); h[5] = total.toByte()
        be32(data.size).copyInto(h, 6)
        h[10] = 0; h[11] = (d shr 8).toByte(); h[12] = d.toByte()
        h[13] = type.toByte(); h[14] = 1; h[15] = position.coerceIn(1, 5).toByte(); h[16] = 0
        h[17] = color565[0]; h[18] = color565[1]; h[19] = 0
        begin(h)
    }

    /** Factory watch-face binary (.bin) as downloaded by Fere Fit. */
    fun sendBin(bin: ByteArray) {
        if (!prepare(true)) return
        if (isBlockMode()) {
            blockMode = true
            data = bin
            oneCount = (4096 + d - 1) / d
            blocks = (data.size + 4095) / 4096
            block = 0
            cumSum = 0
            val full = data.size / 4096
            val rem = data.size % 4096
            val tot = full * oneCount + rem / d + (if (rem % d != 0) 1 else 0)
            var sum = 0
            for (x in data) sum += x.toInt() and 0xFF
            val h = ByteArray(21)
            h[0] = 0xE4.toByte(); h[1] = 0x51; h[2] = 1; h[3] = 0
            h[4] = (tot shr 8).toByte(); h[5] = tot.toByte()
            be32(data.size).copyInto(h, 6)
            h[10] = 0; h[11] = (d shr 8).toByte(); h[12] = d.toByte()
            h[13] = 0; h[14] = 1
            h[19] = ((sum shr 8) and 0xFF).toByte(); h[20] = (sum and 0xFF).toByte()
            begin(h)
            return
        }
        blockMode = false
        data = bin
        total = (data.size + d - 1) / d
        val h = ByteArray(20)
        h[0] = 0xE4.toByte(); h[1] = 0x51; h[2] = 1; h[3] = 0
        h[4] = (total shr 8).toByte(); h[5] = total.toByte()
        be32(data.size).copyInto(h, 6)
        h[10] = 0; h[11] = (d shr 8).toByte(); h[12] = d.toByte()
        h[13] = 0; h[14] = 1
        begin(h)
    }

    fun isBlockMode(): Boolean = mode != 0

    /** Block mode custom face: header 21 bytes + 4096-byte blocks. */
    fun sendCustomBin(bin: ByteArray, type: Int, position: Int, color565: ByteArray) {
        if (!prepare()) return
        blockMode = true
        data = bin
        total = (data.size + d - 1) / d
        oneCount = (4096 + d - 1) / d
        blocks = (data.size + 4095) / 4096
        block = 0
        cumSum = 0
        var sum = 0
        for (x in data) sum += x.toInt() and 0xFF
        val h = ByteArray(21)
        h[0] = 0xE4.toByte(); h[1] = 0x51; h[2] = 1; h[3] = 0
        h[4] = (total shr 8).toByte(); h[5] = total.toByte()
        be32(data.size).copyInto(h, 6)
        h[10] = 0; h[11] = (d shr 8).toByte(); h[12] = d.toByte()
        h[13] = type.toByte(); h[14] = 1; h[15] = position.coerceIn(1, 5).toByte(); h[16] = 0
        h[17] = color565[0]; h[18] = color565[1]
        h[19] = ((sum shr 8) and 0xFF).toByte(); h[20] = (sum and 0xFF).toByte()
        begin(h)
    }

    private fun startBlock(b: Int) {
        val off = b * 4096
        val len = minOf(4096, data.size - off)
        pending.clear()
        val n = (len + d - 1) / d
        for (j in 0 until n) {
            val coff = j * d
            val clen = minOf(d, len - coff)
            val p = ByteArray(14 + clen)
            p[0] = 0xE4.toByte(); p[1] = 0x52; p[2] = 1; p[3] = 2
            val gi = b * oneCount + j + 1
            p[4] = (gi shr 8).toByte(); p[5] = gi.toByte()
            be32(coff).copyInto(p, 6)
            p[10] = ((off + coff + clen) * 100L / data.size).toInt().toByte()
            p[11] = 0
            for (k in 0 until clen) cumSum += data[off + coff + k].toInt() and 0xFF
            p[12] = ((cumSum shr 8) and 0xFF).toByte(); p[13] = (cumSum and 0xFF).toByte()
            data.copyInto(p, 14, off + coff, off + coff + clen)
            pending.addLast(p)
        }
        streaming = true
        pumpBlock()
    }

    private fun pumpBlock() {
        main.removeCallbacks(pumpRun)
        if (!active || !blockMode || !streaming) return
        val p = pending.firstOrNull()
        if (p == null) {
            streaming = false
            main.removeCallbacks(timeoutRun)
            main.postDelayed(timeoutRun, 15_000)   // wait for the block ack
            return
        }
        if (ble.writeDirect(p)) {
            pending.removeFirst()
            main.postDelayed(pumpRun, 250)          // watchdog; normally the write-complete callback continues
        } else main.postDelayed(pumpRun, 20)
    }

    fun onWriteDone() { if (streaming) pumpBlock() }

    private fun begin(header: ByteArray) {
        if (data.size >= 2 && data[0] == 'W'.code.toByte() && data[1] == 'F'.code.toByte()) AppBus.log("فایل واچ‌فیس کامل (WF) شناسایی شد")
        active = true
        idx = 0
        AppBus.update { it.copy(dialProgress = 0f) }
        status("شروع انتقال: ${data.size} بایت، $total بسته، بسته=$m بایت (MTU ${ble.mtu})")
        ble.sendRaw(header)
        main.removeCallbacks(timeoutRun)
        main.postDelayed(timeoutRun, 15_000)
    }

    private fun sendPacket(i: Int) {
        val off = i * d
        val len = minOf(d, data.size - off)
        val p = ByteArray(m)
        p[0] = 0xE4.toByte(); p[1] = 0x52; p[2] = 1; p[3] = 2
        val n = i + 1
        p[4] = (n shr 8).toByte(); p[5] = n.toByte()
        be32(off).copyInto(p, 6)
        p[10] = (n * 100 / total).toByte()
        p[11] = if (i == total - 1) 1 else 0
        var sum = 0
        for (k in 0..11) sum += p[k].toInt() and 0xFF
        for (k in 0 until len) sum += data[off + k].toInt() and 0xFF
        p[12] = ((sum shr 8) and 0xFF).toByte(); p[13] = (sum and 0xFF).toByte()
        data.copyInto(p, 14, off, off + len)
        ble.writeDirect(p)
        main.removeCallbacks(timeoutRun)
        main.postDelayed(timeoutRun, 8_000)
    }

    fun onPacket(b: ByteArray) {
        if (b.size < 3) return
        when (u8(b, 1)) {
            0x53 -> {
                fun g(i: Int, two: Boolean = true): Int = if (two) (if (b.size > i + 1) u16(b, i) else 0) else (if (b.size > i) u8(b, i) else 0)
                val rotCode = g(19, false)
                val info2 = DialInfo(
                    dialType = g(10, false), mtu = g(11), screenW = g(5), screenH = g(7), w = g(13), h = g(15), corner = g(17),
                    rot = when (rotCode) { 1 -> 90; 2 -> 180; 3 -> 270; else -> 0 },
                    jpegW = g(20), jpegH = g(22), jpegMax = g(24), hideDate = g(38, false), raw = hex(b),
                )
                info = info2
                publishInfo()
                AppBus.log("اطلاعات واچ‌فیس: ${info2.raw}")
            }
            0x56 -> {
                val op = u8(b, 3)
                if (op == 0 || op == 4) {
                    val ids = if (b.size > 7 && u8(b, 6) != 0) String(b, 7, b.size - 7, Charsets.UTF_8).trim { it.code == 0 || it.isWhitespace() } else ""
                    AppBus.update { it.copy(dialIds = if (ids.isEmpty()) "(لیست خالی یا پشتیبانی نمی‌شود) ${hex(b)}" else ids) }
                } else if (op == 3) {
                    status(if (b.size > 5 && u8(b, 5) == 0) "حذف شد ✔" else "حذف ناموفق (${hex(b)})")
                }
            }
            0x51 -> if (active) {
                if (b.size > 2 && u8(b, 2) > 2) { fail("ساعت درخواست را رد کرد (کد ${u8(b, 2)})"); return }
                status("ساعت آماده است؛ ارسال داده‌ها…")
                if (blockMode) startBlock(0) else sendPacket(0)
            }
            0x52 -> if (active) {
                if (b.size > 9 && u8(b, 9) != 0) { fail("خطا در ${if (blockMode) "بلوک ${block + 1}" else "بسته ${idx + 1}"}"); return }
                if (blockMode) {
                    streaming = false
                    block++
                    AppBus.update { it.copy(dialProgress = block.toFloat() / blocks) }
                    if (block >= blocks) {
                        main.removeCallbacks(timeoutRun); active = false; status("ارسال کامل شد ✔")
                    } else startBlock(block)
                    return
                }
                idx++
                AppBus.update { it.copy(dialProgress = idx.toFloat() / total) }
                if (idx >= total) {
                    main.removeCallbacks(timeoutRun)
                    active = false
                    status("ارسال کامل شد ✔")
                } else sendPacket(idx)
            }
            else -> {}
        }
    }
}

object DialImage {
    private fun fitCrop(src: Bitmap, w: Int, h: Int, rotate: Int): Bitmap {
        val rot = if (rotate % 360 != 0) Bitmap.createBitmap(src, 0, 0, src.width, src.height, Matrix().apply { postRotate(rotate.toFloat()) }, true) else src
        val scale = maxOf(w.toFloat() / rot.width, h.toFloat() / rot.height)
        val sw = maxOf((rot.width * scale).roundToInt(), w)
        val sh = maxOf((rot.height * scale).roundToInt(), h)
        val scaled = Bitmap.createScaledBitmap(rot, sw, sh, true)
        return Bitmap.createBitmap(scaled, (sw - w) / 2, (sh - h) / 2, w, h)
    }

    private fun bytes565(bm: Bitmap): ByteArray {
        val w = bm.width; val h = bm.height
        val px = IntArray(w * h)
        bm.getPixels(px, 0, w, 0, 0, w, h)
        val out = ByteArray(w * h * 2)
        for (i in px.indices) {
            val p = px[i]
            val v = ((((p shr 16) and 0xFF) shr 3) shl 11) or ((((p shr 8) and 0xFF) shr 2) shl 5) or ((p and 0xFF) shr 3)
            out[2 * i] = (v shr 8).toByte(); out[2 * i + 1] = v.toByte()
        }
        return out
    }

    private fun rounded(bm: Bitmap, radius: Int): Bitmap {
        val out = Bitmap.createBitmap(bm.width, bm.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.BLACK)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = android.graphics.BitmapShader(bm, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        c.drawRoundRect(0f, 0f, bm.width.toFloat(), bm.height.toFloat(), radius.toFloat(), radius.toFloat(), p)
        return out
    }

    private fun le16(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte())
    private fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())

    /** Custom face package used by Fere Fit: "wf_d_s"+0x88 0x89 | offsets | W,H,w,h | big RGB565 | small RGB565 | "wf_d_e". */
    fun customBin(src: Bitmap, bigW: Int, bigH: Int, smallW: Int, smallH: Int, corner: Int, rotate: Int): ByteArray {
        val big = bytes565(fitCrop(src, bigW, bigH, rotate))
        val small = bytes565(rounded(fitCrop(src, smallW, smallH, rotate), corner))
        val body = big.size + small.size
        val out = ByteArray(body + 40)
        "wf_d_s".toByteArray(Charsets.US_ASCII).copyInto(out, 0)
        out[6] = 0x88.toByte(); out[7] = 0x89.toByte()
        le32(32).copyInto(out, 8)
        le32(big.size + 32).copyInto(out, 12)
        le32(body + 40).copyInto(out, 16)
        le16(bigW).copyInto(out, 20); le16(bigH).copyInto(out, 22)
        le16(smallW).copyInto(out, 24); le16(smallH).copyInto(out, 26)
        big.copyInto(out, 32)
        small.copyInto(out, 32 + big.size)
        "wf_d_e".toByteArray(Charsets.US_ASCII).copyInto(out, body + 32)
        return out
    }

    fun toRgb565(src: Bitmap, w: Int, h: Int, rotate: Int): ByteArray {
        val rot = if (rotate % 360 != 0) Bitmap.createBitmap(src, 0, 0, src.width, src.height, Matrix().apply { postRotate(rotate.toFloat()) }, true) else src
        val scale = maxOf(w.toFloat() / rot.width, h.toFloat() / rot.height)
        val sw = maxOf((rot.width * scale).roundToInt(), w)
        val sh = maxOf((rot.height * scale).roundToInt(), h)
        val scaled = Bitmap.createScaledBitmap(rot, sw, sh, true)
        val out = Bitmap.createBitmap(scaled, (sw - w) / 2, (sh - h) / 2, w, h)
        val px = IntArray(w * h)
        out.getPixels(px, 0, w, 0, 0, w, h)
        val bytes = ByteArray(w * h * 2)
        for (i in px.indices) {
            val p = px[i]
            val r = ((p shr 16) and 0xFF) shr 3
            val g = ((p shr 8) and 0xFF) shr 2
            val b = (p and 0xFF) shr 3
            val v = (r shl 11) or (g shl 5) or b
            bytes[2 * i] = (v shr 8).toByte()
            bytes[2 * i + 1] = v.toByte()
        }
        return bytes
    }

    fun color565(c: Int): ByteArray {
        val r = (Color.red(c) shr 3); val g = (Color.green(c) shr 2); val b = (Color.blue(c) shr 3)
        val v = (r shl 11) or (g shl 5) or b
        return byteArrayOf((v shr 8).toByte(), v.toByte())
    }

    /** Simple generated test design so the transfer can be tried without choosing a photo. */
    fun demo(w: Int, h: Int): Bitmap {
        val bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bm)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), Color.parseColor("#0F2027"), Color.parseColor("#2C5364"), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.shader = null
        p.style = Paint.Style.STROKE
        p.strokeWidth = w / 40f
        p.color = Color.parseColor("#00E5FF")
        c.drawCircle(w / 2f, h / 2f, minOf(w, h) * 0.42f, p)
        p.color = Color.parseColor("#FF4081")
        c.drawArc(w * 0.1f, h / 2f - w * 0.4f, w * 0.9f, h / 2f + w * 0.4f, -90f, 220f, false, p)
        return bm
    }
}


/** Fere Fit MapOfWatchFaceType: dial_type -> (width, height, corner radius). */
object DialTable {
    private val t = mapOf(
        1 to Triple(240, 240, 120), 2 to Triple(240, 280, 0), 3 to Triple(360, 360, 180), 4 to Triple(450, 450, 225),
        17 to Triple(240, 283, 0), 18 to Triple(240, 284, 0), 19 to Triple(240, 286, 0), 20 to Triple(240, 296, 0),
        21 to Triple(320, 390, 0), 32 to Triple(240, 296, 45), 40 to Triple(240, 240, 120), 41 to Triple(466, 466, 233),
        48 to Triple(360, 360, 180), 49 to Triple(240, 240, 120), 89 to Triple(360, 360, 180), 96 to Triple(296, 240, 60),
        97 to Triple(240, 284, 40), 98 to Triple(240, 296, 40), 99 to Triple(320, 390, 90), 100 to Triple(466, 466, 233),
        101 to Triple(410, 502, 90), 102 to Triple(416, 416, 208), 103 to Triple(240, 280, 54), 104 to Triple(240, 296, 60),
        105 to Triple(360, 360, 180), 106 to Triple(240, 296, 54), 107 to Triple(240, 286, 45), 108 to Triple(320, 172, 20),
        109 to Triple(320, 358, 10), 110 to Triple(296, 240, 40), 111 to Triple(240, 280, 48), 112 to Triple(240, 240, 120),
        113 to Triple(240, 240, 14), 114 to Triple(160, 80, 10), 116 to Triple(240, 296, 60), 117 to Triple(320, 48, 90),
        118 to Triple(320, 375, 88), 119 to Triple(360, 360, 180), 120 to Triple(240, 240, 120), 121 to Triple(240, 240, 120),
        122 to Triple(280, 282, 52), 124 to Triple(320, 200, 10), 125 to Triple(412, 412, 206), 126 to Triple(296, 240, 30),
        127 to Triple(172, 320, 25), 128 to Triple(172, 172, 233), 129 to Triple(320, 48, 60), 159 to Triple(296, 240, 40),
        160 to Triple(320, 172, 20), 161 to Triple(296, 240, 40), 165 to Triple(240, 240, 120), 167 to Triple(120, 240, 40),
        168 to Triple(240, 240, 120), 170 to Triple(412, 412, 206), 171 to Triple(320, 200, 10), 172 to Triple(240, 296, 40),
        173 to Triple(240, 120, 44), 175 to Triple(240, 296, 40), 176 to Triple(240, 44, 54), 177 to Triple(296, 240, 40),
    )
    fun lookup(dialType: Int): Triple<Int, Int, Int>? = t[dialType]
}
