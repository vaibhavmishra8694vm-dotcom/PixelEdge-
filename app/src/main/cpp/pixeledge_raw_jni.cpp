#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <limits>
#include <memory>
#include <string>
#include <vector>

#include "libraw/libraw.h"

namespace {

constexpr const char* kTag = "PixelEdgeLibRaw";

// Safe hard cap against malicious/corrupt dimensions causing integer overflow or OOM.
constexpr int64_t kMaxRawPixels = 100'000'000LL; // 100 MP guard

struct LibRawDeleter {
    void operator()(libraw_data_t* ptr) const noexcept {
        if (ptr != nullptr) {
            libraw_close(ptr);
        }
    }
};

using UniqueLibRaw = std::unique_ptr<libraw_data_t, LibRawDeleter>;

struct ProgressContext {
    JNIEnv* env = nullptr;
    jobject callback = nullptr; // owned JNI global reference
    jmethodID onProgressMethod = nullptr;
    jmethodID isCancelledMethod = nullptr;
    std::atomic<bool> cancelled{false};

    ProgressContext() = default;
    ProgressContext(const ProgressContext&) = delete;
    ProgressContext& operator=(const ProgressContext&) = delete;
    ProgressContext(ProgressContext&&) = delete;
    ProgressContext& operator=(ProgressContext&&) = delete;

    ~ProgressContext() noexcept {
        Release();
    }

    void Release() noexcept {
        if (env != nullptr && callback != nullptr) {
            env->DeleteGlobalRef(callback);
        }
        callback = nullptr;
        onProgressMethod = nullptr;
        isCancelledMethod = nullptr;
        env = nullptr;
    }
};

struct ProgressHandlerGuard {
    libraw_data_t* lr = nullptr;

    explicit ProgressHandlerGuard(libraw_data_t* ptr) noexcept : lr(ptr) {}
    ProgressHandlerGuard(const ProgressHandlerGuard&) = delete;
    ProgressHandlerGuard& operator=(const ProgressHandlerGuard&) = delete;

    void clear() noexcept {
        if (lr != nullptr) {
            libraw_set_progress_handler(lr, nullptr, nullptr);
            lr = nullptr;
        }
    }

    ~ProgressHandlerGuard() noexcept {
        clear();
    }
};

int MapProgressPercent(enum LibRaw_progress stage, int iteration, int expected) {
    float frac = 0.0f;
    float local = (expected > 0)
        ? std::clamp(static_cast<float>(iteration) / static_cast<float>(expected), 0.0f, 1.0f)
        : 0.0f;
    switch (stage) {
        case LIBRAW_PROGRESS_OPEN:
        case LIBRAW_PROGRESS_IDENTIFY:
            frac = 0.05f;
            break;
        case LIBRAW_PROGRESS_LOAD_RAW:
            frac = 0.10f + local * 0.35f;
            break;
        case LIBRAW_PROGRESS_RAW2_IMAGE:
        case LIBRAW_PROGRESS_REMOVE_ZEROES:
        case LIBRAW_PROGRESS_SCALE_COLORS:
            frac = 0.50f;
            break;
        case LIBRAW_PROGRESS_PRE_INTERPOLATE:
        case LIBRAW_PROGRESS_INTERPOLATE:
            frac = 0.55f + local * 0.30f;
            break;
        case LIBRAW_PROGRESS_CONVERT_RGB:
            frac = 0.88f + local * 0.07f;
            break;
        default:
            return -1;
    }
    return static_cast<int>(std::clamp(frac * 100.0f, 0.0f, 99.0f));
}

bool CheckCancelled(ProgressContext& ctx) {
    if (ctx.cancelled.load(std::memory_order_relaxed)) return true;
    if (ctx.env == nullptr || ctx.callback == nullptr || ctx.isCancelledMethod == nullptr) return false;

    jboolean isCancelled = ctx.env->CallBooleanMethod(ctx.callback, ctx.isCancelledMethod);
    if (ctx.env->ExceptionCheck()) {
        ctx.env->ExceptionClear();
        ctx.cancelled.store(true, std::memory_order_relaxed);
        return true;
    }
    if (isCancelled) {
        ctx.cancelled.store(true, std::memory_order_relaxed);
        return true;
    }
    return false;
}

jstring SafeNewString(JNIEnv* env, const char* s, size_t maxLen = 256);

int NativeProgressCallback(void* data, enum LibRaw_progress stage, int iteration, int expected) {
    auto* ctx = static_cast<ProgressContext*>(data);
    if (ctx == nullptr) return 0;
    if (CheckCancelled(*ctx)) return 1;
    if (ctx->env == nullptr || ctx->callback == nullptr) return 0;

    int pct = MapProgressPercent(stage, iteration, expected);
    if (pct >= 0 && ctx->onProgressMethod != nullptr) {
        const char* stageName = libraw_strprogress(stage);
        jstring stageStr = SafeNewString(ctx->env, stageName ? stageName : "Decoding RAW", 128);
        if (stageStr != nullptr) {
            ctx->env->CallVoidMethod(ctx->callback, ctx->onProgressMethod, pct, stageStr);
            ctx->env->DeleteLocalRef(stageStr);
            if (ctx->env->ExceptionCheck()) {
                ctx->env->ExceptionClear();
                ctx->cancelled.store(true, std::memory_order_relaxed);
                return 1;
            }
        } else if (ctx->env->ExceptionCheck()) {
            ctx->env->ExceptionClear();
        }
    }
    return 0;
}

void InitProgressContext(ProgressContext& ctx, JNIEnv* env, jobject callbackObj) noexcept {
    ctx.Release();
    ctx.cancelled.store(false, std::memory_order_relaxed);
    if (env == nullptr || callbackObj == nullptr) return;

    jclass cls = env->GetObjectClass(callbackObj);
    if (cls == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return;
    }

    jobject globalCallback = env->NewGlobalRef(callbackObj);
    if (globalCallback == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->DeleteLocalRef(cls);
        return;
    }

    ctx.env = env;
    ctx.callback = globalCallback;

    ctx.onProgressMethod = env->GetMethodID(cls, "onProgress", "(ILjava/lang/String;)V");
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        ctx.onProgressMethod = nullptr;
    }
    ctx.isCancelledMethod = env->GetMethodID(cls, "isCancelled", "()Z");
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        ctx.isCancelledMethod = nullptr;
    }
    env->DeleteLocalRef(cls);
}

std::string SafeJStringToUtf8(JNIEnv* env, jstring str) {
    if (env == nullptr || str == nullptr) return {};
    const char* chars = env->GetStringUTFChars(str, nullptr);
    if (chars == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return {};
    }
    std::string out(chars);
    env->ReleaseStringUTFChars(str, chars);
    return out;
}

std::string SanitizeToModifiedUtf8(const char* s, size_t maxLen) {
    if (s == nullptr || maxLen == 0) return {};
    std::string out;
    out.reserve(std::min<size_t>(maxLen, 64));

    auto appendReplacement = [&out]() {
        out.push_back('?');
    };
    auto appendModifiedCodePoint = [&out](uint32_t cp) {
        if (cp >= 0xD800 && cp <= 0xDFFF) {
            out.push_back('?');
        } else if (cp == 0) {
            // Do not emit embedded NUL in Modified UTF-8 C strings.
        } else if (cp <= 0x7F) {
            out.push_back(static_cast<char>(cp));
        } else if (cp <= 0x7FF) {
            out.push_back(static_cast<char>(0xC0 | (cp >> 6)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else if (cp <= 0xFFFF) {
            out.push_back(static_cast<char>(0xE0 | (cp >> 12)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else if (cp <= 0x10FFFF) {
            // Encode supplementary code points as UTF-16 surrogate pair in Modified UTF-8.
            uint32_t v = cp - 0x10000;
            uint32_t hi = 0xD800 + ((v >> 10) & 0x3FF);
            uint32_t lo = 0xDC00 + (v & 0x3FF);
            out.push_back(static_cast<char>(0xE0 | (hi >> 12)));
            out.push_back(static_cast<char>(0x80 | ((hi >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (hi & 0x3F)));
            out.push_back(static_cast<char>(0xE0 | (lo >> 12)));
            out.push_back(static_cast<char>(0x80 | ((lo >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (lo & 0x3F)));
        } else {
            out.push_back('?');
        }
    };

    const auto* bytes = reinterpret_cast<const unsigned char*>(s);
    size_t i = 0;
    while (i < maxLen && bytes[i] != 0) {
        unsigned char b0 = bytes[i];
        if (b0 < 0x80) {
            // Preserve printable ASCII and common whitespace; replace C0/DEL control bytes.
            if (b0 >= 0x20 && b0 != 0x7F) {
                out.push_back(static_cast<char>(b0));
            } else if (b0 == '\t' || b0 == '\n' || b0 == '\r') {
                out.push_back(' ');
            } else {
                appendReplacement();
            }
            ++i;
        } else if (b0 >= 0xC2 && b0 <= 0xDF && i + 1 < maxLen && bytes[i + 1] != 0) {
            unsigned char b1 = bytes[i + 1];
            if ((b1 & 0xC0) == 0x80) {
                uint32_t cp = ((b0 & 0x1F) << 6) | (b1 & 0x3F);
                appendModifiedCodePoint(cp);
                i += 2;
            } else {
                appendReplacement();
                ++i;
            }
        } else if (b0 >= 0xE0 && b0 <= 0xEF && i + 2 < maxLen && bytes[i + 1] != 0 && bytes[i + 2] != 0) {
            unsigned char b1 = bytes[i + 1];
            unsigned char b2 = bytes[i + 2];
            if ((b1 & 0xC0) == 0x80 && (b2 & 0xC0) == 0x80) {
                uint32_t cp = ((b0 & 0x0F) << 12) | ((b1 & 0x3F) << 6) | (b2 & 0x3F);
                if (cp >= 0x800 && !(cp >= 0xD800 && cp <= 0xDFFF)) {
                    appendModifiedCodePoint(cp);
                } else {
                    appendReplacement();
                }
                i += 3;
            } else {
                appendReplacement();
                ++i;
            }
        } else if (b0 >= 0xF0 && b0 <= 0xF4 && i + 3 < maxLen &&
                   bytes[i + 1] != 0 && bytes[i + 2] != 0 && bytes[i + 3] != 0) {
            unsigned char b1 = bytes[i + 1];
            unsigned char b2 = bytes[i + 2];
            unsigned char b3 = bytes[i + 3];
            if ((b1 & 0xC0) == 0x80 && (b2 & 0xC0) == 0x80 && (b3 & 0xC0) == 0x80) {
                uint32_t cp = ((b0 & 0x07) << 18) | ((b1 & 0x3F) << 12) | ((b2 & 0x3F) << 6) | (b3 & 0x3F);
                if (cp >= 0x10000 && cp <= 0x10FFFF) {
                    appendModifiedCodePoint(cp);
                } else {
                    appendReplacement();
                }
                i += 4;
            } else {
                appendReplacement();
                ++i;
            }
        } else {
            appendReplacement();
            ++i;
        }
    }
    return out;
}

jstring SafeNewString(JNIEnv* env, const char* s, size_t maxLen) {
    if (env == nullptr) return nullptr;
    std::string sanitized = SanitizeToModifiedUtf8(s, maxLen);
    jstring result = env->NewStringUTF(sanitized.c_str());
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return nullptr;
    }
    return result;
}

bool ClearJniExceptionIfAny(JNIEnv* env) noexcept {
    if (env != nullptr && env->ExceptionCheck()) {
        env->ExceptionClear();
        return true;
    }
    return false;
}

bool ValidateDimensions(int w, int h) {
    if (w <= 0 || h <= 0) return false;
    return static_cast<int64_t>(w) * static_cast<int64_t>(h) <= kMaxRawPixels;
}

jobject MakeProbeObject(JNIEnv* env, const libraw_data_t* lr, int errorCode) {
    jclass cls = env->FindClass("com/example/core/imaging/raw/RawNativeProbeData");
    if (cls == nullptr || ClearJniExceptionIfAny(env)) {
        if (cls != nullptr) env->DeleteLocalRef(cls);
        return nullptr;
    }
    jmethodID ctor = env->GetMethodID(
        cls,
        "<init>",
        "(IIIIIIIII[I[F[F[F[FIIIIFFFFLjava/lang/String;Ljava/lang/String;Ljava/lang/String;)V"
    );
    if (ctor == nullptr || ClearJniExceptionIfAny(env)) {
        env->DeleteLocalRef(cls);
        return nullptr;
    }

    jintArray cfa4 = env->NewIntArray(4);
    jfloatArray black4 = env->NewFloatArray(4);
    jfloatArray camMul4 = env->NewFloatArray(4);
    jfloatArray camXyz9 = env->NewFloatArray(9);
    jfloatArray rgbCam9 = env->NewFloatArray(9);
    if (!cfa4 || !black4 || !camMul4 || !camXyz9 || !rgbCam9 || ClearJniExceptionIfAny(env)) {
        if (cfa4) env->DeleteLocalRef(cfa4);
        if (black4) env->DeleteLocalRef(black4);
        if (camMul4) env->DeleteLocalRef(camMul4);
        if (camXyz9) env->DeleteLocalRef(camXyz9);
        if (rgbCam9) env->DeleteLocalRef(rgbCam9);
        env->DeleteLocalRef(cls);
        return nullptr;
    }

    jint cfaVals[4] = {-1, -1, -1, -1};
    jfloat blackVals[4] = {0.f, 0.f, 0.f, 0.f};
    jfloat mulVals[4] = {0.f, 0.f, 0.f, 0.f};
    jfloat camXyzVals[9] = {0.f};
    jfloat rgbCamVals[9] = {0.f};

    int isBayer = 0;
    int isXTrans = 0;
    int isFoveon = 0;
    int colors = 0;
    int rawW = 0, rawH = 0, w = 0, h = 0, topM = 0, leftM = 0;
    int maxLevel = 0;
    int flip = 0;
    float iso = 0.f, shutter = 0.f, aperture = 0.f, focal = 0.f;
    const char* make = "";
    const char* model = "";
    const char* lens = "";
    size_t makeMax = 0;
    size_t modelMax = 0;
    size_t lensMax = 0;

    if (lr != nullptr && errorCode == LIBRAW_SUCCESS) {
        colors = lr->idata.colors;
        isFoveon = lr->idata.is_foveon != 0 ? 1 : 0;
        isXTrans = (lr->idata.filters == 9) ? 1 : 0;
        isBayer = (!isFoveon && !isXTrans && lr->idata.filters > 1000 && colors == 3) ? 1 : 0;

        rawW = lr->sizes.raw_width;
        rawH = lr->sizes.raw_height;
        w = lr->sizes.width;
        h = lr->sizes.height;
        topM = lr->sizes.top_margin;
        leftM = lr->sizes.left_margin;
        flip = lr->sizes.flip;
        maxLevel = static_cast<int>(lr->color.maximum > 0 ? lr->color.maximum : lr->color.data_maximum);

        if (isBayer) {
            auto* mutableLr = const_cast<libraw_data_t*>(lr);
            // Active-area coordinates (0,0)..(1,1); map LibRaw channel 3 (G2) -> 1 (G).
            for (int row = 0; row < 2; ++row) {
                for (int col = 0; col < 2; ++col) {
                    int c = libraw_COLOR(mutableLr, row, col);
                    if (c == 3) c = 1;
                    cfaVals[row * 2 + col] = c;
                }
            }
        }

        // Compute effective 2x2 black level matching LibRaw adjust_bl():
        // base black + per-channel cblack[0..3] + optional 2x2 pattern cblack[6..9].
        const bool has2x2Repeat = (lr->color.cblack[4] == 2 && lr->color.cblack[5] == 2);
        const float baseBlack = static_cast<float>(lr->color.black);
        for (int row = 0; row < 2; ++row) {
            for (int col = 0; col < 2; ++col) {
                int idx = row * 2 + col;
                int ch = isBayer ? cfaVals[idx] : idx;
                if (ch < 0 || ch > 3) ch = 0;
                float b = baseBlack + static_cast<float>(lr->color.cblack[ch]);
                if (has2x2Repeat) {
                    b += static_cast<float>(lr->color.cblack[6 + idx]);
                } else if (lr->color.cblack[4] == 1 && lr->color.cblack[5] == 1) {
                    b += static_cast<float>(lr->color.cblack[6]);
                }
                blackVals[idx] = b;
            }
        }

        for (int i = 0; i < 4; ++i) {
            mulVals[i] = lr->color.cam_mul[i] > 0.f ? lr->color.cam_mul[i] : lr->color.pre_mul[i];
        }
        // LibRaw cam_xyz[3][3] maps XYZ (D65) -> Camera RGB (matches DNG ColorMatrix1 with D65=21).
        for (int r = 0; r < 3; ++r) {
            for (int c = 0; c < 3; ++c) {
                camXyzVals[r * 3 + c] = lr->color.cam_xyz[r][c];
                rgbCamVals[r * 3 + c] = lr->color.rgb_cam[r][c];
            }
        }

        iso = lr->other.iso_speed;
        shutter = lr->other.shutter;
        aperture = lr->other.aperture;
        focal = lr->other.focal_len;
        make = lr->idata.make;
        makeMax = sizeof(lr->idata.make);
        model = lr->idata.model;
        modelMax = sizeof(lr->idata.model);
        lens = lr->lens.Lens;
        lensMax = sizeof(lr->lens.Lens);
    }

    env->SetIntArrayRegion(cfa4, 0, 4, cfaVals);
    bool arrayErr = ClearJniExceptionIfAny(env);
    if (!arrayErr) {
        env->SetFloatArrayRegion(black4, 0, 4, blackVals);
        arrayErr = ClearJniExceptionIfAny(env);
    }
    if (!arrayErr) {
        env->SetFloatArrayRegion(camMul4, 0, 4, mulVals);
        arrayErr = ClearJniExceptionIfAny(env);
    }
    if (!arrayErr) {
        env->SetFloatArrayRegion(camXyz9, 0, 9, camXyzVals);
        arrayErr = ClearJniExceptionIfAny(env);
    }
    if (!arrayErr) {
        env->SetFloatArrayRegion(rgbCam9, 0, 9, rgbCamVals);
        arrayErr = ClearJniExceptionIfAny(env);
    }
    if (arrayErr) {
        env->DeleteLocalRef(cfa4);
        env->DeleteLocalRef(black4);
        env->DeleteLocalRef(camMul4);
        env->DeleteLocalRef(camXyz9);
        env->DeleteLocalRef(rgbCam9);
        env->DeleteLocalRef(cls);
        return nullptr;
    }

    jstring makeStr = SafeNewString(env, make, makeMax);
    jstring modelStr = SafeNewString(env, model, modelMax);
    jstring lensStr = SafeNewString(env, lens, lensMax);
    if (makeStr == nullptr) makeStr = SafeNewString(env, "", 0);
    if (modelStr == nullptr) modelStr = SafeNewString(env, "", 0);
    if (lensStr == nullptr) lensStr = SafeNewString(env, "", 0);

    jobject result = nullptr;
    if (makeStr != nullptr && modelStr != nullptr && lensStr != nullptr) {
        result = env->NewObject(
            cls,
            ctor,
            static_cast<jint>(errorCode),
            static_cast<jint>(rawW),
            static_cast<jint>(rawH),
            static_cast<jint>(w),
            static_cast<jint>(h),
            static_cast<jint>(topM),
            static_cast<jint>(leftM),
            static_cast<jint>(isBayer),
            static_cast<jint>(isXTrans),
            cfa4,
            black4,
            camMul4,
            camXyz9,
            rgbCam9,
            static_cast<jint>(maxLevel),
            static_cast<jint>(flip),
            static_cast<jint>(colors),
            static_cast<jint>(isFoveon),
            static_cast<jfloat>(iso),
            static_cast<jfloat>(shutter),
            static_cast<jfloat>(aperture),
            static_cast<jfloat>(focal),
            makeStr,
            modelStr,
            lensStr
        );
        if (ClearJniExceptionIfAny(env)) {
            result = nullptr;
        }
    }

    if (makeStr != nullptr) env->DeleteLocalRef(makeStr);
    if (modelStr != nullptr) env->DeleteLocalRef(modelStr);
    if (lensStr != nullptr) env->DeleteLocalRef(lensStr);
    env->DeleteLocalRef(cfa4);
    env->DeleteLocalRef(black4);
    env->DeleteLocalRef(camMul4);
    env->DeleteLocalRef(camXyz9);
    env->DeleteLocalRef(rgbCam9);
    env->DeleteLocalRef(cls);
    return result;
}

jobject MakeBayerResult(JNIEnv* env, int errorCode, int width, int height, jshortArray samples, jobject probe) {
    jclass cls = env->FindClass("com/example/core/imaging/raw/RawNativeBayerResult");
    if (cls == nullptr || ClearJniExceptionIfAny(env)) {
        if (cls != nullptr) env->DeleteLocalRef(cls);
        return nullptr;
    }
    jmethodID ctor = env->GetMethodID(
        cls,
        "<init>",
        "(III[SLcom/example/core/imaging/raw/RawNativeProbeData;)V"
    );
    if (ctor == nullptr || ClearJniExceptionIfAny(env)) {
        env->DeleteLocalRef(cls);
        return nullptr;
    }
    jobject obj = env->NewObject(cls, ctor, errorCode, width, height, samples, probe);
    if (ClearJniExceptionIfAny(env)) obj = nullptr;
    env->DeleteLocalRef(cls);
    return obj;
}

jobject MakeLinearRgbResult(JNIEnv* env, int errorCode, int width, int height, jshortArray rgb16, jobject probe) {
    jclass cls = env->FindClass("com/example/core/imaging/raw/RawNativeLinearRgbResult");
    if (cls == nullptr || ClearJniExceptionIfAny(env)) {
        if (cls != nullptr) env->DeleteLocalRef(cls);
        return nullptr;
    }
    jmethodID ctor = env->GetMethodID(
        cls,
        "<init>",
        "(III[SLcom/example/core/imaging/raw/RawNativeProbeData;)V"
    );
    if (ctor == nullptr || ClearJniExceptionIfAny(env)) {
        env->DeleteLocalRef(cls);
        return nullptr;
    }
    jobject obj = env->NewObject(cls, ctor, errorCode, width, height, rgb16, probe);
    if (ClearJniExceptionIfAny(env)) obj = nullptr;
    env->DeleteLocalRef(cls);
    return obj;
}

} // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_example_core_imaging_raw_JniLibRawBridge_nativeGetVersion(JNIEnv* env, jobject /* thiz */) {
    return SafeNewString(env, libraw_version(), 64);
}

JNIEXPORT jobject JNICALL
Java_com_example_core_imaging_raw_JniLibRawBridge_nativeProbeFile(
    JNIEnv* env,
    jobject /* thiz */,
    jstring filePath
) {
    try {
        std::string path = SafeJStringToUtf8(env, filePath);
        if (path.empty()) return MakeProbeObject(env, nullptr, LIBRAW_IO_ERROR);

        UniqueLibRaw lr(libraw_init(0));
        if (!lr) return MakeProbeObject(env, nullptr, LIBRAW_UNSUFFICIENT_MEMORY);

        int rc = libraw_open_file(lr.get(), path.c_str());
        if (rc != LIBRAW_SUCCESS) return MakeProbeObject(env, lr.get(), rc);

        rc = libraw_adjust_sizes_info_only(lr.get());
        if (rc != LIBRAW_SUCCESS) return MakeProbeObject(env, lr.get(), rc);

        if (!ValidateDimensions(lr->sizes.raw_width, lr->sizes.raw_height) ||
            !ValidateDimensions(lr->sizes.width, lr->sizes.height)) {
            return MakeProbeObject(env, lr.get(), LIBRAW_TOO_BIG);
        }

        return MakeProbeObject(env, lr.get(), LIBRAW_SUCCESS);
    } catch (...) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "Exception inside nativeProbeFile");
        return MakeProbeObject(env, nullptr, LIBRAW_UNSPECIFIED_ERROR);
    }
}

JNIEXPORT jobject JNICALL
Java_com_example_core_imaging_raw_JniLibRawBridge_nativeDecodeBayer(
    JNIEnv* env,
    jobject /* thiz */,
    jstring filePath,
    jobject progressCallback
) {
    try {
        std::string path = SafeJStringToUtf8(env, filePath);
        if (path.empty()) return MakeBayerResult(env, LIBRAW_IO_ERROR, 0, 0, nullptr, nullptr);

        ProgressContext pctx;
        UniqueLibRaw lr(libraw_init(0));
        if (!lr) return MakeBayerResult(env, LIBRAW_UNSUFFICIENT_MEMORY, 0, 0, nullptr, nullptr);

        InitProgressContext(pctx, env, progressCallback);
        libraw_set_progress_handler(lr.get(), NativeProgressCallback, &pctx);
        ProgressHandlerGuard progressGuard(lr.get());

        int rc = libraw_open_file(lr.get(), path.c_str());
        if (rc != LIBRAW_SUCCESS) return MakeBayerResult(env, rc, 0, 0, nullptr, nullptr);

        rc = libraw_adjust_sizes_info_only(lr.get());
        if (rc != LIBRAW_SUCCESS) return MakeBayerResult(env, rc, 0, 0, nullptr, nullptr);

        if (!ValidateDimensions(lr->sizes.raw_width, lr->sizes.raw_height) ||
            !ValidateDimensions(lr->sizes.width, lr->sizes.height)) {
            return MakeBayerResult(env, LIBRAW_TOO_BIG, 0, 0, nullptr, nullptr);
        }

        if (lr->idata.is_foveon != 0 || lr->idata.filters == 9 ||
            lr->idata.filters <= 1000 || lr->idata.colors != 3) {
            return MakeBayerResult(env, LIBRAW_FILE_UNSUPPORTED, 0, 0, nullptr, MakeProbeObject(env, lr.get(), LIBRAW_SUCCESS));
        }

        rc = libraw_unpack(lr.get());
        if (rc != LIBRAW_SUCCESS) return MakeBayerResult(env, rc, 0, 0, nullptr, nullptr);

        if (lr->rawdata.raw_image == nullptr) {
            return MakeBayerResult(env, LIBRAW_DATA_ERROR, 0, 0, nullptr, nullptr);
        }

        const int rawW = lr->sizes.raw_width;
        const int rawH = lr->sizes.raw_height;
        const int topM = std::clamp<int>(lr->sizes.top_margin, 0, std::max(0, rawH - 1));
        const int leftM = std::clamp<int>(lr->sizes.left_margin, 0, std::max(0, rawW - 1));
        const int w = std::min<int>(lr->sizes.width, rawW - leftM);
        const int h = std::min<int>(lr->sizes.height, rawH - topM);
        if (!ValidateDimensions(w, h)) {
            return MakeBayerResult(env, LIBRAW_TOO_BIG, 0, 0, nullptr, nullptr);
        }

        const int64_t totalPixels = static_cast<int64_t>(w) * static_cast<int64_t>(h);
        if (totalPixels > std::numeric_limits<jsize>::max()) {
            return MakeBayerResult(env, LIBRAW_TOO_BIG, 0, 0, nullptr, nullptr);
        }

        const size_t pitchBytes = lr->sizes.raw_pitch > 0
            ? static_cast<size_t>(lr->sizes.raw_pitch)
            : static_cast<size_t>(rawW) * sizeof(ushort);
        const size_t strideShorts = pitchBytes / sizeof(ushort);
        if (strideShorts < static_cast<size_t>(leftM + w)) {
            return MakeBayerResult(env, LIBRAW_DATA_ERROR, 0, 0, nullptr, nullptr);
        }

        jshortArray samples = env->NewShortArray(static_cast<jsize>(totalPixels));
        if (samples == nullptr) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            return MakeBayerResult(env, LIBRAW_UNSUFFICIENT_MEMORY, 0, 0, nullptr, nullptr);
        }

        const ushort* src = lr->rawdata.raw_image;
        // Handle rare >2x2 per-pixel black pattern residuals safely row-by-row without allocating a full duplicate buffer.
        const unsigned patH = lr->color.cblack[4];
        const unsigned patW = lr->color.cblack[5];
        const bool hasLargePattern = (patH > 0 && patW > 0 && !(patH == 2 && patW == 2) && !(patH == 1 && patW == 1));
        int minPat = 0;
        if (hasLargePattern) {
            minPat = static_cast<int>(lr->color.cblack[6]);
            const unsigned count = std::min(patH * patW, static_cast<unsigned>(LIBRAW_CBLACK_SIZE - 6));
            for (unsigned i = 1; i < count; ++i) {
                minPat = std::min(minPat, static_cast<int>(lr->color.cblack[6 + i]));
            }
        }

        std::vector<jshort> rowBuf(static_cast<size_t>(w));
        for (int y = 0; y < h; ++y) {
            if ((y & 63) == 0 && CheckCancelled(pctx)) {
                env->DeleteLocalRef(samples);
                return MakeBayerResult(env, LIBRAW_CANCELLED_BY_CALLBACK, 0, 0, nullptr, nullptr);
            }
            const ushort* srcRow = src + static_cast<size_t>(topM + y) * strideShorts + static_cast<size_t>(leftM);
            if (!hasLargePattern) {
                static_assert(sizeof(jshort) == sizeof(ushort), "Expected 16-bit short");
                env->SetShortArrayRegion(samples, y * w, w, reinterpret_cast<const jshort*>(srcRow));
            } else {
                const unsigned py = static_cast<unsigned>(y) % patH;
                for (int x = 0; x < w; ++x) {
                    const unsigned px = static_cast<unsigned>(x) % patW;
                    const unsigned idx = 6 + py * patW + px;
                    const int delta = (idx < LIBRAW_CBLACK_SIZE)
                        ? static_cast<int>(lr->color.cblack[idx]) - minPat
                        : 0;
                    const int adj = std::clamp(static_cast<int>(srcRow[x]) - delta, 0, 65535);
                    rowBuf[static_cast<size_t>(x)] = static_cast<jshort>(adj);
                }
                env->SetShortArrayRegion(samples, y * w, w, rowBuf.data());
            }
            if (ClearJniExceptionIfAny(env)) {
                env->DeleteLocalRef(samples);
                return MakeBayerResult(env, LIBRAW_DATA_ERROR, 0, 0, nullptr, nullptr);
            }
        }

        jobject probe = MakeProbeObject(env, lr.get(), LIBRAW_SUCCESS);
        if (ClearJniExceptionIfAny(env)) {
            if (probe != nullptr) env->DeleteLocalRef(probe);
            probe = nullptr;
        }
        // Unregister progress handler before freeing LibRaw memory and returning Java array.
        progressGuard.clear();
        lr.reset();
        jobject out = MakeBayerResult(env, LIBRAW_SUCCESS, w, h, samples, probe);
        if (probe != nullptr) env->DeleteLocalRef(probe);
        env->DeleteLocalRef(samples);
        return out;
    } catch (...) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "Exception inside nativeDecodeBayer");
        return MakeBayerResult(env, LIBRAW_UNSPECIFIED_ERROR, 0, 0, nullptr, nullptr);
    }
}

JNIEXPORT jobject JNICALL
Java_com_example_core_imaging_raw_JniLibRawBridge_nativeDecodeLinearRgb16(
    JNIEnv* env,
    jobject /* thiz */,
    jstring filePath,
    jobject progressCallback
) {
    try {
        std::string path = SafeJStringToUtf8(env, filePath);
        if (path.empty()) return MakeLinearRgbResult(env, LIBRAW_IO_ERROR, 0, 0, nullptr, nullptr);

        ProgressContext pctx;
        UniqueLibRaw lr(libraw_init(0));
        if (!lr) return MakeLinearRgbResult(env, LIBRAW_UNSUFFICIENT_MEMORY, 0, 0, nullptr, nullptr);

        InitProgressContext(pctx, env, progressCallback);
        libraw_set_progress_handler(lr.get(), NativeProgressCallback, &pctx);
        ProgressHandlerGuard progressGuard(lr.get());

        int rc = libraw_open_file(lr.get(), path.c_str());
        if (rc != LIBRAW_SUCCESS) return MakeLinearRgbResult(env, rc, 0, 0, nullptr, nullptr);

        if (!ValidateDimensions(lr->sizes.raw_width, lr->sizes.raw_height) ||
            !ValidateDimensions(lr->sizes.width, lr->sizes.height)) {
            return MakeLinearRgbResult(env, LIBRAW_TOO_BIG, 0, 0, nullptr, nullptr);
        }

        // Configure strictly linear 16-bit sRGB output without auto-brightness or orientation flip.
        lr->params.output_bps = 16;
        lr->params.output_color = 1; // sRGB
        lr->params.gamm[0] = 1.0;    // linear power
        lr->params.gamm[1] = 1.0;    // linear slope
        lr->params.no_auto_bright = 1;
        lr->params.use_camera_wb = 1;
        lr->params.use_camera_matrix = 1;
        lr->params.user_flip = 0;    // orientation applied uniformly in Kotlin pipeline

        rc = libraw_unpack(lr.get());
        if (rc != LIBRAW_SUCCESS) return MakeLinearRgbResult(env, rc, 0, 0, nullptr, nullptr);

        // Capture metadata (including original sizes.flip & black levels) BEFORE dcraw_process() mutates them.
        jobject probe = MakeProbeObject(env, lr.get(), LIBRAW_SUCCESS);
        // Force unrotated output pixels so orientation is applied exactly once in Kotlin.
        lr->sizes.flip = 0;

        rc = libraw_dcraw_process(lr.get());
        if (rc != LIBRAW_SUCCESS) {
            return MakeLinearRgbResult(env, rc, 0, 0, nullptr, probe);
        }

        if (CheckCancelled(pctx)) {
            return MakeLinearRgbResult(env, LIBRAW_CANCELLED_BY_CALLBACK, 0, 0, nullptr, probe);
        }

        int memErr = LIBRAW_SUCCESS;
        libraw_processed_image_t* img = libraw_dcraw_make_mem_image(lr.get(), &memErr);
        // Unregister progress handler and immediately release LibRaw buffers before allocating output array.
        progressGuard.clear();
        lr.reset();

        if (img == nullptr || memErr != LIBRAW_SUCCESS) {
            if (img != nullptr) libraw_dcraw_clear_mem(img);
            return MakeLinearRgbResult(env, memErr != LIBRAW_SUCCESS ? memErr : LIBRAW_DATA_ERROR, 0, 0, nullptr, probe);
        }

        if (CheckCancelled(pctx)) {
            libraw_dcraw_clear_mem(img);
            return MakeLinearRgbResult(env, LIBRAW_CANCELLED_BY_CALLBACK, 0, 0, nullptr, probe);
        }

        if (img->type != LIBRAW_IMAGE_BITMAP || img->colors != 3 || img->bits != 16 ||
            !ValidateDimensions(img->width, img->height)) {
            libraw_dcraw_clear_mem(img);
            return MakeLinearRgbResult(env, LIBRAW_DATA_ERROR, 0, 0, nullptr, probe);
        }

        const int64_t expectedShorts = static_cast<int64_t>(img->width) * static_cast<int64_t>(img->height) * 3LL;
        const size_t expectedBytes = static_cast<size_t>(expectedShorts) * sizeof(uint16_t);
        if (expectedShorts > std::numeric_limits<jsize>::max() || img->data_size < expectedBytes) {
            libraw_dcraw_clear_mem(img);
            return MakeLinearRgbResult(env, LIBRAW_DATA_ERROR, 0, 0, nullptr, probe);
        }

        jshortArray outArr = env->NewShortArray(static_cast<jsize>(expectedShorts));
        if (outArr == nullptr) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            libraw_dcraw_clear_mem(img);
            return MakeLinearRgbResult(env, LIBRAW_UNSUFFICIENT_MEMORY, 0, 0, nullptr, probe);
        }

        const int w = img->width;
        const int h = img->height;
        env->SetShortArrayRegion(
            outArr,
            0,
            static_cast<jsize>(expectedShorts),
            reinterpret_cast<const jshort*>(img->data)
        );
        libraw_dcraw_clear_mem(img);
        if (ClearJniExceptionIfAny(env)) {
            env->DeleteLocalRef(outArr);
            jobject errObj = MakeLinearRgbResult(env, LIBRAW_DATA_ERROR, 0, 0, nullptr, probe);
            if (probe != nullptr) env->DeleteLocalRef(probe);
            return errObj;
        }

        jobject out = MakeLinearRgbResult(env, LIBRAW_SUCCESS, w, h, outArr, probe);
        if (probe != nullptr) env->DeleteLocalRef(probe);
        env->DeleteLocalRef(outArr);
        return out;
    } catch (...) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "Exception inside nativeDecodeLinearRgb16");
        return MakeLinearRgbResult(env, LIBRAW_UNSPECIFIED_ERROR, 0, 0, nullptr, nullptr);
    }
}

} // extern "C"
