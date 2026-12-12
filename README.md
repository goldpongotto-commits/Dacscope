# DACscope

Android USB DAC diagnostic starter for Android 11 / USB OTG, no root.

## Current scope (v0.1.0)
- Enumerates attached USB devices and requests Android USB permission.
- Selects an audio-class device when possible.
- Reports VID/PID, device node, manufacturer/product/version strings, interfaces, endpoint addresses/directions/types, packet sizes and intervals.
- Exports JSON and TXT reports through Android's Storage Access Framework.
- Read-only by design: no vendor-specific control writes, bulk writes, DSP changes, or firmware flashing.

## Important limitations
- Android's public `UsbDevice` API exposes a subset of descriptors. This starter does not claim to dump every raw descriptor.
- A USB Audio class interface is not proof that a vendor DSP control protocol exists.
- Protocol analysis beyond enumeration requires a known, safe vendor protocol or carefully validated read-only requests. Do not guess vendor request codes.
- The app currently scans the first attached audio-class device (or first USB device if none is classed as audio).

## Build
Open this folder in Android Studio with JDK 17 and Android SDK 35. Build the `app` debug variant.
