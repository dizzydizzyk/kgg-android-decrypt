package lame

/*
 * vbrquantize.c -- VBR quantisation ("vbr-new" / cfg->vbr == vbr_mtrh).
 *
 * Ported 1:1 from LAME 4.0 libmp3lame/vbrquantize.c.  Function names, loop
 * order and every arithmetic operation follow the C source: this is a
 * transcription, not a rewrite.
 *
 * Numeric model (PORTING.md section 2): FLOAT is Kotlin Float (binary32), C
 * `double` stays Double.  The reference build defines TAKEHIRO_IEEE754_HACK, so
 *
 *     DOUBLEX == double      (every `DOUBLEX x[4]` staging array below)
 *
 * and k_34_4() uses the add-2^23 magic-number trick with the adj43asm[] table
 * (both embedded bit patterns from FloatTables.kt).
 *
 * Precision traps spelled out at the individual sites:
 *   - `sfpow34 * xr34[i]` multiplies two FLOATs in binary32 and widens on the
 *     store:  (sfpow34 * xr34[i]).toDouble()
 *   - `x[i] += MAGIC_FLOAT` is a *double* addition; the narrowing to binary32
 *     happens when the value is stored back into the fi_union's float member.
 *   - `xfsf += <double expression>` widens xfsf (FLOAT) to double, adds, then
 *     narrows back:  xfsf = (xfsf.toDouble() + e).toFloat()
 *   - `l3_xmin / bw` divides a FLOAT by an int converted to FLOAT, and
 *     `c * log10f(...)` is binary32 all the way.
 *   - `(uint8_t)(...)` truncations are written `and 0xFF`.
 *
 * C pointers (`&xr[j]`, `l3 += 4`, `xr34_orig += 4`) become explicit offsets.
 */

// ---------------------------------------------------------------------------
// vbrquantize.c:108-112 -- constants of the IEEE754 quantisation hack
// ---------------------------------------------------------------------------

private const val MAGIC_FLOAT = 65536.0 * 128.0 // MAGIC_FLOAT_def, DOUBLEX => double
private const val MAGIC_FLOAT_F = 8388608.0f // the same 2^23, kept in binary32 (exact)
private const val MAGIC_INT = 0x4b000000
private const val LARGE_BITS = 100000 // quantize_pvt.h:126

// ---------------------------------------------------------------------------
// vbrquantize.c:40-54 -- struct algo_s
// ---------------------------------------------------------------------------

/**
 * vbrquantize.c: `algo_t`.
 *
 * `alloc` is short_block_constrain()/long_block_constrain() and `find` is
 * guess_scalefac_x34()/find_scalefac_x34(); VBR_encode_frame() picks them
 * exactly where the C code assigns the function pointers.
 */
internal class Algo(
    var isShort: Boolean,
    var useGuess: Boolean,
    var xr34orig: FloatArray,
    val gfc: LameInternalFlags,
    var cod_info: GrInfo,
) {
    var mingain_l: Int = 0
    val mingain_s: IntArray = IntArray(3)
}

private fun Algo.callAlloc(vbrsf: IntArray, vbrsfmin: IntArray, vbrmax: Int) {
    if (isShort) {
        short_block_constrain(this, vbrsf, vbrsfmin, vbrmax)
    } else {
        long_block_constrain(this, vbrsf, vbrsfmin, vbrmax)
    }
}

// ---------------------------------------------------------------------------
// vbrquantize.c:115-166
// ---------------------------------------------------------------------------

/** vbrquantize.c: vec_max_c() -- largest |xr34| of one scalefactor band. */
private fun vec_max_c(xr34: FloatArray, xr34Off: Int, bw: Int): Float {
    var xfsf = 0.0f
    var i = bw shr 2
    val remaining = bw and 0x03
    var p = xr34Off

    while (i-- > 0) {
        if (xfsf < xr34[p + 0]) xfsf = xr34[p + 0]
        if (xfsf < xr34[p + 1]) xfsf = xr34[p + 1]
        if (xfsf < xr34[p + 2]) xfsf = xr34[p + 2]
        if (xfsf < xr34[p + 3]) xfsf = xr34[p + 3]
        p += 4
    }
    // the C switch falls through: `case 3` also executes `case 2` and `case 1`
    when (remaining) {
        3 -> {
            if (xfsf < xr34[p + 2]) xfsf = xr34[p + 2]
            if (xfsf < xr34[p + 1]) xfsf = xr34[p + 1]
            if (xfsf < xr34[p + 0]) xfsf = xr34[p + 0]
        }
        2 -> {
            if (xfsf < xr34[p + 1]) xfsf = xr34[p + 1]
            if (xfsf < xr34[p + 0]) xfsf = xr34[p + 0]
        }
        1 -> {
            if (xfsf < xr34[p + 0]) xfsf = xr34[p + 0]
        }
        else -> {}
    }
    return xfsf
}

/** vbrquantize.c: find_lowest_scalefac() */
private fun find_lowest_scalefac(xr34: FLOAT): Int {
    var sf_ok = 255
    var sf = 128
    var delsf = 64
    val ixmax_val: FLOAT = IXMAX_VAL.toFloat()
    val ipow = ipow20
    for (i in 0 until 8) {
        val xfsf: FLOAT = ipow[sf] * xr34
        if (xfsf <= ixmax_val) {
            sf_ok = sf
            sf -= delsf
        } else {
            sf += delsf
        }
        delsf = delsf shr 1
    }
    return sf_ok
}

// ---------------------------------------------------------------------------
// vbrquantize.c:213-265 -- per-band noise measurement
// ---------------------------------------------------------------------------

/**
 * vbrquantize.c: calc_sfb_noise_x34() predicate (`l3_xmin < xfsf`).
 *
 * Only call this with sf values where sfpow34*xr34 <= IXMAX_VAL.
 * Bit-exact early exit: each 4-sample block adds `((d0*d0 + d1*d1) + (d2*d2 + d3*d3)) >= 0.0`
 * to `xfsf >= 0.0f`, so `xfsf` is strictly monotonically non-decreasing in IEEE-754 binary32.
 * As soon as `l3_xmin < xfsf`, the final sum is guaranteed `> l3_xmin`, and `tri_calc_sfb_noise_x34`
 * only ever tests `l3_xmin < value[sf]` for the constant `l3_xmin` of the enclosing `find_scalefac_x34`.
 * Lanes 0..3 are evaluated sequentially to halve XMM register pressure while preserving the
 * exact `((d0*d0 + d1*d1) + (d2*d2 + d3*d3))` accumulation order.
 *
 * First rounding index in binary32: k_34_4() reads the index of adj43[] out of the *binary64*
 * `x[k] += MAGIC_FLOAT` sum, then narrows it back to binary32.  Every reachable product obeys
 * `|sfpow34 * xr34| <= IXMAX_VAL` (the precondition of calc_sfb_noise_x34), which is far below
 * 2^23, so `(double)p + MAGIC_FLOAT` is exact and `.toFloat()` is the one correctly rounded
 * result of the real sum p + 2^23.  The binary32 sum `p + MAGIC_FLOAT_F` performs that same
 * single rounding directly, so the bit pattern (and thus the adj43[] arm) is identical - the
 * data-dependent lookup no longer waits for the binary64 add plus a narrowing conversion.
 */
private fun is_sfb_noise_x34_bad(
    xr: FloatArray,
    xrOff: Int,
    xr34: FloatArray,
    xr34Off: Int,
    l3_xmin: FLOAT,
    bw: Int,
    sf: Int,
): Boolean {
    val adj43 = adj43asmDouble
    val p43 = pow43
    val sfpow: FLOAT = pow20[sf + Q_MAX2] // pow(2.0,sf/4.0)
    val sfpow34: FLOAT = ipow20[sf] // pow(sfpow,-3.0/4.0)

    var xfsf: FLOAT = 0.0f
    val remaining = bw and 0x03
    val fullLen = bw and 3.inv()
    var xp = xrOff
    var p34 = xr34Off
    val p34End = xr34Off + fullLen

    while (p34 < p34End) {
        val t0 = sfpow34 * xr34[p34]
        val x0 = t0.toDouble() + MAGIC_FLOAT
        val l0 = (x0 + adj43[(t0 + MAGIC_FLOAT_F).toRawBits() - MAGIC_INT]).toFloat().toRawBits() - MAGIC_INT
        val d0 = (fabsf(xr[xp]) - sfpow * p43[l0]).toDouble()

        val t1 = sfpow34 * xr34[p34 + 1]
        val x1 = t1.toDouble() + MAGIC_FLOAT
        val l1 = (x1 + adj43[(t1 + MAGIC_FLOAT_F).toRawBits() - MAGIC_INT]).toFloat().toRawBits() - MAGIC_INT
        val d1 = (fabsf(xr[xp + 1]) - sfpow * p43[l1]).toDouble()
        val s01 = d0 * d0 + d1 * d1

        val t2 = sfpow34 * xr34[p34 + 2]
        val x2 = t2.toDouble() + MAGIC_FLOAT
        val l2 = (x2 + adj43[(t2 + MAGIC_FLOAT_F).toRawBits() - MAGIC_INT]).toFloat().toRawBits() - MAGIC_INT
        val d2 = (fabsf(xr[xp + 2]) - sfpow * p43[l2]).toDouble()

        val t3 = sfpow34 * xr34[p34 + 3]
        val x3 = t3.toDouble() + MAGIC_FLOAT
        val l3 = (x3 + adj43[(t3 + MAGIC_FLOAT_F).toRawBits() - MAGIC_INT]).toFloat().toRawBits() - MAGIC_INT
        val d3 = (fabsf(xr[xp + 3]) - sfpow * p43[l3]).toDouble()

        xfsf = (xfsf.toDouble() + (s01 + (d2 * d2 + d3 * d3))).toFloat()
        if (l3_xmin < xfsf) return true

        xp += 4
        p34 += 4
    }
    if (remaining != 0) {
        var d0 = 0.0
        var d1 = 0.0
        var d2 = 0.0
        if (remaining >= 1) {
            val t0 = sfpow34 * xr34[p34]
            val x0 = t0.toDouble() + MAGIC_FLOAT
            val l0 = (x0 + adj43[(t0 + MAGIC_FLOAT_F).toRawBits() - MAGIC_INT]).toFloat().toRawBits() - MAGIC_INT
            d0 = (fabsf(xr[xp]) - sfpow * p43[l0]).toDouble()
        }
        if (remaining >= 2) {
            val t1 = sfpow34 * xr34[p34 + 1]
            val x1 = t1.toDouble() + MAGIC_FLOAT
            val l1 = (x1 + adj43[(t1 + MAGIC_FLOAT_F).toRawBits() - MAGIC_INT]).toFloat().toRawBits() - MAGIC_INT
            d1 = (fabsf(xr[xp + 1]) - sfpow * p43[l1]).toDouble()
        }
        if (remaining == 3) {
            val t2 = sfpow34 * xr34[p34 + 2]
            val x2 = t2.toDouble() + MAGIC_FLOAT
            val l2 = (x2 + adj43[(t2 + MAGIC_FLOAT_F).toRawBits() - MAGIC_INT]).toFloat().toRawBits() - MAGIC_INT
            d2 = (fabsf(xr[xp + 2]) - sfpow * p43[l2]).toDouble()
        }
        xfsf = (xfsf.toDouble() + ((d0 * d0 + d1 * d1) + (d2 * d2 + 0.0))).toFloat()
    }
    return l3_xmin < xfsf
}

/**
 * Exact band noise when every coefficient in `[xrOff, xrOff + bw)` quantizes
 * to 0 (`p43[0] == 0.0f`), keeping the identical 4-lane grouping and rounding
 * order as [is_sfb_noise_x34_bad].
 */
private fun is_sfb_zero_noise_bad(
    xr: FloatArray,
    xrOff: Int,
    l3_xmin: FLOAT,
    bw: Int,
): Boolean {
    var xfsf: FLOAT = 0.0f
    val remaining = bw and 0x03
    var xp = xrOff
    val xpEnd = xrOff + (bw and 3.inv())

    while (xp < xpEnd) {
        val d0 = fabsf(xr[xp]).toDouble()
        val d1 = fabsf(xr[xp + 1]).toDouble()
        val s01 = d0 * d0 + d1 * d1
        val d2 = fabsf(xr[xp + 2]).toDouble()
        val d3 = fabsf(xr[xp + 3]).toDouble()
        xfsf = (xfsf.toDouble() + (s01 + (d2 * d2 + d3 * d3))).toFloat()
        if (l3_xmin < xfsf) return true
        xp += 4
    }
    if (remaining != 0) {
        var d0 = 0.0
        var d1 = 0.0
        var d2 = 0.0
        if (remaining >= 1) d0 = fabsf(xr[xp]).toDouble()
        if (remaining >= 2) d1 = fabsf(xr[xp + 1]).toDouble()
        if (remaining == 3) d2 = fabsf(xr[xp + 2]).toDouble()
        xfsf = (xfsf.toDouble() + ((d0 * d0 + d1 * d1) + (d2 * d2 + 0.0))).toFloat()
    }
    return l3_xmin < xfsf
}

/**
 * True iff the band's maximum `xr34` quantizes to 0 at scalefactor [sf], which
 * by monotonicity implies every sample in the band quantizes to 0.
 */
private fun isAllZeroQuant(sf: Int, maxXr34: FLOAT): Boolean {
    val maxT = ipow20[sf] * maxXr34
    if (maxT <= 0.5f) return true
    val b = (maxT + MAGIC_FLOAT_F).toRawBits() - MAGIC_INT
    return b == 1 && ((maxT.toDouble() + MAGIC_FLOAT) + adj43asmDouble[1]).toFloat().toRawBits() == MAGIC_INT
}

private fun checkSfbNoiseCached(
    xr: FloatArray,
    xrOff: Int,
    xr34: FloatArray,
    xr34Off: Int,
    l3_xmin: FLOAT,
    bw: Int,
    sf: Int,
    maxXr34: FLOAT,
    zeroBad: IntArray,
): Boolean {
    if (isAllZeroQuant(sf, maxXr34)) {
        var zb = zeroBad[0]
        if (zb < 0) {
            zb = if (is_sfb_zero_noise_bad(xr, xrOff, l3_xmin, bw)) 1 else 0
            zeroBad[0] = zb
        }
        return zb != 0
    }
    return is_sfb_noise_x34_bad(xr, xrOff, xr34, xr34Off, l3_xmin, bw, sf)
}

/** vbrquantize.c: tri_calc_sfb_noise_x34() -- returns uint8_t, so 0/1. */
private fun tri_calc_sfb_noise_x34(
    xr: FloatArray,
    xrOff: Int,
    xr34: FloatArray,
    xr34Off: Int,
    l3_xmin: FLOAT,
    bw: Int,
    sf: Int,
    maxXr34: FLOAT,
    stamp: IntArray,
    gen: Int,
    zeroBad: IntArray,
): Int {
    val negGen = -gen
    val st0 = stamp[sf]
    if (st0 == negGen) return 1
    if (st0 != gen) {
        val bad = checkSfbNoiseCached(xr, xrOff, xr34, xr34Off, l3_xmin, bw, sf, maxXr34, zeroBad)
        stamp[sf] = if (bad) negGen else gen
        if (bad) return 1
    }
    if (sf < 255) {
        val sf_x = sf + 1
        val st1 = stamp[sf_x]
        if (st1 == negGen) return 1
        if (st1 != gen) {
            val bad = checkSfbNoiseCached(xr, xrOff, xr34, xr34Off, l3_xmin, bw, sf_x, maxXr34, zeroBad)
            stamp[sf_x] = if (bad) negGen else gen
            if (bad) return 1
        }
    }
    if (sf > 0) {
        val sf_x = sf - 1
        val st2 = stamp[sf_x]
        if (st2 == negGen) return 1
        if (st2 != gen) {
            val bad = checkSfbNoiseCached(xr, xrOff, xr34, xr34Off, l3_xmin, bw, sf_x, maxXr34, zeroBad)
            stamp[sf_x] = if (bad) negGen else gen
            if (bad) return 1
        }
    }
    return 0
}

/**
 * vbrquantize.c: calc_scalefac() -- quantisation step size determined by the
 * allowed masking.  `c` is a FLOAT, `l3_xmin / bw` is a FLOAT division and
 * `log10f` is binary32, so the whole expression stays in binary32.
 */
private fun calc_scalefac(l3_xmin: FLOAT, bw: Int): Int {
    val c: FLOAT = 5.799142446f // 10 * 10^(2/3) * log10(4/3)
    return 210 + (c * log10f(l3_xmin / bw.toFloat()) - 0.5f).toInt()
}

/** vbrquantize.c: guess_scalefac_x34() */
private fun guess_scalefac_x34(
    l3_xmin: FLOAT,
    bw: Int,
    sf_min: Int,
): Int {
    val guess = calc_scalefac(l3_xmin, bw)
    if (guess < sf_min) return sf_min
    if (guess >= 255) return 255
    return guess
}

/**
 * vbrquantize.c: find_scalefac_x34()
 *
 * The scalefactor search: binary search for the largest step size that still
 * stays inside the allowed distortion.  Uses a generation-stamped scratch cache
 * so each SFB resets in O(1) with zero allocations.
 */
private fun find_scalefac_x34(
    scratch: EncoderScratch,
    xr: FloatArray,
    xrOff: Int,
    xr34: FloatArray,
    xr34Off: Int,
    l3_xmin: FLOAT,
    bw: Int,
    sf_min: Int,
    maxXr34: FLOAT,
): Int {
    val stamp = scratch.vbrNoiseCacheStamp
    val zeroBad = scratch.vbrZeroBad
    zeroBad[0] = -1
    var gen = scratch.vbrNoiseCacheGen + 1
    if (gen == Int.MAX_VALUE || gen <= 0) {
        stamp.fill(0)
        gen = 1
    }
    scratch.vbrNoiseCacheGen = gen

    var sf = 128
    var sf_ok = 255
    var delsf = 128
    var seen_good_one = 0
    for (i in 0 until 8) {
        delsf = delsf shr 1
        if (sf <= sf_min) {
            sf += delsf
        } else {
            val bad = tri_calc_sfb_noise_x34(
                xr, xrOff, xr34, xr34Off, l3_xmin, bw, sf, maxXr34, stamp, gen, zeroBad
            )
            if (bad != 0) {
                // distortion: try a smaller scalefactor
                sf -= delsf
            } else {
                sf_ok = sf
                sf += delsf
                seen_good_one = 1
            }
        }
    }
    // returning a scalefac without distortion, if possible
    if (seen_good_one > 0) {
        sf = sf_ok
    }
    if (sf <= sf_min) {
        sf = sf_min
    }
    return sf
}

// ---------------------------------------------------------------------------
// vbrquantize.c:394-485 -- calc_short_block_vbr_sf / calc_long_block_vbr_sf
// ---------------------------------------------------------------------------

/** vbrquantize.c: block_sf() */
private fun block_sf(
    that: Algo,
    l3_xmin: FloatArray,
    vbrsf: IntArray,
    vbrsfmin: IntArray,
): Int {
    val cod_info = that.cod_info
    val xr = cod_info.xr
    val xr34_orig = that.xr34orig
    val width = cod_info.width
    val energy_above_cutoff = cod_info.energy_above_cutoff
    val max_nonzero_coeff = cod_info.max_nonzero_coeff
    var maxsf = 0
    var sfb = 0
    var m_o = -1
    var j = 0
    var i = 0
    val psymax = cod_info.psymax

    that.mingain_l = 0
    that.mingain_s[0] = 0
    that.mingain_s[1] = 0
    that.mingain_s[2] = 0
    while (j <= max_nonzero_coeff) {
        val w = width[sfb]
        val m = max_nonzero_coeff - j + 1
        var l = w
        if (l > m) {
            l = m
        }
        val max_xr34 = vec_max_c(xr34_orig, j, l)

        val m1 = find_lowest_scalefac(max_xr34)
        vbrsfmin[sfb] = m1
        if (that.mingain_l < m1) {
            that.mingain_l = m1
        }
        if (that.mingain_s[i] < m1) {
            that.mingain_s[i] = m1
        }
        if (++i > 2) {
            i = 0
        }
        val m2: Int
        if (sfb < psymax && w > 2) { // mpeg2.5 at 8 kHz doesn't use all scalefactors, unused have width 2
            if (energy_above_cutoff[sfb] != 0) {
                m2 = if (that.useGuess) {
                    guess_scalefac_x34(l3_xmin[sfb], l, m1)
                } else {
                    find_scalefac_x34(that.gfc.scratch, xr, j, xr34_orig, j, l3_xmin[sfb], l, m1, max_xr34)
                }
                if (maxsf < m2) {
                    maxsf = m2
                }
                if (m_o < m2 && m2 < 255) {
                    m_o = m2
                }
            } else {
                m2 = 255
                maxsf = 255
            }
        } else {
            if (maxsf < m1) {
                maxsf = m1
            }
            m2 = maxsf
        }
        vbrsf[sfb] = m2
        ++sfb
        j += w
    }
    while (sfb < SFBMAX) {
        vbrsf[sfb] = maxsf
        vbrsfmin[sfb] = 0
        ++sfb
    }
    if (m_o > -1) {
        maxsf = m_o
        for (s in 0 until SFBMAX) {
            if (vbrsf[s] == 255) {
                vbrsf[s] = m_o
            }
        }
    }
    return maxsf
}

// ---------------------------------------------------------------------------
// vbrquantize.c:489-565 -- quantize xr34 based on scalefactors
// ---------------------------------------------------------------------------

/** vbrquantize.c: quantize_x34() */
private fun quantize_x34(that: Algo) {
    val cod_info = that.cod_info
    val xr34_orig = that.xr34orig
    val ifqstep = if (cod_info.scalefac_scale == 0) 2 else 4
    val l3 = cod_info.l3_enc
    val scalefac = cod_info.scalefac
    val width = cod_info.width
    val window = cod_info.window
    val sbg = cod_info.subblock_gain
    val preflag = cod_info.preflag != 0
    val gg = cod_info.global_gain
    val adj43 = adj43asmDouble
    val ipow = ipow20
    var l3Off = 0
    var p34 = 0
    var j = 0
    var sfb = 0
    val max_nonzero_coeff = cod_info.max_nonzero_coeff

    while (j <= max_nonzero_coeff) {
        val s = (scalefac[sfb] + (if (preflag) pretab[sfb] else 0)) * ifqstep +
            sbg[window[sfb]] * 8
        // C: uint8_t const sfac = (uint8_t)(cod_info->global_gain - s);
        val sfac = (gg - s) and 0xFF
        val sfpow34 = ipow[sfac]
        val w = width[sfb]
        val m = max_nonzero_coeff - j + 1

        j += w
        ++sfb

        val len = if (w <= m) w else m
        val remaining = len and 0x03
        val p34End = p34 + (len and 3.inv())

        while (p34 < p34End) {
            // k_34_4(): the adj43[] index comes from the first magic rounding.  Under the same
            // `|sfpow34 * xr34_orig| <= IXMAX_VAL = 8206` contract that bounds every adj43asm[]
            // index (PRECALC_SIZE entries; C: assert in k_34_4()), the binary32 sum
            // `p + MAGIC_FLOAT_F` is the one correctly rounded value of the exact real sum
            // `p + 2^23` that the binary64 add plus narrowing produces, so the bits - and with
            // them l3 - are identical (see is_sfb_noise_x34_bad for the full argument).
            val p0 = sfpow34 * xr34_orig[p34]
            val x0 = p0.toDouble() + MAGIC_FLOAT
            val p1 = sfpow34 * xr34_orig[p34 + 1]
            val x1 = p1.toDouble() + MAGIC_FLOAT
            l3[l3Off] = (x0 + adj43[(p0 + MAGIC_FLOAT_F).toRawBits() - MAGIC_INT]).toFloat().toRawBits() - MAGIC_INT
            l3[l3Off + 1] = (x1 + adj43[(p1 + MAGIC_FLOAT_F).toRawBits() - MAGIC_INT]).toFloat().toRawBits() - MAGIC_INT

            val p2 = sfpow34 * xr34_orig[p34 + 2]
            val x2 = p2.toDouble() + MAGIC_FLOAT
            val p3 = sfpow34 * xr34_orig[p34 + 3]
            val x3 = p3.toDouble() + MAGIC_FLOAT
            l3[l3Off + 2] = (x2 + adj43[(p2 + MAGIC_FLOAT_F).toRawBits() - MAGIC_INT]).toFloat().toRawBits() - MAGIC_INT
            l3[l3Off + 3] = (x3 + adj43[(p3 + MAGIC_FLOAT_F).toRawBits() - MAGIC_INT]).toFloat().toRawBits() - MAGIC_INT

            l3Off += 4
            p34 += 4
        }
        if (remaining != 0) {
            if (remaining >= 1) {
                val p0 = sfpow34 * xr34_orig[p34]
                val x0 = p0.toDouble() + MAGIC_FLOAT
                l3[l3Off] = (x0 + adj43[(p0 + MAGIC_FLOAT_F).toRawBits() - MAGIC_INT]).toFloat().toRawBits() - MAGIC_INT
            }
            if (remaining >= 2) {
                val p1 = sfpow34 * xr34_orig[p34 + 1]
                val x1 = p1.toDouble() + MAGIC_FLOAT
                l3[l3Off + 1] = (x1 + adj43[(p1 + MAGIC_FLOAT_F).toRawBits() - MAGIC_INT]).toFloat().toRawBits() - MAGIC_INT
            }
            if (remaining == 3) {
                val p2 = sfpow34 * xr34_orig[p34 + 2]
                val x2 = p2.toDouble() + MAGIC_FLOAT
                l3[l3Off + 2] = (x2 + adj43[(p2 + MAGIC_FLOAT_F).toRawBits() - MAGIC_INT]).toFloat().toRawBits() - MAGIC_INT
            }
            l3Off += remaining
            p34 += remaining
        }
    }
}

// ---------------------------------------------------------------------------
// vbrquantize.c:595-677 -- set_subblock_gain()
// ---------------------------------------------------------------------------

/** vbrquantize.c: set_subblock_gain() */
private fun set_subblock_gain(cod_info: GrInfo, mingain_s: IntArray, sf: IntArray) {
    val maxrange1 = 15
    val maxrange2 = 7
    val ifqstepShift = if (cod_info.scalefac_scale == 0) 1 else 2
    val sbg = cod_info.subblock_gain
    val psymax = cod_info.psymax
    var psydiv = 18
    var min_sbg = 7

    if (psydiv > psymax) {
        psydiv = psymax
    }
    for (i in 0 until 3) {
        var maxsf1 = 0
        var maxsf2 = 0
        var minsf = 1000
        // see if we should use subblock gain
        var sfb = i
        while (sfb < psydiv) { // part 1
            val v = -sf[sfb]
            if (maxsf1 < v) {
                maxsf1 = v
            }
            if (minsf > v) {
                minsf = v
            }
            sfb += 3
        }
        while (sfb < SFBMAX) { // part 2
            val v = -sf[sfb]
            if (maxsf2 < v) {
                maxsf2 = v
            }
            if (minsf > v) {
                minsf = v
            }
            sfb += 3
        }

        // boost subblock gain as little as possible so we can reach maxsf1
        // with scalefactors: 8*sbg >= maxsf1
        run {
            val m1 = maxsf1 - (maxrange1 shl ifqstepShift)
            val m2 = maxsf2 - (maxrange2 shl ifqstepShift)
            maxsf1 = Max(m1, m2)
        }
        if (minsf > 0) {
            sbg[i] = minsf shr 3
        } else {
            sbg[i] = 0
        }
        if (maxsf1 > 0) {
            val m1 = sbg[i]
            val m2 = (maxsf1 + 7) shr 3
            sbg[i] = Max(m1, m2)
        }
        if (sbg[i] > 0 && mingain_s[i] > (cod_info.global_gain - sbg[i] * 8)) {
            sbg[i] = (cod_info.global_gain - mingain_s[i]) shr 3
        }
        if (sbg[i] > 7) {
            sbg[i] = 7
        }
        if (min_sbg > sbg[i]) {
            min_sbg = sbg[i]
        }
    }
    val sbg0 = sbg[0] * 8
    val sbg1 = sbg[1] * 8
    val sbg2 = sbg[2] * 8
    var sfb = 0
    while (sfb < SFBMAX) {
        sf[sfb + 0] += sbg0
        sf[sfb + 1] += sbg1
        sf[sfb + 2] += sbg2
        sfb += 3
    }
    if (min_sbg > 0) {
        for (i in 0 until 3) {
            sbg[i] -= min_sbg
        }
        cod_info.global_gain -= min_sbg * 8
    }
}

// ---------------------------------------------------------------------------
// vbrquantize.c:681-728 -- set_scalefacs()
// ---------------------------------------------------------------------------

/** vbrquantize.c: set_scalefacs() */
private fun set_scalefacs(cod_info: GrInfo, vbrsfmin: IntArray, sf: IntArray, max_range: IntArray) {
    val ifqstep = if (cod_info.scalefac_scale == 0) 2 else 4
    val ifqstepShift = if (cod_info.scalefac_scale == 0) 1 else 2
    val scalefac = cod_info.scalefac
    val sfbmax = cod_info.sfbmax
    var sfb: Int
    val sbg = cod_info.subblock_gain
    val window = cod_info.window
    val preflag = cod_info.preflag

    if (preflag != 0) {
        sfb = 11
        while (sfb < sfbmax) {
            sf[sfb] += pretab[sfb] * ifqstep
            ++sfb
        }
    }
    sfb = 0
    while (sfb < sfbmax) {
        val gain = cod_info.global_gain - (sbg[window[sfb]] * 8) -
            ((if (preflag != 0) pretab[sfb] else 0) * ifqstep)

        if (sf[sfb] < 0) {
            val m = gain - vbrsfmin[sfb]
            // ifqstep*scalefac >= -sf[sfb], so round UP
            scalefac[sfb] = (ifqstep - 1 - sf[sfb]) shr ifqstepShift

            if (scalefac[sfb] > max_range[sfb]) {
                scalefac[sfb] = max_range[sfb]
            }
            if (scalefac[sfb] > 0 && (scalefac[sfb] shl ifqstepShift) > m) {
                scalefac[sfb] = m shr ifqstepShift
            }
        } else {
            scalefac[sfb] = 0
        }
        ++sfb
    }
    while (sfb < SFBMAX) {
        scalefac[sfb] = 0 // sfb21
        ++sfb
    }
}

// ---------------------------------------------------------------------------
// vbrquantize.c:769-837 -- short_block_constrain()
// ---------------------------------------------------------------------------

/** vbrquantize.c: short_block_constrain() */
private fun short_block_constrain(that: Algo, vbrsf: IntArray, vbrsfmin: IntArray, vbrmaxIn: Int) {
    val cod_info = that.cod_info
    val cfg = that.gfc.cfg
    val maxminsfb = that.mingain_l
    var mover: Int
    var maxover0 = 0
    var maxover1 = 0
    var delta = 0
    var v: Int
    var v0: Int
    var v1: Int
    var sfb: Int
    val psymax = cod_info.psymax
    var vbrmax = vbrmaxIn

    sfb = 0
    while (sfb < psymax) {
        v = vbrmax - vbrsf[sfb]
        if (delta < v) {
            delta = v
        }
        v0 = v - (4 * 14 + 2 * max_range_short[sfb])
        v1 = v - (4 * 14 + 4 * max_range_short[sfb])
        if (maxover0 < v0) {
            maxover0 = v0
        }
        if (maxover1 < v1) {
            maxover1 = v1
        }
        ++sfb
    }
    if (cfg.noise_shaping == 2) {
        // allow scalefac_scale=1
        mover = Min(maxover0, maxover1)
    } else {
        mover = maxover0
    }
    if (delta > mover) {
        delta = mover
    }
    vbrmax -= delta
    maxover0 -= mover
    maxover1 -= mover

    if (maxover0 == 0) {
        cod_info.scalefac_scale = 0
    } else if (maxover1 == 0) {
        cod_info.scalefac_scale = 1
    }
    if (vbrmax < maxminsfb) {
        vbrmax = maxminsfb
    }
    cod_info.global_gain = vbrmax

    if (cod_info.global_gain < 0) {
        cod_info.global_gain = 0
    } else if (cod_info.global_gain > 255) {
        cod_info.global_gain = 255
    }
    run {
        val sf_temp = that.gfc.scratch.vbrSfTemp
        sfb = 0
        while (sfb < SFBMAX) {
            sf_temp[sfb] = vbrsf[sfb] - vbrmax
            ++sfb
        }
        set_subblock_gain(cod_info, that.mingain_s, sf_temp)
        set_scalefacs(cod_info, vbrsfmin, sf_temp, max_range_short)
    }
}

// ---------------------------------------------------------------------------
// vbrquantize.c:847-980 -- long_block_constrain()
// ---------------------------------------------------------------------------

/** vbrquantize.c: long_block_constrain() */
private fun long_block_constrain(that: Algo, vbrsf: IntArray, vbrsfmin: IntArray, vbrmaxIn: Int) {
    val cod_info = that.cod_info
    val cfg = that.gfc.cfg
    var max_rangep: IntArray
    val maxminsfb = that.mingain_l
    var sfb: Int
    var maxover0: Int
    var maxover1: Int
    var maxover0p: Int
    var maxover1p: Int
    var mover: Int
    var delta = 0
    var v: Int
    var v0: Int
    var v1: Int
    var v0p: Int
    var v1p: Int
    var vm0p = 1
    var vm1p = 1
    val psymax = cod_info.psymax
    var vbrmax = vbrmaxIn

    max_rangep = if (cfg.mode_gr == 2) max_range_long else max_range_long_lsf_pretab

    maxover0 = 0
    maxover1 = 0
    maxover0p = 0 // pretab
    maxover1p = 0 // pretab

    sfb = 0
    while (sfb < psymax) {
        v = vbrmax - vbrsf[sfb]
        if (delta < v) {
            delta = v
        }
        v0 = v - 2 * max_range_long[sfb]
        v1 = v - 4 * max_range_long[sfb]
        v0p = v - 2 * (max_rangep[sfb] + pretab[sfb])
        v1p = v - 4 * (max_rangep[sfb] + pretab[sfb])
        if (maxover0 < v0) {
            maxover0 = v0
        }
        if (maxover1 < v1) {
            maxover1 = v1
        }
        if (maxover0p < v0p) {
            maxover0p = v0p
        }
        if (maxover1p < v1p) {
            maxover1p = v1p
        }
        ++sfb
    }
    if (vm0p == 1) {
        var gain = vbrmax - maxover0p
        if (gain < maxminsfb) {
            gain = maxminsfb
        }
        sfb = 0
        while (sfb < psymax) {
            val a = (gain - vbrsfmin[sfb]) - 2 * pretab[sfb]
            if (a <= 0) {
                vm0p = 0
                vm1p = 0
                break
            }
            ++sfb
        }
    }
    if (vm1p == 1) {
        var gain = vbrmax - maxover1p
        if (gain < maxminsfb) {
            gain = maxminsfb
        }
        sfb = 0
        while (sfb < psymax) {
            val b = (gain - vbrsfmin[sfb]) - 4 * pretab[sfb]
            if (b <= 0) {
                vm1p = 0
                break
            }
            ++sfb
        }
    }
    if (vm0p == 0) {
        maxover0p = maxover0
    }
    if (vm1p == 0) {
        maxover1p = maxover1
    }
    if (cfg.noise_shaping != 2) {
        maxover1 = maxover0
        maxover1p = maxover0p
    }
    mover = Min(maxover0, maxover0p)
    mover = Min(mover, maxover1)
    mover = Min(mover, maxover1p)

    if (delta > mover) {
        delta = mover
    }
    vbrmax -= delta
    if (vbrmax < maxminsfb) {
        vbrmax = maxminsfb
    }
    maxover0 -= mover
    maxover0p -= mover
    maxover1 -= mover
    maxover1p -= mover

    if (maxover0 == 0) {
        cod_info.scalefac_scale = 0
        cod_info.preflag = 0
        max_rangep = max_range_long
    } else if (maxover0p == 0) {
        cod_info.scalefac_scale = 0
        cod_info.preflag = 1
    } else if (maxover1 == 0) {
        cod_info.scalefac_scale = 1
        cod_info.preflag = 0
        max_rangep = max_range_long
    } else if (maxover1p == 0) {
        cod_info.scalefac_scale = 1
        cod_info.preflag = 1
    }
    // else: C does `assert(0); /* this should not happen */`, a no-op in the
    // release build this port targets.
    cod_info.global_gain = vbrmax
    if (cod_info.global_gain < 0) {
        cod_info.global_gain = 0
    } else if (cod_info.global_gain > 255) {
        cod_info.global_gain = 255
    }
    run {
        val sf_temp = that.gfc.scratch.vbrSfTemp
        sfb = 0
        while (sfb < SFBMAX) {
            sf_temp[sfb] = vbrsf[sfb] - vbrmax
            ++sfb
        }
        set_scalefacs(cod_info, vbrsfmin, sf_temp, max_rangep)
    }
}

// ---------------------------------------------------------------------------
// vbrquantize.c:984-1005 -- bit counting
// ---------------------------------------------------------------------------

/** vbrquantize.c: bitcount() */
private fun bitcount(that: Algo) {
    val rc = scale_bitcount(that.gfc, that.cod_info)

    if (rc == 0) {
        return
    }
    // C: ERRORF(...); exit(-1);  -- "this should not happen due to the way the
    // scalefactors are selected"
    val msg = "INTERNAL ERROR IN VBR NEW CODE (986), please send bug report\n"
    ERRORF(that.gfc, msg)
    throw IllegalStateException(msg)
}

/** vbrquantize.c: quantizeAndCountBits() */
private fun quantizeAndCountBits(that: Algo): Int {
    quantize_x34(that)
    that.cod_info.part2_3_length = noquant_count_bits(that.gfc, that.cod_info, null)
    return that.cod_info.part2_3_length
}

// ---------------------------------------------------------------------------
// vbrquantize.c:1011-1090 -- global step size search
// ---------------------------------------------------------------------------

/** vbrquantize.c: tryGlobalStepsize() */
private fun tryGlobalStepsize(that: Algo, sfwork: IntArray, vbrsfmin: IntArray, delta: Int): Int {
    val xrpow_max = that.cod_info.xrpow_max
    val sftemp = IntArray(SFBMAX)
    var gain: Int
    var vbrmax = 0
    for (i in 0 until SFBMAX) {
        gain = sfwork[i] + delta
        if (gain < vbrsfmin[i]) {
            gain = vbrsfmin[i]
        }
        if (gain > 255) {
            gain = 255
        }
        if (vbrmax < gain) {
            vbrmax = gain
        }
        sftemp[i] = gain
    }
    that.callAlloc(sftemp, vbrsfmin, vbrmax)
    bitcount(that)
    val nbits = quantizeAndCountBits(that)
    that.cod_info.xrpow_max = xrpow_max
    return nbits
}

/** vbrquantize.c: searchGlobalStepsizeMax() */
private fun searchGlobalStepsizeMax(that: Algo, sfwork: IntArray, vbrsfmin: IntArray, target: Int) {
    val cod_info = that.cod_info
    val gain = cod_info.global_gain
    var curr = gain
    var gain_ok = 1024
    var nbits = LARGE_BITS
    var l = gain
    var r = 512

    while (l <= r) {
        curr = (l + r) shr 1
        nbits = tryGlobalStepsize(that, sfwork, vbrsfmin, curr - gain)
        if (nbits == 0 || (nbits + cod_info.part2_length) < target) {
            r = curr - 1
            gain_ok = curr
        } else {
            l = curr + 1
            if (gain_ok == 1024) {
                gain_ok = curr
            }
        }
    }
    if (gain_ok != curr) {
        curr = gain_ok
        // C: nbits = tryGlobalStepsize(...); the value is never read again
        tryGlobalStepsize(that, sfwork, vbrsfmin, curr - gain)
    }
}

// ---------------------------------------------------------------------------
// vbrquantize.c:1074-1151 -- distribution flattening helpers
// ---------------------------------------------------------------------------

/** vbrquantize.c: sfDepth() */
private fun sfDepth(sfwork: IntArray): Int {
    var m = 0
    var i = 0
    var j = SFBMAX
    while (j > 0) {
        val di = 255 - sfwork[i]
        if (m < di) {
            m = di
        }
        --j
        ++i
    }
    return m
}

/** vbrquantize.c: cutDistribution() -- `sf_out` may alias `sfwork`. */
private fun cutDistribution(sfwork: IntArray, sf_out: IntArray, cut: Int) {
    var i = 0
    var j = SFBMAX
    while (j > 0) {
        val x = sfwork[i]
        sf_out[i] = if (x < cut) x else cut
        --j
        ++i
    }
}

/** vbrquantize.c: flattenDistribution() */
private fun flattenDistribution(sfwork: IntArray, sf_out: IntArray, dm: Int, k: Int, p: Int): Int {
    var x: Int
    var sfmax = 0
    var i = 0
    var j = SFBMAX
    if (dm > 0) {
        while (j > 0) {
            val di = p - sfwork[i]
            x = sfwork[i] + (k * di) / dm
            if (x < 0) {
                x = 0
            } else if (x > 255) {
                x = 255
            }
            sf_out[i] = x
            if (sfmax < x) {
                sfmax = x
            }
            --j
            ++i
        }
    } else {
        while (j > 0) {
            x = sfwork[i]
            sf_out[i] = x
            if (sfmax < x) {
                sfmax = x
            }
            --j
            ++i
        }
    }
    return sfmax
}

/** vbrquantize.c: tryThatOne() */
private fun tryThatOne(that: Algo, sftemp: IntArray, vbrsfmin: IntArray, vbrmax: Int): Int {
    val xrpow_max = that.cod_info.xrpow_max
    @Suppress("UNUSED_VALUE")
    var nbits = LARGE_BITS
    that.callAlloc(sftemp, vbrsfmin, vbrmax)
    bitcount(that)
    nbits = quantizeAndCountBits(that)
    nbits += that.cod_info.part2_length
    that.cod_info.xrpow_max = xrpow_max
    return nbits
}

/** vbrquantize.c: outOfBitsStrategy() */
@Suppress("UNUSED_VALUE")
private fun outOfBitsStrategy(that: Algo, sfwork: IntArray, vbrsfmin: IntArray, target: Int) {
    val wrk = that.gfc.scratch.vbrWrk
    val dm = sfDepth(sfwork)
    val p = that.cod_info.global_gain
    var nbits: Int

    // PART 1
    run {
        var bi = dm / 2
        var bi_ok = -1
        var bu = 0
        var bo = dm
        while (true) {
            val sfmax = flattenDistribution(sfwork, wrk, dm, bi, p)
            nbits = tryThatOne(that, wrk, vbrsfmin, sfmax)
            if (nbits <= target) {
                bi_ok = bi
                bo = bi - 1
            } else {
                bu = bi + 1
            }
            if (bu <= bo) {
                bi = (bu + bo) / 2
            } else {
                break
            }
        }
        if (bi_ok >= 0) {
            if (bi != bi_ok) {
                val sfmax = flattenDistribution(sfwork, wrk, dm, bi_ok, p)
                nbits = tryThatOne(that, wrk, vbrsfmin, sfmax)
            }
            return
        }
    }

    // PART 2
    run {
        var bi = (255 + p) / 2
        var bi_ok = -1
        var bu = p
        var bo = 255
        while (true) {
            val sfmax = flattenDistribution(sfwork, wrk, dm, dm, bi)
            nbits = tryThatOne(that, wrk, vbrsfmin, sfmax)
            if (nbits <= target) {
                bi_ok = bi
                bo = bi - 1
            } else {
                bu = bi + 1
            }
            if (bu <= bo) {
                bi = (bu + bo) / 2
            } else {
                break
            }
        }
        if (bi_ok >= 0) {
            if (bi != bi_ok) {
                val sfmax = flattenDistribution(sfwork, wrk, dm, dm, bi_ok)
                nbits = tryThatOne(that, wrk, vbrsfmin, sfmax)
            }
            return
        }
    }

    // fall back to old code, likely to be never called
    searchGlobalStepsizeMax(that, wrk, vbrsfmin, target)
}

// ---------------------------------------------------------------------------
// vbrquantize.c:1231-1249 -- reduce_bit_usage()
// ---------------------------------------------------------------------------

/** vbrquantize.c: reduce_bit_usage() */
private fun reduce_bit_usage(gfc: LameInternalFlags, gr: Int, ch: Int): Int {
    val cfg = gfc.cfg
    val cod_info = gfc.l3_side.tt[gr][ch]
    // try some better scalefac storage
    best_scalefac_store(gfc, gr, ch, gfc.l3_side)

    // best huffman_divide may save some bits too
    if (cfg.use_best_huffman == 1) {
        best_huffman_divide(gfc, cod_info)
    }
    return cod_info.part2_3_length + cod_info.part2_length
}

// ---------------------------------------------------------------------------
// vbrquantize.c:1254-1580 -- VBR_encode_frame()
// ---------------------------------------------------------------------------

/**
 * vbrquantize.c: VBR_encode_frame() -- quantise a whole frame (all granules and
 * channels) so that it fits into `max_bits`, then distribute the available bits
 * among granule/channel if the "encode as is" attempt overflows.
 */
fun VBR_encode_frame(
    gfc: LameInternalFlags,
    xr34orig: Array<Array<FloatArray>>, // [2][2][576]
    l3_xmin: Array<Array<FloatArray>>, // [2][2][SFBMAX]
    max_bits: Array<IntArray>, // [2][2]
): Int {
    val cfg = gfc.cfg
    val sc = gfc.scratch
    val sfwork_ = sc.vbrSfwork
    val vbrsfmin_ = sc.vbrSfmin
    val that_ = sc.vbrAlgos
    val ngr = cfg.mode_gr
    val nch = cfg.channels_out
    val max_nbits_ch = sc.vbrMaxNbitsCh
    val max_nbits_gr = sc.vbrMaxNbitsGr
    var max_nbits_fr = 0
    val use_nbits_ch = sc.vbrUseNbitsCh
    val use_nbits_gr = sc.vbrUseNbitsGr
    var use_nbits_fr = MAX_BITS_PER_GRANULE + MAX_BITS_PER_GRANULE
    var ok: Int
    var sum_fr: Int
    val useGuess = cfg.full_outer_loop < 0

    // set up some encoding parameters
    for (gr in 0 until ngr) {
        max_nbits_gr[gr] = 0
        for (ch in 0 until nch) {
            max_nbits_ch[gr][ch] = max_bits[gr][ch]
            use_nbits_ch[gr][ch] = 0
            max_nbits_gr[gr] += max_bits[gr][ch]
            max_nbits_fr += max_bits[gr][ch]
            val gi = gfc.l3_side.tt[gr][ch]
            val existing = that_[gr][ch]
            if (existing != null) {
                existing.isShort = gi.block_type == SHORT_TYPE
                existing.useGuess = useGuess
                existing.xr34orig = xr34orig[gr][ch]
                existing.cod_info = gi
                existing.mingain_l = 0
                existing.mingain_s[0] = 0
                existing.mingain_s[1] = 0
                existing.mingain_s[2] = 0
            } else {
                that_[gr][ch] = Algo(
                    isShort = gi.block_type == SHORT_TYPE,
                    useGuess = useGuess,
                    xr34orig = xr34orig[gr][ch],
                    gfc = gfc,
                    cod_info = gi,
                )
            }
        } // for ch
    }
    // searches scalefactors
    for (gr in 0 until ngr) {
        for (ch in 0 until nch) {
            if (max_bits[gr][ch] > 0) {
                val that = that_[gr][ch]!!
                val sfwork = sfwork_[gr][ch]
                val vbrsfmin = vbrsfmin_[gr][ch]

                val vbrmax = block_sf(that, l3_xmin[gr][ch], sfwork, vbrsfmin)
                that.callAlloc(sfwork, vbrsfmin, vbrmax)
                bitcount(that)
            } else {
                // xr contains no energy; l3_enc, our encoding data, will be
                // quantized to zero; continue with next channel
            }
        } // for ch
    }
    // encode 'as is'
    use_nbits_fr = 0
    for (gr in 0 until ngr) {
        use_nbits_gr[gr] = 0
        for (ch in 0 until nch) {
            val that = that_[gr][ch]!!
            if (max_bits[gr][ch] > 0) {
                that.cod_info.l3_enc.fill(0)
                quantizeAndCountBits(that)
            } else {
                // xr contains no energy; l3_enc, our encoding data, will be
                // quantized to zero; continue with next channel
            }
            use_nbits_ch[gr][ch] = reduce_bit_usage(gfc, gr, ch)
            use_nbits_gr[gr] += use_nbits_ch[gr][ch]
        } // for ch
        use_nbits_fr += use_nbits_gr[gr]
    }

    // check bit constrains
    if (use_nbits_fr <= max_nbits_fr) {
        ok = 1
        for (gr in 0 until ngr) {
            if (use_nbits_gr[gr] > MAX_BITS_PER_GRANULE) {
                // violates the rule that every granule has to use no more
                // bits than MAX_BITS_PER_GRANULE
                ok = 0
            }
            for (ch in 0 until nch) {
                if (use_nbits_ch[gr][ch] > MAX_BITS_PER_CHANNEL) {
                    // violates the rule that every gr_ch has to use no more
                    // bits than MAX_BITS_PER_CHANNEL.  This isn't explicitly
                    // stated in the ISO docs, but the part2_3_length field has
                    // only 12 bits, that makes it up to a maximum size of
                    // 4095 bits!!!
                    ok = 0
                }
            }
        }
        if (ok != 0) {
            return use_nbits_fr
        }
    }

    // OK, we are in trouble and have to define how many bits are
    // to be used for each granule
    run {
        ok = 1
        sum_fr = 0

        for (gr in 0 until ngr) {
            max_nbits_gr[gr] = 0
            for (ch in 0 until nch) {
                if (use_nbits_ch[gr][ch] > MAX_BITS_PER_CHANNEL) {
                    max_nbits_ch[gr][ch] = MAX_BITS_PER_CHANNEL
                } else {
                    max_nbits_ch[gr][ch] = use_nbits_ch[gr][ch]
                }
                max_nbits_gr[gr] += max_nbits_ch[gr][ch]
            }
            if (max_nbits_gr[gr] > MAX_BITS_PER_GRANULE) {
                val f = FloatArray(2)
                var s = 0.0f
                for (ch in 0 until nch) {
                    if (max_nbits_ch[gr][ch] > 0) {
                        // C: f[ch] = sqrt(sqrt(max_nbits_ch[gr][ch]));
                        // int -> double, both sqrts in binary64, narrowed on store
                        f[ch] = sqrt(sqrt(max_nbits_ch[gr][ch].toDouble())).toFloat()
                        s += f[ch]
                    } else {
                        f[ch] = 0.0f
                    }
                }
                for (ch in 0 until nch) {
                    if (s > 0) {
                        max_nbits_ch[gr][ch] = (MAX_BITS_PER_GRANULE * f[ch] / s).toInt()
                    } else {
                        max_nbits_ch[gr][ch] = 0
                    }
                }
                if (nch > 1) {
                    if (max_nbits_ch[gr][0] > use_nbits_ch[gr][0] + 32) {
                        max_nbits_ch[gr][1] += max_nbits_ch[gr][0]
                        max_nbits_ch[gr][1] -= use_nbits_ch[gr][0] + 32
                        max_nbits_ch[gr][0] = use_nbits_ch[gr][0] + 32
                    }
                    if (max_nbits_ch[gr][1] > use_nbits_ch[gr][1] + 32) {
                        max_nbits_ch[gr][0] += max_nbits_ch[gr][1]
                        max_nbits_ch[gr][0] -= use_nbits_ch[gr][1] + 32
                        max_nbits_ch[gr][1] = use_nbits_ch[gr][1] + 32
                    }
                    if (max_nbits_ch[gr][0] > MAX_BITS_PER_CHANNEL) {
                        max_nbits_ch[gr][0] = MAX_BITS_PER_CHANNEL
                    }
                    if (max_nbits_ch[gr][1] > MAX_BITS_PER_CHANNEL) {
                        max_nbits_ch[gr][1] = MAX_BITS_PER_CHANNEL
                    }
                }
                max_nbits_gr[gr] = 0
                for (ch in 0 until nch) {
                    max_nbits_gr[gr] += max_nbits_ch[gr][ch]
                }
            }
            sum_fr += max_nbits_gr[gr]
        }
        if (sum_fr > max_nbits_fr) {
            run {
                val f = FloatArray(2)
                var s = 0.0f
                for (gr in 0 until ngr) {
                    if (max_nbits_gr[gr] > 0) {
                        // C: f[gr] = sqrt(max_nbits_gr[gr]); -- one sqrt
                        f[gr] = sqrt(max_nbits_gr[gr].toDouble()).toFloat()
                        s += f[gr]
                    } else {
                        f[gr] = 0.0f
                    }
                }
                for (gr in 0 until ngr) {
                    if (s > 0) {
                        max_nbits_gr[gr] = (max_nbits_fr * f[gr] / s).toInt()
                    } else {
                        max_nbits_gr[gr] = 0
                    }
                }
            }
            if (ngr > 1) {
                if (max_nbits_gr[0] > use_nbits_gr[0] + 125) {
                    max_nbits_gr[1] += max_nbits_gr[0]
                    max_nbits_gr[1] -= use_nbits_gr[0] + 125
                    max_nbits_gr[0] = use_nbits_gr[0] + 125
                }
                if (max_nbits_gr[1] > use_nbits_gr[1] + 125) {
                    max_nbits_gr[0] += max_nbits_gr[1]
                    max_nbits_gr[0] -= use_nbits_gr[1] + 125
                    max_nbits_gr[1] = use_nbits_gr[1] + 125
                }
                for (gr in 0 until ngr) {
                    if (max_nbits_gr[gr] > MAX_BITS_PER_GRANULE) {
                        max_nbits_gr[gr] = MAX_BITS_PER_GRANULE
                    }
                }
            }
            for (gr in 0 until ngr) {
                val f = FloatArray(2)
                var s = 0.0f
                for (ch in 0 until nch) {
                    if (max_nbits_ch[gr][ch] > 0) {
                        // C: f[ch] = sqrt(max_nbits_ch[gr][ch]); -- one sqrt
                        f[ch] = sqrt(max_nbits_ch[gr][ch].toDouble()).toFloat()
                        s += f[ch]
                    } else {
                        f[ch] = 0.0f
                    }
                }
                for (ch in 0 until nch) {
                    if (s > 0) {
                        max_nbits_ch[gr][ch] = (max_nbits_gr[gr] * f[ch] / s).toInt()
                    } else {
                        max_nbits_ch[gr][ch] = 0
                    }
                }
                if (nch > 1) {
                    if (max_nbits_ch[gr][0] > use_nbits_ch[gr][0] + 32) {
                        max_nbits_ch[gr][1] += max_nbits_ch[gr][0]
                        max_nbits_ch[gr][1] -= use_nbits_ch[gr][0] + 32
                        max_nbits_ch[gr][0] = use_nbits_ch[gr][0] + 32
                    }
                    if (max_nbits_ch[gr][1] > use_nbits_ch[gr][1] + 32) {
                        max_nbits_ch[gr][0] += max_nbits_ch[gr][1]
                        max_nbits_ch[gr][0] -= use_nbits_ch[gr][1] + 32
                        max_nbits_ch[gr][1] = use_nbits_ch[gr][1] + 32
                    }
                    for (ch in 0 until nch) {
                        if (max_nbits_ch[gr][ch] > MAX_BITS_PER_CHANNEL) {
                            max_nbits_ch[gr][ch] = MAX_BITS_PER_CHANNEL
                        }
                    }
                }
            }
        }
        // sanity check
        sum_fr = 0
        for (gr in 0 until ngr) {
            var sum_gr = 0
            for (ch in 0 until nch) {
                sum_gr += max_nbits_ch[gr][ch]
                if (max_nbits_ch[gr][ch] > MAX_BITS_PER_CHANNEL) {
                    ok = 0
                }
            }
            sum_fr += sum_gr
            if (sum_gr > MAX_BITS_PER_GRANULE) {
                ok = 0
            }
        }
        if (sum_fr > max_nbits_fr) {
            ok = 0
        }
        if (ok == 0) {
            // we must have done something wrong, fallback to 'on_pe' based constrain
            for (gr in 0 until ngr) {
                for (ch in 0 until nch) {
                    max_nbits_ch[gr][ch] = max_bits[gr][ch]
                }
            }
        }
    }

    // we already called the 'best_scalefac_store' function, so we need to reset
    // some variables before we can do it again.
    for (ch in 0 until nch) {
        gfc.l3_side.scfsi[ch][0] = 0
        gfc.l3_side.scfsi[ch][1] = 0
        gfc.l3_side.scfsi[ch][2] = 0
        gfc.l3_side.scfsi[ch][3] = 0
    }
    for (gr in 0 until ngr) {
        for (ch in 0 until nch) {
            gfc.l3_side.tt[gr][ch].scalefac_compress = 0
        }
    }

    // alter our encoded data, until it fits into the target bitrate
    use_nbits_fr = 0
    for (gr in 0 until ngr) {
        use_nbits_gr[gr] = 0
        for (ch in 0 until nch) {
            val that = that_[gr][ch]!!
            use_nbits_ch[gr][ch] = 0
            if (max_bits[gr][ch] > 0) {
                val sfwork = sfwork_[gr][ch]
                val vbrsfmin = vbrsfmin_[gr][ch]
                cutDistribution(sfwork, sfwork, that.cod_info.global_gain)
                outOfBitsStrategy(that, sfwork, vbrsfmin, max_nbits_ch[gr][ch])
            }
            use_nbits_ch[gr][ch] = reduce_bit_usage(gfc, gr, ch)
            use_nbits_gr[gr] += use_nbits_ch[gr][ch]
        } // for ch
        use_nbits_fr += use_nbits_gr[gr]
    }

    // check bit constrains, but it should always be ok, iff there are no bugs ;-)
    if (use_nbits_fr <= max_nbits_fr) {
        return use_nbits_fr
    }

    val msg = "INTERNAL ERROR IN VBR NEW CODE (1313), please send bug report\n" +
        "maxbits=$max_nbits_fr usedbits=$use_nbits_fr\n"
    ERRORF(gfc, msg)
    throw IllegalStateException(msg)
}
