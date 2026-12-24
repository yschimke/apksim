package dev.apksim;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.UriMatcher;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.provider.ContactsContract.CommonDataKinds.Email;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.provider.ContactsContract.CommonDataKinds.StructuredName;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The contacts provider of {@link Persona}'s device: ContactsContract's contacts, data (phones and emails), raw
 * contacts, phone lookup and the persona's own profile, each with its `filter` and `lookup` addresses, over one table in
 * memory, so an app's own selection and sort order work. Each contact has a name, a number and an address, and is one
 * raw contact of no account. A column the table lacks answers null, and an address it does not know has no rows.
 * Reading needs READ_CONTACTS. Writing is refused.
 */
final class PersonaContacts extends ContentProvider {
  static final List<String> AUTHORITIES = List.of("com.android.contacts", "contacts");

  private static final int CONTACTS = 1, CONTACT = 2, CONTACT_DATA = 3, CONTACT_LOOKUP = 4, CONTACT_FILTER = 5, DATA = 6, DATUM = 7,
      PHONES = 8, PHONE = 9, PHONE_FILTER = 10, EMAILS = 11, EMAIL = 12, EMAIL_FILTER = 13, RAW = 14, RAW_ONE = 15, PHONE_LOOKUP = 16,
      PROFILE = 17, RAW_ENTITIES = 18, CONTACT_LOOKUP_DATA = 19;
  private static final UriMatcher ADDRESSES = new UriMatcher(UriMatcher.NO_MATCH);

  static {
    Object[][] paths = {
      {"contacts", CONTACTS}, {"contacts/#", CONTACT}, {"contacts/#/data", CONTACT_DATA}, {"contacts/#/entities", CONTACT_DATA},
      {"contacts/lookup/*", CONTACT_LOOKUP}, {"contacts/lookup/*/#", CONTACT_LOOKUP}, {"contacts/lookup/*/data", CONTACT_LOOKUP_DATA},
      {"contacts/lookup/*/#/data", CONTACT_LOOKUP_DATA}, {"contacts/lookup/*/entities", CONTACT_LOOKUP_DATA},
      {"contacts/lookup/*/#/entities", CONTACT_LOOKUP_DATA}, {"contacts/filter/*", CONTACT_FILTER},
      {"data", DATA}, {"data/#", DATUM}, {"data/phones", PHONES}, {"data/phones/#", PHONE}, {"data/phones/filter/*", PHONE_FILTER},
      {"data/emails", EMAILS}, {"data/emails/#", EMAIL}, {"data/emails/filter/*", EMAIL_FILTER}, {"data/emails/lookup/*", EMAIL_FILTER},
      {"raw_contacts", RAW}, {"raw_contacts/#", RAW_ONE}, {"raw_contact_entities", RAW_ENTITIES}, {"phone_lookup/*", PHONE_LOOKUP},
      {"profile", PROFILE},
    };
    for (String authority : AUTHORITIES) for (Object[] p : paths) ADDRESSES.addURI(authority, (String) p[0], (int) p[1]);
  }

  /** A contact's columns, in every row of its data as on a device. */
  private static final String CONTACT_COLUMNS = "contact_id, raw_contact_id, name_raw_contact_id, lookup, display_name, display_name_alt, "
      + "display_name_source, sort_key, sort_key_alt, phonetic_name, has_phone_number, has_email, in_visible_group, starred, photo_id, "
      + "photo_file_id, photo_uri, photo_thumb_uri, custom_ringtone, send_to_voicemail, times_contacted, last_time_contacted, "
      + "contact_last_updated_timestamp, account_name, account_type, data_set, dirty, version, deleted, is_user_profile";

  private final SQLiteDatabase db = SQLiteDatabase.create(null);
  private final Set<String> dataColumns, contactColumns;

  PersonaContacts(JSONObject persona) {
    db.execSQL("CREATE TABLE rows (_id INTEGER PRIMARY KEY, " + CONTACT_COLUMNS + ", mimetype, is_primary DEFAULT 0, "
        + "is_super_primary DEFAULT 0, data_version DEFAULT 0, data1, data2, data3, data4, data5, data6, data7, data8, data9, data10, "
        + "data11, data12, data13, data14, data15)");
    db.execSQL("CREATE VIEW people AS SELECT contact_id AS _id, " + CONTACT_COLUMNS + " FROM rows GROUP BY contact_id");
    db.execSQL("CREATE VIEW numbers AS SELECT *, _id AS data_id, data1 AS number, data2 AS type, data3 AS label, data4 AS normalized_number "
        + "FROM rows WHERE mimetype = '" + Phone.CONTENT_ITEM_TYPE + "'");
    dataColumns = columns("numbers");
    contactColumns = columns("people");
    JSONArray contacts = persona.optJSONArray("contacts");
    for (int i = 0; contacts != null && i < contacts.length(); i++) {
      JSONObject c = contacts.optJSONObject(i);
      add(i + 1, Persona.text(c, "name"), Persona.text(c, "phone"), Persona.text(c, "email"), false);
    }
    // The persona's own card: not among the contacts, as on a device.
    if (persona.has("name")) add(PROFILE_ID, Persona.text(persona, "name"), Persona.text(persona, "phone"), Persona.text(persona, "account"), true);
  }

  private static final long PROFILE_ID = 9_223_372_034_707_292_161L; // ContactsContract.Profile.MIN_ID + 1

  private void add(long id, String name, String phone, String email, boolean profile) {
    int space = name.lastIndexOf(' ');
    String given = space < 0 ? name : name.substring(0, space), family = space < 0 ? null : name.substring(space + 1);
    ContentValues row = new ContentValues();
    row.put("contact_id", id);
    row.put("raw_contact_id", id);
    row.put("name_raw_contact_id", id);
    row.put("lookup", (profile ? "profile" : "0r" + id + "-") + Integer.toHexString(name.hashCode()));
    row.put("display_name", name);
    row.put("display_name_alt", family == null ? name : family + ", " + given);
    row.put("display_name_source", 40); // DisplayNameSources.STRUCTURED_NAME
    row.put("sort_key", name);
    row.put("sort_key_alt", family == null ? name : family + ", " + given);
    row.put("has_phone_number", phone == null ? 0 : 1);
    row.put("has_email", email == null ? 0 : 1);
    row.put("in_visible_group", 1);
    for (String zero : new String[] {"starred", "send_to_voicemail", "times_contacted", "last_time_contacted", "dirty", "deleted"}) row.put(zero, 0);
    row.put("contact_last_updated_timestamp", System.currentTimeMillis());
    row.put("version", 1);
    row.put("is_user_profile", profile ? 1 : 0);
    put(row, StructuredName.CONTENT_ITEM_TYPE, name, given, family, null);
    if (phone != null) put(row, Phone.CONTENT_ITEM_TYPE, phone, Phone.TYPE_MOBILE, null, digits(phone));
    if (email != null) put(row, Email.CONTENT_ITEM_TYPE, email, Email.TYPE_HOME, null, null);
  }

  private void put(ContentValues contact, String type, String data1, Object data2, String data3, String data4) {
    ContentValues row = new ContentValues(contact);
    row.put("mimetype", type);
    row.put("data1", data1);
    row.put("data2", String.valueOf(data2));
    row.put("data3", data3);
    row.put("data4", data4);
    db.insertOrThrow("rows", null, row);
  }

  private Set<String> columns(String table) {
    try (Cursor c = db.rawQuery("SELECT * FROM " + table + " LIMIT 0", null)) {
      return new LinkedHashSet<>(List.of(c.getColumnNames()));
    }
  }

  private static String digits(String number) {
    return number.replaceAll("[^+0-9]", "");
  }

  @Override
  public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
    if (!PermissionGuards.granted("android.permission.READ_CONTACTS")) {
      throw new SecurityException("Permission Denial: reading com.android.providers.contacts.ContactsProvider2 uri " + uri + " from pid="
          + android.os.Process.myPid() + ", uid=" + android.os.Process.myUid() + " requires android.permission.READ_CONTACTS, or grantUriPermission()");
    }
    int at = ADDRESSES.match(uri);
    List<String> path = uri.getPathSegments();
    String last = uri.getLastPathSegment(), phones = "mimetype = '" + Phone.CONTENT_ITEM_TYPE + "'", emails = "mimetype = '" + Email.CONTENT_ITEM_TYPE + "'";
    boolean people = at == CONTACTS || at == CONTACT || at == RAW || at == RAW_ONE || at == CONTACT_LOOKUP || at == CONTACT_FILTER || at == PROFILE;
    String[] with = {};
    String where = switch (at) {
      case CONTACTS, RAW -> "1";
      case CONTACT, RAW_ONE -> {
        with = new String[] {last};
        yield "_id = CAST(? AS INTEGER)";
      }
      case CONTACT_DATA -> {
        with = new String[] {path.get(1)};
        yield "contact_id = CAST(? AS INTEGER)";
      }
      case CONTACT_LOOKUP, CONTACT_LOOKUP_DATA -> {
        with = new String[] {path.get(2)};
        yield "lookup = ?";
      }
      case CONTACT_FILTER -> {
        with = new String[] {like(last), like(last)};
        yield "_id IN (SELECT contact_id FROM rows WHERE display_name LIKE ? ESCAPE '\\' OR data1 LIKE ? ESCAPE '\\')";
      }
      case DATA, RAW_ENTITIES -> "1";
      case DATUM, PHONE, EMAIL -> {
        with = new String[] {last};
        yield "_id = CAST(? AS INTEGER)";
      }
      case PHONES -> phones;
      case EMAILS -> emails;
      case PHONE_FILTER -> {
        with = new String[] {like(last), like(digits(last).isEmpty() ? last : digits(last))};
        yield phones + " AND (display_name LIKE ? ESCAPE '\\' OR data4 LIKE ? ESCAPE '\\')";
      }
      case EMAIL_FILTER -> {
        with = path.contains("lookup") ? new String[] {last, last} : new String[] {like(last), like(last)};
        yield emails + (path.contains("lookup") ? " AND (data1 = ? COLLATE NOCASE OR data1 = ?)" : " AND (display_name LIKE ? ESCAPE '\\' OR data1 LIKE ? ESCAPE '\\')");
      }
      case PHONE_LOOKUP -> {
        // As a caller's number is matched: by its last seven digits, whatever the country code.
        String digits = digits(last).replace("+", "");
        with = new String[] {"%" + (digits.length() > 7 ? digits.substring(digits.length() - 7) : digits)};
        yield digits.isEmpty() ? "0 AND ?" : "data4 LIKE ?";
      }
      case PROFILE -> "is_user_profile = 1";
      default -> "0";
    };
    if (at != PROFILE && at != UriMatcher.NO_MATCH) where += " AND is_user_profile = 0";
    // The app's selection has its own `?`s, after ours.
    if (selection != null && !selection.isEmpty()) where += " AND (" + selection + ")";
    String[] all = new String[with.length + (args == null ? 0 : args.length)];
    System.arraycopy(with, 0, all, 0, with.length);
    if (args != null) System.arraycopy(args, 0, all, with.length, args.length);
    String table = people ? "people" : at == PHONE_LOOKUP ? "numbers" : "rows";
    Cursor c = db.query(table, projection(projection, people ? contactColumns : dataColumns, at == PHONE_LOOKUP), where, all, null, null, order,
        uri.getQueryParameter("limit"));
    c.setNotificationUri(org.robolectric.RuntimeEnvironment.getApplication().getContentResolver(), uri);
    return c;
  }

  /** The columns asked for; null for one a device has and this table does not. A phone lookup's id is its contact's. */
  private static String[] projection(String[] asked, Set<String> known, boolean lookup) {
    if (asked == null || asked.length == 0) return null;
    String[] out = new String[asked.length];
    for (int i = 0; i < asked.length; i++) {
      String c = asked[i];
      boolean name = c.matches("[A-Za-z_][A-Za-z_0-9]*");
      out[i] = lookup && c.equals("_id") ? "contact_id AS _id" : !name || known.contains(c) ? c : "NULL AS " + c;
    }
    return out;
  }

  private static String like(String part) {
    return "%" + part.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
  }

  /** Robolectric's instrumented ContentProvider needs it of a subclass compiled here (PickedFiles). */
  public Object $$robo$getData() {
    try {
      return ContentProvider.class.getDeclaredField("__robo_data__").get(this);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
  }

  @Override
  public boolean onCreate() {
    return true;
  }

  @Override
  public String getType(Uri uri) {
    return switch (ADDRESSES.match(uri)) {
      case CONTACTS, CONTACT_FILTER -> "vnd.android.cursor.dir/contact";
      case CONTACT, CONTACT_LOOKUP, PROFILE -> "vnd.android.cursor.item/contact";
      case PHONES, PHONE_FILTER -> Phone.CONTENT_TYPE;
      case PHONE -> Phone.CONTENT_ITEM_TYPE;
      case EMAILS, EMAIL_FILTER -> Email.CONTENT_TYPE;
      case EMAIL -> Email.CONTENT_ITEM_TYPE;
      default -> null;
    };
  }

  private static UnsupportedOperationException readOnly() {
    return new UnsupportedOperationException("apksim's contacts (--persona) can be read, not written");
  }

  @Override
  public Uri insert(Uri uri, ContentValues values) {
    throw readOnly();
  }

  @Override
  public int update(Uri uri, ContentValues values, String selection, String[] args) {
    throw readOnly();
  }

  @Override
  public int delete(Uri uri, String selection, String[] args) {
    throw readOnly();
  }
}
