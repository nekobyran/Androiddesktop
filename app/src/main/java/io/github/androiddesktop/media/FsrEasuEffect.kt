package io.github.androiddesktop.media

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram

/** AMD FidelityFX FSR 1.0 EASU, adapted to a Media3 GLES fragment pass.
 * Copyright (c) 2021 Advanced Micro Devices, Inc. All rights reserved.
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 * https://github.com/GPUOpen-Effects/FidelityFX-FSR/blob/master/ffx-fsr/ffx_fsr1.h
 */
@UnstableApi
internal class FsrEasuEffect : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        EasuProgram(useHdr)
}

@UnstableApi
private class EasuProgram(private val hdr: Boolean) : BaseGlShaderProgram(hdr, 1) {
    private val program = GlProgram(VERTEX, if (hdr) COPY else EASU).apply {
        setBufferAttribute("aPosition", GlUtil.getNormalizedCoordinateBounds(), 4)
    }
    private var inputWidth = 0
    private var inputHeight = 0

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        this.inputWidth = inputWidth
        this.inputHeight = inputHeight
        return Size(inputWidth * if (hdr) 1 else 2, inputHeight * if (hdr) 1 else 2)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        program.use()
        program.setSamplerTexIdUniform("uTexture", inputTexId, 0)
        if (!hdr) {
            program.setFloatUniform("uWidth", inputWidth.toFloat())
            program.setFloatUniform("uHeight", inputHeight.toFloat())
        }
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

private const val COPY = """
precision highp float;
uniform sampler2D uTexture;
varying vec2 vTex;
void main() { gl_FragColor = texture2D(uTexture, vTex); }
"""

// Four nearest texels bound the 12-tap result to suppress ringing.
private const val EASU = """
precision highp float;
uniform sampler2D uTexture;
uniform float uWidth;
uniform float uHeight;
varying vec2 vTex;
vec3 sampleAt(vec2 p) {
    vec2 size = vec2(uWidth, uHeight);
    return texture2D(uTexture, (clamp(p, vec2(0.0), size - 1.0) + 0.5) / size).rgb;
}
float luma(vec3 c) { return c.g + 0.5 * (c.r + c.b); }
void edge(inout vec2 dir, inout float length, float w,
          float a, float b, float c, float d, float e) {
    float dx = d - b;
    float dy = e - a;
    float lx = clamp(abs(dx) / max(max(abs(d-c), abs(c-b)), 0.000001), 0.0, 1.0);
    float ly = clamp(abs(dy) / max(max(abs(e-c), abs(c-a)), 0.000001), 0.0, 1.0);
    dir += vec2(dx, dy) * w;
    length += (lx*lx + ly*ly) * w;
}
void tap(inout vec3 color, inout float weight, vec2 off, vec2 dir,
         vec2 len, float lob, float clipDist, vec3 value) {
    vec2 v = vec2(dot(off, dir), dot(off, vec2(-dir.y, dir.x))) * len;
    float d2 = min(dot(v, v), clipDist);
    float wb = 0.4*d2 - 1.0;
    float wa = lob*d2 - 1.0;
    float w = (1.5625*wb*wb - 0.5625) * wa*wa;
    color += value*w;
    weight += w;
}
void main() {
    vec2 pos = vTex * vec2(uWidth, uHeight) - 0.5;
    vec2 fp = floor(pos);
    vec2 p = pos - fp;
    vec3 b=sampleAt(fp+vec2(0.0,-1.0)), c=sampleAt(fp+vec2(1.0,-1.0));
    vec3 e=sampleAt(fp+vec2(-1.0,0.0)), f=sampleAt(fp), g=sampleAt(fp+vec2(1.0,0.0)), h=sampleAt(fp+vec2(2.0,0.0));
    vec3 i=sampleAt(fp+vec2(-1.0,1.0)), j=sampleAt(fp+vec2(0.0,1.0)), k=sampleAt(fp+vec2(1.0,1.0)), l=sampleAt(fp+vec2(2.0,1.0));
    vec3 n=sampleAt(fp+vec2(0.0,2.0)), o=sampleAt(fp+vec2(1.0,2.0));
    vec2 dir=vec2(0.0); float len=0.0;
    edge(dir,len,(1.0-p.x)*(1.0-p.y),luma(b),luma(e),luma(f),luma(g),luma(j));
    edge(dir,len,p.x*(1.0-p.y),luma(c),luma(f),luma(g),luma(h),luma(k));
    edge(dir,len,(1.0-p.x)*p.y,luma(f),luma(i),luma(j),luma(k),luma(n));
    edge(dir,len,p.x*p.y,luma(g),luma(j),luma(k),luma(l),luma(o));
    float d=dot(dir,dir);
    dir = d < 0.000030517578125 ? vec2(1.0,0.0) : dir*inversesqrt(d);
    len=0.25*len*len;
    float stretch=dot(dir,dir)/max(abs(dir.x),abs(dir.y));
    vec2 axis=vec2(1.0+(stretch-1.0)*len, 1.0-0.5*len);
    float lob=0.5-0.29*len, clipDist=1.0/lob;
    vec3 color=vec3(0.0); float weight=0.0;
    tap(color,weight,vec2(0.0,-1.0)-p,dir,axis,lob,clipDist,b);
    tap(color,weight,vec2(1.0,-1.0)-p,dir,axis,lob,clipDist,c);
    tap(color,weight,vec2(-1.0,1.0)-p,dir,axis,lob,clipDist,i);
    tap(color,weight,vec2(0.0,1.0)-p,dir,axis,lob,clipDist,j);
    tap(color,weight,vec2(0.0,0.0)-p,dir,axis,lob,clipDist,f);
    tap(color,weight,vec2(-1.0,0.0)-p,dir,axis,lob,clipDist,e);
    tap(color,weight,vec2(1.0,1.0)-p,dir,axis,lob,clipDist,k);
    tap(color,weight,vec2(2.0,1.0)-p,dir,axis,lob,clipDist,l);
    tap(color,weight,vec2(2.0,0.0)-p,dir,axis,lob,clipDist,h);
    tap(color,weight,vec2(1.0,0.0)-p,dir,axis,lob,clipDist,g);
    tap(color,weight,vec2(1.0,2.0)-p,dir,axis,lob,clipDist,o);
    tap(color,weight,vec2(0.0,2.0)-p,dir,axis,lob,clipDist,n);
    gl_FragColor=vec4(clamp(color/weight,min(min(f,g),min(j,k)),max(max(f,g),max(j,k))),1.0);
}
"""
