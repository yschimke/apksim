package dev.apksim.art;

/** The simulated phone has no subscription. Check permissions on every query, including
 * on a previously acquired manager. No getter may grant another thread temporary access. */
final class Telephony {
  static final String PHONE = "Landroid/telephony/TelephonyManager;", TELECOM = "Landroid/telecom/TelecomManager;";
  private static final String STATE = "READ_PHONE_STATE";
  private static boolean holds(Vm vm, String permission) {
    return vm.framework.context.permission("android.permission." + permission) == 0;
  }

  private static void need(Vm vm, String permission) {
    if (!holds(vm, permission)) throw new Vm.Thrown(new SecurityException("requires android.permission." + permission));
  }

  static Object call(Vm vm, String owner, String key) {
    int target = vm.framework.targetSdk();
    if (owner.equals(TELECOM)) {
      if (key.equals("getPhoneAccount(Landroid/telecom/PhoneAccountHandle;)Landroid/telecom/PhoneAccount;")) {
        if (target >= 31) need(vm, "READ_PHONE_NUMBERS");
        return null; // no registered accounts
      }
      if (key.equals("getOwnSelfManagedPhoneAccounts()Ljava/util/List;")) need(vm, "MANAGE_OWN_CALLS");
      return Platform.MISSING;
    }
    switch (key) {
      case "getServiceState()Landroid/telephony/ServiceState;", "getServiceState(I)Landroid/telephony/ServiceState;" -> {
        need(vm, STATE);
        return vm.construct("Landroid/telephony/ServiceState;");
      }
      case "getSignalStrength()Landroid/telephony/SignalStrength;" -> {
        return vm.construct("Landroid/telephony/SignalStrength;");
      }
      case "getNetworkType()I", "getDataNetworkType()I", "getVoiceNetworkType()I" -> {
        if ((!key.equals("getNetworkType()I") || target >= 30) && !holds(vm, "READ_BASIC_PHONE_STATE")) need(vm, STATE);
        return 0; // NETWORK_TYPE_UNKNOWN
      }
      case "getCallState()I", "getCallStateForSubscription()I" -> {
        if (target >= 31) need(vm, STATE);
        return 0; // CALL_STATE_IDLE
      }
      case "getLine1Number()Ljava/lang/String;" -> {
        if (!holds(vm, "READ_SMS") && !(target < 30 && holds(vm, STATE))) need(vm, "READ_PHONE_NUMBERS");
        return null;
      }
      case "getAllCellInfo()Ljava/util/List;" -> {
        need(vm, "ACCESS_FINE_LOCATION");
        return new java.util.ArrayList<>();
      }
      case "getMeid()Ljava/lang/String;", "getMeid(I)Ljava/lang/String;" -> { return null; }
      default -> { return Platform.MISSING; }
    }
  }
}
