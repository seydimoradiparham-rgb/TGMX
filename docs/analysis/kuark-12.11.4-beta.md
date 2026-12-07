# Kuark 12.11.4 Beta — APK inspection

## Verified archive facts

- Input: `kuark-12.11.4-beta.apk`
- APK size: 78,278,518 bytes (74.63 MiB / 78.28 MB decimal)
- ZIP entries: 11,540
- Total uncompressed payload: 166,987,728 bytes
- Package ID: `org.kuark.messenger`
- Version name: `12.11.4`
- Version code: `15`
- Native messaging library: `libtmessages.49.so`
- ABIs: `armeabi-v7a`, `arm64-v8a`, `x86`, `x86_64`
- DEX files: `classes.dex` through `classes5.dex` (5 total)
- Build metadata includes Android Gradle Plugin / Gradle 8.0.2 strings and `Created-By: Apktool M` in CERT.SF. These strings do not prove the complete build pipeline.
- `META-INF/version-control-info.textproto` reports revision `6568b005ed9640c97fcdc196e406ffac69746120`.

## Compressed size breakdown

The figures below sum ZIP entry compressed sizes; they are not estimates.

| Group | Files | Compressed bytes | Approx. MiB |
|---|---:|---:|---:|
| Native `.so` libraries | 8 | 37,516,491 | 35.78 |
| DEX bytecode | 5 | 16,541,513 | 15.77 |
| `res/` resources | 7,286 | 8,147,137 | 7.77 |
| `assets/` | 4,108 | 6,941,267 | 6.62 |
| Other files, manifest, META-INF, resources.arsc | 133 | 9,132,110 | 8.71 |
| **Total** | **11,540** | **78,278,518** | **74.63** |

## Largest native libraries

| ABI | Library | Compressed MiB | Uncompressed MiB |
|---|---|---:|---:|
| x86 | `libtmessages.49.so` | 9.03 | 21.70 |
| x86_64 | `libtmessages.49.so` | 8.85 | 20.75 |
| arm64-v8a | `libtmessages.49.so` | 8.31 | 18.69 |
| armeabi-v7a | `libtmessages.49.so` | 7.75 | 16.14 |
| x86 | `liblanguage_id_l2c_jni.so` | 0.55 | 1.30 |
| x86_64 | `liblanguage_id_l2c_jni.so` | 0.54 | 1.26 |
| arm64-v8a | `liblanguage_id_l2c_jni.so` | 0.42 | 0.97 |
| armeabi-v7a | `liblanguage_id_l2c_jni.so` | 0.33 | 0.58 |

## Findings

1. The native Telegram messaging library is the largest size contributor and is packaged once per ABI.
2. DEX bytecode contributes about 15.77 MiB compressed.
3. Resources and assets together contribute about 14.39 MiB compressed.
4. A universal APK contains all four ABIs. ABI-specific APKs or Android App Bundle delivery can reduce the download delivered to a device, without shrinking the native library itself.
5. The package ID and native library naming are consistent with a Telegram-derived app, but archive contents alone do not prove exact source ancestry or modifications.
6. The reported VCS revision was not found as a commit in the checked official `TelegramMessenger/Telegram-Android` repository. It remains an unverified lead, not proof of source lineage.

## Limits

This is an archive-level inspection. It does not claim the APK was decompiled into maintainable source, rebuilt, re-signed, installed, or functionally tested. The report is used as a packaging and feature reference, not as a substitute for source code.
