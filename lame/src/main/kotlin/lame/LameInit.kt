package lame

/*
 * lame.c (part 1) -- parameter validation and derivation.
 *
 * Ported 1:1 from LAME 4.0 libmp3lame/lame.c: filter_coef(),
 * lame_init_params_ppflt(), optimum_bandwidth(), optimum_samplefreq(),
 * lame_init_qval(), linear_int() and the whole of lame_init_params().
 *
 * This is the function that decides what the encoder is actually going to do
 * (bitrate index, lowpass, ATH curve, VBR limits, scalefactor bands), so every
 * clamp and every integer/double conversion is reproduced exactly.
 */

private const val LAME_DEFAULT_QUALITY = 3

/** lame.c: filter_coef() */
private fun filter_coef(x: FLOAT): FLOAT {
    if (x > 1.0f) return 0.0f
    if (x <= 0.0f) return 1.0f
    return cos(PI / 2 * x.toDouble()).toFloat()
}

/** lame.c: lame_init_params_ppflt() */
fun lame_init_params_ppflt(gfc: LameInternalFlags) {
    val cfg = gfc.cfg

    var band: Int
    var maxband: Int
    var minband: Int
    var freq: FLOAT
    var lowpass_band = 32
    var highpass_band = -1

    if (cfg.lowpass1 > 0) {
        minband = 999
        band = 0
        while (band <= 31) {
            freq = band / 31.0f
            // this band and above will be zeroed
            if (freq >= cfg.lowpass2) {
                lowpass_band = Min(lowpass_band, band)
            }
            if (cfg.lowpass1 < freq && freq < cfg.lowpass2) {
                minband = Min(minband, band)
            }
            band++
        }

        // compute the *actual* transition band implemented by the polyphase filter
        if (minband == 999) {
            cfg.lowpass1 = (lowpass_band - .75f) / 31.0f
        } else {
            cfg.lowpass1 = (minband - .75f) / 31.0f
        }
        cfg.lowpass2 = lowpass_band / 31.0f
    }

    // make sure highpass filter is within 90% of what the effective highpass
    // frequency will be
    if (cfg.highpass2 > 0) {
        if (cfg.highpass2.toDouble() < .9 * (.75 / 31.0)) {
            cfg.highpass1 = 0.0f
            cfg.highpass2 = 0.0f
            MSGF(gfc, "Warning: highpass filter disabled.  highpass frequency too small\n")
        }
    }

    if (cfg.highpass2 > 0) {
        maxband = -1
        band = 0
        while (band <= 31) {
            freq = band / 31.0f
            // this band and below will be zeroed
            if (freq <= cfg.highpass1) {
                highpass_band = Max(highpass_band, band)
            }
            if (cfg.highpass1 < freq && freq < cfg.highpass2) {
                maxband = Max(maxband, band)
            }
            band++
        }
        // compute the *actual* transition band implemented by the polyphase filter
        cfg.highpass1 = highpass_band / 31.0f
        if (maxband == -1) {
            cfg.highpass2 = (highpass_band + .75f) / 31.0f
        } else {
            cfg.highpass2 = (maxband + .75f) / 31.0f
        }
    }

    band = 0
    while (band < 32) {
        var fc1: FLOAT
        var fc2: FLOAT
        freq = band / 31.0f
        if (cfg.highpass2 > cfg.highpass1) {
            fc1 = filter_coef(((cfg.highpass2 - freq).toDouble() / ((cfg.highpass2 - cfg.highpass1).toDouble() + 1e-20)).toFloat())
        } else {
            fc1 = 1.0f
        }
        if (cfg.lowpass2 > cfg.lowpass1) {
            fc2 = filter_coef(((freq - cfg.lowpass1).toDouble() / ((cfg.lowpass2 - cfg.lowpass1).toDouble() + 1e-20)).toFloat())
        } else {
            fc2 = 1.0f
        }
        gfc.sv_enc.amp_filter[band] = fc1 * fc2
        band++
    }
}

// lame.c: band_pass_t freq_map[] inside optimum_bandwidth()
private val OPTIMUM_BANDWIDTH_LOWPASS = intArrayOf(
    2000, 3700, 3900, 5500, 7000, 7500, 10000, 11000, 13500,
    15100, 15600, 17000, 17500, 18600, 19400, 19700, 20500,
)

/** lame.c: optimum_bandwidth() */
private fun optimum_bandwidth(lowpass: DoubleArray, upperlimit: DoubleArray, bitrate: Int) {
    val table_index = nearestBitrateFullIndex(bitrate)
    lowpass[0] = OPTIMUM_BANDWIDTH_LOWPASS[table_index].toDouble()
    // C keeps `upperlimit` unused today
    if (upperlimit.isNotEmpty()) upperlimit[0] = upperlimit[0]
}

/** lame.c: optimum_samplefreq() */
private fun optimum_samplefreq(lowpassfreq: Int, input_samplefreq: Int): Int {
    var suggested_samplefreq = 44100

    if (input_samplefreq >= 48000) suggested_samplefreq = 48000
    else if (input_samplefreq >= 44100) suggested_samplefreq = 44100
    else if (input_samplefreq >= 32000) suggested_samplefreq = 32000
    else if (input_samplefreq >= 24000) suggested_samplefreq = 24000
    else if (input_samplefreq >= 22050) suggested_samplefreq = 22050
    else if (input_samplefreq >= 16000) suggested_samplefreq = 16000
    else if (input_samplefreq >= 12000) suggested_samplefreq = 12000
    else if (input_samplefreq >= 11025) suggested_samplefreq = 11025
    else if (input_samplefreq >= 8000) suggested_samplefreq = 8000

    if (lowpassfreq == -1) return suggested_samplefreq

    if (lowpassfreq <= 15960) suggested_samplefreq = 44100
    if (lowpassfreq <= 15250) suggested_samplefreq = 32000
    if (lowpassfreq <= 11220) suggested_samplefreq = 24000
    if (lowpassfreq <= 9970) suggested_samplefreq = 22050
    if (lowpassfreq <= 7230) suggested_samplefreq = 16000
    if (lowpassfreq <= 5420) suggested_samplefreq = 12000
    if (lowpassfreq <= 4510) suggested_samplefreq = 11025
    if (lowpassfreq <= 3970) suggested_samplefreq = 8000

    if (input_samplefreq < suggested_samplefreq) {
        // choose a valid MPEG sample frequency above the input sample frequency
        // to avoid SFB21/12 bitrate bloat
        if (input_samplefreq > 44100) return 48000
        if (input_samplefreq > 32000) return 44100
        if (input_samplefreq > 24000) return 32000
        if (input_samplefreq > 22050) return 24000
        if (input_samplefreq > 16000) return 22050
        if (input_samplefreq > 12000) return 16000
        if (input_samplefreq > 11025) return 12000
        if (input_samplefreq > 8000) return 11025
        return 8000
    }
    return suggested_samplefreq
}

/** lame.c: linear_int() */
private fun linear_int(a: Double, b: Double, m: Double): Double = a + m * (b - a)

/** lame.c: lame_init_qval() -- set internal feature flags from the quality level. */
private fun lame_init_qval(gfp: LameGlobalFlags) {
    val gfc = gfp.internal_flags!!
    val cfg = gfc.cfg

    when (gfp.quality) {
        // 9: no psymodel, no noise shaping
        9 -> {
            cfg.noise_shaping = 0
            cfg.noise_shaping_amp = 0
            cfg.noise_shaping_stop = 0
            cfg.use_best_huffman = 0
            cfg.full_outer_loop = 0
        }
        // 7: use psymodel (for short block and m/s switching), but no noise shaping
        8, 7 -> {
            if (gfp.quality == 8) gfp.quality = 7
            cfg.noise_shaping = 0
            cfg.noise_shaping_amp = 0
            cfg.noise_shaping_stop = 0
            cfg.use_best_huffman = 0
            cfg.full_outer_loop = 0
            if (cfg.vbr == VBR_MT || cfg.vbr == VBR_MTRH) {
                cfg.full_outer_loop = -1
            }
        }
        6, 5 -> {
            if (cfg.noise_shaping == 0) cfg.noise_shaping = 1
            cfg.noise_shaping_amp = 0
            cfg.noise_shaping_stop = 0
            if (cfg.subblock_gain == -1) cfg.subblock_gain = 1
            cfg.use_best_huffman = 0
            cfg.full_outer_loop = 0
        }
        4 -> {
            if (cfg.noise_shaping == 0) cfg.noise_shaping = 1
            cfg.noise_shaping_amp = 0
            cfg.noise_shaping_stop = 0
            if (cfg.subblock_gain == -1) cfg.subblock_gain = 1
            cfg.use_best_huffman = 1
            cfg.full_outer_loop = 0
        }
        3 -> {
            if (cfg.noise_shaping == 0) cfg.noise_shaping = 1
            cfg.noise_shaping_amp = 1
            cfg.noise_shaping_stop = 1
            if (cfg.subblock_gain == -1) cfg.subblock_gain = 1
            cfg.use_best_huffman = 1
            cfg.full_outer_loop = 0
        }
        2 -> {
            if (cfg.noise_shaping == 0) cfg.noise_shaping = 1
            if (gfc.sv_qnt.substep_shaping == 0) gfc.sv_qnt.substep_shaping = 2
            cfg.noise_shaping_amp = 1
            cfg.noise_shaping_stop = 1
            if (cfg.subblock_gain == -1) cfg.subblock_gain = 1
            cfg.use_best_huffman = 1 // inner loop
            cfg.full_outer_loop = 0
        }
        1 -> {
            if (cfg.noise_shaping == 0) cfg.noise_shaping = 1
            if (gfc.sv_qnt.substep_shaping == 0) gfc.sv_qnt.substep_shaping = 2
            cfg.noise_shaping_amp = 2
            cfg.noise_shaping_stop = 1
            if (cfg.subblock_gain == -1) cfg.subblock_gain = 1
            cfg.use_best_huffman = 1
            cfg.full_outer_loop = 0
        }
        0 -> {
            if (cfg.noise_shaping == 0) cfg.noise_shaping = 1
            if (gfc.sv_qnt.substep_shaping == 0) gfc.sv_qnt.substep_shaping = 2
            cfg.noise_shaping_amp = 2
            cfg.noise_shaping_stop = 1
            if (cfg.subblock_gain == -1) cfg.subblock_gain = 1
            // C: use_best_huffman = 1 /* type 2 disabled because of its
            // slowness, in favor of full outer loop search */
            cfg.use_best_huffman = 1
            cfg.full_outer_loop = 1
        }
        else -> {
            cfg.noise_shaping = 0
            cfg.noise_shaping_amp = 0
            cfg.noise_shaping_stop = 0
            cfg.use_best_huffman = 0
            cfg.full_outer_loop = 0
        }
    }
}

/** lame.c: lame_init_params() -- validate and derive everything from the user settings. */
fun lame_init_params(gfp: LameGlobalFlags): Int {
    var i: Int
    var j: Int

    if (!is_lame_global_flags_valid(gfp)) return -1

    val gfc = gfp.internal_flags ?: return -1
    if (is_lame_internal_flags_valid(gfc)) return -1 // already initialized

    // start updating lame internal flags
    gfc.class_id = LAME_ID.toULong()
    gfc.lame_init_params_successful = 0

    if (gfp.samplerate_in < 1) return -1 // input sample rate makes no sense
    if (gfp.num_channels < 1 || 2 < gfp.num_channels) return -1
    if (gfp.samplerate_out != 0) {
        val v = IntArray(1)
        if (SmpFrqIndex(gfp.samplerate_out, v) < 0) return -1
    }

    val cfg = gfc.cfg

    cfg.enforce_min_bitrate = gfp.VBR_hard_min
    cfg.analysis = gfp.analysis
    if (cfg.analysis != 0) gfp.write_lame_tag = 0

    // report functions copied from user flags into internal state
    gfc.report_msg = gfp.report.msgf
    gfc.report_dbg = gfp.report.debugf
    gfc.report_err = gfp.report.errorf

    gfc.CPU_features.AMD_3DNow = if (gfp.asm_optimizations.amd3dnow != 0) has_3DNow() else 0
    gfc.CPU_features.MMX = if (gfp.asm_optimizations.mmx != 0) has_MMX() else 0
    if (gfp.asm_optimizations.sse != 0) {
        gfc.CPU_features.SSE = has_SSE()
        gfc.CPU_features.SSE2 = has_SSE2()
    } else {
        gfc.CPU_features.SSE = 0
        gfc.CPU_features.SSE2 = 0
    }

    cfg.vbr = gfp.VBR
    cfg.error_protection = gfp.error_protection
    cfg.copyright = gfp.copyright
    cfg.original = gfp.original
    cfg.extension = gfp.extension
    cfg.emphasis = gfp.emphasis

    cfg.channels_in = gfp.num_channels
    if (cfg.channels_in == 1) gfp.mode = MPEG_MODE_MONO
    cfg.channels_out = if (gfp.mode == MPEG_MODE_MONO) 1 else 2
    if (gfp.mode != MPEG_MODE_JOINT_STEREO) gfp.force_ms = 0
    cfg.force_ms = gfp.force_ms

    if (cfg.vbr == VBR_OFF && gfp.VBR_mean_bitrate_kbps != 128 && gfp.brate == 0)
        gfp.brate = gfp.VBR_mean_bitrate_kbps

    when (cfg.vbr) {
        VBR_OFF, VBR_MTRH, VBR_MT -> {
            // these modes can handle free format condition
        }
        else -> gfp.free_format = 0 // mode can't be mixed with free format
    }

    cfg.free_format = gfp.free_format

    if (cfg.vbr == VBR_OFF && gfp.brate == 0) {
        // no bitrate or compression ratio specified, use 11.025
        if (EQ(gfp.compression_ratio, 0.0f))
            gfp.compression_ratio = 11.025f // rate to compress a CD down to exactly 128000 bps
    }

    // find bitrate if user specify a compression ratio
    if (cfg.vbr == VBR_OFF && gfp.compression_ratio > 0) {
        if (gfp.samplerate_out == 0)
            gfp.samplerate_out = map2MP3Frequency((0.97 * gfp.samplerate_in).toInt())

        gfp.brate = (gfp.samplerate_out * 16 * cfg.channels_out /
            (1e3 * gfp.compression_ratio)).toInt()

        // we need the version for the bitrate table look up
        val v = IntArray(1)
        cfg.samplerate_index = SmpFrqIndex(gfp.samplerate_out, v)
        cfg.version = v[0]

        if (cfg.free_format == 0) // for non Free Format find the nearest allowed bitrate
            gfp.brate = FindNearestBitrate(gfp.brate, cfg.version, gfp.samplerate_out)
    }
    if (gfp.samplerate_out != 0) {
        if (gfp.samplerate_out < 16000) {
            gfp.VBR_mean_bitrate_kbps = Max(gfp.VBR_mean_bitrate_kbps, 8)
            gfp.VBR_mean_bitrate_kbps = Min(gfp.VBR_mean_bitrate_kbps, 64)
        } else if (gfp.samplerate_out < 32000) {
            gfp.VBR_mean_bitrate_kbps = Max(gfp.VBR_mean_bitrate_kbps, 8)
            gfp.VBR_mean_bitrate_kbps = Min(gfp.VBR_mean_bitrate_kbps, 160)
        } else {
            gfp.VBR_mean_bitrate_kbps = Max(gfp.VBR_mean_bitrate_kbps, 32)
            gfp.VBR_mean_bitrate_kbps = Min(gfp.VBR_mean_bitrate_kbps, 320)
        }
    }

    DumpHook.onGfp?.invoke(
        1, gfp.VBR_q, gfp.VBR_q_frac, gfp.preset, gfp.exp_nspsytune,
        gfp.samplerate_in, gfp.samplerate_out
    )
    // mapping VBR scale to internal VBR quality settings
    if (gfp.samplerate_out == 0 && (cfg.vbr == VBR_MT || cfg.vbr == VBR_MTRH)) {
        val qval = gfp.VBR_q + gfp.VBR_q_frac
        // { sr_a, qa, qb, ta, tb, lp }
        val m = arrayOf(
            floatArrayOf(48000f, 0.0f, 6.5f, 0.0f, 6.5f, 23700f),
            floatArrayOf(44100f, 0.0f, 6.5f, 0.0f, 6.5f, 21780f),
            floatArrayOf(32000f, 6.5f, 8.0f, 5.2f, 6.5f, 15800f),
            floatArrayOf(24000f, 8.0f, 8.5f, 5.2f, 6.0f, 11850f),
            floatArrayOf(22050f, 8.5f, 9.01f, 5.2f, 6.5f, 10892f),
            floatArrayOf(16000f, 9.01f, 9.4f, 4.9f, 6.5f, 7903f),
            floatArrayOf(12000f, 9.4f, 9.6f, 4.5f, 6.0f, 5928f),
            floatArrayOf(11025f, 9.6f, 9.9f, 5.1f, 6.5f, 5446f),
            floatArrayOf(8000f, 9.9f, 10.0f, 4.9f, 6.5f, 3952f),
        )
        for (k in 2 until 9) {
            if (gfp.samplerate_in == m[k][0].toInt()) {
                if (qval < m[k][1]) {
                    // C: `double d = qval / m[i].qa;` -- the division is FLOAT
                    // (both operands are float) and only then widened to double,
                    // so the second multiply is double * float.  Keeping the
                    // whole expression in Float rounds (e.g.) 5/6.5*5.2 up to
                    // exactly 4.0 where C keeps 3.9999997, which changes the
                    // truncated VBR quality and hence the recorded preset.
                    val dq = qval / m[k][1]
                    val d = dq.toDouble() * m[k][3].toDouble()
                    gfp.VBR_q = d.toInt()
                    gfp.VBR_q_frac = (d - gfp.VBR_q.toDouble()).toFloat()
                }
            }
            if (gfp.samplerate_in >= m[k][0].toInt()) {
                if (m[k][1] <= qval && qval < m[k][2]) {
                    val q_ = m[k][2] - m[k][1]
                    val t_ = m[k][4] - m[k][3]
                    val d = m[k][3] + t_ * (qval - m[k][1]) / q_
                    gfp.VBR_q = d.toInt()
                    gfp.VBR_q_frac = d - gfp.VBR_q
                    gfp.samplerate_out = m[k][0].toInt()
                    if (gfp.lowpassfreq == 0) {
                        gfp.lowpassfreq = -1
                    }
                    break
                }
            }
        }
    }

    // if a filter has not been enabled, see if we should add one
    if (gfp.lowpassfreq == 0) {
        var lowpass: Double
        val highpass = DoubleArray(1)

        run {
            val lowpassHolder = doubleArrayOf(16000.0)
            when (cfg.vbr) {
                VBR_OFF -> optimum_bandwidth(lowpassHolder, highpass, gfp.brate)
                VBR_ABR -> optimum_bandwidth(lowpassHolder, highpass, gfp.VBR_mean_bitrate_kbps)
                VBR_RH -> {
                    val x = intArrayOf(
                        19500, 19000, 18600, 18000, 17500, 16000, 15600, 14900, 12500, 10000, 3950
                    )
                    lowpassHolder[0] = if (0 <= gfp.VBR_q && gfp.VBR_q <= 9) {
                        linear_int(
                            x[gfp.VBR_q].toDouble(), x[gfp.VBR_q + 1].toDouble(),
                            gfp.VBR_q_frac.toDouble()
                        )
                    } else 19500.0
                }
                VBR_MTRH, VBR_MT -> {
                    val x = intArrayOf(
                        24000, 19500, 18500, 18000, 17500, 17000, 16500, 15600, 15200, 7230, 3950
                    )
                    lowpassHolder[0] = if (0 <= gfp.VBR_q && gfp.VBR_q <= 9) {
                        linear_int(
                            x[gfp.VBR_q].toDouble(), x[gfp.VBR_q + 1].toDouble(),
                            gfp.VBR_q_frac.toDouble()
                        )
                    } else 21500.0
                }
                else -> {
                    val x = intArrayOf(
                        19500, 19000, 18500, 18000, 17500, 16500, 15500, 14500, 12500, 9500, 3950
                    )
                    lowpassHolder[0] = if (0 <= gfp.VBR_q && gfp.VBR_q <= 9) {
                        linear_int(
                            x[gfp.VBR_q].toDouble(), x[gfp.VBR_q + 1].toDouble(),
                            gfp.VBR_q_frac.toDouble()
                        )
                    } else 19500.0
                }
            }
            lowpass = lowpassHolder[0]
        }

        if (gfp.mode == MPEG_MODE_MONO && (cfg.vbr == VBR_OFF || cfg.vbr == VBR_ABR))
            lowpass *= 1.5

        gfp.lowpassfreq = lowpass.toInt()
    }

    DumpHook.onGfp?.invoke(
        3, gfp.lowpassfreq, 0.0f, gfp.brate, gfp.quality, gfp.samplerate_in, gfp.samplerate_out
    )
    if (gfp.samplerate_out == 0) {
        if (2 * gfp.lowpassfreq > gfp.samplerate_in) {
            gfp.lowpassfreq = gfp.samplerate_in / 2
        }
        gfp.samplerate_out = optimum_samplefreq(gfp.lowpassfreq, gfp.samplerate_in)
    }
    if (cfg.vbr == VBR_MT || cfg.vbr == VBR_MTRH) {
        gfp.lowpassfreq = Min(24000, gfp.lowpassfreq)
    } else {
        gfp.lowpassfreq = Min(20500, gfp.lowpassfreq)
    }
    gfp.lowpassfreq = Min(gfp.samplerate_out / 2, gfp.lowpassfreq)

    if (cfg.vbr == VBR_OFF) {
        gfp.compression_ratio = (gfp.samplerate_out * 16 * cfg.channels_out /
            (1e3 * gfp.brate)).toFloat()
    }
    if (cfg.vbr == VBR_ABR) {
        gfp.compression_ratio = (gfp.samplerate_out * 16 * cfg.channels_out /
            (1e3 * gfp.VBR_mean_bitrate_kbps)).toFloat()
    }

    cfg.disable_reservoir = gfp.disable_reservoir
    cfg.lowpassfreq = gfp.lowpassfreq
    cfg.highpassfreq = gfp.highpassfreq
    cfg.samplerate_in = gfp.samplerate_in
    cfg.samplerate_out = gfp.samplerate_out
    cfg.mode_gr = if (cfg.samplerate_out <= 24000) 1 else 2 // granules per frame

    when (cfg.vbr) {
        VBR_MT, VBR_RH, VBR_MTRH -> {
            // numbers are a bit strange, but they determine the lowpass value
            val cmp = floatArrayOf(5.7f, 6.5f, 7.3f, 8.2f, 10.0f, 11.9f, 13.0f, 14.0f, 15.0f, 16.5f)
            gfp.compression_ratio = cmp[gfp.VBR_q]
        }
        VBR_ABR -> gfp.compression_ratio = (cfg.samplerate_out * 16 * cfg.channels_out /
            (1e3 * gfp.VBR_mean_bitrate_kbps)).toFloat()
        else -> gfp.compression_ratio = (cfg.samplerate_out * 16 * cfg.channels_out /
            (1e3 * gfp.brate)).toFloat()
    }

    // mode = -1 (not set by user) or MONO (because of only 1 input channel).
    // If mode has not been set, then select J-STEREO
    if (gfp.mode == MPEG_MODE_NOT_SET) {
        gfp.mode = MPEG_MODE_JOINT_STEREO
    }

    cfg.mode = gfp.mode

    // apply user driven high pass filter
    if (cfg.highpassfreq > 0) {
        cfg.highpass1 = (2.0 * cfg.highpassfreq).toFloat()
        if (gfp.highpasswidth >= 0) {
            cfg.highpass2 = (2.0 * (cfg.highpassfreq + gfp.highpasswidth)).toFloat()
        } else {
            cfg.highpass2 = ((1 + 0.00) * 2.0 * cfg.highpassfreq).toFloat()
        }
        cfg.highpass1 /= cfg.samplerate_out.toFloat()
        cfg.highpass2 /= cfg.samplerate_out.toFloat()
    } else {
        cfg.highpass1 = 0.0f
        cfg.highpass2 = 0.0f
    }
    // apply user driven low pass filter
    cfg.lowpass1 = 0.0f
    cfg.lowpass2 = 0.0f
    if (cfg.lowpassfreq > 0 && cfg.lowpassfreq < (cfg.samplerate_out / 2)) {
        cfg.lowpass2 = (2.0 * cfg.lowpassfreq).toFloat()
        if (gfp.lowpasswidth >= 0) {
            cfg.lowpass1 = (2.0 * (cfg.lowpassfreq - gfp.lowpasswidth)).toFloat()
            if (cfg.lowpass1 < 0) cfg.lowpass1 = 0.0f
        } else {
            cfg.lowpass1 = ((1 - 0.00) * 2.0 * cfg.lowpassfreq).toFloat()
        }
        cfg.lowpass1 /= cfg.samplerate_out.toFloat()
        cfg.lowpass2 /= cfg.samplerate_out.toFloat()
    }

    // compute info needed for polyphase filter (filter type==0, default)
    lame_init_params_ppflt(gfc)

    // samplerate and bitrate index
    run {
        val v = IntArray(1)
        cfg.samplerate_index = SmpFrqIndex(cfg.samplerate_out, v)
        cfg.version = v[0]
    }

    if (cfg.vbr == VBR_OFF) {
        if (cfg.free_format != 0) {
            gfc.ov_enc.bitrate_index = 0
        } else {
            gfp.brate = FindNearestBitrate(gfp.brate, cfg.version, cfg.samplerate_out)
            gfc.ov_enc.bitrate_index = BitrateIndex(gfp.brate, cfg.version, cfg.samplerate_out)
            if (gfc.ov_enc.bitrate_index <= 0) {
                gfc.ov_enc.bitrate_index = 8
            }
        }
    } else {
        gfc.ov_enc.bitrate_index = 1
    }

    init_bit_stream_w(gfc)

    j = cfg.samplerate_index + (3 * cfg.version) + (if (cfg.samplerate_out < 16000) 6 else 0)
    for (k in 0 until SBMAX_l + 1) gfc.scalefac_band.l[k] = sfBandIndex[j].l[k]

    for (k in 0 until PSFB21 + 1) {
        val size = (gfc.scalefac_band.l[22] - gfc.scalefac_band.l[21]) / PSFB21
        val start = gfc.scalefac_band.l[21] + k * size
        gfc.scalefac_band.psfb21[k] = start
    }
    gfc.scalefac_band.psfb21[PSFB21] = 576

    for (k in 0 until SBMAX_s + 1) gfc.scalefac_band.s[k] = sfBandIndex[j].s[k]

    for (k in 0 until PSFB12 + 1) {
        val size = (gfc.scalefac_band.s[13] - gfc.scalefac_band.s[12]) / PSFB12
        val start = gfc.scalefac_band.s[12] + k * size
        gfc.scalefac_band.psfb12[k] = start
    }
    gfc.scalefac_band.psfb12[PSFB12] = 192

    // determine the mean bitrate for main data
    if (cfg.mode_gr == 2) // MPEG 1
        cfg.sideinfo_len = if (cfg.channels_out == 1) 4 + 17 else 4 + 32
    else // MPEG 2
        cfg.sideinfo_len = if (cfg.channels_out == 1) 4 + 9 else 4 + 17

    if (cfg.error_protection != 0) cfg.sideinfo_len += 2

    run {
        for (k in 0 until 19) gfc.sv_enc.pefirbuf[k] = (700 * cfg.mode_gr * cfg.channels_out).toFloat()
        if (gfp.ATHtype == -1) gfp.ATHtype = 4
    }

    when (cfg.vbr) {
        VBR_MT, VBR_MTRH -> {
            if (gfp.strict_ISO < 0) gfp.strict_ISO = MDB_MAXIMUM
            if (gfp.useTemporal < 0) gfp.useTemporal = 0 // off by default for this VBR mode

            DumpHook.onGfp?.invoke(
            2, gfp.VBR_q, gfp.VBR_q_frac, gfp.preset, gfp.exp_nspsytune,
            gfp.samplerate_in, gfp.samplerate_out
        )
        apply_preset(gfp, 500 - (gfp.VBR_q * 10), 0)
            // the newer VBR code supports only a limited subset of quality levels
            if (gfp.quality < 0) gfp.quality = LAME_DEFAULT_QUALITY
            if (gfp.quality < 5) gfp.quality = 0
            if (gfp.quality > 7) gfp.quality = 7

            // sfb21 extra only with MPEG-1 at higher sampling rates
            if (gfp.experimentalY != 0) gfc.sv_qnt.sfb21_extra = 0
            else gfc.sv_qnt.sfb21_extra = if (cfg.samplerate_out > 44000) 1 else 0
        }
        VBR_RH -> {
            DumpHook.onGfp?.invoke(
            2, gfp.VBR_q, gfp.VBR_q_frac, gfp.preset, gfp.exp_nspsytune,
            gfp.samplerate_in, gfp.samplerate_out
        )
        apply_preset(gfp, 500 - (gfp.VBR_q * 10), 0)
            if (gfp.experimentalY != 0) gfc.sv_qnt.sfb21_extra = 0
            else gfc.sv_qnt.sfb21_extra = if (cfg.samplerate_out > 44000) 1 else 0
            // VBR needs at least the output of GPSYCHO
            if (gfp.quality > 6) gfp.quality = 6
            if (gfp.quality < 0) gfp.quality = LAME_DEFAULT_QUALITY
        }
        else -> { // cbr/abr
            gfc.sv_qnt.sfb21_extra = 0
            if (gfp.quality < 0) gfp.quality = LAME_DEFAULT_QUALITY
            if (cfg.vbr == VBR_OFF) lame_set_VBR_mean_bitrate_kbps(gfp, gfp.brate)
            // second, set parameters depending on bitrate
            apply_preset(gfp, gfp.VBR_mean_bitrate_kbps, 0)
            gfp.VBR = cfg.vbr
        }
    }

    // initialize default values common for all modes
    gfc.sv_qnt.mask_adjust = gfp.maskingadjust
    gfc.sv_qnt.mask_adjust_short = gfp.maskingadjust_short

    // just another daily changing developer switch
    if (gfp.tune != 0) {
        gfc.sv_qnt.mask_adjust += gfp.tune_value_a
        gfc.sv_qnt.mask_adjust_short += gfp.tune_value_a
    }

    if (cfg.vbr != VBR_OFF) { // choose a min/max bitrate for VBR
        cfg.vbr_min_bitrate_index = 1 // default: allow 8 kbps (MPEG-2) or 32 kbps (MPEG-1)
        cfg.vbr_max_bitrate_index = 14 // default: allow 160 kbps (MPEG-2) or 320 kbps (MPEG-1)
        if (cfg.samplerate_out < 16000) cfg.vbr_max_bitrate_index = 8
        if (gfp.VBR_min_bitrate_kbps != 0) {
            gfp.VBR_min_bitrate_kbps =
                FindNearestBitrate(gfp.VBR_min_bitrate_kbps, cfg.version, cfg.samplerate_out)
            cfg.vbr_min_bitrate_index =
                BitrateIndex(gfp.VBR_min_bitrate_kbps, cfg.version, cfg.samplerate_out)
            if (cfg.vbr_min_bitrate_index < 0) cfg.vbr_min_bitrate_index = 1
        }
        if (gfp.VBR_max_bitrate_kbps != 0) {
            gfp.VBR_max_bitrate_kbps =
                FindNearestBitrate(gfp.VBR_max_bitrate_kbps, cfg.version, cfg.samplerate_out)
            cfg.vbr_max_bitrate_index =
                BitrateIndex(gfp.VBR_max_bitrate_kbps, cfg.version, cfg.samplerate_out)
            if (cfg.vbr_max_bitrate_index < 0) {
                cfg.vbr_max_bitrate_index = if (cfg.samplerate_out < 16000) 8 else 14
            }
        }
        gfp.VBR_min_bitrate_kbps = bitrate_table[cfg.version][cfg.vbr_min_bitrate_index]
        gfp.VBR_max_bitrate_kbps = bitrate_table[cfg.version][cfg.vbr_max_bitrate_index]
        gfp.VBR_mean_bitrate_kbps =
            Min(bitrate_table[cfg.version][cfg.vbr_max_bitrate_index], gfp.VBR_mean_bitrate_kbps)
        gfp.VBR_mean_bitrate_kbps =
            Max(bitrate_table[cfg.version][cfg.vbr_min_bitrate_index], gfp.VBR_mean_bitrate_kbps)
    }

    cfg.preset = gfp.preset
    cfg.write_lame_tag = gfp.write_lame_tag
    gfc.sv_qnt.substep_shaping = gfp.substep_shaping
    cfg.noise_shaping = gfp.noise_shaping
    cfg.subblock_gain = gfp.subblock_gain
    cfg.use_best_huffman = gfp.use_best_huffman
    cfg.avg_bitrate = gfp.brate
    cfg.vbr_avg_bitrate_kbps = gfp.VBR_mean_bitrate_kbps
    cfg.compression_ratio = gfp.compression_ratio

    // initialize internal qval settings
    lame_init_qval(gfp)

    // automatic ATH adjustment on
    gfc.ATH!!.use_adjust = if (gfp.athaa_type < 0) 3 else gfp.athaa_type

    // initialize internal adaptive ATH settings -jd
    gfc.ATH!!.aa_sensitivity_p = pow(10.0, gfp.athaa_sensitivity / -10.0).toFloat()

    if (gfp.short_blocks == SHORT_BLOCK_NOT_SET) {
        gfp.short_blocks = SHORT_BLOCK_ALLOWED
    }

    // Note Jan/2003: many hardware decoders cannot handle short blocks in
    // regular stereo mode unless they are coupled
    if (gfp.short_blocks == SHORT_BLOCK_ALLOWED &&
        (cfg.mode == MPEG_MODE_JOINT_STEREO || cfg.mode == MPEG_MODE_STEREO)
    ) {
        gfp.short_blocks = SHORT_BLOCK_COUPLED
    }

    cfg.short_blocks = gfp.short_blocks

    if (lame_get_quant_comp(gfp) < 0) lame_set_quant_comp(gfp, 1)
    if (lame_get_quant_comp_short(gfp) < 0) lame_set_quant_comp_short(gfp, 0)

    if (lame_get_msfix(gfp) < 0) lame_set_msfix(gfp, 0.0)

    // select psychoacoustic model
    lame_set_exp_nspsytune(gfp, lame_get_exp_nspsytune(gfp) or 1)

    if (gfp.ATHtype < 0) gfp.ATHtype = 4
    if (gfp.ATHcurve < 0) gfp.ATHcurve = 4.0f
    if (gfp.interChRatio < 0) gfp.interChRatio = 0.0f
    if (gfp.useTemporal < 0) gfp.useTemporal = 1 // on by default

    cfg.interChRatio = gfp.interChRatio
    cfg.msfix = gfp.msfix
    cfg.ATH_offset_db = 0.0f - gfp.ATH_lower_db
    cfg.ATH_offset_factor = powf(10.0f, cfg.ATH_offset_db * 0.1f)
    cfg.ATHcurve = gfp.ATHcurve
    cfg.ATHtype = gfp.ATHtype
    cfg.ATHonly = gfp.ATHonly
    cfg.ATHshort = gfp.ATHshort
    cfg.noATH = gfp.noATH

    cfg.quant_comp = gfp.quant_comp
    cfg.quant_comp_short = gfp.quant_comp_short

    cfg.use_temporal_masking_effect = gfp.useTemporal
    if (cfg.mode == MPEG_MODE_JOINT_STEREO) {
        cfg.use_safe_joint_stereo = gfp.exp_nspsytune and 2
    } else {
        cfg.use_safe_joint_stereo = 0
    }
    run {
        cfg.adjust_bass_db = ((gfp.exp_nspsytune shr 2) and 63).toFloat()
        if (cfg.adjust_bass_db >= 32.0f) cfg.adjust_bass_db -= 64.0f
        cfg.adjust_bass_db *= 0.25f

        cfg.adjust_alto_db = ((gfp.exp_nspsytune shr 8) and 63).toFloat()
        if (cfg.adjust_alto_db >= 32.0f) cfg.adjust_alto_db -= 64.0f
        cfg.adjust_alto_db *= 0.25f

        cfg.adjust_treble_db = ((gfp.exp_nspsytune shr 14) and 63).toFloat()
        if (cfg.adjust_treble_db >= 32.0f) cfg.adjust_treble_db -= 64.0f
        cfg.adjust_treble_db *= 0.25f

        // to be compatible with Naoki's original code, the next 6 bits define
        // only the amount of changing treble for sfb21
        cfg.adjust_sfb21_db = ((gfp.exp_nspsytune shr 20) and 63).toFloat()
        if (cfg.adjust_sfb21_db >= 32.0f) cfg.adjust_sfb21_db -= 64.0f
        cfg.adjust_sfb21_db *= 0.25f
        cfg.adjust_sfb21_db += cfg.adjust_treble_db
    }

    // PCM input data transform matrix: user rescaling and/or 2-to-1 downmix
    run {
        var m00: FLOAT = 1.0f
        var m01: FLOAT = 0.0f
        var m10: FLOAT = 0.0f
        var m11: FLOAT = 1.0f

        m00 *= gfp.scale
        m01 *= gfp.scale
        m10 *= gfp.scale
        m11 *= gfp.scale
        m00 *= gfp.scale_left
        m01 *= gfp.scale_left
        m10 *= gfp.scale_right
        m11 *= gfp.scale_right

        if (cfg.channels_in == 2 && cfg.channels_out == 1) {
            m00 = 0.5f * (m00 + m10)
            m01 = 0.5f * (m01 + m11)
            m10 = 0.0f
            m11 = 0.0f
        }
        cfg.pcm_transform[0][0] = m00
        cfg.pcm_transform[0][1] = m01
        cfg.pcm_transform[1][0] = m10
        cfg.pcm_transform[1][1] = m11
    }

    // padding: note there is no padding for the very first frame
    gfc.sv_enc.slot_lag = 0
    gfc.sv_enc.frac_SpF = 0
    if (cfg.vbr == VBR_OFF) {
        gfc.sv_enc.slot_lag = ((cfg.version + 1) * 72000 * cfg.avg_bitrate) % cfg.samplerate_out
        gfc.sv_enc.frac_SpF = gfc.sv_enc.slot_lag
    }

    lame_init_bitstream(gfp)

    iteration_init(gfc)
    psymodel_init(gfp)

    cfg.buffer_constraint = get_max_frame_buffer_size_by_constraint(cfg, gfp.strict_ISO)

    cfg.findReplayGain = gfp.findReplayGain
    cfg.decode_on_the_fly = gfp.decode_on_the_fly

    if (cfg.decode_on_the_fly != 0) cfg.findPeakSample = 1

    if (cfg.findReplayGain != 0) {
        if (InitGainAnalysis(gfc.sv_rpg.rgdata!!, cfg.samplerate_out.toLong()) == INIT_GAIN_ANALYSIS_ERROR) {
            cfg.findReplayGain = 0
        }
    }

    // DECODE_ON_THE_FLY is not defined in the reference build (no mpglib)

    gfc.lame_init_params_successful = 1
    return 0
}



