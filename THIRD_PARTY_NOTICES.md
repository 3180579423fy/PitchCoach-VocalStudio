# Third-Party Notices

## 1. Acoustic Guitar Reference Sample

PitchCoach includes `app/src/main/res/raw/acoustic_guitar_gc.wav`, derived from `gc.wav` in the `pdx-cs-sound/wavs` repository.

- Source: https://github.com/pdx-cs-sound/wavs
- Original sample: https://github.com/pdx-cs-sound/wavs/blob/main/gc.wav
- Author: Bart Massey
- License: CC0, as stated by the source repository README for samples without other notices.

The app uses this recording as the timbral source for guitar reference tones and pitch-shifts it to the selected string target.

## 2. Offline Vocal & Instrumental Separation Models (UVR MDX-Net)

PitchCoach bundles two open-source MDX-Net ONNX models from the Ultimate Vocal Remover (UVR) ecosystem for offline on-device stem separation:

- `app/src/main/assets/models/UVR_MDXNET_1_9703.onnx` (Vocals primary stem)
- `app/src/main/assets/models/UVR-MDX-NET-Inst_HQ_4.onnx` (Instrumental primary stem)
- Source: https://github.com/TRvlvr/model_repo / https://github.com/Anjok07/ultimatevocalremovergui

## 3. ONNX Runtime

On-device neural network inference is powered by ONNX Runtime (`com.microsoft.onnxruntime:onnxruntime-android`), licensed under the MIT License.

- Source: https://github.com/microsoft/onnxruntime
