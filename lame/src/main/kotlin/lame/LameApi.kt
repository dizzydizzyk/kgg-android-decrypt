package lame

/*
 * lame.c (part 2) -- the public encode API: PCM ingest, buffering, flushing.
 *
 * Ported 1:1 from LAME 4.0 libmp3lame/lame.c: save_gain_values(),
 * update_inbuffer_size(), calcNeeded(), lame_encode_buffer_sample_t(),
 * lame_copy_inbuffer(), lame_encode_buffer_template() and the public
 * lame_encode_buffer* wrappers, lame_encode_flush_nogap(),
 * lame_init_bitstream(), calc_mp3buffer_size_remaining(), lame_encode_flush(),
 * lame_close(), lame_encode_finish(), lame_init_internal_flags(),
 * lame_init_old() and lame_init().
 *
 * C pointer walks over the output buffer become an explicit offset because
 * Kotlin arrays have no views.
 */

const val INT_MAX = Int.MAX_VALUE

/** lame.c: save_gain_values() */
fun save_gain_values(gfc: LameInternalFlags) {
    val cfg = gfc.cfg
    val rsv = gfc.sv_rpg
    val rov = gfc.ov_rpg

    // save the ReplayGain value
    if (cfg.findReplayGain != 0) {
        val RadioGain: FLOAT = GetTitleGain(rsv.rgdata!!)
        if (NEQ(RadioGain, GAIN_NOT_ENOUGH_SAMPLES.toFloat())) {
            rov.RadioGain = floor(RadioGain.toDouble() * 10.0 + 0.5).toInt() // round to nearest
        } else {
            rov.RadioGain = 0
        }
    }

    // find the gain and scale change required for no clipping
    if (cfg.findPeakSample != 0) {
        rov.noclipGainChange =
            ceil(log10(rov.PeakSample.toDouble() / 32767.0) * 20.0 * 10.0).toInt() // round up

        if (rov.noclipGainChange > 0) { // clipping occurs
            rov.noclipScale =
                (floor(((32767.0f / rov.PeakSample) * 100.0f).toDouble()) / 100.0f).toFloat() // round down
        } else {
            rov.noclipScale = -1.0f
        }
    }
}

/** lame.c: update_inbuffer_size() */
private fun update_inbuffer_size(gfc: LameInternalFlags, nsamples: Int): Int {
    if (nsamples < 0) return -2
    val esv = gfc.sv_enc
    if (esv.in_buffer_0.isEmpty() || esv.in_buffer_nsamples < nsamples) {
        esv.in_buffer_0 = FloatArray(nsamples)
        esv.in_buffer_1 = FloatArray(nsamples)
        esv.in_buffer_nsamples = nsamples
    }
    return 0
}

/** lame.c: calcNeeded() */
internal fun calcNeeded(cfg: SessionConfig): Int {
    val pcm_samples_per_frame = 576 * cfg.mode_gr

    // mf_needed = BLKSIZE + pcm_samples_per_frame - FFTOFFSET
    var mf_needed = BLKSIZE + pcm_samples_per_frame - FFTOFFSET
    mf_needed = Max(mf_needed, 512 + pcm_samples_per_frame - 32)

    return mf_needed
}

/** lame.c: lame_encode_buffer_sample_t() */
private fun lame_encode_buffer_sample_t(
    gfc: LameInternalFlags,
    nsamplesIn: Int,
    mp3buf: ByteArray,
    mp3bufOff: Int,
    mp3buf_size: Int,
): Int {
    val cfg = gfc.cfg
    val esv = gfc.sv_enc
    val pcm_samples_per_frame = 576 * cfg.mode_gr
    var mp3size = 0
    var mp3pos = mp3bufOff
    var nsamples = nsamplesIn
    var mp3out: Int

    if (gfc.class_id != LAME_ID.toULong()) return -3
    if (nsamples == 0) return 0

    // copy out any tags that may have been written into bitstream
    run {
        val buf_size = if (mp3buf_size == 0) INT_MAX else mp3buf_size
        mp3out = copy_buffer(gfc, mp3buf, buf_size, 0, mp3pos)
    }
    if (mp3out < 0) return mp3out // not enough buffer space
    mp3pos += mp3out
    mp3size += mp3out

    val mf_needed = calcNeeded(cfg)
    val sc = gfc.scratch
    val inOffset = sc.inOffset
    inOffset[0] = 0
    inOffset[1] = 0
    val n_in = sc.nIn
    val n_out = sc.nOut
    val inBuffers = sc.inBuffers
    inBuffers[0] = esv.in_buffer_0
    inBuffers[1] = esv.in_buffer_1

    while (nsamples > 0) {
        // copy in new samples into mfbuf, with resampling
        fill_buffer(gfc, esv.mfbuf, inBuffers, inOffset, nsamples, n_in, n_out)

        // compute ReplayGain of resampled input if requested (zero-copy via offsets)
        if (cfg.findReplayGain != 0 && cfg.decode_on_the_fly == 0) {
            if (AnalyzeSamples(
                    gfc.sv_rpg.rgdata!!,
                    esv.mfbuf[0],
                    esv.mfbuf[1],
                    n_out[0],
                    cfg.channels_out,
                    esv.mf_size,
                    esv.mf_size,
                ) == GAIN_ANALYSIS_ERROR
            ) return -6
        }

        // update in_buffer counters
        nsamples -= n_in[0]
        inOffset[0] += n_in[0]
        if (cfg.channels_out == 2) inOffset[1] += n_in[0]

        // update mfbuf[] counters
        esv.mf_size += n_out[0]

        // lame_encode_flush may have set mf_samples_to_encode to 0, so
        // reinitialise it here when that happened
        if (esv.mf_samples_to_encode < 1) {
            esv.mf_samples_to_encode = ENCDELAY + POSTDELAY
        }
        esv.mf_samples_to_encode += n_out[0]

        if (esv.mf_size >= mf_needed) {
            var buf_size = mp3buf_size - mp3size
            if (mp3buf_size == 0) buf_size = INT_MAX

            val ret = lame_encode_mp3_frame(
                gfc, esv.mfbuf[0], 0, esv.mfbuf[1], 0, mp3buf, mp3pos, buf_size
            )
            if (ret < 0) return ret
            mp3pos += ret
            mp3size += ret

            // shift out old samples
            esv.mf_size -= pcm_samples_per_frame
            esv.mf_samples_to_encode -= pcm_samples_per_frame
            val mfSize = esv.mf_size
            for (ch in 0 until cfg.channels_out) {
                val mb = esv.mfbuf[ch]
                mb.copyInto(mb, 0, pcm_samples_per_frame, pcm_samples_per_frame + mfSize)
            }
        }
    }

    return mp3size
}

/** lame.c: enum PCMSampleType */
enum class PCMSampleType { pcm_short_type, pcm_int_type, pcm_long_type, pcm_float_type, pcm_double_type }

/** lame.c: lame_copy_inbuffer() -- specialized per sample type to avoid per-sample dispatch/casts. */
private fun lame_copy_inbuffer(
    gfc: LameInternalFlags,
    l: Any,
    r: Any,
    lStart: Int,
    rStart: Int,
    nsamples: Int,
    pcmType: PCMSampleType,
    jump: Int,
    s: FLOAT,
) {
    val cfg = gfc.cfg
    val esv = gfc.sv_enc
    val ib0 = esv.in_buffer_0
    val ib1 = esv.in_buffer_1

    // Apply user defined re-scaling
    val m00 = s * cfg.pcm_transform[0][0]
    val m01 = s * cfg.pcm_transform[0][1]
    val m10 = s * cfg.pcm_transform[1][0]
    val m11 = s * cfg.pcm_transform[1][1]

    var il = lStart
    var ir = rStart
    when (pcmType) {
        PCMSampleType.pcm_short_type -> {
            val la = l as ShortArray
            val ra = r as ShortArray
            for (i in 0 until nsamples) {
                val xl = la[il].toFloat()
                val xr = ra[ir].toFloat()
                ib0[i] = xl * m00 + xr * m01
                ib1[i] = xl * m10 + xr * m11
                il += jump
                ir += jump
            }
        }
        PCMSampleType.pcm_int_type, PCMSampleType.pcm_long_type -> {
            val la = l as IntArray
            val ra = r as IntArray
            for (i in 0 until nsamples) {
                val xl = la[il].toFloat()
                val xr = ra[ir].toFloat()
                ib0[i] = xl * m00 + xr * m01
                ib1[i] = xl * m10 + xr * m11
                il += jump
                ir += jump
            }
        }
        PCMSampleType.pcm_float_type -> {
            val la = l as FloatArray
            val ra = r as FloatArray
            for (i in 0 until nsamples) {
                val xl = la[il]
                val xr = ra[ir]
                ib0[i] = xl * m00 + xr * m01
                ib1[i] = xl * m10 + xr * m11
                il += jump
                ir += jump
            }
        }
        PCMSampleType.pcm_double_type -> {
            val la = l as DoubleArray
            val ra = r as DoubleArray
            for (i in 0 until nsamples) {
                val xl = la[il].toFloat()
                val xr = ra[ir].toFloat()
                ib0[i] = xl * m00 + xr * m01
                ib1[i] = xl * m10 + xr * m11
                il += jump
                ir += jump
            }
        }
    }
}

/** lame.c: lame_encode_buffer_template() */
private fun lame_encode_buffer_template(
    gfp: LameGlobalFlags,
    l: Any?,
    r: Any?,
    lStart: Int,
    rStart: Int,
    nsamples: Int,
    mp3buf: ByteArray,
    mp3bufOff: Int,
    mp3buf_size: Int,
    pcmType: PCMSampleType,
    aa: Int,
    norm: FLOAT,
): Int {
    if (is_lame_global_flags_valid(gfp)) {
        val gfc = gfp.internal_flags!!
        if (is_lame_internal_flags_valid(gfc)) {
            val cfg = gfc.cfg

            if (nsamples == 0) return 0
            if (nsamples < 0) return -2
            if (update_inbuffer_size(gfc, nsamples) != 0) return -2

            // make a copy of input buffer, changing type to sample_t
            if (cfg.channels_in > 1) {
                if (l == null || r == null) return 0
                lame_copy_inbuffer(gfc, l, r, lStart, rStart, nsamples, pcmType, aa, norm)
            } else {
                if (l == null) return 0
                lame_copy_inbuffer(gfc, l, l, lStart, lStart, nsamples, pcmType, aa, norm)
            }

            return lame_encode_buffer_sample_t(gfc, nsamples, mp3buf, mp3bufOff, mp3buf_size)
        }
    }
    return -3
}

private const val INT_PCM_NORM: FLOAT = 1.0f / 65536.0f

/** lame.c: lame_encode_buffer_interleaved() -- 16 bit PCM, the CLI's input path. */
fun lame_encode_buffer_interleaved(
    gfp: LameGlobalFlags,
    pcm: ShortArray,
    nsamples: Int,
    mp3buf: ByteArray,
    mp3buf_size: Int,
): Int = lame_encode_buffer_template(
    gfp, pcm, pcm, 0, 1, nsamples, mp3buf, 0, mp3buf_size, PCMSampleType.pcm_short_type, 2, 1.0f
)

/** lame.c: lame_encode_buffer() -- 16 bit PCM, separate channels (pcm_r may be null for mono). */
fun lame_encode_buffer(
    gfp: LameGlobalFlags,
    pcm_l: ShortArray,
    pcm_r: ShortArray?,
    nsamples: Int,
    mp3buf: ByteArray,
    mp3buf_size: Int,
): Int = lame_encode_buffer_template(
    gfp, pcm_l, pcm_r, 0, 0, nsamples, mp3buf, 0, mp3buf_size, PCMSampleType.pcm_short_type, 1, 1.0f
)

/** lame.c: lame_encode_buffer_float() -- +/- 32768 full scale, separate channels. */
fun lame_encode_buffer_float(
    gfp: LameGlobalFlags,
    pcm_l: FloatArray,
    pcm_r: FloatArray?,
    nsamples: Int,
    mp3buf: ByteArray,
    mp3buf_size: Int,
): Int = lame_encode_buffer_template(
    gfp, pcm_l, pcm_r, 0, 0, nsamples, mp3buf, 0, mp3buf_size, PCMSampleType.pcm_float_type, 1, 1.0f
)

/** lame.c: lame_encode_buffer_ieee_float() -- normalized to +/-1.0, separate channels. */
fun lame_encode_buffer_ieee_float(
    gfp: LameGlobalFlags,
    pcm_l: FloatArray,
    pcm_r: FloatArray?,
    nsamples: Int,
    mp3buf: ByteArray,
    mp3buf_size: Int,
): Int = lame_encode_buffer_template(
    gfp, pcm_l, pcm_r, 0, 0, nsamples, mp3buf, 0, mp3buf_size, PCMSampleType.pcm_float_type, 1, 32767.0f
)

/** lame.c: lame_encode_buffer_interleaved_ieee_float() */
fun lame_encode_buffer_interleaved_ieee_float(
    gfp: LameGlobalFlags,
    pcm: FloatArray,
    nsamples: Int,
    mp3buf: ByteArray,
    mp3buf_size: Int,
): Int = lame_encode_buffer_template(
    gfp, pcm, pcm, 0, 1, nsamples, mp3buf, 0, mp3buf_size, PCMSampleType.pcm_float_type, 2, 32767.0f
)

/** lame.c: lame_encode_buffer_ieee_double() -- normalized to +/-1.0, separate channels. */
fun lame_encode_buffer_ieee_double(
    gfp: LameGlobalFlags,
    pcm_l: DoubleArray,
    pcm_r: DoubleArray?,
    nsamples: Int,
    mp3buf: ByteArray,
    mp3buf_size: Int,
): Int = lame_encode_buffer_template(
    gfp, pcm_l, pcm_r, 0, 0, nsamples, mp3buf, 0, mp3buf_size, PCMSampleType.pcm_double_type, 1, 32767.0f
)

/** lame.c: lame_encode_buffer_interleaved_ieee_double() */
fun lame_encode_buffer_interleaved_ieee_double(
    gfp: LameGlobalFlags,
    pcm: DoubleArray,
    nsamples: Int,
    mp3buf: ByteArray,
    mp3buf_size: Int,
): Int = lame_encode_buffer_template(
    gfp, pcm, pcm, 0, 1, nsamples, mp3buf, 0, mp3buf_size, PCMSampleType.pcm_double_type, 2, 32767.0f
)

/** lame.c: lame_encode_buffer_int() -- +/- MAX_INT full scale, separate channels. */
fun lame_encode_buffer_int(
    gfp: LameGlobalFlags,
    pcm_l: IntArray,
    pcm_r: IntArray?,
    nsamples: Int,
    mp3buf: ByteArray,
    mp3buf_size: Int,
): Int = lame_encode_buffer_template(
    gfp, pcm_l, pcm_r, 0, 0, nsamples, mp3buf, 0, mp3buf_size, PCMSampleType.pcm_int_type, 1, INT_PCM_NORM
)

/** lame.c: lame_encode_buffer_interleaved_int() -- +/- MAX_INT full scale, interleaved. */
fun lame_encode_buffer_interleaved_int(
    gfp: LameGlobalFlags,
    pcm: IntArray,
    nsamples: Int,
    mp3buf: ByteArray,
    mp3buf_size: Int,
): Int = lame_encode_buffer_template(
    gfp, pcm, pcm, 0, 1, nsamples, mp3buf, 0, mp3buf_size, PCMSampleType.pcm_int_type, 2, INT_PCM_NORM
)

/** lame.c: lame_encode_buffer_long() -- +/- 32768 full scale (MSVC 32-bit long). */
fun lame_encode_buffer_long(
    gfp: LameGlobalFlags,
    pcm_l: IntArray,
    pcm_r: IntArray?,
    nsamples: Int,
    mp3buf: ByteArray,
    mp3buf_size: Int,
): Int = lame_encode_buffer_template(
    gfp, pcm_l, pcm_r, 0, 0, nsamples, mp3buf, 0, mp3buf_size, PCMSampleType.pcm_long_type, 1, 1.0f
)

/** lame.c: lame_encode_buffer_long2() -- +/- MAX_LONG full scale (MSVC 32-bit long). */
fun lame_encode_buffer_long2(
    gfp: LameGlobalFlags,
    pcm_l: IntArray,
    pcm_r: IntArray?,
    nsamples: Int,
    mp3buf: ByteArray,
    mp3buf_size: Int,
): Int = lame_encode_buffer_template(
    gfp, pcm_l, pcm_r, 0, 0, nsamples, mp3buf, 0, mp3buf_size, PCMSampleType.pcm_long_type, 1, INT_PCM_NORM
)

/** lame.c: lame_encode_flush_nogap() */
fun lame_encode_flush_nogap(gfp: LameGlobalFlags, mp3buffer: ByteArray, mp3buffer_size_in: Int): Int {
    var rc = -3
    if (is_lame_global_flags_valid(gfp)) {
        val gfc = gfp.internal_flags!!
        if (is_lame_internal_flags_valid(gfc)) {
            flush_bitstream(gfc)
            // if user specifed buffer size = 0, dont check size
            val mp3buffer_size = if (mp3buffer_size_in == 0) INT_MAX else mp3buffer_size_in
            rc = copy_buffer(gfc, mp3buffer, mp3buffer_size, 1)
            save_gain_values(gfc)
        }
    }
    return rc
}

/** lame.c: lame_init_bitstream() */
fun lame_init_bitstream(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        val gfc = gfp.internal_flags ?: return -3
        gfc.ov_enc.frame_number = 0

        if (gfp.write_id3tag_automatic != 0) {
            id3tag_write_v2(gfp)
        }
        // initialize histogram data optionally used by frontend
        for (h in gfc.ov_enc.bitrate_channelmode_hist) h.fill(0)
        for (h in gfc.ov_enc.bitrate_blocktype_hist) h.fill(0)

        gfc.ov_rpg.PeakSample = 0.0f

        // Write initial VBR Header to bitstream and init VBR data
        if (gfc.cfg.write_lame_tag != 0) {
            InitVbrTag(gfp)
        }
        return 0
    }
    return -3
}

/** lame.c: calc_mp3buffer_size_remaining() */
private fun calc_mp3buffer_size_remaining(mp3buffer_size: Int, mp3count: Int): Int {
    if (mp3buffer_size == 0) return INT_MAX
    else if (mp3buffer_size > 0 && mp3count >= 0) {
        val remaining = mp3buffer_size - mp3count
        if (remaining > 0) return remaining
        return -1
    } else {
        return -1
    }
}

/**
 * lame.c: lame_encode_flush()
 *
 * Flush internal PCM sample buffers, then mp3 buffers, then write the ID3v1
 * tag into the bitstream.
 */
fun lame_encode_flush(gfp: LameGlobalFlags, mp3buffer: ByteArray, mp3buffer_size: Int): Int {
    var imp3 = 0
    var mp3count: Int
    var mp3pos = 0
    var mp3buffer_size_remaining: Int
    var resample_ratio = 1.0

    if (!is_lame_global_flags_valid(gfp)) return -3
    val gfc = gfp.internal_flags!!
    if (!is_lame_internal_flags_valid(gfc)) return -3

    val cfg = gfc.cfg
    val esv = gfc.sv_enc

    // Was flush already called?
    if (esv.mf_samples_to_encode < 1) return 0

    val pcm_samples_per_frame = 576 * cfg.mode_gr
    val mf_needed = calcNeeded(cfg)

    var samples_to_encode = esv.mf_samples_to_encode - POSTDELAY

    val buffer0 = ShortArray(1152)
    val buffer1 = ShortArray(1152)
    mp3count = 0

    val is_resampling_necessary = isResamplingNecessary(cfg)
    if (is_resampling_necessary != 0) {
        resample_ratio = cfg.samplerate_in.toDouble() / cfg.samplerate_out.toDouble()
        // delay due to resampling; needs to be fixed, if resampling code gets changed
        samples_to_encode += (16.0 / resample_ratio).toInt()
    }
    var end_padding = pcm_samples_per_frame - (samples_to_encode % pcm_samples_per_frame)
    if (end_padding < 576) end_padding += pcm_samples_per_frame
    gfc.ov_enc.encoder_padding = end_padding

    var frames_left = (samples_to_encode + end_padding) / pcm_samples_per_frame
    while (frames_left > 0 && imp3 >= 0) {
        val frame_num = gfc.ov_enc.frame_number
        var bunch = mf_needed - esv.mf_size

        bunch = (bunch * resample_ratio).toInt()
        if (bunch > 1152) bunch = 1152
        if (bunch < 1) bunch = 1

        mp3buffer_size_remaining = calc_mp3buffer_size_remaining(mp3buffer_size, mp3count)

        // send in a frame of 0 padding until all internal sample buffers are flushed
        imp3 = lame_encode_buffer_template(
            gfp, buffer0, buffer1, 0, 0, bunch, mp3buffer, mp3pos, mp3buffer_size_remaining,
            PCMSampleType.pcm_short_type, 1, 1.0f
        )
        if (imp3 > 0) {
            // NOTE: the C code advances the buffer pointer; the Kotlin API
            // writes into the array start instead, so `mp3buffer` here is a
            // fresh slice per call.  Callers pass one buffer and the offsets
            // are therefore expressed by copying below.
            mp3pos += imp3
            mp3count += imp3
        }
        run {
            // even a single pcm sample can produce several frames
            val new_frames = gfc.ov_enc.frame_number - frame_num
            if (new_frames > 0) frames_left -= new_frames
        }
    }
    // Set mf_samples_to_encode to 0, so we may detect and break loops calling
    // it more than once in a row.
    esv.mf_samples_to_encode = 0

    if (imp3 < 0) return imp3

    mp3buffer_size_remaining = calc_mp3buffer_size_remaining(mp3buffer_size, mp3count)

    // mp3 related stuff.  bit buffer might still contain some mp3 data
    flush_bitstream(gfc)
    imp3 = copy_buffer(gfc, mp3buffer, mp3buffer_size_remaining, 1, mp3pos)
    save_gain_values(gfc)
    if (imp3 < 0) return imp3
    mp3pos += imp3
    mp3count += imp3
    mp3buffer_size_remaining = mp3buffer_size - mp3count
    if (mp3buffer_size == 0) mp3buffer_size_remaining = INT_MAX

    if (gfp.write_id3tag_automatic != 0) {
        // write an id3 tag to the bitstream
        id3tag_write_v1(gfp)

        imp3 = copy_buffer(gfc, mp3buffer, mp3buffer_size_remaining, 0, mp3pos)
        if (imp3 < 0) return imp3
        mp3count += imp3
    }

    return mp3count
}

/** lame.c: lame_close() */
fun lame_close(gfp: LameGlobalFlags?): Int {
    var ret = 0
    if (gfp != null && gfp.class_id == LAME_ID) {
        val gfc = gfp.internal_flags
        gfp.class_id = 0u
        if (gfc == null || gfc.class_id != LAME_ID.toULong()) {
            ret = -3
        }
        if (gfc != null) {
            gfc.lame_init_params_successful = 0
            gfc.class_id = 0uL
            gfp.internal_flags = null
        }
        if (gfp.lame_allocated_gfp != 0) {
            gfp.lame_allocated_gfp = 0
        }
    }
    return ret
}

/** lame.c: lame_encode_finish() */
fun lame_encode_finish(gfp: LameGlobalFlags, mp3buffer: ByteArray, mp3buffer_size: Int): Int {
    val ret = lame_encode_flush(gfp, mp3buffer, mp3buffer_size)
    lame_close(gfp)
    return ret
}

/** lame.c: lame_init_internal_flags() */
fun lame_init_internal_flags(gfc: LameInternalFlags): Int {
    gfc.cfg.vbr_min_bitrate_index = 1 // not 0 ?????
    gfc.cfg.vbr_max_bitrate_index = 13 // not 14 ?????
    gfc.cfg.decode_on_the_fly = 0
    gfc.cfg.findReplayGain = 0
    gfc.cfg.findPeakSample = 0

    gfc.sv_qnt.OldValue[0] = 180
    gfc.sv_qnt.OldValue[1] = 180
    gfc.sv_qnt.CurrentStep[0] = 4
    gfc.sv_qnt.CurrentStep[1] = 4
    gfc.sv_qnt.masking_lower = 1.0f

    gfc.sv_enc.mf_samples_to_encode = ENCDELAY + POSTDELAY
    gfc.sv_enc.mf_size = ENCDELAY - MDCTDELAY // we pad input with this many 0's
    gfc.ov_enc.encoder_padding = 0
    gfc.ov_enc.encoder_delay = ENCDELAY

    gfc.ov_rpg.RadioGain = 0
    gfc.ov_rpg.noclipGainChange = 0
    gfc.ov_rpg.noclipScale = -1.0f

    gfc.ATH = ATH_t()
    gfc.sv_rpg.rgdata = ReplayGainData()
    return 0
}

/** lame.c: lame_init_old() */
fun lame_init_old(gfp: LameGlobalFlags): Int {
    // Mirror C's `memset(gfp, 0, sizeof(lame_global_flags))` so reusing a gfp never leaks stale state.
    gfp.samplerate_out = 0
    gfp.analysis = 0
    gfp.decode_only = 0
    gfp.force_ms = 0
    gfp.free_format = 0
    gfp.nogap_total = 0
    gfp.nogap_current = 0
    gfp.substep_shaping = 0
    gfp.noise_shaping = 0
    gfp.use_best_huffman = 0
    gfp.brate = 0
    gfp.compression_ratio = 0.0f
    gfp.copyright = 0
    gfp.extension = 0
    gfp.emphasis = 0
    gfp.error_protection = 0
    gfp.disable_reservoir = 0
    gfp.experimentalY = 0
    gfp.experimentalZ = 0
    gfp.exp_nspsytune = 0
    gfp.VBR_q_frac = 0.0f
    gfp.maskingadjust = 0.0f
    gfp.maskingadjust_short = 0.0f
    gfp.ATHonly = 0
    gfp.ATHshort = 0
    gfp.noATH = 0
    gfp.ATH_lower_db = 0.0f
    gfp.tune = 0
    gfp.tune_value_a = 0.0f
    gfp.report.msgf = null
    gfp.report.debugf = null
    gfp.report.errorf = null
    gfp.lame_allocated_gfp = 0

    // Global flags: set defaults here for non-zero values
    gfp.class_id = LAME_ID
    gfp.strict_ISO = MDB_MAXIMUM
    gfp.mode = MPEG_MODE_NOT_SET
    gfp.original = 1
    gfp.samplerate_in = 44100
    gfp.num_channels = 2
    gfp.num_samples = 0xFFFFFFFFu

    gfp.write_lame_tag = 1
    gfp.quality = -1
    gfp.short_blocks = SHORT_BLOCK_NOT_SET
    gfp.subblock_gain = -1

    gfp.lowpassfreq = 0
    gfp.highpassfreq = 0
    gfp.lowpasswidth = -1
    gfp.highpasswidth = -1

    gfp.VBR = VBR_OFF
    gfp.VBR_q = 4
    gfp.VBR_mean_bitrate_kbps = 128
    gfp.VBR_min_bitrate_kbps = 0
    gfp.VBR_max_bitrate_kbps = 0
    gfp.VBR_hard_min = 0

    gfp.quant_comp = -1
    gfp.quant_comp_short = -1

    gfp.msfix = -1.0f

    gfp.attackthre = -1.0f
    gfp.attackthre_s = -1.0f

    gfp.scale = 1.0f
    gfp.scale_left = 1.0f
    gfp.scale_right = 1.0f

    gfp.ATHcurve = -1.0f
    gfp.ATHtype = -1 // default = -1 = set in lame_init_params
    gfp.athaa_sensitivity = 0.0f // no offset
    gfp.athaa_type = -1
    gfp.useTemporal = -1
    gfp.interChRatio = -1.0f

    gfp.findReplayGain = 0
    gfp.decode_on_the_fly = 0

    gfp.asm_optimizations.mmx = 1
    gfp.asm_optimizations.amd3dnow = 1
    gfp.asm_optimizations.sse = 1

    gfp.preset = 0
    gfp.write_id3tag_automatic = 1

    val gfc = LameInternalFlags()
    if (lame_init_internal_flags(gfc) < 0) {
        gfp.internal_flags = null
        return -1
    }
    gfp.internal_flags = gfc
    return 0
}

/** lame.c: lame_init() */
fun lame_init(): LameGlobalFlags {
    init_log_table()

    val gfp = LameGlobalFlags()
    val ret = lame_init_old(gfp)
    if (ret != 0) {
        throw IllegalStateException("lame_init failed")
    }
    gfp.lame_allocated_gfp = 1
    return gfp
}




