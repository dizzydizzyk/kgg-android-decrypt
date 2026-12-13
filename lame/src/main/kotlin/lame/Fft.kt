package lame

/*
 * fft.c -- the FHT (fast Hartley transform) used by the psychoacoustic model,
 * plus the windowing that feeds it.
 *
 * Ported 1:1 from LAME 3.100 libmp3lame/fft.c.  The window tables are embedded
 * bit patterns from the C build (FloatTables.kt) because they are derived from
 * libm cos() at init.
 *
 * Numeric note: util.h defines SQRT2 as a *double* literal, so C evaluates
 * `SQRT2 * x` in binary64 and narrows once when storing into a FLOAT.  Doing
 * the multiply in binary32 instead changes the last bit for ~14% of operands,
 * which would break byte-identical output -- hence the explicit
 * `(SQRT2 * x).toFloat()` form below.
 */

private const val TRI_SIZE = 5 - 1 // 1024 = 4**5

/** fft.c: fht() -- in-place fast Hartley transform of 2*n floats. */
internal fun fht(fz: FloatArray, nIn: Int) {
    var tri = 0
    var k4: Int
    var fi: Int
    var gi: Int
    val n = nIn shl 1 // to get BLKSIZE
    val fn = n

    k4 = 4
    do {
        var s1: FLOAT
        var c1: FLOAT
        val kx = k4 shr 1
        val k1 = k4
        val k2 = k4 shl 1
        val k3 = k2 + k1
        k4 = k2 shl 1

        fi = 0
        gi = fi + kx
        do {
            val f0: FLOAT
            val f1: FLOAT
            val f2: FLOAT
            val f3: FLOAT

            f1 = fz[fi] - fz[fi + k1]
            f0 = fz[fi] + fz[fi + k1]
            f3 = fz[fi + k2] - fz[fi + k3]
            f2 = fz[fi + k2] + fz[fi + k3]
            fz[fi + k2] = f0 - f2
            fz[fi] = f0 + f2
            fz[fi + k3] = f1 - f3
            fz[fi + k1] = f1 + f3

            val g0: FLOAT
            val g1: FLOAT
            val g2: FLOAT
            val g3: FLOAT
            g1 = fz[gi] - fz[gi + k1]
            g0 = fz[gi] + fz[gi + k1]
            g3 = (SQRT2 * fz[gi + k3]).toFloat()
            g2 = (SQRT2 * fz[gi + k2]).toFloat()
            fz[gi + k2] = g0 - g2
            fz[gi] = g0 + g2
            fz[gi + k3] = g1 - g3
            fz[gi + k1] = g1 + g3

            gi += k4
            fi += k4
        } while (fi < fn)

        val ct0 = costab[tri]
        val ct1 = costab[tri + 1]
        c1 = ct0
        s1 = ct1

        for (i in 1 until kx) {
            var c2: FLOAT
            var s2: FLOAT
            c2 = 1.0f - (2.0f * s1) * s1
            s2 = (2.0f * s1) * c1
            fi = i
            gi = k1 - i
            do {
                var a: FLOAT
                var b: FLOAT
                var g0: FLOAT
                var f0: FLOAT
                var f1: FLOAT
                var g1: FLOAT
                var f2: FLOAT
                var g2: FLOAT
                var f3: FLOAT
                var g3: FLOAT

                b = s2 * fz[fi + k1] - c2 * fz[gi + k1]
                a = c2 * fz[fi + k1] + s2 * fz[gi + k1]
                f1 = fz[fi] - a
                f0 = fz[fi] + a
                g1 = fz[gi] - b
                g0 = fz[gi] + b
                b = s2 * fz[fi + k3] - c2 * fz[gi + k3]
                a = c2 * fz[fi + k3] + s2 * fz[gi + k3]
                f3 = fz[fi + k2] - a
                f2 = fz[fi + k2] + a
                g3 = fz[gi + k2] - b
                g2 = fz[gi + k2] + b
                b = s1 * f2 - c1 * g3
                a = c1 * f2 + s1 * g3
                fz[fi + k2] = f0 - a
                fz[fi] = f0 + a
                fz[gi + k3] = g1 - b
                fz[gi + k1] = g1 + b
                b = c1 * g2 - s1 * f3
                a = s1 * g2 + c1 * f3
                fz[gi + k2] = g0 - a
                fz[gi] = g0 + a
                fz[fi + k3] = f1 - b
                fz[fi + k1] = f1 + b

                gi += k4
                fi += k4
            } while (fi < fn)
            c2 = c1
            c1 = c2 * ct0 - s1 * ct1
            s1 = c2 * ct1 + s1 * ct0
        }
        tri += 2
    } while (k4 < n)
}

/**
 * fft.c: fft_short()
 *
 * `x_real` is [3][BLKSIZE_s]; `buffer` holds the input channel arrays.
 * The C version walks a pointer backwards through the second half of each
 * block, which becomes explicit index arithmetic here.
 */
fun fft_short(
    gfc: LameInternalFlags,
    x_real: Array<FloatArray>,
    chn: Int,
    buffer: Array<FloatArray>,
) {
    val window_s = gfc.cd_psy!!.window_s
    val input = buffer[chn]

    for (b in 0 until 3) {
        val x = x_real[b]
        val k = (576 / 3) * (b + 1)
        var j = BLKSIZE_s / 8 - 1
        var pos = BLKSIZE_s / 2
        do {
            val i = rv_tbl[j shl 2]

            var f0: FLOAT
            var f1: FLOAT
            var f2: FLOAT
            var f3: FLOAT
            var w: FLOAT

            f0 = window_s[i] * input[i + k]
            w = window_s[0x7f - i] * input[i + k + 0x80]
            f1 = f0 - w
            f0 += w
            f2 = window_s[i + 0x40] * input[i + k + 0x40]
            w = window_s[0x3f - i] * input[i + k + 0xc0]
            f3 = f2 - w
            f2 += w

            pos -= 4
            x[pos + 0] = f0 + f2
            x[pos + 2] = f0 - f2
            x[pos + 1] = f1 + f3
            x[pos + 3] = f1 - f3

            f0 = window_s[i + 0x01] * input[i + k + 0x01]
            w = window_s[0x7e - i] * input[i + k + 0x81]
            f1 = f0 - w
            f0 += w
            f2 = window_s[i + 0x41] * input[i + k + 0x41]
            w = window_s[0x3e - i] * input[i + k + 0xc1]
            f3 = f2 - w
            f2 += w

            x[pos + BLKSIZE_s / 2 + 0] = f0 + f2
            x[pos + BLKSIZE_s / 2 + 2] = f0 - f2
            x[pos + BLKSIZE_s / 2 + 1] = f1 + f3
            x[pos + BLKSIZE_s / 2 + 3] = f1 - f3
        } while (--j >= 0)

        fht(x, BLKSIZE_s / 2)
    }
}

/** fft.c: fft_long() */
fun fft_long(
    gfc: LameInternalFlags,
    xIn: FloatArray,
    chn: Int,
    buffer: Array<FloatArray>,
) {
    val window = gfc.cd_psy!!.window
    val input = buffer[chn]

    var jj = BLKSIZE / 8 - 1
    var pos = BLKSIZE / 2

    do {
        val i = rv_tbl[jj]
        var f0: FLOAT
        var f1: FLOAT
        var f2: FLOAT
        var f3: FLOAT
        var w: FLOAT

        f0 = window[i] * input[i]
        w = window[i + 0x200] * input[i + 0x200]
        f1 = f0 - w
        f0 += w
        f2 = window[i + 0x100] * input[i + 0x100]
        w = window[i + 0x300] * input[i + 0x300]
        f3 = f2 - w
        f2 += w

        pos -= 4
        xIn[pos + 0] = f0 + f2
        xIn[pos + 2] = f0 - f2
        xIn[pos + 1] = f1 + f3
        xIn[pos + 3] = f1 - f3

        f0 = window[i + 0x001] * input[i + 0x001]
        w = window[i + 0x201] * input[i + 0x201]
        f1 = f0 - w
        f0 += w
        f2 = window[i + 0x101] * input[i + 0x101]
        w = window[i + 0x301] * input[i + 0x301]
        f3 = f2 - w
        f2 += w

        xIn[pos + BLKSIZE / 2 + 0] = f0 + f2
        xIn[pos + BLKSIZE / 2 + 2] = f0 - f2
        xIn[pos + BLKSIZE / 2 + 1] = f1 + f3
        xIn[pos + BLKSIZE / 2 + 3] = f1 - f3
    } while (--jj >= 0)

    fht(xIn, BLKSIZE / 2)
}

/** fft.c: init_fft() */
fun init_fft(gfc: LameInternalFlags) {
    val cd_psy = gfc.cd_psy!!

    // blackman window and the short-block sine window, computed by the C build
    psy_window.copyInto(cd_psy.window)
    psy_window_s.copyInto(cd_psy.window_s)

    gfc.fft_fht = ::fht
}
