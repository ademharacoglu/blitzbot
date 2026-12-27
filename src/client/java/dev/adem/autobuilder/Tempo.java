package dev.adem.autobuilder;

import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;

/**
 * The game places at most one block per tick. For more than 20 a second the whole single player world runs faster while it builds,
 * as with /tick rate, and goes back to its own speed whenever the builder stands still. Never on servers and never with guests in the world.
 */
public final class Tempo {
	static final int NORMAL = 20, MOST = 100;
	private static IntegratedServer world;
	private static float before = NORMAL, rate = NORMAL;
	private static int wait;

	private Tempo() {}

	private static boolean mine(Minecraft mc) {
		IntegratedServer s = mc.getSingleplayerServer();
		return s != null && !s.isPublished();
	}

	/** Blocks a second that are possible here with this setting. */
	static int limit(Minecraft mc, Config cfg) {
		return mine(mc) ? cfg.blocksPerSecond : Math.min(NORMAL, cfg.blocksPerSecond);
	}

	/** Ticks from one block to the next. */
	static double gap(Config cfg) {
		return (double) NORMAL / Math.min(NORMAL, cfg.blocksPerSecond);
	}

	/** Ticks per second right now, also for the client: it does not follow a faster world by itself. */
	public static float rate() {
		return rate;
	}

	/** Once per client tick. */
	static void follow(Minecraft mc, boolean building) {
		IntegratedServer s = mc.getSingleplayerServer();
		if (world != null && world != s) {
			// Left that world. Its speed is not saved with it.
			world = null;
			rate = NORMAL;
		}
		float want = building && mine(mc) ? Math.max(NORMAL, AutoBuilder.CONFIG.blocksPerSecond) : NORMAL;
		if (want <= NORMAL) {
			if (world != null) set(world, before);
			world = null;
			rate = NORMAL;
			return;
		}
		if (world == null) {
			world = s;
			before = s.tickRateManager().tickrate();
			wait = 0;
		}
		if (--wait > 0) return;
		wait = 20;
		// A world that cannot keep up would only fall behind the player. It gets as fast as it can go, with some room left.
		double each = s.getAverageTickTimeNanos() / 1e6;
		float most = each <= 0 ? want : (float) (800 / each);
		float next = Math.clamp(Math.min(want, most), NORMAL, MOST);
		if (Math.abs(next - rate) < 3 && next != want) return;
		if (next == rate) return;
		rate = next;
		set(s, next);
	}

	private static void set(IntegratedServer s, float to) {
		s.execute(() -> s.tickRateManager().setTickRate(to));
	}
}
