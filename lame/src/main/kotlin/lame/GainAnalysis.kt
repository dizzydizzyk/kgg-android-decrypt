package lame

/*
 * gain_analysis.c -- ReplayGain analysis (Yule + Butterworth filtering of the
 * decoded signal, then a loudness histogram).
 *
 * Ported 1:1 from LAME 4.0 libmp3lame/gain_analysis.c.  LAME 4.0 enables
 * ReplayGain by default, so this is on the encode path: the computed title gain
 * ends up in the LAME tag (RadioGain), and a wrong value changes output bytes.
 *
 * C keeps `linpre`/`lstep`/... as pointers into the middle of their buffers;
 * here the same offsets are expressed as `MAX_ORDER + index`.
 */

const val GAIN_NOT_ENOUGH_SAMPLES = -24601
const val GAIN_ANALYSIS_ERROR = 0
const val GAIN_ANALYSIS_OK = 1
const val INIT_GAIN_ANALYSIS_ERROR = 0
const val INIT_GAIN_ANALYSIS_OK = 1

/** gain_analysis.c: filterYule() -- scalar shift registers + hoisted kernel constants. */
private fun filterYule(
    input: FloatArray,
    inOff: Int,
    output: FloatArray,
    outOff: Int,
    nSamplesIn: Int,
    kernel: FloatArray,
) {
    if (nSamplesIn <= 0) return
    val k0 = kernel[0]; val k1 = kernel[1]; val k2 = kernel[2]; val k3 = kernel[3]
    val k4 = kernel[4]; val k5 = kernel[5]; val k6 = kernel[6]; val k7 = kernel[7]
    val k8 = kernel[8]; val k9 = kernel[9]; val k10 = kernel[10]
    val k11 = kernel[11]; val k12 = kernel[12]; val k13 = kernel[13]; val k14 = kernel[14]
    val k15 = kernel[15]; val k16 = kernel[16]; val k17 = kernel[17]; val k18 = kernel[18]
    val k19 = kernel[19]; val k20 = kernel[20]

    var i0 = input[inOff - 10]; var i1 = input[inOff - 9]; var i2 = input[inOff - 8]
    var i3 = input[inOff - 7]; var i4 = input[inOff - 6]; var i5 = input[inOff - 5]
    var i6 = input[inOff - 4]; var i7 = input[inOff - 3]; var i8 = input[inOff - 2]
    var i9 = input[inOff - 1]

    var o0 = output[outOff - 10]; var o1 = output[outOff - 9]; var o2 = output[outOff - 8]
    var o3 = output[outOff - 7]; var o4 = output[outOff - 6]; var o5 = output[outOff - 5]
    var o6 = output[outOff - 4]; var o7 = output[outOff - 3]; var o8 = output[outOff - 2]
    var o9 = output[outOff - 1]

    var ip = inOff
    var op = outOff
    val ipEnd = inOff + nSamplesIn
    while (ip < ipEnd) {
        val i10 = input[ip]
        val s00 = i0 * k0 + i1 * k1 + i2 * k2 + i3 * k3
        val s01 = i4 * k4 + i5 * k5 + i6 * k6 + i7 * k7
        val yG = i8 * k8 + i9 * k9
        val yK = i10 * k10
        val s1 = s00 + s01 + yG + yK

        val x1 = o0 * k11 + o1 * k12
        val x5 = o2 * k13 + o3 * k14
        val x9 = o4 * k15 + o5 * k16
        val xD = o6 * k17 + o7 * k18
        val xH = o8 * k19 + o9 * k20
        val s2 = x1 + x5 + x9 + xD + xH

        val res = s1 - s2
        output[op] = res

        i0 = i1; i1 = i2; i2 = i3; i3 = i4; i4 = i5
        i5 = i6; i6 = i7; i7 = i8; i8 = i9; i9 = i10
        o0 = o1; o1 = o2; o2 = o3; o3 = o4; o4 = o5
        o5 = o6; o6 = o7; o7 = o8; o8 = o9; o9 = res

        op++
        ip++
    }
}

/** Stereo interleaved Yule filter: overlaps independent L/R IIR dependency chains. */
private fun filterYuleStereo(
    inL: FloatArray,
    inLOff: Int,
    inR: FloatArray,
    inROff: Int,
    outL: FloatArray,
    outR: FloatArray,
    outOff: Int,
    nSamplesIn: Int,
    kernel: FloatArray,
) {
    if (nSamplesIn <= 0) return
    val k0 = kernel[0]; val k1 = kernel[1]; val k2 = kernel[2]; val k3 = kernel[3]
    val k4 = kernel[4]; val k5 = kernel[5]; val k6 = kernel[6]; val k7 = kernel[7]
    val k8 = kernel[8]; val k9 = kernel[9]; val k10 = kernel[10]
    val k11 = kernel[11]; val k12 = kernel[12]; val k13 = kernel[13]; val k14 = kernel[14]
    val k15 = kernel[15]; val k16 = kernel[16]; val k17 = kernel[17]; val k18 = kernel[18]
    val k19 = kernel[19]; val k20 = kernel[20]

    var li0 = inL[inLOff - 10]; var li1 = inL[inLOff - 9]; var li2 = inL[inLOff - 8]
    var li3 = inL[inLOff - 7]; var li4 = inL[inLOff - 6]; var li5 = inL[inLOff - 5]
    var li6 = inL[inLOff - 4]; var li7 = inL[inLOff - 3]; var li8 = inL[inLOff - 2]
    var li9 = inL[inLOff - 1]

    var lo0 = outL[outOff - 10]; var lo1 = outL[outOff - 9]; var lo2 = outL[outOff - 8]
    var lo3 = outL[outOff - 7]; var lo4 = outL[outOff - 6]; var lo5 = outL[outOff - 5]
    var lo6 = outL[outOff - 4]; var lo7 = outL[outOff - 3]; var lo8 = outL[outOff - 2]
    var lo9 = outL[outOff - 1]

    var ri0 = inR[inROff - 10]; var ri1 = inR[inROff - 9]; var ri2 = inR[inROff - 8]
    var ri3 = inR[inROff - 7]; var ri4 = inR[inROff - 6]; var ri5 = inR[inROff - 5]
    var ri6 = inR[inROff - 4]; var ri7 = inR[inROff - 3]; var ri8 = inR[inROff - 2]
    var ri9 = inR[inROff - 1]

    var ro0 = outR[outOff - 10]; var ro1 = outR[outOff - 9]; var ro2 = outR[outOff - 8]
    var ro3 = outR[outOff - 7]; var ro4 = outR[outOff - 6]; var ro5 = outR[outOff - 5]
    var ro6 = outR[outOff - 4]; var ro7 = outR[outOff - 3]; var ro8 = outR[outOff - 2]
    var ro9 = outR[outOff - 1]

    var ipL = inLOff
    var ipR = inROff
    var op = outOff
    val opEnd = outOff + nSamplesIn
    while (op < opEnd) {
        val li10 = inL[ipL]
        val ri10 = inR[ipR]

        val ls00 = li0 * k0 + li1 * k1 + li2 * k2 + li3 * k3
        val rs00 = ri0 * k0 + ri1 * k1 + ri2 * k2 + ri3 * k3
        val ls01 = li4 * k4 + li5 * k5 + li6 * k6 + li7 * k7
        val rs01 = ri4 * k4 + ri5 * k5 + ri6 * k6 + ri7 * k7
        val ls1 = ls00 + ls01 + (li8 * k8 + li9 * k9) + li10 * k10
        val rs1 = rs00 + rs01 + (ri8 * k8 + ri9 * k9) + ri10 * k10

        val lx1 = lo0 * k11 + lo1 * k12
        val rx1 = ro0 * k11 + ro1 * k12
        val lx5 = lo2 * k13 + lo3 * k14
        val rx5 = ro2 * k13 + ro3 * k14
        val lx9 = lo4 * k15 + lo5 * k16
        val rx9 = ro4 * k15 + ro5 * k16
        val lxD = lo6 * k17 + lo7 * k18
        val rxD = ro6 * k17 + ro7 * k18
        val lxH = lo8 * k19 + lo9 * k20
        val rxH = ro8 * k19 + ro9 * k20

        val lres = ls1 - (lx1 + lx5 + lx9 + lxD + lxH)
        val rres = rs1 - (rx1 + rx5 + rx9 + rxD + rxH)
        outL[op] = lres
        outR[op] = rres

        li0 = li1; li1 = li2; li2 = li3; li3 = li4; li4 = li5
        li5 = li6; li6 = li7; li7 = li8; li8 = li9; li9 = li10
        lo0 = lo1; lo1 = lo2; lo2 = lo3; lo3 = lo4; lo4 = lo5
        lo5 = lo6; lo6 = lo7; lo7 = lo8; lo8 = lo9; lo9 = lres

        ri0 = ri1; ri1 = ri2; ri2 = ri3; ri3 = ri4; ri4 = ri5
        ri5 = ri6; ri6 = ri7; ri7 = ri8; ri8 = ri9; ri9 = ri10
        ro0 = ro1; ro1 = ro2; ro2 = ro3; ro3 = ro4; ro4 = ro5
        ro5 = ro6; ro6 = ro7; ro7 = ro8; ro8 = ro9; ro9 = rres

        ipL++
        ipR++
        op++
    }
}

/** gain_analysis.c: filterButter() -- scalar shift registers + hoisted kernel constants. */
private fun filterButter(
    input: FloatArray,
    inOff: Int,
    output: FloatArray,
    outOff: Int,
    nSamplesIn: Int,
    kernel: FloatArray,
) {
    if (nSamplesIn <= 0) return
    val k0 = kernel[0]; val k1 = kernel[1]; val k2 = kernel[2]; val k3 = kernel[3]; val k4 = kernel[4]
    var i0 = input[inOff - 2]; var i1 = input[inOff - 1]
    var o0 = output[outOff - 2]; var o1 = output[outOff - 1]
    var ip = inOff
    var op = outOff
    val ipEnd = inOff + nSamplesIn
    while (ip < ipEnd) {
        val i2 = input[ip]
        val s1 = i0 * k0 + i1 * k2 + i2 * k4
        val s2 = o0 * k1 + o1 * k3
        val res = s1 - s2
        output[op] = res
        i0 = i1; i1 = i2
        o0 = o1; o1 = res
        op++
        ip++
    }
}

/** Stereo interleaved Butterworth filter: overlaps independent L/R IIR chains. */
private fun filterButterStereo(
    inL: FloatArray,
    inR: FloatArray,
    outL: FloatArray,
    outR: FloatArray,
    off: Int,
    nSamplesIn: Int,
    kernel: FloatArray,
) {
    if (nSamplesIn <= 0) return
    val k0 = kernel[0]; val k1 = kernel[1]; val k2 = kernel[2]; val k3 = kernel[3]; val k4 = kernel[4]
    var li0 = inL[off - 2]; var li1 = inL[off - 1]
    var lo0 = outL[off - 2]; var lo1 = outL[off - 1]
    var ri0 = inR[off - 2]; var ri1 = inR[off - 1]
    var ro0 = outR[off - 2]; var ro1 = outR[off - 1]
    var p = off
    val pEnd = off + nSamplesIn
    while (p < pEnd) {
        val li2 = inL[p]
        val ri2 = inR[p]
        val ls1 = li0 * k0 + li1 * k2 + li2 * k4
        val rs1 = ri0 * k0 + ri1 * k2 + ri2 * k4
        val ls2 = lo0 * k1 + lo1 * k3
        val rs2 = ro0 * k1 + ro1 * k3
        val lres = ls1 - ls2
        val rres = rs1 - rs2
        outL[p] = lres
        outR[p] = rres
        li0 = li1; li1 = li2
        lo0 = lo1; lo1 = lres
        ri0 = ri1; ri1 = ri2
        ro0 = ro1; ro1 = rres
        p++
    }
}

/** gain_analysis.c: ResetSampleFrequency() */
fun ResetSampleFrequency(rgData: ReplayGainData, samplefreq: Long): Int {
    // zero out initial values, only first MAX_ORDER values
    rgData.linprebuf.fill(0.0f, 0, MAX_ORDER)
    rgData.rinprebuf.fill(0.0f, 0, MAX_ORDER)
    rgData.lstepbuf.fill(0.0f, 0, MAX_ORDER)
    rgData.rstepbuf.fill(0.0f, 0, MAX_ORDER)
    rgData.loutbuf.fill(0.0f, 0, MAX_ORDER)
    rgData.routbuf.fill(0.0f, 0, MAX_ORDER)

    when (samplefreq.toInt()) {
        48000 -> rgData.freqindex = 0
        44100 -> rgData.freqindex = 1
        32000 -> rgData.freqindex = 2
        24000 -> rgData.freqindex = 3
        22050 -> rgData.freqindex = 4
        16000 -> rgData.freqindex = 5
        12000 -> rgData.freqindex = 6
        11025 -> rgData.freqindex = 7
        8000 -> rgData.freqindex = 8
        else -> return INIT_GAIN_ANALYSIS_ERROR
    }

    rgData.sampleWindow = (samplefreq * RMS_WINDOW_TIME_NUMERATOR +
        RMS_WINDOW_TIME_DENOMINATOR - 1) / RMS_WINDOW_TIME_DENOMINATOR

    rgData.lsum = 0.0
    rgData.rsum = 0.0
    rgData.totsamp = 0L

    rgData.A.fill(0)

    return INIT_GAIN_ANALYSIS_OK
}

/** gain_analysis.c: InitGainAnalysis() */
fun InitGainAnalysis(rgData: ReplayGainData, samplefreq: Long): Int {
    if (ResetSampleFrequency(rgData, samplefreq) != INIT_GAIN_ANALYSIS_OK) {
        return INIT_GAIN_ANALYSIS_ERROR
    }

    // the C code stores linpre = linprebuf + MAX_ORDER etc.; the port uses the
    // offset directly, so only B needs clearing here.
    rgData.B.fill(0)

    return INIT_GAIN_ANALYSIS_OK
}

/** gain_analysis.c: AnalyzeSamples() */
fun AnalyzeSamples(
    rgData: ReplayGainData,
    left_samples: FloatArray,
    right_samplesIn: FloatArray?,
    num_samples: Int,
    num_channels: Int,
    leftOff: Int = 0,
    rightOff: Int = 0,
): Int {
    if (num_channels != 1 && num_channels != 2) return GAIN_ANALYSIS_ERROR
    if (num_samples == 0) return GAIN_ANALYSIS_OK

    var cursamplepos = 0
    var batchsamples = num_samples.toLong()
    val yuleKernel = ABYule[rgData.freqindex]
    val butterKernel = ABButter[rgData.freqindex]
    val preLen = if (num_samples < MAX_ORDER) num_samples else MAX_ORDER

    if (num_channels == 1) {
        left_samples.copyInto(rgData.linprebuf, MAX_ORDER, leftOff, leftOff + preLen)

        while (batchsamples > 0) {
            var cursamples = if (batchsamples > rgData.sampleWindow - rgData.totsamp)
                rgData.sampleWindow - rgData.totsamp else batchsamples
            val curleft: Int
            val fromPre = cursamplepos < MAX_ORDER

            if (fromPre) {
                curleft = cursamplepos
                if (cursamples > (MAX_ORDER - cursamplepos).toLong())
                    cursamples = (MAX_ORDER - cursamplepos).toLong()
            } else {
                curleft = leftOff + cursamplepos
            }

            val n = cursamples.toInt()
            val totsamp = rgData.totsamp.toInt()
            val outOff = MAX_ORDER + totsamp

            if (fromPre) {
                filterYule(rgData.linprebuf, MAX_ORDER + curleft, rgData.lstepbuf, outOff, n, yuleKernel)
            } else {
                filterYule(left_samples, curleft, rgData.lstepbuf, outOff, n, yuleKernel)
            }
            filterButter(rgData.lstepbuf, outOff, rgData.loutbuf, outOff, n, butterKernel)

            var cl = outOff
            val lout = rgData.loutbuf
            var sum_l: FLOAT = 0.0f
            var i = n and 0x03
            while (i-- > 0) {
                val l = lout[cl++]
                sum_l += l * l
            }
            i = n / 4
            while (i-- > 0) {
                val l0 = lout[cl + 0] * lout[cl + 0]
                val l1 = lout[cl + 1] * lout[cl + 1]
                val l2 = lout[cl + 2] * lout[cl + 2]
                val l3 = lout[cl + 3] * lout[cl + 3]
                sum_l += l0 + l1 + l2 + l3
                cl += 4
            }
            rgData.lsum += sum_l.toDouble()

            batchsamples -= cursamples
            cursamplepos += n
            rgData.totsamp += cursamples
            if (rgData.totsamp == rgData.sampleWindow) {
                val v = STEPS_PER_DB * 10.0 *
                    log10((rgData.lsum + rgData.lsum) / rgData.totsamp * 0.5 + 1e-37)
                var ival = if (v <= 0) 0L else v.toLong()
                if (ival >= rgData.A.size) ival = (rgData.A.size - 1).toLong()
                rgData.A[ival.toInt()]++
                rgData.lsum = 0.0
                val ts = rgData.totsamp.toInt()
                rgData.loutbuf.copyInto(rgData.loutbuf, 0, ts, ts + MAX_ORDER)
                rgData.lstepbuf.copyInto(rgData.lstepbuf, 0, ts, ts + MAX_ORDER)
                rgData.totsamp = 0L
            }
            if (rgData.totsamp > rgData.sampleWindow) return GAIN_ANALYSIS_ERROR
        }
        if (num_samples < MAX_ORDER) {
            rgData.linprebuf.copyInto(rgData.linprebuf, 0, num_samples, MAX_ORDER)
            left_samples.copyInto(rgData.linprebuf, MAX_ORDER - num_samples, leftOff, leftOff + num_samples)
        } else {
            left_samples.copyInto(rgData.linprebuf, 0, leftOff + num_samples - MAX_ORDER, leftOff + num_samples)
        }
        return GAIN_ANALYSIS_OK
    }

    val right_samples = right_samplesIn!!
    val rOff = rightOff

    left_samples.copyInto(rgData.linprebuf, MAX_ORDER, leftOff, leftOff + preLen)
    right_samples.copyInto(rgData.rinprebuf, MAX_ORDER, rOff, rOff + preLen)

    while (batchsamples > 0) {
        var cursamples = if (batchsamples > rgData.sampleWindow - rgData.totsamp)
            rgData.sampleWindow - rgData.totsamp else batchsamples
        val curleft: Int
        val curright: Int
        val fromPre = cursamplepos < MAX_ORDER

        if (fromPre) {
            curleft = cursamplepos
            curright = cursamplepos
            if (cursamples > (MAX_ORDER - cursamplepos).toLong())
                cursamples = (MAX_ORDER - cursamplepos).toLong()
        } else {
            curleft = leftOff + cursamplepos
            curright = rOff + cursamplepos
        }

        val n = cursamples.toInt()
        val totsamp = rgData.totsamp.toInt()
        val outOff = MAX_ORDER + totsamp

        if (fromPre) {
            filterYuleStereo(
                rgData.linprebuf, MAX_ORDER + curleft,
                rgData.rinprebuf, MAX_ORDER + curright,
                rgData.lstepbuf, rgData.rstepbuf, outOff, n, yuleKernel
            )
        } else {
            filterYuleStereo(
                left_samples, curleft,
                right_samples, curright,
                rgData.lstepbuf, rgData.rstepbuf, outOff, n, yuleKernel
            )
        }

        filterButterStereo(
            rgData.lstepbuf, rgData.rstepbuf,
            rgData.loutbuf, rgData.routbuf, outOff, n, butterKernel
        )

        // Get the squared values
        var cl = outOff
        var cr = outOff
        val lout = rgData.loutbuf
        val rout = rgData.routbuf

        var sum_l: FLOAT = 0.0f
        var sum_r: FLOAT = 0.0f
        var i = n and 0x03
        while (i-- > 0) {
            val l = lout[cl++]
            val r = rout[cr++]
            sum_l += l * l
            sum_r += r * r
        }
        i = n / 4
        while (i-- > 0) {
            val l0 = lout[cl + 0] * lout[cl + 0]
            val l1 = lout[cl + 1] * lout[cl + 1]
            val l2 = lout[cl + 2] * lout[cl + 2]
            val l3 = lout[cl + 3] * lout[cl + 3]
            val sl = l0 + l1 + l2 + l3
            val r0 = rout[cr + 0] * rout[cr + 0]
            val r1 = rout[cr + 1] * rout[cr + 1]
            val r2 = rout[cr + 2] * rout[cr + 2]
            val r3 = rout[cr + 3] * rout[cr + 3]
            val sr = r0 + r1 + r2 + r3
            sum_l += sl
            cl += 4
            sum_r += sr
            cr += 4
        }
        rgData.lsum += sum_l.toDouble()
        rgData.rsum += sum_r.toDouble()

        batchsamples -= cursamples
        cursamplepos += n
        rgData.totsamp += cursamples
        if (rgData.totsamp == rgData.sampleWindow) {
            // Get the Root Mean Square (RMS) for this set of samples
            val v = STEPS_PER_DB * 10.0 *
                log10((rgData.lsum + rgData.rsum) / rgData.totsamp * 0.5 + 1e-37)
            var ival = if (v <= 0) 0L else v.toLong()
            if (ival >= rgData.A.size) ival = (rgData.A.size - 1).toLong()
            rgData.A[ival.toInt()]++
            rgData.lsum = 0.0
            rgData.rsum = 0.0
            val ts = rgData.totsamp.toInt()
            rgData.loutbuf.copyInto(rgData.loutbuf, 0, ts, ts + MAX_ORDER)
            rgData.routbuf.copyInto(rgData.routbuf, 0, ts, ts + MAX_ORDER)
            rgData.lstepbuf.copyInto(rgData.lstepbuf, 0, ts, ts + MAX_ORDER)
            rgData.rstepbuf.copyInto(rgData.rstepbuf, 0, ts, ts + MAX_ORDER)
            rgData.totsamp = 0L
        }
        if (rgData.totsamp > rgData.sampleWindow) {
            // somehow I really screwed up: contact author about totsamp > sampleWindow
            return GAIN_ANALYSIS_ERROR
        }
    }
    if (num_samples < MAX_ORDER) {
        rgData.linprebuf.copyInto(rgData.linprebuf, 0, num_samples, MAX_ORDER)
        rgData.rinprebuf.copyInto(rgData.rinprebuf, 0, num_samples, MAX_ORDER)
        left_samples.copyInto(rgData.linprebuf, MAX_ORDER - num_samples, leftOff, leftOff + num_samples)
        right_samples.copyInto(rgData.rinprebuf, MAX_ORDER - num_samples, rOff, rOff + num_samples)
    } else {
        left_samples.copyInto(rgData.linprebuf, 0, leftOff + num_samples - MAX_ORDER, leftOff + num_samples)
        right_samples.copyInto(rgData.rinprebuf, 0, rOff + num_samples - MAX_ORDER, rOff + num_samples)
    }

    return GAIN_ANALYSIS_OK
}

/** gain_analysis.c: analyzeResult() */
private fun analyzeResult(array: IntArray, len: Int): Float {
    var elems = 0L
    for (i in 0 until len) elems += array[i].toLong()
    if (elems == 0L) return GAIN_NOT_ENOUGH_SAMPLES.toFloat()

    val upper = ceil(elems.toDouble() * (1.0 - RMS_PERCENTILE)).toLong()

    var sum = 0L
    var i = len
    while (i-- > 0) {
        sum += array[i].toLong()
        if (sum >= upper) break
    }

    return PINK_REF.toFloat() - i.toFloat() / STEPS_PER_DB.toFloat()
}

/** gain_analysis.c: GetTitleGain() */
fun GetTitleGain(rgData: ReplayGainData): Float {
    val retval = analyzeResult(rgData.A, rgData.A.size)

    for (i in rgData.A.indices) {
        rgData.B[i] += rgData.A[i]
        rgData.A[i] = 0
    }

    for (i in 0 until MAX_ORDER) {
        rgData.linprebuf[i] = 0.0f
        rgData.lstepbuf[i] = 0.0f
        rgData.loutbuf[i] = 0.0f
        rgData.rinprebuf[i] = 0.0f
        rgData.rstepbuf[i] = 0.0f
        rgData.routbuf[i] = 0.0f
    }

    rgData.totsamp = 0L
    rgData.lsum = 0.0
    rgData.rsum = 0.0
    return retval
}

