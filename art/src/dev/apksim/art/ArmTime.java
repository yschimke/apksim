package dev.apksim.art;

import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.TextStyle;
import java.time.temporal.IsoFields;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;

/** time.h: struct tm, its text and the calls that sleep. */
final class ArmTime {
  private final ArmLibc libc;
  private final ArmRuntime rt;
  private final ArmMemory mem;

  ArmTime(ArmLibc libc, ArmRuntime rt) {
    this.libc = libc;
    this.rt = rt;
    mem = rt.mem;
  }

  String zone(boolean daylight) { return TimeZone.getDefault().getDisplayName(daylight, TimeZone.SHORT, Locale.US); }

  private long put(long tm, ZonedDateTime time) {
    ZoneId zone = time.getZone();
    boolean dst = zone.getRules().isDaylightSavings(time.toInstant());
    int[] fields = {time.getSecond(), time.getMinute(), time.getHour(), time.getDayOfMonth(), time.getMonthValue() - 1,
        time.getYear() - 1900, time.getDayOfWeek().getValue() % 7, time.getDayOfYear() - 1, dst ? 1 : 0};
    for (int i = 0; i < fields.length; i++) mem.write(tm + 4L * i, 4, fields[i]);
    mem.write(tm + 40, 8, time.getOffset().getTotalSeconds());
    mem.write(tm + 48, 8, libc.literal(TimeZone.getTimeZone(zone).getDisplayName(dst, TimeZone.SHORT, Locale.US)));
    return tm;
  }

  private int field(long tm, int index) { return (int) mem.read(tm + 4L * index, 4); }

  // The fields may lie outside their ranges. Seconds are added last, across any change of offset.
  private LocalDateTime get(long tm) {
    long months = field(tm, 5) * 12L + field(tm, 4);
    return LocalDateTime.of(1900, 1, 1, 0, 0).plusMonths(months).plusDays(field(tm, 3) - 1L).plusHours(field(tm, 2))
        .plusMinutes(field(tm, 1)).plusSeconds(field(tm, 0));
  }

  private String format(String pattern, long tm) {
    LocalDateTime t = get(tm);
    int weekday = field(tm, 6), hour12 = (t.getHour() + 11) % 12 + 1;
    long offset = mem.read(tm + 40, 8), label = mem.read(tm + 48, 8);
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < pattern.length(); i++) {
      char c = pattern.charAt(i);
      if (c != '%' || i + 1 == pattern.length()) { out.append(c); continue; }
      c = pattern.charAt(++i);
      boolean plain = c == '-';
      while ("_-0^#EO".indexOf(c) >= 0 && i + 1 < pattern.length()) c = pattern.charAt(++i);
      switch (c) {
        case 'a' -> out.append(t.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.US));
        case 'A' -> out.append(t.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.US));
        case 'b', 'h' -> out.append(t.getMonth().getDisplayName(TextStyle.SHORT, Locale.US));
        case 'B' -> out.append(t.getMonth().getDisplayName(TextStyle.FULL, Locale.US));
        case 'c' -> out.append(format("%a %b %e %H:%M:%S %Y", tm));
        case 'C' -> out.append("%02d".formatted(t.getYear() / 100));
        case 'd' -> out.append(plain ? "" + t.getDayOfMonth() : "%02d".formatted(t.getDayOfMonth()));
        case 'D', 'x' -> out.append(format("%m/%d/%y", tm));
        case 'e' -> out.append("%2d".formatted(t.getDayOfMonth()));
        case 'F' -> out.append(format("%Y-%m-%d", tm));
        case 'g' -> out.append("%02d".formatted(t.get(IsoFields.WEEK_BASED_YEAR) % 100));
        case 'G' -> out.append(t.get(IsoFields.WEEK_BASED_YEAR));
        case 'H' -> out.append(plain ? "" + t.getHour() : "%02d".formatted(t.getHour()));
        case 'I' -> out.append(plain ? "" + hour12 : "%02d".formatted(hour12));
        case 'j' -> out.append("%03d".formatted(t.getDayOfYear()));
        case 'k' -> out.append("%2d".formatted(t.getHour()));
        case 'l' -> out.append("%2d".formatted(hour12));
        case 'm' -> out.append(plain ? "" + t.getMonthValue() : "%02d".formatted(t.getMonthValue()));
        case 'M' -> out.append("%02d".formatted(t.getMinute()));
        case 'n' -> out.append('\n');
        case 'p' -> out.append(t.getHour() < 12 ? "AM" : "PM");
        case 'P' -> out.append(t.getHour() < 12 ? "am" : "pm");
        case 'r' -> out.append(format("%I:%M:%S %p", tm));
        case 'R' -> out.append(format("%H:%M", tm));
        case 's' -> out.append(t.toEpochSecond(ZoneOffset.ofTotalSeconds((int) offset)));
        case 'S' -> out.append("%02d".formatted(t.getSecond()));
        case 't' -> out.append('\t');
        case 'T', 'X' -> out.append(format("%H:%M:%S", tm));
        case 'u' -> out.append(t.getDayOfWeek().getValue());
        case 'U' -> out.append("%02d".formatted((t.getDayOfYear() + 6 - weekday) / 7));
        case 'V' -> out.append("%02d".formatted(t.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)));
        case 'w' -> out.append(weekday);
        case 'W' -> out.append("%02d".formatted((t.getDayOfYear() + 6 - (weekday + 6) % 7) / 7));
        case 'y' -> out.append("%02d".formatted(Math.floorMod(t.getYear(), 100)));
        case 'Y' -> out.append(t.getYear());
        case 'z' -> out.append(offset < 0 ? '-' : '+').append("%04d".formatted(Math.abs(offset) / 3600 * 100 + Math.abs(offset) / 60 % 60));
        case 'Z' -> out.append(label == 0 ? "" : mem.string(label, 64));
        case '%' -> out.append('%');
        default -> throw new UnsupportedOperationException("ARM64 strftime %" + c);
      }
    }
    return out.toString();
  }

  /** Sleeps through Java's interrupts, which are not signals. False once the VM has closed. */
  private void sleep(long ns) {
    long end = System.nanoTime() + ns;
    boolean interrupted = false;
    try {
      for (long left; (left = end - System.nanoTime()) > 0;) {
        try { TimeUnit.NANOSECONDS.sleep(left); }
        catch (InterruptedException e) {
          interrupted = true;
          if (rt.vm.threads.closed) throw new java.util.concurrent.CancellationException("guest VM has closed");
        }
      }
    } finally { if (interrupted) Thread.currentThread().interrupt(); }
  }

  ArmImport bind(String name) {
    ArmMemory m = mem;
    return switch (name) {
      case "time" -> (cpu, s) -> {
        long now = Math.floorDiv(System.currentTimeMillis(), 1000);
        if (cpu.x[0] != 0) m.write(cpu.x[0], 8, now);
        return now;
      };
      case "gettimeofday" -> (cpu, s) -> {
        long now = System.currentTimeMillis();
        if (cpu.x[0] != 0) {
          m.write(cpu.x[0], 8, Math.floorDiv(now, 1000));
          m.write(cpu.x[0] + 8, 8, Math.floorMod(now, 1000) * 1000L);
        }
        if (cpu.x[1] != 0) m.write(cpu.x[1], 8, 0); // obsolete timezone, UTC
        return 0;
      };
      case "clock" -> (cpu, s) -> Stats.cpuMillis() * 1000;
      case "difftime" -> (cpu, s) -> ArmMath.result(cpu, cpu.x[0] - cpu.x[1], false);
      case "nanosleep" -> (cpu, s) -> {
        long ns = libc.looper.timespec(cpu.x[0]);
        if (ns < 0) { libc.errno(cpu, 22); return -1; }
        sleep(ns);
        return 0;
      };
      case "clock_nanosleep" -> (cpu, s) -> {
        long ns = libc.looper.timespec(cpu.x[2]);
        if (ns < 0) return 22;
        sleep((cpu.x[1] & 1) != 0 ? ns - ArmLooper.clock((int) cpu.x[0]) : ns);
        return 0;
      };
      case "usleep" -> (cpu, s) -> { sleep((cpu.x[0] & 0xffffffffL) * 1000); return 0; };
      case "sleep" -> (cpu, s) -> { sleep((cpu.x[0] & 0xffffffffL) * 1_000_000_000); return 0; };
      case "localtime", "gmtime", "localtime_r", "gmtime_r" -> (cpu, s) -> {
        // Each thread has room for one struct tm between its JNIEnv and ELF TLS metadata.
        long to = name.endsWith("_r") ? cpu.x[1] : cpu.tls + 160;
        try { return put(to, Instant.ofEpochSecond(m.read(cpu.x[0], 8)).atZone(name.startsWith("gmtime") ? ZoneId.of("UTC") : ZoneId.systemDefault())); }
        catch (DateTimeException e) { libc.errno(cpu, 75); return 0; }
      };
      case "mktime", "timelocal", "timegm" -> (cpu, s) -> {
        ZoneId zone = name.equals("timegm") ? ZoneId.of("UTC") : ZoneId.systemDefault();
        LocalDateTime local = get(cpu.x[0]);
        ZonedDateTime time = local.atZone(zone);
        int dst = field(cpu.x[0], 8);
        if (dst == 0) time = time.withLaterOffsetAtOverlap(); else if (dst > 0) time = time.withEarlierOffsetAtOverlap();
        put(cpu.x[0], time);
        return time.toEpochSecond();
      };
      case "strftime", "strftime_l" -> (cpu, s) -> {
        byte[] text = format(m.string(cpu.x[2], 4096), cpu.x[3]).getBytes(StandardCharsets.UTF_8);
        if (text.length >= cpu.x[1]) return 0;
        m.put(cpu.x[0], text);
        m.write(cpu.x[0] + text.length, 1, 0);
        return text.length;
      };
      case "asctime_r", "ctime_r" -> (cpu, s) -> {
        long tm = name.equals("ctime_r") ? put(cpu.tls + 160, Instant.ofEpochSecond(m.read(cpu.x[0], 8)).atZone(ZoneId.systemDefault())) : cpu.x[0];
        m.put(cpu.x[1], (format("%a %b %e %H:%M:%S %Y", tm) + "\n\0").getBytes(StandardCharsets.UTF_8));
        return cpu.x[1];
      };
      case "tzset" -> (cpu, s) -> 0; // the zone is read each time
      default -> null;
    };
  }
}
