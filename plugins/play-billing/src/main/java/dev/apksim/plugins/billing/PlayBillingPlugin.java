package dev.apksim.plugins.billing;

import android.app.Activity;
import android.app.Application;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import dev.apksim.plugin.ActivityResultHandler;
import dev.apksim.plugin.ApksimPlugin;
import dev.apksim.plugin.PluginContext;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Opt-in Google Play Billing plugin ({@code --plugin play-billing}).
 *
 * <p>Registers synthetic {@code com.android.vending} and handles real {@code IInAppBillingService}
 * AIDL transactions (Billing Library v5–v8: {@code isBillingSupported}, {@code getSkuDetails},
 * {@code getBuyIntent}, {@code getPurchases}, {@code consumePurchase}, {@code acknowledgePurchase},
 * {@code getBillingConfig}) plus {@code PendingIntent} purchase resolution via
 * {@link ActivityResultHandler}.
 */
public final class PlayBillingPlugin implements ApksimPlugin {
  public static final String VENDING_PACKAGE = "com.android.vending";
  public static final String ACTION_BIND = "com.android.vending.billing.InAppBillingService.BIND";
  public static final String ACTION_PURCHASES_UPDATED = "com.android.vending.billing.PURCHASES_UPDATED";
  public static final String ACTION_PURCHASE_FLOW = "dev.apksim.plugins.billing.PURCHASE_FLOW";
  public static final String DESCRIPTOR = "com.android.vending.billing.IInAppBillingService";
  public static final ComponentName COMPONENT =
      new ComponentName(VENDING_PACKAGE, "com.android.vending.billing.InAppBillingService");

  public static final int RESULT_OK = 0;
  public static final int RESULT_USER_CANCELED = 1;
  public static final int RESULT_BILLING_UNAVAILABLE = 3;
  public static final int RESULT_ITEM_UNAVAILABLE = 4;
  public static final int RESULT_ERROR = 6;
  public static final int RESULT_ITEM_ALREADY_OWNED = 7;
  public static final int RESULT_ITEM_NOT_OWNED = 8;

  private static final int TX_IS_BILLING_SUPPORTED = 1;
  private static final int TX_GET_SKU_DETAILS = 2;
  private static final int TX_GET_BUY_INTENT = 3;
  private static final int TX_GET_PURCHASES = 4;
  private static final int TX_CONSUME_PURCHASE = 5;
  private static final int TX_GET_BUY_INTENT_EXTRA_PARAMS = 8;
  private static final int TX_IS_BILLING_SUPPORTED_EXTRA_PARAMS = 10;
  private static final int TX_GET_PURCHASES_EXTRA_PARAMS = 11;
  private static final int TX_CONSUME_PURCHASE_EXTRA_PARAMS = 12;
  private static final int TX_GET_SKU_DETAILS_EXTRA_PARAMS = 901;
  private static final int TX_ACKNOWLEDGE_PURCHASE = 902;
  private static final int TX_GET_BILLING_CONFIG = 1301;

  private record Product(String id, String type, String title, String price, long micros, String currency) {
    String toJson() {
      return "{\"productId\":\"" + esc(id) + "\",\"type\":\"" + esc(type) + "\",\"title\":\"" + esc(title)
          + "\",\"name\":\"" + esc(title) + "\",\"description\":\"" + esc(title)
          + "\",\"price\":\"" + esc(price) + "\",\"price_amount_micros\":" + micros
          + ",\"price_currency_code\":\"" + esc(currency) + "\"}";
    }
  }

  private static final class PurchaseRecord {
    final String orderId;
    final String packageName;
    final String productId;
    final String type;
    final long purchaseTime;
    final String token;
    volatile boolean acknowledged;
    volatile boolean consumed;

    PurchaseRecord(String orderId, String packageName, String productId, String type, long purchaseTime, String token) {
      this.orderId = orderId;
      this.packageName = packageName;
      this.productId = productId;
      this.type = type;
      this.purchaseTime = purchaseTime;
      this.token = token;
    }

    String toJson() {
      return "{\"orderId\":\"" + esc(orderId) + "\",\"packageName\":\"" + esc(packageName)
          + "\",\"productId\":\"" + esc(productId) + "\",\"purchaseTime\":" + purchaseTime
          + ",\"purchaseState\":0,\"purchaseToken\":\"" + esc(token)
          + "\",\"acknowledged\":" + acknowledged + "}";
    }
  }

  private PluginContext ctx;
  private volatile boolean billingAvailable = true;
  private volatile int nextOutcome = RESULT_OK;
  private volatile String countryCode = "US";
  private final Map<String, Product> products = Collections.synchronizedMap(new LinkedHashMap<>());
  private final Map<String, PurchaseRecord> purchases = Collections.synchronizedMap(new LinkedHashMap<>());

  @Override
  public String id() {
    return "play-billing";
  }

  @Override
  public void onInstall(PluginContext ctx) {
    this.ctx = ctx;
    this.countryCode = ctx.options().getOrDefault("country", "US");
    // Seed default catalog items so smoke tests and sample apps work out of the box.
    addProduct("premium_upgrade", "inapp", "Premium Upgrade", "$4.99", 4_990_000L, "USD");
    addProduct("pro_monthly", "subs", "Pro Monthly", "$9.99", 9_990_000L, "USD");

    registerSyntheticVending(ctx);
    ctx.addBoundService(COMPONENT, this::matchesBind, intent -> new BillingBinder());
    ctx.addActivityResultHandler(this::handlePurchaseActivityResult);
    ctx.addCommand("billing", this::handleCommand);
  }

  @Override
  public void onReset() {
    purchases.clear();
    billingAvailable = true;
    nextOutcome = RESULT_OK;
  }

  private void addProduct(String id, String type, String title, String price, long micros, String currency) {
    products.put(id, new Product(id, type, title, price, micros, currency));
  }

  private void registerSyntheticVending(PluginContext ctx) {
    PackageInfo pkg = new PackageInfo();
    pkg.packageName = VENDING_PACKAGE;
    pkg.versionName = "44.0.19-34";
    pkg.setLongVersionCode(844_019_00L);
    ApplicationInfo ai = new ApplicationInfo();
    ai.packageName = VENDING_PACKAGE;
    ai.name = VENDING_PACKAGE;
    ai.enabled = true;
    ai.flags = ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_INSTALLED;
    pkg.applicationInfo = ai;

    ResolveInfo ri = new ResolveInfo();
    ServiceInfo si = new ServiceInfo();
    si.packageName = VENDING_PACKAGE;
    si.name = COMPONENT.getClassName();
    si.exported = true;
    si.enabled = true;
    ri.serviceInfo = si;
    ri.filter = new IntentFilter(ACTION_BIND);
    ctx.addPackage(pkg, List.of(), List.of(ri));
  }

  private boolean matchesBind(Intent intent) {
    if (intent == null) return false;
    if (ACTION_BIND.equals(intent.getAction())) return true;
    ComponentName cn = intent.getComponent();
    return cn != null && COMPONENT.equals(cn);
  }

  private boolean handlePurchaseActivityResult(
      Activity requester, Intent intent, ActivityResultHandler.ResultCallback callback) {
    if (intent == null || !ACTION_PURCHASE_FLOW.equals(intent.getAction())) return false;
    String sku = intent.getStringExtra("sku");
    String type = intent.getStringExtra("type");
    String pkg = intent.getStringExtra("pkg");
    int outcome = nextOutcome;
    Intent data = new Intent(ACTION_PURCHASES_UPDATED);
    data.putExtra("RESPONSE_CODE", outcome);
    if (outcome == RESULT_OK && sku != null) {
      PurchaseRecord rec = recordPurchase(pkg, sku, type != null ? type : "inapp");
      data.putExtra("INAPP_PURCHASE_DATA", rec.toJson());
      data.putExtra("INAPP_DATA_SIGNATURE", "sim-sig-" + rec.token);
      if (ctx != null && ctx.application() != null) {
        Intent bc = new Intent(ACTION_PURCHASES_UPDATED).setPackage(ctx.application().getPackageName());
        bc.putExtras(data);
        ctx.application().sendBroadcast(bc);
      }
      callback.deliver(Activity.RESULT_OK, data);
      return true;
    }
    callback.deliver(Activity.RESULT_CANCELED, data);
    return true;
  }

  private PurchaseRecord recordPurchase(String pkg, String productId, String type) {
    String token = "sim-tok-" + UUID.randomUUID().toString().substring(0, 8);
    String orderId = "GPA.SIM-" + System.currentTimeMillis();
    String p = pkg != null ? pkg : (ctx != null && ctx.application() != null ? ctx.application().getPackageName() : "app");
    PurchaseRecord rec = new PurchaseRecord(orderId, p, productId, type, ctx != null ? ctx.currentTimeMillis() : System.currentTimeMillis(), token);
    purchases.put(token, rec);
    return rec;
  }

  private String handleCommand(String[] a) {
    if (a.length < 2 || "status".equals(a[1])) {
      long active = purchases.values().stream().filter(r -> !r.consumed).count();
      return "billing available=" + billingAvailable + " country=" + countryCode
          + " products=" + products.size() + " purchases=" + active + " nextOutcome=" + nextOutcome;
    }
    return switch (a[1]) {
      case "catalog" -> "catalog: " + String.join(" ", products.keySet());
      case "add-product" -> {
        if (a.length < 5) yield "error: usage: billing add-product ID inapp|subs PRICE [TITLE]";
        String title = a.length >= 6 ? a[5] : a[2];
        addProduct(a[2], a[3], title, a[4], 1_990_000L, "USD");
        yield "ok product " + a[2];
      }
      case "purchase" -> {
        if (a.length < 3) yield "error: usage: billing purchase PRODUCT_ID [inapp|subs]";
        PurchaseRecord rec = recordPurchase(null, a[2], a.length >= 4 ? a[3] : "inapp");
        yield "ok purchased " + rec.productId + " token=" + rec.token;
      }
      case "purchases" -> {
        List<String> list = new ArrayList<>();
        for (PurchaseRecord r : purchases.values()) {
          if (!r.consumed) list.add(r.productId + ":" + r.token + (r.acknowledged ? ":ack" : ""));
        }
        yield list.isEmpty() ? "purchases: empty" : "purchases: " + String.join(" ", list);
      }
      case "consume" -> {
        if (a.length < 3) yield "error: usage: billing consume TOKEN";
        PurchaseRecord r = purchases.get(a[2]);
        if (r == null) yield "error: unknown token";
        r.consumed = true;
        yield "ok consumed " + a[2];
      }
      case "ack" -> {
        if (a.length < 3) yield "error: usage: billing ack TOKEN";
        PurchaseRecord r = purchases.get(a[2]);
        if (r == null) yield "error: unknown token";
        r.acknowledged = true;
        yield "ok acknowledged " + a[2];
      }
      case "next-result" -> {
        if (a.length < 3) yield "error: usage: billing next-result ok|cancel|error|unavailable";
        nextOutcome = switch (a[2]) {
          case "ok" -> RESULT_OK;
          case "cancel" -> RESULT_USER_CANCELED;
          case "unavailable" -> RESULT_BILLING_UNAVAILABLE;
          default -> RESULT_ERROR;
        };
        yield "ok nextOutcome=" + nextOutcome;
      }
      case "clear" -> {
        purchases.clear();
        yield "ok cleared";
      }
      default -> "error: usage: billing status|catalog|add-product|purchase|purchases|consume|ack|next-result|clear";
    };
  }

  private final class BillingBinder extends Binder {
    BillingBinder() {
      attachInterface(null, DESCRIPTOR);
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
      if (code == INTERFACE_TRANSACTION) {
        reply.writeString(DESCRIPTOR);
        return true;
      }
      data.enforceInterface(DESCRIPTOR);
      int rc = billingAvailable ? RESULT_OK : RESULT_BILLING_UNAVAILABLE;
      switch (code) {
        case TX_IS_BILLING_SUPPORTED, TX_IS_BILLING_SUPPORTED_EXTRA_PARAMS -> {
          reply.writeNoException();
          reply.writeInt(rc);
          return true;
        }
        case TX_GET_SKU_DETAILS, TX_GET_SKU_DETAILS_EXTRA_PARAMS -> {
          data.readInt(); // apiVersion
          data.readString(); // packageName
          String type = data.readString();
          Bundle query = data.readInt() != 0 ? Bundle.CREATOR.createFromParcel(data) : new Bundle();
          ArrayList<String> ids = query.getStringArrayList("ITEM_ID_LIST");
          ArrayList<String> details = new ArrayList<>();
          if (ids != null) {
            for (String id : ids) {
              Product p = products.get(id);
              if (p != null && (type == null || type.equals(p.type))) details.add(p.toJson());
            }
          }
          Bundle out = new Bundle();
          out.putInt("RESPONSE_CODE", rc);
          out.putStringArrayList("DETAILS_LIST", details);
          writeBundleReply(reply, out);
          return true;
        }
        case TX_GET_BUY_INTENT, TX_GET_BUY_INTENT_EXTRA_PARAMS -> {
          data.readInt(); // apiVersion
          String pkg = data.readString();
          String sku = data.readString();
          String type = data.readString();
          Bundle out = new Bundle();
          if (!billingAvailable) {
            out.putInt("RESPONSE_CODE", RESULT_BILLING_UNAVAILABLE);
          } else {
            out.putInt("RESPONSE_CODE", RESULT_OK);
            Application app = ctx != null ? ctx.application() : null;
            if (app != null) {
              Intent flow = new Intent(ACTION_PURCHASE_FLOW);
              flow.putExtra("sku", sku);
              flow.putExtra("type", type);
              flow.putExtra("pkg", pkg);
              PendingIntent pi = PendingIntent.getActivity(app, 0, flow, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
              out.putParcelable("BUY_INTENT", pi);
            }
          }
          writeBundleReply(reply, out);
          return true;
        }
        case TX_GET_PURCHASES, TX_GET_PURCHASES_EXTRA_PARAMS -> {
          data.readInt(); // apiVersion
          data.readString(); // packageName
          String type = data.readString();
          ArrayList<String> itemList = new ArrayList<>();
          ArrayList<String> dataList = new ArrayList<>();
          ArrayList<String> sigList = new ArrayList<>();
          for (PurchaseRecord r : purchases.values()) {
            if (!r.consumed && (type == null || type.equals(r.type))) {
              itemList.add(r.productId);
              dataList.add(r.toJson());
              sigList.add("sim-sig-" + r.token);
            }
          }
          Bundle out = new Bundle();
          out.putInt("RESPONSE_CODE", rc);
          out.putStringArrayList("INAPP_PURCHASE_ITEM_LIST", itemList);
          out.putStringArrayList("INAPP_PURCHASE_DATA_LIST", dataList);
          out.putStringArrayList("INAPP_DATA_SIGNATURE_LIST", sigList);
          writeBundleReply(reply, out);
          return true;
        }
        case TX_CONSUME_PURCHASE, TX_CONSUME_PURCHASE_EXTRA_PARAMS -> {
          data.readInt(); // apiVersion
          data.readString(); // packageName
          String token = data.readString();
          PurchaseRecord r = purchases.get(token);
          int res = r != null && !r.consumed ? RESULT_OK : RESULT_ITEM_NOT_OWNED;
          if (r != null) r.consumed = true;
          if (code == TX_CONSUME_PURCHASE) {
            reply.writeNoException();
            reply.writeInt(res);
          } else {
            Bundle out = new Bundle();
            out.putInt("RESPONSE_CODE", res);
            writeBundleReply(reply, out);
          }
          return true;
        }
        case TX_ACKNOWLEDGE_PURCHASE -> {
          data.readInt(); // apiVersion
          data.readString(); // packageName
          String token = data.readString();
          PurchaseRecord r = purchases.get(token);
          int res = r != null ? RESULT_OK : RESULT_ITEM_NOT_OWNED;
          if (r != null) r.acknowledged = true;
          Bundle out = new Bundle();
          out.putInt("RESPONSE_CODE", res);
          writeBundleReply(reply, out);
          return true;
        }
        case TX_GET_BILLING_CONFIG -> {
          data.readInt(); // apiVersion
          data.readString(); // packageName
          if (data.readInt() != 0) Bundle.CREATOR.createFromParcel(data);
          IBinder cb = data.readStrongBinder();
          if (cb != null) {
            Parcel cp = Parcel.obtain();
            try {
              cp.writeInterfaceToken("com.android.vending.billing.IInAppBillingGetBillingConfigCallback");
              Bundle b = new Bundle();
              b.putInt("RESPONSE_CODE", rc);
              b.putString("BILLING_CONFIG", "{\"countryCode\":\"" + esc(countryCode) + "\"}");
              cp.writeInt(1);
              b.writeToParcel(cp, 0);
              cb.transact(FIRST_CALL_TRANSACTION, cp, null, FLAG_ONEWAY);
            } finally {
              cp.recycle();
            }
          }
          reply.writeNoException();
          return true;
        }
        default -> {
          return super.onTransact(code, data, reply, flags);
        }
      }
    }
  }

  private static void writeBundleReply(Parcel reply, Bundle out) {
    reply.writeNoException();
    reply.writeInt(1);
    out.writeToParcel(reply, 0);
  }

  private static String esc(String s) {
    return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
  }
}
