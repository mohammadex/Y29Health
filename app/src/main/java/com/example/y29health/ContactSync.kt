package com.example.y29health

import android.content.Context
import android.provider.ContactsContract

/** Phonebook sync so the watch (which shows calls over classic Bluetooth) can show names. Format from FreeFitDevice.syncPhoneByZk. */
object ContactSync {
    private fun sum(b: ByteArray): Byte { var s = 0; for (i in 0 until 19) s += b[i]; return s.toByte() }

    /** entries: (name, digits). Returns the 20-byte frames in send order, including the two end markers. */
    fun frames(entries: List<Pair<String, String>>): List<ByteArray> {
        val out = mutableListOf<ByteArray>()
        entries.forEachIndexed { k, (name0, num) ->
            val idx = k + 1; val name = name0.take(12); if (name.isEmpty()) return@forEachIndexed
            val flag = if (name0.length > 12) 0xFE else 0xFF
            val buf = ByteArray(20); buf[0] = 0x2A; buf[1] = 1; buf[2] = (idx shr 8).toByte(); buf[3] = idx.toByte(); buf[4] = name.length.toByte()
            var pos = 4; var seq = 0
            name.forEachIndexed { i, ch ->
                buf[pos + 1] = (ch.code shr 8).toByte(); buf[pos + 2] = ch.code.toByte(); pos += 2
                val last = i == name.length - 1
                if (pos == 16 || last) {
                    seq += 1; buf[17] = 0; buf[18] = (if (last) flag else seq).toByte(); buf[19] = sum(buf)
                    out.add(buf.copyOf()); pos = 4
                }
            }
            val nb = ByteArray(20); nb[0] = 0x2A; nb[1] = 2; nb[2] = (idx shr 8).toByte(); nb[3] = idx.toByte()
            val d = num.filter { it.isDigit() }.take(15)
            d.forEachIndexed { i, c -> nb[4 + i] = (c - '0').toByte() }
            if (4 + d.length < 19) nb[4 + d.length] = 0xFF.toByte()
            nb[19] = sum(nb); out.add(nb)
        }
        for (t in 1..2) { val e = ByteArray(20); e[0] = 0x2A; e[1] = t.toByte(); e[2] = 0xFF.toByte(); e[3] = 0xFF.toByte(); e[19] = sum(e); out.add(e) }
        return out
    }

    /** (name, digits) pairs; Iranian numbers are added in both 09xx and 989xx forms. */
    fun read(ctx: Context, max: Int): List<Pair<String, String>> {
        val m = LinkedHashMap<String, String>()
        ctx.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
            null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " COLLATE NOCASE")?.use { c ->
            while (c.moveToNext() && m.size < max) {
                val name = c.getString(0) ?: continue; val d = (c.getString(1) ?: continue).filter { it.isDigit() }
                if (d.isEmpty()) continue
                val v = mutableListOf(d)
                if (d.startsWith("98") && d.length == 12) v.add(0, "0" + d.substring(2))
                if (d.startsWith("09") && d.length == 11) v.add("98" + d.substring(1))
                for (x in v) if (m.size < max && x.length <= 15) m.putIfAbsent(x, name)
            }
        }
        return m.entries.map { it.value to it.key }
    }
}
