#!/bin/bash
# End-to-end verification of apksim-launcher.jar (zero-dependency pure-JVM client API).
# Compiles and runs a standalone test client against ONLY work/dist/apksim-launcher.jar.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"

APK="${1:-$ROOT/testapks/library-fixture/library-fixture.apk}"

echo "==> 1. Build publishable artifacts (apksim-launcher, apksim-plugin-api, apksim-dex)"
"$ROOT/scripts/build-client.sh"

TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-client-check.XXXXXX")"
trap 'rm -rf "$TMP"' EXIT

cat > "$TMP/ClientSmoke.java" <<'EOF'
import dev.apksim.client.ApksimClient;
import dev.apksim.client.ApksimHome;
import dev.apksim.client.ApksimLaunchSpec;
import dev.apksim.client.FrameStreamClient;
import java.nio.file.Path;

public class ClientSmoke {
  public static void main(String[] args) throws Exception {
    ApksimHome home = ApksimHome.of(Path.of(args[0]));
    Path apk = Path.of(args[1]);
    Path log = Path.of(args[2]);
    if (home.readOnlyMountPaths().isEmpty()) throw new AssertionError("empty mount paths");

    ApksimLaunchSpec spec = ApksimLaunchSpec.builder(home, apk)
        .headless(true)
        .controlToken("smoke-secret-token")
        .logFile(log)
        .build();

    try (ApksimClient client = ApksimClient.launch(spec)) {
      if (!client.ping()) throw new AssertionError("ping failed");
      String nodes = client.nodes();
      System.out.println("nodes: " + nodes);
      byte[] png = client.screenshotBytes();
      if (png.length < 8 || (png[0] & 0xff) != 0x89 || png[1] != 'P' || png[2] != 'N' || png[3] != 'G') {
        throw new AssertionError("invalid PNG header, len=" + png.length);
      }
      System.out.println("screenshot: " + png.length + " bytes (valid PNG)");

      try (FrameStreamClient stream = client.openJpegStream(75, false)) {
        FrameStreamClient.Frame frame = stream.readFrame();
        if (frame == null || frame.payload().length < 2
            || (frame.payload()[0] & 0xff) != 0xff || (frame.payload()[1] & 0xff) != 0xd8) {
          throw new AssertionError("invalid JPEG frame");
        }
        System.out.println("frame: " + frame.width() + "x" + frame.height()
            + " codec=" + stream.codec() + " bytes=" + frame.payload().length + " (valid JPEG)");
      }
    }
    System.out.println("client-check: ALL PASSED");
  }
}
EOF

echo "==> 2. Compile & run ClientSmoke against ONLY work/dist/apksim-launcher.jar"
"$JDK/bin/javac" --release 22 -cp "$ROOT/work/dist/apksim-launcher.jar" -d "$TMP" "$TMP/ClientSmoke.java"
"$JDK/bin/java" -cp "$TMP:$ROOT/work/dist/apksim-launcher.jar" ClientSmoke "$ROOT" "$APK" "$TMP/sim.log"
