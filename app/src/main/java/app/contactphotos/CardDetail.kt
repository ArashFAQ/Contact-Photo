package app.contactphotos

import kotlin.math.*

internal object CardDetail {
    private fun rgb(r: Int, g: Int, b: Int) = -0x1000000 or
        (r.coerceIn(0,255) shl 16) or (g.coerceIn(0,255) shl 8) or b.coerceIn(0,255)

    // Bounded luminance-only sharpening before enlargement. Leave flat areas and strong edges alone.
    private fun sharpen(src: IntArray, w: Int, h: Int): IntArray {
        val dst = src.copyOf()
        fun light(c: Int) = (77 * (c shr 16 and 255) + 150 * (c shr 8 and 255) + 29 * (c and 255)) shr 8
        for (y in 1 until h-1) for (x in 1 until w-1) {
            val i = y*w+x
            val c = src[i]
            val detail = light(c) - (light(src[i-1])+light(src[i+1])+light(src[i-w])+light(src[i+w]))/4
            if (abs(detail) !in 4..48) continue
            val delta = (detail * 0.32 * (1 - abs(detail)/50.0)).roundToInt()
            dst[i] = rgb((c shr 16 and 255)+delta, (c shr 8 and 255)+delta, (c and 255)+delta)
        }
        return dst
    }

    // Separable Lanczos-3, precomputed fixed-point coefficients and clamped edges.
    private class Axis(n: Int, out: Int) {
        val index = IntArray(out*6)
        val weight = IntArray(out*6)
        init {
            for (p in 0 until out) {
                val center = (p+0.5)*n/out - 0.5
                val start = floor(center).toInt()-2
                val taps = DoubleArray(6) { k ->
                    val a = PI*(center-start-k)
                    when {
                        abs(a)<1e-8 -> 1.0
                        abs(a)>=3*PI -> 0.0
                        else -> sin(a)*sin(a/3)*3/(a*a)
                    }
                }
                val sum = taps.sum()
                var remainder = 16384
                for (k in 0..5) {
                    val i = p*6+k
                    index[i] = (start+k).coerceIn(0,n-1)
                    weight[i] = (taps[k]*16384/sum).roundToInt()
                    remainder -= weight[i]
                }
                weight[p*6+2] += remainder
            }
        }
        fun pixel(src: IntArray, offset: Int, stride: Int, p: Int): Int {
            var r = 8192
            var g = 8192
            var b = 8192
            for (i in p*6 until p*6+6) {
                val c = src[offset + stride*index[i]]
                val t = weight[i]
                r += (c shr 16 and 255)*t
                g += (c shr 8 and 255)*t
                b += (c and 255)*t
            }
            return rgb(r shr 14,g shr 14,b shr 14)
        }
    }

    fun enlarge(input: IntArray, w: Int, h: Int, width: Int, height: Int): IntArray {
        require(w in 1..width && h in 1..height && input.size == w*h)
        val src = if (height > h*1.25) sharpen(input,w,h) else input
        val horizontal = Axis(w,width)
        val vertical = Axis(h,height)
        val tmp = IntArray(width*h)
        for (y in 0 until h) for (x in 0 until width)
            tmp[y*width+x] = horizontal.pixel(src,y*w,1,x)
        return IntArray(width*height) { i -> vertical.pixel(tmp,i%width,width,i/width) }
    }
}
