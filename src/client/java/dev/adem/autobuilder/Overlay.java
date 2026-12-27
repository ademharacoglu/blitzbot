package dev.adem.autobuilder;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/** Draws the plan, the route and the scaffolding in the world, and the status panel on the HUD. */
public final class Overlay {
	private Overlay() {}

	static final int TEXT = 0xFFFFFFFF;
	/** Set by the theme. BLUE is the deep shade under the accent. */
	static int ACCENT, MUTED, PANEL, TRACK, BLUE, BAD, GOOD;

	static int fade(int colour, int alpha) {
		return colour & 0xFFFFFF | alpha << 24;
	}

	private static final int GHOST_RANGE = 12, MAX_GHOSTS = 400;

	static void drawWorld(Minecraft mc, Bot bot) {
		Plan plan = bot.plan();
		if (plan == null || mc.level == null) return;
		Config cfg = AutoBuilder.CONFIG;
		boolean finished = bot.status() == Bot.Status.DONE;
		boolean boxes = cfg.showGhosts;
		if (boxes && !finished) Gizmos.cuboid(plan.box().inflate(0.02), GizmoStyle.stroke(0xC0FFFFFF, 2));
		if (boxes && !finished) ghosts(mc, plan);
		if (boxes) for (long k : bot.failed) Gizmos.cuboid(BlockPos.of(k), 0.02F, GizmoStyle.strokeAndFill(BAD, 2, fade(BAD, 0x40))).setAlwaysOnTop();
		if (!cfg.showPath || !bot.isRunning()) return;

		int n = 0;
		if (boxes) for (long k : bot.scaffolds) {
			if (++n > 300) break;
			Gizmos.cuboid(BlockPos.of(k), 0.01F, GizmoStyle.stroke(0xFF8638FF, 2));
		}
		List<PathFinder.Step> path = bot.path;
		Vec3 from = mc.player.position().add(0, 0.15, 0);
		for (int i = bot.step; i < path.size(); i++) {
			PathFinder.Step s = path.get(i);
			Vec3 to = Vec3.atBottomCenterOf(s.cell()).add(0, 0.15, 0);
			if (from.distanceToSqr(to) > 0.05) {
				if (i == path.size() - 1) Gizmos.arrow(from, to, ACCENT, 3).setAlwaysOnTop();
				else Gizmos.line(from, to, ACCENT, 3).setAlwaysOnTop();
			}
			from = to;
			if (!boxes) continue;
			if (s.place() != null && mc.level.getBlockState(s.place()).canBeReplaced()) Gizmos.cuboid(s.place(), -0.05F, GizmoStyle.strokeAndFill(ACCENT, 2, fade(ACCENT, 0x30)));
			for (BlockPos b : s.breaks()) if (!mc.level.getBlockState(b).isAir()) Gizmos.cuboid(b, 0.01F, GizmoStyle.stroke(BAD, 2));
		}
		BlockPos target = bot.workTarget();
		if (boxes && target != null) Gizmos.cuboid(target, 0.03F, GizmoStyle.strokeAndFill(ACCENT, 3, fade(ACCENT, 0x50))).setAlwaysOnTop();
	}

	/** Boxes in the colour of each block that is still to be placed near the player. */
	private record Ghost(BlockPos pos, GizmoStyle style) {}

	private static List<Ghost> ghosts = List.of();
	private static long ghostTime;
	private static Plan ghostPlan;
	private static BlockPos ghostMin;

	private static void ghosts(Minecraft mc, Plan plan) {
		long now = System.currentTimeMillis();
		if (plan != ghostPlan || plan.min != ghostMin || now - ghostTime > 200 || now < ghostTime) {
			ghostPlan = plan;
			ghostMin = plan.min;
			ghostTime = now;
			ghosts = findGhosts(mc, plan);
		}
		for (Ghost g : ghosts) Gizmos.cuboid(g.pos, -0.2F, g.style);
	}

	private static List<Ghost> findGhosts(Minecraft mc, Plan plan) {
		List<Ghost> out = new java.util.ArrayList<>();
		BlockPos c = mc.player.blockPosition();
		int y0 = Math.max(plan.min.getY(), c.getY() - GHOST_RANGE), y1 = Math.min(plan.max.getY(), c.getY() + GHOST_RANGE);
		int x0 = Math.max(plan.min.getX(), c.getX() - GHOST_RANGE), x1 = Math.min(plan.max.getX(), c.getX() + GHOST_RANGE);
		int z0 = Math.max(plan.min.getZ(), c.getZ() - GHOST_RANGE), z1 = Math.min(plan.max.getZ(), c.getZ() + GHOST_RANGE);
		BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
		for (int y = y0; y <= y1; y++) {
			for (int x = x0; x <= x1; x++) {
				for (int z = z0; z <= z1; z++) {
					BlockState t = plan.targets.get(BlockPos.asLong(x, y, z));
					if (t == null || t.isAir()) continue;
					p.set(x, y, z);
					if (!mc.level.getBlockState(p).canBeReplaced()) continue;
					int rgb = t.getMapColor(mc.level, p).col;
					if (rgb == 0) rgb = 0x9A9A9A;
					out.add(new Ghost(p.immutable(), GizmoStyle.strokeAndFill(0x90000000 | rgb, 1, 0x38000000 | rgb)));
					if (out.size() >= MAX_GHOSTS) return out;
				}
			}
		}
		return out;
	}

	static void drawHud(GuiGraphicsExtractor g, Bot bot) {
		Minecraft mc = Minecraft.getInstance();
		Config cfg = AutoBuilder.CONFIG;
		if (mc.gui.screen() instanceof BuilderScreen || !cfg.showHud) return;
		boolean idle = !bot.isRunning() && bot.status() != Bot.Status.PAUSED, offered = idle && AutoBuilder.placementWaiting();
		if (bot.plan() == null && !offered) return;
		Font font = mc.font;
		int w = 202;
		boolean ready = offered || bot.status() == Bot.Status.IDLE && bot.message().isEmpty(), small = cfg.hudCompact;
		List<net.minecraft.util.FormattedCharSequence> message = ready || bot.message().isEmpty() ? List.of() : font.split(net.minecraft.network.chat.Component.literal(bot.message()), w - 16);
		List<Map.Entry<Item, Integer>> missing = !ready && bot.status() == Bot.Status.WAITING ? sorted(bot.missing) : List.of();
		int rows = Math.min(5, missing.size()), extra = (message.isEmpty() ? 0 : message.size() * 10 + 2) + rows * 18;
		int h = ready ? small ? 20 : 44 : (small ? 28 : 70) + extra;
		float size = cfg.hudSize / 100F;
		int x = cfg.hudCorner % 2 == 0 ? 6 : g.guiWidth() - 6 - Math.round(w * size), y = cfg.hudCorner < 2 ? 6 : g.guiHeight() - 6 - Math.round(h * size);
		// In a small window the panel would lie on the hotbar and the hearts.
		if (cfg.hudCorner > 1 && g.guiWidth() / 2 - 92 < 12 + Math.round(w * size)) y -= 48;
		g.pose().pushMatrix();
		g.pose().translate(x, y);
		g.pose().scale(size, size);
		Flat.box(g, 0, 0, w, h, fade(PANEL, cfg.hudOpacity * 255 / 100));
		g.fill(0, 1, 2, h - 1, bot.status() == Bot.Status.WAITING || bot.status() == Bot.Status.PAUSED ? BAD : ACCENT);
		if (ready) {
			// A schematic is in place and nothing has started: say which keys lead on.
			String name = offered ? AutoBuilder.placementName() : bot.plan().schematic.name, state = offered ? "Open placement" : bot.total + " blocks    " + bot.timeLeft();
			int keys = small ? w - 9 - font.width(AutoBuilder.toggleKey.getTranslatedKeyMessage().getString()) - 11 - font.width("Start") : w;
			g.text(font, font.plainSubstrByWidth(name, small ? keys - 14 : w - 16), 9, 6, TEXT);
			if (small) Flat.key(g, font, AutoBuilder.toggleKey, "Start", keys, 4);
			else {
				g.text(font, state, 9, 17, ACCENT);
				int next = Flat.key(g, font, AutoBuilder.menuKey, "Open builder", 9, 28);
				Flat.key(g, font, AutoBuilder.toggleKey, "Start", next, 28);
			}
			g.pose().popMatrix();
			return;
		}
		String p = bot.percent() + "%", time = bot.timeLeft();
		String right = small ? time.isEmpty() ? p : time + "  " + p : p;
		g.text(font, font.plainSubstrByWidth(bot.plan().schematic.name, w - 24 - font.width(right)), 9, 6, TEXT);
		g.text(font, right, w - 7 - font.width(right), 6, bot.status() == Bot.Status.DONE ? GOOD : ACCENT);
		bar(g, 9, 18, w - 16, bot);
		int ty = 28;
		if (!small) {
			g.text(font, font.plainSubstrByWidth(statusLine(bot), w - 22 - font.width(time)), 9, 28, TEXT);
			g.text(font, time, w - 7 - font.width(time), 28, ACCENT);
			String boxes = bot.containerProgress();
			g.text(font, font.plainSubstrByWidth(bot.done + "/" + bot.total + " blocks", w - font.width(boxes) - 22), 9, 40, MUTED);
			g.text(font, boxes, w - 7 - font.width(boxes), 40, MUTED);
			ty = 54;
		}
		for (var line : message) {
			g.text(font, line, 9, ty, TEXT);
			ty += 10;
		}
		if (!message.isEmpty()) ty += 2;
		for (int i = 0; i < rows; i++, ty += 18) row(g, font, missing.get(i), 9, ty, w - 16, 0);
		if (!small) {
			int next = Flat.key(g, font, AutoBuilder.menuKey, "Builder", 9, ty);
			if (bot.isRunning()) Flat.key(g, font, AutoBuilder.pauseKey, "Pause", next, ty);
			else if (bot.status() == Bot.Status.PAUSED) Flat.key(g, font, AutoBuilder.pauseKey, "Continue", next, ty);
		}
		g.pose().popMatrix();
	}

	static void bar(GuiGraphicsExtractor g, int x, int y, int w, Bot bot) {
		int end = x + w * bot.percent() / 100;
		g.fill(x, y, x + w, y + 5, TRACK);
		if (end > x) {
			g.fill(x, y, end, y + 5, bot.status() == Bot.Status.DONE ? GOOD : ACCENT);
			g.fill(x, y + 4, end, y + 5, BLUE);
		}
		for (int i = 1; i < 10; i++) {
			int dx = x + w * i / 10;
			g.fill(dx, y, dx + 1, y + 5, Flat.DARK);
		}
	}

	static void row(GuiGraphicsExtractor g, Font font, Map.Entry<Item, Integer> e, int x, int y, int w, int have) {
		ItemStack stack = new ItemStack(e.getKey());
		g.item(stack, x, y);
		String count = have > 0 ? have + " / " + e.getValue() : String.valueOf(e.getValue());
		g.text(font, font.plainSubstrByWidth(stack.getHoverName().getString(), w - 26 - font.width(count)), x + 20, y + 4, TEXT);
		g.text(font, count, x + w - font.width(count), y + 4, have >= e.getValue() ? GOOD : BAD);
	}

	static List<Map.Entry<Item, Integer>> sorted(Map<Item, Integer> items) {
		return items.entrySet().stream().sorted(Map.Entry.<Item, Integer>comparingByValue(Comparator.reverseOrder())).toList();
	}

	static String statusLine(Bot bot) {
		return switch (bot.status()) {
			case IDLE -> "Ready";
			case RUNNING -> bot.activity();
			case WAITING -> "Waiting for items";
			case PAUSED -> "Paused";
			case DONE -> "Build complete";
		};
	}
}
