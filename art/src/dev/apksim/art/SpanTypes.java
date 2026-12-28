package dev.apksim.art;

import static dev.apksim.art.Gfx.f;

import dev.apksim.art.GuestCanvas.Ink;
import dev.apksim.art.Vm.Obj;
import java.util.HashMap;

/** The android.text.style classes. Each keeps its constructor arguments and applies itself to a TextPaint. */
final class SpanTypes {
  private static final String STYLE = "Landroid/text/style/";
  static final String METRICS = STYLE + "MetricAffectingSpan;";
  static final String CHARACTER = STYLE + "CharacterStyle;";
  static final String REPLACEMENT = STYLE + "ReplacementSpan;";
  private static final String PAINT = "(Landroid/text/TextPaint;)V";

  static boolean handles(String owner) { return owner.startsWith(STYLE) || owner.equals("Landroid/text/Annotation;"); }

  private static Object[] values(Obj self) { return (Object[]) self.data; }

  static void put(Obj paint, String field, Object value) {
    if (paint.fields == null) paint.fields = new HashMap<>();
    paint.fields.put(field, value);
  }

  static Object invoke(Vm vm, String owner, Obj self, String method, Object[] a) {
    String type = owner.startsWith(STYLE) ? owner.substring(STYLE.length(), owner.length() - 1) : "Annotation";
    if (method.startsWith("<init>(")) {
      self.data = a.clone();
      return null;
    }
    if (method.equals("getUnderlying()" + CHARACTER) || method.equals("getUnderlying()" + METRICS)) return self;
    if (method.equals("wrap(" + CHARACTER + ")" + CHARACTER)) return a[0];
    if (type.endsWith("$VerbatimBuilder") && method.startsWith("build()")) {
      Obj span = vm.allocate(STYLE + "TtsSpan;");
      span.data = values(self).clone();
      return span;
    }
    boolean draw = method.equals("updateDrawState" + PAINT);
    if (draw || method.equals("updateMeasureState" + PAINT)) {
      Obj paint = (Obj) a[0];
      if (!Spans.apply(vm, type, self, paint, (Ink) paint.data, draw)) apply(vm, type, values(self), paint, (Ink) paint.data, draw);
      return null;
    }
    Object answer = Spans.invoke(vm, type, self, method, a);
    if (answer != Platform.MISSING) return answer;
    Object[] v = values(self);
    switch (type + "." + method) {
      case "ForegroundColorSpan.getForegroundColor()I", "BackgroundColorSpan.getBackgroundColor()I",
           "StyleSpan.getStyle()I", "RelativeSizeSpan.getSizeChange()F", "ScaleXSpan.getScaleX()F",
           "URLSpan.getURL()Ljava/lang/String;", "AbsoluteSizeSpan.getSize()I", "Annotation.getKey()Ljava/lang/String;" -> { return v[0]; }
      case "Annotation.getValue()Ljava/lang/String;" -> { return v[1]; }
      case "AbsoluteSizeSpan.getDip()Z" -> { return v.length > 1 ? v[1] : 0; }
      case "TypefaceSpan.getFamily()Ljava/lang/String;" -> { return v[0] instanceof String ? v[0] : null; }
      case "TypefaceSpan.getTypeface()Landroid/graphics/Typeface;" -> { return v[0] instanceof Obj ? v[0] : null; }
      case "AlignmentSpan$Standard.getAlignment()Landroid/text/Layout$Alignment;" -> { return v[0]; }
      case "LeadingMarginSpan$Standard.getLeadingMargin(Z)I" -> { return (int) a[0] != 0 || v.length == 1 ? v[0] : v[1]; }
      case "LeadingMarginSpan$Standard.drawLeadingMargin(Landroid/graphics/Canvas;Landroid/graphics/Paint;IIIIILjava/lang/CharSequence;IIZLandroid/text/Layout;)V" -> { return null; } // A plain margin has nothing to draw.
      case "BulletSpan.getLeadingMargin(Z)I" -> { return 2 * radius(v) + gap(v); }
      case "BulletSpan.drawLeadingMargin(Landroid/graphics/Canvas;Landroid/graphics/Paint;IIIIILjava/lang/CharSequence;IIZLandroid/text/Layout;)V" -> {
        GuestText text = GuestText.of(a[7]);
        GuestText.Span own = text == null ? null : text.span(self);
        if (own == null || own.start() != (int) a[8]) return null;
        Obj paint = vm.construct("Landroid/graphics/Paint;");
        Ink ink = new Ink((Ink) ((Obj) a[1]).data);
        if (v.length > 1) ink.color = (int) v[1];
        paint.data = ink;
        vm.call(a[0], "drawCircle", "(FFFLandroid/graphics/Paint;)V", Float.floatToIntBits((int) a[2] + (int) a[3] * radius(v)),
            Float.floatToIntBits(((int) a[4] + (int) a[6]) / 2f), Float.floatToIntBits(radius(v)), paint);
        return null;
      }
      case "ClickableSpan.onClick(Landroid/view/View;)V" -> {}
    }
    throw new UnsupportedOperationException(owner + "." + method);
  }

  private static int gap(Object[] v) { return v.length > 0 ? (int) v[0] : 2; }
  private static int radius(Object[] v) { return v.length > 2 ? (int) v[2] : 4; }

  private static void apply(Vm vm, String type, Object[] v, Obj paint, Ink ink, boolean draw) {
    switch (type) {
      case "ForegroundColorSpan" -> ink.color = (int) v[0];
      case "BackgroundColorSpan" -> put(paint, "bgColor", v[0]);
      case "UnderlineSpan" -> ink.underline = true;
      case "StrikethroughSpan" -> ink.strike = true;
      case "URLSpan", "ClickableSpan" -> {
        Object link = paint.fields == null ? null : paint.fields.get("linkColor");
        ink.color = link == null ? 0 : (int) link; // a TextPaint starts without a link color; TextView gives it the theme's
        ink.underline = true;
      }
      case "StyleSpan" -> {
        Typefaces.Face face = Typefaces.face(ink.typeface);
        int style = (int) v[0];
        int weight = (style & 1) != 0 ? Math.min(1000, Math.max(700, face.weight() + 300)) : face.weight();
        ink.typeface = vm.allocate(Typefaces.TYPE);
        ink.typeface.data = Typefaces.styled(face, weight, face.italic() || (style & 2) != 0);
      }
      case "TypefaceSpan" -> {
        if (v[0] instanceof Obj typeface) ink.typeface = typeface;
        else {
          Typefaces.Face old = Typefaces.face(ink.typeface);
          ink.typeface = (Obj) Typefaces.invoke(vm, Typefaces.TYPE, null,
              "create(Ljava/lang/String;I)" + Typefaces.TYPE, new Object[]{v[0], old.style()});
        }
      }
      case "AbsoluteSizeSpan" -> ink.textSize = (int) v[0] * (v.length > 1 && (int) v[1] != 0 ? 2f : 1f);
      case "RelativeSizeSpan" -> ink.textSize *= f(v[0]);
      case "ScaleXSpan" -> ink.scaleX *= f(v[0]);
      case "SuperscriptSpan" -> shift(paint, Math.round(Typefaces.metrics(ink)[0] / 2));
      case "SubscriptSpan" -> shift(paint, -Math.round(Typefaces.metrics(ink)[0] / 2));
      case "LocaleSpan", "TtsSpan", "SuggestionSpan" -> {} // They change neither a glyph nor its place in the fonts used here.
      default -> throw new UnsupportedOperationException(STYLE + type + (draw ? ";.updateDrawState" : ";.updateMeasureState") + PAINT);
    }
  }

  private static void shift(Obj paint, int pixels) {
    int old = paint.fields == null ? 0 : (int) paint.fields.getOrDefault("baselineShift", 0);
    put(paint, "baselineShift", old + pixels);
  }
}
