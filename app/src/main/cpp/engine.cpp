// xViz engine: audio analysis (FFT) + OpenGL ES 3.0 renderer. Single file, no external deps.
#include <jni.h>
#include <GLES3/gl3.h>
#include <android/log.h>
#include <cmath>
#include <cstring>
#include <cstdint>
#include <vector>
#include <algorithm>
#include "params.h"

#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "xViz", __VA_ARGS__)
static const float PI = 3.14159265358979f;
static inline float clampf(float v, float a, float b) { return v < a ? a : (v > b ? b : v); }
static inline float fract(float x) { return x - floorf(x); }

struct Col { float r, g, b; };
static Col unpackCol(float v) { int c = (int)v; return { ((c >> 16) & 255) / 255.f, ((c >> 8) & 255) / 255.f, (c & 255) / 255.f }; }
static Col mixc(Col a, Col b, float t) { return { a.r + (b.r - a.r) * t, a.g + (b.g - a.g) * t, a.b + (b.b - a.b) * t }; }
static Col hsv(float h, float s, float v) {
    h = fract(h);
    float r = clampf(fabsf(h * 6 - 3) - 1, 0, 1), g = clampf(2 - fabsf(h * 6 - 2), 0, 1), b = clampf(2 - fabsf(h * 6 - 4), 0, 1);
    return { v * ((1 - s) + s * r), v * ((1 - s) + s * g), v * ((1 - s) + s * b) };
}
static float hash1(uint32_t n) {
    n = (n << 13) ^ n; n = n * (n * n * 15731u + 789221u) + 1376312589u;
    return (float)(n & 0x7fffffffu) / 2147483648.0f;
}

// ---------------------------------------------------------------- FFT
struct FFT {
    int n = 0; std::vector<float> cs, sn; std::vector<int> rev;
    void init(int N) {
        n = N; cs.resize(N / 2); sn.resize(N / 2); rev.resize(N);
        for (int i = 0; i < N / 2; i++) { cs[i] = cosf(2 * PI * i / N); sn[i] = -sinf(2 * PI * i / N); }
        int bits = 0; while ((1 << bits) < N) bits++;
        for (int i = 0; i < N; i++) { int r = 0; for (int b = 0; b < bits; b++) if (i & (1 << b)) r |= 1 << (bits - 1 - b); rev[i] = r; }
    }
    void run(float* re, float* im) {
        for (int i = 0; i < n; i++) if (i < rev[i]) { std::swap(re[i], re[rev[i]]); std::swap(im[i], im[rev[i]]); }
        for (int len = 2; len <= n; len <<= 1) {
            int half = len / 2, step = n / len;
            for (int i = 0; i < n; i += len)
                for (int j = 0; j < half; j++) {
                    float wr = cs[j * step], wi = sn[j * step];
                    int a = i + j, b = a + half;
                    float tr = re[b] * wr - im[b] * wi, ti = re[b] * wi + im[b] * wr;
                    re[b] = re[a] - tr; im[b] = im[a] - ti; re[a] += tr; im[a] += ti;
                }
        }
    }
};

// ---------------------------------------------------------------- GL helpers
struct Vtx { float x, y, r, g, b, a, u, v, z; };
struct Fbo { GLuint fbo = 0, tex = 0; int w = 0, h = 0; };

static GLuint compileShader(GLenum type, const char* src) {
    GLuint s = glCreateShader(type); glShaderSource(s, 1, &src, nullptr); glCompileShader(s);
    GLint ok = 0; glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
    if (!ok) { char buf[1024]; glGetShaderInfoLog(s, 1024, nullptr, buf); LOGE("shader: %s", buf); }
    return s;
}
static GLuint makeProgram(const char* vs, const char* fs) {
    GLuint p = glCreateProgram();
    GLuint a = compileShader(GL_VERTEX_SHADER, vs), b = compileShader(GL_FRAGMENT_SHADER, fs);
    glAttachShader(p, a); glAttachShader(p, b); glLinkProgram(p);
    GLint ok = 0; glGetProgramiv(p, GL_LINK_STATUS, &ok);
    if (!ok) { char buf[1024]; glGetProgramInfoLog(p, 1024, nullptr, buf); LOGE("link: %s", buf); }
    glDeleteShader(a); glDeleteShader(b);
    return p;
}

static const char* GEO_VS = R"(#version 300 es
layout(location=0) in vec2 a_pos;
layout(location=1) in vec4 a_col;
layout(location=2) in vec3 a_uv;
uniform vec2 u_res;
out vec4 v_col; out vec3 v_uv;
void main(){
  gl_Position = vec4(a_pos.x/u_res.x*2.0-1.0, 1.0-a_pos.y/u_res.y*2.0, 0.0, 1.0);
  v_col = a_col; v_uv = a_uv;
})";
static const char* GEO_FS = R"(#version 300 es
precision highp float;
in vec4 v_col; in vec3 v_uv;
out vec4 o;
void main(){
  float a = 1.0;
  if (v_uv.z > 0.5) {
    float d = length(v_uv.xy);
    if (v_uv.z < 1.5) a = 1.0 - smoothstep(1.0 - 1.5*fwidth(d), 1.0, d);
    else a = pow(clamp(1.0 - d, 0.0, 1.0), 1.6);
  }
  o = v_col * a;
})";
static const char* QUAD_VS = R"(#version 300 es
uniform vec4 u_rect;
out vec2 v_uv;
void main(){
  vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
  v_uv = c;
  gl_Position = vec4(mix(u_rect.xy, u_rect.zw, c), 0.0, 1.0);
})";
static const char* QUAD_FS = R"(#version 300 es
precision highp float;
in vec2 v_uv;
uniform sampler2D u_tex;
uniform int u_mode;
uniform vec4 u_mult;
uniform vec2 u_dir;
uniform vec4 u_p;
uniform vec4 u_c;
out vec4 o;
void main(){
  vec2 uvb = vec2(v_uv.x, 1.0 - v_uv.y);
  if (u_mode == 0) {            // plain (premultiplied) with optional chroma split
    float r = texture(u_tex, v_uv + u_dir).r;
    float g = texture(u_tex, v_uv).g;
    float b = texture(u_tex, v_uv - u_dir).b;
    float a = texture(u_tex, v_uv).a;
    o = vec4(r, g, b, a) * u_mult;
  } else if (u_mode == 1) {     // 9 tap gaussian
    float w[5] = float[5](0.227027, 0.1945946, 0.1216216, 0.054054, 0.016216);
    vec4 c = texture(u_tex, v_uv) * w[0];
    for (int i = 1; i < 5; i++) {
      c += texture(u_tex, v_uv + u_dir * float(i)) * w[i];
      c += texture(u_tex, v_uv - u_dir * float(i)) * w[i];
    }
    o = c;
  } else if (u_mode == 2) {     // logo / text
    vec2 q = v_uv * 2.0 - 1.0; float dd = length(q);
    vec2 uv = 0.5 + (uvb - 0.5) * u_dir;
    vec4 t = texture(u_tex, uv);
    vec3 col = t.a > 0.001 ? t.rgb / t.a : vec3(0.0);
    float a = t.a;
    if (u_p.w > 0.5) col = u_c.rgb;
    float inside = 1.0;
    if (u_p.y > 0.5) {
      float e = fwidth(dd) * 1.5;
      inside = 1.0 - smoothstep(1.0 - e, 1.0, dd);
      if (u_p.x > 0.0) {
        float m = smoothstep(1.0 - u_p.x - e, 1.0 - u_p.x, dd);
        col = mix(col, u_c.rgb, m); a = mix(a, 1.0, m);
      }
    }
    a *= inside * u_p.z;
    o = vec4(col * a, a);
  } else if (u_mode == 3) {     // background image
    vec2 uv = 0.5 + (uvb - 0.5) * u_dir / u_p.x + u_c.xy;
    vec3 c = textureLod(u_tex, uv, u_p.y).rgb * (1.0 - u_p.z);
    o = vec4(c, 1.0);
  } else if (u_mode == 4) {     // gradient background
    o = vec4(mix(u_c.rgb, u_mult.rgb, v_uv.y) * (1.0 - u_p.z * 0.5), 1.0);
  } else if (u_mode == 5) {     // vignette
    float d = length((v_uv - 0.5) * vec2(u_dir.x, 1.0));
    float a = smoothstep(0.30, 0.85, d) * u_p.x;
    o = vec4(0.0, 0.0, 0.0, a);
  } else {                      // flash (additive)
    o = vec4(vec3(u_p.x), 0.0);
  }
})";

// ---------------------------------------------------------------- Engine
struct Engine {
    static constexpr int N = 4096;
    float P[P_COUNT];
    const int16_t* pcm = nullptr; int64_t frames = 0; int ch = 2, sr = 44100;
    // GL
    GLuint progGeo = 0, progQuad = 0, vbo = 0, vaoGeo = 0, vaoNone = 0;
    GLint uRes = 0, uRect = 0, uTex = 0, uMode = 0, uMult = 0, uDir = 0, uP = 0, uC = 0;
    Fbo fa, l1a, l1b, l2a, l2b;
    int W = 0, H = 0;
    GLuint tex[3] = { 0, 0, 0 }; int texW[3] = { 1, 1, 1 }, texH[3] = { 1, 1, 1 };
    // audio analysis
    FFT fft; float win[N]; float re[N], im[N], mag[N / 2];
    std::vector<float> band, raw, tmp;
    float bass = 0, bassAvg = 0, beat = 0;
    double lastT = -1; float etime = 0, spinAcc = 0;
    std::vector<Vtx> verts;

    Engine() {
        memset(P, 0, sizeof(P));
        fft.init(N);
        for (int i = 0; i < N; i++) win[i] = 0.5f - 0.5f * cosf(2 * PI * i / (N - 1));
    }

    // ------------------------------------------------------------ GL init
    void initGL() {
        progGeo = makeProgram(GEO_VS, GEO_FS);
        progQuad = makeProgram(QUAD_VS, QUAD_FS);
        uRes = glGetUniformLocation(progGeo, "u_res");
        uRect = glGetUniformLocation(progQuad, "u_rect"); uTex = glGetUniformLocation(progQuad, "u_tex");
        uMode = glGetUniformLocation(progQuad, "u_mode"); uMult = glGetUniformLocation(progQuad, "u_mult");
        uDir = glGetUniformLocation(progQuad, "u_dir"); uP = glGetUniformLocation(progQuad, "u_p"); uC = glGetUniformLocation(progQuad, "u_c");
        glGenBuffers(1, &vbo);
        glGenVertexArrays(1, &vaoGeo); glGenVertexArrays(1, &vaoNone);
        glBindVertexArray(vaoGeo); glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glEnableVertexAttribArray(0); glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, sizeof(Vtx), (void*)0);
        glEnableVertexAttribArray(1); glVertexAttribPointer(1, 4, GL_FLOAT, GL_FALSE, sizeof(Vtx), (void*)8);
        glEnableVertexAttribArray(2); glVertexAttribPointer(2, 3, GL_FLOAT, GL_FALSE, sizeof(Vtx), (void*)24);
        glBindVertexArray(0);
        fa = Fbo(); l1a = Fbo(); l1b = Fbo(); l2a = Fbo(); l2b = Fbo(); W = H = 0;
        for (int i = 0; i < 3; i++) tex[i] = 0;
    }
    void makeFbo(Fbo& f, int w, int h) {
        w = std::max(w, 2); h = std::max(h, 2);
        if (f.tex) glDeleteTextures(1, &f.tex);
        if (f.fbo) glDeleteFramebuffers(1, &f.fbo);
        f.w = w; f.h = h;
        glGenTextures(1, &f.tex); glBindTexture(GL_TEXTURE_2D, f.tex);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glGenFramebuffers(1, &f.fbo); glBindFramebuffer(GL_FRAMEBUFFER, f.fbo);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, f.tex, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
    }
    void resize(int w, int h) {
        W = w; H = h;
        makeFbo(fa, w, h);
        makeFbo(l1a, w / 4, h / 4); makeFbo(l1b, w / 4, h / 4);
        makeFbo(l2a, w / 8, h / 8); makeFbo(l2b, w / 8, h / 8);
    }

    // ------------------------------------------------------------ audio
    float spec(float p, bool wrap) const {
        int nb = (int)band.size(); if (nb < 2) return 0;
        int i1 = (int)floorf(p); float t = p - i1;
        auto at = [&](int i) -> float {
            if (wrap) { i %= nb; if (i < 0) i += nb; } else i = std::max(0, std::min(nb - 1, i));
            return band[i];
        };
        float a = at(i1 - 1), b = at(i1), c = at(i1 + 1), d = at(i1 + 2);
        float v = 0.5f * ((2 * b) + (-a + c) * t + (2 * a - 5 * b + 4 * c - d) * t * t + (-a + 3 * b - 3 * c + d) * t * t * t);
        return clampf(v, 0.f, 1.f);
    }
    void updateAudio(double t, float dt, bool reset) {
        int nb = std::max(16, std::min(256, (int)P[P_BARS]));
        if ((int)band.size() != nb) { band.assign(nb, 0); raw.assign(nb, 0); tmp.assign(nb, 0); reset = true; }
        int64_t start = (int64_t)(t * sr) - N / 2;
        for (int i = 0; i < N; i++) {
            int64_t idx = start + i; float s = 0;
            if (pcm && idx >= 0 && idx < frames) { const int16_t* p = pcm + idx * ch; float a = 0; for (int c = 0; c < ch; c++) a += p[c]; s = a / ch / 32768.f; }
            re[i] = s * win[i]; im[i] = 0;
        }
        fft.run(re, im);
        for (int k = 0; k < N / 2; k++) mag[k] = 4.f * sqrtf(re[k] * re[k] + im[k] * im[k]) / N;
        float binHz = (float)sr / N;
        float fmin = P[P_FMIN], fmax = std::min(P[P_FMAX], sr * 0.49f);
        if (fmax < fmin * 1.5f) fmax = fmin * 1.5f;
        float floorDb = P[P_FLOOR], range = std::max(10.f, -10.f - floorDb);
        float ratio = fmax / fmin;
        for (int i = 0; i < nb; i++) {
            float f0 = fmin * powf(ratio, (float)i / nb), f1 = fmin * powf(ratio, (float)(i + 1) / nb);
            float b0 = f0 / binHz, b1 = f1 / binHz, m = 0;
            if (b1 - b0 < 1.f) {
                float c = (b0 + b1) * 0.5f; int k = (int)c; float fr = c - k;
                k = std::max(1, std::min(N / 2 - 2, k)); m = mag[k] * (1 - fr) + mag[k + 1] * fr;
            } else {
                int k0 = std::max(1, (int)ceilf(b0)), k1 = std::min(N / 2 - 1, (int)floorf(b1));
                for (int k = k0; k <= k1; k++) m = std::max(m, mag[k]);
            }
            float db = 20.f * log10f(m + 1e-7f) + P[P_TILT] * log2f(sqrtf(f0 * f1) / 100.f);
            float v = clampf((db - floorDb) / range, 0.f, 1.f);
            raw[i] = clampf(powf(v, P[P_CURVE]) * P[P_SENS], 0.f, 1.f);
        }
        float sp = P[P_SPATIAL];
        tmp = raw;
        for (int i = 0; i < nb; i++) {
            float l = tmp[std::max(i - 1, 0)], r = tmp[std::min(i + 1, nb - 1)];
            raw[i] = tmp[i] * (1 - sp) + (l + r) * 0.5f * sp;
        }
        float sm = P[P_SMOOTH];
        float ka = powf(sm * 0.3f, dt * 60.f), kr = powf(sm, dt * 60.f);
        for (int i = 0; i < nb; i++) {
            if (reset) band[i] = raw[i];
            else { float pv = band[i], r = raw[i]; float k = r > pv ? ka : kr; band[i] = r + (pv - r) * k; }
        }
        // bass / beat
        int k0 = std::max(1, (int)(30.f / binHz)), k1 = std::max(k0 + 1, (int)(160.f / binHz)); float bm = 0;
        for (int k = k0; k <= k1; k++) bm = std::max(bm, mag[k]);
        float bdb = 20.f * log10f(bm + 1e-7f);
        float bRaw = clampf(powf(clampf((bdb - floorDb) / range, 0, 1), P[P_CURVE]) * P[P_SENS], 0, 1);
        if (reset) { bass = bRaw; bassAvg = bRaw; beat = 0; }
        else {
            float ba = powf(0.1f, dt * 60.f), br = powf(0.85f, dt * 60.f);
            bass = bRaw + (bass - bRaw) * (bRaw > bass ? ba : br);
            bassAvg = bRaw + (bassAvg - bRaw) * powf(0.97f, dt * 60.f);
            float trig = clampf((bRaw - bassAvg) * 5.f, 0.f, 1.f);
            beat = std::max(trig, beat * powf(0.86f, dt * 60.f));
        }
    }

    // ------------------------------------------------------------ geometry
    struct VC { float x, y; Col c; float a; };
    void pv(float x, float y, Col c, float a, float u, float v, float z) { verts.push_back({ x, y, c.r * a, c.g * a, c.b * a, a, u, v, z }); }
    void addQuad(const VC& a, const VC& b, const VC& c, const VC& d) {
        pv(a.x, a.y, a.c, a.a, 0, 0, 0); pv(b.x, b.y, b.c, b.a, 0, 0, 0); pv(c.x, c.y, c.c, c.a, 0, 0, 0);
        pv(a.x, a.y, a.c, a.a, 0, 0, 0); pv(c.x, c.y, c.c, c.a, 0, 0, 0); pv(d.x, d.y, d.c, d.a, 0, 0, 0);
    }
    void addCircle(float x, float y, float r, Col c, float a, float z) {
        float u[4][2] = { { -1, -1 }, { 1, -1 }, { 1, 1 }, { -1, 1 } };
        int idx[6] = { 0, 1, 2, 0, 2, 3 };
        for (int i = 0; i < 6; i++) { int k = idx[i]; pv(x + u[k][0] * r, y + u[k][1] * r, c, a, u[k][0], u[k][1], z); }
    }
    Col gradCol(float cf, float v, float t) {
        int gm = (int)P[P_GRAD]; Col c1 = unpackCol(P[P_C1]), c2 = unpackCol(P[P_C2]), c3 = unpackCol(P[P_C3]);
        float off = t * P[P_GSPEED];
        switch (gm) {
        case 1: { float s = fract(cf + off); s = s < 0.5f ? s * 2 : 2 - 2 * s; return mixc(c1, c2, s); }
        case 2: { float s = fract(cf + off) * 3.f; int i = (int)s; float fr = s - i; fr = fr * fr * (3 - 2 * fr);
                  Col cs[3] = { c1, c2, c3 }; return mixc(cs[i % 3], cs[(i + 1) % 3], fr); }
        case 3: return mixc(c1, c2, v);
        case 4: return hsv(cf + off, 0.85f, 1.f);
        default: return c1;
        }
    }
    float mapG(float f) const {
        int m = (int)P[P_MIRROR]; if (m == 0) return f;
        if (m == 2) f += 0.25f;
        f -= floorf(f); return f < 0.5f ? f * 2 : 2 - 2 * f;
    }
    float specAtFrac(float f, float& cf) const {
        int m = (int)P[P_MIRROR]; int nb = (int)band.size();
        if (m == 0) { cf = f; return spec(f * nb, true); }
        float g = mapG(f); cf = g; return spec(g * (nb - 1), false);
    }
    void ribbonRing(float cx, float cy, float rad, float th, float alpha, float t, float rot) {
        const int M = 180;
        for (int i = 0; i < M; i++) {
            float f0 = (float)i / M, f1 = (float)(i + 1) / M; float a0 = rot + 2 * PI * f0, a1 = rot + 2 * PI * f1;
            float cf0, cf1; specAtFrac(f0, cf0); specAtFrac(f1, cf1);
            Col c0 = gradCol(cf0, bass, t), c1 = gradCol(cf1, bass, t);
            float ri = rad - th * 0.5f, ro = rad + th * 0.5f;
            VC A = { cx + cosf(a0) * ri, cy + sinf(a0) * ri, c0, alpha }, B = { cx + cosf(a0) * ro, cy + sinf(a0) * ro, c0, alpha };
            VC C = { cx + cosf(a1) * ro, cy + sinf(a1) * ro, c1, alpha }, D = { cx + cosf(a1) * ri, cy + sinf(a1) * ri, c1, alpha };
            addQuad(A, B, C, D);
        }
    }
    void buildScene(float t, float cx, float cy, float minDim, float sc) {
        verts.clear();
        int mode = (int)P[P_MODE], dir = (int)P[P_DIRECTION], nb = (int)band.size();
        float op = P[P_OPACITY];
        float px = minDim / 1080.f;
        float R = P[P_RADIUS] * minDim * sc * (1.f + P[P_BASS_PULSE] * bass * bass * 1.5f);
        float A = P[P_AMP] * minDim * sc;
        float thick = std::max(1.f, P[P_THICK] * px * sc);
        float rot = P[P_ANGLE] * PI / 180.f + spinAcc * PI / 180.f + PI / 2;
        auto dispSigned = [&](float v) -> float { return dir == 0 ? v : (dir == 1 ? -v : (2 * v - 1) * 0.8f); };

        if (mode <= 3) {
            if (P[P_RING2] > 0.5f) ribbonRing(cx, cy, R * (1.f + P[P_RING2_GAP]), std::max(1.f, P[P_RING2_TH] * px * sc), P[P_RING2_ALPHA] * op, t, rot);
        }
        if (mode == 0 || mode == 2) {
            const int M = 480;
            std::vector<float> rr(M + 1), cfs(M + 1), vv(M + 1);
            for (int i = 0; i <= M; i++) {
                float f = (float)i / M, cf; float fm = (i == M) ? 0.f : f;
                float v = specAtFrac(fm, cf); if (i == M) { float c2; v = specAtFrac(0.f, c2); cf = (int)P[P_MIRROR] == 0 ? 1.f : cf; }
                rr[i] = R + dispSigned(v) * A; cfs[i] = cf; vv[i] = v;
            }
            for (int i = 0; i < M; i++) {
                float a0 = rot + 2 * PI * i / M, a1 = rot + 2 * PI * (i + 1) / M;
                Col c0 = gradCol(cfs[i], vv[i], t), c1 = gradCol(cfs[i + 1], vv[i + 1], t);
                float in0, out0, in1, out1;
                if (mode == 0) { in0 = rr[i] - thick * 0.5f; out0 = rr[i] + thick * 0.5f; in1 = rr[i + 1] - thick * 0.5f; out1 = rr[i + 1] + thick * 0.5f; }
                else { in0 = R; out0 = rr[i]; in1 = R; out1 = rr[i + 1]; }
                float al0 = op, al1 = op;
                VC a = { cx + cosf(a0) * in0, cy + sinf(a0) * in0, c0, al0 }, b = { cx + cosf(a0) * out0, cy + sinf(a0) * out0, c0, al0 };
                VC c = { cx + cosf(a1) * out1, cy + sinf(a1) * out1, c1, al1 }, d = { cx + cosf(a1) * in1, cy + sinf(a1) * in1, c1, al1 };
                addQuad(a, b, c, d);
            }
        } else if (mode == 1) {
            float width = std::max(1.f, 2 * PI * R / nb * P[P_BAR_W]);
            bool rounded = P[P_ROUNDED] > 0.5f;
            for (int k = 0; k < nb; k++) {
                float f = (k + 0.5f) / nb, cf; float v = specAtFrac(f, cf);
                float ang = rot + 2 * PI * f; float len = 2.f * px + v * A;
                float r0 = R, r1 = R + len;
                if (dir == 1) { r0 = R - len; r1 = R; } else if (dir == 2) { r0 = R - len; r1 = R + len; }
                float dx = cosf(ang), dy = sinf(ang), nx = -dy, ny = dx, hw = width * 0.5f;
                Col c = gradCol(cf, v, t);
                if (rounded) { r0 += hw; r1 -= hw; if (r1 < r0) { float m = (r0 + r1) * 0.5f; r0 = r1 = m; } }
                VC a = { cx + dx * r0 - nx * hw, cy + dy * r0 - ny * hw, c, op }, b = { cx + dx * r0 + nx * hw, cy + dy * r0 + ny * hw, c, op };
                VC cc = { cx + dx * r1 + nx * hw, cy + dy * r1 + ny * hw, c, op }, d = { cx + dx * r1 - nx * hw, cy + dy * r1 - ny * hw, c, op };
                addQuad(a, b, cc, d);
                if (rounded) { addCircle(cx + dx * r0, cy + dy * r0, hw, c, op, 1); addCircle(cx + dx * r1, cy + dy * r1, hw, c, op, 1); }
            }
        } else if (mode == 3) {
            for (int k = 0; k < nb; k++) {
                float f = (k + 0.5f) / nb, cf; float v = specAtFrac(f, cf);
                float ang = rot + 2 * PI * f; float r = R + dispSigned(v) * A;
                Col c = gradCol(cf, v, t);
                addCircle(cx + cosf(ang) * r, cy + sinf(ang) * r, std::max(1.5f, thick * 0.5f * (0.6f + 0.8f * v)), c, op, 1);
            }
        } else {
            float span = W * 0.8f * sc, x0 = cx - span * 0.5f, AL = A * 1.5f;
            bool mir = (int)P[P_MIRROR] != 0;
            auto lineSpec = [&](float f, float& cf) -> float {
                if (!mir) { cf = f; return spec(f * (nb - 1), false); }
                float g = fabsf(2 * f - 1); cf = g; return spec(g * (nb - 1), false);
            };
            if (mode == 4) {
                float slot = span / nb, width = std::max(1.f, slot * P[P_BAR_W]); bool rounded = P[P_ROUNDED] > 0.5f; float hw = width * 0.5f;
                for (int k = 0; k < nb; k++) {
                    float f = (k + 0.5f) / nb, cf; float v = lineSpec(f, cf); float x = x0 + slot * (k + 0.5f);
                    float len = 2.f * px + v * AL; float y0 = cy, y1 = cy - len;
                    if (dir == 1) { y0 = cy + len; y1 = cy; } else if (dir == 2) { y0 = cy + len; y1 = cy - len; }
                    Col c = gradCol(cf, v, t);
                    float ya = y0, yb = y1;  // ya bottom (larger y), yb top
                    if (rounded) { ya -= hw; yb += hw; if (yb > ya) { float m = (ya + yb) * 0.5f; ya = yb = m; } }
                    addQuad({ x - hw, ya, c, op }, { x + hw, ya, c, op }, { x + hw, yb, c, op }, { x - hw, yb, c, op });
                    if (rounded) { addCircle(x, ya, hw, c, op, 1); addCircle(x, yb, hw, c, op, 1); }
                }
            } else {
                const int M = 400;
                std::vector<float> ys(M + 1), cfs(M + 1), vs(M + 1);
                for (int i = 0; i <= M; i++) { float f = (float)i / M, cf; float v = lineSpec(f, cf); vs[i] = v; cfs[i] = cf; ys[i] = cy - dispSigned(v) * AL; }
                for (int i = 0; i < M; i++) {
                    float xa = x0 + span * i / M, xb = x0 + span * (i + 1) / M; float h = thick * 0.5f;
                    Col c0 = gradCol(cfs[i], vs[i], t), c1 = gradCol(cfs[i + 1], vs[i + 1], t);
                    addQuad({ xa, ys[i] - h, c0, op }, { xa, ys[i] + h, c0, op }, { xb, ys[i + 1] + h, c1, op }, { xb, ys[i + 1] - h, c1, op });
                }
            }
        }
    }

    void buildParticles(float cx, float cy, float minDim, float sc) {
        if (P[P_P_ON] < 0.5f) return;
        int n = (int)P[P_P_COUNT]; Col col = unpackCol(P[P_P_COLOR]); float al = P[P_P_ALPHA];
        float px = minDim / 1080.f; float z = P[P_P_SOFT] > 0.5f ? 2.f : 1.f;
        float R = P[P_RADIUS] * minDim * sc; bool up = (int)P[P_P_MODE] == 1;
        for (int i = 0; i < n; i++) {
            float h1 = hash1(i * 3 + 1), h2 = hash1(i * 7 + 5), h3 = hash1(i * 13 + 11);
            float ph = fract(h1 + etime * (0.06f + 0.25f * P[P_P_SPEED]) * (0.5f + h2));
            float env = sinf(ph * PI);
            float size = P[P_P_SIZE] * px * (0.4f + h2) * (z > 1.5f ? 2.f : 1.f);
            float x, y;
            if (!up) {
                float dist = R * 0.9f + ph * minDim * 0.5f; float ang = h3 * 2 * PI + sinf(etime * 0.2f + h2 * 6.f) * 0.15f;
                x = cx + cosf(ang) * dist; y = cy + sinf(ang) * dist;
            } else {
                x = (h3 + 0.05f * sinf(etime * 0.7f + h1 * 10.f)) * W; y = H * (1.f - ph);
            }
            addCircle(x, y, std::max(1.f, size), col, al * env, z);
        }
    }

    // ------------------------------------------------------------ drawing
    void setQuadU(int mode, float m0, float m1, float m2, float m3, float d0, float d1, float p0, float p1, float p2, float p3, float c0, float c1, float c2, float c3) {
        glUniform1i(uMode, mode); glUniform4f(uMult, m0, m1, m2, m3); glUniform2f(uDir, d0, d1);
        glUniform4f(uP, p0, p1, p2, p3); glUniform4f(uC, c0, c1, c2, c3);
    }
    void drawQuad(float x0, float y0, float x1, float y1) { glUniform4f(uRect, x0, y0, x1, y1); glDrawArrays(GL_TRIANGLE_STRIP, 0, 4); }
    void bindTarget(const Fbo& f) { glBindFramebuffer(GL_FRAMEBUFFER, f.fbo); glViewport(0, 0, f.w, f.h); }
    void blurPass(const Fbo& src, const Fbo& dst, float dx, float dy) {
        bindTarget(dst); glBindTexture(GL_TEXTURE_2D, src.tex);
        setQuadU(1, 1, 1, 1, 1, dx, dy, 0, 0, 0, 0, 0, 0, 0, 0); drawQuad(-1, -1, 1, 1);
    }
    void copyPass(const Fbo& src, const Fbo& dst) {
        bindTarget(dst); glBindTexture(GL_TEXTURE_2D, src.tex);
        setQuadU(0, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0); drawQuad(-1, -1, 1, 1);
    }
    static float toNdcX(float px, float w) { return px / w * 2.f - 1.f; }
    static float toNdcY(float py, float h) { return 1.f - py / h * 2.f; }

    void drawImageQuad(int slot, float cxp, float cyp, float wpx, float hpx, float alpha, bool circle, float border, bool tint, Col tc, float uvx, float uvy) {
        glBindTexture(GL_TEXTURE_2D, tex[slot]);
        setQuadU(2, 1, 1, 1, 1, uvx, uvy, border, circle ? 1.f : 0.f, alpha, tint ? 1.f : 0.f, tc.r, tc.g, tc.b, 1);
        drawQuad(toNdcX(cxp - wpx / 2, (float)W), toNdcY(cyp + hpx / 2, (float)H), toNdcX(cxp + wpx / 2, (float)W), toNdcY(cyp - hpx / 2, (float)H));
    }

    void render(double t, bool reset) {
        if (W < 2 || H < 2) return;
        t += P[P_DELAY] / 1000.0;
        float dt = 0;
        if (reset || lastT < 0) reset = true;
        else { dt = (float)(t - lastT); if (dt < 0 || dt > 0.25f) { reset = true; dt = 0; } }
        lastT = t;
        updateAudio(t, dt, reset);
        spinAcc += P[P_SPIN] * dt;
        etime += dt * (1.f + bass * P[P_P_BASS] * 3.f);
        float tf = (float)t;
        float minDim = (float)std::min(W, H), sc = P[P_SCALE];
        float cx0 = W * 0.5f + P[P_POS_X] * W * 0.5f, cy0 = H * 0.5f - P[P_POS_Y] * H * 0.5f;
        float sh = P[P_SHAKE] * minDim * beat;
        float cx = cx0 + sinf(tf * 53.f) * sh, cy = cy0 + sinf(tf * 37.f + 1.f) * sh;

        buildScene(tf, cx, cy, minDim, sc);
        buildParticles(cx0, cy0, minDim, sc);

        glDisable(GL_DEPTH_TEST); glDisable(GL_CULL_FACE); glDisable(GL_SCISSOR_TEST);
        // pass A: visualizer into FBO
        bindTarget(fa); glClearColor(0, 0, 0, 0); glClear(GL_COLOR_BUFFER_BIT);
        if (!verts.empty()) {
            glEnable(GL_BLEND); glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
            glUseProgram(progGeo); glUniform2f(uRes, (float)W, (float)H);
            glBindVertexArray(vaoGeo); glBindBuffer(GL_ARRAY_BUFFER, vbo);
            glBufferData(GL_ARRAY_BUFFER, verts.size() * sizeof(Vtx), verts.data(), GL_STREAM_DRAW);
            glDrawArrays(GL_TRIANGLES, 0, (GLsizei)verts.size());
            glBindVertexArray(0);
        }
        // glow chain
        glDisable(GL_BLEND);
        glUseProgram(progQuad); glBindVertexArray(vaoNone); glActiveTexture(GL_TEXTURE0); glUniform1i(uTex, 0);
        float glow = P[P_GLOW];
        if (glow > 0.001f) {
            float rad = P[P_GLOW_R];
            copyPass(fa, l1a);
            for (int i = 0; i < 2; i++) { blurPass(l1a, l1b, rad / l1a.w, 0); blurPass(l1b, l1a, 0, rad / l1a.h); }
            copyPass(l1a, l2a);
            for (int i = 0; i < 2; i++) { blurPass(l2a, l2b, rad / l2a.w, 0); blurPass(l2b, l2a, 0, rad / l2a.h); }
        }
        // final composite
        glBindFramebuffer(GL_FRAMEBUFFER, 0); glViewport(0, 0, W, H);
        glClearColor(0, 0, 0, 1); glClear(GL_COLOR_BUFFER_BIT);
        float aspect = (float)W / H;
        if ((int)P[P_BG_MODE] == 1 && tex[0]) {
            float ia = (float)texW[0] / texH[0]; float sx = 1, sy = 1;
            if (aspect > ia) sy = ia / aspect; else sx = aspect / ia;
            float zoom = P[P_BG_SCALE] * (1.f + P[P_BG_ZOOM] * bass);
            float shk = P[P_BG_SHAKE] * beat;
            glBindTexture(GL_TEXTURE_2D, tex[0]);
            setQuadU(3, 1, 1, 1, 1, sx, sy, zoom, P[P_BG_BLUR], P[P_BG_DIM], 0, sinf(tf * 61.f) * shk, sinf(tf * 43.f + 2.f) * shk, 0, 0);
            drawQuad(-1, -1, 1, 1);
        } else {
            Col top = unpackCol(P[P_BG1]), bot = unpackCol(P[P_BG2]);
            setQuadU(4, top.r, top.g, top.b, 1, 0, 0, P[P_BG_DIM] * 0.0f, 0, 0, 0, bot.r, bot.g, bot.b, 1);
            drawQuad(-1, -1, 1, 1);
        }
        glEnable(GL_BLEND); glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
        glBindTexture(GL_TEXTURE_2D, fa.tex);
        float ch = P[P_CHROMA] * (0.3f + bass);
        setQuadU(0, 1, 1, 1, 1, ch, 0, 0, 0, 0, 0, 0, 0, 0, 0); drawQuad(-1, -1, 1, 1);
        if (glow > 0.001f) {
            glBlendFunc(GL_ONE, GL_ONE);
            glBindTexture(GL_TEXTURE_2D, l1a.tex);
            setQuadU(0, glow * 0.9f, glow * 0.9f, glow * 0.9f, glow * 0.9f, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0); drawQuad(-1, -1, 1, 1);
            glBindTexture(GL_TEXTURE_2D, l2a.tex);
            setQuadU(0, glow, glow, glow, glow, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0); drawQuad(-1, -1, 1, 1);
        }
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
        // logo
        if (P[P_LOGO_ON] > 0.5f && tex[1]) {
            float size = P[P_LOGO_SIZE] * minDim * sc * (1.f + P[P_LOGO_BASS] * bass);
            float lx = cx + P[P_LOGO_X] * minDim * sc, ly = cy - P[P_LOGO_Y] * minDim * sc;
            float ia = (float)texW[1] / texH[1]; bool circ = P[P_LOGO_CIRCLE] > 0.5f;
            Col bc = unpackCol(P[P_C1]);
            if (circ) { float ux = ia > 1 ? 1.f / ia : 1.f, uy = ia > 1 ? 1.f : ia; drawImageQuad(1, lx, ly, size, size, P[P_LOGO_ALPHA], true, P[P_LOGO_BORDER], false, bc, ux, uy); }
            else drawImageQuad(1, lx, ly, size * (ia > 1 ? 1.f : ia), size / (ia > 1 ? ia : 1.f), P[P_LOGO_ALPHA], false, 0, false, bc, 1, 1);
        }
        // text
        if (P[P_TEXT_ON] > 0.5f && tex[2]) {
            float s = H / 1080.f * P[P_TEXT_SIZE] * (1.f + P[P_TEXT_BASS] * bass);
            float tx = W * 0.5f + P[P_TEXT_X] * W * 0.5f, ty = H * 0.5f - P[P_TEXT_Y] * H * 0.5f;
            drawImageQuad(2, tx, ty, texW[2] * s, texH[2] * s, P[P_TEXT_ALPHA], false, 0, true, unpackCol(P[P_TEXT_COLOR]), 1, 1);
        }
        // vignette + flash
        if (P[P_VIGNETTE] > 0.001f) {
            setQuadU(5, 1, 1, 1, 1, aspect, 0, P[P_VIGNETTE], 0, 0, 0, 0, 0, 0, 0); drawQuad(-1, -1, 1, 1);
        }
        if (P[P_FLASH] > 0.001f && beat > 0.01f) {
            glBlendFunc(GL_ONE, GL_ONE);
            setQuadU(6, 1, 1, 1, 1, 0, 0, P[P_FLASH] * beat * 0.5f, 0, 0, 0, 0, 0, 0, 0); drawQuad(-1, -1, 1, 1);
        }
        glDisable(GL_BLEND);
        glUseProgram(0);
    }
};

// ---------------------------------------------------------------- JNI
extern "C" {
JNIEXPORT jlong JNICALL Java_com_xviz_app_Native_create(JNIEnv*, jobject) { return (jlong)new Engine(); }
JNIEXPORT void JNICALL Java_com_xviz_app_Native_destroy(JNIEnv*, jobject, jlong h) { delete (Engine*)h; }
JNIEXPORT void JNICALL Java_com_xviz_app_Native_initGL(JNIEnv*, jobject, jlong h) { ((Engine*)h)->initGL(); }
JNIEXPORT void JNICALL Java_com_xviz_app_Native_resize(JNIEnv*, jobject, jlong h, jint w, jint hh) { ((Engine*)h)->resize(w, hh); }
JNIEXPORT void JNICALL Java_com_xviz_app_Native_setPcm(JNIEnv* env, jobject, jlong h, jobject buf, jlong frames, jint ch, jint sr) {
    Engine* e = (Engine*)h;
    if (!buf || frames <= 0) { e->pcm = nullptr; e->frames = 0; return; }
    e->pcm = (const int16_t*)env->GetDirectBufferAddress(buf); e->frames = frames; e->ch = ch < 1 ? 1 : ch; e->sr = sr;
    e->lastT = -1;
}
JNIEXPORT void JNICALL Java_com_xviz_app_Native_setParams(JNIEnv* env, jobject, jlong h, jfloatArray arr) {
    Engine* e = (Engine*)h; jsize n = env->GetArrayLength(arr); if (n > P_COUNT) n = P_COUNT;
    env->GetFloatArrayRegion(arr, 0, n, e->P);
}
JNIEXPORT void JNICALL Java_com_xviz_app_Native_setTexture(JNIEnv*, jobject, jlong h, jint slot, jint id, jint w, jint hh) {
    Engine* e = (Engine*)h; if (slot < 0 || slot > 2) return;
    e->tex[slot] = (GLuint)id; e->texW[slot] = w > 0 ? w : 1; e->texH[slot] = hh > 0 ? hh : 1;
}
JNIEXPORT void JNICALL Java_com_xviz_app_Native_render(JNIEnv*, jobject, jlong h, jdouble t, jboolean reset) { ((Engine*)h)->render(t, reset == JNI_TRUE); }
}
