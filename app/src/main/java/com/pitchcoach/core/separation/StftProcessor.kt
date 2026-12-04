package com.pitchcoach.core.separation

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure-Kotlin high-speed STFT / iSTFT compatible with PyTorch `torch.stft(..., center=True, pad_mode='reflect')`
 * and UVR MDX-Net models (`nFft` = 4096, 5120, 6144, 7680, 8192, etc., periodic Hann window).
 *
 * Uses an autosort mixed-radix Stockham FFT supporting arbitrary factorizations of `2^a * 3^b * 5^c`
 * with precomputed twiddle tables and zero trigonometric calls inside the frame loop.
 */
class StftProcessor(
    val nFft: Int = 4096,
    val hopLength: Int = 1024,
) {
    private val radices: IntArray = factorizeRadices235(nFft)

    init {
        require(nFft > 0 && (nFft and 1) == 0) { "nFft must be a positive even integer, got $nFft" }
        require(hopLength > 0 && hopLength <= nFft) { "Invalid hopLength: $hopLength" }
    }

    val nBins: Int = nFft / 2 + 1
    private val halfFft: Int = nFft / 2
    private val window: FloatArray = FloatArray(nFft) { i ->
        (0.5 * (1.0 - cos(2.0 * PI * i / nFft))).toFloat()
    }
    private val windowSq: FloatArray = FloatArray(nFft) { i -> window[i] * window[i] }

    // Precomputed twiddle tables for W_N^k = cos(-2*pi*k/N) + i*sin(-2*pi*k/N)
    private val cosTable: FloatArray = FloatArray(nFft) { k ->
        cos(-2.0 * PI * k / nFft).toFloat()
    }
    private val sinTable: FloatArray = FloatArray(nFft) { k ->
        sin(-2.0 * PI * k / nFft).toFloat()
    }

    data class StftResult(
        val real: FloatArray,
        val imag: FloatArray,
        val numFrames: Int,
        val nBins: Int,
    )

    fun stft(signal: FloatArray): StftResult {
        val padded = reflectPadCenter(signal)
        val numFrames = 1 + (padded.size - nFft) / hopLength
        val realOut = FloatArray(numFrames * nBins)
        val imagOut = FloatArray(numFrames * nBins)

        val fftRe = FloatArray(nFft)
        val fftIm = FloatArray(nFft)
        val scratchRe = FloatArray(nFft)
        val scratchIm = FloatArray(nFft)

        for (frame in 0 until numFrames) {
            val start = frame * hopLength
            for (i in 0 until nFft) {
                fftRe[i] = padded[start + i] * window[i]
                fftIm[i] = 0f
            }
            fftInPlace(fftRe, fftIm, scratchRe, scratchIm, inverse = false)
            val base = frame * nBins
            fftRe.copyInto(realOut, destinationOffset = base, startIndex = 0, endIndex = nBins)
            fftIm.copyInto(imagOut, destinationOffset = base, startIndex = 0, endIndex = nBins)
        }
        return StftResult(real = realOut, imag = imagOut, numFrames = numFrames, nBins = nBins)
    }

    fun istft(stftResult: StftResult, expectedLength: Int? = null): FloatArray {
        val numFrames = stftResult.numFrames
        val paddedLength = nFft + (numFrames - 1) * hopLength
        val output = FloatArray(paddedLength)
        val norm = FloatArray(paddedLength)

        val fftRe = FloatArray(nFft)
        val fftIm = FloatArray(nFft)
        val scratchRe = FloatArray(nFft)
        val scratchIm = FloatArray(nFft)

        for (frame in 0 until numFrames) {
            val base = frame * nBins
            // DC and Nyquist (real-valued)
            fftRe[0] = stftResult.real[base]
            fftIm[0] = 0f
            fftRe[halfFft] = stftResult.real[base + halfFft]
            fftIm[halfFft] = 0f

            // Positive frequencies & Hermitian conjugate symmetry for negative frequencies
            for (k in 1 until halfFft) {
                val r = stftResult.real[base + k]
                val im = stftResult.imag[base + k]
                fftRe[k] = r
                fftIm[k] = im
                fftRe[nFft - k] = r
                fftIm[nFft - k] = -im
            }

            fftInPlace(fftRe, fftIm, scratchRe, scratchIm, inverse = true)

            val start = frame * hopLength
            for (i in 0 until nFft) {
                output[start + i] += fftRe[i] * window[i]
                norm[start + i] += windowSq[i]
            }
        }

        val trimmedLen = expectedLength ?: (paddedLength - nFft)
        val result = FloatArray(trimmedLen)
        for (i in 0 until trimmedLen) {
            val idx = halfFft + i
            val denom = norm[idx]
            result[i] = if (denom > 1e-8f) output[idx] / denom else 0f
        }
        return result
    }

    private fun reflectPadCenter(signal: FloatArray): FloatArray {
        val n = signal.size
        val padded = FloatArray(n + nFft)
        if (n == 0) return padded
        if (n == 1) {
            padded.fill(signal[0])
            return padded
        }

        // Left reflect padding: indices [0, halfFft)
        for (i in 0 until halfFft) {
            padded[i] = signal[reflectIndex(halfFft - i, n)]
        }
        // Center signal
        signal.copyInto(padded, destinationOffset = halfFft)
        // Right reflect padding: indices [halfFft + n, n + nFft)
        for (i in 0 until halfFft) {
            padded[halfFft + n + i] = signal[reflectIndex(n - 2 - i, n)]
        }
        return padded
    }

    private fun reflectIndex(idx: Int, length: Int): Int {
        var i = idx
        val period = 2 * (length - 1)
        if (period <= 0) return 0
        i %= period
        if (i < 0) i += period
        return if (i >= length) period - i else i
    }

    /**
     * Mixed-radix Stockham autosort FFT.
     * Forward uses `exp(-i * 2*pi*k*n / N)`; inverse uses `exp(+i * 2*pi*k*n / N) / N`.
     */
    private fun fftInPlace(
        re: FloatArray,
        im: FloatArray,
        bufRe: FloatArray,
        bufIm: FloatArray,
        inverse: Boolean,
    ) {
        val sign = if (inverse) -1f else 1f
        // For inverse (+2pi), sin(+theta) = -sin(-theta), so multiply precomputed sinTable by `sign`
        // For small-radix fixed constants: sin_rad = -sign * sin(+2pi/r) (forward -> -sin, inverse -> +sin)
        val sin3 = -sign * SIN_2PI_3
        val sin5a = -sign * SIN_2PI_5
        val sin5b = -sign * SIN_4PI_5

        var srcRe = re
        var srcIm = im
        var dstRe = bufRe
        var dstIm = bufIm

        var q = 1
        for (radix in radices) {
            val m = nFft / (q * radix)
            val mq = m * q
            val rq = radix * q

            when (radix) {
                2 -> {
                    for (b in 0 until m) {
                        val inBase = b * q
                        val outBase = b * rq
                        for (c in 0 until q) {
                            val i0 = inBase + c
                            val i1 = i0 + mq
                            val x0r = srcRe[i0]
                            val x0i = srcIm[i0]
                            val raw1r = srcRe[i1]
                            val raw1i = srcIm[i1]

                            val z1r: Float
                            val z1i: Float
                            if (c == 0) {
                                z1r = raw1r
                                z1i = raw1i
                            } else {
                                val tw = c * m
                                val wr = cosTable[tw]
                                val wi = sign * sinTable[tw]
                                z1r = wr * raw1r - wi * raw1i
                                z1i = wr * raw1i + wi * raw1r
                            }

                            val o0 = outBase + c
                            val o1 = o0 + q
                            dstRe[o0] = x0r + z1r
                            dstIm[o0] = x0i + z1i
                            dstRe[o1] = x0r - z1r
                            dstIm[o1] = x0i - z1i
                        }
                    }
                }
                3 -> {
                    for (b in 0 until m) {
                        val inBase = b * q
                        val outBase = b * rq
                        for (c in 0 until q) {
                            val i0 = inBase + c
                            val i1 = i0 + mq
                            val i2 = i1 + mq

                            val z0r = srcRe[i0]
                            val z0i = srcIm[i0]
                            val z1r: Float
                            val z1i: Float
                            val z2r: Float
                            val z2i: Float
                            if (c == 0) {
                                z1r = srcRe[i1]
                                z1i = srcIm[i1]
                                z2r = srcRe[i2]
                                z2i = srcIm[i2]
                            } else {
                                val tw1 = c * m
                                val w1r = cosTable[tw1]
                                val w1i = sign * sinTable[tw1]
                                val r1 = srcRe[i1]
                                val im1 = srcIm[i1]
                                z1r = w1r * r1 - w1i * im1
                                z1i = w1r * im1 + w1i * r1

                                val tw2 = tw1 shl 1
                                val w2r = cosTable[tw2]
                                val w2i = sign * sinTable[tw2]
                                val r2 = srcRe[i2]
                                val im2 = srcIm[i2]
                                z2r = w2r * r2 - w2i * im2
                                z2i = w2r * im2 + w2i * r2
                            }

                            val t1r = z1r + z2r
                            val t1i = z1i + z2i
                            val t2r = z1r - z2r
                            val t2i = z1i - z2i

                            val m1r = z0r + COS_2PI_3 * t1r
                            val m1i = z0i + COS_2PI_3 * t1i
                            val m2r = -sin3 * t2i
                            val m2i = sin3 * t2r

                            val o0 = outBase + c
                            val o1 = o0 + q
                            val o2 = o1 + q
                            dstRe[o0] = z0r + t1r
                            dstIm[o0] = z0i + t1i
                            dstRe[o1] = m1r + m2r
                            dstIm[o1] = m1i + m2i
                            dstRe[o2] = m1r - m2r
                            dstIm[o2] = m1i - m2i
                        }
                    }
                }
                5 -> {
                    for (b in 0 until m) {
                        val inBase = b * q
                        val outBase = b * rq
                        for (c in 0 until q) {
                            val i0 = inBase + c
                            val i1 = i0 + mq
                            val i2 = i1 + mq
                            val i3 = i2 + mq
                            val i4 = i3 + mq

                            val z0r = srcRe[i0]
                            val z0i = srcIm[i0]
                            val z1r: Float
                            val z1i: Float
                            val z2r: Float
                            val z2i: Float
                            val z3r: Float
                            val z3i: Float
                            val z4r: Float
                            val z4i: Float
                            if (c == 0) {
                                z1r = srcRe[i1]
                                z1i = srcIm[i1]
                                z2r = srcRe[i2]
                                z2i = srcIm[i2]
                                z3r = srcRe[i3]
                                z3i = srcIm[i3]
                                z4r = srcRe[i4]
                                z4i = srcIm[i4]
                            } else {
                                val tw1 = c * m
                                val tw2 = tw1 * 2
                                val tw3 = tw1 * 3
                                val tw4 = tw1 * 4

                                val w1r = cosTable[tw1]; val w1i = sign * sinTable[tw1]
                                val w2r = cosTable[tw2]; val w2i = sign * sinTable[tw2]
                                val w3r = cosTable[tw3]; val w3i = sign * sinTable[tw3]
                                val w4r = cosTable[tw4]; val w4i = sign * sinTable[tw4]

                                val r1 = srcRe[i1]; val im1 = srcIm[i1]
                                val r2 = srcRe[i2]; val im2 = srcIm[i2]
                                val r3 = srcRe[i3]; val im3 = srcIm[i3]
                                val r4 = srcRe[i4]; val im4 = srcIm[i4]

                                z1r = w1r * r1 - w1i * im1; z1i = w1r * im1 + w1i * r1
                                z2r = w2r * r2 - w2i * im2; z2i = w2r * im2 + w2i * r2
                                z3r = w3r * r3 - w3i * im3; z3i = w3r * im3 + w3i * r3
                                z4r = w4r * r4 - w4i * im4; z4i = w4r * im4 + w4i * r4
                            }

                            val t1r = z1r + z4r; val t1i = z1i + z4i
                            val t2r = z2r + z3r; val t2i = z2i + z3i
                            val t3r = z1r - z4r; val t3i = z1i - z4i
                            val t4r = z2r - z3r; val t4i = z2i - z3i

                            val a1r = z0r + COS_2PI_5 * t1r + COS_4PI_5 * t2r
                            val a1i = z0i + COS_2PI_5 * t1i + COS_4PI_5 * t2i
                            val b1r = -(sin5a * t3i + sin5b * t4i)
                            val b1i = sin5a * t3r + sin5b * t4r

                            val a2r = z0r + COS_4PI_5 * t1r + COS_2PI_5 * t2r
                            val a2i = z0i + COS_4PI_5 * t1i + COS_2PI_5 * t2i
                            val b2r = -(sin5b * t3i - sin5a * t4i)
                            val b2i = sin5b * t3r - sin5a * t4r

                            val o0 = outBase + c
                            val o1 = o0 + q
                            val o2 = o1 + q
                            val o3 = o2 + q
                            val o4 = o3 + q
                            dstRe[o0] = z0r + t1r + t2r
                            dstIm[o0] = z0i + t1i + t2i
                            dstRe[o1] = a1r + b1r
                            dstIm[o1] = a1i + b1i
                            dstRe[o2] = a2r + b2r
                            dstIm[o2] = a2i + b2i
                            dstRe[o3] = a2r - b2r
                            dstIm[o3] = a2i - b2i
                            dstRe[o4] = a1r - b1r
                            dstIm[o4] = a1i - b1i
                        }
                    }
                }
            }

            // Ping-pong buffers
            val tmpR = srcRe; srcRe = dstRe; dstRe = tmpR
            val tmpI = srcIm; srcIm = dstIm; dstIm = tmpI
            q = rq
        }

        if (srcRe !== re) {
            srcRe.copyInto(re)
            srcIm.copyInto(im)
        }

        if (inverse) {
            val invN = 1f / nFft
            for (i in 0 until nFft) {
                re[i] *= invN
                im[i] *= invN
            }
        }
    }

    companion object {
        private const val COS_2PI_3 = -0.5f
        private const val SIN_2PI_3 = 0.8660254f
        private const val COS_2PI_5 = 0.309017f
        private const val SIN_2PI_5 = 0.95105654f
        private const val COS_4PI_5 = -0.809017f
        private const val SIN_4PI_5 = 0.58778524f

        /**
         * Factorizes [n] into radices `{5, 3, 2}` placing 5 and 3 first so early stages
         * (with `q = 1`) skip twiddle multiplications.
         */
        fun factorizeRadices235(n: Int): IntArray {
            require(n > 0) { "nFft must be positive, got $n" }
            var rem = n
            val factors = ArrayList<Int>(16)
            while (rem % 5 == 0) {
                factors.add(5)
                rem /= 5
            }
            while (rem % 3 == 0) {
                factors.add(3)
                rem /= 3
            }
            while (rem % 2 == 0) {
                factors.add(2)
                rem /= 2
            }
            require(rem == 1) { "nFft=$n has unsupported prime factor ($rem); only 2^a * 3^b * 5^c supported" }
            return factors.toIntArray()
        }
    }
}
