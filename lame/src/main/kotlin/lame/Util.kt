package lame

import kotlin.math.abs

/*
 * util.c -- utility library: ATH formulas, bitrate/frequency mapping,
 * resampling and the fast log approximation.
 *
 * Ported 1:1 from LAME 3.100 libmp3lame/util.c.  Every arithmetic expression
 * keeps the C types: `Min`/`Max` on FLOAT stay Float, double subexpressions
 * stay Double, and results are narrowed exactly where C narrows them.
 */

fun FABS(a: Float): Float = abs(a)

fun Min(a: Int, b: Int): Int = if (a < b) a else b
fun Max(a: Int, b: Int): Int = if (a > b) a else b
fun Min(a: Float, b: Float): Float = if (a < b) a else b
fun Max(a: Float, b: Float): Float = if (a > b) a else b
fun Min(a: Double, b: Double): Double = if (a < b) a else b
fun Max(a: Double, b: Double): Double = if (a > b) a else b

// ---------------------------------------------------------------------------
// ATH (absolute threshold of hearing) formulas
// ---------------------------------------------------------------------------

/**
 * util.c: ATHformula_GB()
 *
 * The double subexpressions come from the double literals in the C source
 * (`3.640 * pow(f, -0.8)` etc.); `ath` itself is FLOAT, so the result is
 * narrowed exactly like C narrows it.
 */
internal fun ATHformula_GB(fIn: FLOAT, value: FLOAT, f_min: FLOAT, f_max: FLOAT): FLOAT {
    var f = fIn
    // the following hack allows to ask for the lowest value
    if (f.toDouble() < -0.3) f = 3410.0f

    f /= 1000.0f // convert to kHz
    f = Max(f_min, f)
    f = Min(f_max, f)

    val ath: FLOAT = (3.640 * pow(f.toDouble(), -0.8) -
        6.800 * exp(-0.6 * pow(f.toDouble() - 3.4, 2.0)) +
        6.000 * exp(-0.15 * pow(f.toDouble() - 8.7, 2.0)) +
        (0.6 + 0.04 * value) * 0.001 * pow(f.toDouble(), 4.0)).toFloat()
    return ath
}

/** util.c: ATHformula() */
fun ATHformula(cfg: SessionConfig, f: FLOAT): FLOAT =
    when (cfg.ATHtype) {
        0 -> ATHformula_GB(f, 9.0f, 0.1f, 24.0f)
        1 -> ATHformula_GB(f, -1.0f, 0.1f, 24.0f) // over sensitive
        2 -> ATHformula_GB(f, 0.0f, 0.1f, 24.0f)
        3 -> ATHformula_GB(f, 1.0f, 0.1f, 24.0f) + 6.0f // Roel's modification
        4 -> ATHformula_GB(f, cfg.ATHcurve, 0.1f, 24.0f)
        5 -> ATHformula_GB(f, cfg.ATHcurve, 3.41f, 16.1f)
        else -> ATHformula_GB(f, 0.0f, 0.1f, 24.0f)
    }

/** util.c: freq2bark() -- input Hz, output barks. */
fun freq2bark(freqIn: FLOAT): FLOAT {
    var freq = freqIn
    if (freq < 0) freq = 0.0f
    // C: freq = freq * 0.001;  (0.001 is a double literal, then narrowed)
    freq = (freq * 0.001).toFloat()
    // C: 13.0 * atan(.76 * freq) + 3.5 * atan(freq * freq / (7.5 * 7.5))
    //    the square is a *float* multiply, the division by (7.5*7.5) is double
    return (13.0 * atan(0.76 * freq.toDouble()) +
        3.5 * atan((freq * freq).toDouble() / (7.5 * 7.5))).toFloat()
}

// ---------------------------------------------------------------------------
// bitrate / sample rate mapping
// ---------------------------------------------------------------------------

/** util.c: FindNearestBitrate() */
fun FindNearestBitrate(bRate: Int, versionIn: Int, samplerate: Int): Int {
    var version = versionIn
    if (samplerate < 16000) version = 2

    var bitrate = bitrate_table[version][1]

    for (i in 2..14) {
        if (bitrate_table[version][i] > 0) {
            if (abs(bitrate_table[version][i] - bRate) < abs(bitrate - bRate))
                bitrate = bitrate_table[version][i]
        }
    }
    return bitrate
}

private val FULL_BITRATE_TABLE = intArrayOf(
    8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320
)

/** util.c: nearestBitrateFullIndex() */
fun nearestBitrateFullIndex(bitrate: Int): Int {
    val full_bitrate_table = FULL_BITRATE_TABLE

    var lower_range = 0
    var lower_range_kbps = 0
    var upper_range = 0
    var upper_range_kbps = 0

    upper_range_kbps = full_bitrate_table[16]
    upper_range = 16
    lower_range_kbps = full_bitrate_table[16]
    lower_range = 16

    for (b in 0 until 16) {
        if (Max(bitrate, full_bitrate_table[b + 1]) != bitrate) {
            upper_range_kbps = full_bitrate_table[b + 1]
            upper_range = b + 1
            lower_range_kbps = full_bitrate_table[b]
            lower_range = b
            break
        }
    }

    if ((upper_range_kbps - bitrate) > (bitrate - lower_range_kbps)) return lower_range
    return upper_range
}

/** util.c: map2MP3Frequency() */
fun map2MP3Frequency(freq: Int): Int {
    if (freq <= 8000) return 8000
    if (freq <= 11025) return 11025
    if (freq <= 12000) return 12000
    if (freq <= 16000) return 16000
    if (freq <= 22050) return 22050
    if (freq <= 24000) return 24000
    if (freq <= 32000) return 32000
    if (freq <= 44100) return 44100
    return 48000
}

/** util.c: BitrateIndex() */
fun BitrateIndex(bRate: Int, versionIn: Int, samplerate: Int): Int {
    var version = versionIn
    if (samplerate < 16000) version = 2
    for (i in 0..14) {
        if (bitrate_table[version][i] > 0 && bitrate_table[version][i] == bRate) return i
    }
    return -1
}

/** util.c: SmpFrqIndex() -- `version` is an out-parameter in C. */
fun SmpFrqIndex(sample_freq: Int, version: IntArray): Int {
    when (sample_freq) {
        44100 -> { version[0] = 1; return 0 }
        48000 -> { version[0] = 1; return 1 }
        32000 -> { version[0] = 1; return 2 }
        22050 -> { version[0] = 0; return 0 }
        24000 -> { version[0] = 0; return 1 }
        16000 -> { version[0] = 0; return 2 }
        11025 -> { version[0] = 0; return 0 }
        12000 -> { version[0] = 0; return 1 }
        8000 -> { version[0] = 0; return 2 }
        else -> { version[0] = 0; return -1 }
    }
}

// ---------------------------------------------------------------------------
// resampling (FIR with blackman window)
// ---------------------------------------------------------------------------

/** util.c: blackman() */
private fun blackman(xIn: FLOAT, fcn: FLOAT, l: Int): FLOAT {
    var x = xIn
    val wcn: FLOAT = (PI * fcn).toFloat()

    x /= l.toFloat()
    if (x < 0) x = 0.0f
    if (x > 1) x = 1.0f
    val x2 = x - 0.5f

    val bkwn: FLOAT = (0.42 - 0.5 * ucrtCos(2.0 * x * PI) + 0.08 * ucrtCos(4.0 * x * PI)).toFloat()
    return if (abs(x2.toDouble()) < 1e-9) {
        // C: `return wcn / PI;` -- FLOAT divided by the double PI, narrowed on return
        (wcn.toDouble() / PI).toFloat()
    } else {
        // C: `sin(l * wcn * x2)` -- `l * wcn` is int*FLOAT, so the argument is
        // rounded to FLOAT before being widened to double for sin().
        val sinArg = (l * wcn) * x2
        (bkwn * ucrtSin(sinArg.toDouble()) /
            (PI * l.toDouble() * x2.toDouble())).toFloat()
    }
}

/** util.c: gcd() */
private fun gcd(i: Int, j: Int): Int = if (j != 0) gcd(j, i % j) else i

/** util.c: fill_buffer_resample() */
private fun fill_buffer_resample(
    gfc: LameInternalFlags,
    outbuf: FloatArray,
    outOffset: Int,
    desired_len: Int,
    inbuf: FloatArray,
    inbufOff: Int,
    len: Int,
    num_used: IntArray,
    ch: Int,
): Int {
    val cfg = gfc.cfg
    val esv = gfc.sv_enc
    val resample_ratio = cfg.samplerate_in.toDouble() / cfg.samplerate_out.toDouble()
    val BLACKSIZE: Int
    var offset: FLOAT
    var xvalue: FLOAT
    var j = 0
    val filter_l: Int
    var fcn: FLOAT

    var bpc = cfg.samplerate_out / gcd(cfg.samplerate_out, cfg.samplerate_in)
    if (bpc > BPC) bpc = BPC

    val intratio = if (abs(resample_ratio - floor(0.5 + resample_ratio)) < FLT_EPSILON) 1 else 0
    fcn = (1.00 / resample_ratio).toFloat()
    if (fcn > 1.00f) fcn = 1.00f
    var filterLen = 31 // must be odd
    filterLen += intratio // unless resample_ratio=int, it must be even
    filter_l = filterLen

    BLACKSIZE = filter_l + 1 // size of data needed for FIR

    if (gfc.fill_buffer_resample_init == 0) {
        esv.inbuf_old[0] = FloatArray(BLACKSIZE)
        esv.inbuf_old[1] = FloatArray(BLACKSIZE)
        for (i in 0..2 * bpc) esv.blackfilt[i] = FloatArray(BLACKSIZE)

        esv.itime[0] = 0.0
        esv.itime[1] = 0.0

        // precompute blackman filter coefficients
        for (j0 in 0..2 * bpc) {
            var sum: FLOAT = 0.0f
            offset = ((j0 - bpc).toDouble() / (2.0 * bpc)).toFloat()
            for (i in 0..filter_l) {
                val v = blackman((i - offset), fcn, filter_l)
                esv.blackfilt[j0][i] = v
                sum += v
            }
            for (i in 0..filter_l) esv.blackfilt[j0][i] /= sum
        }
        if (DumpHook.enabled) {
            DumpHook.onBlackfilt?.let { cb ->
                val n = (2 * bpc + 1) * BLACKSIZE
                val bits = IntArray(n)
                for (jj in 0..2 * bpc) {
                    for (ii in 0 until BLACKSIZE) {
                        bits[jj * BLACKSIZE + ii] = esv.blackfilt[jj][ii].toRawBits()
                    }
                }
                cb(bpc, filter_l, bits)
            }
        }
        gfc.fill_buffer_resample_init = 1
    }

    val inbuf_old = esv.inbuf_old[ch]
    val blackfilt = esv.blackfilt
    val halfFilter = filter_l / 2
    val filterOddHalf = 0.5 * (filter_l % 2)
    val itimeCh = esv.itime[ch]

    // time of j'th element in inbuf = itime + j/ifreq;
    // time of k'th element in outbuf   =  j/ofreq
    var k = 0
    while (k < desired_len) {
        val time0 = k * resample_ratio // time of k'th output sample

        j = floor(time0 - itimeCh).toInt()

        // check if we need more input data
        if ((filter_l + j - halfFilter) >= len) break

        // blackman filter, by default window centered at j+.5(filter_l%2)
        // but we want a window centered at time0
        offset = (time0 - itimeCh - (j + filterOddHalf)).toFloat()

        // find the closest precomputed window for this offset
        val joff = floor((offset * 2 * bpc) + bpc + 0.5).toInt()
        val bf = blackfilt[joff]
        val jBase = j - halfFilter

        xvalue = 0.0f
        for (i in 0..filter_l) {
            val j2 = i + jBase
            val y: sample_t = if (j2 < 0) inbuf_old[BLACKSIZE + j2] else inbuf[inbufOff + j2]
            xvalue += y * bf[i]
        }
        outbuf[outOffset + k] = xvalue
        k++
    }

    // k = number of samples added to outbuf
    val used = Min(len, filter_l + j - halfFilter)
    num_used[0] = used

    // adjust the input time counter
    esv.itime[ch] = itimeCh + (used - k * resample_ratio)

    // save the last BLACKSIZE samples into the inbuf_old buffer
    if (used >= BLACKSIZE) {
        inbuf.copyInto(inbuf_old, 0, inbufOff + used - BLACKSIZE, inbufOff + used)
    } else {
        val n_shift = BLACKSIZE - used
        inbuf_old.copyInto(inbuf_old, 0, used, used + n_shift)
        inbuf.copyInto(inbuf_old, n_shift, inbufOff, inbufOff + used)
    }
    return k // number of samples created at the new samplerate
}

/** util.c: isResamplingNecessary() */
fun isResamplingNecessary(cfg: SessionConfig): Int {
    val l = (cfg.samplerate_out * 0.9995f).toInt()
    val h = (cfg.samplerate_out * 1.0005f).toInt()
    return if ((cfg.samplerate_in < l) || (h < cfg.samplerate_in)) 1 else 0
}

/** util.c: fill_buffer() */
fun fill_buffer(
    gfc: LameInternalFlags,
    mfbuf: Array<FloatArray>,
    in_buffer: Array<FloatArray>,
    inOff: IntArray,
    nsamples: Int,
    n_in: IntArray,
    n_out: IntArray,
) {
    val cfg = gfc.cfg
    val mf_size = gfc.sv_enc.mf_size
    val framesize = 576 * cfg.mode_gr
    val nch = cfg.channels_out
    var nout = 0
    var ch = 0

    if (isResamplingNecessary(cfg) != 0) {
        do {
            nout = fill_buffer_resample(gfc, mfbuf[ch], mf_size, framesize,
                in_buffer[ch], inOff[ch], nsamples, n_in, ch)
        } while (++ch < nch)
        n_out[0] = nout
    } else {
        nout = Min(framesize, nsamples)
        do {
            in_buffer[ch].copyInto(mfbuf[ch], mf_size, inOff[ch], inOff[ch] + nout)
        } while (++ch < nch)
        n_out[0] = nout
        n_in[0] = nout
    }
}

// ---------------------------------------------------------------------------
// fast log approximation (USE_FAST_LOG)
// ---------------------------------------------------------------------------

private const val LOG2_SIZE = 512
private const val LOG2_SIZE_L2 = 9

/**
 * util.c: init_log_table()
 *
 * The table itself is embedded from the C build (FloatTables.kt); nothing to
 * compute here.
 */
fun init_log_table() {
}

/** util.c: fast_log2() */
fun fast_log2(x: FLOAT): ieee754_float32_t {
    val fi = x.toRawBits()
    val mantisse = fi and 0x7fffff
    var log2val: FLOAT = (((fi shr 23) and 0xFF) - 0x7f).toFloat()
    var partial: FLOAT = (mantisse and ((1 shl (23 - LOG2_SIZE_L2)) - 1)).toFloat()
    partial *= 1.0f / (1 shl (23 - LOG2_SIZE_L2)).toFloat()

    val idx = mantisse shr (23 - LOG2_SIZE_L2)
    // log2val += log_table[mantisse]; without interpolation the results are not good
    log2val += log_table[idx] * (1.0f - partial) + log_table[idx + 1] * partial

    return log2val
}

/**
 * Util macros: FAST_LOG10 / FAST_LOG / FAST_LOG10_X / FAST_LOG_X
 *
 * In C these expand to `fast_log2(x) * (LOG2/LOG10)`; `LOG2`/`LOG10` are double
 * literals, so the macro result is *double* and each use site narrows.  Keeping
 * them as Double here is required for byte-identical behaviour.
 */
fun FAST_LOG10(x: FLOAT): Double = fast_log2(x) * (LOG2 / LOG10)
fun FAST_LOG(x: FLOAT): Double = fast_log2(x) * LOG2
fun FAST_LOG10_X(x: FLOAT, y: FLOAT): Double = fast_log2(x) * ((LOG2 / LOG10) * y)
fun FAST_LOG_X(x: FLOAT, y: FLOAT): Double = fast_log2(x) * (LOG2 * y)

// ---------------------------------------------------------------------------
// CPU feature reporting (informational)
// ---------------------------------------------------------------------------

/** util.c: has_SSE() -- the x64 reference build always reports 1. */
fun has_SSE(): Int = 1

/** util.c: has_SSE2() -- the x64 reference build always reports 1. */
fun has_SSE2(): Int = 1

fun has_MMX(): Int = 0
fun has_3DNow(): Int = 0





