package lame

/*
 * encoder.c -- one MPEG frame: ATH auto-adjust, psychoacoustics, MDCT,
 * MS/LR decision, quantisation loop dispatch, bitstream formatting.
 *
 * Ported 1:1 from LAME 4.0 libmp3lame/encoder.c.  The frame-analyzer
 * (`cfg.analysis`, `gfc.pinfo`) branches are not ported: the encoder never
 * reads them back, and `analysis` is 0 for every normal run.
 */

/**
 * encoder.c: adjust_ATH()
 *
 * Auto-adjust of ATH, useful for low volume.  Gabriel Bouvigne 3 feb 2001.
 * Modifies `gfc.ATH.adjust_factor` / `adjust_limit`.
 */
private fun adjust_ATH(gfc: LameInternalFlags) {
    val cfg = gfc.cfg
    val ATH = gfc.ATH!!
    var max_pow: FLOAT
    var gr2_max: FLOAT

    if (ATH.use_adjust == 0) {
        ATH.adjust_factor = 1.0f // no adjustment
        return
    }

    // loudness based on equal loudness curve; use granule with maximum
    // combined loudness
    max_pow = gfc.ov_psy.loudness_sq[0][0]
    gr2_max = gfc.ov_psy.loudness_sq[1][0]
    if (cfg.channels_out == 2) {
        max_pow += gfc.ov_psy.loudness_sq[0][1]
        gr2_max += gfc.ov_psy.loudness_sq[1][1]
    } else {
        max_pow += max_pow
        gr2_max += gr2_max
    }
    if (cfg.mode_gr == 2) {
        max_pow = Max(max_pow, gr2_max)
    }
    max_pow *= 0.5f // max_pow approaches 1.0 for full band noise

    // user tuning of ATH adjustment region
    max_pow *= ATH.aa_sensitivity_p

    if (max_pow > 0.03125f) { // ((1 - 0.000625)/ 31.98) from curve below
        if (ATH.adjust_factor >= 1.0f) {
            ATH.adjust_factor = 1.0f
        } else {
            // preceding frame has lower ATH adjust; ascend only to the
            // preceding adjust_limit in case there is leading low volume
            if (ATH.adjust_factor < ATH.adjust_limit) {
                ATH.adjust_factor = ATH.adjust_limit
            }
        }
        ATH.adjust_limit = 1.0f
    } else { // adjustment curve; about 32 dB maximum adjust (0.000625)
        val adj_lim_new: FLOAT = (31.98 * max_pow.toDouble() + 0.000625).toFloat()
        if (ATH.adjust_factor >= adj_lim_new) { // descend gradually
            ATH.adjust_factor = (ATH.adjust_factor.toDouble() * (adj_lim_new.toDouble() * 0.075 + 0.925)).toFloat()
            if (ATH.adjust_factor < adj_lim_new) { // stop descent
                ATH.adjust_factor = adj_lim_new
            }
        } else { // ascend
            if (ATH.adjust_limit >= adj_lim_new) {
                ATH.adjust_factor = adj_lim_new
            } else {
                // preceding frame has lower ATH adjust; ascend only to the
                // preceding adjust_limit
                if (ATH.adjust_factor < ATH.adjust_limit) {
                    ATH.adjust_factor = ATH.adjust_limit
                }
            }
        }
        ATH.adjust_limit = adj_lim_new
    }
}

/** encoder.c: updateStats() -- bitrate/mode/block-type histograms. */
private fun updateStats(gfc: LameInternalFlags) {
    val cfg = gfc.cfg
    val eov = gfc.ov_enc

    // count bitrate indices
    eov.bitrate_channelmode_hist[eov.bitrate_index][4]++
    eov.bitrate_channelmode_hist[15][4]++

    // count 'em for every mode extension in case of 2 channel encoding
    if (cfg.channels_out == 2) {
        eov.bitrate_channelmode_hist[eov.bitrate_index][eov.mode_ext]++
        eov.bitrate_channelmode_hist[15][eov.mode_ext]++
    }
    for (gr in 0 until cfg.mode_gr) {
        for (ch in 0 until cfg.channels_out) {
            var bt = gfc.l3_side.tt[gr][ch].block_type
            if (gfc.l3_side.tt[gr][ch].mixed_block_flag != 0) bt = 4
            eov.bitrate_blocktype_hist[eov.bitrate_index][bt]++
            eov.bitrate_blocktype_hist[eov.bitrate_index][5]++
            eov.bitrate_blocktype_hist[15][bt]++
            eov.bitrate_blocktype_hist[15][5]++
        }
    }
}

/** encoder.c: lame_encode_frame_init() -- prime the filterbank. */
private fun lame_encode_frame_init(gfc: LameInternalFlags, inbuf: Array<FloatArray>, inbufOff: IntArray) {
    val cfg = gfc.cfg
    val framesize = 576 * cfg.mode_gr

    if (gfc.lame_encode_frame_init == 0) {
        val primebuff0 = FloatArray(286 + 1152 + 576)
        val primebuff1 = FloatArray(286 + 1152 + 576)

        gfc.lame_encode_frame_init = 1
        primebuff0.fill(0.0f)
        primebuff1.fill(0.0f)

        val lOff = inbufOff[0]
        val rOff = inbufOff[1]
        var i = 0
        var j = 0
        while (i < 286 + 576 * (1 + cfg.mode_gr)) {
            if (i < framesize) {
                primebuff0[i] = 0.0f
                if (cfg.channels_out == 2) primebuff1[i] = 0.0f
            } else {
                primebuff0[i] = inbuf[0][lOff + j]
                if (cfg.channels_out == 2) primebuff1[i] = inbuf[1][rOff + j]
                ++j
            }
            i++
        }
        // polyphase filtering / mdct
        for (gr in 0 until cfg.mode_gr) {
            for (ch in 0 until cfg.channels_out) {
                gfc.l3_side.tt[gr][ch].block_type = SHORT_TYPE
            }
        }
        mdct_sub48(gfc, primebuff0, 0, primebuff1, 0)
    }
}

private val PE_FIR_COEF = floatArrayOf(
    (-0.0207887 * 5).toFloat(), (-0.0378413 * 5).toFloat(),
    (-0.0432472 * 5).toFloat(), (-0.031183 * 5).toFloat(),
    (7.79609e-18 * 5).toFloat(), (0.0467745 * 5).toFloat(),
    (0.10091 * 5).toFloat(), (0.151365 * 5).toFloat(),
    (0.187098 * 5).toFloat(),
)

/**
 * encoder.c: lame_encode_mp3_frame()
 *
 * Encodes one frame; returns the number of bytes written to `mp3buf`, or a
 * negative error code.
 */
fun lame_encode_mp3_frame(
    gfc: LameInternalFlags,
    inbufL: FloatArray,
    inbufLPos: Int,
    inbufR: FloatArray,
    inbufRPos: Int,
    mp3buf: ByteArray,
    mp3bufOff: Int,
    mp3buf_size: Int,
): Int {
    val cfg = gfc.cfg
    val sc = gfc.scratch
    var mp3count: Int

    val masking_LR = sc.maskingLR
    val masking_MS = sc.maskingMS
    var masking: Array<Array<III_psy_ratio>>

    // C passes pointers into the caller's PCM buffers; the port passes the
    // buffer plus an offset, so inbuf holds [array, offset] pairs.
    val inbuf = sc.encInbuf
    inbuf[0] = inbufL
    inbuf[1] = inbufR
    val inbufOff = sc.encInbufOff
    inbufOff[0] = inbufLPos
    inbufOff[1] = inbufRPos

    val tot_ener = sc.totEner
    val ms_ener_ratio = sc.msEnerRatio
    ms_ener_ratio[0] = 0.5f
    ms_ener_ratio[1] = 0.5f
    val pe = sc.pe
    pe[0][0] = 0.0f; pe[0][1] = 0.0f; pe[1][0] = 0.0f; pe[1][1] = 0.0f
    val pe_MS = sc.peMS
    pe_MS[0][0] = 0.0f; pe_MS[0][1] = 0.0f; pe_MS[1][0] = 0.0f; pe_MS[1][1] = 0.0f
    var pe_use: Array<FloatArray>
    val dumpOn = DumpHook.enabled

    if (dumpOn) DumpHook.onPcm?.invoke(inbuf[0], inbuf[1], 2048)

    if (gfc.lame_encode_frame_init == 0) {
        // first run?
        lame_encode_frame_init(gfc, inbuf, inbufOff)
    }

    // padding (no padding for the very first frame)
    gfc.ov_enc.padding = 0
    gfc.sv_enc.slot_lag -= gfc.sv_enc.frac_SpF
    if (gfc.sv_enc.slot_lag < 0) {
        gfc.sv_enc.slot_lag += cfg.samplerate_out
        gfc.ov_enc.padding = 1
    }

    // ------------------------------------------------------------------
    // Stage 1: psychoacoustic model
    // ------------------------------------------------------------------
    run {
        val bufp = sc.psyBufp
        val blocktype = sc.blocktype

        for (gr in 0 until cfg.mode_gr) {
            for (ch in 0 until cfg.channels_out) {
                val base = inbufOff[ch] + 576 + gr * 576 - FFTOFFSET
                inbuf[ch].copyInto(bufp[ch], 0, base, base + 1024)
            }
            val ret = L3psycho_anal_vbr(
                gfc, bufp, gr,
                masking_LR, masking_MS,
                pe[gr], pe_MS[gr], tot_ener[gr], blocktype,
            )
            if (ret != 0) return -4
            if (dumpOn) {
                DumpHook.onPe2?.invoke(
                    gfc.ov_enc.frame_number, gr, pe[gr][0], pe[gr][1], pe_MS[gr][0], pe_MS[gr][1],
                    masking_LR[gr][0].thm.l[0], masking_LR[gr][0].en.l[0]
                )
            }

            if (cfg.mode == MPEG_MODE_JOINT_STEREO) {
                ms_ener_ratio[gr] = tot_ener[gr][2] + tot_ener[gr][3]
                if (ms_ener_ratio[gr] > 0)
                    ms_ener_ratio[gr] = tot_ener[gr][3] / ms_ener_ratio[gr]
            }

            // block type flags
            for (ch in 0 until cfg.channels_out) {
                val cod_info = gfc.l3_side.tt[gr][ch]
                cod_info.block_type = blocktype[ch]
                cod_info.mixed_block_flag = 0
            }
        }
    }

    // auto-adjust of ATH, useful for low volume
    adjust_ATH(gfc)

    // ------------------------------------------------------------------
    // Stage 2: MDCT
    // ------------------------------------------------------------------
    mdct_sub48(gfc, inbuf[0], inbufOff[0], inbuf[1], inbufOff[1])

    // ------------------------------------------------------------------
    // Stage 3: MS/LR decision
    // ------------------------------------------------------------------
    gfc.ov_enc.mode_ext = MPG_MD_LR_LR

    if (cfg.force_ms != 0) {
        gfc.ov_enc.mode_ext = MPG_MD_MS_LR
    } else if (cfg.mode == MPEG_MODE_JOINT_STEREO) {
        // ms_ratio is scaled, for historical reasons, to look like a ratio of
        // side_channel / total: 0 = 100% mono, .5 = L & R uncorrelated
        var sum_pe_MS: FLOAT = 0.0f
        var sum_pe_LR: FLOAT = 0.0f
        for (gr in 0 until cfg.mode_gr) {
            for (ch in 0 until cfg.channels_out) {
                sum_pe_MS += pe_MS[gr][ch]
                sum_pe_LR += pe[gr][ch]
            }
        }

        // based on PE: M/S coding would not use much more bits than L/R
        if (sum_pe_MS <= 1.00f * sum_pe_LR) {
            val gi0 = gfc.l3_side.tt[0][0]
            val gi1 = gfc.l3_side.tt[cfg.mode_gr - 1][0]

            if (gi0.block_type == gfc.l3_side.tt[0][1].block_type &&
                gi1.block_type == gfc.l3_side.tt[cfg.mode_gr - 1][1].block_type
            ) {
                gfc.ov_enc.mode_ext = MPG_MD_MS_LR
            }
        }
    }

    // bit and noise allocation
    if (gfc.ov_enc.mode_ext == MPG_MD_MS_LR) {
        masking = masking_MS // use MS masking
        pe_use = pe_MS
    } else {
        masking = masking_LR // use LR masking
        pe_use = pe
    }

    // ------------------------------------------------------------------
    // Stage 4: quantization loop
    // ------------------------------------------------------------------
    if (cfg.vbr == VBR_OFF || cfg.vbr == VBR_ABR) {
        val fircoef = PE_FIR_COEF
        val pefirbuf = gfc.sv_enc.pefirbuf

        var f: FLOAT

        for (i in 0 until 18) pefirbuf[i] = pefirbuf[i + 1]

        f = 0.0f
        for (gr in 0 until cfg.mode_gr) {
            for (ch in 0 until cfg.channels_out) f += pe_use[gr][ch]
        }
        pefirbuf[18] = f

        f = pefirbuf[9]
        for (i in 0 until 9) {
            f += (pefirbuf[i] + pefirbuf[18 - i]) * fircoef[i]
        }

        f = (670 * 5 * cfg.mode_gr * cfg.channels_out).toFloat() / f
        for (gr in 0 until cfg.mode_gr) {
            for (ch in 0 until cfg.channels_out) {
                pe_use[gr][ch] *= f
            }
        }
    }
    when (cfg.vbr) {
        VBR_OFF -> CBR_iteration_loop(gfc, pe_use, ms_ener_ratio, masking)
        VBR_ABR -> ABR_iteration_loop(gfc, pe_use, ms_ener_ratio, masking)
        VBR_RH -> VBR_old_iteration_loop(gfc, pe_use, ms_ener_ratio, masking)
        VBR_MT, VBR_MTRH -> VBR_new_iteration_loop(gfc, pe_use, ms_ener_ratio, masking)
        else -> CBR_iteration_loop(gfc, pe_use, ms_ener_ratio, masking)
    }

    // verification hook: the JVM dump writer installs itself here so the
    // common code stays free of file I/O
    if (dumpOn) DumpHook.onFrame?.invoke(gfc)

    // ------------------------------------------------------------------
    // Stage 5: bitstream formatting
    // ------------------------------------------------------------------
    format_bitstream(gfc)

    // copy mp3 bit buffer into array
    mp3count = copy_buffer(gfc, mp3buf, mp3buf_size, 1, mp3bufOff)

    if (cfg.write_lame_tag != 0) {
        AddVbrFrame(gfc)
    }

    if (dumpOn) DumpHook.onMp3?.invoke(mp3buf, mp3bufOff, mp3count)

    ++gfc.ov_enc.frame_number

    updateStats(gfc)

    return mp3count
}







