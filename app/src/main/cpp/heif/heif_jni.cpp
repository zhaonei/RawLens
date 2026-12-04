// SPDX-FileCopyrightText: 2026 RawLens contributors
// SPDX-License-Identifier: GPL-3.0-or-later
//
// 10-bit HEIF still encoder (HEVC Main10 through libheif/x265).
//
// Input is the developed, display-referred 16-bit RGB frame the JXL path
// already produces (half-float RGBA, top-down, native order). The bridge
// converts it to limited-range 10-bit YCbCr (Display P3 primaries, sRGB
// transfer, BT.2020 non-constant matrix), encodes one HEVC image and writes
// the HEIC container straight into the caller's file descriptor.
//
// Everything here is stateless: the Kotlin side owns the MediaStore entry and
// the developed buffer, so a failure simply throws the returned message.

#include <jni.h>
#include <android/log.h>
#include <unistd.h>

#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <new>

#include <libheif/heif.h>

#define HEIF_TAG "RawLensHeif"

namespace {

constexpr int kBitDepth = 10;
// Limited-range 10-bit codes: Y 64..940, Cb/Cr 64..960 (centre 512).
constexpr float kYOffset = 64.0f;
constexpr float kYScale = 876.0f;
constexpr float kCOffset = 512.0f;
constexpr float kCScale = 896.0f;

// YCbCr matrix coefficients are chosen per output space below: BT.2020 for
// Display P3, BT.709 for sRGB, matching the NCLX matrix that is written.

inline float halfToFloat(uint16_t h) {
    const uint32_t sign = (h & 0x8000u) << 16;
    uint32_t exponent = (h >> 10) & 0x1Fu;
    uint32_t mantissa = h & 0x03FFu;
    uint32_t bits;
    if (exponent == 0) {
        if (mantissa == 0) {
            bits = sign;
        } else {
            exponent = 127 - 15 + 1;
            while ((mantissa & 0x0400u) == 0) {
                mantissa <<= 1;
                exponent--;
            }
            mantissa &= 0x03FFu;
            bits = sign | (exponent << 23) | (mantissa << 13);
        }
    } else if (exponent == 0x1F) {
        bits = sign | 0x7F800000u | (mantissa << 13);
    } else {
        bits = sign | ((exponent + 127 - 15) << 23) | (mantissa << 13);
    }
    float value;
    std::memcpy(&value, &bits, sizeof(value));
    return value;
}

inline uint16_t toCode(float value, float offset, float scale) {
    if (!std::isfinite(value)) value = 0.0f;
    float code = offset + value * scale;
    if (code < 0.0f) code = 0.0f;
    if (code > 1023.0f) code = 1023.0f;
    return static_cast<uint16_t>(std::lround(code));
}

struct BufferSink {
    int fd;
    bool failed;
};

heif_error writeToFd(heif_context*, const void* data, size_t size, void* userdata) {
    auto* sink = static_cast<BufferSink*>(userdata);
    const auto* bytes = static_cast<const uint8_t*>(data);
    size_t written = 0;
    while (written < size) {
        ssize_t n = ::write(sink->fd, bytes + written, size - written);
        if (n <= 0) {
            sink->failed = true;
            return heif_error{heif_error_Encoding_error, heif_suberror_Cannot_write_output_data,
                              "HEIF write failed"};
        }
        written += static_cast<size_t>(n);
    }
    // libheif rejects a successful writer callback whose error text is null
    // ("heif_writer callback returned a null error text"), so success carries
    // an empty message rather than nullptr.
    return heif_error{heif_error_Ok, heif_suberror_Unspecified, ""};
}

jstring errorString(JNIEnv* env, const char* prefix, heif_error error) {
    char buffer[512];
    std::snprintf(buffer, sizeof(buffer), "%s: %s (%d/%d)", prefix,
                  error.message ? error.message : "unknown", error.code, error.subcode);
    __android_log_print(ANDROID_LOG_WARN, HEIF_TAG, "%s", buffer);
    return env->NewStringUTF(buffer);
}

}  // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_matthew_rawlens_NativeHeifEncoder_nativeEncode(
    JNIEnv* env, jclass, jobject rgbaBuffer, jint width, jint height,
    jint quality, jbyteArray exifArray, jint fd, jboolean displayP3, jint orientation) {
    if (rgbaBuffer == nullptr || width <= 0 || height <= 0 || fd < 0) {
        return env->NewStringUTF("HEIF: invalid input");
    }
    auto* source = static_cast<uint8_t*>(env->GetDirectBufferAddress(rgbaBuffer));
    const jlong capacity = env->GetDirectBufferCapacity(rgbaBuffer);
    const jlong needed = static_cast<jlong>(width) * height * 8;
    if (source == nullptr || capacity < needed) {
        return env->NewStringUTF("HEIF: developed buffer missing or too small");
    }

    heif_context* ctx = heif_context_alloc();
    if (ctx == nullptr) return env->NewStringUTF("HEIF: context allocation failed");
    heif_image* image = nullptr;
    heif_image_handle* handle = nullptr;
    heif_encoder* encoder = nullptr;
    heif_color_profile_nclx* nclx = nullptr;
    const char* failure = nullptr;

    heif_error err = heif_context_get_encoder_for_format(ctx, heif_compression_HEVC, &encoder);
    if (err.code != heif_error_Ok) {
        jstring message = errorString(env, "HEIF: no HEVC encoder", err);
        heif_context_free(ctx);
        return message;
    }
    heif_encoder_set_lossy_quality(encoder, quality <= 0 ? 90 : quality);
    heif_encoder_set_parameter_string(encoder, "preset", "medium");
    heif_encoder_set_parameter_string(encoder, "chroma", "420");

    err = heif_image_create(width, height, heif_colorspace_YCbCr, heif_chroma_420, &image);
    if (err.code == heif_error_Ok) {
        err = heif_image_add_plane(image, heif_channel_Y, width, height, kBitDepth);
    }
    if (err.code == heif_error_Ok) {
        err = heif_image_add_plane(image, heif_channel_Cb, (width + 1) / 2, (height + 1) / 2, kBitDepth);
    }
    if (err.code == heif_error_Ok) {
        err = heif_image_add_plane(image, heif_channel_Cr, (width + 1) / 2, (height + 1) / 2, kBitDepth);
    }
    if (err.code != heif_error_Ok) {
        jstring message = errorString(env, "HEIF: image allocation", err);
        if (image) heif_image_release(image);
        heif_encoder_release(encoder);
        heif_context_free(ctx);
        return message;
    }

    int yStride = 0, cbStride = 0, crStride = 0;
    auto* yPlane = reinterpret_cast<uint16_t*>(heif_image_get_plane(image, heif_channel_Y, &yStride));
    auto* cbPlane = reinterpret_cast<uint16_t*>(heif_image_get_plane(image, heif_channel_Cb, &cbStride));
    auto* crPlane = reinterpret_cast<uint16_t*>(heif_image_get_plane(image, heif_channel_Cr, &crStride));
    const int yStrideCodes = yStride / 2;
    const int cStrideCodes = cbStride / 2;

    const float kr = displayP3 ? 0.2627f : 0.2126f;
    const float kb = displayP3 ? 0.0593f : 0.0722f;
    const float kg = 1.0f - kr - kb;
    const auto* src16 = reinterpret_cast<const uint16_t*>(source);
    for (int y = 0; y < height; ++y) {
        const uint16_t* row = src16 + static_cast<long>(y) * width * 4;
        for (int x = 0; x < width; ++x) {
            const float r = halfToFloat(row[x * 4 + 0]);
            const float g = halfToFloat(row[x * 4 + 1]);
            const float b = halfToFloat(row[x * 4 + 2]);
            const float luma = kr * r + kg * g + kb * b;
            yPlane[y * yStrideCodes + x] = toCode(luma, kYOffset, kYScale);
            if ((y & 1) == 0 && (x & 1) == 0) {
                const float cb = (b - luma) / (2.0f * (1.0f - kb));
                const float cr = (r - luma) / (2.0f * (1.0f - kr));
                const int ci = (y / 2) * cStrideCodes + (x / 2);
                cbPlane[ci] = toCode(cb, kCOffset, kCScale);
                crPlane[ci] = toCode(cr, kCOffset, kCScale);
            }
        }
    }

    // The still's develop space must match the container's nclx exactly: marking
    // P3-encoded pixels as sRGB desaturates them in any viewer that honours the
    // profile, and marking sRGB as P3 over-saturates. Follow the JPEG Display P3
    // preference, which is the space the shader actually produced.
    nclx = heif_nclx_color_profile_alloc();
    if (nclx != nullptr) {
        if (displayP3) {
            heif_nclx_color_profile_set_color_primaries(
                nclx, static_cast<uint16_t>(heif_color_primaries_SMPTE_EG_432_1));
            heif_nclx_color_profile_set_matrix_coefficients(
                nclx, static_cast<uint16_t>(heif_matrix_coefficients_ITU_R_BT_2020_2_non_constant_luminance));
        } else {
            heif_nclx_color_profile_set_color_primaries(
                nclx, static_cast<uint16_t>(heif_color_primaries_ITU_R_BT_709_5));
            heif_nclx_color_profile_set_matrix_coefficients(
                nclx, static_cast<uint16_t>(heif_matrix_coefficients_ITU_R_BT_709_5));
        }
        heif_nclx_color_profile_set_transfer_characteristics(
            nclx, static_cast<uint16_t>(heif_transfer_characteristic_IEC_61966_2_1));
        nclx->full_range_flag = 0;
        heif_image_set_nclx_color_profile(image, nclx);
        heif_nclx_color_profile_free(nclx);
        nclx = nullptr;
    }

    heif_encoding_options* options = heif_encoding_options_alloc();
    if (options != nullptr) {
        options->image_orientation = static_cast<heif_orientation>(
            orientation >= 1 && orientation <= 8 ? orientation : heif_orientation_normal);
    }
    err = heif_context_encode_image(ctx, image, encoder, options, &handle);
    if (options != nullptr) heif_encoding_options_free(options);
    if (err.code != heif_error_Ok) {
        jstring message = errorString(env, "HEIF: encode", err);
        heif_image_release(image);
        heif_encoder_release(encoder);
        heif_context_free(ctx);
        return message;
    }

    if (exifArray != nullptr) {
        const jsize exifLength = env->GetArrayLength(exifArray);
        if (exifLength > 0) {
            auto* exif = new (std::nothrow) uint8_t[exifLength];
            if (exif != nullptr) {
                env->GetByteArrayRegion(exifArray, 0, exifLength, reinterpret_cast<jbyte*>(exif));
                heif_context_add_exif_metadata(ctx, handle, exif, static_cast<int>(exifLength));
                delete[] exif;
            }
        }
    }

    BufferSink sink{fd, false};
    heif_writer writer{1, writeToFd};
    err = heif_context_write(ctx, &writer, &sink);

    heif_image_handle_release(handle);
    heif_image_release(image);
    heif_encoder_release(encoder);
    heif_context_free(ctx);
    if (nclx != nullptr) heif_nclx_color_profile_free(nclx);

    if (err.code != heif_error_Ok || sink.failed) {
        return errorString(env, sink.failed ? "HEIF: write" : "HEIF: container", err);
    }
    return nullptr;
}
