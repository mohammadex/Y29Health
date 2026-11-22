package com.example.y29health

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** kind: "image" (240x240 custom background + clock position/colour) or "bin" (complete watch-face file). */
data class Face(val id: String, val name: String, val kind: String, val pos: Int, val color: Int)

object FaceLibrary {
    private fun dir(ctx: Context) = File(ctx.filesDir, "faces").apply { mkdirs() }
    private fun index(ctx: Context) = File(dir(ctx), "index.json")

    fun list(ctx: Context): List<Face> = try {
        val f = index(ctx)
        val arr = JSONArray(if (f.exists()) f.readText() else "[]")
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Face(o.getString("id"), o.getString("name"), o.getString("kind"), o.optInt("pos", 5), o.optInt("color", -1))
        }
    } catch (e: Exception) { emptyList() }

    private fun save(ctx: Context, l: List<Face>) {
        val a = JSONArray()
        l.forEach { a.put(JSONObject().put("id", it.id).put("name", it.name).put("kind", it.kind).put("pos", it.pos).put("color", it.color)) }
        index(ctx).writeText(a.toString())
    }

    private fun newId() = System.currentTimeMillis().toString()

    fun addImage(ctx: Context, bmp: Bitmap, name: String, pos: Int, color: Int): Face {
        val id = newId()
        File(dir(ctx), "$id.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val face = Face(id, name, "image", pos, color)
        save(ctx, list(ctx) + face)
        return face
    }

    fun addBin(ctx: Context, bytes: ByteArray, name: String): Face {
        val id = newId()
        File(dir(ctx), "$id.bin").writeBytes(bytes)
        val face = Face(id, name, "bin", 5, -1)
        save(ctx, list(ctx) + face)
        return face
    }

    fun image(ctx: Context, id: String): Bitmap? = try { BitmapFactory.decodeFile(File(dir(ctx), "$id.png").path) } catch (e: Exception) { null }

    fun bin(ctx: Context, id: String): ByteArray? = try { File(dir(ctx), "$id.bin").takeIf { it.exists() }?.readBytes() } catch (e: Exception) { null }

    fun delete(ctx: Context, id: String) {
        File(dir(ctx), "$id.png").delete(); File(dir(ctx), "$id.bin").delete()
        save(ctx, list(ctx).filter { it.id != id })
    }

    fun rename(ctx: Context, id: String, name: String) {
        save(ctx, list(ctx).map { if (it.id == id) it.copy(name = name) else it })
    }
}
