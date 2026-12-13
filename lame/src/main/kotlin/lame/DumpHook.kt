package lame

/**
 * Verification hooks for the per-frame intermediate dump.
 *
 * The dump writer lives in jvmMain (it needs file I/O), while the encoder core
 * is common code, so the core only calls these nullable callbacks.  Hot loops
 * gate hook checks on the single [enabled] flag so production runs pay at most
 * one predictable branch.
 */
object DumpHook {
    /** Fast-path gate: true whenever any hook callback has been installed. */
    var enabled: Boolean = false
        private set

    /** Called after the quantisation loop, before the bitstream is formatted. */
    var onFrame: ((LameInternalFlags) -> Unit)? = null
        set(value) { field = value; if (value != null) enabled = true }

    /** Called with the PCM window the frame is encoded from (first frames). */
    var onPcm: ((l: FloatArray, r: FloatArray, n: Int) -> Unit)? = null
        set(value) { field = value; if (value != null) enabled = true }

    /** Scale-factor bit counter probe (mpeg1_scale_bitcount table search inputs). */
    var onSbc: ((s1: Int, s2: Int, sfbmax: Int, sfbdiv: Int, p2: Int, scomp: Int, pre: Int) -> Unit)? = null
        set(value) { field = value; if (value != null) enabled = true }

    /** Precomputed blackman FIR table: raw IEEE bit patterns. */
    var onBlackfilt: ((bpc: Int, filterL: Int, bits: IntArray) -> Unit)? = null
        set(value) { field = value; if (value != null) enabled = true }

    /** gfp state around the VBR preset application (tag 1 = before mapping, 2 = before apply). */
    var onGfp: ((tag: Int, vbrq: Int, frac: Float, preset: Int, nsp: Int, srin: Int, srout: Int) -> Unit)? = null
        set(value) { field = value; if (value != null) enabled = true }

    /** best_huffman_divide() entry (stage 0) and exit (stage 1). */
    var onBhd: ((stage: Int, p23: Int, bv: Int, c1: Int, t0: Int, t1: Int, t2: Int, r0: Int, r1: Int) -> Unit)? = null
        set(value) { field = value; if (value != null) enabled = true }

    /** outer_loop candidate comparison (quant_compare inputs/output). */
    var onQc: ((better: Int, bover: Int, bbits: Int, bssd: Int, cover: Int, cbits: Int, cssd: Int) -> Unit)? = null
        set(value) { field = value; if (value != null) enabled = true }

    /** Music CRC accumulation: frame number, bytes digested, running CRC. */
    var onCrc: ((frame: Int, bytes: Int, crc: Int) -> Unit)? = null
        set(value) { field = value; if (value != null) enabled = true }

    /** Probe inside pecalc_l(): tag, masking_lower, thm[0], en[0], accumulated value. */
    var onPec: ((tag: Int, ml: Float, thm0: Float, en0: Float, acc: Float) -> Unit)? = null
        set(value) { field = value; if (value != null) enabled = true }

    /** Perceptual entropy right after L3psycho_anal_vbr() (raw IEEE bits). */
    var onPe2: ((frame: Int, gr: Int, pe0: Float, pe1: Float, ms0: Float, ms1: Float, thm0: Float, en0: Float) -> Unit)? = null
        set(value) { field = value; if (value != null) enabled = true }

    /** Perceptual entropy per granule/channel (CBR loop). */
    var onPe: ((frame: Int, gr: Int, ch: Int, pe: Float, targ: Int, maxb: Int) -> Unit)? = null
        set(value) { field = value; if (value != null) enabled = true }

    /** Per-granule bit targets inside CBR_iteration_loop(). */
    var onTb: ((frame: Int, gr: Int, targ: Int, mean: Int, maxb: Int) -> Unit)? = null
        set(value) { field = value; if (value != null) enabled = true }

    /** Scalefactors right after amp_scalefac_bands() inside balance_noise(). */
    var onSf2: ((sf: IntArray, pre: Int, sfs: Int) -> Unit)? = null
        set(value) { field = value; if (value != null) enabled = true }

    /** quantize_xrpow() per-sfb cache decision. */
    var onQx: ((sfb: Int, step: Int, pu: Boolean, acc: Int, acc01: Int) -> Unit)? = null
        set(value) { field = value; if (value != null) enabled = true }

    /** Result of the inner-loop count_bits() call. */
    var onCb: ((gg: Int, bits: Int) -> Unit)? = null
        set(value) { field = value; if (value != null) enabled = true }

    /** Scalefactors at every amp_scalefac_bands() entry. */
    var onSf: ((sf: IntArray) -> Unit)? = null
        set(value) { field = value; if (value != null) enabled = true }

    /** Distortion array right after the first calc_noise of an outer_loop pass. */
    var onDist: ((distort: FloatArray) -> Unit)? = null
        set(value) { field = value; if (value != null) enabled = true }

    /** Called with the bytes one frame produced. */
    var onMp3: ((buf: ByteArray, off: Int, len: Int) -> Unit)? = null
        set(value) { field = value; if (value != null) enabled = true }

    /** Called twice per granule/channel around outer_loop() in CBR_iteration_loop(). */
    var onQnt: ((gfc: LameInternalFlags, tag: Int, gr: Int, ch: Int,
                 xrpow: FloatArray, xmin: FloatArray, over: Int) -> Unit)? = null
        set(value) { field = value; if (value != null) enabled = true }

    /** Quantiser inner-loop execution trace (site + six values). */
    var onTr: ((gfc: LameInternalFlags, site: Int, a: Int, b: Int, c: Int,
                d: Int, e: Int, f: Int) -> Unit)? = null
        set(value) { field = value; if (value != null) enabled = true }

    fun clearAll() {
        onFrame = null
        onPcm = null
        onSbc = null
        onBlackfilt = null
        onGfp = null
        onBhd = null
        onQc = null
        onCrc = null
        onPec = null
        onPe2 = null
        onPe = null
        onTb = null
        onSf2 = null
        onQx = null
        onCb = null
        onSf = null
        onDist = null
        onMp3 = null
        onQnt = null
        onTr = null
        enabled = false
    }
}
