#!/usr/bin/env python3
"""Runs XR Buddy's AI 3D (Immersive 3D) on a PC: the bundled depth model and the stereo shaders.

One still frame goes through what StereoView and DepthEngine do on the phone: the picture drawn
down to the model's input size, the depth model (LiteRT, on the CPU here), the percentile
normalisation of DepthNormalizer, the depth guide pass (FRAGMENT_DEPTH_GUIDE) and the view
synthesis pass (FRAGMENT_IMMERSIVE) for both eyes at Weak, Medium and Strong. The GLSL is read
from StereoView.kt and the strengths from SbsSession.kt, so there is no second copy.

    pip install moderngl numpy pillow ai-edge-litert
    python tools/stereo-sim/stereo_sim.py --scene all -o build/stereo-sim
    python tools/stereo-sim/stereo_sim.py frame.png -o build/stereo-sim/frame --strength strong

It is a still frame on a desktop GPU, not the glasses: no motion (temporal smoothing, the warp,
pinning), no frame times, and no say on whether the result is comfortable to look at.
"""
import argparse
import importlib.util
import re
import sys
import time
from pathlib import Path

import moderngl
import numpy as np
from PIL import Image

REPO = Path(__file__).resolve().parents[2]
STEREO_VIEW = REPO / "app/src/main/java/dev/nargarnd/xrbuddy/media/StereoView.kt"
SBS_SESSION = REPO / "app/src/main/java/dev/nargarnd/xrbuddy/media/SbsSession.kt"
MODELS = {
    "video": REPO / "app/src/main/assets/models/depth_anything_v2_small_308x546.tflite",
    "game": REPO / "app/src/main/assets/models/depth_anything_v2_small_224x392.tflite",
}
IMAGENET_MEAN = np.array([0.485, 0.456, 0.406], dtype=np.float32)
IMAGENET_STD = np.array([0.229, 0.224, 0.225], dtype=np.float32)
IDENTITY = (1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1)


def _load_hud_sim():
    """tools/hud-sim/hud_sim.py, for its shader loader and synthetic pages (its folder name has a dash)."""
    spec = importlib.util.spec_from_file_location("hud_sim", REPO / "tools/hud-sim/hud_sim.py")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


hud_sim = _load_hud_sim()


def strengths(path: Path = SBS_SESSION) -> dict:
    """The Immersive 3D strengths of SbsSession.Strength: name -> shift (fraction of the picture width)."""
    enum = re.search(r"enum class Strength\b[^{]*\{([^}]*)\}", path.read_text(encoding="utf-8"))
    found = re.findall(r'(\w+)\("[^"]*", ([\d.]+)f\)', enum.group(1)) if enum else []
    if not found:
        raise SystemExit(f"no Strength entries found in {path}")
    return {name.lower(): float(shift) for name, shift in found}


# ---- the depth model and DepthNormalizer ----

class DepthModel:
    """DepthEngine.infer without the threads: RGBA top row first in, raw inverse depth out (larger = nearer)."""

    def __init__(self, path: Path):
        from ai_edge_litert.interpreter import Interpreter
        if not path.is_file() or path.stat().st_size < 1_000_000:
            raise SystemExit(f"{path} is missing or is a Git LFS pointer: run `git lfs pull`")
        self.interp = Interpreter(model_path=str(path))
        self.interp.allocate_tensors()
        inp = self.interp.get_input_details()[0]
        self.out_index = self.interp.get_output_details()[0]["index"]
        self.in_index = inp["index"]
        shape = list(inp["shape"])
        # The two conventions DepthEngine.load tells apart by the shape.
        self.planar = len(shape) == 4 and shape[1] == 3 and shape[3] != 3
        if self.planar:
            self.height, self.width = shape[2], shape[3]
            self.mean, self.std = IMAGENET_MEAN, IMAGENET_STD
        elif len(shape) == 4 and shape[3] == 3:
            self.height, self.width = shape[1], shape[2]
            self.mean, self.std = np.zeros(3, np.float32), np.ones(3, np.float32)
        else:
            raise SystemExit(f"unsupported model input {shape}")
        self.ms = 0.0

    def run(self, rgba: np.ndarray) -> np.ndarray:
        rgb = rgba[..., :3].astype(np.float32) / 255.0
        x = (rgb - self.mean) / self.std
        x = x.transpose(2, 0, 1)[None] if self.planar else x[None]
        self.interp.set_tensor(self.in_index, np.ascontiguousarray(x, dtype=np.float32))
        t = time.perf_counter()
        self.interp.invoke()
        self.ms = (time.perf_counter() - t) * 1000
        return self.interp.get_tensor(self.out_index).reshape(self.height, self.width).astype(np.float32)


def normalize(raw: np.ndarray, low=0.02, high=0.98, bins=1024) -> np.ndarray:
    """DepthNormalizer.process for a first frame (no history): 2nd..98th percentile to 0..255, the
    percentiles taken from every 4th value of maps with 40,000 values or more."""
    flat = raw.ravel()
    sample = flat[::4] if flat.size >= 40_000 else flat
    lo_v, hi_v = float(sample.min()), float(sample.max())
    span = max(hi_v - lo_v, 1e-6)
    idx = ((sample - lo_v) * ((bins - 1) / span)).astype(np.int32)
    hist = np.bincount(idx, minlength=bins)
    acc = np.cumsum(hist)

    def pct(p):
        return lo_v + int(np.searchsorted(acc, int(p * sample.size), side="right")) * span / (bins - 1)

    lo, hi = pct(low), pct(high)
    scale = 255.0 / max(hi - lo, 1e-6)
    v = raw * scale + (0.5 - lo * scale)
    return np.where(v <= 0.5, 0, np.where(v >= 255.5, 255, v)).astype(np.uint8)


# ---- the GL passes ----

class StereoSim:
    def __init__(self, model: Path, shader_source: Path = STEREO_VIEW):
        self.ctx = moderngl.create_standalone_context()
        s = hud_sim.kotlin_shaders(shader_source)

        def program(vs, fs):
            return self.ctx.program(vertex_shader=hud_sim.to_desktop(s[vs], False),
                                    fragment_shader=hud_sim.to_desktop(s[fs], True))

        self.plain = program("VERTEX", "FRAGMENT_PLAIN")
        self.guide = program("VERTEX_PICTURE", "FRAGMENT_DEPTH_GUIDE")
        self.immersive = program("VERTEX_PICTURE", "FRAGMENT_IMMERSIVE")
        taps = re.search(r"const val MAX_TAPS = (\d+)", shader_source.read_text(encoding="utf-8"))
        self.max_taps = int(taps.group(1)) if taps else 32  # older copies had the 32 written in the shader
        self.quad = self.ctx.buffer(np.array([-1, -1, 1, -1, -1, 1, 1, 1], dtype="f4").tobytes())
        self.model = DepthModel(model)
        self._warned = set()

    def _warn_unset(self, prog, names):
        """A uniform this tool does not set runs at 0, which the phone may not do: say so, once."""
        for name in prog:
            member = prog[name]
            if isinstance(member, moderngl.Uniform) and name not in names and (id(prog), name) not in self._warned:
                self._warned.add((id(prog), name))
                print(f"warning: uniform {name} is not set by stereo_sim.py and runs at 0; set it in StereoSim.render",
                      file=sys.stderr)

    def _draw(self, prog, fbo, uniforms, textures, viewport=None, clear=True):
        self._warn_unset(prog, set(uniforms) | {name for name, _ in textures})
        fbo.use()
        if viewport:
            fbo.viewport = viewport
        if clear:
            fbo.clear(0.0, 0.0, 0.0, 1.0)
        for unit, (name, tex) in enumerate(textures):
            tex.use(unit)
            if name in prog:
                prog[name].value = unit
        for name, value in uniforms.items():
            if name in prog:  # the GLSL compiler drops uniforms a shader does not use
                prog[name].value = value
        vao = self.ctx.vertex_array(prog, [(self.quad, "2f", "aPos")])
        vao.render(moderngl.TRIANGLE_STRIP)
        vao.release()

    def _texture(self, size, components, data=None, dtype="f1"):
        tex = self.ctx.texture(size, components, data, dtype=dtype)
        tex.repeat_x = tex.repeat_y = False  # linearClamp
        tex.filter = (moderngl.LINEAR, moderngl.LINEAR)
        return tex

    def render(self, image: Image.Image, shifts: dict, eye=(1920, 1080), guide=True, tap_step=1.5) -> dict:
        """Depth maps and both eyes' views of [image] (one eye's picture, Mono) at each of [shifts]."""
        img = image.convert("RGBA")
        w, h = img.size
        aspect = w / h
        # Row 0 of a GL texture is the bottom of the picture, as with SurfaceTexture's matrix applied.
        src = self._texture((w, h), 4, img.transpose(Image.FLIP_TOP_BOTTOM).tobytes())
        picture = {"uSt": IDENTITY, "uHdr": 0, "uPeakNits": 1000.0}
        out = {"input": img.convert("RGB")}

        # StereoView.feedDepth: the whole picture at the model's size, upside down so that the
        # first row read back is the picture's top row.
        m = self.model
        small = self._texture((m.width, m.height), 4)
        fbo = self.ctx.framebuffer(color_attachments=[small])
        self._draw(self.plain, fbo, {**picture, "uScale": (1.0, 1.0), "uCrop": (0.0, 1.0, 1.0, -1.0)}, [("sTex", src)])
        rgba = np.frombuffer(fbo.read(components=4), np.uint8).reshape(m.height, m.width, 4)
        out["model_input"] = Image.fromarray(rgba[..., :3].copy())
        raw = m.run(rgba)
        depth = normalize(raw)  # top row first, 255 = nearest
        out["depth_model"] = Image.fromarray(depth)
        depth_tex = self._texture((m.width, m.height), 1, depth.tobytes())

        # StereoView.guideDepth: the model's map refined against the picture, picture coordinates.
        gw = 1280  # min(decoder width, 1280): the SBS player has no buffer size, the desktop's is 1920
        gh = max(1, int(gw / aspect))
        guide_tex = self._texture((gw, gh), 1)
        guide_fbo = self.ctx.framebuffer(color_attachments=[guide_tex])
        self._draw(self.guide, guide_fbo,
                   {**picture, "uScale": (1.0, 1.0), "uCrop": (0.0, 0.0, 1.0, 1.0),
                    "uTexel": (1.0 / m.width, 1.0 / m.height), "uDebug": 0 if guide else 1,
                    "uPin": 0, "uPinView": 0, "uWarp": 0, "uFlowRange": (0.0, 0.0)},
                   [("sTex", src), ("uDepth", depth_tex), ("uMotion", depth_tex), ("uFlow", depth_tex)])
        guided = np.frombuffer(guide_fbo.read(components=1), np.uint8).reshape(gh, gw)[::-1]
        out["depth_guided"] = Image.fromarray(guided.copy())

        # StereoView.onDrawFrame: each eye letterboxed into its half of the panel.
        eye_w, eye_h = eye
        view_aspect = eye_w / eye_h
        sx = 1.0 if aspect > view_aspect else aspect / view_aspect
        sy = view_aspect / aspect if aspect > view_aspect else 1.0
        panel = self._texture((2 * eye_w, eye_h), 4)
        panel_fbo = self.ctx.framebuffer(color_attachments=[panel])
        out["views"] = {}
        for name, shift in shifts.items():
            reach_px = shift * eye_w * sx
            taps = max(8, min(self.max_taps, int(2 * reach_px / tap_step + 1)))
            panel_fbo.use()
            panel_fbo.viewport = (0, 0, 2 * eye_w, eye_h)
            panel_fbo.clear(0.0, 0.0, 0.0, 1.0)
            for e in (0, 1):
                # Left eye: near points move right, right eye: left.
                self._draw(self.immersive, panel_fbo,
                           {**picture, "uScale": (sx, sy), "uCrop": (0.0, 0.0, 1.0, 1.0),
                            "uShift": shift if e == 0 else -shift, "uTaps": taps, "uShowDepth": 0},
                           [("sTex", src), ("uDepth", guide_tex)], viewport=(e * eye_w, 0, eye_w, eye_h), clear=False)
            sbs = Image.frombytes("RGBA", (2 * eye_w, eye_h), panel_fbo.read(components=4)).transpose(Image.FLIP_TOP_BOTTOM).convert("RGB")
            out["views"][name] = {"sbs": sbs, "shift": shift, "taps": taps, "content_px": eye_w * sx,
                                  "box": (int(round((1 - sx) / 2 * eye_w)), int(round((1 - sy) / 2 * eye_h)),
                                          int(round((1 + sx) / 2 * eye_w)), int(round((1 + sy) / 2 * eye_h)))}
        for o in (src, small, fbo, depth_tex, guide_tex, guide_fbo, panel, panel_fbo):
            o.release()
        return out


# ---- measuring the result ----

def _box(a: np.ndarray, r: int) -> np.ndarray:
    """Mean over a (2r+1) x (2r+1) window, edges clamped."""
    k = 2 * r + 1
    p = np.pad(a, r + 1, mode="edge").cumsum(0).cumsum(1)
    return (p[k:, k:] - p[:-k, k:] - p[k:, :-k] + p[:-k, :-k])[: a.shape[0], : a.shape[1]] / (k * k)


def disparity(left: np.ndarray, right: np.ndarray, max_d: int, r: int = 4):
    """Horizontal offset d (px) per pixel of [left] such that left[y, x] matches right[y, x - d],
    by block matching (mean absolute difference over a (2r+1)^2 window), with sub-pixel refinement.
    Also returns where it is trustworthy: enough texture, and a clear best match."""
    L = left.astype(np.float32)
    R = right.astype(np.float32)
    ds = np.arange(-max_d, max_d + 1)
    cost = np.empty((len(ds), *L.shape), np.float32)
    for i, d in enumerate(ds):
        shifted = np.roll(R, d, axis=1)  # shifted[x] = R[x - d]
        cost[i] = _box(np.abs(L - shifted), r)
    best = cost.argmin(0)
    y, x = np.indices(L.shape)
    c0 = cost[best, y, x]
    cm = cost[np.clip(best - 1, 0, len(ds) - 1), y, x]
    cp = cost[np.clip(best + 1, 0, len(ds) - 1), y, x]
    den = cm - 2 * c0 + cp
    sub = np.where(den > 1e-6, 0.5 * (cm - cp) / np.maximum(den, 1e-6), 0.0)
    d = ds[best] + np.clip(sub, -0.5, 0.5)
    texture = np.sqrt(np.maximum(_box(L * L, r) - _box(L, r) ** 2, 0))
    # Ambiguity: the best match away from the winner's own neighbours (those only tell the
    # sub-pixel phase). And left-right consistency: matching the right view against the left one
    # must land back on the same offset.
    second = np.full(L.shape, np.inf, np.float32)
    best_r = np.zeros(L.shape, np.int64)
    cost_r = np.full(L.shape, np.inf, np.float32)
    for i, dv in enumerate(ds):
        far = np.abs(best - i) >= 2
        np.minimum(second, np.where(far, cost[i], np.inf), out=second)
        c = np.roll(cost[i], -dv, axis=1)  # right view's pixel x against left x + d
        better = c < cost_r
        cost_r = np.where(better, c, cost_r)
        best_r = np.where(better, i, best_r)
    d_int = ds[best]
    back = ds[best_r[y, np.clip(x - d_int, 0, L.shape[1] - 1)]]
    consistent = np.abs(back - d_int) <= 1
    edge = (best == 0) | (best == len(ds) - 1)
    good = (texture > 4.0) & (second - c0 > 0.5) & consistent & ~edge
    good[:, : max_d + r] = False
    good[:, -(max_d + r):] = False
    return d, good


def measure(view: dict, guided: Image.Image) -> dict:
    """The left/right offsets of one strength, measured on its output, against what the depth asks for."""
    sbs = np.asarray(view["sbs"].convert("L"), np.float32)
    eye_w = sbs.shape[1] // 2
    x0, y0, x1, y1 = view["box"]
    left = sbs[y0:y1, x0:x1]
    right = sbs[y0:y1, eye_w + x0:eye_w + x1]
    expected_max = 2 * view["shift"] * 0.5 * view["content_px"]
    max_d = int(np.ceil(expected_max)) + 3
    d, good = disparity(left, right, max_d)
    # What the depth map asks for: 2 * shift * (depth - 0.5) picture widths, with the depth of the
    # picture column the point comes from. The left eye moved it right by half the offset, so that
    # column is x - d/2, not x: near a depth edge the two differ.
    depth = np.asarray(guided.resize((left.shape[1], left.shape[0]), Image.BILINEAR), np.float32) / 255.0
    src = np.clip(np.arange(left.shape[1])[None, :] - d / 2, 0, left.shape[1] - 1)
    i0 = np.floor(src).astype(np.int64)
    i1 = np.minimum(i0 + 1, left.shape[1] - 1)
    f = src - i0
    rows = np.arange(left.shape[0])[:, None]
    at_src = depth[rows, i0] * (1 - f) + depth[rows, i1] * f
    want = 2 * view["shift"] * (at_src - 0.5) * view["content_px"]
    err = np.abs(d - want)[good]
    meas = d[good]
    res = {
        "taps": view["taps"],
        "max_px": expected_max,
        "measured_px": np.percentile(meas, [2, 50, 98]) if meas.size else np.array([np.nan] * 3),
        "coverage": good.mean(),
        "median_error_px": float(np.median(err)) if err.size else float("nan"),
        "off_by_1px": float((err > 1.0).mean()) if err.size else float("nan"),
    }
    res["map"] = disparity_image(d, good, expected_max)
    return res


def disparity_image(d: np.ndarray, good: np.ndarray, scale: float) -> Image.Image:
    """Measured offset as colour: red = in front of the screen, blue = behind, grey = not measured."""
    t = np.clip(d / max(scale, 1e-6), -1, 1)
    rgb = np.zeros((*d.shape, 3), np.float32)
    rgb[..., 0] = np.where(t > 0, 255 * t, 0)
    rgb[..., 2] = np.where(t < 0, -255 * t, 0)
    rgb[..., 1] = 40
    rgb[~good] = 70
    return Image.fromarray(rgb.astype(np.uint8))


def anaglyph(sbs: Image.Image) -> Image.Image:
    """Red/cyan, to look at the depth with cheap glasses on a monitor."""
    a = np.asarray(sbs)
    w = a.shape[1] // 2
    out = a[:, w:].copy()
    out[..., 0] = a[:, :w].mean(axis=2)
    return Image.fromarray(out)


# ---- synthetic scenes (no frames of real films or screens in the repository) ----

_LATTICE = np.random.default_rng(13).random((256, 256)).astype(np.float32)


def _grain(u, v, cell, amount=1.0):
    """Value noise over surface coordinates (u, v), in cells of [cell] metres, around 1 +- amount/2.
    Fixed to the surface, it moves with the surface's depth, where noise added on the screen would
    sit flat on the screen plane."""
    u = np.nan_to_num(u / cell, posinf=0, neginf=0)
    v = np.nan_to_num(v / cell, posinf=0, neginf=0)
    iu, iv = np.floor(u), np.floor(v)
    fu, fv = u - iu, v - iv
    iu, iv = iu.astype(np.int64) & 255, iv.astype(np.int64) & 255
    a, b = _LATTICE[iv, iu], _LATTICE[iv, (iu + 1) & 255]
    c, d = _LATTICE[(iv + 1) & 255, iu], _LATTICE[(iv + 1) & 255, (iu + 1) & 255]
    n = (a * (1 - fu) + b * fu) * (1 - fv) + (c * (1 - fu) + d * fu) * fv
    return 1 + amount * (n - 0.5)


def _raytrace(w, h, spheres, wall_z=14.0, sky=None, checker=1.0):
    """A floor, a back wall (or a sky) and shaded spheres, seen by a pinhole camera 1.6 m up."""
    with np.errstate(invalid="ignore", over="ignore", divide="ignore"):  # rays that miss carry inf until masked
        return _trace(w, h, spheres, wall_z, sky, checker)


def _trace(w, h, spheres, wall_z, sky, checker):
    fov = np.tan(np.radians(30))
    ys, xs = np.mgrid[0:h, 0:w].astype(np.float32)
    dx = (xs + 0.5 - w / 2) / (w / 2) * fov
    dy = -(ys + 0.5 - h / 2) / (w / 2) * fov
    dz = np.ones_like(dx)
    n = np.sqrt(dx * dx + dy * dy + 1)
    dx, dy, dz = dx / n, dy / n, dz / n
    cam_y = 1.6
    t_best = np.full((h, w), np.inf, np.float32)
    rgb = np.zeros((h, w, 3), np.float32)

    # The back wall at z = wall_z, or a sky gradient with soft clouds.
    t = wall_z / dz
    if sky is None:
        wy = cam_y + t * dy
        wx = t * dx
        row = np.floor(wy / 0.25)
        bx = wx / 0.5 + 0.5 * (row % 2)
        mortar = (np.abs(wy / 0.25 - np.round(wy / 0.25)) < 0.08) | (np.abs(bx - np.round(bx)) < 0.04)
        tone = 0.85 + 0.3 * _grain(np.floor(bx) * 7.3, row * 3.1, 1.0)  # each brick its own shade
        rgb[:] = np.where(mortar[..., None], 0.75, (tone * _grain(wx, wy, 0.04, 0.25))[..., None] * np.array([0.62, 0.38, 0.30]))
        t_best[:] = t
    else:
        g = np.clip(dy * 3 + 0.3, 0, 1)[..., None]
        rgb[:] = (1 - g) * np.array([0.78, 0.84, 0.90]) + g * np.array([0.42, 0.60, 0.85])
        rng = np.random.default_rng(13)
        noise = sum(_box(rng.standard_normal((h, w)).astype(np.float32), r) * r for r in (9, 21, 41))
        rgb += 0.04 * np.clip(noise, 0, None)[..., None]
        t_best[:] = 1e4

    # The floor at y = 0.
    floor = dy < -1e-4
    t = np.where(floor, -cam_y / np.where(floor, dy, -1), np.inf)
    hit = floor & (t < t_best)
    fx, fz = t * dx, t * dz
    sq = (np.floor(fx / checker) + np.floor(fz / checker)) % 2
    col = np.stack([0.25 + 0.5 * sq, 0.25 + 0.5 * sq, 0.27 + 0.48 * sq], -1) * _grain(fx, fz, 0.03, 0.3)[..., None]
    fog = np.clip(t / 40, 0, 0.6)[..., None]
    col = col * (1 - fog) + fog * np.array([0.6, 0.62, 0.65])
    rgb = np.where(hit[..., None], col, rgb)
    t_best = np.where(hit, t, t_best)

    light = np.array([-0.5, 0.8, -0.4])
    light /= np.linalg.norm(light)
    for (cx, cy, cz, r, colour) in spheres:
        ox, oy, oz = -cx, cam_y - cy, -cz
        b = ox * dx + oy * dy + oz * dz
        c = ox * ox + oy * oy + oz * oz - r * r
        disc = b * b - c
        ok = disc > 0
        t = np.where(ok, -b - np.sqrt(np.where(ok, disc, 0)), np.inf)
        hit = ok & (t > 0) & (t < t_best)
        nx, ny, nz = (t * dx - cx) / r, (cam_y + t * dy - cy) / r, (t * dz - cz) / r
        lam = np.clip(nx * light[0] + ny * light[1] + nz * light[2], 0, 1)
        # A pattern fixed to the sphere's surface (longitude, latitude), so it moves with its depth.
        grain = _grain(np.arctan2(nx, -nz) * r * 2, np.arcsin(np.clip(ny, -1, 1)) * r * 2, 0.02, 0.35)
        shade = ((0.2 + 0.8 * lam) * grain)[..., None] * np.array(colour)
        rgb = np.where(hit[..., None], shade, rgb)
        t_best = np.where(hit, t, t_best)
    return Image.fromarray((np.clip(rgb, 0, 1) * 255).astype(np.uint8))


def scene_room(w=1920, h=1080):
    """A checkered floor to a brick wall, and spheres from 2.5 to 9 m: depth all over the picture."""
    return _raytrace(w, h, [(-1.2, 0.6, 3.0, 0.6, (0.85, 0.25, 0.2)), (1.4, 0.9, 5.5, 0.9, (0.2, 0.6, 0.85)),
                            (-0.2, 1.2, 9.0, 1.2, (0.85, 0.75, 0.3))])


def scene_subtitles(w=1920, h=1080):
    """The room with a two-line subtitle: flat white text over a deep scene."""
    from PIL import ImageDraw
    img = scene_room(w, h)
    d = ImageDraw.Draw(img)
    f = hud_sim.font(54, bold=True)
    for i, line in enumerate(["The subtitle should stay flat and sharp,", "and so should these letters."]):
        tw = d.textlength(line, font=f)
        x, y = (w - tw) / 2, h - 190 + i * 70
        d.text((x, y), line, font=f, fill="white", stroke_width=3, stroke_fill="black")
    return img


def scene_sky(w=1920, h=1080):
    """A low-contrast sky over a far floor, with one sphere close by: flat areas next to a sharp edge."""
    return _raytrace(w, h, [(0.9, 1.1, 2.6, 0.7, (0.8, 0.8, 0.82))], sky=True, checker=3.0)


SCENES = {
    "room": scene_room,
    "subtitles": scene_subtitles,
    "sky": scene_sky,
    "page": lambda: hud_sim.demo_page(),   # flat pages: every point should land at one depth
    "home": lambda: hud_sim.demo_home(),
}


def run(sim: StereoSim, name: str, image: Image.Image, out_dir: Path, shifts: dict, args) -> list:
    out_dir.mkdir(parents=True, exist_ok=True)
    r = sim.render(image, shifts, eye=args.eye, guide=args.guide, tap_step=args.tap_step)
    r["input"].save(out_dir / "input.png")
    r["model_input"].save(out_dir / "model_input.png")
    r["depth_model"].save(out_dir / "depth_model.png")
    r["depth_guided"].save(out_dir / "depth_guided.png")
    lines = [f"{name}: model {sim.model.width}x{sim.model.height}, {sim.model.ms:.0f} ms on the CPU, "
             f"depth {'guided' if args.guide else 'bilinear (no guide)'}"]
    for strength, view in r["views"].items():
        view["sbs"].save(out_dir / f"{strength}_sbs.png")
        anaglyph(view["sbs"]).save(out_dir / f"{strength}_anaglyph.png")
        if args.measure:
            m = measure(view, r["depth_guided"])
            m["map"].save(out_dir / f"{strength}_disparity.png")
            lo, mid, hi = m["measured_px"]
            lines.append(f"  {strength:7s} taps {m['taps']:2d}, at most +-{m['max_px']:.1f} px: measured {lo:+.1f} / {mid:+.1f} / {hi:+.1f} px "
                         f"(2/50/98 %) over {m['coverage']:.0%} of the picture; off what the depth asks by "
                         f"{m['median_error_px']:.2f} px (median), more than 1 px on {m['off_by_1px']:.1%}")
        else:
            lines.append(f"  {strength:7s} taps {view['taps']:2d}")
    (out_dir / "report.txt").write_text("\n".join(lines) + "\n", encoding="utf-8")
    return lines


def main():
    p = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    p.add_argument("input", nargs="?", help="one eye's picture (PNG), Mono")
    p.add_argument("--scene", choices=[*SCENES, "all"], help="a built-in synthetic scene instead of a file")
    p.add_argument("-o", "--output", required=True, help="output directory (one per scene with --scene all)")
    p.add_argument("--shaders", type=Path, default=STEREO_VIEW, help="the StereoView.kt to take the shaders from")
    p.add_argument("--model", default="video", help="video, game, or a .tflite file")
    p.add_argument("--strength", default="all", help="weak, medium, strong, all, or a list (weak,strong)")
    p.add_argument("--eye", default="1920x1080", help="one eye's panel size (the Beast in 3D SBS: 1920x1080)")
    p.add_argument("--tap-step", type=float, default=1.5, help="StereoDebug.tapStep: screen px between taps")
    p.add_argument("--guide", action=argparse.BooleanOptionalAction, default=None,
                   help="refine the depth against the picture; --no-guide is sbs:guide:0. Default: on, but off "
                        "with --model game, which the phone runs without it (Desktop3D: refine = !game)")
    p.add_argument("--no-measure", dest="measure", action="store_false", help="skip measuring the offsets")
    a = p.parse_args()
    a.eye = tuple(int(v) for v in a.eye.lower().split("x"))
    if a.guide is None:
        a.guide = a.model != "game"

    all_shifts = strengths()
    wanted = list(all_shifts) if a.strength == "all" else [s.strip().lower() for s in a.strength.split(",")]
    unknown = [s for s in wanted if s not in all_shifts]
    if unknown:
        p.error(f"unknown strength {unknown}; SbsSession.kt has {list(all_shifts)}")
    shifts = {s: all_shifts[s] for s in wanted}

    model = MODELS.get(a.model, Path(a.model))
    sim = StereoSim(Path(model), a.shaders)
    out = Path(a.output)
    if a.scene:
        names = list(SCENES) if a.scene == "all" else [a.scene]
        for name in names:
            print("\n".join(run(sim, name, SCENES[name](), out / name if len(names) > 1 else out, shifts, a)))
    elif a.input:
        print("\n".join(run(sim, Path(a.input).stem, Image.open(a.input), out, shifts, a)))
    else:
        p.error("give an input picture or --scene")


if __name__ == "__main__":
    sys.exit(main())
