package dev.apksim.plugins.firebase;

import android.app.Application;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import dev.apksim.plugin.ApksimPlugin;
import dev.apksim.plugin.PluginContext;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Opt-in Firebase plugin ({@code --plugin firebase}).
 *
 * <p>Intercepts FCM {@code c2dm.intent.REGISTER} / {@code UNREGISTER} flows, delivers simulated
 * {@code com.google.firebase.MESSAGING_EVENT} / {@code c2dm.intent.RECEIVE} push messages,
 * maintains Remote Config overrides, and exposes Firebase Local Emulator routing configuration.
 */
public final class FirebasePlugin implements ApksimPlugin {
  public static final String ACTION_REGISTER = "com.google.android.c2dm.intent.REGISTER";
  public static final String ACTION_UNREGISTER = "com.google.android.c2dm.intent.UNREGISTER";
  public static final String ACTION_REGISTRATION = "com.google.android.c2dm.intent.REGISTRATION";
  public static final String ACTION_RECEIVE = "com.google.android.c2dm.intent.RECEIVE";
  public static final String ACTION_MESSAGING_EVENT = "com.google.firebase.MESSAGING_EVENT";

  private PluginContext ctx;
  private volatile String fcmToken;
  private final Set<String> topics = Collections.synchronizedSet(new LinkedHashSet<>());
  private final Map<String, String> remoteConfig = Collections.synchronizedMap(new LinkedHashMap<>());
  private final AtomicInteger messageSeq = new AtomicInteger(1);
  private volatile int registerCalls;
  private volatile int deliveredMessages;
  private String emulatorHost;
  private final Map<String, Integer> emulatorPorts = new LinkedHashMap<>();

  @Override
  public String id() {
    return "firebase";
  }

  @Override
  public void onInstall(PluginContext ctx) {
    this.ctx = ctx;
    this.fcmToken = ctx.options().getOrDefault("token", "sim-fcm-token-0001");
    this.emulatorHost = ctx.options().getOrDefault("emulatorHost", "");
    parsePortOpt(ctx, "authPort", "auth");
    parsePortOpt(ctx, "firestorePort", "firestore");
    parsePortOpt(ctx, "databasePort", "database");
    parsePortOpt(ctx, "functionsPort", "functions");
    parsePortOpt(ctx, "storagePort", "storage");

    // Pre-seed remote config keys via --plugin-opt firebase.rc.<key>=<value>
    for (Map.Entry<String, String> e : ctx.options().entrySet()) {
      if (e.getKey().startsWith("rc.")) {
        remoteConfig.put(e.getKey().substring(3), e.getValue());
      }
    }

    ctx.addBroadcastInterceptor(this::interceptC2dm);
    ctx.addStartServiceHandler(this::handleStartService);
    ctx.addCommand("firebase", this::handleCommand);
    ctx.addCommand("fcm", this::handleCommand);
  }

  @Override
  public void onReset() {
    topics.clear();
    remoteConfig.clear();
    registerCalls = 0;
    deliveredMessages = 0;
  }

  private void parsePortOpt(PluginContext ctx, String optKey, String serviceName) {
    String raw = ctx.options().get(optKey);
    if (raw != null && !raw.isEmpty()) {
      try {
        emulatorPorts.put(serviceName, Integer.parseInt(raw));
      } catch (NumberFormatException ignored) {
      }
    }
  }

  private boolean interceptC2dm(Intent intent) {
    if (intent == null) return false;
    String action = intent.getAction();
    if (ACTION_REGISTER.equals(action)) {
      registerCalls++;
      sendRegistrationBroadcast(fcmToken, null);
      return true;
    }
    if (ACTION_UNREGISTER.equals(action)) {
      sendRegistrationBroadcast(null, "unregistered");
      return true;
    }
    return false;
  }

  private ComponentName handleStartService(Intent intent) {
    if (intent == null) return null;
    if (ACTION_REGISTER.equals(intent.getAction())) {
      registerCalls++;
      sendRegistrationBroadcast(fcmToken, null);
      return new ComponentName("com.google.android.gms", "com.google.android.gms.gcm.GcmService");
    }
    if (ACTION_UNREGISTER.equals(intent.getAction())) {
      sendRegistrationBroadcast(null, "unregistered");
      return new ComponentName("com.google.android.gms", "com.google.android.gms.gcm.GcmService");
    }
    return null;
  }

  private void sendRegistrationBroadcast(String token, String unregistered) {
    Application app = ctx != null ? ctx.application() : null;
    if (app == null) return;
    Intent reg = new Intent(ACTION_REGISTRATION);
    reg.setPackage(app.getPackageName());
    if (token != null) reg.putExtra("registration_id", token);
    if (unregistered != null) reg.putExtra("unregistered", unregistered);
    app.sendBroadcast(reg);
  }

  private String deliverPush(Map<String, String> extras) {
    Application app = ctx != null ? ctx.application() : null;
    if (app == null) return "error: application not ready";
    int id = messageSeq.getAndIncrement();
    String msgId = "sim-msg-" + id;
    Intent msg = new Intent(ACTION_RECEIVE);
    msg.setPackage(app.getPackageName());
    msg.putExtra("google.message_id", msgId);
    msg.putExtra("message_type", "gcm");
    msg.putExtra("from", extras.getOrDefault("from", "sim-sender"));
    for (Map.Entry<String, String> e : extras.entrySet()) {
      msg.putExtra(e.getKey(), e.getValue());
    }
    app.sendBroadcast(msg);

    // Also deliver to any declared FirebaseMessagingService (com.google.firebase.MESSAGING_EVENT).
    PackageManager pm = app.getPackageManager();
    Intent svcProbe = new Intent(ACTION_MESSAGING_EVENT).setPackage(app.getPackageName());
    List<ResolveInfo> services = pm.queryIntentServices(svcProbe, 0);
    int deliveredServices = 0;
    if (services != null) {
      for (ResolveInfo ri : services) {
        if (ri.serviceInfo != null) {
          Intent svcIntent = new Intent(ACTION_MESSAGING_EVENT);
          svcIntent.setComponent(new ComponentName(ri.serviceInfo.packageName, ri.serviceInfo.name));
          svcIntent.putExtras(msg);
          try {
            app.startService(svcIntent);
            deliveredServices++;
          } catch (Throwable ignored) {
          }
        }
      }
    }
    deliveredMessages++;
    return "ok push id=" + msgId + " services=" + deliveredServices;
  }

  private String handleCommand(String[] a) {
    if (a.length < 2 || "status".equals(a[1])) {
      return "firebase token=" + fcmToken
          + " registers=" + registerCalls
          + " pushed=" + deliveredMessages
          + " topics=" + topics.size()
          + " rc=" + remoteConfig.size()
          + " emulator=" + (emulatorHost.isEmpty() ? "off" : emulatorHost + emulatorPorts);
    }
    return switch (a[1]) {
      case "token" -> {
        if (a.length >= 3) {
          fcmToken = a[2];
          sendRegistrationBroadcast(fcmToken, null);
        }
        yield "token " + fcmToken;
      }
      case "push", "send" -> {
        Map<String, String> data = new LinkedHashMap<>();
        for (int i = 2; i < a.length; i++) {
          int eq = a[i].indexOf('=');
          if (eq > 0) data.put(a[i].substring(0, eq), a[i].substring(eq + 1));
          else data.put("body", a[i]);
        }
        yield deliverPush(data);
      }
      case "topic" -> {
        if (a.length < 4) yield "error: usage: firebase topic subscribe|unsubscribe NAME";
        if ("subscribe".equals(a[2])) topics.add(a[3]);
        else topics.remove(a[3]);
        yield "ok topics=" + String.join(",", topics);
      }
      case "rc" -> handleRemoteConfig(a);
      case "emulator" -> {
        if (a.length >= 3) emulatorHost = "off".equals(a[2]) ? "" : a[2];
        yield "emulator host=" + (emulatorHost.isEmpty() ? "off" : emulatorHost) + " ports=" + emulatorPorts;
      }
      default -> "error: usage: firebase status|token [NEW]|push K=V...|topic subscribe|unsubscribe NAME|rc set|get|list|clear|emulator [HOST]";
    };
  }

  private String handleRemoteConfig(String[] a) {
    if (a.length < 3 || "list".equals(a[2])) {
      if (remoteConfig.isEmpty()) return "rc: empty";
      List<String> items = new ArrayList<>();
      remoteConfig.forEach((k, v) -> items.add(k + "=" + v));
      return "rc: " + String.join(" ", items);
    }
    return switch (a[2]) {
      case "set" -> {
        if (a.length < 5) yield "error: usage: firebase rc set KEY VALUE";
        remoteConfig.put(a[3], a[4]);
        yield "ok rc " + a[3] + "=" + a[4];
      }
      case "get" -> {
        if (a.length < 4) yield "error: usage: firebase rc get KEY";
        String v = remoteConfig.get(a[3]);
        yield v == null ? "rc: unset" : "rc " + a[3] + "=" + v;
      }
      case "clear" -> {
        remoteConfig.clear();
        yield "ok rc cleared";
      }
      default -> "error: usage: firebase rc set|get|list|clear";
    };
  }
}
