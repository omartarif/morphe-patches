# Voice alerts, an add-on for bearinmind's Google Maps patches

One patch, for use with Morphe. It makes the camera and Waze alerts of
[bearinmind's patches](https://github.com/bearinmindcat/morphe-patches) speak: "Speed camera in 300 metres, limit 50",
«Αστυνομία σε 400 μέτρα». His patches stay his and update from his own source; this one is applied on top, in the same run.

## Use

1. In Morphe Manager keep bearinmind's source and [add this one](https://morphe.software/add-source?github=omartarif/morphe-patches).
2. Turn on Expert mode (patches of two sources can only be combined there).
3. Patch Google Maps with his patches, including Speed cameras or Waze alerts, plus **Voice alerts** from here.
4. In Maps: profile picture > Waze & external data source > **Alert sound**, **Voice volume** and **Voice language**.

It needs a text-to-speech engine on the phone and is silent while navigation is muted.

## When bearinmind updates

Nothing to do here: patch again with both sources. The add-on hooks only his two chimes (`org.ungoogled.ui.Chime`), not
Maps itself, so it names no Maps version. If he changes the chimes, patching stops with "Voice alerts needs an update".

## Build

`build.sh` says what it needs. The bundle Morphe downloads is the file in `dist/`, named in `patches-bundle.json`.

This repository began as a fork; everything but the add-on was removed, and remains in the history and in his repository.
GPLv3, like the patches it adds to. Not affiliated with bearinmind, Morphe, Google or Waze.
