# libwebp 1.6.0 in MJ Gallery: source and rebuild contract

MJ Gallery plays and trims animated WebP through unmodified libwebp 1.6.0, compiled from the official source archive into one MJ-owned shared library, `libmjwebp.so`, for `arm64-v8a`, `armeabi-v7a`, `x86` and `x86_64`.

## Source input

- Archive: `https://storage.googleapis.com/downloads.webmproject.org/releases/webp/libwebp-1.6.0.tar.gz`, SHA-256 `e4ab7009bf0629fd11982d4c2aa83964cf244cffba7347ecd39019a9e38c4564`, root `libwebp-1.6.0/`.
- `just libwebp-prepare` fetches it (only when absent), extracts it deterministically and proves the extracted tree byte for byte equal to a pristine extraction, under `<repository>/source-inputs/`. Another location is chosen with the Gradle property `mj.libwebp.inputs` (a directory holding `libwebp-1.6.0.tar.gz` and `libwebp-1.6.0/`).
- Gradle and CMake never download anything. `:media:verifyLibwebpSource` runs the same verification before every CMake configure or build and fails with the prepare command when the input is missing.
- The patch series (`patches/series`) is empty. `COPYING` and `PATENTS` here are upstream's files, unchanged; `supply-chain/license-texts/libwebp.txt` carries both in full for the offline licences screen and the generated notices.

## Build

- `src/media/src/main/cpp/CMakeLists.txt` adds the verified tree with libwebp's own CMake build (`add_subdirectory`, `EXCLUDE_FROM_ALL`) and links only the static targets `webp` (decoder and encoder), `webpdemux` and their `sharpyuv` dependency into `libmjwebp.so`. libwebpmux, the command-line tools, extras and imageio are not built. libwebp's CMake also compiles the NDK's `cpu-features.c` for Android; none of it is linked, because NEON is the baseline on every Android ABI the app ships (checked with `readelf` at admission: no `android_getCpu*` symbol in any ABI).
- Toolchain: NDK 28.2.13676358, CMake 3.22.1 (both pinned in `src/media/build.gradle.kts`), C11 for libwebp, C++17 without exceptions, RTTI or STL for the bridge (`ANDROID_STL=none`), `minSdk` 30.
- Link: version script `mjwebp.map` exports only `Java_com_mudlej_mjgallery_media_webp_WebpNative_*`; `--exclude-libs,ALL`, `--gc-sections`, `--as-needed`, `-z relro -z now`, and 16 KiB `max-page-size`/`common-page-size` on every ABI. The library needs only `libc.so` and `libm.so`.
- Reproducibility: release and benchmark builds compile with `-g0`, and every absolute path (libwebp tree, bridge sources, build directory, NDK) is rewritten with `-ffile-prefix-map`, so the stripped libraries do not depend on the checkout path. Debug builds keep `-g` and also compile with `-O2`, so device timings of a debug build are not those of unoptimised code.
- The exact SHA-256 of each released `lib/<abi>/libmjwebp.so` is recorded in `native-sources.json` and `native-runtime-allowlist.txt`; the APK policy refuses any other bytes. A change to libwebp, the bridge, the flags or the NDK changes these checksums and must be reviewed and recorded again from `just build release`.

## The bridge

`mj_webp_jni.cpp` (GPL-3.0-or-later) exposes five functions to `WebpNative.kt`: `open` (reads the descriptor fully into native memory and demuxes with full validation), `frames` (each frame's rectangle, duration, dispose, blend, alpha and fragment position), `decode` (one frame's own pixels as ARGB into its rectangle), `encodeLossless` (exact lossless VP8L for a rebuilt frame) and `close`. No libwebp type or header leaves the module. Compositing (libwebp's `WebPAnimDecoder` rules), seeking and the trim container writer are Kotlin.

## Updating

An update keeps the same steps: a new official archive URL and checksum in `scripts/libwebp-source.py`, `native-sources.json`, `fdroid/source-inputs.yml` and the policy script; new upstream `COPYING`/`PATENTS` checksums; a release build; new library checksums; the device proofs in `:media` (`WebpNativeProofTest`, `WebpEditEngineTest`, `WebpTimingMeasurement`) and regenerated fixtures (`src/androidTest/assets/webp-fixtures/generate.sh`). Upstream security releases are reviewed for every app release.
