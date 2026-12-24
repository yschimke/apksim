package dev.apksim.playstore;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.android.billingclient.api.AcknowledgePurchaseParams;
import com.android.billingclient.api.BillingClient;
import com.android.billingclient.api.BillingClientStateListener;
import com.android.billingclient.api.BillingFlowParams;
import com.android.billingclient.api.BillingResult;
import com.android.billingclient.api.ConsumeParams;
import com.android.billingclient.api.GetBillingConfigParams;
import com.android.billingclient.api.PendingPurchasesParams;
import com.android.billingclient.api.ProductDetails;
import com.android.billingclient.api.Purchase;
import com.android.billingclient.api.QueryProductDetailsParams;
import com.android.billingclient.api.QueryPurchasesParams;
import java.util.ArrayList;
import java.util.List;

/** A shop with a coin (used up), and a subscription, and in one line what billing last said. */
public class MainActivity extends Activity {
  static final String COIN = "coin";
  static final String PRO = "pro";

  /** The last answer, null while one is awaited. */
  volatile String result;
  private TextView text;
  private BillingClient client;
  private Purchase last;

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    LinearLayout column = new LinearLayout(this);
    column.setOrientation(LinearLayout.VERTICAL);
    column.setPadding(24, 160, 24, 24);
    text = new TextView(this);
    column.addView(text);
    button(column, "Coin", () -> buy(COIN, BillingClient.ProductType.INAPP));
    button(column, "Subscribe", () -> buy(PRO, BillingClient.ProductType.SUBS));
    button(column, "Use up", this::consume);
    button(column, "Owned", this::owned);
    button(column, "Connect", this::connect);
    setContentView(column);
    client = BillingClient.newBuilder(this).setListener(this::updated)
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build()).build();
    connect();
  }

  @Override
  protected void onDestroy() {
    client.endConnection();
    super.onDestroy();
  }

  private static void button(LinearLayout column, String label, Runnable action) {
    Button b = new Button(column.getContext());
    b.setText(label);
    b.setAllCaps(false);
    b.setOnClickListener(v -> action.run());
    column.addView(b);
  }

  private void show(String line) {
    runOnUiThread(() -> {
      result = line;
      text.setText(line);
      android.util.Log.i("PlayStoreFixture", line);
    });
  }

  void connect() {
    result = null;
    client.startConnection(new BillingClientStateListener() {
      @Override
      public void onBillingSetupFinished(BillingResult r) {
        show("connected " + r.getResponseCode() + " details=" + feature(BillingClient.FeatureType.PRODUCT_DETAILS)
            + " subs=" + feature(BillingClient.FeatureType.SUBSCRIPTIONS));
      }

      @Override
      public void onBillingServiceDisconnected() {
        show("disconnected");
      }
    });
  }

  private int feature(String name) {
    return client.isFeatureSupported(name).getResponseCode();
  }

  interface Found {
    void found(ProductDetails details);
  }

  private void details(String id, String type, Found found) {
    result = null;
    client.queryProductDetailsAsync(QueryProductDetailsParams.newBuilder().setProductList(List.of(
        QueryProductDetailsParams.Product.newBuilder().setProductId(id).setProductType(type).build())).build(), (r, products) -> {
          List<ProductDetails> all = list(products);
          if (r.getResponseCode() != BillingClient.BillingResponseCode.OK || all.isEmpty()) show("details " + r.getResponseCode() + " none");
          else found.found(all.get(0));
        });
  }

  /** Billing 8 put the list into a result. */
  @SuppressWarnings("unchecked")
  private static List<ProductDetails> list(Object products) {
    if (products instanceof List<?> l) return (List<ProductDetails>) l;
    try {
      return (List<ProductDetails>) products.getClass().getMethod("getProductDetailsList").invoke(products);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
  }

  void describe(String id, String type) {
    details(id, type, d -> {
      if (d.getOneTimePurchaseOfferDetails() != null) {
        show(d.getTitle() + " " + d.getOneTimePurchaseOfferDetails().getFormattedPrice() + " "
            + d.getOneTimePurchaseOfferDetails().getPriceAmountMicros());
        return;
      }
      StringBuilder out = new StringBuilder(d.getTitle());
      for (ProductDetails.SubscriptionOfferDetails o : d.getSubscriptionOfferDetails()) {
        out.append(" [").append(o.getBasePlanId()).append(' ').append(o.getOfferId());
        for (ProductDetails.PricingPhase p : o.getPricingPhases().getPricingPhaseList()) {
          out.append(' ').append(p.getFormattedPrice()).append('/').append(p.getBillingPeriod());
        }
        out.append(']');
      }
      show(out.toString());
    });
  }

  void buy(String id, String type) {
    buy(id, type, null);
  }

  /** Changes the subscription last bought into another. */
  void replaceWith(String id) {
    buy(id, BillingClient.ProductType.SUBS,
        BillingFlowParams.SubscriptionUpdateParams.newBuilder().setOldPurchaseToken(last.getPurchaseToken()).build());
  }

  private void buy(String id, String type, BillingFlowParams.SubscriptionUpdateParams change) {
    details(id, type, d -> runOnUiThread(() -> {
      BillingFlowParams.ProductDetailsParams.Builder product = BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(d);
      if (d.getSubscriptionOfferDetails() != null) product.setOfferToken(d.getSubscriptionOfferDetails().get(0).getOfferToken());
      BillingFlowParams.Builder flow = BillingFlowParams.newBuilder()
          .setProductDetailsParamsList(List.of(product.build())).setObfuscatedAccountId("account");
      if (change != null) flow.setSubscriptionUpdateParams(change);
      BillingResult r = client.launchBillingFlow(this, flow.build());
      if (r.getResponseCode() != BillingClient.BillingResponseCode.OK) show("flow " + r.getResponseCode());
    }));
  }

  private void updated(BillingResult r, List<Purchase> purchases) {
    if (purchases != null && !purchases.isEmpty()) last = purchases.get(0);
    show("updated " + r.getResponseCode() + " " + lines(purchases));
  }

  private static List<String> lines(List<Purchase> purchases) {
    List<String> out = new ArrayList<>();
    if (purchases == null) return out;
    for (Purchase p : purchases) {
      out.add(p.getProducts().get(0) + (p.getPurchaseState() == Purchase.PurchaseState.PURCHASED ? " purchased" : " pending")
          + (p.isAcknowledged() ? " acknowledged" : "") + (p.isAutoRenewing() ? " renewing" : "")
          + (p.getOrderId() == null ? "" : " order"));
    }
    return out;
  }

  void owned() {
    owned(BillingClient.ProductType.INAPP);
  }

  void owned(String type) {
    result = null;
    client.queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(type).build(),
        (r, purchases) -> show("owned " + r.getResponseCode() + " " + lines(purchases)));
  }

  void consume() {
    result = null;
    client.consumeAsync(ConsumeParams.newBuilder().setPurchaseToken(last == null ? "none" : last.getPurchaseToken()).build(),
        (r, token) -> show("consumed " + r.getResponseCode()));
  }

  void acknowledge() {
    result = null;
    client.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(last.getPurchaseToken()).build(),
        r -> show("acknowledged " + r.getResponseCode()));
  }

  void country() {
    result = null;
    client.getBillingConfigAsync(GetBillingConfigParams.newBuilder().build(),
        (r, config) -> show("country " + (config == null ? r.getResponseCode() : config.getCountryCode())));
  }
}
