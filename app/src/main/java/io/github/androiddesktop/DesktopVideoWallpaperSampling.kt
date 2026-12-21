package io.github.androiddesktop

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram

/** Media3 samples the decoded texture once per output pixel, including repeated tiles. */
@UnstableApi
internal data class WallpaperSamplingEffect(
    val outputWidth: Int,
    val outputHeight: Int,
    val scaleMode: WallpaperScaleMode,
    val smooth: Boolean,
    val density: Float,
) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        WallpaperSamplingProgram(this, useHdr)
}

@UnstableApi
private class WallpaperSamplingProgram(
    private val effect: WallpaperSamplingEffect,
    useHdr: Boolean,
) : BaseGlShaderProgram(useHdr, 1) {
    private val program = GlProgram(VERTEX, FRAGMENT).apply {
        setBufferAttribute("aPosition", GlUtil.getNormalizedCoordinateBounds(), 4)
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        val inputAspect = inputWidth.toFloat() / inputHeight
        val outputAspect = effect.outputWidth.toFloat() / effect.outputHeight
        val scaleX = when (effect.scaleMode) {
            WallpaperScaleMode.Fit -> maxOf(1f, outputAspect / inputAspect)
            WallpaperScaleMode.Crop -> minOf(1f, outputAspect / inputAspect)
            WallpaperScaleMode.TileVertically, WallpaperScaleMode.Stretch -> 1f
            else -> effect.outputWidth / (effect.density * inputWidth)
        }
        val scaleY = when (effect.scaleMode) {
            WallpaperScaleMode.Fit -> maxOf(1f, inputAspect / outputAspect)
            WallpaperScaleMode.Crop -> minOf(1f, inputAspect / outputAspect)
            WallpaperScaleMode.TileHorizontally, WallpaperScaleMode.Stretch -> 1f
            else -> effect.outputHeight / (effect.density * inputHeight)
        }
        program.setFloatsUniform("uScale", floatArrayOf(scaleX, scaleY))
        program.setFloatUniform("uMode", effect.scaleMode.shaderId.toFloat())
        program.setFloatUniform("uSmooth", if (effect.smooth) 1f else 0f)
        program.setFloatsUniform("uInputSize", floatArrayOf(inputWidth.toFloat(), inputHeight.toFloat()))
        return Size(effect.outputWidth, effect.outputHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        program.use()
        program.setSamplerTexIdUniform("uTexture", inputTexId, 0)
        program.bindAttributesAndUniforms()
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GlUtil.checkGlError()
    }

    override fun release() {
        super.release()
        program.delete()
    }
}

private const val VERTEX = """
attribute vec4 aPosition;
varying vec2 vTex;
void main() {
    gl_Position = aPosition;
    vTex = aPosition.xy * 0.5 + 0.5;
}
"""

private const val FRAGMENT = """
precision highp float;
uniform sampler2D uTexture;
uniform vec2 uScale;
uniform vec2 uInputSize;
uniform float uMode;
uniform float uSmooth;
varying vec2 vTex;
void main() {
    vec2 p = (vTex - 0.5) * uScale + 0.5;
    if (uMode == 3.0 || uMode == 5.0) p.x = fract(vTex.x * uScale.x);
    if (uMode == 3.0 || uMode == 4.0) p.y = 1.0 - fract((1.0 - vTex.y) * uScale.y);
    if (any(lessThan(p, vec2(0.0))) || any(greaterThan(p, vec2(1.0)))) {
        gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0);
    } else {
        vec2 nearest = (floor(p * uInputSize) + 0.5) / uInputSize;
        gl_FragColor = texture2D(uTexture, mix(nearest, p, uSmooth));
    }
}
"""
