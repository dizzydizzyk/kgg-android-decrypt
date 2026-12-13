package lame

/*
 * reservoir.c -- the layer III bit reservoir.
 *
 * Ported 1:1 from LAME 3.100 libmp3lame/reservoir.c.  C asserts are dropped.
 * The C `int` arithmetic that mixes in doubles (`ResvMax *= 0.9`,
 * `targBits -= .1 * mean_bits`) truncates toward zero; Kotlin's
 * Double.toInt() does the same.
 */

/**
 * reservoir.c: ResvFrameBegin()
 *
 * Called at the beginning of a frame: updates the maximum reservoir size and
 * checks that main_data_begin was set properly by the formatter.
 * `mean_bits[0]` receives meanBits.
 */
fun ResvFrameBegin(gfc: LameInternalFlags, mean_bits: IntArray): Int {
    val cfg = gfc.cfg
    val esv = gfc.sv_enc
    val l3_side = gfc.l3_side

    val frameLength = getframebits(gfc)
    val meanBits = (frameLength - cfg.sideinfo_len * 8) / cfg.mode_gr

    // main_data_begin has 9 bits in MPEG-1, 8 bits MPEG-2
    val resvLimit = (8 * 256) * cfg.mode_gr - 8

    // maximum allowed frame size
    val maxmp3buf = cfg.buffer_constraint
    esv.ResvMax = maxmp3buf - frameLength
    if (esv.ResvMax > resvLimit) esv.ResvMax = resvLimit
    if (esv.ResvMax < 0 || cfg.disable_reservoir != 0) esv.ResvMax = 0

    var fullFrameBits = meanBits * cfg.mode_gr + Min(esv.ResvSize, esv.ResvMax)

    if (fullFrameBits > maxmp3buf) fullFrameBits = maxmp3buf

    l3_side.resvDrain_pre = 0

    mean_bits[0] = meanBits
    return fullFrameBits
}

/**
 * reservoir.c: ResvMaxBits()
 *
 * `targ_bits[0]`: target number of bits to use for one granule;
 * `extra_bits[0]`: amount extra available from the reservoir.
 */
fun ResvMaxBits(
    gfc: LameInternalFlags,
    mean_bits: Int,
    targ_bits: IntArray,
    extra_bits: IntArray,
    cbr: Int,
) {
    val cfg = gfc.cfg
    val esv = gfc.sv_enc
    val add_bits: Int
    var targBits: Int
    var extraBits: Int
    var ResvSize = esv.ResvSize
    val ResvMax = esv.ResvMax

    // compensate the saved bits used in the 1st granule
    if (cbr != 0) ResvSize += mean_bits

    val resvMaxScale = if (gfc.sv_qnt.substep_shaping and 1 != 0) (ResvMax * 0.9).toInt() else ResvMax

    targBits = mean_bits

    // extra bits if the reservoir is almost full
    if (ResvSize * 10 > resvMaxScale * 9) {
        add_bits = ResvSize - (resvMaxScale * 9) / 10
        targBits += add_bits
        gfc.sv_qnt.substep_shaping = gfc.sv_qnt.substep_shaping or 0x80
    } else {
        add_bits = 0
        gfc.sv_qnt.substep_shaping = gfc.sv_qnt.substep_shaping and 0x7f
        // build up reservoir
        if (cfg.disable_reservoir == 0 && (gfc.sv_qnt.substep_shaping and 1) == 0)
            // C: `targBits -= .1 * mean_bits;` -- an int minus a double, so the
            // whole expression is evaluated in binary64 and only then truncated
            // toward zero.  Subtracting a pre-truncated 0.1*mean_bits is a
            // different value whenever .1*mean_bits has a fractional part.
            targBits = (targBits - 0.1 * mean_bits).toInt()
    }

    // amount from the reservoir we are allowed to use. ISO says 6/10
    extraBits = if (ResvSize < (esv.ResvMax * 6) / 10) ResvSize else (esv.ResvMax * 6) / 10
    extraBits -= add_bits

    if (extraBits < 0) extraBits = 0

    targ_bits[0] = targBits
    extra_bits[0] = extraBits
}

/** reservoir.c: ResvAdjust() -- called after a granule's bit allocation. */
fun ResvAdjust(gfc: LameInternalFlags, gi: GrInfo) {
    gfc.sv_enc.ResvSize -= gi.part2_3_length + gi.part2_length
}

/**
 * reservoir.c: ResvFrameEnd()
 *
 * Called after all granules in a frame have been allocated: keeps the
 * reservoir size within limits, possibly by adding stuffing bits.
 */
fun ResvFrameEnd(gfc: LameInternalFlags, mean_bits: Int) {
    val cfg = gfc.cfg
    val esv = gfc.sv_enc
    val l3_side = gfc.l3_side
    var stuffingBits: Int
    var over_bits: Int

    esv.ResvSize += mean_bits * cfg.mode_gr
    stuffingBits = 0
    l3_side.resvDrain_post = 0
    l3_side.resvDrain_pre = 0

    // we must be byte aligned
    over_bits = esv.ResvSize % 8
    if (over_bits != 0) stuffingBits += over_bits

    over_bits = (esv.ResvSize - stuffingBits) - esv.ResvMax
    if (over_bits > 0) {
        stuffingBits += over_bits
    }

    // drain as many bits as possible into previous frame ancillary data
    run {
        val mdb_bytes = Min(l3_side.main_data_begin * 8, stuffingBits) / 8
        l3_side.resvDrain_pre += 8 * mdb_bytes
        stuffingBits -= 8 * mdb_bytes
        esv.ResvSize -= 8 * mdb_bytes
        l3_side.main_data_begin -= mdb_bytes
    }
    // drain the rest into this frame's ancillary data
    l3_side.resvDrain_post += stuffingBits
    esv.ResvSize -= stuffingBits
}
