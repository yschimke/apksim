package dev.apksim.art;

import dev.apksim.art.Vm.Obj;
import java.util.ArrayList;
import java.util.List;

/** AudioManager of a phone with its speaker, earpiece and microphone, and nothing plugged in or playing elsewhere. */
final class Sound {
  static final String MANAGER = "Landroid/media/AudioManager;", DEVICE = "Landroid/media/AudioDeviceInfo;", CALLBACK = "Landroid/media/AudioDeviceCallback;";
  private static final String FOCUS = "Landroid/media/AudioManager$OnAudioFocusChangeListener;", REQUEST = "Landroid/media/AudioFocusRequest;";
  static final String BUILDER = "Landroid/media/AudioFocusRequest$Builder;";
  // Highest volume of each stream: voice call, system, ring, music, alarm, notification, Bluetooth, enforced, DTMF, TTS, accessibility.
  private static final int[] HIGHEST = {5, 7, 7, 15, 7, 7, 15, 7, 15, 15, 15};

  private record Device(int id, int type, boolean sink) {}
  // AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, TYPE_BUILTIN_SPEAKER, TYPE_BUILTIN_MIC
  private static final List<Device> DEVICES = List.of(new Device(1, 1, true), new Device(2, 2, true), new Device(3, 15, false));

  private final int[] volume = {4, 5, 5, 5, 6, 5, 7, 5, 11, 5, 5};
  private final boolean[] muted = new boolean[HIGHEST.length];
  private final List<Obj> peers = new ArrayList<>();
  private int capture = 1, ringer = 2, mode, sessions = 16;
  private boolean speaker, micMuted;
  private Obj focus, handler;

  private Sound(Vm vm) {
    for (Device d : DEVICES) {
      Obj peer = vm.allocate(DEVICE);
      peer.data = d;
      peers.add(peer);
    }
  }

  private Object devices(Vm vm, int flags) {
    List<Obj> found = peers.stream().filter(p -> (flags & (((Device) p.data).sink ? 2 : 1)) != 0).toList();
    Object array = Interpreter.newArray(vm, "[" + DEVICE, found.size());
    for (int i = 0; i < found.size(); i++) Interpreter.arrayPut(vm, array, i, found.get(i));
    return array;
  }

  static Object call(Vm vm, String owner, String method, Obj self, Object[] a) {
    if (owner.equals(BUILDER)) {
      if (a.length != 2 || !method.startsWith("setOnAudioFocusChangeListener(")) return Platform.MISSING;
      if (a[0] == null || a[1] == null) throw new Vm.Thrown(new NullPointerException(a[0] == null ? "Illegal null focus listener" : "Illegal null handler"));
      Beans.set(self, "onAudioFocusChangeListener", a[0]);
      Beans.set(self, "handler", a[1]);
      return self;
    }
    if (owner.equals(DEVICE)) return device(vm, method, (Device) self.data);
    if (owner.equals(CALLBACK)) return method.equals("<init>()V") || method.startsWith("onAudioDevices") ? null : Platform.MISSING; // empty in the base class too
    return vm.state(Sound.class, Sound::new).manager(vm, method, a);
  }

  private static Object device(Vm vm, String method, Device d) {
    return switch (method) {
      case "getId()I" -> d.id;
      case "getType()I" -> d.type;
      case "isSink()Z" -> d.sink ? 1 : 0;
      case "isSource()Z" -> d.sink ? 0 : 1;
      case "getProductName()Ljava/lang/CharSequence;" -> vm.callField("Landroid/os/Build;", "MODEL", "Ljava/lang/String;");
      case "getAddress()Ljava/lang/String;" -> d.sink ? "" : "bottom";
      case "getSampleRates()[I" -> new int[]{48000};
      case "getChannelCounts()[I" -> new int[]{d.type == 2 ? 2 : 1};
      case "getChannelMasks()[I" -> new int[]{!d.sink ? 16 : d.type == 2 ? 12 : 4};
      case "getSpeakerLayoutChannelMask()I" -> d.sink ? d.type == 2 ? 12 : 4 : 0;
      case "getChannelIndexMasks()[I", "getEncapsulationModes()[I", "getEncapsulationMetadataTypes()[I" -> new int[0];
      case "getEncodings()[I" -> new int[]{2, 4};
      case "getAudioProfiles()Ljava/util/List;", "getAudioDescriptors()Ljava/util/List;" -> new ArrayList<>();
      default -> Platform.MISSING;
    };
  }

  private static int stream(Object value) {
    int stream = (int) value;
    if (stream < 0 || stream >= HIGHEST.length) throw new Vm.Thrown(new IllegalArgumentException("Bad stream type " + stream));
    return stream;
  }

  private void adjust(int stream, int direction) {
    switch (direction) {
      case -100 -> muted[stream] = true;
      case 100 -> muted[stream] = false;
      case 101 -> muted[stream] = !muted[stream];
      default -> {
        volume[stream] = Math.max(0, Math.min(HIGHEST[stream], volume[stream] + Integer.signum(direction)));
        if (direction > 0) muted[stream] = false;
      }
    }
  }

  private synchronized Object manager(Vm vm, String method, Object[] a) {
    String name = method.substring(0, method.indexOf('('));
    switch (name) {
      case "getStreamVolume" -> { return muted[stream(a[0])] ? 0 : volume[stream(a[0])]; }
      case "getStreamMaxVolume" -> { return HIGHEST[stream(a[0])]; }
      case "getStreamMinVolume" -> { return stream(a[0]) == 0 || (int) a[0] == 4 ? 1 : 0; }
      case "isStreamMute" -> { return muted[stream(a[0])] ? 1 : 0; }
      case "setStreamVolume" -> {
        volume[stream(a[0])] = Math.max(0, Math.min(HIGHEST[(int) a[0]], (int) a[1]));
        muted[(int) a[0]] = false;
        return null;
      }
      case "adjustStreamVolume" -> { adjust(stream(a[0]), (int) a[1]); return null; }
      case "adjustVolume" -> { adjust(3, (int) a[0]); return null; }
      case "adjustSuggestedStreamVolume" -> { adjust((int) a[1] == Integer.MIN_VALUE ? 3 : stream(a[1]), (int) a[0]); return null; }
      // In decibels, as the volume curves of the platform: about 3 dB a step, and silence at 0.
      case "getStreamVolumeDb" -> { return Float.floatToRawIntBits((int) a[1] == 0 ? -758f : 3f * ((int) a[1] - HIGHEST[stream(a[0])])); }
      case "getRingerMode" -> { return ringer; }
      case "setRingerMode" -> {
        int next = (int) a[0];
        if (next >= 0 && next <= 2 && next != ringer) Broadcasts.of(vm).ringer(ringer = next);
        return null;
      }
      case "getAllowedCapturePolicy" -> { return capture; }
      case "setAllowedCapturePolicy" -> { capture = (int) a[0]; return null; }
      case "getMode" -> { return mode; }
      case "setMode" -> { mode = (int) a[0]; return null; }
      case "isSpeakerphoneOn" -> { return speaker ? 1 : 0; }
      case "setSpeakerphoneOn" -> { speaker = (int) a[0] != 0; return null; }
      case "isMicrophoneMute" -> { return micMuted ? 1 : 0; }
      case "setMicrophoneMute" -> { micMuted = (int) a[0] != 0; return null; }
      case "generateAudioSessionId" -> { return sessions += 8; }
      case "isMusicActive", "isWiredHeadsetOn", "isBluetoothA2dpOn", "isBluetoothScoOn", "isBluetoothScoAvailableOffCall", "isVolumeFixed",
           "isCallScreeningModeSupported", "isHapticPlaybackSupported", "isRampingRingerEnabled", "isSurroundFormatEnabled" -> { return 0; }
      case "getProperty" -> {
        return switch ((String) a[0]) {
          case "android.media.property.OUTPUT_SAMPLE_RATE" -> "48000";
          case "android.media.property.OUTPUT_FRAMES_PER_BUFFER" -> "256";
          case "android.media.property.SUPPORT_MIC_NEAR_ULTRASOUND", "android.media.property.SUPPORT_SPEAKER_NEAR_ULTRASOUND",
               "android.media.property.SUPPORT_AUDIO_SOURCE_UNPROCESSED" -> "false";
          default -> null;
        };
      }
      case "getDevices" -> { return devices(vm, (int) a[0]); }
      case "getAvailableCommunicationDevices" -> { return new ArrayList<Object>(peers.subList(0, 2)); }
      case "getCommunicationDevice" -> { return peers.get(speaker ? 1 : 0); }
      case "setCommunicationDevice" -> { speaker = ((Obj) a[0]).data instanceof Device d && d.type == 2; return 1; }
      case "clearCommunicationDevice" -> { speaker = false; return null; }
      // The mixer takes PCM only: nothing is offloaded or passed on to the output as it is.
      case "isOffloadedPlaybackSupported", "getPlaybackOffloadSupport", "getDirectPlaybackSupport" -> { return 0; }
      case "getDirectProfilesForAttributes" -> { return new ArrayList<>(); }
      case "getAudioDevicesForAttributes" -> { return new ArrayList<Object>(peers.subList(1, 2)); }
      case "getSpatializer" -> { return vm.framework.context.instance("Landroid/media/Spatializer;"); }
      case "getParameters" -> { return ""; }
      case "setParameters", "startBluetoothSco", "stopBluetoothSco", "setBluetoothScoOn" -> { return null; } // no Bluetooth headset to talk to
      case "getActivePlaybackConfigurations", "getActiveRecordingConfigurations", "getMicrophones" -> { return new ArrayList<>(); }
      case "registerAudioDeviceCallback" -> {
        // The devices of the phone are reported once. None comes or goes after that.
        Obj handler = a[1] != null ? (Obj) a[1] : vm.construct(Loopers.HANDLER, "(" + Loopers.LOOPER + ")V", vm.callStatic(Loopers.LOOPER, "getMainLooper", "()" + Loopers.LOOPER));
        Obj task = vm.allocate("Ljava/lang/Runnable;");
        task.data = new Dynamic.Target() {
          public boolean matches(String key) { return key.equals("run()V"); }
          public Object call(Vm vm, String key, Object[] words) { return vm.call(a[0], "onAudioDevicesAdded", "([" + DEVICE + ")V", devices(vm, 3)); }
        };
        vm.call(handler, "post", "(Ljava/lang/Runnable;)Z", (Object) task);
        return null;
      }
      // Nothing changes these on their own, so that a listener is never told of anything.
      case "unregisterAudioDeviceCallback", "registerAudioPlaybackCallback", "unregisterAudioPlaybackCallback", "registerAudioRecordingCallback",
           "unregisterAudioRecordingCallback", "addOnModeChangedListener", "removeOnModeChangedListener", "addOnCommunicationDeviceChangedListener",
           "removeOnCommunicationDeviceChangedListener", "registerMediaButtonEventReceiver", "unregisterMediaButtonEventReceiver" -> { return null; }
      case "playSoundEffect", "loadSoundEffects", "unloadSoundEffects" -> { return null; } // a click that makes no sound here
      case "registerRemoteControlClient", "unregisterRemoteControlClient" -> { return null; } // no lock screen player shows it
      case "requestAudioFocus", "abandonAudioFocus", "abandonAudioFocusRequest" -> { return focus(vm, name, a); }
    }
    return Platform.MISSING;
  }

  /** One app plays at a time: a new request takes the focus from the app's own earlier one. */
  private Object focus(Vm vm, String name, Object[] a) {
    Obj listener = (Obj) (((Obj) a[0]) != null && ((Obj) a[0]).type.equals(REQUEST)
        ? vm.call(a[0], "getOnAudioFocusChangeListener", "()" + FOCUS) : a[0]);
    if (name.startsWith("abandon")) {
      if (focus == listener) focus = null;
      return 1;
    }
    Obj last = focus;
    if (last != null && last != listener) {
      Runnable lost = () -> vm.call(last, "onAudioFocusChange", "(I)V", -1);
      if (handler == null) lost.run(); else Tasks.post(vm, handler, lost);
    }
    focus = listener;
    handler = listener == null || !((Obj) a[0]).type.equals(REQUEST) ? null : (Obj) Beans.value((Obj) a[0], "handler", "Landroid/os/Handler;");
    return 1;
  }
}
