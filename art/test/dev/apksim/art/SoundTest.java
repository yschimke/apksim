package dev.apksim.art;

import dev.apksim.art.Vm.Obj;
import java.util.List;

/** AudioManager's volumes, devices and focus. */
public final class SoundTest {
  private static final String LISTENER = "Landroid/media/AudioManager$OnAudioFocusChangeListener;";

  private static void expect(Object expected, Object actual) {
    if (!expected.equals(actual)) throw new AssertionError("expected " + expected + ", got " + actual);
  }

  private static Obj target(String type, String key, List<Object> seen) {
    Obj made = new Obj(type);
    made.data = new Dynamic.Target() {
      public boolean matches(String k) { return k.startsWith(key + "("); }
      public Object call(Vm vm, String k, Object[] words) { seen.add(words[1]); return null; }
    };
    return made;
  }

  public static void main(String[] args) {
    Vm vm = new Vm(List.of(), "fixture");
    vm.framework.launch("Landroid/app/Activity;");
    Object audio = vm.framework.context.instance(Sound.MANAGER);
    vm.call(audio, "setStreamVolume", "(III)V", 3, 99, 0);
    expect(15, vm.call(audio, "getStreamVolume", "(I)I", 3));
    vm.call(audio, "adjustStreamVolume", "(III)V", 3, -100, 0);
    expect(0, vm.call(audio, "getStreamVolume", "(I)I", 3));
    expect(1, vm.call(audio, "isStreamMute", "(I)Z", 3));

    var seen = new java.util.ArrayList<Object>();
    vm.call(audio, "registerAudioDeviceCallback", "(" + Sound.CALLBACK + "Landroid/os/Handler;)V", target(Sound.CALLBACK, "onAudioDevicesAdded", seen), null);
    vm.framework.tick();
    expect(3, ((Object[]) seen.remove(0)).length);

    Obj first = target(LISTENER, "onAudioFocusChange", seen), second = target(LISTENER, "onAudioFocusChange", seen);
    String request = "(" + LISTENER + "II)I";
    expect(1, vm.call(audio, "requestAudioFocus", request, first, 3, 1));
    expect(1, vm.call(audio, "requestAudioFocus", request, second, 3, 1));
    expect(List.of(-1), seen); // the first one lost it

    System.out.println("sound checks passed");
  }
}
