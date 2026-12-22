package app.zhanjuan.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/** 分析结果的存取格式。格式变了就换版本号，旧数据读出来是 null，重新分析即可。 */
object Codec {
    private const val VERSION = 2

    private fun DataOutputStream.strip(s: Strip) {
        writeFloat(s.box.x0); writeFloat(s.box.y0); writeFloat(s.box.x1); writeFloat(s.box.y1); writeShort(s.gaps.size)
        for (g in s.gaps) { writeFloat(g.a); writeFloat(g.b); writeByte(g.level) }
    }
    private fun DataInputStream.strip(): Strip { val b = box(); return Strip(b, List(readUnsignedShort()) { Gap(readFloat(), readFloat(), readByte().toInt()) }) }
    private fun DataInputStream.box() = Box(readFloat(), readFloat(), readFloat(), readFloat())
    private fun DataOutputStream.box(b: Box) { writeFloat(b.x0); writeFloat(b.y0); writeFloat(b.x1); writeFloat(b.y1) }

    fun pack(p: PageInfo): ByteArray {
        val out = ByteArrayOutputStream(800)
        DataOutputStream(out).run {
            writeByte(VERSION); writeFloat(p.w); writeFloat(p.h); writeFloat(p.skew); writeByte((if (p.scanned) 1 else 0) or (if (p.photo) 2 else 0) or (if (p.vertical) 4 else 0) or (if (p.cols != null) 8 else 0) or (if (p.shade != null) 16 else 0))
            writeByte(p.paper); writeByte(p.black); writeFloat(p.text); writeFloat(p.gutter); strip(p.whole)
            p.cols?.let { c -> writeByte(c.size); for (s in c) strip(s) }
            p.shade?.let { s -> writeByte(s.w); writeShort(s.h); writeInt(s.tint); write(s.map) }
        }
        return out.toByteArray()
    }

    fun page(b: ByteArray?): PageInfo? = try {
        if (b == null || b.isEmpty() || b[0].toInt() != VERSION) null else DataInputStream(ByteArrayInputStream(b, 1, b.size - 1)).run {
            val w = readFloat(); val h = readFloat(); val sk = readFloat(); val f = readByte().toInt(); val paper = readUnsignedByte(); val black = readUnsignedByte(); val text = readFloat(); val gx = readFloat(); val whole = strip()
            val cols = if (f and 8 != 0) List(readUnsignedByte()) { strip() } else null
            val shade = if (f and 16 != 0) { val sw = readUnsignedByte(); val sh = readUnsignedShort(); val t = readInt(); val m = ByteArray(sw * sh); readFully(m); Shade(sw, sh, m, t) } else null
            PageInfo(w, h, sk, f and 1 != 0, f and 2 != 0, f and 4 != 0, paper, black, text, whole, cols, gx, shade)
        }
    } catch (_: java.io.IOException) { null }

    fun pack(d: DocStats): ByteArray {
        val out = ByteArrayOutputStream(80)
        DataOutputStream(out).run { writeByte(VERSION); box(d.odd); box(d.even); writeFloat(d.text); writeFloat(d.gutter); writeFloat(d.w); writeFloat(d.h); writeByte((if (d.twoCols) 1 else 0) or (if (d.vertical) 2 else 0) or (if (d.scanned) 4 else 0) or (if (d.landscape) 8 else 0) or (if (d.pictures) 16 else 0)) }
        return out.toByteArray()
    }
    fun stats(b: ByteArray?): DocStats? = try {
        if (b == null || b.isEmpty() || b[0].toInt() != VERSION) null else DataInputStream(ByteArrayInputStream(b, 1, b.size - 1)).run {
            val o = box(); val e = box(); val t = readFloat(); val g = readFloat(); val w = readFloat(); val h = readFloat(); val f = readByte().toInt()
            DocStats(o, e, t, f and 1 != 0, g, f and 2 != 0, f and 4 != 0, f and 8 != 0, f and 16 != 0, w, h)
        }
    } catch (_: java.io.IOException) { null }
}
