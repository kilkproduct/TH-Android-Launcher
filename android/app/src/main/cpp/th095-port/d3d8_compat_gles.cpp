#include "d3d8_internal.hpp"

#include <SDL.h>
// Android port: SDL only offers an OpenGL ES 2 context here; every legacy
// immediate-mode/fixed-function call the Linux preview used is replaced by
// the single-shader pipeline below (see th095_engine.cmake header comment).
#include <GLES2/gl2.h>

#include <math.h>
#include <new>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <vector>

namespace
{
class LinuxTexture;

typedef void (APIENTRY *GenFramebuffersFunction)(GLsizei, GLuint *);
typedef void (APIENTRY *BindFramebufferFunction)(GLenum, GLuint);
typedef void (APIENTRY *FramebufferTexture2DFunction)(GLenum, GLenum, GLenum, GLuint, GLint);
typedef GLenum (APIENTRY *CheckFramebufferStatusFunction)(GLenum);
typedef void (APIENTRY *DeleteFramebuffersFunction)(GLsizei, const GLuint *);
typedef void (APIENTRY *GenRenderbuffersFunction)(GLsizei, GLuint *);
typedef void (APIENTRY *BindRenderbufferFunction)(GLenum, GLuint);
typedef void (APIENTRY *RenderbufferStorageFunction)(GLenum, GLenum, GLsizei, GLsizei);
typedef void (APIENTRY *FramebufferRenderbufferFunction)(GLenum, GLenum, GLenum, GLuint);
typedef void (APIENTRY *DeleteRenderbuffersFunction)(GLsizei, const GLuint *);

struct FramebufferApi
{
    FramebufferApi()
        : genFramebuffers(NULL), bindFramebuffer(NULL), framebufferTexture2D(NULL),
          checkFramebufferStatus(NULL), deleteFramebuffers(NULL), genRenderbuffers(NULL),
          bindRenderbuffer(NULL), renderbufferStorage(NULL), framebufferRenderbuffer(NULL),
          deleteRenderbuffers(NULL)
    {
    }

    void *Load(const char *coreName, const char *extensionName)
    {
        void *procedure = SDL_GL_GetProcAddress(coreName);
        return procedure != NULL ? procedure : SDL_GL_GetProcAddress(extensionName);
    }

    bool Initialize()
    {
        genFramebuffers = reinterpret_cast<GenFramebuffersFunction>(
            Load("glGenFramebuffers", "glGenFramebuffersEXT"));
        bindFramebuffer = reinterpret_cast<BindFramebufferFunction>(
            Load("glBindFramebuffer", "glBindFramebufferEXT"));
        framebufferTexture2D = reinterpret_cast<FramebufferTexture2DFunction>(
            Load("glFramebufferTexture2D", "glFramebufferTexture2DEXT"));
        checkFramebufferStatus = reinterpret_cast<CheckFramebufferStatusFunction>(
            Load("glCheckFramebufferStatus", "glCheckFramebufferStatusEXT"));
        deleteFramebuffers = reinterpret_cast<DeleteFramebuffersFunction>(
            Load("glDeleteFramebuffers", "glDeleteFramebuffersEXT"));
        genRenderbuffers = reinterpret_cast<GenRenderbuffersFunction>(
            Load("glGenRenderbuffers", "glGenRenderbuffersEXT"));
        bindRenderbuffer = reinterpret_cast<BindRenderbufferFunction>(
            Load("glBindRenderbuffer", "glBindRenderbufferEXT"));
        renderbufferStorage = reinterpret_cast<RenderbufferStorageFunction>(
            Load("glRenderbufferStorage", "glRenderbufferStorageEXT"));
        framebufferRenderbuffer = reinterpret_cast<FramebufferRenderbufferFunction>(
            Load("glFramebufferRenderbuffer", "glFramebufferRenderbufferEXT"));
        deleteRenderbuffers = reinterpret_cast<DeleteRenderbuffersFunction>(
            Load("glDeleteRenderbuffers", "glDeleteRenderbuffersEXT"));
        return genFramebuffers != NULL && bindFramebuffer != NULL && framebufferTexture2D != NULL &&
               checkFramebufferStatus != NULL && deleteFramebuffers != NULL &&
               genRenderbuffers != NULL && bindRenderbuffer != NULL &&
               renderbufferStorage != NULL && framebufferRenderbuffer != NULL &&
               deleteRenderbuffers != NULL;
    }

    GenFramebuffersFunction genFramebuffers;
    BindFramebufferFunction bindFramebuffer;
    FramebufferTexture2DFunction framebufferTexture2D;
    CheckFramebufferStatusFunction checkFramebufferStatus;
    DeleteFramebuffersFunction deleteFramebuffers;
    GenRenderbuffersFunction genRenderbuffers;
    BindRenderbufferFunction bindRenderbuffer;
    RenderbufferStorageFunction renderbufferStorage;
    FramebufferRenderbufferFunction framebufferRenderbuffer;
    DeleteRenderbuffersFunction deleteRenderbuffers;
};

FramebufferApi g_framebufferApi;

// ---------------------------------------------------------------------------
// GLES2 sprite pipeline.
//
// The legacy backend fed glBegin/glEnd with CPU-transformed pixel-space
// vertices and configured glTexEnv combiners per draw. GLES2 has neither, so
// the same data now streams through one shader that reproduces the backend's
// exact semantics: texture combine = SELECTARG1 -> replace, anything else ->
// modulate, per-channel sources in {texture, TFACTOR, vertex color}, alpha
// test as a fragment discard using the D3DCMP_* value directly, and linear
// vertex fog with the CPU-computed fog coordinate (TransformPosition already
// emits it; GL's linear equation is kept: unfogged = clamp((end - c) /
// (end - start)), color = unfogged * color + (1 - unfogged) * fogColor).
// ---------------------------------------------------------------------------
enum
{
    TH095_TEX_SOURCE_TEXTURE = 0,
    TH095_TEX_SOURCE_TFACTOR = 1,
    TH095_TEX_SOURCE_PRIMARY = 2,
    TH095_COMBINE_DISABLE = 0,
    TH095_COMBINE_REPLACE = 1,
    TH095_COMBINE_MODULATE = 2
};

struct GlesVertex
{
    float x, y, z;
    float r, g, b, a;
    float u, v;
    float fog;
};

struct GlesPipeline
{
    GLuint program;
    GLuint vbo;
    GLint uMvp;
    GLint uTex;
    GLint uUseTex;
    GLint uRgbMode;
    GLint uAlphaMode;
    GLint uRgbSrc0;
    GLint uRgbSrc1;
    GLint uAlphaSrc0;
    GLint uAlphaSrc1;
    GLint uEnvColor;
    GLint uAlphaTest;
    GLint uAlphaFunc;
    GLint uAlphaRef;
    GLint uFogEnable;
    GLint uFogColor;
    GLint uFogStart;
    GLint uFogEnd;
    GLint aPos;
    GLint aColor;
    GLint aUv;
    GLint aFog;
    bool ready;
};

GlesPipeline g_gles = {0, 0, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1,
                       -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, false};

const char *const kTh095VertexShader =
    "attribute vec3 a_pos;\n"
    "attribute vec4 a_color;\n"
    "attribute vec2 a_uv;\n"
    "attribute float a_fog;\n"
    "uniform mat4 u_mvp;\n"
    "varying vec4 v_color;\n"
    "varying vec2 v_uv;\n"
    "varying float v_fog;\n"
    "void main() {\n"
    "    gl_Position = u_mvp * vec4(a_pos, 1.0);\n"
    "    v_color = a_color;\n"
    "    v_uv = a_uv;\n"
    "    v_fog = a_fog;\n"
    "}\n";

const char *const kTh095FragmentShader =
    "precision mediump float;\n"
    "varying vec4 v_color;\n"
    "varying vec2 v_uv;\n"
    "varying float v_fog;\n"
    "uniform sampler2D u_tex;\n"
    "uniform int u_useTex;\n"
    "uniform int u_rgbMode;\n"
    "uniform int u_alphaMode;\n"
    "uniform int u_rgbSrc0;\n"
    "uniform int u_rgbSrc1;\n"
    "uniform int u_alphaSrc0;\n"
    "uniform int u_alphaSrc1;\n"
    "uniform vec4 u_envColor;\n"
    "uniform int u_alphaTest;\n"
    "uniform int u_alphaFunc;\n"
    "uniform float u_alphaRef;\n"
    "uniform int u_fogEnable;\n"
    "uniform vec4 u_fogColor;\n"
    "uniform float u_fogStart;\n"
    "uniform float u_fogEnd;\n"
    "vec4 texSource(int source) {\n"
    "    if (source == 0) return texture2D(u_tex, v_uv);\n"
    "    if (source == 1) return u_envColor;\n"
    "    return v_color;\n"
    "}\n"
    "bool alphaPasses(float a) {\n"
    "    if (u_alphaFunc == 1) return false;\n"
    "    if (u_alphaFunc == 2) return a < u_alphaRef;\n"
    "    if (u_alphaFunc == 3) return a == u_alphaRef;\n"
    "    if (u_alphaFunc == 4) return a <= u_alphaRef;\n"
    "    if (u_alphaFunc == 5) return a > u_alphaRef;\n"
    "    if (u_alphaFunc == 6) return a != u_alphaRef;\n"
    "    if (u_alphaFunc == 7) return a >= u_alphaRef;\n"
    "    return true;\n"
    "}\n"
    "void main() {\n"
    "    vec4 color = v_color;\n"
    "    if (u_useTex == 1) {\n"
    "        vec3 rgb = texSource(u_rgbSrc0).rgb;\n"
    "        if (u_rgbMode == 2) rgb *= texSource(u_rgbSrc1).rgb;\n"
    "        float alpha = texSource(u_alphaSrc0).a;\n"
    "        if (u_alphaMode == 2) alpha *= texSource(u_alphaSrc1).a;\n"
    "        color = vec4(rgb, alpha);\n"
    "    }\n"
    "    if (u_alphaTest == 1 && !alphaPasses(color.a)) discard;\n"
    "    if (u_fogEnable == 1) {\n"
    "        float span = u_fogEnd - u_fogStart;\n"
    "        float unfogged = span != 0.0\n"
    "            ? clamp((u_fogEnd - v_fog) / span, 0.0, 1.0) : 1.0;\n"
    "        color.rgb = unfogged * color.rgb\n"
    "            + (1.0 - unfogged) * u_fogColor.rgb;\n"
    "    }\n"
    "    gl_FragColor = color;\n"
    "}\n";

GLuint Th095CompileShader(GLenum type, const char *source)
{
    GLuint shader = glCreateShader(type);
    if (shader == 0) return 0;
    glShaderSource(shader, 1, &source, NULL);
    glCompileShader(shader);
    GLint compiled = GL_FALSE;
    glGetShaderiv(shader, GL_COMPILE_STATUS, &compiled);
    if (compiled != GL_TRUE)
    {
        char log[512];
        GLsizei logLength = 0;
        glGetShaderInfoLog(shader, sizeof(log) - 1, &logLength, log);
        fprintf(stderr, "th095-gles: shader compile failed: %s\n", log);
        glDeleteShader(shader);
        return 0;
    }
    return shader;
}

bool Th095InitializePipeline()
{
    if (g_gles.ready) return true;
    GLuint vertexShader = Th095CompileShader(GL_VERTEX_SHADER, kTh095VertexShader);
    GLuint fragmentShader = Th095CompileShader(GL_FRAGMENT_SHADER, kTh095FragmentShader);
    if (vertexShader == 0 || fragmentShader == 0) return false;
    GLuint program = glCreateProgram();
    glAttachShader(program, vertexShader);
    glAttachShader(program, fragmentShader);
    glLinkProgram(program);
    glDeleteShader(vertexShader);
    glDeleteShader(fragmentShader);
    GLint linked = GL_FALSE;
    glGetProgramiv(program, GL_LINK_STATUS, &linked);
    if (linked != GL_TRUE)
    {
        char log[512];
        GLsizei logLength = 0;
        glGetProgramInfoLog(program, sizeof(log) - 1, &logLength, log);
        fprintf(stderr, "th095-gles: program link failed: %s\n", log);
        glDeleteProgram(program);
        return false;
    }
    g_gles.program = program;
    g_gles.uMvp = glGetUniformLocation(program, "u_mvp");
    g_gles.uTex = glGetUniformLocation(program, "u_tex");
    g_gles.uUseTex = glGetUniformLocation(program, "u_useTex");
    g_gles.uRgbMode = glGetUniformLocation(program, "u_rgbMode");
    g_gles.uAlphaMode = glGetUniformLocation(program, "u_alphaMode");
    g_gles.uRgbSrc0 = glGetUniformLocation(program, "u_rgbSrc0");
    g_gles.uRgbSrc1 = glGetUniformLocation(program, "u_rgbSrc1");
    g_gles.uAlphaSrc0 = glGetUniformLocation(program, "u_alphaSrc0");
    g_gles.uAlphaSrc1 = glGetUniformLocation(program, "u_alphaSrc1");
    g_gles.uEnvColor = glGetUniformLocation(program, "u_envColor");
    g_gles.uAlphaTest = glGetUniformLocation(program, "u_alphaTest");
    g_gles.uAlphaFunc = glGetUniformLocation(program, "u_alphaFunc");
    g_gles.uAlphaRef = glGetUniformLocation(program, "u_alphaRef");
    g_gles.uFogEnable = glGetUniformLocation(program, "u_fogEnable");
    g_gles.uFogColor = glGetUniformLocation(program, "u_fogColor");
    g_gles.uFogStart = glGetUniformLocation(program, "u_fogStart");
    g_gles.uFogEnd = glGetUniformLocation(program, "u_fogEnd");
    g_gles.aPos = glGetAttribLocation(program, "a_pos");
    g_gles.aColor = glGetAttribLocation(program, "a_color");
    g_gles.aUv = glGetAttribLocation(program, "a_uv");
    g_gles.aFog = glGetAttribLocation(program, "a_fog");
    glGenBuffers(1, &g_gles.vbo);
    g_gles.ready = true;
    return true;
}

// Ortho matrix matching the backend's glOrtho(left, right, bottom, top, -1, 1)
// for pixel-space vertices; z passes through unchanged (glOrtho maps z with
// near=-1/far=1 to identity).
void Th095OrthoMatrix(float left, float right, float bottom, float top, float out[16])
{
    memset(out, 0, sizeof(float) * 16);
    out[0] = 2.0f / (right - left);
    out[5] = 2.0f / (top - bottom);
    out[10] = -1.0f;
    out[12] = -(right + left) / (right - left);
    out[13] = -(top + bottom) / (top - bottom);
    out[15] = 1.0f;
}

// Fullscreen-style copy used by Present and backbuffer flush: blend, depth,
// alpha test and fog off, texture replace mode, white vertex color.
void Th095DrawScreenQuad(GLuint texture, float width, float height, bool vDown)
{
    if (!Th095InitializePipeline()) return;
    GlesVertex vertices[4];
    memset(vertices, 0, sizeof(vertices));
    vertices[0].u = 0.0f; vertices[0].v = vDown ? 1.0f : 0.0f;
    vertices[1].u = 1.0f; vertices[1].v = vDown ? 1.0f : 0.0f;
    vertices[1].x = width;
    vertices[2].u = 0.0f; vertices[2].v = vDown ? 0.0f : 1.0f;
    vertices[2].y = height;
    vertices[3].u = 1.0f; vertices[3].v = vDown ? 0.0f : 1.0f;
    vertices[3].x = width;
    vertices[3].y = height;
    for (int index = 0; index < 4; ++index)
    {
        vertices[index].r = vertices[index].g = vertices[index].b = vertices[index].a = 1.0f;
    }
    float mvp[16];
    Th095OrthoMatrix(0.0f, width, height, 0.0f, mvp);
    glDisable(GL_BLEND);
    glDisable(GL_DEPTH_TEST);
    glDepthMask(GL_FALSE);
    glDisable(GL_SCISSOR_TEST);
    glUseProgram(g_gles.program);
    glUniformMatrix4fv(g_gles.uMvp, 1, GL_FALSE, mvp);
    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, texture);
    glUniform1i(g_gles.uTex, 0);
    glUniform1i(g_gles.uUseTex, 1);
    glUniform1i(g_gles.uRgbMode, TH095_COMBINE_REPLACE);
    glUniform1i(g_gles.uAlphaMode, TH095_COMBINE_REPLACE);
    glUniform1i(g_gles.uRgbSrc0, TH095_TEX_SOURCE_TEXTURE);
    glUniform1i(g_gles.uRgbSrc1, TH095_TEX_SOURCE_TEXTURE);
    glUniform1i(g_gles.uAlphaSrc0, TH095_TEX_SOURCE_TEXTURE);
    glUniform1i(g_gles.uAlphaSrc1, TH095_TEX_SOURCE_TEXTURE);
    glUniform1i(g_gles.uAlphaTest, 0);
    glUniform1i(g_gles.uAlphaFunc, 8);
    glUniform1f(g_gles.uAlphaRef, 0.0f);
    glUniform1i(g_gles.uFogEnable, 0);
    glBindBuffer(GL_ARRAY_BUFFER, g_gles.vbo);
    glBufferData(GL_ARRAY_BUFFER, sizeof(vertices), vertices, GL_STREAM_DRAW);
    glVertexAttribPointer(g_gles.aPos, 3, GL_FLOAT, GL_FALSE, sizeof(GlesVertex),
                          reinterpret_cast<const void *>(0));
    glVertexAttribPointer(g_gles.aColor, 4, GL_FLOAT, GL_FALSE, sizeof(GlesVertex),
                          reinterpret_cast<const void *>(3 * sizeof(float)));
    glVertexAttribPointer(g_gles.aUv, 2, GL_FLOAT, GL_FALSE, sizeof(GlesVertex),
                          reinterpret_cast<const void *>(7 * sizeof(float)));
    glVertexAttribPointer(g_gles.aFog, 1, GL_FLOAT, GL_FALSE, sizeof(GlesVertex),
                          reinterpret_cast<const void *>(9 * sizeof(float)));
    glEnableVertexAttribArray(g_gles.aPos);
    glEnableVertexAttribArray(g_gles.aColor);
    glEnableVertexAttribArray(g_gles.aUv);
    glEnableVertexAttribArray(g_gles.aFog);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glBindBuffer(GL_ARRAY_BUFFER, 0);
}

UINT BytesPerPixel(D3DFORMAT format)
{
    switch (format)
    {
    case D3DFMT_R8G8B8: return 3;
    case D3DFMT_R5G6B5:
    case D3DFMT_X1R5G5B5:
    case D3DFMT_A1R5G5B5:
    case D3DFMT_A4R4G4B4: return 2;
    default: return 4;
    }
}

void DecodePixel(const BYTE *source, D3DFORMAT format, BYTE *rgba)
{
    WORD pixel;
    switch (format)
    {
    case D3DFMT_R8G8B8:
        rgba[0] = source[2]; rgba[1] = source[1]; rgba[2] = source[0]; rgba[3] = 255; break;
    case D3DFMT_R5G6B5:
        memcpy(&pixel, source, sizeof(pixel));
        rgba[0] = static_cast<BYTE>(((pixel >> 11) & 31) * 255 / 31);
        rgba[1] = static_cast<BYTE>(((pixel >> 5) & 63) * 255 / 63);
        rgba[2] = static_cast<BYTE>((pixel & 31) * 255 / 31); rgba[3] = 255; break;
    case D3DFMT_X1R5G5B5:
    case D3DFMT_A1R5G5B5:
        memcpy(&pixel, source, sizeof(pixel));
        rgba[0] = static_cast<BYTE>(((pixel >> 10) & 31) * 255 / 31);
        rgba[1] = static_cast<BYTE>(((pixel >> 5) & 31) * 255 / 31);
        rgba[2] = static_cast<BYTE>((pixel & 31) * 255 / 31);
        rgba[3] = format == D3DFMT_A1R5G5B5 && !(pixel & 0x8000) ? 0 : 255; break;
    case D3DFMT_A4R4G4B4:
        memcpy(&pixel, source, sizeof(pixel));
        rgba[0] = static_cast<BYTE>(((pixel >> 8) & 15) * 17);
        rgba[1] = static_cast<BYTE>(((pixel >> 4) & 15) * 17);
        rgba[2] = static_cast<BYTE>((pixel & 15) * 17);
        rgba[3] = static_cast<BYTE>(((pixel >> 12) & 15) * 17); break;
    default:
        rgba[0] = source[2]; rgba[1] = source[1]; rgba[2] = source[0];
        rgba[3] = format == D3DFMT_X8R8G8B8 ? 255 : source[3]; break;
    }
}

void EncodePixel(BYTE *destination, D3DFORMAT format, const BYTE *rgba)
{
    WORD pixel;
    switch (format)
    {
    case D3DFMT_R8G8B8:
        destination[0] = rgba[2]; destination[1] = rgba[1]; destination[2] = rgba[0]; break;
    case D3DFMT_R5G6B5:
        pixel = static_cast<WORD>(((rgba[0] * 31 / 255) << 11) |
                                  ((rgba[1] * 63 / 255) << 5) | (rgba[2] * 31 / 255));
        memcpy(destination, &pixel, sizeof(pixel)); break;
    case D3DFMT_X1R5G5B5:
    case D3DFMT_A1R5G5B5:
        pixel = static_cast<WORD>(((format == D3DFMT_X1R5G5B5 || rgba[3] >= 128) ? 0x8000 : 0) |
                                  ((rgba[0] * 31 / 255) << 10) |
                                  ((rgba[1] * 31 / 255) << 5) | (rgba[2] * 31 / 255));
        memcpy(destination, &pixel, sizeof(pixel)); break;
    case D3DFMT_A4R4G4B4:
        pixel = static_cast<WORD>(((rgba[3] >> 4) << 12) | ((rgba[0] >> 4) << 8) |
                                  ((rgba[1] >> 4) << 4) | (rgba[2] >> 4));
        memcpy(destination, &pixel, sizeof(pixel)); break;
    default:
        destination[0] = rgba[2]; destination[1] = rgba[1]; destination[2] = rgba[0];
        destination[3] = format == D3DFMT_X8R8G8B8 ? 255 : rgba[3]; break;
    }
}

void Identity(D3DMATRIX *matrix)
{
    memset(matrix, 0, sizeof(*matrix));
    matrix->_11 = matrix->_22 = matrix->_33 = matrix->_44 = 1.0f;
}

class LinuxSurface : public IDirect3DSurface8
{
  public:
    LinuxSurface(UINT width_, UINT height_, D3DFORMAT format_, bool backbuffer_, LinuxTexture *owner_)
        : refs(1), width(width_), height(height_), format(format_), backbuffer(backbuffer_), owner(owner_),
          dirty(!backbuffer_)
    {
        pitch = width * BytesPerPixel(format);
        pixels.resize(pitch * height);
    }
    ULONG AddRef() { return ++refs; }
    ULONG Release() { ULONG value = --refs; if (value == 0) delete this; return value; }
    HRESULT GetDesc(D3DSURFACE_DESC *description)
    {
        if (description == NULL) return E_INVALIDARG;
        memset(description, 0, sizeof(*description));
        description->Format = format; description->Type = D3DRTYPE_SURFACE;
        description->Pool = backbuffer ? D3DPOOL_DEFAULT : D3DPOOL_SYSTEMMEM;
        description->Size = static_cast<UINT>(pixels.size());
        description->Width = width; description->Height = height; return S_OK;
    }
    HRESULT LockRect(D3DLOCKED_RECT *locked, const RECT *rect, DWORD flags)
    {
        if (locked == NULL) return E_INVALIDARG;
        UINT left = rect != NULL && rect->left > 0 ? static_cast<UINT>(rect->left) : 0;
        UINT top = rect != NULL && rect->top > 0 ? static_cast<UINT>(rect->top) : 0;
        if (left >= width || top >= height) return E_INVALIDARG;
        if (backbuffer)
        {
            // A zero-flags lock may read existing pixels, as TakeScreenshot does.
            FlushBackbuffer();
            ReadBackbuffer();
            if (!(flags & D3DLOCK_READONLY)) lockedPixels = pixels;
        }
        locked->Pitch = pitch;
        locked->pBits = &pixels[top * pitch + left * BytesPerPixel(format)]; return S_OK;
    }
    HRESULT UnlockRect()
    {
        if (!backbuffer)
        {
            dirty = true;
        }
        else if (!lockedPixels.empty())
        {
            // Publish CPU writes before rendering resumes, but don't replay a
            // frame just because the caller used a read/write-capable lock.
            if (pixels != lockedPixels)
            {
                dirty = true;
                FlushBackbuffer();
            }
            lockedPixels.clear();
        }
        return S_OK;
    }
    HRESULT GetDC(HDC *dc)
    { if (dc == NULL) return E_INVALIDARG; *dc = CreateCompatibleDC(NULL); return *dc ? S_OK : E_FAIL; }
    HRESULT ReleaseDC(HDC dc) { return DeleteDC(dc) ? S_OK : E_FAIL; }
    void ReadBackbuffer()
    {
        if (!backbuffer || width == 0 || height == 0) return;
        std::vector<BYTE> rgba(width * height * 4);
        glReadPixels(0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, &rgba[0]);
        const UINT bytes = BytesPerPixel(format);
        for (UINT y = 0; y < height; ++y)
            for (UINT x = 0; x < width; ++x)
                EncodePixel(&pixels[y * pitch + x * bytes], format,
                            &rgba[((height - 1 - y) * width + x) * 4]);
        dirty = false;
    }
    void FlushBackbuffer()
    {
        if (!backbuffer || !dirty || width == 0 || height == 0) return;
        std::vector<BYTE> rgba(width * height * 4);
        const UINT bytes = BytesPerPixel(format);
        for (UINT y = 0; y < height; ++y)
            for (UINT x = 0; x < width; ++x)
                DecodePixel(&pixels[y * pitch + x * bytes], format, &rgba[(y * width + x) * 4]);

        GLuint name = 0;
        glGenTextures(1, &name); glBindTexture(GL_TEXTURE_2D, name);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, &rgba[0]);
        // GLES2: the shader pipeline draws the copy (blend/depth/alpha/fog off).
        Th095DrawScreenQuad(name, static_cast<float>(width), static_cast<float>(height), false);
        glDeleteTextures(1, &name);
        dirty = false;
    }
    ULONG refs;
    UINT width, height, pitch;
    D3DFORMAT format;
    bool backbuffer;
    LinuxTexture *owner;
    bool dirty;
    std::vector<BYTE> pixels;
    std::vector<BYTE> lockedPixels;
};

class LinuxTexture : public IDirect3DTexture8
{
  public:
    LinuxTexture(UINT width, UINT height, D3DFORMAT format)
        : refs(1), priority(0), glName(0), uploaded(false)
    { surface = new LinuxSurface(width, height, format, false, this); }
    ~LinuxTexture()
    {
        surface->owner = NULL; surface->Release();
        if (glName != 0) glDeleteTextures(1, &glName);
    }
    ULONG AddRef() { return ++refs; }
    ULONG Release() { ULONG value = --refs; if (value == 0) delete this; return value; }
    DWORD SetPriority(DWORD value) { DWORD old = priority; priority = value; return old; }
    void PreLoad() { Upload(); }
    HRESULT GetLevelDesc(UINT level, D3DSURFACE_DESC *description)
    { return level == 0 ? surface->GetDesc(description) : E_INVALIDARG; }
    HRESULT GetSurfaceLevel(UINT level, IDirect3DSurface8 **result)
    {
        if (level != 0 || result == NULL) return E_INVALIDARG;
        surface->AddRef(); *result = surface; return S_OK;
    }
    HRESULT LockRect(UINT level, D3DLOCKED_RECT *locked, const RECT *rect, DWORD flags)
    { return level == 0 ? surface->LockRect(locked, rect, flags) : E_INVALIDARG; }
    HRESULT UnlockRect(UINT level)
    { if (level != 0) return E_INVALIDARG; uploaded = false; return surface->UnlockRect(); }
    void Upload()
    {
        if (uploaded && !surface->dirty) return;
        if (glName == 0) glGenTextures(1, &glName);
        glBindTexture(GL_TEXTURE_2D, glName);
        std::vector<BYTE> rgba(surface->width * surface->height * 4);
        UINT bytes = BytesPerPixel(surface->format);
        for (UINT y = 0; y < surface->height; ++y)
            for (UINT x = 0; x < surface->width; ++x)
                DecodePixel(&surface->pixels[y * surface->pitch + x * bytes], surface->format,
                            &rgba[(y * surface->width + x) * 4]);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, surface->width, surface->height, 0,
                     GL_RGBA, GL_UNSIGNED_BYTE, rgba.empty() ? NULL : &rgba[0]);
        uploaded = true; surface->dirty = false;
    }
    ULONG refs;
    DWORD priority;
    GLuint glName;
    bool uploaded;
    LinuxSurface *surface;
};

class LinuxVertexBuffer : public IDirect3DVertexBuffer8
{
  public:
    explicit LinuxVertexBuffer(UINT size) : refs(1), bytes(size) {}
    ULONG AddRef() { return ++refs; }
    ULONG Release() { ULONG value = --refs; if (value == 0) delete this; return value; }
    HRESULT Lock(UINT offset, UINT size, BYTE **data, DWORD)
    {
        if (data == NULL || offset > bytes.size()) return E_INVALIDARG;
        if (size == 0) size = static_cast<UINT>(bytes.size() - offset);
        if (offset + size > bytes.size()) return E_INVALIDARG;
        *data = bytes.empty() ? NULL : &bytes[offset]; return S_OK;
    }
    HRESULT Unlock() { return S_OK; }
    ULONG refs;
    std::vector<BYTE> bytes;
};

GLenum PrimitiveMode(D3DPRIMITIVETYPE type)
{
    switch (type)
    {
    case D3DPT_POINTLIST: return GL_POINTS;
    case D3DPT_LINELIST: return GL_LINES;
    case D3DPT_LINESTRIP: return GL_LINE_STRIP;
    case D3DPT_TRIANGLESTRIP: return GL_TRIANGLE_STRIP;
    case D3DPT_TRIANGLEFAN: return GL_TRIANGLE_FAN;
    default: return GL_TRIANGLES;
    }
}

UINT VertexCount(D3DPRIMITIVETYPE type, UINT primitiveCount)
{
    if (type == D3DPT_POINTLIST) return primitiveCount;
    if (type == D3DPT_LINELIST) return primitiveCount * 2;
    if (type == D3DPT_LINESTRIP) return primitiveCount + 1;
    if (type == D3DPT_TRIANGLELIST) return primitiveCount * 3;
    return primitiveCount + 2;
}

GLenum CompareFunction(DWORD function)
{
    switch (function)
    {
    case D3DCMP_NEVER: return GL_NEVER;
    case D3DCMP_LESS: return GL_LESS;
    case D3DCMP_EQUAL: return GL_EQUAL;
    case D3DCMP_LESSEQUAL: return GL_LEQUAL;
    case D3DCMP_GREATER: return GL_GREATER;
    case D3DCMP_NOTEQUAL: return GL_NOTEQUAL;
    case D3DCMP_GREATEREQUAL: return GL_GEQUAL;
    default: return GL_ALWAYS;
    }
}

GLenum BlendFunction(DWORD function)
{
    switch (function)
    {
    case D3DBLEND_ZERO: return GL_ZERO;
    case D3DBLEND_ONE: return GL_ONE;
    case D3DBLEND_SRCCOLOR: return GL_SRC_COLOR;
    case D3DBLEND_INVSRCCOLOR: return GL_ONE_MINUS_SRC_COLOR;
    case D3DBLEND_SRCALPHA: return GL_SRC_ALPHA;
    case D3DBLEND_INVSRCALPHA: return GL_ONE_MINUS_SRC_ALPHA;
    case D3DBLEND_DESTALPHA: return GL_DST_ALPHA;
    case D3DBLEND_INVDESTALPHA: return GL_ONE_MINUS_DST_ALPHA;
    case D3DBLEND_DESTCOLOR: return GL_DST_COLOR;
    case D3DBLEND_INVDESTCOLOR: return GL_ONE_MINUS_DST_COLOR;
    case D3DBLEND_SRCALPHASAT: return GL_SRC_ALPHA_SATURATE;
    default: return GL_ONE;
    }
}

bool TextureOperationUsesTexture(DWORD operation, DWORD argument1, DWORD argument2)
{
    if (operation == D3DTOP_DISABLE) return false;
    if (operation == D3DTOP_SELECTARG1)
        return (argument1 & D3DTA_SELECTMASK) == D3DTA_TEXTURE;
    return (argument1 & D3DTA_SELECTMASK) == D3DTA_TEXTURE ||
           (argument2 & D3DTA_SELECTMASK) == D3DTA_TEXTURE;
}

// GLES2 shader source selector mirroring TextureArgumentSource's mapping
// (texture / TFACTOR constant / vertex color).
int TextureSourceIndex(DWORD argument)
{
    switch (argument & D3DTA_SELECTMASK)
    {
    case D3DTA_TEXTURE: return TH095_TEX_SOURCE_TEXTURE;
    case D3DTA_TFACTOR: return TH095_TEX_SOURCE_TFACTOR;
    default: return TH095_TEX_SOURCE_PRIMARY;
    }
}

// Combine-mode half of the old ConfigureTextureComponent: SELECTARG1 reads as
// replace, every other operation (the game only uses MODULATE) as modulate.
int TextureCombineMode(DWORD operation)
{
    return operation == D3DTOP_SELECTARG1 ? TH095_COMBINE_REPLACE : TH095_COMBINE_MODULATE;
}

class LinuxDevice : public IDirect3DDevice8
{
  public:
    LinuxDevice(SDL_Window *window_, const D3DPRESENT_PARAMETERS &parameters)
        : refs(1), window(window_), context(NULL), backbuffer(NULL), texture(NULL), vertexBuffer(NULL),
          fvf(0), streamStride(0), renderFramebuffer(0), renderColorTexture(0), renderDepthBuffer(0),
          framebufferReady(false), presentCount(0)
    {
        memset(renderStates, 0, sizeof(renderStates)); memset(textureStates, 0, sizeof(textureStates));
        Identity(&world); Identity(&view); Identity(&projection); Identity(&textureTransform);
        context = SDL_GL_CreateContext(window);
        if (context == NULL) return;
        SDL_GL_MakeCurrent(window, context);
        // Fog coordinates are computed on the CPU (TransformPosition) and fed
        // to the shader; GLES2 has no glFogCoordf entry point.
        SDL_GL_SetSwapInterval(parameters.FullScreen_PresentationInterval == D3DPRESENT_INTERVAL_IMMEDIATE ? 0 : 1);
        framebufferReady = ResetInternal(parameters);
        renderStates[D3DRS_TEXTUREFACTOR] = 0xffffffffu;
        renderStates[D3DRS_SRCBLEND] = D3DBLEND_SRCALPHA;
        renderStates[D3DRS_DESTBLEND] = D3DBLEND_INVSRCALPHA;
        renderStates[D3DRS_ZWRITEENABLE] = TRUE;
        renderStates[D3DRS_ZFUNC] = D3DCMP_LESSEQUAL; renderStates[D3DRS_ALPHAFUNC] = D3DCMP_ALWAYS;
        textureStates[D3DTSS_COLOROP] = D3DTOP_MODULATE;
        textureStates[D3DTSS_COLORARG1] = D3DTA_TEXTURE; textureStates[D3DTSS_COLORARG2] = D3DTA_DIFFUSE;
        textureStates[D3DTSS_ALPHAOP] = D3DTOP_MODULATE;
        textureStates[D3DTSS_ALPHAARG1] = D3DTA_TEXTURE; textureStates[D3DTSS_ALPHAARG2] = D3DTA_DIFFUSE;
        textureStates[D3DTSS_ADDRESSU] = D3DTADDRESS_WRAP; textureStates[D3DTSS_ADDRESSV] = D3DTADDRESS_WRAP;
        textureStates[D3DTSS_MINFILTER] = D3DTEXF_POINT; textureStates[D3DTSS_MAGFILTER] = D3DTEXF_POINT;
        glDisable(GL_CULL_FACE);
    }
    ~LinuxDevice()
    {
        if (context != NULL) SDL_GL_MakeCurrent(window, context);
        if (texture != NULL) texture->Release();
        if (vertexBuffer != NULL) vertexBuffer->Release();
        if (backbuffer != NULL) backbuffer->Release();
        DestroyRenderTarget();
        if (context != NULL) SDL_GL_DeleteContext(context);
    }
    bool Ready() const { return context != NULL && backbuffer != NULL && framebufferReady; }
    ULONG AddRef() { return ++refs; }
    ULONG Release() { ULONG value = --refs; if (value == 0) delete this; return value; }
    HRESULT TestCooperativeLevel() { return S_OK; }
    HRESULT Reset(D3DPRESENT_PARAMETERS *parameters)
    {
        if (parameters == NULL) return E_INVALIDARG;
        framebufferReady = ResetInternal(*parameters);
        return framebufferReady ? S_OK : E_FAIL;
    }
    HRESULT Present(const RECT *, const RECT *, HWND, const RGNDATA *)
    {
        backbuffer->FlushBackbuffer();
        presentCount++;

        int drawableWidth, drawableHeight;
        SDL_GL_GetDrawableSize(window, &drawableWidth, &drawableHeight);
        g_framebufferApi.bindFramebuffer(GL_FRAMEBUFFER, 0);
        glViewport(0, 0, drawableWidth, drawableHeight);

        // GLES2: default framebuffer is the only draw target (no glDrawBuffer);
        // the shader quad performs the legacy glTexEnv GL_REPLACE blit.
        Th095DrawScreenQuad(renderColorTexture, static_cast<float>(drawableWidth),
                            static_cast<float>(drawableHeight), true);

        glFlush();
        SDL_GL_SwapWindow(window);

        g_framebufferApi.bindFramebuffer(GL_FRAMEBUFFER, renderFramebuffer);
        glViewport(0, 0, backbuffer->width, backbuffer->height);
        return S_OK;
    }
    HRESULT GetBackBuffer(UINT index, D3DBACKBUFFER_TYPE, IDirect3DSurface8 **result)
    {
        if (index != 0 || result == NULL || backbuffer == NULL) return E_INVALIDARG;
        backbuffer->AddRef(); *result = backbuffer; return S_OK;
    }
    HRESULT CreateTexture(UINT width, UINT height, UINT, DWORD, D3DFORMAT format, D3DPOOL,
                          IDirect3DTexture8 **result)
    {
        if (result == NULL || width == 0 || height == 0) return E_INVALIDARG;
        if (format == D3DFMT_UNKNOWN) format = D3DFMT_A8R8G8B8;
        *result = new(std::nothrow) LinuxTexture(width, height, format);
        return *result != NULL ? S_OK : E_OUTOFMEMORY;
    }
    HRESULT CreateVertexBuffer(UINT size, DWORD, DWORD, D3DPOOL, IDirect3DVertexBuffer8 **result)
    {
        if (result == NULL) return E_INVALIDARG;
        *result = new(std::nothrow) LinuxVertexBuffer(size); return *result != NULL ? S_OK : E_OUTOFMEMORY;
    }
    HRESULT CreateRenderTarget(UINT width, UINT height, D3DFORMAT format, D3DMULTISAMPLE_TYPE, BOOL,
                               IDirect3DSurface8 **result)
    { return CreateSurface(width, height, format, result); }
    HRESULT CreateImageSurface(UINT width, UINT height, D3DFORMAT format, IDirect3DSurface8 **result)
    { return CreateSurface(width, height, format, result); }
    HRESULT CopyRects(IDirect3DSurface8 *sourceRaw, const RECT *sourceRects, UINT count,
                      IDirect3DSurface8 *destinationRaw, const POINT *destinationPoints)
    {
        LinuxSurfaceAccess source, destination;
        if (!th08_linux_surface_access(sourceRaw, &source, true) ||
            !th08_linux_surface_access(destinationRaw, &destination, false)) return E_INVALIDARG;
        if (source.format != destination.format) return E_NOTIMPL;
        if (count == 0) count = 1;
        UINT bytes = BytesPerPixel(source.format);
        for (UINT index = 0; index < count; ++index)
        {
            RECT rect;
            if (sourceRects != NULL) rect = sourceRects[index];
            else { rect.left = 0; rect.top = 0; rect.right = source.width; rect.bottom = source.height; }
            POINT point; point.x = destinationPoints != NULL ? destinationPoints[index].x : 0;
            point.y = destinationPoints != NULL ? destinationPoints[index].y : 0;
            UINT copyWidth = rect.right > rect.left ? rect.right - rect.left : 0;
            UINT copyHeight = rect.bottom > rect.top ? rect.bottom - rect.top : 0;
            if (point.x < 0 || point.y < 0 || rect.left < 0 || rect.top < 0) continue;
            if (static_cast<UINT>(point.x) + copyWidth > destination.width) copyWidth = destination.width - point.x;
            if (static_cast<UINT>(point.y) + copyHeight > destination.height) copyHeight = destination.height - point.y;
            for (UINT y = 0; y < copyHeight; ++y)
                memcpy(destination.pixels + (point.y + y) * destination.pitch + point.x * bytes,
                       source.pixels + (rect.top + y) * source.pitch + rect.left * bytes, copyWidth * bytes);
        }
        th08_linux_surface_changed(destinationRaw); return S_OK;
    }
    HRESULT BeginScene()
    {
        return S_OK;
    }
    HRESULT EndScene() { return S_OK; }
    HRESULT Clear(DWORD, const D3DRECT *, DWORD flags, D3DCOLOR color, float depth, DWORD)
    {
        if ((flags & D3DCLEAR_TARGET) && getenv("TH08_LINUX_RENDER_TRACE") != NULL)
        {
            FILE *trace = fopen("modern-render.txt", "ab");
            if (trace != NULL)
            {
                fprintf(trace,
                        "frame=%lu flags=%08lx color=%08lx viewport=%lu,%lu,%lu,%lu caller=%p\n",
                        presentCount, static_cast<unsigned long>(flags), static_cast<unsigned long>(color),
                        static_cast<unsigned long>(viewport.X), static_cast<unsigned long>(viewport.Y),
                        static_cast<unsigned long>(viewport.Width), static_cast<unsigned long>(viewport.Height),
                        __builtin_return_address(0));
                fclose(trace);
            }
        }

        GLbitfield mask = 0;
        if (flags & D3DCLEAR_TARGET)
        {
            glClearColor(((color >> 16) & 255) / 255.0f, ((color >> 8) & 255) / 255.0f,
                         (color & 255) / 255.0f, ((color >> 24) & 255) / 255.0f);
            mask |= GL_COLOR_BUFFER_BIT;
        }
        if (flags & D3DCLEAR_ZBUFFER) { glClearDepthf(depth); mask |= GL_DEPTH_BUFFER_BIT; }
        if (flags & D3DCLEAR_STENCIL) mask |= GL_STENCIL_BUFFER_BIT;
        const int targetWidth = backbuffer != NULL ? backbuffer->width : viewport.Width;
        const int targetHeight = backbuffer != NULL ? backbuffer->height : viewport.Height;
        const int left = static_cast<int>(viewport.X);
        const int bottom = targetHeight - static_cast<int>(viewport.Y + viewport.Height);
        const int width = static_cast<int>(viewport.Width);
        const int height = static_cast<int>(viewport.Height);
        glViewport(0, 0, targetWidth, targetHeight);
        glEnable(GL_SCISSOR_TEST);
        glScissor(left, bottom, width, height);
        if (flags & D3DCLEAR_ZBUFFER) glDepthMask(GL_TRUE);
        glClear(mask);
        if (flags & D3DCLEAR_ZBUFFER)
            glDepthMask(renderStates[D3DRS_ZWRITEENABLE] ? GL_TRUE : GL_FALSE);
        glDisable(GL_SCISSOR_TEST);
        return S_OK;
    }
    HRESULT SetTransform(D3DTRANSFORMSTATETYPE state, const D3DMATRIX *matrix)
    {
        if (matrix == NULL) return E_INVALIDARG;
        if (state == D3DTS_WORLD) world = *matrix;
        else if (state == D3DTS_VIEW) view = *matrix;
        else if (state == D3DTS_PROJECTION) projection = *matrix;
        else if (state == D3DTS_TEXTURE0) textureTransform = *matrix;
        return S_OK;
    }
    HRESULT SetViewport(const D3DVIEWPORT8 *value)
    { if (value == NULL) return E_INVALIDARG; viewport = *value; return S_OK; }
    HRESULT GetViewport(D3DVIEWPORT8 *value)
    { if (value == NULL) return E_INVALIDARG; *value = viewport; return S_OK; }
    HRESULT SetRenderState(D3DRENDERSTATETYPE state, DWORD value)
    { if (static_cast<UINT>(state) < 256) renderStates[state] = value; return S_OK; }
    HRESULT SetTexture(DWORD stage, IDirect3DTexture8 *value)
    {
        if (stage != 0) return S_OK;
        LinuxTexture *next = static_cast<LinuxTexture *>(value);
        if (next != NULL) next->AddRef();
        if (texture != NULL) texture->Release(); texture = next; return S_OK;
    }
    HRESULT SetTextureStageState(DWORD stage, D3DTEXTURESTAGESTATETYPE state, DWORD value)
    { if (stage == 0 && static_cast<UINT>(state) < 32) textureStates[state] = value; return S_OK; }
    HRESULT SetVertexShader(DWORD value) { fvf = value; return S_OK; }
    HRESULT SetStreamSource(UINT stream, IDirect3DVertexBuffer8 *value, UINT stride)
    {
        if (stream != 0) return E_INVALIDARG;
        LinuxVertexBuffer *next = static_cast<LinuxVertexBuffer *>(value);
        if (next != NULL) next->AddRef();
        if (vertexBuffer != NULL) vertexBuffer->Release();
        vertexBuffer = next; streamStride = stride; return S_OK;
    }
    HRESULT DrawPrimitive(D3DPRIMITIVETYPE type, UINT startVertex, UINT primitiveCount)
    {
        if (vertexBuffer == NULL || streamStride == 0) return E_FAIL;
        UINT offset = startVertex * streamStride, count = VertexCount(type, primitiveCount);
        if (offset + count * streamStride > vertexBuffer->bytes.size()) return E_INVALIDARG;
        return Draw(type, primitiveCount, &vertexBuffer->bytes[offset], streamStride);
    }
    HRESULT DrawPrimitiveUP(D3DPRIMITIVETYPE type, UINT primitiveCount, const void *vertices, UINT stride)
    { return vertices != NULL ? Draw(type, primitiveCount, static_cast<const BYTE *>(vertices), stride) : E_INVALIDARG; }
    HRESULT GetDeviceCaps(D3DCAPS8 *caps)
    {
        if (caps == NULL) return E_INVALIDARG;
        memset(caps, 0, sizeof(*caps)); caps->DeviceType = D3DDEVTYPE_HAL;
        caps->Caps2 = D3DCAPS2_CANRENDERWINDOWED;
        caps->PresentationIntervals = D3DPRESENT_INTERVAL_ONE | D3DPRESENT_INTERVAL_IMMEDIATE;
        caps->DevCaps = D3DDEVCAPS_HWTRANSFORMANDLIGHT | D3DDEVCAPS_HWRASTERIZATION |
                        D3DDEVCAPS_TEXTURESYSTEMMEMORY | D3DDEVCAPS_TEXTUREVIDEOMEMORY |
                        D3DDEVCAPS_TLVERTEXSYSTEMMEMORY | D3DDEVCAPS_TLVERTEXVIDEOMEMORY;
        caps->MaxTextureWidth = caps->MaxTextureHeight = 4096;
        caps->MaxTextureBlendStages = 1; caps->MaxSimultaneousTextures = 1;
        caps->MaxPrimitiveCount = 0x100000; caps->MaxStreams = 1; caps->MaxStreamStride = 256;
        caps->TextureOpCaps = D3DTEXOPCAPS_ADD | D3DTEXOPCAPS_MODULATE | D3DTEXOPCAPS_SELECTARG1;
        return S_OK;
    }
    HRESULT ResourceManagerDiscardBytes(DWORD) { return S_OK; }

  private:
    HRESULT CreateSurface(UINT width, UINT height, D3DFORMAT format, IDirect3DSurface8 **result)
    {
        if (result == NULL || width == 0 || height == 0) return E_INVALIDARG;
        if (format == D3DFMT_UNKNOWN) format = D3DFMT_A8R8G8B8;
        *result = new(std::nothrow) LinuxSurface(width, height, format, false, NULL);
        return *result != NULL ? S_OK : E_OUTOFMEMORY;
    }
    void DestroyRenderTarget()
    {
        if (renderDepthBuffer != 0 && g_framebufferApi.deleteRenderbuffers != NULL)
            g_framebufferApi.deleteRenderbuffers(1, &renderDepthBuffer);
        if (renderFramebuffer != 0 && g_framebufferApi.deleteFramebuffers != NULL)
            g_framebufferApi.deleteFramebuffers(1, &renderFramebuffer);
        if (renderColorTexture != 0)
            glDeleteTextures(1, &renderColorTexture);
        renderDepthBuffer = renderFramebuffer = renderColorTexture = 0;
    }
    bool CreateRenderTarget(UINT width, UINT height)
    {
        if (!g_framebufferApi.Initialize())
        {
            fprintf(stderr, "th08-modern: OpenGL framebuffer objects are unavailable\n");
            return false;
        }

        glGenTextures(1, &renderColorTexture);
        glBindTexture(GL_TEXTURE_2D, renderColorTexture);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);

        g_framebufferApi.genRenderbuffers(1, &renderDepthBuffer);
        g_framebufferApi.bindRenderbuffer(GL_RENDERBUFFER, renderDepthBuffer);
        // The24-bit depth component enum is ES3-only: the ES2 core header
        // (and the NDK GLES2/gl2.h) does not define it, and ES2 renderbuffer
        // storage accepts the16-bit depth format universally. This target is
        // a 2D game whose z values span the full 0..1 range in quads, so16
        // bits of depth is plenty (CI run #81 failed to compile the ES3
        // spelling here).
        g_framebufferApi.renderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT16, width, height);

        g_framebufferApi.genFramebuffers(1, &renderFramebuffer);
        g_framebufferApi.bindFramebuffer(GL_FRAMEBUFFER, renderFramebuffer);
        g_framebufferApi.framebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0,
                                              GL_TEXTURE_2D, renderColorTexture, 0);
        g_framebufferApi.framebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT,
                                                 GL_RENDERBUFFER, renderDepthBuffer);
        // GLES2 FBOs always render to COLOR_ATTACHMENT0; no draw/read buffer
        // selection exists.
        GLenum status = g_framebufferApi.checkFramebufferStatus(GL_FRAMEBUFFER);
        if (status != GL_FRAMEBUFFER_COMPLETE)
        {
            fprintf(stderr, "th08-modern: unable to create OpenGL framebuffer (status 0x%04x)\n",
                    static_cast<unsigned int>(status));
            DestroyRenderTarget();
            return false;
        }
        return true;
    }
    bool ResetInternal(const D3DPRESENT_PARAMETERS &parameters)
    {
        UINT width = parameters.BackBufferWidth != 0 ? parameters.BackBufferWidth : 640;
        UINT height = parameters.BackBufferHeight != 0 ? parameters.BackBufferHeight : 480;
        D3DFORMAT format = parameters.BackBufferFormat;
        if (format == D3DFMT_UNKNOWN) format = D3DFMT_X8R8G8B8;
        DestroyRenderTarget();
        if (backbuffer != NULL) backbuffer->Release();
        backbuffer = new LinuxSurface(width, height, format, true, NULL);
        if (backbuffer == NULL || !CreateRenderTarget(width, height)) return false;
        viewport.X = viewport.Y = 0; viewport.Width = width; viewport.Height = height;
        viewport.MinZ = 0.0f; viewport.MaxZ = 1.0f;
        glViewport(0, 0, width, height);
        glClearColor(0.0f, 0.0f, 0.0f, 1.0f);
        glClearDepthf(1.0f);
        glDepthMask(GL_TRUE);
        glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
        return true;
    }
    void TransformPosition(const float *position, bool transformed, float *xOut, float *yOut,
                           float *zOut, float *fogCoordinateOut)
    {
        if (transformed)
        {
            // D3D8 pre-transformed vertices use integer pixel centers, while
            // OpenGL samples at half-integer centers.
            *xOut = position[0] + 0.5f; *yOut = position[1] + 0.5f; *zOut = position[2];
            *fogCoordinateOut = 0.0f;
            return;
        }
        float vector[4] = {position[0], position[1], position[2], 1.0f};
        const D3DMATRIX *matrices[3] = {&world, &view, &projection};
        for (int index = 0; index < 3; ++index)
        {
            const D3DMATRIX &m = *matrices[index]; float next[4];
            next[0] = vector[0] * m._11 + vector[1] * m._21 + vector[2] * m._31 + vector[3] * m._41;
            next[1] = vector[0] * m._12 + vector[1] * m._22 + vector[2] * m._32 + vector[3] * m._42;
            next[2] = vector[0] * m._13 + vector[1] * m._23 + vector[2] * m._33 + vector[3] * m._43;
            next[3] = vector[0] * m._14 + vector[1] * m._24 + vector[2] * m._34 + vector[3] * m._44;
            memcpy(vector, next, sizeof(vector));
            if (index == 1)
                *fogCoordinateOut = fabsf(vector[2]);
        }
        float reciprocal = fabsf(vector[3]) > 1.0e-8f ? 1.0f / vector[3] : 1.0f;
        *xOut = viewport.X + (vector[0] * reciprocal + 1.0f) * viewport.Width * 0.5f;
        *yOut = viewport.Y + (1.0f - vector[1] * reciprocal) * viewport.Height * 0.5f;
        *zOut = viewport.MinZ + vector[2] * reciprocal * (viewport.MaxZ - viewport.MinZ);
    }
    void PrepareState()
    {
        const UINT width = backbuffer != NULL ? backbuffer->width : viewport.Width;
        const UINT height = backbuffer != NULL ? backbuffer->height : viewport.Height;
        const int drawableWidth = width;
        const int drawableHeight = height;
        glEnable(GL_SCISSOR_TEST);
        glScissor(static_cast<int>(viewport.X * drawableWidth / width),
                  drawableHeight - static_cast<int>((viewport.Y + viewport.Height) * drawableHeight / height),
                  static_cast<int>(viewport.Width * drawableWidth / width),
                  static_cast<int>(viewport.Height * drawableHeight / height));
        // The pixel-space ortho matrix, texture combiners, alpha test and fog
        // are shader state now (GLES2 has no fixed-function equivalents);
        // blend/depth/scissor remain core ES2 state exactly as before.
        if (renderStates[D3DRS_ALPHABLENDENABLE])
        { glEnable(GL_BLEND); glBlendFunc(BlendFunction(renderStates[D3DRS_SRCBLEND]), BlendFunction(renderStates[D3DRS_DESTBLEND])); }
        else glDisable(GL_BLEND);
        if (renderStates[D3DRS_ZENABLE]) { glEnable(GL_DEPTH_TEST); glDepthFunc(CompareFunction(renderStates[D3DRS_ZFUNC])); }
        else glDisable(GL_DEPTH_TEST);
        glDepthMask(renderStates[D3DRS_ZWRITEENABLE] ? GL_TRUE : GL_FALSE);
        if (!Th095InitializePipeline()) return;
        float mvp[16];
        Th095OrthoMatrix(0.0f, static_cast<float>(width), static_cast<float>(height), 0.0f, mvp);
        glUseProgram(g_gles.program);
        glUniformMatrix4fv(g_gles.uMvp, 1, GL_FALSE, mvp);
        glUniform1i(g_gles.uTex, 0);
        glUniform1i(g_gles.uAlphaTest,
                    renderStates[D3DRS_ALPHATESTENABLE] ? 1 : 0);
        glUniform1i(g_gles.uAlphaFunc,
                    static_cast<GLint>(renderStates[D3DRS_ALPHAFUNC]));
        glUniform1f(g_gles.uAlphaRef,
                    (renderStates[D3DRS_ALPHAREF] & 255) / 255.0f);
        const bool fogEnabled = renderStates[D3DRS_FOGENABLE] &&
            renderStates[D3DRS_FOGVERTEXMODE] == D3DFOG_LINEAR;
        glUniform1i(g_gles.uFogEnable, fogEnabled ? 1 : 0);
        if (fogEnabled)
        {
            const DWORD color = renderStates[D3DRS_FOGCOLOR];
            const GLfloat fogColor[4] = {
                ((color >> 16) & 255) / 255.0f,
                ((color >> 8) & 255) / 255.0f,
                (color & 255) / 255.0f,
                1.0f
            };
            GLfloat fogStart, fogEnd;
            memcpy(&fogStart, &renderStates[D3DRS_FOGSTART], sizeof(fogStart));
            memcpy(&fogEnd, &renderStates[D3DRS_FOGEND], sizeof(fogEnd));
            glUniform4fv(g_gles.uFogColor, 1, fogColor);
            glUniform1f(g_gles.uFogStart, fogStart);
            glUniform1f(g_gles.uFogEnd, fogEnd);
        }
        const bool colorUsesTexture = TextureOperationUsesTexture(
            textureStates[D3DTSS_COLOROP], textureStates[D3DTSS_COLORARG1],
            textureStates[D3DTSS_COLORARG2]);
        const bool alphaUsesTexture = TextureOperationUsesTexture(
            textureStates[D3DTSS_ALPHAOP], textureStates[D3DTSS_ALPHAARG1],
            textureStates[D3DTSS_ALPHAARG2]);
        if (texture != NULL && (colorUsesTexture || alphaUsesTexture))
        {
            texture->Upload();
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, texture->glName);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, textureStates[D3DTSS_MINFILTER] == D3DTEXF_LINEAR ? GL_LINEAR : GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, textureStates[D3DTSS_MAGFILTER] == D3DTEXF_LINEAR ? GL_LINEAR : GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, textureStates[D3DTSS_ADDRESSU] == D3DTADDRESS_CLAMP ? GL_CLAMP_TO_EDGE : GL_REPEAT);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, textureStates[D3DTSS_ADDRESSV] == D3DTADDRESS_CLAMP ? GL_CLAMP_TO_EDGE : GL_REPEAT);
            glUniform1i(g_gles.uUseTex, 1);
            glUniform1i(g_gles.uRgbMode, TextureCombineMode(textureStates[D3DTSS_COLOROP]));
            glUniform1i(g_gles.uAlphaMode, TextureCombineMode(textureStates[D3DTSS_ALPHAOP]));
            glUniform1i(g_gles.uRgbSrc0, TextureSourceIndex(textureStates[D3DTSS_COLORARG1]));
            glUniform1i(g_gles.uRgbSrc1, TextureSourceIndex(textureStates[D3DTSS_COLORARG2]));
            glUniform1i(g_gles.uAlphaSrc0, TextureSourceIndex(textureStates[D3DTSS_ALPHAARG1]));
            glUniform1i(g_gles.uAlphaSrc1, TextureSourceIndex(textureStates[D3DTSS_ALPHAARG2]));
            const DWORD factor = renderStates[D3DRS_TEXTUREFACTOR];
            const GLfloat constantColor[4] = {
                ((factor >> 16) & 255) / 255.0f,
                ((factor >> 8) & 255) / 255.0f,
                (factor & 255) / 255.0f,
                ((factor >> 24) & 255) / 255.0f
            };
            glUniform4fv(g_gles.uEnvColor, 1, constantColor);
        }
        else
        {
            glUniform1i(g_gles.uUseTex, 0);
            glUniform1i(g_gles.uRgbMode, TH095_COMBINE_DISABLE);
            glUniform1i(g_gles.uAlphaMode, TH095_COMBINE_DISABLE);
        }
    }
    D3DCOLOR EffectiveColor(D3DCOLOR diffuse)
    {
        if (texture != NULL &&
            (TextureOperationUsesTexture(textureStates[D3DTSS_COLOROP],
                                         textureStates[D3DTSS_COLORARG1],
                                         textureStates[D3DTSS_COLORARG2]) ||
             TextureOperationUsesTexture(textureStates[D3DTSS_ALPHAOP],
                                         textureStates[D3DTSS_ALPHAARG1],
                                         textureStates[D3DTSS_ALPHAARG2])))
            return diffuse;
        DWORD factor = renderStates[D3DRS_TEXTUREFACTOR];
        DWORD colorOp = textureStates[D3DTSS_COLOROP], alphaOp = textureStates[D3DTSS_ALPHAOP];
        DWORD colorArg1 = textureStates[D3DTSS_COLORARG1] & D3DTA_SELECTMASK;
        DWORD colorArg2 = textureStates[D3DTSS_COLORARG2] & D3DTA_SELECTMASK;
        DWORD alphaArg1 = textureStates[D3DTSS_ALPHAARG1] & D3DTA_SELECTMASK;
        DWORD alphaArg2 = textureStates[D3DTSS_ALPHAARG2] & D3DTA_SELECTMASK;
        DWORD modifier = colorArg2 == D3DTA_TFACTOR ? factor : diffuse;
        DWORD alphaModifier = alphaArg2 == D3DTA_TFACTOR ? factor : diffuse;
        DWORD rgb = modifier & 0x00ffffffu, alpha = alphaModifier & 0xff000000u;
        if (colorOp == D3DTOP_SELECTARG1 && colorArg1 == D3DTA_TEXTURE) rgb = 0x00ffffffu;
        else if (colorOp == D3DTOP_SELECTARG1 && colorArg1 == D3DTA_DIFFUSE) rgb = diffuse & 0x00ffffffu;
        if (alphaOp == D3DTOP_SELECTARG1 && alphaArg1 == D3DTA_TEXTURE) alpha = 0xff000000u;
        else if (alphaOp == D3DTOP_SELECTARG1 && alphaArg1 == D3DTA_DIFFUSE) alpha = diffuse & 0xff000000u;
        return alpha | rgb;
    }
    HRESULT Draw(D3DPRIMITIVETYPE type, UINT primitiveCount, const BYTE *data, UINT stride)
    {
        UINT count = VertexCount(type, primitiveCount);
        bool transformed = (fvf & D3DFVF_POSITION_MASK) == D3DFVF_XYZRHW;
        UINT offset = transformed ? 16 : 12;
        if (fvf & D3DFVF_NORMAL) offset += 12;
        if (fvf & D3DFVF_PSIZE) offset += 4;
        bool hasDiffuse = (fvf & D3DFVF_DIFFUSE) != 0; UINT colorOffset = offset;
        if (hasDiffuse) offset += 4;
        if (fvf & D3DFVF_SPECULAR) offset += 4;
        bool hasTexture = (fvf & D3DFVF_TEXCOUNT_MASK) != 0; UINT textureOffset = offset;
        PrepareState();
        if (!g_gles.ready) return E_FAIL;
        std::vector<GlesVertex> vertices(count);
        for (UINT index = 0; index < count; ++index)
        {
            const BYTE *vertex = data + index * stride; float x, y, z, fogCoordinate;
            TransformPosition(reinterpret_cast<const float *>(vertex), transformed, &x, &y, &z,
                              &fogCoordinate);
            D3DCOLOR color = hasDiffuse ? *reinterpret_cast<const D3DCOLOR *>(vertex + colorOffset) : 0xffffffffu;
            color = EffectiveColor(color);
            GlesVertex &out = vertices[index];
            out.x = x;
            out.y = y;
            out.z = 1.0f - 2.0f * z;
            out.r = ((color >> 16) & 255) / 255.0f;
            out.g = ((color >> 8) & 255) / 255.0f;
            out.b = (color & 255) / 255.0f;
            out.a = ((color >> 24) & 255) / 255.0f;
            out.u = 0.0f;
            out.v = 0.0f;
            if (hasTexture)
            {
                const float *uv = reinterpret_cast<const float *>(vertex + textureOffset);
                float u = uv[0], v = uv[1];
                if (!transformed)
                {
                    u = uv[0] * textureTransform._11 + uv[1] * textureTransform._21 + textureTransform._31;
                    v = uv[0] * textureTransform._12 + uv[1] * textureTransform._22 + textureTransform._32;
                }
                out.u = u;
                out.v = v;
            }
            out.fog = fogCoordinate;
        }
        glBindBuffer(GL_ARRAY_BUFFER, g_gles.vbo);
        glBufferData(GL_ARRAY_BUFFER,
                     static_cast<GLsizeiptr>(vertices.size() * sizeof(GlesVertex)),
                     &vertices[0], GL_STREAM_DRAW);
        glVertexAttribPointer(g_gles.aPos, 3, GL_FLOAT, GL_FALSE, sizeof(GlesVertex),
                              reinterpret_cast<const void *>(0));
        glVertexAttribPointer(g_gles.aColor, 4, GL_FLOAT, GL_FALSE, sizeof(GlesVertex),
                              reinterpret_cast<const void *>(3 * sizeof(float)));
        glVertexAttribPointer(g_gles.aUv, 2, GL_FLOAT, GL_FALSE, sizeof(GlesVertex),
                              reinterpret_cast<const void *>(7 * sizeof(float)));
        glVertexAttribPointer(g_gles.aFog, 1, GL_FLOAT, GL_FALSE, sizeof(GlesVertex),
                              reinterpret_cast<const void *>(9 * sizeof(float)));
        glEnableVertexAttribArray(g_gles.aPos);
        glEnableVertexAttribArray(g_gles.aColor);
        glEnableVertexAttribArray(g_gles.aUv);
        glEnableVertexAttribArray(g_gles.aFog);
        glDrawArrays(PrimitiveMode(type), 0, static_cast<GLsizei>(count));
        glBindBuffer(GL_ARRAY_BUFFER, 0);
        return S_OK;
    }
    ULONG refs;
    SDL_Window *window;
    SDL_GLContext context;
    LinuxSurface *backbuffer;
    LinuxTexture *texture;
    LinuxVertexBuffer *vertexBuffer;
    DWORD fvf;
    UINT streamStride;
    GLuint renderFramebuffer, renderColorTexture, renderDepthBuffer;
    bool framebufferReady;
    unsigned long presentCount;
    DWORD renderStates[256], textureStates[32];
    D3DMATRIX world, view, projection, textureTransform;
    D3DVIEWPORT8 viewport;
};

class LinuxDirect3D : public IDirect3D8
{
  public:
    LinuxDirect3D() : refs(1) {}
    ULONG AddRef() { return ++refs; }
    ULONG Release() { ULONG value = --refs; if (value == 0) delete this; return value; }
    HRESULT GetAdapterDisplayMode(UINT, D3DDISPLAYMODE *mode)
    {
        if (mode == NULL) return E_INVALIDARG;
        mode->Width = 640; mode->Height = 480; mode->RefreshRate = 60; mode->Format = D3DFMT_X8R8G8B8; return S_OK;
    }
    HRESULT CheckDeviceFormat(UINT, D3DDEVTYPE, D3DFORMAT, DWORD, D3DRESOURCETYPE, D3DFORMAT) { return S_OK; }
    HRESULT CreateDevice(UINT, D3DDEVTYPE, HWND window, DWORD behaviorFlags, D3DPRESENT_PARAMETERS *parameters,
                         IDirect3DDevice8 **result)
    {
        if (window == NULL || parameters == NULL || result == NULL) return E_INVALIDARG;
        LinuxDevice *device = new(std::nothrow) LinuxDevice(reinterpret_cast<SDL_Window *>(window), *parameters);
        if (device == NULL) return E_OUTOFMEMORY;
        if (!device->Ready()) { delete device; *result = NULL; return E_FAIL; }
        // Android port: the i386 x87 control-word hunk of d3d8.patch (match
        // the Win32 single-precision FPU oracle) is x86-only and has no
        // equivalent on ARM; behaviorFlags is kept for interface parity.
        (void)behaviorFlags;
        *result = device; return S_OK;
    }
  private: ULONG refs;
};
} // namespace

bool th08_linux_surface_access(IDirect3DSurface8 *surfaceRaw, LinuxSurfaceAccess *access, bool readBackbuffer)
{
    if (surfaceRaw == NULL || access == NULL) return false;
    LinuxSurface *surface = static_cast<LinuxSurface *>(surfaceRaw);
    if (surface->backbuffer || readBackbuffer) surface->ReadBackbuffer();
    access->pixels = surface->pixels.empty() ? NULL : &surface->pixels[0];
    access->width = surface->width; access->height = surface->height;
    access->pitch = surface->pitch; access->format = surface->format; return true;
}

void th08_linux_surface_changed(IDirect3DSurface8 *surfaceRaw)
{
    if (surfaceRaw == NULL) return;
    LinuxSurface *surface = static_cast<LinuxSurface *>(surfaceRaw);
    surface->dirty = true;
    if (surface->owner != NULL) surface->owner->uploaded = false;
    surface->FlushBackbuffer();
}

extern "C" IDirect3D8 *Direct3DCreate8(UINT sdkVersion)
{ return sdkVersion == D3D_SDK_VERSION ? new(std::nothrow) LinuxDirect3D() : NULL; }
