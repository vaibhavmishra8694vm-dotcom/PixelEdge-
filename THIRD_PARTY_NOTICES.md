# Third-Party Notices — PixelEdge

This document lists bundled open-source models, datasets, libraries, and fonts included in PixelEdge.

## Bundled ML Models (`app/src/main/assets/models/`)

### 1. NAFNet-GoPro-width32 (`nafnet_fp16.tflite`) — Motion Deblur
- **Size:** 38,314,240 bytes (36.5 MiB)
- **SHA-256:** `8e749782f7c8a6e462ba7b457724edd089216fa3a25f9d5f83d0caaae7158507`
- **Source:** `https://huggingface.co/litert-community/NAFNet-GoPro-width32-LiteRT` (derived from `https://github.com/megvii-research/NAFNet`)
- **Code & Weights License:** MIT License (Copyright (c) 2022 megvii-model) — includes BasicSR components under Apache License 2.0 (Copyright 2018-2020 BasicSR Authors). Full text: `app/src/main/assets/licenses/nafnet_LICENSE.txt`.
- **Training Data Attribution:** GOPRO_Large dataset — Seungjun Nah, Tae Hyun Kim, Kyoung Mu Lee (CVPR 2017), licensed under **CC BY 4.0** (`https://creativecommons.org/licenses/by/4.0/`). Trained specifically for **motion blur**, not out-of-focus blur. Full notice: `app/src/main/assets/licenses/gopro_dataset_LICENSE.txt`.
- **Runtime Note:** Executed on LiteRT GPU delegate only; devices without compatible GPU acceleration fall back cleanly to PixelEdge's classic filter.

### 2. Real-ESRGAN General x4v3 (`realesr_general_x4v3.tflite`) — Super-Resolution
- **Size:** 3,549,456 bytes (3.4 MiB)
- **SHA-256:** `6d597b46d812ada42bdde641ec6e78c0ef0b78ff5a825fcfd74b9a1b3bcbe9a4`
- **Source:** `https://huggingface.co/litert-community/real-esrgan-x4v3-litert` (derived from `https://github.com/xinntao/Real-ESRGAN`)
- **Code & Weights License:** BSD 3-Clause License (Copyright (c) 2021, Xintao Wang). Full text: `app/src/main/assets/licenses/real_esrgan_LICENSE.txt`.
- **Training Data Note:** Upstream Real-ESRGAN general models are reported as trained on DF2K (DIV2K + Flickr2K) and OST datasets. DIV2K carries academic/research-only terms; keep this notice under review for commercial distribution. Can be excluded at build time with `-PincludeSrModel=false`.

### 3. MediaPipe Selfie Segmenter (`selfie_segmenter.tflite`)
- **Size:** 249,537 bytes (0.24 MiB)
- **SHA-256:** `191ac9529ae506ee0beefa6b2c945a172dab9d07d1e802a290a4e4038226658b`
- **License:** Apache License 2.0. Full text: `app/src/main/assets/licenses/mediapipe_selfie_segmenter_LICENSE.txt`.

### 4. Google ML Kit Face Detection (`16.1.7`)
- **License:** Google ML Kit Terms of Service. Full text: `app/src/main/assets/licenses/mlkit_face_detection_LICENSE.txt`.

## Libraries
- **LiteRT (`com.google.ai.edge.litert:litert`, `litert-gpu` 2.4.1):** Apache License 2.0 (`app/src/main/assets/licenses/litert_LICENSE.txt`).
- **AndroidX HeifWriter (`androidx.heifwriter:heifwriter` 1.2.0):** Apache License 2.0 (`app/src/main/assets/licenses/heifwriter_LICENSE.txt`).
- **LibRaw `0.22.3` (`libraw.so`):** CDDL-1.0 (`app/src/main/assets/licenses/libraw_CDDL_1_0_LICENSE.txt`).
  - **Source:** `https://www.libraw.org/data/LibRaw-0.22.3.tar.gz`
  - **SHA-256:** `789f3c33466210a1a0907f747a97c715d21bbf4af712f257fcbbd90111b227e4`
  - **Integration:** Unmodified LibRaw source compiled into a separate dynamically linked shared library (`libraw.so`) with no GPL demosaic packs, loaded by PixelEdge's thin JNI wrapper (`libpixeledge_raw.so`). Enabled in CI builds with `-PenableLibRaw=true`; omitted cleanly when `-PenableLibRaw=false` (embedded preview fallback).
- **AndroidX, Kotlin, Coroutines, Coil & Transitive Libraries:** Apache License 2.0 (`app/src/main/assets/licenses/apache_2_0_libraries_LICENSE.txt`).
  - **AndroidX / Jetpack:** `core-ktx` 1.18.0, `activity-compose` 1.10.1, `compose-bom` 2024.09.00 (`ui`, `ui-graphics`, `ui-tooling-preview`, `material3`, `material-icons-core`, `material-icons-extended`), `lifecycle-*` 2.8.7, `navigation-compose` 2.8.9, `room-runtime`/`room-ktx` 2.7.0, `datastore-preferences` 1.1.7, `exifinterface` 1.3.7, transitive `work-runtime` 2.9.1.
  - **Kotlin & Coroutines:** Kotlin stdlib 2.4.21, `kotlinx-coroutines-core` / `kotlinx-coroutines-android` 1.10.2.
  - **Coil:** `io.coil-kt:coil-compose` 2.7.0.
  - **Transitive Google Components:** `com.google.android.datatransport:transport-runtime` 2.2.6 and `transport-backend-cct` 2.3.3 (pulled by ML Kit Face Detection; merges `INTERNET` and `ACCESS_NETWORK_STATE`), plus `com.google.android.play:asset-delivery` 2.3.0 / `ai-delivery` 0.1.1-alpha01 (pulled by `litert` 2.4.1; merges `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, and `ACCESS_NETWORK_STATE`). Note: Google Play SDK terms also apply to Play-distributed artifacts where stated upstream.

## Bundled Lens Profile Database (`app/src/main/assets/lens_profiles/lensfun_db.xml.gz`)
- **Source:** `https://github.com/lensfun/lensfun/tree/4305b30012fc9fff7fe167dafd140116837be698/data/db` (commit date `2026-12-21T11:30:23Z`, upstream `timestamp.txt`: `1577948414`).
- **Contents:** Merged verbatim from all 56 official Lensfun database v2 XML files (52 mounts, 1,062 cameras, 1,583 lenses). No calibration values were modified.
- **Size:** 527,425 bytes compressed (5,200,987 bytes uncompressed XML).
- **SHA-256:** `afe583f1665377f292710b30a37dae31fc830dad082fb3820240515a13eb8d48`
- **License:** Creative Commons Attribution-ShareAlike 3.0 Unported (**CC BY-SA 3.0**). Full text: `app/src/main/assets/licenses/lensfun_CC_BY_SA_3_0_LICENSE.txt`.
- **Attribution:** Lensfun Project contributors (`https://lensfun.github.io/`) and the original open-source PTLens database by Tom Niemann. PixelEdge implements its own pure-Kotlin XML parser and does **not** link the LGPL-3.0 `liblensfun` C++ library.

## Bundled Fonts (`app/src/main/assets/licenses/font_*_LICENSE.txt`)
Bebas Neue, DM Serif Display, Inter, JetBrains Mono, Lora, Noto Sans Devanagari, Oswald, Pacifico, Playfair Display, Space Grotesk — all licensed under **SIL Open Font License 1.1**.
