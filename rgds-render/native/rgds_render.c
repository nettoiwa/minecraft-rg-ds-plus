/* SPDX-License-Identifier: MIT */
/*
 * Specialized native chunk renderer for Anbernic RG DS Plus (RK3568):
 * - CPU: 4x ARM Cortex-A55 (aarch64, NEON SIMD vertex packing)
 * - GPU: ARM Mali-G52 Bifrost (16B packed vertices, Early-Z opaque/cutout split,
 *        shared static uint16 EBO, region-slotted static VBO arenas, vertex-stage fog,
 *        tile depth/stencil invalidation)
 * - Stack: GL4ES v1.1.7 over Mesa Panfrost GLES 3.1
 */
#define _GNU_SOURCE
#include <arm_neon.h>
#include <dlfcn.h>
#include <jni.h>
#include <math.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

typedef unsigned int GLenum;
typedef unsigned char GLboolean;
typedef unsigned int GLbitfield;
typedef int GLint;
typedef int GLsizei;
typedef unsigned int GLuint;
typedef float GLfloat;
typedef char GLchar;
typedef intptr_t GLintptr;
typedef intptr_t GLsizeiptr;

#define GL_FALSE 0
#define GL_TRUE 1
#define GL_TRIANGLES 0x0004
#define GL_BYTE 0x1400
#define GL_UNSIGNED_BYTE 0x1401
#define GL_SHORT 0x1402
#define GL_UNSIGNED_SHORT 0x1403
#define GL_FLOAT 0x1406
#define GL_ARRAY_BUFFER 0x8892
#define GL_ELEMENT_ARRAY_BUFFER 0x8893
#define GL_STATIC_DRAW 0x88E4
#define GL_FRAGMENT_SHADER 0x8B30
#define GL_VERTEX_SHADER 0x8B31
#define GL_COMPILE_STATUS 0x8B81
#define GL_LINK_STATUS 0x8B82
#define GL_FRAMEBUFFER 0x8D40
#define GL_DEPTH 0x1801
#define GL_STENCIL 0x1802
#define GL_DEPTH_ATTACHMENT 0x8D00
#define GL_STENCIL_ATTACHMENT 0x8D20

#define MAX_QUADS_PER_DRAW 16384u
#define OPAQUE_SLAB_QUADS  4096u
#define SMALL_SLAB_QUADS   1024u
#define MAX_SLABS          2048
#define MAX_FREE_RANGES    256
#define BUCKETS            3

typedef struct __attribute__((aligned(16))) {
    int16_t x, y, z;
    uint8_t lx, ly;
    uint16_t u, v;
    uint8_t r, g, b, a;
} RgdsVert16;

_Static_assert(sizeof(RgdsVert16) == 16, "RgdsVert16 must be 16 bytes");

typedef struct {
    uint32_t base;
    uint32_t len;
} FreeRange;

typedef struct {
    uint8_t active;
    uint8_t bucket;
    int32_t rx, ry, rz;
    int32_t centerX, centerY, centerZ;
    GLuint vbo;
    uint32_t capQuads;
    int32_t liveChunks;
    int32_t freeCount;
    FreeRange freeList[MAX_FREE_RANGES];
} Slab;

typedef struct {
    int32_t slabId; /* -1 if none */
    uint32_t baseQuad;
    uint32_t quadCount;
} ChunkAlloc;

typedef struct {
    ChunkAlloc b[BUCKETS];
    int32_t chunkX, chunkY, chunkZ;
} ChunkEntry;

typedef struct {
    GLuint prog;
    GLint u_mv;
    GLint u_proj;
    GLint u_regionOffset;
    GLint u_fogParams;
    GLint u_fogColor;
    GLint u_tex;
    GLint u_light;
} ShaderProg;

/* GL function pointers resolved from libGL.so.1 (GL4ES) and libGLESv2.so.2 (Panfrost) */
static struct {
    void (*glGenBuffers)(GLsizei, GLuint *);
    void (*glDeleteBuffers)(GLsizei, const GLuint *);
    void (*glBindBuffer)(GLenum, GLuint);
    void (*glBufferData)(GLenum, GLsizeiptr, const void *, GLenum);
    void (*glBufferSubData)(GLenum, GLintptr, GLsizeiptr, const void *);
    void (*glDrawElements)(GLenum, GLsizei, GLenum, const void *);
    GLuint (*glCreateShader)(GLenum);
    void (*glShaderSource)(GLuint, GLsizei, const GLchar *const *, const GLint *);
    void (*glCompileShader)(GLuint);
    void (*glGetShaderiv)(GLuint, GLenum, GLint *);
    void (*glGetShaderInfoLog)(GLuint, GLsizei, GLsizei *, GLchar *);
    GLuint (*glCreateProgram)(void);
    void (*glAttachShader)(GLuint, GLuint);
    void (*glBindAttribLocation)(GLuint, GLuint, const GLchar *);
    void (*glLinkProgram)(GLuint);
    void (*glGetProgramiv)(GLuint, GLenum, GLint *);
    void (*glGetProgramInfoLog)(GLuint, GLsizei, GLsizei *, GLchar *);
    void (*glUseProgram)(GLuint);
    GLint (*glGetUniformLocation)(GLuint, const GLchar *);
    void (*glUniformMatrix4fv)(GLint, GLsizei, GLboolean, const GLfloat *);
    void (*glUniform3f)(GLint, GLfloat, GLfloat, GLfloat);
    void (*glUniform4f)(GLint, GLfloat, GLfloat, GLfloat, GLfloat);
    void (*glUniform1i)(GLint, GLint);
    void (*glEnableVertexAttribArray)(GLuint);
    void (*glDisableVertexAttribArray)(GLuint);
    void (*glVertexAttribPointer)(GLuint, GLint, GLenum, GLboolean, GLsizei, const void *);
    void (*glDeleteShader)(GLuint);
    void (*glDeleteProgram)(GLuint);
    void (*glGenVertexArrays)(GLsizei, GLuint *);
    void (*glBindVertexArray)(GLuint);
    void (*glDeleteVertexArrays)(GLsizei, const GLuint *);
    void (*glInvalidateFramebuffer)(GLenum, GLsizei, const GLenum *);
} g_gl;

static int g_initState = 0;     /* 0 = uninitialized, 1 = ok, -1 = failed */
static int g_tileInitState = 0; /* 0 = uninitialized, 1 = ok, -1 = failed */
static void *g_libGl = NULL;
static void *g_libGles = NULL;

static ShaderProg g_progOpaque;
static ShaderProg g_progCutout;
static GLuint g_sharedEbo = 0;
static GLuint g_rgdsVao = 0;

static Slab *g_slabs = NULL;
static int32_t g_maxActiveSlab = 0;
static int32_t g_liveSlabCount = 0;
static int64_t g_totalVboBytes = 0;
static int64_t g_lastDrawCalls = 0;

static ChunkEntry *g_chunks = NULL;
static int32_t g_chunkCap = 0;

static RgdsVert16 *g_scratch[BUCKETS] = { NULL, NULL, NULL };
static uint32_t g_scratchVertCap[BUCKETS] = { 0, 0, 0 };

static int32_t *g_slabHead = NULL;
static int32_t *g_activeSlabs = NULL;
static int32_t *g_chunkNext = NULL;
static int32_t g_chunkNextCap = 0;
static jint *g_visBuf = NULL;
static int32_t g_visCap = 0;

static void *resolve_sym(const char *gl4es_name, const char *gl_name) {
    void *p = dlsym(RTLD_DEFAULT, gl4es_name);
    if (!p && g_libGl) p = dlsym(g_libGl, gl4es_name);
    if (!p) p = dlsym(RTLD_DEFAULT, gl_name);
    if (!p && g_libGl) p = dlsym(g_libGl, gl_name);
    return p;
}

static int ensure_gl_symbols(void) {
    if (!g_libGl) {
        g_libGl = dlopen("libGL.so.1", RTLD_LAZY | RTLD_NOLOAD);
        if (!g_libGl) g_libGl = dlopen("libGL.so.1", RTLD_LAZY);
    }
    if (!g_libGles) {
        g_libGles = dlopen("libGLESv2.so.2", RTLD_LAZY | RTLD_NOLOAD);
        if (!g_libGles) g_libGles = dlopen("libGLESv2.so.2", RTLD_LAZY);
    }

#define LOAD_SYM(field, g4, gl) do { \
    void *fn = resolve_sym(g4, gl); \
    if (!fn) { fprintf(stderr, "[RGDS Native] Missing GL symbol: %s / %s\n", g4, gl); return 0; } \
    memcpy(&g_gl.field, &fn, sizeof(fn)); \
} while (0)

    LOAD_SYM(glGenBuffers, "gl4es_glGenBuffers", "glGenBuffers");
    LOAD_SYM(glDeleteBuffers, "gl4es_glDeleteBuffers", "glDeleteBuffers");
    LOAD_SYM(glBindBuffer, "gl4es_glBindBuffer", "glBindBuffer");
    LOAD_SYM(glBufferData, "gl4es_glBufferData", "glBufferData");
    LOAD_SYM(glBufferSubData, "gl4es_glBufferSubData", "glBufferSubData");
    LOAD_SYM(glDrawElements, "gl4es_glDrawElements", "glDrawElements");
    LOAD_SYM(glCreateShader, "gl4es_glCreateShader", "glCreateShader");
    LOAD_SYM(glShaderSource, "gl4es_glShaderSource", "glShaderSource");
    LOAD_SYM(glCompileShader, "gl4es_glCompileShader", "glCompileShader");
    LOAD_SYM(glGetShaderiv, "gl4es_glGetShaderiv", "glGetShaderiv");
    LOAD_SYM(glGetShaderInfoLog, "gl4es_glGetShaderInfoLog", "glGetShaderInfoLog");
    LOAD_SYM(glCreateProgram, "gl4es_glCreateProgram", "glCreateProgram");
    LOAD_SYM(glAttachShader, "gl4es_glAttachShader", "glAttachShader");
    LOAD_SYM(glBindAttribLocation, "gl4es_glBindAttribLocation", "glBindAttribLocation");
    LOAD_SYM(glLinkProgram, "gl4es_glLinkProgram", "glLinkProgram");
    LOAD_SYM(glGetProgramiv, "gl4es_glGetProgramiv", "glGetProgramiv");
    LOAD_SYM(glGetProgramInfoLog, "gl4es_glGetProgramInfoLog", "glGetProgramInfoLog");
    LOAD_SYM(glUseProgram, "gl4es_glUseProgram", "glUseProgram");
    LOAD_SYM(glGetUniformLocation, "gl4es_glGetUniformLocation", "glGetUniformLocation");
    LOAD_SYM(glUniformMatrix4fv, "gl4es_glUniformMatrix4fv", "glUniformMatrix4fv");
    LOAD_SYM(glUniform3f, "gl4es_glUniform3f", "glUniform3f");
    LOAD_SYM(glUniform4f, "gl4es_glUniform4f", "glUniform4f");
    LOAD_SYM(glUniform1i, "gl4es_glUniform1i", "glUniform1i");
    LOAD_SYM(glEnableVertexAttribArray, "gl4es_glEnableVertexAttribArray", "glEnableVertexAttribArray");
    LOAD_SYM(glDisableVertexAttribArray, "gl4es_glDisableVertexAttribArray", "glDisableVertexAttribArray");
    LOAD_SYM(glVertexAttribPointer, "gl4es_glVertexAttribPointer", "glVertexAttribPointer");
    LOAD_SYM(glDeleteShader, "gl4es_glDeleteShader", "glDeleteShader");
    LOAD_SYM(glDeleteProgram, "gl4es_glDeleteProgram", "glDeleteProgram");
    LOAD_SYM(glGenVertexArrays, "gl4es_glGenVertexArrays", "glGenVertexArrays");
    LOAD_SYM(glBindVertexArray, "gl4es_glBindVertexArray", "glBindVertexArray");
    LOAD_SYM(glDeleteVertexArrays, "gl4es_glDeleteVertexArrays", "glDeleteVertexArrays");
#undef LOAD_SYM

    g_gl.glInvalidateFramebuffer = NULL;
    if (g_libGles) {
        void *inv = dlsym(g_libGles, "glInvalidateFramebuffer");
        if (inv) memcpy(&g_gl.glInvalidateFramebuffer, &inv, sizeof(inv));
    }
    return 1;
}

static const char *kVertexShader =
    "#version 120\n"
    "uniform mat4 u_mv;\n"
    "uniform mat4 u_proj;\n"
    "uniform vec3 u_regionOffset;\n"
    "uniform vec4 u_fogParams;\n"
    "attribute vec3 a_pos;\n"
    "attribute vec2 a_light;\n"
    "attribute vec2 a_uv;\n"
    "attribute vec4 a_color;\n"
    "varying vec2 v_uv;\n"
    "varying vec2 v_light;\n"
    "varying vec4 v_color;\n"
    "varying float v_fog;\n"
    "void main() {\n"
    "    vec3 worldDelta = a_pos * 0.001953125 + u_regionOffset;\n"
    "    vec4 viewPos = u_mv * vec4(worldDelta, 1.0);\n"
    "    gl_Position = u_proj * viewPos;\n"
    "    v_uv = a_uv;\n"
    "    v_light = (a_light + 8.0) * 0.00390625;\n"
    "    v_color = a_color;\n"
    "    float fm = u_fogParams.x;\n"
    "    if (fm > 0.5) {\n"
    "        float d = length(viewPos.xyz);\n"
    "        if (fm < 1.5) {\n"
    "            v_fog = clamp((u_fogParams.z - d) / max(u_fogParams.z - u_fogParams.y, 0.0001), 0.0, 1.0);\n"
    "        } else if (fm < 2.5) {\n"
    "            v_fog = clamp(exp(-u_fogParams.w * d), 0.0, 1.0);\n"
    "        } else {\n"
    "            float e = u_fogParams.w * d;\n"
    "            v_fog = clamp(exp(-(e * e)), 0.0, 1.0);\n"
    "        }\n"
    "    } else {\n"
    "        v_fog = 1.0;\n"
    "    }\n"
    "}\n";

static const char *kFragOpaque =
    "#version 120\n"
    "uniform sampler2D u_tex;\n"
    "uniform sampler2D u_light;\n"
    "uniform vec3 u_fogColor;\n"
    "varying vec2 v_uv;\n"
    "varying vec2 v_light;\n"
    "varying vec4 v_color;\n"
    "varying float v_fog;\n"
    "void main() {\n"
    "    vec4 tex = texture2D(u_tex, v_uv);\n"
    "    vec3 lm = texture2D(u_light, v_light).rgb;\n"
    "    vec3 col = tex.rgb * v_color.rgb * lm;\n"
    "    gl_FragColor = vec4(mix(u_fogColor, col, v_fog), tex.a * v_color.a);\n"
    "}\n";

static const char *kFragCutout =
    "#version 120\n"
    "uniform sampler2D u_tex;\n"
    "uniform sampler2D u_light;\n"
    "uniform vec3 u_fogColor;\n"
    "varying vec2 v_uv;\n"
    "varying vec2 v_light;\n"
    "varying vec4 v_color;\n"
    "varying float v_fog;\n"
    "void main() {\n"
    "    vec4 tex = texture2D(u_tex, v_uv);\n"
    "    if (tex.a < 0.1) discard;\n"
    "    vec3 lm = texture2D(u_light, v_light).rgb;\n"
    "    vec3 col = tex.rgb * v_color.rgb * lm;\n"
    "    gl_FragColor = vec4(mix(u_fogColor, col, v_fog), tex.a * v_color.a);\n"
    "}\n";

static GLuint compile_shader(GLenum type, const char *src) {
    GLuint sh = g_gl.glCreateShader(type);
    if (!sh) return 0;
    g_gl.glShaderSource(sh, 1, &src, NULL);
    g_gl.glCompileShader(sh);
    GLint ok = 0;
    g_gl.glGetShaderiv(sh, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        char log[1024];
        GLsizei len = 0;
        g_gl.glGetShaderInfoLog(sh, (GLsizei)sizeof(log), &len, log);
        fprintf(stderr, "[RGDS Native] Shader compile error (%u): %s\n", type, log);
        g_gl.glDeleteShader(sh);
        return 0;
    }
    return sh;
}

static int build_program(ShaderProg *out, const char *vsSrc, const char *fsSrc) {
    GLuint vs = compile_shader(GL_VERTEX_SHADER, vsSrc);
    if (!vs) return 0;
    GLuint fs = compile_shader(GL_FRAGMENT_SHADER, fsSrc);
    if (!fs) {
        g_gl.glDeleteShader(vs);
        return 0;
    }
    GLuint p = g_gl.glCreateProgram();
    if (!p) {
        g_gl.glDeleteShader(vs);
        g_gl.glDeleteShader(fs);
        return 0;
    }
    g_gl.glAttachShader(p, vs);
    g_gl.glAttachShader(p, fs);
    g_gl.glBindAttribLocation(p, 0, "a_pos");
    g_gl.glBindAttribLocation(p, 1, "a_light");
    g_gl.glBindAttribLocation(p, 2, "a_uv");
    g_gl.glBindAttribLocation(p, 3, "a_color");
    g_gl.glLinkProgram(p);
    g_gl.glDeleteShader(vs);
    g_gl.glDeleteShader(fs);

    GLint ok = 0;
    g_gl.glGetProgramiv(p, GL_LINK_STATUS, &ok);
    if (!ok) {
        char log[1024];
        GLsizei len = 0;
        g_gl.glGetProgramInfoLog(p, (GLsizei)sizeof(log), &len, log);
        fprintf(stderr, "[RGDS Native] Program link error: %s\n", log);
        g_gl.glDeleteProgram(p);
        return 0;
    }

    out->prog = p;
    out->u_mv = g_gl.glGetUniformLocation(p, "u_mv");
    out->u_proj = g_gl.glGetUniformLocation(p, "u_proj");
    out->u_regionOffset = g_gl.glGetUniformLocation(p, "u_regionOffset");
    out->u_fogParams = g_gl.glGetUniformLocation(p, "u_fogParams");
    out->u_fogColor = g_gl.glGetUniformLocation(p, "u_fogColor");
    out->u_tex = g_gl.glGetUniformLocation(p, "u_tex");
    out->u_light = g_gl.glGetUniformLocation(p, "u_light");

    g_gl.glUseProgram(p);
    if (out->u_tex >= 0) g_gl.glUniform1i(out->u_tex, 0);
    if (out->u_light >= 0) g_gl.glUniform1i(out->u_light, 1);
    g_gl.glUseProgram(0);
    return 1;
}

static void ensure_shared_ebo(void) {
    if (g_sharedEbo) return;
    size_t idxCount = (size_t)MAX_QUADS_PER_DRAW * 6u;
    uint16_t *idx = (uint16_t *)malloc(idxCount * sizeof(uint16_t));
    if (!idx) return;
    for (uint32_t q = 0; q < MAX_QUADS_PER_DRAW; q++) {
        uint16_t base = (uint16_t)(q * 4u);
        uint16_t *dst = idx + q * 6u;
        dst[0] = base;
        dst[1] = (uint16_t)(base + 1u);
        dst[2] = (uint16_t)(base + 2u);
        dst[3] = base;
        dst[4] = (uint16_t)(base + 2u);
        dst[5] = (uint16_t)(base + 3u);
    }
    g_gl.glGenBuffers(1, &g_sharedEbo);
    g_gl.glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, g_sharedEbo);
    g_gl.glBufferData(GL_ELEMENT_ARRAY_BUFFER, (GLsizeiptr)(idxCount * sizeof(uint16_t)), idx, GL_STATIC_DRAW);
    g_gl.glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0);
    free(idx);
}

static int ensure_chunk_cap(int32_t id) {
    if (id < 0 || id >= (1 << 20)) return 0;
    if (id < g_chunkCap) return 1;
    int32_t nextCap = g_chunkCap > 0 ? g_chunkCap : 1024;
    while (nextCap <= id) nextCap *= 2;
    ChunkEntry *next = (ChunkEntry *)realloc(g_chunks, (size_t)nextCap * sizeof(ChunkEntry));
    if (!next) return 0;
    for (int32_t i = g_chunkCap; i < nextCap; i++) {
        for (int b = 0; b < BUCKETS; b++) {
            next[i].b[b].slabId = -1;
            next[i].b[b].baseQuad = 0;
            next[i].b[b].quadCount = 0;
        }
        next[i].chunkX = next[i].chunkY = next[i].chunkZ = 0;
    }
    g_chunks = next;
    g_chunkCap = nextCap;
    return 1;
}

static RgdsVert16 *ensure_scratch(int bucket, uint32_t needVerts) {
    if (g_scratchVertCap[bucket] >= needVerts) return g_scratch[bucket];
    uint32_t cap = g_scratchVertCap[bucket] ? g_scratchVertCap[bucket] : 8192u;
    while (cap < needVerts) cap *= 2u;
    RgdsVert16 *buf = (RgdsVert16 *)aligned_alloc(64, (size_t)cap * sizeof(RgdsVert16));
    if (!buf) return NULL;
    free(g_scratch[bucket]);
    g_scratch[bucket] = buf;
    g_scratchVertCap[bucket] = cap;
    return buf;
}

static void free_bucket_alloc(ChunkEntry *ce, int bucket) {
    ChunkAlloc *a = &ce->b[bucket];
    if (a->slabId < 0) return;
    Slab *s = &g_slabs[a->slabId];
    uint32_t base = a->baseQuad;
    uint32_t len = a->quadCount;
    int32_t sid = a->slabId;
    a->slabId = -1;
    a->baseQuad = 0;
    a->quadCount = 0;

    if (!s->active) return;
    s->liveChunks--;
    if (s->liveChunks <= 0) {
        if (s->vbo) g_gl.glDeleteBuffers(1, &s->vbo);
        g_totalVboBytes -= (int64_t)s->capQuads * 64;
        g_liveSlabCount--;
        memset(s, 0, sizeof(*s));
        while (g_maxActiveSlab > 0 && !g_slabs[g_maxActiveSlab - 1].active) {
            g_maxActiveSlab--;
        }
        (void)sid;
        return;
    }

    if (len == 0) return;
    /* Insert [base, len) into sorted freeList and coalesce */
    int pos = 0;
    while (pos < s->freeCount && s->freeList[pos].base < base) pos++;
    /* Try coalescing with previous */
    if (pos > 0 && s->freeList[pos - 1].base + s->freeList[pos - 1].len == base) {
        s->freeList[pos - 1].len += len;
        if (pos < s->freeCount &&
            s->freeList[pos - 1].base + s->freeList[pos - 1].len == s->freeList[pos].base) {
            s->freeList[pos - 1].len += s->freeList[pos].len;
            memmove(&s->freeList[pos], &s->freeList[pos + 1],
                    (size_t)(s->freeCount - pos - 1) * sizeof(FreeRange));
            s->freeCount--;
        }
        return;
    }
    /* Try coalescing with next */
    if (pos < s->freeCount && base + len == s->freeList[pos].base) {
        s->freeList[pos].base = base;
        s->freeList[pos].len += len;
        return;
    }
    if (s->freeCount < MAX_FREE_RANGES) {
        memmove(&s->freeList[pos + 1], &s->freeList[pos],
                (size_t)(s->freeCount - pos) * sizeof(FreeRange));
        s->freeList[pos].base = base;
        s->freeList[pos].len = len;
        s->freeCount++;
    }
}

static int alloc_in_region_slab(int bucket, int32_t rx, int32_t ry, int32_t rz,
                                uint32_t needQuads, const RgdsVert16 *verts,
                                ChunkAlloc *outAlloc) {
    /* Try best-fit on existing matching slabs when chunk fits inside MAX_QUADS_PER_DRAW */
    int32_t bestSlab = -1;
    int32_t bestRange = -1;
    uint32_t bestWaste = UINT32_MAX;

    if (needQuads <= MAX_QUADS_PER_DRAW) {
        for (int32_t i = 0; i < g_maxActiveSlab; i++) {
            Slab *s = &g_slabs[i];
            if (!s->active || s->bucket != bucket || s->rx != rx || s->ry != ry || s->rz != rz) {
                continue;
            }
            if (s->capQuads > MAX_QUADS_PER_DRAW) continue;
            for (int r = 0; r < s->freeCount; r++) {
                uint32_t flen = s->freeList[r].len;
                if (flen >= needQuads) {
                    uint32_t waste = flen - needQuads;
                    if (waste < bestWaste) {
                        bestWaste = waste;
                        bestSlab = i;
                        bestRange = r;
                        if (waste == 0) break;
                    }
                }
            }
            if (bestWaste == 0) break;
        }
    }

    if (bestSlab >= 0) {
        Slab *s = &g_slabs[bestSlab];
        uint32_t base = s->freeList[bestRange].base;
        if (s->freeList[bestRange].len == needQuads) {
            memmove(&s->freeList[bestRange], &s->freeList[bestRange + 1],
                    (size_t)(s->freeCount - bestRange - 1) * sizeof(FreeRange));
            s->freeCount--;
        } else {
            s->freeList[bestRange].base += needQuads;
            s->freeList[bestRange].len -= needQuads;
        }
        s->liveChunks++;
        g_gl.glBindBuffer(GL_ARRAY_BUFFER, s->vbo);
        g_gl.glBufferSubData(GL_ARRAY_BUFFER, (GLintptr)base * 64,
                             (GLsizeiptr)needQuads * 64, verts);
        g_gl.glBindBuffer(GL_ARRAY_BUFFER, 0);
        outAlloc->slabId = bestSlab;
        outAlloc->baseQuad = base;
        outAlloc->quadCount = needQuads;
        return 1;
    }

    /* Allocate new slab */
    int32_t slot = -1;
    for (int32_t i = 0; i < MAX_SLABS; i++) {
        if (!g_slabs[i].active) { slot = i; break; }
    }
    if (slot < 0) return 0;

    uint32_t cap = (bucket == 0) ? OPAQUE_SLAB_QUADS : SMALL_SLAB_QUADS;
    if (needQuads > cap) {
        if (needQuads <= MAX_QUADS_PER_DRAW) {
            cap = (needQuads <= 8192u) ? ((needQuads + 255u) & ~255u) : MAX_QUADS_PER_DRAW;
        } else {
            cap = needQuads; /* Rare oversized dedicated chunk */
        }
    }

    GLuint vbo = 0;
    g_gl.glGenBuffers(1, &vbo);
    if (!vbo) return 0;
    g_gl.glBindBuffer(GL_ARRAY_BUFFER, vbo);
    g_gl.glBufferData(GL_ARRAY_BUFFER, (GLsizeiptr)cap * 64, NULL, GL_STATIC_DRAW);
    g_gl.glBufferSubData(GL_ARRAY_BUFFER, 0, (GLsizeiptr)needQuads * 64, verts);
    g_gl.glBindBuffer(GL_ARRAY_BUFFER, 0);

    Slab *s = &g_slabs[slot];
    memset(s, 0, sizeof(*s));
    s->active = 1;
    s->bucket = (uint8_t)bucket;
    s->rx = rx;
    s->ry = ry;
    s->rz = rz;
    s->centerX = (rx * 32) + 16;
    s->centerY = (ry * 64) + 32;
    s->centerZ = (rz * 32) + 16;
    s->vbo = vbo;
    s->capQuads = cap;
    s->liveChunks = 1;
    if (cap > needQuads && cap <= MAX_QUADS_PER_DRAW) {
        s->freeCount = 1;
        s->freeList[0].base = needQuads;
        s->freeList[0].len = cap - needQuads;
    }

    if (slot >= g_maxActiveSlab) g_maxActiveSlab = slot + 1;
    g_liveSlabCount++;
    g_totalVboBytes += (int64_t)cap * 64;

    outAlloc->slabId = slot;
    outAlloc->baseQuad = 0;
    outAlloc->quadCount = needQuads;
    return 1;
}

static inline void pack_vertex_neon(const int32_t *src, RgdsVert16 *dst,
                                    float32x4_t shift_xyzu,
                                    jboolean hasTex, jboolean hasLight, jboolean hasColor) {
    const float32x4_t scale_xyzu = { 512.0f, 512.0f, 512.0f, 65535.0f };
    const float32x4_t min_xyzu   = { -32767.0f, -32767.0f, -32767.0f, 0.0f };
    const float32x4_t max_xyzu   = { 32767.0f, 32767.0f, 32767.0f, 65535.0f };

    float32x4_t xyzu = vreinterpretq_f32_s32(vld1q_s32(src));
    xyzu = vmulq_f32(vaddq_f32(xyzu, shift_xyzu), scale_xyzu);
    xyzu = vminq_f32(vmaxq_f32(xyzu, min_xyzu), max_xyzu);
    int32x4_t q = vcvtnq_s32_f32(xyzu);

    dst->x = (int16_t)vgetq_lane_s32(q, 0);
    dst->y = (int16_t)vgetq_lane_s32(q, 1);
    dst->z = (int16_t)vgetq_lane_s32(q, 2);

    if (hasTex) {
        dst->u = (uint16_t)vgetq_lane_s32(q, 3);
        float vf;
        memcpy(&vf, src + 4, 4);
        if (!(vf >= 0.0f)) vf = 0.0f;
        else if (vf > 1.0f) vf = 1.0f;
        dst->v = (uint16_t)(vf * 65535.0f + 0.5f);
    } else {
        dst->u = 0;
        dst->v = 0;
    }

    uint32_t rgba = hasColor ? (uint32_t)src[5] : 0xFFFFFFFFu;
    memcpy(&dst->r, &rgba, 4);

    if (hasLight) {
        uint32_t lm = (uint32_t)src[7];
        dst->lx = (uint8_t)(lm & 0xFFu);
        dst->ly = (uint8_t)((lm >> 16) & 0xFFu);
    } else {
        dst->lx = 240u;
        dst->ly = 240u;
    }
}

JNIEXPORT jboolean JNICALL Java_rgds_render_RgdsNative_nativeInitTileOps(JNIEnv *env, jclass cls) {
    if (g_tileInitState == 1) return JNI_TRUE;
    if (g_tileInitState == -1) return JNI_FALSE;
    if (!g_libGles) {
        g_libGles = dlopen("libGLESv2.so.2", RTLD_LAZY | RTLD_NOLOAD);
        if (!g_libGles) g_libGles = dlopen("libGLESv2.so.2", RTLD_LAZY);
    }
    g_gl.glInvalidateFramebuffer = NULL;
    if (g_libGles) {
        void *inv = dlsym(g_libGles, "glInvalidateFramebuffer");
        if (inv) memcpy(&g_gl.glInvalidateFramebuffer, &inv, sizeof(inv));
    }
    fprintf(stderr, "[RGDS Native] Tile ops ready (ARM64 Cortex-A55 NEON culling + %s)\n",
            g_gl.glInvalidateFramebuffer ? "Mali-G52 glInvalidateFramebuffer" : "no InvalidateFramebuffer");
    g_tileInitState = 1;
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL Java_rgds_render_RgdsNative_nativeInit(JNIEnv *env, jclass cls) {
    if (g_initState == 1) return JNI_TRUE;
    if (g_initState == -1) return JNI_FALSE;

    if (!ensure_gl_symbols()) {
        g_initState = -1;
        return JNI_FALSE;
    }

    g_slabs = (Slab *)calloc(MAX_SLABS, sizeof(Slab));
    g_slabHead = (int32_t *)malloc(MAX_SLABS * sizeof(int32_t));
    g_activeSlabs = (int32_t *)malloc(MAX_SLABS * sizeof(int32_t));
    if (!g_slabs || !g_slabHead || !g_activeSlabs) {
        free(g_slabs); free(g_slabHead); free(g_activeSlabs);
        g_slabs = NULL; g_slabHead = g_activeSlabs = NULL;
        g_initState = -1;
        return JNI_FALSE;
    }
    for (int i = 0; i < MAX_SLABS; i++) g_slabHead[i] = -1;

    if (!build_program(&g_progOpaque, kVertexShader, kFragOpaque) ||
        !build_program(&g_progCutout, kVertexShader, kFragCutout)) {
        g_initState = -1;
        return JNI_FALSE;
    }

    ensure_shared_ebo();
    if (!g_sharedEbo) {
        g_initState = -1;
        return JNI_FALSE;
    }

    g_gl.glGenVertexArrays(1, &g_rgdsVao);
    if (!g_rgdsVao) {
        fprintf(stderr, "[RGDS Native] glGenVertexArrays failed\n");
        g_initState = -1;
        return JNI_FALSE;
    }
    g_gl.glBindVertexArray(g_rgdsVao);
    g_gl.glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, g_sharedEbo);
    g_gl.glEnableVertexAttribArray(0);
    g_gl.glEnableVertexAttribArray(1);
    g_gl.glEnableVertexAttribArray(2);
    g_gl.glEnableVertexAttribArray(3);
    g_gl.glBindVertexArray(0);

    fprintf(stderr, "[RGDS Native] Initialized ARM64 Cortex-A55 NEON + Mali-G52 renderer (16B vertex, VAO=%u, shared EBO, %s)\n",
            g_rgdsVao, g_gl.glInvalidateFramebuffer ? "glInvalidateFramebuffer OK" : "no InvalidateFramebuffer");
    g_initState = 1;
    return JNI_TRUE;
}

JNIEXPORT void JNICALL Java_rgds_render_RgdsNative_nativeInvalidateFboDepth(
        JNIEnv *env, jclass cls, jboolean isDefaultFbo) {
    if ((g_tileInitState != 1 && g_initState != 1) || !g_gl.glInvalidateFramebuffer) return;
    if (isDefaultFbo) {
        static const GLenum defAtt[2] = { GL_DEPTH, GL_STENCIL };
        g_gl.glInvalidateFramebuffer(GL_FRAMEBUFFER, 2, defAtt);
    } else {
        static const GLenum fboAtt[2] = { GL_DEPTH_ATTACHMENT, GL_STENCIL_ATTACHMENT };
        g_gl.glInvalidateFramebuffer(GL_FRAMEBUFFER, 2, fboAtt);
    }
}

JNIEXPORT jint JNICALL Java_rgds_render_RgdsNative_nativeFogCullNeon(
        JNIEnv *env, jclass cls,
        jfloatArray xArr, jfloatArray zArr, jbyteArray visArr, jint count,
        jfloat camX, jfloat camZ, jfloat fogLimitSq) {
    if (count <= 0 || !xArr || !zArr || !visArr || count > (*env)->GetArrayLength(env,xArr) || count > (*env)->GetArrayLength(env,zArr) || count > (*env)->GetArrayLength(env,visArr)) return 0;
    jfloat *xs = (jfloat *)(*env)->GetPrimitiveArrayCritical(env, xArr, NULL);
    jfloat *zs = xs ? (jfloat *)(*env)->GetPrimitiveArrayCritical(env, zArr, NULL) : NULL;
    jbyte *vis = zs ? (jbyte *)(*env)->GetPrimitiveArrayCritical(env, visArr, NULL) : NULL;
    if (!xs || !zs || !vis) {
        if (vis) (*env)->ReleasePrimitiveArrayCritical(env, visArr, vis, JNI_ABORT);
        if (zs) (*env)->ReleasePrimitiveArrayCritical(env, zArr, zs, JNI_ABORT);
        if (xs) (*env)->ReleasePrimitiveArrayCritical(env, xArr, xs, JNI_ABORT);
        return 0;
    }

    const float32x4_t vCamX = vdupq_n_f32(camX);
    const float32x4_t vCamZ = vdupq_n_f32(camZ);
    const float32x4_t vLim  = vdupq_n_f32(fogLimitSq);
    int32_t kept = 0;
    int32_t i = 0;

    for (; i + 4 <= count; i += 4) {
        float32x4_t dx = vsubq_f32(vld1q_f32(xs + i), vCamX);
        float32x4_t dz = vsubq_f32(vld1q_f32(zs + i), vCamZ);
        float32x4_t d2 = vmlaq_f32(vmulq_f32(dx, dx), dz, dz);
        uint32x4_t mask = vcleq_f32(d2, vLim);
        uint32_t m0 = vgetq_lane_u32(mask, 0) & 1u;
        uint32_t m1 = vgetq_lane_u32(mask, 1) & 1u;
        uint32_t m2 = vgetq_lane_u32(mask, 2) & 1u;
        uint32_t m3 = vgetq_lane_u32(mask, 3) & 1u;
        vis[i]     = (jbyte)m0;
        vis[i + 1] = (jbyte)m1;
        vis[i + 2] = (jbyte)m2;
        vis[i + 3] = (jbyte)m3;
        kept += (int32_t)(m0 + m1 + m2 + m3);
    }
    for (; i < count; i++) {
        float dx = xs[i] - camX;
        float dz = zs[i] - camZ;
        jbyte ok = (dx * dx + dz * dz <= fogLimitSq) ? 1 : 0;
        vis[i] = ok;
        kept += ok;
    }

    (*env)->ReleasePrimitiveArrayCritical(env, visArr, vis, 0);
    (*env)->ReleasePrimitiveArrayCritical(env, zArr, zs, JNI_ABORT);
    (*env)->ReleasePrimitiveArrayCritical(env, xArr, xs, JNI_ABORT);
    return kept;
}

JNIEXPORT jint JNICALL Java_rgds_render_RgdsNative_nativeCullChunksNeon(
        JNIEnv *env, jclass cls,
        jfloatArray planesArr, jfloatArray xArr, jfloatArray yArr, jfloatArray zArr,
        jbyteArray visArr, jint count,
        jfloat camX, jfloat camY, jfloat camZ, jfloat fogLimitSq) {
    if (count <= 0 || !planesArr || !xArr || !yArr || !zArr || !visArr || count > (*env)->GetArrayLength(env,xArr) || count > (*env)->GetArrayLength(env,zArr) || count > (*env)->GetArrayLength(env,visArr)) return 0;

    if ((*env)->GetArrayLength(env,planesArr)<24 || count>(*env)->GetArrayLength(env,yArr)) return 0;
    jfloat pl[24];
    (*env)->GetFloatArrayRegion(env, planesArr, 0, 24, pl);

    /* Precompute p-vertex offset for each of 6 frustum planes on chunk AABB [-1, +17] */
    float32x4_t pa[6], pb[6], pc[6], pdOff[6];
    for (int p = 0; p < 6; p++) {
        float a = pl[p * 4 + 0];
        float b = pl[p * 4 + 1];
        float c = pl[p * 4 + 2];
        float d = pl[p * 4 + 3];
        float ox = (a >= 0.0f) ? 17.0f : -1.0f;
        float oy = (b >= 0.0f) ? 17.0f : -1.0f;
        float oz = (c >= 0.0f) ? 17.0f : -1.0f;
        pa[p] = vdupq_n_f32(a);
        pb[p] = vdupq_n_f32(b);
        pc[p] = vdupq_n_f32(c);
        pdOff[p] = vdupq_n_f32(d + a * ox + b * oy + c * oz);
    }

    jfloat *xs = (jfloat *)(*env)->GetPrimitiveArrayCritical(env, xArr, NULL);
    jfloat *ys = xs ? (jfloat *)(*env)->GetPrimitiveArrayCritical(env, yArr, NULL) : NULL;
    jfloat *zs = ys ? (jfloat *)(*env)->GetPrimitiveArrayCritical(env, zArr, NULL) : NULL;
    jbyte *vis = zs ? (jbyte *)(*env)->GetPrimitiveArrayCritical(env, visArr, NULL) : NULL;
    if (!xs || !ys || !zs || !vis) {
        if (vis) (*env)->ReleasePrimitiveArrayCritical(env, visArr, vis, JNI_ABORT);
        if (zs) (*env)->ReleasePrimitiveArrayCritical(env, zArr, zs, JNI_ABORT);
        if (ys) (*env)->ReleasePrimitiveArrayCritical(env, yArr, ys, JNI_ABORT);
        if (xs) (*env)->ReleasePrimitiveArrayCritical(env, xArr, xs, JNI_ABORT);
        return 0;
    }

    const float32x4_t vCamX = vdupq_n_f32(camX);
    const float32x4_t vCamY = vdupq_n_f32(camY);
    const float32x4_t vCamZ = vdupq_n_f32(camZ);
    const float32x4_t vHalf = vdupq_n_f32(8.0f);
    const float32x4_t vLim  = vdupq_n_f32(fogLimitSq);
    const float32x4_t vZero = vdupq_n_f32(0.0f);

    int32_t kept = 0;
    int32_t i = 0;
    for (; i + 4 <= count; i += 4) {
        float32x4_t rx = vsubq_f32(vld1q_f32(xs + i), vCamX);
        float32x4_t ry = vsubq_f32(vld1q_f32(ys + i), vCamY);
        float32x4_t rz = vsubq_f32(vld1q_f32(zs + i), vCamZ);

        float32x4_t cx = vaddq_f32(rx, vHalf);
        float32x4_t cz = vaddq_f32(rz, vHalf);
        uint32x4_t mask = vcleq_f32(vmlaq_f32(vmulq_f32(cx, cx), cz, cz), vLim);

        for (int p = 0; p < 6; p++) {
            float32x4_t dot = vmlaq_f32(vmlaq_f32(vmlaq_f32(pdOff[p], pa[p], rx), pb[p], ry), pc[p], rz);
            mask = vandq_u32(mask, vcgtq_f32(dot, vZero));
        }

        uint32_t m0 = vgetq_lane_u32(mask, 0) & 1u;
        uint32_t m1 = vgetq_lane_u32(mask, 1) & 1u;
        uint32_t m2 = vgetq_lane_u32(mask, 2) & 1u;
        uint32_t m3 = vgetq_lane_u32(mask, 3) & 1u;
        vis[i]     = (jbyte)m0;
        vis[i + 1] = (jbyte)m1;
        vis[i + 2] = (jbyte)m2;
        vis[i + 3] = (jbyte)m3;
        kept += (int32_t)(m0 + m1 + m2 + m3);
    }
    for (; i < count; i++) {
        float rx = xs[i] - camX;
        float ry = ys[i] - camY;
        float rz = zs[i] - camZ;
        float cx = rx + 8.0f;
        float cz = rz + 8.0f;
        jbyte ok = (cx * cx + cz * cz <= fogLimitSq) ? 1 : 0;
        if (ok) {
            for (int p = 0; p < 6; p++) {
                float a = pl[p * 4 + 0];
                float b = pl[p * 4 + 1];
                float c = pl[p * 4 + 2];
                float d = pl[p * 4 + 3];
                float ox = (a >= 0.0f) ? 17.0f : -1.0f;
                float oy = (b >= 0.0f) ? 17.0f : -1.0f;
                float oz = (c >= 0.0f) ? 17.0f : -1.0f;
                if (a * (rx + ox) + b * (ry + oy) + c * (rz + oz) + d <= 0.0f) {
                    ok = 0;
                    break;
                }
            }
        }
        vis[i] = ok;
        kept += ok;
    }

    (*env)->ReleasePrimitiveArrayCritical(env, visArr, vis, 0);
    (*env)->ReleasePrimitiveArrayCritical(env, zArr, zs, JNI_ABORT);
    (*env)->ReleasePrimitiveArrayCritical(env, yArr, ys, JNI_ABORT);
    (*env)->ReleasePrimitiveArrayCritical(env, xArr, xs, JNI_ABORT);
    return kept;
}

JNIEXPORT jint JNICALL Java_rgds_render_RgdsNative_nativePackAndUploadChunk(
        JNIEnv *env, jclass cls,
        jint chunkId, jint pass,
        jint chunkX, jint chunkY, jint chunkZ,
        jintArray rawArr, jint vertexCount,
        jboolean hasTex, jboolean hasLight, jboolean hasColor,
        jintArray cutoutSpansArr, jint spanCount) {
    if (vertexCount < 0 || (vertexCount & 3) || spanCount < 0 || (spanCount & 1) ||
        (vertexCount && (!rawArr || vertexCount > (*env)->GetArrayLength(env,rawArr)/8)) ||
        (spanCount && (!cutoutSpansArr || spanCount > (*env)->GetArrayLength(env,cutoutSpansArr)))) return 0;
    if (g_initState != 1 || chunkId < 0 || !ensure_chunk_cap(chunkId)) return 0;

    int32_t quadCount = (int32_t)(vertexCount >> 2);
    ChunkEntry *ce = &g_chunks[chunkId];
    ce->chunkX = chunkX;
    ce->chunkY = chunkY;
    ce->chunkZ = chunkZ;

    if (quadCount <= 0 || !rawArr) {
        if (pass == 0) {
            free_bucket_alloc(ce, 0);
            free_bucket_alloc(ce, 1);
        } else {
            free_bucket_alloc(ce, 2);
        }
        return 0;
    }

    int32_t rx = chunkX >> 5;
    int32_t ry = chunkY >> 6;
    int32_t rz = chunkZ >> 5;
    int32_t centerX = (rx * 32) + 16;
    int32_t centerY = (ry * 64) + 32;
    int32_t centerZ = (rz * 32) + 16;
    float32x4_t shift_xyzu = {
        (float)(chunkX - centerX),
        (float)(chunkY - centerY),
        (float)(chunkZ - centerZ),
        0.0f
    };

    uint32_t needVerts = (uint32_t)quadCount * 4u;
    if (pass == 0) {
        RgdsVert16 *opBuf = ensure_scratch(0, needVerts);
        RgdsVert16 *cuBuf = ensure_scratch(1, needVerts);
        if (!opBuf || !cuBuf) return 0;

        jint *raw = (jint *)(*env)->GetPrimitiveArrayCritical(env, rawArr, NULL);
        if (!raw) return 0;
        jint *spans = NULL;
        if (cutoutSpansArr && spanCount >= 2) {
            spans = (jint *)(*env)->GetPrimitiveArrayCritical(env, cutoutSpansArr, NULL);
            if (!spans) { (*env)->ReleasePrimitiveArrayCritical(env,rawArr,raw,JNI_ABORT); return 0; }
        }

        uint32_t opVerts = 0, cuVerts = 0;
        int32_t sp = 0;
        for (int32_t q = 0; q < quadCount; q++) {
            int32_t vi = q << 2;
            int isCutout = 0;
            if (spans) {
                while (sp + 1 < spanCount && vi >= spans[sp + 1]) sp += 2;
                if (sp + 1 < spanCount && vi >= spans[sp] && vi < spans[sp + 1]) {
                    isCutout = 1;
                }
            }
            const int32_t *src = (const int32_t *)(raw + (size_t)vi * 8u);
            RgdsVert16 *dst = isCutout ? (cuBuf + cuVerts) : (opBuf + opVerts);
            pack_vertex_neon(src,      dst,     shift_xyzu, hasTex, hasLight, hasColor);
            pack_vertex_neon(src + 8,  dst + 1, shift_xyzu, hasTex, hasLight, hasColor);
            pack_vertex_neon(src + 16, dst + 2, shift_xyzu, hasTex, hasLight, hasColor);
            pack_vertex_neon(src + 24, dst + 3, shift_xyzu, hasTex, hasLight, hasColor);
            if (isCutout) cuVerts += 4u;
            else opVerts += 4u;
        }

        if (spans) (*env)->ReleasePrimitiveArrayCritical(env, cutoutSpansArr, spans, JNI_ABORT);
        (*env)->ReleasePrimitiveArrayCritical(env, rawArr, raw, JNI_ABORT);

        free_bucket_alloc(ce, 0);
        if (opVerts >= 4u) {
            alloc_in_region_slab(0, rx, ry, rz, opVerts >> 2, opBuf, &ce->b[0]);
        }
        free_bucket_alloc(ce, 1);
        if (cuVerts >= 4u) {
            alloc_in_region_slab(1, rx, ry, rz, cuVerts >> 2, cuBuf, &ce->b[1]);
        }
    } else {
        RgdsVert16 *trBuf = ensure_scratch(2, needVerts);
        if (!trBuf) return 0;

        jint *raw = (jint *)(*env)->GetPrimitiveArrayCritical(env, rawArr, NULL);
        if (!raw) return 0;

        for (uint32_t v = 0; v < needVerts; v++) {
            const int32_t *src = (const int32_t *)(raw + (size_t)v * 8u);
            pack_vertex_neon(src, trBuf + v, shift_xyzu, hasTex, hasLight, hasColor);
        }
        (*env)->ReleasePrimitiveArrayCritical(env, rawArr, raw, JNI_ABORT);

        free_bucket_alloc(ce, 2);
        alloc_in_region_slab(2, rx, ry, rz, (uint32_t)quadCount, trBuf, &ce->b[2]);
    }
    return quadCount;
}

JNIEXPORT void JNICALL Java_rgds_render_RgdsNative_nativeReleaseChunk(JNIEnv *env, jclass cls, jint chunkId) {
    if (g_initState != 1 || chunkId < 0 || chunkId >= g_chunkCap) return;
    ChunkEntry *ce = &g_chunks[chunkId];
    for (int b = 0; b < BUCKETS; b++) free_bucket_alloc(ce, b);
}

JNIEXPORT void JNICALL Java_rgds_render_RgdsNative_nativeReleaseAll(JNIEnv *env, jclass cls) {
    if (g_initState != 1) return;
    if (g_slabs) {
        for (int32_t i = 0; i < g_maxActiveSlab; i++) {
            if (g_slabs[i].active && g_slabs[i].vbo) {
                g_gl.glDeleteBuffers(1, &g_slabs[i].vbo);
            }
        }
        memset(g_slabs, 0, (size_t)MAX_SLABS * sizeof(Slab));
    }
    free(g_visBuf); g_visBuf=NULL; g_visCap=0;
    for (int i=0;i<BUCKETS;i++) {
        free(g_scratch[i]); g_scratch[i]=NULL; g_scratchVertCap[i]=0;
    }
    free(g_chunks); g_chunks=NULL; g_chunkCap=0;
    g_maxActiveSlab = 0;
    g_liveSlabCount = 0;
    g_totalVboBytes = 0;
    if (g_sharedEbo) {
        if (g_rgdsVao) {
            g_gl.glBindVertexArray(g_rgdsVao);
            g_gl.glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0);
            g_gl.glBindBuffer(GL_ARRAY_BUFFER, 0);
            g_gl.glBindVertexArray(0);
        }
        g_gl.glDeleteBuffers(1, &g_sharedEbo);
        g_sharedEbo = 0;
    }
}

static void bind_slab_state(const Slab *s, const ShaderProg *sp,
                            double camX, double camY, double camZ, uintptr_t byteOffset) {
    g_gl.glBindBuffer(GL_ARRAY_BUFFER, s->vbo);
    g_gl.glUniform3f(sp->u_regionOffset,
                     (float)((double)s->centerX - camX),
                     (float)((double)s->centerY - camY),
                     (float)((double)s->centerZ - camZ));
    g_gl.glVertexAttribPointer(0, 3, GL_SHORT, GL_FALSE, 16, (const void *)(byteOffset + 0u));
    g_gl.glVertexAttribPointer(1, 2, GL_UNSIGNED_BYTE, GL_FALSE, 16, (const void *)(byteOffset + 6u));
    g_gl.glVertexAttribPointer(2, 2, GL_UNSIGNED_SHORT, GL_TRUE, 16, (const void *)(byteOffset + 8u));
    g_gl.glVertexAttribPointer(3, 4, GL_UNSIGNED_BYTE, GL_TRUE, 16, (const void *)(byteOffset + 12u));
}

typedef struct {
    uint32_t base;
    uint32_t len;
} DrawRange;

static int flush_slab_ranges(const Slab *s, const ShaderProg *sp,
                             double camX, double camY, double camZ,
                             DrawRange *ranges, int nRanges) {
    if (nRanges <= 0) return 0;
    int draws = 0;

    /* Insertion sort ranges by baseQuad (typically 1..16 entries) */
    for (int i = 1; i < nRanges; i++) {
        DrawRange key = ranges[i];
        int j = i - 1;
        while (j >= 0 && ranges[j].base > key.base) {
            ranges[j + 1] = ranges[j];
            j--;
        }
        ranges[j + 1] = key;
    }

    if (s->capQuads <= MAX_QUADS_PER_DRAW) {
        bind_slab_state(s, sp, camX, camY, camZ, 0u);
        int i = 0;
        while (i < nRanges) {
            uint32_t b = ranges[i].base;
            uint32_t l = ranges[i].len;
            i++;
            while (i < nRanges && ranges[i].base == b + l &&
                   l + ranges[i].len <= MAX_QUADS_PER_DRAW) {
                l += ranges[i].len;
                i++;
            }
            g_gl.glDrawElements(GL_TRIANGLES, (GLsizei)(l * 6u), GL_UNSIGNED_SHORT,
                                (const void *)((uintptr_t)b * 12u));
            draws++;
        }
    } else {
        /* Rare oversized single-chunk slab (>16384 quads) */
        for (int i = 0; i < nRanges; i++) {
            uint32_t b = ranges[i].base;
            uint32_t rem = ranges[i].len;
            uint32_t done = 0;
            while (rem > 0) {
                uint32_t batch = rem > MAX_QUADS_PER_DRAW ? MAX_QUADS_PER_DRAW : rem;
                bind_slab_state(s, sp, camX, camY, camZ, (uintptr_t)(b + done) * 64u);
                g_gl.glDrawElements(GL_TRIANGLES, (GLsizei)(batch * 6u), GL_UNSIGNED_SHORT, 0);
                draws++;
                done += batch;
                rem -= batch;
            }
        }
    }
    return draws;
}

static int render_bucket_batched(int bucket, const ShaderProg *sp,
                                 const jint *visIds, int32_t count,
                                 const float *mv, const float *proj,
                                 double camX, double camY, double camZ,
                                 float fm, float fStart, float fEnd, float fDens,
                                 float fR, float fG, float fB) {
    if (count > g_chunkNextCap) {
        int32_t nextCap = count < 1024 ? 1024 : (count * 2);
        int32_t *next = (int32_t *)realloc(g_chunkNext, (size_t)nextCap * sizeof(int32_t));
        if (!next) return 0;
        g_chunkNext = next;
        g_chunkNextCap = nextCap;
    }

    int32_t numActive = 0;
    for (int32_t i = 0; i < count; i++) {
        int32_t cid = visIds[i];
        if (cid < 0 || cid >= g_chunkCap) continue;
        const ChunkAlloc *a = &g_chunks[cid].b[bucket];
        if (a->slabId < 0 || a->quadCount == 0) continue;
        int32_t sid = a->slabId;
        if (g_slabHead[sid] < 0) {
            g_activeSlabs[numActive++] = sid;
        }
        g_chunkNext[i] = g_slabHead[sid];
        g_slabHead[sid] = i;
    }
    if (numActive == 0) return 0;

    g_gl.glUseProgram(sp->prog);
    g_gl.glUniformMatrix4fv(sp->u_mv, 1, GL_FALSE, mv);
    g_gl.glUniformMatrix4fv(sp->u_proj, 1, GL_FALSE, proj);
    g_gl.glUniform4f(sp->u_fogParams, fm, fStart, fEnd, fDens);
    g_gl.glUniform3f(sp->u_fogColor, fR, fG, fB);

    int draws = 0;
    DrawRange ranges[64];
    for (int32_t sIdx = 0; sIdx < numActive; sIdx++) {
        int32_t sid = g_activeSlabs[sIdx];
        const Slab *s = &g_slabs[sid];
        int nr = 0;
        int32_t ci = g_slabHead[sid];
        g_slabHead[sid] = -1;
        while (ci >= 0) {
            const ChunkAlloc *a = &g_chunks[visIds[ci]].b[bucket];
            ranges[nr].base = a->baseQuad;
            ranges[nr].len = a->quadCount;
            nr++;
            if (nr == 64) {
                draws += flush_slab_ranges(s, sp, camX, camY, camZ, ranges, nr);
                nr = 0;
            }
            ci = g_chunkNext[ci];
        }
        if (nr > 0) {
            draws += flush_slab_ranges(s, sp, camX, camY, camZ, ranges, nr);
        }
    }
    return draws;
}

static int render_bucket_ordered(int bucket, const ShaderProg *sp,
                                 const jint *visIds, int32_t count,
                                 const float *mv, const float *proj,
                                 double camX, double camY, double camZ,
                                 float fm, float fStart, float fEnd, float fDens,
                                 float fR, float fG, float fB) {
    int any = 0;
    for (int32_t i = 0; i < count; i++) {
        int32_t cid = visIds[i];
        if (cid >= 0 && cid < g_chunkCap && g_chunks[cid].b[bucket].quadCount > 0) {
            any = 1;
            break;
        }
    }
    if (!any) return 0;

    g_gl.glUseProgram(sp->prog);
    g_gl.glUniformMatrix4fv(sp->u_mv, 1, GL_FALSE, mv);
    g_gl.glUniformMatrix4fv(sp->u_proj, 1, GL_FALSE, proj);
    g_gl.glUniform4f(sp->u_fogParams, fm, fStart, fEnd, fDens);
    g_gl.glUniform3f(sp->u_fogColor, fR, fG, fB);

    int draws = 0;
    int32_t prevSlab = -1;
    int prevOffsetNonZero = 0;
    for (int32_t i = 0; i < count; i++) {
        int32_t cid = visIds[i];
        if (cid < 0 || cid >= g_chunkCap) continue;
        const ChunkAlloc *a = &g_chunks[cid].b[bucket];
        if (a->slabId < 0 || a->quadCount == 0) continue;
        const Slab *s = &g_slabs[a->slabId];
        if (s->capQuads <= MAX_QUADS_PER_DRAW) {
            if (a->slabId != prevSlab || prevOffsetNonZero) {
                bind_slab_state(s, sp, camX, camY, camZ, 0u);
                prevSlab = a->slabId;
                prevOffsetNonZero = 0;
            }
            g_gl.glDrawElements(GL_TRIANGLES, (GLsizei)(a->quadCount * 6u), GL_UNSIGNED_SHORT,
                                (const void *)((uintptr_t)a->baseQuad * 12u));
            draws++;
        } else {
            uint32_t rem = a->quadCount;
            uint32_t done = 0;
            while (rem > 0) {
                uint32_t batch = rem > MAX_QUADS_PER_DRAW ? MAX_QUADS_PER_DRAW : rem;
                bind_slab_state(s, sp, camX, camY, camZ, (uintptr_t)(a->baseQuad + done) * 64u);
                g_gl.glDrawElements(GL_TRIANGLES, (GLsizei)(batch * 6u), GL_UNSIGNED_SHORT, 0);
                draws++;
                done += batch;
                rem -= batch;
            }
            prevSlab = a->slabId;
            prevOffsetNonZero = 1;
        }
    }
    return draws;
}

JNIEXPORT jint JNICALL Java_rgds_render_RgdsNative_nativeRenderPass(
        JNIEnv *env, jclass cls,
        jint pass, jintArray visibleArr, jint count,
        jfloatArray mvArr, jfloatArray projArr,
        jdouble camX, jdouble camY, jdouble camZ,
        jint fogMode, jfloat fogStart, jfloat fogEnd, jfloat fogDensity,
        jfloat fogR, jfloat fogG, jfloat fogB) {
    if (g_initState != 1 || count <= 0 || !visibleArr || !g_rgdsVao || !mvArr || !projArr ||
        count > (1<<20) || count > (*env)->GetArrayLength(env,visibleArr) ||
        (*env)->GetArrayLength(env,mvArr)<16 || (*env)->GetArrayLength(env,projArr)<16) return 0;
    int eboRecreated = (g_sharedEbo == 0);
    ensure_shared_ebo();
    if (!g_sharedEbo) return 0;

    jfloat mv[16], proj[16];
    (*env)->GetFloatArrayRegion(env, mvArr, 0, 16, mv);
    (*env)->GetFloatArrayRegion(env, projArr, 0, 16, proj);

    if (count > g_visCap) {
        int32_t nextCap = count < 1024 ? 1024 : (count * 2);
        jint *next = (jint *)realloc(g_visBuf, (size_t)nextCap * sizeof(jint));
        if (!next) return 0;
        g_visBuf = next;
        g_visCap = nextCap;
    }
    (*env)->GetIntArrayRegion(env, visibleArr, 0, count, g_visBuf);

    g_gl.glBindVertexArray(g_rgdsVao);
    if (eboRecreated) {
        g_gl.glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, g_sharedEbo);
    }

    float fm = (float)fogMode;
    int draws = 0;
    if (pass == 0) {
        draws += render_bucket_batched(0, &g_progOpaque, g_visBuf, count, mv, proj,
                                       camX, camY, camZ, fm, fogStart, fogEnd, fogDensity,
                                       fogR, fogG, fogB);
        draws += render_bucket_batched(1, &g_progCutout, g_visBuf, count, mv, proj,
                                       camX, camY, camZ, fm, fogStart, fogEnd, fogDensity,
                                       fogR, fogG, fogB);
    } else {
        draws += render_bucket_ordered(2, &g_progCutout, g_visBuf, count, mv, proj,
                                       camX, camY, camZ, fm, fogStart, fogEnd, fogDensity,
                                       fogR, fogG, fogB);
    }

    g_gl.glBindBuffer(GL_ARRAY_BUFFER, 0);
    g_gl.glBindVertexArray(0);
    g_gl.glUseProgram(0);

    g_lastDrawCalls = draws;
    return draws;
}

JNIEXPORT void JNICALL Java_rgds_render_RgdsNative_nativeGetStats(JNIEnv *env, jclass cls, jlongArray outArr) {
    if (!outArr || (*env)->GetArrayLength(env,outArr)<3) return;
    jlong stats[3] = { (jlong)g_liveSlabCount, (jlong)g_totalVboBytes, (jlong)g_lastDrawCalls };
    (*env)->SetLongArrayRegion(env, outArr, 0, 3, stats);
}

/*
 * Exact ARM64 Cortex-A55 native implementation of Minecraft 1.7.10
 * NoiseGeneratorImproved.populateNoiseArray (func_76308_a).
 * Regression tested against vanilla awj. Full terrain equivalence is a separate test.
 */
static const double kGradX[16] = {
     1.0, -1.0,  1.0, -1.0,  1.0, -1.0,  1.0, -1.0,
     0.0,  0.0,  0.0,  0.0,  1.0,  0.0, -1.0,  0.0
};
static const double kGradY[16] = {
     1.0,  1.0, -1.0, -1.0,  0.0,  0.0,  0.0,  0.0,
     1.0, -1.0,  1.0, -1.0,  1.0, -1.0,  1.0, -1.0
};
static const double kGradZ[16] = {
     0.0,  0.0,  0.0,  0.0,  1.0,  1.0, -1.0, -1.0,
     1.0,  1.0, -1.0, -1.0,  0.0,  1.0,  0.0, -1.0
};

static inline double rgds_lerp(double t, double a, double b) {
    return a + t * (b - a);
}

static inline double rgds_grad3(int hash, double x, double y, double z) {
    int h = hash & 15;
    return kGradX[h] * x + kGradY[h] * y + kGradZ[h] * z;
}

static inline double rgds_grad2(int hash, double x, double z) {
    int h = hash & 15;
    return kGradX[h] * x + kGradZ[h] * z;
}

// Java d2i saturation and wrap on decrement below INT_MIN.
static inline int32_t java_floor(double v) {
    if (v >= 2147483647.0 || v < -2147483648.0) return INT32_MAX;
    if (v != v) return 0;
    int32_t n = (int32_t)v;
    return n - (v < (double)n);
}
// Vanilla samples 5x33x5, 5x17x5 and flat planes. Share axis values
// across columns, keeping the original evaluation order and per-cell Y cache.
typedef struct { double fraction, fade; int32_t cell; } NoiseAxis;
static inline NoiseAxis sample_axis(double offset, int32_t i, double scale, double origin) {
    double d = offset + (double)i * scale + origin;
    int32_t q = java_floor(d);
    d -= (double)q;
    return (NoiseAxis){d, d*d*d*(d*(d*6.0-15.0)+10.0), q & 255};
}

JNIEXPORT jint JNICALL Java_rgds_render_RgdsNative_noiseAbi(JNIEnv *env, jclass cls) {
    return 2;
}

JNIEXPORT void JNICALL Java_rgds_render_RgdsNative_nativePopulateNoiseArray(
        JNIEnv *env, jclass cls,
        jdoubleArray noiseArr, jintArray permArr,
        jdouble xCoord, jdouble yCoord, jdouble zCoord,
        jdouble xOffset, jdouble yOffset, jdouble zOffset,
        jint xSize, jint ySize, jint zSize,
        jdouble xScale, jdouble yScale, jdouble zScale, jdouble noiseScale) {
    if (!noiseArr || !permArr || xSize <= 0 || ySize <= 0 || zSize <= 0) return;

    if ((*env)->GetArrayLength(env,permArr)<512 ||
        xSize > (*env)->GetArrayLength(env,noiseArr)/ySize/zSize) return;
    int32_t perm[512];
    (*env)->GetIntArrayRegion(env, permArr, 0, 512, (jint *)perm);
    if ((*env)->ExceptionCheck(env)) return;
    for (int p=0; p<512; ++p) if ((uint32_t)perm[p]>255u) return;

    jdouble *noise = (jdouble *)(*env)->GetPrimitiveArrayCritical(env, noiseArr, NULL);
    if (!noise) return;

    const double invScale = 1.0 / noiseScale;
    // Bounded stack, including for modded sizes. No global mutable state.
    NoiseAxis ys[64], zs[32];
    if (ySize > 1 && ySize <= 64)
        for (int i=0; i<ySize; ++i) ys[i] = sample_axis(yOffset,i,yScale,yCoord);
    if (zSize <= 32)
        for (int i=0; i<zSize; ++i) zs[i] = sample_axis(zOffset,i,zScale,zCoord);

    if (ySize == 1) {
        int32_t idx = 0;
        for (int32_t ix = 0; ix < xSize; ix++) {
            double dx = xOffset + (double)ix * xScale + xCoord;
            int32_t xi = java_floor(dx);
            int32_t X = xi & 255;
            dx -= (double)xi;
            double u = dx * dx * dx * (dx * (dx * 6.0 - 15.0) + 10.0);

            int32_t A = perm[X];
            int32_t AA = perm[A];
            int32_t B = perm[X + 1];
            int32_t BA = perm[B];
            double dx1 = dx - 1.0;

            for (int32_t iz = 0; iz < zSize; iz++) {
                NoiseAxis az = zSize<=32 ? zs[iz] : sample_axis(zOffset,iz,zScale,zCoord);
                double dz = az.fraction, w = az.fade;
                int32_t Z = az.cell;

                int32_t i0 = AA + Z;
                int32_t i1 = BA + Z;
                double dz1 = dz - 1.0;

                double x1 = rgds_lerp(u, rgds_grad2(perm[i0],     dx, dz),  rgds_grad2(perm[i1],     dx1, dz));
                double x2 = rgds_lerp(u, rgds_grad2(perm[i0 + 1], dx, dz1), rgds_grad2(perm[i1 + 1], dx1, dz1));
                noise[idx++] += rgds_lerp(w, x1, x2) * invScale;
            }
        }
    } else {
        int32_t idx = 0;
        int32_t prevY = -1;
        double l1 = 0.0, l2 = 0.0, l3 = 0.0, l4 = 0.0;

        for (int32_t ix = 0; ix < xSize; ix++) {
            double dx = xOffset + (double)ix * xScale + xCoord;
            int32_t xi = java_floor(dx);
            int32_t X = xi & 255;
            dx -= (double)xi;
            double u = dx * dx * dx * (dx * (dx * 6.0 - 15.0) + 10.0);
            double dx1 = dx - 1.0;
            int32_t pX  = perm[X];
            int32_t pX1 = perm[X + 1];

            for (int32_t iz = 0; iz < zSize; iz++) {
                NoiseAxis az = zSize<=32 ? zs[iz] : sample_axis(zOffset,iz,zScale,zCoord);
                double dz = az.fraction, w = az.fade;
                int32_t Z = az.cell;
                double dz1 = dz - 1.0;

                for (int32_t iy = 0; iy < ySize; iy++) {
                    NoiseAxis ay = ySize<=64 ? ys[iy] : sample_axis(yOffset,iy,yScale,yCoord);
                    double dy = ay.fraction, v = ay.fade;
                    int32_t Y = ay.cell;

                    if (iy == 0 || Y != prevY) {
                        prevY = Y;
                        int32_t A  = pX + Y;
                        int32_t AA = perm[A] + Z;
                        int32_t AB = perm[A + 1] + Z;
                        int32_t B  = pX1 + Y;
                        int32_t BA = perm[B] + Z;
                        int32_t BB = perm[B + 1] + Z;
                        double dy1 = dy - 1.0;

                        l1 = rgds_lerp(u, rgds_grad3(perm[AA],     dx, dy,  dz),  rgds_grad3(perm[BA],     dx1, dy,  dz));
                        l2 = rgds_lerp(u, rgds_grad3(perm[AB],     dx, dy1, dz),  rgds_grad3(perm[BB],     dx1, dy1, dz));
                        l3 = rgds_lerp(u, rgds_grad3(perm[AA + 1], dx, dy,  dz1), rgds_grad3(perm[BA + 1], dx1, dy,  dz1));
                        l4 = rgds_lerp(u, rgds_grad3(perm[AB + 1], dx, dy1, dz1), rgds_grad3(perm[BB + 1], dx1, dy1, dz1));
                    }

                    double y1 = rgds_lerp(v, l1, l2);
                    double y2 = rgds_lerp(v, l3, l4);
                    noise[idx++] += rgds_lerp(w, y1, y2) * invScale;
                }
            }
        }
    }

    (*env)->ReleasePrimitiveArrayCritical(env, noiseArr, noise, 0);
}
