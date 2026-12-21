# Android UVC Viewer

A standalone Android application for connecting USB UVC cameras and capture devices to a phone and viewing their live video.

This repository starts by extracting the existing DroneGCS USB viewing path without its neural-network pipeline. The first milestone intentionally keeps the current AUSBC-based capture implementation isolated; subsequent work will optimize the UVC transport and remove avoidable frame conversions.

## Scope

- USB host device discovery and permission handling
- UVC attach/detach and reconnect lifecycle
- Live preview using the pinned AndroidUSBCamera UVC implementation
- MJPEG first, with YUYV fallback when the requested stream produces no frames
- Basic frame-rate and frame-format diagnostics
- No YOLO, LiteRT, Qualcomm HTP, FastRPC, Vulkan GMC/LK, or object tracker dependencies

## Build

Requirements: JDK 17, Android SDK Platform 36, Android NDK 28.1.13356709, CMake 3.22.1, and Gradle 8.13.

Prepare the pinned UVC sources, then build:

```bash
bash scripts/prepare_uvc.sh
gradle assembleDebug
```

The UVC libraries are fetched from the exact upstream commit recorded in `scripts/prepare_uvc.sh`. They are generated under `uvc/` and are not copied into DroneGCS or maintained as an unpinned dependency.

## Current limitations

The initial extraction preserves the existing AUSBC preview callback path, including its decoded callback format. This is a functional baseline, not the final low-copy architecture. In particular, callback conversion overhead and actual negotiated UVC transport mode must be measured before optimizing MJPEG/YUY2 handling.

The first version requests 1920×1080 and relies on the UVC library's supported FPS negotiation. A requested mode is not proof of the mode actually negotiated by the device.

## Hardware validation

Initial target: Samsung Galaxy Z Fold 7 (SM-F966B) with the user's MS2130-based USB capture device. No device-runtime validation is claimed until tested on hardware.

## Third-party code

The UVC implementation is based on [AndroidUSBCamera](https://github.com/ernestp/AndroidUSBCamera), pinned to commit `09df386a46e6aef22e4a020105246b2c9805ed05`, licensed under Apache-2.0. The preparation script downloads its source and license. See `THIRD_PARTY_NOTICES.md`.

## Relationship to DroneGCS

This is an independent viewer project. Changes here must not silently alter DroneGCS Production or Test Lab. Shared low-level UVC components may be reused later through an explicit, reviewed integration.
