package dev.apksim;

import android.car.ICar;
import android.car.drivingstate.CarUxRestrictions;
import android.car.drivingstate.ICarUxRestrictionsManager;
import android.car.hardware.property.ICarProperty;
import android.content.ComponentName;
import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import com.android.car.internal.property.CarPropertyConfigList;
import com.android.car.internal.property.GetPropertyConfigListResult;
import java.lang.reflect.Array;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;

/**
 * A car's own service on {@code --device auto} (Android Automotive OS's {@code car_service}), for {@code android.car.Car}:
 * a parked car without driving restrictions that has no properties. Enough to connect, and for the Car App Library's
 * {@code CarHardwareManager}, which reads each property's list first and answers "unimplemented" for one that is not there.
 * Without the service that library's manager could not be made, and an app that asked for it on its first screen ended.
 * Loaded on that device alone.
 */
final class CarServices {
  private CarServices() {}

  private static final ComponentName SERVICE = new ComponentName("com.android.car", "com.android.car.CarService");
  /** {@code CarConnectionType}'s embedded: the app runs in the car itself. */
  private static final int EMBEDDED = 5;

  private static IBinder car;

  /** {@code Car} looks the service up by name ({@link LazyBinderServices#onMiss}) and binds it too. */
  static void install() {
    ExternalBinders.register(SERVICE,
        i -> Device.current().auto() && "android.car.ICar".equals(i.getAction()) && SERVICE.getPackageName().equals(i.getPackage()), i -> car());
  }

  static synchronized IBinder car() {
    if (car == null) {
      IBinder properties = properties();
      // The managers from before CarPropertyManager read their few properties through the same service.
      Map<String, IBinder> services = Map.of("property", properties, "info", properties, "sensor", properties, "cabin", properties,
          "hvac", properties, "vendor_extension", properties, "uxrestriction", restrictions());
      car = binder(ICar.class, (method, args) -> switch (method) {
        case "getCarService" -> args[0] == null ? null : services.get((String) args[0]);
        case "getCarConnectionType" -> EMBEDDED;
        case "isFeatureEnabled" -> args[0] != null && services.containsKey((String) args[0]);
        case "getAllEnabledFeatures" -> List.copyOf(services.keySet());
        case "getAllPendingDisabledFeatures", "getAllPendingEnabledFeatures" -> List.of();
        default -> null;
      });
    }
    return car;
  }

  private static IBinder properties() {
    return binder(ICarProperty.class, (method, args) -> switch (method) {
      case "getPropertyList" -> new CarPropertyConfigList(List.of());
      case "getPropertyConfigList" -> {
        GetPropertyConfigListResult none = new GetPropertyConfigListResult();
        none.carPropertyConfigList = new CarPropertyConfigList(List.of());
        none.missingPermissionPropIds = new int[0];
        none.unsupportedPropIds = (int[]) args[0];
        yield none;
      }
      case "getProperty" -> throw new IllegalArgumentException("property ID is not supported: 0x" + Integer.toHexString((int) args[0]));
      default -> null;
    });
  }

  private static IBinder restrictions() {
    return binder(ICarUxRestrictionsManager.class, (method, args) -> switch (method) {
      case "getCurrentUxRestrictions" ->
          new CarUxRestrictions.Builder(false, CarUxRestrictions.UX_RESTRICTIONS_BASELINE, 0L).build();
      case "getRestrictionMode" -> "baseline";
      case "getConfigs", "getStagedConfigs" -> List.of();
      default -> null;
    });
  }

  private interface Calls {
    /** Null for a call that has nothing to say: 0, false, an empty array or null, by its type. */
    Object answer(String method, Object[] args);
  }

  /** A local binder of an AIDL interface, most of whose many methods need no answer. */
  private static IBinder binder(Class<? extends IInterface> type, Calls calls) {
    Binder binder = new Binder();
    binder.attachInterface((IInterface) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (self, method, args) -> {
      switch (method.getName()) {
        case "asBinder": return binder;
        case "equals": return self == args[0];
        case "hashCode": return System.identityHashCode(self);
        case "toString": return "CarServices[" + type.getSimpleName() + "]";
        default:
          Object answer = calls.answer(method.getName(), args);
          return answer != null ? answer : none(method.getReturnType());
      }
    }), type.getName());
    return binder;
  }

  private static Object none(Class<?> type) {
    if (type.isArray()) return Array.newInstance(type.getComponentType(), 0);
    // An array's element starts as its type's zero.
    return type.isPrimitive() && type != void.class ? Array.get(Array.newInstance(type, 1), 0) : null;
  }
}
