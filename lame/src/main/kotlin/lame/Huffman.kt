package lame

/*
 * tables.h / tables.c -- Huffman code table descriptors.
 *
 *   struct huffcodetab { const unsigned int xlen; linmax; const uint16_t *table; const uint8_t *hlen; };
 *   const struct huffcodetab ht[HTN];
 *
 * Hand written because the C form is an array of structs; the numeric payload
 * itself lives in the generated Tables.kt.
 */

const val HTN = 34

class HuffCodeTab(
    val xlen: Int,
    val linmax: Int,
    val table: IntArray?,
    val hlen: IntArray?,
)

internal val ht: Array<HuffCodeTab> = arrayOf(
    HuffCodeTab(0, 0, null, null),
    HuffCodeTab(2, 0, t1HB, t1l),
    HuffCodeTab(3, 0, t2HB, t2l),
    HuffCodeTab(3, 0, t3HB, t3l),
    HuffCodeTab(0, 0, null, null), // apparently not used
    HuffCodeTab(4, 0, t5HB, t5l),
    HuffCodeTab(4, 0, t6HB, t6l),
    HuffCodeTab(6, 0, t7HB, t7l),
    HuffCodeTab(6, 0, t8HB, t8l),
    HuffCodeTab(6, 0, t9HB, t9l),
    HuffCodeTab(8, 0, t10HB, t10l),
    HuffCodeTab(8, 0, t11HB, t11l),
    HuffCodeTab(8, 0, t12HB, t12l),
    HuffCodeTab(16, 0, t13HB, t13l),
    HuffCodeTab(0, 0, null, t16_5l), // apparently not used
    HuffCodeTab(16, 0, t15HB, t15l),

    HuffCodeTab(1, 1, t16HB, t16l),
    HuffCodeTab(2, 3, t16HB, t16l),
    HuffCodeTab(3, 7, t16HB, t16l),
    HuffCodeTab(4, 15, t16HB, t16l),
    HuffCodeTab(6, 63, t16HB, t16l),
    HuffCodeTab(8, 255, t16HB, t16l),
    HuffCodeTab(10, 1023, t16HB, t16l),
    HuffCodeTab(13, 8191, t16HB, t16l),

    HuffCodeTab(4, 15, t24HB, t24l),
    HuffCodeTab(5, 31, t24HB, t24l),
    HuffCodeTab(6, 63, t24HB, t24l),
    HuffCodeTab(7, 127, t24HB, t24l),
    HuffCodeTab(8, 255, t24HB, t24l),
    HuffCodeTab(9, 511, t24HB, t24l),
    HuffCodeTab(11, 2047, t24HB, t24l),
    HuffCodeTab(13, 8191, t24HB, t24l),

    HuffCodeTab(0, 0, t32HB, t32l),
    HuffCodeTab(0, 0, t33HB, t33l),
)

fun lame_get_bitrate(mpeg_version: Int, table_index: Int): Int {
    if (mpeg_version in 0..2 && table_index in 0..15) {
        return bitrate_table[mpeg_version][table_index]
    }
    return -1
}

fun lame_get_samplerate(mpeg_version: Int, table_index: Int): Int {
    if (mpeg_version in 0..2 && table_index in 0..3) {
        return samplerate_table[mpeg_version][table_index]
    }
    return -1
}
