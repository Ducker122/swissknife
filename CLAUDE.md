# Media Toolkit App — project brief

All-in-one Android app that replaces the scattered "online tools" websites: download, trim, crop/reframe, convert, compress, remove backgrounds, caption. Working name TBD.

## Product decisions so far

- **Target user: creators.** Priorities are platform export presets, smart reframe (16:9 → 9:16 with subject tracking), on-device auto-captions, saved "recipes" (multi-step chains) and batch processing, and clean exports (no watermarks, no needless re-encoding).
- **Share-sheet first.** Users share a link/image/video/audio into the app; a router suggests the relevant tools and saved recipes.
- **On-device processing.** No uploads to our servers; privacy is a selling point and keeps running costs near zero.
- **Business model idea:** no ads, one-time Pro unlock (batch, recipes, HD background removal).
- **Downloading:** two builds (see "Build flavors"). Do NOT hide a downloader inside the store build — that risks a developer-account ban.
- **Budget: near-zero.** The only planned spend is the one-time $25 Google Play registration. Everything else must use free tools, free hosting and free-licensed models.
- **Distribution:** Google Play (store build, Pro unlock via Play Billing) + GitHub Releases / F-Droid (full build). Whole project open source under GPL-3.0 (required anyway because youtubedl-android is GPL-3.0); donations via GitHub Sponsors / Ko-fi.

## Proposed stack (not final)

- Kotlin + Jetpack Compose, Hilt for DI, Room for recipes/history, WorkManager (foreground service + progress notification) for jobs.
- Media: AndroidX Media3 Transformer (hardware encoding) as the primary engine; FFmpeg for what Media3 can't do (exotic formats, GIF, audio filters, burned-in captions). Note: arthenica ffmpeg-kit was retired in 2025 — use a maintained fork or a custom build.
- Vision: ML Kit Subject Segmentation (free) or U²-Net (Apache-2.0) via LiteRT for background removal; face/person tracking for smart reframe. Do NOT use BRIA RMBG-1.4/2.0 — non-commercial licence, paid licence required for a paid app.
- Speech: whisper.cpp for on-device captions.
- Downloader (full build only): youtubedl-android (bundles yt-dlp + Python + FFmpeg) with its built-in yt-dlp self-updater. Alternative: NewPipe Extractor (pure Java, fewer sites).

## Module layout

```
:app               UI, navigation, share intake + tool router
:core:pipeline     Job, Step, Recipe models; planner; executor
:engine:media      Media3 Transformer + FFmpeg
:engine:vision     segmentation, tracking
:engine:speech     whisper.cpp captions
:feature:download  full flavor only
```

## Pipeline design

- `Job` = input media ref + ordered list of `Step`s (Trim, Crop, Reframe, Caption, Compress, Convert, RemoveBg, ExtractAudio, ...).
- `Recipe` = saved list of steps + params, serialized as JSON in Room (shareable/editable).
- **Step fusing (important):** the planner merges consecutive video steps into ONE Media3 effects chain or ONE FFmpeg filter graph so media is encoded once. Use stream copy (no re-encode) for keyframe-aligned trims and container-only conversions.
- Intermediate files live in cache; final output goes to MediaStore (or SAF location the user picks).

## Build flavors

- `store`: Play Store build. `Downloader` interface bound to a direct-file-link implementation (or no-op). Downloader module not included at all.
- `full`: off-store build (own site / GitHub Releases / F-Droid), per-ABI split APKs, binds the youtubedl-android implementation + self-updater.
- Play rules forbid downloading executable code, which is why yt-dlp self-updating lives only in `full`.

## Costs and licensing rules

- Play service fee: enroll in the 15% tier (first $1M/year) in Play Console.
- Free infrastructure only: GitHub (repo, Releases, Pages for the website), GitHub Actions for CI builds and signing, Hugging Face or GitHub Releases for ML model files, Firebase Crashlytics (store build) / ACRA (F-Droid build), Android Emulator + Firebase Test Lab free quota for device testing.
- FFmpeg: LGPL-only build, no x264/x265; encode with hardware encoders through Media3.
- Allowed models: Whisper (MIT) via whisper.cpp, U²-Net (Apache-2.0), ML Kit. Check the licence of any new model or library before adding it.
- **Model licence = code licence + weights + training data.** Checked 2026-12-20:
  - IS-Net (xuebinqin/DIS): code Apache-2.0, but no licence is stated for the weights (`isnet.pth`, `isnet-general-use.pth`). They were trained on DIS5K, whose Terms of Use (DIS5K-Dataset-Terms-of-Use.pdf in that repo) say non-commercial research/education use only. Commercial use is "prohibited even after copying, editing, processing or any operations" of the dataset without the authors' permission, and distributing it "as it is, or copy, edit, or process[ed]" is prohibited. Treat IS-Net weights (and anything else trained on DIS5K, e.g. BiRefNet) as NOT cleared for a paid app or for redistribution. **Decision (2026-12-20): IS-Net stays out of the code, the conversion script and all releases. It may only be added with the DIS authors' written permission for commercial use and redistribution.**
  - U²-Net / U²-Netp (xuebinqin/U-2-Net): code Apache-2.0; no licence is stated for the weights. The README implies training on DUTS-TR. The DUTS site has no usage terms, only "All rights reserved by the original authors" for the annotations (images come from ImageNet DET). Lower risk than DIS5K, but not explicitly cleared either.
  - Smart-crop detectors (checked 2026-12-21), bundled in the APK under `engine/vision/src/main/assets/detect/` with NOTICE.txt:
    - MediaPipe BlazeFace short range: Apache-2.0 per its model card; trained on consented images from a mobile AR app. Model card rules out surveillance and identity recognition, so use it only to locate faces for framing.
    - MediaPipe EfficientDet-Lite0 int8: Apache-2.0; trained on COCO (annotations CC BY 4.0, images under Flickr terms). COCO's terms page couldn't be fetched to confirm this, so treat it as lower risk but not explicitly verified.
    - Both run on the LiteRT interpreter (not the MediaPipe runtime or Play Services), so they work the same in both flavors.
- Play account: register early — new personal accounts must complete a closed test with testers (about two weeks) before production release.

## Size budget

- Base ~15–25 MB per ABI including FFmpeg.
- ML models downloaded on first use (Whisper ~75 MB, background-removal model ~20–40 MB quantized) — data, not code, so allowed on Play.
- Full flavor adds ~30–60 MB.

## Roadmap

1. Share intake; Trim / Crop / Compress / Convert via Media3; save output (prove the pipeline end to end).
2. Platform export presets (TikTok/Reels/Shorts, YouTube, X, WhatsApp) + FFmpeg fallbacks.
3. Background removal + recipe editor.
4. Smart reframe + auto-captions (the creator hook).
5. `full` flavor with the downloader.

## First task for Claude Code

Scaffold the Gradle multi-module project above (GPL-3.0 LICENSE file, GitHub Actions workflow that builds both flavors) with `store`/`full` flavors, a `Downloader` interface in `:core:pipeline`, the `Job`/`Step`/`Recipe` models, and a working share-sheet → Trim → save flow using Media3 Transformer.
