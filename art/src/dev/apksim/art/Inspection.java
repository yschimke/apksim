package dev.apksim.art;

import dev.apksim.ArtInspector;
import java.awt.Rectangle;
import java.util.*;

/** Give a view a stable ID only when inspected, without retaining it after its window goes away. */
final class Inspection {
  private final WeakHashMap<View, String> ids = new WeakHashMap<>();
  private long next;

  private String id(View view) { return ids.computeIfAbsent(view, key -> "v" + ++next); }

  String command(Framework app, String arg) {
    ArtInspector snapshot = new ArtInspector();
    for (Win w : app.windows.read()) {
      String window = "w" + id(w.root).substring(1);
      snapshot.add(new ArtInspector.Node(window, null, "Window", new Rectangle(w.x, w.y, w.width, w.height),
          "", "", "", "", "", true, true, false, false, w.focused, false, List.of()));
      Set<View> included = new HashSet<>();
      for (var n : Nodes.read(w.root)) {
        View view = Framework.view(n.view());
        View parent = view.parent;
        while (parent != null && !included.contains(parent)) parent = parent.parent;
        String key = id(view);
        if (n.provider() == null) included.add(view);
        else key += ":" + n.id();
        List<String> actions = new ArrayList<>();
        if (n.enabled()) {
          if (n.clickable()) actions.add("click");
          if (n.holds()) actions.add("long-click");
          if (n.editable()) actions.add("set-text");
          if (n.scrollable()) actions.add("scroll");
        }
        snapshot.add(new ArtInspector.Node(key, parent == null ? window : id(parent), n.type(), n.bounds(),
            n.password() ? "" : n.text(), n.hint(), n.password() ? "" : n.description(), n.resource(), n.role(), n.visible(), n.enabled(),
            n.clickable(), n.editable(), n.focused(), n.selected(), actions));
      }
    }
    return snapshot.command(arg, app.stack.element().name(), app.frames());
  }
}
