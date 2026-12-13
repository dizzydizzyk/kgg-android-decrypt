package lame

/*
 * Numeric and structural constants, transcribed from:
 *   util.h, encoder.h, l3side.h, bitstream.h, quantize_pvt.h, lame.h
 *
 * Names follow the C macros so the port stays auditable against the original.
 */

const val PI = 3.14159265358979323846
const val LOG2 = 0.69314718055994530942
const val LOG10 = 2.30258509299404568402
const val SQRT2 = 1.41421356237309504880

/** util.h: log/log10 approximations based on fast_log2(). */
const val LOG2_OVER_LOG10 = LOG2 / LOG10

const val CRC16_POLYNOMIAL = 0x8005

const val MAX_BITS_PER_CHANNEL = 4095
const val MAX_BITS_PER_GRANULE = 7680

// encoder.h ---------------------------------------------------------------
const val ENCDELAY = 576
const val POSTDELAY = 1152
const val MDCTDELAY = 48
const val FFTOFFSET = 224 + MDCTDELAY
const val DECDELAY = 528

const val SBLIMIT = 32
const val CBANDS = 64
const val SBPSY_l = 21
const val SBPSY_s = 12
const val SBMAX_l = 22
const val SBMAX_s = 13
const val PSFB21 = 6
const val PSFB12 = 6

const val BLKSIZE = 1024
const val HBLKSIZE = BLKSIZE / 2 + 1
const val BLKSIZE_s = 256
const val HBLKSIZE_s = BLKSIZE_s / 2 + 1

const val NORM_TYPE = 0
const val START_TYPE = 1
const val SHORT_TYPE = 2
const val STOP_TYPE = 3

// l3side.h ---------------------------------------------------------------
const val SFBMAX = SBMAX_s * 3

// quantize_pvt.h ---------------------------------------------------------
const val IXMAX_VAL = 8206
const val PRECALC_SIZE = IXMAX_VAL + 2
const val Q_MAX = 256 + 1
const val Q_MAX2 = 116

// util.h / encoder state --------------------------------------------------
const val BPC = 320
const val MAX_HEADER_BUF = 256
const val MAX_HEADER_LEN = 40
const val MFSIZE = 3 * 1152 + ENCDELAY - MDCTDELAY

/** lame.h: maximum size of an MP3 frame buffer. */
const val LAME_MAXALBUMART = 128 * 1024
const val LAME_MAXMP3BUFFER = 16384 + LAME_MAXALBUMART

// bitstream.h
const val BUFFER_SIZE = LAME_MAXMP3BUFFER

// MPEG channel modes (encoder.h: enum MPEGChannelMode)
const val MPG_MD_LR_LR = 0
const val MPG_MD_LR_I = 1
const val MPG_MD_MS_LR = 2
const val MPG_MD_MS_I = 3

// Public enums (lame.h) ---------------------------------------------------
const val MPEG_MODE_STEREO = 0
const val MPEG_MODE_JOINT_STEREO = 1
const val MPEG_MODE_DUAL_CHANNEL = 2
const val MPEG_MODE_MONO = 3
const val MPEG_MODE_NOT_SET = 4
/** lame.h: enum MPEG_mode_e: MAX_INDICATOR (sanity check bound of lame_set_mode()). */
const val MPEG_MODE_MAX_INDICATOR = 5

// lame.h: enum vbr_mode_e -- note vbr_abr sits *between* vbr_rh and vbr_mtrh
const val VBR_OFF = 0
const val VBR_MT = 1
const val VBR_RH = 2
const val VBR_ABR = 3
const val VBR_MTRH = 4
const val VBR_MAX_INDICATOR = 5
const val VBR_DEFAULT = VBR_MTRH

const val SHORT_BLOCK_NOT_SET = -1
const val SHORT_BLOCK_ALLOWED = 0
const val SHORT_BLOCK_COUPLED = 1
const val SHORT_BLOCK_DISPENSED = 2
const val SHORT_BLOCK_FORCED = 3


// gain_analysis.h (ReplayGain) ------------------------------------------
const val PINK_REF = 64.82
const val YULE_ORDER = 10
const val BUTTER_ORDER = 2
const val RMS_PERCENTILE = 0.95
const val MAX_SAMP_FREQ = 48000L
const val RMS_WINDOW_TIME_NUMERATOR = 1L
const val RMS_WINDOW_TIME_DENOMINATOR = 20L
const val STEPS_PER_DB = 100
const val MAX_DB = 120
const val MAX_ORDER = YULE_ORDER
// (48000 * 1) / 20 + 1
const val MAX_SAMPLES_PER_WINDOW = 2401


// lame.h: enum buffer_constraint
const val MDB_DEFAULT = 0
const val MDB_STRICT_ISO = 1
const val MDB_MAXIMUM = 2

// <float.h> / <math.h> constants used verbatim by the C sources
const val DBL_EPSILON = 2.2204460492503131e-016

// util.h ------------------------------------------------------------------
/** util.h: `#define LAME_ID 0xFFF88E3B` -- the class_id validity token. */
const val LAME_ID: UInt = 0xFFF88E3Bu

/** util.h: `MAX_U_32_NUM` (UINT_MAX on LP64 only for `unsigned int`, always 32 bit). */
const val MAX_U_32_NUM: UInt = 0xFFFFFFFFu

// lame.h: enum preset_mode_e -- legacy `--preset` names and the -V scale -----
// "values from 8 to 320 should be reserved for abr bitrates"
const val ABR_8 = 8
const val ABR_320 = 320

const val V9 = 410
const val VBR_10 = 410
const val V8 = 420
const val VBR_20 = 420
const val V7 = 430
const val VBR_30 = 430
const val V6 = 440
const val VBR_40 = 440
const val V5 = 450
const val VBR_50 = 450
const val V4 = 460
const val VBR_60 = 460
const val V3 = 470
const val VBR_70 = 470
const val V2 = 480
const val VBR_80 = 480
const val V1 = 490
const val VBR_90 = 490
const val V0 = 500
const val VBR_100 = 500

// still there for compatibility
const val R3MIX = 1000
const val STANDARD = 1001
const val EXTREME = 1002
const val INSANE = 1003
const val STANDARD_FAST = 1004
const val EXTREME_FAST = 1005
const val MEDIUM = 1006
const val MEDIUM_FAST = 1007

// lame.h: enum asm_optimizations_e
const val MMX = 1
const val AMD_3DNOW = 2
const val SSE = 3

// lame.h: enum Padding_type_e
const val PAD_NO = 0
const val PAD_ALL = 1
const val PAD_ADJUST = 2
const val PAD_MAX_INDICATOR = 3

// lame.h: enum lame_errorcodes_t (only the one set_get.c returns)
const val LAME_GENERICERROR = -1
