// SPDX-FileCopyrightText: 2026 RawLens contributors
// SPDX-License-Identifier: GPL-3.0-or-later
package com.matthew.rawlens

import android.opengl.GLES20 as GL
import kotlin.math.pow

/** Display grade frozen with the JPEG contract: the two Fujifilm-style deepenings and LUT strength. */
data class LookGrade(
    /** Colour Chrome Effect in stops, 0..[LookGradeShader.MAX_STOPS]; 0 is off. */
    val colourChrome: Float = 0f,
    /** Colour FX Blue in stops, 0..[LookGradeShader.MAX_STOPS]; 0 is off. */
    val colourFxBlue: Float = 0f,
    /** 1 = the selected LUT at full strength, 0 = straight through. */
    val lutIntensity: Float = 1f,
    /** White-balance shift toward red (+) or cyan (-), -1..1. */
    val wbRedCyan: Float = 0f,
    /** White-balance shift toward blue (+) or yellow (-), -1..1. */
    val wbBlueYellow: Float = 0f,
    /** Feed the LUT scene-linear before the tone mapper instead of display sRGB after it. */
    val lutLinear: Boolean = false,
)

/**
 * Fujifilm-style white-balance shift: a creative tint of the scene, applied as per-channel
 * gains on the linear picture before the tone mapper, so neutrals move the way a camera's
 * WB shift moves them. Two axes, R-C horizontal and B-Y vertical; green takes the residual
 * so the overall brightness stays put.
 */
internal object WhiteBalanceShift {
    const val KEY_RED_CYAN = "wb_shift_red_cyan"
    const val KEY_BLUE_YELLOW = "wb_shift_blue_yellow"

    /** A third of a stop per axis at the rim: a visible cast, not a different white balance. */
    private const val MAX_STOP = 0.35f

    fun gains(redCyan: Float, blueYellow: Float): FloatArray {
        val r = redCyan.takeIf(Float::isFinite)?.coerceIn(-1f, 1f) ?: 0f
        val b = blueYellow.takeIf(Float::isFinite)?.coerceIn(-1f, 1f) ?: 0f
        val rs = r * MAX_STOP
        val bs = b * MAX_STOP
        return floatArrayOf(
            2f.pow(rs),
            2f.pow(-(rs + bs) * 0.5f),
            2f.pow(bs),
        )
    }
}

/**
 * The grade sits on the encoded picture, after the tone mapper and the photo LUT, in the
 * same pass as both: one hue read, one gain, no extra buffer.
 *
 * A deepening, not a saturation slider: the affected hues are darkened in the shadows and
 * midtones (the highlights keep their brightness), and only that local hue gets a small
 * chroma lift. Neutral pixels never enter a window because the chroma gate closes first, and
 * skin (low-chroma orange) is held back so faces do not go muddy.
 */
internal object LookGradeShader {
    const val KEY_COLOUR_CHROME = "fuji_colour_chrome"
    const val KEY_COLOUR_FX_BLUE = "fuji_colour_fx_blue"
    const val KEY_LUT_INTENSITY = "photo_lut_intensity"
    const val KEY_LUT_LINEAR = "photo_lut_linear"

    /** The strongest chip carries the whole effect; the steps are 0.5 up to 3. */
    const val MAX_STOPS = 3f

    fun amount(stops: Float): Float =
        (if (stops.isFinite()) stops else 0f).coerceIn(0f, MAX_STOPS) / MAX_STOPS

    // z is 1 - LUT intensity on purpose: an unbound uniform reads as zero, and zero here
    // must stay the pre-existing full-strength LUT rather than silently disabling it.
    val GLSL = """
uniform highp vec3 u_look_grade;   // x = Colour Chrome, y = Colour FX Blue, z = 1 - LUT intensity
uniform highp vec3 u_wb_shift;     // per-channel gain minus one; zero is neutral
uniform highp int u_lut_linear;    // 1 = the LUT takes scene-linear input, before the tone mapper
highp vec3 wb_shift(highp vec3 linearColour) { return linearColour * (vec3(1.0) + u_wb_shift); }
highp vec3 lut_linear_grade(highp vec3 linearColour) {
    if (u_lut_linear == 0) return linearColour;
    return mix(linearColour, photoCube(linearColour), 1.0 - clamp(u_look_grade.z, 0.0, 1.0));
}
highp float lg_hue(highp vec3 c) {
    highp float mx = max(c.r, max(c.g, c.b));
    highp float mn = min(c.r, min(c.g, c.b));
    highp float d = mx - mn;
    if (d < 0.00001) return 0.0;
    highp float h = (mx == c.r) ? (c.g - c.b) / d
        : ((mx == c.g) ? (c.b - c.r) / d + 2.0 : (c.r - c.g) / d + 4.0);
    return mod(h, 6.0) * 60.0;
}
// 1 inside [b, c], 0 outside [a, d]; the red window wraps through 0 deg.
highp float lg_window(highp float h, highp float a, highp float b, highp float c, highp float d) {
    return smoothstep(a, b, h) * (1.0 - smoothstep(c, d, h));
}
highp vec3 fuji_grade(highp vec3 c);
highp vec3 look_grade(highp vec3 beforeLut, highp vec3 afterLut) {
    return fuji_grade(mix(beforeLut, afterLut, 1.0 - clamp(u_look_grade.z, 0.0, 1.0)));
}
highp vec3 fuji_grade(highp vec3 c) {
    if (u_look_grade.x <= 0.0 && u_look_grade.y <= 0.0) return c;
    highp float mx = max(c.r, max(c.g, c.b));
    highp float chroma = mx - min(c.r, min(c.g, c.b));
    if (chroma < 0.02) return c;
    highp float h = lg_hue(c);
    highp float luma = dot(c, vec3(0.2126, 0.7152, 0.0722));
    highp float tone = (1.0 - smoothstep(0.42, 0.92, luma)) * smoothstep(0.006, 0.05, luma);
    highp float reach = smoothstep(0.02, 0.28, chroma);
    // Red / orange / yellow and green for the warm look; cyan / blue for the cool one.
    highp float warm = max(lg_window(h, 340.0, 355.0, 55.0, 70.0),
                           lg_window(h, 80.0, 95.0, 150.0, 165.0));
    highp float cool = lg_window(h, 170.0, 185.0, 235.0, 255.0);
    highp float skin = lg_window(h, 8.0, 16.0, 38.0, 52.0) * (1.0 - smoothstep(0.30, 0.55, chroma));
    highp float warmAmount = u_look_grade.x * warm * tone * reach * (1.0 - 0.75 * skin);
    highp float coolAmount = u_look_grade.y * cool * tone * reach;
    highp float gain = 1.0 - 0.30 * warmAmount - 0.26 * coolAmount;
    highp vec3 graded = c * gain;
    highp float y = dot(graded, vec3(0.2126, 0.7152, 0.0722));
    graded = vec3(y) + (graded - vec3(y)) * (1.0 + 0.18 * max(warmAmount, coolAmount));
    return clamp(graded, 0.0, 1.0);
}
""".trimIndent()
}

/** Binds [LookGradeShader] for whichever program is current; a program without it is fine. */
internal class LookGradeGl {
    private class Locations(val grade: Int, val whiteBalance: Int, val lutLinear: Int)
    private val locations = HashMap<Int, Locations>()
    private val values = FloatArray(3)
    private val wbValues = FloatArray(3)

    fun bind(program: Int, grade: LookGrade) {
        val u = locations.getOrPut(program) {
            Locations(
                GL.glGetUniformLocation(program, "u_look_grade"),
                GL.glGetUniformLocation(program, "u_wb_shift"),
                GL.glGetUniformLocation(program, "u_lut_linear"),
            )
        }
        if (u.grade >= 0) {
            values[0] = LookGradeShader.amount(grade.colourChrome)
            values[1] = LookGradeShader.amount(grade.colourFxBlue)
            values[2] = 1f - grade.lutIntensity.coerceIn(0f, 1f)
            GL.glUniform3fv(u.grade, 1, values, 0)
        }
        if (u.whiteBalance >= 0) {
            val gains = WhiteBalanceShift.gains(grade.wbRedCyan, grade.wbBlueYellow)
            wbValues[0] = gains[0] - 1f
            wbValues[1] = gains[1] - 1f
            wbValues[2] = gains[2] - 1f
            GL.glUniform3fv(u.whiteBalance, 1, wbValues, 0)
        }
        if (u.lutLinear >= 0) GL.glUniform1i(u.lutLinear, if (grade.lutLinear) 1 else 0)
    }
}
