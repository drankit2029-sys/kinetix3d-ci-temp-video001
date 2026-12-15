/*
 * Kinetix3D Studio — engine-render (Phase 5B Particles2D)
 * Stateless seeded 2D particle emitter, GLES 3.0 core, glDrawArraysInstanced.
 *
 * 6-vertex quad (or point-sprite) per particle; per-instance seed only.
 * Closed-form birth cycle + drag/gravity/turbulence + 3-regime floorY bounce,
 * all computed in the vertex shader (stateless across frames). Governed by
 * pure-Kotlin [ParticleBudgetPolicy]. release() deletes all GL resources.
 */

package com.kinetix3d.render.kernels

import android.opengl.EGL14
import android.opengl.GLES20
import android.opengl.GLES30
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.HardwareTier
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.sqrt

class Particles2DKernel(
    private val profile: DeviceCapabilityProfile = DeviceCapabilityProfile.tier2Default(),
) {
    private var program = 0
    private var vao = 0
    private var quadVbo = 0
    private var ready = false

    // Cached uniform locations (SIM-05): queried once at initialize(), never per frame.
    private var uTextureLoc = -1
    private var uTimeLoc = -1
    private var uSeedLoc = -1
    private var uBirthRateLoc = -1
    private var uLifetimeLoc = -1
    private var uGravityLoc = -1
    private var uDragLoc = -1
    private var uTurbulenceLoc = -1
    private var uFloorYLoc = -1
    private var uRestitutionLoc = -1
    private var uAspectLoc = -1

    /** Compile program + static quad. Must run on the GL thread. Idempotent. */
    fun initialize(): Boolean {
        if (ready) return true
        program = compileProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        if (program == 0) return false
        // static 6-vertex quad (two triangles), strict CCW under Y-down NDC
        val vaoArr = IntArray(1)
        GLES30.glGenVertexArrays(1, vaoArr, 0)
        vao = vaoArr[0]
        val vboArr = IntArray(1)
        GLES20.glGenBuffers(1, vboArr, 0)
        quadVbo = vboArr[0]
        val quad =
            floatArrayOf(
                0f,
                0f,
                0f,
                1f,
                1f,
                0f,
                1f,
                0f,
                0f,
                1f,
                1f,
                1f,
            )
        val buf: FloatBuffer = ByteBuffer.allocateDirect(quad.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        buf.put(quad).position(0)
        GLES30.glBindVertexArray(vao)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, quadVbo)
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, quad.size * 4, buf, GLES20.GL_STATIC_DRAW)
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 2 * 4, 0)
        GLES30.glBindVertexArray(0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)

        uTextureLoc = GLES20.glGetUniformLocation(program, "uTexture")
        uTimeLoc = GLES20.glGetUniformLocation(program, "uTime")
        uSeedLoc = GLES20.glGetUniformLocation(program, "uSeed")
        uBirthRateLoc = GLES20.glGetUniformLocation(program, "uBirthRate")
        uLifetimeLoc = GLES20.glGetUniformLocation(program, "uLifetime")
        uGravityLoc = GLES20.glGetUniformLocation(program, "uGravity")
        uDragLoc = GLES20.glGetUniformLocation(program, "uDrag")
        uTurbulenceLoc = GLES20.glGetUniformLocation(program, "uTurbulence")
        uFloorYLoc = GLES20.glGetUniformLocation(program, "uFloorY")
        uRestitutionLoc = GLES20.glGetUniformLocation(program, "uRestitution")
        uAspectLoc = GLES20.glGetUniformLocation(program, "uAspect")
        ready = true
        return true
    }

    fun maxParticles(export: Boolean): Int = ParticleBudgetPolicy.maxParticles(profile.tier, export)

    /**
     * Render [count] particles (clamped by [ParticleBudgetPolicy]) into [outputFramebuffer].
     * Closed-form, stateless; no per-frame CPU state. Premultiplied alpha; blends additively.
     */
    fun render(
        inputTexture: Int,
        outputFramebuffer: Int,
        width: Int,
        height: Int,
        count: Int,
        timeSeconds: Float,
        seed: Int,
        birthRate: Float,
        lifetime: Float,
        gravity: Float,
        drag: Float,
        turbulence: Float,
        floorY: Float,
        restitution: Float,
        export: Boolean = false,
        tier: HardwareTier = profile.tier,
    ) {
        if (!ready || width <= 0 || height <= 0) return
        val n = ParticleBudgetPolicy.clampCount(count, tier, export)
        if (n <= 0) return

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outputFramebuffer)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glUseProgram(program)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, inputTexture)
        GLES20.glUniform1i(uTextureLoc, 0)
        GLES20.glUniform1f(uTimeLoc, timeSeconds.finiteOr(0f))
        GLES20.glUniform1i(uSeedLoc, seed)
        GLES20.glUniform1f(uBirthRateLoc, birthRate.finiteOr(1f))
        GLES20.glUniform1f(uLifetimeLoc, lifetime.finiteOr(1f).coerceAtLeast(1e-4f))
        GLES20.glUniform1f(uGravityLoc, gravity.finiteOr(0f))
        GLES20.glUniform1f(uDragLoc, drag.finiteOr(0f))
        GLES20.glUniform1f(uTurbulenceLoc, turbulence.finiteOr(0f))
        GLES20.glUniform1f(uFloorYLoc, floorY.finiteOr(1f).coerceIn(0f, 1f))
        GLES20.glUniform1f(uRestitutionLoc, restitution.finiteOr(0.5f).coerceIn(0f, 1f))
        GLES20.glUniform2f(uAspectLoc, width.toFloat() / height, 1f)

        // premultiplied additive blend
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        GLES30.glBindVertexArray(vao)
        GLES30.glDrawArraysInstanced(GLES20.GL_TRIANGLES, 0, 6, n)
        GLES30.glBindVertexArray(0)

        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    /** Delete all GL resources. Safe without a GL context (pure-JVM no-op). */
    fun release() {
        if (!ready && program == 0 && quadVbo == 0 && vao == 0) return
        if (EGL14.eglGetCurrentContext() != EGL14.EGL_NO_CONTEXT) {
            if (program != 0) GLES20.glDeleteProgram(program)
            if (quadVbo != 0) GLES20.glDeleteBuffers(1, intArrayOf(quadVbo), 0)
            if (vao != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
        }
        program = 0
        quadVbo = 0
        vao = 0
        ready = false
    }

    private fun Float.finiteOr(fallback: Float): Float = if (isFinite()) this else fallback

    private fun compileProgram(
        vertexSrc: String,
        fragmentSrc: String,
    ): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vertexSrc)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSrc)
        if (vs == 0 || fs == 0) {
            // Leak-free partial failure: delete whichever shader did compile.
            if (vs != 0) GLES20.glDeleteShader(vs)
            if (fs != 0) GLES20.glDeleteShader(fs)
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

    companion object {
        /**
         * Pure-JVM mirror of the 3-regime Y-down floor bounce in [VERTEX_SHADER]:
         * y grows downward, so the floor is an upper bound on y and an upward
         * bounce is a negative post-impact velocity.
         */
        internal fun evaluateBounceY(
            p0Y: Float,
            v0Y: Float,
            gravity: Float,
            floorY: Float,
            restitution: Float,
            age: Float,
        ): Float {
            val g = gravity * 0.1f
            val a = 0.5f * g
            val b = v0Y
            val c = p0Y - floorY
            val disc = b * b - 4f * a * c
            var tImpact = -1f
            if (abs(a) > 1e-5f && disc >= 0f) {
                val sq = sqrt(disc)
                val t1 = (-b - sq) / (2f * a)
                val t2 = (-b + sq) / (2f * a)
                val tCand = if (minOf(t1, t2) > 0f) minOf(t1, t2) else maxOf(t1, t2)
                if (tCand > 0f) tImpact = tCand
            } else if (abs(b) > 1e-5f) {
                val tLin = -c / b
                if (tLin > 0f) tImpact = tLin
            }
            var posY = p0Y + v0Y * age + 0.5f * g * age * age
            val rest = restitution.coerceIn(0f, 1f)
            if (p0Y < floorY && tImpact > 0f && age >= tImpact) {
                val tAfter = age - tImpact
                val vyAtImpact = v0Y + g * tImpact
                val vyBounce = -vyAtImpact * rest
                if (vyBounce < 0f) {
                    val yAfter = floorY + vyBounce * tAfter + 0.5f * g * tAfter * tAfter
                    posY = if (yAfter >= floorY) floorY else minOf(yAfter, floorY)
                }
            }
            if (p0Y <= floorY && gravity >= 0f) posY = minOf(posY, floorY)
            return posY
        }

        internal const val VERTEX_SHADER = """#version 300 es
precision highp float;
layout(location = 0) in vec2 aCorner; // 6-vertex quad corner in [0,1]
uniform float uTime;
uniform int uSeed;
uniform float uBirthRate;
uniform float uLifetime;
uniform float uGravity;
uniform float uDrag;
uniform float uTurbulence;
uniform float uFloorY;
uniform float uRestitution;
uniform vec2 uAspect;
out vec2 vUv;
out float vLife;

float hash11(float p){ p = fract(p * 0.1031); p *= p + 33.33; p *= p + p; return fract(p); }
float hash21(vec2 p){ vec3 p3 = fract(vec3(p.xyx) * 0.1031); p3 += dot(p3, p3.yzx + 33.33); return fract((p3.x + p3.y) * p3.z); }

vec2 emissionPos(float id){
  float hx = hash21(vec2(id, 1.0 + float(uSeed)));
  float hy = hash21(vec2(id, 7.0 + float(uSeed)));
  return vec2(hx, hy * 0.2); // emit across top strip
}

vec2 initialVelocity(float id){
  float ang = hash21(vec2(id, 13.0 + float(uSeed))) * 6.2831853;
  float spd = 0.2 + hash21(vec2(id, 17.0 + float(uSeed))) * 0.5;
  return vec2(cos(ang), -sin(ang) * 0.5 - 0.3) * spd;
}

// closed-form position with drag + gravity + turbulence
vec2 particlePos(float id, float age){
  vec2 p0 = emissionPos(id);
  vec2 v0 = initialVelocity(id);
  float drag = max(uDrag, 1e-4);
  // drag-integrated velocity: v(t) = v0 * exp(-drag*t); x(t) = p0 + v0*(1-exp(-drag*t))/drag
  float decay = exp(-drag * age);
  vec2 dragPos = p0 + v0 * (1.0 - decay) / drag;
  // gravity (constant accel) added (not dragged here for closed-form simplicity)
  vec2 grav = vec2(0.0, uGravity) * 0.1 * age * age * 0.5;
  // turbulence: deterministic closed-form sinusoidal wobble
  vec2 turb = vec2(
    sin(age * 3.0 + id * 12.9898 + float(uSeed)) * uTurbulence * 0.02,
    cos(age * 2.3 + id * 78.233 + float(uSeed)) * uTurbulence * 0.02
  );
  vec2 pos = dragPos + grav + turb;
  // ---- 3-regime floorY bounce (closed form, Y-down screen space) ----
  float floorY = clamp(uFloorY, 0.0, 1.0);
  float restitution = clamp(uRestitution, 0.0, 1.0);
  // earliest positive root of p0.y + v0.y * t + 0.5 * (uGravity * 0.1) * t * t = floorY
  float a = 0.5 * uGravity * 0.1;
  float b = v0.y;
  float c = p0.y - floorY;
  float disc = b * b - 4.0 * a * c;
  float tImpact = -1.0;
  if (abs(a) > 1e-5 && disc >= 0.0) {
    float sq = sqrt(disc);
    float t1 = (-b - sq) / (2.0 * a);
    float t2 = (-b + sq) / (2.0 * a);
    float tCand = min(t1, t2) > 0.0 ? min(t1, t2) : max(t1, t2);
    if (tCand > 0.0) tImpact = tCand;
  } else if (abs(b) > 1e-5) {
    float tLin = -c / b;
    if (tLin > 0.0) tImpact = tLin;
  }
  if (p0.y < floorY && tImpact > 0.0 && age >= tImpact) {
    float tAfter = age - tImpact;
    float vyAtImpact = v0.y + uGravity * 0.1 * tImpact;
    float vyBounce = -vyAtImpact * restitution; // reflect (negative == upward in Y-down)
    if (vyBounce < 0.0) {
      float yAfter = floorY + vyBounce * tAfter + 0.5 * uGravity * 0.1 * tAfter * tAfter;
      if (yAfter >= floorY) {
        pos.y = floorY; // regime 2: resting on floor
      } else {
        pos.y = min(yAfter, floorY); // regime 1: upward bounce arc
      }
    }
  }
  // Y-down: never sink past the floor while gravity pulls downward.
  if (p0.y <= floorY && uGravity >= 0.0) pos.y = min(pos.y, floorY);
  return pos;
}

void main(){
  float id = float(gl_InstanceID);
  float perCycle = max(uBirthRate, 1e-4) * uLifetime;
  float slotsPerCycle = max(perCycle, 1.0);
  // closed-form birth cycle: each instance occupies a stable phase slot
  float phase = hash11(id + float(uSeed) * 0.017);
  float cycleTime = uTime + phase * uLifetime;
  float age = mod(cycleTime, uLifetime);
  float life = age / uLifetime;
  // recompute id used for randomness per cycle to avoid repeats (still stateless)
  float cycle = floor(cycleTime / uLifetime);
  float rid = id + cycle * slotsPerCycle;
  vec2 pos = particlePos(rid, age);

  // quad corner offset (point-sprite fallback uses corner=0.5); aspect applies to the sprite only
  float size = 0.01 * (1.0 - life);
  vec2 corner = vec2((aCorner.x - 0.5) * size / max(uAspect.x, 1e-4), (aCorner.y - 0.5) * size);
  // Y-down [0,1] -> OpenGL NDC (y = 0 emits at top, falls downward toward floorY)
  vec2 ndc = vec2((pos.x + corner.x) * 2.0 - 1.0, 1.0 - (pos.y + corner.y) * 2.0);
  gl_Position = vec4(ndc, 0.0, 1.0);
  vUv = aCorner;
  vLife = life;
}
"""

        internal const val FRAGMENT_SHADER = """#version 300 es
precision highp float;
in vec2 vUv;
in float vLife;
uniform sampler2D uTexture;
out vec4 fragColor;
void main(){
  // soft round sprite
  vec2 c = vUv - 0.5;
  float d = length(c);
  float soft = smoothstep(0.5, 0.0, d);
  float fade = 1.0 - vLife;
  float a = clamp(soft * fade, 0.0, 1.0);
  vec4 tex = texture(uTexture, vUv);
  vec3 rgb = mix(vec3(1.0, 0.8, 0.4), tex.rgb, clamp(tex.a, 0.0, 1.0));
  // premultiplied output: rgb <= a everywhere
  fragColor = vec4(rgb * a, a);
}
"""
    }
}
