package dev.apksim.plugin;

import android.content.ComponentName;
import android.content.Context;
import android.os.IBinder;
import android.view.View;

/**
 * Draws the app's tiles and Wear widgets in place of apksim's own renderer ({@link PluginContext#addTileRenderer}).
 *
 * <p>On a watch the system UI does this part: it binds the app's service, asks it for its content, draws that and asks again when
 * it is out of date. All of that is the renderer's, as renderers differ in it. apksim keeps the rest: which tile is shown and where, the
 * {@code tile} command, input, screenshots and the update requests of a tile.
 */
@FunctionalInterface
public interface TileRenderer {
  /**
   * The tile or widget to put on the screen, or null to leave it to the renderer registered next, and in the end to apksim's own.
   * Called on the main thread each time one is shown. What is thrown here, or by a method of {@link Tile}, is on the
   * screen and in the answer to {@code tile} in the tile's place; the app's run goes on.
   */
  Tile open(Request request) throws Exception;

  /** What is to be shown. */
  interface Request {
    /**
     * The screen's context, with the app's resources: the tile's activity, the watch's home screen (whose package name is the launcher's),
     * or the application for a tile that is only removed. The app's package is {@link #service}'s.
     */
    Context context();

    /** The app's TileService, or its widget's service. */
    ComponentName service();

    /** The number the system knows the tile by. It keeps it until the user removes the tile. */
    int id();

    /** Whether the service is a Wear widget's (Glance Wear), whose content is a Remote Compose document. */
    boolean widget();

    /** For a widget: the container asked for, 0 in a tile's place, 1 large, 2 small, or -1 for the one its metadata prefers. */
    int container();
  }

  /** One tile or widget. All calls are on the main thread. */
  interface Tile {
    /** What is put on the screen, always the same one. It fills the screen. */
    View view();

    /** For a widget: the container it is in, as {@link Request#container} has them but -1. */
    default int container() {
      return 0;
    }

    /** It is on the screen: bind the service and ask for the content. {@code added}: the user has just added it, which the service hears of first. */
    void bind(boolean added) throws Exception;

    /** It is in front. May be called again without a {@link #leave}, and before the service is there. */
    void enter() throws Exception;

    /** Another screen is in front of it, or it is about to go. */
    void leave() throws Exception;

    /** Ask for the content again, now. */
    void refresh() throws Exception;

    /** The app says that a tile's content has changed. */
    default void update() throws Exception {
      refresh();
    }

    /**
     * For a widget: the service that its app binds to send new content, or null for none. Asked for once, before {@link #bind}. The app
     * gets it until another widget is shown, so it must live on after {@link #close} and may be sent what nobody sees.
     */
    default IBinder widgetUpdates() throws Exception {
      return null;
    }

    /**
     * The user took it away: tell the service, then release everything. Also called without a {@link #bind}, for a tile that is not on the
     * screen. {@link #close} does not follow.
     */
    void remove() throws Exception;

    /** It is not on the screen any more, though the user still has it: unbind and release everything. */
    void close() throws Exception;

    /** For the {@code tile} command, in one line: {@code loading}, {@code shown ...} or {@code error: WHY}. */
    String status() throws Exception;
  }
}
