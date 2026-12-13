package lame

/*
 * quantize.c (head) -- xrpow initialisation, the earliest stage of the
 * quantisation loop.
 *
 * Ported 1:1 from LAME 4.0 libmp3lame/quantize.c lines 47-144.
 *
 * Numeric note: the reference build is compiled with HAVE_XMMINTRIN_H and
 * cpu_detect() reports SSE on x86-64, so `gfc->init_xrpow_core` is
 * `init_xrpow_core_sse` (vector/xmm_quantize_sub.c), not
 * `init_xrpow_core_c`.  That kernel evaluates
 *
 *     _mm_sqrt_ps(_mm_mul_ps(tmp, _mm_sqrt_ps(tmp)))
 *
 * i.e. the whole `sqrt(tmp * sqrt(tmp))` chain in binary32, whereas the scalar
 * C function widens to double (`sqrt()` takes double) and narrows once at the
 * store.  The two differ by one ulp for ~16% of the coefficients, which this
 * build observes.  So the port must use the single-precision form.
 */

/** quantize.c: ms_convert() -- convert from L/R to Mid/Side in place. */
fun ms_convert(l3_side: III_side_info_t, gr: Int) {
    val sqrt2Half: FLOAT = (SQRT2 * 0.5).toFloat()
    val xr0 = l3_side.tt[gr][0].xr
    val xr1 = l3_side.tt[gr][1].xr
    for (i in 0 until 576) {
        val l = xr0[i]
        val r = xr1[i]
        xr0[i] = (l + r) * sqrt2Half
        xr1[i] = (l - r) * sqrt2Half
    }
}

/**
 * vector/xmm_quantize_sub.c: init_xrpow_core_sse()
 *
 * Matches the SSE kernel's binary32 `sqrt(tmp * sqrt(tmp))` and 4-lane sum
 * accumulation order bit-for-bit, returning the sum directly without boxing.
 */
internal fun init_xrpow_core_sse_sum(cod_info: GrInfo, xrpow: FloatArray, upper: Int): FLOAT {
    val xr = cod_info.xr
    val count = upper + 1
    val upper4 = count and 3.inv()
    var s0 = 0.0f
    var s1 = 0.0f
    var s2 = 0.0f
    var s3 = 0.0f
    var m0 = 0.0f
    var m1 = 0.0f
    var m2 = 0.0f
    var m3 = 0.0f
    var i = 0
    while (i < upper4) {
        val t0 = fabsf(xr[i])
        val t1 = fabsf(xr[i + 1])
        val t2 = fabsf(xr[i + 2])
        val t3 = fabsf(xr[i + 3])
        s0 += t0
        s1 += t1
        s2 += t2
        s3 += t3
        val v0 = sqrtf(t0 * sqrtf(t0))
        val v1 = sqrtf(t1 * sqrtf(t1))
        val v2 = sqrtf(t2 * sqrtf(t2))
        val v3 = sqrtf(t3 * sqrtf(t3))
        if (v0 > m0) m0 = v0
        if (v1 > m1) m1 = v1
        if (v2 > m2) m2 = v2
        if (v3 > m3) m3 = v3
        xrpow[i] = v0
        xrpow[i + 1] = v1
        xrpow[i + 2] = v2
        xrpow[i + 3] = v3
        i += 4
    }
    val rest = count - upper4
    if (rest > 0) {
        val t0 = fabsf(xr[upper4])
        s0 += t0
        val v0 = sqrtf(t0 * sqrtf(t0))
        if (v0 > m0) m0 = v0
        xrpow[upper4] = v0
        if (rest > 1) {
            val t1 = fabsf(xr[upper4 + 1])
            s1 += t1
            val v1 = sqrtf(t1 * sqrtf(t1))
            if (v1 > m1) m1 = v1
            xrpow[upper4 + 1] = v1
            if (rest > 2) {
                val t2 = fabsf(xr[upper4 + 2])
                s2 += t2
                val v2 = sqrtf(t2 * sqrtf(t2))
                if (v2 > m2) m2 = v2
                xrpow[upper4 + 2] = v2
            }
        }
    }
    val ma = if (m0 > m1) m0 else m1
    val mb = if (m2 > m3) m2 else m3
    cod_info.xrpow_max = if (ma > mb) ma else mb
    return ((s0 + s1) + s2) + s3
}

fun init_xrpow_core_c(cod_info: GrInfo, xrpow: FloatArray, upper: Int, sum: FloatArray) {
    sum[0] = init_xrpow_core_sse_sum(cod_info, xrpow, upper)
}

/** quantize.c: init_xrpow_core_init() */
fun init_xrpow_core_init(gfc: LameInternalFlags) {
    gfc.init_xrpow_core = ::init_xrpow_core_c
}

/**
 * quantize.c: init_xrpow()
 *
 * Returns 1 if there is something to quantise, else 0.
 */
fun init_xrpow(gfc: LameInternalFlags, cod_info: GrInfo, xrpow: FloatArray): Int {
    val upper = cod_info.max_nonzero_coeff

    cod_info.xrpow_max = 0.0f

    // check if there is some energy we have to quantize and calculate xrpow
    // matching our fresh scalefactors
    xrpow.fill(0.0f, upper, 576)

    val sum = init_xrpow_core_sse_sum(cod_info, xrpow, upper)

    // return 1 if we have something to quantize, else 0
    if (sum > 1E-20f) {
        var j = 0
        if (gfc.sv_qnt.substep_shaping and 2 != 0) j = 1

        val ph = gfc.sv_qnt.pseudohalf
        val psymax = cod_info.psymax
        val psymaxBits = (1L shl psymax) - 1L
        if (j != 0) {
            for (i in 0 until psymax) ph[i] = 1
            gfc.sv_qnt.pseudohalfMask = gfc.sv_qnt.pseudohalfMask or psymaxBits
        } else {
            for (i in 0 until psymax) ph[i] = 0
            gfc.sv_qnt.pseudohalfMask = gfc.sv_qnt.pseudohalfMask and psymaxBits.inv()
        }

        return 1
    }

    cod_info.l3_enc.fill(0)
    return 0
}
