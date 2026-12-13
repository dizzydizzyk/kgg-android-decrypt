package lame

/*
 * version.c -- version strings.
 *
 * Baseline is LAME 4.0 (released July 2026).  The short and "very short"
 * strings are binary-compatibility critical: `get_lame_short_version()` is
 * written into the ancillary stuffing of every frame by bitstream.c, and
 * `get_lame_tag_encoder_short_version()` fills the fixed 9-byte encoder field
 * of the LAME tag.  They use LAME_MAJOR_VERSION=4, LAME_MINOR_VERSION=0,
 * LAME_TYPE_VERSION=release, LAME_PATCH_VERSION=0, so P == " ".
 */

const val LAME_VERSION_SHORT = "4.0"
const val LAME_VERSION = "4.0"
const val LAME_URL = "https://lame.sourceforge.io"

/** version.c: get_lame_short_version() */
fun get_lame_short_version(): String = LAME_VERSION_SHORT

/** version.c: get_lame_very_short_version() -- used in the VBR tag. */
fun get_lame_very_short_version(): String = "LAME4.0 "

/** version.c: get_lame_tag_encoder_short_version() -- fixed 9-byte field. */
fun get_lame_tag_encoder_short_version(): String = "LAME4.0 "

/** version.c: get_lame_version() */
fun get_lame_version(): String = "LAME ${LAME_VERSION} (${LAME_URL})"

/**
 * ERRORF/MSGF/DEBUGF from util.h.  LAME only prints diagnostics through these;
 * they never influence the encoded bytes, so the port keeps them side-effect
 * free unless a diagnostic sink is installed.
 */
object LameLog {
    private val EMPTY_ARGS = emptyArray<Any?>()
    var sink: ((String) -> Unit)? = null

    fun errorf(gfc: LameInternalFlags?, msg: String) {
        val cb = gfc?.report_err
        if (cb != null) cb(msg, EMPTY_ARGS) else sink?.invoke(msg)
    }

    fun msgf(gfc: LameInternalFlags?, msg: String) {
        val cb = gfc?.report_msg
        if (cb != null) cb(msg, EMPTY_ARGS) else sink?.invoke(msg)
    }

    fun debugf(gfc: LameInternalFlags?, msg: String) {
        val cb = gfc?.report_dbg
        if (cb != null) cb(msg, EMPTY_ARGS) else sink?.invoke(msg)
    }
}

fun ERRORF(gfc: LameInternalFlags?, msg: String) = LameLog.errorf(gfc, msg)
fun MSGF(gfc: LameInternalFlags?, msg: String) = LameLog.msgf(gfc, msg)
fun DEBUGF(gfc: LameInternalFlags?, msg: String) = LameLog.debugf(gfc, msg)
