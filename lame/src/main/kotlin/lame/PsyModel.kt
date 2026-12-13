package lame

import kotlin.math.abs
import kotlin.math.floor

/*
 * psymodel.c -- the psychoacoustic model (L3psycho_anal_vbr path).
 *
 * Ported 1:1 from LAME 3.100 libmp3lame/psymodel.c.  Only the
 * `L3psycho_anal_vbr` model is transcribed: `L3psycho_anal_ns` lives in
 * psymodel.c behind `#if 0`-style dead code paths in 3.100 (it is commented
 * out in the C source) and `L3psycho_anal` (the non-VBR wrapper) does not
 * enter the encoder for the reference build.
 *
 * Dropped, per the porting rules:
 *   - every `if (plt)` block: `plotting_data` / `gfc->pinfo` belong to the
 *     frame analyzer, which is only reachable when cfg.analysis != 0;
 *   - the `#if 0` pre-echo-control variants (both are compiled out in C too);
 *   - `norm_s3_func()` (`#if 0`);
 *   - all `assert()`s and `init_mask_add_max_values()`'s assert-only body;
 *   - `LAME_ANALYSIS` branches.
 *
 * Numeric model (see PORTING.md): FLOAT/sample_t == Float, C `double` stays
 * Double.  Every place where C mixes a FLOAT with a double literal is written
 * here as an explicit double expression narrowed with `.toFloat()`, because the
 * double->float narrowing is part of the observable result.
 *
 * The floating point literal `LN_TO_LOG10` deserves a note: psymodel.c uses
 * `M_LN10/10` when the C library defines it, otherwise `0.2302585093`.  The
 * reference MSVC build does *not* define M_LN10 (verified with a probe build),
 * so the fallback literal is used; it differs from log(10)/10 in the 13th
 * digit, which is far above binary32 resolution and therefore observable.
 */

// ---------------------------------------------------------------------------
// psymodel.h / psymodel.c macros
// ---------------------------------------------------------------------------

private const val NSFIRLEN = 21

/** psymodel.c: `LN_TO_LOG10 (M_LN10/10)` -- M_LN10 is undefined on MSVC. */
private const val LN_TO_LOG10 = 0.2302585093

private const val DELBARK = 0.34 // double literal in the C header

/** psymodel.h: tuned for output level (sensitive to energy scale). */
private const val VO_SCALE = (1.0 / (14752 * 14752)) / (BLKSIZE / 2)

private const val temporalmask_sustain_sec = 0.01

private const val NS_PREECHO_ATT0 = 0.8
private const val NS_PREECHO_ATT1 = 0.6
private const val NS_PREECHO_ATT2 = 0.3

/**
 * `FAST_LOG10_X(x, 16.0f)` with the constant factor `(LOG2 / LOG10) * 16.0`
 * folded: `fast_log2()` is inlined into the convolution loop of
 * vbrpsy_compute_masking_l() where this factor is the only non-table work.
 * The product is exact in double (the `* 16.0` is a power of two), so the
 * result is bit-identical to the macro.
 */
private const val FAST_LOG10_16 = (LOG2 / LOG10) * 16.0

/** util.c: `LOG2_SIZE`/`LOG2_SIZE_L2` -- fast_log2() mantissa split (512 entries). */
private const val FAST_LOG2_SHIFT = 23 - 9
private const val FAST_LOG2_MASK = (1 shl FAST_LOG2_SHIFT) - 1
private const val FAST_LOG2_SCALE = 1.0f / (1 shl FAST_LOG2_SHIFT).toFloat()
/** `ma_max_i2` as a binary32 bit pattern; see the branchless select in maskAddFar(). */
private val MA_MAX_I2_BITS = ma_max_i2.toRawBits()

private const val NS_MSFIX = 3.5
private const val NSATTACKTHRE = 4.4
private const val NSATTACKTHRE_S = 25.0

/** psymodel.h: pre-echo control multipliers. */
private const val rpelev = 2
private const val rpelev2 = 16

/** psymodel.c is compiled with NDEBUG for the reference build. */

/**
 * C `Min(A, B)` where A is FLOAT and B is a `double` expression.
 *
 * The C macro compares in double (the FLOAT operand is promoted) and the
 * conditional expression has type double; the result is narrowed on
 * assignment.  Comparing in float instead could pick the other operand when
 * the value sits between the double and the rounded-to-float result.
 */
private fun MinF(a: FLOAT, b: Double): FLOAT = if (a.toDouble() < b) a else b.toFloat()

// ---------------------------------------------------------------------------
// small struct helpers (C copies these structs by value)
// ---------------------------------------------------------------------------

/** `III_psy_xmin` value copy (`last_thm[i] = psv->thm[i]`, `x.en = y.en`). */
private fun copyPsyXmin(dst: III_psy_xmin, src: III_psy_xmin) {
    src.l.copyInto(dst.l)
    for (i in 0 until SBMAX_s) src.s[i].copyInto(dst.s[i])
}

/** `memcpy(&gd->l_to_s, &gd->l, sizeof(gd->l_to_s))` -- the s3 pointer is shared. */
private fun copyPsyConstCB2SB(dst: PsyConstCB2SB, src: PsyConstCB2SB) {
    src.masking_lower.copyInto(dst.masking_lower)
    src.minval.copyInto(dst.minval)
    src.rnumlines.copyInto(dst.rnumlines)
    src.mld_cb.copyInto(dst.mld_cb)
    src.mld.copyInto(dst.mld)
    src.bo_weight.copyInto(dst.bo_weight)
    dst.attack_threshold = src.attack_threshold
    for (i in 0 until CBANDS) {
        dst.s3ind[i][0] = src.s3ind[i][0]
        dst.s3ind[i][1] = src.s3ind[i][1]
    }
    src.numlines.copyInto(dst.numlines)
    src.bm.copyInto(dst.bm)
    src.bo.copyInto(dst.bo)
    dst.npart = src.npart
    dst.n_sb = src.n_sb
    dst.s3 = src.s3
}

// ---------------------------------------------------------------------------
// psymodel.c: psycho_loudness_approx
// ---------------------------------------------------------------------------

/**
 * Loudness^2 approximation, used for the ATH auto-level adjustment.
 * `energy` holds BLKSIZE/2 frequency magnitudes squared.
 */
private fun psycho_loudness_approx(energy: FloatArray, eql_w: FloatArray): FLOAT {
    var loudness_power: FLOAT

    loudness_power = 0.0f
    /* apply weights to power in freq. bands */
    for (i in 0 until BLKSIZE / 2) loudness_power += energy[i] * eql_w[i]
    // FLOAT *= double -> double product, narrowed back to FLOAT
    loudness_power = (loudness_power.toDouble() * VO_SCALE).toFloat()

    return loudness_power
}

// ---------------------------------------------------------------------------
// psymodel.c: mask_add optimization
// ---------------------------------------------------------------------------

/** psymodel.c: mask_add_delta() */
private fun mask_add_delta(i: Int): Int = tab_mask_add_delta[i]

/**
 * psymodel.c: init_mask_add_max_values()
 *
 * The C body only contains asserts (compiled out with NDEBUG).  Kept so the
 * call order of psymodel_init() matches the original.
 */
private fun init_mask_add_max_values() {
}

/** psymodel.c: vbrpsy_mask_add() -- addition of simultaneous masking. */
private fun vbrpsy_mask_add(m1In: FLOAT, m2In: FLOAT, b: Int, delta: Int): FLOAT {
    var m1 = m1In
    var m2 = m2In
    val ratio: FLOAT

    if (m1 < 0) m1 = 0.0f
    if (m2 < 0) m2 = 0.0f
    if (m1 <= 0) return m2
    if (m2 <= 0) return m1
    if (m2 > m1) ratio = m2 / m1 else ratio = m1 / m2
    if (abs(b) <= delta) { /* approximately, 1 bark = 3 partitions */
        /* originally 'if(i > 8)' */
        if (ratio >= ma_max_i1) {
            return m1 + m2
        } else {
            val i = FAST_LOG10_X(ratio, 16.0f).toInt()
            return (m1 + m2) * table2[i]
        }
    }
    if (ratio < ma_max_i2) return m1 + m2
    if (m1 < m2) m1 = m2
    return m1
}

/**
 * psymodel.c: vbrpsy_mask_add() -- far half, i.e. |kk - b| > delta.
 *
 * The two halves are inlined into vbrpsy_compute_masking_l() so that the
 * `ecb` recurrence keeps its exact instruction mix.  Splitting them into pure
 * two-operand functions does not move any rounding point: the division and
 * the `m1 + m2` / max selection are identical to the C macro.
 */
@Suppress("NOTHING_TO_INLINE")
private inline fun maskAddFar(m1In: FLOAT, m2In: FLOAT): FLOAT {
    var m1 = m1In
    var m2 = m2In
    if (m1 < 0.0f) m1 = 0.0f
    if (m2 < 0.0f) m2 = 0.0f
    if (m1 <= 0.0f) return m2
    if (m2 <= 0.0f) return m1
    val ratio = if (m2 > m1) m2 / m1 else m1 / m2
    // Branchless selection of the C `if (ratio < ma_max_i2) m1 + m2 else Max`:
    // positive binary32 values order like their raw bit patterns, so the mask
    // is one subtract and one arithmetic shift.  Both candidates are computed
    // regardless; no rounding point moves (integer selection only).
    val a = m1.toRawBits()
    val b = m2.toRawBits()
    val mxMask = (a - b) shr 31
    val mxBits = (a and mxMask.inv()) or (b and mxMask)
    val sumMask = (ratio.toRawBits() - MA_MAX_I2_BITS) shr 31
    return Float.fromBits(((m1 + m2).toRawBits() and sumMask) or (mxBits and sumMask.inv()))
}

/** psymodel.c: vbrpsy_mask_add() -- near half, i.e. |kk - b| <= delta. */
@Suppress("NOTHING_TO_INLINE")
private inline fun maskAddNear(m1In: FLOAT, m2In: FLOAT, logTbl: FloatArray, tbl2: FloatArray): FLOAT {
    var m1 = m1In
    var m2 = m2In
    if (m1 < 0.0f) m1 = 0.0f
    if (m2 < 0.0f) m2 = 0.0f
    if (m1 <= 0.0f) return m2
    if (m2 <= 0.0f) return m1
    val ratio = if (m2 > m1) m2 / m1 else m1 / m2
    if (ratio >= ma_max_i1) return m1 + m2
    // FAST_LOG10_X(ratio, 16.0f) with fast_log2() inlined
    val fi = ratio.toRawBits()
    val mantisse = fi and 0x7fffff
    var log2val: FLOAT = (((fi shr 23) and 0xFF) - 0x7f).toFloat()
    var partial: FLOAT = (mantisse and FAST_LOG2_MASK).toFloat()
    partial *= FAST_LOG2_SCALE
    val logIdx = mantisse shr FAST_LOG2_SHIFT
    log2val += logTbl[logIdx] * (1.0f - partial) + logTbl[logIdx + 1] * partial
    val idx = (log2val * FAST_LOG10_16).toInt()
    return (m1 + m2) * tbl2[idx]
}

/**
 * psymodel.c: vbrpsy_compute_masking_l() -- per-band tail: average masking
 * over the band, long-block pre-echo control, nb_l1/nb_l2 history update and
 * the final thr[] clamp.  `ecb` is already scaled by avg_mask before the
 * pre-echo control, as in C.  Inlined so the paired and the single-band
 * convolution paths can share it at no cost.
 */
@Suppress("NOTHING_TO_INLINE")
private inline fun finishMaskingBand(
    b: Int,
    kkStart: Int,
    last: Int,
    ecbIn: FLOAT,
    maskingLower: FLOAT,
    max: FloatArray,
    minvalArr: FloatArray,
    nbL1: FloatArray,
    nbL2: FloatArray,
    thr: FloatArray,
    eb_l: FloatArray,
    btIsShort: Boolean,
    btIsNorm: Boolean,
    maskIdxPref: IntArray,
) {
    var dd = maskIdxPref[last + 1] - maskIdxPref[kkStart]
    val ddN = last - kkStart + 1
    dd = (1 + 2 * dd) / (2 * ddN)
    val avgMask = tab[dd] * 0.5f
    var ecb = ecbIn * avgMask

    var th: FLOAT
    if (btIsShort) {
        val ecbLimit = rpelev * nbL1[b]
        th = if (ecbLimit > 0) {
            Min(ecb, ecbLimit)
        } else {
            MinF(ecb, eb_l[b].toDouble() * NS_PREECHO_ATT2)
        }
    } else {
        var ecbLimit2 = rpelev2 * nbL2[b]
        var ecbLimit1 = rpelev * nbL1[b]
        if (ecbLimit2 <= 0) ecbLimit2 = ecb
        if (ecbLimit1 <= 0) ecbLimit1 = ecb
        val ecbLimit = if (btIsNorm) Min(ecbLimit1, ecbLimit2) else ecbLimit1
        th = Min(ecb, ecbLimit)
    }
    nbL2[b] = nbL1[b]
    nbL1[b] = ecb
    var x = max[b]
    x *= minvalArr[b]
    x *= avgMask
    if (th > x) th = x
    if (maskingLower > 1) th *= maskingLower
    if (th > eb_l[b]) th = eb_l[b]
    if (maskingLower < 1) th *= maskingLower
    thr[b] = th
}

// ---------------------------------------------------------------------------
// partition band -> scalefactor band mapping
// ---------------------------------------------------------------------------

/**
 * psymodel.c: convert_partition2scalefac()
 *
 * Partition band `bo_s[sfb]` sits at the transition from scalefactor band sfb
 * to sfb+1; enn and thmm have to be split between them.
 */
private fun convert_partition2scalefac(
    gd: PsyConstCB2SB,
    eb: FloatArray,
    thr: FloatArray,
    enn_out: FloatArray,
    thm_out: FloatArray,
) {
    var enn: FLOAT
    var thmm: FLOAT
    var sb: Int
    var b: Int
    val n = gd.n_sb

    enn = 0.0f
    thmm = 0.0f
    b = 0
    sb = 0
    while (sb < n) {
        val bo_sb = gd.bo[sb]
        val npart = gd.npart
        val b_lim = if (bo_sb < npart) bo_sb else npart
        while (b < b_lim) {
            enn += eb[b]
            thmm += thr[b]
            b++
        }
        if (b >= npart) {
            enn_out[sb] = enn
            thm_out[sb] = thmm
            ++sb
            break
        }
        /* at transition sfb -> sfb+1 */
        val w_curr = gd.bo_weight[sb]
        val w_next = 1.0f - w_curr
        enn += w_curr * eb[b]
        thmm += w_curr * thr[b]
        enn_out[sb] = enn
        thm_out[sb] = thmm
        enn = w_next * eb[b]
        thmm = w_next * thr[b]
        ++b
        ++sb
    }
    /* zero initialize the rest */
    while (sb < n) {
        enn_out[sb] = 0.0f
        thm_out[sb] = 0.0f
        ++sb
    }
}

/** psymodel.c: convert_partition2scalefac_s() */
private fun convert_partition2scalefac_s(
    gfc: LameInternalFlags,
    eb: FloatArray,
    thr: FloatArray,
    chn: Int,
    sblock: Int,
) {
    val psv = gfc.sv_psy
    val gds = gfc.cd_psy!!.s
    val enn = gfc.scratch.psyEnn
    val thm = gfc.scratch.psyThm
    convert_partition2scalefac(gds, eb, thr, enn, thm)
    val enS = psv.en[chn].s
    val thmS = psv.thm[chn].s
    for (sb in 0 until SBMAX_s) {
        enS[sb][sblock] = enn[sb]
        thmS[sb][sblock] = thm[sb]
    }
}

/** psymodel.c: convert_partition2scalefac_l() */
private fun convert_partition2scalefac_l(
    gfc: LameInternalFlags,
    eb: FloatArray,
    thr: FloatArray,
    chn: Int,
) {
    val psv = gfc.sv_psy
    val gdl = gfc.cd_psy!!.l
    val enn = psv.en[chn].l
    val thm = psv.thm[chn].l
    convert_partition2scalefac(gdl, eb, thr, enn, thm)
}

/** psymodel.c: convert_partition2scalefac_l_to_s() */
private fun convert_partition2scalefac_l_to_s(
    gfc: LameInternalFlags,
    eb: FloatArray,
    thr: FloatArray,
    chn: Int,
) {
    val psv = gfc.sv_psy
    val gds = gfc.cd_psy!!.l_to_s
    val enn = gfc.scratch.psyEnn
    val thm = gfc.scratch.psyThm
    convert_partition2scalefac(gds, eb, thr, enn, thm)
    val enS = psv.en[chn].s
    val thmS = psv.thm[chn].s
    val scale: FLOAT = (1.0 / 64.0).toFloat() /* C: `1. / 64.f` */
    for (sb in 0 until SBMAX_s) {
        val tmp_enn = enn[sb]
        val tmp_thm = thm[sb] * scale
        val eRow = enS[sb]
        val tRow = thmS[sb]
        eRow[0] = tmp_enn; eRow[1] = tmp_enn; eRow[2] = tmp_enn
        tRow[0] = tmp_thm; tRow[1] = tmp_thm; tRow[2] = tmp_thm
    }
}

// ---------------------------------------------------------------------------
// perceptual entropy
// ---------------------------------------------------------------------------

/** psymodel.c: NS_INTERP() */
private fun NS_INTERP(x: FLOAT, y: FLOAT, r: FLOAT): FLOAT {
    /* was pow((x),(r))*pow((y),1-(r)) */
    if (r >= 1.0f) return x /* 99.7% of the time */
    if (r <= 0.0f) return y
    if (y > 0.0f) return powf(x / y, r) * y /* rest of the time */
    return 0.0f /* never happens */
}

/** psymodel.c: pecalc_s() -- short block perceptual entropy. */
private fun pecalc_s(mr: III_psy_ratio, masking_lower: FLOAT): FLOAT {
    var pe_s: FLOAT

    pe_s = 1236.28f / 4
    for (sb in 0 until SBMAX_s - 1) {
        for (sblock in 0 until 3) {
            val thm = mr.thm.s[sb][sblock]
            if (thm > 0.0f) {
                val x = thm * masking_lower
                val en = mr.en.s[sb][sblock]
                if (en > x) {
                    if (en > x * 1e10f) {
                        // FLOAT += FLOAT * (10.0f * LOG10) where LOG10 is a double
                        pe_s = (pe_s.toDouble() + regcoef_s[sb].toDouble() * (10.0 * LOG10)).toFloat()
                    } else {
                        // C: pe_s += regcoef_s[sb] * FAST_LOG10(en / x); double add, then narrow
                    pe_s = (pe_s.toDouble() + regcoef_s[sb] * FAST_LOG10(en / x)).toFloat()
                    }
                }
            }
        }
    }

    return pe_s
}

/** psymodel.c: pecalc_l() -- long block perceptual entropy. */
private fun pecalc_l(mr: III_psy_ratio, masking_lower: FLOAT): FLOAT {
    var pe_l: FLOAT

    pe_l = 1124.23f / 4
    if (DumpHook.enabled) DumpHook.onPec?.invoke(0, masking_lower, mr.thm.l[0], mr.en.l[0], 0.0f)
    for (sb in 0 until SBMAX_l - 1) {
        val thm = mr.thm.l[sb]
        if (thm > 0.0f) {
            val x = thm * masking_lower
            val en = mr.en.l[sb]
            if (en > x) {
                if (en > x * 1e10f) {
                    pe_l = (pe_l.toDouble() + regcoef_l[sb].toDouble() * (10.0 * LOG10)).toFloat()
                } else {
                    // C: pe_l += regcoef_l[sb] * FAST_LOG10(en / x); double add, then narrow
                    pe_l = (pe_l.toDouble() + regcoef_l[sb] * FAST_LOG10(en / x)).toFloat()
                }
            }
        }
    }

    return pe_l
}

// ---------------------------------------------------------------------------
// energy / masking index per partition band
// ---------------------------------------------------------------------------

/** psymodel.c: calc_energy() */
private fun calc_energy(
    l: PsyConstCB2SB,
    fftenergy: FloatArray,
    eb: FloatArray,
    max: FloatArray,
    avg: FloatArray,
) {
    var j = 0
    val npart = l.npart
    val numlines = l.numlines
    val rnumlines = l.rnumlines

    for (b in 0 until npart) {
        val jEnd = j + numlines[b]
        var ebb: FLOAT = 0.0f
        var m: FLOAT = 0.0f
        while (j < jEnd) {
            val el = fftenergy[j]
            ebb += el
            if (m < el) m = el
            ++j
        }
        eb[b] = ebb
        max[b] = m
        avg[b] = ebb * rnumlines[b]
    }
}

/** psymodel.c: calc_mask_index_l() */
private fun calc_mask_index_l(
    gfc: LameInternalFlags,
    max: FloatArray,
    avg: FloatArray,
    mask_idx: IntArray,
) {
    val gdl = gfc.cd_psy!!.l
    var m: FLOAT
    var a: FLOAT
    var b: Int
    var k: Int
    val last_tab_entry = tab.size - 1 /* sizeof(tab)/sizeof(tab[0]) - 1 */

    b = 0
    a = avg[b] + avg[b + 1]
    if (a > 0.0f) {
        m = max[b]
        if (m < max[b + 1]) m = max[b + 1]
        a = 20.0f * (m * 2.0f - a) /
            (a * (gdl.numlines[b] + gdl.numlines[b + 1] - 1).toFloat())
        k = a.toInt()
        if (k > last_tab_entry) k = last_tab_entry
        mask_idx[b] = k
    } else {
        mask_idx[b] = 0
    }

    b = 1
    while (b < gdl.npart - 1) {
        a = avg[b - 1] + avg[b] + avg[b + 1]
        if (a > 0.0f) {
            m = max[b - 1]
            if (m < max[b]) m = max[b]
            if (m < max[b + 1]) m = max[b + 1]
            a = 20.0f * (m * 3.0f - a) /
                (a * (gdl.numlines[b - 1] + gdl.numlines[b] + gdl.numlines[b + 1] - 1).toFloat())
            k = a.toInt()
            if (k > last_tab_entry) k = last_tab_entry
            mask_idx[b] = k
        } else {
            mask_idx[b] = 0
        }
        b++
    }

    a = avg[b - 1] + avg[b]
    if (a > 0.0f) {
        m = max[b - 1]
        if (m < max[b]) m = max[b]
        a = 20.0f * (m * 2.0f - a) /
            (a * (gdl.numlines[b - 1] + gdl.numlines[b] - 1).toFloat())
        k = a.toInt()
        if (k > last_tab_entry) k = last_tab_entry
        mask_idx[b] = k
    } else {
        mask_idx[b] = 0
    }
}

// ---------------------------------------------------------------------------
// FFT wrappers (long and short block)
// ---------------------------------------------------------------------------

/**
 * psymodel.c: vbrpsy_compute_fft_l()
 *
 * In C `wsamp_l` is `FLOAT(*)[BLKSIZE]` pointing at `wsamp_L + ch01`, so
 * `(*wsamp_l)` is row `ch01` and `wsamp_l[1]` is row `ch01 + 1`.  That second
 * row is only touched in the `chn == 2` (mid/side) branch, where ch01 == 0.
 */
private fun vbrpsy_compute_fft_l(
    gfc: LameInternalFlags,
    buffer: Array<FloatArray>,
    chn: Int,
    gr_out: Int,
    fftenergy: FloatArray,
    wsamp_L: Array<FloatArray>,
    ch01: Int,
) {
    val psv = gfc.sv_psy
    var j: Int

    if (chn < 2) {
        fft_long(gfc, wsamp_L[ch01], chn, buffer)
    } else if (chn == 2) {
        val sqrt2_half: FLOAT = (SQRT2 * 0.5).toFloat() /* SQRT2 * 0.5f */
        /* FFT data for mid and side channel is derived from L & R */
        j = BLKSIZE - 1
        while (j >= 0) {
            val l = wsamp_L[ch01][j]
            val r = wsamp_L[ch01 + 1][j]
            wsamp_L[ch01][j] = (l + r) * sqrt2_half
            wsamp_L[ch01 + 1][j] = (l - r) * sqrt2_half
            --j
        }
    }

    /*********************************************************************
     *  compute energies
     *********************************************************************/
    fftenergy[0] = wsamp_L[ch01][0]
    fftenergy[0] *= fftenergy[0]

    j = BLKSIZE / 2 - 1
    while (j >= 0) {
        val re = wsamp_L[ch01][BLKSIZE / 2 - j]
        val im = wsamp_L[ch01][BLKSIZE / 2 + j]
        fftenergy[BLKSIZE / 2 - j] = (re * re + im * im) * 0.5f
        --j
    }
    /* total energy */
    var totalenergy: FLOAT = 0.0f
    for (jj in 11 until HBLKSIZE) totalenergy += fftenergy[jj]

    psv.tot_ener[chn] = totalenergy
}

/**
 * psymodel.c: vbrpsy_compute_fft_s()
 *
 * `wsamp_s` is `FLOAT(*)[3][BLKSIZE_s]` pointing at `wsamp_S + ch01`.
 */
private fun vbrpsy_compute_fft_s(
    gfc: LameInternalFlags,
    buffer: Array<FloatArray>,
    chn: Int,
    sblock: Int,
    fftenergy_s: Array<FloatArray>,
    wsamp_S: Array<Array<FloatArray>>,
    ch01: Int,
) {
    var j: Int

    if (sblock == 0 && chn < 2) {
        fft_short(gfc, wsamp_S[ch01], chn, buffer)
    }
    if (chn == 2) {
        val sqrt2_half: FLOAT = (SQRT2 * 0.5).toFloat() /* SQRT2 * 0.5f */
        /* FFT data for mid and side channel is derived from L & R */
        j = BLKSIZE_s - 1
        while (j >= 0) {
            val l = wsamp_S[ch01][sblock][j]
            val r = wsamp_S[ch01 + 1][sblock][j]
            wsamp_S[ch01][sblock][j] = (l + r) * sqrt2_half
            wsamp_S[ch01 + 1][sblock][j] = (l - r) * sqrt2_half
            --j
        }
    }

    /*********************************************************************
     *  compute energies
     *********************************************************************/
    fftenergy_s[sblock][0] = wsamp_S[ch01][sblock][0]
    fftenergy_s[sblock][0] *= fftenergy_s[sblock][0]
    j = BLKSIZE_s / 2 - 1
    while (j >= 0) {
        val re = wsamp_S[ch01][sblock][BLKSIZE_s / 2 - j]
        val im = wsamp_S[ch01][sblock][BLKSIZE_s / 2 + j]
        fftenergy_s[sblock][BLKSIZE_s / 2 - j] = (re * re + im * im) * 0.5f
        --j
    }
}

/**
 * psymodel.c: vbrpsy_compute_loudness_approximation_l()
 */
private fun vbrpsy_compute_loudness_approximation_l(
    gfc: LameInternalFlags,
    gr_out: Int,
    chn: Int,
    fftenergy: FloatArray,
) {
    val psv = gfc.sv_psy
    if (chn < 2) { /* no loudness for mid/side ch */
        gfc.ov_psy.loudness_sq[gr_out][chn] = psv.loudness_sq_save[chn]
        psv.loudness_sq_save[chn] = psycho_loudness_approx(fftenergy, gfc.ATH!!.eql_w)
    }
}

// ---------------------------------------------------------------------------
// attack detection / block type
// ---------------------------------------------------------------------------

/**
 * psymodel.c: vbrpsy_attack_detection()
 *
 * Applies an fs/4 high pass filter to the input, derives Mid/Side, and decides
 * whether the previous granule should use short blocks.
 *
 * `ns_attacks` is `[4][4]`, `sub_short_factor` is `[4][3]`, `uselongblock` is
 * `[2]`.  The `plt` (frame analyzer) blocks are dropped.
 */
private fun vbrpsy_attack_detection(
    gfc: LameInternalFlags,
    buffer: Array<FloatArray>,
    gr_out: Int,
    masking_ratio: Array<Array<III_psy_ratio>>,
    masking_MS_ratio: Array<Array<III_psy_ratio>>,
    energy: FloatArray,
    sub_short_factor: Array<FloatArray>,
    ns_attacks: Array<IntArray>,
    uselongblock: IntArray,
) {
    val sc = gfc.scratch
    val ns_hpfsmpl = sc.psyNsHpfSmpl
    val cfg = gfc.cfg
    val psv = gfc.sv_psy
    val n_chn_out = cfg.channels_out
    /* chn=2 and 3 = Mid and Side channels */
    val n_chn_psy = if (cfg.mode == MPEG_MODE_JOINT_STEREO) 4 else n_chn_out
    var chn: Int
    var i: Int
    var j: Int
    val fc = fircoef

    /* Don't copy the input buffer into a temporary buffer */
    /* unroll the loop 2 times */
    for (chn in 0 until n_chn_out) {
        /* apply high pass filter of fs/4 */
        val firbuf = buffer[chn]
        val hpf = ns_hpfsmpl[chn]
        val firOff = 576 - 350 - NSFIRLEN + 192
        // The C inner loop runs j = 0, 2, 4, 6, 8 (5 fixed iterations) and the
        // coefficients fc[0..9] are loop invariants: hoist them and expand the
        // five steps.  Each accumulator keeps its own addition order.
        val fc0 = fc[0]
        val fc1 = fc[1]
        val fc2 = fc[2]
        val fc3 = fc[3]
        val fc4 = fc[4]
        val fc5 = fc[5]
        val fc6 = fc[6]
        val fc7 = fc[7]
        val fc8 = fc[8]
        val fc9 = fc[9]
        for (i in 0 until 576) {
            val base = firOff + i
            var sum1: FLOAT = firbuf[base + 10]
            var sum2: FLOAT = 0.0f
            sum1 += fc0 * (firbuf[base] + firbuf[base + 21])
            sum2 += fc1 * (firbuf[base + 1] + firbuf[base + 20])
            sum1 += fc2 * (firbuf[base + 2] + firbuf[base + 19])
            sum2 += fc3 * (firbuf[base + 3] + firbuf[base + 18])
            sum1 += fc4 * (firbuf[base + 4] + firbuf[base + 17])
            sum2 += fc5 * (firbuf[base + 5] + firbuf[base + 16])
            sum1 += fc6 * (firbuf[base + 6] + firbuf[base + 15])
            sum2 += fc7 * (firbuf[base + 7] + firbuf[base + 14])
            sum1 += fc8 * (firbuf[base + 8] + firbuf[base + 13])
            sum2 += fc9 * (firbuf[base + 9] + firbuf[base + 12])
            hpf[i] = sum1 + sum2
        }
        copyPsyXmin(masking_ratio[gr_out][chn].en, psv.en[chn])
        copyPsyXmin(masking_ratio[gr_out][chn].thm, psv.thm[chn])
        if (n_chn_psy > 2) {
            /* MS maskings */
            copyPsyXmin(masking_MS_ratio[gr_out][chn].en, psv.en[chn + 2])
            copyPsyXmin(masking_MS_ratio[gr_out][chn].thm, psv.thm[chn + 2])
        }
    }
    val attack_intensity = sc.psyAttackIntensity
    val en_subshort = sc.psyEnSubshort
    val en_short = sc.psyEnShort
    for (chn in 0 until n_chn_psy) {
        attack_intensity.fill(0.0f)
        en_subshort.fill(0.0f)
        en_short[0] = 0.0f; en_short[1] = 0.0f; en_short[2] = 0.0f; en_short[3] = 0.0f
        val pf = ns_hpfsmpl[chn and 1]
        var pfi = 0
        var ns_uselongblock = 1

        if (chn == 2) {
            val h0 = ns_hpfsmpl[0]
            val h1 = ns_hpfsmpl[1]
            i = 0
            j = 576
            while (j > 0) {
                val l = h0[i]
                val r = h1[i]
                h0[i] = l + r
                h1[i] = l - r
                ++i
                --j
            }
        }
        /***************************************************************
         * determine the block type (window type)
         ***************************************************************/
        /* calculate energies of each sub-shortblocks */
        for (i in 0 until 3) {
            en_subshort[i] = psv.last_en_subshort[chn][i + 6]
            attack_intensity[i] = en_subshort[i] / psv.last_en_subshort[chn][i + 4]
            en_short[0] += en_subshort[i]
        }

        for (i in 0 until 9) {
            val pfe = pfi + 576 / 9
            var p: FLOAT = 1.0f
            while (pfi < pfe) {
                val v = abs(pf[pfi])
                if (p < v) p = v
                pfi++
            }
            psv.last_en_subshort[chn][i] = p
            en_subshort[i + 3] = p
            en_short[1 + i / 3] += p
            if (p > en_subshort[i + 3 - 2]) {
                p = p / en_subshort[i + 3 - 2]
            } else if (en_subshort[i + 3 - 2] > p * 10.0f) {
                p = en_subshort[i + 3 - 2] / (p * 10.0f)
            } else {
                p = 0.0f
            }
            attack_intensity[i + 3] = p
        }

        /* pulse like signal detection for fatboy.wav and so on */
        for (i in 0 until 3) {
            val enn = en_subshort[i * 3 + 3] + en_subshort[i * 3 + 4] + en_subshort[i * 3 + 5]
            var factor: FLOAT = 1.0f
            if (en_subshort[i * 3 + 5] * 6 < enn) {
                factor *= 0.5f
                if (en_subshort[i * 3 + 4] * 6 < enn) {
                    factor *= 0.5f
                }
            }
            sub_short_factor[chn][i] = factor
        }

        /* compare energies between sub-shortblocks */
        run {
            val x = gfc.cd_psy!!.attack_threshold[chn]
            for (k in 0 until 12) {
                if (ns_attacks[chn][k / 3] == 0) {
                    if (attack_intensity[k] > x) {
                        ns_attacks[chn][k / 3] = (k % 3) + 1
                    }
                }
            }
        }
        /* should have energy change between short blocks, in order to avoid periodic signals */
        /* Good samples to show the effect are Trumpet test songs */
        /* GB: tuned (1) to avoid too many short blocks for test sample TRUMPET */
        /* RH: tuned (2) to let enough short blocks through for test sample FSOL and SNAPS */
        for (i in 1 until 4) {
            val u = en_short[i - 1]
            val v = en_short[i]
            val m = Max(u, v)
            if (m < 40000.0f) { /* (2) */
                if (u < 1.7f * v && v < 1.7f * u) { /* (1) */
                    if (i == 1 && ns_attacks[chn][0] <= ns_attacks[chn][i]) {
                        ns_attacks[chn][0] = 0
                    }
                    ns_attacks[chn][i] = 0
                }
            }
        }

        if (ns_attacks[chn][0] <= psv.last_attacks[chn]) {
            ns_attacks[chn][0] = 0
        }

        if (psv.last_attacks[chn] == 3 ||
            ns_attacks[chn][0] + ns_attacks[chn][1] + ns_attacks[chn][2] + ns_attacks[chn][3] != 0
        ) {
            ns_uselongblock = 0

            if (ns_attacks[chn][1] != 0 && ns_attacks[chn][0] != 0) {
                ns_attacks[chn][1] = 0
            }
            if (ns_attacks[chn][2] != 0 && ns_attacks[chn][1] != 0) {
                ns_attacks[chn][2] = 0
            }
            if (ns_attacks[chn][3] != 0 && ns_attacks[chn][2] != 0) {
                ns_attacks[chn][3] = 0
            }
        }

        if (chn < 2) {
            uselongblock[chn] = ns_uselongblock
        } else {
            if (ns_uselongblock == 0) {
                uselongblock[0] = 0
                uselongblock[1] = 0
            }
        }

        /* there is a one granule delay.  Copy maskings computed last call
         * into masking_ratio to return to calling program.
         */
        energy[chn] = psv.tot_ener[chn]
    }
}

/** psymodel.c: vbrpsy_skip_masking_s() */
private fun vbrpsy_skip_masking_s(gfc: LameInternalFlags, chn: Int, sblock: Int) {
    if (sblock == 0) {
        val nbs2 = gfc.sv_psy.nb_s2[chn]
        val nbs1 = gfc.sv_psy.nb_s1[chn]
        val n = gfc.cd_psy!!.s.npart
        for (b in 0 until n) nbs2[b] = nbs1[b]
    }
}

/** psymodel.c: vbrpsy_calc_mask_index_s() */
private fun vbrpsy_calc_mask_index_s(
    gfc: LameInternalFlags,
    max: FloatArray,
    avg: FloatArray,
    mask_idx: IntArray,
) {
    val gds = gfc.cd_psy!!.s
    var m: FLOAT
    var a: FLOAT
    var b: Int
    var k: Int
    val last_tab_entry = tab.size - 1 /* dimension_of(tab) - 1 */

    b = 0
    a = avg[b] + avg[b + 1]
    if (a > 0.0f) {
        m = max[b]
        if (m < max[b + 1]) m = max[b + 1]
        a = 20.0f * (m * 2.0f - a) /
            (a * (gds.numlines[b] + gds.numlines[b + 1] - 1).toFloat())
        k = a.toInt()
        if (k > last_tab_entry) k = last_tab_entry
        mask_idx[b] = k
    } else {
        mask_idx[b] = 0
    }

    b = 1
    while (b < gds.npart - 1) {
        a = avg[b - 1] + avg[b] + avg[b + 1]
        if (a > 0.0) { /* sic: double literal in the C source */
            m = max[b - 1]
            if (m < max[b]) m = max[b]
            if (m < max[b + 1]) m = max[b + 1]
            a = 20.0f * (m * 3.0f - a) /
                (a * (gds.numlines[b - 1] + gds.numlines[b] + gds.numlines[b + 1] - 1).toFloat())
            k = a.toInt()
            if (k > last_tab_entry) k = last_tab_entry
            mask_idx[b] = k
        } else {
            mask_idx[b] = 0
        }
        b++
    }

    a = avg[b - 1] + avg[b]
    if (a > 0.0f) {
        m = max[b - 1]
        if (m < max[b]) m = max[b]
        a = 20.0f * (m * 2.0f - a) /
            (a * (gds.numlines[b - 1] + gds.numlines[b] - 1).toFloat())
        k = a.toInt()
        if (k > last_tab_entry) k = last_tab_entry
        mask_idx[b] = k
    } else {
        mask_idx[b] = 0
    }
}

/** psymodel.c: vbrpsy_compute_masking_s() */
private fun vbrpsy_compute_masking_s(
    gfc: LameInternalFlags,
    fftenergy_s: Array<FloatArray>,
    eb: FloatArray,
    thr: FloatArray,
    chn: Int,
    sblock: Int,
) {
    val psv = gfc.sv_psy
    val gds = gfc.cd_psy!!.s
    val sc = gfc.scratch
    val max = sc.psyMax
    val avg = sc.psyAvg
    val mask_idx_s = sc.psyMaskIdxS
    val fftE = fftenergy_s[sblock]
    val npart = gds.npart
    val numlines = gds.numlines
    val rnumlines = gds.rnumlines
    val s3 = gds.s3
    val s3ind = gds.s3ind
    val mlArr = gds.masking_lower
    val minvalArr = gds.minval
    val qntMl = gfc.sv_qnt.masking_lower
    val tabArr = tab
    val nbS1 = psv.nb_s1[chn]
    val nbS2 = psv.nb_s2[chn]
    var i: Int
    var j: Int
    var b: Int

    j = 0
    b = 0
    while (b < npart) {
        var ebb: FLOAT = 0.0f
        var m: FLOAT = 0.0f
        val n = numlines[b]
        i = 0
        while (i < n) {
            val el = fftE[j]
            ebb += el
            if (m < el) m = el
            ++i
            ++j
        }
        eb[b] = ebb
        max[b] = m
        avg[b] = ebb * rnumlines[b]
        ++b
    }
    vbrpsy_calc_mask_index_s(gfc, max, avg, mask_idx_s)
    j = 0
    b = 0
    while (b < npart) {
        val ind = s3ind[b]
        var kk = ind[0]
        val last = ind[1]
        val delta = tab_mask_add_delta[mask_idx_s[b]]
        var dd: Int
        var dd_n: Int
        var x: FLOAT
        var ecb: FLOAT
        var avg_mask: FLOAT
        val masking_lower = mlArr[b] * qntMl

        dd = mask_idx_s[kk]
        dd_n = 1
        ecb = s3[j] * eb[kk] * tabArr[mask_idx_s[kk]]
        ++j
        ++kk
        while (kk <= last) {
            val mi = mask_idx_s[kk]
            dd += mi
            dd_n += 1
            x = s3[j] * eb[kk] * tabArr[mi]
            ecb = vbrpsy_mask_add(ecb, x, kk - b, delta)
            ++j
            ++kk
        }
        dd = (1 + 2 * dd) / (2 * dd_n)
        avg_mask = tabArr[dd] * 0.5f
        ecb *= avg_mask
        /* `#if 0` pre-echo control is compiled out; threshold is stored as is */
        var th = ecb
        nbS2[b] = nbS1[b]
        nbS1[b] = ecb
        x = max[b]
        x *= minvalArr[b]
        x *= avg_mask
        if (th > x) th = x
        if (masking_lower > 1) th *= masking_lower
        if (th > eb[b]) th = eb[b]
        if (masking_lower < 1) th *= masking_lower
        thr[b] = th
        ++b
    }
    while (b < CBANDS) {
        eb[b] = 0.0f
        thr[b] = 0.0f
        ++b
    }
}

/** psymodel.c: vbrpsy_compute_masking_l() */
private fun vbrpsy_compute_masking_l(
    gfc: LameInternalFlags,
    fftenergy: FloatArray,
    eb_l: FloatArray,
    thr: FloatArray,
    chn: Int,
) {
    val psv = gfc.sv_psy
    val gdl = gfc.cd_psy!!.l
    val sc = gfc.scratch
    val max = sc.psyMax
    val avg = sc.psyAvg
    val mask_idx_l = sc.psyMaskIdxL
    var k: Int

    /*********************************************************************
     *    Calculate the energy and the tonality of each partition.
     *********************************************************************/
    calc_energy(gdl, fftenergy, eb_l, max, avg)
    calc_mask_index_l(gfc, max, avg, mask_idx_l)

    /*********************************************************************
     *      convolve the partitioned energy and unpredictability
     *      with the spreading function, s3_l[b][k]
     ********************************************************************/
    val npart = gdl.npart
    val s3 = gdl.s3
    val s3ind = gdl.s3ind
    val mlArr = gdl.masking_lower
    val minvalArr = gdl.minval
    val qntMl = gfc.sv_qnt.masking_lower
    val tabArr = tab
    val deltaTab = tab_mask_add_delta
    val tbl2 = table2
    val logTbl = log_table
    val nbL1 = psv.nb_l1[chn]
    val nbL2 = psv.nb_l2[chn]
    val btOld = psv.blocktype_old[chn and 0x01]
    val btIsShort = btOld == SHORT_TYPE
    val btIsNorm = btOld == NORM_TYPE

    /* Hoist the two indirections out of the inner loop: maskTabVal[i] is
     * tab[mask_idx_l[i]] and maskIdxPref[i] is the prefix sum of mask_idx_l.
     * The per-band accumulator `dd += mask_idx_l[kk]` therefore becomes one
     * subtraction, and the inner loop reads maskTabVal[kk] directly. */
    val maskIdxPref = sc.psyMaskIdxPref
    val maskTabVal = sc.psyMaskTabVal
    maskIdxPref[0] = 0
    var prefAcc = 0
    for (i in 0 until npart) {
        val mi = mask_idx_l[i]
        maskTabVal[i] = tabArr[mi]
        prefAcc += mi
        maskIdxPref[i + 1] = prefAcc
    }

    /* Convolve two partition bands at a time.  The bands are independent:
     * each reads only s3/eb_l/maskTabVal and writes only its own nb_l1,
     * nb_l2 and thr slot, while the "b >= npart" zeroing below never touches
     * a band index reachable from s3ind.  Interleaving therefore preserves
     * every per-band iteration order and every rounding point.  The two `ecb`
     * chains are the point of the pairing: each update `ecb = mask_add(ecb, x)`
     * contains a float division (~11 cycles) that the next update of the same
     * band has to wait for, so running a second chain alongside keeps the
     * divider fed and hides that latency.  The shared s3[] cursor stays
     * sequential: band b reads s3[kBase0 + i] and band b+1 the following len0
     * entries, exactly the flat order init_s3_values() laid them out in. */
    k = 0
    var bb = 0
    while (bb + 1 < npart) {
        val b1 = bb + 1
        val ind0 = s3ind[bb]
        val kkStart0 = ind0[0]
        val last0 = ind0[1]
        val ind1 = s3ind[b1]
        val kkStart1 = ind1[0]
        val last1 = ind1[1]
        val len0 = last0 - kkStart0 + 1
        val len1 = last1 - kkStart1 + 1
        val kBase0 = k
        val kBase1 = k + len0
        k = kBase1 + len1

        var ecb0: FLOAT = s3[kBase0] * eb_l[kkStart0] * maskTabVal[kkStart0]
        var ecb1: FLOAT = s3[kBase1] * eb_l[kkStart1] * maskTabVal[kkStart1]

        /* Iteration indices at which |kk - b| <= delta holds for each band
         * (kk = kkStart + i); empty when delta < 0. */
        val nLo0 = bb - deltaTab[mask_idx_l[bb]] - kkStart0
        val nHi0 = bb + deltaTab[mask_idx_l[bb]] - kkStart0
        val nLo1 = b1 - deltaTab[mask_idx_l[b1]] - kkStart1
        val nHi1 = b1 + deltaTab[mask_idx_l[b1]] - kkStart1

        /* Bands differ by a few partitions; zip the common prefix, then run
         * the remaining 1-2 iterations of the longer band on its own. */
        val sharedLast = if (len0 < len1) len0 - 1 else len1 - 1
        var i = 1
        var kk0 = kkStart0 + 1
        var kk1 = kkStart1 + 1
        while (i <= sharedLast) {
            val x0 = s3[kBase0 + i] * eb_l[kk0] * maskTabVal[kk0]
            val x1 = s3[kBase1 + i] * eb_l[kk1] * maskTabVal[kk1]
            ecb0 = if (i >= nLo0 && i <= nHi0) maskAddNear(ecb0, x0, logTbl, tbl2) else maskAddFar(ecb0, x0)
            ecb1 = if (i >= nLo1 && i <= nHi1) maskAddNear(ecb1, x1, logTbl, tbl2) else maskAddFar(ecb1, x1)
            ++i
            ++kk0
            ++kk1
        }
        if (len0 > len1) {
            while (i < len0) {
                val x0 = s3[kBase0 + i] * eb_l[kk0] * maskTabVal[kk0]
                ecb0 = if (i >= nLo0 && i <= nHi0) maskAddNear(ecb0, x0, logTbl, tbl2) else maskAddFar(ecb0, x0)
                ++i
                ++kk0
            }
        } else if (len1 > len0) {
            while (i < len1) {
                val x1 = s3[kBase1 + i] * eb_l[kk1] * maskTabVal[kk1]
                ecb1 = if (i >= nLo1 && i <= nHi1) maskAddNear(ecb1, x1, logTbl, tbl2) else maskAddFar(ecb1, x1)
                ++i
                ++kk1
            }
        }

        finishMaskingBand(
            bb, kkStart0, last0, ecb0, mlArr[bb] * qntMl, max, minvalArr,
            nbL1, nbL2, thr, eb_l, btIsShort, btIsNorm, maskIdxPref
        )
        finishMaskingBand(
            b1, kkStart1, last1, ecb1, mlArr[b1] * qntMl, max, minvalArr,
            nbL1, nbL2, thr, eb_l, btIsShort, btIsNorm, maskIdxPref
        )
        bb += 2
    }
    if (bb < npart) {
        /* Odd number of bands: the last one is convolved on its own. */
        val ind = s3ind[bb]
        val kkStart = ind[0]
        val last = ind[1]
        val delta = deltaTab[mask_idx_l[bb]]
        val farLow = bb - delta
        val farHigh = bb + delta
        var ecb: FLOAT = s3[k] * eb_l[kkStart] * maskTabVal[kkStart]
        var kk = kkStart + 1
        ++k
        while (kk <= last) {
            val x = s3[k] * eb_l[kk] * maskTabVal[kk]
            ecb = if (kk >= farLow && kk <= farHigh) maskAddNear(ecb, x, logTbl, tbl2) else maskAddFar(ecb, x)
            ++k
            ++kk
        }
        finishMaskingBand(
            bb, kkStart, last, ecb, mlArr[bb] * qntMl, max, minvalArr,
            nbL1, nbL2, thr, eb_l, btIsShort, btIsNorm, maskIdxPref
        )
        ++bb
    }
    var b = npart
    while (b < CBANDS) {
        eb_l[b] = 0.0f
        thr[b] = 0.0f
        ++b
    }
}

/** psymodel.c: vbrpsy_compute_block_type() */
private fun vbrpsy_compute_block_type(cfg: SessionConfig, uselongblock: IntArray) {
    if (cfg.short_blocks == SHORT_BLOCK_COUPLED /* force both channels to use the same block type */
        /* this is necessary if the frame is to be encoded in ms_stereo.  */
        /* But even without ms_stereo, FhG  does this */
        && !(uselongblock[0] != 0 && uselongblock[1] != 0)
    ) {
        uselongblock[0] = 0
        uselongblock[1] = 0
    }

    for (chn in 0 until cfg.channels_out) {
        /* disable short blocks */
        if (cfg.short_blocks == SHORT_BLOCK_DISPENSED) {
            uselongblock[chn] = 1
        }
        if (cfg.short_blocks == SHORT_BLOCK_FORCED) {
            uselongblock[chn] = 0
        }
    }
}

/** psymodel.c: vbrpsy_apply_block_type() */
private fun vbrpsy_apply_block_type(
    psv: PsyStateVar_t,
    nch: Int,
    uselongblock: IntArray,
    blocktype_d: IntArray,
) {
    /* update the blocktype of the previous granule, since it depends on what
     * happend in this granule */
    for (chn in 0 until nch) {
        var blocktype = NORM_TYPE
        /* disable short blocks */

        if (uselongblock[chn] != 0) {
            /* no attack : use long blocks */
            if (psv.blocktype_old[chn] == SHORT_TYPE) blocktype = STOP_TYPE
        } else {
            /* attack : use short blocks */
            blocktype = SHORT_TYPE
            if (psv.blocktype_old[chn] == NORM_TYPE) {
                psv.blocktype_old[chn] = START_TYPE
            }
            if (psv.blocktype_old[chn] == STOP_TYPE) psv.blocktype_old[chn] = SHORT_TYPE
        }

        blocktype_d[chn] = psv.blocktype_old[chn] /* value returned to calling program */
        psv.blocktype_old[chn] = blocktype /* save for next call to l3psy_anal */
    }
}

/**
 * psymodel.c: vbrpsy_compute_MS_thresholds()
 *
 * Compute M/S thresholds from Johnston & Ferreira 1992 ICASSP paper.
 */
private fun vbrpsy_compute_MS_thresholds(
    eb: Array<FloatArray>,
    thr: Array<FloatArray>,
    cb_mld: FloatArray,
    ath_cb: FloatArray,
    athlower: FLOAT,
    msfix: FLOAT,
    n: Int,
) {
    val msfix2: FLOAT = msfix * 2.0f
    var rside: FLOAT
    var rmid: FLOAT

    for (b in 0 until n) {
        val ebM = eb[2][b]
        val ebS = eb[3][b]
        val thmL = thr[0][b]
        val thmR = thr[1][b]
        var thmM = thr[2][b]
        var thmS = thr[3][b]

        /* use this fix if L & R masking differs by 2db or less */
        /* if db = 10*log10(x2/x1) < 2 */
        /* if (x2 < 1.58*x1) { */
        if (thmL <= 1.58f * thmR && thmR <= 1.58f * thmL) {
            val mld_m = cb_mld[b] * ebS
            val mld_s = cb_mld[b] * ebM
            val tmp_m = Min(thmS, mld_m)
            val tmp_s = Min(thmM, mld_s)
            rmid = Max(thmM, tmp_m)
            rside = Max(thmS, tmp_s)
        } else {
            rmid = thmM
            rside = thmS
        }
        if (msfix > 0.0f) {
            /***************************************************************/
            /* Adjust M/S maskings if user set "msfix"                     */
            /***************************************************************/
            /* Naoki Shibata 2000 */
            var thmLR: FLOAT
            var thmMS: FLOAT
            val ath = ath_cb[b] * athlower
            val tmp_l = Max(thmL, ath)
            val tmp_r = Max(thmR, ath)
            thmLR = Min(tmp_l, tmp_r)
            thmM = Max(rmid, ath)
            thmS = Max(rside, ath)
            thmMS = thmM + thmS
            if (thmMS > 0.0f && thmLR * msfix2 < thmMS) {
                val f = thmLR * msfix2 / thmMS
                thmM *= f
                thmS *= f
            }
            rmid = Min(thmM, rmid)
            rside = Min(thmS, rside)
        }
        if (rmid > ebM) {
            rmid = ebM
        }
        if (rside > ebS) {
            rside = ebS
        }
        thr[2][b] = rmid
        thr[3][b] = rside
    }
}

// ---------------------------------------------------------------------------
// L3psycho_anal_vbr
// ---------------------------------------------------------------------------

/**
 * psymodel.c: L3psycho_anal_vbr()
 *
 * Computes the psycho acoustics, delayed by one granule.  Returns maskings and
 * energies for each scalefactor band, the block type, PE and the correlation
 * measures.  Always returns 0 (the caller ignores the value).
 */
fun L3psycho_anal_vbr(
    gfc: LameInternalFlags,
    buffer: Array<FloatArray>,
    gr_out: Int,
    masking_ratio: Array<Array<III_psy_ratio>>,
    masking_MS_ratio: Array<Array<III_psy_ratio>>,
    percep_entropy: FloatArray,
    percep_MS_entropy: FloatArray,
    energy: FloatArray,
    blocktype_d: IntArray,
): Int {
    val cfg = gfc.cfg
    val psv = gfc.sv_psy
    val gdl = gfc.cd_psy!!.l
    val gds = gfc.cd_psy!!.s
    val sc = gfc.scratch

    val last_thm = sc.psyLastThm

    /* fft and energy calculation   */
    val wsamp_L = sc.psyWsampL
    val wsamp_S = sc.psyWsampS
    val fftenergy = sc.psyFftEnergy
    val fftenergy_s = sc.psyFftEnergyS
    val eb = sc.psyEb
    val thr = sc.psyThr

    val sub_short_factor = sc.psySubShortFactor
    var thmm: FLOAT
    val pcfact: FLOAT = 0.6f
    val ath_factor: FLOAT =
        if (cfg.msfix > 0.0f) cfg.ATH_offset_factor * gfc.ATH!!.adjust_factor else 1.0f

    /* block type  */
    val ns_attacks = sc.psyNsAttacks
    ns_attacks[0].fill(0)
    ns_attacks[1].fill(0)
    ns_attacks[2].fill(0)
    ns_attacks[3].fill(0)
    val uselongblock = sc.psyUseLongBlock
    uselongblock[0] = 0
    uselongblock[1] = 0

    /* usual variables like loop indices, etc..    */
    var chn: Int
    var sb: Int
    var sblock: Int

    /* chn=2 and 3 = Mid and Side channels */
    val n_chn_psy = if (cfg.mode == MPEG_MODE_JOINT_STEREO) 4 else cfg.channels_out

    for (i in 0 until 4) copyPsyXmin(last_thm[i], psv.thm[i])

    vbrpsy_attack_detection(
        gfc, buffer, gr_out, masking_ratio, masking_MS_ratio, energy,
        sub_short_factor, ns_attacks, uselongblock
    )

    vbrpsy_compute_block_type(cfg, uselongblock)

    /* LONG BLOCK CASE */
    for (chn in 0 until n_chn_psy) {
        val ch01 = chn and 0x01

        vbrpsy_compute_fft_l(gfc, buffer, chn, gr_out, fftenergy, wsamp_L, ch01)
        vbrpsy_compute_loudness_approximation_l(gfc, gr_out, chn, fftenergy)
        vbrpsy_compute_masking_l(gfc, fftenergy, eb[chn], thr[chn], chn)
    }
    if (cfg.mode == MPEG_MODE_JOINT_STEREO) {
        if (uselongblock[0] + uselongblock[1] == 2) {
            vbrpsy_compute_MS_thresholds(
                eb, thr, gdl.mld_cb, gfc.ATH!!.cb_l, ath_factor, cfg.msfix, gdl.npart
            )
        }
    }
    /* TODO: apply adaptive ATH masking here ?? */
    for (chn in 0 until n_chn_psy) {
        convert_partition2scalefac_l(gfc, eb[chn], thr[chn], chn)
        convert_partition2scalefac_l_to_s(gfc, eb[chn], thr[chn], chn)
    }

    /* SHORT BLOCKS CASE */
    run {
        val force_short_block_calc = gfc.cd_psy!!.force_short_block_calc
        sblock = 0
        while (sblock < 3) {
            for (chn in 0 until n_chn_psy) {
                val ch01 = chn and 0x01
                if (uselongblock[ch01] != 0 && force_short_block_calc == 0) {
                    vbrpsy_skip_masking_s(gfc, chn, sblock)
                } else {
                    /* compute masking thresholds for short blocks */
                    vbrpsy_compute_fft_s(gfc, buffer, chn, sblock, fftenergy_s, wsamp_S, ch01)
                    vbrpsy_compute_masking_s(gfc, fftenergy_s, eb[chn], thr[chn], chn, sblock)
                }
            }
            if (cfg.mode == MPEG_MODE_JOINT_STEREO) {
                if (uselongblock[0] + uselongblock[1] == 0) {
                    vbrpsy_compute_MS_thresholds(
                        eb, thr, gds.mld_cb, gfc.ATH!!.cb_s, ath_factor, cfg.msfix, gds.npart
                    )
                }
            }
            /* TODO: apply adaptive ATH masking here ?? */
            for (chn in 0 until n_chn_psy) {
                val ch01 = chn and 0x01
                if (uselongblock[ch01] == 0 || force_short_block_calc != 0) {
                    convert_partition2scalefac_s(gfc, eb[chn], thr[chn], chn, sblock)
                }
            }
            ++sblock
        }

        /****   short block pre-echo control   ****/
        val att1 = (NS_PREECHO_ATT1 * pcfact).toFloat()
        val att2 = (NS_PREECHO_ATT2 * pcfact).toFloat()
        for (chn in 0 until n_chn_psy) {
            val psvThmS = psv.thm[chn].s
            val lastThmS = last_thm[chn].s
            val attacks = ns_attacks[chn]
            val lastAtt = psv.last_attacks[chn]
            val ssf = sub_short_factor[chn]
            for (sb in 0 until SBMAX_s) {
                val psvSb = psvThmS[sb]
                val lastSb = lastThmS[sb]
                var new0 = 0.0f
                var new1 = 0.0f
                var new2 = 0.0f
                var prev_thm: FLOAT
                var t1: FLOAT
                var t2: FLOAT
                for (sblock2 in 0 until 3) {
                    thmm = psvSb[sblock2]
                    // FLOAT *= double literal
                    thmm = (thmm.toDouble() * NS_PREECHO_ATT0).toFloat()

                    t1 = thmm
                    t2 = thmm

                    prev_thm = when (sblock2) {
                        0 -> lastSb[2]
                        1 -> new0
                        else -> new1
                    }
                    if (attacks[sblock2] >= 2 || attacks[sblock2 + 1] == 1) {
                        t1 = NS_INTERP(prev_thm, thmm, att1)
                    }
                    thmm = Min(t1, thmm)
                    if (attacks[sblock2] == 1) {
                        t2 = NS_INTERP(prev_thm, thmm, att2)
                    } else if ((sblock2 == 0 && lastAtt == 3) ||
                        (sblock2 > 0 && attacks[sblock2 - 1] == 3)
                    ) { /* 2nd preceeding block */
                        prev_thm = when (sblock2) {
                            0 -> lastSb[1]
                            1 -> lastSb[2]
                            else -> new0
                        }
                        t2 = NS_INTERP(prev_thm, thmm, att2)
                    }

                    thmm = Min(t1, thmm)
                    thmm = Min(t2, thmm)

                    /* pulse like signal detection for fatboy.wav and so on */
                    thmm *= ssf[sblock2]

                    when (sblock2) {
                        0 -> new0 = thmm
                        1 -> new1 = thmm
                        else -> new2 = thmm
                    }
                }
                psvSb[0] = new0
                psvSb[1] = new1
                psvSb[2] = new2
            }
        }
    }
    for (chn in 0 until n_chn_psy) {
        psv.last_attacks[chn] = ns_attacks[chn][2]
    }

    /***************************************************************
     * determine final block type
     ***************************************************************/
    vbrpsy_apply_block_type(psv, cfg.channels_out, uselongblock, blocktype_d)

    /*********************************************************************
     * compute the value of PE to return ... no delay and advance
     *********************************************************************/
    for (chn in 0 until n_chn_psy) {
        val type: Int
        val mr: III_psy_ratio
        val ppe: FloatArray
        val ppeIdx: Int

        if (chn > 1) {
            ppe = percep_MS_entropy /* C: `ppe = percep_MS_entropy - 2` */
            ppeIdx = chn - 2
            type = if (blocktype_d[0] == SHORT_TYPE || blocktype_d[1] == SHORT_TYPE) {
                SHORT_TYPE
            } else {
                NORM_TYPE
            }
            mr = masking_MS_ratio[gr_out][chn - 2]
        } else {
            ppe = percep_entropy
            ppeIdx = chn
            type = blocktype_d[chn]
            mr = masking_ratio[gr_out][chn]
        }
        if (type == SHORT_TYPE) {
            ppe[ppeIdx] = pecalc_s(mr, gfc.sv_qnt.masking_lower)
        } else {
            ppe[ppeIdx] = pecalc_l(mr, gfc.sv_qnt.masking_lower)
        }
    }
    return 0
}

// ---------------------------------------------------------------------------
// init-time table construction
// ---------------------------------------------------------------------------

/** psymodel.c: s3_func() -- the spreading function, in units of energy. */
private fun s3_func(bark: FLOAT): FLOAT {
    var tempx: FLOAT
    var x: FLOAT
    var tempy: FLOAT
    var temp: FLOAT

    tempx = bark
    if (tempx >= 0) tempx *= 3.0f else tempx *= 1.5f

    if (tempx >= 0.5f && tempx <= 2.5f) {
        temp = tempx - 0.5f /* `tempx - 0.5` rounded to FLOAT */
        // 8.0 * (temp * temp - 2.0 * temp); `temp * temp` stays FLOAT in C
        x = (8.0 * ((temp * temp).toDouble() - 2.0 * temp)).toFloat()
    } else {
        x = 0.0f
    }
    tempx = (tempx + 0.474).toFloat() /* `tempx += 0.474` */
    tempy = (15.811389 + 7.5 * tempx -
        17.5 * sqrt(1.0 + (tempx * tempx).toDouble())).toFloat()

    if (tempy <= -60.0f) return 0.0f

    // tempx = exp((x + tempy) * LN_TO_LOG10)
    tempx = exp(((x + tempy) * LN_TO_LOG10)).toFloat()

    /* Normalization.  The spreading function should be normalized so that:
       +inf
       /
       |  s3 [ bark ]  d(bark)   =  1
       /
       -inf
     */
    tempx = (tempx / 0.6609193).toFloat()
    return tempx
}

/** psymodel.c: stereo_demask() -- setup stereo demasking thresholds. */
private fun stereo_demask(f: Double): FLOAT {
    /* formula reverse enginerred from plot in paper */
    var arg = freq2bark(f.toFloat()).toDouble()
    arg = (Min(arg, 15.5) / 15.5)

    return pow(10.0, 1.25 * (1 - cos(PI * arg)) - 2.5).toFloat()
}

/**
 * psymodel.c: init_numline()
 *
 * Fills numlines, rnumlines, npart, n_sb, mld_cb, bm, bo, bo_weight and mld.
 *
 * In C `sfreq` is a by-value FLOAT parameter that is divided by fft_size;
 * `mdct_freq_frac` and `deltafreq` are computed from the original value first.
 */
private fun init_numline(
    gd: PsyConstCB2SB,
    sfreqIn: FLOAT,
    fft_size: Int,
    mdct_size: Int,
    sbmax: Int,
    scalepos: IntArray,
) {
    val b_frq = FloatArray(CBANDS + 1)
    val mdct_freq_frac: FLOAT = sfreqIn / (2.0f * mdct_size)
    val deltafreq: FLOAT = fft_size.toFloat() / (2.0f * mdct_size)
    val partition = IntArray(HBLKSIZE)
    var i: Int
    var j: Int
    var ni: Int
    var sfb: Int
    var sfreq: FLOAT = sfreqIn / fft_size.toFloat() /* `sfreq /= fft_size` */

    j = 0
    ni = 0
    /* compute numlines, the number of spectral lines in each partition band */
    /* each partition band should be about DELBARK wide. */
    i = 0
    while (i < CBANDS) {
        val bark1: FLOAT = freq2bark(sfreq * j.toFloat())
        var j2: Int
        val nl: Int

        b_frq[i] = sfreq * j.toFloat()

        j2 = j
        while ((freq2bark(sfreq * j2.toFloat()) - bark1).toDouble() < DELBARK &&
            j2 <= fft_size / 2
        ) {
            j2++
        }

        nl = j2 - j
        gd.numlines[i] = nl
        gd.rnumlines[i] = if (nl > 0) 1.0f / nl.toFloat() else 0.0f

        ni = i + 1

        while (j < j2) {
            partition[j] = i
            j++
        }
        if (j > fft_size / 2) {
            j = fft_size / 2
            ++i
            break
        }
        ++i
    }
    b_frq[i] = sfreq * j.toFloat()

    gd.n_sb = sbmax
    gd.npart = ni

    j = 0
    i = 0
    while (i < gd.npart) {
        val nl = gd.numlines[i]
        val freq = sfreq * (j + nl / 2).toFloat()
        gd.mld_cb[i] = stereo_demask(freq.toDouble())
        j += nl
        ++i
    }
    while (i < CBANDS) {
        gd.mld_cb[i] = 1.0f
        ++i
    }

    for (sfb in 0 until sbmax) {
        var i1: Int
        var i2: Int
        val bo: Int
        val start = scalepos[sfb]
        val end = scalepos[sfb + 1]

        i1 = floor(0.5 + deltafreq.toDouble() * (start - 0.5)).toInt()
        if (i1 < 0) i1 = 0
        i2 = floor(0.5 + deltafreq.toDouble() * (end - 0.5)).toInt()

        if (i2 > fft_size / 2) i2 = fft_size / 2

        bo = partition[i2]
        gd.bm[sfb] = (partition[i1] + partition[i2]) / 2
        gd.bo[sfb] = bo

        /* calculate how much of this band belongs to current scalefactor band */
        run {
            val f_tmp = mdct_freq_frac * end.toFloat()
            var bo_w = (f_tmp - b_frq[bo]) / (b_frq[bo + 1] - b_frq[bo])
            if (bo_w < 0) {
                bo_w = 0.0f
            } else {
                if (bo_w > 1) {
                    bo_w = 1.0f
                }
            }
            gd.bo_weight[sfb] = bo_w
        }
        gd.mld[sfb] = stereo_demask((mdct_freq_frac * start.toFloat()).toDouble())
    }
}

/** psymodel.c: compute_bark_values() -- bark values of each critical band. */
private fun compute_bark_values(
    gd: PsyConstCB2SB,
    sfreqIn: FLOAT,
    fft_size: Int,
    bval: FloatArray,
    bval_width: FloatArray,
) {
    var j = 0
    val ni = gd.npart
    val sfreq: FLOAT = sfreqIn / fft_size.toFloat() /* `sfreq /= fft_size` */
    for (k in 0 until ni) {
        val w = gd.numlines[k]
        var bark1: FLOAT
        var bark2: FLOAT

        bark1 = freq2bark(sfreq * j.toFloat())
        bark2 = freq2bark(sfreq * (j + w - 1).toFloat())
        bval[k] = ((bark1 + bark2) * 0.5).toFloat() /* `.5 * (bark1 + bark2)` */

        bark1 = freq2bark((sfreq * (j - 0.5)).toFloat())
        bark2 = freq2bark((sfreq * (j + w - 0.5)).toFloat())
        bval_width[k] = bark2 - bark1
        j += w
    }
}

/**
 * psymodel.c: init_s3_values()
 *
 * Builds the compressed spreading function and its per-band index range.
 * `gd.s3ind` receives the [first,last] non-zero column range, `gd.s3` the
 * concatenated non-zero values.  Returns -1 in C when calloc fails; Kotlin
 * always has storage, so this only ever returns 0.
 */
private fun init_s3_values(
    gd: PsyConstCB2SB,
    npart: Int,
    bval: FloatArray,
    bval_width: FloatArray,
    norm: FloatArray,
): Int {
    val s3 = Array(CBANDS) { FloatArray(CBANDS) }
    /* The s3 array is not linear in the bark scale.
     * bval[x] should be used to get the bark value.
     */
    var numberOfNoneZero = 0

    /* s[i][j], the value of the spreading function,
     * centered at band j (masker), for band i (maskee)
     *
     * i.e.: sum over j to spread into signal barkval=i
     * NOTE: i and j are used opposite as in the ISO docs
     */
    for (i in 0 until npart) {
        for (j in 0 until npart) {
            val v = s3_func(bval[i] - bval[j]) * bval_width[j]
            s3[i][j] = v * norm[i]
        }
    }
    for (i in 0 until npart) {
        var j = 0
        while (j < npart) {
            if (s3[i][j] > 0.0f) break
            j++
        }
        gd.s3ind[i][0] = j

        j = npart - 1
        while (j > 0) {
            if (s3[i][j] > 0.0f) break
            j--
        }
        gd.s3ind[i][1] = j
        numberOfNoneZero += (gd.s3ind[i][1] - gd.s3ind[i][0] + 1)
    }
    val p = FloatArray(numberOfNoneZero)
    gd.s3 = p

    var k = 0
    for (i in 0 until npart) {
        for (j in gd.s3ind[i][0]..gd.s3ind[i][1]) {
            p[k] = s3[i][j]
            k++
        }
    }

    return 0
}

// ---------------------------------------------------------------------------
// psymodel_init
// ---------------------------------------------------------------------------

/**
 * psymodel.c: psymodel_init()
 *
 * Computes the psychoacoustic model constants for the configured sample rate
 * and ATH settings.  Returns 0 on success (negative on allocation failure in C,
 * which cannot happen here).
 */
fun psymodel_init(gfp: LameGlobalFlags): Int {
    val gfc = gfp.internal_flags!!
    val cfg = gfc.cfg
    val psv = gfc.sv_psy
    val gd: PsyConst_t
    var i: Int
    var j: Int
    var b: Int
    var sb: Int
    var k: Int
    val bvl_a: FLOAT = 13.0f
    val bvl_b: FLOAT = 24.0f
    val snr_l_a: FLOAT = 0.0f
    val snr_l_b: FLOAT = 0.0f
    val snr_s_a: FLOAT = -8.25f
    val snr_s_b: FLOAT = -4.5f

    val bval = FloatArray(CBANDS)
    val bval_width = FloatArray(CBANDS)
    val norm = FloatArray(CBANDS)
    val sfreq: FLOAT = cfg.samplerate_out.toFloat()

    val xav: FLOAT = 10.0f
    val xbv: FLOAT = 12.0f
    val minval_low: FLOAT = 0.0f - cfg.minval

    if (gfc.cd_psy != null) {
        return 0
    }
    // C expects the caller (lame_init_params) to have allocated gfc->ATH; the
    // port allocates it on demand so the model can be initialised standalone.
    if (gfc.ATH == null) gfc.ATH = ATH_t()

    gd = PsyConst_t()
    gfc.cd_psy = gd

    gd.force_short_block_calc = gfp.experimentalZ

    psv.blocktype_old[0] = NORM_TYPE /* the vbr header is long blocks */
    psv.blocktype_old[1] = NORM_TYPE

    for (i in 0 until 4) {
        for (j in 0 until CBANDS) {
            psv.nb_l1[i][j] = 1.0e20f
            psv.nb_l2[i][j] = 1.0e20f
            psv.nb_s1[i][j] = 1.0f
            psv.nb_s2[i][j] = 1.0f
        }
        for (sb in 0 until SBMAX_l) {
            psv.en[i].l[sb] = 1.0e20f
            psv.thm[i].l[sb] = 1.0e20f
        }
        for (j in 0 until 3) {
            for (sb in 0 until SBMAX_s) {
                psv.en[i].s[sb][j] = 1.0e20f
                psv.thm[i].s[sb][j] = 1.0e20f
            }
            psv.last_attacks[i] = 0
        }
        for (j in 0 until 9) psv.last_en_subshort[i][j] = 10.0f
    }

    /* init. for loudness approx. -jd 2001 mar 27 */
    psv.loudness_sq_save[0] = 0.0f
    psv.loudness_sq_save[1] = 0.0f

    /*************************************************************************
     * now compute the psychoacoustic model specific constants
     ************************************************************************/
    /* compute numlines, bo, bm, bval, bval_width, mld */
    init_numline(gd.l, sfreq, BLKSIZE, 576, SBMAX_l, gfc.scalefac_band.l)
    compute_bark_values(gd.l, sfreq, BLKSIZE, bval, bval_width)

    /* compute the spreading function */
    for (i in 0 until gd.l.npart) {
        var snr: Double = snr_l_a.toDouble()
        if (bval[i] >= bvl_a) {
            snr = (snr_l_b * (bval[i] - bvl_a) / (bvl_b - bvl_a) +
                snr_l_a * (bvl_b - bval[i]) / (bvl_b - bvl_a)).toDouble()
        }
        norm[i] = pow(10.0, snr / 10.0).toFloat()
    }
    i = init_s3_values(gd.l, gd.l.npart, bval, bval_width, norm)
    if (i != 0) return i

    /* compute long block specific values, ATH and MINVAL */
    j = 0
    for (npart_i in 0 until gd.l.npart) {
        var x: Double
        var kk: Int

        /* ATH */
        x = FLOAT_MAX.toDouble()
        kk = 0
        while (kk < gd.l.numlines[npart_i]) {
            val freq: FLOAT = (sfreq * j.toFloat() / (1000.0 * BLKSIZE)).toFloat()
            var level: FLOAT
            /* freq = Min(.1,freq); *//* ATH below 100 Hz constant, not further climbing */
            /* scale to FFT units; returned value is in dB */
            level = ATHformula(cfg, freq * 1000.0f) - 20.0f
            level = pow(10.0, 0.1 * level.toDouble()).toFloat() /* dB -> energy */
            level *= gd.l.numlines[npart_i].toFloat()
            if (x > level) x = level.toDouble()
            ++kk
            ++j
        }
        gfc.ATH!!.cb_l[npart_i] = x.toFloat()

        /* MINVAL.
           For low freq, the strength of the masking is limited by minval
           this is an ISO MPEG1 thing, dont know if it is really needed
         */
        x = 20.0 * (bval[npart_i] / xav - 1.0)
        if (x > 6) {
            x = 30.0
        }
        if (x < minval_low.toDouble()) {
            x = minval_low.toDouble()
        }
        if (cfg.samplerate_out < 44000) {
            x = 30.0
        }
        x -= 8.0
        gd.l.minval[npart_i] = (pow(10.0, x / 10.0) * gd.l.numlines[npart_i]).toFloat()
    }

    /************************************************************************
     * do the same things for short blocks
     ************************************************************************/
    init_numline(gd.s, sfreq, BLKSIZE_s, 192, SBMAX_s, gfc.scalefac_band.s)
    compute_bark_values(gd.s, sfreq, BLKSIZE_s, bval, bval_width)

    /* SNR formula. short block is normalized by SNR. is it still right ? */
    j = 0
    for (npart_i in 0 until gd.s.npart) {
        var x: Double
        var snr: Double = snr_s_a.toDouble()
        if (bval[npart_i] >= bvl_a) {
            snr = (snr_s_b * (bval[npart_i] - bvl_a) / (bvl_b - bvl_a) +
                snr_s_a * (bvl_b - bval[npart_i]) / (bvl_b - bvl_a)).toDouble()
        }
        norm[npart_i] = pow(10.0, snr / 10.0).toFloat()

        /* ATH */
        x = FLOAT_MAX.toDouble()
        var kk = 0
        while (kk < gd.s.numlines[npart_i]) {
            val freq: FLOAT = (sfreq * j.toFloat() / (1000.0 * BLKSIZE_s)).toFloat()
            var level: FLOAT
            level = ATHformula(cfg, freq * 1000.0f) - 20.0f
            level = pow(10.0, 0.1 * level.toDouble()).toFloat()
            level *= gd.s.numlines[npart_i].toFloat()
            if (x > level) x = level.toDouble()
            ++kk
            ++j
        }
        gfc.ATH!!.cb_s[npart_i] = x.toFloat()

        /* MINVAL. */
        x = 7.0 * (bval[npart_i] / xbv - 1.0)
        if (bval[npart_i] > xbv) {
            x *= 1 + log(1 + x) * 3.1
        }
        if (bval[npart_i] < xbv) {
            x *= 1 + log(1 - x) * 2.3
        }
        if (x > 6) {
            x = 30.0
        }
        if (x < minval_low.toDouble()) {
            x = minval_low.toDouble()
        }
        if (cfg.samplerate_out < 44000) {
            x = 30.0
        }
        x -= 8.0
        gd.s.minval[npart_i] = (pow(10.0, x / 10.0) * gd.s.numlines[npart_i]).toFloat()
    }

    i = init_s3_values(gd.s, gd.s.npart, bval, bval_width, norm)
    if (i != 0) return i

    init_mask_add_max_values()
    init_fft(gfc)

    /* setup temporal masking */
    gd.decay = exp(-1.0 * LOG10 / (temporalmask_sustain_sec * sfreq / 192.0)).toFloat()

    run {
        var msfix: FLOAT
        msfix = NS_MSFIX.toFloat()
        if (cfg.use_safe_joint_stereo != 0) msfix = 1.0f
        if (fabs(cfg.msfix.toDouble()) > 0.0) msfix = cfg.msfix
        cfg.msfix = msfix

        /* spread only from npart_l bands.  Normally, we use the spreading
         * function to convolve from npart_l down to npart_l bands
         */
        for (b in 0 until gd.l.npart) {
            if (gd.l.s3ind[b][1] > gd.l.npart - 1) gd.l.s3ind[b][1] = gd.l.npart - 1
        }
    }

    /*  prepare for ATH auto adjustment:
     *  we want to decrease the ATH by 12 dB per second
     */
    run {
        val frame_duration = 576.0 * cfg.mode_gr / sfreq
        gfc.ATH!!.decay = pow(10.0, -12.0 / 10.0 * frame_duration).toFloat()
    }
    gfc.ATH!!.adjust_factor = 0.01f /* minimum, for leading low loudness */
    gfc.ATH!!.adjust_limit = 1.0f /* on lead, allow adjust up to maximum */

    if (cfg.ATHtype != -1) {
        /* compute equal loudness weights (eql_w) */
        var freq: FLOAT
        val freq_inc: FLOAT = cfg.samplerate_out.toFloat() / BLKSIZE.toFloat()
        var eql_balance: FLOAT = 0.0f
        freq = 0.0f
        for (ii in 0 until BLKSIZE / 2) {
            /* convert ATH dB to relative power (not dB) */
            /*  to determine eql_w */
            freq += freq_inc
            gfc.ATH!!.eql_w[ii] =
                (1.0 / pow(10.0, (ATHformula(cfg, freq) / 10).toDouble())).toFloat()
            eql_balance += gfc.ATH!!.eql_w[ii]
        }
        eql_balance = (1.0 / eql_balance).toFloat()
        var ii = BLKSIZE / 2
        while (ii-- > 0) { /* scale weights */
            gfc.ATH!!.eql_w[ii] *= eql_balance
        }
    }

    /* short block attack threshold */
    run {
        var x = gfp.attackthre
        var y = gfp.attackthre_s
        if (x < 0) {
            x = NSATTACKTHRE.toFloat()
        }
        if (y < 0) {
            y = NSATTACKTHRE_S.toFloat()
        }
        gd.attack_threshold[0] = x
        gd.attack_threshold[1] = x
        gd.attack_threshold[2] = x
        gd.attack_threshold[3] = y
    }
    run {
        var sk_s = -10.0f
        var sk_l = -4.7f
        if (gfp.VBR_q < 4) {
            sk_l = sk[0]
            sk_s = sk[0]
        } else {
            sk_l = sk[gfp.VBR_q] + gfp.VBR_q_frac * (sk[gfp.VBR_q] - sk[gfp.VBR_q + 1])
            sk_s = sk_l
        }
        b = 0
        while (b < gd.s.npart) {
            val m: Float = (gd.s.npart - b).toFloat() / gd.s.npart.toFloat()
            gd.s.masking_lower[b] = powf(10.0f, sk_s * m * 0.1f)
            b++
        }
        while (b < CBANDS) {
            gd.s.masking_lower[b] = 1.0f
            ++b
        }
        b = 0
        while (b < gd.l.npart) {
            val m: Float = (gd.l.npart - b).toFloat() / gd.l.npart.toFloat()
            gd.l.masking_lower[b] = powf(10.0f, sk_l * m * 0.1f)
            b++
        }
        while (b < CBANDS) {
            gd.l.masking_lower[b] = 1.0f
            ++b
        }
    }
    copyPsyConstCB2SB(gd.l_to_s, gd.l)
    init_numline(gd.l_to_s, sfreq, BLKSIZE, 192, SBMAX_s, gfc.scalefac_band.s)
    return 0
}


