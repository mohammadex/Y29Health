package com.example.y29health

data class WDay(val code: Int, val max: Int, val min: Int)
data class WeatherResult(val curTemp: Int, val curCode: Int, val days: List<WDay>)

object Protocol {
    fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    fun u16(b: ByteArray, i: Int) = (u8(b, i) shl 8) or u8(b, i + 1)
    fun u32(b: ByteArray, i: Int): Long =
        (u8(b, i).toLong() shl 24) or (u8(b, i + 1).toLong() shl 16) or (u8(b, i + 2).toLong() shl 8) or u8(b, i + 3).toLong()

    /** WMO weather code (Open-Meteo) -> Fere Fit watch icon code (derived from the app's getWeatherCode2). */
    fun wmoToWatch(c: Int): Int = when (c) {
        0, 1 -> 1          // clear
        2 -> 2             // partly cloudy
        3 -> 2             // overcast (code 0 avoided: suspected watch crash)
        45, 48 -> 12       // fog
        51, 53, 55, 56, 57, 61, 80 -> 8   // light rain / drizzle
        63, 66, 67, 81 -> 7               // moderate rain
        65, 82 -> 6                       // heavy rain
        71, 77 -> 11                      // snow
        73, 85 -> 10                      // moderate snow
        75, 86 -> 9                       // heavy snow
        95, 96, 99 -> 4                   // thunderstorm
        else -> 2
    }

    fun weatherFrame(r: WeatherResult): ByteArray {
        val f = ByteArray(20)
        f[0] = 0x10
        f[1] = 0
        f[2] = r.curCode.toByte()
        f[3] = r.curTemp.toByte()
        val d0 = r.days[0]
        f[4] = maxOf(d0.max, r.curTemp).toByte()
        f[5] = minOf(d0.min, r.curTemp).toByte()
        for (k in 1..3) {
            val d = r.days[minOf(k, r.days.size - 1)]
            f[3 * k + 3] = d.code.toByte()
            f[3 * k + 4] = d.max.toByte()
            f[3 * k + 5] = d.min.toByte()
        }
        return f
    }

    /** Address text frames (Fere Fit sendAddressToDevice): 07 00 FF FE <utf16le...>, 07 <n> <18 bytes>, 07 FF <last>. */
    fun addressFrames(text: String): List<ByteArray> {
        val t = if (text.length > 60) text.substring(0, 57) + "..." else text
        val data = t.toByteArray(Charsets.UTF_16LE)
        val n = data.size
        val out = ArrayList<ByteArray>()
        var frame = ByteArray(20)
        var idx = 0
        var counter = 0
        for (i in 0 until n) {
            if (idx == 0 && i == 0) {
                frame[0] = 7; frame[1] = 0; frame[2] = 0xFF.toByte(); frame[3] = 0xFE.toByte(); frame[4] = data[0]
                idx = 5
                if (n == 1) { out.add(frame); break }
                continue
            }
            if (idx == 0) {
                frame[0] = 7
                frame[1] = if (n - i > 18) counter.toByte() else 0xFF.toByte()
                frame[2] = data[i]
                idx = 3
            } else {
                frame[idx] = data[i]
                idx++
            }
            if (idx == 20 || i == n - 1) {
                out.add(frame)
                frame = ByteArray(20)
                idx = 0
                counter++
            }
        }
        return out
    }

    fun parseHex(s: String): ByteArray? = try {
        val clean = s.trim().replace(Regex("[^0-9A-Fa-f]"), "")
        if (clean.isEmpty() || clean.length % 2 != 0) null
        else ByteArray(clean.length / 2) { clean.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    } catch (e: Exception) { null }

    private fun be32(v: Long) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())

    /** Fere Fit syncTime: 01 <utc epoch s BE> <tz offset s BE> <1=24h|2=12h> <lang> <lang==1>. */
    fun timeFrame(is24h: Boolean, lang: Int): ByteArray {
        val now = System.currentTimeMillis()
        val off = java.util.TimeZone.getDefault().getOffset(now) / 1000
        val f = ByteArray(12)
        f[0] = 1
        be32(now / 1000).copyInto(f, 1)
        be32(off.toLong()).copyInto(f, 5)
        f[9] = if (is24h) 1 else 2
        f[10] = lang.toByte()
        f[11] = if (lang == 1) 1 else 0
        return f
    }

    /** Bearing to the Kaaba in degrees (0..359) and Fere Fit frame BA 00 <lo> <hi>. */
    fun qiblaDeg(lat: Double, lon: Double): Int {
        val p1 = Math.toRadians(lat); val l1 = Math.toRadians(lon)
        val p2 = Math.toRadians(21.4225); val l2 = Math.toRadians(39.8262)
        val dl = l2 - l1
        val y = Math.sin(dl) * Math.cos(p2)
        val x = Math.cos(p1) * Math.sin(p2) - Math.sin(p1) * Math.cos(p2) * Math.cos(dl)
        var d = Math.toDegrees(Math.atan2(y, x))
        if (d < 0) d += 360.0
        return (d % 360.0).toInt()
    }

    fun qiblaFrame(deg: Int): ByteArray = byteArrayOf(0xBA.toByte(), 0, deg.toByte(), (deg shr 8).toByte())

    /** ZK message frames (from FreeFitDevice.sendMessageByZk): 23 <idx> <type> <17 bytes>; last frame (<20 bytes) ends with FF. */
    fun msgFrames(type: Int, text: String): List<ByteArray> {
        val b = limitBytes(clean(text), 60).toByteArray(Charsets.UTF_8); val n = b.size / 17; val r = b.size % 17
        return (0..n).map { i ->
            val chunk = if (i < n) b.copyOfRange(i * 17, i * 17 + 17) else b.copyOfRange(i * 17, i * 17 + r)
            val f = byteArrayOf(0x23, i.toByte(), type.toByte()) + chunk
            if (f.size < 20) f + 0xFF.toByte() else f
        }
    }

    /** Call frame (FreeFitDevice.sendCall): 55 <type> <len> number <len> name. Types: 1 incoming, 3 answered, 4 ended. */
    fun callFrame(type: Int, number: String, name: String): ByteArray {
        val n = number.take(20).toByteArray(Charsets.UTF_8); val m = clean(name).take(16).toByteArray(Charsets.UTF_8)
        return byteArrayOf(0x55, type.toByte(), n.size.toByte()) + n + byteArrayOf(m.size.toByte()) + m
    }
    /** Icon type on the watch (tested by the user): 1 SMS, 2 WeChat, 3 QQ, 4 generic, 5 Facebook, 6 Twitter, 7 WhatsApp, 8 LinkedIn, 9 Skype, 11 KakaoTalk, 14 Zalo, 15 Messenger; 10/12/13/16/17/18 generic. */
    fun noticeType(pkg: String): Int = when (pkg) {
        "com.whatsapp", "com.whatsapp.w4b" -> 7
        "com.tencent.mm" -> 2
        "com.tencent.mobileqq" -> 3
        "com.facebook.katana" -> 5
        "com.skype.raider", "com.skype.m2" -> 9
        "com.kakao.talk" -> 11
        "com.zing.zalo" -> 14
        "com.facebook.orca" -> 15
        "com.twitter.android" -> 6
        "com.linkedin.android" -> 8
        "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.mms", "com.android.messaging" -> 1
        else -> 4
    }

    /** The watch font has no emoji (squares): hearts -> "<3", smileys -> ":)" / ":(", thumbs up -> "+1", everything else is dropped. */
    fun clean(s: String): String {
        val sb = StringBuilder(); var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i); i += Character.charCount(cp)
            when {
                cp == 0x2764 || cp in 0x1F493..0x1F49F || cp == 0x1F90D || cp == 0x1F90E || cp == 0x1F9E1 || cp == 0x1F5A4 -> sb.append("<3")
                cp in 0x1F600..0x1F606 || cp == 0x1F609 || cp == 0x1F60A || cp == 0x1F60B || cp == 0x1F60D || cp == 0x1F642 || cp == 0x1F923 || cp == 0x1F602 || cp == 0x263A -> sb.append(":)")
                cp == 0x1F622 || cp == 0x1F62D || cp == 0x1F61E || cp == 0x2639 -> sb.append(":(")
                cp == 0x1F44D -> sb.append("+1")
                cp < 0x20 || cp in 0x200B..0x200F || cp in 0x202A..0x202E || cp in 0x2060..0x206F || cp == 0xFEFF || cp == 0xAD || cp in 0x2190..0x21FF -> sb.append(if (cp == 0x0A || cp == 0x09) " " else "")
                cp >= 0x1F000 || cp in 0x2600..0x27BF || cp in 0x2300..0x23FF || cp in 0x2B00..0x2BFF || cp == 0xFE0F || cp == 0xFE0E || cp == 0x200D || cp == 0x20E3 -> {}
                else -> sb.appendCodePoint(cp)
            }
        }
        return sb.toString().replace(Regex(" {2,}"), " ").trim()
    }

    /** Same rule as Fere Fit getData(text, 60): at most 60 UTF-8 BYTES; longer text is cut to 57 bytes plus "...". */
    fun limitBytes(s: String, max: Int): String {
        if (s.toByteArray(Charsets.UTF_8).size <= max) return s
        val sb = StringBuilder(); var n = 0; var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i); val c = String(Character.toChars(cp)); val l = c.toByteArray(Charsets.UTF_8).size
            if (n + l > max - 3) break
            sb.append(c); n += l; i += Character.charCount(cp)
        }
        return sb.toString().trimEnd() + "..."
    }

    /** Track name frames (FreeFitDevice.setMusicMsgData): 99 02 <1 artist | 2 title> <seq from 1> + 16 bytes UTF-16BE (zero padded to 20), then 99 02 <type> FF. */
    fun musicFrames(text: String, type: Int): List<ByteArray> {
        val data = clean(text).take(24).toByteArray(Charsets.UTF_16BE)
        val out = mutableListOf<ByteArray>(); var i = 0; var seq = 1
        while (i < data.size) {
            val f = ByteArray(20); f[0] = 0x99.toByte(); f[1] = 2; f[2] = type.toByte(); f[3] = seq.toByte()
            val n = minOf(16, data.size - i); System.arraycopy(data, i, f, 4, n); out.add(f); i += 16; seq++
        }
        out.add(byteArrayOf(0x99.toByte(), 2, type.toByte(), 0xFF.toByte()))
        return out
    }
}
