package dev.apksim.webview;

import android.graphics.Rect;
import android.os.Bundle;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction;
import android.view.accessibility.AccessibilityNodeProvider;
import android.webkit.WebView;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * What a page shows, as the virtual nodes under its WebView: `nodes`, `tap-text`, `ui` and `wait until` read them, and act on
 * them. A script ({@link #SCRIPT}, in the world of PageScripts.WATCH) reads the page only when such a command asks
 * ({@link #coming}, which LateTrees calls and which waits for the answer), so a page nobody asks about costs nothing. Until then, and
 * once another page has come, the WebView is a view without nodes of its own, as before.
 *
 * <p>The class names are those of Chromium's nodes on Android; how texts are put together is simpler than there (webview.md).
 */
final class PageTree extends AccessibilityNodeProvider {
  private static final int CLICKABLE = 1, EDITABLE = 2, PASSWORD = 4, CHECKABLE = 8, CHECKED = 16, DISABLED = 32, FOCUSED = 64, HEADING = 128,
      SELECTED = 256, VISIBLE = 512, FOCUSABLE = 1024, MULTILINE = 2048;
  /** How long a query waits for a page that does not answer (its script runs on). */
  private static final long PATIENCE_NANOS = 3_000_000_000L;
  /** An answer the query did not wait for (it gave up) does not serve one that comes later than this. */
  private static final long UNREAD_NANOS = 1_000_000_000L;

  private final SimWebView page;
  private final WebView view;
  private final float density;

  private Map<Integer, Node> nodes = Map.of();
  private List<Integer> top = List.of();
  private long document;     // whose nodes they are
  private long answered;     // when they came (System.nanoTime)
  private boolean read;      // there has been an answer for this document
  private boolean unread;    // a query asked for them and has not had them yet
  private String said = "";  // the answer they were made of
  private boolean changed;   // it is another than the last query had
  private long asked;        // when the page was asked for them; 0: it owes no answer
  private boolean lost;      // and has not answered in time

  public Object $$robo$getData() {
    return RoboData.of(this);
  }

  private static final class Node {
    int id, parent, flags;
    String type, role, text, hint, name;
    final Rect bounds = new Rect();  // in the view
    final List<Integer> children = new ArrayList<>();

    boolean is(int flag) {
      return (flags & flag) != 0;
    }
  }

  PageTree(SimWebView page, WebView view, float density) {
    this.page = page;
    this.view = view;
    this.density = density;
  }

  void reset() {
    nodes = Map.of();
    top = List.of();
    said = "";
    changed = true;
    read = unread = lost = false;
    asked = 0;
  }

  /** Whether there is something to show of the document that is there now. */
  boolean has() {
    return read && document == page.documents();
  }

  /** Whether a query has to wait: the page has been asked what it shows and has not said yet. Asked again until false, then {@link #taken}. */
  boolean coming() {
    if (!page.answers()) return false;
    long now = System.nanoTime();
    if (has() && asked == 0 && unread && now - answered < UNREAD_NANOS) return false;
    if (asked == 0) ask(true);
    else if (!lost && now - asked > PATIENCE_NANOS) {
      lost = true;
      System.err.println("[apksim] webview: a page has not said for " + PATIENCE_NANOS / 1_000_000_000L + " s what it shows: a script of its own runs");
    }
    return !lost;
  }

  boolean taken() {
    boolean was = changed;
    changed = unread = false;
    return was;
  }

  /** `query`: one waits for it. */
  private void ask(boolean query) {
    long at = asked = System.nanoTime(), of = page.documents();
    page.watch(SCRIPT, r -> {
      if (asked != at) return;  // another page's
      asked = 0;
      lost = false;
      if (of != page.documents()) return;  // it went meanwhile
      take(r);
      document = of;
      answered = System.nanoTime();
      read = true;
      unread = query;
    });
  }

  private void take(String json) {
    changed |= !json.equals(said);
    said = json;
    Map<Integer, Node> all = new LinkedHashMap<>();
    List<Integer> first = new ArrayList<>();
    try {
      JSONArray list = json.isEmpty() ? new JSONArray() : new JSONArray(json);
      for (int i = 0; i < list.length(); i++) {
        JSONObject o = list.getJSONObject(i);
        Node n = new Node();
        n.id = o.getInt("i");
        n.parent = o.optInt("p", HOST_VIEW_ID);
        n.flags = o.getInt("f");
        n.type = o.getString("c");
        n.role = o.optString("r");
        n.text = o.optString("t");
        n.hint = o.optString("h");
        n.name = o.optString("n");
        JSONArray b = o.getJSONArray("b");
        n.bounds.set(pixels(b, 0), pixels(b, 1), pixels(b, 2), pixels(b, 3));
        Node parent = all.get(n.parent);
        (parent == null ? first : parent.children).add(n.id);
        all.put(n.id, n);
      }
    } catch (JSONException e) {
      System.err.println("[apksim] webview: what a page shows could not be read: " + e.getMessage());
    }
    nodes = all;
    top = first;
  }

  private int pixels(JSONArray css, int i) throws JSONException {
    return (int) Math.round(css.getDouble(i) * density);
  }

  @Override
  public AccessibilityNodeInfo createAccessibilityNodeInfo(int id) {
    if (id == HOST_VIEW_ID) {
      AccessibilityNodeInfo info = AccessibilityNodeInfo.obtain(view);
      view.onInitializeAccessibilityNodeInfo(info);
      if (view.getId() > 0) {
        try {
          info.setViewIdResourceName(view.getResources().getResourceName(view.getId()));
        } catch (RuntimeException e) {
          // a generated id with no resource name
        }
      }
      if (has()) for (int child : top) info.addChild(view, child);
      return info;
    }
    Node n = has() ? nodes.get(id) : null;
    if (n == null) return null;
    AccessibilityNodeInfo info = AccessibilityNodeInfo.obtain(view, id);
    info.setPackageName(view.getContext().getPackageName());
    info.setClassName(n.type);
    if (n.parent == HOST_VIEW_ID) info.setParent(view);
    else info.setParent(view, n.parent);
    for (int child : n.children) info.addChild(view, child);
    if (!n.text.isEmpty()) info.setText(n.text);
    if (!n.hint.isEmpty()) info.setHintText(n.hint);
    if (!n.name.isEmpty()) info.setViewIdResourceName(n.name);  // the element's id, as Chromium gives it
    if (!n.role.isEmpty()) info.getExtras().putCharSequence("AccessibilityNodeInfo.roleDescription", n.role);
    info.setImportantForAccessibility(true);
    info.setEnabled(!n.is(DISABLED));
    info.setFocusable(n.is(FOCUSABLE));
    info.setFocused(n.is(FOCUSED));
    info.setEditable(n.is(EDITABLE));
    info.setPassword(n.is(PASSWORD));
    info.setMultiLine(n.is(MULTILINE));
    info.setCheckable(n.is(CHECKABLE));
    info.setChecked(n.is(CHECKED));
    info.setSelected(n.is(SELECTED));
    info.setHeading(n.is(HEADING));
    if (!n.is(DISABLED)) {
      if (n.is(CLICKABLE)) {
        info.setClickable(true);
        info.addAction(AccessibilityAction.ACTION_CLICK);
      }
      if (n.is(EDITABLE)) info.addAction(AccessibilityAction.ACTION_SET_TEXT);
      if (n.is(FOCUSABLE)) info.addAction(AccessibilityAction.ACTION_FOCUS);
    }
    info.addAction(AccessibilityAction.ACTION_SHOW_ON_SCREEN);

    Rect b = new Rect(n.bounds), seen = new Rect();
    boolean visible = n.is(VISIBLE) && view.isShown() && view.getLocalVisibleRect(seen);
    if (visible) {
      seen.offset(-view.getScrollX(), -view.getScrollY());  // the page is drawn from the view's corner, wherever it is scrolled to
      visible = seen.intersect(b);
      if (visible) b.set(seen);
    }
    info.setVisibleToUser(visible);
    int[] at = new int[2];
    view.getLocationOnScreen(at);
    b.offset(at[0], at[1]);
    info.setBoundsInScreen(b);
    return info;
  }

  @Override
  public AccessibilityNodeInfo findFocus(int focus) {
    if (focus != AccessibilityNodeInfo.FOCUS_INPUT || !has()) return null;
    for (Node n : nodes.values()) if (n.is(FOCUSED)) return createAccessibilityNodeInfo(n.id);
    return null;
  }

  @Override
  public boolean performAction(int id, int action, Bundle args) {
    if (id == HOST_VIEW_ID) return view.performAccessibilityAction(action, args);
    Node n = has() ? nodes.get(id) : null;
    if (n == null || !page.answers()) return false;
    if (action == android.R.id.accessibilityActionShowOnScreen) return act(id, "show", "");
    if (n.is(DISABLED)) return false;
    if (action == AccessibilityNodeInfo.ACTION_CLICK) return n.is(CLICKABLE) && act(id, "click", "");
    if (action == AccessibilityNodeInfo.ACTION_FOCUS) return n.is(FOCUSABLE) && act(id, "focus", "");
    if (action == AccessibilityNodeInfo.ACTION_SET_TEXT) {
      if (!n.is(EDITABLE)) return false;
      CharSequence text = args == null ? null : args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE);
      return act(id, "text", text == null ? "" : text.toString());
    }
    return false;
  }

  private boolean act(int id, String what, String text) {
    page.watch("window.apksimAct ? apksimAct(" + id + ",'" + what + "'," + JSONObject.quote(text) + ") : ''", r -> {});
    asked = 0;
    ask(false);  // after it: what it made of the page
    return true;
  }

  /**
   * Answers the page's nodes as a JSON array, parents first: i id (an element keeps its own), p the parent's, c class, r role description,
   * t text, h hint, n the element's id, b left, top, right and bottom in CSS pixels of what is seen of the page, f flags. A paragraph, a
   * link, a button or a field is one node with all its text; what only holds others is none, unless it is named or can be clicked.
   */
  private static final String SCRIPT = """
      (() => {
        const T = window.apksimNodes || (window.apksimNodes = {ids: new WeakMap(), last: 0, all: new Map()});
        T.all = new Map();
        const CLICKABLE = 1, EDITABLE = 2, PASSWORD = 4, CHECKABLE = 8, CHECKED = 16, DISABLED = 32, FOCUSED = 64, HEADING = 128,
          SELECTED = 256, VISIBLE = 512, FOCUSABLE = 1024, MULTILINE = 2048, MOST = 3000, LONGEST = 2000;
        const SKIP = /^(script|style|noscript|template|head|title|meta|link|option|optgroup|datalist|source|track|param)$/;
        const ROLES = {button: 'Button', link: 'link', checkbox: 'CheckBox', 'switch': 'ToggleButton', radio: 'RadioButton', tab: 'tab', menuitem: 'menu item',
          menuitemcheckbox: 'CheckBox', menuitemradio: 'RadioButton', option: 'option', treeitem: 'tree item', combobox: 'Spinner', slider: 'SeekBar', textbox: 'EditText', searchbox: 'EditText'};
        const CONTROL = 'a[href],button,input,textarea,select,summary,iframe,[onclick],[contenteditable],' + Object.keys(ROLES).map(r => '[role=' + JSON.stringify(r) + ']').join();
        const NAMED = 'img,svg,canvas,video,audio,object,embed,[aria-label],[role=img]';
        const out = [];
        const tidy = s => (s || '').replace(/[\\u200b\\ufeff]/g, '').replace(/[ \\t\\u00a0]+/g, ' ').replace(/ ?\\n ?/g, '\\n').replace(/\\n+/g, '\\n').trim().slice(0, LONGEST);
        const role = e => (e.getAttribute('role') || '').trim().split(/\\s+/)[0].toLowerCase();
        const over = (a, b) => ({l: Math.max(a.l, b.l), t: Math.max(a.t, b.t), r: Math.min(a.r, b.r), b: Math.min(a.b, b.b)});

        let focused = document.activeElement;
        for (let e; focused;) {
          try { e = focused.shadowRoot ? focused.shadowRoot.activeElement : focused.contentDocument ? focused.contentDocument.activeElement : null; } catch (x) { e = null; }
          if (!e) break;
          focused = e;
        }

        const V = window.visualViewport, view = V ? {x: V.offsetLeft, y: V.offsetTop, s: V.scale, w: V.width, h: Math.max(V.height, window.apksimSeen || 0)} : {x: 0, y: 0, s: 1, w: innerWidth, h: innerHeight};

        // `c`: where the element is: x and y of its frame in the top one, what clips it, and what clips a positioned one.
        function emit(node, rect, parent, c, type, flags, more) {
          if (rect.width <= 0 || rect.height <= 0 || out.length >= MOST) return null;
          let r = {l: rect.left + c.x, t: rect.top + c.y, r: rect.right + c.x, b: rect.bottom + c.y};
          const seen = over(r, c.clip);
          if (seen.r > seen.l && seen.b > seen.t) { flags |= VISIBLE; r = seen; }
          if (!T.ids.has(node)) T.ids.set(node, ++T.last);
          const i = T.ids.get(node), e = node.nodeType === 1 ? node : node.parentElement, o = {i, c: type, f: flags,
            b: [r.l, r.t, r.r, r.b].map((v, k) => Math.round((v - (k & 1 ? view.y : view.x)) * view.s * 1000) / 1000)};
          T.all.set(i, new WeakRef(node));
          if (parent != null) o.p = parent;
          if (node.nodeType === 1 && e.id) o.n = e.id;
          for (const k in more) if (more[k]) o[k] = more[k];
          out.push(o);
          return i;
        }

        function given(e) {
          const by = e.getAttribute('aria-labelledby');
          if (by) {
            const t = tidy(by.trim().split(/\\s+/).map(i => { const n = e.getRootNode().getElementById(i); return n ? n.textContent : ''; }).join(' '));
            if (t) return t;
          }
          return tidy(e.getAttribute('aria-label'));
        }
        function name(e) {
          const g = given(e);
          if (g) return g;
          if (e.labels && e.labels.length) { const t = tidy([...e.labels].map(l => l.innerText).join(' ')); if (t) return t; }
          if (!/^(input|textarea|select)$/.test(e.localName)) {
            const t = tidy(e.innerText);
            if (t) return t;
            const inner = [...e.querySelectorAll('[aria-label],img[alt],svg title')].map(n => n.getAttribute('aria-label') || n.getAttribute('alt') || (n.localName === 'title' ? n.textContent : '')).join(' ');
            if (tidy(inner)) return tidy(inner);
          }
          return tidy(e.getAttribute('alt') || e.getAttribute('title'));
        }

        const hand = (e, s) => s.cursor === 'pointer' && e.localName !== 'label' && (!e.parentElement || getComputedStyle(e.parentElement).cursor !== 'pointer');
        // Nothing in it but words: one text.
        function plain(e) {
          if (e.shadowRoot || e.localName === 'slot' || e.querySelector(CONTROL + ',' + NAMED + ',slot')) return false;
          const words = n => [...n.children].every(k => {
            if (SKIP.test(k.localName) || k.localName === 'br' || k.localName === 'wbr') return true;
            const s = getComputedStyle(k);
            return s.display === 'none' || !k.shadowRoot && /^(inline|contents|ruby)/.test(s.display) && s.position !== 'absolute' && s.position !== 'fixed' && !hand(k, s) && words(k);
          });
          return words(e);
        }

        function control(e, s) {
          const tag = e.localName, r = role(e), type = tag === 'input' ? e.type : '';
          let f = 0, c = null, more = {};
          if (e.disabled || e.getAttribute('aria-disabled') === 'true') f |= DISABLED;
          if (tag === 'input' && type === 'hidden') return null;
          const editable = e.isContentEditable && !(e.parentElement && e.parentElement.isContentEditable);
          if (tag === 'textarea' || editable || tag === 'input' && !/^(button|checkbox|color|file|image|radio|range|reset|submit)$/.test(type)) {
            c = 'EditText';
            f |= CLICKABLE | FOCUSABLE | (e.readOnly ? 0 : EDITABLE);
            if (tag === 'textarea' || editable) f |= MULTILINE;
            const value = editable ? tidy(e.innerText) : e.value.slice(0, LONGEST);
            if (type === 'password') f |= PASSWORD;
            more = {t: type === 'password' ? '\\u2022'.repeat(value.length) : value, h: tidy(e.placeholder || e.getAttribute('aria-placeholder')) || (editable ? given(e) : name(e))};
          } else if (tag === 'select') {
            c = 'Spinner';
            f |= CLICKABLE | FOCUSABLE;
            more = {t: tidy([...e.selectedOptions].map(o => o.label).join(', ')), h: name(e)};
          } else if (type === 'checkbox' || type === 'radio') {
            c = r === 'switch' ? 'ToggleButton' : type === 'radio' ? 'RadioButton' : 'CheckBox';
            f |= CLICKABLE | FOCUSABLE | CHECKABLE | (e.checked ? CHECKED : 0);
            more = {t: name(e)};
          } else if (type === 'range') {
            c = 'SeekBar';
            f |= FOCUSABLE;
            more = {t: e.value, h: name(e)};
          } else if (tag === 'input') {
            c = 'Button';
            f |= CLICKABLE | FOCUSABLE;
            more = {t: tidy(given(e) || /^(button|submit|reset)$/.test(type) && e.value) || name(e) || {submit: 'Submit', reset: 'Reset', file: 'Choose File'}[type] || tidy(e.value)};
          } else if (ROLES[r]) {
            f |= CLICKABLE | FOCUSABLE;
            const known = /^[A-Z]/.test(ROLES[r]);
            c = known ? ROLES[r] : 'View';
            more = {t: name(e), r: known ? '' : ROLES[r]};
            const on = e.getAttribute('aria-checked');
            if (/^(CheckBox|ToggleButton|RadioButton)$/.test(c)) f |= CHECKABLE | (on === 'true' ? CHECKED : 0);
            if (e.getAttribute('aria-selected') === 'true') f |= SELECTED;
          } else if (tag === 'button' || tag === 'summary') {
            c = 'Button';
            f |= CLICKABLE | FOCUSABLE;
            more = {t: name(e)};
          } else if (tag === 'a' && e.hasAttribute('href')) {
            c = 'View';
            f |= CLICKABLE | FOCUSABLE;
            more = {t: name(e), r: 'link'};
          } else if (e.hasAttribute('onclick') || hand(e, s)) {
            c = 'View';
            f |= CLICKABLE;
            more = {t: name(e)};
          } else return null;
          if (e === focused) f |= FOCUSED;
          return {c: c === 'View' ? 'android.view.View' : 'android.widget.' + c, f, more, atom: /^(input|textarea|select)$/.test(tag) || editable};
        }

        function visit(e, parent, c, heading) {
          const tag = e.localName;
          if (out.length >= MOST || SKIP.test(tag) || e.getAttribute('aria-hidden') === 'true') return;
          const s = getComputedStyle(e);
          if (s.display === 'none') return;
          if (s.position === 'fixed') c = {...c, clip: c.frame, placed: c.frame};
          else if (s.position === 'absolute') c = {...c, clip: c.placed};
          const seen = s.visibility === 'visible', rect = e.getBoundingClientRect();
          if (tag === 'iframe' || tag === 'frame') {
            let d = null;
            try { d = e.contentDocument; } catch (x) {}
            if (!seen) return;
            const own = emit(e, rect, parent, c, 'android.view.View', 0, {t: d ? '' : given(e) || tidy(e.title)});
            if (d && d.body && own != null) {
              const x = c.x + rect.left + e.clientLeft, y = c.y + rect.top + e.clientTop, frame = over(c.clip, {l: x, t: y, r: x + e.clientWidth, b: y + e.clientHeight});
              visit(d.body, own, {x, y, clip: frame, placed: frame, frame}, false);
            }
            return;
          }
          const k = seen ? control(e, s) : null;
          if (k) {
            const holds = !k.atom && (e.shadowRoot || e.querySelector(CONTROL)), t = holds ? given(e) : k.more.t;
            const own = emit(e, rect.width && rect.height || !e.firstElementChild ? rect : e.firstElementChild.getBoundingClientRect(), parent, c, k.c, k.f | (heading ? HEADING : 0), {...k.more, t});
            if (!holds) return;
            if (own != null) parent = own;
          } else if (seen && (/^(img|svg|canvas|video)$/.test(tag) || role(e) === 'img')) {
            const t = given(e) || tidy(e.getAttribute('alt') || e.getAttribute('title')) || (tag === 'svg' && e.querySelector('title') ? tidy(e.querySelector('title').textContent) : '');
            if (t) emit(e, rect, parent, c, 'android.widget.Image', 0, {t});
            return;
          } else if (tag === 'svg') return;
          else if (seen && given(e) && tag !== 'body') {
            const own = emit(e, rect, parent, c, /dialog$/.test(role(e)) || tag === 'dialog' ? 'android.app.Dialog' : 'android.view.View', 0, {t: given(e)});
            if (own != null) parent = own;
          }
          heading = heading || /^h[1-6]$/.test(tag) || role(e) === 'heading';
          if (s.position !== 'static') c = {...c, placed: c.clip};
          if (tag !== 'body' && tag !== 'html' && /hidden|auto|scroll|clip/.test(s.overflowX + s.overflowY) && s.display !== 'inline') {
            const inside = over(c.clip, {l: c.x + rect.left + e.clientLeft, t: c.y + rect.top + e.clientTop, r: c.x + rect.left + e.clientLeft + e.clientWidth, b: c.y + rect.top + e.clientTop + e.clientHeight});
            c = {...c, clip: inside, placed: s.position === 'static' ? c.placed : inside};
          }
          if (!k && seen && plain(e)) {
            const t = tidy(e.innerText);
            if (!t || emit(e, rect, parent, c, 'android.widget.TextView', heading ? HEADING : 0, {t}) != null) return;  // else a box of no size, whose text has one
          }
          const kids = e.shadowRoot ? e.shadowRoot.childNodes : tag === 'slot' && e.assignedNodes().length ? e.assignedNodes() : e.childNodes;
          for (const n of kids) {
            if (n.nodeType === 1) visit(n, parent, c, heading);
            else if (n.nodeType === 3 && seen && n.data.trim()) {
              const r = n.ownerDocument.createRange();
              r.selectNodeContents(n);
              emit(n, r.getBoundingClientRect(), parent, c, 'android.widget.TextView', heading ? HEADING : 0, {t: tidy(n.data.replace(/\\s+/g, ' '))});
            }
          }
        }

        window.apksimAct = (id, what, text) => {
          let n = T.all.get(id);
          n = n && n.deref();
          const e = n && (n.nodeType === 1 ? n : n.parentElement);
          if (!e || !e.isConnected) return '';
          if (what === 'show') e.scrollIntoView({block: 'center', behavior: 'instant'});
          else if (what === 'click') e.click();
          else {
            e.focus();
            if (what !== 'text') return '';
            if (e.isContentEditable) {
              const s = e.ownerDocument.getSelection();
              s.selectAllChildren(e);
              if (text) e.ownerDocument.execCommand('insertText', false, text); else e.ownerDocument.execCommand('delete');
            } else {
              e.value = text;
              for (const type of ['input', 'change']) e.dispatchEvent(new Event(type, {bubbles: true, composed: type === 'input'}));
            }
          }
          return '';
        };

        const all = {l: view.x, t: view.y, r: view.x + view.w, b: view.y + view.h};
        if (document.body) visit(document.body, null, {x: 0, y: 0, clip: all, placed: all, frame: all}, false);
        return JSON.stringify(out);
      })()""";
}
