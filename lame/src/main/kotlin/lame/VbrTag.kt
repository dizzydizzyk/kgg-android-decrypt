package lame

/*
 * VbrTag.c -- Xing/Info VBR tagging for LAME, transcribed from LAME 4.0.
 *
 * Layout of the tag frame (all tag fields are big endian):
 *
 *   byte   0 .. 3   MPEG frame header of the tag frame (see
 *                   setLameTagFrameHeader); the frame is sized so that the
 *                   whole LAME header fits into the ancillary data
 *   byte  sideinfo_len
 *                "Xing" (VBR) or "Info" (CBR)
 *              +4  header flags (always FRAMES|BYTES|TOC|VBR_SCALE = 0x0F here)
 *              +4  total number of audio frames
 *              +4  total stream size in bytes (nBytesWritten + TotalFrameSize)
 *              +100 table of contents, NUMTOCENTRIES entries, seek point for
 *                   i% of the duration = (toc[i]/256.0) * stream bytes
 *   --- then PutLameVBR(), relative to the start of the LAME tag ---
 *              +0   VBR quality (100 - 10*VBR_q - quality), 4 bytes
 *              +4   encoder version, fixed 9-byte field (LAME 4.0:
 *                   "LAME4.0 " NUL -- get_lame_tag_encoder_short_version())
 *              +13  revision << 4 | VBR method
 *              +14  lowpass frequency / 100 Hz
 *              +15  peak signal amplitude, 4 bytes
 *              +19  radio ReplayGain, 2 bytes
 *              +21  audiophile ReplayGain, 2 bytes
 *              +23  flags: ATH type | exp-nspsytune | safe joint | nogap
 *              +24  ABR/bitrate, 255 means "not an ABR stream"
 *              +25  encoder delay (12 bit) and encoder padding (12 bit)
 *              +28  misc: noise shaping | stereo mode | non-optimal | source rate
 *              +29  unused (revision 0)
 *              +30  preset used, 2 bytes
 *              +32  music length (stream size), 4 bytes
 *              +36  music CRC-16, 2 bytes
 *              +38  CRC-16 of the tag, 2 bytes
 *   --- 40 bytes total, LAMEHEADERSIZE = 120 + 36 = 156 bytes ---
 *
 * The file I/O part of VbrTag.c (PutVbrTag, skipId3v2) lives in the JVM-only
 * `lame.cli.VbrTagIO` so this file stays platform independent.
 */

/* VbrTag.h */
const val FRAMES_FLAG = 0x0001
const val BYTES_FLAG = 0x0002
const val TOC_FLAG = 0x0004
const val VBR_SCALE_FLAG = 0x0008
const val NUMTOCENTRIES = 100

/*
 *    4 bytes for Header Tag
 *    4 bytes for Header Flags
 *  100 bytes for entry (NUMTOCENTRIES)
 *    4 bytes for FRAME SIZE
 *    4 bytes for STREAM_SIZE
 *    4 bytes for VBR SCALE. a VBR quality indicator: 0=best 100=worst
 *   20 bytes for LAME tag.  for example, "LAME3.12 (beta 6)"
 * ___________
 *  140 bytes
 */
const val VBRHEADERSIZE = NUMTOCENTRIES + 4 + 4 + 4 + 4 + 4

const val LAMEHEADERSIZE = VBRHEADERSIZE + 9 + 1 + 1 + 8 + 1 + 1 + 3 + 1 + 1 + 2 + 4 + 2 + 2

/* the size of the Xing header (MPEG1 and MPEG2) in kbps */
private const val XING_BITRATE1 = 128
private const val XING_BITRATE2 = 64
private const val XING_BITRATE25 = 32

/** InitVbrTag(): or 0xB40, the max freeformat 640 32kHz framesize. */
const val MAXFRAMESIZE = 2880

private const val VBRTAG_XING = "Xing"
private const val VBRTAG_INFO = "Info"

/**
 * VbrTag.h: `VBRTAGDATA` -- receives the extracted header (GetVbrTag).
 *
 * `toc` may be null if the caller does not want the table of contents.
 */
class VBRTAGDATA {
    var h_id = 0            /* from MPEG header, 0=MPEG2, 1=MPEG1 */
    var samprate = 0        /* determined from MPEG header */
    var flags = 0           /* from Vbr header data */
    var frames = 0          /* total bit stream frames from Vbr header data */
    var bytes = 0           /* total bit stream bytes from Vbr header data */
    var vbr_scale = 0       /* encoded vbr scale from Vbr header data */
    var toc: ByteArray? = null /* may be null if toc not desired */
    var headersize = 0      /* size of VBR header, in bytes */
    var enc_delay = 0       /* encoder delay */
    var enc_padding = 0     /* encoder padding added at end of stream */
}

/***********************************************************************
 *  Robert Hegemann 2001-01-17
 ***********************************************************************/

/** VbrTag.c: addVbr() */
private fun addVbr(v: VBRSeekInfo, bitrate: Int) {
    v.nVbrNumFrames++
    v.sum += bitrate
    v.seen++

    if (v.seen < v.want) {
        return
    }

    if (v.pos < v.size) {
        v.bag!![v.pos] = v.sum
        v.pos++
        v.seen = 0
    }
    if (v.pos == v.size) {
        var i = 1
        while (i < v.size) {
            v.bag!![i / 2] = v.bag!![i]
            i += 2
        }
        v.want *= 2
        v.pos /= 2
    }
}

/** VbrTag.c: Xing_seek_table() */
private fun Xing_seek_table(v: VBRSeekInfo, t: ByteArray) {
    if (v.pos <= 0)
        return

    for (i in 1 until NUMTOCENTRIES) {
        /* float j = i / (float) NUMTOCENTRIES, act, sum; */
        val j = i.toFloat() / NUMTOCENTRIES.toFloat()
        var indx = floor((j * v.pos.toFloat()).toDouble()).toInt()
        if (indx > v.pos - 1)
            indx = v.pos - 1
        val act = v.bag!![indx].toFloat()
        val sum = v.sum.toFloat()
        var seek_point = (256.0 * act.toDouble() / sum.toDouble()).toInt()
        if (seek_point > 255)
            seek_point = 255
        t[i] = seek_point.toByte()
    }
}

/****************************************************************************
 * AddVbrFrame: Add VBR entry, used to fill the VBR the TOC entries
 * Paramters:
 *      nStreamPos: how many bytes did we write to the bitstream so far
 *                              (in Bytes NOT Bits)
 ****************************************************************************
*/
fun AddVbrFrame(gfc: LameInternalFlags) {
    val kbps = bitrate_table[gfc.cfg.version][gfc.ov_enc.bitrate_index]
    // assert(gfc->VBR_seek_table.bag);
    addVbr(gfc.VBR_seek_table, kbps)
}

/*-------------------------------------------------------------*/
/** VbrTag.c: ExtractI4() -- big endian extract. */
internal fun ExtractI4(buf: ByteArray, off: Int = 0): Int {
    var x = buf[off].toInt() and 0xFF
    x = x shl 8
    x = x or (buf[off + 1].toInt() and 0xFF)
    x = x shl 8
    x = x or (buf[off + 2].toInt() and 0xFF)
    x = x shl 8
    x = x or (buf[off + 3].toInt() and 0xFF)
    return x
}

/** VbrTag.c: CreateI4() -- big endian create. */
internal fun CreateI4(buf: ByteArray, off: Int, nValue: Int) {
    buf[off] = ((nValue ushr 24) and 0xff).toByte()
    buf[off + 1] = ((nValue ushr 16) and 0xff).toByte()
    buf[off + 2] = ((nValue ushr 8) and 0xff).toByte()
    buf[off + 3] = (nValue and 0xff).toByte()
}

/** VbrTag.c: CreateI2() -- big endian create. */
internal fun CreateI2(buf: ByteArray, off: Int, nValue: Int) {
    buf[off] = ((nValue ushr 8) and 0xff).toByte()
    buf[off + 1] = (nValue and 0xff).toByte()
}

/** VbrTag.c: IsVbrTag() -- check for magic strings. */
internal fun IsVbrTag(buf: ByteArray, off: Int = 0): Boolean {
    val isTag0 = buf[off] == VBRTAG_XING[0].code.toByte() &&
        buf[off + 1] == VBRTAG_XING[1].code.toByte() &&
        buf[off + 2] == VBRTAG_XING[2].code.toByte() &&
        buf[off + 3] == VBRTAG_XING[3].code.toByte()
    val isTag1 = buf[off] == VBRTAG_INFO[0].code.toByte() &&
        buf[off + 1] == VBRTAG_INFO[1].code.toByte() &&
        buf[off + 2] == VBRTAG_INFO[2].code.toByte() &&
        buf[off + 3] == VBRTAG_INFO[3].code.toByte()

    return isTag0 || isTag1
}

/**
 * VbrTag.c: `#define SHIFT_IN_BITS_VALUE(x,n,v) ( x = (x << (n)) | ( (v) & ~(-1 << (n)) ) )`
 *
 * The macro operates on an `unsigned char` lvalue, so every assignment is
 * truncated to 8 bits; `cur` is the byte's current (promoted) value.
 */
private fun shiftInBitsValue(cur: Int, n: Int, v: Int): Int =
    ((cur shl n) or (v and (-1 shl n).inv())) and 0xFF

/** VbrTag.c: setLameTagFrameHeader() */
internal fun setLameTagFrameHeader(gfc: LameInternalFlags, buffer: ByteArray) {
    val cfg = gfc.cfg
    val eov = gfc.ov_enc
    var abyte: Int
    var bbyte: Int

    /* SHIFT_IN_BITS_VALUE(buffer[0], 8u, 0xffu) -- overwritten by 0xff below */
    shiftInBitsValue(buffer[0].toInt() and 0xFF, 8, 0xff)

    var b2 = buffer[1].toInt() and 0xFF
    b2 = shiftInBitsValue(b2, 3, 7)
    b2 = shiftInBitsValue(b2, 1, if (cfg.samplerate_out < 16000) 0 else 1)
    b2 = shiftInBitsValue(b2, 1, cfg.version)
    b2 = shiftInBitsValue(b2, 2, 4 - 3)
    b2 = shiftInBitsValue(b2, 1, if (cfg.error_protection == 0) 1 else 0)

    var b3 = buffer[2].toInt() and 0xFF
    b3 = shiftInBitsValue(b3, 4, eov.bitrate_index)
    b3 = shiftInBitsValue(b3, 2, cfg.samplerate_index)
    b3 = shiftInBitsValue(b3, 1, 0)
    b3 = shiftInBitsValue(b3, 1, cfg.extension)

    var b4 = buffer[3].toInt() and 0xFF
    b4 = shiftInBitsValue(b4, 2, cfg.mode)
    b4 = shiftInBitsValue(b4, 2, eov.mode_ext)
    b4 = shiftInBitsValue(b4, 1, cfg.copyright)
    b4 = shiftInBitsValue(b4, 1, cfg.original)
    b4 = shiftInBitsValue(b4, 2, cfg.emphasis)

    buffer[1] = b2.toByte()
    buffer[2] = b3.toByte()
    buffer[3] = b4.toByte()

    /* the default VBR header. 48 kbps layer III, no padding, no crc */
    /* but sampling freq, mode andy copyright/copy protection taken */
    /* from first valid frame */
    buffer[0] = 0xff.toByte()
    abyte = (buffer[1].toInt() and 0xFF) and 0xf1
    run {
        val bitrate: Int
        if (1 == cfg.version) {
            bitrate = XING_BITRATE1
        } else {
            if (cfg.samplerate_out < 16000)
                bitrate = XING_BITRATE25
            else
                bitrate = XING_BITRATE2
        }

        var br = bitrate
        if (cfg.vbr == VBR_OFF)
            br = cfg.avg_bitrate

        if (cfg.free_format != 0)
            bbyte = 0x00
        else
            bbyte = 16 * BitrateIndex(br, cfg.version, cfg.samplerate_out)
    }

    /* Use as much of the info from the real frames in the
     * Xing header:  samplerate, channels, crc, etc...
     */
    if (cfg.version == 1) {
        /* MPEG1 */
        buffer[1] = (abyte or 0x0a).toByte() /* was 0x0b; */
        abyte = (buffer[2].toInt() and 0xFF) and 0x0d /* AF keep also private bit */
        buffer[2] = ((bbyte and 0xFF) or abyte).toByte() /* 64kbs MPEG1 frame */
    } else {
        /* MPEG2 */
        buffer[1] = (abyte or 0x02).toByte() /* was 0x03; */
        abyte = (buffer[2].toInt() and 0xFF) and 0x0d /* AF keep also private bit */
        buffer[2] = ((bbyte and 0xFF) or abyte).toByte() /* 64kbs MPEG2 frame */
    }
}

/**
 * VbrTag.c: GetVbrTag() -- parse a Xing/Info tag out of a frame buffer.
 *
 * `buf` starts at the first byte of the MPEG frame header; `offset` replaces
 * the C pointer arithmetic.
 */
fun GetVbrTag(pTagData: VBRTAGDATA, buf: ByteArray, offset: Int = 0): Int {
    var i: Int
    val head_flags: Int
    var h_bitrate: Int
    var h_id: Int
    var h_mode: Int
    var h_sr_index: Int
    var h_layer: Int
    var enc_delay: Int
    var enc_padding: Int
    var bp = offset

    /* get Vbr header data */
    pTagData.flags = 0

    /* get selected MPEG header data */
    h_layer = (buf[bp + 1].toInt() shr 1) and 3
    if (h_layer != 0x01) {
        /* the following code assumes Layer-3, so give up here */
        return 0
    }
    h_id = (buf[bp + 1].toInt() shr 3) and 1
    h_sr_index = (buf[bp + 2].toInt() shr 2) and 3
    h_mode = (buf[bp + 3].toInt() shr 6) and 3
    h_bitrate = (buf[bp + 2].toInt() shr 4) and 0xf
    h_bitrate = bitrate_table[h_id][h_bitrate]

    /* check for FFE syncword */
    if (((buf[bp + 1].toInt() and 0xFF) shr 4) == 0xE)
        pTagData.samprate = samplerate_table[2][h_sr_index]
    else
        pTagData.samprate = samplerate_table[h_id][h_sr_index]

    /*  determine offset of header */
    if (h_id != 0) {
        /* mpeg1 */
        if (h_mode != 3)
            bp += (32 + 4)
        else
            bp += (17 + 4)
    } else {
        /* mpeg2 */
        if (h_mode != 3)
            bp += (17 + 4)
        else
            bp += (9 + 4)
    }

    if (!IsVbrTag(buf, bp))
        return 0

    bp += 4

    pTagData.h_id = h_id

    head_flags = ExtractI4(buf, bp)
    pTagData.flags = head_flags
    bp += 4 /* get flags */

    if ((head_flags and FRAMES_FLAG) != 0) {
        pTagData.frames = ExtractI4(buf, bp)
        bp += 4
    }

    if ((head_flags and BYTES_FLAG) != 0) {
        pTagData.bytes = ExtractI4(buf, bp)
        bp += 4
    }

    if ((head_flags and TOC_FLAG) != 0) {
        val toc = pTagData.toc
        if (toc != null) {
            i = 0
            while (i < NUMTOCENTRIES) {
                toc[i] = buf[bp + i]
                i++
            }
        }
        bp += NUMTOCENTRIES
    }

    pTagData.vbr_scale = -1

    if ((head_flags and VBR_SCALE_FLAG) != 0) {
        pTagData.vbr_scale = ExtractI4(buf, bp)
        bp += 4
    }

    pTagData.headersize = ((h_id + 1) * 72000 * h_bitrate) / pTagData.samprate

    bp += 21
    if (bp + 2 < buf.size) {
        enc_delay = (buf[bp].toInt() and 0xFF) shl 4
        enc_delay += (buf[bp + 1].toInt() and 0xFF) shr 4
        enc_padding = ((buf[bp + 1].toInt() and 0xFF) and 0x0F) shl 8
        enc_padding += buf[bp + 2].toInt() and 0xFF
    } else {
        enc_delay = -1
        enc_padding = -1
    }
    /* check for reasonable values (this may be an old Xing header, */
    /* not a INFO tag) */
    if (enc_delay < 0 || enc_delay > 3000)
        enc_delay = -1
    if (enc_padding < 0 || enc_padding > 3000)
        enc_padding = -1

    pTagData.enc_delay = enc_delay
    pTagData.enc_padding = enc_padding

    return 1 /* success */
}

/****************************************************************************
 * InitVbrTag: Initializes the header, and write empty frame to stream
 * Paramters:
 *                              fpStream: pointer to output file stream
 *                              nMode   : Channel Mode: 0=STEREO 1=JS 2=DS 3=MONO
 ****************************************************************************
*/
fun InitVbrTag(gfp: LameGlobalFlags): Int {
    val gfc = gfp.internal_flags!!
    val cfg = gfc.cfg
    var kbps_header: Int

    /*
     * Xing VBR pretends to be a 48kbs layer III frame.  (at 44.1kHz).
     * (at 48kHz they use 56kbs since 48kbs frame not big enough for
     * table of contents)
     * let's always embed Xing header inside a 64kbs layer III frame.
     * this gives us enough room for a LAME version string too.
     * size determined by sampling frequency (MPEG1)
     * 32kHz:    216 bytes@48kbs    288bytes@ 64kbs
     * 44.1kHz:  156 bytes          208bytes@64kbs     (+1 if padding = 1)
     * 48kHz:    144 bytes          192
     *
     * MPEG 2 values are the same since the framesize and samplerate
     * are each reduced by a factor of 2.
     */

    if (1 == cfg.version) {
        kbps_header = XING_BITRATE1
    } else {
        if (cfg.samplerate_out < 16000)
            kbps_header = XING_BITRATE25
        else
            kbps_header = XING_BITRATE2
    }

    if (cfg.vbr == VBR_OFF)
        kbps_header = cfg.avg_bitrate

    /** make sure LAME Header fits into Frame
     */
    run {
        val total_frame_size = ((cfg.version + 1) * 72000 * kbps_header) / cfg.samplerate_out
        val header_size = (cfg.sideinfo_len + LAMEHEADERSIZE)
        gfc.VBR_seek_table.TotalFrameSize = total_frame_size.toUInt()
        if (total_frame_size < header_size || total_frame_size > MAXFRAMESIZE) {
            /* disable tag, it wont fit */
            gfc.cfg.write_lame_tag = 0
            return 0
        }
    }

    gfc.VBR_seek_table.nVbrNumFrames = 0u
    gfc.VBR_seek_table.nBytesWritten = 0uL
    gfc.VBR_seek_table.sum = 0

    gfc.VBR_seek_table.seen = 0
    gfc.VBR_seek_table.want = 1
    gfc.VBR_seek_table.pos = 0

    if (gfc.VBR_seek_table.bag == null) {
        /* lame_calloc(int, 400) */
        gfc.VBR_seek_table.bag = IntArray(400)
        gfc.VBR_seek_table.size = 400
    }

    /* write dummy VBR tag of all 0's into bitstream */
    run {
        val buffer = ByteArray(MAXFRAMESIZE)

        /* memset(buffer, 0, sizeof(buffer)) */
        setLameTagFrameHeader(gfc, buffer)
        val n = gfc.VBR_seek_table.TotalFrameSize.toInt()
        for (i in 0 until n) {
            add_dummy_byte(gfc, buffer[i].toInt() and 0xFF, 1)
        }
    }
    /* Success */
    return 0
}

/**
 * VbrTag.c: PutLameVBR() -- write the LAME info: mini version + info on
 * various switches used.
 *
 * `pbtStreamBuffer`/`offset` replace the C pointer, `crc` is the CRC-16 of the
 * tag bytes written before this call (starting at the frame sync word).
 * Returns the number of bytes written (40).
 */
internal fun PutLameVBR(
    gfp: LameGlobalFlags,
    nMusicLength: Int,
    pbtStreamBuffer: ByteArray,
    offset: Int,
    crcIn: Int,
): Int {
    val gfc = gfp.internal_flags!!
    val cfg = gfc.cfg

    var nBytesWritten = 0
    var crc = crcIn

    val enc_delay = gfc.ov_enc.encoder_delay /* encoder delay */
    val enc_padding = gfc.ov_enc.encoder_padding /* encoder padding  */

    /*recall: cfg->vbr_q is for example set by the switch -V  */
    /*   gfp->quality by -q, -h, -f, etc */
    var nQuality = (100 - 10 * gfp.VBR_q - gfp.quality)

    /*
    NOTE:
            Even though the specification for the LAME VBR tag
            did explicitly mention other encoders than LAME,
            many SW/HW decoder seem to be able to make use of
            this tag only, if the encoder version starts with LAME.
            To be compatible with such decoders, ANY encoder will
            be forced to write a fake LAME version string!
            As a result, the encoder version info becomes worthless.
    */
    val szVersion = get_lame_tag_encoder_short_version()
    var nVBR: Int
    val nRevision = 0x00
    var nRevMethod: Int
    val vbr_type_translator = intArrayOf(1, 5, 3, 2, 4, 0, 3) /*numbering different in vbr_mode vs. Lame tag */

    var nLowpass = if (((cfg.lowpassfreq / 100.0) + .5) > 255) 255
    else ((cfg.lowpassfreq / 100.0) + .5).toInt()

    var nPeakSignalAmplitude = 0

    var nRadioReplayGain = 0
    var nAudiophileReplayGain = 0

    val nNoiseShaping = cfg.noise_shaping
    var nStereoMode = 0
    var bNonOptimal = 0
    var nSourceFreq = 0
    var nMisc: Int
    var nMusicCRC: Int

    /*psy model type: Gpsycho or NsPsytune */
    val bExpNPsyTune = 1 /* only NsPsytune */
    val bSafeJoint = if (cfg.use_safe_joint_stereo != 0) 1 else 0

    var bNoGapMore = 0
    var bNoGapPrevious = 0

    val nNoGapCount = gfp.nogap_total
    val nNoGapCurr = gfp.nogap_current

    val nAthType = cfg.ATHtype /*4 bits. */

    var nFlags: Int

    /* if ABR, {store bitrate <=255} else { store "-b"} */
    val nABRBitrate: Int
    when (cfg.vbr) {
        VBR_ABR -> nABRBitrate = cfg.vbr_avg_bitrate_kbps
        VBR_OFF -> nABRBitrate = cfg.avg_bitrate
        else -> { /*vbr modes */
            nABRBitrate = bitrate_table[cfg.version][cfg.vbr_min_bitrate_index]
        }
    }

    /*revision and vbr method */
    if (cfg.vbr in vbr_type_translator.indices)
        nVBR = vbr_type_translator[cfg.vbr]
    else
        nVBR = 0x00 /*unknown. */

    nRevMethod = 0x10 * nRevision + nVBR

    /* ReplayGain */
    if (cfg.findReplayGain != 0) {
        var RadioGain = gfc.ov_rpg.RadioGain
        if (RadioGain > 0x1FE)
            RadioGain = 0x1FE
        if (RadioGain < -0x1FE)
            RadioGain = -0x1FE

        nRadioReplayGain = 0x2000 /* set name code */
        nRadioReplayGain = nRadioReplayGain or 0xC00 /* set originator code to `determined automatically' */

        if (RadioGain >= 0)
            nRadioReplayGain = nRadioReplayGain or RadioGain /* set gain adjustment */
        else {
            nRadioReplayGain = nRadioReplayGain or 0x200 /* set the sign bit */
            nRadioReplayGain = nRadioReplayGain or -RadioGain /* set gain adjustment */
        }
    }

    /* peak sample */
    if (cfg.findPeakSample != 0)
        nPeakSignalAmplitude =
            kotlin.math.abs(
                ((gfc.ov_rpg.PeakSample.toDouble() / 32767.0) * pow(2.0, 23.0) + .5).toInt()
            )

    /*nogap */
    if (nNoGapCount != -1) {
        if (nNoGapCurr > 0)
            bNoGapPrevious = 1

        if (nNoGapCurr < nNoGapCount - 1)
            bNoGapMore = 1
    }

    /*flags */
    nFlags = nAthType + (bExpNPsyTune shl 4) +
        (bSafeJoint shl 5) +
        (bNoGapMore shl 6) +
        (bNoGapPrevious shl 7)

    if (nQuality < 0)
        nQuality = 0

    /*stereo mode field... a bit ugly. */
    when (cfg.mode) {
        MPEG_MODE_MONO -> nStereoMode = 0
        MPEG_MODE_STEREO -> nStereoMode = 1
        MPEG_MODE_DUAL_CHANNEL -> nStereoMode = 2
        MPEG_MODE_JOINT_STEREO ->
            if (cfg.force_ms != 0)
                nStereoMode = 4
            else
                nStereoMode = 3
        else -> /* NOT_SET and default */
            nStereoMode = 7
    }

    /*Intensity stereo : nStereoMode = 6. IS is not implemented */

    if (cfg.samplerate_in <= 32000)
        nSourceFreq = 0x00
    else if (cfg.samplerate_in == 48000)
        nSourceFreq = 0x02
    else if (cfg.samplerate_in > 48000)
        nSourceFreq = 0x03
    else
        nSourceFreq = 0x01 /*default is 44100Hz. */

    /*Check if the user overrided the default LAME behaviour with some nasty options */
    if (cfg.short_blocks == SHORT_BLOCK_FORCED || cfg.short_blocks == SHORT_BLOCK_DISPENSED ||
        ((cfg.lowpassfreq == -1) && (cfg.highpassfreq == -1)) || /* "-k" */
        (cfg.disable_reservoir != 0 && cfg.avg_bitrate < 320) ||
        cfg.noATH != 0 || cfg.ATHonly != 0 || (nAthType == 0) || cfg.samplerate_in <= 32000
    )
        bNonOptimal = 1

    nMisc = nNoiseShaping + (nStereoMode shl 2) +
        (bNonOptimal shl 5) +
        (nSourceFreq shl 6)

    nMusicCRC = gfc.nMusicCRC

    /*Write all this information into the stream */
    CreateI4(pbtStreamBuffer, offset + nBytesWritten, nQuality)
    nBytesWritten += 4

    /*! \par LAME tag: encoder-version sub-field, fixed 9-byte width.
     *  `strncpy` silently truncates (and skips the NUL terminator) if it
     *  does not fit; LAME 4.0's string is "LAME4.0 " (8 chars + NUL). */
    for (k in 0 until 9) {
        pbtStreamBuffer[offset + nBytesWritten + k] =
            if (k < szVersion.length) szVersion[k].code.toByte() else 0
    }
    nBytesWritten += 9

    pbtStreamBuffer[offset + nBytesWritten] = nRevMethod.toByte()
    nBytesWritten++

    pbtStreamBuffer[offset + nBytesWritten] = nLowpass.toByte()
    nBytesWritten++

    CreateI4(pbtStreamBuffer, offset + nBytesWritten, nPeakSignalAmplitude)
    nBytesWritten += 4

    CreateI2(pbtStreamBuffer, offset + nBytesWritten, nRadioReplayGain)
    nBytesWritten += 2

    CreateI2(pbtStreamBuffer, offset + nBytesWritten, nAudiophileReplayGain)
    nBytesWritten += 2

    pbtStreamBuffer[offset + nBytesWritten] = nFlags.toByte()
    nBytesWritten++

    if (nABRBitrate >= 255)
        pbtStreamBuffer[offset + nBytesWritten] = 0xFF.toByte()
    else
        pbtStreamBuffer[offset + nBytesWritten] = nABRBitrate.toByte()
    nBytesWritten++

    pbtStreamBuffer[offset + nBytesWritten] = (enc_delay ushr 4).toByte() /* works for win32, does it for unix? */
    pbtStreamBuffer[offset + nBytesWritten + 1] = ((enc_delay shl 4) + (enc_padding ushr 8)).toByte()
    pbtStreamBuffer[offset + nBytesWritten + 2] = enc_padding.toByte()

    nBytesWritten += 3

    pbtStreamBuffer[offset + nBytesWritten] = nMisc.toByte()
    nBytesWritten++

    pbtStreamBuffer[offset + nBytesWritten++] = 0 /*unused in rev0 */

    CreateI2(pbtStreamBuffer, offset + nBytesWritten, cfg.preset)
    nBytesWritten += 2

    CreateI4(pbtStreamBuffer, offset + nBytesWritten, nMusicLength)
    nBytesWritten += 4

    CreateI2(pbtStreamBuffer, offset + nBytesWritten, nMusicCRC)
    nBytesWritten += 2

    /*Calculate tag CRC.... must be done here, since it includes
     *previous information*/
    crc = CRC_update_lookup(crc, pbtStreamBuffer, nBytesWritten, offset)

    CreateI2(pbtStreamBuffer, offset + nBytesWritten, crc)
    nBytesWritten += 2

    return nBytesWritten
}

/**
 * lame.c: is_lame_internal_flags_valid()
 *
 * Lame.kt is still pending in the port; keep the predicate here so the tag
 * path can validate the state exactly like the C encoder does.
 */
private fun isLameInternalFlagsValid(gfc: LameInternalFlags?): Boolean {
    if (gfc == null)
        return false
    /* gfc->class_id is `unsigned int` in C; LameTypes models it as ULong. */
    if ((gfc.class_id and 0xFFFFFFFFuL) != LAME_ID.toULong())
        return false
    if (gfc.lame_init_params_successful <= 0)
        return false
    return true
}

/**
 * VbrTag.c: lame_get_lametag_frame()
 *
 * Rewrites the Xing/LAME tag frame into `buffer` and returns the frame size
 * (gfc->VBR_seek_table.TotalFrameSize), or 0 when no tag is available.  When
 * `size` is smaller than the frame size the required size is returned and
 * nothing is written.
 */
fun lame_get_lametag_frame(gfp: LameGlobalFlags?, buffer: ByteArray?, size: Int): Int {
    if (gfp == null) {
        return 0
    }
    val gfc: LameInternalFlags = gfp.internal_flags ?: return 0
    if (!isLameInternalFlagsValid(gfc)) {
        return 0
    }
    val cfg = gfc.cfg
    if (cfg.write_lame_tag == 0) {
        return 0
    }
    if (gfc.VBR_seek_table.pos <= 0) {
        return 0
    }
    if (size < gfc.VBR_seek_table.TotalFrameSize.toInt()) {
        return gfc.VBR_seek_table.TotalFrameSize.toInt()
    }
    if (buffer == null) {
        return 0
    }

    /* memset(buffer, 0, gfc->VBR_seek_table.TotalFrameSize); */
    for (i in 0 until gfc.VBR_seek_table.TotalFrameSize.toInt()) buffer[i] = 0

    /* 4 bytes frame header */

    setLameTagFrameHeader(gfc, buffer)

    /* Clear all TOC entries */
    val btToc = ByteArray(NUMTOCENTRIES)

    if (cfg.free_format != 0) {
        for (i in 1 until NUMTOCENTRIES) {
            btToc[i] = (255 * i / 100).toByte()
        }
    } else {
        Xing_seek_table(gfc.VBR_seek_table, btToc)
    }

    /* Start writing the tag after the zero frame */
    var nStreamIndex = cfg.sideinfo_len
    /* note! Xing header specifies that Xing data goes in the
     * ancillary data with NO ERROR PROTECTION.  If error protecton
     * in enabled, the Xing data still starts at the same offset,
     * and now it is in sideinfo data block, and thus will not
     * decode correctly by non-Xing tag aware players */
    if (cfg.error_protection != 0)
        nStreamIndex -= 2

    /* Put Vbr tag */
    if (cfg.vbr == VBR_OFF) {
        buffer[nStreamIndex++] = VBRTAG_INFO[0].code.toByte()
        buffer[nStreamIndex++] = VBRTAG_INFO[1].code.toByte()
        buffer[nStreamIndex++] = VBRTAG_INFO[2].code.toByte()
        buffer[nStreamIndex++] = VBRTAG_INFO[3].code.toByte()
    } else {
        buffer[nStreamIndex++] = VBRTAG_XING[0].code.toByte()
        buffer[nStreamIndex++] = VBRTAG_XING[1].code.toByte()
        buffer[nStreamIndex++] = VBRTAG_XING[2].code.toByte()
        buffer[nStreamIndex++] = VBRTAG_XING[3].code.toByte()
    }

    /* Put header flags */
    CreateI4(buffer, nStreamIndex, FRAMES_FLAG + BYTES_FLAG + TOC_FLAG + VBR_SCALE_FLAG)
    nStreamIndex += 4

    /* Put Total Number of frames */
    CreateI4(buffer, nStreamIndex, gfc.VBR_seek_table.nVbrNumFrames.toInt())
    nStreamIndex += 4

    /* Put total audio stream size, including Xing/LAME Header */
    val stream_size =
        (gfc.VBR_seek_table.nBytesWritten + gfc.VBR_seek_table.TotalFrameSize.toULong()).toUInt()
    CreateI4(buffer, nStreamIndex, stream_size.toInt())
    nStreamIndex += 4

    /* Put TOC */
    btToc.copyInto(buffer, nStreamIndex, 0, btToc.size)
    nStreamIndex += btToc.size

    if (cfg.error_protection != 0) {
        /* (jo) error_protection: add crc16 information to header */
        CRC_writeheader(gfc, buffer)
    }
    run {
        /*work out CRC so far: initially crc = 0 */
        val crc = CRC_update_lookup(0x00, buffer, nStreamIndex)
        /*Put LAME VBR info */
        nStreamIndex += PutLameVBR(gfp, stream_size.toInt(), buffer, nStreamIndex, crc)
    }

    return gfc.VBR_seek_table.TotalFrameSize.toInt()
}
