package lame

/*
 * lame_global_flags.h -- the user-facing parameter block.
 *
 * Field names and types follow `struct lame_global_struct`.  Note that on the
 * MSVC reference build `unsigned long` is 32 bits, so `num_samples` is a
 * UInt here; `sample_t`/`FLOAT` values are Float.
 *
 * Every default below is the value `lame_init()` leaves in the structure
 * (lame.c: lame_init_old(): memset(gfp, 0, ...) followed by the explicit
 * "defaults for non-zero values" block).  Values were cross-checked against a
 * dump of the reference MSVC build (reference/out-4.0/a_default).
 *
 * Several of these are -1, meaning "LAME computes the best value in
 * lame_init_params()" -- they are *not* the values the encoder finally uses.
 */

/** lame.h: `typedef void (*lame_report_function)(const char *format, va_list ap);` */
typealias LameReportFunction = (format: String, ap: Array<Any?>) -> Unit

/** `struct lame_global_struct`'s anonymous `report` member. */
class LameReport {
    var msgf: LameReportFunction? = null
    var debugf: LameReportFunction? = null
    var errorf: LameReportFunction? = null
}

/** `struct lame_global_struct`'s anonymous `asm_optimizations` member. */
class LameAsmOptimizations {
    var mmx = 1
    var amd3dnow = 1
    var sse = 1
}

class LameGlobalFlags {
    var class_id: UInt = LAME_ID

    // input description
    var num_samples: UInt = 0xFFFFFFFFu // default 2^32-1
    var num_channels = 2
    var samplerate_in = 44100
    var samplerate_out = 0
    var scale = 1.0f
    var scale_left = 1.0f
    var scale_right = 1.0f

    // general control params
    var analysis = 0
    var write_lame_tag = 1
    var decode_only = 0
    var quality = -1 // lame_init(): -1 -> LAME_DEFAULT_QUALITY in lame_init_params()
    var mode = MPEG_MODE_NOT_SET
    var force_ms = 0
    var free_format = 0
    var findReplayGain = 0
    var decode_on_the_fly = 0
    var write_id3tag_automatic = 1

    var nogap_total = 0
    var nogap_current = 0

    var substep_shaping = 0
    var noise_shaping = 0
    var subblock_gain = -1 // 0 = no, 1 = yes
    var use_best_huffman = 0 // 0 = no, 1 = outside loop, 2 = inside loop(slow)

    var brate = 0
    var compression_ratio = 0.0f

    // frame params
    var copyright = 0
    var original = 1
    var extension = 0
    var emphasis = 0
    var error_protection = 0
    var strict_ISO = MDB_MAXIMUM

    var disable_reservoir = 0

    // quantization / noise shaping
    var quant_comp = -1
    var quant_comp_short = -1
    var experimentalY = 0
    var experimentalZ = 0
    var exp_nspsytune = 0

    var preset = 0

    // VBR control
    var VBR = VBR_OFF
    var VBR_q_frac: Float = 0.0f
    var VBR_q = 4
    var VBR_mean_bitrate_kbps = 128
    var VBR_min_bitrate_kbps = 0
    var VBR_max_bitrate_kbps = 0
    var VBR_hard_min = 0

    // resampling and filtering
    var lowpassfreq = 0
    var highpassfreq = 0
    var lowpasswidth = -1
    var highpasswidth = -1

    // psychoacoustics
    var maskingadjust = 0.0f
    var maskingadjust_short = 0.0f
    var ATHonly = 0
    var ATHshort = 0
    var noATH = 0
    var ATHtype = -1 // default = -1 = set in lame_init_params()
    var ATHcurve: Float = -1.0f
    var ATH_lower_db: Float = 0.0f
    var athaa_type = -1
    var athaa_sensitivity: Float = 0.0f
    var short_blocks = SHORT_BLOCK_NOT_SET
    var useTemporal = -1
    var interChRatio: Float = -1.0f
    var msfix: Float = -1.0f

    var tune = 0
    var tune_value_a: Float = 0.0f

    var attackthre: Float = -1.0f
    var attackthre_s: Float = -1.0f

    val report = LameReport()

    // internal variables, do not set...
    var lame_allocated_gfp = 1 // lame_init(): the struct is allocated by the library

    // more internal variables are stored in this structure
    // lame_init(): lame_init_old() allocates it, so a constructed block owns one
    var internal_flags: LameInternalFlags? = LameInternalFlags().also { lame_init_internal_flags(it) }

    val asm_optimizations = LameAsmOptimizations()
}
