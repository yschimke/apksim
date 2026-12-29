package dev.apksim;

import java.awt.Rectangle;
import java.util.*;

/** A snapshot of the windows and accessibility nodes available to a driver. */
public final class ArtInspector {
  public record Node(String id, String parent, String type, Rectangle bounds, String text, String hint,
                     String description, String resource, String role, boolean visible, boolean enabled,
                     boolean clickable, boolean editable, boolean focused, boolean selected,
                     List<String> actions) implements NodeSelector.Item {
    public String testTag() { return resource.contains(":id/") ? "" : resource; }
    void write(JsonOut j) {
      j.obj().kv("id", id).kv("type", parent == null ? "window" : "view").kv("class", type)
          .ints("bounds", bounds.x, bounds.y, bounds.x + bounds.width, bounds.y + bounds.height)
          .kv("text", text).kv("hint", hint).kv("desc", description).kv("role", role)
          .kv("resId", resource).kv("testTag", testTag()).kv("enabled", enabled)
          .kv("clickable", clickable).kv("field", editable).kv("focused", focused).kv("selected", selected)
          .kv("offscreen", !visible).key("actions").arr();
      actions.forEach(j::str);
      j.endArr();
    }
  }

  private final Map<String, Node> all = new LinkedHashMap<>();
  private final Map<String, List<Node>> children = new HashMap<>();

  public void add(Node n) {
    if (all.putIfAbsent(n.id, n) == null) children.computeIfAbsent(n.parent, k -> new ArrayList<>()).add(n);
  }

  private void tree(JsonOut j, String parent) {
    j.arr();
    for (Node n : children.getOrDefault(parent, List.of())) {
      n.write(j);
      tree(j.key("children"), n.id);
      j.endObj();
    }
    j.endArr();
  }

  public String command(String arg, String activity, int frame) {
    String[] a = arg.strip().split("\\s+");
    JsonOut j = new JsonOut(2048);
    if (arg.equals("tree")) {
      j.obj().kv("activity", activity).kv("frame", frame).kv("nodes", all.size())
          .key("compose").obj().kv("names", "unavailable").kv("recompositions", "unavailable").endObj()
          .key("unavailable").arr().str("Compose internals and virtual node parentage").endArr();
      tree(j.key("windows"), null);
    } else if (a[0].equals("node") && a.length == 2) {
      Node node = all.get(a[1]);
      if (node == null) return "error: no such node";
      node.write(j);
    } else if (a[0].equals("at") && a.length == 3) {
      int x, y;
      try { x = Integer.parseInt(a[1]); y = Integer.parseInt(a[2]); }
      catch (NumberFormatException e) { return "error: usage: ui at X Y"; }
      ArrayList<Node> hits = new ArrayList<>();
      for (Node n : all.values()) if (n.visible && n.parent != null && n.bounds.contains(x, y)) hits.add(n);
      if (hits.isEmpty()) return "{}";
      Node node = hits.remove(hits.size() - 1);
      j.obj().kv("id", node.id);
      node.write(j.key("node"));
      j.endObj().key("path").arr();
      Deque<String> path = new ArrayDeque<>();
      for (Node n = node; n != null; n = all.get(n.parent)) path.push(n.id);
      path.forEach(j::str);
      j.endArr().key("others").arr();
      for (Node n : hits) j.obj().kv("id", n.id).endObj();
      j.endArr();
    } else if (a[0].equals("find")) {
      NodeSelector selector;
      try { selector = NodeSelector.parse(a, 1); }
      catch (IllegalArgumentException e) { return e.getMessage(); }
      int count = 0;
      j.obj().key("nodes").arr();
      for (Node n : all.values()) if (n.parent != null && selector.matches(n) && ++count <= selector.limit) {
        n.write(j);
        j.endObj();
      }
      j.endArr().kv("count", count);
    } else return "error: usage: ui tree | at X Y | node ID | find KEY=VALUE...";
    return j.endObj().b.toString();
  }
}
