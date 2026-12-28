package dev.apksim.wearplugin;

import dev.apksim.plugin.ApksimPlugin;
import dev.apksim.plugin.PluginContext;
import dev.apksim.wearplugin.shared.EchoManager;

/** Brings the app a manager for the Wear SDK (scripts/wear-platform-check.sh). */
public final class EchoPlugin implements ApksimPlugin {
  @Override
  public void onInstall(PluginContext context) {
    context.addWearManager(EchoManager.class.getName(), EchoManager::new);
  }
}
