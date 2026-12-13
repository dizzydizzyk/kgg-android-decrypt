package lame

/*
 * Generated from LAME 3.100 libmp3lame/psymodel.c by tools/transcribe.py.
 * Values are transcribed verbatim; do not edit by hand.
 *
 * Hand corrections applied after generation (see the notes on each entry):
 *   - dropped `en_short`, `ns_attacks` and `partition`: those are mutable
 *     *local* variables of psymodel.c, not literal tables, so they live in
 *     PsyModel.kt as locals;
 *   - added `table2` and `fircoef`, which the transcriber skipped because their
 *     initialisers are constant *expressions* (`1.33352 * 1.33352`).  Each
 *     element below is the exact binary32 value the C compiler produces for
 *     that double expression, with the original expression kept in a comment;
 *   - added the three file-scope `static const FLOAT` scalars `ma_max_i1`,
 *     `ma_max_i2`, `ma_max_m`.
 */

// psymodel.c:263  FLOAT tab[]  (9 entries)
internal val tab: FloatArray = floatArrayOf(
    1.0f, 0.79433f, 0.63096f, 0.63096f, 0.63096f, 0.63096f, 0.63096f, 0.25119f, 0.11749f
)

// psymodel.c:275  int tab_mask_add_delta[]  (9 entries)
internal val tab_mask_add_delta: IntArray = intArrayOf(
    2, 2, 2, 1, 1, 1, 0, 0, -1
)

// psymodel.c:251-255  static const FLOAT ma_max_i1 / ma_max_i2 / ma_max_m
// The C literals are the decimal forms of pow(10, 9/16), pow(10, 24/16) and
// pow(10, 15/10); binary32 of those literals is what the C build stores.
internal const val ma_max_i1: FLOAT = 3.6517413f // 3.6517412725483771
internal const val ma_max_i2: FLOAT = 31.622776f // 31.622776601683793
internal const val ma_max_m: FLOAT = 31.622776f // 31.622776601683793

// psymodel.c:307  FLOAT table2[]  (10 entries) -- vbrpsy_mask_add()
// Each element is `X * X` evaluated in double and narrowed to FLOAT.
internal val table2: FloatArray = floatArrayOf(
    1.7782756f, // 1.33352 * 1.33352
    1.8463103f, // 1.35879 * 1.35879
    1.9169511f, // 1.38454 * 1.38454
    1.9459413f, // 1.39497 * 1.39497
    1.975374f, // 1.40548 * 1.40548
    1.8325037f, // 1.3537 * 1.3537
    1.6999466f, // 1.30382 * 1.30382
    1.4962428f, // 1.22321 * 1.22321
    1.3169398f, // 1.14758 * 1.14758
    1.0f, // 1
)

// psymodel.c:472  FLOAT regcoef_s[]  (12 entries) -- pecalc_s()
internal val regcoef_s: FloatArray = floatArrayOf(
    11.8f, 13.6f, 17.2f, 32.0f, 46.5f, 51.3f, 57.5f, 67.1f, 71.5f, 84.6f, 97.6f, 130.0f
)

// psymodel.c:517  FLOAT regcoef_l[]  (21 entries) -- pecalc_l()
internal val regcoef_l: FloatArray = floatArrayOf(
    6.8f, 5.8f, 5.8f, 6.4f, 6.5f, 9.9f, 12.1f, 14.4f, 15.0f, 18.9f, 21.6f, 26.9f, 34.2f, 40.2f, 46.8f, 56.5f,
    60.7f, 73.9f, 85.7f, 93.4f, 126.1f
)

// psymodel.c:788  FLOAT fircoef[]  (10 entries) -- vbrpsy_attack_detection()
// Each element is `literal * 2` evaluated in double and narrowed to FLOAT.
internal val fircoef: FloatArray = floatArrayOf(
    -1.730326e-17f, // -8.65163e-18 * 2
    -0.01703172f, // -0.00851586 * 2
    -1.349528e-17f, // -6.74764e-18 * 2
    0.0418072f, // 0.0209036 * 2
    -6.73278e-17f, // -3.36639e-17 * 2
    -0.0876324f, // -0.0438162 * 2
    -3.0835e-17f, // -1.54175e-17 * 2
    0.1863476f, // 0.0931738 * 2
    -1.104424e-16f, // -5.52212e-17 * 2
    -0.627638f, // -0.313819 * 2
)

// psymodel.c:2139  float sk[]  (11 entries) -- psymodel_init()
internal val sk: FloatArray = floatArrayOf(
    -7.4f, -7.4f, -7.4f, -9.5f, -7.4f, -6.1f, -5.5f, -4.7f, -4.7f, -4.7f, -4.7f
)
