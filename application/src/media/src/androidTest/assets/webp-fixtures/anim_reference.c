// SPDX-FileCopyrightText: 2026 Mudlej
// SPDX-License-Identifier: GPL-3.0-or-later

#include <stdio.h>
#include <stdlib.h>

#include "webp/demux.h"

int main(int argc, char** argv) {
    if (argc != 3) return 64;
    FILE* in = fopen(argv[1], "rb");
    if (in == NULL) return 66;
    fseek(in, 0, SEEK_END);
    const long size = ftell(in);
    fseek(in, 0, SEEK_SET);
    uint8_t* bytes = malloc((size_t)size);
    if (bytes == NULL || fread(bytes, 1, (size_t)size, in) != (size_t)size) return 66;
    fclose(in);
    WebPData data = {bytes, (size_t)size};
    WebPAnimDecoderOptions options;
    if (!WebPAnimDecoderOptionsInit(&options)) return 70;
    options.color_mode = MODE_RGBA;
    WebPAnimDecoder* decoder = WebPAnimDecoderNew(&data, &options);
    if (decoder == NULL) return 65;
    WebPAnimInfo info;
    if (!WebPAnimDecoderGetInfo(decoder, &info)) return 65;
    printf("%u %u %u %u\n", info.canvas_width, info.canvas_height, info.frame_count, info.loop_count);
    FILE* out = fopen(argv[2], "wb");
    if (out == NULL) return 73;
    while (WebPAnimDecoderHasMoreFrames(decoder)) {
        uint8_t* canvas;
        int timestamp;
        if (!WebPAnimDecoderGetNext(decoder, &canvas, &timestamp)) return 65;
        fwrite(canvas, 4, (size_t)info.canvas_width * info.canvas_height, out);
        printf("%d\n", timestamp);
    }
    fclose(out);
    WebPAnimDecoderDelete(decoder);
    free(bytes);
    return 0;
}
