package lame

/*
 * bitstream.c -- frame headers, side info, huffman coding and the bit reservoir
 * plumbing that turns quantised granules into MPEG-1/2 layer III frames.
 *
 * Ported 1:1 from LAME 3.100 libmp3lame/bitstream.c.  C asserts are dropped;
 * the branches they guarded are kept identical.
 */

private const val MAX_LENGTH = 32

private fun calcFrameLength(cfg: SessionConfig, kbps: Int, pad: Int): Int =
    8 * ((cfg.version + 1) * 72000 * kbps / cfg.samplerate_out + pad)

/** bitstream.c: getframebits() -- bits per layer III frame. */
fun getframebits(gfc: LameInternalFlags): Int {
    val cfg = gfc.cfg
    val eov = gfc.ov_enc
    val bit_rate = if (eov.bitrate_index != 0) bitrate_table[cfg.version][eov.bitrate_index]
    else cfg.avg_bitrate
    return calcFrameLength(cfg, bit_rate, eov.padding)
}

/** bitstream.c: get_max_frame_buffer_size_by_constraint() */
fun get_max_frame_buffer_size_by_constraint(cfg: SessionConfig, constraint: Int): Int {
    var maxmp3buf = 0
    if (cfg.avg_bitrate > 320) {
        // in freeformat the buffer is constant
        maxmp3buf = if (constraint == MDB_STRICT_ISO) {
            calcFrameLength(cfg, cfg.avg_bitrate, 0)
        } else {
            // maximum allowed bits per granule are 7680
            7680 * (cfg.version + 1)
        }
    } else {
        val max_kbps = if (cfg.samplerate_out < 16000) {
            bitrate_table[cfg.version][8] // default: allow 64 kbps (MPEG-2.5)
        } else {
            bitrate_table[cfg.version][14]
        }
        when (constraint) {
            MDB_STRICT_ISO -> maxmp3buf = calcFrameLength(cfg, max_kbps, 0)
            MDB_MAXIMUM -> maxmp3buf = 7680 * (cfg.version + 1)
            else -> maxmp3buf = 8 * 1440
        }
    }
    return maxmp3buf
}

/** bitstream.c: putheader_bits() */
private fun putheader_bits(gfc: LameInternalFlags) {
    val cfg = gfc.cfg
    val esv = gfc.sv_enc
    val bs = gfc.bs
    val src = esv.headerBuf[esv.w_ptr]
    src.copyInto(bs.buf, bs.buf_byte_idx, 0, cfg.sideinfo_len)
    bs.buf_byte_idx += cfg.sideinfo_len
    bs.totbit += cfg.sideinfo_len * 8
    esv.w_ptr = (esv.w_ptr + 1) and (MAX_HEADER_BUF - 1)
}

/** bitstream.c: putbits2() -- write j bits into the bit stream. */
private fun putbits2(gfc: LameInternalFlags, valIn: Int, jIn: Int) {
    if (jIn <= 0) return
    val bs = gfc.bs
    val buf = bs.buf
    var bitIdx = bs.buf_bit_idx
    var byteIdx = bs.buf_byte_idx
    var totbit = bs.totbit
    var j = jIn
    val v = valIn

    if (j <= bitIdx) {
        bitIdx -= j
        buf[byteIdx] = ((buf[byteIdx].toInt() and 0xFF) or ((v shl bitIdx) and 0xFF)).toByte()
        bs.buf_bit_idx = bitIdx
        bs.totbit = totbit + j
        return
    }

    val esv = gfc.sv_enc
    val timing = esv.headerWriteTiming
    while (j > 0) {
        if (bitIdx == 0) {
            bitIdx = 8
            byteIdx++
            if (timing[esv.w_ptr] == totbit) {
                bs.buf_byte_idx = byteIdx
                bs.totbit = totbit
                putheader_bits(gfc)
                byteIdx = bs.buf_byte_idx
                totbit = bs.totbit
            }
            buf[byteIdx] = 0
        }

        val k = if (j < bitIdx) j else bitIdx
        j -= k
        bitIdx -= k

        val cur = buf[byteIdx].toInt() and 0xFF
        buf[byteIdx] = (cur or (((v shr j) shl bitIdx) and 0xFF)).toByte()
        totbit += k
    }
    bs.buf_bit_idx = bitIdx
    bs.buf_byte_idx = byteIdx
    bs.totbit = totbit
}

/** bitstream.c: putbits_noheaders() */
private fun putbits_noheaders(gfc: LameInternalFlags, valIn: Int, jIn: Int) {
    val bs = gfc.bs
    var j = jIn
    val v = valIn

    while (j > 0) {
        if (bs.buf_bit_idx == 0) {
            bs.buf_bit_idx = 8
            bs.buf_byte_idx++
            bs.buf[bs.buf_byte_idx] = 0
        }

        val k = Min(j, bs.buf_bit_idx)
        j -= k
        bs.buf_bit_idx -= k

        val cur = bs.buf[bs.buf_byte_idx].toInt() and 0xFF
        bs.buf[bs.buf_byte_idx] = (cur or (((v shr j) shl bs.buf_bit_idx) and 0xFF)).toByte()
        bs.totbit += k
    }
}

/**
 * bitstream.c: drain_into_ancillary()
 *
 * Some combinations of bitrate, Fs and stereo make it impossible to stuff out
 * a frame using just main_data, so stuffing goes into the ancillary data.
 */
private fun drain_into_ancillary(gfc: LameInternalFlags, remainingBitsIn: Int) {
    val cfg = gfc.cfg
    val esv = gfc.sv_enc
    var remainingBits = remainingBitsIn

    if (remainingBits >= 8) { putbits2(gfc, 0x4c, 8); remainingBits -= 8 }
    if (remainingBits >= 8) { putbits2(gfc, 0x41, 8); remainingBits -= 8 }
    if (remainingBits >= 8) { putbits2(gfc, 0x4d, 8); remainingBits -= 8 }
    if (remainingBits >= 8) { putbits2(gfc, 0x45, 8); remainingBits -= 8 }

    if (remainingBits >= 32) {
        val version = get_lame_short_version()
        if (remainingBits >= 32) {
            var i = 0
            while (i < version.length && remainingBits >= 8) {
                remainingBits -= 8
                putbits2(gfc, version[i].code, 8)
                i++
            }
        }
    }

    val toggle = if (cfg.disable_reservoir == 0) 1 else 0
    if (remainingBits >= 8) {
        val fillByte = if (toggle == 0) {
            if (esv.ancillary_flag != 0) 0xFF else 0x00
        } else {
            if (esv.ancillary_flag != 0) 0xAA else 0x55
        }
        while (remainingBits >= 8) {
            putbits2(gfc, fillByte, 8)
            remainingBits -= 8
        }
    }
    while (remainingBits >= 1) {
        putbits2(gfc, esv.ancillary_flag, 1)
        esv.ancillary_flag = esv.ancillary_flag xor toggle
        remainingBits -= 1
    }
}

/** bitstream.c: writeheader() -- write N bits into the header. */
private fun writeheader(gfc: LameInternalFlags, valIn: Int, jIn: Int) {
    val esv = gfc.sv_enc
    var ptr = esv.headerPtr[esv.h_ptr]
    var j = jIn
    val v = valIn
    val buf = esv.headerBuf[esv.h_ptr]

    while (j > 0) {
        val k = Min(j, 8 - (ptr and 7))
        j -= k
        val cur = buf[ptr shr 3].toInt() and 0xFF
        buf[ptr shr 3] = (cur or ((v shr j) shl (8 - (ptr and 7) - k))).toByte()
        ptr += k
    }
    esv.headerPtr[esv.h_ptr] = ptr
}

/** bitstream.c: CRC_update() -- MSB-first CRC-16 with polynomial 0x8005. */
private fun CRC_update(valueIn: Int, crcIn: Int): Int {
    var value = valueIn shl 8
    var crc = crcIn
    for (i in 0 until 8) {
        value = value shl 1
        crc = crc shl 1
        if ((crc xor value) and 0x10000 != 0) crc = crc xor CRC16_POLYNOMIAL
    }
    return crc
}

/** bitstream.c: CRC_writeheader() */
fun CRC_writeheader(gfc: LameInternalFlags, header: ByteArray) {
    val cfg = gfc.cfg
    var crc = 0xffff // (jo) init crc16 for error_protection

    crc = CRC_update(header[2].toInt() and 0xFF, crc)
    crc = CRC_update(header[3].toInt() and 0xFF, crc)
    for (i in 6 until cfg.sideinfo_len) {
        crc = CRC_update(header[i].toInt() and 0xFF, crc)
    }

    header[4] = (crc shr 8).toByte()
    header[5] = (crc and 255).toByte()
}

/** bitstream.c: encodeSideInfo2() */
private fun encodeSideInfo2(gfc: LameInternalFlags, bitsPerFrame: Int) {
    val cfg = gfc.cfg
    val eov = gfc.ov_enc
    val esv = gfc.sv_enc
    val l3_side = gfc.l3_side
    var ch: Int

    esv.headerPtr[esv.h_ptr] = 0
    esv.headerBuf[esv.h_ptr].fill(0, 0, cfg.sideinfo_len)
    if (cfg.samplerate_out < 16000) writeheader(gfc, 0xffe, 12)
    else writeheader(gfc, 0xfff, 12)
    writeheader(gfc, cfg.version, 1)
    writeheader(gfc, 4 - 3, 2)
    writeheader(gfc, if (cfg.error_protection == 0) 1 else 0, 1)
    writeheader(gfc, eov.bitrate_index, 4)
    writeheader(gfc, cfg.samplerate_index, 2)
    writeheader(gfc, eov.padding, 1)
    writeheader(gfc, cfg.extension, 1)
    writeheader(gfc, cfg.mode, 2)
    writeheader(gfc, eov.mode_ext, 2)
    writeheader(gfc, cfg.copyright, 1)
    writeheader(gfc, cfg.original, 1)
    writeheader(gfc, cfg.emphasis, 2)
    if (cfg.error_protection != 0) {
        writeheader(gfc, 0, 16) // dummy
    }

    if (cfg.version == 1) {
        // MPEG1
        writeheader(gfc, l3_side.main_data_begin, 9)

        if (cfg.channels_out == 2) writeheader(gfc, l3_side.private_bits, 3)
        else writeheader(gfc, l3_side.private_bits, 5)

        for (ch2 in 0 until cfg.channels_out) {
            for (band in 0 until 4) {
                writeheader(gfc, l3_side.scfsi[ch2][band], 1)
            }
        }

        for (gr2 in 0 until 2) {
            for (ch2 in 0 until cfg.channels_out) {
                val gi = l3_side.tt[gr2][ch2]
                writeheader(gfc, gi.part2_3_length + gi.part2_length, 12)
                writeheader(gfc, gi.big_values / 2, 9)
                writeheader(gfc, gi.global_gain, 8)
                writeheader(gfc, gi.scalefac_compress, 4)

                if (gi.block_type != NORM_TYPE) {
                    writeheader(gfc, 1, 1) // window_switching_flag
                    writeheader(gfc, gi.block_type, 2)
                    writeheader(gfc, gi.mixed_block_flag, 1)

                    if (gi.table_select[0] == 14) gi.table_select[0] = 16
                    writeheader(gfc, gi.table_select[0], 5)
                    if (gi.table_select[1] == 14) gi.table_select[1] = 16
                    writeheader(gfc, gi.table_select[1], 5)

                    writeheader(gfc, gi.subblock_gain[0], 3)
                    writeheader(gfc, gi.subblock_gain[1], 3)
                    writeheader(gfc, gi.subblock_gain[2], 3)
                } else {
                    writeheader(gfc, 0, 1) // window_switching_flag
                    if (gi.table_select[0] == 14) gi.table_select[0] = 16
                    writeheader(gfc, gi.table_select[0], 5)
                    if (gi.table_select[1] == 14) gi.table_select[1] = 16
                    writeheader(gfc, gi.table_select[1], 5)
                    if (gi.table_select[2] == 14) gi.table_select[2] = 16
                    writeheader(gfc, gi.table_select[2], 5)

                    writeheader(gfc, gi.region0_count, 4)
                    writeheader(gfc, gi.region1_count, 3)
                }
                writeheader(gfc, gi.preflag, 1)
                writeheader(gfc, gi.scalefac_scale, 1)
                writeheader(gfc, gi.count1table_select, 1)
            }
        }
    } else {
        // MPEG2
        writeheader(gfc, l3_side.main_data_begin, 8)
        writeheader(gfc, l3_side.private_bits, cfg.channels_out)

        val gr = 0
        for (ch2 in 0 until cfg.channels_out) {
            val gi = l3_side.tt[gr][ch2]
            writeheader(gfc, gi.part2_3_length + gi.part2_length, 12)
            writeheader(gfc, gi.big_values / 2, 9)
            writeheader(gfc, gi.global_gain, 8)
            writeheader(gfc, gi.scalefac_compress, 9)

            if (gi.block_type != NORM_TYPE) {
                writeheader(gfc, 1, 1) // window_switching_flag
                writeheader(gfc, gi.block_type, 2)
                writeheader(gfc, gi.mixed_block_flag, 1)

                if (gi.table_select[0] == 14) gi.table_select[0] = 16
                writeheader(gfc, gi.table_select[0], 5)
                if (gi.table_select[1] == 14) gi.table_select[1] = 16
                writeheader(gfc, gi.table_select[1], 5)

                writeheader(gfc, gi.subblock_gain[0], 3)
                writeheader(gfc, gi.subblock_gain[1], 3)
                writeheader(gfc, gi.subblock_gain[2], 3)
            } else {
                writeheader(gfc, 0, 1) // window_switching_flag
                if (gi.table_select[0] == 14) gi.table_select[0] = 16
                writeheader(gfc, gi.table_select[0], 5)
                if (gi.table_select[1] == 14) gi.table_select[1] = 16
                writeheader(gfc, gi.table_select[1], 5)
                if (gi.table_select[2] == 14) gi.table_select[2] = 16
                writeheader(gfc, gi.table_select[2], 5)

                writeheader(gfc, gi.region0_count, 4)
                writeheader(gfc, gi.region1_count, 3)
            }

            writeheader(gfc, gi.scalefac_scale, 1)
            writeheader(gfc, gi.count1table_select, 1)
        }
    }

    if (cfg.error_protection != 0) {
        // (jo) error_protection: add crc16 information to header
        CRC_writeheader(gfc, esv.headerBuf[esv.h_ptr])
    }

    run {
        val old = esv.h_ptr
        esv.h_ptr = (old + 1) and (MAX_HEADER_BUF - 1)
        esv.headerWriteTiming[esv.h_ptr] = esv.headerWriteTiming[old] + bitsPerFrame

        if (esv.h_ptr == esv.w_ptr) {
            // yikes! we are out of header buffer space
            ERRORF(gfc, "Error: MAX_HEADER_BUF too small in bitstream.c \n")
        }
    }
}

/** bitstream.c: huffman_coder_count1() -- write the count1 area. */
private fun huffman_coder_count1(gfc: LameInternalFlags, gi: GrInfo): Int {
    val h = ht[gi.count1table_select + 32]
    var bits = 0

    var ix = gi.big_values
    var xr = gi.big_values
    val table = h.table!!
    val hlen = h.hlen!!
    val l3Enc = gi.l3_enc
    val xrArr = gi.xr

    // putbits2() against locals: gfc.bs is synchronised only when a byte
    // completes (header insertion) or when the function returns.
    val bs = gfc.bs
    val buf = bs.buf
    val esv = gfc.sv_enc
    val timing = esv.headerWriteTiming
    var bitIdx = bs.buf_bit_idx
    var byteIdx = bs.buf_byte_idx
    var totbit = bs.totbit
    var curByte = if (byteIdx >= 0) buf[byteIdx].toInt() and 0xFF else 0
    var nextHeader = timing[esv.w_ptr]

    var i = (gi.count1 - gi.big_values) / 4
    while (i > 0) {
        var huffbits = 0
        var p = 0

        var v = l3Enc[ix]
        if (v != 0) {
            p += 8
            if (xrArr[xr] < 0.0f) huffbits++
        }

        v = l3Enc[ix + 1]
        if (v != 0) {
            p += 4
            huffbits *= 2
            if (xrArr[xr + 1] < 0.0f) huffbits++
        }

        v = l3Enc[ix + 2]
        if (v != 0) {
            p += 2
            huffbits *= 2
            if (xrArr[xr + 2] < 0.0f) huffbits++
        }

        v = l3Enc[ix + 3]
        if (v != 0) {
            p += 1
            huffbits *= 2
            if (xrArr[xr + 3] < 0.0f) huffbits++
        }

        ix += 4
        xr += 4

        // putbits2(gfc, huffbits + table[p], hlen[p]) inlined.
        var nbits = hlen[p]
        val value = (huffbits + table[p]).toLong()
        bits += nbits
        while (nbits > 0) {
            if (bitIdx == 0) {
                if (byteIdx >= 0) buf[byteIdx] = curByte.toByte()
                byteIdx++
                if (totbit == nextHeader) {
                    bs.buf_byte_idx = byteIdx
                    bs.totbit = totbit
                    putheader_bits(gfc)
                    byteIdx = bs.buf_byte_idx
                    totbit = bs.totbit
                    nextHeader = timing[esv.w_ptr]
                }
                curByte = 0
                bitIdx = 8
            }
            val k = if (nbits < bitIdx) nbits else bitIdx
            nbits -= k
            bitIdx -= k
            curByte = curByte or (((value ushr nbits).toInt() shl bitIdx) and 0xFF)
            totbit += k
        }
        i--
    }

    bs.buf_bit_idx = bitIdx
    bs.buf_byte_idx = byteIdx
    bs.totbit = totbit
    if (byteIdx >= 0) buf[byteIdx] = curByte.toByte()
    return bits
}

/**
 * bitstream.c: Huffmancode() -- the IS pseudocode, page 98.
 *
 * The two putbits2() calls per coefficient pair (huffman code, then the sign /
 * ESC-words tail) are merged into one write of at most 19 + 28 = 47 bits, and
 * the bit position is kept in locals instead of round-tripping through gfc.bs.
 */
private fun Huffmancode(
    gfc: LameInternalFlags,
    tableindexIn: Int,
    start: Int,
    end: Int,
    gi: GrInfo,
): Int {
    val tableindex = tableindexIn
    var bits = 0

    if (tableindex == 0) return bits

    val h = ht[tableindex]
    // tables 0/4/14 carry no code table (see Huffman.kt); selecting them would
    // be a bug in the quantiser, so fail loudly instead of a bare NPE.
    val table = h.table ?: error("Huffmancode: table_select[$tableindex] has no code table")
    val hlen = h.hlen ?: error("Huffmancode: table_select[$tableindex] has no code lengths")
    val linbits = h.xlen

    // putbits2() against locals: gfc.bs is synchronised only when a byte
    // completes (header insertion) or when the function returns.
    val bs = gfc.bs
    val buf = bs.buf
    val esv = gfc.sv_enc
    val timing = esv.headerWriteTiming
    val l3Enc = gi.l3_enc
    val xr = gi.xr
    var bitIdx = bs.buf_bit_idx
    var byteIdx = bs.buf_byte_idx
    var totbit = bs.totbit
    var curByte = if (byteIdx >= 0) buf[byteIdx].toInt() and 0xFF else 0
    var nextHeader = timing[esv.w_ptr]

    var i = start
    if (tableindex > 15) {
        // use ESC-words; the flag is run invariant, so the branch is hoisted.
        val xlen = 16
        while (i < end) {
            var cbits = 0
            var xbits = 0
            var ext = 0
            var x1 = l3Enc[i]
            var x2 = l3Enc[i + 1]

            if (x1 != 0) {
                if (xr[i] < 0.0f) ext++
                cbits--
            }

            if (x1 >= 15) {
                val linbits_x1 = x1 - 15
                ext = ext or (linbits_x1 shl 1)
                xbits = linbits
                x1 = 15
            }

            if (x2 >= 15) {
                val linbits_x2 = x2 - 15
                ext = ext shl linbits
                ext = ext or linbits_x2
                xbits += linbits
                x2 = 15
            }

            if (x2 != 0) {
                ext = ext shl 1
                if (xr[i + 1] < 0.0f) ext++
                cbits--
            }

            x1 = x1 * xlen + x2
            xbits -= cbits
            cbits += hlen[x1]
            bits += cbits + xbits
            i += 2

            // putbits2(gfc, table[x1], cbits) followed by putbits2(gfc, ext,
            // xbits), merged: table[x1] fits cbits bits and ext fits xbits bits
            // (takehiro keeps every value inside the chosen table's range), so
            // the concatenation is one value of cbits + xbits bits.
            var nbits: Int
            var value: Long
            if (cbits > 0) {
                nbits = cbits + xbits
                value = (table[x1].toLong() shl xbits) or ext.toLong()
            } else {
                // putbits2() ignores a non-positive bit count.
                nbits = xbits
                value = ext.toLong()
            }
            while (nbits > 0) {
                if (bitIdx == 0) {
                    if (byteIdx >= 0) buf[byteIdx] = curByte.toByte()
                    byteIdx++
                    if (totbit == nextHeader) {
                        bs.buf_byte_idx = byteIdx
                        bs.totbit = totbit
                        putheader_bits(gfc)
                        byteIdx = bs.buf_byte_idx
                        totbit = bs.totbit
                        nextHeader = timing[esv.w_ptr]
                    }
                    curByte = 0
                    bitIdx = 8
                }
                val k = if (nbits < bitIdx) nbits else bitIdx
                nbits -= k
                bitIdx -= k
                curByte = curByte or (((value ushr nbits).toInt() shl bitIdx) and 0xFF)
                totbit += k
            }
        }
    } else {
        val xlen = h.xlen
        while (i < end) {
            var cbits = 0
            var xbits = 0
            var ext = 0
            val x1 = l3Enc[i]
            val x2 = l3Enc[i + 1]

            if (x1 != 0) {
                if (xr[i] < 0.0f) ext++
                cbits--
            }

            if (x2 != 0) {
                ext = ext shl 1
                if (xr[i + 1] < 0.0f) ext++
                cbits--
            }

            val idx = x1 * xlen + x2
            xbits -= cbits
            cbits += hlen[idx]
            bits += cbits + xbits
            i += 2

            // merged putbits2() calls, see the ESC loop above.
            var nbits: Int
            var value: Long
            if (cbits > 0) {
                nbits = cbits + xbits
                value = (table[idx].toLong() shl xbits) or ext.toLong()
            } else {
                nbits = xbits
                value = ext.toLong()
            }
            while (nbits > 0) {
                if (bitIdx == 0) {
                    if (byteIdx >= 0) buf[byteIdx] = curByte.toByte()
                    byteIdx++
                    if (totbit == nextHeader) {
                        bs.buf_byte_idx = byteIdx
                        bs.totbit = totbit
                        putheader_bits(gfc)
                        byteIdx = bs.buf_byte_idx
                        totbit = bs.totbit
                        nextHeader = timing[esv.w_ptr]
                    }
                    curByte = 0
                    bitIdx = 8
                }
                val k = if (nbits < bitIdx) nbits else bitIdx
                nbits -= k
                bitIdx -= k
                curByte = curByte or (((value ushr nbits).toInt() shl bitIdx) and 0xFF)
                totbit += k
            }
        }
    }

    bs.buf_bit_idx = bitIdx
    bs.buf_byte_idx = byteIdx
    bs.totbit = totbit
    if (byteIdx >= 0) buf[byteIdx] = curByte.toByte()
    return bits
}

/** bitstream.c: ShortHuffmancodebits() */
private fun ShortHuffmancodebits(gfc: LameInternalFlags, gi: GrInfo): Int {
    var region1Start = 3 * gfc.scalefac_band.s[3]
    if (region1Start > gi.big_values) region1Start = gi.big_values

    // short blocks do not have a region2
    var bits = Huffmancode(gfc, gi.table_select[0], 0, region1Start, gi)
    bits += Huffmancode(gfc, gi.table_select[1], region1Start, gi.big_values, gi)
    return bits
}

/** bitstream.c: LongHuffmancodebits() */
private fun LongHuffmancodebits(gfc: LameInternalFlags, gi: GrInfo): Int {
    val bigvalues = gi.big_values

    var i = gi.region0_count + 1
    var region1Start = gfc.scalefac_band.l[i]
    i += gi.region1_count + 1
    var region2Start = gfc.scalefac_band.l[i]

    if (region1Start > bigvalues) region1Start = bigvalues
    if (region2Start > bigvalues) region2Start = bigvalues

    var bits = Huffmancode(gfc, gi.table_select[0], 0, region1Start, gi)
    bits += Huffmancode(gfc, gi.table_select[1], region1Start, region2Start, gi)
    bits += Huffmancode(gfc, gi.table_select[2], region2Start, bigvalues, gi)
    return bits
}

/** bitstream.c: writeMainData() */
private fun writeMainData(gfc: LameInternalFlags): Int {
    val cfg = gfc.cfg
    val l3_side = gfc.l3_side
    var tot_bits = 0

    if (cfg.version == 1) {
        // MPEG 1
        for (gr in 0 until 2) {
            for (ch in 0 until cfg.channels_out) {
                val gi = l3_side.tt[gr][ch]
                val slen1 = slen1_tab[gi.scalefac_compress]
                val slen2 = slen2_tab[gi.scalefac_compress]
                var data_bits = 0

                var sfb = 0
                while (sfb < gi.sfbdivide) {
                    if (gi.scalefac[sfb] != -1) { // scfsi is used
                        putbits2(gfc, gi.scalefac[sfb], slen1)
                        data_bits += slen1
                    }
                    sfb++
                }
                while (sfb < gi.sfbmax) {
                    if (gi.scalefac[sfb] != -1) {
                        putbits2(gfc, gi.scalefac[sfb], slen2)
                        data_bits += slen2
                    }
                    sfb++
                }

                if (gi.block_type == SHORT_TYPE) {
                    data_bits += ShortHuffmancodebits(gfc, gi)
                } else {
                    data_bits += LongHuffmancodebits(gfc, gi)
                }
                data_bits += huffman_coder_count1(gfc, gi)
                tot_bits += data_bits
            }
        }
    } else {
        // MPEG 2
        val gr = 0
        for (ch in 0 until cfg.channels_out) {
            val gi = l3_side.tt[gr][ch]
            var sfb_partition = 0
            var scale_bits = 0
            var data_bits = 0
            var sfb = 0
            val partitionTable = gi.sfb_partition_table!!

            if (gi.block_type == SHORT_TYPE) {
                while (sfb_partition < 4) {
                    val sfbs = partitionTable[sfb_partition] / 3
                    val slen = gi.slen[sfb_partition]
                    var i = 0
                    while (i < sfbs) {
                        putbits2(gfc, Max(gi.scalefac[sfb * 3 + 0], 0), slen)
                        putbits2(gfc, Max(gi.scalefac[sfb * 3 + 1], 0), slen)
                        putbits2(gfc, Max(gi.scalefac[sfb * 3 + 2], 0), slen)
                        scale_bits += 3 * slen
                        i++
                        sfb++
                    }
                    sfb_partition++
                }
                data_bits += ShortHuffmancodebits(gfc, gi)
            } else {
                while (sfb_partition < 4) {
                    val sfbs = partitionTable[sfb_partition]
                    val slen = gi.slen[sfb_partition]
                    var i = 0
                    while (i < sfbs) {
                        putbits2(gfc, Max(gi.scalefac[sfb], 0), slen)
                        scale_bits += slen
                        i++
                        sfb++
                    }
                    sfb_partition++
                }
                data_bits += LongHuffmancodebits(gfc, gi)
            }
            data_bits += huffman_coder_count1(gfc, gi)
            tot_bits += scale_bits + data_bits
        }
    }
    return tot_bits
}

/**
 * bitstream.c: compute_flushbits()
 *
 * Number of bits required to flush all MP3 frames currently in the buffer;
 * `total_bytes_output[0]` receives the size of the mp3 output if
 * lame_encode_flush_nogap() were called now.
 */
fun compute_flushbits(gfc: LameInternalFlags, total_bytes_output: IntArray): Int {
    val cfg = gfc.cfg
    val esv = gfc.sv_enc
    var remaining_headers: Int
    val bitsPerFrame: Int
    val first_ptr = esv.w_ptr // first header to add to bitstream
    var last_ptr = esv.h_ptr - 1 // last header to add to bitstream
    if (last_ptr == -1) last_ptr = MAX_HEADER_BUF - 1

    // add this many bits to bitstream so we can flush all headers
    var flushbits = esv.headerWriteTiming[last_ptr] - gfc.bs.totbit
    total_bytes_output[0] = flushbits

    if (flushbits >= 0) {
        // if flushbits >= 0, some headers have not yet been written
        // reduce flushbits by the size of the headers
        remaining_headers = 1 + last_ptr - first_ptr
        if (last_ptr < first_ptr) remaining_headers = 1 + last_ptr - first_ptr + MAX_HEADER_BUF
        flushbits -= remaining_headers * 8 * cfg.sideinfo_len
    }

    // finally, add some bits so that the last frame is complete
    bitsPerFrame = getframebits(gfc)
    flushbits += bitsPerFrame
    total_bytes_output[0] += bitsPerFrame
    // round up
    if (total_bytes_output[0] % 8 != 0) total_bytes_output[0] = 1 + (total_bytes_output[0] / 8)
    else total_bytes_output[0] = total_bytes_output[0] / 8
    total_bytes_output[0] += gfc.bs.buf_byte_idx + 1

    if (flushbits < 0) {
        ERRORF(gfc, "strange error flushing buffer ... \n")
    }
    return flushbits
}

/** bitstream.c: flush_bitstream() */
fun flush_bitstream(gfc: LameInternalFlags) {
    val esv = gfc.sv_enc
    val l3_side = gfc.l3_side
    var last_ptr = esv.h_ptr - 1 // last header to add to bitstream
    if (last_ptr == -1) last_ptr = MAX_HEADER_BUF - 1

    val nbytes = gfc.scratch.bsNbytes
    val flushbits = compute_flushbits(gfc, nbytes)
    if (flushbits < 0) return
    drain_into_ancillary(gfc, flushbits)

    // we have padded out all frames with ancillary data, which is the same as
    // filling the bitreservoir with ancillary data, so:
    esv.ResvSize = 0
    l3_side.main_data_begin = 0
}

/** bitstream.c: add_dummy_byte() */
fun add_dummy_byte(gfc: LameInternalFlags, value: Int, nIn: Int) {
    val esv = gfc.sv_enc
    val v = value and 0xFF
    var n = nIn

    if (n <= 0) return
    while (n-- > 0) {
        putbits_noheaders(gfc, v, 8)
    }
    val delta = nIn * 8
    val timing = esv.headerWriteTiming
    for (i in 0 until MAX_HEADER_BUF) timing[i] += delta
}

/**
 * bitstream.c: format_bitstream()
 *
 * Called after a frame of audio has been quantized and coded: writes the
 * encoded audio into the bitstream, inserting header and side information at
 * the right locations to maintain framing.
 */
fun format_bitstream(gfc: LameInternalFlags): Int {
    val cfg = gfc.cfg
    val esv = gfc.sv_enc
    val l3_side = gfc.l3_side
    val nbytes = gfc.scratch.bsNbytes

    val bitsPerFrame = getframebits(gfc)
    drain_into_ancillary(gfc, l3_side.resvDrain_pre)

    encodeSideInfo2(gfc, bitsPerFrame)
    var bits = 8 * cfg.sideinfo_len
    bits += writeMainData(gfc)
    drain_into_ancillary(gfc, l3_side.resvDrain_post)
    bits += l3_side.resvDrain_post

    l3_side.main_data_begin += (bitsPerFrame - bits) / 8

    // compare number of bits needed to clear all buffered mp3 frames with what
    // we think the resvsize is:
    if (compute_flushbits(gfc, nbytes) != esv.ResvSize) {
        ERRORF(gfc, "Internal buffer inconsistency. flushbits <> ResvSize")
    }

    // compare main_data_begin for the next frame with the resvsize
    if ((l3_side.main_data_begin * 8) != esv.ResvSize) {
        ERRORF(gfc, "bit reservoir error")
        esv.ResvSize = l3_side.main_data_begin * 8
    }

    if (gfc.bs.totbit > 1000000000) {
        // to avoid totbit overflow (at 8h encoding at 128kbs) reset the counter
        for (i in 0 until MAX_HEADER_BUF) esv.headerWriteTiming[i] -= gfc.bs.totbit
        gfc.bs.totbit = 0
    }

    return 0
}

/** bitstream.c: do_copy_buffer() */
private fun do_copy_buffer(gfc: LameInternalFlags, buffer: ByteArray, off: Int, size: Int): Int {
    val bs = gfc.bs
    val minimum = bs.buf_byte_idx + 1
    if (minimum <= 0) return 0
    if (minimum > size) return -1 // buffer is too small
    bs.buf.copyInto(buffer, off, 0, minimum)
    bs.buf_byte_idx = -1
    bs.buf_bit_idx = 0
    return minimum
}

/**
 * bitstream.c: copy_buffer()
 *
 * mp3data=0 means the buffer holds id3 tags / VBR tags, mp3data=1 means real
 * mp3 frame data.
 */
fun copy_buffer(gfc: LameInternalFlags, buffer: ByteArray, size: Int, mp3data: Int, off: Int = 0): Int {
    val minimum = do_copy_buffer(gfc, buffer, off, size)
    if (minimum > 0 && mp3data != 0) {
        gfc.nMusicCRC = CRC_update_lookup(gfc.nMusicCRC, buffer, minimum, off)
        if (DumpHook.enabled) DumpHook.onCrc?.invoke(gfc.ov_enc.frame_number, minimum, gfc.nMusicCRC)

        // sum number of bytes belonging to the mp3 stream, written into the
        // Xing/LAME header for seeking
        gfc.VBR_seek_table.nBytesWritten += minimum.toULong()

        // decode_on_the_fly (used for ReplayGain) is not part of the encoder
        // port; see PORTING.md
        return minimum
    }
    return minimum
}

/** bitstream.c: init_bit_stream_w() */
fun init_bit_stream_w(gfc: LameInternalFlags) {
    val esv = gfc.sv_enc

    esv.h_ptr = 0
    esv.w_ptr = 0
    esv.headerWriteTiming[esv.h_ptr] = 0

    gfc.bs.buf = ByteArray(BUFFER_SIZE)
    gfc.bs.buf_size = BUFFER_SIZE
    gfc.bs.buf_byte_idx = -1
    gfc.bs.buf_bit_idx = 0
    gfc.bs.totbit = 0
}



