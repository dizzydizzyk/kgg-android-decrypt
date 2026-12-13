package lame

/*
 * newmdct.c -- MP3 window subband -> subband filtering -> mdct routine.
 *
 * Transcribed from LAME 3.100 libmp3lame/newmdct.c (rev 1.39) one statement at
 * a time.  Nothing is reassociated or reordered:
 *
 *   - C `FLOAT` / `sample_t` are Float, C `double` literals stay Double; an
 *     expression C evaluates in double is evaluated in Double here and only
 *     narrowed with `toFloat()` where the C code stores it into a FLOAT.
 *   - C pointers become FloatArray + an explicit base offset.  The walking
 *     pointers of the original (`x1--`, `x2++`, `wp += 18`, `inout++`,
 *     `mdct_enc += 18`) are kept as mutable index variables so the per
 *     iteration index arithmetic is identical.
 *   - `enwindow[]`, `win[4][36]` and `order[]` live in NewMdctTables.kt.
 *
 * Constants from newmdct.c
 */
private const val NS = 12
private const val NL = 36

/* newmdct.c:  #define tantab_l (win[SHORT_TYPE]+3) / cx (+12) / ca (+20) / cs (+28) */
private const val TANTAB_L = 3
private const val CX = 12
private const val CA = 20
private const val CS = 28

/************************************************************************
 *
 * window_subband()
 *
 * PURPOSE:  Overlapping window on PCM samples
 *
 * SEMANTICS:
 * 32 16-bit pcm samples are scaled to fractional 2's complement and
 * concatenated to the end of the window buffer #x#. The updated window
 * buffer #x# is then windowed by the analysis window #c# to produce the
 * windowed sample #z#
 *
 ************************************************************************/

/*
 *      new IDCT routine written by Takehiro TOMINAGA
 */

/* returns sum_j=0^31 a[j]*cos(PI*j*(k+1/2)/32), 0<=k<32 */
fun window_subband(x1: FloatArray, x1off: Int, a: FloatArray, aoff: Int) {
    /* The top-level enwindow[] is a static final FloatArray; hold it in a
     * local so the hot loops below do not re-enter the property accessor on
     * each of their 53 accesses (JFR: window_subband ~4% of encoder CPU). */
    val ew = enwindow
    var i: Int
    var wp = 10

    /* const sample_t *x2 = &x1[238 - 14 - 286]; */
    var x1p = x1off
    var x2p = x1off + (238 - 14 - 286)

    i = -15
    while (i < 0) {
        var w: FLOAT
        var s: FLOAT
        var t: FLOAT

        w = ew[wp - 10]
        s = x1[x2p - 224] * w
        t = x1[x1p + 224] * w
        w = ew[wp - 9]
        s += x1[x2p - 160] * w
        t += x1[x1p + 160] * w
        w = ew[wp - 8]
        s += x1[x2p - 96] * w
        t += x1[x1p + 96] * w
        w = ew[wp - 7]
        s += x1[x2p - 32] * w
        t += x1[x1p + 32] * w
        w = ew[wp - 6]
        s += x1[x2p + 32] * w
        t += x1[x1p - 32] * w
        w = ew[wp - 5]
        s += x1[x2p + 96] * w
        t += x1[x1p - 96] * w
        w = ew[wp - 4]
        s += x1[x2p + 160] * w
        t += x1[x1p - 160] * w
        w = ew[wp - 3]
        s += x1[x2p + 224] * w
        t += x1[x1p - 224] * w

        w = ew[wp - 2]
        s += x1[x1p - 256] * w
        t -= x1[x2p + 256] * w
        w = ew[wp - 1]
        s += x1[x1p - 192] * w
        t -= x1[x2p + 192] * w
        w = ew[wp]
        s += x1[x1p - 128] * w
        t -= x1[x2p + 128] * w
        w = ew[wp + 1]
        s += x1[x1p - 64] * w
        t -= x1[x2p + 64] * w
        w = ew[wp + 2]
        s += x1[x1p] * w
        t -= x1[x2p] * w
        w = ew[wp + 3]
        s += x1[x1p + 64] * w
        t -= x1[x2p - 64] * w
        w = ew[wp + 4]
        s += x1[x1p + 128] * w
        t -= x1[x2p - 128] * w
        w = ew[wp + 5]
        s += x1[x1p + 192] * w
        t -= x1[x2p - 192] * w

        /*
         * this multiplyer could be removed, but it needs more 256 FLOAT data.
         * thinking about the data cache performance, I think we should not
         * use such a huge table. tt 2000/Oct/25
         */
        s *= ew[wp + 6]
        w = t - s
        a[aoff + 30 + i * 2] = t + s
        a[aoff + 31 + i * 2] = ew[wp + 7] * w
        wp += 18
        x1p--
        x2p++
        i++
    }
    run {
        var s: FLOAT
        var t: FLOAT
        var u: FLOAT
        var v: FLOAT
        t = x1[x1p - 16] * ew[wp - 10]
        s = x1[x1p - 32] * ew[wp - 2]
        t += (x1[x1p - 48] - x1[x1p + 16]) * ew[wp - 9]
        s += x1[x1p - 96] * ew[wp - 1]
        t += (x1[x1p - 80] + x1[x1p + 48]) * ew[wp - 8]
        s += x1[x1p - 160] * ew[wp]
        t += (x1[x1p - 112] - x1[x1p + 80]) * ew[wp - 7]
        s += x1[x1p - 224] * ew[wp + 1]
        t += (x1[x1p - 144] + x1[x1p + 112]) * ew[wp - 6]
        s -= x1[x1p + 32] * ew[wp + 2]
        t += (x1[x1p - 176] - x1[x1p + 144]) * ew[wp - 5]
        s -= x1[x1p + 96] * ew[wp + 3]
        t += (x1[x1p - 208] + x1[x1p + 176]) * ew[wp - 4]
        s -= x1[x1p + 160] * ew[wp + 4]
        t += (x1[x1p - 240] - x1[x1p + 208]) * ew[wp - 3]
        s -= x1[x1p + 224]

        u = s - t
        v = s + t

        t = a[aoff + 14]
        s = a[aoff + 15] - t

        a[aoff + 31] = v + t /* A0 */
        a[aoff + 30] = u + s /* A1 */
        a[aoff + 15] = u - s /* A2 */
        a[aoff + 14] = v - t /* A3 */
    }
    run {
        var xr: FLOAT
        xr = a[aoff + 28] - a[aoff + 0]
        a[aoff + 0] += a[aoff + 28]
        a[aoff + 28] = xr * ew[wp - 2 * 18 + 7]
        xr = a[aoff + 29] - a[aoff + 1]
        a[aoff + 1] += a[aoff + 29]
        a[aoff + 29] = xr * ew[wp - 2 * 18 + 7]

        xr = a[aoff + 26] - a[aoff + 2]
        a[aoff + 2] += a[aoff + 26]
        a[aoff + 26] = xr * ew[wp - 4 * 18 + 7]
        xr = a[aoff + 27] - a[aoff + 3]
        a[aoff + 3] += a[aoff + 27]
        a[aoff + 27] = xr * ew[wp - 4 * 18 + 7]

        xr = a[aoff + 24] - a[aoff + 4]
        a[aoff + 4] += a[aoff + 24]
        a[aoff + 24] = xr * ew[wp - 6 * 18 + 7]
        xr = a[aoff + 25] - a[aoff + 5]
        a[aoff + 5] += a[aoff + 25]
        a[aoff + 25] = xr * ew[wp - 6 * 18 + 7]

        xr = a[aoff + 22] - a[aoff + 6]
        a[aoff + 6] += a[aoff + 22]
        a[aoff + 22] = (xr * SQRT2).toFloat()
        xr = a[aoff + 23] - a[aoff + 7]
        a[aoff + 7] += a[aoff + 23]
        a[aoff + 23] = (xr * SQRT2 - a[aoff + 7]).toFloat()
        a[aoff + 7] -= a[aoff + 6]
        a[aoff + 22] -= a[aoff + 7]
        a[aoff + 23] -= a[aoff + 22]

        xr = a[aoff + 6]
        a[aoff + 6] = a[aoff + 31] - xr
        a[aoff + 31] = a[aoff + 31] + xr
        xr = a[aoff + 7]
        a[aoff + 7] = a[aoff + 30] - xr
        a[aoff + 30] = a[aoff + 30] + xr
        xr = a[aoff + 22]
        a[aoff + 22] = a[aoff + 15] - xr
        a[aoff + 15] = a[aoff + 15] + xr
        xr = a[aoff + 23]
        a[aoff + 23] = a[aoff + 14] - xr
        a[aoff + 14] = a[aoff + 14] + xr

        xr = a[aoff + 20] - a[aoff + 8]
        a[aoff + 8] += a[aoff + 20]
        a[aoff + 20] = xr * ew[wp - 10 * 18 + 7]
        xr = a[aoff + 21] - a[aoff + 9]
        a[aoff + 9] += a[aoff + 21]
        a[aoff + 21] = xr * ew[wp - 10 * 18 + 7]

        xr = a[aoff + 18] - a[aoff + 10]
        a[aoff + 10] += a[aoff + 18]
        a[aoff + 18] = xr * ew[wp - 12 * 18 + 7]
        xr = a[aoff + 19] - a[aoff + 11]
        a[aoff + 11] += a[aoff + 19]
        a[aoff + 19] = xr * ew[wp - 12 * 18 + 7]

        xr = a[aoff + 16] - a[aoff + 12]
        a[aoff + 12] += a[aoff + 16]
        a[aoff + 16] = xr * ew[wp - 14 * 18 + 7]
        xr = a[aoff + 17] - a[aoff + 13]
        a[aoff + 13] += a[aoff + 17]
        a[aoff + 17] = xr * ew[wp - 14 * 18 + 7]

        xr = -a[aoff + 20] + a[aoff + 24]
        a[aoff + 20] += a[aoff + 24]
        a[aoff + 24] = xr * ew[wp - 12 * 18 + 7]
        xr = -a[aoff + 21] + a[aoff + 25]
        a[aoff + 21] += a[aoff + 25]
        a[aoff + 25] = xr * ew[wp - 12 * 18 + 7]

        xr = a[aoff + 4] - a[aoff + 8]
        a[aoff + 4] += a[aoff + 8]
        a[aoff + 8] = xr * ew[wp - 12 * 18 + 7]
        xr = a[aoff + 5] - a[aoff + 9]
        a[aoff + 5] += a[aoff + 9]
        a[aoff + 9] = xr * ew[wp - 12 * 18 + 7]

        xr = a[aoff + 0] - a[aoff + 12]
        a[aoff + 0] += a[aoff + 12]
        a[aoff + 12] = xr * ew[wp - 4 * 18 + 7]
        xr = a[aoff + 1] - a[aoff + 13]
        a[aoff + 1] += a[aoff + 13]
        a[aoff + 13] = xr * ew[wp - 4 * 18 + 7]
        xr = a[aoff + 16] - a[aoff + 28]
        a[aoff + 16] += a[aoff + 28]
        a[aoff + 28] = xr * ew[wp - 4 * 18 + 7]
        xr = -a[aoff + 17] + a[aoff + 29]
        a[aoff + 17] += a[aoff + 29]
        a[aoff + 29] = xr * ew[wp - 4 * 18 + 7]

        xr = (SQRT2 * (a[aoff + 2] - a[aoff + 10])).toFloat()
        a[aoff + 2] += a[aoff + 10]
        a[aoff + 10] = xr
        xr = (SQRT2 * (a[aoff + 3] - a[aoff + 11])).toFloat()
        a[aoff + 3] += a[aoff + 11]
        a[aoff + 11] = xr
        xr = (SQRT2 * (-a[aoff + 18] + a[aoff + 26])).toFloat()
        a[aoff + 18] += a[aoff + 26]
        a[aoff + 26] = xr - a[aoff + 18]
        xr = (SQRT2 * (-a[aoff + 19] + a[aoff + 27])).toFloat()
        a[aoff + 19] += a[aoff + 27]
        a[aoff + 27] = xr - a[aoff + 19]

        xr = a[aoff + 2]
        a[aoff + 19] -= a[aoff + 3]
        a[aoff + 3] -= xr
        a[aoff + 2] = a[aoff + 31] - xr
        a[aoff + 31] += xr
        xr = a[aoff + 3]
        a[aoff + 11] -= a[aoff + 19]
        a[aoff + 18] -= xr
        a[aoff + 3] = a[aoff + 30] - xr
        a[aoff + 30] += xr
        xr = a[aoff + 18]
        a[aoff + 27] -= a[aoff + 11]
        a[aoff + 19] -= xr
        a[aoff + 18] = a[aoff + 15] - xr
        a[aoff + 15] += xr

        xr = a[aoff + 19]
        a[aoff + 10] -= xr
        a[aoff + 19] = a[aoff + 14] - xr
        a[aoff + 14] += xr
        xr = a[aoff + 10]
        a[aoff + 11] -= xr
        a[aoff + 10] = a[aoff + 23] - xr
        a[aoff + 23] += xr
        xr = a[aoff + 11]
        a[aoff + 26] -= xr
        a[aoff + 11] = a[aoff + 22] - xr
        a[aoff + 22] += xr
        xr = a[aoff + 26]
        a[aoff + 27] -= xr
        a[aoff + 26] = a[aoff + 7] - xr
        a[aoff + 7] += xr

        xr = a[aoff + 27]
        a[aoff + 27] = a[aoff + 6] - xr
        a[aoff + 6] += xr

        xr = (SQRT2 * (a[aoff + 0] - a[aoff + 4])).toFloat()
        a[aoff + 0] += a[aoff + 4]
        a[aoff + 4] = xr
        xr = (SQRT2 * (a[aoff + 1] - a[aoff + 5])).toFloat()
        a[aoff + 1] += a[aoff + 5]
        a[aoff + 5] = xr
        xr = (SQRT2 * (a[aoff + 16] - a[aoff + 20])).toFloat()
        a[aoff + 16] += a[aoff + 20]
        a[aoff + 20] = xr
        xr = (SQRT2 * (a[aoff + 17] - a[aoff + 21])).toFloat()
        a[aoff + 17] += a[aoff + 21]
        a[aoff + 21] = xr

        xr = (-SQRT2 * (a[aoff + 8] - a[aoff + 12])).toFloat()
        a[aoff + 8] += a[aoff + 12]
        a[aoff + 12] = xr - a[aoff + 8]
        xr = (-SQRT2 * (a[aoff + 9] - a[aoff + 13])).toFloat()
        a[aoff + 9] += a[aoff + 13]
        a[aoff + 13] = xr - a[aoff + 9]
        xr = (-SQRT2 * (a[aoff + 25] - a[aoff + 29])).toFloat()
        a[aoff + 25] += a[aoff + 29]
        a[aoff + 29] = xr - a[aoff + 25]
        xr = (-SQRT2 * (a[aoff + 24] + a[aoff + 28])).toFloat()
        a[aoff + 24] -= a[aoff + 28]
        a[aoff + 28] = xr - a[aoff + 24]

        xr = a[aoff + 24] - a[aoff + 16]
        a[aoff + 24] = xr
        xr = a[aoff + 20] - xr
        a[aoff + 20] = xr
        xr = a[aoff + 28] - xr
        a[aoff + 28] = xr

        xr = a[aoff + 25] - a[aoff + 17]
        a[aoff + 25] = xr
        xr = a[aoff + 21] - xr
        a[aoff + 21] = xr
        xr = a[aoff + 29] - xr
        a[aoff + 29] = xr

        xr = a[aoff + 17] - a[aoff + 1]
        a[aoff + 17] = xr
        xr = a[aoff + 9] - xr
        a[aoff + 9] = xr
        xr = a[aoff + 25] - xr
        a[aoff + 25] = xr
        xr = a[aoff + 5] - xr
        a[aoff + 5] = xr
        xr = a[aoff + 21] - xr
        a[aoff + 21] = xr
        xr = a[aoff + 13] - xr
        a[aoff + 13] = xr
        xr = a[aoff + 29] - xr
        a[aoff + 29] = xr

        xr = a[aoff + 1] - a[aoff + 0]
        a[aoff + 1] = xr
        xr = a[aoff + 16] - xr
        a[aoff + 16] = xr
        xr = a[aoff + 17] - xr
        a[aoff + 17] = xr
        xr = a[aoff + 8] - xr
        a[aoff + 8] = xr
        xr = a[aoff + 9] - xr
        a[aoff + 9] = xr
        xr = a[aoff + 24] - xr
        a[aoff + 24] = xr
        xr = a[aoff + 25] - xr
        a[aoff + 25] = xr
        xr = a[aoff + 4] - xr
        a[aoff + 4] = xr
        xr = a[aoff + 5] - xr
        a[aoff + 5] = xr
        xr = a[aoff + 20] - xr
        a[aoff + 20] = xr
        xr = a[aoff + 21] - xr
        a[aoff + 21] = xr
        xr = a[aoff + 12] - xr
        a[aoff + 12] = xr
        xr = a[aoff + 13] - xr
        a[aoff + 13] = xr
        xr = a[aoff + 28] - xr
        a[aoff + 28] = xr
        xr = a[aoff + 29] - xr
        a[aoff + 29] = xr

        xr = a[aoff + 0]
        a[aoff + 0] += a[aoff + 31]
        a[aoff + 31] -= xr
        xr = a[aoff + 1]
        a[aoff + 1] += a[aoff + 30]
        a[aoff + 30] -= xr
        xr = a[aoff + 16]
        a[aoff + 16] += a[aoff + 15]
        a[aoff + 15] -= xr
        xr = a[aoff + 17]
        a[aoff + 17] += a[aoff + 14]
        a[aoff + 14] -= xr
        xr = a[aoff + 8]
        a[aoff + 8] += a[aoff + 23]
        a[aoff + 23] -= xr
        xr = a[aoff + 9]
        a[aoff + 9] += a[aoff + 22]
        a[aoff + 22] -= xr
        xr = a[aoff + 24]
        a[aoff + 24] += a[aoff + 7]
        a[aoff + 7] -= xr
        xr = a[aoff + 25]
        a[aoff + 25] += a[aoff + 6]
        a[aoff + 6] -= xr
        xr = a[aoff + 4]
        a[aoff + 4] += a[aoff + 27]
        a[aoff + 27] -= xr
        xr = a[aoff + 5]
        a[aoff + 5] += a[aoff + 26]
        a[aoff + 26] -= xr
        xr = a[aoff + 20]
        a[aoff + 20] += a[aoff + 11]
        a[aoff + 11] -= xr
        xr = a[aoff + 21]
        a[aoff + 21] += a[aoff + 10]
        a[aoff + 10] -= xr
        xr = a[aoff + 12]
        a[aoff + 12] += a[aoff + 19]
        a[aoff + 19] -= xr
        xr = a[aoff + 13]
        a[aoff + 13] += a[aoff + 18]
        a[aoff + 18] -= xr
        xr = a[aoff + 28]
        a[aoff + 28] += a[aoff + 3]
        a[aoff + 3] -= xr
        xr = a[aoff + 29]
        a[aoff + 29] += a[aoff + 2]
        a[aoff + 2] -= xr
    }
}


/*-------------------------------------------------------------------*/
/*                                                                   */
/*   Function: Calculation of the MDCT                               */
/*   In the case of long blocks (type 0,1,3) there are               */
/*   36 coefficents in the time domain and 18 in the frequency       */
/*   domain.                                                         */
/*   In the case of short blocks (type 2) there are 3                 */
/*   transformations with short length. This leads to 12 coefficents */
/*   in the time and 6 in the frequency domain. In this case the     */
/*   results are stored side by side in the vector out[].            */
/*                                                                   */
/*   New layer3                                                      */
/*                                                                   */
/*-------------------------------------------------------------------*/

fun mdct_short(inout: FloatArray, ioff: Int) {
    val winS = win[SHORT_TYPE]
    val w0 = winS[0]
    val w1 = winS[1]
    val w2 = winS[2]
    var l = 0
    /* FLOAT *inout walks one element per transformation  */
    var p = ioff
    while (l < 3) {
        var tc0: FLOAT
        var tc1: FLOAT
        var tc2: FLOAT
        var ts0: FLOAT
        var ts1: FLOAT
        var ts2: FLOAT

        ts0 = inout[p + 2 * 3] * w0 - inout[p + 5 * 3]
        tc0 = inout[p + 0 * 3] * w2 - inout[p + 3 * 3]
        tc1 = ts0 + tc0
        tc2 = ts0 - tc0

        ts0 = inout[p + 5 * 3] * w0 + inout[p + 2 * 3]
        tc0 = inout[p + 3 * 3] * w2 + inout[p + 0 * 3]
        ts1 = ts0 + tc0
        ts2 = -ts0 + tc0

        tc0 = ((inout[p + 1 * 3] * w1 - inout[p + 4 * 3]) * 2.069978111953089e-11).toFloat() /* tritab_s[1] */
        ts0 = ((inout[p + 4 * 3] * w1 + inout[p + 1 * 3]) * 2.069978111953089e-11).toFloat() /* tritab_s[1] */

        inout[p + 3 * 0] = (tc1 * 1.907525191737280e-11 /* tritab_s[2] */ + tc0).toFloat()
        inout[p + 3 * 5] = (-ts1 * 1.907525191737280e-11 /* tritab_s[0] */ + ts0).toFloat()

        tc2 = (tc2 * 0.86602540378443870761 * 1.907525191737281e-11 /* tritab_s[2] */).toFloat()
        ts1 = (ts1 * 0.5 * 1.907525191737281e-11 + ts0).toFloat()
        inout[p + 3 * 1] = tc2 - ts1
        inout[p + 3 * 2] = tc2 + ts1

        tc1 = (tc1 * 0.5 * 1.907525191737281e-11 - tc0).toFloat()
        ts2 = (ts2 * 0.86602540378443870761 * 1.907525191737281e-11 /* tritab_s[0] */).toFloat()
        inout[p + 3 * 3] = tc1 + ts2
        inout[p + 3 * 4] = tc1 - ts2

        p++
        l++
    }
}

fun mdct_long(out: FloatArray, ooff: Int, input: FloatArray, ioff: Int) {
    val winS = win[SHORT_TYPE]
    val cx0 = winS[CX + 0]
    val cx1 = winS[CX + 1]
    val cx2 = winS[CX + 2]
    val cx3 = winS[CX + 3]
    val cx4 = winS[CX + 4]
    val cx5 = winS[CX + 5]
    val cx6 = winS[CX + 6]
    val cx7 = winS[CX + 7]
    var ct: FLOAT
    var st: FLOAT
    run {
        val in4 = input[ioff + 4]
        val tc1 = input[ioff + 17] - input[ioff + 9]
        val tc3 = input[ioff + 15] - input[ioff + 11]
        val tc4 = input[ioff + 14] - input[ioff + 12]
        val ts5 = input[ioff + 0] + input[ioff + 8]
        var ts6 = input[ioff + 1] + input[ioff + 7]
        val ts7 = input[ioff + 2] + input[ioff + 6]
        val ts8 = input[ioff + 3] + input[ioff + 5]

        out[ooff + 17] = (ts5 + ts7 - ts8) - (ts6 - in4)
        st = (ts5 + ts7 - ts8) * cx7 + (ts6 - in4)
        ct = (tc1 - tc3 - tc4) * cx6
        out[ooff + 5] = ct + st
        out[ooff + 6] = ct - st

        val tc2 = (input[ioff + 16] - input[ioff + 10]) * cx6
        ts6 = ts6 * cx7 + in4
        ct = tc1 * cx0 + tc2 + tc3 * cx1 + tc4 * cx2
        st = -ts5 * cx4 + ts6 - ts7 * cx5 + ts8 * cx3
        out[ooff + 1] = ct + st
        out[ooff + 2] = ct - st

        ct = tc1 * cx1 - tc2 - tc3 * cx2 + tc4 * cx0
        st = -ts5 * cx5 + ts6 - ts7 * cx3 + ts8 * cx4
        out[ooff + 9] = ct + st
        out[ooff + 10] = ct - st

        ct = tc1 * cx2 - tc2 + tc3 * cx0 - tc4 * cx1
        st = ts5 * cx3 - ts6 + ts7 * cx4 - ts8 * cx5
        out[ooff + 13] = ct + st
        out[ooff + 14] = ct - st
    }
    run {
        val in13 = input[ioff + 13]
        val ts1 = input[ioff + 8] - input[ioff + 0]
        val ts3 = input[ioff + 6] - input[ioff + 2]
        val ts4 = input[ioff + 5] - input[ioff + 3]
        val tc5 = input[ioff + 17] + input[ioff + 9]
        var tc6 = input[ioff + 16] + input[ioff + 10]
        val tc7 = input[ioff + 15] + input[ioff + 11]
        val tc8 = input[ioff + 14] + input[ioff + 12]

        out[ooff + 0] = (tc5 + tc7 + tc8) + (tc6 + in13)
        ct = (tc5 + tc7 + tc8) * cx7 - (tc6 + in13)
        st = (ts1 - ts3 + ts4) * cx6
        out[ooff + 11] = ct + st
        out[ooff + 12] = ct - st

        val ts2 = (input[ioff + 7] - input[ioff + 1]) * cx6
        tc6 = in13 - tc6 * cx7
        ct = tc5 * cx3 - tc6 + tc7 * cx4 + tc8 * cx5
        st = ts1 * cx2 + ts2 + ts3 * cx0 + ts4 * cx1
        out[ooff + 3] = ct + st
        out[ooff + 4] = ct - st

        ct = -tc5 * cx5 + tc6 - tc7 * cx3 - tc8 * cx4
        st = ts1 * cx1 + ts2 - ts3 * cx2 - ts4 * cx0
        out[ooff + 7] = ct + st
        out[ooff + 8] = ct - st

        ct = -tc5 * cx4 + tc6 - tc7 * cx5 - tc8 * cx3
        st = ts1 * cx0 - ts2 + ts3 * cx1 - ts4 * cx2
        out[ooff + 15] = ct + st
        out[ooff + 16] = ct - st
    }
}


fun mdct_sub48(gfc: LameInternalFlags, w0: FloatArray, w0off: Int, w1: FloatArray, w1off: Int) {
    val cfg = gfc.cfg
    val esv = gfc.sv_enc
    val work = gfc.scratch.mdctWork
    val winS = win[SHORT_TYPE]
    val ampFilter = esv.amp_filter
    val orderArr = order
    var gr: Int
    var k: Int
    var ch: Int
    var wk: FloatArray
    var wkoff: Int

    /* wk = w0 + 286; */
    wk = w0
    wkoff = w0off + 286
    /* thinking cache performance, ch->gr loop is better than gr->ch loop */
    ch = 0
    while (ch < cfg.channels_out) {
        gr = 0
        while (gr < cfg.mode_gr) {
            var band: Int
            val gi = gfc.l3_side.tt[gr][ch]
            /* FLOAT *mdct_enc = gi->xr; */
            val mdctEnc = gi.xr
            var mdctEncOff = 0
            val sampBlk = esv.sb_sample[ch][1 - gr]

            k = 0
            while (k < 18 / 2) {
                window_subband(wk, wkoff, sampBlk[k * 2], 0)
                val oddRow = sampBlk[k * 2 + 1]
                window_subband(wk, wkoff + 32, oddRow, 0)
                wkoff += 64
                /*
                 * Compensate for inversion in the analysis filter
                 */
                band = 1
                while (band < 32) {
                    oddRow[band] *= -1.0f
                    band += 2
                }
                k++
            }

            /*
             * Perform imdct of 18 previous subband samples
             * + 18 current subband samples
             */
            val band0 = esv.sb_sample[ch][gr]
            val band1 = esv.sb_sample[ch][1 - gr]
            band = 0
            while (band < 32) {
                var type = gi.block_type
                val o = orderArr[band]
                if (gi.mixed_block_flag != 0 && band < 2) type = 0
                val amp = ampFilter[band]
                if (amp.toDouble() < 1e-12) {
                    mdctEnc.fill(0.0f, mdctEncOff, mdctEncOff + 18)
                } else {
                    if (amp.toDouble() < 1.0) {
                        k = 0
                        while (k < 18) {
                            band1[k][o] *= amp
                            k++
                        }
                    }
                    if (type == SHORT_TYPE) {
                        k = -NS / 4
                        while (k < 0) {
                            val w = winS[k + 3]
                            mdctEnc[mdctEncOff + k * 3 + 9] = band0[9 + k][o] * w - band0[8 - k][o]
                            mdctEnc[mdctEncOff + k * 3 + 18] = band0[14 - k][o] * w + band0[15 + k][o]
                            mdctEnc[mdctEncOff + k * 3 + 10] = band0[15 + k][o] * w - band0[14 - k][o]
                            mdctEnc[mdctEncOff + k * 3 + 19] = band1[2 - k][o] * w + band1[3 + k][o]
                            mdctEnc[mdctEncOff + k * 3 + 11] = band1[3 + k][o] * w - band1[2 - k][o]
                            mdctEnc[mdctEncOff + k * 3 + 20] = band1[8 - k][o] * w + band1[9 + k][o]
                            k++
                        }
                        mdct_short(mdctEnc, mdctEncOff)
                    } else {
                        val winT = win[type]
                        k = -NL / 4
                        while (k < 0) {
                            val a = winT[k + 27] * band1[k + 9][o] +
                                winT[k + 36] * band1[8 - k][o]
                            val b = winT[k + 9] * band0[k + 9][o] -
                                winT[k + 18] * band0[8 - k][o]
                            val tan = winS[TANTAB_L + k + 9]
                            work[k + 9] = a - b * tan
                            work[k + 18] = a * tan + b
                            k++
                        }

                        mdct_long(mdctEnc, mdctEncOff, work, 0)
                    }
                }
                /*
                 * Perform aliasing reduction butterfly
                 */
                if (type != SHORT_TYPE && band != 0) {
                    k = 7
                    while (k >= 0) {
                        val ca = winS[CA + k]
                        val cs = winS[CS + k]
                        val e1 = mdctEnc[mdctEncOff + k]
                        val e2 = mdctEnc[mdctEncOff - 1 - k]
                        mdctEnc[mdctEncOff - 1 - k] = e1 * ca + e2 * cs
                        mdctEnc[mdctEncOff + k] = e1 * cs - e2 * ca
                        k--
                    }
                }
                band++
                mdctEncOff += 18
            }
            gr++
        }
        /* wk = w1 + 286; */
        wk = w1
        wkoff = w1off + 286
        if (cfg.mode_gr == 1) {
            /* memcpy(esv->sb_sample[ch][0], esv->sb_sample[ch][1], 576 * sizeof(FLOAT)); */
            k = 0
            while (k < 18) {
                esv.sb_sample[ch][1][k].copyInto(esv.sb_sample[ch][0][k])
                k++
            }
        }
        ch++
    }
}
