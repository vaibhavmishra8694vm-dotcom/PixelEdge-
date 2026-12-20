# PixelEdge

PixelEdge is a 100% offline Android photo editing studio built with Kotlin, Jetpack Compose (Material 3), OpenGL ES 3.2, and Room. It declares zero network permissions and performs all decoding, GPU rendering, local database storage, export, and AI restoration on-device.

## Key Features

- **Offline Gallery & Library**: Fast browsing for JPEG, HEIC, PNG, and RAW/DNG photos with search, sort orders, grid density controls, favorites, `.pxe` project linking, partial media access support, and SAF single-file open/intent handling (`ACTION_VIEW` / `ACTION_SEND`).
- **16-Bit Scene-Referred GPU Pipeline**: OpenGL ES linear `GL_RGBA16F` rendering (with automatic `RGBA8` fallback), wide-color gamut display support, tiled/pyramid memory scheduling, and LRU framebuffer pooling.
- **Non-Destructive EditGraph & `.pxe` Projects**: Node-based edit stack with opacity/blend modes, undo/redo, named snapshots with diff/compare preview, draft auto-save/recovery, `.pxe` JSON recipe import/export, and project integrity verification/repair.
- **Pro Editing Tools**:
  - Tone curves, levels, and deterministic on-device Auto-Tone
  - Color grading wheels, 8-band HSL, and white balance
  - Detail, clarity, structure, sharpening, grain, denoise, dehaze, and optical effects
  - Crop, rotate, flip, perspective/geometry transforms
  - Non-destructive healing, spot removal, and clone engine
  - Radial, linear, brush, eraser, luminance/color range, and U-Point selective masks with edge-aware refinement and offline subject/background/sky segmentation
  - Built-in looks, custom presets, and `.pxlook.json` / `.pxpack.json` backup/restore
- **Offline AI & Subject Segmentation**: Thermal- and battery-aware LiteRT (`2.4.1` `CompiledModel`) runtime (`core/ai`) with GPU → CPU → Classic fallback, strict `TFL3` header, size, and SHA-256 verification driven by `app/src/main/assets/models/models.json`. Bundles Google's official **MediaPipe Selfie Segmenter** (`selfie_segmenter.tflite`, ~244 KB, Apache 2.0) for offline Subject/Background masks refined with joint bilateral upsampling and guided filtering; Sky remains on the classical detector. AI Restore `.tflite` weights are optional and use DSP fallback until packaged.
- **Full-Resolution Export & Batch Jobs**: Tiled GPU export with format/quality/scale/color-profile presets, EXIF control, custom naming templates, batch export queues, and local export diagnostics history.
- **Storage & Settings**: Safe cache cleanup (never deletes `.pxe` drafts, snapshots, custom presets, or exported photos), hardware capability probe, and adaptive Material 3 UI.

## Bundled ML Model & License

| Model | Role | Size | SHA-256 | License |
| --- | --- | --- | --- | --- |
| `selfie_segmenter.tflite` (MediaPipe Selfie Segmenter, square 256×256) | Subject / Background mask | 249,537 bytes (~244 KB) | `191ac9529ae506ee0beefa6b2c945a172dab9d07d1e802a290a4e4038226658b` | Apache 2.0 (`app/src/main/assets/licenses/mediapipe_selfie_segmenter_LICENSE.txt`) |

To swap the segmentation model (for example to `selfie_multiclass_256x256.tflite`), place the `.tflite` file under `app/src/main/assets/models/` and update its shape, dtype, normalization, and `sha256` in `app/src/main/assets/models/models.json` — no Kotlin code changes are required.

## Architecture Overview

```text
app/src/main/java/com/example/
├── MainActivity.kt               # Edge-to-edge host, wide-color gamut, VIEW/SEND intent handling
├── PixelEdgeApplication.kt       # Process-wide container initialization
├── PixelEdgeContainer.kt         # Constructor-injected app dependencies
├── core/
│   ├── ai/                       # Model registry, budget tracker, thermal policy, tiled AI runtime & LiteRT loader
│   ├── common/                   # Shared constants, dispatchers, and AppResult types
│   ├── gpu/                      # EGL/GLES renderer, offscreen tile renderer, shaders, FBO pool, tile/pyramid scheduler
│   ├── graph/                    # EditGraph engine, history, snapshots, .pxe & look-pack JSON codecs, integrity engine
│   ├── imaging/                  # Color management, curves, grading, detail, geometry, healing, masks, export planner/engine
│   ├── ml/                       # Hardware ML delegate capability probing
│   └── storage/                  # Safe cache cleanup policy and diagnostics
├── data/
│   ├── local/                    # Room database (v6, migrations 1->6), DAOs, entities, DataStore preferences
│   ├── media/                    # MediaStore / SAF helpers and EXIF readers
│   └── repository/               # Gallery, project/draft, preset, export history, and hardware probe repositories
├── domain/
│   └── model/                    # Domain models, settings, sort/filter enums, permission state
└── ui/
    ├── gallery/                  # Gallery screen, search/sort/filter, projects sheet, batch export sheet
    ├── editor/                   # Canvas-first editor, gesture engine, tool hub, overlays, looks/masks/export sheets
    ├── settings/                 # Preferences, storage cleanup, preset backup, hardware diagnostics
    ├── navigation/               # Compose navigation shell
    └── theme/                    # Material 3 color scheme, typography, shapes
```

## Build & Test Locally

Requirements:
- JDK 21
- Android SDK with Build Tools 36.0.0 and Platform 36.1 (or matching Gradle toolchain)

Run unit tests (JVM + Robolectric):
```bash
./gradlew :app:testDebugUnitTest
```

Build a debug APK:
```bash
./gradlew :app:assembleDebug -PciVersionCode=1 -PciVersionName=1.0.0
```

Build a minified/shrunk release APK (requires a release keystore):
```bash
KEYSTORE_PATH=/path/to/my-upload-key.jks \
STORE_PASSWORD=your_store_password \
KEY_PASSWORD=your_key_password \
./gradlew :app:assembleRelease -PciVersionCode=1 -PciVersionName=1.0.0
```

> Release builds enable `isMinifyEnabled = true` and `isShrinkResources = true` with targeted R8 rules in `app/proguard-rules.pro`.

## CI Release Signing (GitHub Actions)

The workflow in `.github/workflows/Build.yml` always builds and publishes the debug APK (`v1.0.<run_number>`).

To also build and publish a signed **release** APK, configure these GitHub repository secrets:

| Secret | Required | Description |
| --- | --- | --- |
| `KEYSTORE_BASE64` | Yes (for release) | Base64-encoded release `.jks` upload keystore |
| `STORE_PASSWORD` | Yes (for release) | Password for the keystore (also exported as `KEY_PASSWORD`) |
| `KEY_ALIAS` | Optional | Key alias inside the keystore (defaults to `upload`) |

If `KEYSTORE_BASE64` or `STORE_PASSWORD` is missing, CI emits a warning, skips `assembleRelease`, and publishes **only** the debug APK (no fallback password or auto-generated release keystore is ever used).

Note: `app/build.gradle.kts` currently sets `keyAlias = "upload"` in `signingConfigs.release`; ensure your release keystore uses the alias `upload` unless you update `signingConfigs.release` separately.
