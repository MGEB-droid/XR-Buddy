# Depth model export

Rebuilds `app/src/main/assets/models/depth_anything_v2_small_308x546.tflite`, the Immersive 3D depth
model (Depth Anything V2 Small, Apache-2.0). Nothing here is part of the Android build.

LiteRT's converter has no Windows wheels, so this runs on Linux (WSL works):

```bash
python3 -m venv venv && . venv/bin/activate
pip install torch --index-url https://download.pytorch.org/whl/cpu
pip install litert-torch opencv-python-headless huggingface_hub
git clone https://github.com/DepthAnything/Depth-Anything-V2 dav2   # commit a561b849
python -c "from huggingface_hub import hf_hub_download as d; d('depth-anything/Depth-Anything-V2-Small', 'depth_anything_v2_vits.pth', local_dir='dav2')"
python export_depth_model.py dav2 dav2/depth_anything_v2_vits.pth 308 546 depth_anything_v2_small_308x546.tflite
```

The game model (`depth_anything_v2_small_224x392.tflite`) shares
99 % of its weights with the video model, so the APK doesn't carry it as is: the build packs it as a
~1 MB delta against the video model (`PackDepthModels` in `app/build.gradle.kts`, format in
`media/depth/ModelDelta.kt`), and the phone rebuilds it in app storage the first time the game
profile runs, checking it against the original's SHA-256. Replacing either file needs nothing more
than a rebuild of the app.

Sizes must be multiples of 14. Measured on the POCO F8 Ultra GPU (LiteRT 2.3.2): 308x546 ~30 ms,
364x644 ~67 ms. litert-community's 518x686 int8 export took ~75 ms. To try a model without
rebuilding, copy it to the app's `files/models/depth.tflite`, which overrides the bundled one.
