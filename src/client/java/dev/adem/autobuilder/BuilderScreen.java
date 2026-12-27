package dev.adem.autobuilder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;

/** Everything the builder can do: the build itself, its materials, the schematics and the options. Docked to one side, so the build stays in view. */
public class BuilderScreen extends Screen {
	private enum Page { BUILD, MATERIALS, SCHEMATICS, OPTIONS, LOOK, FLOOR }

	private static final int GAP = 4, PAD = 12;
	private static Page page = Page.BUILD;
	private static Path chosen;
	private final Path folder;
	private String error = "";
	private boolean checkedPlacement;
	private FileList files;
	private Materials materials;
	private Floors floors;
	private static String search = "";
	/** The window, the rail with the pages, and the area right of it. */
	private int wx, wy, ww, wh, rail, cx, cy, cw, bottom;

	public BuilderScreen() {
		super(Component.literal("Blitzbot"));
		folder = LitematicaBridge.schematicsFolder();
		if (!AutoBuilder.enabled(net.minecraft.client.Minecraft.getInstance())) page = Page.OPTIONS;
		else if (page == Page.FLOOR) page = Page.BUILD;
		Sounds.menu(true);
	}

	private Bot bot() {
		return AutoBuilder.BOT;
	}

	@Override
	protected void init() {
		if (AutoBuilder.enabled(minecraft) && !checkedPlacement && AutoBuilder.placementWaiting() && !bot().isRunning() && bot().status() != Bot.Status.PAUSED) {
			checkedPlacement = true;
			page = Page.BUILD;
			try {
				AutoBuilder.adopt(minecraft);
				chosen = null;
			} catch (IOException | RuntimeException e) {
				failed(e);
			}
		}
		ww = Math.min(width - 16, 408);
		wh = Math.min(height - 16, 232);
		wx = AutoBuilder.CONFIG.menuRight ? width - ww - 8 : 8;
		wy = (height - wh) / 2;
		rail = ww < 360 ? 32 : 94;
		cx = wx + rail + PAD;
		cy = wy + PAD;
		cw = ww - rail - 2 * PAD;
		bottom = wy + wh - PAD - 22;
		files = null;
		materials = null;
		floors = null;
		tab(Page.BUILD, "Build", Items.PRISMARINE_BRICKS, 0);
		tab(Page.MATERIALS, "Materials", Items.ENDER_CHEST, 1);
		tab(Page.SCHEMATICS, "Schematics", Items.PAPER, 2);
		tab(Page.OPTIONS, "Options", Items.RECOVERY_COMPASS, 3);
		tab(Page.LOOK, "Look", Items.PAINTING, 4);
		switch (page) {
			case BUILD -> build();
			case MATERIALS -> {
				if (bot().plan() != null) materials = addRenderableWidget(new Materials(cw, wy + wh - PAD - cy - 28, cy + 28));
			}
			case SCHEMATICS -> schematics();
			case OPTIONS -> options();
			case LOOK -> look();
			case FLOOR -> floor();
		}
	}

	private void tab(Page p, String name, Item icon, int i) {
		addRenderableWidget(new Flat(Flat.Look.TAB, name, wx + 4, wy + 26 + i * 25, rail - 8, 24, rail < 40 ? name : null, () -> show(p)).icon(icon).on(page == p || p == Page.BUILD && page == Page.FLOOR));
	}

	private void show(Page p) {
		page = p;
		error = "";
		rebuildWidgets();
	}

	private Flat add(Flat.Look look, String text, int x, int y, int w, int h, String help, Runnable run) {
		return addRenderableWidget(new Flat(look, text, x, y, w, h, help, run));
	}

	private void build() {
		Plan plan = bot().plan();
		if (plan == null) {
			add(Flat.Look.MAIN, "Choose a schematic", cx, bottom, cw, 22, null, () -> show(Page.SCHEMATICS));
			return;
		}
		addRenderableWidget(new Slide("Speed", cx, bottom - 30, cw, AutoBuilder.CONFIG.blocksPerSecond, Slide.speedAt(AutoBuilder.CONFIG.blocksPerSecond), Slide::speed, Slide::speedText, v -> AutoBuilder.CONFIG.blocksPerSecond = v,
			"Blocks a second. Up to 20 the game runs as always. Above that the whole single player world runs faster while it builds, as fast as your PC keeps up. Servers stay at 20."));
		Bot.Status status = bot().status();
		if (status == Bot.Status.IDLE) {
			int bw = (cw - GAP * 5) / 6, y = cy + 86;
			// Seen from the player. What is left and what is north nobody has to work out.
			net.minecraft.core.Direction ahead = minecraft.player.getDirection();
			String[] names = {"Left", "Right", "Forward", "Back", "Down", "Up"};
			net.minecraft.core.Direction[] ways = {ahead.getCounterClockWise(), ahead.getClockWise(), ahead, ahead.getOpposite(), net.minecraft.core.Direction.DOWN, net.minecraft.core.Direction.UP};
			for (int i = 0; i < 6; i++) {
				var way = ways[i];
				add(Flat.Look.PLAIN, names[i], cx + i * (bw + GAP), y, bw, 17, "1 block " + way.getName() + ". Hold Shift for 10.",
					() -> edit(() -> plan.anchor = plan.anchor.relative(way, minecraft.hasShiftDown() ? 10 : 1)));
			}
			int tw = (cw - GAP * 2) / 3;
			y += 20;
			add(Flat.Look.PLAIN, "Move to me", cx, y, tw, 17, "Put the lowest corner where you stand.", () -> edit(() ->
				plan.anchor = plan.anchor.offset(minecraft.player.blockPosition().subtract(plan.base))));
			add(Flat.Look.PLAIN, "Rotate", cx + tw + GAP, y, tw, 17, "Turn by 90 degrees.", () -> {
				Sounds.turn();
				edit(() -> plan.rotation = plan.rotation.getRotated(Rotation.CLOCKWISE_90));
			});
			add(Flat.Look.PLAIN, "Mirror", cx + 2 * (tw + GAP), y, tw, 17, "Off, left to right, front to back.", () -> {
				Sounds.turn();
				edit(() -> plan.mirror = Mirror.values()[(plan.mirror.ordinal() + 1) % Mirror.values().length]);
			});
			y += 20;
			Config c = AutoBuilder.CONFIG;
			add(Flat.Look.SWITCH, "Platform", cx, y, 80, 17, "Lays a floor right under the build first. On solid ground the build moves up by 1 to make room. Moved back down, the floor replaces the ground, which takes much longer.",
				() -> platform(plan)).on(c.platform);
			if (c.platform) {
				Item block = Plan.platformBlock(c).asItem();
				add(Flat.Look.PLAIN, new net.minecraft.world.item.ItemStack(block).getHoverName().getString(), cx + 88, y, cw - 88 - 62 - GAP, 17, "Choose the block.", () -> show(Page.FLOOR)).icon(block);
				add(Flat.Look.PLAIN, "Edge " + c.platformMargin, cx + cw - 62, y, 62, 17, "How many blocks it sticks out on every side.",
					() -> refloor(() -> c.platformMargin = switch (c.platformMargin) { case 0 -> 1; case 1 -> 2; case 2 -> 3; case 3 -> 5; case 5 -> 8; default -> 0; }));
			}
		}
		String label = switch (status) {
			case RUNNING -> "Pause";
			case WAITING -> "Skip missing items";
			case PAUSED -> "Continue";
			case DONE -> "Check and repair";
			case IDLE -> "Start building";
		};
		String other = switch (status) {
			case WAITING -> "Pause";
			case PAUSED -> "End build";
			case DONE -> "Move build";
			default -> null;
		};
		int side = other == null ? 0 : 84;
		if (AutoBuilder.enabled(minecraft)) add(Flat.Look.MAIN, label, cx, bottom, cw - (side == 0 ? 0 : side + GAP), 22, null, this::go);
		else add(Flat.Look.PLAIN, "Off - open Options", cx, bottom, cw - (side == 0 ? 0 : side + GAP), 22, null, () -> show(Page.OPTIONS));
		if (other != null) add(Flat.Look.PLAIN, other, cx + cw - side, bottom, side, 22,
			status == Bot.Status.WAITING ? null : "Back to the start of this build. Scaffolding that still stands is no longer known to the builder.", () -> {
				if (status == Bot.Status.WAITING) bot().stop();
				else bot().planMoved();
				rebuildWidgets();
			});
	}

	/** A slider with its name and value above it. Every change counts at once, also during a build. */
	private static final class Slide extends AbstractSliderButton {
		private final String name;
		private final java.util.function.DoubleToIntFunction at;
		private final java.util.function.IntFunction<String> text;
		private final java.util.function.IntConsumer set;
		private int now;

		Slide(String name, int x, int y, int w, int now, double value, java.util.function.DoubleToIntFunction at, java.util.function.IntFunction<String> text, java.util.function.IntConsumer set, String help) {
			super(x, y, w, 24, Component.empty(), value);
			this.name = name;
			this.now = now;
			this.at = at;
			this.text = text;
			this.set = set;
			if (help != null) setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(help)));
			updateMessage();
		}

		/** From least to most in steps, in percent. */
		static Slide percent(String name, int x, int y, int w, int now, int least, int most, int step, java.util.function.IntConsumer set) {
			return new Slide(name, x, y, w, now, (now - least) / (double) (most - least), v -> least + step * (int) Math.round(v * (most - least) / step), v -> v + "%", set, null);
		}

		/** The left half is 1 to 20, the right half 20 to 100. */
		static int speed(double v) {
			return v <= 0.5 ? 1 + (int) Math.round(v * 38) : 5 * (int) Math.round((20 + (v - 0.5) * 160) / 5);
		}

		static double speedAt(int speed) {
			return speed <= Tempo.NORMAL ? (speed - 1) / 38.0 : 0.5 + (speed - Tempo.NORMAL) / 160.0;
		}

		static String speedText(int v) {
			var mc = net.minecraft.client.Minecraft.getInstance();
			int real = Tempo.limit(mc, AutoBuilder.CONFIG);
			if (real < v) return v + " blocks/s (here " + real + ")";
			return v + " blocks/s" + (v > Tempo.NORMAL ? ", world x" + String.format(java.util.Locale.ROOT, v % 20 == 0 ? "%.0f" : "%.2f", v / 20.0).replaceFirst("(\\.\\d)0$", "$1") : "");
		}

		@Override
		protected void updateMessage() {
			setMessage(Component.literal(name + " " + text.apply(now)));
		}

		@Override
		protected void applyValue() {
			int to = at.applyAsInt(value);
			if (to == now) return;
			now = to;
			set.accept(to);
			Sounds.slide(value);
			AutoBuilder.CONFIG.save();
		}

		@Override
		public void extractWidgetRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
			var font = net.minecraft.client.Minecraft.getInstance().font;
			String much = text.apply(now);
			int x = getX(), y = getY(), w = getWidth(), to = x + (int) (value * (w - 8));
			g.text(font, name, x, y + 1, Overlay.TEXT);
			g.text(font, much, x + w - font.width(much), y + 1, Overlay.ACCENT);
			g.fill(x, y + 16, x + w, y + 20, Overlay.TRACK);
			g.fill(x, y + 16, to + 4, y + 20, Overlay.ACCENT);
			for (int i = 1; i < 4; i++) {
				int mark = x + (w - 8) * i / 4 + 4;
				g.fill(mark, y + 16, mark + 1, y + 20, Flat.DARK);
			}
			Flat.box(g, to, y + 12, 8, 12, isHoveredOrFocused() ? Overlay.GOOD : Overlay.TEXT);
			g.fill(to + 3, y + 15, to + 5, y + 21, Overlay.BLUE);
			handleCursor(g);
		}
	}

	private void go() {
		Plan plan = bot().plan();
		boolean starting = !bot().isRunning();
		if (starting && Servers.mustAsk(minecraft)) {
			Servers.ask(minecraft, () -> {
				remember(plan);
				bot().start();
			});
			return;
		}
		if (starting) remember(plan);
		bot().toggle();
		if (!bot().isRunning() && starting) error = bot().message();
		if (bot().isRunning() && starting) onClose();
		else rebuildWidgets();
	}

	private void schematics() {
		Config c = AutoBuilder.CONFIG;
		boolean last = !c.lastFile.isEmpty() && Files.exists(Path.of(c.lastFile));
		boolean free = !bot().isRunning();
		files = addRenderableWidget(new FileList(cw, bottom - cy - 16 - GAP, cy + 16));
		int tw = (cw - GAP * 2) / 3;
		add(Flat.Look.PLAIN, "Open folder", cx, bottom, tw, 22, "The same folder Litematica uses. You can also drop .litematic files onto this window.", () -> {
			try {
				Files.createDirectories(folder);
				com.mojang.blaze3d.Blaze3D.openPath(folder);
			} catch (IOException e) {
				error = "Could not open " + folder;
			}
		});
		add(Flat.Look.PLAIN, "Litematica", cx + tw + GAP, bottom, tw, 22, LitematicaBridge.installed() ? "Use the placement selected in Litematica, at the same spot. With Follow Litematica on this happens by itself." : "Litematica is not installed.",
			() -> load(null, () -> LitematicaBridge.selectedPlacement(AutoBuilder.blocks(minecraft)))).enabled(free && LitematicaBridge.installed());
		add(Flat.Look.PLAIN, "Last build", cx + 2 * (tw + GAP), bottom, tw, 22, last ? "Continue " + Path.of(c.lastFile).getFileName() + " where it was." : "Nothing built yet.", () -> load(Path.of(c.lastFile), () -> {
			return new Plan(Schematic.load(Path.of(c.lastFile), AutoBuilder.blocks(minecraft)), new BlockPos(c.lastX, c.lastY, c.lastZ), c.lastRotation, c.lastMirror, false);
		})).enabled(free && last);
	}

	private record Toggle(String name, String help, boolean on, java.util.function.Consumer<Boolean> set) {}

	private void options() {
		Config c = AutoBuilder.CONFIG;
		boolean on = AutoBuilder.enabled(minecraft);
		add(Flat.Look.SWITCH, "Blitzbot " + (on ? "ON" : "OFF"), cx, cy, cw, 18,
			minecraft.hasSingleplayerServer() ? "Off stops automation and hides overlays. Press J to return."
				: "Off on every new server connection. Only enable where allowed.",
			() -> {
				AutoBuilder.setEnabled(minecraft, !on);
				rebuildWidgets();
			}).on(on);
		cy += 22;
		List<Toggle> work = List.of(
			new Toggle("Replace errors", "Mines blocks that are in the way of a schematic block.", c.replaceWrong, v -> c.replaceWrong = v),
			new Toggle("Clear whole area", "Also mines blocks where the schematic has air.", c.clearArea, v -> c.clearArea = v),
			new Toggle("Fill containers", "Puts the schematic's items into hoppers, crafters, droppers and chests.", c.fillContainers, v -> c.fillContainers = v),
			new Toggle("Clear scaffolds", "Mines the builder's own helper blocks at the end.", c.cleanScaffold, v -> c.cleanScaffold = v),
			new Toggle("Statue Mode", "Helper blocks that end up shut in by the build stay there. Faster for statues and anything else nobody looks into.", c.statueMode, v -> c.statueMode = v));
		List<Toggle> more = List.of(
			new Toggle("Follow Litematica", "Takes over a placement as soon as you make or move it in Litematica, with the stick or its menu.", c.followLitematica, v -> c.followLitematica = v),
			new Toggle("Turn my view", "The camera follows the block being worked on.", c.followCamera, v -> { c.followCamera = v; if (!v) c.lookAtBlocks = false; }),
			new Toggle("Aim every click", "Turns to each block before it clicks, like by hand. Slower.", c.lookAtBlocks, v -> {
				c.lookAtBlocks = v;
				c.followCamera |= v;
			}),
			new Toggle("Fight monsters", "Hits monsters that come within reach. Never players, animals or named mobs.", c.defend, v -> c.defend = v),
			new Toggle("Place in mid-air", "Places floating blocks directly. Off: only against another block, like by hand.", c.airPlace, v -> c.airPlace = v));
		int half = (cw - 16) / 2;
		toggles(work, cx, half);
		toggles(more, cx + half + 16, half);
		int y = cy + 14 + 5 * 18 + 10, label = Math.min(92, cw / 3), left = cw - label;
		String iceHelp = "Use regular ice in survival. The builder mines it without Silk Touch. Bring buckets for waterlogging and unsupported sources.";
		int option = (left - GAP) / 2;
		add(Flat.Look.CHOICE, "Buckets", cx + label, y + 23, option, 18, "Use water buckets and refill them.", () -> set(() -> c.useIce = false)).on(!c.useIce);
		add(Flat.Look.CHOICE, "Prefer ice", cx + label + option + GAP, y + 23, option, 18, iceHelp, () -> set(() -> c.useIce = true)).on(c.useIce);
		String[] digs = {"Off", "Pickaxe", "3x3"};
		String[] help = {"Builds where the schematic is.", "Digs an open room for the build first, its ceiling at y = -10.", "The same with the amethyst pickaxe that breaks 3x3. Carry a normal pickaxe too."};
		int w = (left - 2 * GAP) / 3;
		for (int i = 0; i < 3; i++) {
			int d = i;
			add(Flat.Look.CHOICE, digs[i], cx + label + i * (w + GAP), y, w, 18, help[i], () -> set(() -> c.dig = d)).on(c.dig == d);
		}
	}

	/** Colours, the status panel, what is drawn in the world and the sounds. */
	private void look() {
		Config c = AutoBuilder.CONFIG;
		int half = (cw - 16) / 2, right = cx + half + 16, y = cy + 14;
		toggles(List.of(
			new Toggle("Status panel", "The progress in a corner of the screen.", c.showHud, v -> c.showHud = v),
			new Toggle("Compact panel", "Only name, progress and messages.", c.hudCompact, v -> c.hudCompact = v),
			new Toggle("Menu on the right", "This window sits on the other side of the screen.", c.menuRight, v -> c.menuRight = v),
			new Toggle("Block outlines", "All boxes around blocks. Off: only the build and the route. Key: " + AutoBuilder.boxesKey.getTranslatedKeyMessage().getString(), c.showGhosts, v -> c.showGhosts = v),
			new Toggle("Route", "The line and arrow to where it walks next.", c.showPath, v -> c.showPath = v),
			new Toggle("Sounds", "Menu, start, pause, layers, filled containers, missing items and the end.", c.sounds, v -> c.sounds = v)), cx, half);
		addRenderableWidget(Slide.percent("Panel size", right, y, half, c.hudSize, 50, 150, 5, v -> c.hudSize = v));
		addRenderableWidget(Slide.percent("Panel opacity", right, y + 36, half, c.hudOpacity, 0, 100, 5, v -> c.hudOpacity = v));
		addRenderableWidget(Slide.percent("Volume", right, y + 72, half, c.volume, 0, 100, 5, v -> c.volume = v));
		y += 6 * 18 + 10;
		int label = Math.min(92, cw / 3), w = (cw - label - 3 * GAP) / 4;
		String[] corners = {"Top left", "Top right", "Bottom left", "Bottom right"};
		for (int i = 0; i < 4; i++) {
			int d = i;
			add(Flat.Look.CHOICE, corners[i], cx + label + i * (w + GAP), y, w, 18, corners[i], () -> set(() -> c.hudCorner = d)).corner(d).on(c.hudCorner == d);
		}
		Theme[] all = Theme.values();
		int tw = (cw - (all.length - 1) * GAP) / all.length;
		for (int i = 0; i < all.length; i++) {
			Theme one = all[i];
			add(Flat.Look.CHOICE, one.title, cx + i * (tw + GAP), y + 36, tw, 18, null, () -> set(() -> {
				c.theme = one;
				one.apply();
			})).on(c.theme == one);
		}
	}

	/** The block for the platform: what is carried first, then everything that makes a floor. */
	private void floor() {
		add(Flat.Look.PLAIN, "Back", cx + cw - 50, cy - 3, 50, 17, null, () -> show(Page.BUILD));
		var box = addRenderableWidget(new net.minecraft.client.gui.components.EditBox(font, cx + 6, cy + 21, cw - 12, 12, Component.literal("Search")));
		box.setBordered(false);
		box.setHint(Component.literal("Search"));
		box.setValue(search);
		floors = addRenderableWidget(new Floors(cw, wy + wh - PAD - cy - 38, cy + 38));
		box.setResponder(s -> {
			search = s;
			floors.fill();
		});
	}

	/** The plan that went up by one for its platform. */
	private static Plan raised;

	private void platform(Plan plan) {
		Config c = AutoBuilder.CONFIG;
		int up = 0;
		if (c.platform) up = raised == plan ? -1 : 0;
		else {
			// Digging out the ground takes ten times as long as laying a floor on it.
			int solid = 0, all = 0;
			for (BlockPos p : BlockPos.betweenClosed(plan.base.below(), new BlockPos(plan.max.getX(), plan.base.getY() - 1, plan.max.getZ()))) {
				all++;
				if (!minecraft.level.getBlockState(p).canBeReplaced()) solid++;
			}
			if (solid * 2 > all) up = 1;
		}
		c.platform = !c.platform;
		c.save();
		int by = up;
		if (by != 0) edit(() -> plan.anchor = plan.anchor.above(by));
		boolean moved = by != 0 && error.isEmpty();
		raised = moved && by == 1 ? plan : null;
		if (!moved) refloor(() -> {});
	}

	/** Changes the platform. A build that is under way keeps the one it has. */
	private void refloor(Runnable change) {
		change.run();
		AutoBuilder.CONFIG.save();
		if (bot().plan() != null && (bot().status() == Bot.Status.IDLE || bot().status() == Bot.Status.DONE)) bot().planMoved();
		rebuildWidgets();
	}

	private void toggles(List<Toggle> list, int x, int w) {
		int y = cy + 14;
		for (Toggle t : list) {
			add(Flat.Look.SWITCH, t.name, x, y, w, 17, t.help, () -> set(() -> t.set.accept(!t.on))).on(t.on);
			y += 18;
		}
	}

	private void set(Runnable change) {
		change.run();
		if (!bot().isRunning()) bot().recountNeeds();
		AutoBuilder.CONFIG.save();
		rebuildWidgets();
	}

	private void failed(Exception e) {
		AutoBuilder.LOG.warn("Could not load the schematic", e);
		error = e.getMessage() == null ? "Could not read that schematic" : e.getMessage();
		Sounds.error();
	}

	private void edit(Runnable change) {
		Plan plan = bot().plan();
		BlockPos at = plan.anchor;
		Rotation turned = plan.rotation;
		Mirror flipped = plan.mirror;
		change.run();
		String no = AutoBuilder.push(plan);
		error = no == null ? "" : no;
		if (no != null) {
			plan.anchor = at;
			plan.rotation = turned;
			plan.mirror = flipped;
			Sounds.error();
		} else bot().planMoved();
		rebuildWidgets();
	}

	private interface Loader {
		Plan load() throws IOException;
	}

	private void load(Path source, Loader loader) {
		if (bot().isRunning()) return;
		try {
			Plan p = loader.load();
			if (p == null) return;
			bot().setPlan(p);
			Sounds.loaded();
			chosen = source;
			error = "";
			page = Page.BUILD;
		} catch (IOException | RuntimeException e) {
			failed(e);
		}
		rebuildWidgets();
	}

	private void loadFile(Path file) {
		load(file, () -> new Plan(Schematic.load(file, AutoBuilder.blocks(minecraft)), minecraft.player.blockPosition(), Rotation.NONE, Mirror.NONE, false));
	}

	private void remember(Plan plan) {
		if (chosen == null) return;
		Config c = AutoBuilder.CONFIG;
		c.lastFile = chosen.toAbsolutePath().toString();
		c.lastX = plan.anchor.getX();
		c.lastY = plan.anchor.getY();
		c.lastZ = plan.anchor.getZ();
		c.lastRotation = plan.rotation;
		c.lastMirror = plan.mirror;
		c.save();
	}

	@Override
	public void onFilesDrop(List<Path> dropped) {
		if (bot().isRunning()) {
			error = "Pause the build before loading a file";
			page = Page.SCHEMATICS;
			rebuildWidgets();
			return;
		}
		for (Path p : dropped) {
			if (!p.toString().toLowerCase().endsWith(".litematic")) {
				error = "Only .litematic files can be loaded";
				continue;
			}
			try {
				Files.createDirectories(folder);
				Path to = folder.resolve(p.getFileName());
				String name = p.getFileName().toString();
				for (int i = 2; Files.exists(to) && !Files.isSameFile(p, to) && Files.mismatch(p, to) != -1; i++)
					to = folder.resolve(name.substring(0, name.lastIndexOf('.')) + " (" + i + ").litematic");
				if (!Files.exists(to)) Files.copy(p, to);
				loadFile(to);
				return;
			} catch (IOException e) {
				error = "Could not copy " + p.getFileName();
			}
		}
		rebuildWidgets();
	}

	/** No blur and no dimming: the build behind it has to stay visible while it is moved. */
	@Override
	public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
		Flat.box(g, wx - 2, wy - 2, ww + 4, wh + 4, 0xFF000000);
		Flat.box(g, wx - 1, wy - 1, ww + 2, wh + 2, Overlay.BLUE);
		Flat.box(g, wx, wy, ww, wh, Flat.WINDOW);
		Flat.box(g, wx, wy, rail, wh, Flat.DARK);
		g.fill(wx + rail, wy + 1, wx + rail + 1, wy + wh - 1, Overlay.TRACK);
		g.fill(wx + 1, wy - 1, wx + rail, wy, Overlay.ACCENT);
		int bx = wx + (rail > 40 ? 8 : 11);
		for (int i = 0; i < 6; i++) {
			g.fill(bx + 4 - i / 2, wy + 7 + i, bx + 9 - i / 2, wy + 8 + i, Overlay.ACCENT);
			g.fill(bx + 3 - i / 2, wy + 13 + i, bx + 9 - i, wy + 14 + i, Overlay.ACCENT);
		}
		if (rail > 40) {
			g.text(font, title, wx + 22, wy + 9, Overlay.TEXT);
			int y = wy + wh - 50;
			g.fill(wx + 8, y - 7, wx + rail - 8, y - 6, Overlay.TRACK);
			Flat.key(g, font, AutoBuilder.menuKey, "Menu", wx + 8, y);
			Flat.key(g, font, AutoBuilder.toggleKey, "Start", wx + 8, y + 14);
			Flat.key(g, font, AutoBuilder.pauseKey, "Pause", wx + 8, y + 28);
		}
	}

	private void line(GuiGraphicsExtractor g, String s, int x, int y, int w, int colour) {
		g.text(font, font.plainSubstrByWidth(s, w), x, y, colour);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
		super.extractRenderState(g, mouseX, mouseY, a);
		Plan plan = bot().plan();
		switch (page) {
			case BUILD -> buildText(g, plan);
			case MATERIALS -> {
				if (plan == null) {
					line(g, "Materials", cx, cy, cw, Overlay.TEXT);
					g.textWithWordWrap(font, Component.literal("Load a schematic to see what it needs."), cx, cy + 14, cw, Overlay.MUTED);
				} else if (materials != null) {
					int all = materials.children().size(), ready = materials.ready();
					line(g, all == 0 ? "Nothing left to place" : ready == all ? "You have everything" : all - ready + " of " + all + " materials missing", cx, cy, cw, all == ready ? Overlay.TEXT : Overlay.BAD);
					line(g, "Carried (including shulkers) / required", cx, cy + 12, cw, Overlay.MUTED);
				}
			}
			case SCHEMATICS -> {
				line(g, error.isEmpty() ? bot().isRunning() ? "Pause to switch schematics" : "Choose a schematic" : error, cx, cy, cw, error.isEmpty() ? Overlay.TEXT : Overlay.BAD);
				if (files != null && files.children().isEmpty()) g.textWithWordWrap(font, Component.literal("Drop a .litematic here or open your schematics folder."), cx + 8, cy + 26, cw - 16, Overlay.MUTED);
			}
			case OPTIONS -> {
				int half = (cw - 16) / 2, y = cy + 14 + 5 * 18 + 10;
				line(g, "Building", cx, cy, half, Overlay.ACCENT);
				line(g, "Behaviour", cx + half + 16, cy, half, Overlay.ACCENT);
				g.fill(cx, y - 6, cx + cw, y - 5, Overlay.TRACK);
				g.fill(cx + half + 8, cy, cx + half + 9, y - 12, Overlay.TRACK);
				line(g, "Dig a room", cx, y + 5, Math.min(92, cw / 3) - 4, Overlay.TEXT);
				line(g, "Water", cx, y + 28, Math.min(92, cw / 3) - 4, Overlay.TEXT);
			}
			case LOOK -> {
				int half = (cw - 16) / 2, y = cy + 14 + 6 * 18 + 10;
				line(g, "Show", cx, cy, half, Overlay.ACCENT);
				line(g, "Panel and sound", cx + half + 16, cy, half, Overlay.ACCENT);
				g.fill(cx, y - 6, cx + cw, y - 5, Overlay.TRACK);
				g.fill(cx + half + 8, cy, cx + half + 9, y - 12, Overlay.TRACK);
				line(g, "Panel corner", cx, y + 5, Math.min(92, cw / 3) - 4, Overlay.TEXT);
				line(g, "Theme", cx, y + 25, cw, Overlay.TEXT);
			}
			case FLOOR -> {
				line(g, "Platform block", cx, cy, cw - 56, Overlay.TEXT);
				Flat.box(g, cx, cy + 16, cw, 18, Flat.DARK);
			}
		}
	}

	private void buildText(GuiGraphicsExtractor g, Plan plan) {
		if (plan == null) {
			line(g, "No schematic loaded", cx, cy, cw, Overlay.TEXT);
			g.textWithWordWrap(font, Component.literal(LitematicaBridge.installed() ? "Place one in Litematica, or choose a file here." : "Choose a file, it appears where you stand."), cx, cy + 14, cw, Overlay.MUTED);
			if (!error.isEmpty()) g.textWithWordWrap(font, Component.literal(error), cx, cy + 40, cw, Overlay.BAD);
			return;
		}
		Bot b = bot();
		String percent = b.percent() + "%";
		int big = font.width(percent) * 2;
		plan.preview(g, cx, cy);
		line(g, plan.schematic.name, cx + 29, cy + 1, cw - big - 35, Overlay.TEXT);
		line(g, plan.sizeText() + "   /   " + b.total + " blocks", cx + 29, cy + 13, cw - big - 35, Overlay.MUTED);
		g.pose().pushMatrix();
		g.pose().translate(cx + cw - big, cy + 3);
		g.pose().scale(2, 2);
		g.text(font, percent, 0, 0, b.status() == Bot.Status.DONE ? Overlay.GOOD : Overlay.ACCENT);
		g.pose().popMatrix();
		Overlay.bar(g, cx, cy + 28, cw, b);
		String time = b.timeLeft();
		line(g, Overlay.statusLine(b), cx, cy + 40, cw - font.width(time) - 6, Overlay.TEXT);
		g.text(font, time, cx + cw - font.width(time), cy + 40, Overlay.ACCENT);
		String more = !error.isEmpty() ? error : !b.message().isEmpty() ? b.message() : b.failed.isEmpty() ? "" : b.failed.size() + " unresolved targets marked in pink";
		if (!more.isEmpty()) {
			var lines = font.split(Component.literal(more), cw);
			for (int i = 0; i < Math.min(2, lines.size()); i++) g.text(font, lines.get(i), cx, cy + 52 + i * 10, b.status() == Bot.Status.DONE ? Overlay.GOOD : Overlay.BAD);
		}
		if (b.status() == Bot.Status.IDLE) {
			if (more.isEmpty()) {
				String mirror = switch (plan.mirror) { case NONE -> "Off"; case FRONT_BACK -> "X"; case LEFT_RIGHT -> "Z"; };
				line(g, "Rotation " + (90 * plan.rotation.ordinal()) + "°    Mirror " + mirror, cx, cy + 53, cw, Overlay.MUTED);
				String mode = AutoBuilder.CONFIG.useIce ? "Ice" : "Buckets";
				g.text(font, mode, cx + cw - font.width(mode), cy + 53, Overlay.MUTED);
			}
			g.fill(cx, cy + 68, cx + cw, cy + 69, Overlay.TRACK);
			String at = "X " + plan.base.getX() + "   Y " + plan.base.getY() + "   Z " + plan.base.getZ();
			line(g, plan.tracked ? "Position (Litematica)" : "Position", cx, cy + 75, cw - font.width(at) - 4, Overlay.ACCENT);
			g.text(font, at, cx + cw - font.width(at), cy + 75, Overlay.TEXT);
			return;
		}
		if (more.isEmpty()) line(g, b.containerProgress(), cx, cy + 53, cw, Overlay.MUTED);
		String[] value = {String.valueOf(b.done), String.valueOf(b.total - b.done), Bot.duration(b.seconds()), String.valueOf(b.scaffolds.size())};
		String[] name = {"Placed", "Left", "Elapsed", "Scaffold"};
		int w = (cw - 3 * GAP) / 4;
		for (int i = 0; i < 4; i++) {
			int x = cx + i * (w + GAP);
			Flat.box(g, x, cy + 79, w, 36, Flat.DARK);
			line(g, value[i], x + 5, cy + 86, w - 7, Overlay.TEXT);
			line(g, name[i], x + 5, cy + 99, w - 7, Overlay.MUTED);
		}
	}

	private Bot.Status shown;
	private Plan shownPlan;

	@Override
	public void tick() {
		// Pausing takes a moment, and the button has to follow.
		if (shown != null && (shown != bot().status() || shownPlan != bot().plan())) rebuildWidgets();
		else if (materials != null && minecraft.player.tickCount % 20 == 0 && !Turns.searching()) {
			bot().stock.recount();
			if (materials.snapshot != bot().needed && !materials.snapshot.equals(bot().needed)) {
				double scroll = materials.scrollAmount();
				rebuildWidgets();
				if (materials != null) materials.setScrollAmount(scroll);
			}
		}
		shown = bot().status();
		shownPlan = bot().plan();
	}

	@Override
	public void onClose() {
		Sounds.menu(false);
		super.onClose();
	}

	/** The key that opens it closes it too. */
	@Override
	public boolean keyPressed(net.minecraft.client.input.KeyEvent event) {
		if (AutoBuilder.menuKey.matches(event) && !(getFocused() instanceof net.minecraft.client.gui.components.EditBox)) {
			onClose();
			return true;
		}
		return super.keyPressed(event);
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	/** A list in the colours of the window. */
	private abstract class PlainList<E extends ObjectSelectionList.Entry<E>> extends ObjectSelectionList<E> {
		PlainList(int w, int h, int y, int row) {
			super(BuilderScreen.this.minecraft, w, h, y, row);
			// Rows take their position from the list when they are added.
			setX(cx);
		}

		@Override
		public int getRowWidth() {
			return width - 16;
		}

		@Override
		protected int scrollBarX() {
			return getRight() - 6;
		}

		@Override
		protected void extractListBackground(GuiGraphicsExtractor g) {
			Flat.box(g, getX(), getY(), getWidth(), getHeight(), Flat.DARK);
		}

		@Override
		protected void extractListSeparators(GuiGraphicsExtractor g) {}

		@Override
		protected void extractSelection(GuiGraphicsExtractor g, E row, int colour) {
			Flat.box(g, row.getX(), row.getY(), row.getWidth(), row.getHeight(), Flat.RAISED);
		}

		@Override
		protected void extractScrollbar(GuiGraphicsExtractor g, int mouseX, int mouseY) {
			if (scrollable()) Flat.box(g, scrollBarX() + 1, scrollBarY() + 1, 4, scrollerHeight() - 2, isOverScrollbar(mouseX, mouseY) ? Overlay.MUTED : Overlay.BLUE);
		}
	}

	/** Schematics in the folder, subfolders included. */
	private class FileList extends PlainList<FileList.Row> {
		FileList(int w, int h, int y) {
			super(w, h, y, 18);
			List<Path> found = new ArrayList<>();
			if (Files.isDirectory(folder)) {
				try (Stream<Path> s = Files.walk(folder, 5)) {
					s.filter(p -> Files.isRegularFile(p) && p.toString().toLowerCase(java.util.Locale.ROOT).endsWith(".litematic")).sorted().forEach(found::add);
				} catch (IOException e) {
					error = "Could not read " + folder;
				}
			}
			for (Path p : found) {
				Row row = new Row(p);
				addEntry(row);
				if (p.equals(chosen)) setSelected(row);
			}
		}

		private class Row extends ObjectSelectionList.Entry<Row> {
			final Path file;
			final String name;

			Row(Path file) {
				this.file = file;
				this.name = file.getFileName().toString().replaceFirst("(?i)\\.litematic$", "");
			}

			@Override
			public void extractContent(GuiGraphicsExtractor g, int mouseX, int mouseY, boolean hovered, float a) {
				g.text(font, font.plainSubstrByWidth(name, getContentWidth() - 4), getContentX() + 2, getContentY() + 3, hovered ? Overlay.ACCENT : Overlay.TEXT);
			}

			@Override
			public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
				if (!bot().isRunning()) loadFile(file);
				return true;
			}

			@Override
			public Component getNarration() {
				return Component.literal(name);
			}
		}
	}

	/** Blocks for the platform in rows of icons. */
	private class Floors extends PlainList<Floors.Row> {
		private static final int CELL = 20;
		private static List<Item> all;

		Floors(int w, int h, int y) {
			super(w, h, y, CELL);
			fill();
		}

		void fill() {
			if (all == null) {
				all = new ArrayList<>();
				for (var b : net.minecraft.core.registries.BuiltInRegistries.BLOCK) if (Plan.makesFloor(b) && !all.contains(b.asItem())) all.add(b.asItem());
			}
			String want = search.trim().toLowerCase(java.util.Locale.ROOT);
			clearEntries();
			bot().stock.recount();
			List<Item> found = new ArrayList<>(all.stream().filter(i -> name(i).toLowerCase(java.util.Locale.ROOT).contains(want)).toList());
			found.sort(java.util.Comparator.comparingInt(i -> -bot().stock.total(i)));
			int n = Math.max(1, (getRowWidth() - 4) / CELL);
			for (int i = 0; i < found.size(); i += n) addEntry(new Row(found.subList(i, Math.min(found.size(), i + n))));
			setScrollAmount(0);
		}

		private static String name(Item i) {
			return i.getDefaultInstance().getHoverName().getString();
		}

		private class Row extends ObjectSelectionList.Entry<Row> {
			final List<Item> items;

			Row(List<Item> items) {
				this.items = items;
			}

			private int at(double mouseX) {
				int i = (int) Math.floor((mouseX - getContentX()) / CELL);
				return i >= 0 && i < items.size() ? i : -1;
			}

			@Override
			public void extractContent(GuiGraphicsExtractor g, int mouseX, int mouseY, boolean hovered, float a) {
				Item now = Plan.platformBlock(AutoBuilder.CONFIG).asItem();
				int over = hovered ? at(mouseX) : -1;
				for (int i = 0; i < items.size(); i++) {
					int x = getContentX() + i * CELL, y = getContentY() - 1;
					if (items.get(i) == now) Flat.box(g, x, y, 18, 18, Overlay.ACCENT);
					else if (i == over) Flat.box(g, x, y, 18, 18, Flat.HOVER);
					g.item(items.get(i).getDefaultInstance(), x + 1, y + 1);
				}
				if (over >= 0) g.setTooltipForNextFrame(Component.literal(name(items.get(over))), mouseX, mouseY);
			}

			@Override
			public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
				int i = at(event.x());
				if (i < 0) return false;
				Sounds.flip(true);
				page = Page.BUILD;
				refloor(() -> AutoBuilder.CONFIG.platformBlock = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(((net.minecraft.world.item.BlockItem) items.get(i)).getBlock()).toString());
				return true;
			}

			@Override
			public Component getNarration() {
				return Component.literal("Blocks");
			}
		}
	}

	/** What is still needed, with what the player carries. */
	private class Materials extends PlainList<Materials.Row> {
		private final Map<Item, Integer> snapshot = bot().needed;
		Materials(int w, int h, int y) {
			super(w, h, y, 20);
			bot().stock.recount();
			Overlay.sorted(bot().needed).forEach(e -> addEntry(new Row(e)));
		}

		/** How many are all there. */
		int ready() {
			int n = 0;
			for (Row r : children()) if (r.have() >= r.need.getValue()) n++;
			return n;
		}

		private class Row extends ObjectSelectionList.Entry<Row> {
			final Map.Entry<Item, Integer> need;

			Row(Map.Entry<Item, Integer> need) {
				this.need = need;
			}

			@Override
			public void extractContent(GuiGraphicsExtractor g, int mouseX, int mouseY, boolean hovered, float a) {
				Overlay.row(g, font, need, getContentX() + 2, getContentY(), getContentWidth() - 4, Math.min(have(), need.getValue()));
			}

			int have() {
				return bot().stock.creative() ? need.getValue() : bot().stock.total(need.getKey());
			}

			@Override
			public Component getNarration() {
				return Component.literal(need.getValue() + " " + need.getKey().getDefaultInstance().getHoverName().getString());
			}
		}
	}
}
