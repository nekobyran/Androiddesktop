package io.github.androiddesktop.media

import android.content.Context
import android.opengl.GLES20
import androidx.annotation.OptIn
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram

enum class VideoChromaKey(val label: String, val green: Boolean, val white: Boolean) {
    Off("关闭抠像", false, false),
    GreenWhite("绿幕换白底", true, true),
    GreenBlack("绿幕换黑底", true, false),
    BlueWhite("蓝幕换白底", false, true),
    BlueBlack("蓝幕换黑底", false, false)
}

/** 在 Media3 同一条预览与导出管线内按主色分量差生成软蒙版，不回读视频帧。 */
@OptIn(UnstableApi::class)
internal class ChromaEffect(private val key: VideoChromaKey) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        gl { ChromaProgram(useHdr, key) }

    private class ChromaProgram(hdr: Boolean, key: VideoChromaKey) : BaseGlShaderProgram(hdr, 1) {
        private val program = GlProgram(
            """
            attribute vec4 aPosition;
            varying vec2 uv;
            void main() {
                gl_Position = aPosition;
                uv = 0.5 * (aPosition.xy + 1.0);
            }
            """.trimIndent(),
            """
            precision highp float;
            uniform sampler2D uFrame;
            uniform float uGreen;
            uniform float uBase;
            varying vec2 uv;
            void main() {
                vec3 rgb = texture2D(uFrame, uv).rgb;
                float primary = mix(rgb.b, rgb.g, uGreen);
                float other = max(rgb.r, mix(rgb.g, rgb.b, uGreen));
                float matte = smoothstep(0.06, 0.28, primary - other);
                gl_FragColor = vec4(mix(rgb, vec3(uBase), matte), 1.0);
            }
            """.trimIndent()
        ).apply {
            setBufferAttribute("aPosition", GlUtil.getNormalizedCoordinateBounds(), 4)
            setFloatUniform("uGreen", if (key.green) 1f else 0f)
            setFloatUniform("uBase", if (key.white) 1f else 0f)
        }

        override fun configure(inputWidth: Int, inputHeight: Int) = Size(inputWidth, inputHeight)

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) = gl {
            program.use()
            program.setSamplerTexIdUniform("uFrame", inputTexId, 0)
            program.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GlUtil.checkGlError()
        }

        override fun release() {
            try {
                gl { program.delete() }
            } finally {
                super.release()
            }
        }
    }

    companion object {
        private inline fun <T> gl(block: () -> T): T = try {
            block()
        } catch (error: GlUtil.GlException) {
            throw VideoFrameProcessingException.from(error)
        }
    }
}
