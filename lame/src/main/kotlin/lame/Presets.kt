package lame

/*
 * presets.c -- apply presets
 *
 * Transcript of presets.c.  The two VBR switch maps and the ABR switch map are
 * copied field by field; every value the tables write is a plain decimal
 * literal in C, so the Kotlin literals below are the same decimal text and
 * round to the same binary32.
 *
 * apply_vbr_preset() interpolates between two neighbouring table rows with the
 * fractional VBR quality (`VBR_q_frac`) using C's LERP macro:
 *
 *   #define LERP(m) (p.m = p.m + x * (q.m - p.m))
 *
 * which is *float* arithmetic for the FLOAT members and float arithmetic with
 * a truncating conversion back to int for `sfb21mod`.  That is reproduced
 * exactly, including the order of operations.
 */

private fun min_int(a: Int, b: Int): Int = if (a < b) a else b

private fun max_int(a: Int, b: Int): Int = if (a > b) a else b


/** `typedef struct { ... } vbr_presets_t;` -- LERP mutates a copy, so fields are `var`. */
private class VbrPresets(
    var vbr_q: Int,
    var quant_comp: Int,
    var quant_comp_s: Int,
    var expY: Int,
    var st_lrm: FLOAT, // short threshold
    var st_s: FLOAT,
    var masking_adj: FLOAT,
    var masking_adj_short: FLOAT,
    var ath_lower: FLOAT,
    var ath_curve: FLOAT,
    var ath_sensitivity: FLOAT,
    var interch: FLOAT,
    var safejoint: Int,
    var sfb21mod: Int,
    var msfix: FLOAT,
    var minval: FLOAT,
    var ath_fixpoint: FLOAT,
) {
    /** C's `vbr_presets_t p = vbr_preset[a];` value copy. */
    fun copy(): VbrPresets = VbrPresets(
        vbr_q, quant_comp, quant_comp_s, expY, st_lrm, st_s,
        masking_adj, masking_adj_short, ath_lower, ath_curve,
        ath_sensitivity, interch, safejoint, sfb21mod, msfix,
        minval, ath_fixpoint
    )
}

/*
 * Switch mappings for VBR mode VBR_RH.
 *
 *  vbr_q  qcomp_l qcomp_s expY st_lrm  st_s   adj_l  adj_s  ath_lower ath_curve ath_sens interch  safejoint sfb21mod msfix minval ath_fixpoint
 */
private val vbr_old_switch_map: Array<VbrPresets> = arrayOf(
    VbrPresets(0, 9, 9, 0, 5.20f, 125.0f, -4.2f, -6.3f, 4.8f, 1.0f, 0.0f, 0.0f, 2, 21, 0.97f, 5.0f, 100.0f),
    VbrPresets(1, 9, 9, 0, 5.30f, 125.0f, -3.6f, -5.6f, 4.5f, 1.5f, 0.0f, 0.0f, 2, 21, 1.35f, 5.0f, 100.0f),
    VbrPresets(2, 9, 9, 0, 5.60f, 125.0f, -2.2f, -3.5f, 2.8f, 2.0f, 0.0f, 0.0f, 2, 21, 1.49f, 5.0f, 100.0f),
    VbrPresets(3, 9, 9, 1, 5.80f, 130.0f, -1.8f, -2.8f, 2.6f, 3.0f, -4.0f, 0.0f, 2, 20, 1.64f, 5.0f, 100.0f),
    VbrPresets(4, 9, 9, 1, 6.00f, 135.0f, -0.7f, -1.1f, 1.1f, 3.5f, -8.0f, 0.0f, 2, 0, 1.79f, 5.0f, 100.0f),
    VbrPresets(5, 9, 9, 1, 6.40f, 140.0f, 0.5f, 0.4f, -7.5f, 4.0f, -12.0f, 0.0002f, 0, 0, 1.95f, 5.0f, 100.0f),
    VbrPresets(6, 9, 9, 1, 6.60f, 145.0f, 0.67f, 0.65f, -14.7f, 6.5f, -19.0f, 0.0004f, 0, 0, 2.30f, 5.0f, 100.0f),
    VbrPresets(7, 9, 9, 1, 6.60f, 145.0f, 0.8f, 0.75f, -19.7f, 8.0f, -22.0f, 0.0006f, 0, 0, 2.70f, 5.0f, 100.0f),
    VbrPresets(8, 9, 9, 1, 6.60f, 145.0f, 1.2f, 1.15f, -27.5f, 10.0f, -23.0f, 0.0007f, 0, 0, 0.0f, 5.0f, 100.0f),
    VbrPresets(9, 9, 9, 1, 6.60f, 145.0f, 1.6f, 1.6f, -36.0f, 11.0f, -25.0f, 0.0008f, 0, 0, 0.0f, 5.0f, 100.0f),
    VbrPresets(10, 9, 9, 1, 6.60f, 145.0f, 2.0f, 2.0f, -36.0f, 12.0f, -25.0f, 0.0008f, 0, 0, 0.0f, 5.0f, 100.0f),
)

/*
 * Switch mappings for VBR mode VBR_MT / VBR_MTRH.
 *
 *  vbr_q  qcomp_l qcomp_s expY st_lrm  st_s   adj_l  adj_s  ath_lower ath_curve ath_sens interch  safejoint sfb21mod msfix minval ath_fixpoint
 */
private val vbr_mt_psy_switch_map: Array<VbrPresets> = arrayOf(
    VbrPresets(0, 9, 9, 0, 4.20f, 25.0f, -6.8f, -6.8f, 7.1f, 1.0f, 0.0f, 0.0f, 2, 31, 1.000f, 5.0f, 100.0f),
    VbrPresets(1, 9, 9, 0, 4.20f, 25.0f, -4.8f, -4.8f, 5.4f, 1.4f, -1.0f, 0.0f, 2, 27, 1.122f, 5.0f, 98.0f),
    VbrPresets(2, 9, 9, 0, 4.20f, 25.0f, -2.6f, -2.6f, 3.7f, 2.0f, -3.0f, 0.0f, 2, 23, 1.288f, 5.0f, 97.0f),
    VbrPresets(3, 9, 9, 1, 4.20f, 25.0f, -1.6f, -1.6f, 2.0f, 2.0f, -5.0f, 0.0f, 2, 18, 1.479f, 5.0f, 96.0f),
    VbrPresets(4, 9, 9, 1, 4.20f, 25.0f, -0.0f, -0.0f, 0.0f, 2.0f, -8.0f, 0.0f, 2, 12, 1.698f, 5.0f, 95.0f),
    VbrPresets(5, 9, 9, 1, 4.20f, 25.0f, 1.3f, 1.3f, -6.0f, 3.5f, -11.0f, 0.0f, 2, 8, 1.950f, 5.0f, 94.2f),
    // the "#if 0" rows of the original are dead; these are the "#else" rows
    VbrPresets(6, 9, 9, 1, 4.50f, 100.0f, 2.2f, 2.3f, -12.0f, 6.0f, -14.0f, 0.0f, 2, 4, 2.239f, 3.0f, 93.9f),
    VbrPresets(7, 9, 9, 1, 4.80f, 200.0f, 2.7f, 2.7f, -18.0f, 9.0f, -17.0f, 0.0f, 2, 0, 2.570f, 1.0f, 93.6f),
    VbrPresets(8, 9, 9, 1, 5.30f, 300.0f, 2.8f, 2.8f, -21.0f, 10.0f, -23.0f, 0.0002f, 0, 0, 2.951f, 0.0f, 93.3f),
    VbrPresets(9, 9, 9, 1, 6.60f, 300.0f, 2.8f, 2.8f, -23.0f, 11.0f, -25.0f, 0.0006f, 0, 0, 3.388f, 0.0f, 93.3f),
    VbrPresets(10, 9, 9, 1, 25.00f, 300.0f, 2.8f, 2.8f, -25.0f, 12.0f, -27.0f, 0.0025f, 0, 0, 3.500f, 0.0f, 93.3f),
)

private fun get_vbr_preset(v: Int): Array<VbrPresets> = when (v) {
    VBR_MTRH, VBR_MT -> vbr_mt_psy_switch_map
    else -> vbr_old_switch_map
}

/**
 * presets.c: SET_OPTION(opt, val, def) for an int-valued accessor pair.
 *
 *   if (enforce) set(val);
 *   else if (!(fabs(get() - def) > 0)) set(val);
 */
private inline fun setOption(
    enforce: Int,
    get: () -> Int,
    set: (Int) -> Unit,
    value: Int,
    def: Int
) {
    if (enforce != 0) set(value)
    else if (!(fabs((get() - def).toDouble()) > 0.0)) set(value)
}

/** presets.c: SET_OPTION(opt, val, def) for a float accessor pair. */
private inline fun setOption(
    enforce: Int,
    get: () -> Float,
    set: (Float) -> Unit,
    value: Float,
    def: Int
) {
    if (enforce != 0) set(value)
    else if (!(fabs((get() - def.toFloat()).toDouble()) > 0.0)) set(value)
}

private fun apply_vbr_preset(gfp: LameGlobalFlags, a: Int, enforce: Int) {
    val vbr_preset = get_vbr_preset(lame_get_VBR(gfp))
    val x = gfp.VBR_q_frac
    val p = vbr_preset[a].copy()
    val q = vbr_preset[a + 1].copy()
    val set = p // vbr_presets_t const *set = &p;

    // NOOP(vbr_q); NOOP(quant_comp); NOOP(quant_comp_s); NOOP(expY);
    // LERP(st_lrm); ... (order exactly as in C)
    p.st_lrm = p.st_lrm + x * (q.st_lrm - p.st_lrm)
    p.st_s = p.st_s + x * (q.st_s - p.st_s)
    p.masking_adj = p.masking_adj + x * (q.masking_adj - p.masking_adj)
    p.masking_adj_short = p.masking_adj_short + x * (q.masking_adj_short - p.masking_adj_short)
    p.ath_lower = p.ath_lower + x * (q.ath_lower - p.ath_lower)
    p.ath_curve = p.ath_curve + x * (q.ath_curve - p.ath_curve)
    p.ath_sensitivity = p.ath_sensitivity + x * (q.ath_sensitivity - p.ath_sensitivity)
    p.interch = p.interch + x * (q.interch - p.interch)
    // NOOP(safejoint);
    // LERP(sfb21mod): int member -> float arithmetic, truncating conversion back
    p.sfb21mod = (p.sfb21mod.toFloat() + x * (q.sfb21mod - p.sfb21mod).toFloat()).toInt()
    p.msfix = p.msfix + x * (q.msfix - p.msfix)
    p.minval = p.minval + x * (q.minval - p.minval)
    p.ath_fixpoint = p.ath_fixpoint + x * (q.ath_fixpoint - p.ath_fixpoint)

    lame_set_VBR_q(gfp, set.vbr_q)
    setOption(enforce, { lame_get_quant_comp(gfp) }, { lame_set_quant_comp(gfp, it) }, set.quant_comp, -1)
    setOption(enforce, { lame_get_quant_comp_short(gfp) }, { lame_set_quant_comp_short(gfp, it) }, set.quant_comp_s, -1)
    if (set.expY != 0) {
        lame_set_experimentalY(gfp, set.expY)
    }
    setOption(enforce, { lame_get_short_threshold_lrm(gfp) }, { lame_set_short_threshold_lrm(gfp, it) }, set.st_lrm, -1)
    setOption(enforce, { lame_get_short_threshold_s(gfp) }, { lame_set_short_threshold_s(gfp, it) }, set.st_s, -1)
    setOption(enforce, { lame_get_maskingadjust(gfp) }, { lame_set_maskingadjust(gfp, it) }, set.masking_adj, 0)
    setOption(enforce, { lame_get_maskingadjust_short(gfp) }, { lame_set_maskingadjust_short(gfp, it) }, set.masking_adj_short, 0)
    if (lame_get_VBR(gfp) == VBR_MT || lame_get_VBR(gfp) == VBR_MTRH) {
        lame_set_ATHtype(gfp, 5)
    }
    setOption(enforce, { lame_get_ATHlower(gfp) }, { lame_set_ATHlower(gfp, it) }, set.ath_lower, 0)
    setOption(enforce, { lame_get_ATHcurve(gfp) }, { lame_set_ATHcurve(gfp, it) }, set.ath_curve, -1)
    setOption(enforce, { lame_get_athaa_sensitivity(gfp) }, { lame_set_athaa_sensitivity(gfp, it) }, set.ath_sensitivity, 0)
    if (set.interch > 0.0f) {
        setOption(enforce, { lame_get_interChRatio(gfp) }, { lame_set_interChRatio(gfp, it) }, set.interch, -1)
    }

    // parameters for which there is no proper set/get interface
    if (set.safejoint > 0) {
        lame_set_exp_nspsytune(gfp, lame_get_exp_nspsytune(gfp) or 2)
    }
    if (set.sfb21mod > 0) {
        val nsp = lame_get_exp_nspsytune(gfp)
        val v = (nsp shr 20) and 63
        if (v == 0) {
            val sf21mod = (set.sfb21mod shl 20) or nsp
            lame_set_exp_nspsytune(gfp, sf21mod)
        }
    }
    // SET__OPTION(msfix, set->msfix, -1) -- same body, no (void) cast
    setOption(enforce, { lame_get_msfix(gfp) }, { lame_set_msfix(gfp, it.toDouble()) }, set.msfix, -1)

    if (enforce == 0) {
        gfp.VBR_q = a
        gfp.VBR_q_frac = x
    }
    gfp.internal_flags!!.cfg.minval = set.minval

    // take care of gain adjustments
    run {
        val sx: Double = fabs(gfp.scale.toDouble())
        val sy: Double = if (sx > 0.0f) (10.0 * log10(sx)) else 0.0
        gfp.internal_flags!!.cfg.ATHfixpoint = (set.ath_fixpoint - sy).toFloat()
    }
}

/** abr_presets_t -- the ABR switch map entry (C declares it locally in apply_abr_preset). */
private class AbrPresets(
    val abr_kbps: Int,
    val quant_comp: Int,
    val quant_comp_s: Int,
    val safejoint: Int,
    val nsmsfix: FLOAT,
    val st_lrm: FLOAT, // short threshold
    val st_s: FLOAT,
    val scale: FLOAT,
    val masking_adj: FLOAT,
    val ath_lower: FLOAT,
    val ath_curve: FLOAT,
    val interch: FLOAT,
    val sfscale: Int,
)

/*
 *  Switch mappings for ABR mode
 *
 *  kbps  quant q_s safejoint nsmsfix st_lrm  st_s  scale   msk ath_lwr ath_curve interch  sfscale
 */
private val abr_switch_map: Array<AbrPresets> = arrayOf(
    AbrPresets(8, 9, 9, 0, 0.0f, 6.60f, 145.0f, 0.95f, 0.0f, -30.0f, 11.0f, 0.0012f, 1),
    AbrPresets(16, 9, 9, 0, 0.0f, 6.60f, 145.0f, 0.95f, 0.0f, -25.0f, 11.0f, 0.0010f, 1),
    AbrPresets(24, 9, 9, 0, 0.0f, 6.60f, 145.0f, 0.95f, 0.0f, -20.0f, 11.0f, 0.0010f, 1),
    AbrPresets(32, 9, 9, 0, 0.0f, 6.60f, 145.0f, 0.95f, 0.0f, -15.0f, 11.0f, 0.0010f, 1),
    AbrPresets(40, 9, 9, 0, 0.0f, 6.60f, 145.0f, 0.95f, 0.0f, -10.0f, 11.0f, 0.0009f, 1),
    AbrPresets(48, 9, 9, 0, 0.0f, 6.60f, 145.0f, 0.95f, 0.0f, -10.0f, 11.0f, 0.0009f, 1),
    AbrPresets(56, 9, 9, 0, 0.0f, 6.60f, 145.0f, 0.95f, 0.0f, -6.0f, 11.0f, 0.0008f, 1),
    AbrPresets(64, 9, 9, 0, 0.0f, 6.60f, 145.0f, 0.95f, 0.0f, -2.0f, 11.0f, 0.0008f, 1),
    AbrPresets(80, 9, 9, 0, 0.0f, 6.60f, 145.0f, 0.95f, 0.0f, 0.0f, 8.0f, 0.0007f, 1),
    AbrPresets(96, 9, 9, 0, 2.50f, 6.60f, 145.0f, 0.95f, 0.0f, 1.0f, 5.5f, 0.0006f, 1),
    AbrPresets(112, 9, 9, 0, 2.25f, 6.60f, 145.0f, 0.95f, 0.0f, 2.0f, 4.5f, 0.0005f, 1),
    AbrPresets(128, 9, 9, 0, 1.95f, 6.40f, 140.0f, 0.95f, 0.0f, 3.0f, 4.0f, 0.0002f, 1),
    AbrPresets(160, 9, 9, 1, 1.79f, 6.00f, 135.0f, 0.95f, -2.0f, 5.0f, 3.5f, 0.0f, 1),
    AbrPresets(192, 9, 9, 1, 1.49f, 5.60f, 125.0f, 0.97f, -4.0f, 7.0f, 3.0f, 0.0f, 0),
    AbrPresets(224, 9, 9, 1, 1.25f, 5.20f, 125.0f, 0.98f, -6.0f, 9.0f, 2.0f, 0.0f, 0),
    AbrPresets(256, 9, 9, 1, 0.97f, 5.20f, 125.0f, 1.00f, -8.0f, 10.0f, 1.0f, 0.0f, 0),
    AbrPresets(320, 9, 9, 1, 0.90f, 5.20f, 125.0f, 1.00f, -10.0f, 12.0f, 0.0f, 0.0f, 0),
)

private fun apply_abr_preset(gfp: LameGlobalFlags, preset: Int, enforce: Int): Int {
    // Variables for the ABR stuff
    val actual_bitrate = preset

    val r = nearestBitrateFullIndex(preset)

    lame_set_VBR(gfp, VBR_ABR)
    lame_set_VBR_mean_bitrate_kbps(gfp, actual_bitrate)
    lame_set_VBR_mean_bitrate_kbps(gfp, min_int(lame_get_VBR_mean_bitrate_kbps(gfp), 320))
    lame_set_VBR_mean_bitrate_kbps(gfp, max_int(lame_get_VBR_mean_bitrate_kbps(gfp), 8))
    lame_set_brate(gfp, lame_get_VBR_mean_bitrate_kbps(gfp))


    // parameters for which there is no proper set/get interface
    if (abr_switch_map[r].safejoint > 0)
        lame_set_exp_nspsytune(gfp, lame_get_exp_nspsytune(gfp) or 2) // safejoint

    if (abr_switch_map[r].sfscale > 0)
        lame_set_sfscale(gfp, 1)


    setOption(enforce, { lame_get_quant_comp(gfp) }, { lame_set_quant_comp(gfp, it) }, abr_switch_map[r].quant_comp, -1)
    setOption(enforce, { lame_get_quant_comp_short(gfp) }, { lame_set_quant_comp_short(gfp, it) }, abr_switch_map[r].quant_comp_s, -1)

    setOption(enforce, { lame_get_msfix(gfp) }, { lame_set_msfix(gfp, it.toDouble()) }, abr_switch_map[r].nsmsfix, -1)

    setOption(enforce, { lame_get_short_threshold_lrm(gfp) }, { lame_set_short_threshold_lrm(gfp, it) }, abr_switch_map[r].st_lrm, -1)
    setOption(enforce, { lame_get_short_threshold_s(gfp) }, { lame_set_short_threshold_s(gfp, it) }, abr_switch_map[r].st_s, -1)

    // ABR seems to have big problems with clipping, especially at low bitrates
    // so we compensate for that here by using a scale value depending on bitrate
    lame_set_scale(gfp, lame_get_scale(gfp) * abr_switch_map[r].scale)

    setOption(enforce, { lame_get_maskingadjust(gfp) }, { lame_set_maskingadjust(gfp, it) }, abr_switch_map[r].masking_adj, 0)
    if (abr_switch_map[r].masking_adj > 0.0f) {
        // C: masking_adj * .9  -- `.9` is a double literal, the product is
        // computed in double and narrowed when passed as a float argument
        setOption(
            enforce, { lame_get_maskingadjust_short(gfp) },
            { lame_set_maskingadjust_short(gfp, it) },
            (abr_switch_map[r].masking_adj.toDouble() * 0.9).toFloat(), 0
        )
    } else {
        setOption(
            enforce, { lame_get_maskingadjust_short(gfp) },
            { lame_set_maskingadjust_short(gfp, it) },
            (abr_switch_map[r].masking_adj.toDouble() * 1.1).toFloat(), 0
        )
    }


    setOption(enforce, { lame_get_ATHlower(gfp) }, { lame_set_ATHlower(gfp, it) }, abr_switch_map[r].ath_lower, 0)
    setOption(enforce, { lame_get_ATHcurve(gfp) }, { lame_set_ATHcurve(gfp, it) }, abr_switch_map[r].ath_curve, -1)

    setOption(enforce, { lame_get_interChRatio(gfp) }, { lame_set_interChRatio(gfp, it) }, abr_switch_map[r].interch, -1)

    // (void) abr_switch_map[r].abr_kbps;

    gfp.internal_flags!!.cfg.minval = (5.0 * (abr_switch_map[r].abr_kbps / 320.0)).toFloat()

    return preset
}


fun apply_preset(gfp: LameGlobalFlags, presetIn: Int, enforce: Int): Int {
    var preset = presetIn

    // translate legacy presets
    when (preset) {
        R3MIX -> {
            preset = V3
            lame_set_VBR(gfp, VBR_MTRH)
        }
        MEDIUM, MEDIUM_FAST -> {
            preset = V4
            lame_set_VBR(gfp, VBR_MTRH)
        }
        STANDARD, STANDARD_FAST -> {
            preset = V2
            lame_set_VBR(gfp, VBR_MTRH)
        }
        EXTREME, EXTREME_FAST -> {
            preset = V0
            lame_set_VBR(gfp, VBR_MTRH)
        }
        INSANE -> {
            preset = 320
            gfp.preset = preset
            apply_abr_preset(gfp, preset, enforce)
            lame_set_VBR(gfp, VBR_OFF)
            return preset
        }
    }

    gfp.preset = preset
    when (preset) {
        V9 -> {
            apply_vbr_preset(gfp, 9, enforce)
            return preset
        }
        V8 -> {
            apply_vbr_preset(gfp, 8, enforce)
            return preset
        }
        V7 -> {
            apply_vbr_preset(gfp, 7, enforce)
            return preset
        }
        V6 -> {
            apply_vbr_preset(gfp, 6, enforce)
            return preset
        }
        V5 -> {
            apply_vbr_preset(gfp, 5, enforce)
            return preset
        }
        V4 -> {
            apply_vbr_preset(gfp, 4, enforce)
            return preset
        }
        V3 -> {
            apply_vbr_preset(gfp, 3, enforce)
            return preset
        }
        V2 -> {
            apply_vbr_preset(gfp, 2, enforce)
            return preset
        }
        V1 -> {
            apply_vbr_preset(gfp, 1, enforce)
            return preset
        }
        V0 -> {
            apply_vbr_preset(gfp, 0, enforce)
            return preset
        }
        else -> {}
    }
    if (8 <= preset && preset <= 320) {
        return apply_abr_preset(gfp, preset, enforce)
    }

    gfp.preset = 0 // no corresponding preset found
    return preset
}
