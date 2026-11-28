# GIF Source and Rebuild Contract

This is development dependency admission, not release or physical qualification.
`../native-sources.json` binds the Maven Central AAR, exact upstream source archive,
four native payload hashes, bundled notices, and ReLinker source. Download source
inputs explicitly before an offline build; Gradle/CMake must not fetch native
source. No MJ patches, vendored binaries, alternate GIF decoder, or network loader
are introduced.

## Corresponding Source

- android-gif-drawable `v1.2.32`, commit `4684ce7067e7b741fef43574dc165d730a6cb4f2`.
- ReLinker `1.4.5`, commit `41a5e0ce54a171b4633380404bb99dece01a6582` (peeled annotated tag).
- The GIF archive contains the native decoder, its modified GIFLIB subset, ARM
  memset assembly, Java API/JNI declarations, CMake inputs, consumer R8 rules and
  upstream tests. GIFLIB is identified by this exact containing revision, not
  mislabelled as an unmodified standalone GIFLIB release.
- The Maven sources JAR is Java-only; it is not sufficient corresponding native
  source. Use the full archive and retain its checksum from the manifest.
- Full wrapper, GIFLIB, Skia, AOSP, Guava and ReLinker notices are packaged through
  `license-policy.tsv`. The GIF row uses a compound SPDX expression.

## Native Rebuild

The upstream source pins **NDK 29.0.14206865**, **CMake 4.1.2**, C11, Android API 21,
and no C++ STL. These are the dependency's upstream build inputs, not changes to
MJ Gallery's NDK 28.2.13676358/CMake 3.22.1/C++17 baseline. The AAR's Android ELF
notes identify r29/build 14206865, matching the source pins.

For each of `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`, use the checksum-verified,
unmodified archive and the preinstalled upstream toolchain, outside the source:

```sh
"$SDK/cmake/4.1.2/bin/cmake" \
  -S "$SOURCE/android-gif-drawable/src/main/c" -B "$OUT/$ABI" -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE="$SDK/ndk/29.0.14206865/build/cmake/android.toolchain.cmake" \
  -DCMAKE_MAKE_PROGRAM="$SDK/cmake/4.1.2/bin/ninja" \
  -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
  -DANDROID_ABI="$ABI" -DANDROID_PLATFORM=android-21 -DANDROID_STL=none \
  -DCMAKE_BUILD_TYPE=Release \
  '-DCMAKE_C_FLAGS=-std=c11 -Weverything -Wall -DNDEBUG -Os -g0 -fvisibility=hidden'
"$SDK/cmake/4.1.2/bin/cmake" --build "$OUT/$ABI" --target pl_droidsonroids_gif
```

The policy-minimum flag accommodates the source's older `cmake_minimum_required`
declaration on CMake 4 without editing source. The source CMake target links only
Android system libraries and explicitly sets
`-Wl,-z,max-page-size=16384`. It includes ARM assembly only for the ARM32 build.
No third-party source download, shared C++ runtime or second codec is needed.

The complete upstream AAR build is `:android-gif-drawable:assembleRelease` with
Gradle 9.2.1, AGP 8.13.2, SDK 36, and the upstream toolchain. ReLinker is a Java
Android library with no runtime dependencies or native payload; its tagged build
uses AGP 4.2.2, SDK 30, Java 8 source level and `:relinker:assembleRelease`.
Preseed reviewed build-tool/plugin inputs before `--offline`; upstream publishing,
sample and test dependencies are not additions to MJ Gallery's runtime graph.
The upstream repositories/build scripts are research material, not imported MJ
build logic or permission to use the Plugin Portal in production.

This recipe and complete source establish the rebuild path, not byte identity
with the published AAR. The admission host has only MJ's r28/CMake 3.22.1, so an
upstream-toolchain rebuild and independent reproducibility comparison were not
performed. A source-buildability check **did** compile and strip the unmodified
native target for all four ABIs with the installed NDK 28.2.13676358/CMake 3.22.1,
the same C11/release flags and API 21; all four rebuilt ELFs passed the ABI/16-KiB
checker. Those local binaries are not shipped, allowlisted, or claimed identical
to the r29 AAR. Before F-Droid/stable distribution, rebuild with reviewed upstream
tools, compare stripped native payloads/AARs, explain differences, and integrate
the source inputs into the actual offline distribution recipe. Never replace the
allowlisted hashes with local rebuild outputs without review.

## Adapter and Release Gates

Only `:media` declares the dependency. Use public `GifDecoder` frame operations
behind the MJ adapter. Native parsing normalizes 0/10 ms delays, and seeks reset
native loop state, so `getDuration`/`getFrameDuration` and the `GifDrawable` clock
are not source-timing authority; MJ must own the raw timeline and loop state.

The AAR consumer rule keeps the JNI-created `GifIOException(int, String)` and
suppresses optional AndroidX annotation warnings. Default Android optimizer rules
preserve native method names. No blanket keep rule is added; the final minified
APK must still prove actual decoder/JNI retention and behavior.

Mudlej owns updates at the media boundary: check android-gif-drawable, its bundled
GIFLIB changes, and ReLinker security/release history before each release and
immediately on a relevant advisory. A known exploitable decoder issue blocks
release pending a reviewed update/rebuild. Repeat checksum/source/license/ELF
checks on every update. Malformed-input corpus, lifecycle/memory/frame correctness,
all ABI/4-KiB/16-KiB physical tests, APK ZIP alignment, optimizer behavior and
reproducible release output remain separate gates; none is claimed by admission.
