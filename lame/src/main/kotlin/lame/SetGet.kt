package lame

/*
 * set_get.c -- lame_set_*() / lame_get_*() for lame_global_flags.
 *
 * Mechanical transcription.  Every function keeps its C name, its C argument
 * order, the C return value convention (-1 on a rejected value, 0 on success)
 * and the C validation (there is none that C does not have).  The `assert()`
 * calls of the original are compiled out of the reference build
 * (NDEBUG / no assert.h use in release) and are therefore not reproduced.
 *
 * The reference build is LAME 4.0 compiled by the MSVC x64 flags of
 * reference/build-ref.ps1, which means:
 *   - HAVE_MPGLIB is *not* defined (mpglib is missing from the 4.0 tarball),
 *     so configMS.h leaves DECODE_ON_THE_FLY undefined;
 *   - `unsigned long` is 32 bits, hence UInt for lame_get_num_samples().
 */

/**
 * lame.c: is_lame_global_flags_valid() -- declared in lame_global_flags.h.
 *
 * A freshly constructed [LameGlobalFlags] already carries `class_id == LAME_ID`
 * (the state `lame_init()` returns), so an invalid handle only exists if the
 * token is cleared explicitly.
 */
fun is_lame_global_flags_valid(gfp: LameGlobalFlags?): Boolean {
    if (gfp == null) return false
    if (gfp.class_id != LAME_ID) return false
    return true
}

/** lame.c: is_lame_internal_flags_valid() -- declared in util.h. */
fun is_lame_internal_flags_valid(gfc: LameInternalFlags?): Boolean {
    if (gfc == null) return false
    if (gfc.class_id != LAME_ID.toULong()) return false
    if (gfc.lame_init_params_successful <= 0) return false
    return true
}

/*
 * input stream description
 */

/** number of samples.  C: `unsigned long` (32 bit on the MSVC x64 build). */
fun lame_set_num_samples(gfp: LameGlobalFlags, num_samples: UInt): Int {
    if (is_lame_global_flags_valid(gfp)) {
        // default = 2^32-1
        gfp.num_samples = num_samples
        return 0
    }
    return -1
}

fun lame_get_num_samples(gfp: LameGlobalFlags): UInt {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.num_samples
    }
    return 0u
}

/** input samplerate */
fun lame_set_in_samplerate(gfp: LameGlobalFlags, in_samplerate: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        if (in_samplerate < 1) return -1
        // input sample rate in Hz, default = 44100 Hz
        gfp.samplerate_in = in_samplerate
        return 0
    }
    return -1
}

fun lame_get_in_samplerate(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.samplerate_in
    }
    return 0
}

/** number of channels in input stream */
fun lame_set_num_channels(gfp: LameGlobalFlags, num_channels: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        // default = 2
        if (2 < num_channels || 0 >= num_channels) {
            return -1 // we don't support more than 2 channels
        }
        gfp.num_channels = num_channels
        return 0
    }
    return -1
}

fun lame_get_num_channels(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.num_channels
    }
    return 0
}

/** scale the input by this amount before encoding (not used for decoding) */
fun lame_set_scale(gfp: LameGlobalFlags, scale: Float): Int {
    if (is_lame_global_flags_valid(gfp)) {
        // default = 1
        gfp.scale = scale
        return 0
    }
    return -1
}

fun lame_get_scale(gfp: LameGlobalFlags): Float {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.scale
    }
    return 0.0f
}

/** scale the channel 0 (left) input by this amount before encoding */
fun lame_set_scale_left(gfp: LameGlobalFlags, scale: Float): Int {
    if (is_lame_global_flags_valid(gfp)) {
        // default = 1
        gfp.scale_left = scale
        return 0
    }
    return -1
}

fun lame_get_scale_left(gfp: LameGlobalFlags): Float {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.scale_left
    }
    return 0.0f
}

/** scale the channel 1 (right) input by this amount before encoding */
fun lame_set_scale_right(gfp: LameGlobalFlags, scale: Float): Int {
    if (is_lame_global_flags_valid(gfp)) {
        // default = 1
        gfp.scale_right = scale
        return 0
    }
    return -1
}

fun lame_get_scale_right(gfp: LameGlobalFlags): Float {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.scale_right
    }
    return 0.0f
}

/** output sample rate in Hz */
fun lame_set_out_samplerate(gfp: LameGlobalFlags, out_samplerate: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        /*
         * default = 0: LAME picks best value based on the amount of compression.
         * MPEG only allows:
         *  MPEG1    32, 44.1,   48khz
         *  MPEG2    16, 22.05,  24
         *  MPEG2.5   8, 11.025, 12
         */
        if (out_samplerate != 0) {
            val v = IntArray(1)
            if (SmpFrqIndex(out_samplerate, v) < 0) return -1
        }
        gfp.samplerate_out = out_samplerate
        return 0
    }
    return -1
}

fun lame_get_out_samplerate(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.samplerate_out
    }
    return 0
}


/*
 * general control parameters
 */

/** collect data for an MP3 frame analyzer */
fun lame_set_analysis(gfp: LameGlobalFlags, analysis: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        // default = 0
        // enforce disable/enable meaning
        if (0 > analysis || 1 < analysis) return -1
        gfp.analysis = analysis
        return 0
    }
    return -1
}

fun lame_get_analysis(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.analysis
    }
    return 0
}

/** write a Xing VBR header frame */
fun lame_set_bWriteVbrTag(gfp: LameGlobalFlags, bWriteVbrTag: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        // default = 1 (on) for VBR/ABR modes, 0 (off) for CBR mode
        // enforce disable/enable meaning
        if (0 > bWriteVbrTag || 1 < bWriteVbrTag) return -1
        gfp.write_lame_tag = bWriteVbrTag
        return 0
    }
    return -1
}

fun lame_get_bWriteVbrTag(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.write_lame_tag
    }
    return 0
}

/** decode only, use lame/mpglib to convert mp3 to wav */
fun lame_set_decode_only(gfp: LameGlobalFlags, decode_only: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        // default = 0 (disabled)
        // enforce disable/enable meaning
        if (0 > decode_only || 1 < decode_only) return -1
        gfp.decode_only = decode_only
        return 0
    }
    return -1
}

fun lame_get_decode_only(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.decode_only
    }
    return 0
}

/** encode a Vorbis .ogg file -- DEPRECATED, always refused */
fun lame_set_ogg(gfp: LameGlobalFlags, ogg: Int): Int {
    return -1
}

fun lame_get_ogg(gfp: LameGlobalFlags): Int {
    return 0
}


/*
 * Internal algorithm selection.
 * True quality is determined by the bitrate but this variable will effect
 * quality by selecting expensive or cheap algorithms.
 * quality=0..9.  0=best (very slow).  9=worst.
 * recommended:  3     near-best quality, not too slow
 *               5     good quality, fast
 *               7     ok quality, really fast
 */
fun lame_set_quality(gfp: LameGlobalFlags, quality: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        if (quality < 0) {
            gfp.quality = 0
        } else if (quality > 9) {
            gfp.quality = 9
        } else {
            gfp.quality = quality
        }
        return 0
    }
    return -1
}

fun lame_get_quality(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.quality
    }
    return 0
}

/** mode = STEREO, JOINT_STEREO, DUAL_CHANNEL (not supported), MONO */
fun lame_set_mode(gfp: LameGlobalFlags, mode: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        val mpg_mode = mode
        // default: lame chooses based on compression ratio and input channels
        if (mpg_mode < 0 || MPEG_MODE_MAX_INDICATOR <= mpg_mode) return -1 // Unknown MPEG mode!
        gfp.mode = mode
        return 0
    }
    return -1
}

fun lame_get_mode(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.mode
    }
    return MPEG_MODE_NOT_SET
}

/** Use a M/S mode with a switching threshold based on compression ratio -- DEPRECATED */
fun lame_set_mode_automs(gfp: LameGlobalFlags, mode_automs: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        // default = 0 (disabled)
        // enforce disable/enable meaning
        if (0 > mode_automs || 1 < mode_automs) return -1
        lame_set_mode(gfp, MPEG_MODE_JOINT_STEREO)
        return 0
    }
    return -1
}

fun lame_get_mode_automs(gfp: LameGlobalFlags): Int {
    return 1
}

/** Force M/S for all frames.  For testing only. */
fun lame_set_force_ms(gfp: LameGlobalFlags, force_ms: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        // default = 0 (disabled)
        // enforce disable/enable meaning
        if (0 > force_ms || 1 < force_ms) return -1
        gfp.force_ms = force_ms
        return 0
    }
    return -1
}

fun lame_get_force_ms(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.force_ms
    }
    return 0
}

/** Use free_format. */
fun lame_set_free_format(gfp: LameGlobalFlags, free_format: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        // default = 0 (disabled)
        // enforce disable/enable meaning
        if (0 > free_format || 1 < free_format) return -1
        gfp.free_format = free_format
        return 0
    }
    return -1
}

fun lame_get_free_format(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.free_format
    }
    return 0
}

/** Perform ReplayGain analysis */
fun lame_set_findReplayGain(gfp: LameGlobalFlags, findReplayGain: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        // default = 0 (disabled)
        // enforce disable/enable meaning
        if (0 > findReplayGain || 1 < findReplayGain) return -1
        gfp.findReplayGain = findReplayGain
        return 0
    }
    return -1
}

fun lame_get_findReplayGain(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.findReplayGain
    }
    return 0
}

/**
 * Decode on the fly.  Find the peak sample.  If ReplayGain analysis is enabled
 * then perform it on the decoded data.
 */
fun lame_set_decode_on_the_fly(gfp: LameGlobalFlags, decode_on_the_fly: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        /*
         * C: #ifndef DECODE_ON_THE_FLY return -1; #else ... #endif.
         * The reference LAME 4.0 build is compiled without HAVE_MPGLIB
         * (mpglib is not part of the 4.0 tarball), so configMS.h never
         * defines DECODE_ON_THE_FLY and this setter always fails.
         */
        return -1
    }
    return -1
}

fun lame_get_decode_on_the_fly(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.decode_on_the_fly
    }
    return 0
}

/** DEPRECATED. same as lame_set_decode_on_the_fly() */
fun lame_set_findPeakSample(gfp: LameGlobalFlags, arg: Int): Int {
    return lame_set_decode_on_the_fly(gfp, arg)
}

fun lame_get_findPeakSample(gfp: LameGlobalFlags): Int {
    return lame_get_decode_on_the_fly(gfp)
}

/** DEPRECATED. same as lame_set_findReplayGain() */
fun lame_set_ReplayGain_input(gfp: LameGlobalFlags, arg: Int): Int {
    return lame_set_findReplayGain(gfp, arg)
}

fun lame_get_ReplayGain_input(gfp: LameGlobalFlags): Int {
    return lame_get_findReplayGain(gfp)
}

/** DEPRECATED. same as lame_set_decode_on_the_fly() && lame_set_findReplayGain() */
fun lame_set_ReplayGain_decode(gfp: LameGlobalFlags, arg: Int): Int {
    if (lame_set_decode_on_the_fly(gfp, arg) < 0 || lame_set_findReplayGain(gfp, arg) < 0)
        return -1
    else
        return 0
}

fun lame_get_ReplayGain_decode(gfp: LameGlobalFlags): Int {
    if (lame_get_decode_on_the_fly(gfp) > 0 && lame_get_findReplayGain(gfp) > 0)
        return 1
    else
        return 0
}

/* set and get some gapless encoding flags */

fun lame_set_nogap_total(gfp: LameGlobalFlags, the_nogap_total: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.nogap_total = the_nogap_total
        return 0
    }
    return -1
}

fun lame_get_nogap_total(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.nogap_total
    }
    return 0
}

fun lame_set_nogap_currentindex(gfp: LameGlobalFlags, the_nogap_index: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.nogap_current = the_nogap_index
        return 0
    }
    return -1
}

fun lame_get_nogap_currentindex(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.nogap_current
    }
    return 0
}

/* message handlers */
fun lame_set_errorf(gfp: LameGlobalFlags, func: LameReportFunction?): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.report.errorf = func
        return 0
    }
    return -1
}

fun lame_set_debugf(gfp: LameGlobalFlags, func: LameReportFunction?): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.report.debugf = func
        return 0
    }
    return -1
}

fun lame_set_msgf(gfp: LameGlobalFlags, func: LameReportFunction?): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.report.msgf = func
        return 0
    }
    return -1
}

/*
 * Set one of
 *  - brate
 *  - compression ratio.
 *
 * Default is compression ratio of 11.
 */
fun lame_set_brate(gfp: LameGlobalFlags, brate: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.brate = brate
        if (brate > 320) {
            gfp.disable_reservoir = 1
        }
        return 0
    }
    return -1
}

fun lame_get_brate(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.brate
    }
    return 0
}

fun lame_set_compression_ratio(gfp: LameGlobalFlags, compression_ratio: Float): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.compression_ratio = compression_ratio
        return 0
    }
    return -1
}

fun lame_get_compression_ratio(gfp: LameGlobalFlags): Float {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.compression_ratio
    }
    return 0.0f
}


/*
 * frame parameters
 */

/** Mark as copyright protected. */
fun lame_set_copyright(gfp: LameGlobalFlags, copyright: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        // default = 0 (disabled)
        // enforce disable/enable meaning
        if (0 > copyright || 1 < copyright) return -1
        gfp.copyright = copyright
        return 0
    }
    return -1
}

fun lame_get_copyright(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.copyright
    }
    return 0
}

/** Mark as original. */
fun lame_set_original(gfp: LameGlobalFlags, original: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        // default = 1 (enabled)
        // enforce disable/enable meaning
        if (0 > original || 1 < original) return -1
        gfp.original = original
        return 0
    }
    return -1
}

fun lame_get_original(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.original
    }
    return 0
}

/** error_protection: use 2 bytes from each frame for CRC checksum. */
fun lame_set_error_protection(gfp: LameGlobalFlags, error_protection: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        // default = 0 (disabled)
        // enforce disable/enable meaning
        if (0 > error_protection || 1 < error_protection) return -1
        gfp.error_protection = error_protection
        return 0
    }
    return -1
}

fun lame_get_error_protection(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.error_protection
    }
    return 0
}

/*
 * padding_type.
 *  PAD_NO     = pad no frames
 *  PAD_ALL    = pad all frames
 *  PAD_ADJUST = adjust padding
 */
fun lame_set_padding_type(gfp: LameGlobalFlags, padding_type: Int): Int {
    return 0
}

fun lame_get_padding_type(gfp: LameGlobalFlags): Int {
    return PAD_ADJUST
}

/** MP3 'private extension' bit.  Meaningless. */
fun lame_set_extension(gfp: LameGlobalFlags, extension: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        // default = 0 (disabled)
        // enforce disable/enable meaning
        if (0 > extension || 1 < extension) return -1
        gfp.extension = extension
        return 0
    }
    return -1
}

fun lame_get_extension(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.extension
    }
    return 0
}

/** Enforce strict ISO compliance. */
fun lame_set_strict_ISO(gfp: LameGlobalFlags, `val`: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        // default = 0 (disabled)
        // enforce disable/enable meaning
        if (`val` < MDB_DEFAULT || MDB_MAXIMUM < `val`) return -1
        gfp.strict_ISO = `val`
        return 0
    }
    return -1
}

fun lame_get_strict_ISO(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.strict_ISO
    }
    return 0
}


/*
 * quantization/noise shaping
 */

/** Disable the bit reservoir.  For testing only. */
fun lame_set_disable_reservoir(gfp: LameGlobalFlags, disable_reservoir: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        // default = 0 (disabled)
        // enforce disable/enable meaning
        if (0 > disable_reservoir || 1 < disable_reservoir) return -1
        gfp.disable_reservoir = disable_reservoir
        return 0
    }
    return -1
}

fun lame_get_disable_reservoir(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.disable_reservoir
    }
    return 0
}

fun lame_set_experimentalX(gfp: LameGlobalFlags, experimentalX: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        lame_set_quant_comp(gfp, experimentalX)
        lame_set_quant_comp_short(gfp, experimentalX)
        return 0
    }
    return -1
}

fun lame_get_experimentalX(gfp: LameGlobalFlags): Int {
    return lame_get_quant_comp(gfp)
}

/** Select a different "best quantization" function.  default = 0 */
fun lame_set_quant_comp(gfp: LameGlobalFlags, quant_type: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.quant_comp = quant_type
        return 0
    }
    return -1
}

fun lame_get_quant_comp(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.quant_comp
    }
    return 0
}

/** Select a different "best quantization" function.  default = 0 */
fun lame_set_quant_comp_short(gfp: LameGlobalFlags, quant_type: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.quant_comp_short = quant_type
        return 0
    }
    return -1
}

fun lame_get_quant_comp_short(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.quant_comp_short
    }
    return 0
}

/** Another experimental option.  For testing only. */
fun lame_set_experimentalY(gfp: LameGlobalFlags, experimentalY: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.experimentalY = experimentalY
        return 0
    }
    return -1
}

fun lame_get_experimentalY(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.experimentalY
    }
    return 0
}

fun lame_set_experimentalZ(gfp: LameGlobalFlags, experimentalZ: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.experimentalZ = experimentalZ
        return 0
    }
    return -1
}

fun lame_get_experimentalZ(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.experimentalZ
    }
    return 0
}

/** Naoki's psycho acoustic model. */
fun lame_set_exp_nspsytune(gfp: LameGlobalFlags, exp_nspsytune: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        // default = 0 (disabled)
        gfp.exp_nspsytune = exp_nspsytune
        return 0
    }
    return -1
}

fun lame_get_exp_nspsytune(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.exp_nspsytune
    }
    return 0
}


/*
 * VBR control
 */

/** Types of VBR.  default = vbr_off = CBR */
fun lame_set_VBR(gfp: LameGlobalFlags, VBR: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        val vbr_q = VBR
        if (0 > vbr_q || VBR_MAX_INDICATOR <= vbr_q) return -1 // Unknown VBR mode!
        gfp.VBR = VBR
        return 0
    }
    return -1
}

fun lame_get_VBR(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.VBR
    }
    return VBR_OFF
}

/*
 * VBR quality level.
 *  0 = highest
 *  9 = lowest
 */
fun lame_set_VBR_q(gfp: LameGlobalFlags, VBR_q: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        var q = VBR_q
        var ret = 0

        if (0 > q) {
            ret = -1 // Unknown VBR quality level!
            q = 0
        }
        if (9 < q) {
            ret = -1
            q = 9
        }
        gfp.VBR_q = q
        gfp.VBR_q_frac = 0.0f
        return ret
    }
    return -1
}

fun lame_get_VBR_q(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.VBR_q
    }
    return 0
}

fun lame_set_VBR_quality(gfp: LameGlobalFlags, VBR_q: Float): Int {
    if (is_lame_global_flags_valid(gfp)) {
        var q = VBR_q
        var ret = 0

        if (0 > q) {
            ret = -1 // Unknown VBR quality level!
            q = 0.0f
        }
        if (9.999f < q) {
            ret = -1
            q = 9.999f
        }

        gfp.VBR_q = q.toInt()
        gfp.VBR_q_frac = q - gfp.VBR_q

        return ret
    }
    return -1
}

fun lame_get_VBR_quality(gfp: LameGlobalFlags): Float {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.VBR_q + gfp.VBR_q_frac
    }
    return 0.0f
}

/** Ignored except for VBR = vbr_abr (ABR mode) */
fun lame_set_VBR_mean_bitrate_kbps(gfp: LameGlobalFlags, VBR_mean_bitrate_kbps: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.VBR_mean_bitrate_kbps = VBR_mean_bitrate_kbps
        return 0
    }
    return -1
}

fun lame_get_VBR_mean_bitrate_kbps(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.VBR_mean_bitrate_kbps
    }
    return 0
}

fun lame_set_VBR_min_bitrate_kbps(gfp: LameGlobalFlags, VBR_min_bitrate_kbps: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.VBR_min_bitrate_kbps = VBR_min_bitrate_kbps
        return 0
    }
    return -1
}

fun lame_get_VBR_min_bitrate_kbps(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.VBR_min_bitrate_kbps
    }
    return 0
}

fun lame_set_VBR_max_bitrate_kbps(gfp: LameGlobalFlags, VBR_max_bitrate_kbps: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.VBR_max_bitrate_kbps = VBR_max_bitrate_kbps
        return 0
    }
    return -1
}

fun lame_get_VBR_max_bitrate_kbps(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.VBR_max_bitrate_kbps
    }
    return 0
}

/** Strictly enforce VBR_min_bitrate.  Normally it will be violated for analog silence. */
fun lame_set_VBR_hard_min(gfp: LameGlobalFlags, VBR_hard_min: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        // default = 0 (disabled)
        // enforce disable/enable meaning
        if (0 > VBR_hard_min || 1 < VBR_hard_min) return -1

        gfp.VBR_hard_min = VBR_hard_min

        return 0
    }
    return -1
}

fun lame_get_VBR_hard_min(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.VBR_hard_min
    }
    return 0
}


/*
 * Filtering control
 */

/*
 * Frequency in Hz to apply lowpass.
 *   0 = default = lame chooses
 *  -1 = disabled
 */
fun lame_set_lowpassfreq(gfp: LameGlobalFlags, lowpassfreq: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.lowpassfreq = lowpassfreq
        return 0
    }
    return -1
}

fun lame_get_lowpassfreq(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.lowpassfreq
    }
    return 0
}

/** Width of transition band (in Hz).  default = one polyphase filter band */
fun lame_set_lowpasswidth(gfp: LameGlobalFlags, lowpasswidth: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.lowpasswidth = lowpasswidth
        return 0
    }
    return -1
}

fun lame_get_lowpasswidth(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.lowpasswidth
    }
    return 0
}

/*
 * Frequency in Hz to apply highpass.
 *   0 = default = lame chooses
 *  -1 = disabled
 */
fun lame_set_highpassfreq(gfp: LameGlobalFlags, highpassfreq: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.highpassfreq = highpassfreq
        return 0
    }
    return -1
}

fun lame_get_highpassfreq(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.highpassfreq
    }
    return 0
}

/** Width of transition band (in Hz).  default = one polyphase filter band */
fun lame_set_highpasswidth(gfp: LameGlobalFlags, highpasswidth: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.highpasswidth = highpasswidth
        return 0
    }
    return -1
}

fun lame_get_highpasswidth(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.highpasswidth
    }
    return 0
}


/*
 * psycho acoustics and other arguments which you should not change
 * unless you know what you are doing
 */

/** Adjust masking values. */
fun lame_set_maskingadjust(gfp: LameGlobalFlags, adjust: Float): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.maskingadjust = adjust
        return 0
    }
    return -1
}

fun lame_get_maskingadjust(gfp: LameGlobalFlags): Float {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.maskingadjust
    }
    return 0.0f
}

fun lame_set_maskingadjust_short(gfp: LameGlobalFlags, adjust: Float): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.maskingadjust_short = adjust
        return 0
    }
    return -1
}

fun lame_get_maskingadjust_short(gfp: LameGlobalFlags): Float {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.maskingadjust_short
    }
    return 0.0f
}

/** Only use ATH for masking. */
fun lame_set_ATHonly(gfp: LameGlobalFlags, ATHonly: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.ATHonly = ATHonly
        return 0
    }
    return -1
}

fun lame_get_ATHonly(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.ATHonly
    }
    return 0
}

/** Only use ATH for short blocks. */
fun lame_set_ATHshort(gfp: LameGlobalFlags, ATHshort: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.ATHshort = ATHshort
        return 0
    }
    return -1
}

fun lame_get_ATHshort(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.ATHshort
    }
    return 0
}

/** Disable ATH. */
fun lame_set_noATH(gfp: LameGlobalFlags, noATH: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.noATH = noATH
        return 0
    }
    return -1
}

fun lame_get_noATH(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.noATH
    }
    return 0
}

/** Select ATH formula. */
fun lame_set_ATHtype(gfp: LameGlobalFlags, ATHtype: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        // XXX: ATHtype should be converted to an enum.
        gfp.ATHtype = ATHtype
        return 0
    }
    return -1
}

fun lame_get_ATHtype(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.ATHtype
    }
    return 0
}

/** Select ATH formula 4 shape. */
fun lame_set_ATHcurve(gfp: LameGlobalFlags, ATHcurve: Float): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.ATHcurve = ATHcurve
        return 0
    }
    return -1
}

fun lame_get_ATHcurve(gfp: LameGlobalFlags): Float {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.ATHcurve
    }
    return 0.0f
}

/** Lower ATH by this many db. */
fun lame_set_ATHlower(gfp: LameGlobalFlags, ATHlower: Float): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.ATH_lower_db = ATHlower
        return 0
    }
    return -1
}

fun lame_get_ATHlower(gfp: LameGlobalFlags): Float {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.ATH_lower_db
    }
    return 0.0f
}

/** Select ATH adaptive adjustment scheme. */
fun lame_set_athaa_type(gfp: LameGlobalFlags, athaa_type: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.athaa_type = athaa_type
        return 0
    }
    return -1
}

fun lame_get_athaa_type(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.athaa_type
    }
    return 0
}

/** Select the loudness approximation used by the ATH adaptive auto-leveling. */
fun lame_set_athaa_loudapprox(gfp: LameGlobalFlags, athaa_loudapprox: Int): Int {
    return 0
}

fun lame_get_athaa_loudapprox(gfp: LameGlobalFlags): Int {
    // obsolete, the type known under number 2 is the only survival
    return 2
}

/** Adjust (in dB) the point below which adaptive ATH level adjustment occurs. */
fun lame_set_athaa_sensitivity(gfp: LameGlobalFlags, athaa_sensitivity: Float): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.athaa_sensitivity = athaa_sensitivity
        return 0
    }
    return -1
}

fun lame_get_athaa_sensitivity(gfp: LameGlobalFlags): Float {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.athaa_sensitivity
    }
    return 0.0f
}

/** Predictability limit (ISO tonality formula) -- obsolete, always accepted/no-op. */
fun lame_set_cwlimit(gfp: LameGlobalFlags, cwlimit: Int): Int {
    return 0
}

fun lame_get_cwlimit(gfp: LameGlobalFlags): Int {
    return 0
}

/*
 * Allow blocktypes to differ between channels.
 * default:
 *  0 for jstereo => block types coupled
 *  1 for stereo  => block types may differ
 */
fun lame_set_allow_diff_short(gfp: LameGlobalFlags, allow_diff_short: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.short_blocks = if (allow_diff_short != 0) SHORT_BLOCK_ALLOWED else SHORT_BLOCK_COUPLED
        return 0
    }
    return -1
}

fun lame_get_allow_diff_short(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        if (gfp.short_blocks == SHORT_BLOCK_ALLOWED)
            return 1 // short blocks allowed to differ
        else
            return 0 // not set, dispensed, forced or coupled
    }
    return 0
}

/** Use temporal masking effect */
fun lame_set_useTemporal(gfp: LameGlobalFlags, useTemporal: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        // default = 1 (enabled)
        // enforce disable/enable meaning
        if (0 <= useTemporal && useTemporal <= 1) {
            gfp.useTemporal = useTemporal
            return 0
        }
    }
    return -1
}

fun lame_get_useTemporal(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.useTemporal
    }
    return 0
}

/** Use inter-channel masking effect */
fun lame_set_interChRatio(gfp: LameGlobalFlags, ratio: Float): Int {
    if (is_lame_global_flags_valid(gfp)) {
        // default = 0.0 (no inter-channel masking)
        if (0f <= ratio && ratio <= 1.0f) {
            gfp.interChRatio = ratio
            return 0
        }
    }
    return -1
}

fun lame_get_interChRatio(gfp: LameGlobalFlags): Float {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.interChRatio
    }
    return 0.0f
}

/** Use pseudo substep shaping method */
fun lame_set_substep(gfp: LameGlobalFlags, method: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        // default = 0.0 (no substep noise shaping)
        if (0 <= method && method <= 7) {
            gfp.substep_shaping = method
            return 0
        }
    }
    return -1
}

fun lame_get_substep(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.substep_shaping
    }
    return 0
}

/** scalefactors scale */
fun lame_set_sfscale(gfp: LameGlobalFlags, `val`: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.noise_shaping = if (`val` != 0) 2 else 1
        return 0
    }
    return -1
}

fun lame_get_sfscale(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return if (gfp.noise_shaping == 2) 1 else 0
    }
    return 0
}

/** subblock gain */
fun lame_set_subblock_gain(gfp: LameGlobalFlags, sbgain: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.subblock_gain = sbgain
        return 0
    }
    return -1
}

fun lame_get_subblock_gain(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.subblock_gain
    }
    return 0
}

/** Disable short blocks. */
fun lame_set_no_short_blocks(gfp: LameGlobalFlags, no_short_blocks: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        // enforce disable/enable meaning
        if (0 <= no_short_blocks && no_short_blocks <= 1) {
            gfp.short_blocks =
                if (no_short_blocks != 0) SHORT_BLOCK_DISPENSED else SHORT_BLOCK_ALLOWED
            return 0
        }
    }
    return -1
}

fun lame_get_no_short_blocks(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        when (gfp.short_blocks) {
            SHORT_BLOCK_DISPENSED -> return 1
            SHORT_BLOCK_ALLOWED,
            SHORT_BLOCK_COUPLED,
            SHORT_BLOCK_FORCED -> return 0
            else -> return -1
        }
    }
    return -1
}

/** Force short blocks. */
fun lame_set_force_short_blocks(gfp: LameGlobalFlags, short_blocks: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        // enforce disable/enable meaning
        if (0 > short_blocks || 1 < short_blocks) return -1

        if (short_blocks == 1)
            gfp.short_blocks = SHORT_BLOCK_FORCED
        else if (gfp.short_blocks == SHORT_BLOCK_FORCED)
            gfp.short_blocks = SHORT_BLOCK_ALLOWED

        return 0
    }
    return -1
}

fun lame_get_force_short_blocks(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        when (gfp.short_blocks) {
            SHORT_BLOCK_DISPENSED,
            SHORT_BLOCK_ALLOWED,
            SHORT_BLOCK_COUPLED -> return 0
            SHORT_BLOCK_FORCED -> return 1
            else -> return -1
        }
    }
    return -1
}

fun lame_set_short_threshold_lrm(gfp: LameGlobalFlags, lrm: Float): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.attackthre = lrm
        return 0
    }
    return -1
}

fun lame_get_short_threshold_lrm(gfp: LameGlobalFlags): Float {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.attackthre
    }
    return 0.0f
}

fun lame_set_short_threshold_s(gfp: LameGlobalFlags, s: Float): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.attackthre_s = s
        return 0
    }
    return -1
}

fun lame_get_short_threshold_s(gfp: LameGlobalFlags): Float {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.attackthre_s
    }
    return 0.0f
}

fun lame_set_short_threshold(gfp: LameGlobalFlags, lrm: Float, s: Float): Int {
    if (is_lame_global_flags_valid(gfp)) {
        lame_set_short_threshold_lrm(gfp, lrm)
        lame_set_short_threshold_s(gfp, s)
        return 0
    }
    return -1
}

/*
 * Input PCM is emphased PCM (for instance from one of the rarely emphased CDs).
 * It is STRONGLY not recommended to use this, because psycho does not take it
 * into account, and last but not least many decoders ignore these bits.
 */
fun lame_set_emphasis(gfp: LameGlobalFlags, emphasis: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        // XXX: emphasis should be converted to an enum
        if (0 <= emphasis && emphasis < 4) {
            gfp.emphasis = emphasis
            return 0
        }
    }
    return -1
}

fun lame_get_emphasis(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.emphasis
    }
    return 0
}


/*
 * internal variables, cannot be set...
 * provided because they may be of use to calling application
 */

/** MPEG version.  0 = MPEG-2, 1 = MPEG-1  (2 = MPEG-2.5) */
fun lame_get_version(gfp: LameGlobalFlags): Int {
    val gfc = gfp.internal_flags
    if (is_lame_global_flags_valid(gfp) && is_lame_internal_flags_valid(gfc)) {
        return gfc!!.cfg.version
    }
    return 0
}

/** Encoder delay. */
fun lame_get_encoder_delay(gfp: LameGlobalFlags): Int {
    val gfc = gfp.internal_flags
    if (is_lame_global_flags_valid(gfp) && is_lame_internal_flags_valid(gfc)) {
        return gfc!!.ov_enc.encoder_delay
    }
    return 0
}

/** padding added to the end of the input */
fun lame_get_encoder_padding(gfp: LameGlobalFlags): Int {
    val gfc = gfp.internal_flags
    if (is_lame_global_flags_valid(gfp) && is_lame_internal_flags_valid(gfc)) {
        return gfc!!.ov_enc.encoder_padding
    }
    return 0
}

/** Size of MPEG frame. */
fun lame_get_framesize(gfp: LameGlobalFlags): Int {
    val gfc = gfp.internal_flags
    if (is_lame_global_flags_valid(gfp) && is_lame_internal_flags_valid(gfc)) {
        val cfg = gfc!!.cfg
        return 576 * cfg.mode_gr
    }
    return 0
}

/** Number of frames encoded so far. */
fun lame_get_frameNum(gfp: LameGlobalFlags): Int {
    val gfc = gfp.internal_flags
    if (is_lame_global_flags_valid(gfp) && is_lame_internal_flags_valid(gfc)) {
        return gfc!!.ov_enc.frame_number
    }
    return 0
}

fun lame_get_mf_samples_to_encode(gfp: LameGlobalFlags): Int {
    val gfc = gfp.internal_flags
    if (is_lame_global_flags_valid(gfp) && is_lame_internal_flags_valid(gfc)) {
        return gfc!!.sv_enc.mf_samples_to_encode
    }
    return 0
}

fun lame_get_size_mp3buffer(gfp: LameGlobalFlags): Int {
    val gfc = gfp.internal_flags
    if (is_lame_global_flags_valid(gfp) && is_lame_internal_flags_valid(gfc)) {
        val size = IntArray(1)
        compute_flushbits(gfc!!, size)
        return size[0]
    }
    return 0
}

fun lame_get_RadioGain(gfp: LameGlobalFlags): Int {
    val gfc = gfp.internal_flags
    if (is_lame_global_flags_valid(gfp) && is_lame_internal_flags_valid(gfc)) {
        return gfc!!.ov_rpg.RadioGain
    }
    return 0
}

fun lame_get_AudiophileGain(gfp: LameGlobalFlags): Int {
    val gfc = gfp.internal_flags
    if (is_lame_global_flags_valid(gfp) && is_lame_internal_flags_valid(gfc)) {
        return 0
    }
    return 0
}

fun lame_get_PeakSample(gfp: LameGlobalFlags): Float {
    val gfc = gfp.internal_flags
    if (is_lame_global_flags_valid(gfp) && is_lame_internal_flags_valid(gfc)) {
        return gfc!!.ov_rpg.PeakSample
    }
    return 0.0f
}

fun lame_get_noclipGainChange(gfp: LameGlobalFlags): Int {
    val gfc = gfp.internal_flags
    if (is_lame_global_flags_valid(gfp) && is_lame_internal_flags_valid(gfc)) {
        return gfc!!.ov_rpg.noclipGainChange
    }
    return 0
}

fun lame_get_noclipScale(gfp: LameGlobalFlags): Float {
    val gfc = gfp.internal_flags
    if (is_lame_global_flags_valid(gfp) && is_lame_internal_flags_valid(gfc)) {
        return gfc!!.ov_rpg.noclipScale
    }
    return 0.0f
}

/**
 * LAME's estimate of the total number of frames to be encoded.
 * Only valid if calling program set num_samples.
 *
 * C uses `unsigned long` (32 bit) here, so the arithmetic below wraps modulo
 * 2^32 exactly like the reference build.
 */
fun lame_get_totalframes(gfp: LameGlobalFlags): Int {
    val gfc = gfp.internal_flags
    if (is_lame_global_flags_valid(gfp) && is_lame_internal_flags_valid(gfc)) {
        val cfg = gfc!!.cfg
        val pcm_samples_per_frame: UInt = 576u * cfg.mode_gr.toUInt()
        var pcm_samples_to_encode: UInt = gfp.num_samples
        var end_padding: UInt
        var frames: Int

        if (pcm_samples_to_encode == 0xFFFFFFFFu)
            return 0 // unknown

        // estimate based on user set num_samples:
        if (cfg.samplerate_in != cfg.samplerate_out) {
            // resampling, estimate new samples_to_encode
            var resampled_samples_to_encode = 0.0
            var frames_f = 0.0
            if (cfg.samplerate_in > 0) {
                resampled_samples_to_encode = pcm_samples_to_encode.toDouble()
                resampled_samples_to_encode *= cfg.samplerate_out.toDouble()
                resampled_samples_to_encode /= cfg.samplerate_in.toDouble()
            }
            if (resampled_samples_to_encode <= 0.0)
                return 0 // unlikely to happen, so what, no estimate!
            frames_f = floor(resampled_samples_to_encode / pcm_samples_per_frame.toDouble())
            if (frames_f >= (Int.MAX_VALUE - 2).toDouble())
                return 0 // overflow, happens eventually, no estimate!
            frames = frames_f.toInt()
            resampled_samples_to_encode -= (frames.toUInt() * pcm_samples_per_frame).toDouble()
            pcm_samples_to_encode = ceil(resampled_samples_to_encode).toUInt()
        } else {
            frames = (pcm_samples_to_encode / pcm_samples_per_frame).toInt()
            pcm_samples_to_encode -= frames.toUInt() * pcm_samples_per_frame
        }
        pcm_samples_to_encode += 576u
        end_padding = pcm_samples_per_frame - (pcm_samples_to_encode % pcm_samples_per_frame)
        if (end_padding < 576u) {
            end_padding += pcm_samples_per_frame
        }
        pcm_samples_to_encode += end_padding
        frames += (pcm_samples_to_encode / pcm_samples_per_frame).toInt()
        return frames
    }
    return 0
}

fun lame_set_preset(gfp: LameGlobalFlags, preset: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.preset = preset
        return apply_preset(gfp, preset, 1)
    }
    return -1
}

fun lame_set_asm_optimizations(gfp: LameGlobalFlags, optim: Int, modeIn: Int): Int {
    if (is_lame_global_flags_valid(gfp)) {
        val mode = if (modeIn == 1) 1 else 0
        when (optim) {
            MMX -> {
                gfp.asm_optimizations.mmx = mode
                return optim
            }
            AMD_3DNOW -> {
                gfp.asm_optimizations.amd3dnow = mode
                return optim
            }
            SSE -> {
                gfp.asm_optimizations.sse = mode
                return optim
            }
            else -> return optim
        }
    }
    return -1
}

fun lame_set_write_id3tag_automatic(gfp: LameGlobalFlags, v: Int) {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.write_id3tag_automatic = v
    }
}

fun lame_get_write_id3tag_automatic(gfp: LameGlobalFlags): Int {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.write_id3tag_automatic
    }
    return 1
}


/*
 * UNDOCUMENTED, experimental settings.  These routines are not prototyped in
 * lame.h.  You should not use them, they are experimental and may change.
 */

/** just another daily changing developer switch */
fun lame_set_tune(gfp: LameGlobalFlags, `val`: Float) {
    if (is_lame_global_flags_valid(gfp)) {
        gfp.tune_value_a = `val`
        gfp.tune = 1
    }
}

/** Custom msfix hack */
fun lame_set_msfix(gfp: LameGlobalFlags, msfix: Double) {
    if (is_lame_global_flags_valid(gfp)) {
        // default = 0
        gfp.msfix = msfix.toFloat()
    }
}

fun lame_get_msfix(gfp: LameGlobalFlags): Float {
    if (is_lame_global_flags_valid(gfp)) {
        return gfp.msfix
    }
    return 0.0f
}

fun lame_set_preset_expopts(gfp: LameGlobalFlags, preset_expopts: Int): Int {
    return 0
}

fun lame_set_preset_notune(gfp: LameGlobalFlags, preset_notune: Int): Int {
    return 0
}

/** set_get.c: calc_maximum_input_samples_for_buffer_size() -- static */
private fun calc_maximum_input_samples_for_buffer_size(
    gfc: LameInternalFlags,
    buffer_size: ULong // C: size_t (64 bit on the MSVC x64 reference build)
): Int {
    val cfg = gfc.cfg
    val pcm_samples_per_frame = 576 * cfg.mode_gr
    var frames_per_buffer = 0
    var input_samples_per_buffer = 0
    var kbps = 320

    if (cfg.samplerate_out < 16000)
        kbps = 64
    else if (cfg.samplerate_out < 32000)
        kbps = 160
    else
        kbps = 320
    if (cfg.free_format != 0)
        kbps = cfg.avg_bitrate
    else if (cfg.vbr == VBR_OFF) {
        kbps = cfg.avg_bitrate
    }
    run {
        val pad = 1
        val bpf = ((cfg.version + 1) * 72000 * kbps / cfg.samplerate_out + pad)
        frames_per_buffer = (buffer_size / bpf.toULong()).toInt()
    }
    run {
        val ratio = cfg.samplerate_in.toDouble() / cfg.samplerate_out.toDouble()
        input_samples_per_buffer = ((pcm_samples_per_frame * frames_per_buffer) * ratio).toInt()
    }
    return input_samples_per_buffer
}

fun lame_get_maximum_number_of_samples(gfp: LameGlobalFlags, buffer_size: ULong): Int {
    val gfc = gfp.internal_flags
    if (is_lame_global_flags_valid(gfp) && is_lame_internal_flags_valid(gfc)) {
        return calc_maximum_input_samples_for_buffer_size(gfc!!, buffer_size)
    }
    return LAME_GENERICERROR
}
