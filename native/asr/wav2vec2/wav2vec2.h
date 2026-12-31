/**
 * wav2vec2.h — Public C API for wav2vec2.cpp
 *
 * CTC inference for any Wav2Vec2ForCTC model loaded from a GGUF file.
 * Pure C interface — safe to call from C, C++, Swift, Python ctypes, etc.
 *
 * Typical usage:
 *
 *   struct wav2vec2_params p = wav2vec2_default_params();
 *   wav2vec2_context *ctx = wav2vec2_init("model.gguf", p);
 *
 *   float *samples; int n_samples, sr;
 *   wav2vec2_read_wav("audio.wav", &samples, &n_samples, &sr);
 *
 *   wav2vec2_full(ctx, samples, n_samples);
 *   printf("%s\n", wav2vec2_full_get_text(ctx));
 *
 *   wav2vec2_pcm_free(samples);
 *   wav2vec2_free(ctx);
 */

#ifndef WAV2VEC2_H
#define WAV2VEC2_H

#include <stdint.h>
#include <stdbool.h>

#ifdef __cplusplus
extern "C" {
#endif

// ---------------------------------------------------------------------------
// Version
// ---------------------------------------------------------------------------

#define WAV2VEC2_VERSION_MAJOR 0
#define WAV2VEC2_VERSION_MINOR 1
#define WAV2VEC2_VERSION_PATCH 0

// ---------------------------------------------------------------------------
// Opaque context
// ---------------------------------------------------------------------------

struct wav2vec2_context;

// ---------------------------------------------------------------------------
// Init parameters
// ---------------------------------------------------------------------------

struct wav2vec2_params {
    // Number of CPU threads to use for inference (default: 1)
    int   n_threads;

    // Maximum audio length in samples that can be passed to wav2vec2_full().
    // Determines pre-allocation size of internal buffers.
    // 0 = no pre-allocation (buffers sized per-call).
    int   n_max_samples;

    // Attempt to use GPU acceleration if available (Metal / CUDA / Vulkan).
    bool  use_gpu;

    // Select GPU device index (0 = first, default).
    int   gpu_device;

    // Print backend + timing info to stderr after each wav2vec2_full() call.
    bool  print_timings;

    // Print model architecture info on load.
    bool  print_model_info;
};

/** Return default parameters (safe starting point). */
struct wav2vec2_params wav2vec2_default_params(void);

// ---------------------------------------------------------------------------
// Lifecycle
// ---------------------------------------------------------------------------

/**
 * Load a GGUF model from disk and return an inference context.
 * Returns NULL on failure (error printed to stderr).
 */
struct wav2vec2_context * wav2vec2_init(
    const char              * path_model,
    struct wav2vec2_params    params);

/**
 * Free all resources associated with a context.
 * Safe to call with NULL.
 */
void wav2vec2_free(struct wav2vec2_context * ctx);

// ---------------------------------------------------------------------------
// Inference
// ---------------------------------------------------------------------------

/**
 * Run CTC inference on n_samples of 16 kHz mono PCM audio.
 *
 * Returns 0 on success, non-zero on error.
 * The result text is owned by ctx and remains valid until the next
 * wav2vec2_full() call or wav2vec2_free().
 */
int wav2vec2_full(
    struct wav2vec2_context * ctx,
    const float             * samples,
    int                       n_samples);

/**
 * Return the UTF-8 text produced by the last wav2vec2_full() call.
 * Returns NULL if wav2vec2_full() has not been called yet or failed.
 */
const char * wav2vec2_full_get_text(struct wav2vec2_context * ctx);

// ---------------------------------------------------------------------------
// Voice Activity Detection
// ---------------------------------------------------------------------------

/**
 * Estimate the fraction of speech frames in the audio using an energy-based
 * RMS VAD.
 *
 * @param samples     16 kHz mono PCM
 * @param n_samples   number of samples
 * @param threshold   RMS energy threshold above which a frame is "speech"
 *                    (typical: 0.01 – 0.05). Pass 0 to use the default (0.02).
 * @param frame_len   frame length in samples (typical: 400 = 25 ms at 16 kHz).
 *                    Pass 0 to use the default (400).
 *
 * @return fraction of frames classified as speech in [0.0, 1.0],
 *         or -1.0 on error.
 */
float wav2vec2_pcm_to_vad(
    const float * samples,
    int           n_samples,
    float         threshold,
    int           frame_len);

// ---------------------------------------------------------------------------
// Audio I/O helpers
// ---------------------------------------------------------------------------

/**
 * Read a 16-bit PCM WAV file into a heap-allocated float array.
 * Multi-channel audio is mixed down to mono.
 * The caller must free the buffer with wav2vec2_pcm_free().
 *
 * @param path          WAV file path
 * @param out_samples   receives pointer to the float sample buffer
 * @param out_n_samples receives number of samples
 * @param out_sample_rate receives the file's sample rate (Hz)
 *
 * Returns 0 on success, non-zero on error.
 */
int wav2vec2_read_wav(
    const char * path,
    float     ** out_samples,
    int        * out_n_samples,
    int        * out_sample_rate);

/**
 * Free a sample buffer returned by wav2vec2_read_wav().
 * Safe to call with NULL.
 */
void wav2vec2_pcm_free(float * samples);

// ---------------------------------------------------------------------------
// Diagnostics
// ---------------------------------------------------------------------------

/**
 * Return a human-readable string describing the build: platform, SIMD
 * capabilities, and compiled-in GPU backends.
 * The returned string is statically allocated — do not free.
 */
const char * wav2vec2_get_sysinfo(void);

#ifdef __cplusplus
}
#endif

#endif /* WAV2VEC2_H */
