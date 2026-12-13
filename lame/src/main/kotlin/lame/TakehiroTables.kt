package lame

/*
 * takehiro.c constant tables that other modules reference directly.
 * The full takehiro.c port (quantisation, bit counting, huffman) lives in
 * Takehiro.kt; these two tables are needed by bitstream.c as well.
 */

// takehiro.c: const int slen1_tab[16]
internal val slen1_tab: IntArray =
    intArrayOf(0, 0, 0, 0, 3, 1, 1, 1, 2, 2, 2, 3, 3, 3, 4, 4)

// takehiro.c: const int slen2_tab[16]
internal val slen2_tab: IntArray =
    intArrayOf(0, 1, 2, 3, 0, 1, 2, 3, 1, 2, 3, 1, 2, 3, 2, 3)
