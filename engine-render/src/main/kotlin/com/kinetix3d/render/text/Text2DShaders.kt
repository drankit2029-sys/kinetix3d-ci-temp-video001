/*
 * Kinetix3D Studio — engine-render (Phase 5B Text2D)
 * GLSL ES 3.00 shader sources for the Text2D kernel plus leak-free program
 * compilation. Shader strings stay here so Text2DKernel.kt focuses on the
 * render pipeline (god-file split).
 */

package com.kinetix3d.render.text

import android.opengl.GLES20

/** Text2D GLSL ES 3.00 programs (glyph pass, input copy, background pill). */
internal object Text2DShaders {
    const val VERTEX_SHADER: String = """#version 300 es
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec2 aUv;
layout(location = 2) in float aOpacity;
out vec2 vUv;
out float vOpacity;
void main(){
  gl_Position = vec4(aPos, 0.0, 1.0);
  vUv = aUv;
  vOpacity = aOpacity;
}
"""

    const val FRAGMENT_SHADER: String = """#version 300 es
precision highp float;
in vec2 vUv;
in float vOpacity;
uniform sampler2D uAtlas; // GL_R8 coverage
uniform vec4 uColor;
out vec4 fragColor;
void main(){
  float cov = texture(uAtlas, vUv).r;
  float a = clamp(cov * vOpacity * uColor.a, 0.0, 1.0);
  fragColor = vec4(uColor.rgb * a, a);
}
"""

    const val COPY_VERTEX_SHADER: String = """#version 300 es
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec2 aUv;
out vec2 vUv;
void main(){
  gl_Position = vec4(aPos, 0.0, 1.0);
  vUv = aUv;
}
"""

    const val COPY_FRAGMENT_SHADER: String = """#version 300 es
precision highp float;
in vec2 vUv;
uniform sampler2D uInput;
out vec4 fragColor;
void main(){
  fragColor = texture(uInput, vUv);
}
"""

    const val PILL_VERTEX_SHADER: String = """#version 300 es
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec2 aUv;
uniform vec4 uRect; // min.xy, max.xy in NDC
out vec2 vUv;
void main(){
  vec2 uv = aPos * 0.5 + 0.5;
  gl_Position = vec4(mix(uRect.xy, uRect.zw, uv), 0.0, 1.0);
  vUv = uv;
}
"""

    /** Pixel-space rounded-rect SDF with fwidth anti-aliasing (TXT-03). */
    const val PILL_FRAGMENT_SHADER: String = """#version 300 es
precision highp float;
in vec2 vUv;
uniform vec4 uColor;
uniform vec2 uSizePx;
uniform float uRadiusPx;
out vec4 fragColor;
float roundedBoxSdf(vec2 p, vec2 halfSize, float radius) {
  vec2 q = abs(p) - halfSize + radius;
  return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - radius;
}
void main() {
  vec2 p = (vUv - 0.5) * uSizePx;
  float r = clamp(uRadiusPx, 0.0, min(uSizePx.x, uSizePx.y) * 0.5);
  float d = roundedBoxSdf(p, uSizePx * 0.5, r);
  float aa = max(fwidth(d), 0.75);
  float a = (1.0 - smoothstep(-aa * 0.5, aa * 0.5, d)) * clamp(uColor.a, 0.0, 1.0);
  fragColor = vec4(uColor.rgb * a, a);
}
"""

    /**
     * Compile + link [vertexSrc]/[fragmentSrc]; deletes whichever shader was
     * created if the other fails (no GL object leak on partial failure).
     */
    fun compileProgram(
        vertexSrc: String,
        fragmentSrc: String,
    ): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vertexSrc)
        if (vs == 0) return 0
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSrc)
        if (fs == 0) {
            GLES20.glDeleteShader(vs)
            return 0
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, vs)
        GLES20.glAttachShader(p, fs)
        GLES20.glLinkProgram(p)
        val status = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, status, 0)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        if (status[0] == 0) {
            GLES20.glDeleteProgram(p)
            return 0
        }
        return p
    }

    private fun compileShader(
        type: Int,
        source: String,
    ): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, source)
        GLES20.glCompileShader(s)
        val status = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            GLES20.glDeleteShader(s)
            return 0
        }
        return s
    }
}
