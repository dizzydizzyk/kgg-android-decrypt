package lame

/*
 * takehiro.c -- non-linear quantisation of xr, Huffman bit counting, region
 * layout and scalefactor bit accounting.
 *
 * Ported 1:1 from LAME 3.100 libmp3lame/takehiro.c with the
 * TAKEHIRO_IEEE754_HACK branch (the one the reference build uses).
 *
 * Numeric note: `double x0 = istep * xp[0];` in C multiplies two FLOATs in
 * binary32 and *then* widens, so the Kotlin code says
 * `(istep * xp[o]).toDouble()`.  Doing the multiply in binary64 would change
 * the value the magic-number trick sees.
 */

private const val MAGIC_FLOAT = 65536.0 * 128.0
private const val MAGIC_FLOAT_F = 8388608.0f // the same 2^23, kept in binary32 (exact)
private const val MAGIC_INT = 0x4b000000
private const val LARGE_BITS = 100000

// takehiro.c: subdv_table[23] -- region layout hints per number of bands
internal val subdv_table: Array<IntArray> = arrayOf(
    intArrayOf(0, 0), // 0 bands
    intArrayOf(0, 0), // 1 bands
    intArrayOf(0, 0), // 2 bands
    intArrayOf(0, 0), // 3 bands
    intArrayOf(0, 0), // 4 bands
    intArrayOf(0, 1), // 5 bands
    intArrayOf(1, 1), // 6 bands
    intArrayOf(1, 1), // 7 bands
    intArrayOf(1, 2), // 8 bands
    intArrayOf(2, 2), // 9 bands
    intArrayOf(2, 3), // 10 bands
    intArrayOf(2, 3), // 11 bands
    intArrayOf(3, 4), // 12 bands
    intArrayOf(3, 4), // 13 bands
    intArrayOf(3, 4), // 14 bands
    intArrayOf(4, 5), // 15 bands
    intArrayOf(4, 5), // 16 bands
    intArrayOf(4, 6), // 17 bands
    intArrayOf(5, 6), // 18 bands
    intArrayOf(5, 6), // 19 bands
    intArrayOf(5, 7), // 20 bands
    intArrayOf(6, 7), // 21 bands
    intArrayOf(6, 7), // 22 bands
)

private val huf_tbl_noESC = intArrayOf(1, 2, 5, 7, 7, 10, 10, 13, 13, 13, 13, 13, 13, 13, 13)

private val slen1_n = intArrayOf(1, 1, 1, 1, 8, 2, 2, 2, 4, 4, 4, 8, 8, 8, 16, 16)
private val slen2_n = intArrayOf(1, 2, 4, 8, 1, 2, 4, 8, 2, 4, 8, 2, 4, 8, 4, 8)

/** 18*slen1_tab[i] + 18*slen2_tab[i] */
private val scale_short = intArrayOf(
    0, 18, 36, 54, 54, 36, 54, 72, 54, 72, 90, 72, 90, 108, 108, 126
)

/** 17*slen1_tab[i] + 18*slen2_tab[i] */
private val scale_mixed = intArrayOf(
    0, 18, 36, 54, 51, 35, 53, 71, 52, 70, 88, 69, 87, 105, 104, 122
)

/** 11*slen1_tab[i] + 10*slen2_tab[i] */
private val scale_long = intArrayOf(
    0, 10, 20, 30, 33, 21, 31, 41, 32, 42, 52, 43, 53, 63, 64, 74
)

private val max_range_sfac_tab: Array<IntArray> = arrayOf(
    intArrayOf(15, 15, 7, 7),
    intArrayOf(15, 15, 7, 0),
    intArrayOf(7, 3, 0, 0),
    intArrayOf(15, 31, 31, 0),
    intArrayOf(7, 7, 7, 0),
    intArrayOf(3, 3, 0, 0),
)

private val mpeg2_log2tab = intArrayOf(0, 1, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 4, 4, 4, 4)

// Compact 32-bit views of Tables.kt's uint32 tables (halves L1 cache footprint)
private val largetblInt = IntArray(largetbl.size) { largetbl[it].toInt() }
private val table23Int = IntArray(table23.size) { table23[it].toInt() }
private val table56Int = IntArray(table56.size) { table56[it].toInt() }

// Pre-widened Double view of adj43asm (exact lossless Float->Double widening, removes cvtss2sd in inner loops)
internal val adj43asmDouble = DoubleArray(adj43asm.size) { adj43asm[it].toDouble() }

// Packed 3-table Huffman length tables (21 bits/lane: max sum <= 288*19 = 5472 << 2^21)
private val table789Long = LongArray(36) { i ->
    (t7l[i].toLong() shl 42) or (t8l[i].toLong() shl 21) or t9l[i].toLong()
}
private val table101112Long = LongArray(64) { i ->
    (t10l[i].toLong() shl 42) or (t11l[i].toLong() shl 21) or t12l[i].toLong()
}
private val table131415Long = LongArray(256) { i ->
    (t13l[i].toLong() shl 42) or (t16_5l[i].toLong() shl 21) or t15l[i].toLong()
}

/** takehiro.c: quantize_lines_xrpow_01() */
private fun quantize_lines_xrpow_01(l: Int, istep: FLOAT, xr: FloatArray, xrOff: Int, ix: IntArray, ixOff: Int) {
    val compareval0: FLOAT = (1.0f - 0.4054f) / istep

    var i = 0
    while (i < l) {
        val xr_0 = xr[xrOff + i + 0]
        val xr_1 = xr[xrOff + i + 1]
        ix[ixOff + i + 0] = if (compareval0 > xr_0) 0 else 1
        ix[ixOff + i + 1] = if (compareval0 > xr_1) 0 else 1
        i += 2
    }
}

/** Fused `quantize_lines_xrpow_01` + `substep_shaping` (`roundfac > compareval0`). */
private fun quantize_lines_xrpow_01_substep(
    l: Int,
    roundfac: FLOAT,
    xr: FloatArray,
    xrOff: Int,
    ix: IntArray,
    ixOff: Int,
) {
    var i = 0
    while (i < l) {
        ix[ixOff + i + 0] = if (xr[xrOff + i + 0] < roundfac) 0 else 1
        ix[ixOff + i + 1] = if (xr[xrOff + i + 1] < roundfac) 0 else 1
        i += 2
    }
}

/**
 * takehiro.c: quantize_lines_xrpow() -- the IEEE754-hack version.
 *
 * The C code writes a float with the magic number added, reads the same memory
 * back as an int, indexes `adj43asm` with it, adds that to the *double* value
 * and stores the result as a float whose bits then lose MAGIC_INT.
 *
 * The adj43[] index is taken from the binary32 magic sum `istep*xr + 2^23f`
 * instead of narrowing the binary64 sum: count_bits() rejects the granule when
 * `xrpow_max > IXMAX_VAL/istep`, so every reachable product obeys
 * `|istep*xrpow| <= IXMAX_VAL = 8206`, which is far below 2^23.  The binary64
 * sum `(double)product + 2^23` is therefore exact and its `.toFloat()` is the
 * single correctly-rounded value of the real sum; adding 2^23 in binary32
 * performs that same single rounding, so the bit pattern (and thus the adj43[]
 * entry) is identical.  The second rounding `x + adj43[n]` still uses the
 * binary64 `x`, which keeps the fractional part.
 */
private fun quantize_lines_xrpow(l: Int, istep: FLOAT, xp: FloatArray, xpOff: Int, pi: IntArray, piOff: Int) {
    val remaining = (l shr 1) and 1
    val adj43 = adj43asmDouble
    var fi = piOff
    var xp0 = xpOff
    val xpEnd = xpOff + (l and 3.inv())
    while (xp0 < xpEnd) {
        val t0 = istep * xp[xp0]
        val t1 = istep * xp[xp0 + 1]
        val x0 = t0.toDouble() + MAGIC_FLOAT
        val x1 = t1.toDouble() + MAGIC_FLOAT
        val b0 = (t0 + MAGIC_FLOAT_F).toRawBits() - MAGIC_INT
        val b1 = (t1 + MAGIC_FLOAT_F).toRawBits() - MAGIC_INT
        pi[fi] = (x0 + adj43[b0]).toFloat().toRawBits() - MAGIC_INT
        pi[fi + 1] = (x1 + adj43[b1]).toFloat().toRawBits() - MAGIC_INT

        val t2 = istep * xp[xp0 + 2]
        val t3 = istep * xp[xp0 + 3]
        val x2 = t2.toDouble() + MAGIC_FLOAT
        val x3 = t3.toDouble() + MAGIC_FLOAT
        val b2 = (t2 + MAGIC_FLOAT_F).toRawBits() - MAGIC_INT
        val b3 = (t3 + MAGIC_FLOAT_F).toRawBits() - MAGIC_INT
        pi[fi + 2] = (x2 + adj43[b2]).toFloat().toRawBits() - MAGIC_INT
        pi[fi + 3] = (x3 + adj43[b3]).toFloat().toRawBits() - MAGIC_INT

        fi += 4
        xp0 += 4
    }
    if (remaining != 0) {
        val t0 = istep * xp[xp0]
        val t1 = istep * xp[xp0 + 1]
        val x0 = t0.toDouble() + MAGIC_FLOAT
        val x1 = t1.toDouble() + MAGIC_FLOAT
        val b0 = (t0 + MAGIC_FLOAT_F).toRawBits() - MAGIC_INT
        val b1 = (t1 + MAGIC_FLOAT_F).toRawBits() - MAGIC_INT
        pi[fi] = (x0 + adj43[b0]).toFloat().toRawBits() - MAGIC_INT
        pi[fi + 1] = (x1 + adj43[b1]).toFloat().toRawBits() - MAGIC_INT
    }
}

/**
 * Fused `quantize_lines_xrpow` + `substep_shaping`: skips double addition,
 * `adj43[]` lookup and second rounding for every sample `< roundfac`, writing 0
 * directly instead of overwriting it in a second pass.
 */
private fun quantize_lines_xrpow_substep(
    l: Int,
    istep: FLOAT,
    roundfac: FLOAT,
    xp: FloatArray,
    xpOff: Int,
    pi: IntArray,
    piOff: Int,
) {
    val adj43 = adj43asmDouble
    var fi = piOff
    var xp0 = xpOff
    val xpEnd = xpOff + (l and 1.inv())
    while (xp0 < xpEnd) {
        val v0 = xp[xp0]
        if (v0 < roundfac) {
            pi[fi] = 0
        } else {
            val t0 = istep * v0
            val x0 = t0.toDouble() + MAGIC_FLOAT
            val b0 = (t0 + MAGIC_FLOAT_F).toRawBits() - MAGIC_INT
            pi[fi] = (x0 + adj43[b0]).toFloat().toRawBits() - MAGIC_INT
        }
        val v1 = xp[xp0 + 1]
        if (v1 < roundfac) {
            pi[fi + 1] = 0
        } else {
            val t1 = istep * v1
            val x1 = t1.toDouble() + MAGIC_FLOAT
            val b1 = (t1 + MAGIC_FLOAT_F).toRawBits() - MAGIC_INT
            pi[fi + 1] = (x1 + adj43[b1]).toFloat().toRawBits() - MAGIC_INT
        }
        fi += 2
        xp0 += 2
    }
}

/**
 * takehiro.c: quantize_xrpow() -- quantise on xr^(3/4) instead of xr.
 */
private fun quantize_xrpow(
    xp: FloatArray,
    pi: IntArray,
    istep: FLOAT,
    cod_info: GrInfo,
    prev_noise: CalcNoiseData?,
) {
    var sfb: Int
    val sfbmax: Int
    var j = 0
    var iData = 0
    var accumulate = 0
    var accumulate01 = 0
    var acc_iData = 0
    var acc_xp = 0
    var xpPos = 0

    val gg = cod_info.global_gain
    val blockType = cod_info.block_type
    val prev_data_use = (prev_noise != null && gg == prev_noise.global_gain)
    val prevStep = prev_noise?.step
    val prevSfbCount1 = prev_noise?.sfb_count1 ?: 0
    val scalefac = cod_info.scalefac
    val widthArr = cod_info.width
    val windowArr = cod_info.window
    val sbg = cod_info.subblock_gain
    val preflag = cod_info.preflag != 0
    val scaleShift = cod_info.scalefac_scale + 1
    val maxNonzero = cod_info.max_nonzero_coeff
    val needStep = prev_data_use || blockType == NORM_TYPE
    val dumpOn = DumpHook.enabled
    if (!prev_data_use && prevSfbCount1 == 0 && !dumpOn && maxNonzero in 0..575 && (maxNonzero and 1) == 1) {
        pi.fill(0, maxNonzero, 576)
        quantize_lines_xrpow(maxNonzero + 1, istep, xp, 0, pi, 0)
        return
    }
    val pretabArr = pretab
    /*
     * init_outer_loop() writes `window[sfb] = 3` ("which is always 0") for
     * every long-block band (only SHORT_TYPE runs the loop that installs
     * 0/1/2), and `subblock_gain[3]` is never written after init, so on the
     * non-short path `sbg[window[sfb]] * 8` is the loop invariant sbg[3] * 8.
     * Short blocks keep the full window[] lookup.
     */
    val shortBlock = blockType == SHORT_TYPE
    val sbgLong = sbg[3] * 8

    sfbmax = if (blockType == SHORT_TYPE) 38 else 21

    sfb = 0
    while (sfb <= sfbmax) {
        var step = -1

        if (needStep) {
            step = gg -
                ((scalefac[sfb] + (if (preflag) pretabArr[sfb] else 0)) shl scaleShift) -
                (if (shortBlock) sbg[windowArr[sfb]] * 8 else sbgLong)
        }
        if (dumpOn) DumpHook.onQx?.invoke(sfb, step, prev_data_use, accumulate, accumulate01)
        if (prev_data_use && prevStep!![sfb] == step) {
            // do not recompute this part, but compute accumulated lines
            if (accumulate != 0) {
                quantize_lines_xrpow(accumulate, istep, xp, acc_xp, pi, acc_iData)
                accumulate = 0
            }
            if (accumulate01 != 0) {
                quantize_lines_xrpow_01(accumulate01, istep, xp, acc_xp, pi, acc_iData)
                accumulate01 = 0
            }
        } else {
            // should compute this part
            val w = widthArr[sfb]
            var l = w

            if ((j + w) > maxNonzero) {
                // do not compute upper zero part
                val usefullsize = maxNonzero - j + 1
                pi.fill(0, maxNonzero, 576)
                l = usefullsize

                if (l < 0) l = 0

                // no need to compute higher sfb values
                sfb = sfbmax + 1
            }

            // accumulate lines to quantize
            if (accumulate == 0 && accumulate01 == 0) {
                acc_iData = iData
                acc_xp = xpPos
            }
            if (prevSfbCount1 > 0 &&
                sfb >= prevSfbCount1 &&
                prevStep!![sfb] > 0 && step >= prevStep[sfb]
            ) {
                if (accumulate != 0) {
                    quantize_lines_xrpow(accumulate, istep, xp, acc_xp, pi, acc_iData)
                    accumulate = 0
                    acc_iData = iData
                    acc_xp = xpPos
                }
                accumulate01 += l
            } else {
                if (accumulate01 != 0) {
                    quantize_lines_xrpow_01(accumulate01, istep, xp, acc_xp, pi, acc_iData)
                    accumulate01 = 0
                    acc_iData = iData
                    acc_xp = xpPos
                }
                accumulate += l
            }

            if (l <= 0) {
                if (accumulate01 != 0) {
                    quantize_lines_xrpow_01(accumulate01, istep, xp, acc_xp, pi, acc_iData)
                    accumulate01 = 0
                }
                if (accumulate != 0) {
                    quantize_lines_xrpow(accumulate, istep, xp, acc_xp, pi, acc_iData)
                    accumulate = 0
                }
                break
            }
        }
        if (sfb <= sfbmax) {
            val w = widthArr[sfb]
            iData += w
            xpPos += w
            j += w
        }
        sfb++
    }
    if (accumulate != 0) {
        quantize_lines_xrpow(accumulate, istep, xp, acc_xp, pi, acc_iData)
    }
    if (accumulate01 != 0) {
        quantize_lines_xrpow_01(accumulate01, istep, xp, acc_xp, pi, acc_iData)
    }
}

private fun flushQuantBatch(
    mode: Int,
    accLen: Int,
    istep: FLOAT,
    roundfac: FLOAT,
    xp: FloatArray,
    accXp: Int,
    pi: IntArray,
    accIData: Int,
) {
    if (accLen <= 0) return
    when (mode) {
        0 -> quantize_lines_xrpow(accLen, istep, xp, accXp, pi, accIData)
        1 -> quantize_lines_xrpow_01(accLen, istep, xp, accXp, pi, accIData)
        2 -> quantize_lines_xrpow_substep(accLen, istep, roundfac, xp, accXp, pi, accIData)
        else -> quantize_lines_xrpow_01_substep(accLen, roundfac, xp, accXp, pi, accIData)
    }
}

/**
 * Fused `quantize_xrpow` + `substep_shaping` (`pseudohalf` zeroing).
 *
 * `activeMask` already has bits `>= cod_info.sfbmax` cleared.
 */
private fun quantize_xrpow_substep(
    xp: FloatArray,
    pi: IntArray,
    istep: FLOAT,
    roundfac: FLOAT,
    substepGain: Int,
    activeMask: Long,
    cod_info: GrInfo,
    prev_noise: CalcNoiseData?,
) {
    val gg = cod_info.global_gain
    val blockType = cod_info.block_type
    val prev_data_use = (prev_noise != null && gg == prev_noise.global_gain)
    val prevStep = prev_noise?.step
    val prevSfbCount1 = prev_noise?.sfb_count1 ?: 0
    val scalefac = cod_info.scalefac
    val widthArr = cod_info.width
    val windowArr = cod_info.window
    val sbg = cod_info.subblock_gain
    val preflag = cod_info.preflag != 0
    val scaleShift = cod_info.scalefac_scale + 1
    val maxNonzero = cod_info.max_nonzero_coeff
    val dumpOn = DumpHook.enabled
    val sfbmax = if (blockType == SHORT_TYPE) 38 else 21

    if (!prev_data_use && prevSfbCount1 == 0 && !dumpOn && maxNonzero in 0..575 && (maxNonzero and 1) == 1) {
        pi.fill(0, maxNonzero, 576)
        var j = 0
        var accLen = 0
        var accMode = -1
        var accOff = 0
        var sfb = 0
        while (sfb <= sfbmax) {
            val w = widthArr[sfb]
            var l = w
            val bandSub = ((activeMask ushr sfb) and 1L) != 0L
            if (j + w > maxNonzero) {
                l = maxNonzero - j + 1
                if (l < 0) l = 0
                sfb = sfbmax + 1
            }
            if (l > 0) {
                val mode = if (bandSub) 2 else 0
                if (accLen == 0) {
                    accMode = mode
                    accOff = j
                    accLen = l
                } else if (accMode == mode) {
                    accLen += l
                } else {
                    flushQuantBatch(accMode, accLen, istep, roundfac, xp, accOff, pi, accOff)
                    accMode = mode
                    accOff = j
                    accLen = l
                }
            } else {
                break
            }
            if (sfb <= sfbmax) j += w
            sfb++
        }
        flushQuantBatch(accMode, accLen, istep, roundfac, xp, accOff, pi, accOff)
        cod_info.lastSubstepGain = substepGain
        cod_info.lastSubstepMask = activeMask
        return
    }

    var j = 0
    var iData = 0
    var xpPos = 0
    var accLen = 0
    var accMode = -1
    var accIData = 0
    var accXp = 0
    val needStep = prev_data_use || blockType == NORM_TYPE
    val pretabArr = pretab
    val shortBlock = blockType == SHORT_TYPE
    val sbgLong = sbg[3] * 8
    val sameGain = cod_info.lastSubstepGain == substepGain
    val prevSubMask = cod_info.lastSubstepMask
    val nzLimit = maxNonzero + 1

    var sfb = 0
    while (sfb <= sfbmax) {
        val curSfb = sfb
        var step = -1
        if (needStep) {
            step = gg -
                ((scalefac[curSfb] + (if (preflag) pretabArr[curSfb] else 0)) shl scaleShift) -
                (if (shortBlock) sbg[windowArr[curSfb]] * 8 else sbgLong)
        }
        if (dumpOn) {
            val a0 = if (accMode == 0 || accMode == 2) accLen else 0
            val a1 = if (accMode == 1 || accMode == 3) accLen else 0
            DumpHook.onQx?.invoke(curSfb, step, prev_data_use, a0, a1)
        }
        val bandSub = ((activeMask ushr curSfb) and 1L) != 0L
        if (prev_data_use && prevStep!![curSfb] == step) {
            if (accLen != 0) {
                flushQuantBatch(accMode, accLen, istep, roundfac, xp, accXp, pi, accIData)
                accLen = 0
            }
            if (bandSub && (!sameGain || ((prevSubMask ushr curSfb) and 1L) == 0L)) {
                val w = widthArr[curSfb]
                if (iData < nzLimit) {
                    var k = iData
                    val end = iData + w
                    val kEnd = if (end < nzLimit) end else nzLimit
                    while (k < kEnd) {
                        if (xp[k] < roundfac) pi[k] = 0
                        k++
                    }
                }
            }
        } else {
            val w = widthArr[curSfb]
            var l = w
            if (j + w > maxNonzero) {
                val usefullsize = maxNonzero - j + 1
                pi.fill(0, maxNonzero, 576)
                l = if (usefullsize < 0) 0 else usefullsize
                sfb = sfbmax + 1
            }
            val is01 = prevSfbCount1 > 0 &&
                sfb >= prevSfbCount1 &&
                prevStep!![sfb] > 0 && step >= prevStep[sfb]
            val mode = (if (bandSub) 2 else 0) or (if (is01) 1 else 0)
            if (accLen == 0) {
                accMode = mode
                accIData = iData
                accXp = xpPos
            } else if (accMode != mode) {
                flushQuantBatch(accMode, accLen, istep, roundfac, xp, accXp, pi, accIData)
                accLen = 0
                accMode = mode
                accIData = iData
                accXp = xpPos
            }
            accLen += l
            if (l <= 0) {
                flushQuantBatch(accMode, accLen, istep, roundfac, xp, accXp, pi, accIData)
                accLen = 0
                break
            }
        }
        if (sfb <= sfbmax) {
            val w = widthArr[sfb]
            iData += w
            xpPos += w
            j += w
        }
        sfb++
    }
    flushQuantBatch(accMode, accLen, istep, roundfac, xp, accXp, pi, accIData)
    cod_info.lastSubstepGain = substepGain
    cod_info.lastSubstepMask = activeMask
}

/**
 * takehiro.c: ix_max() -- the values in ix are already absolute, so a plain max
 * reduction is enough.  The C version keeps two accumulators to overlap the
 * loads; with four the serial max chain no longer bounds the loop and the body
 * retires close to two lines per cycle.  The tail handles the leftover lines.
 */
private fun ix_max(ix: IntArray, ixOff: Int, end: Int): Int {
    var m0 = 0
    var m1 = 0
    var m2 = 0
    var m3 = 0
    var p = ixOff
    val e4 = ixOff + ((end - ixOff) and 3.inv())
    while (p < e4) {
        m0 = kotlin.math.max(m0, ix[p])
        m1 = kotlin.math.max(m1, ix[p + 1])
        m2 = kotlin.math.max(m2, ix[p + 2])
        m3 = kotlin.math.max(m3, ix[p + 3])
        p += 4
    }
    m0 = kotlin.math.max(m0, m1)
    m2 = kotlin.math.max(m2, m3)
    m0 = kotlin.math.max(m0, m2)
    while (p < end) {
        m0 = kotlin.math.max(m0, ix[p])
        p++
    }
    return m0
}

/** Pack (table, bits) into a single Long to avoid heap out-params and boxing. */
private fun packTableBits(table: Int, bits: Int): Long =
    (table.toLong() shl 32) or (bits.toLong() and 0xFFFFFFFFL)

/** takehiro.c: count_bit_ESC() -- ESC-table is used. */
private fun count_bit_ESC_packed(
    ix: IntArray,
    ixOff: Int,
    end: Int,
    t1In: Int,
    t2: Int,
): Long {
    var t1 = t1In
    val linbits = ht[t1].xlen * 65536 + ht[t2].xlen
    val tbl = largetblInt
    var sum = 0
    var p = ixOff

    do {
        var x = ix[p++]
        var y = ix[p++]

        if (x >= 15) {
            x = 15
            sum += linbits
        }
        if (y >= 15) {
            y = 15
            sum += linbits
        }
        x = (x shl 4) + y
        sum += tbl[x]
    } while (p < end)

    val sum2 = sum and 0xffff
    sum = sum ushr 16

    if (sum > sum2) {
        sum = sum2
        t1 = t2
    }

    return packTableBits(t1, sum)
}

/** takehiro.c: count_bit_noESC() */
private fun count_bit_noESC_packed(ix: IntArray, ixOff: Int, end: Int): Long {
    var sum1 = 0
    val hlen1 = ht[1].hlen!!
    var p = ixOff

    do {
        val x0 = ix[p++]
        val x1 = ix[p++]
        sum1 += hlen1[x0 + x0 + x1]
    } while (p < end)

    return packTableBits(1, sum1)
}

/** takehiro.c: count_bit_noESC_from2() */
private fun count_bit_noESC_from2_packed(ix: IntArray, ixOff: Int, end: Int, max: Int): Long {
    var t1 = huf_tbl_noESC[max - 1]
    var sum = 0
    var p = ixOff
    if (t1 == 2) {
        val table = table23Int
        while (p < end) {
            val x0 = ix[p]
            val x1 = ix[p + 1]
            sum += table[x0 * 3 + x1]
            p += 2
        }
    } else {
        val table = table56Int
        while (p < end) {
            val x0 = ix[p]
            val x1 = ix[p + 1]
            sum += table[(x0 shl 2) + x1]
            p += 2
        }
    }

    val sum2 = sum and 0xffff
    sum = sum ushr 16

    if (sum > sum2) {
        sum = sum2
        t1++
    }

    return packTableBits(t1, sum)
}

/** takehiro.c: count_bit_noESC_from3() -- packed 3-in-1 Long table lookup. */
private fun count_bit_noESC_from3_packed(ix: IntArray, ixOff: Int, end: Int, max: Int): Long {
    val t1 = huf_tbl_noESC[max - 1]
    var sum = 0L
    var p = ixOff

    when (t1) {
        7 -> {
            val tbl = table789Long
            while (p < end) {
                sum += tbl[ix[p] * 6 + ix[p + 1]]
                p += 2
            }
        }
        10 -> {
            val tbl = table101112Long
            while (p < end) {
                sum += tbl[(ix[p] shl 3) + ix[p + 1]]
                p += 2
            }
        }
        else -> {
            val tbl = table131415Long
            while (p < end) {
                sum += tbl[(ix[p] shl 4) + ix[p + 1]]
                p += 2
            }
        }
    }

    var sum1 = (sum ushr 42).toInt()
    val sum2 = ((sum ushr 21) and 0x1FFFFFL).toInt()
    val sum3 = (sum and 0x1FFFFFL).toInt()

    var t = t1
    if (sum1 > sum2) {
        sum1 = sum2
        t++
    }
    if (sum1 > sum3) {
        sum1 = sum3
        t = t1 + 2
    }

    return packTableBits(t, sum1)
}

/** Unboxed, zero-allocation version of choose_table_nonMMX(): returns packed (table, bitsDelta). */
private fun choose_table_packed(ix: IntArray, ixOff: Int, end: Int): Long {
    var max = ix_max(ix, ixOff, end)

    if (max <= 15) {
        return when (max) {
            0 -> 0L // table = 0, bits = 0
            1 -> count_bit_noESC_packed(ix, ixOff, end)
            2, 3 -> count_bit_noESC_from2_packed(ix, ixOff, end, max)
            else -> count_bit_noESC_from3_packed(ix, ixOff, end, max)
        }
    }
    // try tables with linbits
    if (max > IXMAX_VAL) {
        return packTableBits(-1, LARGE_BITS)
    }
    max -= 15
    var choice2 = 24
    while (choice2 < 32) {
        if (ht[choice2].linmax >= max) break
        choice2++
    }

    var choice = choice2 - 8
    while (choice < 24) {
        if (ht[choice].linmax >= max) break
        choice++
    }
    return count_bit_ESC_packed(ix, ixOff, end, choice, choice2)
}

/** takehiro.c: choose_table_nonMMX() */
internal fun choose_table_nonMMX(ix: IntArray, ixOff: Int, end: Int, _s: IntArray): Int {
    val r = choose_table_packed(ix, ixOff, end)
    val tbl = (r shr 32).toInt()
    if (tbl < 0) {
        _s[0] = LARGE_BITS
        return -1
    }
    _s[0] += r.toInt()
    return tbl
}

/** takehiro.c: noquant_count_bits() */
fun noquant_count_bits(gfc: LameInternalFlags, gi: GrInfo, prev_noise: CalcNoiseData?): Int {
    val cfg = gfc.cfg
    var bits: Int
    var a1: Int
    var a2: Int
    val ix = gi.l3_enc
    var i = Min(576, ((gi.max_nonzero_coeff + 2) shr 1) shl 1)

    if (prev_noise != null) prev_noise.sfb_count1 = 0

    // Determine count1 region
    while (i > 1) {
        if ((ix[i - 1] or ix[i - 2]) != 0) break
        i -= 2
    }
    gi.count1 = i

    // Determines the number of bits to encode the quadruples.
    a1 = 0
    a2 = 0
    val t32 = t32l
    val t33 = t33l
    while (i > 3) {
        val x4 = ix[i - 4]
        val x3 = ix[i - 3]
        val x2 = ix[i - 2]
        val x1 = ix[i - 1]
        // hack to check if all values <= 1 (unsigned comparison as in C)
        if (((x4 or x3 or x2 or x1) and 1.inv()) != 0) break

        val p = ((x4 shl 3) or (x3 shl 2) or (x2 shl 1) or x1)
        a1 += t32[p]
        a2 += t33[p]
        i -= 4
    }

    bits = a1
    gi.count1table_select = 0
    if (a1 > a2) {
        bits = a2
        gi.count1table_select = 1
    }

    gi.count1bits = bits
    gi.big_values = i
    if (i == 0) return bits

    val sfbL = gfc.scalefac_band.l
    if (gi.block_type == SHORT_TYPE) {
        a1 = 3 * gfc.scalefac_band.s[3]
        if (a1 > gi.big_values) a1 = gi.big_values
        a2 = gi.big_values
    } else if (gi.block_type == NORM_TYPE) {
        a1 = gfc.sv_qnt.bv_scf[i - 2]
        gi.region0_count = a1
        a2 = gfc.sv_qnt.bv_scf[i - 1]
        gi.region1_count = a2

        a2 = sfbL[a1 + a2 + 2]
        a1 = sfbL[a1 + 1]
        if (a2 < i) {
            val r = choose_table_packed(ix, a2, i)
            val tbl = (r shr 32).toInt()
            gi.table_select[2] = tbl
            bits = if (tbl < 0) LARGE_BITS else bits + r.toInt()
        }
    } else {
        gi.region0_count = 7
        gi.region1_count = SBMAX_l - 1 - 7 - 1
        a1 = sfbL[7 + 1]
        a2 = i
        if (a1 > a2) a1 = a2
    }

    // have to allow for the case when bigvalues < region0 < region1
    a1 = Min(a1, i)
    a2 = Min(a2, i)

    // Count the number of bits necessary to code the bigvalues region.
    if (0 < a1) {
        val r = choose_table_packed(ix, 0, a1)
        val tbl = (r shr 32).toInt()
        gi.table_select[0] = tbl
        bits = if (tbl < 0) LARGE_BITS else bits + r.toInt()
    }
    if (a1 < a2) {
        val r = choose_table_packed(ix, a1, a2)
        val tbl = (r shr 32).toInt()
        gi.table_select[1] = tbl
        bits = if (tbl < 0) LARGE_BITS else bits + r.toInt()
    }
    if (cfg.use_best_huffman == 2) {
        gi.part2_3_length = bits
        best_huffman_divide(gfc, gi)
        bits = gi.part2_3_length
    }

    if (prev_noise != null) {
        if (gi.block_type == NORM_TYPE) {
            var sfb = 0
            while (sfbL[sfb] < gi.big_values) sfb++
            prev_noise.sfb_count1 = sfb
        }
    }

    return bits
}

/** takehiro.c: count_bits() */
fun count_bits(
    gfc: LameInternalFlags,
    xr: FloatArray,
    gi: GrInfo,
    prev_noise: CalcNoiseData?,
): Int {
    val ix = gi.l3_enc
    val istep = IPOW20(gi.global_gain)

    // since quantize_xrpow uses table lookup, we need to check this first
    val w: FLOAT = (IXMAX_VAL / istep)

    if (gi.xrpow_max > w) return LARGE_BITS

    if ((gfc.sv_qnt.substep_shaping and 2) != 0) {
        val activeMask = gfc.sv_qnt.pseudohalfMask and ((1L shl gi.sfbmax) - 1L)
        if (activeMask != 0L) {
            // 0.634521682242439 = 0.5946*2**(.5*0.1875)
            val gain = gi.global_gain + gi.scalefac_scale
            val roundfac: FLOAT = (0.634521682242439 / IPOW20(gain)).toFloat()
            quantize_xrpow_substep(xr, ix, istep, roundfac, gain, activeMask, gi, prev_noise)
        } else {
            quantize_xrpow(xr, ix, istep, gi, prev_noise)
            gi.lastSubstepGain = -1
            gi.lastSubstepMask = 0L
        }
    } else {
        quantize_xrpow(xr, ix, istep, gi, prev_noise)
        gi.lastSubstepGain = -1
        gi.lastSubstepMask = 0L
    }
    val rc = noquant_count_bits(gfc, gi, prev_noise)
    if (DumpHook.enabled) DumpHook.onCb?.invoke(gi.global_gain, rc)
    return rc
}

/**
 * Prefix-sum helpers for [best_huffman_divide] on `NORM_TYPE`.
 *
 * Every `sfbL[k]` across all 9 sample rates in `ScalefacBands.kt` is even and
 * `origBigV` is even, so every region `(0, a1)`, `(a1, a2)`, `(a2, origBigV)` is
 * an exact union of contiguous bands `bStart until bEnd`.  Precomputing
 * `bandMax[b]` once and building each Huffman table group's band prefix sum
 * lazily replaces ~120 redundant O(N) scans with O(1) prefix differences.
 */
private fun ensureBhdPrefixGroup(
    group: Int,
    ix: IntArray,
    sfbL: IntArray,
    origBigV: Int,
    nbands: Int,
    sc: EncoderScratch,
) {
    val bit = 1 shl group
    if ((sc.bhdBuiltMask[0] and bit) != 0) return
    sc.bhdBuiltMask[0] = sc.bhdBuiltMask[0] or bit

    val bandMax = sc.bhdBandMax
    when (group) {
        0 -> {
            val pref = sc.bhdPrefT1
            val tbl = ht[1].hlen!!
            val tbl0 = tbl[0]
            var acc = 0
            pref[0] = 0
            for (b in 0 until nbands) {
                val bm = bandMax[b]
                if (bm <= 1) {
                    val start = sfbL[b]
                    val sNext = sfbL[b + 1]
                    val end = if (sNext < origBigV) sNext else origBigV
                    if (bm == 0) {
                        acc += ((end - start) shr 1) * tbl0
                    } else {
                        var p = start
                        while (p < end) {
                            acc += tbl[ix[p] + ix[p] + ix[p + 1]]
                            p += 2
                        }
                    }
                }
                pref[b + 1] = acc
            }
        }
        1 -> {
            val pref = sc.bhdPrefT23
            val tbl = table23Int
            val tbl0 = tbl[0]
            var acc = 0
            pref[0] = 0
            for (b in 0 until nbands) {
                val bm = bandMax[b]
                if (bm <= 2) {
                    val start = sfbL[b]
                    val sNext = sfbL[b + 1]
                    val end = if (sNext < origBigV) sNext else origBigV
                    if (bm == 0) {
                        acc += ((end - start) shr 1) * tbl0
                    } else {
                        var p = start
                        while (p < end) {
                            acc += tbl[ix[p] * 3 + ix[p + 1]]
                            p += 2
                        }
                    }
                }
                pref[b + 1] = acc
            }
        }
        2 -> {
            val pref = sc.bhdPrefT56
            val tbl = table56Int
            val tbl0 = tbl[0]
            var acc = 0
            pref[0] = 0
            for (b in 0 until nbands) {
                val bm = bandMax[b]
                if (bm <= 3) {
                    val start = sfbL[b]
                    val sNext = sfbL[b + 1]
                    val end = if (sNext < origBigV) sNext else origBigV
                    if (bm == 0) {
                        acc += ((end - start) shr 1) * tbl0
                    } else {
                        var p = start
                        while (p < end) {
                            acc += tbl[(ix[p] shl 2) + ix[p + 1]]
                            p += 2
                        }
                    }
                }
                pref[b + 1] = acc
            }
        }
        3 -> {
            val pref = sc.bhdPrefT789
            val tbl = table789Long
            val tbl0 = tbl[0]
            var acc = 0L
            pref[0] = 0L
            for (b in 0 until nbands) {
                val bm = bandMax[b]
                if (bm <= 5) {
                    val start = sfbL[b]
                    val sNext = sfbL[b + 1]
                    val end = if (sNext < origBigV) sNext else origBigV
                    if (bm == 0) {
                        acc += ((end - start) shr 1).toLong() * tbl0
                    } else {
                        var p = start
                        while (p < end) {
                            acc += tbl[ix[p] * 6 + ix[p + 1]]
                            p += 2
                        }
                    }
                }
                pref[b + 1] = acc
            }
        }
        4 -> {
            val pref = sc.bhdPrefT101112
            val tbl = table101112Long
            val tbl0 = tbl[0]
            var acc = 0L
            pref[0] = 0L
            for (b in 0 until nbands) {
                val bm = bandMax[b]
                if (bm <= 7) {
                    val start = sfbL[b]
                    val sNext = sfbL[b + 1]
                    val end = if (sNext < origBigV) sNext else origBigV
                    if (bm == 0) {
                        acc += ((end - start) shr 1).toLong() * tbl0
                    } else {
                        var p = start
                        while (p < end) {
                            acc += tbl[(ix[p] shl 3) + ix[p + 1]]
                            p += 2
                        }
                    }
                }
                pref[b + 1] = acc
            }
        }
        5 -> {
            val pref = sc.bhdPrefT131415
            val tbl = table131415Long
            val tbl0 = tbl[0]
            var acc = 0L
            pref[0] = 0L
            for (b in 0 until nbands) {
                val bm = bandMax[b]
                if (bm <= 15) {
                    val start = sfbL[b]
                    val sNext = sfbL[b + 1]
                    val end = if (sNext < origBigV) sNext else origBigV
                    if (bm == 0) {
                        acc += ((end - start) shr 1).toLong() * tbl0
                    } else {
                        var p = start
                        while (p < end) {
                            acc += tbl[(ix[p] shl 4) + ix[p + 1]]
                            p += 2
                        }
                    }
                }
                pref[b + 1] = acc
            }
        }
        else -> {
            val prefBase = sc.bhdPrefEscBase
            val prefCnt = sc.bhdPrefEscCnt
            val tbl = largetblInt
            val tbl0 = tbl[0]
            var accBase = 0
            var accCnt = 0
            prefBase[0] = 0
            prefCnt[0] = 0
            for (b in 0 until nbands) {
                val bm = bandMax[b]
                if (bm <= IXMAX_VAL) {
                    val start = sfbL[b]
                    val sNext = sfbL[b + 1]
                    val end = if (sNext < origBigV) sNext else origBigV
                    if (bm == 0) {
                        accBase += ((end - start) shr 1) * tbl0
                    } else {
                        var p = start
                        while (p < end) {
                            var x = ix[p]
                            var y = ix[p + 1]
                            if (x >= 15) {
                                x = 15
                                accCnt++
                            }
                            if (y >= 15) {
                                y = 15
                                accCnt++
                            }
                            accBase += tbl[(x shl 4) + y]
                            p += 2
                        }
                    }
                }
                prefBase[b + 1] = accBase
                prefCnt[b + 1] = accCnt
            }
        }
    }
}

private fun chooseBandRange(
    bStart: Int,
    bEnd: Int,
    ix: IntArray,
    sfbL: IntArray,
    origBigV: Int,
    nbands: Int,
    sc: EncoderScratch,
): Long {
    val bandMax = sc.bhdBandMax
    var max = 0
    for (b in bStart until bEnd) {
        val m = bandMax[b]
        if (m > max) max = m
    }
    if (max <= 15) {
        return when (max) {
            0 -> 0L
            1 -> {
                ensureBhdPrefixGroup(0, ix, sfbL, origBigV, nbands, sc)
                val p = sc.bhdPrefT1
                packTableBits(1, p[bEnd] - p[bStart])
            }
            2, 3 -> {
                val group = max - 1
                ensureBhdPrefixGroup(group, ix, sfbL, origBigV, nbands, sc)
                val p = if (group == 1) sc.bhdPrefT23 else sc.bhdPrefT56
                val diff = p[bEnd] - p[bStart]
                var sum = diff ushr 16
                val sum2 = diff and 0xFFFF
                var t = huf_tbl_noESC[max - 1]
                if (sum > sum2) {
                    sum = sum2
                    t++
                }
                packTableBits(t, sum)
            }
            else -> {
                val t1 = huf_tbl_noESC[max - 1]
                val group: Int
                val p: LongArray
                when (t1) {
                    7 -> {
                        group = 3
                        p = sc.bhdPrefT789
                    }
                    10 -> {
                        group = 4
                        p = sc.bhdPrefT101112
                    }
                    else -> {
                        group = 5
                        p = sc.bhdPrefT131415
                    }
                }
                ensureBhdPrefixGroup(group, ix, sfbL, origBigV, nbands, sc)
                val diff = p[bEnd] - p[bStart]
                var sum1 = (diff ushr 42).toInt()
                val sum2 = ((diff ushr 21) and 0x1FFFFFL).toInt()
                val sum3 = (diff and 0x1FFFFFL).toInt()
                var t = t1
                if (sum1 > sum2) {
                    sum1 = sum2
                    t++
                }
                if (sum1 > sum3) {
                    sum1 = sum3
                    t = t1 + 2
                }
                packTableBits(t, sum1)
            }
        }
    }
    if (max > IXMAX_VAL) return packTableBits(-1, LARGE_BITS)
    val maxRem = max - 15
    var choice2 = 24
    while (choice2 < 32) {
        if (ht[choice2].linmax >= maxRem) break
        choice2++
    }
    var choice = choice2 - 8
    while (choice < 24) {
        if (ht[choice].linmax >= maxRem) break
        choice++
    }
    ensureBhdPrefixGroup(6, ix, sfbL, origBigV, nbands, sc)
    val baseDiff = sc.bhdPrefEscBase[bEnd] - sc.bhdPrefEscBase[bStart]
    val cnt = sc.bhdPrefEscCnt[bEnd] - sc.bhdPrefEscCnt[bStart]
    val sum1 = (baseDiff ushr 16) + cnt * ht[choice].xlen
    val sum2 = (baseDiff and 0xFFFF) + cnt * ht[choice2].xlen
    return if (sum1 > sum2) packTableBits(choice2, sum2) else packTableBits(choice, sum1)
}

/** takehiro.c: recalc_divide_init() using precomputed per-band prefix sums. */
private fun recalc_divide_init_fast(
    gfc: LameInternalFlags,
    bigv: Int,
    nbands: Int,
    ix: IntArray,
    sc: EncoderScratch,
) {
    val sfbL = gfc.scalefac_band.l
    val r01_bits = sc.bhdR01Bits
    val r01_div = sc.bhdR01Div
    val r0_tbl = sc.bhdR0Tbl
    val r1_tbl = sc.bhdR1Tbl
    for (r0 in 0..(7 + 15)) r01_bits[r0] = LARGE_BITS

    for (r0 in 0 until 16) {
        val a1 = sfbL[r0 + 1]
        if (a1 >= bigv) break
        val res0 = chooseBandRange(0, r0 + 1, ix, sfbL, bigv, nbands, sc)
        val r0t = (res0 shr 32).toInt()
        val r0bits = if (r0t < 0) LARGE_BITS else res0.toInt()

        for (r1 in 0 until 8) {
            val a2 = sfbL[r0 + r1 + 2]
            if (a2 >= bigv) break

            val res1 = chooseBandRange(r0 + 1, r0 + r1 + 2, ix, sfbL, bigv, nbands, sc)
            val r1t = (res1 shr 32).toInt()
            val b = if (r1t < 0) LARGE_BITS else r0bits + res1.toInt()
            if (r01_bits[r0 + r1] > b) {
                r01_bits[r0 + r1] = b
                r01_div[r0 + r1] = r0
                r0_tbl[r0 + r1] = r0t
                r1_tbl[r0 + r1] = r1t
            }
        }
    }
}

/** takehiro.c: recalc_divide_sub() -- fast prefix-sum path for `candBigV == origBigV`. */
private fun recalc_divide_sub_fast(
    gfc: LameInternalFlags,
    candBigV: Int,
    nbands: Int,
    candCount1: Int,
    candCount1Bits: Int,
    candCount1TableSelect: Int,
    gi: GrInfo,
    ix: IntArray,
    sc: EncoderScratch,
) {
    val sfbL = gfc.scalefac_band.l
    val r01_bits = sc.bhdR01Bits
    val r01_div = sc.bhdR01Div
    val r0_tbl = sc.bhdR0Tbl
    val r1_tbl = sc.bhdR1Tbl

    for (r2 in 2 until SBMAX_l + 1) {
        val a2 = sfbL[r2]
        if (a2 >= candBigV) break

        val baseBits = r01_bits[r2 - 2] + candCount1Bits
        if (gi.part2_3_length <= baseBits) break

        val res2 = chooseBandRange(r2, nbands, ix, sfbL, candBigV, nbands, sc)
        val r2t = (res2 shr 32).toInt()
        val b = if (r2t < 0) LARGE_BITS else baseBits + res2.toInt()
        if (gi.part2_3_length <= b) continue

        gi.big_values = candBigV
        gi.count1 = candCount1
        gi.count1bits = candCount1Bits
        gi.count1table_select = candCount1TableSelect
        gi.part2_3_length = b
        gi.region0_count = r01_div[r2 - 2]
        gi.region1_count = r2 - 2 - r01_div[r2 - 2]
        gi.table_select[0] = r0_tbl[r2 - 2]
        gi.table_select[1] = r1_tbl[r2 - 2]
        gi.table_select[2] = r2t
    }
}

/** takehiro.c: recalc_divide_sub() -- zero GrInfo allocations/copies. */
private fun recalc_divide_sub(
    gfc: LameInternalFlags,
    candBigV: Int,
    candCount1: Int,
    candCount1Bits: Int,
    candCount1TableSelect: Int,
    gi: GrInfo,
    ix: IntArray,
    r01_bits: IntArray,
    r01_div: IntArray,
    r0_tbl: IntArray,
    r1_tbl: IntArray,
) {
    val sfbL = gfc.scalefac_band.l

    for (r2 in 2 until SBMAX_l + 1) {
        val a2 = sfbL[r2]
        if (a2 >= candBigV) break

        val baseBits = r01_bits[r2 - 2] + candCount1Bits
        if (gi.part2_3_length <= baseBits) break

        val res2 = choose_table_packed(ix, a2, candBigV)
        val r2t = (res2 shr 32).toInt()
        val b = if (r2t < 0) LARGE_BITS else baseBits + res2.toInt()
        if (gi.part2_3_length <= b) continue

        gi.big_values = candBigV
        gi.count1 = candCount1
        gi.count1bits = candCount1Bits
        gi.count1table_select = candCount1TableSelect
        gi.part2_3_length = b
        gi.region0_count = r01_div[r2 - 2]
        gi.region1_count = r2 - 2 - r01_div[r2 - 2]
        gi.table_select[0] = r0_tbl[r2 - 2]
        gi.table_select[1] = r1_tbl[r2 - 2]
        gi.table_select[2] = r2t
    }
}

/** takehiro.c: best_huffman_divide() -- zero GrInfo allocations/copies. */
fun best_huffman_divide(gfc: LameInternalFlags, gi: GrInfo) {
    val cfg = gfc.cfg

    // SHORT BLOCK stuff fails for MPEG2
    if (gi.block_type == SHORT_TYPE && cfg.mode_gr == 1) return

    val dumpOn = DumpHook.enabled
    if (dumpOn) {
        DumpHook.onBhd?.invoke(
            0, gi.part2_3_length, gi.big_values, gi.count1,
            gi.table_select[0], gi.table_select[1], gi.table_select[2],
            gi.region0_count, gi.region1_count
        )
    }

    val ix = gi.l3_enc
    val sc = gfc.scratch
    val r01_bits = sc.bhdR01Bits
    val r01_div = sc.bhdR01Div
    val r0_tbl = sc.bhdR0Tbl
    val r1_tbl = sc.bhdR1Tbl

    val origBigV = gi.big_values
    val origCount1 = gi.count1
    val origCount1Bits = gi.count1bits
    val origCount1TableSelect = gi.count1table_select

    if (gi.block_type == NORM_TYPE && origBigV > 0) {
        val sfbL = gfc.scalefac_band.l
        val bandMax = sc.bhdBandMax
        var nbands = 0
        while (nbands < SBMAX_l && sfbL[nbands] < origBigV) {
            val bStart = sfbL[nbands]
            val sNext = sfbL[nbands + 1]
            val bEnd = if (sNext < origBigV) sNext else origBigV
            bandMax[nbands] = ix_max(ix, bStart, bEnd)
            nbands++
        }
        sc.bhdBuiltMask[0] = 0
        recalc_divide_init_fast(gfc, origBigV, nbands, ix, sc)
        recalc_divide_sub_fast(
            gfc, origBigV, nbands, origCount1, origCount1Bits, origCount1TableSelect,
            gi, ix, sc
        )
    } else if (gi.block_type == NORM_TYPE) {
        for (r0 in 0..(7 + 15)) r01_bits[r0] = LARGE_BITS
    }

    var i = origBigV
    if (i == 0 || ((ix[i - 2] or ix[i - 1]) and 1.inv()) != 0) return

    i = gi.count1 + 2
    if (i > 576) return

    // Determines the number of bits to encode the quadruples.
    val candCount1 = i
    val baseBigV = gi.big_values
    var a1 = 0
    var a2 = 0
    val t32 = t32l
    val t33 = t33l

    while (i > baseBigV) {
        val p = ((ix[i - 4] shl 3) or (ix[i - 3] shl 2) or (ix[i - 2] shl 1) or ix[i - 1])
        a1 += t32[p]
        a2 += t33[p]
        i -= 4
    }
    val candBigV = i

    var candCount1TableSelect = 0
    if (a1 > a2) {
        a1 = a2
        candCount1TableSelect = 1
    }
    val candCount1Bits = a1

    if (gi.block_type == NORM_TYPE) {
        recalc_divide_sub(
            gfc, candBigV, candCount1, candCount1Bits, candCount1TableSelect,
            gi, ix, r01_bits, r01_div, r0_tbl, r1_tbl
        )
    } else {
        // Count the number of bits necessary to code the bigvalues region.
        var candP23 = candCount1Bits
        var candT0 = gi.table_select[0]
        var candT1 = gi.table_select[1]
        a1 = gfc.scalefac_band.l[7 + 1]
        if (a1 > i) a1 = i
        if (a1 > 0) {
            val r = choose_table_packed(ix, 0, a1)
            val tbl = (r shr 32).toInt()
            candT0 = tbl
            candP23 = if (tbl < 0) LARGE_BITS else candP23 + r.toInt()
        }
        if (i > a1) {
            val r = choose_table_packed(ix, a1, i)
            val tbl = (r shr 32).toInt()
            candT1 = tbl
            candP23 = if (tbl < 0) LARGE_BITS else candP23 + r.toInt()
        }
        if (gi.part2_3_length > candP23) {
            gi.count1 = candCount1
            gi.big_values = candBigV
            gi.count1table_select = candCount1TableSelect
            gi.count1bits = candCount1Bits
            gi.part2_3_length = candP23
            gi.table_select[0] = candT0
            gi.table_select[1] = candT1
        }
    }
    if (dumpOn) {
        DumpHook.onBhd?.invoke(
            1, gi.part2_3_length, gi.big_values, gi.count1,
            gi.table_select[0], gi.table_select[1], gi.table_select[2],
            gi.region0_count, gi.region1_count
        )
    }
}

/** takehiro.c: scfsi_calc() */
private fun scfsi_calc(ch: Int, l3_side: III_side_info_t) {
    val gi = l3_side.tt[1][ch]
    val g0 = l3_side.tt[0][ch]
    var sfb: Int

    var i = 0
    while (i < scfsi_band.size - 1) {
        sfb = scfsi_band[i]
        while (sfb < scfsi_band[i + 1]) {
            if (g0.scalefac[sfb] != gi.scalefac[sfb] && gi.scalefac[sfb] >= 0) break
            sfb++
        }
        if (sfb == scfsi_band[i + 1]) {
            sfb = scfsi_band[i]
            while (sfb < scfsi_band[i + 1]) {
                gi.scalefac[sfb] = -1
                sfb++
            }
            l3_side.scfsi[ch][i] = 1
        }
        i++
    }

    var s1 = 0
    var c1 = 0
    sfb = 0
    while (sfb < 11) {
        if (gi.scalefac[sfb] != -1) {
            c1++
            if (s1 < gi.scalefac[sfb]) s1 = gi.scalefac[sfb]
        }
        sfb++
    }

    var s2 = 0
    var c2 = 0
    while (sfb < SBPSY_l) {
        if (gi.scalefac[sfb] != -1) {
            c2++
            if (s2 < gi.scalefac[sfb]) s2 = gi.scalefac[sfb]
        }
        sfb++
    }

    for (k in 0 until 16) {
        if (s1 < slen1_n[k] && s2 < slen2_n[k]) {
            val c = slen1_tab[k] * c1 + slen2_tab[k] * c2
            if (gi.part2_length > c) {
                gi.part2_length = c
                gi.scalefac_compress = k
            }
        }
    }
}

/** takehiro.c: best_scalefac_store() */
fun best_scalefac_store(gfc: LameInternalFlags, gr: Int, ch: Int, l3_side: III_side_info_t) {
    val cfg = gfc.cfg
    val gi = l3_side.tt[gr][ch]
    var recalc = 0
    var sfb: Int

    // remove scalefacs from bands with ix=0
    var j = 0
    sfb = 0
    while (sfb < gi.sfbmax) {
        val width = gi.width[sfb]
        var l = j
        j += width
        while (l < j) {
            if (gi.l3_enc[l] != 0) break
            l++
        }
        if (l == j) {
            gi.scalefac[sfb] = -2 // anything goes
            recalc = -2
        }
        sfb++
    }

    if (gi.scalefac_scale == 0 && gi.preflag == 0) {
        var s = 0
        for (i in 0 until gi.sfbmax) if (gi.scalefac[i] > 0) s = s or gi.scalefac[i]

        if ((s and 1) == 0 && s != 0) {
            for (i in 0 until gi.sfbmax) if (gi.scalefac[i] > 0) gi.scalefac[i] = gi.scalefac[i] shr 1
            gi.scalefac_scale = 1
            recalc = 1
        }
    }

    if (gi.preflag == 0 && gi.block_type != SHORT_TYPE && cfg.mode_gr == 2) {
        sfb = 11
        while (sfb < SBPSY_l) {
            if (gi.scalefac[sfb] < pretab[sfb] && gi.scalefac[sfb] != -2) break
            sfb++
        }
        if (sfb == SBPSY_l) {
            sfb = 11
            while (sfb < SBPSY_l) {
                if (gi.scalefac[sfb] > 0) gi.scalefac[sfb] -= pretab[sfb]
                sfb++
            }
            gi.preflag = 1
            recalc = 1
        }
    }

    for (i in 0 until 4) l3_side.scfsi[ch][i] = 0

    if (cfg.mode_gr == 2 && gr == 1 &&
        l3_side.tt[0][ch].block_type != SHORT_TYPE &&
        l3_side.tt[1][ch].block_type != SHORT_TYPE
    ) {
        scfsi_calc(ch, l3_side)
        recalc = 0
    }
    for (i in 0 until gi.sfbmax) {
        if (gi.scalefac[i] == -2) gi.scalefac[i] = 0 // if anything goes, then 0 is a good choice
    }
    if (recalc != 0) {
        scale_bitcount(gfc, gi)
    }
}

/** takehiro.c: mpeg1_scale_bitcount() -- also counts the scalefactor bits. */
private fun mpeg1_scale_bitcount(gfc: LameInternalFlags, cod_info: GrInfo): Int {
    var sfb: Int
    var max_slen1 = 0
    var max_slen2 = 0
    var tab: IntArray
    val scalefac = cod_info.scalefac

    if (cod_info.block_type == SHORT_TYPE) {
        tab = scale_short
        if (cod_info.mixed_block_flag != 0) tab = scale_mixed
    } else {
        tab = scale_long
        if (cod_info.preflag == 0) {
            sfb = 11
            while (sfb < SBPSY_l) {
                if (scalefac[sfb] < pretab[sfb]) break
                sfb++
            }
            if (sfb == SBPSY_l) {
                cod_info.preflag = 1
                sfb = 11
                while (sfb < SBPSY_l) {
                    scalefac[sfb] -= pretab[sfb]
                    sfb++
                }
            }
        }
    }

    sfb = 0
    while (sfb < cod_info.sfbdivide) {
        if (max_slen1 < scalefac[sfb]) max_slen1 = scalefac[sfb]
        sfb++
    }
    while (sfb < cod_info.sfbmax) {
        if (max_slen2 < scalefac[sfb]) max_slen2 = scalefac[sfb]
        sfb++
    }

    // loop over *all* possible values of scalefac_compress to find the one
    // which uses the smallest number of bits.  ISO would stop at first valid.
    if (DumpHook.enabled) {
        DumpHook.onSbc?.invoke(
            max_slen1, max_slen2, cod_info.sfbmax, cod_info.sfbdivide,
            cod_info.part2_length, cod_info.scalefac_compress, cod_info.preflag
        )
    }
    cod_info.part2_length = LARGE_BITS
    for (k in 0 until 16) {
        if (max_slen1 < slen1_n[k] && max_slen2 < slen2_n[k] && cod_info.part2_length > tab[k]) {
            cod_info.part2_length = tab[k]
            cod_info.scalefac_compress = k
        }
    }
    return if (cod_info.part2_length == LARGE_BITS) 1 else 0
}

/** takehiro.c: mpeg2_scale_bitcount() */
private fun mpeg2_scale_bitcount(gfc: LameInternalFlags, cod_info: GrInfo): Int {
    val table_number = if (cod_info.preflag != 0) 2 else 0
    val scalefac = cod_info.scalefac
    val row_in_table: Int
    val partition_table: IntArray
    var m0 = 0
    var m1 = 0
    var m2 = 0
    var m3 = 0

    if (cod_info.block_type == SHORT_TYPE) {
        row_in_table = 1
        partition_table = nr_of_sfb_block[table_number][1]
        var sfb = 0
        for (partition in 0 until 4) {
            val nr_sfb = partition_table[partition] / 3
            var mx = 0
            for (i in 0 until nr_sfb) {
                val base = sfb * 3
                val v0 = scalefac[base]
                val v1 = scalefac[base + 1]
                val v2 = scalefac[base + 2]
                if (v0 > mx) mx = v0
                if (v1 > mx) mx = v1
                if (v2 > mx) mx = v2
                sfb++
            }
            when (partition) {
                0 -> m0 = mx
                1 -> m1 = mx
                2 -> m2 = mx
                else -> m3 = mx
            }
        }
    } else {
        row_in_table = 0
        partition_table = nr_of_sfb_block[table_number][0]
        var sfb = 0
        for (partition in 0 until 4) {
            val nr_sfb = partition_table[partition]
            var mx = 0
            for (i in 0 until nr_sfb) {
                val v = scalefac[sfb++]
                if (v > mx) mx = v
            }
            when (partition) {
                0 -> m0 = mx
                1 -> m1 = mx
                2 -> m2 = mx
                else -> m3 = mx
            }
        }
    }

    val maxRange = max_range_sfac_tab[table_number]
    var over = 0
    if (m0 > maxRange[0]) over++
    if (m1 > maxRange[1]) over++
    if (m2 > maxRange[2]) over++
    if (m3 > maxRange[3]) over++

    if (over == 0) {
        cod_info.sfb_partition_table = partition_table
        val slen1 = mpeg2_log2tab[m0]
        val slen2 = mpeg2_log2tab[m1]
        val slen3 = mpeg2_log2tab[m2]
        val slen4 = mpeg2_log2tab[m3]
        cod_info.slen[0] = slen1
        cod_info.slen[1] = slen2
        cod_info.slen[2] = slen3
        cod_info.slen[3] = slen4

        when (table_number) {
            0 -> cod_info.scalefac_compress = (((slen1 * 5) + slen2) shl 4) + (slen3 shl 2) + slen4
            1 -> cod_info.scalefac_compress = 400 + (((slen1 * 5) + slen2) shl 2) + slen3
            2 -> cod_info.scalefac_compress = 500 + (slen1 * 3) + slen2
            else -> ERRORF(gfc, "intensity stereo not implemented yet\n")
        }
        cod_info.part2_length = slen1 * partition_table[0] +
            slen2 * partition_table[1] +
            slen3 * partition_table[2] +
            slen4 * partition_table[3]
    }
    return over
}

/** takehiro.c: scale_bitcount() */
fun scale_bitcount(gfc: LameInternalFlags, cod_info: GrInfo): Int =
    if (gfc.cfg.mode_gr == 2) mpeg1_scale_bitcount(gfc, cod_info)
    else mpeg2_scale_bitcount(gfc, cod_info)

/** takehiro.c: huffman_init() */
fun huffman_init(gfc: LameInternalFlags) {
    gfc.choose_table = ::choose_table_nonMMX

    var i = 2
    while (i <= 576) {
        var scfb_anz = 0
        // C: while (gfc->scalefac_band.l[++scfb_anz] < i);
        do {
            scfb_anz++
        } while (gfc.scalefac_band.l[scfb_anz] < i)

        var bv_index = subdv_table[scfb_anz][0]
        while (gfc.scalefac_band.l[bv_index + 1] > i) bv_index--

        if (bv_index < 0) {
            // everything is going to be encoded as region0: bigvalues < region0 < region1
            bv_index = subdv_table[scfb_anz][0]
        }

        gfc.sv_qnt.bv_scf[i - 2] = bv_index

        bv_index = subdv_table[scfb_anz][1]
        while (gfc.scalefac_band.l[bv_index + gfc.sv_qnt.bv_scf[i - 2] + 2] > i) bv_index--

        if (bv_index < 0) bv_index = subdv_table[scfb_anz][1]

        gfc.sv_qnt.bv_scf[i - 1] = bv_index

        i += 2
    }
}




