# VITURE USB protocols (HidLink)

XR Buddy drives VITURE Gen2 glasses (verified: Beast) with its own implementation of their USB
protocol, `glasses-sdk/.../HidLink.kt`, so that builds and releases need no proprietary code.
VITURE's `libglasses.so` stays optional (`SdkLink`): when a build includes it, it is used by
default, and the diag `glasses:link:hid|sdk|auto` switches at the next connect.

The protocol was worked out, for interoperability, by static analysis of `libglasses.so` 2.4.0
(arm64, Ghidra 12.1.4 headless): its packet builder and parser, its transport and the message ids
of the functions the app calls. No VITURE code is copied. Verified on a VITURE Beast
(fw 20.0.01.026_20260716) on the POCO F8 Ultra.

## Transport

- Gen2 glasses (product 0x1201 Beast, 0x1211) answer on **HID interface 5**: interrupt IN 0x85 and
  OUT 0x04, 64-byte reports.
- Other VITURE models use another interface, provider (Gen1) or library (Carina / 6DoF, through
  `libcarina_vio.so`). Not implemented: without the SDK they are display-only glasses.

## Packet (little endian, 64-byte report, zero padded)

| Offset | Size | Field |
|---|---|---|
| 0 | 1 | version, `0x10` (responses: `0x10`–`0xEF`) |
| 1 | 1 | `0x00` in requests; a flag byte in responses |
| 2 | 2 | message id |
| 4 | 2 | payload length |
| 6 | 2 | checksum: 16-bit sum of the payload bytes |
| 8 | n | payload |

- **Reply:** the request id + 0x2000 (get `0x3122` → `0x5122`, set `0x0122` → `0x2122`). Its
  payload starts with a status byte (0 = ok), followed by the value.
- **Report:** sent by the glasses on their own, with an id `0x7xxx`. The first payload byte is the
  value, and the host sends nothing back.

## Commands (Gen2)

The glasses can re-plug the display before acknowledging some commands, so the SDK sends them
without waiting for the reply. HidLink waits briefly for those and treats a missing reply as sent.

| Value | Set (payload) | Get | Report | Verified with HidLink |
|---|---|---|---|---|
| Brightness | 0x0122 `[level, 0]`, 0..8 | 0x3122 | 0x7122 | set, get, report (button) |
| Volume | 0x0201 `[level, 0]` | 0x3201 | 0x7201 | get |
| Native mode | 0x0140 `[mode]` | 0x3140 | | get |
| Display mode (canvas) | 0x0142 `[0x31..0x42]`, no wait | 0x3142 | 0x7142 (bypass: 0x7141) | set (Standard, Wide, 3D), get, report |
| Bypass display mode | | 0x3141 | | |
| DoF | 0x0143 `[0 off, 1 anchor, 2 follow]` | 0x3143 | 0x7143 | set, get |
| Side mode | 0x0144 `[0/1]` | 0x3144 | | set, get |
| Display distance | 0x0127 `[1..10]`, no wait | 0x3127 | | set, get |
| Display size | 0x0128 `[0..4]`, no wait | 0x3128 | | set, get |
| Lens tint (film) | 0x0330 `[steps 0..8]`, no wait | 0x3330 | 0x7330 (steps) | set, get, report (button) |
| Duty cycle | 0x0125 `[1..99]`, no wait | 0x3125 | | get |
| Recenter | 0x0130 `[0]`, no wait | | | sent |
| Wear sensor | | 0x3321 | 0x7321 | get, report (taken off / put on) |
| Firmware version | | 0x3003 (ASCII after the status) | | get |

The regression smoke test passes 11/11 on the HID link, and 11/11 on a build with neither
`libglasses.so` nor the VITURE headers (camera peek through `UvcCapture`).

## Not implemented or not verified

- The volume report (0x7201): its id comes from the SDK's parser, but no volume report arrived in
  two listening windows. The glasses' volume buttons may act on the USB audio device only. The
  brightness, tint, wear and display-mode reports did arrive.
- IMU streaming (open 0x0301, data 0x0307 / 0x0308 / 0x0309). Only the diagnostics use it, so
  HidLink reports it as unsupported.
- The board serial hash (the SDK's `get_sn_hash`), shown only in logs.
- (Camera peek is not part of this protocol: the camera is a standard UVC device, 0C45:6368,
  isochronous MJPEG 1920x1080 @30. `UvcCapture` negotiates it over Android's USB API and moves the
  isochronous packets in `uvc_capture.cpp` over usbfs. usbfs refuses large iso URBs here with ENOMEM,
  so it keeps 16 URBs of 8 packets in flight.)
- The other VITURE models' commands below are implemented but untested on hardware ([#1](https://github.com/Nargarnd/XR-Buddy/issues/1)).

## Other VITURE models (implemented, untested)

From the SDK's per-model branches; model table in `glasses-sdk/.../VitureModels.kt`. None of
these has been tried on real glasses yet.

| Model | Product ids | Family | HID interface | Native mode |
|---|---|---|---|---|
| Beast | 0x1201, 0x1211 | Gen2 (V2) | 5 | yes (verified) |
| Pro 2 | 0x1301 | Gen2 (V2) | 0 | no |
| One | 0x1011, 0x1013, 0x1017 | Gen1 (V1) | 1 | no |
| Lite | 0x1015, 0x101B | Gen1 (V1) | 1 | no |
| Pro | 0x1019, 0x101D | Gen1 (V1) | 1 | no |
| Luma | 0x1121, 0x1131 | Gen1 (V1) | 1 | no |
| Luma Pro | 0x1141 | Gen1 (V1) | 1 | no |
| Luma Cyber | 0x1151 | Gen1 (V1) | 1 | no |
| Luma Ultra | 0x1101, 0x1104 | Carina | — | not implemented: the SDK drives it through `libcarina_vio` |

**V1 packet** (Gen1, 64-byte report, little endian): `[0..1]` FF FE · `[2..3]` CRC-16/XMODEM
(polynomial 0x1021, initial 0) over bytes 4 to 17 + payload · `[4..5]` payload length + 12 ·
`[6..13]` zero · `[14..15]` message id · `[16..17]` zero · `[18..]` payload. Replies are assumed to
carry the request id (to be confirmed).

**Message ids** (get replies: status byte, then the value):

| Value | Gen1 set / get | Gen2 set / get | Notes |
|---|---|---|---|
| Brightness | 0x0006 / 0x0005 | 0x0122 / 0x3122 | max 6 on One and Lite, 8 elsewhere; payload 2 bytes |
| Volume | 0x0033 / 0x0032 | 0x0201 / 0x3201 | max 8 (Beast 15); payload 2 bytes |
| Tint (film) | 0x000E `[on/off]` / 0x002F | 0x0330 `[steps]` / 0x3330 | none on the Pro 2 |
| Display mode (bypass) | 0x0008 / 0x0007 | 0x0141 / 0x3141 | codes below |
| Duty cycle | 0x000A / 0x0009 | 0x0125 / 0x3125 | |
| Firmware version | 0x0001 | 0x3003 | |
| Wear sensor | — | 0x3321 | Beast and Pro 2 |

**Bypass display modes** (models without native mode switch the canvas with these):
0x31 1920x1080 @60, 0x32 3840x1080 SBS @60, 0x33 1080 @90, 0x34 1080 @120, 0x35 3840x1080 SBS @90,
0x41 1920x1200 @60, 0x42 3840x1200 SBS @60, 0x43 1200 @90, 0x44 1200 @120, 0x45 3840x1200 SBS @90.
There is no UltraWide. HidLink translates them to and from the native codes the app uses, and picks
the 1080- or 1200-line family from the mode read at connect.

**Reports:** Gen1 0x0301 brightness, 0x0302 display mode, 0x0303 tint, 0x0304 volume, 0x030D
display-mode index (1..4 → 0x31, 0x33, 0x34, 0x32). Gen2 as above.
