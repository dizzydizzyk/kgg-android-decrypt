package lame

/*
 * Data model of the encoder, transcribed from util.h / l3side.h / id3tag.h.
 *
 * Field names and array shapes follow the C structs one to one so the port can
 * be audited side by side with the original.  Fixed C arrays become Kotlin
 * arrays; multi-dimensional arrays are kept rectangular so index arithmetic is
 * identical to C.
 */

// ---------------------------------------------------------------------------
// l3side.h
// ---------------------------------------------------------------------------

/** `scalefac_struct`: scalefactor band boundaries. */
class ScalefacStruct {
    val l = IntArray(1 + SBMAX_l)
    val s = IntArray(1 + SBMAX_s)
    val psfb21 = IntArray(1 + PSFB21)
    val psfb12 = IntArray(1 + PSFB12)
}

/** `III_psy_xmin` */
class III_psy_xmin {
    val l = FloatArray(SBMAX_l)
    val s = Array(SBMAX_s) { FloatArray(3) }
}

/** `III_psy_ratio` */
class III_psy_ratio {
    val thm = III_psy_xmin()
    val en = III_psy_xmin()

    fun copyFrom(other: III_psy_ratio) {
        thm.copyFrom(other.thm)
        en.copyFrom(other.en)
    }
}

private fun III_psy_xmin.copyFrom(o: III_psy_xmin) {
    o.l.copyInto(l)
    for (i in 0 until SBMAX_s) o.s[i].copyInto(s[i])
}

/** `gr_info`: per granule/channel coding decisions and spectrum. */
class GrInfo {
    var xr = FloatArray(576)
    val l3_enc = IntArray(576)
    val scalefac = IntArray(SFBMAX)
    var xrpow_max: FLOAT = 0.0f

    var part2_3_length = 0
    var big_values = 0
    var count1 = 0
    var global_gain = 0
    var scalefac_compress = 0
    var block_type = 0
    var mixed_block_flag = 0
    val table_select = IntArray(3)
    val subblock_gain = IntArray(4) // C: int subblock_gain[3+1]
    var region0_count = 0
    var region1_count = 0
    var preflag = 0
    var scalefac_scale = 0
    var count1table_select = 0

    var part2_length = 0
    var sfb_lmax = 0
    var sfb_smin = 0
    var psy_lmax = 0
    var sfbmax = 0
    var psymax = 0
    var sfbdivide = 0
    val width = IntArray(SFBMAX)
    val window = IntArray(SFBMAX)
    var count1bits = 0
    var sfb_partition_table: IntArray? = null
    val slen = IntArray(4)

    var max_nonzero_coeff = 0
    val energy_above_cutoff = IntArray(SFBMAX) // C: char
    var lastSubstepGain = -1
    var lastSubstepMask: Long = 0L

    fun copyFrom(o: GrInfo) {
        o.xr.copyInto(xr)
        o.l3_enc.copyInto(l3_enc)
        o.scalefac.copyInto(scalefac)
        xrpow_max = o.xrpow_max
        part2_3_length = o.part2_3_length
        big_values = o.big_values
        count1 = o.count1
        global_gain = o.global_gain
        scalefac_compress = o.scalefac_compress
        block_type = o.block_type
        mixed_block_flag = o.mixed_block_flag
        o.table_select.copyInto(table_select)
        o.subblock_gain.copyInto(subblock_gain)
        region0_count = o.region0_count
        region1_count = o.region1_count
        preflag = o.preflag
        scalefac_scale = o.scalefac_scale
        count1table_select = o.count1table_select
        part2_length = o.part2_length
        sfb_lmax = o.sfb_lmax
        sfb_smin = o.sfb_smin
        psy_lmax = o.psy_lmax
        sfbmax = o.sfbmax
        psymax = o.psymax
        sfbdivide = o.sfbdivide
        o.width.copyInto(width)
        o.window.copyInto(window)
        count1bits = o.count1bits
        sfb_partition_table = o.sfb_partition_table
        o.slen.copyInto(slen)
        max_nonzero_coeff = o.max_nonzero_coeff
        o.energy_above_cutoff.copyInto(energy_above_cutoff)
        lastSubstepGain = o.lastSubstepGain
        lastSubstepMask = o.lastSubstepMask
    }

    /**
     * Copies only the fields mutated during `outer_loop()` (skipping immutable
     * `xr`, `width`, `window`, `energy_above_cutoff`), and copies only
     * `0..max_nonzero_coeff` of `l3_enc` (zeroing tail if needed is handled by
     * `quantize_xrpow` / `init_xrpow`).
     */
    fun copyQuantStateFrom(o: GrInfo) {
        o.l3_enc.copyInto(l3_enc)
        o.scalefac.copyInto(scalefac, 0, 0, SFBMAX)
        xrpow_max = o.xrpow_max
        part2_3_length = o.part2_3_length
        big_values = o.big_values
        count1 = o.count1
        global_gain = o.global_gain
        scalefac_compress = o.scalefac_compress
        block_type = o.block_type
        mixed_block_flag = o.mixed_block_flag
        table_select[0] = o.table_select[0]
        table_select[1] = o.table_select[1]
        table_select[2] = o.table_select[2]
        subblock_gain[0] = o.subblock_gain[0]
        subblock_gain[1] = o.subblock_gain[1]
        subblock_gain[2] = o.subblock_gain[2]
        subblock_gain[3] = o.subblock_gain[3]
        region0_count = o.region0_count
        region1_count = o.region1_count
        preflag = o.preflag
        scalefac_scale = o.scalefac_scale
        count1table_select = o.count1table_select
        part2_length = o.part2_length
        sfb_lmax = o.sfb_lmax
        sfb_smin = o.sfb_smin
        psy_lmax = o.psy_lmax
        sfbmax = o.sfbmax
        psymax = o.psymax
        sfbdivide = o.sfbdivide
        count1bits = o.count1bits
        sfb_partition_table = o.sfb_partition_table
        slen[0] = o.slen[0]
        slen[1] = o.slen[1]
        slen[2] = o.slen[2]
        slen[3] = o.slen[3]
        max_nonzero_coeff = o.max_nonzero_coeff
        lastSubstepGain = o.lastSubstepGain
        lastSubstepMask = o.lastSubstepMask
    }
}

/** `III_side_info_t` */
class III_side_info_t {
    val tt = Array(2) { Array(2) { GrInfo() } }
    var main_data_begin = 0
    var private_bits = 0
    var resvDrain_pre = 0
    var resvDrain_post = 0
    val scfsi = Array(2) { IntArray(4) }
}

/** `struct replaygain_data` (gain_analysis.h). */
class ReplayGainData {
    val linprebuf = FloatArray(MAX_ORDER * 2)
    val lstepbuf = FloatArray(MAX_SAMPLES_PER_WINDOW + MAX_ORDER)
    val loutbuf = FloatArray(MAX_SAMPLES_PER_WINDOW + MAX_ORDER)
    val rinprebuf = FloatArray(MAX_ORDER * 2)
    val rstepbuf = FloatArray(MAX_SAMPLES_PER_WINDOW + MAX_ORDER)
    val routbuf = FloatArray(MAX_SAMPLES_PER_WINDOW + MAX_ORDER)
    var sampleWindow = 0L
    var totsamp = 0L
    var lsum = 0.0
    var rsum = 0.0
    var freqindex = 0
    var first = 0
    val A = IntArray(STEPS_PER_DB * MAX_DB)
    val B = IntArray(STEPS_PER_DB * MAX_DB)
}
// ---------------------------------------------------------------------------
// util.h
// ---------------------------------------------------------------------------

/** `Bit_stream_struc` (bitstream.h) */
class BitStreamStruc {
    var buf: ByteArray = ByteArray(0)
    var buf_size = 0
    var totbit = 0
    var buf_byte_idx = 0
    var buf_bit_idx = 0
}

/** `VBR_seek_info_t` */
class VBRSeekInfo {
    var sum = 0
    var seen = 0
    var want = 0
    var pos = 0
    var size = 0
    var bag: IntArray? = null
    var nVbrNumFrames: UInt = 0u
    var nBytesWritten: ULong = 0uL
    var TotalFrameSize: UInt = 0u
}

/** `ATH_t` */
class ATH_t {
    var use_adjust = 0
    var aa_sensitivity_p: FLOAT = 0.0f
    var adjust_factor: FLOAT = 0.0f
    var adjust_limit: FLOAT = 0.0f
    var decay: FLOAT = 0.0f
    var floor: FLOAT = 0.0f
    val l = FloatArray(SBMAX_l)
    val s = FloatArray(SBMAX_s)
    val psfb21 = FloatArray(PSFB21)
    val psfb12 = FloatArray(PSFB12)
    val cb_l = FloatArray(CBANDS)
    val cb_s = FloatArray(CBANDS)
    val eql_w = FloatArray(BLKSIZE / 2)

    // Bit-exact cache of athAdjust(adjust_factor, l/s[sfb], floor, ATHfixpoint) * long/shortfact[sfb]
    var cachedAdjustValid = false
    var cachedAdjustBits = 0
    val cachedAdjL = FloatArray(SBMAX_l)
    val cachedAdjS = FloatArray(SBMAX_s)
}

/** `PsyConst_CB2SB_t` */
class PsyConstCB2SB {
    val masking_lower = FloatArray(CBANDS)
    val minval = FloatArray(CBANDS)
    val rnumlines = FloatArray(CBANDS)
    val mld_cb = FloatArray(CBANDS)
    val mld = FloatArray(maxOf(SBMAX_l, SBMAX_s))
    val bo_weight = FloatArray(maxOf(SBMAX_l, SBMAX_s))
    var attack_threshold: FLOAT = 0.0f
    val s3ind = Array(CBANDS) { IntArray(2) }
    val numlines = IntArray(CBANDS)
    val bm = IntArray(maxOf(SBMAX_l, SBMAX_s))
    val bo = IntArray(maxOf(SBMAX_l, SBMAX_s))
    var npart = 0
    var n_sb = 0
    var s3: FloatArray = FloatArray(0)
}

/** `PsyConst_t`: global data constants derived from the sample rate. */
class PsyConst_t {
    val window = FloatArray(BLKSIZE)
    val window_s = FloatArray(BLKSIZE_s / 2)
    val l = PsyConstCB2SB()
    val s = PsyConstCB2SB()
    val l_to_s = PsyConstCB2SB()
    val attack_threshold = FloatArray(4)
    var decay: FLOAT = 0.0f
    var force_short_block_calc = 0
}

/** `PsyStateVar_t` */
class PsyStateVar_t {
    val nb_l1 = Array(4) { FloatArray(CBANDS) }
    val nb_l2 = Array(4) { FloatArray(CBANDS) }
    val nb_s1 = Array(4) { FloatArray(CBANDS) }
    val nb_s2 = Array(4) { FloatArray(CBANDS) }

    val thm = Array(4) { III_psy_xmin() }
    val en = Array(4) { III_psy_xmin() }

    val loudness_sq_save = FloatArray(2)
    val tot_ener = FloatArray(4)
    val last_en_subshort = Array(4) { FloatArray(9) }
    val last_attacks = IntArray(4)
    val blocktype_old = IntArray(2)
}

/** `PsyResult_t` */
class PsyResult_t {
    val loudness_sq = Array(2) { FloatArray(2) }
}

/** `EncStateVar_t`: encoder.c / util.c / bitstream.c / reservoir.c state. */
class EncStateVar_t {
    // newmdct.c
    val sb_sample = Array(2) { Array(2) { Array(18) { FloatArray(SBLIMIT) } } }
    val amp_filter = FloatArray(32)

    // util.c (resampling)
    val itime = DoubleArray(2)
    val inbuf_old = Array(2) { FloatArray(0) }
    val blackfilt = Array(2 * BPC + 1) { FloatArray(0) }

    val pefirbuf = FloatArray(19)

    // padding
    var frac_SpF = 0
    var slot_lag = 0

    // bitstream.c
    val headerWriteTiming = IntArray(MAX_HEADER_BUF)
    val headerPtr = IntArray(MAX_HEADER_BUF)
    val headerBuf = Array(MAX_HEADER_BUF) { ByteArray(MAX_HEADER_LEN) }
    var h_ptr = 0
    var w_ptr = 0
    var ancillary_flag = 0

    // reservoir.c
    var ResvSize = 0
    var ResvMax = 0

    var in_buffer_nsamples = 0
    var in_buffer_0: FloatArray = FloatArray(0)
    var in_buffer_1: FloatArray = FloatArray(0)

    val mfbuf = Array(2) { FloatArray(MFSIZE) }
    var mf_samples_to_encode = 0
    var mf_size = 0
}

/** `EncResult_t` */
class EncResult_t {
    // statistics; bookkeeping only, never read back by the encoder
    val bitrate_channelmode_hist = Array(16) { IntArray(4 + 1) }
    val bitrate_blocktype_hist = Array(16) { IntArray(4 + 1 + 1) }

    var bitrate_index = 0
    var frame_number = 0
    var padding = 0
    var mode_ext = 0
    var encoder_delay = 0
    var encoder_padding = 0
}

/** `QntStateVar_t` */
class QntStateVar_t {
    val longfact = FloatArray(SBMAX_l)
    val shortfact = FloatArray(SBMAX_s)
    var masking_lower: FLOAT = 0.0f
    var mask_adjust: FLOAT = 0.0f
    var mask_adjust_short: FLOAT = 0.0f
    val OldValue = IntArray(2)
    val CurrentStep = IntArray(2)
    val pseudohalf = IntArray(SFBMAX)
    var pseudohalfMask: Long = 0L
    var sfb21_extra = 0
    var substep_shaping = 0
    val bv_scf = IntArray(576) // C: char

    // Bit-exact 1-entry cache for pow(10.0, db * 0.1).toFloat()
    var cachedMaskDbValid = false
    var cachedMaskDbBits = 0
    var cachedMaskLower: FLOAT = 0.0f
}

/** `RpgStateVar_t` */
class RpgStateVar_t {
    var rgdata: ReplayGainData? = null
}

/** `RpgResult_t` */
class RpgResult_t {
    var noclipScale: FLOAT = 0.0f
    var PeakSample: sample_t = 0.0f
    var RadioGain = 0
    var noclipGainChange = 0
}

/** `struct id3tag_spec` -- only the parts an encoder run needs. */
class Id3TagSpec {
    var flags: UInt = 0u
    var year = 0
    var title: String? = null
    var artist: String? = null
    var album: String? = null
    var comment: String? = null
    var track_id3v1 = 0
    var genre_id3v1 = 255
    var albumart: ByteArray? = null
    var albumart_size: UInt = 0u
    var padding_size: UInt = 128u
    var albumart_mimetype = 0
    val language = CharArray(4)
}

/**
 * `SessionConfig_t`: the flattened, validated copy of the user settings that
 * the encoder actually reads while running.
 */
class SessionConfig {
    var version = 0 // 0 = MPEG-2/2.5, 1 = MPEG-1
    var samplerate_index = 0
    var sideinfo_len = 0

    var noise_shaping = 0
    var subblock_gain = 0
    var use_best_huffman = 0
    var noise_shaping_amp = 0
    var noise_shaping_stop = 0
    var full_outer_loop = 0

    var lowpassfreq = 0
    var highpassfreq = 0
    var samplerate_in = 0
    var samplerate_out = 0
    var channels_in = 0
    var channels_out = 0
    var mode_gr = 0
    var force_ms = 0

    var quant_comp = 0
    var quant_comp_short = 0

    var use_temporal_masking_effect = 0
    var use_safe_joint_stereo = 0

    var preset = 0

    var vbr = 0
    var vbr_avg_bitrate_kbps = 0
    var vbr_min_bitrate_index = 0
    var vbr_max_bitrate_index = 0
    var avg_bitrate = 0
    var enforce_min_bitrate = 0

    var findReplayGain = 0
    var findPeakSample = 0
    var decode_on_the_fly = 0
    var analysis = 0
    var disable_reservoir = 0
    var buffer_constraint = 0
    var free_format = 0
    var write_lame_tag = 0

    var error_protection = 0
    var copyright = 0
    var original = 0
    var extension = 0
    var emphasis = 0

    var mode = 0
    var short_blocks = 0

    var interChRatio = 0.0f
    var msfix = 0.0f
    var ATH_offset_db = 0.0f
    var ATH_offset_factor = 0.0f
    var ATHcurve = 0.0f
    var ATHtype = 0
    var ATHonly = 0
    var ATHshort = 0
    var noATH = 0
    var ATHfixpoint = 0.0f

    var adjust_alto_db = 0.0f
    var adjust_bass_db = 0.0f
    var adjust_treble_db = 0.0f
    var adjust_sfb21_db = 0.0f

    var compression_ratio = 0.0f

    var lowpass1: FLOAT = 0.0f
    var lowpass2: FLOAT = 0.0f
    var highpass1: FLOAT = 0.0f
    var highpass2: FLOAT = 0.0f

    val pcm_transform = Array(2) { FloatArray(2) }

    var minval: FLOAT = 0.0f
}

/** CPU feature flags -- informational only in the port. */
class CpuFeatures {
    var MMX = 0
    var AMD_3DNow = 0
    var SSE = 0
    var SSE2 = 0
}

/**
 * `lame_internal_flags`: all mutable encoder state.
 *
 * The C version also carries function pointers (`choose_table`, `fft_fht`,
 * `init_xrpow_core`) that get swapped for optimised variants; here they are
 * Kotlin function values initialised to the portable implementations.
 */
class LameInternalFlags {
    var class_id: ULong = 0uL

    var lame_init_params_successful = 0
    var lame_encode_frame_init = 0
    var iteration_init_init = 0
    var fill_buffer_resample_init = 0

    val cfg = SessionConfig()

    val bs = BitStreamStruc()
    val l3_side = III_side_info_t()
    val scalefac_band = ScalefacStruct()

    val sv_psy = PsyStateVar_t()
    val ov_psy = PsyResult_t()
    val sv_enc = EncStateVar_t()
    val ov_enc = EncResult_t()
    val sv_qnt = QntStateVar_t()
    val sv_rpg = RpgStateVar_t()
    val ov_rpg = RpgResult_t()

    val tag_spec = Id3TagSpec()
    var nMusicCRC: Int = 0

    val CPU_features = CpuFeatures()

    val VBR_seek_table = VBRSeekInfo()

    var ATH: ATH_t? = null
    var cd_psy: PsyConst_t? = null

    // per-instance report callbacks copied from gfp.report in lame_init_params()
    var report_msg: LameReportFunction? = null
    var report_dbg: LameReportFunction? = null
    var report_err: LameReportFunction? = null

    // function pointers from takehiro.c / fft.c / quantize.c
    var choose_table: ((IntArray, Int, Int, IntArray) -> Int)? = null
    var fft_fht: ((FloatArray, Int) -> Unit)? = null
    var init_xrpow_core: ((GrInfo, FloatArray, Int, FloatArray) -> Unit)? = null

    // Reusable per-encoder scratch buffers (eliminates per-frame/per-granule GC churn)
    internal val scratch = EncoderScratch()
}

/**
 * Reusable scratch buffers owned by a single [LameInternalFlags] instance.
 * Mirrors C stack-allocated arrays so the hot paths allocate zero heap memory.
 */
internal class EncoderScratch {
    // LameApi.kt
    val inOffset = IntArray(2)
    val nIn = IntArray(1)
    val nOut = IntArray(1)
    val inBuffers = arrayOf(FloatArray(0), FloatArray(0))

    // Encoder.kt
    val maskingLR = Array(2) { Array(2) { III_psy_ratio() } }
    val maskingMS = Array(2) { Array(2) { III_psy_ratio() } }
    val encInbuf = arrayOf(FloatArray(0), FloatArray(0))
    val encInbufOff = IntArray(2)
    val totEner = Array(2) { FloatArray(4) }
    val msEnerRatio = FloatArray(2)
    val pe = Array(2) { FloatArray(2) }
    val peMS = Array(2) { FloatArray(2) }
    val blocktype = IntArray(2)
    val psyBufp = arrayOf(FloatArray(1024), FloatArray(1024))

    // PsyModel.kt
    val psyLastThm = Array(4) { III_psy_xmin() }
    val psyWsampL = Array(2) { FloatArray(BLKSIZE) }
    val psyWsampS = Array(2) { Array(3) { FloatArray(BLKSIZE_s) } }
    val psyFftEnergy = FloatArray(HBLKSIZE)
    val psyFftEnergyS = Array(3) { FloatArray(HBLKSIZE_s) }
    val psyEb = Array(4) { FloatArray(CBANDS) }
    val psyThr = Array(4) { FloatArray(CBANDS) }
    val psySubShortFactor = Array(4) { FloatArray(3) }
    val psyNsAttacks = Array(4) { IntArray(4) }
    val psyUseLongBlock = IntArray(2)
    val psyNsHpfSmpl = Array(2) { FloatArray(576) }
    val psyAttackIntensity = FloatArray(12)
    val psyEnSubshort = FloatArray(12)
    val psyEnShort = FloatArray(4)
    val psyMax = FloatArray(CBANDS)
    val psyAvg = FloatArray(CBANDS)
    val psyMaskIdxL = IntArray(CBANDS + 2)
    val psyMaskIdxS = IntArray(CBANDS + 2)
    val psyMaskIdxPref = IntArray(CBANDS + 1)
    val psyMaskTabVal = FloatArray(CBANDS)
    val psyEnn = FloatArray(SBMAX_s)
    val psyThm = FloatArray(SBMAX_s)

    // NewMdct.kt
    val mdctWork = FloatArray(18)

    // Quantize.kt & QuantizePvt.kt
    val qntIxwork = FloatArray(576)
    val qntCodInfoW = GrInfo()
    val qntSaveXrpow = FloatArray(576)
    val qntDistort = FloatArray(SFBMAX)
    val qntBestNoiseInfo = CalcNoiseResult()
    val qntNoiseInfo = CalcNoiseResult()
    val qntPrevNoise = CalcNoiseData()
    val qntTruncDistort = FloatArray(SFBMAX)
    val qntTruncDummy = CalcNoiseResult()
    val qntL3Xmin1 = FloatArray(SFBMAX)
    val qntXrpow1 = FloatArray(576)
    val qntTargBits1 = IntArray(2)
    val qntTargBits2 = Array(2) { IntArray(2) }
    val qntTargBitsTmp = Array(2) { IntArray(2) }
    val qntMeanBits = IntArray(1)
    val qntBpf = IntArray(1)
    val qntResvTbits = IntArray(1)
    val qntResvExtra = IntArray(1)
    val qntAddBits = IntArray(2)
    val qntVbrL3Xmin = Array(2) { Array(2) { FloatArray(SFBMAX) } }
    val qntVbrXrpow = Array(2) { Array(2) { FloatArray(576) } }
    val qntVbrFrameBits = IntArray(16)
    val qntVbrMinBits = Array(2) { IntArray(2) }
    val qntVbrMaxBits = Array(2) { IntArray(2) }
    val qntVbrBands = Array(2) { IntArray(2) }
    val qntVbrPad = IntArray(1)
    val qntVbrBstCodInfo = GrInfo()
    val qntVbrBstXrpow = FloatArray(576)

    // Takehiro.kt
    val bhdR01Bits = IntArray(7 + 15 + 1)
    val bhdR01Div = IntArray(7 + 15 + 1)
    val bhdR0Tbl = IntArray(7 + 15 + 1)
    val bhdR1Tbl = IntArray(7 + 15 + 1)
    val bhdBandMax = IntArray(SBMAX_l + 1)
    val bhdPrefT1 = IntArray(SBMAX_l + 1)
    val bhdPrefT23 = IntArray(SBMAX_l + 1)
    val bhdPrefT56 = IntArray(SBMAX_l + 1)
    val bhdPrefT789 = LongArray(SBMAX_l + 1)
    val bhdPrefT101112 = LongArray(SBMAX_l + 1)
    val bhdPrefT131415 = LongArray(SBMAX_l + 1)
    val bhdPrefEscBase = IntArray(SBMAX_l + 1)
    val bhdPrefEscCnt = IntArray(SBMAX_l + 1)
    val bhdBuiltMask = IntArray(1)

    // VbrQuantize.kt (generation-stamped CalcNoiseCache: O(1) reset per SFB!)
    var vbrNoiseCacheGen = 0
    val vbrNoiseCacheStamp = IntArray(256)
    val vbrZeroBad = IntArray(1)
    val vbrAlgos: Array<Array<Algo?>> = Array(2) { arrayOfNulls(2) }
    val vbrSfwork = Array(2) { Array(2) { IntArray(SFBMAX) } }
    val vbrSfmin = Array(2) { Array(2) { IntArray(SFBMAX) } }
    val vbrMaxNbitsCh = Array(2) { IntArray(2) }
    val vbrMaxNbitsGr = IntArray(2)
    val vbrUseNbitsCh = Array(2) { IntArray(2) }
    val vbrUseNbitsGr = IntArray(2)
    val vbrSfTemp = IntArray(SFBMAX)
    val vbrWrk = IntArray(SFBMAX)
    val vbrF = IntArray(2)

    // BitStream.kt
    val bsNbytes = IntArray(1)
}


// ---------------------------------------------------------------------------
// quantize_pvt.h: noise measurement bookkeeping
// ---------------------------------------------------------------------------

/** `calc_noise_result`: cost of the current quantisation. */
class CalcNoiseResult {
    var over_noise: FLOAT = 0.0f
    var tot_noise: FLOAT = 0.0f
    var max_noise: FLOAT = 0.0f
    var over_count = 0
    var over_SSD = 0
    var bits = 0
}

/** `calc_noise_data`: lets the next trial re-use previously computed values. */
class CalcNoiseData {
    var global_gain = 0
    var sfb_count1 = 0
    val step = IntArray(39)
    val noise = FloatArray(39)
    val noise_log = FloatArray(39)
}

