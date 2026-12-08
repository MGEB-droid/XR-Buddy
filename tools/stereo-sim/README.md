# AI 3D simulator

Runs AI 3D (Immersive 3D) on a PC: the bundled depth model, then the depth guide and view synthesis
shaders of `app/src/main/java/dev/nargarnd/xrbuddy/media/StereoView.kt`, on one still frame. Use it
to compare a change to the depth refinement, a depth curve or the view synthesis against `main` on
the same frames before it goes to the glasses (#2). Nothing here is part of the Android build.

```powershell
pip install moderngl numpy pillow ai-edge-litert   # in a virtual environment outside the repository
python tools\stereo-sim\stereo_sim.py --scene all -o build\stereo-sim
python tools\stereo-sim\stereo_sim.py frame.png -o build\stereo-sim\frame --strength medium
```

It needs a GPU with OpenGL 3.3 and the models from Git LFS (`git lfs pull`). The output folder above
is git-ignored. Five scenes at three strengths take about 50 s, mostly the CPU inference (~0.5 s
per frame for the video model) and the measurement.

## What it does

The same steps as the phone, in order:

1. The picture is drawn down to the model's input size with `FRAGMENT_PLAIN` (`StereoView.feedDepth`).
2. The model runs on LiteRT's CPU (the phone uses its GPU, so the numbers differ slightly).
3. The output is normalised as `DepthNormalizer` does for the first frame of a shot: 2nd to 98th
   percentile to 0..255. With one still frame there is no history to smooth.
4. `FRAGMENT_DEPTH_GUIDE` refines it against the picture, into a 1280 px wide map
   (`--no-guide` for plain bilinear depth, like `sbs:guide:0`). The game profile runs without the
   refinement on the phone, so `--model game` turns it off unless you give `--guide`.
5. `FRAGMENT_IMMERSIVE` draws both eyes into a 3D SBS panel, the picture letterboxed into each half
   (`--eye`, default 1920x1080 for the VITURE Beast), with the tap count of `StereoView`.

The shaders come from `StereoView.kt`, the strengths from `SbsSession.Strength`, so there is no second
copy to keep in step. To compare with `main`, render both: `--shaders` takes any copy of
`StereoView.kt` (`git show main:app/src/main/java/dev/nargarnd/xrbuddy/media/StereoView.kt > old.kt`).
`--model game` runs the game profile's model, and a path runs any other `.tflite` file.

`--shaders` swaps only the GLSL. What the Kotlin around it does (the tap count, the guide map's
size, the uniforms and texture units) is this copy of `stereo_sim.py`. A shader change that adds a
uniform needs a matching line in `StereoSim.render`. Until then the tool warns that the uniform runs
at 0.

## Output

Per scene: `input.png`, `model_input.png`, `depth_model.png` (the model's normalised map, at its size,
white = near), `depth_guided.png` (after the guide pass), and per strength `<strength>_sbs.png` (the
panel), `<strength>_anaglyph.png` (red/cyan, for a monitor), `<strength>_disparity.png` and
`report.txt`.

The left/right offsets are measured on the output, not taken from the depth map: block matching
between the two eyes finds where each point of the left view is in the right one. A point counts
only if it has texture, its best match is clearly better than any other offset, and matching the
right view back against the left one gives the same offset.
`<strength>_disparity.png` shows the offset: red is in front of the screen, blue is behind it, and
grey is not measured. The report gives, per strength:

- the largest offset the strength allows (`at most`);
- the measured offsets (2nd, 50th and 98th percentile) and the share of the picture where they
  could be measured;
- how far the measured offset is from the offset the guided depth asks for, at the picture column
  the point comes from (half-way between the two eyes): the median, and the
  share of points off by more than 1 px. Points off by more than that are where the view synthesis
  breaks the picture: disocclusion gaps, stretched edges, torn text.

## Scenes

`--scene`, all synthetic:

- `room`: a checkered floor, a brick wall and three spheres from 2.5 to 9 m away. Every surface has a grain
  fixed to it, so the offsets can be measured almost everywhere.
- `subtitles`: the room with two lines of white subtitles. The text should stay sharp.
- `sky`: a low-contrast sky over a far floor, and one sphere close by. These are flat areas next to
  a sharp edge.
- `page`, `home`: the white web page and Glasses Home of `tools/hud-sim`, for the 3D desktop. On a
  flat page every point should be at one depth.

For your own input, use one eye's picture (Mono). Keep frames of real films and real screens out of
the repository.

## What it is not

It is one still frame on a desktop GPU, not the glasses. It has no motion, so it does not show the
range smoothing over time, the warp or the pinning of static overlays. It gives no frame times, and
it does not tell whether the result is comfortable to look at: that is judged on the glasses. A
shader that compiles here can still fail on the phone's GLSL ES compiler; check `adb logcat` for
`compile failed` or `link failed` the first time AI 3D starts.
