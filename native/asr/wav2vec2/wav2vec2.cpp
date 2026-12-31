/**
 * wav2vec2.cpp — Library implementation
 *
 * Implements the public C API declared in wav2vec2.h.
 * CTC inference for any Wav2Vec2ForCTC model loaded from GGUF.
 *
 * Architecture (do_stable_layer_norm = true):
 *   CNN feature extractor (GroupNorm or LayerNorm + GELU)
 *   → Feature projection: LayerNorm(C_in) → Linear(C_in → H)
 *   → Positional conv: grouped Conv1d + GELU, residual
 *   → L × Transformer layer (pre-norm MHA + FFN)
 *   → Global LayerNorm(H)   ← applied after all transformer layers
 *   → LM head: Linear(H → vocab_size)
 *   → CTC greedy decode
 *
 * SIMD dispatch:
 *   ARM NEON  (Apple Silicon, Cortex-A)
 *   AVX2      (x86-64 with FMA)
 *   VSX       (POWER8+)
 *   scalar    (fallback)
 */

#include "wav2vec2.h"

#include <cassert>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <algorithm>
#include <chrono>
#include <string>
#include <unordered_map>
#include <vector>

#include "ggml.h"
#include "ggml-alloc.h"
#include "ggml-cpu.h"
#include "gguf.h"

// ---------------------------------------------------------------------------
// SIMD headers
// ---------------------------------------------------------------------------
#if defined(__ARM_NEON)
#  include <arm_neon.h>
#  define WAV2VEC2_HAVE_NEON 1
#elif defined(__AVX2__)
#  include <immintrin.h>
#  define WAV2VEC2_HAVE_AVX2 1
#elif defined(__VSX__)
#  include <altivec.h>
#  define WAV2VEC2_HAVE_VSX 1
#endif

// Backend stubs (Metal / CUDA / Vulkan / Core ML wired through CMake flags)
#if defined(WAV2VEC2_METAL)
#  include "ggml-metal.h"
#  define WAV2VEC2_HAVE_METAL 1
#endif
#if defined(WAV2VEC2_CUDA)
#  include "ggml-cuda.h"
#  define WAV2VEC2_HAVE_CUDA 1
#endif
#if defined(WAV2VEC2_VULKAN)
#  include "ggml-vulkan.h"
#  define WAV2VEC2_HAVE_VULKAN 1
#endif
#if defined(WAV2VEC2_COREML)
// TODO: integrate Core ML encoder for Apple Neural Engine path
#  define WAV2VEC2_HAVE_COREML 1
#endif

// ===========================================================================
// Internal types
// ===========================================================================

struct wav2vec2_hparams {
    uint32_t vocab_size                    = 39;
    uint32_t hidden_size                   = 384;
    uint32_t num_hidden_layers             = 10;
    uint32_t num_attention_heads           = 6;
    uint32_t intermediate_size             = 1536;
    uint32_t num_feat_extract_layers       = 7;
    uint32_t num_conv_pos_embeddings       = 128;
    uint32_t num_conv_pos_embedding_groups = 16;
    float    layer_norm_eps                = 1e-5f;
    uint32_t pad_token_id                  = 38;
    // 0 = group norm variant (InstanceNorm on layer 0, e.g. wav2vec2-base)
    // 1 = layer norm variant (LayerNorm all CNN layers, e.g. wav2vec2-large)
    uint32_t feat_extract_norm_type        = 0;
    // 0 = no adapter layers; >0 = MMS adapter bottleneck dim applied per layer
    uint32_t adapter_attn_dim              = 0;

    uint32_t conv_dim   [7] = {256, 256, 512, 512, 512, 512, 512};
    uint32_t conv_kernel[7] = {10,  3,   3,   3,   3,   2,   2  };
    uint32_t conv_stride[7] = {5,   2,   2,   2,   2,   2,   2  };
};

struct cnn_layer_tensors {
    ggml_tensor *conv_w = nullptr;
    ggml_tensor *conv_b = nullptr;
    ggml_tensor *norm_w = nullptr;
    ggml_tensor *norm_b = nullptr;
    bool has_norm = false;
};

struct encoder_layer_tensors {
    ggml_tensor *ln1_w  = nullptr, *ln1_b  = nullptr;
    ggml_tensor *q_w    = nullptr, *q_b    = nullptr;
    ggml_tensor *k_w    = nullptr, *k_b    = nullptr;
    ggml_tensor *v_w    = nullptr, *v_b    = nullptr;
    ggml_tensor *o_w    = nullptr, *o_b    = nullptr;
    ggml_tensor *ln2_w  = nullptr, *ln2_b  = nullptr;
    ggml_tensor *fc1_w  = nullptr, *fc1_b  = nullptr;
    ggml_tensor *fc2_w  = nullptr, *fc2_b  = nullptr;
    // Optional MMS adapter (Wav2Vec2AttnAdapterLayer)
    ggml_tensor *ad_ln_w = nullptr, *ad_ln_b = nullptr;
    ggml_tensor *ad_l1_w = nullptr, *ad_l1_b = nullptr;
    ggml_tensor *ad_l2_w = nullptr, *ad_l2_b = nullptr;
    bool has_adapter = false;
};

struct wav2vec2_model {
    wav2vec2_hparams hparams;

    cnn_layer_tensors cnn[7];

    ggml_tensor *fp_ln_w    = nullptr, *fp_ln_b = nullptr;
    ggml_tensor *fp_w       = nullptr, *fp_b    = nullptr;
    ggml_tensor *pos_conv_w = nullptr, *pos_conv_b = nullptr;
    ggml_tensor *enc_ln_w   = nullptr, *enc_ln_b = nullptr;

    std::vector<encoder_layer_tensors> enc;

    ggml_tensor *lm_w = nullptr, *lm_b = nullptr;

    std::vector<std::string> vocab;

    ggml_context *ctx = nullptr;
};

// Public opaque context
struct wav2vec2_context {
    wav2vec2_params params;
    wav2vec2_model  model;
    std::string     text;          // result of last wav2vec2_full()
    std::vector<uint8_t> scratch;  // reusable scratch for ggml linear ops
};

// ===========================================================================
// SIMD-accelerated compute primitives
// ===========================================================================

// ---------------------------------------------------------------------------
// layer_norm: x[T, C] → y[T, C], in-place (x==y) allowed
// ---------------------------------------------------------------------------
static void layer_norm(const float *x, float *y,
                       const float *w, const float *b,
                       int T, int C, float eps)
{
    for (int t = 0; t < T; t++) {
        const float *xt = x + t * C;
        float       *yt = y + t * C;

#if defined(WAV2VEC2_HAVE_NEON)
        float32x4_t vsum = vdupq_n_f32(0.f);
        float32x4_t vsq  = vdupq_n_f32(0.f);
        int c = 0;
        for (; c <= C - 4; c += 4) {
            float32x4_t vx = vld1q_f32(xt + c);
            vsum = vaddq_f32(vsum, vx);
            vsq  = vmlaq_f32(vsq, vx, vx);
        }
        float sum = vaddvq_f32(vsum);
        float sq  = vaddvq_f32(vsq);
        for (; c < C; c++) { sum += xt[c]; sq += xt[c] * xt[c]; }
        float mean = sum / C;
        float var  = sq  / C - mean * mean;
        float inv  = 1.0f / sqrtf(var + eps);

        float32x4_t vmean = vdupq_n_f32(mean);
        float32x4_t vinv  = vdupq_n_f32(inv);
        for (c = 0; c <= C - 4; c += 4) {
            float32x4_t vx = vld1q_f32(xt + c);
            float32x4_t vw = vld1q_f32(w  + c);
            float32x4_t vb_v = vld1q_f32(b + c);
            float32x4_t vn = vmulq_f32(vsubq_f32(vx, vmean), vinv);
            vst1q_f32(yt + c, vmlaq_f32(vb_v, vn, vw));
        }
        for (; c < C; c++) yt[c] = (xt[c] - mean) * inv * w[c] + b[c];

#elif defined(WAV2VEC2_HAVE_AVX2)
        __m256 vsum = _mm256_setzero_ps();
        __m256 vsq  = _mm256_setzero_ps();
        int c = 0;
        for (; c <= C - 8; c += 8) {
            __m256 vx = _mm256_loadu_ps(xt + c);
            vsum = _mm256_add_ps(vsum, vx);
            vsq  = _mm256_fmadd_ps(vx, vx, vsq);
        }
        // Horizontal sum AVX2
        __m128 lo  = _mm256_castps256_ps128(vsum);
        __m128 hi  = _mm256_extractf128_ps(vsum, 1);
        __m128 s4  = _mm_add_ps(lo, hi);
        s4 = _mm_hadd_ps(s4, s4); s4 = _mm_hadd_ps(s4, s4);
        float sum  = _mm_cvtss_f32(s4);
        lo  = _mm256_castps256_ps128(vsq);
        hi  = _mm256_extractf128_ps(vsq, 1);
        __m128 q4 = _mm_add_ps(lo, hi);
        q4 = _mm_hadd_ps(q4, q4); q4 = _mm_hadd_ps(q4, q4);
        float sq = _mm_cvtss_f32(q4);
        for (; c < C; c++) { sum += xt[c]; sq += xt[c] * xt[c]; }
        float mean = sum / C;
        float var  = sq  / C - mean * mean;
        float inv  = 1.0f / sqrtf(var + eps);

        __m256 vmean = _mm256_set1_ps(mean);
        __m256 vinv  = _mm256_set1_ps(inv);
        for (c = 0; c <= C - 8; c += 8) {
            __m256 vx  = _mm256_loadu_ps(xt + c);
            __m256 vw  = _mm256_loadu_ps(w  + c);
            __m256 vbv = _mm256_loadu_ps(b  + c);
            __m256 vn  = _mm256_mul_ps(_mm256_sub_ps(vx, vmean), vinv);
            _mm256_storeu_ps(yt + c, _mm256_fmadd_ps(vn, vw, vbv));
        }
        for (; c < C; c++) yt[c] = (xt[c] - mean) * inv * w[c] + b[c];

#else
        // Scalar fallback (also covers VSX — straightforward to add vec_ld)
        double sum = 0.0, sq = 0.0;
        for (int c = 0; c < C; c++) { sum += xt[c]; sq += (double)xt[c] * xt[c]; }
        float mean = (float)(sum / C);
        float var  = (float)(sq  / C) - mean * mean;
        float inv  = 1.0f / sqrtf(var + eps);
        for (int c = 0; c < C; c++) yt[c] = (xt[c] - mean) * inv * w[c] + b[c];
#endif
    }
}

// ---------------------------------------------------------------------------
// instance_norm_1d: GroupNorm with groups=C, i.e. per-channel over time
// Input: x[C, L], Output: y[C, L]
// ---------------------------------------------------------------------------
static void instance_norm_1d(const float *x, float *y,
                              const float *w, const float *b,
                              int C, int L, float eps)
{
    for (int c = 0; c < C; c++) {
        const float *xc = x + c * L;
        float       *yc = y + c * L;

#if defined(WAV2VEC2_HAVE_NEON)
        float32x4_t vsum = vdupq_n_f32(0.f);
        float32x4_t vsq  = vdupq_n_f32(0.f);
        int l = 0;
        for (; l <= L - 4; l += 4) {
            float32x4_t vx = vld1q_f32(xc + l);
            vsum = vaddq_f32(vsum, vx);
            vsq  = vmlaq_f32(vsq, vx, vx);
        }
        float sum = vaddvq_f32(vsum), sq = vaddvq_f32(vsq);
        for (; l < L; l++) { sum += xc[l]; sq += xc[l] * xc[l]; }
        float mean = sum / L;
        float inv  = 1.0f / sqrtf(sq / L - mean * mean + eps);
        float wc = w[c], bc = b[c];
        float32x4_t vmean = vdupq_n_f32(mean);
        float32x4_t vinv  = vdupq_n_f32(inv);
        float32x4_t vwc   = vdupq_n_f32(wc);
        float32x4_t vbc   = vdupq_n_f32(bc);
        for (l = 0; l <= L - 4; l += 4) {
            float32x4_t vx = vld1q_f32(xc + l);
            vst1q_f32(yc + l, vmlaq_f32(vbc, vmulq_f32(vsubq_f32(vx, vmean), vinv), vwc));
        }
        for (; l < L; l++) yc[l] = (xc[l] - mean) * inv * wc + bc;
#else
        double sum = 0.0, sq = 0.0;
        for (int l = 0; l < L; l++) { sum += xc[l]; sq += (double)xc[l] * xc[l]; }
        float mean = (float)(sum / L);
        float var  = (float)(sq  / L) - mean * mean;
        float inv  = 1.0f / sqrtf(var + eps);
        for (int l = 0; l < L; l++) yc[l] = (xc[l] - mean) * inv * w[c] + b[c];
#endif
    }
}

// ---------------------------------------------------------------------------
// layer_norm_cf: LayerNorm on channel-first [C, L] — normalizes across C
// Used by feat_extract_norm="layer" (wav2vec2-large CNN layers)
// ---------------------------------------------------------------------------
static void layer_norm_cf(const float *x, float *y,
                           const float *w, const float *b,
                           int C, int L, float eps)
{
    for (int l = 0; l < L; l++) {
        double sum = 0.0, sq = 0.0;
        for (int c = 0; c < C; c++) {
            float v = x[c * L + l];
            sum += v; sq += (double)v * v;
        }
        float mean = (float)(sum / C);
        float var  = (float)(sq  / C) - mean * mean;
        float inv  = 1.0f / sqrtf(var + eps);
        for (int c = 0; c < C; c++)
            y[c * L + l] = (x[c * L + l] - mean) * inv * w[c] + b[c];
    }
}

// ---------------------------------------------------------------------------
// GELU (exact Gaussian error linear unit used by HF wav2vec2)
// ---------------------------------------------------------------------------
static inline float gelu(float x)
{
    return 0.5f * x * (1.0f + tanhf(0.7978845608028654f *
                                    (x + 0.044715f * x * x * x)));
}

// GELU applied in-place to a float array (SIMD outer loop where useful)
static void gelu_inplace(float *x, int n)
{
#if defined(WAV2VEC2_HAVE_NEON) || defined(WAV2VEC2_HAVE_AVX2)
    // tanh is too complex to SIMD-ize cleanly; scalar loop with loop unroll
    int i = 0;
    for (; i <= n - 4; i += 4) {
        x[i]   = gelu(x[i]);
        x[i+1] = gelu(x[i+1]);
        x[i+2] = gelu(x[i+2]);
        x[i+3] = gelu(x[i+3]);
    }
    for (; i < n; i++) x[i] = gelu(x[i]);
#else
    for (int i = 0; i < n; i++) x[i] = gelu(x[i]);
#endif
}

// ---------------------------------------------------------------------------
// Softmax in-place over n elements
// ---------------------------------------------------------------------------
static void softmax(float *x, int n)
{
    float mx = *std::max_element(x, x + n);
    float s  = 0.f;
    for (int i = 0; i < n; i++) { x[i] = expf(x[i] - mx); s += x[i]; }
    float inv = 1.0f / s;
    for (int i = 0; i < n; i++) x[i] *= inv;
}

// ===========================================================================
// Conv1d primitives
// ===========================================================================

// Plain Conv1d with optional left-zero-padding (no right pad).
// left_pad=0 → no-padding, matching HF wav2vec2 exported weights.
static void conv1d(
    const float *x, const float *w, const float *b,
    float *y,
    int Cin, int Cout, int K, int stride, int L_in,
    int left_pad = 0)
{
    int L_pad = L_in + left_pad;
    int L_out = (L_pad - K) / stride + 1;

    std::vector<float> padded(Cin * L_pad, 0.f);
    for (int c = 0; c < Cin; c++)
        std::memcpy(padded.data() + c * L_pad + left_pad,
                    x + c * L_in, L_in * sizeof(float));

    for (int oc = 0; oc < Cout; oc++) {
        float bv = b ? b[oc] : 0.f;
        for (int t = 0; t < L_out; t++) {
            float sum = bv;
            int t0 = t * stride;
            for (int ic = 0; ic < Cin; ic++) {
                const float *wrow = w + (oc * Cin + ic) * K;
                const float *xrow = padded.data() + ic * L_pad + t0;
#if defined(WAV2VEC2_HAVE_NEON)
                float32x4_t vacc = vdupq_n_f32(0.f);
                int k = 0;
                for (; k <= K - 4; k += 4)
                    vacc = vmlaq_f32(vacc, vld1q_f32(wrow + k), vld1q_f32(xrow + k));
                sum += vaddvq_f32(vacc);
                for (; k < K; k++) sum += wrow[k] * xrow[k];
#elif defined(WAV2VEC2_HAVE_AVX2)
                __m256 vacc = _mm256_setzero_ps();
                int k = 0;
                for (; k <= K - 8; k += 8)
                    vacc = _mm256_fmadd_ps(_mm256_loadu_ps(wrow + k),
                                           _mm256_loadu_ps(xrow + k), vacc);
                __m128 lo = _mm256_castps256_ps128(vacc);
                __m128 hi = _mm256_extractf128_ps(vacc, 1);
                __m128 s4 = _mm_add_ps(lo, hi);
                s4 = _mm_hadd_ps(s4, s4); s4 = _mm_hadd_ps(s4, s4);
                sum += _mm_cvtss_f32(s4);
                for (; k < K; k++) sum += wrow[k] * xrow[k];
#else
                for (int k = 0; k < K; k++) sum += wrow[k] * xrow[k];
#endif
            }
            y[oc * L_out + t] = sum;
        }
    }
}

// Grouped Conv1d for the positional embedding.
// Symmetric "same" padding: output length == input length.
static void grouped_conv1d_same(
    const float *x, const float *w, const float *b,
    float *y,
    int C_in, int C_out, int K, int groups, int L)
{
    assert(C_in % groups == 0 && C_out % groups == 0);
    int cin_per_g  = C_in  / groups;
    int cout_per_g = C_out / groups;
    int pad_l = K / 2;
    int pad_r = K / 2;
    int L_pad = L + pad_l + pad_r;

    std::vector<float> padded(C_in * L_pad, 0.f);
    for (int c = 0; c < C_in; c++)
        std::memcpy(padded.data() + c * L_pad + pad_l, x + c * L, L * sizeof(float));

    for (int g = 0; g < groups; g++) {
        int ic0 = g * cin_per_g;
        int oc0 = g * cout_per_g;
        for (int oc = 0; oc < cout_per_g; oc++) {
            int oc_g = oc0 + oc;
            float bv = b ? b[oc_g] : 0.f;
            for (int t = 0; t < L; t++) {
                float sum = bv;
                for (int ic = 0; ic < cin_per_g; ic++) {
                    const float *wrow = w + (oc_g * cin_per_g + ic) * K;
                    const float *xrow = padded.data() + (ic0 + ic) * L_pad + t;
                    for (int k = 0; k < K; k++) sum += wrow[k] * xrow[k];
                }
                y[oc_g * L + t] = sum;
            }
        }
    }
}

// ===========================================================================
// ggml-based quantized linear: y = W * x + b
// Each call uses a fresh ggml_context so no shared-context size pressure.
// ===========================================================================
static int g_linear_threads = 1; // set from wav2vec2_params.n_threads

static void ggml_linear_f32(
    std::vector<uint8_t> &scratch,
    ggml_tensor          *W,
    const float          *bias,
    const float          *x,
    float                *y,
    int n_in, int n_out, int T)
{
    size_t ctx_size = (size_t)(n_in + n_out) * T * sizeof(float) * 8
                    + ggml_tensor_overhead() * 8
                    + ggml_graph_overhead()
                    + 4 * 1024 * 1024;
    scratch.resize(ctx_size);

    ggml_init_params p = {ctx_size, scratch.data(), false};
    ggml_context *ctx = ggml_init(p);

    ggml_tensor *xt  = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, n_in, T);
    std::memcpy(xt->data, x, (size_t)n_in * T * sizeof(float));

    ggml_tensor *out = ggml_mul_mat(ctx, W, xt);
    ggml_cgraph *gf  = ggml_new_graph(ctx);
    ggml_build_forward_expand(gf, out);
    ggml_graph_compute_with_ctx(ctx, gf, g_linear_threads);

    const float *od = (const float *)out->data;
    if (bias) {
        for (int t = 0; t < T; t++)
            for (int i = 0; i < n_out; i++)
                y[t * n_out + i] = od[t * n_out + i] + bias[i];
    } else {
        std::memcpy(y, od, (size_t)n_out * T * sizeof(float));
    }
    ggml_free(ctx);
}

// ===========================================================================
// GGUF loading helpers
// ===========================================================================

// ReMeet 修改：缺失张量不再 exit(1) 杀死应用进程，而是记录标记并在加载结束时返回失败。
static bool g_missing_tensor = false;

static ggml_tensor *require_tensor(ggml_context *ctx, const char *name)
{
    ggml_tensor *t = ggml_get_tensor(ctx, name);
    if (!t) {
        fprintf(stderr, "[error] required tensor '%s' not found in GGUF\n", name);
        g_missing_tensor = true;
    }
    return t;
}

static uint32_t gguf_u32(gguf_context *g, const char *key, uint32_t def)
{
    int idx = gguf_find_key(g, key);
    return (idx < 0) ? def : (uint32_t)gguf_get_val_u32(g, idx);
}

static float gguf_f32_val(gguf_context *g, const char *key, float def)
{
    int idx = gguf_find_key(g, key);
    return (idx < 0) ? def : gguf_get_val_f32(g, idx);
}

static bool wav2vec2_model_load(const char *fname, wav2vec2_model &model, bool print_info)
{
    // Phase 1: metadata only
    gguf_init_params meta_p = {true, nullptr};
    gguf_context *gctx_meta = gguf_init_from_file(fname, meta_p);
    if (!gctx_meta) {
        fprintf(stderr, "[error] cannot open GGUF: %s\n", fname);
        return false;
    }

    auto &hp = model.hparams;
    hp.vocab_size                    = gguf_u32(gctx_meta, "wav2vec2.vocab_size",                    hp.vocab_size);
    hp.hidden_size                   = gguf_u32(gctx_meta, "wav2vec2.hidden_size",                   hp.hidden_size);
    hp.num_hidden_layers             = gguf_u32(gctx_meta, "wav2vec2.num_hidden_layers",             hp.num_hidden_layers);
    hp.num_attention_heads           = gguf_u32(gctx_meta, "wav2vec2.num_attention_heads",           hp.num_attention_heads);
    hp.intermediate_size             = gguf_u32(gctx_meta, "wav2vec2.intermediate_size",             hp.intermediate_size);
    hp.num_feat_extract_layers       = gguf_u32(gctx_meta, "wav2vec2.num_feat_extract_layers",       hp.num_feat_extract_layers);
    hp.num_conv_pos_embeddings       = gguf_u32(gctx_meta, "wav2vec2.num_conv_pos_embeddings",       hp.num_conv_pos_embeddings);
    hp.num_conv_pos_embedding_groups = gguf_u32(gctx_meta, "wav2vec2.num_conv_pos_embedding_groups", hp.num_conv_pos_embedding_groups);
    hp.layer_norm_eps                = gguf_f32_val(gctx_meta, "wav2vec2.layer_norm_eps",            hp.layer_norm_eps);
    hp.pad_token_id                  = gguf_u32(gctx_meta, "wav2vec2.pad_token_id",                  hp.pad_token_id);
    hp.feat_extract_norm_type        = gguf_u32(gctx_meta, "wav2vec2.feat_extract_norm_type",        hp.feat_extract_norm_type);
    hp.adapter_attn_dim              = gguf_u32(gctx_meta, "wav2vec2.adapter_attn_dim",              hp.adapter_attn_dim);

    for (uint32_t i = 0; i < hp.num_feat_extract_layers; i++) {
        char key[64];
        snprintf(key, sizeof(key), "wav2vec2.conv_dim_%u",    i); hp.conv_dim[i]    = gguf_u32(gctx_meta, key, hp.conv_dim[i]);
        snprintf(key, sizeof(key), "wav2vec2.conv_kernel_%u", i); hp.conv_kernel[i] = gguf_u32(gctx_meta, key, hp.conv_kernel[i]);
        snprintf(key, sizeof(key), "wav2vec2.conv_stride_%u", i); hp.conv_stride[i] = gguf_u32(gctx_meta, key, hp.conv_stride[i]);
    }

    {
        int idx = gguf_find_key(gctx_meta, "tokenizer.ggml.tokens");
        if (idx >= 0) {
            uint32_t n = gguf_get_arr_n(gctx_meta, idx);
            model.vocab.resize(n);
            for (uint32_t i = 0; i < n; i++) {
                const char *s = gguf_get_arr_str(gctx_meta, idx, i);
                model.vocab[i] = s ? s : "";
            }
        }
    }
    gguf_free(gctx_meta);

    // Phase 2: load tensors
    ggml_context *wctx = nullptr;
    gguf_init_params load_p = {false, &wctx};
    gguf_context *gctx = gguf_init_from_file(fname, load_p);
    if (!gctx || !wctx) {
        fprintf(stderr, "[error] failed to load tensors from: %s\n", fname);
        return false;
    }
    model.ctx = wctx;
    gguf_free(gctx);
    g_missing_tensor = false;

    model.enc.resize(hp.num_hidden_layers);

    // Bind CNN tensors
    for (uint32_t i = 0; i < hp.num_feat_extract_layers; i++) {
        char buf[64];
        snprintf(buf, sizeof(buf), "cnn.%u.conv.weight", i); model.cnn[i].conv_w = require_tensor(wctx, buf);
        snprintf(buf, sizeof(buf), "cnn.%u.conv.bias",   i); model.cnn[i].conv_b = require_tensor(wctx, buf);
        snprintf(buf, sizeof(buf), "cnn.%u.norm.weight", i); model.cnn[i].norm_w = ggml_get_tensor(wctx, buf);
        if (model.cnn[i].norm_w) {
            snprintf(buf, sizeof(buf), "cnn.%u.norm.bias", i);
            model.cnn[i].norm_b  = require_tensor(wctx, buf);
            model.cnn[i].has_norm = true;
        }
    }

    model.fp_ln_w    = require_tensor(wctx, "feat_proj.ln.weight");
    model.fp_ln_b    = require_tensor(wctx, "feat_proj.ln.bias");
    model.fp_w       = require_tensor(wctx, "feat_proj.weight");
    model.fp_b       = require_tensor(wctx, "feat_proj.bias");
    model.pos_conv_w = require_tensor(wctx, "pos_conv.weight");
    model.pos_conv_b = require_tensor(wctx, "pos_conv.bias");
    model.enc_ln_w   = require_tensor(wctx, "enc.ln.weight");
    model.enc_ln_b   = require_tensor(wctx, "enc.ln.bias");

    for (uint32_t i = 0; i < hp.num_hidden_layers; i++) {
        char buf[80];
        auto &e = model.enc[i];
        snprintf(buf, sizeof(buf), "enc.%u.ln1.weight",      i); e.ln1_w = require_tensor(wctx, buf);
        snprintf(buf, sizeof(buf), "enc.%u.ln1.bias",        i); e.ln1_b = require_tensor(wctx, buf);
        snprintf(buf, sizeof(buf), "enc.%u.attn.q.weight",   i); e.q_w   = require_tensor(wctx, buf);
        snprintf(buf, sizeof(buf), "enc.%u.attn.q.bias",     i); e.q_b   = require_tensor(wctx, buf);
        snprintf(buf, sizeof(buf), "enc.%u.attn.k.weight",   i); e.k_w   = require_tensor(wctx, buf);
        snprintf(buf, sizeof(buf), "enc.%u.attn.k.bias",     i); e.k_b   = require_tensor(wctx, buf);
        snprintf(buf, sizeof(buf), "enc.%u.attn.v.weight",   i); e.v_w   = require_tensor(wctx, buf);
        snprintf(buf, sizeof(buf), "enc.%u.attn.v.bias",     i); e.v_b   = require_tensor(wctx, buf);
        snprintf(buf, sizeof(buf), "enc.%u.attn.out.weight", i); e.o_w   = require_tensor(wctx, buf);
        snprintf(buf, sizeof(buf), "enc.%u.attn.out.bias",   i); e.o_b   = require_tensor(wctx, buf);
        snprintf(buf, sizeof(buf), "enc.%u.ln2.weight",      i); e.ln2_w = require_tensor(wctx, buf);
        snprintf(buf, sizeof(buf), "enc.%u.ln2.bias",        i); e.ln2_b = require_tensor(wctx, buf);
        snprintf(buf, sizeof(buf), "enc.%u.ffn.fc1.weight",  i); e.fc1_w = require_tensor(wctx, buf);
        snprintf(buf, sizeof(buf), "enc.%u.ffn.fc1.bias",    i); e.fc1_b = require_tensor(wctx, buf);
        snprintf(buf, sizeof(buf), "enc.%u.ffn.fc2.weight",  i); e.fc2_w = require_tensor(wctx, buf);
        snprintf(buf, sizeof(buf), "enc.%u.ffn.fc2.bias",    i); e.fc2_b = require_tensor(wctx, buf);
        if (hp.adapter_attn_dim > 0) {
            snprintf(buf, sizeof(buf), "enc.%u.adapter.norm.weight",     i); e.ad_ln_w = require_tensor(wctx, buf);
            snprintf(buf, sizeof(buf), "enc.%u.adapter.norm.bias",       i); e.ad_ln_b = require_tensor(wctx, buf);
            snprintf(buf, sizeof(buf), "enc.%u.adapter.linear_1.weight", i); e.ad_l1_w = require_tensor(wctx, buf);
            snprintf(buf, sizeof(buf), "enc.%u.adapter.linear_1.bias",   i); e.ad_l1_b = require_tensor(wctx, buf);
            snprintf(buf, sizeof(buf), "enc.%u.adapter.linear_2.weight", i); e.ad_l2_w = require_tensor(wctx, buf);
            snprintf(buf, sizeof(buf), "enc.%u.adapter.linear_2.bias",   i); e.ad_l2_b = require_tensor(wctx, buf);
            e.has_adapter = true;
        }
    }

    model.lm_w = require_tensor(wctx, "lm_head.weight");
    model.lm_b = require_tensor(wctx, "lm_head.bias");

    if (g_missing_tensor) {
        fprintf(stderr, "[error] GGUF is missing required wav2vec2 tensors: %s\n", fname);
        ggml_free(wctx);
        model.ctx = nullptr;
        return false;
    }

    if (print_info) {
        fprintf(stderr, "[model] vocab=%u  hidden=%u  layers=%u  heads=%u  ffn=%u  cnn_norm=%s  adapter=%u\n",
                hp.vocab_size, hp.hidden_size, hp.num_hidden_layers,
                hp.num_attention_heads, hp.intermediate_size,
                hp.feat_extract_norm_type == 1 ? "layer" : "group",
                hp.adapter_attn_dim);
    }
    return true;
}

// ===========================================================================
// Forward pass
// ===========================================================================

static std::string wav2vec2_forward(
    wav2vec2_context &wctx,
    const float *raw_audio, int n_samples)
{
    const auto &m  = wctx.model;
    const auto &hp = m.hparams;
    auto &scratch  = wctx.scratch;

    // 0. Normalize: zero-mean, unit-variance
    std::vector<float> audio(raw_audio, raw_audio + n_samples);
    {
        double sum = 0.0, sq = 0.0;
        for (float v : audio) { sum += v; sq += (double)v * v; }
        float mean = (float)(sum / n_samples);
        float std_ = sqrtf(std::max(0.f, (float)(sq / n_samples) - mean * mean) + 1e-7f);
        for (float &v : audio) v = (v - mean) / std_;
    }

    // 1. CNN feature extractor [n_samples] → [512, T_cnn]
    uint32_t L_cur = (uint32_t)n_samples;
    uint32_t C_cur = 1;
    std::vector<float> cnn_in(audio), cnn_out;

    for (uint32_t li = 0; li < hp.num_feat_extract_layers; li++) {
        uint32_t C_out  = hp.conv_dim[li];
        uint32_t K      = hp.conv_kernel[li];
        uint32_t stride = hp.conv_stride[li];
        uint32_t L_out  = (L_cur - K) / stride + 1;

        cnn_out.resize(C_out * L_out);

        // Dequantize conv weight to F32 if needed
        std::vector<float> w_buf;
        const float *wdata;
        if (m.cnn[li].conv_w->type == GGML_TYPE_F16) {
            size_t n = C_out * C_cur * K;
            w_buf.resize(n);
            const ggml_fp16_t *w16 = (const ggml_fp16_t *)m.cnn[li].conv_w->data;
            for (size_t i = 0; i < n; i++) w_buf[i] = ggml_fp16_to_fp32(w16[i]);
            wdata = w_buf.data();
        } else {
            wdata = (const float *)m.cnn[li].conv_w->data;
        }
        const float *bdata = (const float *)m.cnn[li].conv_b->data;

        conv1d(cnn_in.data(), wdata, bdata, cnn_out.data(),
               (int)C_cur, (int)C_out, (int)K, (int)stride, (int)L_cur, 0);

        // Norm + GELU
        if (m.cnn[li].has_norm) {
            const float *nw = (const float *)m.cnn[li].norm_w->data;
            const float *nb = (const float *)m.cnn[li].norm_b->data;
            if (hp.feat_extract_norm_type == 1)
                layer_norm_cf(cnn_out.data(), cnn_out.data(), nw, nb,
                              (int)C_out, (int)L_out, hp.layer_norm_eps);
            else
                instance_norm_1d(cnn_out.data(), cnn_out.data(), nw, nb,
                                 (int)C_out, (int)L_out, hp.layer_norm_eps);
        }
        gelu_inplace(cnn_out.data(), (int)(C_out * L_out));

        std::swap(cnn_in, cnn_out);
        C_cur = C_out;
        L_cur = L_out;
    }

    int T     = (int)L_cur;
    int C_cnn = (int)C_cur; // 512

    // Transpose [C, T] → [T, C]
    std::vector<float> feat(T * C_cnn);
    for (int t = 0; t < T; t++)
        for (int c = 0; c < C_cnn; c++)
            feat[t * C_cnn + c] = cnn_in[c * T + t];

    // 2. Feature projection: LayerNorm(512) → Linear(512 → H)
    int H = (int)hp.hidden_size;
    layer_norm(feat.data(), feat.data(),
               (const float *)m.fp_ln_w->data,
               (const float *)m.fp_ln_b->data,
               T, C_cnn, hp.layer_norm_eps);

    std::vector<float> hidden(T * H);
    ggml_linear_f32(scratch, m.fp_w, (const float *)m.fp_b->data,
                    feat.data(), hidden.data(), C_cnn, H, T);

    // 3. Positional conv embedding (grouped Conv1d, same padding, + GELU, residual)
    {
        std::vector<float> hcf(H * T), pos_out(H * T);
        for (int t = 0; t < T; t++)
            for (int h = 0; h < H; h++)
                hcf[h * T + t] = hidden[t * H + h];

        int K_pos = (int)hp.num_conv_pos_embeddings;
        int G_pos = (int)hp.num_conv_pos_embedding_groups;

        // pos_conv.weight must be F32 (3D tensor, not quantizable with block quants)
        std::vector<float> pw_buf;
        const float *pw;
        if (m.pos_conv_w->type == GGML_TYPE_F16) {
            size_t n = (size_t)H * (H / G_pos) * K_pos;
            pw_buf.resize(n);
            const ggml_fp16_t *p16 = (const ggml_fp16_t *)m.pos_conv_w->data;
            for (size_t i = 0; i < n; i++) pw_buf[i] = ggml_fp16_to_fp32(p16[i]);
            pw = pw_buf.data();
        } else if (m.pos_conv_w->type == GGML_TYPE_F32) {
            pw = (const float *)m.pos_conv_w->data;
        } else {
            fprintf(stderr, "[error] pos_conv.weight has unsupported quant type %d.\n"
                            "        Re-quantize with: --tensor-type pos_conv.weight=f32\n",
                    (int)m.pos_conv_w->type);
            return "";
        }
        const float *pb = (const float *)m.pos_conv_b->data;
        grouped_conv1d_same(hcf.data(), pw, pb, pos_out.data(), H, H, K_pos, G_pos, T);

        for (int t = 0; t < T; t++)
            for (int h = 0; h < H; h++)
                hidden[t * H + h] += gelu(pos_out[h * T + t]);
    }

    // 4. Transformer encoder layers (pre-norm / stable layer norm)
    int n_heads  = (int)hp.num_attention_heads;
    int head_dim = H / n_heads;
    float scale  = 1.0f / sqrtf((float)head_dim);
    int I = (int)hp.intermediate_size;

    std::vector<float> normed(T * H);
    std::vector<float> Q_buf(T * H), K_buf(T * H), V_buf(T * H);
    std::vector<float> attn_out(T * H);
    std::vector<float> ffn_mid(T * I), ffn_out_v(T * H);
    std::vector<float> scores(T);
    int A = (int)hp.adapter_attn_dim;
    std::vector<float> ad_mid(T * std::max(A, 1));

    for (uint32_t li = 0; li < hp.num_hidden_layers; li++) {
        const auto &e = m.enc[li];

        // Pre-attention LayerNorm
        layer_norm(hidden.data(), normed.data(),
                   (const float *)e.ln1_w->data, (const float *)e.ln1_b->data,
                   T, H, hp.layer_norm_eps);

        // Q, K, V projections
        ggml_linear_f32(scratch, e.q_w, (const float *)e.q_b->data, normed.data(), Q_buf.data(), H, H, T);
        ggml_linear_f32(scratch, e.k_w, (const float *)e.k_b->data, normed.data(), K_buf.data(), H, H, T);
        ggml_linear_f32(scratch, e.v_w, (const float *)e.v_b->data, normed.data(), V_buf.data(), H, H, T);

        // Multi-head attention
        std::fill(attn_out.begin(), attn_out.end(), 0.f);
        for (int h = 0; h < n_heads; h++) {
            int off = h * head_dim;
            for (int tq = 0; tq < T; tq++) {
                const float *q = Q_buf.data() + tq * H + off;
                for (int tk = 0; tk < T; tk++) {
                    const float *k = K_buf.data() + tk * H + off;
                    float dot = 0.f;
#if defined(WAV2VEC2_HAVE_NEON)
                    float32x4_t vacc = vdupq_n_f32(0.f);
                    int d = 0;
                    for (; d <= head_dim - 4; d += 4)
                        vacc = vmlaq_f32(vacc, vld1q_f32(q + d), vld1q_f32(k + d));
                    dot = vaddvq_f32(vacc);
                    for (; d < head_dim; d++) dot += q[d] * k[d];
#elif defined(WAV2VEC2_HAVE_AVX2)
                    __m256 vacc = _mm256_setzero_ps();
                    int d = 0;
                    for (; d <= head_dim - 8; d += 8)
                        vacc = _mm256_fmadd_ps(_mm256_loadu_ps(q + d), _mm256_loadu_ps(k + d), vacc);
                    __m128 lo = _mm256_castps256_ps128(vacc);
                    __m128 hi = _mm256_extractf128_ps(vacc, 1);
                    __m128 s4 = _mm_add_ps(lo, hi);
                    s4 = _mm_hadd_ps(s4, s4); s4 = _mm_hadd_ps(s4, s4);
                    dot = _mm_cvtss_f32(s4);
                    for (; d < head_dim; d++) dot += q[d] * k[d];
#else
                    for (int d = 0; d < head_dim; d++) dot += q[d] * k[d];
#endif
                    scores[tk] = dot * scale;
                }
                softmax(scores.data(), T);

                float *ao = attn_out.data() + tq * H + off;
                for (int tv = 0; tv < T; tv++) {
                    const float *v = V_buf.data() + tv * H + off;
                    float s = scores[tv];
                    for (int d = 0; d < head_dim; d++) ao[d] += s * v[d];
                }
            }
        }

        // Output projection + residual
        ggml_linear_f32(scratch, e.o_w, (const float *)e.o_b->data,
                        attn_out.data(), normed.data(), H, H, T);
        for (int i = 0; i < T * H; i++) hidden[i] += normed[i];

        // Pre-FFN LayerNorm
        layer_norm(hidden.data(), normed.data(),
                   (const float *)e.ln2_w->data, (const float *)e.ln2_b->data,
                   T, H, hp.layer_norm_eps);

        // FFN: Linear(H→I) + GELU + Linear(I→H) + residual
        ggml_linear_f32(scratch, e.fc1_w, (const float *)e.fc1_b->data,
                        normed.data(), ffn_mid.data(), H, I, T);
        gelu_inplace(ffn_mid.data(), T * I);

        ggml_linear_f32(scratch, e.fc2_w, (const float *)e.fc2_b->data,
                        ffn_mid.data(), ffn_out_v.data(), I, H, T);
        for (int i = 0; i < T * H; i++) hidden[i] += ffn_out_v[i];

        // Optional MMS adapter: LN -> Linear(H→A) -> ReLU -> Linear(A→H), residual
        if (e.has_adapter) {
            layer_norm(hidden.data(), normed.data(),
                       (const float *)e.ad_ln_w->data, (const float *)e.ad_ln_b->data,
                       T, H, hp.layer_norm_eps);
            ggml_linear_f32(scratch, e.ad_l1_w, (const float *)e.ad_l1_b->data,
                            normed.data(), ad_mid.data(), H, A, T);
            for (int i = 0; i < T * A; i++) ad_mid[i] = ad_mid[i] > 0.f ? ad_mid[i] : 0.f;
            ggml_linear_f32(scratch, e.ad_l2_w, (const float *)e.ad_l2_b->data,
                            ad_mid.data(), ffn_out_v.data(), A, H, T);
            for (int i = 0; i < T * H; i++) hidden[i] += ffn_out_v[i];
        }
    }

    // 5. Global LayerNorm (Wav2Vec2EncoderStableLayerNorm: applied after all layers)
    layer_norm(hidden.data(), hidden.data(),
               (const float *)m.enc_ln_w->data, (const float *)m.enc_ln_b->data,
               T, H, hp.layer_norm_eps);

    // 6. LM head: Linear(H → vocab_size)
    int V = (int)hp.vocab_size;
    std::vector<float> logits(T * V);
    ggml_linear_f32(scratch, m.lm_w, (const float *)m.lm_b->data,
                    hidden.data(), logits.data(), H, V, T);

    // 7. CTC greedy decode
    std::string result;
    int prev_id = -1;
    for (int t = 0; t < T; t++) {
        const float *lv = logits.data() + t * V;
        int best_id = (int)(std::max_element(lv, lv + V) - lv);
        if (best_id != prev_id) {
            if (best_id != (int)hp.pad_token_id && best_id < (int)m.vocab.size()) {
                const std::string &tok = m.vocab[best_id];
                if (tok == "|")                     result += ' ';
                else if (tok != "<unk>" && tok != "<s>" && tok != "</s>")
                    result += tok;
            }
            prev_id = best_id;
        }
    }

    auto lo = result.find_first_not_of(' ');
    auto hi = result.find_last_not_of(' ');
    if (lo == std::string::npos) return "";
    return result.substr(lo, hi - lo + 1);
}

// ===========================================================================
// WAV reader
// ===========================================================================

struct wav_header {
    char     riff[4];
    uint32_t chunk_size;
    char     wave[4];
    char     fmt[4];
    uint32_t subchunk1_size;
    uint16_t audio_format;
    uint16_t num_channels;
    uint32_t sample_rate;
    uint32_t byte_rate;
    uint16_t block_align;
    uint16_t bits_per_sample;
};

static bool read_wav_internal(const char *path, std::vector<float> &samples, int &sample_rate)
{
    FILE *f = fopen(path, "rb");
    if (!f) { fprintf(stderr, "[error] cannot open WAV: %s\n", path); return false; }

    wav_header h;
    if (fread(&h, sizeof(h), 1, f) != 1) { fclose(f); return false; }
    if (strncmp(h.riff, "RIFF", 4) || strncmp(h.wave, "WAVE", 4)) {
        fprintf(stderr, "[error] not a RIFF/WAVE file: %s\n", path);
        fclose(f); return false;
    }
    if (h.audio_format != 1) {
        fprintf(stderr, "[error] only PCM WAV supported (format=%d)\n", h.audio_format);
        fclose(f); return false;
    }
    if (h.bits_per_sample != 16) {
        fprintf(stderr, "[error] only 16-bit WAV supported (%d-bit)\n", h.bits_per_sample);
        fclose(f); return false;
    }

    char chunk_id[4]; uint32_t chunk_sz;
    while (fread(chunk_id, 4, 1, f) == 1 && fread(&chunk_sz, 4, 1, f) == 1) {
        if (strncmp(chunk_id, "data", 4) == 0) break;
        fseek(f, (long)chunk_sz, SEEK_CUR);
    }

    size_t n_frames = chunk_sz / (h.num_channels * (h.bits_per_sample / 8));
    std::vector<int16_t> raw(n_frames * h.num_channels);
    if (fread(raw.data(), sizeof(int16_t), raw.size(), f) != raw.size())
        fprintf(stderr, "[warn] short read on WAV data\n");
    fclose(f);

    sample_rate = (int)h.sample_rate;
    samples.resize(n_frames);
    for (size_t i = 0; i < n_frames; i++) {
        float s = 0.f;
        for (int c = 0; c < (int)h.num_channels; c++) s += raw[i * h.num_channels + c];
        samples[i] = s / (32768.f * h.num_channels);
    }
    return true;
}

// ===========================================================================
// Public C API implementation
// ===========================================================================

extern "C" {

struct wav2vec2_params wav2vec2_default_params(void)
{
    struct wav2vec2_params p;
    p.n_threads      = 1;
    p.n_max_samples  = 0;
    p.use_gpu        = false;
    p.gpu_device     = 0;
    p.print_timings  = false;
    p.print_model_info = true;
    return p;
}

struct wav2vec2_context * wav2vec2_init(const char *path_model,
                                        struct wav2vec2_params params)
{
    auto *ctx = new wav2vec2_context();
    ctx->params = params;

    if (!wav2vec2_model_load(path_model, ctx->model, params.print_model_info)) {
        delete ctx;
        return nullptr;
    }
    return ctx;
}

void wav2vec2_free(struct wav2vec2_context *ctx)
{
    if (!ctx) return;
    if (ctx->model.ctx) ggml_free(ctx->model.ctx);
    delete ctx;
}

int wav2vec2_full(struct wav2vec2_context *ctx,
                  const float *samples, int n_samples)
{
    if (!ctx || !samples || n_samples <= 0) return -1;

    auto t0 = std::chrono::steady_clock::now();

    g_linear_threads = std::max(1, ctx->params.n_threads);
    ctx->text = wav2vec2_forward(*ctx, samples, n_samples);

    if (ctx->params.print_timings) {
        auto t1 = std::chrono::steady_clock::now();
        double ms = std::chrono::duration<double, std::milli>(t1 - t0).count();
        double audio_s = (double)n_samples / 16000.0;
        fprintf(stderr, "[timing] %.0f ms  (audio=%.1f s, RTF=%.2f×)\n",
                ms, audio_s, ms / 1000.0 / audio_s);
    }
    return 0;
}

const char * wav2vec2_full_get_text(struct wav2vec2_context *ctx)
{
    if (!ctx) return nullptr;
    return ctx->text.c_str();
}

float wav2vec2_pcm_to_vad(const float *samples, int n_samples,
                           float threshold, int frame_len)
{
    if (!samples || n_samples <= 0) return -1.f;
    if (threshold <= 0.f) threshold = 0.02f;
    if (frame_len <= 0)   frame_len = 400;   // 25 ms at 16 kHz

    int n_frames  = n_samples / frame_len;
    if (n_frames == 0) return 0.f;

    int speech_frames = 0;
    for (int f = 0; f < n_frames; f++) {
        const float *frame = samples + f * frame_len;
        float rms = 0.f;
        for (int i = 0; i < frame_len; i++) rms += frame[i] * frame[i];
        rms = sqrtf(rms / frame_len);
        if (rms > threshold) speech_frames++;
    }
    return (float)speech_frames / (float)n_frames;
}

int wav2vec2_read_wav(const char *path,
                      float **out_samples, int *out_n, int *out_rate)
{
    if (!path || !out_samples || !out_n || !out_rate) return -1;
    std::vector<float> samples;
    int rate = 0;
    if (!read_wav_internal(path, samples, rate)) return -1;
    *out_n      = (int)samples.size();
    *out_rate   = rate;
    *out_samples = (float *)malloc(samples.size() * sizeof(float));
    if (!*out_samples) return -1;
    std::memcpy(*out_samples, samples.data(), samples.size() * sizeof(float));
    return 0;
}

void wav2vec2_pcm_free(float *samples) { free(samples); }

const char * wav2vec2_get_sysinfo(void)
{
    static char buf[512];
    snprintf(buf, sizeof(buf),
        "wav2vec2.cpp v%d.%d.%d | "
#if defined(WAV2VEC2_HAVE_NEON)
        "NEON "
#endif
#if defined(WAV2VEC2_HAVE_AVX2)
        "AVX2 "
#endif
#if defined(WAV2VEC2_HAVE_VSX)
        "VSX "
#endif
#if !defined(WAV2VEC2_HAVE_NEON) && !defined(WAV2VEC2_HAVE_AVX2) && !defined(WAV2VEC2_HAVE_VSX)
        "scalar "
#endif
        "| GPU:"
#if defined(WAV2VEC2_HAVE_METAL)
        " Metal"
#endif
#if defined(WAV2VEC2_HAVE_CUDA)
        " CUDA"
#endif
#if defined(WAV2VEC2_HAVE_VULKAN)
        " Vulkan"
#endif
#if defined(WAV2VEC2_HAVE_COREML)
        " CoreML"
#endif
#if !defined(WAV2VEC2_HAVE_METAL) && !defined(WAV2VEC2_HAVE_CUDA) && !defined(WAV2VEC2_HAVE_VULKAN)
        " none"
#endif
        ,
        WAV2VEC2_VERSION_MAJOR, WAV2VEC2_VERSION_MINOR, WAV2VEC2_VERSION_PATCH);
    return buf;
}

} // extern "C"
