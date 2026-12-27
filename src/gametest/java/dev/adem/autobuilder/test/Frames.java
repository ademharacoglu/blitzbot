package dev.adem.autobuilder.test;

import java.util.HashMap;
import java.util.Map;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.resources.Identifier;
import org.slf4j.LoggerFactory;

/** Watches the time between frames and, when one is late, tells what the game was doing meanwhile. */
final class Frames {
	private static final int LATE = Integer.parseInt(System.getenv().getOrDefault("AB_LATE", "35"));
	private static volatile long last = System.nanoTime();
	private static final Map<String, Integer> seen = new HashMap<>();
	private static final Map<String, long[]> total = new HashMap<>();
	private static final int[] frames = new int[5];
	private static double worst;

	static void watch() {
		Thread game = Thread.currentThread();
		HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("blitzbot", "lag"), (g, d) -> frame());
		Thread t = new Thread(() -> {
			while (true) {
				try {
					Thread.sleep(2);
				} catch (InterruptedException e) {
					return;
				}
				if (System.nanoTime() - last < 12_000_000) continue;
				Thread bot = null;
				for (Thread x : Thread.getAllStackTraces().keySet()) if (x.getName().equals("Builder")) bot = x;
				StackTraceElement[] a = game.getStackTrace();
				boolean waits = false;
				for (StackTraceElement e : a) if (e.getClassName().endsWith(".Turns")) waits = true;
				String s = waits && bot != null ? "BOT " + digest(bot.getStackTrace()) : "GAME " + digest(a);
				synchronized (seen) {
					seen.merge(s, 1, Integer::sum);
				}
			}
		}, "Lag watch");
		t.setDaemon(true);
		t.start();
	}

	private static String digest(StackTraceElement[] st) {
		StringBuilder b = new StringBuilder();
		int n = 0;
		if (st.length > 0) b.append(st[0].getClassName().replaceAll(".*\\.", "")).append('.').append(st[0].getMethodName());
		for (StackTraceElement e : st) {
			if (!e.getClassName().startsWith("dev.adem") || e.getClassName().endsWith(".Turns") || e.getClassName().endsWith(".Frames")) continue;
			b.append(" < ").append(e.getClassName().replaceAll(".*\\.", "")).append('.').append(e.getMethodName()).append(':').append(e.getLineNumber());
			if (++n == 5) break;
		}
		if (n == 0) for (int i = 1; i < st.length && n < 9; i++) if (st[i].getClassName().startsWith("net.minecraft") || st[i].getClassName().startsWith("com.mojang")) {
			b.append(" < ").append(st[i].getClassName().replaceAll(".*\\.", "")).append('.').append(st[i].getMethodName());
			n++;
		}
		return b.toString();
	}

	private static void frame() {
		long now = System.nanoTime();
		double ms = (now - last) / 1e6;
		last = now;
		frames[ms < 20 ? 0 : ms < 35 ? 1 : ms < 50 ? 2 : ms < 100 ? 3 : 4]++;
		worst = Math.max(worst, ms);
		synchronized (seen) {
			if (ms > LATE) seen.forEach((k, v) -> {
				long[] t = total.computeIfAbsent(k, x -> new long[2]);
				t[0] += v;
				t[1]++;
			});
			seen.clear();
		}
	}

	static void report(String name) {
		synchronized (seen) {
			var log = LoggerFactory.getLogger("blitzbot");
			log.info("LAG {} frames under 20 ms {}, under 35 {}, under 50 {}, under 100 {}, longer {}, worst {}", name, frames[0], frames[1], frames[2], frames[3], frames[4], Math.round(worst));
			total.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0])).limit(25).forEach(e -> log.info("LAGAT {} in {} late frames: {}", e.getValue()[0], e.getValue()[1], e.getKey()));
			total.clear();
			java.util.Arrays.fill(frames, 0);
			worst = 0;
		}
	}
}
