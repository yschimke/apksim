package dev.apksim.art;

import dev.apksim.art.Vm.Obj;
import java.util.*;

/** Read-only snapshot of the guest's shared storage. No host paths, scanners, or file handles. */
final class GuestMedia {
  private static final String ARG = "android:query-arg-";
  private static final String[] COLUMNS = {"_id", "_data", "_display_name", "_size", "date_modified",
      "date_added", "datetaken", "mime_type", "media_type", "bucket_id", "bucket_display_name", "relative_path",
      "duration", "width", "height", "orientation", "is_pending", "is_trashed", "is_favorite", "volume_name"};

  private static String mime(String path) {
    String extension = path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
    return switch (extension) {
      case "jpg", "jpeg" -> "image/jpeg";
      case "png", "gif", "webp", "heic", "avif", "bmp" -> "image/" + extension;
      case "svg" -> "image/svg+xml";
      case "mp4", "m4v" -> "video/mp4";
      case "webm" -> "video/webm";
      case "mkv" -> "video/x-matroska";
      case "mov" -> "video/quicktime";
      case "mp3" -> "audio/mpeg";
      case "wav" -> "audio/wav";
      case "ogg" -> "audio/ogg";
      case "flac" -> "audio/flac";
      default -> null;
    };
  }

  private static boolean allowed(AndroidContext context, int type) {
    return context.permission(AndroidContext.MANAGE_FILES) == 0 ||
        context.permission("android.permission.READ_EXTERNAL_STORAGE") == 0 ||
        context.permission("android.permission.READ_MEDIA_" + switch (type) {
          case 1 -> "IMAGES";
          case 2 -> "AUDIO";
          default -> "VIDEO";
        }) == 0;
  }

  private static GuestFiles.Entry entry(Vm vm, GuestUri uri) {
    List<String> path = uri.segments();
    String id = path.isEmpty() ? "" : path.get(path.size() - 1);
    for (var entry : vm.storage.sharedFiles()) if (Long.toString(entry.id()).equals(id)) return entry;
    return null;
  }

  /** The guest file behind a media row, for a caller with access to its kind. */
  static String path(Vm vm, GuestUri uri) {
    var entry = entry(vm, uri);
    if (entry == null) return null;
    String mime = mime(entry.path());
    int type = mime == null ? 0 : mime.startsWith("image/") ? 1 : mime.startsWith("audio/") ? 2 : 3;
    if (!allowed(vm.framework.context, type)) throw new Vm.Thrown(new SecurityException("no access to " + uri.text()));
    return entry.path();
  }

  static String type(Vm vm, GuestUri uri) {
    var entry = entry(vm, uri);
    return entry == null ? null : mime(entry.path());
  }

  static Obj query(Vm vm, Object[] args) {
    GuestUri uri = GuestUri.of(args[0]);
    if (!"content".equals(uri.scheme()) || !"media".equals(uri.authority()))
      throw new UnsupportedOperationException("content provider " + uri.authority());
    String[] path = uri.path().split("/");
    if (path.length < 3) throw new Vm.Thrown(new IllegalArgumentException("invalid media URI"));
    List<Object[]> rows = new ArrayList<>();
    int collection = switch (path[2]) {
      case "images" -> 1;
      case "audio" -> 2;
      case "video" -> 3;
      case "file", "downloads" -> 0;
      default -> throw new UnsupportedOperationException("media collection " + path[2]);
    };
    int idIndex = collection == 0 ? 3 : 4;
    if (path[1].equals("external") || path[1].equals("external_primary")) {
      for (var entry : vm.storage.sharedFiles()) {
        if (path.length > idIndex && !Long.toString(entry.id()).equals(path[idIndex])) continue;
        String file = entry.path(), mime = mime(file);
        if (mime == null) continue;
        int type = mime.startsWith("image/") ? 1 : mime.startsWith("audio/") ? 2 : 3;
        if ((collection != 0 && type != collection) || !allowed(vm.framework.context, type)) continue;
        String folder = file.substring(0, file.lastIndexOf('/'));
        String relative = (folder + "/").substring("/storage/emulated/0/".length());
        if (path[2].equals("downloads") && !relative.startsWith("Download/")) continue;
        long seconds = entry.modified() / 1000;
        rows.add(new Object[]{entry.id(), file, file.substring(folder.length() + 1), entry.size(), seconds,
            seconds, entry.modified(), mime, (long) type, Integer.toString(folder.toLowerCase(Locale.ROOT).hashCode()),
            folder.substring(folder.lastIndexOf('/') + 1), relative, null, null, null, null, 0L, 0L, 0L, "external_primary"});
      }
    }

    String[] columns = args[1] == null ? COLUMNS : (String[]) args[1];
    Map<String, Object> options = args.length == 4 ? Extras.values((Obj) args[2]) : Map.of();
    String selection = (String) (args.length == 4 ? options.get(ARG + "sql-selection") : args[2]);
    String[] bind = (String[]) (args.length == 4 ? options.get(ARG + "sql-selection-args") : args[3]);
    String order = (String) (args.length == 4 ? options.get(ARG + "sql-sort-order") : args[4]);
    int limit = (int) options.getOrDefault(ARG + "limit", -1);
    int offset = Math.max(0, (int) options.getOrDefault(ARG + "offset", 0));
    if (options.get(ARG + "sort-columns") instanceof String[] sort) {
      String direction = Integer.valueOf(1).equals(options.get(ARG + "sort-direction")) ? " DESC" : " ASC";
      StringJoiner terms = new StringJoiner(", ");
      for (String name : sort) terms.add(name + direction);
      order = terms.toString();
    }
    int[] indices = Arrays.stream(columns).mapToInt(GuestMedia::index).toArray();
    if (!rows.isEmpty() && selection != null && !selection.isBlank()) rows = filter(rows, selection, bind);
    if (order != null && !order.isBlank()) {
      Comparator<Object[]> compare = (a, b) -> 0;
      for (String term : order.split(",")) {
        String[] words = term.strip().split("\\s+");
        int i = index(words[0]);
        Comparator<Object[]> part = Comparator.comparing(r -> r[i], Comparator.nullsFirst((x, y) ->
            x instanceof Number a && y instanceof Number b ? Long.compare(a.longValue(), b.longValue())
                : x.toString().compareTo(y.toString())));
        int n = 1;
        if (n < words.length && words[n].equalsIgnoreCase("DESC")) { part = part.reversed(); n++; }
        else if (n < words.length && words[n].equalsIgnoreCase("ASC")) n++;
        if (n + 2 == words.length && words[n].equalsIgnoreCase("LIMIT")) { limit = Integer.parseInt(words[n + 1]); n += 2; }
        if (n != words.length) throw new UnsupportedOperationException("media ordering " + term);
        compare = compare.thenComparing(part);
      }
      rows.sort(compare);
    }
    List<Object[]> projected = new ArrayList<>();
    for (int i = offset; i < rows.size() && (limit < 0 || projected.size() < limit); i++) {
      Object[] values = new Object[indices.length];
      for (int j = 0; j < values.length; j++) values[j] = rows.get(i)[indices[j]];
      projected.add(values);
    }
    return Cursors.of(columns.clone(), projected);
  }

  private static int index(String name) {
    for (int i = 0; i < COLUMNS.length; i++) if (COLUMNS[i].equalsIgnoreCase(name)) return i;
    throw new Vm.Thrown(new IllegalArgumentException("unknown media column " + name));
  }

  // Use the same restricted in-memory SQLite backend as guest databases for SQL predicates.
  private static List<Object[]> filter(List<Object[]> rows, String selection, String[] args) {
    try (var db = Database.connect()) {
      StringJoiner schema = new StringJoiner(", ");
      for (String column : COLUMNS) schema.add(column + switch (column) {
        case "_data", "_display_name", "mime_type", "bucket_id", "bucket_display_name", "relative_path", "volume_name" -> " TEXT";
        default -> " INTEGER";
      });
      db.run("CREATE TABLE files (" + schema + ")");
      String insert = "INSERT INTO files VALUES (" + String.join(",", Collections.nCopies(COLUMNS.length, "?")) + ")";
      for (Object[] row : rows) db.run(insert, row);
      return new ArrayList<>(db.run("SELECT * FROM files WHERE (" + selection + ")",
          args == null ? new Object[0] : args).rows());
    } catch (Database.Error e) {
      throw new Vm.Thrown(new IllegalArgumentException(e.getMessage()));
    }
  }
}
