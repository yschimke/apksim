package dev.apksim.tilehost;

import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;
import android.util.DisplayMetrics;
import android.view.Gravity;
import androidx.compose.remote.core.CoreDocument;
import androidx.compose.remote.player.core.RemoteDocument;
import androidx.compose.remote.player.view.RemoteComposePlayer;
import androidx.glance.wear.core.ActiveWearWidgetHandle;
import androidx.glance.wear.core.ContainerInfo;
import androidx.glance.wear.core.RendererVersion;
import androidx.glance.wear.core.WearWidgetParams;
import androidx.glance.wear.core.WearWidgetProviderInfo;
import androidx.glance.wear.core.WearWidgetRawContent;
import androidx.glance.wear.core.WearWidgetUpdateRequest;
import androidx.glance.wear.core.WidgetInstanceId;
import androidx.glance.wear.parcel.ActiveWearWidgetHandleParcel;
import androidx.glance.wear.parcel.IExecutionCallback;
import androidx.glance.wear.parcel.IWearWidgetCallback;
import androidx.glance.wear.parcel.IWearWidgetProvider;
import androidx.glance.wear.parcel.IWearWidgetUpdateRequester;
import androidx.glance.wear.parcel.WearWidgetRawContentParcel;
import androidx.glance.wear.parcel.WearWidgetUpdateRequestParcel;
import java.util.function.Consumer;

/**
 * One Wear widget, as a watch shows it: binds the app's {@code GlanceWearWidgetService}, asks for a document the size of
 * its container over the {@code IWearWidgetProvider} AIDL, and plays the answer with Remote Compose's player.
 */
@SuppressLint("ViewConstructor")
public final class WidgetView extends ServiceView {
  /** The host action a click runs, and where the content's extras have the intents, by the action's value (WearWidgetCapture). */
  private static final String SEND_PENDING_INTENT = "SendPendingIntent";
  private static final String PENDING_INTENTS = "pending_intents";
  /** All around a container, and the radius of its corners, both of which the document draws. */
  private static final float PADDING_DP = 8, CORNER_DP = 26;
  /** The one on the screen, for the content the app sends by itself, from a thread of its own. */
  private static volatile WidgetView shown;

  private final Context renderer;
  private final int container;
  /** What is wrong with the metadata that names the container it prefers, or null. */
  private final String fault;
  private IWearWidgetProvider provider;

  /** CONTAINER is a type of {@link ContainerInfo}, or -1 for the one the widget prefers. */
  public WidgetView(Context activity, Context renderer, ComponentName widget, int id, Consumer<String> failed, int container) {
    super(activity, widget, WearWidgetProviderInfo.ACTION_BIND_WIDGET_PROVIDER, id, failed);
    this.renderer = renderer;
    int preferred = container;
    String wrong = null;
    try {
      if (container < 0) preferred = WearWidgetProviderInfo.parseFromService(activity, widget).getPreferredContainerType();
    } catch (Exception e) {
      preferred = ContainerInfo.CONTAINER_TYPE_LARGE;
      wrong = "its metadata names no container (one can be given: large, small or tile): " + e;
    }
    this.container = preferred;
    fault = wrong;
    shown = this;
  }

  public int container() {
    return container;
  }

  @Override
  public void bind() {
    if (fault == null) super.bind();
    else fail(fault);
  }

  @Override
  void connected(IBinder binder, boolean added) {
    provider = IWearWidgetProvider.Stub.asInterface(binder);
    if (added) event(true, () -> provider.onAdded(handle(), new Heard(() -> {})));
  }

  @Override
  void disconnected() {
    provider = null;
  }

  @Override
  void discard() {}

  @Override
  public void enter() {
    shown = this;
  }

  @Override
  public void leave() {}

  /** Unbound once the app is done with it: what a service's own scope still runs ends when it is destroyed. */
  @Override
  public void remove() {
    shown = null;
    if (provider == null) {
      close();
      return;
    }
    main.postDelayed(this::close, ANSWER_MS);
    event(true, () -> provider.onRemoved(handle(), new Heard(() -> main.post(this::close))));
  }

  @Override
  public void close() {
    super.close();
    removeAllViews();
    if (shown == this) shown = null;
  }

  @Override
  public void refresh() {
    if (provider == null) return;  // asked for once the service is bound
    int request = expectAnswer("widget request");
    requests++;
    float[] size = size();
    WearWidgetParams params = new WearWidgetParams(instance(), container, size[0], size[1], PADDING_DP, PADDING_DP, CORNER_DP,
        RendererVersion.Companion.getSAFE_FALLBACK_VERSION());
    call(() -> provider.onWidgetRequest(params.toParcel(), new IWearWidgetCallback.Stub() {
      @Override
      public void updateWidgetContent(WearWidgetRawContentParcel content) {
        main.post(() -> {
          if (request == asked) guard(() -> play(content));
        });
      }

      @Override
      public int getInterfaceVersion() {
        return VERSION;
      }
    }));
  }

  /**
   * What a container is asked for in dp, without its padding: what Wear OS 7's emulator image reports for a screen 227 dp
   * wide and one of 216. For other screens the widths and the height in a tile's place follow the line through the two; the
   * small container's height is the same on both, and the large one's is taken to step where Wear's larger screens begin.
   */
  private float[] size() {
    DisplayMetrics m = activity.getResources().getDisplayMetrics();
    float screen = m.widthPixels / m.density;
    if (container == ContainerInfo.CONTAINER_TYPE_TILE_COMPAT) {
      return new float[] {screen * 0.8f - 2 * PADDING_DP, screen * 0.47f + 23.5372f - 2 * PADDING_DP};
    }
    return new float[] {screen * 0.896f - 2 * PADDING_DP,
        container == ContainerInfo.CONTAINER_TYPE_SMALL ? 72 : screen >= 225 ? 112 : 96};
  }

  /** The document draws all of the container, its background and round corners too. */
  private void play(WearWidgetRawContentParcel parcel) {
    WearWidgetRawContent content = WearWidgetRawContent.Companion.fromParcel(parcel);
    Bundle intents = content.getExtras().getBundle(PENDING_INTENTS);
    RemoteDocument document = new RemoteDocument(content.getRcDocument());
    document.getDocument().addActionCallback(new CoreDocument.ActionCallback() {
      @Override
      public void onAction(String name, Object value) {
        PendingIntent intent = intents == null || !name.equals(SEND_PENDING_INTENT) ? null
            : intents.getParcelable(String.valueOf(value), PendingIntent.class);
        if (intent != null) send(intent);
      }
    });
    RemoteComposePlayer player = new RemoteComposePlayer(renderer);
    player.setDocument(document);
    // It only logs what goes wrong with one.
    if (player.getDocument() != document) throw new IllegalStateException("its document could not be played (logcat, tag RemoteComposePlayer)");
    float density = activity.getResources().getDisplayMetrics().density;
    float[] size = size();
    boolean tile = container == ContainerInfo.CONTAINER_TYPE_TILE_COMPAT;
    LayoutParams at = new LayoutParams(Math.round((size[0] + 2 * PADDING_DP) * density),
        Math.round((size[1] + 2 * PADDING_DP) * density), tile ? Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL : Gravity.CENTER);
    // Below the middle, as there: a watch has the app's name above it.
    if (tile) at.bottomMargin = activity.getResources().getDisplayMetrics().widthPixels / 6;
    removeAllViews();
    addView(player, at);
    answer();
    renders++;
  }

  /** The service {@code triggerUpdate} binds to send a widget's new content without being asked. */
  public static IBinder updates() {
    return new IWearWidgetUpdateRequester.Stub() {
      @Override
      public int getApiVersion() {
        return API_VERSION;
      }

      @Override
      public void requestUpdate(WearWidgetUpdateRequestParcel request, WearWidgetRawContentParcel content, IExecutionCallback done)
          throws RemoteException {
        WidgetInstanceId instance = WearWidgetUpdateRequest.Companion.fromParcel(request).getInstanceId();
        WidgetView at = shown;
        // Any other has nothing to do: showing a widget asks for it.
        if (at != null && at.instance().equals(instance)) at.main.post(() -> {
          at.answer();
          at.asked++;  // newer than the answer to a request still out
          at.guard(() -> at.play(content));
        });
        done.onSuccess();
      }

      @Override
      public int getInterfaceVersion() {
        return VERSION;
      }
    };
  }

  private WidgetInstanceId instance() {
    return new WidgetInstanceId(WidgetInstanceId.WIDGET_CAROUSEL_NAMESPACE, id);
  }

  private ActiveWearWidgetHandleParcel handle() {
    return new ActiveWearWidgetHandle(service, instance(), container).toParcel();
  }

  private static final class Heard extends IExecutionCallback.Stub {
    private final Runnable then;

    Heard(Runnable then) {
      this.then = then;
    }

    @Override
    public void onSuccess() {
      then.run();
    }

    @Override
    public void onError(int code, String message) {
      android.util.Log.w("TileView", "a widget's event failed (" + code + "): " + message);
      then.run();
    }

    @Override
    public int getInterfaceVersion() {
      return VERSION;
    }
  }
}
