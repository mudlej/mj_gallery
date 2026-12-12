# Building MJ Gallery from source

MJ Gallery is GPL-3.0-or-later software. The preferred source is the signed tag from `https://github.com/mudlej/mj_gallery`.

## Pinned environment

Use Linux, Java 17, the checked Gradle 9.5.0 wrapper, Android SDK platform 37.0, Build Tools 36.0.0, NDK 28.2.13676358, and CMake 3.22.1. Set `ANDROID_SDK_ROOT`, `LANG=C.UTF-8`, `LC_ALL=C.UTF-8`, `TZ=UTC`, and `SOURCE_DATE_EPOCH` to the signed source commit time. Build from a path that contains no user-specific data. The wrapper distribution and JAR hashes are recorded in `gradle/wrapper/`.

Run `./first_time_setup.sh` once to install/check the workstation tools. It does not accept Android licenses. Then use `just` from the repository root.

## Reviewed dependency inputs

A connected reviewer first generates locks and strict SHA-256 verification metadata:

```sh
just locks-write
just verification-write
just verification-check
```

When development dependency admission is blocked only by full host-content attestation, `just verification-write-dev` provides the repository-owned development-only writer. It takes no arguments, performs basic build-environment checks before mutation, generates locks and SHA-256 metadata for the same explicit lifecycle inputs, and strictly verifies those inputs afterward. It is not release attestation or dependency approval; the commands above retain their full environment gate.

Review every change to `gradle.lockfile`, per-project lockfiles, and `gradle/verification-metadata.xml`, including each transitive component, metadata/artifact checksum, configuration use, license, maintained source tag, responsibility, and source-buildability. Never approve a checksum merely because resolution or the strict postcheck accepted it. After reviewed caches are populated, the release build is network-independent:

```sh
just release-offline
just manifest-policy
just apk-policy
just sbom
just licenses
```

`just size-check [scope]` checks authored application Kotlin directly from the filesystem without Android or Gradle; `just size-check-test` exercises that checker. `just check debug [scope]` validates the request, runs the same size preflight, then combines incremental debug assembly, lint, and JVM tests in one Gradle invocation. `just build release` builds the unsigned app without running release verification; `just check release` is unavailable. Run `just` to list every command, including scoped builds, tests, and lint. Release signing is deliberately absent from Gradle and is a separate owner-controlled operation.

## libwebp source input

Animated WebP is decoded and trimmed by unmodified libwebp 1.6.0, which the `:media` module compiles from source with the pinned NDK and CMake into `libmjwebp.so` for the four ABIs. Before the offline build, fetch, extract and verify the declared source artifact once:

```sh
just libwebp-prepare
```

This uses `scripts/fetch-libwebp-source.sh`, `scripts/extract-libwebp-source.sh` and `scripts/verify-libwebp-source.sh` on `<repository>/source-inputs/libwebp-1.6.0.tar.gz` and `<repository>/source-inputs/libwebp-1.6.0`. A builder that keeps inputs elsewhere (for example `/source-inputs`) runs the three scripts there and passes `-Pmj.libwebp.inputs=/source-inputs` to Gradle. The scripts verify SHA-256 `e4ab7009bf0629fd11982d4c2aa83964cf244cffba7347ecd39019a9e38c4564`, reject unsafe archive paths, extract with deterministic ownership/permissions, and compare the resulting tree byte-for-byte with a pristine extraction. The only files allowed to be missing are the Gradle wrapper files F-Droid's source scanner deletes (`gradlew`, `gradlew.bat`, `gradle-wrapper.jar`, `gradle-daemon-jvm.properties`); libwebp's CMake build never reads them. Gradle's `:media:verifyLibwebpSource` repeats that comparison before CMake reads the tree. `supply-chain/libwebp/patches/series` is empty. No Gradle or CMake step downloads source. The build flags, the JNI boundary and the update procedure are in [the libwebp rebuild contract](supply-chain/libwebp/BUILDING.md).

## Reproducibility

Use an isolated writable Gradle home seeded only with the reviewed wrapper, plugins, dependencies, SDK packages, and the verified libwebp source input. `libmjwebp.so` is compiled without debug information and with every absolute path rewritten, so its bytes do not depend on the checkout path; its per-ABI SHA-256 values are reviewed in `supply-chain/native-runtime-allowlist.txt`. Run with `--offline --no-daemon`, a fixed locale/time zone/source epoch, and the documented CPU policy. Build the unsigned universal APK in two independent clean workspaces and compare bytes. Any path, timestamp, ordering, native, license, dependency, SBOM, or APK difference blocks release and is investigated with `diffoscope`.
