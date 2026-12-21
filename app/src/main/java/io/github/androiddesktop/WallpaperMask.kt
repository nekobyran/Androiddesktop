package io.github.androiddesktop

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.widget.ImageView
import androidx.annotation.RequiresApi
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** Independent AGSL implementation of Nyxuri's transition masks, using pre-scaled layers. */
@RequiresApi(33)
internal class WallpaperMask(
    private val image: ImageView,
    private val outgoing: ImageView,
    private val effect: PaperEffect,
    settings: WallpaperRenderSettings,
    random: Random = Random.Default,
) {
    private val radius = settings.blurRadiusDp * image.resources.displayMetrics.density
    private val blur = if (radius > 0) RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP) else null
    private val angle = random.nextDouble(2 * Math.PI)
    private val centerX = random.nextFloat()
    private val centerY = random.nextFloat()
    private val direction = random.nextFloat() * 4
    private val count = (4f + random.nextFloat() * 20f).roundToInt()

    private fun shader(old: Boolean) = RuntimeShader(MASK).apply {
        setFloatUniform("mode", when (effect) {
            PaperEffect.Wipe -> 1f
            PaperEffect.Disc -> 2f
            PaperEffect.Iris -> 3f
            PaperEffect.Portal -> 4f
            PaperEffect.Pixelate -> 5f
            PaperEffect.Stripes -> if (old) 7f else 6f
            else -> error("Not a spatial transition")
        })
        setFloatUniform("origin", centerX, centerY)
        setFloatUniform("axis", cos(angle).toFloat(), sin(angle).toFloat())
        setFloatUniform("count", count.toFloat())
        setFloatUniform("direction", direction)
    }

    private val next = shader(false)
    private val old = if (effect == PaperEffect.Stripes) shader(true) else null

    fun render(progress: Float) {
        fun bind(view: ImageView, shader: RuntimeShader) {
            shader.setFloatUniform("size", view.width.coerceAtLeast(1).toFloat(), view.height.coerceAtLeast(1).toFloat())
            shader.setFloatUniform("p", progress)
            val layer = RenderEffect.createRuntimeShaderEffect(shader, "source")
            view.setRenderEffect(if (blur == null) layer else RenderEffect.createChainEffect(blur, layer))
        }
        bind(image, next)
        if (old != null) bind(outgoing, old)
    }

    private companion object {
        const val MASK = """
            uniform shader source;
            uniform float2 size;
            uniform float2 origin;
            uniform float2 axis;
            uniform float direction;
            uniform float count;
            uniform float mode;
            uniform float p;

            half4 main(float2 point) {
                half4 color = source.eval(point);
                if (p <= 0.0) return mode == 7.0 ? color : half4(0);
                if (p >= 1.0) return color;
                float2 uv = point / size;
                float eased = smoothstep(0.0, 1.0, p);
                float mask = p;
                if (mode == 1.0) {
                    float d = direction < 0.5 ? 1.0-uv.x : direction < 1.5 ? uv.x :
                              direction < 2.5 ? 1.0-uv.y : uv.y;
                    mask = smoothstep(d, d + 0.01198, p * 1.01198);
                } else if (mode <= 4.0) {
                    float2 mid = mode == 3.0 ? float2(0.5) : origin;
                    float2 farthest = max(mid, 1.0-mid) * size;
                    float2 delta = point - mid * size;
                    float radius = length(farthest);
                    float soft = 0.00549 * size.y;
                    if (mode == 2.0) {
                        soft = 0.00599 * max(size.x, size.y);
                        radius = (radius + soft) * p;
                    } else if (mode == 3.0) {
                        delta.y /= 0.2 + 0.8 * eased;
                        radius *= eased;
                    } else {
                        radius = radius - (radius + soft) * eased;
                    }
                    float outside = smoothstep(radius-soft, radius+soft, length(delta));
                    mask = mode == 4.0 ? outside : 1.0-outside;
                } else if (mode == 5.0) {
                    float stepPx = max(1.0, ceil(mix(min(size.x,size.y)*0.17, 1.0, p)));
                    float2 q = (floor(point / stepPx) + 0.5) * stepPx;
                    half4 block = source.eval(clamp(q, float2(0.5), size-0.5));
                    color = mix(block, color, half(smoothstep(0.75,1.0,p)));
                    mask = eased;
                } else {
                    float lane = dot(uv, axis);
                    float2 normal = float2(-axis.y, axis.x);
                    float range = abs(normal.x) + abs(normal.y);
                    float distanceAlong = dot(uv-0.5,normal);
                    if (mod(floor(lane * count),2.0) != 0.0) distanceAlong = -distanceAlong;
                    float part = clamp((p - 0.1 * clamp(lane,0.0,1.0)) / 0.9, 0.0, 1.0);
                    float d = distanceAlong - (part-0.5) * (range+0.01596);
                    float strength = 1.0-abs(2.0*part-1.0);
                    float shadow = 1.0 - smoothstep(0.0,0.009975,abs(d));
                    color.rgb *= half((1.0-strength*0.2*shadow)*(1.0-p*0.1*strength));
                    mask = mode == 7.0 ? 1.0 : 1.0-smoothstep(-0.00399,0.00399,d);
                }
                return color * half(mask);
            }
        """
    }
}
