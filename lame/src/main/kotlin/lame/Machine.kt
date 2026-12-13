package lame

/*
 * machine.h -- numeric model of the *reference* C build.
 *
 * The reference build is the official flavour of LAME 3.100 for Windows x64:
 *
 *   Makefile.MSVC, MSVCVER=Win64 (defaults)
 *     CC_OPTS   : /O2 /MT ...
 *     PREC      : SINGLE  ->  /DFLOAT8=float /DREAL_IS_FLOAT=1
 *     machine.h : on MSVC `FLOAT` comes from <windows.h> (typedef float FLOAT)
 *
 * Consequences that the whole port depends on:
 *
 *   FLOAT   == float    (binary32)   -> Kotlin Float
 *   FLOAT8  == float    (binary32)   -> Kotlin Float   (single precision build!)
 *   sample_t== FLOAT    (binary32)   -> Kotlin Float
 *   double              stays binary64 -> Kotlin Double
 *
 * Kotlin/JVM and Kotlin/Native both evaluate Float/Double with IEEE-754
 * round-to-nearest and no contraction, which is the same arithmetic /fp:precise
 * gives the C build on x64 (SSE2 only, no FMA available).
 */

typealias ieee754_float32_t = Float
typealias ieee754_float64_t = Double

const val FLT_EPSILON: Float = 1.1920929e-7f

typealias FLOAT = Float
typealias FLOAT8 = Float
typealias sample_t = Float

const val FLOAT_MAX: Float = Float.MAX_VALUE
const val FLOAT8_MAX: Float = Float.MAX_VALUE // single precision build

/** `#define EQ(a,b)` from machine.h -- relative comparison with 1e-6 tolerance. */
fun EQ(a: Float, b: Float): Boolean =
    if (kotlin.math.abs(a) > kotlin.math.abs(b))
        kotlin.math.abs((a - b).toDouble()) <= kotlin.math.abs(a.toDouble()) * 1e-6f.toDouble()
    else
        kotlin.math.abs((a - b).toDouble()) <= kotlin.math.abs(b.toDouble()) * 1e-6f.toDouble()

fun NEQ(a: Float, b: Float): Boolean = !EQ(a, b)


/**
 * machine.h: POW20() / IPOW20() -- table lookups over the quantiser grid.
 * The C macros only assert the index range; the tables live in FloatTables.kt.
 */
fun POW20(x: Int): FLOAT = pow20[x + Q_MAX2]

fun IPOW20(x: Int): FLOAT = ipow20[x]
