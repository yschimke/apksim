package android.content;

import java.util.LinkedHashSet;
import java.util.Set;

/** The fields an external service needs to select an endpoint. */
public class Intent {
  private ComponentName component;
  private String action, pkg, type, data;
  private Set<String> categories;
  private int flags;

  public Intent() {}
  public Intent(String action) { this.action = action; }
  public Intent(Intent from) {
    component = from.component;
    action = from.action;
    pkg = from.pkg;
    type = from.type;
    data = from.data;
    flags = from.flags;
    if (from.categories != null) categories = new LinkedHashSet<>(from.categories);
  }
  public Intent setComponent(ComponentName value) { component = value; return this; }
  public Intent setClassName(String pkg, String name) { return setComponent(new ComponentName(pkg, name)); }
  public Intent setAction(String value) { action = value; return this; }
  public Intent setPackage(String value) { pkg = value; return this; }
  public Intent setType(String value) { type = value; data = null; return this; }
  public Intent setFlags(int value) { flags = value; return this; }
  public Intent addFlags(int value) { flags |= value; return this; }
  public Intent addCategory(String category) {
    if (categories == null) categories = new LinkedHashSet<>();
    categories.add(category);
    return this;
  }
  public boolean hasCategory(String category) { return categories != null && categories.contains(category); }
  public ComponentName getComponent() { return component; }
  public String getAction() { return action; }
  public String getPackage() { return pkg; }
  public String getType() { return type; }
  public String getDataString() { return data; }
  public Set<String> getCategories() { return categories; }
  public int getFlags() { return flags; }

  public static Intent fromGuest(dev.apksim.art.ServicePlugins.Request request) {
    Intent intent = new Intent(request.action()).setPackage(request.pkg()).setType(request.type()).setFlags(request.flags());
    if (request.component() != null) intent.setClassName(request.component().pkg(), request.component().name());
    if (request.categories() != null) request.categories().forEach(intent::addCategory);
    intent.data = request.data();
    return intent;
  }
}
