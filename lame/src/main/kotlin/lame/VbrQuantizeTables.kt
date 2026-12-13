package lame

/*
 * Generated from LAME 4.0 libmp3lame/vbrquantize.c by tools/transcribe.py
 * (`--top-level-only --comment-source libmp3lame/vbrquantize.c`) and trimmed by
 * hand: the helper also transcribed the function-local `int max_nbits_ch[2][2]`
 * style declarations, which are locals of VBR_encode_frame(), not file scope.
 * Values are transcribed verbatim; do not edit by hand.
 *
 * The C declarations are `static const uint8_t`, so they are IntArray here (the
 * port keeps C's integer promotions; everything indexes and compares as int).
 */

// vbrquantize.c:569  uint8_t max_range_short[SBMAX_s * 3]  (39 entries)
internal val max_range_short: IntArray = intArrayOf(
    15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7,
    7, 7, 7, 7, 7, 7, 7, 0, 0, 0
)

// vbrquantize.c:575  uint8_t max_range_long[SBMAX_l]  (22 entries)
internal val max_range_long: IntArray = intArrayOf(
    15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 0
)

// vbrquantize.c:579  uint8_t max_range_long_lsf_pretab[SBMAX_l]  (22 entries)
internal val max_range_long_lsf_pretab: IntArray = intArrayOf(
    7, 7, 7, 7, 7, 7, 3, 3, 3, 3, 3, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0
)
