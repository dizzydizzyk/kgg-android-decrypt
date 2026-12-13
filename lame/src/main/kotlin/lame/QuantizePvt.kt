package lame

/*
 * quantize_pvt.c -- ATH derivation, bit allocation among channels, the
 * distortion measurement that drives the outer loop.
 *
 * Ported 1:1 from LAME 3.100 libmp3lame/quantize_pvt.c.  The frame-analyzer
 * functions (`set_pinfo`, `set_frame_pinfo`) only fill `gfc.pinfo`, which the
 * encoder never reads, so they are not ported.
 *
 * The startup tables `pow43`, `adj43asm`, `ipow20`, `pow20` are embedded from
 * the C build (FloatTables.kt); `iteration_init` therefore does not recompute
 * them.
 */

private const val NSATHSCALE = 100 // assuming dynamic range=96dB, this should be 92

/** quantize_pvt.c: ATHmdct() */
private fun ATHmdct(cfg: SessionConfig, f: FLOAT): FLOAT {
    var ath: FLOAT = ATHformula(cfg, f)

    if (cfg.ATHfixpoint > 0) {
        ath -= cfg.ATHfixpoint
    } else {
        ath -= NSATHSCALE.toFloat()
    }
    ath += cfg.ATH_offset_db

    // modify the MDCT scaling for the ATH and convert to energy
    ath = powf(10.0f, ath * 0.1f)
    return ath
}

/** quantize_pvt.c: compute_ath() */
internal fun compute_ath(gfc: LameInternalFlags) {
    val cfg = gfc.cfg
    val ATH = gfc.ATH!!
    val samp_freq: FLOAT = cfg.samplerate_out.toFloat()

    for (sfb in 0 until SBMAX_l) {
        val start = gfc.scalefac_band.l[sfb]
        val end = gfc.scalefac_band.l[sfb + 1]
        ATH.l[sfb] = FLOAT_MAX
        for (i in start until end) {
            val freq: FLOAT = (i * samp_freq) / (2 * 576).toFloat()
            val ATH_f = ATHmdct(cfg, freq)
            ATH.l[sfb] = Min(ATH.l[sfb], ATH_f)
        }
    }

    for (sfb in 0 until PSFB21) {
        val start = gfc.scalefac_band.psfb21[sfb]
        val end = gfc.scalefac_band.psfb21[sfb + 1]
        ATH.psfb21[sfb] = FLOAT_MAX
        for (i in start until end) {
            val freq: FLOAT = (i * samp_freq) / (2 * 576).toFloat()
            val ATH_f = ATHmdct(cfg, freq)
            ATH.psfb21[sfb] = Min(ATH.psfb21[sfb], ATH_f)
        }
    }

    for (sfb in 0 until SBMAX_s) {
        val start = gfc.scalefac_band.s[sfb]
        val end = gfc.scalefac_band.s[sfb + 1]
        ATH.s[sfb] = FLOAT_MAX
        for (i in start until end) {
            val freq: FLOAT = (i * samp_freq) / (2 * 192).toFloat()
            val ATH_f = ATHmdct(cfg, freq)
            ATH.s[sfb] = Min(ATH.s[sfb], ATH_f)
        }
        ATH.s[sfb] *= (gfc.scalefac_band.s[sfb + 1] - gfc.scalefac_band.s[sfb]).toFloat()
    }

    for (sfb in 0 until PSFB12) {
        val start = gfc.scalefac_band.psfb12[sfb]
        val end = gfc.scalefac_band.psfb12[sfb + 1]
        ATH.psfb12[sfb] = FLOAT_MAX
        for (i in start until end) {
            val freq: FLOAT = (i * samp_freq) / (2 * 192).toFloat()
            val ATH_f = ATHmdct(cfg, freq)
            ATH.psfb12[sfb] = Min(ATH.psfb12[sfb], ATH_f)
        }
        // not sure about the following
        ATH.psfb12[sfb] *= (gfc.scalefac_band.s[13] - gfc.scalefac_band.s[12]).toFloat()
    }

    // no-ATH mode: reduce ATH to -200 dB
    if (cfg.noATH != 0) {
        for (sfb in 0 until SBMAX_l) ATH.l[sfb] = 1E-20f
        for (sfb in 0 until PSFB21) ATH.psfb21[sfb] = 1E-20f
        for (sfb in 0 until SBMAX_s) ATH.s[sfb] = 1E-20f
        for (sfb in 0 until PSFB12) ATH.psfb12[sfb] = 1E-20f
    }

    ATH.floor = (10.0 * log10(ATHmdct(cfg, -1.0f).toDouble())).toFloat()
    ATH.cachedAdjustValid = false
}

/** quantize_pvt.c: iteration_init() */
fun iteration_init(gfc: LameInternalFlags) {
    val cfg = gfc.cfg
    val l3_side = gfc.l3_side

    if (gfc.iteration_init_init == 0) {
        gfc.iteration_init_init = 1

        l3_side.main_data_begin = 0
        compute_ath(gfc)

        // pow43 / adj43asm / ipow20 / pow20 come from FloatTables.kt (dumped
        // from the C build), so there is nothing to recompute here.

        huffman_init(gfc)
        init_xrpow_core_init(gfc)

        val sel = 1 // all modes behave like vbr-new

        // long
        var i = 0
        var db: FLOAT = cfg.adjust_bass_db + payload_long[sel][0]
        var adjust: FLOAT = powf(10.0f, db * 0.1f)
        while (i <= 6) {
            gfc.sv_qnt.longfact[i] = adjust
            i++
        }
        db = cfg.adjust_alto_db + payload_long[sel][1]
        adjust = powf(10.0f, db * 0.1f)
        while (i <= 13) {
            gfc.sv_qnt.longfact[i] = adjust
            i++
        }
        db = cfg.adjust_treble_db + payload_long[sel][2]
        adjust = powf(10.0f, db * 0.1f)
        while (i <= 20) {
            gfc.sv_qnt.longfact[i] = adjust
            i++
        }
        db = cfg.adjust_sfb21_db + payload_long[sel][3]
        adjust = powf(10.0f, db * 0.1f)
        while (i < SBMAX_l) {
            gfc.sv_qnt.longfact[i] = adjust
            i++
        }

        // short
        i = 0
        db = cfg.adjust_bass_db + payload_short[sel][0]
        adjust = powf(10.0f, db * 0.1f)
        while (i <= 2) {
            gfc.sv_qnt.shortfact[i] = adjust
            i++
        }
        db = cfg.adjust_alto_db + payload_short[sel][1]
        adjust = powf(10.0f, db * 0.1f)
        while (i <= 6) {
            gfc.sv_qnt.shortfact[i] = adjust
            i++
        }
        db = cfg.adjust_treble_db + payload_short[sel][2]
        adjust = powf(10.0f, db * 0.1f)
        while (i <= 11) {
            gfc.sv_qnt.shortfact[i] = adjust
            i++
        }
        db = cfg.adjust_sfb21_db + payload_short[sel][3]
        adjust = powf(10.0f, db * 0.1f)
        while (i < SBMAX_s) {
            gfc.sv_qnt.shortfact[i] = adjust
            i++
        }
    }
}

/**
 * quantize_pvt.c: on_pe()
 *
 * Allocate bits among the channels based on PE.  `targ_bits[ch]` is filled in
 * and the maximum number of bits for this granule is returned.
 */
fun on_pe(
    gfc: LameInternalFlags,
    pe: Array<FloatArray>,
    targ_bits: IntArray,
    mean_bits: Int,
    gr: Int,
    cbr: Int,
): Int {
    val cfg = gfc.cfg
    val sc = gfc.scratch
    var extra_bits = 0
    val tbits: Int
    var bits: Int
    val add_bits = sc.qntAddBits
    add_bits[0] = 0
    add_bits[1] = 0
    var max_bits: Int

    // allocate targ_bits for granule
    val tbitsArr = sc.qntResvTbits
    val extraArr = sc.qntResvExtra
    ResvMaxBits(gfc, mean_bits, tbitsArr, extraArr, cbr)
    tbits = tbitsArr[0]
    extra_bits = extraArr[0]

    max_bits = tbits + extra_bits
    if (max_bits > MAX_BITS_PER_GRANULE) max_bits = MAX_BITS_PER_GRANULE

    bits = 0
    for (ch in 0 until cfg.channels_out) {
        // allocate bits for each channel
        targ_bits[ch] = Min(MAX_BITS_PER_CHANNEL, tbits / cfg.channels_out)

        add_bits[ch] = (targ_bits[ch] * pe[gr][ch] / 700.0 - targ_bits[ch]).toInt()

        // at most increase bits by 1.5*average
        if (add_bits[ch] > mean_bits * 3 / 4) add_bits[ch] = mean_bits * 3 / 4
        if (add_bits[ch] < 0) add_bits[ch] = 0

        if (add_bits[ch] + targ_bits[ch] > MAX_BITS_PER_CHANNEL)
            add_bits[ch] = Max(0, MAX_BITS_PER_CHANNEL - targ_bits[ch])

        bits += add_bits[ch]
    }
    if (bits > extra_bits && bits > 0) {
        for (ch in 0 until cfg.channels_out) {
            add_bits[ch] = extra_bits * add_bits[ch] / bits
        }
    }

    for (ch in 0 until cfg.channels_out) {
        targ_bits[ch] += add_bits[ch]
        extra_bits -= add_bits[ch]
    }

    bits = 0
    for (ch in 0 until cfg.channels_out) bits += targ_bits[ch]

    if (bits > MAX_BITS_PER_GRANULE) {
        for (ch in 0 until cfg.channels_out) {
            targ_bits[ch] *= MAX_BITS_PER_GRANULE
            targ_bits[ch] /= bits
        }
    }

    return max_bits
}

/** quantize_pvt.c: reduce_side() */
fun reduce_side(targ_bits: IntArray, ms_ener_ratio: FLOAT, mean_bits: Int, max_bits: Int) {
    var fac: FLOAT

    // ms_ener_ratio = 0: allocate 66/33 mid/side  fac=.33
    // ms_ener_ratio =.5: allocate 50/50 mid/side  fac=0
    // (.33, .5 are double literals in C, so the whole expression is double)
    fac = (0.33 * (0.5 - ms_ener_ratio.toDouble()) / 0.5).toFloat()
    if (fac < 0.0f) fac = 0.0f
    if (fac > 0.5f) fac = 0.5f

    // number of bits to move from side channel to mid channel
    var move_bits = (fac.toDouble() * 0.5 * (targ_bits[0] + targ_bits[1]).toDouble()).toInt()

    if (move_bits > MAX_BITS_PER_CHANNEL - targ_bits[0]) {
        move_bits = MAX_BITS_PER_CHANNEL - targ_bits[0]
    }
    if (move_bits < 0) move_bits = 0

    if (targ_bits[1] >= 125) {
        // dont reduce side channel below 125 bits
        if (targ_bits[1] - move_bits > 125) {
            // if mid channel already has 2x more than average, dont bother
            if (targ_bits[0] < mean_bits) targ_bits[0] += move_bits
            targ_bits[1] -= move_bits
        } else {
            targ_bits[0] += targ_bits[1] - 125
            targ_bits[1] = 125
        }
    }

    move_bits = targ_bits[0] + targ_bits[1]
    if (move_bits > max_bits) {
        targ_bits[0] = (max_bits * targ_bits[0]) / move_bits
        targ_bits[1] = (max_bits * targ_bits[1]) / move_bits
    }
}

/**
 * quantize_pvt.c: athAdjust()
 *
 * Robert Hegemann 2001-04-27: adjusts the ATH, keeping the original noise
 * floor; affects the higher frequencies more than the lower ones.
 */
fun athAdjust(a: FLOAT, x: FLOAT, athFloor: FLOAT, ATHfixpoint: Float): FLOAT {
    val o: FLOAT = 90.30873362f
    val p: FLOAT = if (ATHfixpoint < 1.0f) 94.82444863f else ATHfixpoint
    var u: FLOAT = FAST_LOG10_X(x, 10.0f).toFloat()
    val v: FLOAT = a * a
    var w: FLOAT = 0.0f
    u -= athFloor // undo scaling
    if (v > 1E-20f) w = (1.0f + FAST_LOG10_X(v, 10.0f / o)).toFloat()
    if (w < 0) w = 0.0f
    u *= w
    u += athFloor + o - p // redo scaling

    return powf(10.0f, 0.1f * u)
}

/**
 * quantize_pvt.c: calc_xmin()
 *
 * Calculates the allowed distortion for each scalefactor band, as determined
 * by the psychoacoustic model: xmin(sb) = ratio(sb) * en(sb) / bw(sb)
 * Returns the number of sfbs with energy > ATH.
 */
fun calc_xmin(gfc: LameInternalFlags, ratio: III_psy_ratio, cod_info: GrInfo, pxmin: FloatArray): Int {
    val cfg = gfc.cfg
    var sfb: Int
    var gsfb: Int
    var j = 0
    var ath_over = 0
    val ATH = gfc.ATH!!
    val xr = cod_info.xr
    var max_nonzero: Int
    var pxminPos = 0

    // Bit-exact cache of athAdjust(adjust_factor, ATH.l/s[sfb], ...) * long/shortfact[sfb]:
    // ATH.adjust_factor changes at most once per frame, so caching avoids >= 4x redundant powf().
    val adjFactor = ATH.adjust_factor
    val adjBits = adjFactor.toRawBits()
    val cachedL = ATH.cachedAdjL
    val cachedS = ATH.cachedAdjS
    if (!ATH.cachedAdjustValid || ATH.cachedAdjustBits != adjBits) {
        val athFloor = ATH.floor
        val athFix = cfg.ATHfixpoint
        val lf = gfc.sv_qnt.longfact
        val sf = gfc.sv_qnt.shortfact
        for (b in 0 until SBMAX_l) {
            cachedL[b] = athAdjust(adjFactor, ATH.l[b], athFloor, athFix) * lf[b]
        }
        for (b in 0 until SBMAX_s) {
            cachedS[b] = athAdjust(adjFactor, ATH.s[b], athFloor, athFix) * sf[b]
        }
        ATH.cachedAdjustBits = adjBits
        ATH.cachedAdjustValid = true
    }

    val widthArr = cod_info.width
    val longfact = gfc.sv_qnt.longfact
    val shortfact = gfc.sv_qnt.shortfact
    val eac = cod_info.energy_above_cutoff
    val ratioEnL = ratio.en.l
    val ratioThmL = ratio.thm.l
    val epsF = DBL_EPSILON.toFloat()

    gsfb = 0
    val psyLmax = cod_info.psy_lmax
    while (gsfb < psyLmax) {
        var xmin: FLOAT = cachedL[gsfb]
        var en0: FLOAT = 0.0f
        val width = widthArr[gsfb]
        val rh1: FLOAT = xmin / width.toFloat()
        var rh2: FLOAT = epsF
        val jEnd = j + width
        while (j < jEnd) {
            val xa = xr[j++]
            val x2 = xa * xa
            en0 += x2
            rh2 += if (x2 < rh1) x2 else rh1
        }
        if (en0 > xmin) ath_over++

        xmin = when {
            en0 < xmin -> en0
            rh2 < xmin -> xmin
            else -> rh2
        }
        val e = ratioEnL[gsfb]
        if (e > 1e-12f) {
            var x = en0 * ratioThmL[gsfb] / e
            x *= longfact[gsfb]
            if (xmin < x) xmin = x
        }
        xmin = Max(xmin, epsF)
        eac[gsfb] = if (en0 > xmin + 1e-14f) 1 else 0
        pxmin[pxminPos++] = xmin
        gsfb++
    }

    // use this function to determine the highest non-zero coeff
    max_nonzero = 0
    for (k in 575 downTo 1) {
        if (fabsf(xr[k]) > 1e-12f) {
            max_nonzero = k
            break
        }
    }
    if (cod_info.block_type != SHORT_TYPE) {
        // NORM, START or STOP type, but not SHORT
        max_nonzero = max_nonzero or 1 // only odd numbers
    } else {
        max_nonzero /= 6 // 3 short blocks
        max_nonzero *= 6
        max_nonzero += 5
    }

    if (gfc.sv_qnt.sfb21_extra == 0 && cfg.samplerate_out < 44000) {
        val sfb_l = if (cfg.samplerate_out <= 8000) 17 else 21
        val sfb_s = if (cfg.samplerate_out <= 8000) 9 else 12
        val limit = if (cod_info.block_type != SHORT_TYPE) {
            gfc.scalefac_band.l[sfb_l] - 1
        } else {
            3 * gfc.scalefac_band.s[sfb_s] - 1
        }
        if (max_nonzero > limit) max_nonzero = limit
    }
    cod_info.max_nonzero_coeff = max_nonzero

    val useTemporal = cfg.use_temporal_masking_effect != 0
    val decay = if (useTemporal) gfc.cd_psy!!.decay else 0.0f
    sfb = cod_info.sfb_smin
    val psymax = cod_info.psymax
    while (gsfb < psymax) {
        val tmpATH: FLOAT = cachedS[sfb]
        val width = widthArr[gsfb]
        val rh1: FLOAT = tmpATH / width.toFloat()
        val ratioEnS = ratio.en.s[sfb]
        val ratioThmS = ratio.thm.s[sfb]
        val sfSfb = shortfact[sfb]
        for (b in 0 until 3) {
            var en0: FLOAT = 0.0f
            var rh2: FLOAT = epsF
            val jEnd = j + width
            while (j < jEnd) {
                val xa = xr[j++]
                val x2 = xa * xa
                en0 += x2
                rh2 += if (x2 < rh1) x2 else rh1
            }
            if (en0 > tmpATH) ath_over++

            var xmin: FLOAT = when {
                en0 < tmpATH -> en0
                rh2 < tmpATH -> tmpATH
                else -> rh2
            }
            val e = ratioEnS[b]
            if (e > 1e-12f) {
                var x = en0 * ratioThmS[b] / e
                x *= sfSfb
                if (xmin < x) xmin = x
            }
            xmin = Max(xmin, epsF)
            eac[gsfb + b] = if (en0 > xmin + 1e-14f) 1 else 0
            pxmin[pxminPos++] = xmin
        } // b
        if (useTemporal) {
            if (pxmin[pxminPos - 3] > pxmin[pxminPos - 2])
                pxmin[pxminPos - 2] += (pxmin[pxminPos - 3] - pxmin[pxminPos - 2]) * decay
            if (pxmin[pxminPos - 2] > pxmin[pxminPos - 1])
                pxmin[pxminPos - 1] += (pxmin[pxminPos - 2] - pxmin[pxminPos - 1]) * decay
        }
        sfb++
        gsfb += 3
    }

    return ath_over
}

/** quantize_pvt.c: calc_noise_core_c() -- zero allocations, branchless count1, hoisted refs. */
private fun calc_noise_core_c(cod_info: GrInfo, startline: Int, lIn: Int, step: FLOAT): FLOAT {
    var noise: FLOAT = 0.0f
    var j = startline
    val jEnd = startline + (lIn shl 1)
    val xr = cod_info.xr
    val ix = cod_info.l3_enc

    if (j > cod_info.count1) {
        while (j < jEnd) {
            var temp = xr[j]
            noise += temp * temp
            temp = xr[j + 1]
            noise += temp * temp
            j += 2
        }
    } else if (j > cod_info.big_values) {
        // In the count1/zero region, ix[j] is guaranteed 0 or 1:
        // Float.fromBits(stepBits and -ix[j]) is bit-exact to (if (ix[j] != 0) step else 0.0f) with zero branches.
        val stepBits = step.toRawBits()
        while (j < jEnd) {
            var temp = fabsf(xr[j]) - Float.fromBits(stepBits and -ix[j])
            noise += temp * temp
            temp = fabsf(xr[j + 1]) - Float.fromBits(stepBits and -ix[j + 1])
            noise += temp * temp
            j += 2
        }
    } else {
        val p43 = pow43
        while (j < jEnd) {
            var temp = fabsf(xr[j]) - p43[ix[j]] * step
            noise += temp * temp
            temp = fabsf(xr[j + 1]) - p43[ix[j + 1]] * step
            noise += temp * temp
            j += 2
        }
    }

    return noise
}

/** quantize_pvt.c: calc_noise() */
fun calc_noise(
    cod_info: GrInfo,
    l3_xmin: FloatArray,
    distort: FloatArray,
    res: CalcNoiseResult,
    prev_noise: CalcNoiseData?,
): Int {
    var sfb: Int
    var over = 0
    var over_noise_db: FLOAT = 0.0f
    var tot_noise_db: FLOAT = 0.0f // 0 dB relative to masking
    var max_noise: FLOAT = -20.0f // -200 dB relative to masking
    var j = 0
    val scalefac = cod_info.scalefac
    val widthArr = cod_info.width
    val windowArr = cod_info.window
    val sbg = cod_info.subblock_gain
    val preflag = cod_info.preflag != 0
    val scaleShift = cod_info.scalefac_scale + 1
    val gg = cod_info.global_gain
    val psymax = cod_info.psymax
    val maxNonzero = cod_info.max_nonzero_coeff
    val prevStep = prev_noise?.step
    val prevNoiseArr = prev_noise?.noise
    val prevNoiseLog = prev_noise?.noise_log
    val p20 = pow20
    var l3xminPos = 0
    var distortPos = 0
    var overSsd = 0

    sfb = 0
    while (sfb < psymax) {
        val s = gg -
            ((scalefac[sfb] + (if (preflag) pretab[sfb] else 0)) shl scaleShift) -
            sbg[windowArr[sfb]] * 8
        val r_l3_xmin: FLOAT = 1.0f / l3_xmin[l3xminPos++]
        var distort_: FLOAT
        var noise: FLOAT

        if (prevStep != null && prevStep[sfb] == s) {
            // use previously computed values
            j += widthArr[sfb]
            distort_ = r_l3_xmin * prevNoiseArr!![sfb]
            noise = prevNoiseLog!![sfb]
        } else {
            val step: FLOAT = p20[s + Q_MAX2]
            val w = widthArr[sfb]
            var l = w shr 1

            if ((j + w) > maxNonzero) {
                val usefullsize = maxNonzero - j + 1
                l = if (usefullsize > 0) usefullsize shr 1 else 0
            }

            noise = calc_noise_core_c(cod_info, j, l, step)
            j += l shl 1

            if (prevStep != null) {
                // save noise values
                prevStep[sfb] = s
                prevNoiseArr!![sfb] = noise
            }

            distort_ = r_l3_xmin * noise

            // multiplying here is adding in dB, but can overflow
            noise = FAST_LOG10(Max(distort_, 1E-20f)).toFloat()

            if (prevNoiseLog != null) {
                // save noise values
                prevNoiseLog[sfb] = noise
            }
        }
        distort[distortPos++] = distort_

        tot_noise_db += noise

        if (noise > 0.0f) {
            val tmp = Max(((noise * 10.0f).toDouble() + 0.5).toInt(), 1)
            overSsd += tmp * tmp

            over++
            over_noise_db += noise
        }
        max_noise = Max(max_noise, noise)

        sfb++
    }

    if (prev_noise != null && psymax > 0) {
        prev_noise.global_gain = gg
    }

    res.over_SSD = overSsd
    res.over_count = over
    res.tot_noise = tot_noise_db
    res.over_noise = over_noise_db
    res.max_noise = max_noise

    return over
}

