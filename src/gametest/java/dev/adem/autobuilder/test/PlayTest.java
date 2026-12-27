package dev.adem.autobuilder.test;

import dev.adem.autobuilder.AutoBuilder;
import dev.adem.autobuilder.Bot;
import dev.adem.autobuilder.BuilderScreen;
import dev.adem.autobuilder.Plan;
import dev.adem.autobuilder.Schematic;
import dev.adem.autobuilder.States;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.GameType;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Plays the mod in a real single player world and compares the result block by block.
 * AB_TEST picks scenarios by name, AB_SCHEMATICS points at a folder of .litematic files for the "files" scenario.
 */
public class PlayTest implements FabricClientGameTest {
	/** How many times faster than normal the game runs. The builder counts in ticks, so results stay the same. */
	public static final int SPEED = Integer.parseInt(System.getenv().getOrDefault("AB_SPEED", "250"));
	private static final int GROUND = -60;
	/** AB_WORLD=<seed>: a normal world with hills, caves, ores and monsters instead of a flat one. Builds go underground there. */
	private static final String WORLD = System.getenv("AB_WORLD");
	private final List<String> report = new ArrayList<>();
	private ClientGameTestContext ctx;
	private TestServerContext world;
	private int area;

	/** A screenshot without the recipe and advancement toasts in the corner. */
	private static void shot(ClientGameTestContext ctx, String name) {
		ctx.runOnClient(mc -> mc.gui.toastManager().clear());
		ctx.waitTick();
		ctx.takeScreenshot(name);
	}

	@Override
	public void runTest(ClientGameTestContext context) {
		ctx = context;
		dev.adem.autobuilder.Turns.patient = SPEED > 1;
		// The picture must not hold the ticks back.
		ctx.runOnClient(mc -> {
			if (SPEED == 1) Frames.watch();
			mc.options.enableVsync().set(false);
			mc.options.framerateLimit().set(260);
			mc.options.renderDistance().set(5);
			mc.options.simulationDistance().set(5);
		});
		String only = System.getenv().getOrDefault("AB_TEST", "zoo,house,tower,lava,files");
		if (System.getenv("AB_SERVER") != null) {
			// A real dedicated server with a network connection, optionally with a delay in milliseconds.
			java.util.Properties p = new java.util.Properties();
			p.setProperty("online-mode", "false");
			// Not the usual one, a server may be running there.
			p.setProperty("server-port", "25599");
			p.setProperty("level-type", "minecraft:flat");
			p.setProperty("spawn-protection", "0");
			p.setProperty("generate-structures", "false");
			try (TestDedicatedServerContext s = context.worldBuilder().createServer(p); var c = s.connect()) {
				ctx.runOnClient(mc -> AutoBuilder.CONFIG.allowedServers.add(mc.getCurrentServer() == null ? "this server" : mc.getCurrentServer().ip.toLowerCase()));
				int lag = Integer.parseInt(System.getenv().getOrDefault("AB_LAG", "0"));
				if (lag > 0) ctx.runOnClient(mc -> Lag.add(mc.getConnection().getConnection(), lag));
				scenarios(s, only);
			}
		} else {
			var builder = context.worldBuilder();
			if (WORLD == null && System.getenv("AB_KEEP") != null) builder.adjustSettings(c -> c.setAllowCommands(true));
			if (WORLD != null) builder.setUseConsistentSettings(false).adjustSettings(c -> {
				c.setSeed(WORLD);
				c.setGameMode(net.minecraft.client.gui.screens.worldselection.WorldCreationUiState.SelectedGameMode.CREATIVE);
				c.setAllowCommands(true);
				c.setWorldType(c.getNormalPresetList().stream().filter(t -> t.preset() != null && t.preset().is(net.minecraft.world.level.levelgen.presets.WorldPresets.NORMAL)).findFirst().orElseThrow());
			});
			try (TestSingleplayerContext w = builder.create()) {
				scenarios(w.getServer(), only);
			}
		}
		StringBuilder all = new StringBuilder("\n==== BLITZBOT PLAYTEST ====\n");
		report.forEach(l -> all.append(l).append('\n'));
		AutoBuilder.LOG.info(all.toString());
		if (report.isEmpty()) throw new AssertionError("No matching scenarios or schematics");
		if (report.stream().anyMatch(l -> l.startsWith("FAIL"))) throw new AssertionError("Playtest failed, see report above");
	}

	private void scenarios(TestServerContext w, String only) {
			world = w;
			w.runCommand("gamerule minecraft:random_tick_speed 0");
			// AB_MOBS=1 leaves monsters on.
			if (System.getenv("AB_MOBS") == null) w.runCommand("gamerule minecraft:spawn_mobs false");
			w.runCommand("time set noon");
			w.runCommand("tick rate " + 20 * SPEED);
			only = only.replace("set1", String.join(",", Bench.FIRST.keySet().stream().map(n -> "b-" + n).toList())).replace("set2", String.join(",", Bench.SECOND.keySet().stream().map(n -> "b-" + n).toList()));
			for (String name : only.split(",")) {
				if (name.startsWith("b-")) {
					Bench b = Bench.make(name.substring(2));
					Schematic sch = settle(name, b.cells);
					sch.crafterSlots.putAll(b.locks);
					sch.contents.putAll(b.contents);
					build(name, sch, false, false);
					continue;
				}
				switch (name) {
					case "zoo" -> run("zoo", Samples.zoo(), false);
					case "house" -> run("house", Samples.house(), false);
					case "pause" -> run("pause", Samples.house(), false);
					case "clutch" -> run("clutch", Samples.house(), false);
					case "eat" -> run("eat", Samples.house(), false);
					case "dig", "dig3", "digworn" -> run(name, Samples.house(), false);
					case "tower" -> run("tower", Samples.tower(), false);
					case "lava" -> run("lava", Samples.house(), true);
					case "files" -> files();
					case "track" -> TrackTest.run(ctx, w);
					default -> throw new IllegalArgumentException(name);
				}
			}
	}

	/** Lets the server place the sample far away, so the game settles its shapes, and reads it back as the target. */
	private Schematic settle(String name, Long2ObjectMap<BlockState> cells) {
		BlockPos off = new BlockPos(0, 40, 400 + 200 * area);
		world.runCommand("forceload add -16 " + (off.getZ() - 16) + " 64 " + (off.getZ() + 80));
		world.runOnServer(s -> {
			for (int pass = 0; pass < 2; pass++) {
				for (Long2ObjectMap.Entry<BlockState> e : cells.long2ObjectEntrySet()) s.overworld().setBlock(BlockPos.of(e.getLongKey()).offset(off), e.getValue(), 2 | 16 | (e.getValue().getBlock() instanceof net.minecraft.world.level.block.BaseRailBlock ? 512 : 0));
			}
			for (Long2ObjectMap.Entry<BlockState> e : cells.long2ObjectEntrySet()) {
				BlockPos p = BlockPos.of(e.getLongKey()).offset(off);
				BlockState fixed = net.minecraft.world.level.block.Block.updateFromNeighbourShapes(s.overworld().getBlockState(p), s.overworld(), p);
				s.overworld().setBlock(p, fixed, 2 | 16);
			}
		});
		ctx.waitTicks(300);
		Long2ObjectMap<BlockState> out = world.computeOnServer(s -> {
			Long2ObjectMap<BlockState> m = new Long2ObjectOpenHashMap<>();
			for (Long2ObjectMap.Entry<BlockState> e : cells.long2ObjectEntrySet()) {
				BlockState now = s.overworld().getBlockState(BlockPos.of(e.getLongKey()).offset(off));
				if (!now.getBlock().equals(e.getValue().getBlock())) AutoBuilder.LOG.warn("sample {} became {} at {}", e.getValue(), now, BlockPos.of(e.getLongKey()));
				m.put(e.getLongKey(), now);
			}
			return m;
		});
		return Schematic.of(name, out);
	}

	private void run(String name, Long2ObjectMap<BlockState> cells, boolean lava) {
		build(name, settle(name, cells), lava, false);
	}

	private void files() {
		Path folder = Path.of(System.getenv("AB_SCHEMATICS"));
		String filter = System.getenv().getOrDefault("AB_FILE", "");
		boolean creative = System.getenv("AB_CREATIVE") != null;
		try (var s = Files.walk(folder)) {
			for (Path p : s.filter(f -> f.toString().endsWith(".litematic") && f.getFileName().toString().contains(filter)).sorted().toList()) {
				Schematic sch = ctx.computeOnClient(mc -> Schematic.load(p, mc.level.registryAccess().lookupOrThrow(Registries.BLOCK)));
				if (System.getenv("AB_CROP") != null) sch = crop(sch, System.getenv("AB_CROP"));
				AutoBuilder.LOG.info("FILE {} solid {}", p.getFileName(), sch.solidCount);
				if (sch.solidCount > Integer.parseInt(System.getenv().getOrDefault("AB_MAX", "3000"))) continue;
				build(p.getFileName().toString(), sch, false, creative);
			}
		} catch (java.io.IOException e) {
			throw new RuntimeException(e);
		}
	}

	/** Cuts a small piece out: x0,y0,z0,x1,y1,z1 and then z,n to leave n rows out from z on. */
	private static Schematic crop(Schematic from, String box) {
		int[] c = java.util.Arrays.stream(box.split(",")).mapToInt(Integer::parseInt).toArray();
		int x = from.blocks.keySet().longStream().mapToInt(BlockPos::getX).min().orElse(0), y = from.blocks.keySet().longStream().mapToInt(BlockPos::getY).min().orElse(0), z = from.blocks.keySet().longStream().mapToInt(BlockPos::getZ).min().orElse(0);
		Long2ObjectMap<BlockState> out = new Long2ObjectOpenHashMap<>();
		for (Long2ObjectMap.Entry<BlockState> e : from.blocks.long2ObjectEntrySet()) {
			BlockPos p = BlockPos.of(e.getLongKey()).offset(-x, -y, -z);
			if (p.getX() < c[0] || p.getY() < c[1] || p.getZ() < c[2] || p.getX() > c[3] || p.getY() > c[4] || p.getZ() > c[5]) continue;
			int dz = 0;
			if (c.length > 7) {
				if (p.getZ() >= c[6] && p.getZ() < c[6] + c[7]) continue;
				if (p.getZ() >= c[6]) dz = c[7];
			}
			out.put(p.offset(-c[0], -c[1], -c[2] - dz).asLong(), e.getValue());
		}
		Schematic made = Schematic.of(from.name, out);
		for (var e : from.crafterSlots.long2ObjectEntrySet()) {
			BlockPos p = BlockPos.of(e.getLongKey()).offset(-x, -y, -z);
			int dz = c.length > 7 && p.getZ() >= c[6] ? c[7] : 0;
			if (dz > 0 && p.getZ() < c[6] + c[7]) continue;
			long k = p.offset(-c[0], -c[1], -c[2] - dz).asLong();
			if (out.containsKey(k)) made.crafterSlots.put(k, e.getValue());
		}
		return made;
	}

	/** Presses the pause key, sees that the builder stops and stays put, and presses it again. */
	private float pause(ClientGameTestContext ctx, int at) {
		String before = ctx.computeOnClient(mc -> (mc.gui.screen() == null ? "no screen" : mc.gui.screen().getClass().getSimpleName()) + ", " + AutoBuilder.BOT.activity());
		ctx.getInput().pressKey(AutoBuilder.pauseKey);
		int t = 0;
		while (t < 1200 && ctx.computeOnClient(mc -> AutoBuilder.BOT.isRunning())) {
			ctx.waitTicks(1);
			t++;
		}
		double[] a = ctx.computeOnClient(mc -> new double[] {mc.player.getX(), mc.player.getY(), mc.player.getZ()});
		String message = ctx.computeOnClient(mc -> AutoBuilder.BOT.status() + " " + AutoBuilder.BOT.message());
		long clock = ctx.computeOnClient(mc -> AutoBuilder.BOT.ticksRun());
		long eta = ctx.computeOnClient(mc -> AutoBuilder.BOT.estimatedTicksLeft());
		String label = ctx.computeOnClient(mc -> AutoBuilder.BOT.timeLeft());
		ctx.waitTicks(30);
		if (eta != ctx.computeOnClient(mc -> AutoBuilder.BOT.estimatedTicksLeft())
				|| !label.equals(ctx.computeOnClient(mc -> AutoBuilder.BOT.timeLeft()))) throw new AssertionError("ETA changed during pause");
		if (clock != ctx.computeOnClient(mc -> AutoBuilder.BOT.ticksRun())) throw new AssertionError("Clock advanced during pause");
		double[] b = ctx.computeOnClient(mc -> new double[] {mc.player.getX(), mc.player.getY(), mc.player.getZ()});
		ctx.getInput().pressKey(AutoBuilder.pauseKey);
		ctx.waitTicks(3);
		boolean on = ctx.computeOnClient(mc -> AutoBuilder.BOT.isRunning());
		double moved = Math.sqrt(Math.pow(a[0] - b[0], 2) + Math.pow(a[1] - b[1], 2) + Math.pow(a[2] - b[2], 2));
		AutoBuilder.LOG.info("PAUSE at {} ({}): stopped after {} ticks, moved {} while paused, running again {}, {}", at, before, t, String.format("%.2f", moved), on, message);
		return on ? 1 : 0;
	}

	private void build(String name, Schematic sch, boolean lava, boolean creative) {
		int cx = 200 + 150 * area++;
		boolean natural = WORLD != null, dig = natural || name.startsWith("dig");
		if (natural) world.runCommand("gamemode creative @a");
		BlockPos corner = natural ? surface(cx) : new BlockPos(cx, dig ? 1 : GROUND + (lava ? 4 : 0), 0);
		BlockPos start = corner.offset(-3, 0, 2);
		var server = world;
		server.runCommand("clear @a");
		server.runCommand("gamemode creative @a");
		server.runCommand("tp @a " + start.getX() + ".5 " + start.getY() + " " + start.getZ() + ".5 -90 20");
		if (lava) {
			// Wait for the new area before /fill, then verify both commands actually ran.
			for (int wait = 0; wait < 200 && !server.computeOnServer(s ->
					s.overworld().hasChunkAt(new BlockPos(cx - 20, GROUND, -20))
					&& s.overworld().hasChunkAt(new BlockPos(cx + 30, GROUND, 30))); wait++) ctx.waitTicks(1);
			server.runCommand("fill " + (cx - 20) + " " + (GROUND - 1) + " -20 " + (cx + 30) + " " + (GROUND - 1) + " 30 lava");
			server.runCommand("fill " + (cx - 7) + " " + (GROUND - 1) + " 0 " + (cx - 3) + " " + (corner.getY() - 1) + " 4 stone");
			if (!server.computeOnServer(s -> s.overworld().getBlockState(start.below()).is(Blocks.STONE)
					&& s.overworld().getBlockState(new BlockPos(cx, GROUND - 1, 0)).is(Blocks.LAVA)))
				throw new AssertionError("Lava test terrain did not load");
			server.runCommand("tp @a " + start.getX() + ".5 " + start.getY() + " " + start.getZ() + ".5 -90 20");
		}
		if (dig && !natural) {
			server.runCommand("forceload add " + (cx - 20) + " -20 " + (cx + 30) + " 30");
			ctx.waitTicks(60);
			// Ground of deepslate and stone with a cave, a pocket of lava, a pocket of water and gravel in it.
			for (int y = -60; y <= 0; y += 12) server.runCommand("fill " + (cx - 20) + " " + y + " -20 " + (cx + 30) + " " + Math.min(0, y + 11) + " 30 " + (y < 0 ? "deepslate" : "stone"));
			server.runCommand("fill " + (cx + 3) + " -15 3 " + (cx + 6) + " -13 6 cave_air");
			server.runCommand("fill " + (cx - 1) + " -18 1 " + cx + " -18 2 lava");
			server.runCommand("fill " + (cx + 7) + " -16 -1 " + (cx + 8) + " -16 0 water");
			server.runCommand("fill " + (cx + 1) + " -12 7 " + (cx + 3) + " -11 8 gravel");
			server.runCommand("tp @a " + start.getX() + ".5 1 " + start.getZ() + ".5 -90 20");
		}
		ctx.runOnClient(mc -> AutoBuilder.CONFIG.dig = name.equals("dig3") ? 2 : dig ? 1 : 0);
		ctx.waitTicks(40);
		Plan plan = ctx.computeOnClient(mc -> {
			AutoBuilder.CONFIG.blocksPerSecond = Integer.parseInt(System.getenv().getOrDefault("AB_BPS", "20"));
			AutoBuilder.CONFIG.lookAtBlocks = System.getenv("AB_LOOK") != null;
			AutoBuilder.CONFIG.showGhosts = System.getenv("AB_NOBOXES") == null;
			AutoBuilder.CONFIG.fillContainers = System.getenv("AB_NOFILL") == null;
			AutoBuilder.CONFIG.useIce = name.equals("b-ice") || System.getenv("AB_ICE") != null;
			AutoBuilder.CONFIG.platform = System.getenv("AB_PLATFORM") != null;
			AutoBuilder.CONFIG.statueMode = System.getenv("AB_STATUE") != null;
			Plan p = new Plan(sch, corner, Rotation.NONE, Mirror.NONE, false);
			AutoBuilder.BOT.setPlan(p);
			return p;
		});
		Map<Item, Integer> need = ctx.computeOnClient(mc -> Map.copyOf(AutoBuilder.BOT.needed));
		if (!creative) {
			server.runOnServer(s -> {
				var who = s.getPlayerList().getPlayers().getFirst();
				stockUp(who, need);
				if (name.equals("b-depot")) {
					// Leave only four spare slots, much less than a barrel load.
					for (int i = 13; i < 36; i++) who.getInventory().setItem(i, new ItemStack(Items.SHULKER_BOX));
				}
			});
			server.runCommand("gamemode survival @a");
		}
		ctx.waitTicks(20);
		if (area == 1) {
			ctx.runOnClient(mc -> {
				if (new dev.adem.autobuilder.Config().enabled) throw new AssertionError("New install was enabled");
				AutoBuilder.setEnabled(mc, false);
				AutoBuilder.BOT.start();
				if (AutoBuilder.BOT.isRunning()) throw new AssertionError("Disabled start");
			});
			ctx.getInput().pressKey(AutoBuilder.toggleKey);
			ctx.waitTicks(3);
			if (ctx.computeOnClient(mc -> AutoBuilder.BOT.isRunning())) throw new AssertionError("Disabled hotkey");
			ctx.getInput().pressKey(AutoBuilder.menuKey);
			ctx.waitTicks(3);
			shot(ctx, "master-off");
			ctx.clickScreenButton("Blitzbot OFF");
			ctx.waitTicks(2);
			if (!ctx.computeOnClient(mc -> AutoBuilder.enabled(mc) && dev.adem.autobuilder.Config.load().enabled))
				throw new AssertionError("Enable switch did not persist");
			ctx.clickScreenButton("Build");
			ctx.waitTicks(3);
			shot(ctx, "screen");
			for (String page : new String[] {"Materials", "Schematics", "Options", "Look", "Build"}) {
				ctx.clickScreenButton(page);
				ctx.waitTicks(2);
				shot(ctx, "screen-" + page);
			}
			if (System.getenv("AB_PLATFORM") == null) {
				ctx.clickScreenButton("Platform");
				ctx.waitTicks(2);
				shot(ctx, "screen-Platform");
				ctx.clickScreenButton("Smooth Stone");
				ctx.waitTicks(2);
				shot(ctx, "screen-Floor");
				ctx.clickScreenButton("Back");
				ctx.waitTicks(1);
				ctx.clickScreenButton("Platform");
				ctx.waitTicks(1);
			}
			ctx.runOnClient(mc -> {
				AutoBuilder.CONFIG.theme = dev.adem.autobuilder.Theme.COPPER;
				AutoBuilder.CONFIG.theme.apply();
				AutoBuilder.CONFIG.hudCorner = 3;
				AutoBuilder.CONFIG.menuRight = true;
			});
			ctx.clickScreenButton("Look");
			ctx.waitTicks(2);
			shot(ctx, "screen-Copper");
			ctx.setScreen(() -> null);
			ctx.waitTicks(2);
			shot(ctx, "hud-ready");
			ctx.runOnClient(mc -> {
				AutoBuilder.CONFIG.theme = dev.adem.autobuilder.Theme.OCEAN;
				AutoBuilder.CONFIG.theme.apply();
				AutoBuilder.CONFIG.hudCorner = 0;
				AutoBuilder.CONFIG.menuRight = false;
			});
		}
		if (name.equals("clutch")) server.runCommand("item replace entity @a inventory.26 with water_bucket");
		if (dig || name.equals("eat")) {
			server.runCommand("difficulty easy");
			server.runCommand("item replace entity @a hotbar.8 with cooked_beef " + (natural ? 64 : 32));
			server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().getFoodData().setFoodLevel(9));
		}
		// What anyone would take along for a room this big: normal pickaxes, food and torches.
		if (natural) server.runOnServer(s -> {
			var who = s.getPlayerList().getPlayers().getFirst();
			who.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD, new ItemStack(Items.DIAMOND_HELMET));
			who.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST, new ItemStack(Items.DIAMOND_CHESTPLATE));
			who.setItemSlot(net.minecraft.world.entity.EquipmentSlot.LEGS, new ItemStack(Items.DIAMOND_LEGGINGS));
			who.setItemSlot(net.minecraft.world.entity.EquipmentSlot.FEET, new ItemStack(Items.DIAMOND_BOOTS));
			var inv = who.getInventory();
			AutoBuilder.LOG.info("PACKED {} free slots before the tools", java.util.stream.IntStream.range(0, 36).filter(i -> inv.getItem(i).isEmpty()).count());
			var ench = s.registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
			for (int i = 0; i < 4; i++) {
				ItemStack pick = new ItemStack(Items.DIAMOND_PICKAXE);
				pick.enchant(ench.getOrThrow(net.minecraft.world.item.enchantment.Enchantments.EFFICIENCY), 5);
				pick.enchant(ench.getOrThrow(net.minecraft.world.item.enchantment.Enchantments.UNBREAKING), 3);
				if (i == 0) inv.setItem(0, pick);
				else if (!inv.add(pick)) AutoBuilder.LOG.warn("PACKED no room for pickaxe {}", i);
			}
			if (!inv.add(new ItemStack(Items.TORCH, 64))) AutoBuilder.LOG.warn("PACKED no room for torches");
		});
		else if (dig) server.runCommand("item replace entity @a hotbar.0 with diamond_pickaxe[enchantments={efficiency:5,unbreaking:5}" + (name.equals("digworn") ? ",damage=1500" : "") + "]");
		if (name.equals("dig3")) {
			server.runCommand("item replace entity @a hotbar.7 with netherite_pickaxe[enchantments={efficiency:5,unbreaking:5},custom_name=\"Amethyst Pickaxe\"]");
			if (!wide) net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents.AFTER.register((l, who, at, state, be) -> breakAround(l, who, at));
			wide = true;
		}
		ctx.waitTicks(5);
		if (area == 1) {
			ctx.runOnClient(mc -> {
				var manual = mc.player.input;
				AutoBuilder.BOT.start();
				if (!AutoBuilder.BOT.isRunning()) throw new AssertionError("Enabled start");
				AutoBuilder.setEnabled(mc, false);
				if (AutoBuilder.BOT.isRunning() || mc.player.input.getClass() != manual.getClass()
						|| dev.adem.autobuilder.Config.load().enabled) throw new AssertionError("Disable did not release control");
				AutoBuilder.BOT.pause();
				if (AutoBuilder.BOT.isRunning()) throw new AssertionError("Resume while disabled");
				AutoBuilder.setEnabled(mc, true);
				AutoBuilder.BOT.setPlan(plan);
				AutoBuilder.LOG.info("MASTER default, keys, UI, persistence, stop and resume checks passed");
			});
		}
		ctx.runOnClient(mc -> AutoBuilder.BOT.start());

		int ticks = 0, limit = Integer.parseInt(System.getenv().getOrDefault("AB_TICKS", "60000")), shots = 0;
		float minHealth = 20, healthNow = 20;
		String last = "";
		double lowest = 999;
		int waiting = 0, refills = 0;
		long previousEta = Long.MAX_VALUE;
		boolean stableClock = true;
		while (ticks < limit) {
			ctx.waitTicks(1);
			ticks++;
			float[] h = ctx.computeOnClient(mc -> new float[] {mc.player.getHealth(), (float) mc.player.getY(), AutoBuilder.BOT.isRunning() ? 1 : 0, AutoBuilder.BOT.path.size(), AutoBuilder.BOT.estimatedTicksLeft(), AutoBuilder.BOT.percent()});
			stableClock &= h[4] >= 0 && h[4] <= previousEta && (h[2] == 0 || h[5] < 100);
			previousEta = (long) h[4];
			minHealth = Math.min(minHealth, h[0]);
			if (natural && h[0] < healthNow) {
				int t = ticks;
				ctx.runOnClient(mc -> AutoBuilder.LOG.info("HIT t={} health {} by {}", t, mc.player.getHealth(), mc.level.getEntities(mc.player, mc.player.getBoundingBox().inflate(20), e -> e instanceof net.minecraft.world.entity.monster.Enemy && mc.player.hasLineOfSight(e)).stream().map(e -> e.getType().toShortString() + " " + String.format("%.1f", e.distanceTo(mc.player))).toList()));
			}
			healthNow = h[0];
			lowest = Math.min(lowest, h[1]);
			if (h[0] < 20 && !creative && !last.equals("hurt")) {
				last = "hurt";
				int t = ticks;
				ctx.runOnClient(mc -> AutoBuilder.LOG.warn("HURT at tick {} by {} pos {} {}", t, mc.level.getEntities(mc.player, mc.player.getBoundingBox().inflate(16), e -> e instanceof net.minecraft.world.entity.monster.Enemy).stream().map(e -> e.getType().toShortString() + " " + String.format("%.1f", e.distanceTo(mc.player))).toList(), mc.player.position(), AutoBuilder.BOT.debug()));
			}
			if (ticks % 400 == 0) {
				int t = ticks;
				ctx.runOnClient(mc -> AutoBuilder.LOG.info("t={} {}", t, AutoBuilder.BOT.debug()));
			}
			if (shots < 4 && h[3] > 2 && ticks > 150 * (shots + 1) * (shots + 1)) shot(ctx, name.replaceAll("[^A-Za-z0-9]", "_") + "_" + shots++);
			if (name.equals("pause") && ticks % 97 == 0 && h[2] == 1) h[2] = pause(ctx, ticks);
			// Thrown into the air next to the build, from higher every time.
			if (name.equals("clutch") && ticks % 300 == 0 && ticks <= 1500) server.runCommand("tp @a " + (cx - 8) + ".5 " + (GROUND + 5 + ticks / 25) + " 10.5");
			if (h[2] == 0) break;
			waiting = ctx.computeOnClient(mc -> AutoBuilder.BOT.status().toString().equals("WAITING")) ? waiting + 1 : 0;
			if (waiting > 400) break;
			if (waiting == 60 && !creative && refills < 12) {
				refills++;
				Map<Item, Integer> now = ctx.computeOnClient(mc -> Map.copyOf(AutoBuilder.BOT.needed));
				boolean dirt = ctx.computeOnClient(mc -> AutoBuilder.BOT.missing.containsKey(Items.DIRT));
				server.runOnServer(s -> refill(s.getPlayerList().getPlayers().getFirst(), now, dirt));
			}
		}
		String end = ctx.computeOnClient(mc -> AutoBuilder.BOT.status() + " | " + AutoBuilder.BOT.message() + " | scaffolds " + AutoBuilder.BOT.scaffolds.size() + " | " + AutoBuilder.BOT.debug());
		// The machine runs by now, moves blocks of its own and works on what is in its containers.
		boolean runs = end.contains(" START ");
		if (!end.startsWith("DONE")) server.runOnServer(s -> {
			// What it was stuck in, for the log.
			BlockPos at = s.getPlayerList().getPlayers().getFirst().blockPosition();
			for (int y = 3; y >= -2; y--) {
				StringBuilder b = new StringBuilder();
				for (int z = -3; z <= 3; z++) {
					for (int x = -3; x <= 3; x++) b.append(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(s.overworld().getBlockState(at.offset(x, y, z)).getBlock()).getPath()).append(x == 3 ? " / " : " ");
				}
				AutoBuilder.LOG.info("AROUND {} y {}: {}", at.toShortString(), y, b);
			}
		});
		int inside = ctx.computeOnClient(mc -> AutoBuilder.BOT.keptInside());
		var parts = java.util.Set.of("slime_block", "redstone_block", "piston", "sticky_piston", "piston_head", "moving_piston", "honey_block");
		java.util.function.Predicate<BlockState> part = b -> b.isAir() || parts.contains(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(b.getBlock()).getPath());
		java.util.Set<Long> moved = ctx.computeOnClient(mc -> plan.targets.keySet().longStream().filter(k -> AutoBuilder.BOT.machineMoved(BlockPos.of(k))).boxed().collect(java.util.stream.Collectors.toSet()));
		ctx.runOnClient(mc -> AutoBuilder.BOT.stop());
		ctx.waitTicks(20);
		Map<String, Integer> wrong = new TreeMap<>();
		int[] count = new int[3], crafters = new int[2];
		List<String> where = new ArrayList<>();
		server.runOnServer(s -> {
			ServerLevel l = s.overworld();
			for (Long2ObjectMap.Entry<BlockState> e : plan.targets.long2ObjectEntrySet()) {
				BlockPos p = BlockPos.of(e.getLongKey());
				BlockState want = e.getValue(), now = l.getBlockState(p);
				if (want.isAir()) {
					if (!now.isAir() && !(runs && part.test(now))) {
						count[2]++;
						where.add("extra " + now + " at " + p.subtract(corner));
					}
					continue;
				}
				count[0]++;
				var stacks = plan.contents.get(e.getLongKey());
				if (AutoBuilder.CONFIG.fillContainers && stacks != null && l.getBlockEntity(p) instanceof net.minecraft.world.Container c) {
					stacks.forEach((slot, st) -> {
						ItemStack in = slot < c.getContainerSize() ? c.getItem(slot) : ItemStack.EMPTY;
						if (!in.is(st.item()) || in.getCount() != st.count()) {
								// A hopper hands its items on.
								boolean moves = runs || want.getBlock() instanceof net.minecraft.world.level.block.HopperBlock;
								if (!moves) count[1]++;
								wrong.merge((moves ? "soft" : "HARD") + " contents of " + want.getBlock() + " at " + p.subtract(corner) + " slot " + slot + ": " + st + " <- " + in, 1, Integer::sum);
							}
					});
				}
				int[] off = plan.crafterSlots.get(e.getLongKey());
				if (l.getBlockEntity(p) instanceof net.minecraft.world.level.block.entity.CrafterBlockEntity crafter) {
					for (int i = 0; i < 9; i++) {
						int slot = i;
						boolean locked = off != null && java.util.Arrays.stream(off).anyMatch(o -> o == slot);
						crafters[0]++;
						if (locked) crafters[1]++;
						if (crafter.isSlotDisabled(i) != locked) {
							count[1]++;
							wrong.merge("HARD crafter slot " + i + " locked " + !locked + " at " + p.subtract(corner), 1, Integer::sum);
						}
					}
				}
				if (now == want) continue;
				boolean rough = States.done(l, p, now, want, true) || moved.contains(e.getLongKey()) || runs && part.test(now) && part.test(want);
				if (!rough) count[1]++;
				wrong.merge((rough ? "soft " : "HARD ") + want + "  <-  " + now + (rough ? "" : " at " + p.subtract(corner)), 1, Integer::sum);
			}
		});
		server.runOnServer(s -> strays(s.overworld(), plan, corner, s.getPlayerList().getPlayers().getFirst()));
		int ice = ctx.computeOnClient(mc -> AutoBuilder.BOT.icePlacements());
		int reuse = ctx.computeOnClient(mc -> AutoBuilder.BOT.shulkerReuses());
		AutoBuilder.LOG.info("METRICS {} ice {} box reopens {} refills {} clock stable {}", name, ice, reuse, refills, stableClock);
		boolean ok = stableClock && (!name.equals("b-ice") || ice > 0) && (!name.equals("b-depot") || reuse > 0) && count[1] == 0 && count[2] <= inside && (minHealth >= 20 || natural && minHealth > 6) && end.startsWith("DONE");
		if (AutoBuilder.CONFIG.fillContainers && !plan.contents.isEmpty()) {
			Map<Item, Integer> expected = new java.util.HashMap<>(), actual = new java.util.HashMap<>();
			plan.contents.values().forEach(slots -> slots.values().forEach(st -> expected.merge(st.item(), st.count(), Integer::sum)));
			// A hopper may transfer a stack while we inspect it. Account for its destination too.
			server.runOnServer(s -> {
				for (long key : plan.targets.keySet()) {
					if (!(s.overworld().getBlockEntity(BlockPos.of(key)) instanceof net.minecraft.world.Container c)) continue;
					for (int i = 0; i < c.getContainerSize(); i++) {
						ItemStack st = c.getItem(i);
						if (!st.isEmpty()) actual.merge(st.getItem(), st.getCount(), Integer::sum);
					}
				}
			});
			AutoBuilder.LOG.info("CHECK {} containers expected {} actual {} restocks {}", plan.contents.size(), expected, actual, refills);
			if (!runs && !actual.equals(expected)) ok = false;
		}
		if (end.startsWith("DONE") && count[2] == 0 && name.startsWith("IKEA_v2_Farm") && plan.targets.values().stream().anyMatch(b -> b.is(net.minecraft.world.level.block.Blocks.KELP))) {
			// Test the harvest only after comparing the undisturbed build to the schematic.
			int before = server.computeOnServer(s -> harvestedKelp(s.overworld(), plan));
			server.runOnServer(s -> {
				ServerLevel world = s.overworld();
				for (long key : plan.targets.keySet()) {
					BlockPos pos = BlockPos.of(key);
					BlockState state = world.getBlockState(pos);
					if (state.is(net.minecraft.world.level.block.Blocks.LEVER))
						world.setBlockAndUpdate(pos, state.cycle(net.minecraft.world.level.block.LeverBlock.POWERED));
				}
			});
			ctx.waitTicks(1200);
			int after = server.computeOnServer(s -> harvestedKelp(s.overworld(), plan));
			AutoBuilder.LOG.info("HARVEST kelp at exit {} -> {}", before, after);
			ok &= after > before;
		}
		if (ok && name.equalsIgnoreCase("ikea_v5.litematic") && System.getenv("AB_HARVEST") != null) {
			// This fixture has no lever. Power the two front sticky pistons only after the comparison.
			int[] before = server.computeOnServer(s -> v5Output(s.overworld(), plan));
			List<BlockPos> inputs = List.of(plan.min.offset(2, 1, -1), plan.min.offset(11, 1, -1));
			server.runOnServer(s -> {
				ServerLevel l = s.overworld();
				for (BlockPos p : inputs) {
					if (!l.isEmptyBlock(p) || !l.getBlockState(p.south()).is(Blocks.STICKY_PISTON))
						throw new AssertionError("Unexpected V5 clock input at " + p);
				}
				for (BlockPos p : inputs) l.setBlockAndUpdate(p, Blocks.REDSTONE_BLOCK.defaultBlockState());
			});
			ctx.waitTicks(600);
			server.runOnServer(s -> {
				for (BlockPos p : inputs) s.overworld().removeBlock(p, false);
			});
			ctx.waitTicks(200);
			int[] after = server.computeOnServer(s -> v5Output(s.overworld(), plan));
			AutoBuilder.LOG.info("HARVEST V5 kelp at exits {} -> {} and {} -> {}", before[0], after[0], before[1], after[1]);
			ok &= after[0] > before[0] && after[1] > before[1];
		}
		if (dig || name.equals("eat")) {
			int[] food = server.computeOnServer(s -> {
				ServerPlayer pl = s.getPlayerList().getPlayers().getFirst();
				return new int[] {pl.getFoodData().getFoodLevel(), pl.getInventory().countItem(Items.COOKED_BEEF)};
			});
			AutoBuilder.LOG.info("FOOD level {}, beef left {} of 32", food[0], food[1]);
			ok &= food[0] > 13 && (natural || food[1] < 32);
		}
		if (dig) {
			int[] room = server.computeOnServer(s -> room(s.overworld(), plan));
			AutoBuilder.LOG.info("ROOM floor y {}, blocks left inside {}, holes in floor {}, holes in walls and ceiling {}", plan.min.getY(), room[0], room[1], room[2]);
			ok &= room[0] == 0 && room[1] == 0;
		}
		if (name.equals("clutch")) {
			int[] water = server.computeOnServer(s -> {
				int n = 0;
				for (BlockPos p : BlockPos.betweenClosed(cx - 30, GROUND - 1, -20, cx + 30, GROUND + 20, 40)) if (!s.overworld().getFluidState(p).isEmpty()) n++;
				return new int[] {n, s.getPlayerList().getPlayers().getFirst().getInventory().countItem(Items.WATER_BUCKET)};
			});
			AutoBuilder.LOG.info("CLUTCH water left in the world {}, water buckets {}", water[0], water[1]);
			ok &= water[0] == 0 && water[1] == 1;
		}
		report.add((ok ? "PASS " : "FAIL ") + name + ": " + count[0] + " blocks, " + count[1] + " wrong, " + count[2] + " extra (" + inside + " kept inside), " + crafters[0] / 9 + " crafters with " + crafters[1] + " locked slots, " + ticks + " ticks, min health " + minHealth + ", lowest y " + lowest + " | " + end);
		wrong.entrySet().stream().limit(60).forEach(e -> report.add("    " + e.getValue() + "x " + e.getKey()));
		where.stream().limit(15).forEach(w -> report.add("    " + w));
		wrong.entrySet().stream().filter(e -> e.getKey().startsWith("HARD") && !e.getKey().contains("water}")).limit(24).forEach(e -> AutoBuilder.LOG.info("WRONG {}x {}", e.getValue(), e.getKey()));
		where.stream().limit(8).forEach(e -> AutoBuilder.LOG.info("WRONG {}", e));
		if (SPEED == 1) Frames.report(name);
		AutoBuilder.LOG.info("RESULT {}", report.stream().filter(r -> !r.startsWith("    ")).reduce((a, b) -> b).orElse(""));
		int sx = plan.max.getX() + 8, sy = plan.max.getY() + 8, sz = plan.max.getZ() + 8;
		BlockPos mid = new BlockPos((plan.min.getX() + plan.max.getX()) / 2, plan.min.getY(), (plan.min.getZ() + plan.max.getZ()) / 2);
		server.runCommand("gamemode spectator @a");
		server.runCommand("tp @a " + sx + " " + sy + " " + sz + " facing " + mid.getX() + " " + mid.getY() + " " + mid.getZ());
		ctx.waitTicks(20);
		shot(ctx, name.replaceAll("[^A-Za-z0-9]", "_") + "_done");
		if (System.getenv("AB_KEEP") != null) {
			// The world gets opened in a normal game afterwards.
			server.runCommand("tick rate 20");
			server.runCommand("gamerule minecraft:random_tick_speed 3");
			server.runCommand("gamemode creative @a");
			ctx.waitTicks(20);
			server.runCommand("save-all flush");
			ctx.waitTicks(20);
		}
	}

	/** Dry land near x with the height of its ground. */
	private BlockPos surface(int x) {
		for (int cx = x; cx < x + 3000; cx += 64) {
			int at = cx;
			world.runCommand("tp @a " + (at + 8) + " 200 8");
			ctx.waitTicks(100);
			int y = world.computeOnServer(s -> {
				ServerLevel l = s.overworld();
				int h = l.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, at - 3, 2);
				BlockState g = l.getBlockState(new BlockPos(at - 3, h - 1, 2));
				AutoBuilder.LOG.info("LAND x {} y {} {} {}", at, h, g, l.getBiome(new BlockPos(at, h, 2)).getRegisteredName());
				return g.getFluidState().isEmpty() && g.is(net.minecraft.world.level.block.Blocks.GRASS_BLOCK) ? h : -999;
			});
			if (y != -999) return new BlockPos(at, y, 0);
		}
		throw new IllegalStateException("no land");
	}

	private static boolean wide, breaking;

	/** What a 3x3 pickaxe on a server does: the eight blocks around go too, across the direction the player looks in. */
	private static void breakAround(net.minecraft.world.level.Level l, net.minecraft.world.entity.player.Player who, BlockPos at) {
		if (breaking || !who.getMainHandItem().getHoverName().getString().contains("Amethyst")) return;
		breaking = true;
		var axis = net.minecraft.core.Direction.orderedByNearest(who)[0].getAxis();
		for (BlockPos p : BlockPos.betweenClosed(at.offset(-1, -1, -1), at.offset(1, 1, 1))) {
			BlockState s = l.getBlockState(p);
			if (p.get(axis) == at.get(axis) && !s.isAir() && s.getFluidState().isEmpty() && s.getDestroySpeed(l, p) >= 0) l.destroyBlock(p, true, who);
		}
		breaking = false;
	}

	private static int[] v5Output(ServerLevel world, Plan plan) {
		int[] counts = new int[2];
		for (int i = 0; i < counts.length; i++) {
			// Count items after they clear the north wall, including the ones that fell to ground level.
			var exit = new net.minecraft.world.phys.AABB(plan.min.offset(4 + 9 * i, -1, -12)).expandTowards(6, 19, 12);
			for (var drop : world.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, exit))
				if (drop.getItem().is(Items.KELP)) counts[i] += drop.getItem().getCount();
		}
		return counts;
	}

	private static int harvestedKelp(ServerLevel world, Plan plan) {
		// The two blue-ice lanes empty through the gates on the west end.
		var exit = new net.minecraft.world.phys.AABB(plan.min.offset(-8, -1, 6)).expandTowards(9, 4, 3);
		int total = world.getPlayers(p -> exit.contains(p.position())).stream()
			.mapToInt(p -> p.getInventory().countItem(Items.KELP)).sum();
		for (var drop : world.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, exit)) {
			if (drop.getItem().is(Items.KELP)) total += drop.getItem().getCount();
		}
		return total;
	}

	/** Blocks left in the room, holes in its floor, holes in its walls and ceiling. */
	private static int[] room(ServerLevel l, Plan plan) {
		BlockPos lo = plan.min.offset(-2, 0, -2);
		int nx = plan.max.getX() - lo.getX() + 3, ny = (plan.max.getY() - lo.getY() + 6) / 3 * 3, nz = plan.max.getZ() - lo.getZ() + 3;
		if (AutoBuilder.CONFIG.dig == 2) {
			nx = (nx + 2) / 3 * 3;
			nz = (nz + 2) / 3 * 3;
		}
		int[] n = new int[3];
		for (BlockPos p : BlockPos.betweenClosed(lo.offset(-1, -1, -1), lo.offset(nx, ny, nz))) {
			boolean in = p.getX() >= lo.getX() && p.getX() < lo.getX() + nx && p.getY() >= lo.getY() && p.getY() < lo.getY() + ny && p.getZ() >= lo.getZ() && p.getZ() < lo.getZ() + nz;
			BlockState s = l.getBlockState(p), t = plan.targets.get(p.asLong());
			if (in) {
				if (!s.isAir() && !s.is(net.minecraft.world.level.block.Blocks.TORCH) && (t == null || t.isAir())) {
					if (n[0]++ < 8) AutoBuilder.LOG.info("LEFT {} at {}", s, p.subtract(lo).toShortString());
				}
			} else if (s.isAir() || !s.getFluidState().isEmpty()) {
				// Edges and corners of the shell lead nowhere.
				int out = (p.getX() < lo.getX() || p.getX() >= lo.getX() + nx ? 1 : 0) + (p.getY() < lo.getY() || p.getY() >= lo.getY() + ny ? 1 : 0) + (p.getZ() < lo.getZ() || p.getZ() >= lo.getZ() + nz ? 1 : 0);
				if (out != 1) continue;
				if (p.getY() >= lo.getY() && n[2] < 8) AutoBuilder.LOG.info("HOLE at {}", p.subtract(lo).toShortString());
				n[p.getY() < lo.getY() ? 1 : 2]++;
			}
		}
		return n;
	}

	/** Logs every item that lies about or sits in a container where the schematic has none like it. */
	private static void strays(ServerLevel l, Plan plan, BlockPos corner, ServerPlayer player) {
		Map<String, Integer> out = new TreeMap<>();
		for (BlockPos p : BlockPos.betweenClosed(plan.min.offset(-6, -3, -6), plan.max.offset(6, 6, 6))) {
			if (!(l.getBlockEntity(p) instanceof net.minecraft.world.Container c)) continue;
			var want = plan.contents.get(p.asLong());
			for (int i = 0; i < c.getContainerSize(); i++) {
				ItemStack in = c.getItem(i);
				if (in.isEmpty() || want != null && want.values().stream().anyMatch(w -> in.is(w.item()))) continue;
				out.merge("in " + l.getBlockState(p).getBlock() + " " + p.subtract(corner).toShortString() + ": " + in.getItem(), in.getCount(), Integer::sum);
			}
		}
		for (var e : l.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, new net.minecraft.world.phys.AABB(player.blockPosition()).inflate(60)))
			out.merge("on the ground " + e.blockPosition().subtract(corner).toShortString() + ": " + e.getItem().getItem(), e.getItem().getCount(), Integer::sum);
		out.forEach((k, n) -> AutoBuilder.LOG.info("STRAY {}x {}", n, k));
	}

	/** Tools and scaffolding loose, all building material packed in shulker boxes. */
	private static void stockUp(ServerPlayer player, Map<Item, Integer> need) {
		var inv = player.getInventory();
		player.setHealth(20);
		inv.setItem(0, new ItemStack(Items.DIAMOND_PICKAXE));
		inv.setItem(1, new ItemStack(Items.DIAMOND_SHOVEL));
		inv.setItem(2, new ItemStack(Items.DIAMOND_AXE));
		inv.setItem(3, new ItemStack(Items.DIAMOND_HOE));
		if (need.size() > 15) inv.setItem(8, new ItemStack(Items.COOKED_BEEF, 32));
		inv.setItem(9, new ItemStack(Items.DIRT, 64));
		inv.setItem(10, new ItemStack(Items.DIRT, 64));
		List<ItemStack> stacks = new ArrayList<>();
		// Spare dirt in a box, as anyone would bring for something big.
		if (need.values().stream().mapToInt(n -> n).sum() > 1500) for (int i = 0; i < 6; i++) stacks.add(new ItemStack(Items.DIRT, 64));
		pack(inv, stacks, need, 11, 36);
	}

	/** What a player does when the builder asks for more: put the empty boxes away and bring what is still needed. */
	private static void refill(ServerPlayer player, Map<Item, Integer> need, boolean dirt) {
		var inv = player.getInventory();
		Map<Item, Integer> has = new java.util.HashMap<>();
		for (int i = 0; i < 36; i++) {
			ItemStack s = inv.getItem(i);
			var in = s.get(DataComponents.CONTAINER);
			boolean box = net.minecraft.world.level.block.Block.byItem(s.getItem()) instanceof net.minecraft.world.level.block.ShulkerBoxBlock;
			if (box && in != null) in.nonEmptyItemCopyStream().forEach(x -> has.merge(x.getItem(), x.getCount(), Integer::sum));
			if (box && (in == null || in.nonEmptyItemCopyStream().findAny().isEmpty()) && !need.containsKey(s.getItem())) inv.setItem(i, ItemStack.EMPTY);
			else has.merge(s.getItem(), s.getCount(), Integer::sum);
		}
		Map<Item, Integer> more = new java.util.HashMap<>();
		need.forEach((item, n) -> {
			int left = n - has.getOrDefault(item, 0);
			if (left > 0) more.put(item, left);
		});
		List<ItemStack> stacks = new ArrayList<>();
		if (dirt) for (int i = 0; i < 2; i++) stacks.add(new ItemStack(Items.DIRT, 64));
		AutoBuilder.LOG.info("REFILL dirt {} items {}", dirt, more);
		pack(inv, stacks, more, 9, 34);
	}

	private static void pack(net.minecraft.world.entity.player.Inventory inv, List<ItemStack> stacks, Map<Item, Integer> need, int slot, int end) {
		// Blocks before the bones that fill the chests.
		need.entrySet().stream().sorted(Map.Entry.comparingByValue()).forEach(e -> {
			Item item = e.getKey();
			for (int left = e.getValue(); left > 0; left -= item.getDefaultMaxStackSize()) stacks.add(new ItemStack(item, Math.min(left, item.getDefaultMaxStackSize())));
		});
		for (int i = 0; i < stacks.size() && slot < end; ) {
			if (!inv.getItem(slot).isEmpty()) {
				slot++;
				continue;
			}
			if (net.minecraft.world.level.block.Block.byItem(stacks.get(i).getItem()) instanceof net.minecraft.world.level.block.ShulkerBoxBlock) {
				inv.setItem(slot++, stacks.get(i++));
				continue;
			}
			List<ItemStack> in = new ArrayList<>();
			while (in.size() < 27 && i < stacks.size() && !(net.minecraft.world.level.block.Block.byItem(stacks.get(i).getItem()) instanceof net.minecraft.world.level.block.ShulkerBoxBlock)) in.add(stacks.get(i++));
			ItemStack box = new ItemStack(Items.SHULKER_BOX);
			box.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(in));
			inv.setItem(slot++, box);
		}
	}
}
