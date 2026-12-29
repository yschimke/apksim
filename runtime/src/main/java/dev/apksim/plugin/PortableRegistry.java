package dev.apksim.plugin;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.os.Binder;
import android.os.Parcel;
import android.os.RemoteException;
import dev.apksim.plugin.PortablePlugin.*;
import java.util.List;
import java.util.function.Predicate;

/** Keep Android types and parcel encoding on the runtime side of the plugin API. */
final class PortableRegistry implements Registry {
  private final PluginContext context;

  PortableRegistry(PluginContext context) { this.context = context; }

  @Override public String packageName() { return context.application().getPackageName(); }

  @Override public void addPackage(String name, long version) {
    PackageInfo info = new PackageInfo();
    info.packageName = name;
    info.applicationInfo = new ApplicationInfo();
    info.applicationInfo.packageName = name;
    info.setLongVersionCode(version);
    context.addPackage(info, List.of());
  }

  private static Request request(Intent intent) {
    ComponentName c = intent.getComponent();
    return new Request(c == null ? null : new Component(c.getPackageName(), c.getClassName()),
        intent.getAction(), intent.getPackage());
  }

  @Override public void addBoundService(Component component, Predicate<Request> matches, Handler handler) {
    ComponentName name = new ComponentName(component.packageName(), component.className());
    context.addBoundService(name, i -> matches.test(request(i)), intent -> {
      Endpoint service = handler.bind(request(intent));
      if (service == null) return null;
      return new Binder() {
        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
          return service.transact(code, new Reader(data), reply == null ? null : new Writer(reply), flags)
              || super.onTransact(code, data, reply, flags);
        }
      };
    });
  }

  private record Reader(Parcel parcel) implements Input {
    @Override public int readInt() { return parcel.readInt(); }
    @Override public long readLong() { return parcel.readLong(); }
    @Override public String readString() { return parcel.readString(); }
  }

  private record Writer(Parcel parcel) implements Output {
    @Override public void writeNoException() { parcel.writeNoException(); }
    @Override public void writeInt(int value) { parcel.writeInt(value); }
    @Override public void writeLong(long value) { parcel.writeLong(value); }
    @Override public void writeString(String value) { parcel.writeString(value); }
  }
}
