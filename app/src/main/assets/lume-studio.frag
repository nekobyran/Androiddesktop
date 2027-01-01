#version 300 es
// Androiddesktop, Apache-2.0. Optics based on the MIT liquid-glass-studio model.
// See licenses/LumeGlass.NOTICE.
precision highp float;
precision highp int;

uniform highp sampler2D desktopTexture;
in vec2 uv;
out vec4 pixel;

uniform vec2 surfaceOrigin, surfaceSize, lensOrigin, lensSize;
uniform vec2 outputOrigin, outputSize, sampleBoundsMin, sampleBoundsMax;
uniform vec4 effect, cornerHorizontal, cornerVertical, contourInfo;
uniform vec4 contourPoints[128];
uniform vec4 glassControl, tintControl, blurControl, shadowControl;
uniform vec4 glareControl, glareControl2, edgeControl, edgeControl2;

const float PI = 3.14159265358979;
const vec2 flipY = vec2(1., -1.);
float scale;
vec2 screen;
vec2 local;
vec3 backdrop;

float unit(float x) { return clamp(x, 0., 1.); }
float squareLength(vec2 p) { return dot(p,p); }

// Signed squared distance candidates. A curve's local y points into the lens.
void candidate(inout vec2 nearest, vec2 residual, vec2 normal) {
    float metric = squareLength(residual);
    if (metric < nearest.x) nearest = vec2(metric, dot(residual, normal));
}

vec2 onJoin(vec3 k, float t) {
    return t * (vec2(3. * k.x * (2. - t),0.) + k.yz * (t * t));
}

void curvedSide(inout vec2 nearest, vec2 p, vec3 k) {
    if (k.z <= 0.) return;
    vec2 end = vec2(3. * k.x + k.y, k.z);
    if (squareLength(p - clamp(p, vec2(0.), end)) >= nearest.x) return;
    // Seed the perpendicular projection with the closest chord.
    float error = 1e30;
    float t = 0.;
    vec2 bounds = vec2(0.,1.);
    vec2 start = vec2(0.);
    for (int j = 1; j <= 8; ++j) {
        float u = float(j) / 8.;
        vec2 finish = onJoin(k,u);
        vec2 edge = finish - start;
        float along = unit(dot(p - start,edge) / max(squareLength(edge),1e-12));
        float e = squareLength(p - (start + along * edge));
        if (e < error) {
            error = e;
            t = u - .125 + .125 * along;
            bounds = clamp(u + vec2(-.25,.125),0.,1.);
        }
        start = finish;
    }
    vec2 base = vec2(6. * k.x,0.);
    for (int j = 0; j < 10; ++j) {
        vec2 displacement = onJoin(k,t) - p;
        vec2 speed = base * (1. - t) + 3. * k.yz * t * t;
        float slope = dot(displacement,speed);
        float curvature = squareLength(speed) + dot(displacement,6. * t * k.yz - base);
        float root = t - slope / max(curvature,1e-8);
        if (abs(root - t) < 5e-7) break;
        if (slope > 0.) bounds.y = t;
        else bounds.x = t;
        t = curvature > 0. && root > bounds.x && root < bounds.y ? root : (bounds.x + bounds.y) * .5;
    }
    vec2 tangent = base * (1. - t) + 3. * k.yz * t * t;
    candidate(nearest,p - onJoin(k,t),tangent.yx * flipY);
    candidate(nearest,p,vec2(0.,-1.));
    candidate(nearest,p - end,k.zy * flipY);
}

float field(vec2 position) {
    vec2 extent = lensSize * .5;
    float r = min(contourInfo.y,min(extent.x,extent.y));
    vec2 p = abs(position) / r;
    vec2 h = extent / r;
    vec2 straight = max(h - 1. - vec2(cornerHorizontal.w,cornerVertical.w),0.);
    vec2 gap = h - p;
    if (p.x <= straight.x && gap.y <= gap.x) return -gap.y * r;
    if (p.y <= straight.y && gap.x <= gap.y) return -gap.x * r;
    vec2 nearest = vec2(1e30,0.);
    candidate(nearest,vec2(max(p.x - straight.x,0.),-gap.y),vec2(0.,1.));
    candidate(nearest,vec2(-gap.x,max(p.y - straight.y,0.)),vec2(1.,0.));
    vec2 offset = p - (h - 1.);
    vec2 right = cornerVertical.z > 0. ? normalize(cornerVertical.yz) : vec2(1.,0.);
    vec2 top = cornerHorizontal.z > 0. ? normalize(cornerHorizontal.zy) : vec2(0.,1.);
    vec2 radial = dot(offset,right) >= dot(offset,top) ? right : top;
    if (dot(offset,right + top) > 0. && squareLength(offset) >= 1e-12 &&
        offset.y * right.x >= offset.x * right.y && offset.x * top.y >= offset.y * top.x)
        radial = normalize(offset);
    candidate(nearest,offset - radial,radial);
    curvedSide(nearest,vec2(p.x - straight.x,gap.y),cornerHorizontal.xyz);
    curvedSide(nearest,vec2(p.y - straight.y,gap.x),cornerVertical.xyz);
    return sqrt(nearest.x) * (nearest.y < 0. ? -r : r);
}

float occlusion(vec2 p) {
    if (shadowControl.x <= 0.) return 0.;
    float distanceDp = abs(field(p + shadowControl.zw * scale)) / scale;
    return .6 * shadowControl.x * exp(-distanceDp / shadowControl.y);
}

vec4 fetchAt(vec2 point, float level) {
    vec2 bounded = clamp(point,sampleBoundsMin,sampleBoundsMax);
    return textureLod(desktopTexture,(bounded - outputOrigin) / outputSize,level);
}

vec3 known(vec2 p, float level) {
    vec4 sampleColor = fetchAt(p,level);
    return mix(backdrop,sampleColor.rgb / max(.0001,sampleColor.a),unit(sampleColor.a));
}

vec3 gaussian(vec2 p) {
    if (blurControl.x <= 1.5) {
        const vec2 taps[4] = vec2[4](vec2(1.,0.),vec2(-1.,0.),vec2(0.,1.),vec2(0.,-1.));
        const float center = .978265 * .978265;
        const float side = .010868 * .978265;
        vec3 filtered = center * known(p,0.);
        for (int i = 0; i < 4; ++i) filtered += side * known(p + taps[i],0.);
        return filtered / (center + 4. * side);
    }
    const float kernel[3] = float[3](1.,.60653066,.13533528);
    float sigma = blurControl.x / 3.;
    float level = max(0.,log2(sigma));
    vec3 sum = vec3(0.);
    float total = 0.;
    for (int y = -2; y <= 2; ++y) {
        for (int x = -2; x <= 2; ++x) {
            float weight = kernel[abs(x)] * kernel[abs(y)];
            sum += weight * known(p + vec2(x,y) * sigma,level);
            total += weight;
        }
    }
    return sum / total;
}

vec3 through(vec2 shift, float blend) {
    vec2 at = screen + shift * flipY;
    vec3 rgb = gaussian(at);
    if (blend < 1.) rgb = mix(known(at,0.),rgb,blend);
    return clamp(rgb - occlusion(local + shift),0.,1.);
}

// D65 CIELAB, working in Cartesian chroma coordinates throughout.
const vec3 whitePoint = vec3(.95045592705,1.,1.08905775076);
vec3 brighten(vec3 rgb, float light, float chroma, float ceiling) {
    vec3 linear = mix(rgb / 12.92,pow(max((rgb + .055) / 1.055,0.),vec3(2.4)),greaterThan(rgb,vec3(.04045)));
    mat3 toXYZ = mat3(.4124,.2126,.0193, .3576,.7152,.1192, .1805,.0722,.9505);
    vec3 xyz = (toXYZ * linear) / whitePoint;
    vec3 f = mix(7.78703703704 * xyz + .13793103448,pow(max(xyz,0.),vec3(.333333333)),
                 greaterThan(xyz,vec3(.00885645167)));
    vec2 ab = vec2(500.,200.) * (f.xy - f.yz);
    float c = length(ab);
    if (chroma > 0.) ab = (c + chroma) * (c > 1e-6 ? ab / c : vec2(1.,0.));
    float l = clamp(116. * f.y - 16. + light,0.,ceiling);
    f = vec3(ab.x / 500.,0.,-ab.y / 200.) + (l + 16.) / 116.;
    xyz = whitePoint * mix(.12841854934 * (f - .137931034),f * f * f,greaterThan(f,vec3(.206897)));
    mat3 toRGB = mat3(3.2406255,-.9689307,.0557101, -1.537208,1.8757561,-.2040211, -.4986286,.0415175,1.0569959);
    linear = toRGB * xyz;
    return mix(12.92 * linear,1.055 * pow(max(linear,0.),vec3(.41666666666)) - .055,
               greaterThan(linear,vec3(.0031308)));
}

float falloff(float depth, float span, float hardness) {
    float slope = 500. / max(span,.01);
    return pow(unit(1. + hardness - depth * slope * slope / 1500.),5.);
}

vec3 reflection(vec3 ray, vec3 base, float depth, vec2 gradient) {
    vec2 normal = gradient * (1414.213562 / 1080.);
    float gain = length(normal);
    float fresnel = glareControl2.z * falloff(depth,glareControl2.w,edgeControl.x);
    float tint = .5 * tintControl.a;
    vec3 white = vec3(1.);
    if (tint > 0.) white = brighten(mix(white,tintControl.rgb,tint),20. * fresnel,0.,100.);
    vec3 film = mix(base,white,.7 * fresnel * gain);
    vec2 axis = gain > 1e-6 ? normal / gain : vec2(0.);
    float phase = gain > 1e-6 ? atan(axis.y,axis.x) : 0.;
    if (phase < 0.) phase += 2. * PI;
    float angle = 2. * (phase - .25 * PI + glareControl.x);
    bool opposite = angle < -.5 * PI || (angle > 1.5 * PI && angle < 3.5 * PI);
    float lamp = opposite ? 1.2 * glareControl2.y : 1.2;
    float beam = (.5 + .5 * sin(angle)) * lamp * glareControl.y;
    float k = unit(pow(max(beam,0.),.1 + 2. * glareControl2.x))
            * falloff(depth,glareControl.z,glareControl.w);
    vec3 source = mix(ray,tintControl.rgb,tint);
    return mix(film,brighten(source,150. * k,30. * k,120.),k * gain);
}

vec2 perimeter(vec2 point) {
    int count = int(contourInfo.x + .5);
    float best = 1e30;
    float arc = 0.;
    vec3 a = contourPoints[0].xyz;
    for (int i = 1; i <= count; ++i) {
        vec3 b = contourPoints[i == count ? 0 : i].xyz;
        if (i == count) b.z = 1.;
        vec2 delta = b.xy - a.xy;
        float ratio = unit(dot(point - a.xy,delta) / max(squareLength(delta),1e-6));
        float cost = squareLength(point - (a.xy + ratio * delta));
        if (cost < best) {
            arc = mix(a.z,b.z,ratio);
            best = cost;
        }
        a = b;
    }
    return vec2(cos(4. * PI * arc),sin(4. * PI * arc));
}

float rim(float depth, vec2 g, float feather) {
    vec2 direction = vec2(g.x * g.x - g.y * g.y,2. * g.x * g.y) / max(squareLength(g),1e-12);
    vec2 axis = mix(perimeter(local / scale),direction,edgeControl2.z);
    float light = 2. * glareControl.x;
    float phase = acos(clamp(dot(axis,vec2(cos(light),-sin(light))),-1.,1.)) / PI;
    float span = edgeControl.w;
    if (span < 1e-5) return 0.;
    float fade = max(span * edgeControl2.x,max(1e-5,contourPoints[0].w / scale));
    float arc = 1. - smoothstep(max(span - fade,0.),span,phase);
    float width = edgeControl.z;
    float strip = 1. - smoothstep(max(width - feather,0.),width + feather,max(depth,0.));
    return unit(edgeControl.y * arc * strip);
}

vec4 outside(float depth, float confidence) {
    if (blurControl.z <= 0.) return vec4(0.);
    vec2 margin = min(uv,1. - uv) * surfaceSize;
    float mask = unit(min(margin.x,margin.y) / (8. * scale));
    float fade = 1. - smoothstep(blurControl.z - blurControl.w,blurControl.z,-depth);
    float amount = occlusion(local) * fade * mask;
    vec4 neutral = vec4(0.,0.,0.,amount);
    if (edgeControl2.w > .5) return neutral;
    float floorColor = min(backdrop.r,min(backdrop.g,backdrop.b));
    float alpha = unit(amount / max(1e-5,max(amount,floorColor)));
    return mix(neutral,vec4(max(backdrop * alpha - amount,0.),alpha),confidence);
}

void main() {
    scale = max(effect.w,.5);
    screen = surfaceOrigin + surfaceSize * uv;
    local = (screen - lensOrigin - lensSize * .5) * flipY;
    float sdf = field(local);
    float depth = -sdf / scale;
    float coverage = 1. - smoothstep(-1.08,1.08,sdf);
    vec4 original = fetchAt(screen,0.);
    backdrop = original.rgb / max(original.a,.0001);
    pixel = outside(depth,unit(original.a));
    if (coverage <= 0.) return;
    if (original.a < .0001) {
        pixel = vec4(0.);
        return;
    }

    float fraction = depth / glassControl.x;
    float strength = 0.;
    if (fraction < 1.) {
        float incidence = asin(unit((1. - fraction) * (1. - fraction)));
        float exitAngle = asin(clamp(sin(incidence) / glassControl.y,-1.,1.));
        strength = tan(incidence - exitAngle);
    }
    float softness = max(.5 / scale,edgeControl2.y);
    bool darken = edgeControl.y > 0. && edgeControl.z > .0001
               && abs(depth) < edgeControl.z + softness + 2. / scale;
    vec2 g = vec2(0.);
    if (strength > 0. || darken) {
        vec2 dx = vec2(1.,0.);
        g = .5 * vec2(field(local + dx) - field(local - dx),
                      field(local + dx.yx) - field(local - dx.yx));
    }
    vec3 ray;
    if (strength > 0.) {
        float blend = blurControl.y > .5 ? 1. : unit(fraction);
        vec2 shift = -g * 1414.213562 * glassControl.z * strength * scale;
        float split = .02 * glassControl.w;
        ray.r = through(shift * (1. + split),blend).r;
        ray.g = through(shift,blend).g;
        ray.b = through(shift * (1. - split),blend).b;
    } else {
        ray = through(vec2(0.),1.);
    }
    vec3 rgb = mix(ray,tintControl.rgb,.8 * tintControl.a);
    if (strength > 0.) rgb = reflection(ray,rgb,depth,g);
    if (darken) rgb *= 1. - rim(depth,g,softness);
    pixel = mix(pixel,vec4(clamp(rgb,0.,1.),1.),coverage * unit(original.a));
}
