# Embeddable Distribution & JVM Client Library (`#1050`)

`client/` (`dev.apksim:apksim-launcher`) provides a zero-dependency pure-JVM client library for
embedding `apksim` inside IDEs, Gradle plugins, JUnit harnesses, MCP servers, and sandboxed hosts
without touching `work/lib/` or standby JVM footprints.

## Stable `APKSIM_HOME` Layout

- `apksim` — launcher script
- `work/apksim.jar` — core runtime JAR
- `work/runtime/lib/*.jar` — relocated runtime classpath
- `work/runtime/android-all-flat.jar` — flattened framework JAR
- `work/runtime/` — native shims, fonts, ICU data
- `work/plugins/<id>/<id>.jar` — opt-in plugins
- `work/app.aot` — optional Leyden AOT cache

`ApksimHome.readOnlyMountPaths()` returns the read-only paths a sandbox wrapper (`bwrap`, Seatbelt)
needs mounted when isolating an untrusted APK.

## Publishable Artifacts (`scripts/build-client.sh`)

- `work/dist/apksim-launcher.jar` (`dev.apksim.client.*`, zero runtime deps)
- `work/dist/apksim-plugin-api.jar` (`dev.apksim.plugin.*`, zero runtime deps)
- `work/dist/apksim-dex.jar` (`dev.apksim.dex.*`, ASM-only DEX-to-JVM translator)

Standalone Linux tarballs (no Docker required): `scripts/package-linux-release.sh VERSION [OUTDIR]`
writes `apksim-<VERSION>-linux-<arch>.tar.gz` and `<name>.SHA256SUMS`.

## Offline Provisioning

- `apksim --flatten-framework [ANDROID_ALL_JAR [OUT_JAR]]` — pre-flattens `android-all` into
  `work/runtime/android-all-flat.jar` offline for immutable CI/VM images.
- `apksim --train-aot` (alias for `--train`) — pre-trains the Leyden AOT cache (`work/app.aot`).

## Wire Protocol (v1)

- **Control channel (`ApksimClient`):** line-oriented UTF-8 over loopback TCP (`--control PORT`),
  optional `auth TOKEN` first line (`--control-token-file`), one-line replies.
- **Frame stream (`FrameStreamClient`):** dedicated control connection upgraded with
  `stream QUALITY [CODEC KBPS [still]] [bars]`, replying `ok stream [CODEC]`, followed by big-endian
  frames (`int32 len`, `int32 packedW`, `int32 packedH`, `int64 presentMicros`, `int32 encodeMicros`,
  optional `byte frameType` for video codecs, then payload).
