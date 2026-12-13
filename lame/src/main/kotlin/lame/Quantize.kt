package lame

/*
 * quantize.c -- MP3 quantization: the global-gain / scalefactor outer loop, the
 * per-mode iteration loops (CBR, ABR, VBR old, VBR new) and the bit-allocation
 * bookkeeping they share.
 *
 * Ported 1:1 from LAME 4.0 libmp3lame/quantize.c lines 146-2071.  The head of
 * the C file (ms_convert, init_xrpow_core_c, init_xrpow_core_init, init_xrpow,
 * lines 47-144) lives in QuantizeXrpow.kt and is called, not duplicated.
 *
 * Numeric model (see PORTING.md section 2 and Machine.kt):
 *
 *   FLOAT  == float  == binary32   double == binary64
 *
 * Mixed expressions keep C's evaluation order and narrowing points:
 *   - `x * 0.5`   is a double multiplication narrowed at the store,
 *   - `x * 0.5f`  is a single-precision multiplication,
 *   - `pow(10.0, ..)` is double, `powf(10.f, ..)` is float.
 * C's `fabs()` applied to a FLOAT argument is mapped to `fabsf()`: the argument
 * converts exactly to double, `fabs` is exact there and the comparison against
 * another exactly converted FLOAT is order preserving, so the result is the
 * same while staying in the single-precision model the rest of the port uses.
 *
 * `#ifdef HAVE_XMMINTRIN_H` / SSE branches are not ported (PORTING.md section 1:
 * the SSE and scalar builds produce byte-identical output).
 *
 * Dropped: `assert()`s only.  The branches they guard are kept identical.
 */

// ---------------------------------------------------------------------------
// binsearchDirection_t (C: typedef enum next to bin_search_StepSize)
// ---------------------------------------------------------------------------
private const val BINSEARCH_NONE = 0
private const val BINSEARCH_UP = 1
private const val BINSEARCH_DOWN = 2


/**
 * C struct assignment (`dst = src`) for `calc_noise_result`.
 *
 * LameTypes.kt has no copyFrom() for CalcNoiseResult and is out of scope for
 * this port, so the six-field struct copy C performs in outer_loop() is spelled
 * out here.
 */
private fun copyNoiseResult(dst: CalcNoiseResult, src: CalcNoiseResult) {
    dst.over_noise = src.over_noise
    dst.tot_noise = src.tot_noise
    dst.max_noise = src.max_noise
    dst.over_count = src.over_count
    dst.over_SSD = src.over_SSD
    dst.bits = src.bits
}

/**
 * The pair of scalar out-parameters of calc_target_bits():
 *   `int *analog_silence_bits_out, int *max_frame_bits_out`.
 * The bit array (`targ_bits_out[2][2]`) stays an in/out array parameter.
 */
private class CalcTargetBitsResult(
    val analog_silence_bits: Int,
    val max_frame_bits: Int,
)


/*
Gabriel Bouvigne feb/apr 2003
Analog silence detection in partitionned sfb21
or sfb12 for short blocks

From top to bottom of sfb, changes to 0
coeffs which are below ath. It stops on the first
coeff higher than ath.
*/

/** quantize.c: psfb21_analogsilence() */
private fun psfb21_analogsilence(gfc: LameInternalFlags, cod_info: GrInfo) {
    val ATH = gfc.ATH!!
    val xr = cod_info.xr

    if (cod_info.block_type != SHORT_TYPE) { // NORM, START or STOP type, but not SHORT blocks
        var gsfb: Int
        var stop = 0
        gsfb = PSFB21 - 1
        while (gsfb >= 0 && stop == 0) {
            val start = gfc.scalefac_band.psfb21[gsfb]
            val end = gfc.scalefac_band.psfb21[gsfb + 1]
            var j: Int
            var ath21: FLOAT
            ath21 = athAdjust(ATH.adjust_factor, ATH.psfb21[gsfb], ATH.floor, 0.0f)

            if (gfc.sv_qnt.longfact[21] > 1e-12f) ath21 *= gfc.sv_qnt.longfact[21]

            j = end - 1
            while (j >= start) {
                if (fabsf(xr[j]) < ath21) {
                    xr[j] = 0.0f
                } else {
                    stop = 1
                    break
                }
                j--
            }
            gsfb--
        }
    } else {
        // note: short blocks coeffs are reordered
        var block: Int
        block = 0
        while (block < 3) {

            var gsfb: Int
            var stop = 0
            gsfb = PSFB12 - 1
            while (gsfb >= 0 && stop == 0) {
                val start = gfc.scalefac_band.s[12] * 3 +
                    (gfc.scalefac_band.s[13] - gfc.scalefac_band.s[12]) * block +
                    (gfc.scalefac_band.psfb12[gsfb] - gfc.scalefac_band.psfb12[0])
                val end =
                    start + (gfc.scalefac_band.psfb12[gsfb + 1] - gfc.scalefac_band.psfb12[gsfb])
                var j: Int
                var ath12: FLOAT
                ath12 = athAdjust(ATH.adjust_factor, ATH.psfb12[gsfb], ATH.floor, 0.0f)

                if (gfc.sv_qnt.shortfact[12] > 1e-12f) ath12 *= gfc.sv_qnt.shortfact[12]

                j = end - 1
                while (j >= start) {
                    if (fabsf(xr[j]) < ath12) {
                        xr[j] = 0.0f
                    } else {
                        stop = 1
                        break
                    }
                    j--
                }
                gsfb--
            }
            block++
        }
    }
}


/**
 * quantize.c: init_outer_loop()
 *
 * Initializes cod_info, scalefac and xrpow.
 */
private fun init_outer_loop(gfc: LameInternalFlags, cod_info: GrInfo) {
    val cfg = gfc.cfg
    var sfb: Int
    var j: Int
    // initialize fresh cod_info
    cod_info.part2_3_length = 0
    cod_info.big_values = 0
    cod_info.count1 = 0
    cod_info.global_gain = 210
    cod_info.scalefac_compress = 0
    // mixed_block_flag, block_type was set in psymodel.c
    cod_info.table_select[0] = 0
    cod_info.table_select[1] = 0
    cod_info.table_select[2] = 0
    cod_info.subblock_gain[0] = 0
    cod_info.subblock_gain[1] = 0
    cod_info.subblock_gain[2] = 0
    cod_info.subblock_gain[3] = 0 // this one is always 0
    cod_info.region0_count = 0
    cod_info.region1_count = 0
    cod_info.preflag = 0
    cod_info.scalefac_scale = 0
    cod_info.count1table_select = 0
    cod_info.part2_length = 0
    if (cfg.samplerate_out <= 8000) {
        cod_info.sfb_lmax = 17
        cod_info.sfb_smin = 9
        cod_info.psy_lmax = 17
    } else {
        cod_info.sfb_lmax = SBPSY_l
        cod_info.sfb_smin = SBPSY_s
        cod_info.psy_lmax = if (gfc.sv_qnt.sfb21_extra != 0) SBMAX_l else SBPSY_l
    }
    cod_info.psymax = cod_info.psy_lmax
    cod_info.sfbmax = cod_info.sfb_lmax
    cod_info.sfbdivide = 11
    sfb = 0
    while (sfb < SBMAX_l) {
        cod_info.width[sfb] = gfc.scalefac_band.l[sfb + 1] - gfc.scalefac_band.l[sfb]
        cod_info.window[sfb] = 3 // which is always 0.
        sfb++
    }
    if (cod_info.block_type == SHORT_TYPE) {
        val ixwork = gfc.scratch.qntIxwork
        var ix: Int

        cod_info.sfb_smin = 0
        cod_info.sfb_lmax = 0
        if (cod_info.mixed_block_flag != 0) {
            /*
             *  MPEG-1:      sfbs 0-7 long block, 3-12 short blocks
             *  MPEG-2(.5):  sfbs 0-5 long block, 3-12 short blocks
             */
            cod_info.sfb_smin = 3
            cod_info.sfb_lmax = cfg.mode_gr * 2 + 4
        }
        if (cfg.samplerate_out <= 8000) {
            cod_info.psymax = cod_info.sfb_lmax + 3 * (9 - cod_info.sfb_smin)
            cod_info.sfbmax = cod_info.sfb_lmax + 3 * (9 - cod_info.sfb_smin)
        } else {
            cod_info.psymax =
                cod_info.sfb_lmax +
                3 * ((if (gfc.sv_qnt.sfb21_extra != 0) SBMAX_s else SBPSY_s) - cod_info.sfb_smin)
            cod_info.sfbmax = cod_info.sfb_lmax + 3 * (SBPSY_s - cod_info.sfb_smin)
        }
        cod_info.sfbdivide = cod_info.sfbmax - 18
        cod_info.psy_lmax = cod_info.sfb_lmax
        // re-order the short blocks, for more efficient encoding below
        // By Takehiro TOMINAGA
        //
        //   Within each scalefactor band, data is given for successive
        //   time windows, beginning with window 0 and ending with window 2.
        //   Within each window, the quantized values are then arranged in
        //   order of increasing frequency...
        ix = gfc.scalefac_band.l[cod_info.sfb_lmax]
        cod_info.xr.copyInto(ixwork, 0, 0, 576) // memcpy(ixwork, cod_info->xr, 576 * sizeof(FLOAT))
        sfb = cod_info.sfb_smin
        while (sfb < SBMAX_s) {
            val start = gfc.scalefac_band.s[sfb]
            val end = gfc.scalefac_band.s[sfb + 1]
            var window: Int
            window = 0
            while (window < 3) {
                var l: Int
                l = start
                while (l < end) {
                    cod_info.xr[ix++] = ixwork[3 * l + window]
                    l++
                }
                window++
            }
            sfb++
        }

        j = cod_info.sfb_lmax
        sfb = cod_info.sfb_smin
        while (sfb < SBMAX_s) {
            // C chains the three stores:
            //   width[j] = width[j+1] = width[j+2] = <band width>
            // Kotlin cannot assign inside an expression, so the (side-effect
            // free) band width is spelled out for each store.
            cod_info.width[j] = gfc.scalefac_band.s[sfb + 1] - gfc.scalefac_band.s[sfb]
            cod_info.width[j + 1] = gfc.scalefac_band.s[sfb + 1] - gfc.scalefac_band.s[sfb]
            cod_info.width[j + 2] = gfc.scalefac_band.s[sfb + 1] - gfc.scalefac_band.s[sfb]
            cod_info.window[j] = 0
            cod_info.window[j + 1] = 1
            cod_info.window[j + 2] = 2
            j += 3
            sfb++
        }
    }

    cod_info.count1bits = 0
    cod_info.sfb_partition_table = nr_of_sfb_block[0][0]
    cod_info.slen[0] = 0
    cod_info.slen[1] = 0
    cod_info.slen[2] = 0
    cod_info.slen[3] = 0

    cod_info.max_nonzero_coeff = 575
    cod_info.lastSubstepGain = -1
    cod_info.lastSubstepMask = 0L

    // fresh scalefactors are all zero
    cod_info.scalefac.fill(0)

    if (cfg.vbr != VBR_MT && cfg.vbr != VBR_MTRH && cfg.vbr != VBR_ABR && cfg.vbr != VBR_OFF) {
        psfb21_analogsilence(gfc, cod_info)
    }
}


/**
 * quantize.c: bin_search_StepSize()
 *
 * Binary step size search, used by outer_loop to get a quantizer step size to
 * start with.
 */
private fun bin_search_StepSize(
    gfc: LameInternalFlags,
    cod_info: GrInfo,
    desired_rate_in: Int,
    ch: Int,
    xrpow: FloatArray,
): Int {
    var nBits: Int
    var CurrentStep = gfc.sv_qnt.CurrentStep[ch]
    var flag_GoneOver = 0
    val start = gfc.sv_qnt.OldValue[ch]
    var Direction = BINSEARCH_NONE
    var desired_rate = desired_rate_in
    cod_info.global_gain = start
    desired_rate -= cod_info.part2_length

    val dumpOn = DumpHook.enabled
    while (true) {
        var step: Int
        nBits = count_bits(gfc, xrpow, cod_info, null)
        if (dumpOn) DumpHook.onTr?.invoke(gfc, 10, cod_info.global_gain, nBits, CurrentStep, flag_GoneOver, Direction, 0)

        if (CurrentStep == 1 || nBits == desired_rate) break // nothing to adjust anymore

        if (nBits > desired_rate) {
            // increase Quantize_StepSize
            if (Direction == BINSEARCH_DOWN) flag_GoneOver = 1

            if (flag_GoneOver != 0) CurrentStep /= 2
            Direction = BINSEARCH_UP
            step = CurrentStep
        } else {
            // decrease Quantize_StepSize
            if (Direction == BINSEARCH_UP) flag_GoneOver = 1

            if (flag_GoneOver != 0) CurrentStep /= 2
            Direction = BINSEARCH_DOWN
            step = -CurrentStep
        }
        cod_info.global_gain += step
        if (cod_info.global_gain < 0) {
            cod_info.global_gain = 0
            flag_GoneOver = 1
        }
        if (cod_info.global_gain > 255) {
            cod_info.global_gain = 255
            flag_GoneOver = 1
        }
    }

    while (nBits > desired_rate && cod_info.global_gain < 255) {
        cod_info.global_gain++
        nBits = count_bits(gfc, xrpow, cod_info, null)
    }
    if (dumpOn) DumpHook.onTr?.invoke(gfc, 11, cod_info.global_gain, nBits, ch, 0, 0, 0)
    gfc.sv_qnt.CurrentStep[ch] = if (start - cod_info.global_gain >= 4) 4 else 2
    gfc.sv_qnt.OldValue[ch] = cod_info.global_gain
    cod_info.part2_3_length = nBits
    return nBits
}


/**
 * quantize.c: floatcompare()
 *
 * The qsort() comparator, expressed on the *dereferenced* values (C takes
 * `const void *` pointers and dereferences them; Kotlin receives the floats).
 * It defines exactly the ascending order of the values that
 * `trancate_smallspectrums()` needs; see the sort call site for why no
 * comparator object is passed to the Kotlin sort.
 */
private fun floatcompare(a: FLOAT, b: FLOAT): Int {
    if (a > b) return 1
    if (a < b) return -1
    return 0
}


/**
 * quantize.c: trancate_smallspectrums()
 *
 * Takehiro TOMINAGA 2002-07-21
 *
 * Truncate smaller numbers into 0 as long as the noise threshold is allowed.
 */
private fun trancate_smallspectrums(
    gfc: LameInternalFlags,
    gi: GrInfo,
    l3_xmin: FloatArray,
    work: FloatArray,
) {
    var sfb: Int
    var j: Int
    var width: Int
    if (((gfc.sv_qnt.substep_shaping and 4) == 0 && gi.block_type == SHORT_TYPE) ||
        (gfc.sv_qnt.substep_shaping and 0x80) != 0
    ) return
    val distort = gfc.scratch.qntTruncDistort
    val dummy = gfc.scratch.qntTruncDummy
    calc_noise(gi, l3_xmin, distort, dummy, null)
    j = 0
    while (j < 576) {
        var xr: FLOAT = 0.0f
        if (gi.l3_enc[j] != 0) xr = fabsf(gi.xr[j])
        work[j] = xr
        j++
    }

    j = 0
    sfb = 8
    if (gi.block_type == SHORT_TYPE) sfb = 6
    do {
        var allowedNoise: FLOAT
        var trancateThreshold: FLOAT
        var nsame: Int
        var start: Int

        width = gi.width[sfb]
        j += width
        if (distort[sfb] >= 1.0) continue

        // C: qsort(&work[j - width], width, sizeof(FLOAT), floatcompare);
        //
        // Only the *sorted sequence of values* is used below (the truncation
        // code walks it by index and compares with EQ/<=), so any ordering of
        // the same multiset gives identical results.  floatcompare() is the
        // ascending order of float values and the Kotlin sub-range sort is
        // ascending as well; C's qsort is not stable but that cannot change the
        // sequence of values, only the permutation of equal ones.
        // No -0.0 can reach this array (entries are fabsf() results or 0.0f),
        // so natural float order and floatcompare() agree exactly.
        work.sort(j - width, j)
        if (EQ(work[j - 1], 0.0f)) continue // all zero sfb

        allowedNoise = ((1.0 - distort[sfb]) * l3_xmin[sfb]).toFloat()
        trancateThreshold = 0.0f
        start = 0
        do {
            var noise: FLOAT
            nsame = 1
            while (start + nsame < width) {
                if (NEQ(work[start + j - width], work[start + j + nsame - width])) break
                nsame++
            }

            noise = work[start + j - width] * work[start + j - width] * nsame
            if (allowedNoise < noise) {
                if (start != 0) trancateThreshold = work[start + j - width - 1]
                break
            }
            allowedNoise -= noise
            start += nsame
        } while (start < width)
        if (EQ(trancateThreshold, 0.0f)) continue

        do {
            if (fabsf(gi.xr[j - width]) <= trancateThreshold) gi.l3_enc[j - width] = 0
        } while (run {
            width--
            width > 0
        })
    } while (run {
        sfb++
        sfb < gi.psymax
    })

    gi.part2_3_length = noquant_count_bits(gfc, gi, null)
}


/**
 * quantize.c: loop_break()
 *
 * Returns zero if there is a scalefac which has not been amplified.  Otherwise
 * it returns one.
 */
private fun loop_break(cod_info: GrInfo): Int {
    for (sfb in 0 until cod_info.sfbmax) {
        if (cod_info.scalefac[sfb] + cod_info.subblock_gain[cod_info.window[sfb]] == 0) return 0
    }

    return 1
}


/*  mt 5/99:  Function: Improved calc_noise for a single channel   */

/**
 * quantize.c: penalties()
 */
private fun penalties(noise: Double): Double {
    return FAST_LOG10((0.368 + 0.632 * noise * noise * noise).toFloat())
}

/** quantize.c: get_klemm_noise() */
private fun get_klemm_noise(distort: FloatArray, gi: GrInfo): Double {
    var sfb: Int
    var klemm_noise = 1E-37
    sfb = 0
    while (sfb < gi.psymax) {
        klemm_noise += penalties(distort[sfb].toDouble())
        sfb++
    }

    return Max(1e-20, klemm_noise)
}


/**
 * quantize.c: quant_compare()
 *
 * Several different codes to decide which quantization is better.
 */
private fun quant_compare(
    quant_comp: Int,
    best: CalcNoiseResult,
    calc: CalcNoiseResult,
    gi: GrInfo,
    distort: FloatArray,
): Int {
    /*
       noise is given in decibels (dB) relative to masking thesholds.

       over_noise:  ??? (the previous comment is fully wrong)
       tot_noise:   ??? (the previous comment is fully wrong)
       max_noise:   max quantization noise

     */
    var better: Int

    // C: switch (quant_comp) { default: case 9: ... case 0: ... case 8: ...
    //    /* fallthrough */ case 1: ... case 2..7 }.
    // The default arm and case 9 share one body; case 8 assigns calc.max_noise
    // and then falls through into case 1, which is spelled out in its arm.
    when (quant_comp) {
        0 -> {
            better = if (calc.over_count < best.over_count ||
                (calc.over_count == best.over_count && calc.over_noise < best.over_noise) ||
                (calc.over_count == best.over_count &&
                    EQ(calc.over_noise, best.over_noise) && calc.tot_noise < best.tot_noise)
            ) 1 else 0
        }

        8 -> {
            calc.max_noise = get_klemm_noise(distort, gi).toFloat()
            //lint --fallthrough
            better = if (calc.max_noise < best.max_noise) 1 else 0
        }

        1 -> {
            better = if (calc.max_noise < best.max_noise) 1 else 0
        }

        2 -> {
            better = if (calc.tot_noise < best.tot_noise) 1 else 0
        }

        3 -> {
            better = if ((calc.tot_noise < best.tot_noise) &&
                (calc.max_noise < best.max_noise)
            ) 1 else 0
        }

        4 -> {
            better = if ((calc.max_noise <= 0.0 && best.max_noise > 0.2) ||
                (calc.max_noise <= 0.0 &&
                    best.max_noise < 0.0 &&
                    best.max_noise > calc.max_noise - 0.2 && calc.tot_noise < best.tot_noise) ||
                (calc.max_noise <= 0.0 &&
                    best.max_noise > 0.0 &&
                    best.max_noise > calc.max_noise - 0.2 &&
                    calc.tot_noise < best.tot_noise + best.over_noise) ||
                (calc.max_noise > 0.0 &&
                    best.max_noise > -0.05 &&
                    best.max_noise > calc.max_noise - 0.1 &&
                    calc.tot_noise + calc.over_noise < best.tot_noise + best.over_noise) ||
                (calc.max_noise > 0.0 &&
                    best.max_noise > -0.1 &&
                    best.max_noise > calc.max_noise - 0.15 &&
                    calc.tot_noise + calc.over_noise + calc.over_noise <
                    best.tot_noise + best.over_noise + best.over_noise)
            ) 1 else 0
        }

        5 -> {
            better = if (calc.over_noise < best.over_noise ||
                (EQ(calc.over_noise, best.over_noise) && calc.tot_noise < best.tot_noise)
            ) 1 else 0
        }

        6 -> {
            better = if (calc.over_noise < best.over_noise ||
                (EQ(calc.over_noise, best.over_noise) &&
                    (calc.max_noise < best.max_noise ||
                        (EQ(calc.max_noise, best.max_noise) && calc.tot_noise <= best.tot_noise))
                    )
            ) 1 else 0
        }

        7 -> {
            better = if (calc.over_count < best.over_count ||
                calc.over_noise < best.over_noise
            ) 1 else 0
        }

        else -> {
            // default: case 9
            if (best.over_count > 0) {
                // there are distorted sfb
                better = if (calc.over_SSD <= best.over_SSD) 1 else 0
                if (calc.over_SSD == best.over_SSD) better = if (calc.bits < best.bits) 1 else 0
            } else {
                // no distorted sfb
                better = if ((calc.max_noise < 0) &&
                    ((calc.max_noise * 10 + calc.bits) <=
                        (best.max_noise * 10 + best.bits))
                ) 1 else 0
            }
        }
    }


    if (best.over_count == 0) {
        /*
           If no distorted bands, only use this quantization
           if it is better, and if it uses less bits.
           Unfortunately, part2_3_length is sometimes a poor
           estimator of the final size at low bitrates.
         */
        better = if (better != 0 && calc.bits < best.bits) 1 else 0
    }


    return better
}


/**
 * quantize.c: amp_scalefac_bands()
 *
 * Amplify the scalefactor bands that violate the masking threshold.
 * See ISO 11172-3 Section C.1.5.4.3.5
 *
 * distort[] = noise/masking
 * distort[] > 1   ==> noise is not masked
 * distort[] < 1   ==> noise is masked
 * max_dist = maximum value of distort[]
 *
 * Three algorithms:
 * noise_shaping_amp
 *       0             Amplify all bands with distort[]>1.
 *
 *       1             Amplify all bands with distort[] >= max_dist^(.5);
 *                    ( 50% in the db scale)
 *
 *       2             Amplify first band with distort[] >= max_dist;
 *
 *
 * For algorithms 0 and 1, if max_dist < 1, then amplify all bands
 * with distort[] >= .95*max_dist.  This is to make sure we always
 * amplify at least one band.
 */
private fun amp_scalefac_bands(
    gfc: LameInternalFlags,
    cod_info: GrInfo,
    distort: FloatArray,
    xrpow: FloatArray,
    bRefine: Int,
) {
    val cfg = gfc.cfg
    if (DumpHook.enabled) {
        DumpHook.onSf?.invoke(cod_info.scalefac)
        DumpHook.onDist?.invoke(distort)
    }

    val sfbmax = cod_info.sfbmax
    val ifqstep34: FLOAT = if (cod_info.scalefac_scale == 0) {
        1.29683955465100964055.toFloat() // 2**(.75*.5)
    } else {
        1.68179283050742922612.toFloat() // 2**(.75*1)
    }

    val cfgAmp = cfg.noise_shaping_amp
    val ampIs2 = cfgAmp == 2
    val noise_shaping_amp = if (cfgAmp == 3) (if (bRefine == 1) 2 else 1) else cfgAmp

    // compute maximum value of distort[]
    var trigger = 0.0f
    if (ampIs2) {
        // Algorithm 2 amplifies only the first band with distort[] >= max_dist.  max_dist is
        // the maximum over finite, non-negative distort[] values, so that band is exactly the
        // first band attaining the maximum; record it and its xrpow prefix in this pass.
        var maxIdx = -1
        var maxPrefix = 0
        var maxWidth = 0
        var wsum = 0
        var s = 0
        while (s < sfbmax) {
            val w = cod_info.width[s]
            val d = distort[s]
            if (trigger < d) {
                trigger = d
                maxIdx = s
                maxPrefix = wsum
                maxWidth = w
            }
            wsum += w
            s++
        }
        if (maxIdx >= 0) {
            val width = maxWidth
            var xrpowMax = cod_info.xrpow_max
            if ((gfc.sv_qnt.substep_shaping and 2) != 0) {
                val ph = gfc.sv_qnt.pseudohalf
                val nextPh = if (ph[maxIdx] == 0) 1 else 0
                ph[maxIdx] = nextPh
                gfc.sv_qnt.pseudohalfMask = gfc.sv_qnt.pseudohalfMask xor (1L shl maxIdx)
                if (nextPh == 0) {
                    cod_info.xrpow_max = xrpowMax
                    return
                }
            }
            cod_info.scalefac[maxIdx]++
            val xrpowEnd = maxPrefix + width
            var k = maxPrefix
            while (k < xrpowEnd) {
                val v = xrpow[k] * ifqstep34
                xrpow[k] = v
                if (v > xrpowMax) xrpowMax = v
                k++
            }
            cod_info.xrpow_max = xrpowMax
            return
        }
        // Fall-through: maxIdx < 0 means no distort[] value is > 0 (distort[] cannot be
        // negative here), so the generic band loop below reproduces the reference exactly.
    } else {
        // Unrolled maximum; the "<" comparison ignores NaN, so grouping cannot change it.
        var s = 0
        val lim = sfbmax and 3.inv()
        while (s < lim) {
            var d = distort[s]
            if (trigger < d) trigger = d
            d = distort[s + 1]
            if (trigger < d) trigger = d
            d = distort[s + 2]
            if (trigger < d) trigger = d
            d = distort[s + 3]
            if (trigger < d) trigger = d
            s += 4
        }
        while (s < sfbmax) {
            val d = distort[s]
            if (trigger < d) trigger = d
            s++
        }
    }

    when (noise_shaping_amp) {
        2 -> {
            // amplify exactly 1 band
        }

        1 -> {
            // amplify bands within 50% of max (on db scale)
            if (trigger > 1.0) trigger = pow(trigger.toDouble(), .5).toFloat()
            else trigger = (trigger * .95).toFloat()
        }

        else -> {
            // case 0, default:
            // ISO algorithm.  amplify all bands with distort>1
            if (trigger > 1.0) trigger = 1.0f
            else trigger = (trigger * .95).toFloat()
        }
    }

    var j = 0
    val widthArr = cod_info.width
    val scalefac = cod_info.scalefac
    val ph = gfc.sv_qnt.pseudohalf
    val hasSubstep2 = (gfc.sv_qnt.substep_shaping and 2) != 0
    var xrpowMax = cod_info.xrpow_max
    for (sfb in 0 until sfbmax) {
        val width = widthArr[sfb]
        j += width
        if (distort[sfb] < trigger) continue

        if (hasSubstep2) {
            val nextPh = if (ph[sfb] == 0) 1 else 0
            ph[sfb] = nextPh
            gfc.sv_qnt.pseudohalfMask = gfc.sv_qnt.pseudohalfMask xor (1L shl sfb)
            if (nextPh == 0 && ampIs2) {
                cod_info.xrpow_max = xrpowMax
                return
            }
        }
        scalefac[sfb]++
        var k = j - width
        while (k + 4 <= j) {
            var v = xrpow[k] * ifqstep34
            xrpow[k] = v
            if (v > xrpowMax) xrpowMax = v
            v = xrpow[k + 1] * ifqstep34
            xrpow[k + 1] = v
            if (v > xrpowMax) xrpowMax = v
            v = xrpow[k + 2] * ifqstep34
            xrpow[k + 2] = v
            if (v > xrpowMax) xrpowMax = v
            v = xrpow[k + 3] * ifqstep34
            xrpow[k + 3] = v
            if (v > xrpowMax) xrpowMax = v
            k += 4
        }
        while (k < j) {
            val v = xrpow[k] * ifqstep34
            xrpow[k] = v
            if (v > xrpowMax) xrpowMax = v
            k++
        }

        if (ampIs2) {
            cod_info.xrpow_max = xrpowMax
            return
        }
    }
    cod_info.xrpow_max = xrpowMax
}


/**
 * quantize.c: inc_scalefac_scale()
 *
 * Takehiro Tominaga 2000-xx-xx
 *
 * Turns on scalefac scale and adjusts scalefactors.
 */
private fun inc_scalefac_scale(cod_info: GrInfo, xrpow: FloatArray) {
    var j = 0
    var sfb = 0
    val ifqstep34: FLOAT = 1.29683955465100964055.toFloat()
    val sfbmax = cod_info.sfbmax
    val widthArr = cod_info.width
    val scalefac = cod_info.scalefac
    val preflag = cod_info.preflag != 0
    var xrpowMax = cod_info.xrpow_max

    while (sfb < sfbmax) {
        val width = widthArr[sfb]
        var s = scalefac[sfb]
        if (preflag) s += pretab[sfb]
        j += width
        if ((s and 1) != 0) {
            s++
            var k = j - width
            while (k < j) {
                val v = xrpow[k] * ifqstep34
                xrpow[k] = v
                if (v > xrpowMax) xrpowMax = v
                k++
            }
        }
        scalefac[sfb] = s shr 1
        sfb++
    }
    cod_info.xrpow_max = xrpowMax
    cod_info.preflag = 0
    cod_info.scalefac_scale = 1
}


/**
 * quantize.c: inc_subblock_gain()
 *
 * Takehiro Tominaga 2000-xx-xx
 *
 * Increases the subblock gain and adjusts scalefactors.
 */
private fun inc_subblock_gain(
    gfc: LameInternalFlags,
    cod_info: GrInfo,
    xrpow: FloatArray,
): Int {
    var sfb: Int
    var window: Int
    val scalefac = cod_info.scalefac

    // subbloc_gain can't do anything in the long block region
    sfb = 0
    while (sfb < cod_info.sfb_lmax) {
        if (scalefac[sfb] >= 16) return 1
        sfb++
    }

    window = 0
    while (window < 3) {
        var s1: Int
        var s2: Int
        var l: Int
        var j: Int
        s1 = 0
        s2 = 0

        sfb = cod_info.sfb_lmax + window
        while (sfb < cod_info.sfbdivide) {
            if (s1 < scalefac[sfb]) s1 = scalefac[sfb]
            sfb += 3
        }
        while (sfb < cod_info.sfbmax) {
            if (s2 < scalefac[sfb]) s2 = scalefac[sfb]
            sfb += 3
        }

        if (s1 < 16 && s2 < 8) {
            window++
            continue
        }

        if (cod_info.subblock_gain[window] >= 7) return 1

        /* even though there is no scalefactor for sfb12
         * subblock gain affects upper frequencies too, that's why
         * we have to go up to SBMAX_s
         */
        cod_info.subblock_gain[window]++
        j = gfc.scalefac_band.l[cod_info.sfb_lmax]
        sfb = cod_info.sfb_lmax + window
        while (sfb < cod_info.sfbmax) {
            var amp: FLOAT
            val width = cod_info.width[sfb]
            var s = scalefac[sfb]
            s = s - (4 shr cod_info.scalefac_scale)
            if (s >= 0) {
                scalefac[sfb] = s
                j += width * 3
                sfb += 3
                continue
            }

            scalefac[sfb] = 0
            run {
                val gain = 210 + (s shl (cod_info.scalefac_scale + 1))
                amp = IPOW20(gain)
            }
            j += width * (window + 1)
            l = -width
            while (l < 0) {
                xrpow[j + l] *= amp
                if (xrpow[j + l] > cod_info.xrpow_max) cod_info.xrpow_max = xrpow[j + l]
                l++
            }
            j += width * (3 - window - 1)
            sfb += 3
        }

        run {
            val amp = IPOW20(202)
            j += cod_info.width[sfb] * (window + 1)
            l = -cod_info.width[sfb]
            while (l < 0) {
                xrpow[j + l] *= amp
                if (xrpow[j + l] > cod_info.xrpow_max) cod_info.xrpow_max = xrpow[j + l]
                l++
            }
        }
        window++
    }
    return 0
}


/**
 * quantize.c: balance_noise()
 *
 * Takehiro Tominaga /date??
 * Robert Hegemann 2000-09-06: made a function of it
 *
 * Amplifies scalefactor bands,
 *  - if all are already amplified returns 0
 *  - if some bands are amplified too much:
 *     * try to increase scalefac_scale
 *     * if already scalefac_scale was set
 *         try on short blocks to increase subblock gain
 */
private fun balance_noise(
    gfc: LameInternalFlags,
    cod_info: GrInfo,
    distort: FloatArray,
    xrpow: FloatArray,
    bRefine: Int,
): Int {
    val cfg = gfc.cfg
    var status: Int

    amp_scalefac_bands(gfc, cod_info, distort, xrpow, bRefine)

    /* check to make sure we have not amplified too much
     * loop_break returns 0 if there is an unamplified scalefac
     * scale_bitcount returns 0 if no scalefactors are too large
     */

    if (DumpHook.enabled) DumpHook.onSf2?.invoke(cod_info.scalefac, cod_info.preflag, cod_info.scalefac_scale)
    status = loop_break(cod_info)

    if (status != 0) return 0 // all bands amplified

    /* not all scalefactors have been amplified.  so these
     * scalefacs are possibly valid.  encode them:
     */
    status = scale_bitcount(gfc, cod_info)

    if (status == 0) return 1 // amplified some bands not exceeding limits

    /*  some scalefactors are too large.
     *  lets try setting scalefac_scale=1
     */
    if (cfg.noise_shaping > 1) {
        gfc.sv_qnt.pseudohalf.fill(0)
        gfc.sv_qnt.pseudohalfMask = 0L
        if (cod_info.scalefac_scale == 0) {
            inc_scalefac_scale(cod_info, xrpow)
            status = 0
        } else {
            if (cod_info.block_type == SHORT_TYPE && cfg.subblock_gain > 0) {
                status = if (inc_subblock_gain(gfc, cod_info, xrpow) != 0 ||
                    loop_break(cod_info) != 0
                ) 1 else 0
            }
        }
    }

    if (status == 0) {
        status = scale_bitcount(gfc, cod_info)
    }
    return if (status == 0) 1 else 0
}


/**
 * quantize.c: outer_loop()
 *
 * The outer iteration loop controls the masking conditions of all
 * scalefactorbands.  It computes the best scalefac and global gain.  This
 * module calls the inner iteration loop.
 *
 *  mt 5/99 completely rewritten to allow for bit reservoir control,
 *  mid/side channels with L/R or mid/side masking thresholds,
 *  and chooses best quantization instead of last quantization when
 *  no distortion free quantization can be found.
 *
 *  added VBR support mt 5/99
 *
 *  some code shuffle rh 9/00
 */
private fun outer_loop(
    gfc: LameInternalFlags,
    cod_info: GrInfo,
    l3_xmin: FloatArray, // allowed distortion
    xrpow: FloatArray, // coloured magnitudes of spectral
    ch: Int,
    targ_bits: Int, // maximum allowed bits
): Int {
    val cfg = gfc.cfg
    val sc = gfc.scratch
    val cod_info_w = sc.qntCodInfoW
    val save_xrpow = sc.qntSaveXrpow
    val distort = sc.qntDistort
    val best_noise_info = sc.qntBestNoiseInfo
    val noise_info = sc.qntNoiseInfo
    val prev_noise = sc.qntPrevNoise
    var huff_bits: Int
    var better: Int
    var age: Int
    var best_part2_3_length = 9999999
    var bEndOfSearch = 0
    var bRefine = 0
    var best_ggain_pass1 = 0
    val dumpOn = DumpHook.enabled

    bin_search_StepSize(gfc, cod_info, targ_bits, ch, xrpow)

    if (cfg.noise_shaping == 0) {
        // fast mode, no noise shaping, we are ready
        return 100 // default noise_info.over_count
    }

    // C: memset(&prev_noise, 0, sizeof(calc_noise_data))
    prev_noise.global_gain = 0
    prev_noise.sfb_count1 = 0
    prev_noise.step.fill(0)
    prev_noise.noise.fill(0.0f)
    prev_noise.noise_log.fill(0.0f)

    /* compute the distortion in this quantization */
    /* coefficients and thresholds both l/r (or both mid/side) */
    calc_noise(cod_info, l3_xmin, distort, best_noise_info, prev_noise)
    best_noise_info.bits = cod_info.part2_3_length

    // Alias immutable xr and copy immutable metadata once; loop copies only mutable quant state
    cod_info_w.xr = cod_info.xr
    cod_info.width.copyInto(cod_info_w.width)
    cod_info.window.copyInto(cod_info_w.window)
    cod_info.energy_above_cutoff.copyInto(cod_info_w.energy_above_cutoff)
    cod_info_w.copyQuantStateFrom(cod_info)
    age = 0
    xrpow.copyInto(save_xrpow, 0, 0, 576) // memcpy(save_xrpow, xrpow, sizeof(FLOAT) * 576)

    while (bEndOfSearch == 0) {
        // BEGIN MAIN LOOP
        do {
            var search_limit: Int
            var maxggain = 255
            if (dumpOn) {
                DumpHook.onTr?.invoke(
                    gfc, 20, cod_info.global_gain, cod_info.part2_3_length,
                    best_noise_info.over_count, best_noise_info.bits,
                    cod_info.scalefac_scale, age
                )
            }

            /* When quantization with no distorted bands is found,
             * allow up to X new unsuccesful tries in serial. This
             * gives us more possibilities for different quant_compare modes.
             * Much more than 3 makes not a big difference, it is only slower.
             */

            if ((gfc.sv_qnt.substep_shaping and 2) != 0) {
                search_limit = 20
            } else {
                search_limit = 3
            }


            /* Check if the last scalefactor band is distorted.
             * in VBR mode we can't get rid of the distortion, so quit now
             * and VBR mode will try again with more bits.
             * (makes a 10% speed increase, the files I tested were
             * binary identical, 2000/05/20 Robert Hegemann)
             * distort[] > 1 means noise > allowed noise
             */
            if (gfc.sv_qnt.sfb21_extra != 0) {
                if (distort[cod_info_w.sfbmax] > 1.0) break
                if (cod_info_w.block_type == SHORT_TYPE &&
                    (distort[cod_info_w.sfbmax + 1] > 1.0 ||
                        distort[cod_info_w.sfbmax + 2] > 1.0)
                ) break
            }

            // try a new scalefactor conbination on cod_info_w
            val bn = balance_noise(gfc, cod_info_w, distort, xrpow, bRefine)
            if (dumpOn) {
                DumpHook.onTr?.invoke(
                    gfc, 21, bn, cod_info_w.global_gain, cod_info_w.scalefac_scale,
                    cod_info_w.part2_3_length, cod_info_w.scalefac_compress, 0
                )
            }
            if (bn == 0) break
            if (cod_info_w.scalefac_scale != 0) maxggain = 254

            /* inner_loop starts with the initial quantization step computed above
             * and slowly increases until the bits < huff_bits.
             * Thus it is important not to start with too large of an inital
             * quantization step.  Too small is ok, but inner_loop will take longer
             */
            huff_bits = targ_bits - cod_info_w.part2_length
            if (huff_bits <= 0) break

            /*  increase quantizer stepsize until needed bits are below maximum
             */
            var prevSfbCount1Before: Int
            while (run {
                    prevSfbCount1Before = prev_noise.sfb_count1
                    cod_info_w.part2_3_length = count_bits(gfc, xrpow, cod_info_w, prev_noise)
                    cod_info_w.part2_3_length > huff_bits
                } && cod_info_w.global_gain <= maxggain
            ) {
                cod_info_w.global_gain++
            }

            if (dumpOn) {
                DumpHook.onTr?.invoke(
                    gfc, 22, cod_info_w.global_gain, cod_info_w.part2_3_length,
                    huff_bits, cod_info_w.scalefac_scale, 0, 0
                )
            }
            if (cod_info_w.global_gain > maxggain) break

            if (best_noise_info.over_count == 0) {
                if (!dumpOn && prevSfbCount1Before == prev_noise.sfb_count1) {
                    while (cod_info_w.part2_3_length > best_part2_3_length &&
                        cod_info_w.global_gain <= maxggain
                    ) {
                        cod_info_w.global_gain++
                        cod_info_w.part2_3_length = count_bits(gfc, xrpow, cod_info_w, prev_noise)
                    }
                } else {
                    while (run {
                            cod_info_w.part2_3_length = count_bits(gfc, xrpow, cod_info_w, prev_noise)
                            cod_info_w.part2_3_length > best_part2_3_length
                        } && cod_info_w.global_gain <= maxggain
                    ) {
                        cod_info_w.global_gain++
                    }
                }

                if (cod_info_w.global_gain > maxggain) break
                if (dumpOn) {
                    DumpHook.onTr?.invoke(
                        gfc, 23, cod_info_w.global_gain, cod_info_w.part2_3_length,
                        best_part2_3_length, 0, 0, 0
                    )
                }
            }

            /* compute the distortion in this quantization */
            calc_noise(cod_info_w, l3_xmin, distort, noise_info, prev_noise)
            noise_info.bits = cod_info_w.part2_3_length

            /* check if this quantization is better
             * than our saved quantization */
            if (cod_info.block_type != SHORT_TYPE) { // NORM, START or STOP type
                better = cfg.quant_comp
            } else {
                better = cfg.quant_comp_short
            }


            better = quant_compare(better, best_noise_info, noise_info, cod_info_w, distort)
            if (dumpOn) {
                DumpHook.onQc?.invoke(better, best_noise_info.over_count, best_noise_info.bits, best_noise_info.over_SSD, noise_info.over_count, noise_info.bits, noise_info.over_SSD)
                DumpHook.onTr?.invoke(
                    gfc, 24, better, noise_info.over_count, noise_info.bits,
                    noise_info.over_SSD, noise_info.tot_noise.toRawBits(),
                    noise_info.over_noise.toRawBits()
                )
                DumpHook.onTr?.invoke(
                    gfc, 25, noise_info.max_noise.toRawBits(), best_noise_info.over_count,
                    best_noise_info.bits, best_noise_info.over_SSD, cod_info_w.global_gain,
                    cod_info_w.part2_3_length
                )
            }


            // save data so we can restore this quantization later
            if (better != 0) {
                best_part2_3_length = cod_info.part2_3_length
                copyNoiseResult(best_noise_info, noise_info)
                cod_info.copyQuantStateFrom(cod_info_w)
                age = 0
                // save data so we can restore this quantization later
                xrpow.copyInto(save_xrpow, 0, 0, 576)
            } else {
                // early stop?
                age++
                if (cfg.full_outer_loop == 0) {
                    if (age > search_limit && best_noise_info.over_count == 0) break
                    if (cfg.noise_shaping_amp == 3 && bRefine != 0 && age > 30) break
                    if (cfg.noise_shaping_amp == 3 && bRefine != 0 &&
                        (cod_info_w.global_gain - best_ggain_pass1) > 15
                    ) break
                }
            }
        } while ((cod_info_w.global_gain + cod_info_w.scalefac_scale) < 255)

        if (cfg.noise_shaping_amp == 3) {
            if (bRefine == 0) {
                // refine search
                cod_info_w.copyQuantStateFrom(cod_info)
                save_xrpow.copyInto(xrpow, 0, 0, 576)
                age = 0
                best_ggain_pass1 = cod_info_w.global_gain

                bRefine = 1
            } else {
                // search already refined, stop
                bEndOfSearch = 1
            }
        } else {
            bEndOfSearch = 1
        }
    }

    /*  finish up
     */
    if (cfg.vbr == VBR_RH || cfg.vbr == VBR_MTRH || cfg.vbr == VBR_MT) {
        // restore for reuse on next try
        save_xrpow.copyInto(xrpow, 0, 0, 576)
    } else if ((gfc.sv_qnt.substep_shaping and 1) != 0) {
        // do the 'substep shaping'
        trancate_smallspectrums(gfc, cod_info, l3_xmin, xrpow)
    }

    return best_noise_info.over_count
}


/**
 * quantize.c: iteration_finish_one()
 *
 * Robert Hegemann 2000-09-06
 *
 * Update reservoir status after FINAL quantization/bitrate.
 */
fun iteration_finish_one(gfc: LameInternalFlags, gr: Int, ch: Int) {
    val cfg = gfc.cfg
    val l3_side = gfc.l3_side
    val cod_info = l3_side.tt[gr][ch]

    // try some better scalefac storage
    best_scalefac_store(gfc, gr, ch, l3_side)

    // best huffman_divide may save some bits too
    if (cfg.use_best_huffman == 1) best_huffman_divide(gfc, cod_info)

    // update reservoir status after FINAL quantization/bitrate
    ResvAdjust(gfc, cod_info)
}


/**
 * quantize.c: VBR_encode_granule()
 *
 * 2000-09-04 Robert Hegemann
 */
private fun VBR_encode_granule(
    gfc: LameInternalFlags,
    cod_info: GrInfo,
    l3_xmin: FloatArray, // allowed distortion of the scalefactor
    xrpow: FloatArray, // coloured magnitudes of spectral values
    ch: Int,
    min_bits_in: Int,
    max_bits_in: Int,
) {
    val bst_cod_info = gfc.scratch.qntVbrBstCodInfo
    val bst_xrpow = gfc.scratch.qntVbrBstXrpow
    val Max_bits = max_bits_in
    var min_bits = min_bits_in
    var max_bits = max_bits_in
    var real_bits = max_bits + 1
    var this_bits = (max_bits + min_bits) / 2
    var dbits: Int
    var over: Int
    var found = 0
    val sfb21_extra = gfc.sv_qnt.sfb21_extra

    bst_cod_info.l3_enc.fill(0) // memset(bst_cod_info.l3_enc, 0, sizeof(bst_cod_info.l3_enc))

    // search within round about 40 bits of optimal
    do {
        if (this_bits > Max_bits - 42) gfc.sv_qnt.sfb21_extra = 0
        else gfc.sv_qnt.sfb21_extra = sfb21_extra

        over = outer_loop(gfc, cod_info, l3_xmin, xrpow, ch, this_bits)

        /*  is quantization as good as we are looking for ?
         *  in this case: is no scalefactor band distorted?
         */
        if (over <= 0) {
            found = 1
            /*  now we know it can be done with "real_bits"
             *  and maybe we can skip some iterations
             */
            real_bits = cod_info.part2_3_length

            // store best quantization so far
            bst_cod_info.copyFrom(cod_info)
            xrpow.copyInto(bst_xrpow, 0, 0, 576)

            // try with fewer bits
            max_bits = real_bits - 32
            dbits = max_bits - min_bits
            this_bits = (max_bits + min_bits) / 2
        } else {
            // try with more bits
            min_bits = this_bits + 32
            dbits = max_bits - min_bits
            this_bits = (max_bits + min_bits) / 2

            if (found != 0) {
                found = 2
                // start again with best quantization so far
                cod_info.copyFrom(bst_cod_info)
                bst_xrpow.copyInto(xrpow, 0, 0, 576)
            }
        }
    } while (dbits > 12)

    gfc.sv_qnt.sfb21_extra = sfb21_extra

    /*  found=0 => nothing found, use last one
     *  found=1 => we just found the best and left the loop
     *  found=2 => we restored a good one and have now l3_enc to restore too
     */
    if (found == 2) {
        bst_cod_info.l3_enc.copyInto(cod_info.l3_enc, 0, 0, 576)
    }
}


/**
 * quantize.c: get_framebits()
 *
 * Robert Hegemann 2000-09-05
 *
 * Calculates
 * * how many bits are available for analog silent granules
 * * how many bits to use for the lowest allowed bitrate
 * * how many bits each bitrate would provide
 */
private fun get_framebits(gfc: LameInternalFlags, frameBits: IntArray) {
    val cfg = gfc.cfg
    val eov = gfc.ov_enc
    val bitsPerFrame = gfc.scratch.qntBpf
    var i: Int

    /*  always use at least this many bits per granule per channel
     *  unless we detect analog silence, see below
     */
    eov.bitrate_index = cfg.vbr_min_bitrate_index
    bitsPerFrame[0] = getframebits(gfc)

    // bits for analog silence
    eov.bitrate_index = 1
    bitsPerFrame[0] = getframebits(gfc)

    i = 1
    while (i <= cfg.vbr_max_bitrate_index) {
        eov.bitrate_index = i
        frameBits[i] = ResvFrameBegin(gfc, bitsPerFrame)
        i++
    }
}


/**
 * `pow(10.0, masking_lower_db * 0.1).toFloat()`, memoised per [QntStateVar_t]
 * on the raw binary32 bits of the exponent.
 *
 * The exponent is `mask_adjust` / `mask_adjust_short` minus a PE-derived
 * `adjust`, so it is the same value at every call site of a granule and usually
 * unchanged from frame to frame; a single-entry cache drops the repeated
 * `pow()`.  A hit returns the stored result of the *same* expression, so the
 * `pow` implementation, the double multiplication and the narrowing point are
 * untouched.
 */
private fun maskingLower(q: QntStateVar_t, masking_lower_db: FLOAT): FLOAT {
    val bits = masking_lower_db.toRawBits()
    if (q.cachedMaskDbValid && q.cachedMaskDbBits == bits) return q.cachedMaskLower

    val lower = pow(10.0, masking_lower_db * 0.1).toFloat()
    q.cachedMaskDbBits = bits
    q.cachedMaskLower = lower
    q.cachedMaskDbValid = true
    return lower
}


/**
 * quantize.c: VBR_old_prepare()
 *
 * 2000-09-04 Robert Hegemann
 *
 * * converts LR to MS coding when necessary
 * * calculates allowed/adjusted quantization noise amounts
 * * detects analog silent frames
 */
private fun VBR_old_prepare(
    gfc: LameInternalFlags,
    pe: Array<FloatArray>,
    ms_ener_ratio: FloatArray,
    ratio: Array<Array<III_psy_ratio>>,
    l3_xmin: Array<Array<FloatArray>>,
    frameBits: IntArray,
    min_bits: Array<IntArray>,
    max_bits: Array<IntArray>,
    bands: Array<IntArray>,
): Int {
    val cfg = gfc.cfg
    val eov = gfc.ov_enc

    var masking_lower_db: FLOAT
    var adjust: FLOAT = 0.0f
    var gr: Int
    var ch: Int
    var analog_silence = 1
    var avg: Int
    var mxb: Int
    var bits = 0
    val meanBitsOut = IntArray(1)

    eov.bitrate_index = cfg.vbr_max_bitrate_index
    // C: avg = ResvFrameBegin(gfc, &avg) / cfg->mode_gr;
    //   the value the callee writes into *mean_bits aliases `avg` but is
    //   overwritten by this very assignment, so it is discarded.
    avg = ResvFrameBegin(gfc, meanBitsOut) / cfg.mode_gr

    get_framebits(gfc, frameBits)

    gr = 0
    while (gr < cfg.mode_gr) {
        mxb = on_pe(gfc, pe, max_bits[gr], avg, gr, 0)
        if (gfc.ov_enc.mode_ext == MPG_MD_MS_LR) {
            ms_convert(gfc.l3_side, gr)
            reduce_side(max_bits[gr], ms_ener_ratio[gr], avg, mxb)
        }
        ch = 0
        while (ch < cfg.channels_out) {
            val cod_info = gfc.l3_side.tt[gr][ch]

            if (cod_info.block_type != SHORT_TYPE) { // NORM, START or STOP type
                adjust = (1.28 / (1 + exp(3.5 - pe[gr][ch] / 300.0)) - 0.05).toFloat()
                masking_lower_db = gfc.sv_qnt.mask_adjust - adjust
            } else {
                adjust = (2.56 / (1 + exp(3.5 - pe[gr][ch] / 300.0)) - 0.14).toFloat()
                masking_lower_db = gfc.sv_qnt.mask_adjust_short - adjust
            }
            gfc.sv_qnt.masking_lower = maskingLower(gfc.sv_qnt, masking_lower_db)

            init_outer_loop(gfc, cod_info)
            bands[gr][ch] = calc_xmin(gfc, ratio[gr][ch], cod_info, l3_xmin[gr][ch])
            if (bands[gr][ch] != 0) analog_silence = 0

            min_bits[gr][ch] = 126

            bits += max_bits[gr][ch]
            ch++
        }
        gr++
    }
    gr = 0
    while (gr < cfg.mode_gr) {
        ch = 0
        while (ch < cfg.channels_out) {
            if (bits > frameBits[cfg.vbr_max_bitrate_index] && bits > 0) {
                max_bits[gr][ch] *= frameBits[cfg.vbr_max_bitrate_index]
                max_bits[gr][ch] /= bits
            }
            if (min_bits[gr][ch] > max_bits[gr][ch]) min_bits[gr][ch] = max_bits[gr][ch]

            ch++ // for ch
        }
        gr++ // for gr
    }

    return analog_silence
}


/** quantize.c: bitpressure_strategy() */
private fun bitpressure_strategy(
    gfc: LameInternalFlags,
    l3_xmin: Array<Array<FloatArray>>,
    min_bits: Array<IntArray>,
    max_bits: Array<IntArray>,
) {
    val cfg = gfc.cfg
    var gr: Int
    var ch: Int
    var sfb: Int
    gr = 0
    while (gr < cfg.mode_gr) {
        ch = 0
        while (ch < cfg.channels_out) {
            val gi = gfc.l3_side.tt[gr][ch]
            // C walks the band array with `*pxmin++`; same base index here.
            val pxmin = l3_xmin[gr][ch]
            var p = 0
            sfb = 0
            while (sfb < gi.psy_lmax) {
                pxmin[p] = (pxmin[p] * (1.0 + .029 * sfb * sfb / SBMAX_l / SBMAX_l)).toFloat()
                p++
                sfb++
            }

            if (gi.block_type == SHORT_TYPE) {
                sfb = gi.sfb_smin
                while (sfb < SBMAX_s) {
                    pxmin[p] = (pxmin[p] * (1.0 + .029 * sfb * sfb / SBMAX_s / SBMAX_s)).toFloat()
                    p++
                    pxmin[p] = (pxmin[p] * (1.0 + .029 * sfb * sfb / SBMAX_s / SBMAX_s)).toFloat()
                    p++
                    pxmin[p] = (pxmin[p] * (1.0 + .029 * sfb * sfb / SBMAX_s / SBMAX_s)).toFloat()
                    p++
                    sfb++
                }
            }
            max_bits[gr][ch] = Max(min_bits[gr][ch].toDouble(), 0.9 * max_bits[gr][ch]).toInt()
            ch++
        }
        gr++
    }
}


/**
 * quantize.c: VBR_old_iteration_loop()
 *
 * Tries to find out how many bits are needed for each granule and channel to
 * get an acceptable quantization.  An appropriate bitrate will then be choosed
 * for quantization.  rh 8/99
 *
 * Robert Hegemann 2000-09-06 rewrite
 */
fun VBR_old_iteration_loop(
    gfc: LameInternalFlags,
    pe: Array<FloatArray>,
    ms_ener_ratio: FloatArray,
    ratio: Array<Array<III_psy_ratio>>,
) {
    val cfg = gfc.cfg
    val eov = gfc.ov_enc
    val sc = gfc.scratch
    val l3_xmin = sc.qntVbrL3Xmin
    val xrpow = sc.qntXrpow1
    val bands = sc.qntVbrBands
    val frameBits = sc.qntVbrFrameBits
    var used_bits: Int
    var bits: Int
    val min_bits = sc.qntVbrMinBits
    val max_bits = sc.qntVbrMaxBits
    val mean_bits = sc.qntMeanBits
    var ch: Int
    var gr: Int
    var analog_silence: Int
    val l3_side = gfc.l3_side

    analog_silence = VBR_old_prepare(
        gfc, pe, ms_ener_ratio, ratio,
        l3_xmin, frameBits, min_bits, max_bits, bands,
    )

    //---------------------------------
    while (true) {

        /*  quantize granules with lowest possible number of bits
         */

        used_bits = 0

        gr = 0
        while (gr < cfg.mode_gr) {
            ch = 0
            while (ch < cfg.channels_out) {
                var ret: Int
                val cod_info = l3_side.tt[gr][ch]

                /*  init_outer_loop sets up cod_info, scalefac and xrpow
                 */
                ret = init_xrpow(gfc, cod_info, xrpow)
                if (ret == 0 || max_bits[gr][ch] == 0) {
                    /*  xr contains no energy
                     *  l3_enc, our encoding data, will be quantized to zero
                     */
                    ch++ // continue with next channel
                    continue
                }

                VBR_encode_granule(
                    gfc, cod_info, l3_xmin[gr][ch], xrpow,
                    ch, min_bits[gr][ch], max_bits[gr][ch]
                )

                // do the 'substep shaping'
                if ((gfc.sv_qnt.substep_shaping and 1) != 0) {
                    trancate_smallspectrums(gfc, l3_side.tt[gr][ch], l3_xmin[gr][ch], xrpow)
                }

                ret = cod_info.part2_3_length + cod_info.part2_length
                used_bits += ret
                ch++ // for ch
            }
            gr++ // for gr
        }

        // find lowest bitrate able to hold used bits
        if (analog_silence != 0 && cfg.enforce_min_bitrate == 0) {
            /*  we detected analog silence and the user did not specify
             *  any hard framesize limit, so start with smallest possible frame
             */
            eov.bitrate_index = 1
        } else {
            eov.bitrate_index = cfg.vbr_min_bitrate_index
        }

        while (eov.bitrate_index < cfg.vbr_max_bitrate_index) {
            if (used_bits <= frameBits[eov.bitrate_index]) break
            eov.bitrate_index++
        }
        bits = ResvFrameBegin(gfc, mean_bits)

        if (used_bits <= bits) break

        bitpressure_strategy(gfc, l3_xmin, min_bits, max_bits)

    } // breaks adjusted

    //--------------------------------------

    gr = 0
    while (gr < cfg.mode_gr) {
        ch = 0
        while (ch < cfg.channels_out) {
            iteration_finish_one(gfc, gr, ch)
            ch++ // for ch
        }
        gr++ // for gr
    }
    ResvFrameEnd(gfc, mean_bits[0])
}


/**
 * quantize.c: VBR_new_prepare()
 */
private fun VBR_new_prepare(
    gfc: LameInternalFlags,
    pe: Array<FloatArray>,
    ratio: Array<Array<III_psy_ratio>>,
    l3_xmin: Array<Array<FloatArray>>,
    frameBits: IntArray,
    max_bits: Array<IntArray>,
    max_resv: IntArray,
): Int {
    val cfg = gfc.cfg
    val eov = gfc.ov_enc

    var gr: Int
    var ch: Int
    var analog_silence = 1
    val avg = gfc.scratch.qntMeanBits
    var bits = 0
    var maximum_framebits: Int

    if (cfg.free_format == 0) {
        eov.bitrate_index = cfg.vbr_max_bitrate_index
        ResvFrameBegin(gfc, avg)
        max_resv[0] = gfc.sv_enc.ResvMax

        get_framebits(gfc, frameBits)
        maximum_framebits = frameBits[cfg.vbr_max_bitrate_index]
    } else {
        eov.bitrate_index = 0
        maximum_framebits = ResvFrameBegin(gfc, avg)
        frameBits[0] = maximum_framebits
        max_resv[0] = gfc.sv_enc.ResvMax
    }

    gr = 0
    while (gr < cfg.mode_gr) {
        on_pe(gfc, pe, max_bits[gr], avg[0], gr, 0)
        if (gfc.ov_enc.mode_ext == MPG_MD_MS_LR) {
            ms_convert(gfc.l3_side, gr)
        }
        ch = 0
        while (ch < cfg.channels_out) {
            val cod_info = gfc.l3_side.tt[gr][ch]

            gfc.sv_qnt.masking_lower = maskingLower(gfc.sv_qnt, gfc.sv_qnt.mask_adjust)

            init_outer_loop(gfc, cod_info)
            if (0 != calc_xmin(gfc, ratio[gr][ch], cod_info, l3_xmin[gr][ch])) {
                analog_silence = 0
            }

            bits += max_bits[gr][ch]
            ch++
        }
        gr++
    }
    gr = 0
    while (gr < cfg.mode_gr) {
        ch = 0
        while (ch < cfg.channels_out) {
            if (bits > maximum_framebits && bits > 0) {
                max_bits[gr][ch] *= maximum_framebits
                max_bits[gr][ch] /= bits
            }

            ch++ // for ch
        }
        gr++ // for gr
    }
    if (analog_silence != 0) {
        max_resv[0] = 0
    }
    return analog_silence
}


/** quantize.c: VBR_new_iteration_loop() */
fun VBR_new_iteration_loop(
    gfc: LameInternalFlags,
    pe: Array<FloatArray>,
    ms_ener_ratio: FloatArray,
    ratio: Array<Array<III_psy_ratio>>,
) {
    val cfg = gfc.cfg
    val eov = gfc.ov_enc
    val sc = gfc.scratch
    val l3_xmin = sc.qntVbrL3Xmin
    val xrpow = sc.qntVbrXrpow
    val frameBits = sc.qntVbrFrameBits
    var used_bits: Int
    val max_bits = sc.qntVbrMaxBits
    var ch: Int
    var gr: Int
    var analog_silence: Int
    val pad = sc.qntVbrPad
    val l3_side = gfc.l3_side

    // memset(xrpow, 0, sizeof(xrpow));
    for (g in 0 until cfg.mode_gr) for (c in 0 until cfg.channels_out) xrpow[g][c].fill(0.0f)

    analog_silence = VBR_new_prepare(gfc, pe, ratio, l3_xmin, frameBits, max_bits, pad)

    gr = 0
    while (gr < cfg.mode_gr) {
        ch = 0
        while (ch < cfg.channels_out) {
            val cod_info = l3_side.tt[gr][ch]

            /*  init_outer_loop sets up cod_info, scalefac and xrpow
             */
            if (0 == init_xrpow(gfc, cod_info, xrpow[gr][ch])) {
                max_bits[gr][ch] = 0 // silent granule needs no bits
            }
            ch++ // for ch
        }
        gr++ // for gr
    }

    /*  quantize granules with lowest possible number of bits
     */

    used_bits = VBR_encode_frame(gfc, xrpow, l3_xmin, max_bits)

    if (cfg.free_format == 0) {
        var i: Int
        var j: Int

        // find lowest bitrate able to hold used bits
        if (analog_silence != 0 && cfg.enforce_min_bitrate == 0) {
            /*  we detected analog silence and the user did not specify
             *  any hard framesize limit, so start with smallest possible frame
             */
            i = 1
        } else {
            i = cfg.vbr_min_bitrate_index
        }

        while (i < cfg.vbr_max_bitrate_index) {
            if (used_bits <= frameBits[i]) break
            i++
        }
        if (i > cfg.vbr_max_bitrate_index) {
            i = cfg.vbr_max_bitrate_index
        }
        if (pad[0] > 0) {
            j = cfg.vbr_max_bitrate_index
            while (j > i) {
                val unused = frameBits[j] - used_bits
                if (unused <= pad[0]) break
                j--
            }
            eov.bitrate_index = j
        } else {
            eov.bitrate_index = i
        }
    } else {
        eov.bitrate_index = 0
    }
    if (used_bits <= frameBits[eov.bitrate_index]) {
        // update Reservoire status
        val mean_bits = sc.qntMeanBits
        ResvFrameBegin(gfc, mean_bits)
        gr = 0
        while (gr < cfg.mode_gr) {
            ch = 0
            while (ch < cfg.channels_out) {
                val cod_info = l3_side.tt[gr][ch]
                ResvAdjust(gfc, cod_info)
                ch++
            }
            gr++
        }
        ResvFrameEnd(gfc, mean_bits[0])
    } else {
        /* SHOULD NOT HAPPEN INTERNAL ERROR
         */
        ERRORF(gfc, "INTERNAL ERROR IN VBR NEW CODE, please send bug report\n")
        // C: exit(-1); -- common code cannot terminate the process; abort instead
        error("INTERNAL ERROR IN VBR NEW CODE")
    }
}


/**
 * quantize.c: calc_target_bits()
 *
 * Calculates target bits for ABR encoding.
 *
 * mt 2000/05/31
 */
private fun calc_target_bits(
    gfc: LameInternalFlags,
    pe: Array<FloatArray>,
    ms_ener_ratio: FloatArray,
    targ_bits_out: Array<IntArray>,
): CalcTargetBitsResult {
    val cfg = gfc.cfg
    val eov = gfc.ov_enc
    val l3_side = gfc.l3_side
    var res_factor: FLOAT
    var gr: Int
    var ch: Int
    var totbits: Int
    var mean_bits: Int
    val framesize = 576 * cfg.mode_gr
    var max_frame_bits = 0
    var analog_silence_bits = 0
    val targ_bits = Array(2) { IntArray(2) }
    val meanBitsOut = IntArray(1)

    eov.bitrate_index = cfg.vbr_max_bitrate_index
    // C: max_frame_bits = ResvFrameBegin(gfc, &mean_bits); -- mean_bits is
    // overwritten three lines below, so the out value is discarded
    max_frame_bits = ResvFrameBegin(gfc, meanBitsOut)

    eov.bitrate_index = 1
    mean_bits = getframebits(gfc) - cfg.sideinfo_len * 8
    analog_silence_bits = mean_bits / (cfg.mode_gr * cfg.channels_out)

    mean_bits = cfg.vbr_avg_bitrate_kbps * framesize * 1000
    if ((gfc.sv_qnt.substep_shaping and 1) != 0) mean_bits = (mean_bits * 1.09).toInt()
    mean_bits /= cfg.samplerate_out
    mean_bits -= cfg.sideinfo_len * 8
    mean_bits /= (cfg.mode_gr * cfg.channels_out)

    /*
       res_factor is the percentage of the target bitrate that should
       be used on average.  the remaining bits are added to the
       bitreservoir and used for difficult to encode frames.

       Since we are tracking the average bitrate, we should adjust
       res_factor "on the fly", increasing it if the average bitrate
       is greater than the requested bitrate, and decreasing it
       otherwise.  Reasonable ranges are from .9 to 1.0

       Until we get the above suggestion working, we use the following
       tuning:
       compression ratio    res_factor
       5.5  (256kbps)         1.0      no need for bitreservoir
       11   (128kbps)         .93      7% held for reservoir

       with linear interpolation for other values.

     */
    res_factor = (.93 + .07 * (11.0 - cfg.compression_ratio) / (11.0 - 5.5)).toFloat()
    if (res_factor < .90) res_factor = .90f
    if (res_factor > 1.00) res_factor = 1.00f

    gr = 0
    while (gr < cfg.mode_gr) {
        var sum = 0
        ch = 0
        while (ch < cfg.channels_out) {
            targ_bits[gr][ch] = (res_factor * mean_bits).toInt()

            if (pe[gr][ch] > 700) {
                var add_bits = ((pe[gr][ch] - 700) / 1.4).toInt()

                val cod_info = l3_side.tt[gr][ch]
                targ_bits[gr][ch] = (res_factor * mean_bits).toInt()

                // short blocks use a little extra, no matter what the pe
                if (cod_info.block_type == SHORT_TYPE) {
                    if (add_bits < mean_bits / 2) add_bits = mean_bits / 2
                }
                // at most increase bits by 1.5*average
                if (add_bits > mean_bits * 3 / 2) add_bits = mean_bits * 3 / 2
                else if (add_bits < 0) add_bits = 0

                targ_bits[gr][ch] += add_bits
            }
            if (targ_bits[gr][ch] > MAX_BITS_PER_CHANNEL) {
                targ_bits[gr][ch] = MAX_BITS_PER_CHANNEL
            }
            sum += targ_bits[gr][ch]
            ch++ // for ch
        }
        if (sum > MAX_BITS_PER_GRANULE) {
            ch = 0
            while (ch < cfg.channels_out) {
                targ_bits[gr][ch] *= MAX_BITS_PER_GRANULE
                targ_bits[gr][ch] /= sum
                ch++
            }
        }
        gr++ // for gr
    }

    if (gfc.ov_enc.mode_ext == MPG_MD_MS_LR) {
        gr = 0
        while (gr < cfg.mode_gr) {
            reduce_side(
                targ_bits[gr], ms_ener_ratio[gr], mean_bits * cfg.channels_out,
                MAX_BITS_PER_GRANULE
            )
            gr++
        }
    }

    // sum target bits
    totbits = 0
    gr = 0
    while (gr < cfg.mode_gr) {
        ch = 0
        while (ch < cfg.channels_out) {
            if (targ_bits[gr][ch] > MAX_BITS_PER_CHANNEL) {
                targ_bits[gr][ch] = MAX_BITS_PER_CHANNEL
            }
            totbits += targ_bits[gr][ch]
            ch++
        }
        gr++
    }

    // repartion target bits if needed
    if (totbits > max_frame_bits && max_frame_bits > 0) {
        val act_totbits = totbits
        totbits = 0
        gr = 0
        while (gr < cfg.mode_gr) {
            ch = 0
            while (ch < cfg.channels_out) {
                targ_bits[gr][ch] *= max_frame_bits
                targ_bits[gr][ch] /= act_totbits
                totbits += targ_bits[gr][ch]
                ch++
            }
            gr++
        }
    }

    // set output arguments
    gr = 0
    while (gr < cfg.mode_gr) {
        ch = 0
        while (ch < cfg.channels_out) {
            val gr_ch_bits = targ_bits[gr][ch]
            targ_bits_out[gr][ch] = gr_ch_bits
            if (analog_silence_bits > gr_ch_bits) analog_silence_bits = gr_ch_bits
            ch++
        }
        gr++
    }
    return CalcTargetBitsResult(analog_silence_bits, max_frame_bits)
}


/**
 * quantize.c: ABR_iteration_loop()
 *
 * Encode a frame with a disired average bitrate.
 *
 * mt 2000/05/31
 */
fun ABR_iteration_loop(
    gfc: LameInternalFlags,
    pe: Array<FloatArray>,
    ms_ener_ratio: FloatArray,
    ratio: Array<Array<III_psy_ratio>>,
) {
    val cfg = gfc.cfg
    val eov = gfc.ov_enc
    val sc = gfc.scratch
    val l3_xmin = sc.qntL3Xmin1
    val xrpow = sc.qntXrpow1
    val targ_bits = sc.qntTargBits2
    val mean_bits = sc.qntMeanBits
    var max_frame_bits: Int
    var ch: Int
    var gr: Int
    var ath_over: Int
    var analog_silence_bits: Int
    val l3_side = gfc.l3_side

    mean_bits[0] = 0

    // C passes &analog_silence_bits and &max_frame_bits; the pair comes back in
    // a data class here (see calc_target_bits).
    val targetBits = calc_target_bits(gfc, pe, ms_ener_ratio, targ_bits)
    analog_silence_bits = targetBits.analog_silence_bits
    max_frame_bits = targetBits.max_frame_bits

    // encode granules
    gr = 0
    while (gr < cfg.mode_gr) {

        if (gfc.ov_enc.mode_ext == MPG_MD_MS_LR) {
            ms_convert(gfc.l3_side, gr)
        }
        ch = 0
        while (ch < cfg.channels_out) {
            var adjust: FLOAT
            var masking_lower_db: FLOAT
            val cod_info = l3_side.tt[gr][ch]

            if (cod_info.block_type != SHORT_TYPE) { // NORM, START or STOP type
                // adjust = 1.28/(1+exp(3.5-pe[gr][ch]/300.))-0.05;
                adjust = 0.0f
                masking_lower_db = gfc.sv_qnt.mask_adjust - adjust
            } else {
                // adjust = 2.56/(1+exp(3.5-pe[gr][ch]/300.))-0.14;
                adjust = 0.0f
                masking_lower_db = gfc.sv_qnt.mask_adjust_short - adjust
            }
            gfc.sv_qnt.masking_lower = maskingLower(gfc.sv_qnt, masking_lower_db)


            /*  cod_info, scalefac and xrpow get initialized in init_outer_loop
             */
            init_outer_loop(gfc, cod_info)
            if (init_xrpow(gfc, cod_info, xrpow) != 0) {
                /*  xr contains energy we will have to encode
                 *  calculate the masking abilities
                 *  find some good quantization in outer_loop
                 */
                ath_over = calc_xmin(gfc, ratio[gr][ch], cod_info, l3_xmin)
                if (0 == ath_over) { // analog silence
                    targ_bits[gr][ch] = analog_silence_bits
                }

                outer_loop(gfc, cod_info, l3_xmin, xrpow, ch, targ_bits[gr][ch])
            }
            iteration_finish_one(gfc, gr, ch)
            ch++ // ch
        }
        gr++ // gr
    }

    // find a bitrate which can refill the resevoir to positive size.
    eov.bitrate_index = cfg.vbr_min_bitrate_index
    while (eov.bitrate_index <= cfg.vbr_max_bitrate_index) {
        if (ResvFrameBegin(gfc, mean_bits) >= 0) break
        eov.bitrate_index++
    }

    ResvFrameEnd(gfc, mean_bits[0])
}


/**
 * quantize.c: CBR_iteration_loop()
 *
 * Encodes one frame of MP3 data with constant bitrate.
 */
fun CBR_iteration_loop(
    gfc: LameInternalFlags,
    pe: Array<FloatArray>,
    ms_ener_ratio: FloatArray,
    ratio: Array<Array<III_psy_ratio>>,
) {
    val cfg = gfc.cfg
    val sc = gfc.scratch
    val l3_xmin = sc.qntL3Xmin1
    val xrpow = sc.qntXrpow1
    val targ_bits = sc.qntTargBits1
    val mean_bits = sc.qntMeanBits
    var max_bits: Int
    var gr: Int
    var ch: Int
    val l3_side = gfc.l3_side
    val dumpOn = DumpHook.enabled

    ResvFrameBegin(gfc, mean_bits)

    // quantize!
    gr = 0
    while (gr < cfg.mode_gr) {

        // calculate needed bits
        max_bits = on_pe(gfc, pe, targ_bits, mean_bits[0], gr, gr)

        if (gfc.ov_enc.mode_ext == MPG_MD_MS_LR) {
            ms_convert(gfc.l3_side, gr)
            reduce_side(targ_bits, ms_ener_ratio[gr], mean_bits[0], max_bits)
        }

        if (dumpOn) {
            DumpHook.onTb?.invoke(gfc.ov_enc.frame_number, gr, targ_bits[0], mean_bits[0], max_bits)
            DumpHook.onPe?.invoke(gfc.ov_enc.frame_number, gr, 0, pe[gr][0], targ_bits[0], max_bits)
        }

        ch = 0
        while (ch < cfg.channels_out) {
            var adjust: FLOAT
            var masking_lower_db: FLOAT
            val cod_info = l3_side.tt[gr][ch]

            if (cod_info.block_type != SHORT_TYPE) { // NORM, START or STOP type
                // adjust = 1.28/(1+exp(3.5-pe[gr][ch]/300.))-0.05;
                adjust = 0.0f
                masking_lower_db = gfc.sv_qnt.mask_adjust - adjust
            } else {
                // adjust = 2.56/(1+exp(3.5-pe[gr][ch]/300.))-0.14;
                adjust = 0.0f
                masking_lower_db = gfc.sv_qnt.mask_adjust_short - adjust
            }
            gfc.sv_qnt.masking_lower = maskingLower(gfc.sv_qnt, masking_lower_db)

            /*  init_outer_loop sets up cod_info, scalefac and xrpow
             */
            init_outer_loop(gfc, cod_info)
            if (init_xrpow(gfc, cod_info, xrpow) != 0) {
                /*  xr contains energy we will have to encode
                 *  calculate the masking abilities
                 *  find some good quantization in outer_loop
                 */
                calc_xmin(gfc, ratio[gr][ch], cod_info, l3_xmin)
                if (dumpOn) DumpHook.onQnt?.invoke(gfc, 0, gr, ch, xrpow, l3_xmin, 0)
                val over = outer_loop(gfc, cod_info, l3_xmin, xrpow, ch, targ_bits[ch])
                if (dumpOn) DumpHook.onQnt?.invoke(gfc, 1, gr, ch, xrpow, l3_xmin, over)
            }

            iteration_finish_one(gfc, gr, ch)
            ch++ // for ch
        }
        gr++ // for gr
    }

    ResvFrameEnd(gfc, mean_bits[0])
}








