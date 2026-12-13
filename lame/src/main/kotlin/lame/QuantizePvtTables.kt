package lame

/*
 * Generated from LAME 3.100 libmp3lame/quantize_pvt.c by tools/transcribe.py.
 * Values are transcribed verbatim; do not edit by hand.
 */

// quantize_pvt.c:51  int nr_of_sfb_block[6][3][4]  (6 blocks)
internal val nr_of_sfb_block: Array<Array<IntArray>> = arrayOf(
    arrayOf(
        intArrayOf(
            6, 5, 5, 5
        ),
        intArrayOf(
            9, 9, 9, 9
        ),
        intArrayOf(
            6, 9, 9, 9
        ),
    ),
    arrayOf(
        intArrayOf(
            6, 5, 7, 3
        ),
        intArrayOf(
            9, 9, 12, 6
        ),
        intArrayOf(
            6, 9, 12, 6
        ),
    ),
    arrayOf(
        intArrayOf(
            11, 10, 0, 0
        ),
        intArrayOf(
            18, 18, 0, 0
        ),
        intArrayOf(
            15, 18, 0, 0
        ),
    ),
    arrayOf(
        intArrayOf(
            7, 7, 7, 0
        ),
        intArrayOf(
            12, 12, 12, 0
        ),
        intArrayOf(
            6, 15, 12, 0
        ),
    ),
    arrayOf(
        intArrayOf(
            6, 6, 6, 3
        ),
        intArrayOf(
            12, 9, 9, 6
        ),
        intArrayOf(
            6, 12, 9, 6
        ),
    ),
    arrayOf(
        intArrayOf(
            8, 8, 5, 0
        ),
        intArrayOf(
            15, 12, 9, 0
        ),
        intArrayOf(
            6, 18, 9, 0
        ),
    ),
)

// quantize_pvt.c:86  int pretab[SBMAX_l]  (22 entries)
internal val pretab: IntArray = intArrayOf(
    0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 3, 3, 3, 2, 0
)

// quantize_pvt.c:325  float payload_long[2][4]  (2 rows)
internal val payload_long: Array<FloatArray> = arrayOf(
    floatArrayOf(
        -0.000f, -0.000f, -0.000f, +0.000f
    ),
    floatArrayOf(
        -0.500f, -0.250f, -0.025f, +0.500f
    ),
)

// quantize_pvt.c:329  float payload_short[2][4]  (2 rows)
internal val payload_short: Array<FloatArray> = arrayOf(
    floatArrayOf(
        -0.000f, -0.000f, -0.000f, +0.000f
    ),
    floatArrayOf(
        -2.000f, -1.000f, -0.050f, +0.500f
    ),
)

// quantize_pvt.c:434  int add_bits[2]  (2 entries)
internal val add_bits: IntArray = intArrayOf(
    0, 0
)
