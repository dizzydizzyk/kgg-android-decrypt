package lame

/*
 * quantize_pvt.c: const scalefac_struct sfBandIndex[9]
 *
 * Layer III scalefactor bands (MPEG1 table B.8 / MPEG2 table B.1).  Index is
 * `samplerate_index + version * 3` style; see the calls in lame.c.
 *
 * Order in the table: 22.05k, 24k, 16k, 44.1k, 48k, 32k, 11.025k, 12k, 8k.
 */
internal val sfBandIndex: Array<ScalefacStruct> = arrayOf(
    // Table B.2.b: 22.05 kHz
    scalefacBands(
        long = intArrayOf(
            0, 6, 12, 18, 24, 30, 36, 44, 54, 66, 80, 96, 116, 140, 168, 200, 238, 284, 336, 396,
            464, 522, 576,
        ),
        short = intArrayOf(0, 4, 8, 12, 18, 24, 32, 42, 56, 74, 100, 132, 174, 192),
    ),
    // Table B.2.c: 24 kHz
    scalefacBands(
        long = intArrayOf(
            0, 6, 12, 18, 24, 30, 36, 44, 54, 66, 80, 96, 114, 136, 162, 194, 232, 278, 332, 394,
            464, 540, 576,
        ),
        short = intArrayOf(0, 4, 8, 12, 18, 26, 36, 48, 62, 80, 104, 136, 180, 192),
    ),
    // Table B.2.a: 16 kHz
    scalefacBands(
        long = intArrayOf(
            0, 6, 12, 18, 24, 30, 36, 44, 54, 66, 80, 96, 116, 140, 168, 200, 238, 284, 336, 396,
            464, 522, 576,
        ),
        short = intArrayOf(0, 4, 8, 12, 18, 26, 36, 48, 62, 80, 104, 134, 174, 192),
    ),
    // Table B.8.b: 44.1 kHz
    scalefacBands(
        long = intArrayOf(
            0, 4, 8, 12, 16, 20, 24, 30, 36, 44, 52, 62, 74, 90, 110, 134, 162, 196, 238, 288, 342,
            418, 576,
        ),
        short = intArrayOf(0, 4, 8, 12, 16, 22, 30, 40, 52, 66, 84, 106, 136, 192),
    ),
    // Table B.8.c: 48 kHz
    scalefacBands(
        long = intArrayOf(
            0, 4, 8, 12, 16, 20, 24, 30, 36, 42, 50, 60, 72, 88, 106, 128, 156, 190, 230, 276, 330,
            384, 576,
        ),
        short = intArrayOf(0, 4, 8, 12, 16, 22, 28, 38, 50, 64, 80, 100, 126, 192),
    ),
    // Table B.8.a: 32 kHz
    scalefacBands(
        long = intArrayOf(
            0, 4, 8, 12, 16, 20, 24, 30, 36, 44, 54, 66, 82, 102, 126, 156, 194, 240, 296, 364, 448,
            550, 576,
        ),
        short = intArrayOf(0, 4, 8, 12, 16, 22, 30, 42, 58, 78, 104, 138, 180, 192),
    ),
    // MPEG-2.5 11.025 kHz
    scalefacBands(
        long = intArrayOf(
            0, 6, 12, 18, 24, 30, 36, 44, 54, 66, 80, 96, 116, 140, 168, 200, 238, 284, 336, 396,
            464, 522, 576,
        ),
        short = intArrayOf(0, 4, 8, 12, 18, 26, 36, 48, 62, 80, 104, 134, 174, 192),
    ),
    // MPEG-2.5 12 kHz
    scalefacBands(
        long = intArrayOf(
            0, 6, 12, 18, 24, 30, 36, 44, 54, 66, 80, 96, 116, 140, 168, 200, 238, 284, 336, 396,
            464, 522, 576,
        ),
        short = intArrayOf(0, 4, 8, 12, 18, 26, 36, 48, 62, 80, 104, 134, 174, 192),
    ),
    // MPEG-2.5 8 kHz
    scalefacBands(
        long = intArrayOf(
            0, 12, 24, 36, 48, 60, 72, 88, 108, 132, 160, 192, 232, 280, 336, 400, 476, 566, 568,
            570, 572, 574, 576,
        ),
        short = intArrayOf(0, 8, 16, 24, 36, 52, 72, 96, 124, 160, 162, 164, 166, 192),
    ),
)

private fun scalefacBands(long: IntArray, short: IntArray): ScalefacStruct =
    ScalefacStruct().also {
        long.copyInto(it.l)
        short.copyInto(it.s)
        // psfb21 / psfb12 pseudo sub bands are all zero in the C table
    }
