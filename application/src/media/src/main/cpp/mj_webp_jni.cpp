// SPDX-FileCopyrightText: 2026 Mudlej
// SPDX-License-Identifier: GPL-3.0-or-later

#include <errno.h>
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "webp/decode.h"
#include "webp/demux.h"
#include "webp/encode.h"

namespace {

constexpr jint kOk = 0;
constexpr jint kUnreadable = 1;
constexpr jint kMalformed = 2;
constexpr jint kNoMemory = 3;
constexpr jint kFrameFields = 11;
constexpr jlong kMaxBytes = 64LL << 20;

struct Animation {
    uint8_t* bytes;
    size_t size;
    WebPDemuxer* demux;
    uint8_t* scratch;
    size_t scratchSize;
};

void release(Animation* animation) {
    if (animation == nullptr) return;
    if (animation->demux != nullptr) WebPDemuxDelete(animation->demux);
    free(animation->scratch);
    free(animation->bytes);
    free(animation);
}

bool readAll(int fd, uint8_t* target, size_t size) {
    size_t done = 0;
    while (done < size) {
        const ssize_t got = pread(fd, target + done, size - done, static_cast<off_t>(done));
        if (got < 0 && errno == EINTR) continue;
        if (got <= 0) return false;
        done += static_cast<size_t>(got);
    }
    uint8_t probe = 0;
    ssize_t extra;
    do {
        extra = pread(fd, &probe, 1, static_cast<off_t>(size));
    } while (extra < 0 && errno == EINTR);
    return extra == 0;
}

Animation* of(jlong handle) { return reinterpret_cast<Animation*>(static_cast<intptr_t>(handle)); }

}

extern "C" JNIEXPORT jlong JNICALL
Java_com_mudlej_mjgallery_media_webp_WebpNative_open(JNIEnv* env, jclass, jint fd, jlong length, jintArray info) {
    jint out[7] = {kUnreadable, 0, 0, 0, 0, 0, 0};
    Animation* animation = nullptr;
    if (fd < 0 || length < 12 || length > kMaxBytes || env->GetArrayLength(info) < 7) {
        out[0] = length > kMaxBytes ? kNoMemory : kUnreadable;
        env->SetIntArrayRegion(info, 0, 7, out);
        return 0;
    }
    animation = static_cast<Animation*>(calloc(1, sizeof(Animation)));
    uint8_t* bytes = static_cast<uint8_t*>(malloc(static_cast<size_t>(length)));
    if (animation == nullptr || bytes == nullptr) {
        free(bytes);
        free(animation);
        out[0] = kNoMemory;
        env->SetIntArrayRegion(info, 0, 7, out);
        return 0;
    }
    animation->bytes = bytes;
    animation->size = static_cast<size_t>(length);
    if (!readAll(fd, bytes, animation->size)) {
        release(animation);
        env->SetIntArrayRegion(info, 0, 7, out);
        return 0;
    }
    WebPData data = {bytes, animation->size};
    WebPDemuxState state = WEBP_DEMUX_PARSE_ERROR;
    animation->demux = WebPDemuxInternal(&data, 0, &state, WEBP_DEMUX_ABI_VERSION);
    const uint32_t width = animation->demux == nullptr ? 0 : WebPDemuxGetI(animation->demux, WEBP_FF_CANVAS_WIDTH);
    const uint32_t height = animation->demux == nullptr ? 0 : WebPDemuxGetI(animation->demux, WEBP_FF_CANVAS_HEIGHT);
    if (animation->demux == nullptr || state != WEBP_DEMUX_DONE || width == 0 || height == 0 ||
        static_cast<uint64_t>(width) * height > (1ULL << 28)) {
        release(animation);
        out[0] = kMalformed;
        env->SetIntArrayRegion(info, 0, 7, out);
        return 0;
    }
    out[0] = kOk;
    out[1] = static_cast<jint>(width);
    out[2] = static_cast<jint>(height);
    out[3] = static_cast<jint>(WebPDemuxGetI(animation->demux, WEBP_FF_FRAME_COUNT));
    out[4] = static_cast<jint>(WebPDemuxGetI(animation->demux, WEBP_FF_LOOP_COUNT));
    out[5] = static_cast<jint>(WebPDemuxGetI(animation->demux, WEBP_FF_BACKGROUND_COLOR));
    out[6] = static_cast<jint>(WebPDemuxGetI(animation->demux, WEBP_FF_FORMAT_FLAGS));
    env->SetIntArrayRegion(info, 0, 7, out);
    return static_cast<jlong>(reinterpret_cast<intptr_t>(animation));
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_mudlej_mjgallery_media_webp_WebpNative_frames(JNIEnv* env, jclass, jlong handle, jintArray target) {
    Animation* animation = of(handle);
    if (animation == nullptr) return JNI_FALSE;
    const jint count = static_cast<jint>(WebPDemuxGetI(animation->demux, WEBP_FF_FRAME_COUNT));
    if (count <= 0 || env->GetArrayLength(target) < count * kFrameFields) return JNI_FALSE;
    WebPIterator iterator;
    if (!WebPDemuxGetFrame(animation->demux, 1, &iterator)) return JNI_FALSE;
    jint fields[kFrameFields];
    jint index = 0;
    bool valid = true;
    do {
        if (index >= count || !iterator.complete) {
            valid = false;
            break;
        }
        fields[0] = iterator.x_offset;
        fields[1] = iterator.y_offset;
        fields[2] = iterator.width;
        fields[3] = iterator.height;
        fields[4] = iterator.duration;
        fields[5] = iterator.dispose_method == WEBP_MUX_DISPOSE_BACKGROUND ? 1 : 0;
        fields[6] = iterator.blend_method == WEBP_MUX_NO_BLEND ? 1 : 0;
        fields[7] = iterator.has_alpha ? 1 : 0;
        fields[8] = static_cast<jint>(iterator.fragment.bytes - animation->bytes);
        fields[9] = static_cast<jint>(iterator.fragment.size);
        fields[10] = iterator.frame_num;
        env->SetIntArrayRegion(target, index * kFrameFields, kFrameFields, fields);
        index++;
    } while (WebPDemuxNextFrame(&iterator));
    WebPDemuxReleaseIterator(&iterator);
    return valid && index == count ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_mudlej_mjgallery_media_webp_WebpNative_decode(JNIEnv* env, jclass, jlong handle, jint frame, jintArray canvas,
    jint canvasWidth, jint canvasHeight) {
    Animation* animation = of(handle);
    if (animation == nullptr || canvasWidth <= 0 || canvasHeight <= 0 ||
        env->GetArrayLength(canvas) < static_cast<jlong>(canvasWidth) * canvasHeight) return JNI_FALSE;
    WebPIterator iterator;
    if (!WebPDemuxGetFrame(animation->demux, frame + 1, &iterator)) return JNI_FALSE;
    const int x = iterator.x_offset;
    const int y = iterator.y_offset;
    const int width = iterator.width;
    const int height = iterator.height;
    bool ok = width > 0 && height > 0 && x >= 0 && y >= 0 && x + width <= canvasWidth && y + height <= canvasHeight;
    const size_t needed = static_cast<size_t>(width) * static_cast<size_t>(height) * 4;
    if (ok && needed > animation->scratchSize) {
        uint8_t* grown = static_cast<uint8_t*>(realloc(animation->scratch, needed));
        if (grown == nullptr) {
            ok = false;
        } else {
            animation->scratch = grown;
            animation->scratchSize = needed;
        }
    }
    if (ok) {
        WebPDecoderConfig config;
        ok = WebPInitDecoderConfig(&config) != 0;
        if (ok) {
            config.output.colorspace = MODE_BGRA;
            config.output.is_external_memory = 1;
            config.output.u.RGBA.rgba = animation->scratch;
            config.output.u.RGBA.stride = width * 4;
            config.output.u.RGBA.size = needed;
            ok = WebPDecode(iterator.fragment.bytes, iterator.fragment.size, &config) == VP8_STATUS_OK &&
                config.output.width == width && config.output.height == height;
            WebPFreeDecBuffer(&config.output);
        }
    }
    WebPDemuxReleaseIterator(&iterator);
    if (!ok) return JNI_FALSE;
    const jint* rows = reinterpret_cast<const jint*>(animation->scratch);
    for (int row = 0; row < height; row++) {
        env->SetIntArrayRegion(canvas, (y + row) * canvasWidth + x, width, rows + static_cast<size_t>(row) * width);
    }
    return env->ExceptionCheck() ? JNI_FALSE : JNI_TRUE;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_mudlej_mjgallery_media_webp_WebpNative_encodeLossless(JNIEnv* env, jclass, jintArray pixels, jint width,
    jint height) {
    if (width <= 0 || height <= 0 || width > WEBP_MAX_DIMENSION || height > WEBP_MAX_DIMENSION ||
        env->GetArrayLength(pixels) != static_cast<jlong>(width) * height) return nullptr;
    WebPConfig config;
    if (!WebPConfigInit(&config)) return nullptr;
    config.lossless = 1;
    config.exact = 1;
    config.method = 4;
    config.quality = 75;
    WebPPicture picture;
    if (!WebPPictureInit(&picture)) return nullptr;
    picture.use_argb = 1;
    picture.width = width;
    picture.height = height;
    if (!WebPPictureAlloc(&picture)) return nullptr;
    for (int row = 0; row < height; row++) {
        env->GetIntArrayRegion(pixels, row * width, width,
            reinterpret_cast<jint*>(picture.argb + static_cast<size_t>(row) * picture.argb_stride));
    }
    WebPMemoryWriter writer;
    WebPMemoryWriterInit(&writer);
    picture.writer = WebPMemoryWrite;
    picture.custom_ptr = &writer;
    const bool ok = !env->ExceptionCheck() && WebPValidateConfig(&config) && WebPEncode(&config, &picture);
    WebPPictureFree(&picture);
    jbyteArray result = nullptr;
    if (ok && writer.size > 0 && writer.size <= 0x7fffffff) {
        result = env->NewByteArray(static_cast<jsize>(writer.size));
        if (result != nullptr) {
            env->SetByteArrayRegion(result, 0, static_cast<jsize>(writer.size), reinterpret_cast<const jbyte*>(writer.mem));
        }
    }
    WebPMemoryWriterClear(&writer);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_mudlej_mjgallery_media_webp_WebpNative_close(JNIEnv*, jclass, jlong handle) {
    release(of(handle));
}
