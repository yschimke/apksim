package dev.apksim;

import static dev.apksim.SafeParcels.beginSafeParcel;
import static dev.apksim.SafeParcels.finishSafeParcel;
import static dev.apksim.SafeParcels.readArgument;
import static dev.apksim.SafeParcels.writeParcelableField;
import static dev.apksim.SafeParcels.writeStringField;

import android.app.Activity;
import android.app.Application;
import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentSender;
import android.os.Parcel;
import java.util.List;
import java.util.stream.Collectors;

/**
 * {@code IChipService}, the service behind the clients of {@code Matter}. A device is added, shared or listed on a
 * screen, whose IntentSender is the call's own answer.
 */
final class MatterService extends GmsBinder {
  private static final int TX_COMMISSION = 2;
  private static final int TX_SHARE = 3;
  private static final int TX_RESOLVE = 5;
  private static final int TX_DEVICE_LIST = 6;
  private static final int TX_SUPPRESS_HALF_SHEET = 9;

  private static final String PREFIX = "com.google.android.gms.home.matter.commissioning.";
  private static final int CANCELED = 16;

  private final Application app;

  MatterService(Application app) {
    super("com.google.android.gms.home.internal.IChipService", List.of("home 1", "home_matter_commission_device 4", "home_matter_share_device 1",
        "home_matter_resolve_dnssd_service 1", "home_matter_settings_device_list 2", "home_matter_set_half_sheet_enabled 1"));
    this.app = app;
  }

  @Override
  boolean call(int code, Parcel data, Parcel reply) {
    IntentSender sender = null;
    switch (code) {
      case TX_COMMISSION -> {
        SafeParcels.Fields f = readArgument(data);
        String payload = f.string(4);
        MatterCode read = MatterCode.of(payload);
        if (payload != null && read == null) System.err.println("[apksim] Matter: the onboarding payload is no Matter code");
        MatterDevice asked = MatterDevice.asked(f.string(5), read, f.object(3));
        ComponentName service = f.parcelable(6, ComponentName.CREATOR);
        int passcode = read == null ? MatterServices.TEST_PASSCODE : read.passcode();
        sender = HomePilot.screen((over, answer) -> add(over, answer, asked, service, passcode)).getIntentSender();
      }
      case TX_SHARE -> {
        SafeParcels.Fields f = readArgument(data);
        String name = f.string(3);
        sender = HomePilot.screen((over, answer) -> HomePilot.screen().go(over, "Share " + name + " (made up)", "No other app is told of it.", "Share", how -> {
          if (how.equals(HomePilot.How.OK)) HomePilot.shared(name);
          end(how, answer);
        })).getIntentSender();
      }
      case TX_DEVICE_LIST -> sender = HomePilot.screen((over, answer) -> {
        String all = HomePilot.devices().stream().map(MatterDevice::name).collect(Collectors.joining("\n"));
        HomePilot.screen().go(over, "Matter devices (made up)", all.isEmpty() ? "No devices" : all, "Done", how -> end(how, answer));
      }).getIntentSender();
      case TX_RESOLVE -> {
        SafeParcels.Fields f = readArgument(data);
        MatterServices.resolve(f.string(1), f.string(2), data.readStrongBinder());
      }
      case TX_SUPPRESS_HALF_SHEET -> {}  // no half sheet comes up here
      default -> {
        return false;
      }
    }
    reply.writeNoException();
    if (sender != null) {
      reply.writeInt(1);
      sender.writeToParcel(reply, 0);
    }
    return true;
  }

  /** The screen that adds a device: to Google's home alone, or by the app's own {@code service} too. */
  private void add(Activity over, ExternalBinders.Answer answer, MatterDevice asked, ComponentName service, int passcode) {
    MatterDevice next = HomePilot.next();
    MatterDevice device = next != null ? next : asked;
    HomePilot.screen().go(over, "Add a device (made up)", device.name() + "\n\nNothing is connected.", "Add", how -> {
      if (!how.equals(HomePilot.How.OK)) {
        end(how, answer);
      } else if (service == null) {
        added(device, answer);
      } else {
        MatterServices.commission(app, service, device, passcode, done -> added(done, answer), error -> end(new HomePilot.How("error", error), answer));
      }
    });
  }

  private static void added(MatterDevice device, ExternalBinders.Answer answer) {
    HomePilot.added(device);
    answer.result(Activity.RESULT_OK, new Intent().putExtra(PREFIX + "EXTRA_COMMISSIONING_RESULT", SafeParcels.bytes(p -> {
      int o = beginSafeParcel(p);
      writeParcelableField(p, 1, device::write);
      if (device.room() != null) {
        writeParcelableField(p, 3, out -> {
          int room = beginSafeParcel(out);
          writeStringField(out, 1, device.room());
          finishSafeParcel(out, room);
        });
      }
      writeStringField(p, 4, device.name());
      writeStringField(p, 5, device.token());
      finishSafeParcel(p, o);
    })));
  }

  private static void end(HomePilot.How how, ExternalBinders.Answer answer) {
    if (how.equals(HomePilot.How.OK)) {
      answer.result(Activity.RESULT_OK, new Intent());
      return;
    }
    int code = how.error() == 0 ? CANCELED : how.error();
    answer.result(Activity.RESULT_CANCELED, new Intent().putExtra(PREFIX + "EXTRA_COMMISSIONING_ERROR_STATUS",
        SafeParcels.bytes(p -> writeStatus(p, code, how.error() == 0 ? null : "A made-up error.", null))));
  }
}
