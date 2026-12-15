package com.kinetix3d.render

object Phase4Shaders {
    const val POLYGON_SDF_FRAG = """#version 300 es
precision highp float;
in vec2 vUv;
out vec4 outColor;

const int MAX_SEGMENTS = 256;

layout(std140) uniform PolygonData {
  // xy = p0, zw = p1
  vec4 uSegments[MAX_SEGMENTS];
  // x = featherStart, y = featherEnd, z = isLine(flag), w = unused
  vec4 uSegmentFeathers[MAX_SEGMENTS];
};

uniform int uSegmentCount;
uniform vec4 uColor;
uniform float uFeather;
uniform int uMode; // 0=fill 1=mask 2=stroke
uniform float uStrokeWidth;
uniform int uUseSecond;
uniform int uCsgOp; // 0=NONE 1=UNION 2=SUBTRACT 3=INTERSECT 4=XOR
uniform int uSegmentCount2;
uniform sampler2D uSource;
uniform int uHasSource;
uniform int uInvert;
uniform vec2 uTileOffset;
uniform vec2 uTileScale;

float sdSegment(vec2 p, vec2 a, vec2 b, out float tOut) {
  vec2 pa = p - a;
  vec2 ba = b - a;
  float denom = max(dot(ba, ba), 1e-8);
  float t = clamp(dot(pa, ba) / denom, 0.0, 1.0);
  tOut = t;
  return length(pa - ba * t);
}

float sdPolygon(vec2 p, int start, int count, out float featherAtClosest) {
  float minD = 1e9;
  float bestT = 0.0;
  int bestIdx = 0;
  // winding/sign via ray crossings
  float signAcc = 1.0;
  // compute min distance and closest segment
  for (int i = 0; i < MAX_SEGMENTS; i++) {
    if (i >= count) break;
    int idx = start + i;
    vec4 seg = uSegments[idx];
    vec2 a = seg.xy;
    vec2 b = seg.zw;
    float t;
    float d = sdSegment(p, a, b, t);
    if (d < minD) {
      minD = d;
      bestT = t;
      bestIdx = idx;
    }
  }
  // even-odd winding sign
  bool inside = false;
  for (int i = 0; i < MAX_SEGMENTS; i++) {
    if (i >= count) break;
    int idx = start + i;
    vec4 seg = uSegments[idx];
    vec2 a = seg.xy;
    vec2 b = seg.zw;
    bool cond = ((a.y > p.y) != (b.y > p.y));
    if (cond) {
      float xInt = (b.x - a.x) * (p.y - a.y) / ((b.y - a.y) + 1e-8) + a.x;
      if (p.x < xInt) inside = !inside;
    }
  }
  float signedDist = inside ? -minD : minD;
  vec4 f = uSegmentFeathers[bestIdx];
  featherAtClosest = mix(f.x, f.y, clamp(bestT, 0.0, 1.0));
  return signedDist;
}

float csg(float d1, float d2, int op) {
  if (op == 1) return min(d1, d2);          // UNION
  if (op == 2) return max(d1, -d2);         // SUBTRACT
  if (op == 3) return max(d1, d2);           // INTERSECT
  if (op == 4) return max(min(d1, d2), -max(d1, d2)); // XOR
  return d1;
}

void main() {
  vec2 p = uTileOffset + vUv * uTileScale;
  float feather1 = uFeather;
  float d1 = sdPolygon(p, 0, uSegmentCount, feather1);
  float d = d1;
  float featherAtClosest = feather1;
  if (uUseSecond == 1 && uSegmentCount2 > 0) {
    float feather2 = uFeather;
    float d2 = sdPolygon(p, uSegmentCount, uSegmentCount2, feather2);
    d = csg(d1, d2, uCsgOp);
    // pick feather from nearer contour
    featherAtClosest = abs(d1) <= abs(d2) ? feather1 : feather2;
  }

  float effFeather = max(featherAtClosest, uFeather);
  float aa = fwidth(d);
  float edge = max(effFeather, aa);
  float alpha = 1.0 - smoothstep(-edge, edge, d);

  float maskAlpha = (uInvert == 1) ? (1.0 - alpha) : alpha;
  if (uMode == 2) { // stroke
    float hw = max(uStrokeWidth * 0.5, aa);
    float stroke = 1.0 - smoothstep(hw - aa, hw + aa, abs(d));
    float a = clamp(stroke * uColor.a, 0.0, 1.0);
    outColor = vec4(uColor.rgb * a, a);
  } else if (uMode == 1) { // mask mode: alpha-masked source video (premultiplied)
    if (uHasSource == 0) {
      outColor = vec4(0.0, 0.0, 0.0, 0.0);
    } else {
      vec4 src = texture(uSource, vUv);
      float finalA = clamp(maskAlpha * uColor.a, 0.0, 1.0);
      outColor = vec4(src.rgb * finalA, src.a * finalA);
    }
  } else { // fill mode
    float a = clamp(maskAlpha * uColor.a, 0.0, 1.0);
    outColor = vec4(uColor.rgb * a, a);
  }
}
"""

    const val LOUPE_FRAG = """#version 300 es
precision highp float;
in vec2 vUv;
out vec4 outColor;
uniform sampler2D uSource;
uniform vec2 uSampleCenter;
uniform vec2 uDisplayCenterPx;
uniform vec2 uViewport;
uniform float uRadiusPx;
uniform float uZoom;

void main() {
  vec2 deltaPx = gl_FragCoord.xy - uDisplayCenterPx;
  if (length(deltaPx) > uRadiusPx) discard;
  vec2 sampleUv = uSampleCenter + deltaPx / (uViewport * max(uZoom, 0.001));
  outColor = texture(uSource, clamp(sampleUv, 0.0, 1.0));
}
"""

    const val ONION_SKIN_FRAG = """#version 300 es
precision mediump float;
in vec2 vUv;
out vec4 outColor;
uniform sampler2D uFrame;
uniform float uAlpha;
uniform vec3 uTint;
void main() {
  vec4 c = texture(uFrame, vUv);
  outColor = vec4(mix(c.rgb, c.rgb * uTint, 0.35), c.a * uAlpha);
}
"""

    const val CURVE_DEFORM_VERT = """#version 300 es
precision highp float;
precision highp sampler2D;
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec2 aUv;
uniform sampler2D uArcLut;
uniform int uLutSamples;
uniform float uDeformStrength;
uniform vec2 uViewport;
uniform vec2 uTileOffset;
uniform vec2 uTileScale;
out vec2 vUv;

vec4 lutSample(int idx, int row) {
  return texelFetch(uArcLut, ivec2(clamp(idx, 0, uLutSamples - 1), row), 0);
}

vec4 lutLerp(float t, int row) {
  float f = clamp(t, 0.0, 1.0) * float(max(uLutSamples - 1, 1));
  int i0 = int(floor(f));
  int i1 = min(i0 + 1, uLutSamples - 1);
  float fr = fract(f);
  return mix(lutSample(i0, row), lutSample(i1, row), fr);
}

void main() {
  float t = clamp(aUv.x, 0.0, 1.0);
  vec4 p = lutLerp(t, 0); // pos.xy
  vec4 tangent = lutLerp(t, 1); // tangent.xy
  vec4 nrm = lutLerp(t, 2); // normal.xy
  // aPos.y is the across-path offset in normalized units; aPos.x is along-path (0..1)
  vec2 flatPos = aPos;
  vec2 deformed = p.xy + nrm.xy * ((aPos.y - 0.5) * 2.0 * 0.1);
  vec2 finalPos = mix(flatPos, deformed, clamp(uDeformStrength, 0.0, 1.0));
  // map composition-space 0..1 into tile-local UV/clip space
  vec2 safeScale = max(uTileScale, vec2(1e-5));
  vUv = (aUv - uTileOffset) / safeScale;
  vec2 tilePos = (finalPos - uTileOffset) / safeScale;
  vec2 clip = tilePos * 2.0 - 1.0;
  gl_Position = vec4(clip, 0.0, 1.0);
}
"""

    const val CURVE_DEFORM_FRAG = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uSource;
out vec4 outColor;
void main() {
  if (vUv.x < 0.0 || vUv.x > 1.0 || vUv.y < 0.0 || vUv.y > 1.0) {
    outColor = vec4(0.0);
    return;
  }
  outColor = texture(uSource, vUv);
}
"""
}
