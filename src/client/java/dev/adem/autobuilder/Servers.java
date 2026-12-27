package dev.adem.autobuilder;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.network.chat.Component;

/** Automatic building is up to the server's owner. Your own worlds are always fine, any other server is asked about once. */
final class Servers {
	private Servers() {}

	private static String address(Minecraft mc) {
		return mc.getCurrentServer() == null ? "this server" : mc.getCurrentServer().ip.toLowerCase(java.util.Locale.ROOT).trim();
	}

	/** Why the builder may not run here, or null. */
	static String refusal(Minecraft mc) {
		if (mc.hasSingleplayerServer()) return null;
		return AutoBuilder.CONFIG.allowedServers.contains(address(mc)) ? null : "Confirm first that you want to build on this server";
	}

	static boolean mustAsk(Minecraft mc) {
		return refusal(mc) != null;
	}

	static void ask(Minecraft mc, Runnable then) {
		String address = address(mc);
		mc.gui.setScreen(new ConfirmScreen(yes -> {
			mc.gui.setScreen(null);
			if (!yes) return;
			AutoBuilder.CONFIG.allowedServers.add(address);
			AutoBuilder.CONFIG.save();
			then.run();
		}, Component.literal("Auto build on " + address + "?"),
			Component.literal("Many servers ban automatic building, also as an accessibility aid, and you could lose your account there. The mod does not hide itself. Ask the staff first. Your answer is remembered for this server.")));
	}
}
