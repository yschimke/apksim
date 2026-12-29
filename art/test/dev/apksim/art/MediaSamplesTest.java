package dev.apksim.art;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/** Exercise the DEX API and guest descriptor ownership without host file handles in guest code. */
public final class MediaSamplesTest {
  private static void expect(Object want, Object have) {
    if (!Objects.equals(want, have)) throw new AssertionError("expected " + want + ", got " + have);
  }

  public static void main(String[] args) throws Exception {
    Vm vm = new Vm(List.of(), "media");
    vm.networkAllowed = vm.network = false;
    Object retriever = vm.construct("Landroid/media/MediaMetadataRetriever;");
    String metadata = "(I)Ljava/lang/String;";
    expect(null, vm.call(retriever, "extractMetadata", metadata, 12));
    for (String name : List.of("h264-high-bframes.mp4", "hevc-main.mp4", "aac-lc.m4a", "opus.webm", "opus.ogg")) {
      byte[] bytes = Files.readAllBytes(Path.of("testapks/composeapp/app/src/main/assets/media", name));
      String path = vm.storage.tempDir() + "/movie";
      Object extractor = vm.construct("Landroid/media/MediaExtractor;");
      try (var original = vm.storage.new Cursor(path, true, false, true)) {
        original.write(41, bytes, 0, bytes.length);
        original.place[0] = 7;
        Vm.Obj fd = new Vm.Obj("Ljava/io/FileDescriptor;");
        fd.data = original;
        vm.call(extractor, "setDataSource", "(Ljava/io/FileDescriptor;JJ)V", fd, 41L, (long) bytes.length);
        vm.call(retriever, "setDataSource", "(Ljava/io/FileDescriptor;JJ)V", fd, 41L, (long) bytes.length);
        expect(7, original.place[0]);
      }
      // The caller closed its descriptor. Replacing the input clears the previous file's facts.
      boolean video = name.endsWith(".mp4");
      String mime = video ? "video/mp4" : name.endsWith(".webm") ? "audio/webm"
          : name.endsWith(".ogg") ? "audio/ogg" : "audio/mp4";
      expect(mime, vm.call(retriever, "extractMetadata", metadata, 12));
      expect("1", vm.call(retriever, "extractMetadata", metadata, 10));
      expect(video ? "yes" : null, vm.call(retriever, "extractMetadata", metadata, 17));
      expect(video ? null : "yes", vm.call(retriever, "extractMetadata", metadata, 16));
      expect(null, vm.call(retriever, "extractMetadata", metadata, -1));
      if (video) {
        String ffmpeg = System.getenv("APKSIM_ART_FFMPEG");
        if (ffmpeg == null) expect(null, vm.call(retriever, "getFrameAtTime", "()Landroid/graphics/Bitmap;"));
        else if (!ffmpeg.isEmpty()) {
          Object pic = vm.call(retriever, "getScaledFrameAtTime", "(JIII)Landroid/graphics/Bitmap;", 0L, 2, 80, 80);
          if (pic == null) throw new AssertionError("No decoded picture for " + name);
          int w = (int) vm.call(pic, "getWidth", "()I"), h = (int) vm.call(pic, "getHeight", "()I");
          expect(80, Math.max(w, h));
          // A second request must preserve the exact frame count with either FFmpeg option.
          Object frames = vm.call(retriever, "getFramesAtIndex", "(II)Ljava/util/List;", 1, 3);
          expect(3, vm.call(frames, "size", "()I"));
          int width = Integer.parseInt((String) vm.call(retriever, "extractMetadata", metadata, 18));
          for (int i = 0; i < 3; i++) {
            Object frame = vm.call(frames, "get", "(I)Ljava/lang/Object;", i);
            expect(width, vm.call(frame, "getWidth", "()I"));
          }
        }
      }
      if (name.startsWith("h264")) {
        expect("320", vm.call(retriever, "extractMetadata", metadata, 18));
        expect("240", vm.call(retriever, "extractMetadata", metadata, 19));
        expect("30", vm.call(retriever, "extractMetadata", metadata, 32));
        expect(2, vm.call(extractor, "frameIndex", "(JI)I", 67_000L, 3));
        expect(-1, vm.call(extractor, "frameIndex", "(JI)I", 2_000_000L, 1));
      }
      expect(1, vm.call(extractor, "getTrackCount", "()I"));
      expect(-1, vm.call(extractor, "getSampleTrackIndex", "()I"));
      vm.call(extractor, "selectTrack", "(I)V", 0);
      long pts = (long) vm.call(extractor, "getSampleTime", "()J");
      ByteBuffer buf = ByteBuffer.allocate(1 << 20);
      int n = (int) vm.call(extractor, "readSampleData", "(Ljava/nio/ByteBuffer;I)I", buf, 11);
      if (n <= 0) throw new AssertionError(name);
      expect(11, buf.position());
      expect(11 + n, buf.limit());
      expect((long) n, vm.call(extractor, "getSampleSize", "()J"));
      if (name.equals("aac-lc.m4a")) {
        Object format = vm.call(extractor, "getTrackFormat", "(I)Landroid/media/MediaFormat;", 0);
        try (var original = vm.storage.new Cursor(path + ".mp4", true, false, true)) {
          original.resize(4096);
          original.place[0] = 77;
          Vm.Obj fd = new Vm.Obj("Ljava/io/FileDescriptor;");
          fd.data = original;
          Object muxer = vm.construct("Landroid/media/MediaMuxer;", "(Ljava/io/FileDescriptor;I)V", fd, 0);
          expect(0, vm.call(muxer, "addTrack", "(Landroid/media/MediaFormat;)I", format));
          vm.call(muxer, "start", "()V");
          expect(77, original.place[0]);
          Object info = vm.construct("Landroid/media/MediaCodec$BufferInfo;");
          vm.call(info, "set", "(IIJI)V", 11, n, pts, 1);
          vm.call(muxer, "writeSampleData", "(ILjava/nio/ByteBuffer;Landroid/media/MediaCodec$BufferInfo;)V", 0, buf, info);
          vm.call(muxer, "stop", "()V");
          vm.call(muxer, "release", "()V");
          expect(true, original.open());
          expect(77, original.place[0]);
          if (original.size() <= n || original.size() >= 4096) throw new AssertionError("wrong MP4 size");
        }
      }
      vm.call(extractor, "advance", "()Z");
      vm.call(extractor, "seekTo", "(JI)V", pts, 2);
      expect(pts, vm.call(extractor, "getSampleTime", "()J"));
      vm.call(extractor, "release", "()V");
      expect(0, vm.call(extractor, "getTrackCount", "()I"));
      vm.call(extractor, "release", "()V");
    }
    vm.call(retriever, "release", "()V");
    vm.call(retriever, "release", "()V");
    expect(null, vm.call(retriever, "extractMetadata", metadata, 12));
    System.out.println("Guest media containers and range checks passed");
  }
}
