package lame

import kotlin.math.pow

/*
 * Single place that maps C's <math.h> calls onto Kotlin.
 *
 * Why a wrapper instead of calling kotlin.math directly at every site:
 *   - the port must be able to swap in a correctly-rounded implementation for
 *     the few data dependent transcendental calls if an end-to-end byte
 *     difference ever traces back to libm (see PORTING.md section 3);
 *   - every call site then documents that a C libm call corresponds to it.
 *
 * On the JVM these delegate to java.lang.Math, which routes sin/cos/tan/exp/
 * log/pow/sqrt through StrictMath (fdlibm) -- deterministic for a given JDK.
 */



fun sin(x: Double): Double = kotlin.math.sin(x)
fun cos(x: Double): Double = kotlin.math.cos(x)
fun tan(x: Double): Double = kotlin.math.tan(x)
fun atan(x: Double): Double = kotlin.math.atan(x)
fun atan2(y: Double, x: Double): Double = kotlin.math.atan2(y, x)
fun exp(x: Double): Double = kotlin.math.exp(x)
fun log(x: Double): Double = kotlin.math.ln(x)
fun log10(x: Double): Double = kotlin.math.log10(x)
fun pow(x: Double, y: Double): Double = x.pow(y)
fun sqrt(x: Double): Double = kotlin.math.sqrt(x)
fun fabs(x: Double): Double = kotlin.math.abs(x)
fun floor(x: Double): Double = kotlin.math.floor(x)
fun ceil(x: Double): Double = kotlin.math.ceil(x)

fun sinf(x: Float): Float = kotlin.math.sin(x)
fun cosf(x: Float): Float = kotlin.math.cos(x)
fun expf(x: Float): Float = kotlin.math.exp(x)
fun logf(x: Float): Float = kotlin.math.ln(x)
fun log10f(x: Float): Float = kotlin.math.log10(x)
fun powf(x: Float, y: Float): Float = x.pow(y)
fun sqrtf(x: Float): Float = kotlin.math.sqrt(x)
fun fabsf(x: Float): Float = kotlin.math.abs(x)



/*
 * MSVC-UCRT-exact trigonometry.
 *
 * `util.c: blackman()` builds the resampler FIR from `cos()`/`sin()`.  The
 * results must match the reference build bit for bit, and java.lang.Math's
 * sin/cos use hardware intrinsics on x86 that can differ from the fdlibm-based
 * UCRT by one unit in the last place.  StrictMath is fdlibm, so on the JVM it
 * reproduces UCRT exactly; on mingwX64 `kotlin.math` already resolves to the
 * very same UCRT functions the reference build links against.
 */
internal fun ucrtSin(x: Double): Double = StrictMath.sin(x)
internal fun ucrtCos(x: Double): Double = StrictMath.cos(x)
