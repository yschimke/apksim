package dev.apksim;

import java.util.regex.Pattern;

/**
 * Which answers of the control channel say that the command failed, for `checked COMMAND` (Control). A new failure
 * starts with `error: ` or `usage: ` and needs nothing here. The older ones have wordings of their own, which scripts
 * match, so they keep them and are listed per command.
 */
final class Answers {
  private static final Pattern FAILED = Pattern.compile("(error|usage|unknown command|unknown key): .*", Pattern.DOTALL);

  private Answers() {}

  static boolean failed(String[] a, String answer) {
    String sub = a.length > 1 ? a[1] : "";
    // The clipboard's text is the app's, whatever it says. A read that threw is known by Pending.fail.
    if (a[0].equals("clipboard") && !sub.equals("set")) return false;
    if (FAILED.matcher(answer).matches()) return true;
    return switch (a[0]) {
      case "tap-text" -> answer.startsWith("not found: ");
      case "open" -> answer.startsWith("no activity in ");
      case "home", "lock" -> answer.equals("no activity");
      case "window", "zoom" -> answer.equals("no window");
      case "record" -> !answer.startsWith("recording to ") && !answer.startsWith("saved ");
      case "reveal" -> !answer.equals("ok");
      case "push" -> !answer.startsWith("pushed through ");
      case "pick" -> !answer.startsWith("picked ") && !(sub.equals("cancel") && answer.equals("cancelled"));
      case "biometrics" -> answer.equals("no biometric prompt is showing");
      case "permission" -> answer.equals("no permission request is waiting");
      case "notifications" -> switch (sub) {
        case "open", "action", "dismiss" -> !answer.equals("ok") && !answer.startsWith("opened: ");
        default -> false;
      };
      case "jobs" -> sub.equals("run") && !answer.startsWith("ran job ");
      case "location" -> answer.startsWith("cannot read ") || answer.startsWith("a route needs ");
      case "system" -> answer.startsWith("no ");
      case "selftest" -> answer.startsWith("fail: ");
      default -> false;
    };
  }
}
