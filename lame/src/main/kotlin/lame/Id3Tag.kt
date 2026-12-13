package lame

/*
 * id3tag.c -- the subset of ID3 writing that the encoder path needs.
 *
 * Ported from LAME 4.0 libmp3lame/id3tag.c: the tag-spec flag constants,
 * set_text_field(), lame_get_id3v1_tag(), id3tag_write_v1() and the entry
 * point of id3tag_write_v2().
 *
 * The CLI writes no ID3 fields by default (`lame` only emits a tag when the
 * user passes --tt/--ta/...), so with the default flags every entry point here
 * returns 0 and contributes no bytes -- exactly like the C build.  The full
 * ID3v2 frame writer (album art, UTF-16 frames, 2.4) is NOT ported; see
 * PORTING.md, "not ported" list.
 */

// id3tag.h: tag_spec flags
const val CHANGED_FLAG = 1u shl 0
const val ADD_V2_FLAG = 1u shl 1
const val V1_ONLY_FLAG = 1u shl 2
const val V2_ONLY_FLAG = 1u shl 3
const val SPACE_V1_FLAG = 1u shl 4
const val PAD_V2_FLAG = 1u shl 5
const val V2_4_UTF8_FLAG = 1u shl 6

internal fun test_tag_spec_flags(gfc: LameInternalFlags, flags: UInt): Boolean =
    (gfc.tag_spec.flags and flags) != 0u

/** id3tag.c: set_text_field() */
private fun set_text_field(field: ByteArray, offset: Int, text: String?, sizeIn: Int, pad: Int): Int {
    var p = offset
    var size = sizeIn
    var idx = 0
    while (size-- > 0) {
        if (text != null && idx < text.length) {
            field[p++] = text[idx].code.toByte()
            idx++
        } else {
            field[p++] = pad.toByte()
        }
    }
    return p
}

/** id3tag.c: lame_get_id3v1_tag() -- returns 0 when no tag was requested. */
fun lame_get_id3v1_tag(gfp: LameGlobalFlags?, buffer: ByteArray, size: Int): Int {
    val tag_size = 128

    if (gfp == null) return 0
    if (size < tag_size || buffer.size < tag_size) return tag_size
    val gfc = gfp.internal_flags ?: return 0
    if (test_tag_spec_flags(gfc, V2_ONLY_FLAG)) return 0

    if (test_tag_spec_flags(gfc, CHANGED_FLAG)) {
        var p = 0
        val pad = if (test_tag_spec_flags(gfc, SPACE_V1_FLAG)) ' '.code else 0
        val spec = gfc.tag_spec

        // set tag identifier
        buffer[p++] = 'T'.code.toByte()
        buffer[p++] = 'A'.code.toByte()
        buffer[p++] = 'G'.code.toByte()
        // set each field in tag
        p = set_text_field(buffer, p, spec.title, 30, pad)
        p = set_text_field(buffer, p, spec.artist, 30, pad)
        p = set_text_field(buffer, p, spec.album, 30, pad)
        val year = spec.year.toString()
        p = set_text_field(buffer, p, if (spec.year != 0) year else null, 4, pad)
        // limit comment field to 28 bytes if a track is specified
        p = set_text_field(buffer, p, spec.comment, if (spec.track_id3v1 != 0) 28 else 30, pad)
        if (spec.track_id3v1 != 0) {
            // clear the next byte to indicate a version 1.1 tag
            buffer[p++] = 0
            buffer[p++] = spec.track_id3v1.toByte()
        }
        buffer[p++] = spec.genre_id3v1.toByte()
        return tag_size
    }
    return 0
}

/** id3tag.c: id3tag_write_v1() */
fun id3tag_write_v1(gfp: LameGlobalFlags?): Int {
    if (gfp == null || gfp.internal_flags == null) return 0
    val gfc = gfp.internal_flags!!

    val tag = ByteArray(128)
    val n = lame_get_id3v1_tag(gfp, tag, tag.size)
    if (n > tag.size) return 0
    // write tag directly into bitstream at current position
    for (i in 0 until n) {
        add_dummy_byte(gfc, tag[i].toInt() and 0xFF, 1)
    }
    return n // tag has fixed size of 128 bytes
}

/**
 * id3tag.c: id3tag_write_v2()
 *
 * Returns the number of bytes appended to the bitstream.  The port implements
 * the "nothing to write" path faithfully; the full ID3v2 writer is not ported,
 * so a run that actually sets v2 fields reports it through [LameLog].
 */
fun id3tag_write_v2(gfp: LameGlobalFlags?): Int {
    if (gfp == null || gfp.internal_flags == null) return 0
    val gfc = gfp.internal_flags!!
    if (test_tag_spec_flags(gfc, V1_ONLY_FLAG)) return 0
    if (!test_tag_spec_flags(gfc, CHANGED_FLAG)) return 0

    val spec = gfc.tag_spec
    val titleLen = spec.title?.length ?: 0
    val artistLen = spec.artist?.length ?: 0
    val albumLen = spec.album?.length ?: 0
    val commentLen = spec.comment?.length ?: 0

    var usev2 = test_tag_spec_flags(gfc, ADD_V2_FLAG or V2_ONLY_FLAG)
    if (titleLen > 30 || artistLen > 30 || albumLen > 30 || commentLen > 30 ||
        (spec.track_id3v1 != 0 && commentLen > 28)
    ) {
        usev2 = true
    }
    if (!usev2) return 0

    ERRORF(gfc, "ID3v2 writing is not ported; no tag was written")
    return 0
}
