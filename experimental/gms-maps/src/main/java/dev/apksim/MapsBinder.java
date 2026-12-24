package dev.apksim;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/** One of the map's interfaces. A call that is not answered gives the client 0, false or null. */
abstract class MapsBinder extends GmsBinder {
  static final String MAPS = "com.google.android.gms.maps.internal.";
  static final String MODEL = "com.google.android.gms.maps.model.internal.";

  MapsBinder(String descriptor) {
    super(descriptor, List.of());
  }

  // Answers. A call without one needs nothing written.

  static boolean answer(Parcel reply, boolean value) {
    return answer(reply, value ? 1 : 0);
  }

  static boolean answer(Parcel reply, int value) {
    reply.writeNoException();
    reply.writeInt(value);
    return true;
  }

  static boolean answer(Parcel reply, float value) {
    reply.writeNoException();
    reply.writeFloat(value);
    return true;
  }

  static boolean answer(Parcel reply, String value) {
    reply.writeNoException();
    reply.writeString(value);
    return true;
  }

  static boolean answer(Parcel reply, IBinder value) {
    reply.writeNoException();
    reply.writeStrongBinder(value);
    return true;
  }

  static boolean answer(Parcel reply, LatLng value) {
    reply.writeNoException();
    value.write(reply);
    return true;
  }

  /** Calls a listener of the client's, and reads what it says. */
  static <T> T ask(IBinder listener, String name, int code, Consumer<Parcel> arguments, Function<Parcel, T> answer) {
    return askAs(listener, MAPS + name, code, arguments, answer);
  }

  static <T> T askAs(IBinder listener, String descriptor, int code, Consumer<Parcel> arguments, Function<Parcel, T> answer) {
    Parcel data = Parcel.obtain();
    Parcel reply = Parcel.obtain();
    try {
      data.writeInterfaceToken(descriptor);
      arguments.accept(data);
      listener.transact(code, data, reply, 0);
      reply.setDataPosition(0);
      reply.readException();
      return answer.apply(reply);
    } catch (RemoteException e) {
      throw new IllegalStateException(e);
    } finally {
      data.recycle();
      reply.recycle();
    }
  }

  /** An object for the client, which finds it in the only field of its Binder. */
  private static final class Wrapped extends Binder {
    private final Object object;

    Wrapped(Object object) {
      this.object = object;
    }
  }

  /** Never null, also for a null object: the client opens it without looking. */
  static IBinder wrap(Object object) {
    return new Wrapped(object);
  }

  /** The object in a wrapper, the client's or one from {@link #wrap}. */
  static Object unwrap(IBinder wrapper) {
    if (wrapper == null) return null;
    if (wrapper instanceof Wrapped w) return w.object;
    for (Field f : wrapper.getClass().getDeclaredFields()) {
      if (f.isSynthetic() || Modifier.isStatic(f.getModifiers())) continue;
      try {
        f.setAccessible(true);
        return f.get(wrapper);
      } catch (ReflectiveOperationException e) {
        throw new IllegalStateException(e);
      }
    }
    return null;
  }
}
