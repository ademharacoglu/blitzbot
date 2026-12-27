package dev.adem.autobuilder;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen;
import net.minecraft.client.player.KeyboardInput;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.CrafterMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.FlowerPotBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.ObserverBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** The builder. Runs once per client tick: decides what to do next, walks there and does it. */
public final class Bot implements PathFinder.World {
	public enum Status { IDLE, RUNNING, WAITING, PAUSED, DONE }

	/** SWEEP takes out what fell into containers, START places what sets the machine going. */
	private enum Phase { DIG, BLOCKS, WATER, FILL, CLEAN, LAVA, CLEAN_LAVA, SWEEP, START }

	enum Kind { PLACE, BREAK, CLICK, USE, FLUID, SCOOP, CRAFTER, FILL, SWEEP, APPROACH }

	record Work(BlockPos pos, Kind kind, Item item, BlockState want) {}

	private static final int MAX_ROUNDS = 4;
	/** What a scaffolding block costs in steps walked: sneak out, place it, come back and mine it. */
	private static final double PLACE_COST = 25;

	private final Minecraft mc = Minecraft.getInstance();
	public final Stock stock = new Stock(mc);
	private final BotInput input = new BotInput();
	private final Restock restock = new Restock(this, mc);

	private Plan plan;
	private Config cfg = new Config();
	private Status status = Status.IDLE;
	private Phase phase = Phase.BLOCKS;
	private String message = "";
	private boolean stopWanted;
	private LocalPlayer player;
	private Level level;
	private long tick;

	/** Cells of the schematic per height. */
	private final Int2ObjectMap<LongArrayList> layers = new Int2ObjectOpenHashMap<>();
	private int layer, round;
	// Fill exposed containers before placing the floor, wiring or water above them.
	private Integer fillLayer;
	private final Set<Integer> loadedLayers = new HashSet<>();
	private boolean retriedFill;
	private boolean progressThisRound, postponed;
	/** Highest layer, counting the ones that redstone parts wait. */
	private int lastLayer;
	private int walkFails;

	/** Cells that could not be placed yet and wait for a neighbour or the next round. */
	private final LongOpenHashSet deferred = new LongOpenHashSet();
	public final LongLinkedOpenHashSet failed = new LongLinkedOpenHashSet();
	private final LongOpenHashSet craftersDone = new LongOpenHashSet();
	public final LongLinkedOpenHashSet scaffolds = new LongLinkedOpenHashSet();
	/** Statue mode: scaffolding inside the build. It is not taken down again. */
	private final LongOpenHashSet kept = new LongOpenHashSet();
	private final LongOpenHashSet placed = new LongOpenHashSet();
	private final Long2IntOpenHashMap attempts = new Long2IntOpenHashMap();
	/** Tick until which the server's answer for a cell is awaited. */
	private final Long2LongOpenHashMap busy = new Long2LongOpenHashMap();
	private final Long2ObjectOpenHashMap<BlockState> busyState = new Long2ObjectOpenHashMap<>();
	public final Map<Item, Integer> missing = new HashMap<>();
	private final Map<Item, Integer> missingNow = new HashMap<>();
	private boolean skipMissing;

	public Map<Item, Integer> needed = new HashMap<>();
	private Set<Item> soon = new HashSet<>();
	public int total, done;

	public List<PathFinder.Step> path = List.of();
	public int step;
	private int stepTicks;
	private BlockPos standing = BlockPos.ZERO;
	private Work goal;
	private boolean lowOk, goalLow;
	/** A block that is about to be clicked once the look direction has settled, and since when it is right. */
	private Work turning;
	private boolean turningGoal;
	private Vec3 turningAt;
	private BlockPos turningPos;
	private int turnTicks, steady;
	/** Items of schematic blocks that were broken to set them right, to be picked up again, and how often each was tried. */
	private final Set<Item> dropped = new HashSet<>();
	private final Map<Integer, Integer> dropTries = new HashMap<>();
	private BlockPos mining;
	private int mineTicks;
	private long nextAction, lastProgress;
	private boolean guard;
	private Vec3 moveTo;
	private boolean jump;
	private Vec3 look;
	private boolean fast, onTheWay;
	private final Camera camera = new Camera();
	/** Cells already right that are now too far away to be loaded. */
	private final LongOpenHashSet seenDone = new LongOpenHashSet();
	/** Placed or mined cells, with the tick at which the server must have agreed or taken it back. */
	private final Long2LongOpenHashMap placedCheck = new Long2LongOpenHashMap(), minedCheck = new Long2LongOpenHashMap();
	private int refused;
	/** Spot at the edge from which the side of the block underfoot can be clicked. */
	private Vec3 lean;
	private int leanTicks;
	private boolean sneak;
	/** Cells for which no click was found from here, with the tick until which not to try again. */
	private final Long2LongOpenHashMap hushed = new Long2LongOpenHashMap();
	/** Where the build was started: the way back to it is kept open while cleaning up. */
	private BlockPos home = BlockPos.ZERO;
	private final LongOpenHashSet cleanTried = new LongOpenHashSet(), tidied = new LongOpenHashSet();
	private int cleanTrips, homeTries;
	private boolean gentle;
	private long spent, ticksRun, worst;
	/** Scaffolding blocks placed since the start. */
	public int scaffoldsPlaced;
	private double fallStart;
	private boolean plannedFall;
	private final Long2LongOpenHashMap blockedDig = new Long2LongOpenHashMap();
	/** How often a finished block of the build was broken as a way through. */
	private final Long2IntOpenHashMap shortcuts = new Long2IntOpenHashMap();
	private final Map<Long, Set<BlockPos>> pourPositions = new HashMap<>();

	// ---- control ----

	public Status status() {
		return status;
	}

	public Plan plan() {
		return plan;
	}

	public boolean isRunning() {
		return status == Status.RUNNING || status == Status.WAITING;
	}

	public boolean guardEdges() {
		return isRunning() && guard;
	}

	public String message() {
		return message;
	}

	public void setPlan(Plan p) {
		Turns.cancel();
		if (planner != null) planner.stop = true;
		if (isRunning()) halt(Status.IDLE, "");
		plan = p;
		cfg = AutoBuilder.CONFIG;
		ticksRun = 0;
		elapsed = 0;
		done = total = 0;
		loadUnits = loadLeft = initialWork = 0;
		remaining = -1;
		needed = Map.of();
		given.clear();
		lacking.clear();
		planner = null;
		well.clear();
		sourceIce.clear();
		icePlaced = restock.reuses = 0;
		status = Status.IDLE;
		message = "";
		failed.clear();
		scaffolds.clear();
		kept.clear();
		placed.clear();
		craftersDone.clear();
		seenDone.clear();
		filled.clear();
		layers.clear();
		missing.clear();
		if (p != null && mc.level != null && mc.player != null) {
			level = mc.level;
			player = mc.player;
			reindex();
			recountNeeds();
		}
	}

	/** Call after the plan was moved or turned, or when the platform under it changed. */
	public void planMoved() {
		if (plan != null) plan.rebuild();
		setPlan(plan);
	}

	public void toggle() {
		if (status == Status.WAITING) skipMissing = true;
		else if (isRunning()) stop();
		else start();
	}

	/** The pause key: stops, also while waiting for items, and carries on from there when pressed again. */
	public void pause() {
		if (isRunning()) stop();
		else if (status == Status.PAUSED) start();
	}

	void disable() {
		if (isRunning()) halt(Status.PAUSED, restock.active()
			? "Off. Check for a shulker before continuing." : "Off. Enable in Options to continue.");
	}

	void disconnect() {
		if (plan == null && level == null && player == null) return;
		setPlan(null);
		level = null;
		player = null;
	}

	public void start() {
		if (!AutoBuilder.enabled(mc)) return;
		Turns.cancel();
		if (plan != null && level != mc.level) {
			message = "Reload the schematic in this world first";
			return;
		}
		if (plan == null) {
			message = "Load a schematic first";
			return;
		}
		String no = Servers.refusal(mc);
		if (no != null) {
			message = no;
			return;
		}
		cfg = AutoBuilder.CONFIG;
		boolean resumed = status == Status.PAUSED && player == mc.player && level == mc.level;
		if (cfg.dig > 0 && !resumed) {
			if (mc.level.dimension() != Level.OVERWORLD) {
				message = "Digging a room only works in the overworld";
				return;
			}
			if (Digger.lower(plan)) planMoved();
			digger = new Digger(this, mc, plan, cfg.dig == 2);
		} else if (!resumed) {
			digger = null;
		}
		if (mc.level.isOutsideBuildHeight(plan.min) || mc.level.isOutsideBuildHeight(plan.max)
			|| !mc.level.getWorldBorder().isWithinBounds(plan.min) || !mc.level.getWorldBorder().isWithinBounds(plan.max)) {
			message = "Move the schematic inside the world border and build height";
			return;
		}
		boolean again = !resumed || !failed.isEmpty();
		player = mc.player;
		level = mc.level;
		status = Status.RUNNING;
		lastAt = null;
		stopWanted = false;
		skipMissing = dry = false;
		message = "";
		failed.clear();
		attempts.clear();
		busy.clear();
		railAt.clear();
		rails = null;
		blockedDig.clear();
		shortcuts.clear();
		slabEdge = null;
		paver = null;
		paveAt = 0;
		pickupUntil = 0;
		pourPositions.clear();
		placedCheck.clear();
		minedCheck.clear();
		refused = 0;
		if (!resumed) {
			prof.clear();
			clutched = null;
			recovering = false;
			drops.clear();
		}
		opened = null;
		if (again) fetched = null;
		turning = null;
		if (!resumed) {
			filled.clear();
			lacking.clear();
			given.clear();
			craftersDone.clear();
			round = reviews = 0;
			home = feetCell();
			dug = digger == null;
			started = starters = sweepBack = sweptAll = filling = wetDone = lavaDone = false;
			dump = null;
			sweeps = 0;
			dirty = null;
		containerCheck = null;
			wasRight.clear();
			tainted.clear();
			machine = plan.targets.values().stream().anyMatch(t -> t.getBlock() instanceof net.minecraft.world.level.block.piston.PistonBaseBlock);
			spent = ticksRun = worst = 0;
			elapsed = 0;
			remaining = -1;
			scaffoldsPlaced = 0;
			span.clear();
		}
		dropped.clear();
		dropTries.clear();
		walkFails = scoopFails = 0;
		missSince = noScoop = nextAction = 0;
		lastProgress = tick;
		hushed.clear();
		if (!resumed) makeWell();
		if (resumed && again) reviews = 0;
		reindex();
		if (planner == null) {
			planner = new Planner(plan, player, new Planner.Order() {
				@Override
				public int layerOf(BlockPos p, BlockState t) {
					return Bot.this.layerOf(p, t);
				}

				@Override
				public boolean isTank(BlockPos p) {
					return tanks.contains(p.asLong());
				}
			}, cfg.dig > 0, new LongOpenHashSet(lids.keySet()));
			planning = true;
		}
		// Carrying on keeps the layer and what was put off, or a trip cut short would be planned anew every time.
		if (again) beginPhase(dug ? Phase.BLOCKS : Phase.DIG);
		recountNeeds();
		if (!resumed) {
			initialWork = outstanding();
			countdownRate = 1;
			estimateSpeed = cfg.blocksPerSecond;
			remaining = forecast(initialWork);
			stock.recount();
			noteNotBrought();
		} else if (fetched != null) {
			// A pause can interrupt the walk to a box. Finish that trip before returning to the build.
			stock.recount();
			fetched = refresh(fetched);
			if (fetched != null && !cheapToGet(fetched) && stock.has(fetched.item))
				restock.begin(fetched.item, fetched.kind == Kind.FILL ? fetched.pos : null);
		}
		player.input = input;
	}

	/** Stops as soon as it is safe; a shulker box standing in the world is picked up first. */
	public void stop() {
		if (!isRunning() || stopWanted) return;
		Turns.cancel();
		stopWanted = true;
		settleTicks = 0;
		restock.cancel();
		message = restock.active() ? "Picking up the shulker box, then pausing" : "Pausing";
	}

	private int settleTicks;

	/** Gets off the edge and out of the air before the player has the controls again. */
	private void settle() {
		if (player.containerMenu != player.inventoryMenu) Hand.close(player);
		opened = null;
		if (mining != null) Hand.stopDestroyBlock();
		mining = null;
		clearPath();
		BlockPos c = feetCell();
		if (player.onGround()) {
			moveTo = Vec3.atBottomCenterOf(c);
			sneak = overEdge();
		}
		boolean still = player.getDeltaMovement().horizontalDistance() < 0.03;
		if (player.onGround() && still && centred(c, 0.25) || ++settleTicks > 40) {
			halt(Status.PAUSED, "Press " + AutoBuilder.pauseKey.getTranslatedKeyMessage().getString() + " to continue");
		}
	}

	// Estimate in equivalent placements. Trips to the box cost much more than the two clicks per stack.
	private long loadUnits, loadLeft, initialWork;
	private int estimateSpeed;
	private double remaining = -1, countdownRate = 1;

	private long outstanding() {
		return Math.max(0, total - done) + loadLeft + Math.max(0, plan.crafterSlots.size() - craftersDone.size())
			+ (cfg.cleanScaffold ? 2L * scaffolds.size() : 0);
	}

	public int percent() {
		if (status == Status.DONE) return 100;
		if (plan == null || total == 0) return 0;
		long all = total + loadUnits + plan.crafterSlots.size();
		return (int) Math.clamp(100 * (all - outstanding()) / all, 0, 99);
	}

	private double slower() {
		return Tempo.gap(cfg) - 1;
	}

	/** Ticks for a block in a wide layer. */
	private static final double OPEN = 1.5;

	private double forecast(long work) {
		double pace = looking() ? cfg.paceLooking : cfg.pace;
		if (pace <= 0) pace = looking() ? 20 : 11;
		return work * (plan.open * OPEN + (1 - plan.open) * Math.clamp(pace, 3, 80) + slower());
	}

	private void learnPace() {
		if (initialWork < 200 || plan.open > 0.7) return;
		double p = Math.clamp(((double) ticksRun / initialWork - slower() - plan.open * OPEN) / (1 - plan.open), 3, 80);
		if (looking()) cfg.paceLooking = cfg.paceLooking == 0 ? p : (cfg.paceLooking + p) / 2;
		else cfg.pace = cfg.pace == 0 ? p : (cfg.pace + p) / 2;
		cfg.save();
	}

	// Only the tick loop advances this clock. A render, pause or supply stop never changes the ETA.
	private void advanceClock() {
		if (status != Status.RUNNING || mc.isPaused()) return;
		ticksRun++;
		elapsed += 1 / Tempo.rate();
		if (estimateSpeed != cfg.blocksPerSecond) {
			estimateSpeed = cfg.blocksPerSecond;
			remaining = forecast(outstanding());
			countdownRate = 1;
		}
		remaining = Math.max(0, remaining - countdownRate);
		if (ticksRun % 100 != 0) return;
		long left = outstanding(), completed = initialWork - left;
		if (completed < 10) return;
		double measured = (double) ticksRun * left / completed;
		double weight = Math.min(1, completed / (double) Math.max(50, initialWork / 3));
		double target = forecast(left) * (1 - weight) + measured * weight;
		// Correct optimism by slowing the countdown, never by jumping back and forth.
		double correction = Math.clamp((target - remaining) * 0.12, -Math.max(60, remaining * 0.025), 90);
		countdownRate = Math.clamp(1 - correction / 100, 0.1, 5);
	}

	static String duration(long seconds) {
		return seconds >= 3600 ? String.format(java.util.Locale.ROOT, "%dh %02dm", seconds / 3600, seconds / 60 % 60)
			: String.format(java.util.Locale.ROOT, "%dm %02ds", seconds / 60, seconds % 60);
	}

	public String timeLeft() {
		if (plan == null) return "";
		if (status == Status.DONE) return "Took " + duration((long) elapsed);
		if (status != Status.IDLE && !dug) return "Digging";
		long seconds = (long) Math.ceil(status == Status.IDLE ? forecast(outstanding()) / Math.max(Tempo.NORMAL, Tempo.limit(mc, cfg)) : remaining / Tempo.rate());
		if (outstanding() == 0 && status == Status.RUNNING) return "Checking";
		return seconds < 60 ? "< 1 min left" : "~" + duration(seconds) + " left";
	}

	String containerProgress() {
		return !cfg.fillContainers || plan.contents.isEmpty() ? "" : filled.size() + "/" + plan.contents.size() + " filled";
	}

	public long estimatedTicksLeft() {
		return status == Status.DONE ? 0 : (long) Math.ceil(remaining);
	}

	public int icePlacements() { return icePlaced; }
	public int shulkerReuses() { return restock.reuses; }

	public long ticksRun() {
		return ticksRun;
	}

	/** Seconds this build has been going, pauses left out. */
	private double elapsed;

	long seconds() {
		return (long) elapsed;
	}

	/** The layer in work while blocks are placed, else far below. */
	int layerNow() {
		return phase == Phase.BLOCKS && isRunning() ? layer : Integer.MIN_VALUE;
	}

	int filledContainers() {
		return filled.size();
	}

	boolean restocking() {
		return restock.active();
	}

	/** Scaffolding that statue mode leaves inside the build. */
	public int keptInside() {
		return kept.size();
	}

	/** The block being worked on, for the overlay. */
	public BlockPos workTarget() {
		return mining != null ? mining : goal != null ? goal.pos : null;
	}

	public String activity() {
		if (planning) return "Planning the order, " + planner.percent() + "%";
		if (restock.active()) return restock.activity();
		if (phase == Phase.FILL) return "Filling containers";
		if (phase == Phase.DIG) return digger.activity();
		if (phase == Phase.SWEEP) return "Taking stray items out of containers";
		if (phase == Phase.START) return "Placing the power source last";
		if (phase == Phase.CLEAN || phase == Phase.CLEAN_LAVA) return "Removing scaffolding, " + scaffolds.size() + " left";
		String what = phase == Phase.BLOCKS ? "Building" : phase == Phase.WATER ? "Placing water" : "Placing lava";
		return what + ", layer " + (Math.min(layer, plan.max.getY()) - plan.min.getY() + 1) + " of " + (plan.max.getY() - plan.min.getY() + 1);
	}

	public String debug() {
		return status + " " + phase + " layer " + layer + " round " + round + " goal " + goal + " mining " + mining + " step " + step + "/" + path.size()
			+ (step < path.size() ? " " + path.get(step) : "") + " restock " + restock + " deferred " + deferred.size() + " scaffolds " + scaffolds.size()
			+ " done " + done + "/" + total + " at " + (player == null ? null : player.position()) + " " + message
			+ String.format(java.util.Locale.ROOT, " [tick avg %.2f ms, worst %.1f ms, scaffolding used %d, loose %d, free %d, dirt %d]", spent / 1e6 / Math.max(1, ticksRun), worst / 1e6, scaffoldsPlaced, player == null ? 0 : stock.scaffoldCount(needed), player == null ? 0 : stock.freeSlots(), player == null ? 0 : stock.total(Items.DIRT)) + " ice " + icePlaced + " box reuses " + restock.reuses + " missing " + missing + (digger == null ? "" : " digger " + digger) + " " + prof;
	}

	private final Map<String, Integer> prof = new java.util.TreeMap<>();

	private void prof(String s) {
		prof.merge(s, 1, Integer::sum);
	}

	void halt(Status end, String why) {
		Turns.cancel();
		thrifty = false;
		stopEating();
		status = end;
		message = why;
		clearPath();
		restock.reset();
		if (mining != null) Hand.stopDestroyBlock();
		mining = null;
		guard = false;
		if (mc.player != null && mc.player.input == input) mc.player.input = new KeyboardInput(mc.options);
		if (mc.player == player && opened != null && player != null && player.containerMenu != player.inventoryMenu) Hand.close(player);
		opened = null;
	}

	/** Works out the order before the first block, and which blocks have to wait for others after that. */
	private Planner planner;
	private boolean planning;

	// Keep a one-block recess beside low ceiling fittings so the player can see the underside.
	private final Map<Long, BlockPos> lowAccess = new HashMap<>();
	private final Long2IntOpenHashMap ceilingTries = new Long2IntOpenHashMap();

	private void reserveAccess(BlockPos p, BlockState t) {
		if (p.getY() != plan.min.getY() + 1 || !(States.hangs(t)
				|| t.getOptionalValue(BlockStateProperties.FACING).orElse(null) == Direction.DOWN
				&& (t.is(Blocks.END_ROD) || t.getBlock() instanceof net.minecraft.world.level.block.LightningRodBlock || t.getBlock() instanceof net.minecraft.world.level.block.ShulkerBoxBlock
					|| t.getBlock() instanceof net.minecraft.world.level.block.AmethystClusterBlock))) return;
		for (Direction d : Direction.Plane.HORIZONTAL) {
			BlockPos q = p.relative(d).below();
			BlockState floor = targetAt(q);
			if (floor == null || floor.hasBlockEntity() || !floor.isCollisionShapeFullBlock(level, q) || !level.getBlockState(q).isAir()) continue;
			if (isTarget(q.above()) || isTarget(q.above(2)) || lowAccess.containsKey(q.asLong())) continue;
			if (loaded(q) && (!level.getBlockState(q.below()).isCollisionShapeFullBlock(level, q.below())
					|| PathFinder.isHazard(level.getBlockState(q.below())))) continue;
			lowAccess.put(q.asLong(), p);
			break;
		}
	}

	private boolean held(long key) {
		BlockPos fitting = lowAccess.get(key);
		if (phase == Phase.BLOCKS && fitting != null && !failed.contains(fitting.asLong()) && !isBuilt(fitting)) return true;
		// Filling tanks and containers in between must not bridge it shut either.
		if (planner == null || round > 1 || !planner.holds.containsKey(key)) return false;
		for (long k : planner.holds.get(key)) {
			BlockPos p = BlockPos.of(k);
			if (!failed.contains(k) && !States.placedRight(level, p, level.getBlockState(p), plan.targets.get(k), false)) return true;
		}
		return false;
	}

	private void reindex() {
		layers.clear();
		calm = plan.targets.values().stream().noneMatch(t -> t.isSignalSource() || States.delay(t) == 1 || States.delay(t) == 2 || t.is(Blocks.LAVA) || t.is(Blocks.FIRE));
		findTanks();
		lowAccess.clear();
		ceilingTries.clear();
		lastLayer = plan.max.getY();
		for (Long2ObjectMap.Entry<BlockState> e : plan.targets.long2ObjectEntrySet()) {
			if (e.getValue().isAir() && !cfg.clearArea) continue;
			reserveAccess(BlockPos.of(e.getLongKey()), e.getValue());
			int at = layerOf(BlockPos.of(e.getLongKey()), e.getValue());
			lastLayer = Math.max(lastLayer, at);
			layers.computeIfAbsent(at, y -> new LongArrayList()).add(e.getLongKey());
		}
		findLids();
		cacti = plan.targets.values().stream().anyMatch(t -> t.is(Blocks.CACTUS));
		pool = !well.isEmpty() || plan.targets.long2ObjectEntrySet().stream().anyMatch(e -> isPool(BlockPos.of(e.getLongKey()), e.getValue()));
	}

	/** A tank cannot be filled without its walls, so pistons in them do not wait. */
	private int delay(BlockPos p, BlockState t) {
		boolean wall = t.getBlock() instanceof net.minecraft.world.level.block.piston.PistonBaseBlock && Direction.Plane.HORIZONTAL.stream().anyMatch(d -> tanks.contains(p.relative(d).asLong()));
		return wall || calm && t.getBlock() instanceof net.minecraft.world.level.block.TntBlock ? 0 : States.delay(t);
	}

	/** Nothing in the build can set off its TNT, so that is a block like any other. */
	private boolean calm;

	/** The layer a block is placed with. An observer goes in with its surroundings, before they close around it, unless its pulse could reach a piston that is there by then. */
	private int layerOf(BlockPos p, BlockState t) {
		if (planner != null && planner.moved.containsKey(p.asLong())) return planner.moved.get(p.asLong());
		// What hangs goes in with the block that holds it.
		BlockPos up = p;
		BlockState hook = t;
		while (hook != null && hangs(up, hook)) hook = targetAt(up = up.above());
		if (hook != null && !hook.isAir() && !up.equals(p)) return layerOf(up, hook);
		int at = p.getY() + delay(p, t);
		if (at == p.getY() || !(t.getBlock() instanceof ObserverBlock)) return at;
		BlockPos out = p.relative(t.getValue(ObserverBlock.FACING).getOpposite());
		for (Direction d : Direction.values()) {
			for (BlockPos q = out.relative(d), end = q.below(2); !q.equals(end); q = q.below()) {
				BlockState o = targetAt(q);
				if (o != null && !(o.getBlock() instanceof ObserverBlock) && States.delay(o) > 1 && q.getY() + delay(q, o) <= p.getY()) return at;
			}
		}
		BlockState o = targetAt(out);
		return o != null && !(o.getBlock() instanceof ObserverBlock) && States.delay(o) > 1 && out.getY() + delay(out, o) <= p.getY() ? at : p.getY();
	}

	private boolean hangs(BlockPos p, BlockState t) {
		if (States.hangs(t)) return true;
		if (!(t.getBlock() instanceof net.minecraft.world.level.block.ChainBlock && t.getValue(BlockStateProperties.AXIS) == Direction.Axis.Y || t.is(Blocks.END_ROD) && t.getValue(BlockStateProperties.FACING) == Direction.DOWN)) return false;
		BlockState under = targetAt(p.below());
		return under == null || under.isAir() || hangs(p.below(), under);
	}

	/** What an observer watches from below would shut it in, so the observer goes first when nothing behind it can react yet. */
	private boolean lookingUp(BlockPos p, BlockState t) {
		return t.getValue(ObserverBlock.FACING) == Direction.UP && layerOf(p, t) == p.getY();
	}

	private boolean pool, cacti;

	/** A trough of scaffolding with water that renews itself, made beside the build when it has no pool to refill the buckets from. */
	private final LongOpenHashSet well = new LongOpenHashSet();
	private boolean wellShut;

	private final LongOpenHashSet sourceIce = new LongOpenHashSet();
	private int icePlaced;
	private boolean prefersIce() {
		return cfg.useIce && !stock.creative() && stock.total(Items.ICE) > 0;
	}

	// Match IceBlock.playerDestroy. Check the actual floor again just before placing.
	private boolean canMelt(BlockPos p, boolean planning) {
		BlockState floor = planning ? targetAt(p.below()) : null;
		if (floor == null || floor.isAir()) floor = level.getBlockState(p.below());
		return (floor.is(net.minecraft.tags.BlockTags.ICE_MELTS_WHEN_DESTROYED_ABOVE) || floor.liquid())
			&& !level.environmentAttributes().getValue(net.minecraft.world.attribute.EnvironmentAttributes.WATER_EVAPORATES, p);
	}

	private Work waterSource(BlockPos p, BlockState want) {
		if (canMelt(p, false) && (prefersIce() || cfg.useIce && !stock.has(Items.WATER_BUCKET) && !stock.has(Items.BUCKET))) {
			return with(p, Kind.PLACE, List.of(Items.ICE), Blocks.ICE.defaultBlockState());
		}
		return with(p, Kind.FLUID, List.of(Items.WATER_BUCKET), want);
	}

	private void makeWell() {
		if (!well.isEmpty() || stock.creative() || cfg.dig > 0) return;
		stock.recount();
		int wet = 0, have = stock.total(Items.WATER_BUCKET);
		for (Long2ObjectMap.Entry<BlockState> e : plan.targets.long2ObjectEntrySet()) {
			BlockPos p = BlockPos.of(e.getLongKey());
			if (isPool(p, e.getValue())) return;
			if (!States.isAutomatic(e.getValue()) && States.wantsWater(e.getValue()) && !(loaded(p) && States.done(level, p, level.getBlockState(p), e.getValue(), false))) wet++;
		}
		Item dirt = stock.scaffoldItem(needed, true) != null ? stock.scaffoldItem(needed, true) : stock.scaffoldItem(needed, false);
		if (prefersIce()) wet -= stock.total(Items.ICE);
		if (have < 3 || wet <= have + stock.total(Items.BUCKET) || dirt == null) return;
		BlockPos best = null;
		Direction.Axis way = null;
		double bestDist = Double.MAX_VALUE;
		for (BlockPos c : BlockPos.betweenClosed(plan.min.offset(-12, 0, -12), new BlockPos(plan.max.getX() + 12, plan.min.getY() + 3, plan.max.getZ() + 12))) {
			for (Direction.Axis a : new Direction.Axis[] {Direction.Axis.X, Direction.Axis.Z}) {
				double d = c.distSqr(home);
				if (d < bestDist && roomForWell(c, a)) {
					bestDist = d;
					best = c.immutable();
					way = a;
				}
			}
		}
		AutoBuilder.LOG.info("WELL at {} for {} of water with {} buckets", best, wet, have);
		if (best == null) return;
		BlockState wall = Block.byItem(dirt).defaultBlockState();
		for (int i = -2; i <= 2; i++) for (int j = -1; j <= 1; j++) {
			if (Math.abs(i) == 2 && j != 0) continue;
			BlockPos p = way == Direction.Axis.X ? best.offset(i, 0, j) : best.offset(j, 0, i);
			well.add(p.asLong());
			plan.targets.put(p.asLong(), Math.abs(i) < 2 && j == 0 ? Blocks.WATER.defaultBlockState() : wall);
		}
		wellShut = false;
	}

	private boolean roomForWell(BlockPos c, Direction.Axis way) {
		for (int i = -2; i <= 2; i++) for (int j = -1; j <= 1; j++) {
			BlockPos p = way == Direction.Axis.X ? c.offset(i, 0, j) : c.offset(j, 0, i);
			if (p.getX() > plan.min.getX() - 3 && p.getX() < plan.max.getX() + 3 && p.getZ() > plan.min.getZ() - 3 && p.getZ() < plan.max.getZ() + 3) return false;
			if (!loaded(p) || !level.getBlockState(p).canBeReplaced() || !level.getFluidState(p).isEmpty() || !level.getBlockState(p.above()).isAir() || !level.getBlockState(p.above(2)).isAir()) return false;
			if (!level.getBlockState(p.below()).isCollisionShapeFullBlock(level, p.below()) || level.getBlockState(p.below()).hasBlockEntity()) return false;
		}
		return true;
	}

	/** First fills the water with scaffolding, so none runs out, then leaves all of it to the cleanup. True while there is something to do. */
	private boolean closeWell() {
		if (!wellShut) {
			wellShut = true;
			BlockState wall = null;
			for (long k : well) if (!States.isWet(plan.targets.get(k))) wall = plan.targets.get(k);
			for (long k : well) plan.targets.put(k, wall);
			reindex();
			beginPhase(Phase.BLOCKS);
			return true;
		}
		for (long k : well) {
			if (!level.getBlockState(BlockPos.of(k)).canBeReplaced()) scaffolds.add(k);
			placed.remove(k);
			plan.targets.remove(k);
		}
		well.clear();
		reindex();
		return false;
	}

	private boolean isPool(BlockPos p, BlockState t) {
		if (!States.isFluidTarget(t) || !States.isWet(t)) return false;
		BlockState under = targetAt(p.below());
		return under != null && (under.isSolid() || States.isWet(under)) && Direction.Plane.HORIZONTAL.stream().filter(d -> isWet(p.relative(d))).count() >= 2;
	}

	/** Blocks that would seal in cells still to be filled with water, and what is behind them. They are placed right after that. */
	private final Long2ObjectOpenHashMap<LongArrayList> lids = new Long2ObjectOpenHashMap<>();
	/** Those that wait for lava instead of water. */
	private final LongOpenHashSet lavaLids = new LongOpenHashSet();
	/** The water, the lava has been placed once, so nothing is left open for it any more. */
	private boolean wetDone, lavaDone;

	/** What closes this cell after pouring, when all of it is still in a shulker box. */
	private Item lidToFetch(long cell) {
		if (stock.creative()) return null;
		for (var e : lids.long2ObjectEntrySet()) {
			if (!e.getValue().contains(cell)) continue;
			BlockState t = targetAt(BlockPos.of(e.getLongKey()));
			if (t == null || States.sameBlock(level.getBlockState(BlockPos.of(e.getLongKey())).getBlock(), t.getBlock())) continue;
			for (Item i : States.itemsFor(t)) if (stock.loose(i) == 0 && stock.total(i) > 0) return i;
		}
		return null;
	}

	/** A lid that still has to wait for its fluid. */
	private boolean heldOpen(long key) {
		LongArrayList cells = lids.get(key);
		if (cells == null) return false;
		if (lavaLids.contains(key)) return !lavaDone;
		// Closed over an empty cell, nothing could ever be poured in there again.
		return !wetDone || reviews < 3 && !skipMissing && cells.longStream().anyMatch(this::unfilledAt);
	}

	private boolean isWet(BlockPos p) {
		BlockState t = targetAt(p);
		return t != null && States.isWet(t);
	}

	/** The blocks between a cell and the open in one direction, or null when something there cannot wait. */
	private LongArrayList inTheWay(BlockPos p, Direction d) {
		LongArrayList out = new LongArrayList();
		for (int i = 1; i <= 5; i++) {
			BlockPos q = p.relative(d, i);
			BlockState t = targetAt(q);
			if (t == null || t.isAir() || States.isWet(t) || t.getBlock() instanceof LiquidBlock) continue;
			if (States.isAutomatic(t) || t.hasBlockEntity() || t.isSignalSource() || t.is(Blocks.REDSTONE_WIRE) || t.getBlock() instanceof net.minecraft.world.level.block.DiodeBlock
				|| t.getBlock() instanceof net.minecraft.world.level.block.piston.PistonBaseBlock) return null;
			out.add(q.asLong());
		}
		return out;
	}

	private void addPlannedLids() {
		if (planner != null) planner.lids.forEach((k, v) -> lids.computeIfAbsent((long) k, x -> new LongArrayList()).addAll(v));
	}

	private void findLids() {
		lids.clear();
		lavaLids.clear();
		// Lava comes last, so a lid that holds back both waits for it.
		earlyLava.clear();
		int wet = findLids(false), hot = findLids(true);
		addPlannedLids();
		AutoBuilder.LOG.info("LIDS {} for {} wet cells and {} of lava", lids.size(), wet, hot);
	}

	/** Lava that is poured as soon as its walls stand, before anything goes on top. */
	private final LongOpenHashSet earlyLava = new LongOpenHashSet();

	/** Closed below and on every side, or by more of the same. */
	private boolean basin(BlockPos p) {
		for (Direction d : Direction.values()) {
			if (d == Direction.UP) continue;
			BlockState t = targetAt(p.relative(d));
			if (t == null || t.canBeReplaced() && !t.is(Blocks.LAVA)) return false;
		}
		return true;
	}

	/** The lava cells next to each other around this one. */
	private List<BlockPos> pond(BlockPos p) {
		List<BlockPos> out = new ArrayList<>(List.of(p));
		for (int i = 0; i < out.size() && out.size() < 64; i++) for (Direction d : Direction.Plane.HORIZONTAL) {
			BlockPos q = out.get(i).relative(d);
			if (earlyLava.contains(q.asLong()) && !out.contains(q)) out.add(q);
		}
		return out;
	}

	private boolean basinStands(BlockPos p) {
		for (Direction d : Direction.values()) {
			if (d == Direction.UP) continue;
			BlockState t = targetAt(p.relative(d));
			if (t == null || !t.is(Blocks.LAVA) && (level.getBlockState(p.relative(d)).canBeReplaced() || scaffolds.contains(p.relative(d).asLong()))) return false;
		}
		return true;
	}

	private int findLids(boolean lava) {
		LongOpenHashSet open = new LongOpenHashSet();
		List<BlockPos> wet = new ArrayList<>();
		for (Long2ObjectMap.Entry<BlockState> e : plan.targets.long2ObjectEntrySet()) {
			BlockState t = e.getValue();
			if (lava ? t.is(Blocks.LAVA) && !States.isAutomatic(t) : States.isWet(t) && !tanks.contains(e.getLongKey())) wet.add(BlockPos.of(e.getLongKey()));
		}
		Direction[] ways = {Direction.SOUTH, Direction.NORTH, Direction.EAST, Direction.WEST, Direction.UP};
		for (BlockPos p : wet) for (Direction d : ways) {
			LongArrayList l = inTheWay(p, d);
			if (l == null || !l.isEmpty()) continue;
			open.add(p.asLong());
			for (Direction s : Direction.Plane.HORIZONTAL) open.add(p.relative(s).asLong());
		}
		for (BlockPos p : wet) {
			// A high reservoir is reachable while its walls are going up. Opening a side
			// later lets lava run through the gap and into the route to the next source.
			if (lava && basin(p)) {
				earlyLava.add(p.asLong());
				continue;
			}
			if (open.contains(p.asLong())) continue;
			LongArrayList best = null;
			for (Direction d : ways) {
				LongArrayList l = inTheWay(p, d);
				if (l != null && l.size() <= 2 && (best == null || l.size() < best.size())) best = l;
			}
			if (best != null) for (long k : best) {
				lids.computeIfAbsent(k, x -> new LongArrayList()).add(p.asLong());
				if (lava) lavaLids.add(k);
			}
		}
		return wet.size();
	}

	/** Bodies of water too deep to fill through a gap at the end. Each row is filled as soon as the walls around it stand. */
	private final LongOpenHashSet tanks = new LongOpenHashSet();
	private final List<TankRow> tankRows = new ArrayList<>();
	private final Set<Integer> tankTried = new HashSet<>();
	/** The row being filled right now, between two layers of blocks. */
	private TankRow tanking;
	private int tankWaits;
	/** The layer of blocks finished last. {@code layer} itself moves back down when water is taken from below. */
	private int tankLayer;
	private final Set<Integer> layerAgain = new HashSet<>();

	private static final class TankRow {
		/** The layer its walls are finished with. */
		int at, tries;
		/** Given up until the blocks above this layer stand: from there more is in reach. */
		int after = Integer.MIN_VALUE, rounds;
		TankRow below, above;
		/** Walls that take the water in themselves, like chests: this row is filled by what falls from the one above. */
		boolean soaks;
		final LongOpenHashSet cells = new LongOpenHashSet();
	}

	private void findTanks() {
		tanks.clear();
		tankRows.clear();
		LongOpenHashSet seen = new LongOpenHashSet();
		for (Long2ObjectMap.Entry<BlockState> e : plan.targets.long2ObjectEntrySet()) {
			if (!States.isWet(e.getValue()) || !seen.add(e.getLongKey())) continue;
			LongArrayList body = new LongArrayList();
			body.add(e.getLongKey());
			for (int i = 0; i < body.size(); i++) {
				BlockPos p = BlockPos.of(body.getLong(i));
				for (Direction d : Direction.values()) if (isWet(p.relative(d)) && seen.add(p.relative(d).asLong())) body.add(p.relative(d).asLong());
			}
			// A narrow shaft is out of reach from its top too.
			int low = Integer.MAX_VALUE, high = Integer.MIN_VALUE;
			for (long k : body) {
				low = Math.min(low, BlockPos.getY(k));
				high = Math.max(high, BlockPos.getY(k));
			}
			if (body.size() < 40 && high - low < 4 && !well.contains(body.getLong(0))) continue;
			tanks.addAll(body);
			java.util.TreeMap<Integer, TankRow> rows = new java.util.TreeMap<>();
			for (long k : body) rows.computeIfAbsent(BlockPos.getY(k), y -> new TankRow()).cells.add(k);
			TankRow below = null;
			for (var e2 : rows.entrySet()) {
				TankRow row = e2.getValue();
				row.at = below == null ? e2.getKey() : Math.max(e2.getKey(), below.at);
				int soaking = 0;
				for (long k : row.cells) for (Direction d : Direction.Plane.HORIZONTAL) {
					BlockPos q = BlockPos.of(k).relative(d);
					if (!isWet(q) && targetAt(q) != null && targetAt(q).getBlock() instanceof net.minecraft.world.level.block.LiquidBlockContainer) soaking++;
					if (targetAt(q) != null && !targetAt(q).isAir()) row.at = Math.max(row.at, layerOf(q, targetAt(q)));
				}
				row.soaks = soaking * 4 > row.cells.size();
				row.below = below;
				if (below != null) below.above = row;
				below = row;
				tankRows.add(row);
			}
		}
		AutoBuilder.LOG.info("TANKS rows {} cells {}", tankRows.size(), tanks.size());
	}

	/** Water poured into this row now would run out somewhere. */
	private boolean leaks(TankRow row) {
		for (long k : row.cells) for (Direction d : Direction.Plane.HORIZONTAL) {
			BlockPos q = BlockPos.of(k).relative(d);
			// Water that is meant to run off this way is no leak.
			if (!isWet(q) && level.getBlockState(q).canBeReplaced() && (targetAt(q) == null || !targetAt(q).getFluidState().is(net.minecraft.tags.FluidTags.WATER))) {
				AutoBuilder.LOG.info("LEAK layer {} at {} wants {}", layer - plan.min.getY(), q.toShortString(), targetAt(q));
				return true;
			}
		}
		return false;
	}

	/** It turns into a source by itself in a moment. */
	private boolean formsAlone(BlockPos p) {
		return between(p) && (level.getBlockState(p.below()).isSolid() || level.getFluidState(p.below()).isSource() || tankRows.stream().anyMatch(r -> r.soaks && r.cells.contains(p.below().asLong())));
	}

	/** Two sources beside it make it one too, once there is one below. */
	private boolean between(BlockPos p) {
		return Direction.Plane.HORIZONTAL.stream().filter(d -> level.getFluidState(p.relative(d)).is(net.minecraft.tags.FluidTags.WATER) && level.getFluidState(p.relative(d)).isSource()).count() >= 2;
	}

	private int unfilled(TankRow row) {
		int n = 0;
		for (long k : row.cells) if (unfilledAt(k)) n++;
		return n;
	}

	private boolean filled(TankRow row) {
		return row == null || unfilled(row) * 5 <= row.cells.size();
	}

	/** Water from above reaches every plant still missing here. */
	private boolean soaked(TankRow row) {
		boolean any = false;
		for (long k : row.cells) {
			if (!States.growsInWater(plan.targets.get(k)) || !unfilledAt(k)) continue;
			if (!level.getFluidState(BlockPos.of(k)).isFull()) return false;
			any = true;
		}
		return any;
	}

	/** Cells without a source of water that will not become one by themselves. */
	private int dry(TankRow row) {
		int n = 0;
		for (long k : row.cells) if (!level.getFluidState(BlockPos.of(k)).isSourceOfType(net.minecraft.world.level.material.Fluids.WATER) && !between(BlockPos.of(k))) n++;
		return n;
	}

	private boolean unfilledAt(long k) {
		return !States.placedRight(level, BlockPos.of(k), level.getBlockState(BlockPos.of(k)), plan.targets.get(k), false);
	}

	/** Walks to where any cell of the row can be poured. One search for all of them: when that fails, none can be reached. */
	private boolean goToRow(Work near) {
		if (near.kind != Kind.FLUID) return goTo(near);
		List<Work> open = new ArrayList<>();
		for (long k : tanking.cells) {
			Work w = workAt(BlockPos.of(k), plan.targets.get(k));
			if (w != null && w.kind == Kind.FLUID) open.add(w);
		}
		Work[] first = {null};
		if (!walk(near.pos, player.blockInteractionRange(), c -> {
			for (Work w : open) if (canPour(w, c)) {
				first[0] = w;
				return true;
			}
			return false;
		}, 12000, PLACE_COST)) {

			return false;
		}
		arriveFor(first[0], false);
		return true;
	}

	private boolean canPour(Work w, BlockPos c) {
		BlockPos t = w.pos;
		return !c.equals(t) && c.getY() >= t.getY() - 1 && c.distSqr(t) < 49 && safePour(c, w) && Placer.aimBucket(player, eyeAt(c), t, true) != null;
	}

	/** The lowest row that can be filled now that the blocks up to this layer stand, or null. */
	private TankRow nextRow() {
		for (TankRow row : tankRows) {
			if (row.at > tankLayer || row.after >= tankLayer || unfilled(row) == 0) continue;
			if (row.soaks && row.above != null) {
				if (!soaked(row) || !filled(row.below)) continue;
			} else if (!filled(row.below) && !(row.below.soaks && dry(row) > 0 && filled(row.below.below) && !leaks(row.below))) continue;
			if (leaks(row)) continue;
			return row;
		}
		return null;
	}

	/** Goes on filling tanks. False when there is nothing more to do for now. */
	private boolean fillTanks() {
		for (; tanking != null; tanking = nextRow()) {
			// Enough water falls into the row below. That one gets its plants first, which make it hold water.
			if (tanking.below != null && tanking.below.soaks && !filled(tanking.below) && tanking.below.after < tankLayer && soaked(tanking.below)) continue;
			missingNow.clear();
			Work w = nearestOf(new LongArrayList(tanking.cells));
			if (w != null) {
				tankWaits = 0;
				status = Status.RUNNING;
				if (!goToRow(w)) for (long k : tanking.cells) {
					// Plants in the same row are placed from elsewhere, and some turn the rest into sources.
					if (unfilledAt(k) && (w.kind != Kind.FLUID || !(workAt(BlockPos.of(k), plan.targets.get(k)) instanceof Work o) || o.kind == Kind.FLUID)) deferred.add(k);
				}
				return true;
			}
			if (missingNow.containsKey(Items.WATER_BUCKET) && scoop()) return true;
			int left = unfilled(tanking);
			if (left > 0 && ++tankWaits < 12) {
				nextAction = tick + 5;
				return true;
			}
			tankWaits = 0;
			if (left > 0 && tanking.tries++ < 1 && again(tanking.cells)) return true;
			// The buckets are filled up again while the water can still be reached.
			if (left == 0 && !prefersIce() && stock.freeSlots() > 1 && stock.loose(Items.BUCKET) > 0 && wetLeft() && scoop()) return true;
			AutoBuilder.LOG.info("TANKED layer {} left {} missing {}", tanking.at - plan.min.getY(), left, missingNow);
			again(tanking.cells);
			tanking.tries = 0;
			tanking.after = ++tanking.rounds < 4 ? tankLayer : Integer.MAX_VALUE;
			if (!Turns.patient || left == 0) continue;
			StringBuilder why = new StringBuilder();
			for (long k : tanking.cells) {
				BlockPos p = BlockPos.of(k);
				if (!States.placedRight(level, p, level.getBlockState(p), plan.targets.get(k), false)) why.append(p.toShortString()).append(deferred.contains(k) ? " D " : failed.contains(k) ? " F " : " - ").append(level.getBlockState(p).toString().replace("Block{minecraft:", "")).append(" want ").append(plan.targets.get(k).getBlock().toString().replace("Block{minecraft:", "")).append(" | ");
			}
			AutoBuilder.LOG.info("UNFILLED {}", why);
		}
		phase = Phase.BLOCKS;
		return false;
	}

	private boolean wetLeft() {
		for (Long2ObjectMap.Entry<BlockState> e : plan.targets.long2ObjectEntrySet()) if (States.isWet(e.getValue()) && unfilledAt(e.getLongKey())) return true;
		return false;
	}

	/** Gives what was given up in these cells another try. False when nothing was. */
	private boolean again(it.unimi.dsi.fastutil.longs.LongCollection cells) {
		boolean any = false;
		for (long k : cells) {
			if (!deferred.remove(k)) continue;
			any = true;
			attempts.remove(k);
			attempts.remove(~k);
		}
		if (any) blind.clear();
		return any;
	}

	/** Everything behind this lid is in, or never will be. */
	private boolean mayClose(long lid) {
		for (long k : lids.get(lid)) {
			BlockPos p = BlockPos.of(k);
			if (!failed.contains(k) && !States.placedRight(level, p, level.getBlockState(p), plan.targets.get(k), false)) return false;
		}
		return true;
	}

	/** When each rail was laid or taken away. The server bends them, and that takes a moment to arrive. */
	private final Long2LongOpenHashMap railAt = new Long2LongOpenHashMap();
	private Rails rails;

	private Rails rails() {
		if (rails == null || rails.level != level) rails = new Rails(level, this::targetAt);
		return rails;
	}

	/** Rails near this one may still change their shape. */
	private boolean railsMove(BlockPos p) {
		if (railAt.isEmpty()) return false;
		for (BlockPos q : BlockPos.betweenClosed(p.offset(-2, -1, -2), p.offset(2, 1, 2))) if (railAt.get(q.asLong()) > tick) return true;
		return false;
	}

	/** The server has yet to answer for something in this layer, and a lid or the next rail depends on it. */
	private boolean settling() {
		if (!railAt.isEmpty()) {
			railAt.values().removeIf(t -> t <= tick);
			for (long k : railAt.keySet()) if (Math.abs(BlockPos.getY(k) - layer) <= 1) return true;
		}
		if (phase == Phase.BLOCKS && plan.crafterSlots.isEmpty()) return false;
		if (phase != Phase.FILL && phase != Phase.BLOCKS && ((phase != Phase.WATER && phase != Phase.LAVA) || lids.isEmpty())) return false;
		for (long k : layers.getOrDefault(layer, new LongArrayList())) {
			if (phase == Phase.BLOCKS && !plan.crafterSlots.containsKey(k)) continue;
			if (phase == Phase.FILL && !plan.contents.containsKey(k)) continue;
			if (busy.get(k) > tick && busyState.get(k) == level.getBlockState(BlockPos.of(k))) return true;
		}
		return false;
	}

	/** Nothing of the plan is open but fluids, what grows in them and their lids. Those have phases of their own. */
	private boolean allPlaced() {
		for (var e : plan.targets.long2ObjectEntrySet()) {
			BlockPos at = BlockPos.of(e.getLongKey());
			BlockState t = e.getValue(), now = level.getBlockState(at);
			if (t.isAir() ? now.canBeReplaced() || scaffolds.contains(e.getLongKey()) || kept.contains(e.getLongKey()) : States.isAutomatic(t) || States.isFluidTarget(t) || States.growsInWater(t) || lids.containsKey(e.getLongKey()) || !loaded(at)) continue;
			if (t.isAir() || !States.placedRight(level, at, now, t, false)) return false;
		}
		return true;
	}

	private String leftIn(int y) {
		Map<String, Integer> n = new java.util.TreeMap<>();
		for (long k : layers.get(y)) {
			BlockPos at = BlockPos.of(k);
			BlockState t = plan.targets.get(k);
			if (t.isAir() || States.isAutomatic(t) || States.isFluidTarget(t) || States.growsInWater(t) || lids.containsKey(k) || !loaded(at) || States.placedRight(level, at, level.getBlockState(at), t, false)) continue;
			n.merge((deferred.contains(k) ? "D " : "- ") + t.getBlock().asItem() + " is " + level.getBlockState(at).getBlock().asItem() + " have " + stock.total(t.getBlock().asItem()), 1, Integer::sum);
		}
		return n + " missing " + missingNow;
	}

	private void beginPhase(Phase p) {

		phase = p;
		fillLayer = null;
		loadedLayers.clear();
		tanking = null;
		tankTried.clear();
		wayKept.clear();
		leapt.clear();
		leaping = null;
		layerAgain.clear();
		uncovered.clear();
		for (TankRow row : tankRows) {
			row.after = Integer.MIN_VALUE;
			row.rounds = 0;
			row.tries = 0;
		}
		layer = plan.min.getY();
		progressThisRound = postponed = false;
		deferred.clear();
		climbed.clear();
		missingNow.clear();
		lowOk = false;
		cleanTried.clear();
		tidied.clear();
		cleanTrips = homeTries = 0;
		checkedDescent = false;
		bridged.clear();
		bridgeDone.clear();
		blind.clear();
		for (long k : scaffolds) {
			attempts.remove(k);
			attempts.remove(~k);
		}
		overBridge = recycling = false;
		clearPath();
	}

	// ---- tick ----

	public void tick() {
		long t0 = System.nanoTime();
		if (Turns.searching() && (!isRunning() || mc.player != player || mc.level != level)) Turns.cancel();
		boolean idle = !Turns.step(this::run);
		if (idle && isRunning()) {
			// A search can outlast the previous movement command.
			moveTo = null;
			fast = jump = false;
			sneak = overEdge();
			steer();
		}
		long t = System.nanoTime() - t0;
		if (!isRunning()) return;
		spent += t;
		advanceClock();
		worst = Math.max(worst, t);
	}

	private String lastPut = "";

	private void run() {
		if (mc.player == null || mc.level == null) {
			disconnect();
			return;
		}
		if (!isRunning() || mc.isPaused()) return;
		if (player != mc.player || level != mc.level) {
			halt(Status.PAUSED, "Paused: the world changed");
			return;
		}
		tick++;
		// Sent somewhere else, by the server or its staff: stop and leave it to the player.
		if (!mc.hasSingleplayerServer() && lastAt != null && lastAt.distanceTo(player.position()) > 6) {
			lastAt = null;
			halt(Status.PAUSED, "Paused: the server moved you");
			return;
		}
		lastAt = player.position();
		if (player.input != input) player.input = input;
		moveTo = null;
		jump = false;
		look = null;
		camera.exact = null;
		aiming = false;
		fast = false;
		sneak = false;
		guard = true;
		if (mc.options.keyUse.isDown() && !eating) usedAt = tick;
		watchDrops();
		checkServer();
		if (!isRunning()) return;
		stock.recount();
		if (tick % 100 == 0) recountNeeds();

		if (player.isDeadOrDying() || player.getHealth() <= 6 && !stock.creative()) {
			halt(Status.PAUSED, "Paused: low health. Heal up, then start again");
			return;
		}
		if (mc.gui.screen() instanceof AbstractSignEditScreen) Hand.screen(null);
		if (player.getAbilities().flying) {
			player.getAbilities().flying = false;
			player.onUpdateAbilities();
		}
		if (tick - lastProgress > 2400 && status == Status.RUNNING) {
			halt(Status.PAUSED, "Paused: no progress for two minutes");
			return;
		}

		if (planning) {
			lastProgress = tick;
			if (stopWanted) {
				settle();
			} else if (planner.ready()) {
				planning = false;
				reindex();
				AutoBuilder.LOG.info("PLAN {}", planner.result());
				if (Turns.patient) for (long k : planner.hard) AutoBuilder.LOG.info("HARD {} {}", BlockPos.of(k).subtract(plan.min).toShortString(), plan.targets.get(k));
				if (Turns.patient) planner.holds.forEach((k, v) -> AutoBuilder.LOG.info("HOLD {} {} for {}", BlockPos.of(k).subtract(plan.min).toShortString(), plan.targets.get((long) k), v.longStream().mapToObj(x -> BlockPos.of(x).subtract(plan.min).toShortString() + " " + plan.targets.get(x)).toList()));
			}
		} else if (catchFall()) {
			// Airborne without a plan: only steer back.
		} else if (unclutch()) {
			// Back into the bucket.
		} else if (player.isInLava()) {
			jump = true;
		} else if (player.isUnderWater() && player.getAirSupply() < player.getMaxAirSupply() / 2) {
			// Up for air first.
			clearPath();
			jump = true;
		} else if (defend() || recover()) {
			// The work can wait.
		} else if (restock.active()) {
			restock.tick();
		} else if (stopWanted) {
			settle();
		} else if (player.containerMenu != player.inventoryMenu) {
			menu();
		} else if (opened != null && menuTicks == 0 && tick < openedUntil) {
			// On its way. Walking off now would leave it open behind the player's back.
		} else if (eat()) {
			// Stands still until it is eaten.
		} else {
			if (menuTicks > 0) opened = null;
			strayTicks = 0;
			work();
		}
		if (isRunning()) steer();
	}

	/** Puts a block under the feet when falling further than any planned drop. */
	private boolean fellLogged;

	private boolean catchFall() {
		if (player.onGround() || player.isInWater()) {
			if (leaping != null && player.getY() < leaping.getY() + 1.5) leaping = null;
			fallStart = player.getY();
			plannedFall = fellLogged = false;
			return false;
		}
		fallStart = Math.max(fallStart, player.getY());
		double fallen = fallStart - player.getY();
		if (fallen > 0.3 && !plannedFall && leaping == null && !fellLogged) {
			fellLogged = true;
			AutoBuilder.LOG.info("FELL at {} standing {} below {} last put {} step {}", player.position(), standing, level.getBlockState(player.getOnPos()), lastPut, step < path.size() ? path.get(step) : null);
		}
		if (fallen < (plannedFall ? deepest : 1.6)) return false;
		clearPath();
		if (fallen > 2.5 && clutch()) return true;
		if (leaping != null) {
			moveTo = Vec3.atBottomCenterOf(leaping);
			return true;
		}
		BlockPos below = BlockPos.containing(player.getX(), player.getY() - 1.05, player.getZ());
		if (level.getBlockState(below).canBeReplaced() && PathFinder.isPassable(level, below.below())) placeScaffold(below);
		return true;
	}

	/** The cell on the ground a jump with the water bucket goes to. */
	private BlockPos leaping;
	private long leapUntil;
	private final LongOpenHashSet leapt = new LongOpenHashSet();

	/** Where a jump off this cell ends, if the water bucket can catch it there and its water washes nothing away. */
	private BlockPos leapFrom(BlockPos c) {
		if (leapt.contains(c.asLong())) return null;
		for (Direction d : Direction.Plane.HORIZONTAL) {
			BlockPos n = c.relative(d);
			if (!PathFinder.isPassable(level, n) || !PathFinder.isPassable(level, n.above())) continue;
			BlockPos p = n;
			while (c.getY() - p.getY() < player.getHealth() - 5 && PathFinder.isPassable(level, p.below()) && level.getFluidState(p.below()).isEmpty()) p = p.below();
			BlockState floor = level.getBlockState(p.below());
			if (c.getY() - p.getY() < 4 || !level.getBlockState(p).isAir() || !floor.isFaceSturdy(level, p.below(), Direction.UP) || floor.getBlock() instanceof net.minecraft.world.level.block.SimpleWaterloggedBlock || PathFinder.danger(level, p) > 0) continue;
			boolean dry = true;
			for (BlockPos q : BlockPos.betweenClosed(p.offset(-2, -1, -2), p.offset(2, 0, 2))) {
				BlockState s = level.getBlockState(q);
				dry &= s.isAir() || !s.getCollisionShape(level, q).isEmpty() || targetAt(q) == null && s.canBeReplaced() && s.getFluidState().isEmpty();
			}
			if (dry) return p;
		}
		return null;
	}

	/** Stranded high up: walks to an edge above open ground, jumps and lands in the water of its bucket. */
	private boolean leapDown() {
		// A full bucket first, out of water that renews itself.
		if (!stock.creative() && stock.loose(Items.WATER_BUCKET) == 0 && scoop()) return true;
		if (stock.creative() || stock.loose(Items.WATER_BUCKET) == 0 || level.environmentAttributes().getValue(net.minecraft.world.attribute.EnvironmentAttributes.WATER_EVAPORATES, feetCell())) return false;
		BlockPos to = leapFrom(feetCell());
		if (to != null) {
			leapt.add(feetCell().asLong());
			leaping = to;
			leapUntil = tick + 100;
			AutoBuilder.LOG.info("LEAPDOWN from {} to {}", feetCell(), to);
			return true;
		}
		List<PathFinder.Step> way = new PathFinder(level, this, stock.scaffoldCount(needed), 3, null).find(feetCell(), home, 0, c -> leapFrom(c) != null, 12000);
		if (way == null || way.isEmpty()) return false;
		startPath(way, feetCell(), false);
		return true;
	}

	private BlockPos clutched;
	private long clutchedUntil;

	/** Pours the carried water bucket under the feet once the ground is in reach. Only for falls that would hurt and that no block could stop. */
	private boolean clutch() {
		if (clutched != null) return true;
		if (stock.creative() || stock.loose(Items.WATER_BUCKET) == 0) return false;
		BlockPos ground = null;
		AABB box = player.getBoundingBox().deflate(0.01);
		int feet = Mth.floor(player.getY());
		for (int x = Mth.floor(box.minX); x <= Mth.floor(box.maxX); x++) {
			for (int z = Mth.floor(box.minZ); z <= Mth.floor(box.maxZ); z++) {
				for (int y = feet; y > feet - 8; y--) {
					BlockPos p = new BlockPos(x, y, z);
					BlockState s = level.getBlockState(p);
					if (!s.getFluidState().isEmpty()) return false;
					if (s.getCollisionShape(level, p).isEmpty()) continue;
					// The highest block under the body is the one it lands on.
					if (ground == null || y > ground.getY()) ground = p;
					break;
				}
			}
		}
		if (ground == null) return false;
		BlockPos cell = ground.above();
		if (level.environmentAttributes().getValue(net.minecraft.world.attribute.EnvironmentAttributes.WATER_EVAPORATES, cell)) return false;
		Vec3 aim = new Vec3(Mth.clamp(player.getX(), ground.getX() + 0.1, ground.getX() + 0.9), ground.getY() + level.getBlockState(ground).getCollisionShape(level, ground).max(net.minecraft.core.Direction.Axis.Y),
			Mth.clamp(player.getZ(), ground.getZ() + 0.1, ground.getZ() + 0.9));
		if (player.getEyePosition().distanceTo(aim) > player.blockInteractionRange() - 0.05 || !stock.hold(Items.WATER_BUCKET)) return false;
		look = aim;
		Placer.useItem(mc, Placer.lookAt(player.getEyePosition(), aim));
		for (BlockPos p : List.of(cell, ground)) if (level.getFluidState(p).is(net.minecraft.tags.FluidTags.WATER)) clutched = p;
		if (clutched == null) return false;
		clutchedUntil = tick + 60;
		AutoBuilder.LOG.info("Water bucket used at {} after falling {}", clutched, fallStart - player.getY());
		return true;
	}

	/** Takes the water of a caught fall back up before anything else. */
	private boolean unclutch() {
		if (clutched == null) return false;
		if (tick > clutchedUntil || !level.getFluidState(clutched).isSource() || stock.loose(Items.BUCKET) == 0) {
			clutched = null;
			return false;
		}
		clearPath();
		moveTo = Vec3.atBottomCenterOf(clutched);
		look = Vec3.atCenterOf(clutched);
		float[] aim = Placer.aimScoop(player, player.getEyePosition(), clutched);
		// A little apart, so the server has answered before the next try.
		if (aim != null && tick % 4 == 0 && stock.hold(Items.BUCKET)) Placer.useItem(mc, aim);
		return true;
	}

	private Work fetched;

	private void work() {
		if (containerCheck != null) {
			if (!containerCheck.isDone()) return;
			var checked = containerCheck.getNow(null);
			if (checked != null) {
				tainted.clear();
				tainted.addAll(checked);
				dirty = null;
			}
			containerCheck = null;
			afterContainerCheck();
			return;
		}
		prof(mining != null ? "mine" : !path.isEmpty() ? step < path.size() ? "walk " + path.get(step).move() + (path.get(step).place() != null ? "+" : "") : "walk end" : goal != null && lean != null ? "lean" : tick < nextAction ? "delay" : "act");
		if (slabEdge != null) {
			if (mining != null || tick < pickupUntil) {
				moveTo = slabEdge;
				sneak = true;
				if (mining != null) {
					mine(mining);
					if (mining == null) pickupUntil = tick + 15;
				}
				return;
			}
			slabEdge = null;
		}
		if (mining != null) {
			mine(mining);
			return;
		}
		if (leaping != null) {
			if (tick > leapUntil) leaping = null;
			else if (stock.hold(Items.WATER_BUCKET)) {
				look = Vec3.atBottomCenterOf(leaping);
				moveTo = new Vec3(leaping.getX() + 0.5, player.getY(), leaping.getZ() + 0.5);
				guard = false;
			}
			return;
		}
		if (!path.isEmpty()) {
			follow();
			return;
		}
		if (goal != null && lean != null && ++leanTicks < 40 && flat(lean) > (goal.kind == Kind.BREAK ? 0.015 : 0.06)) {
			moveTo = lean;
			sneak = overEdge();
			return;
		}
		if (paver != null && fetched == null && turning == null && goal == null) {
			if (paver.tick()) return;
			prof("paved " + (paver.size() == 0));
			paver = null;
		}
		if (tick < nextAction) return;
		if (fetched != null) {
			Work now = refresh(fetched);
			fetched = null;
			if (now != null && cheapToGet(now)) {
				if (inReach(now, 0)) {
					if (perform(now, false)) return;
				} else if (now.kind != Kind.FILL && goTo(now)) {
					// Picking up the box moved it out of reach. Whatever is in reach here instead could make it swap this item for another, for ever.
					return;
				}
			}
		}
		if (turning != null) {
			Work now = refresh(turning);
			turning = null;
			if (now != null && now.kind == Kind.PLACE && inReach(now, 0) && perform(now, turningGoal)) return;
		}
		if (goal != null) {
			Work g = goal;
			Work now = refresh(g);
			if ((g.kind == Kind.BREAK || g.kind == Kind.FLUID) && lean == null && now != null && !inReach(now, 0) && !Double.isNaN(PathFinder.standHeight(level, standing))) {
				// Through a narrow gap it only shows from the very middle of the cell. A bucket at the end of its reach needs that too.
				lean = Vec3.atBottomCenterOf(standing);
				leanTicks = 0;
				return;
			}
			Vec3 leaned = lean;
			goal = null;
			lean = null;
			lowOk = goalLow;
			if (now != null && inReach(now, 0)) {
				perform(now, true);
				// Still turning towards it.
				if (aiming) {
					goal = now;
					lean = leaned;
					// Standing up would move the eyes away from what they found.
					if (leaned != null) sneak = overEdge();
				}
				return;
			}
			// It looked possible from here, but is not. Another cell next time.
			if (now != null && now.kind != Kind.APPROACH) {
				if (now.kind == Kind.BREAK) AutoBuilder.LOG.info("NOBREAK {} from {}", now.pos, player.position());
				noUse(now.pos.asLong());
			}
		}
		if (!player.onGround() && !player.isInWater()) return;
		if (phase == Phase.DIG) {
			digger.tick(tick);
			// Set off in the same tick here too.
			if (isRunning() && !path.isEmpty()) follow();
			return;
		}
		// Before the hole it fell into is closed again. Not worth building for.
		if (!dropped.isEmpty()) {
			thrifty = true;
			boolean fetching = fetchDrop(dropped::contains, 6, 4);
			thrifty = false;
			if (fetching) return;
		}
		if (filling) {
			// While at the water, fill all of them.
			if (phase == Phase.WATER && stock.freeSlots() > 1 && scoop()) return;
			filling = false;
		}
		if (pave() || tryNear()) return;
		prof("a:next " + phase);
		next();
		// Set off in the same tick, so walking on does not start with a stop.
		if (isRunning() && !restock.active() && !path.isEmpty()) follow();
	}

	/** Does the best thing in reach. Moves on to the next best when there is nothing to click on from here. */
	private boolean tryNear() {
		if (phase == Phase.CLEAN || phase == Phase.CLEAN_LAVA) return false;
		int tries = 0;
		for (Work near : pickInReach()) {
			if (perform(near, false) || ++tries >= 4) return true;
		}
		return false;
	}

	private Paver paver;
	private int pavedLayer;
	private long paveAt;

	/** Starts on a big flat area of this layer, if it has one. */
	private boolean pave() {
		if (paver != null || phase != Phase.BLOCKS || tanking != null || fillLayer != null || layer == pavedLayer && tick < paveAt || !player.onGround()) return false;
		pavedLayer = layer;
		paveAt = tick + 200;
		paver = Turns.beside(() -> Paver.plan(this, layers.get(layer)), () -> {});
		if (paver == null) return false;
		soon.clear();
		soon.addAll(paver.items());
		AutoBuilder.LOG.info("PAVE layer {} cells {}", layer - plan.min.getY(), paver.size());
		return paver.tick();
	}

	/** A plain full block that can be placed from anywhere on the floor it stands on. */
	boolean paves(long key) {
		Work w = workAt(key);
		return w != null && w.kind == Kind.PLACE && States.firstStage(w.want) == w.want && w.want.isCollisionShapeFullBlock(level, w.pos) && !w.want.hasBlockEntity()
			&& !Placer.needsSteadyLook(w.want) && !roofsTank(w.pos) && levelFloor(w.pos, w.pos.getY());
	}

	/** The body can walk here at exactly this height. */
	boolean levelFloor(BlockPos p, int y) {
		return Math.abs(PathFinder.standHeight(level, p) - y) < 0.01 && PathFinder.danger(level, p) == 0;
	}

	Work workAt(long key) {
		BlockState t = plan.targets.get(key);
		return t == null ? null : workAt(BlockPos.of(key), t);
	}

	LocalPlayer player() {
		return player;
	}

	double range() {
		return player.blockInteractionRange();
	}

	boolean hushed(long key) {
		return hushed.get(key) > tick;
	}

	boolean inReach(Work w) {
		return !inBody(w.pos) && inReach(w, 0.1);
	}

	double turnTo(Vec3 eye, BlockPos p) {
		return looksFirst() ? 4 * turn(eye, p) : 0;
	}

	void steerTo(Vec3 spot, boolean run) {
		moveTo = spot;
		fast = run;
	}

	boolean resting() {
		return tick < nextAction;
	}

	boolean isAiming() {
		return aiming;
	}

	boolean place(Work w) {
		if (perform(w, false)) return true;
		// The next step already shows it from another side.
		hushed.put(w.pos.asLong(), tick + 4);
		return false;
	}

	boolean walkTo(BlockPos cell) {
		if (!walk(cell, 0, cell::equals, 4000, PLACE_COST)) return false;
		if (!path.isEmpty()) follow();
		return true;
	}

	/** Walk up to the edge, and sneak only for the last bit. */
	private boolean overEdge() {
		return !centred(feetCell(), 0.2);
	}

	private double flat(Vec3 spot) {
		return Math.hypot(player.getX() - spot.x, player.getZ() - spot.z);
	}

	/** Server round trip in ticks. */
	private int ping() {
		return Stock.ping(player);
	}

	/** Looks at cells again after the server had time to answer: it may have taken a change back. */
	private void checkServer() {
		for (BlockPos p : List.copyOf(Placer.sent.keySet())) {
			Placer.Sent s = Placer.sent.get(p);
			BlockState now = level.getBlockState(p);
			if (!now.canBeReplaced() && !States.sameBlock(now.getBlock(), s.block())) AutoBuilder.LOG.info("SWAPPED {} sent {} now {} after {} trail {}", p, s.block(), now, Placer.count - s.at(), Placer.trail);
			else if (Placer.count - s.at() < 40) continue;
			Placer.sent.remove(p);
		}
		Placer.count++;
		placedCheck.long2LongEntrySet().removeIf(e -> {
			if (e.getLongValue() > tick) return false;
			BlockState t = targetAt(BlockPos.of(e.getLongKey()));
			boolean lost = t != null && !t.isAir() && level.getBlockState(BlockPos.of(e.getLongKey())).canBeReplaced();
			refused = lost ? refused + 1 : 0;
			return true;
		});
		minedCheck.long2LongEntrySet().removeIf(e -> {
			if (e.getLongValue() > tick) return false;
			BlockPos p = BlockPos.of(e.getLongKey());
			BlockState now = level.getBlockState(p), t = targetAt(p);
			// Still there. Unless the block of the schematic has been put there since.
			if (!now.canBeReplaced() && (t == null || !States.sameBlock(now.getBlock(), t.getBlock()))) scaffolds.add(e.getLongKey());
			return true;
		});
		if (refused >= 12) halt(Status.PAUSED, "Paused: the server keeps refusing blocks here. Is this area protected?");
	}

	private boolean loaded(BlockPos p) {
		return level.getChunkSource().hasChunk(p.getX() >> 4, p.getZ() >> 4);
	}

	/** Nothing left in reach: go to the next cell, layer or phase. */
	private void next() {
		if (phase == Phase.CLEAN || phase == Phase.CLEAN_LAVA) {
			// With hundreds of blocks left most of them are out of reach at first. One look per tick would mean standing around for seconds.
			Phase was = phase;
			long until = System.nanoTime() + 8_000_000L;
			do nextScaffold();
			while (phase == was && isRunning() && path.isEmpty() && goal == null && mining == null && leaping == null && !restock.active() && !scaffolds.isEmpty() && System.nanoTime() < until);
			return;
		}
		if (tanking != null && fillTanks()) return;
		if (recycle()) return;
		if (cfg.defend && digger != null && phase == Phase.BLOCKS && round == 0 && digger.lightRoom(tick)) return;
		missingNow.clear();
		if (fillLayer != null) layer = fillLayer;
		for (; layer <= lastLayer; layer++) {
			Work w = nearestInLayer();
			if (w == null) {
				if (settling()) return;
				// Do not roof over missing machinery or leave a hole in a tank wall.
				if (!skipMissing && (phase == Phase.BLOCKS || phase == Phase.FILL) && !missingNow.isEmpty()) break;
				if (fillLayer != null) {
					// A failed return from storage can defer a whole bank. Retry it before placing the roof.
					if (!retriedFill) {
						retriedFill = true;
						boolean retry = false;
						for (long key : layers.get(layer)) {
							if (plan.contents.containsKey(key) && !filled.contains(key)) retry |= deferred.remove(key);
						}
						if (retry) return;
					}
					fillLayer = null;
					phase = Phase.BLOCKS;
					return;
				}
				// Once more while it is still open. Later it may be walled in.
				if (phase == Phase.BLOCKS && layers.containsKey(layer) && layerAgain.add(layer) && again(layers.get(layer))) return;
				if (phase == Phase.BLOCKS && cfg.fillContainers && !plan.contents.isEmpty() && loadedLayers.add(layer) && layers.containsKey(layer)) {
					for (long key : layers.get(layer)) {
						if (!plan.contents.containsKey(key) || filled.contains(key)) continue;
						fillLayer = layer;
						retriedFill = false;
						phase = Phase.FILL;
						return;
					}
				}
				if (keepWayDown()) return;
				if (tidy()) return;
				tidied.clear();
				if (phase == Phase.BLOCKS && tankTried.add(layer)) {
					tankLayer = layer;
					tanking = nextRow();
				}
				if (tanking != null) {
					tankWaits = 0;
					phase = Phase.WATER;
					return;
				}
				if (Turns.patient && phase == Phase.BLOCKS && layers.containsKey(layer)) AutoBuilder.LOG.info("LAYER {} round {} left {}", layer - plan.min.getY(), round, leftIn(layer));
				continue;
			}
			status = Status.RUNNING;
			if (pave() || goTo(w)) return;
			deferred.add(w.pos.asLong());
			if (++walkFails < 6) return;
			walkFails = 0;
			// This layer cannot be reached for now; a later round tries again.
			if (nearestInLayer() == null) return;
			for (long k : layers.getOrDefault(layer, new LongArrayList())) deferred.add(k);
			return;
		}
		if ((phase == Phase.WATER || phase == Phase.LAVA) && round == 0 && postponed && !missingNow.isEmpty()) {
			// What was put off comes before asking for more items.
			round++;
			beginPhase(phase);
			return;
		}
		if (dry && enoughDirt()) {
			// Dirt came in: everything that was out of reach gets another try.
			dry = false;
			beginPhase(phase);
			return;
		}
		if (!deferred.isEmpty() && !enoughDirt() && (!missingNow.isEmpty() || !progressThisRound && !postponed)) {
			dry = true;
			missingNow.put(Items.DIRT, 64);
		}
		if (missingNow.isEmpty()) missSince = 0;
		if (!missingNow.isEmpty() && !skipMissing) {
			// The count can be behind for a moment, while a box is being picked up or the server still answers.
			if (missSince == 0) {
				missSince = tick;
				AutoBuilder.LOG.info("MISSNOW {} phase {} round {} boxes {}", missingNow, phase, round, stock.boxCount());
			}
			if (tick - missSince < 40) {
				layer = plan.min.getY();
				nextAction = tick + 5;
				return;
			}
			if ((phase == Phase.WATER && missingNow.containsKey(Items.WATER_BUCKET) || phase == Phase.LAVA && missingNow.containsKey(Items.LAVA_BUCKET)) && scoop()) return;
			if (fetchDrop(missingNow::containsKey, 32, 12)) {
				layer = plan.min.getY();
				return;
			}
			// Only what was once carried can have dropped in anywhere.
			boolean lost = missingNow.keySet().stream().anyMatch(i -> i != Items.DIRT && !notBrought.contains(i));
			if (lost && phase == Phase.BLOCKS && tainted.isEmpty() && !sweptAll) {
				// Nobody saw where it went. Look into every hopper and what it feeds.
				sweptAll = true;
				for (long k : placed) {
					BlockPos p = BlockPos.of(k);
					if (!isHopper(p) || targetAt(p) == null) continue;
					tainted.add(k);
					BlockPos into = p.relative(level.getBlockState(p).getValue(net.minecraft.world.level.block.HopperBlock.FACING));
					if (placed.contains(into.asLong()) && level.getBlockState(into).hasBlockEntity()) tainted.add(into.asLong());
				}
			}
			if (lost && phase == Phase.BLOCKS && !tainted.isEmpty() && sweeps++ < 6) {
				// It may have dropped into a container.
				sweepBack = true;
				for (long k : tainted) attempts.remove(k);
				beginPhase(Phase.SWEEP);
				return;
			}
			missing.clear();
			missing.putAll(missingNow);
			if (status != Status.WAITING) recountNeeds();
			status = Status.WAITING;
			message = "Add the missing items, or press start to skip them";
			noteNotBrought();
			lastProgress = tick;
			layer = plan.min.getY();
			nextAction = tick + 20;
			return;
		}
		if (phase == Phase.BLOCKS && !deferred.isEmpty() && !allPlaced() && stranded() && hop()) return;
		if ((progressThisRound || postponed) && !(phase == Phase.BLOCKS && allPlaced()) && ++round < MAX_ROUNDS * 4) {
			beginPhase(phase);
			return;
		}
		if (phase == Phase.SWEEP || phase == Phase.START) {
			if (phase == Phase.SWEEP) dirty = tainted.isEmpty() ? null : BlockPos.of(tainted.iterator().nextLong());
			tainted.clear();
			if (sweepBack) {
				sweepBack = false;
				beginPhase(Phase.BLOCKS);
				return;
			}
			if (cfg.cleanScaffold && !scaffolds.isEmpty()) beginPhase(Phase.CLEAN_LAVA);
			else wrapUp();
			return;
		}
		if (phase == Phase.WATER) {
			wetDone = true;
			if (!well.isEmpty() && closeWell()) return;
		}
		if (phase == Phase.LAVA) lavaDone = true;
		if (phase == Phase.BLOCKS) {
			// Rounds spent on blocks leave some for the water.
			round = Math.min(round, 3);
			beginPhase(Phase.WATER);
		}
		else if (phase == Phase.WATER && cfg.fillContainers && !plan.contents.isEmpty()) beginPhase(Phase.FILL);
		else if (phase == Phase.WATER || phase == Phase.FILL) beginPhase(cfg.cleanScaffold ? Phase.CLEAN : Phase.LAVA);
		else beginPhase(cfg.cleanScaffold ? Phase.CLEAN_LAVA : Phase.BLOCKS);
		if (phase == Phase.BLOCKS) wrapUp();
	}

	/** Items the player did not bring enough of. */
	private final Set<Item> notBrought = new HashSet<>();

	private void noteNotBrought() {
		notBrought.clear();
		needed.forEach((item, n) -> {
			if (stock.total(item) < n) notBrought.add(item);
		});
		AutoBuilder.LOG.info("NOTBROUGHT {} boxes {}", notBrought, stock.boxCount());
	}

	/** Blocks are left that cannot be reached without more scaffolding. */
	private boolean dry;

	private boolean enoughDirt() {
		return stock.scaffoldItem(needed, true) != null || stock.scaffoldCount(needed) >= (dry ? 16 : 4);
	}

	private Digger digger;
	private boolean dug = true;
	/** The plan has pistons, so power has to wait until they are all in place. */
	private boolean machine;
	/** Something that starts the machine was left for the end, and is being placed or placed by now. */
	private boolean starters, started;
	private int sweeps;
	/** A container that still has something of ours in it, but could not be reached. */
	private BlockPos dirty;
	private java.util.concurrent.CompletableFuture<LongOpenHashSet> containerCheck;
	private long missSince;
	private boolean sweepBack, sweptAll;
	/** Where the digger throws what nobody needs. It stays there. */
	BlockPos dump;
	/** What was right when the machine started. From then on it may move its own blocks. */
	private final LongOpenHashSet wasRight = new LongOpenHashSet();
	/** Containers that swallowed an item lying about. */
	private final LongOpenHashSet tainted = new LongOpenHashSet();
	private Map<Integer, net.minecraft.world.entity.item.ItemEntity> drops = new HashMap<>();

	/** What is left once everything else is done: clean containers first, and the machine is started last. */
	private void wrapUp() {
		// In single player, identify scaffolding carried on by hoppers after a drop left view.
		// Only inspect containers we placed. All retrieval still uses normal menu interactions.
		var server = mc.getSingleplayerServer();
		if (server != null && sweeps < 3 && !plan.contents.values().stream().anyMatch(m -> m.values().stream().anyMatch(s -> s.item() == Items.DIRT))) {
			var dimension = level.dimension();
			Set<Item> allowed = new HashSet<>();
			plan.contents.values().forEach(slots -> slots.values().forEach(stack -> allowed.add(stack.item())));
			var suspects = new LongOpenHashSet(tainted);
			long[] containers = placed.longStream().filter(k -> loaded(BlockPos.of(k)) && level.getBlockState(BlockPos.of(k)).hasBlockEntity()).toArray();
			containerCheck = server.submit(() -> {
				var result = new LongOpenHashSet();
				var world = server.getLevel(dimension);
				if (world != null) for (long key : containers) {
					BlockPos pos = BlockPos.of(key);
					if (!world.hasChunkAt(pos) || !(world.getBlockEntity(pos) instanceof net.minecraft.world.Container c)) continue;
					if (c.countItem(Items.DIRT) > 0) result.add(key);
					else if (suspects.contains(key)) for (int i = 0; i < c.getContainerSize(); i++) {
						ItemStack stack = c.getItem(i);
						if (!stack.isEmpty() && !allowed.contains(stack.getItem())) {
							result.add(key);
							break;
						}
					}
				}
				return result;
			}).exceptionally(error -> {
				AutoBuilder.LOG.warn("Could not check placed containers", error);
				return null;
			});
			return;
		}
		afterContainerCheck();
	}

	private void afterContainerCheck() {
		if (!tainted.isEmpty() && sweeps++ < 6) {
			for (long k : tainted) attempts.remove(k);
			AutoBuilder.LOG.info("SWEEP {}", tainted.longStream().mapToObj(k -> BlockPos.of(k).toShortString()).toList());
			beginPhase(Phase.SWEEP);
		} else if (starters && !started) {
			for (Long2ObjectMap.Entry<BlockState> e : plan.targets.long2ObjectEntrySet()) {
				BlockPos p = BlockPos.of(e.getLongKey());
				if (!e.getValue().isAir() && loaded(p) && States.done(level, p, level.getBlockState(p), e.getValue(), true)) wasRight.add(e.getLongKey());
			}
			started = true;
			beginPhase(Phase.START);
			round = 3;
		} else {
			finish();
		}
	}

	/** The running machine has moved this block of the schematic. */
	public boolean machineMoved(BlockPos pos) {
		if (!started || !machine || !wasRight.contains(pos.asLong())) return false;
		BlockState t = targetAt(pos);
		return t.getBlock() instanceof net.minecraft.world.level.block.piston.PistonBaseBlock || !States.sameBlock(level.getBlockState(pos).getBlock(), t.getBlock());
	}

	/** Power here would reach a piston that has to stay in, directly or through dust. */
	private boolean feeds(BlockPos pos) {
		for (Direction d : Direction.values()) {
			BlockPos p = pos.relative(d);
			for (BlockState t : new BlockState[] {targetAt(p), targetAt(p.below())}) {
				if (t != null && t.getBlock() instanceof net.minecraft.world.level.block.piston.PistonBaseBlock && !t.getValue(net.minecraft.world.level.block.piston.PistonBaseBlock.EXTENDED)) return true;
			}
			BlockState n = targetAt(p);
			if (n != null && (n.is(Blocks.REDSTONE_WIRE) || n.getBlock() instanceof net.minecraft.world.level.block.DiodeBlock || n.getBlock() instanceof net.minecraft.world.level.block.TntBlock)) return true;
		}
		return false;
	}

	private static boolean isPower(BlockState t) {
		// Not a lever that is on: often that is what keeps a machine switched off.
		return t.is(Blocks.REDSTONE_BLOCK);
	}

	/** Power fed straight into dust, a repeater or a comparator: with that the machine starts running. */
	private boolean isStarter(BlockPos pos, BlockState t) {
		// An explosion can only do harm once the water is in place and nothing gets updated any more.
		if (machine && t.getBlock() instanceof net.minecraft.world.level.block.TntBlock) return true;
		if (!isPower(t) || !machine && plan.contents.isEmpty()) return false;
		for (Direction d : Direction.values()) {
			BlockState n = targetAt(pos.relative(d));
			if (n != null && (n.is(Blocks.REDSTONE_WIRE) || n.getBlock() instanceof net.minecraft.world.level.block.DiodeBlock)) return true;
		}
		return false;
	}

	/** Something of ours is in a container of the build. */
	boolean sweepable() {
		return !tainted.isEmpty();
	}

	@Override
	public boolean hopperBelow(BlockPos pos) {
		if (lowAccess.containsKey(pos.asLong()) && held(pos.asLong())) return true;
		if (tanking != null && tanks.contains(pos.asLong()) && !tanks.contains(feetCell().asLong())) return true;
		// A helper in a one-block shaft gets sealed in as soon as its hatch or roof goes on.
		BlockState cap = targetAt(pos.above());
		if (cap != null && !cap.isAir() && !isTarget(pos)) {
			boolean sealed = true;
			for (Direction d : Direction.Plane.HORIZONTAL) {
				BlockState side = targetAt(pos.relative(d));
				if (side == null || side.isAir() || !side.isCollisionShapeFullBlock(level, pos.relative(d))) {
					sealed = false;
					break;
				}
			}
			if (sealed) return true;
		}
		if (cacti) for (Direction d : Direction.Plane.HORIZONTAL) {
			// A block beside a cactus makes it fall apart.
			BlockState t = targetAt(pos.relative(d));
			if (t != null && t.is(Blocks.CACTUS)) return true;
		}
		BlockState target = targetAt(pos.below());
		return isHopper(pos.below()) || target != null && target.is(Blocks.HOPPER);
	}

	private boolean isHopper(BlockPos p) {
		return level.getBlockState(p).getBlock() instanceof net.minecraft.world.level.block.HopperBlock;
	}

	/** Notices items that vanish into a hopper, and marks every container they can get to. */
	private void watchDrops() {
		Map<Integer, net.minecraft.world.entity.item.ItemEntity> now = new HashMap<>();
		for (var e : level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, player.getBoundingBox().inflate(12))) now.put(e.getId(), e);
		drops.forEach((id, e) -> {
			if (now.containsKey(id) || !e.isRemoved()) return;
			BlockPos p = isHopper(e.blockPosition()) ? e.blockPosition() : e.blockPosition().below();
			for (int i = 0; i < 40 && isHopper(p) && placed.contains(p.asLong()); i++) {
				tainted.add(p.asLong());
				p = p.relative(level.getBlockState(p).getValue(net.minecraft.world.level.block.HopperBlock.FACING));
				if (!isHopper(p) && level.getBlockState(p).hasBlockEntity() && placed.contains(p.asLong())) tainted.add(p.asLong());
			}
		});
		drops = now;
	}

	private boolean recovering;
	private long recoverUntil;

	/** Badly hurt: walls itself in, eats and waits until most of the health is back. */
	private boolean recover() {
		if (!cfg.defend || stock.creative() || player.containerMenu != player.inventoryMenu) return recovering = false;
		if (!recovering && player.getHealth() <= player.getMaxHealth() / 2 && tick > recoverUntil && (stock.food(false) != null || player.getFoodData().getFoodLevel() >= 18)) {
			recovering = true;
			recoverUntil = tick + 1500;
			AutoBuilder.LOG.info("RECOVER health {} food {} at {}", player.getHealth(), player.getFoodData().getFoodLevel(), player.position());
		}
		if (recovering && (player.getHealth() >= player.getMaxHealth() - 1 || tick > recoverUntil)) {
			AutoBuilder.LOG.info("RECOVERED health {} food {}", player.getHealth(), player.getFoodData().getFoodLevel());
			recovering = false;
			// Not at once again when it did not help.
			recoverUntil = tick + 200;
		}
		if (!recovering || !player.onGround()) return false;
		lastProgress = tick;
		message = "Healing";
		if (mining != null) {
			Hand.stopDestroyBlock();
			mining = null;
		}
		if (!path.isEmpty()) dropPath();
		goal = null;
		if (eating) return eat();
		if (!centred(feetCell(), 0.25)) {
			moveTo = Vec3.atBottomCenterOf(feetCell());
			if (++recoverSteps < 20) return true;
		}
		recoverSteps = 0;
		if (tick < nextAction) return true;
		if (wallIn()) nextAction = tick + delay();
		else eat();
		return true;
	}

	private int recoverSteps;

	/** Closes the next opening around the player. False when there is none. */
	private boolean wallIn() {
		BlockPos at = feetCell();
		List<BlockPos> open = new ArrayList<>();
		for (Direction d : Direction.Plane.HORIZONTAL) {
			open.add(at.relative(d));
			open.add(at.relative(d).above());
		}
		open.add(at.above(2));
		for (BlockPos p : open) {
			if (inBody(p) || !level.getBlockState(p).canBeReplaced() || !level.getFluidState(p).isEmpty() || !placeScaffold(p)) continue;
			// On the way to the room nobody comes back to clear up.
			if (phase == Phase.DIG) scaffolds.remove(p.asLong());
			return true;
		}
		return false;
	}

	/** Stands and hits the nearest monster in reach, with full swings and only when the crosshair is on it. */
	private boolean defend() {
		if (!cfg.defend || stock.creative() || !player.onGround() || player.containerMenu != player.inventoryMenu) return false;
		Vec3 eye = player.getEyePosition();
		double range = player.entityInteractionRange() - 0.1, near = range;
		net.minecraft.world.entity.Entity foe = null;
		boolean hide = phase == Phase.DIG && digger.goingDown(), seen = false;
		for (var e : level.getEntities(player, player.getBoundingBox().inflate(hide ? 16 : range), e -> e instanceof net.minecraft.world.entity.monster.Enemy && e.isAlive() && !e.hasCustomName())) {
			// Those that leave people alone until they are hit.
			if (e instanceof net.minecraft.world.entity.monster.Enderman m && !m.isCreepy() || e instanceof net.minecraft.world.entity.monster.zombie.ZombifiedPiglin p && !p.isAggressive()) continue;
			double d = Math.sqrt(e.getBoundingBox().distanceToSqr(eye));
			if (d >= near && (!hide || seen) || !player.hasLineOfSight(e)) continue;
			seen = true;
			if (d >= near) continue;
			near = d;
			foe = e;
		}
		if (foe == null) {
			// In a tunnel they would all come after it. A few blocks behind it and they cannot.
			if (!seen || eating || mining != null || !centred(feetCell(), 0.3)) return false;
			if (tick < nextAction) return true;
			if (!wallIn()) return false;
			nextAction = tick + delay();
			dropPath();
			return true;
		}
		if (eating) stopEating();
		if (mining != null) {
			Hand.stopDestroyBlock();
			mining = null;
		}
		lastProgress = tick;
		stock.holdWeapon();
		AABB box = foe.getBoundingBox();
		Vec3 at = new Vec3(box.getCenter().x, Mth.clamp(eye.y, box.minY + 0.1, box.maxY - 0.1), box.getCenter().z);
		float[] to = Placer.lookAt(eye, at);
		turnTo(to[0], to[1]);
		look = at;
		boolean on = box.contains(eye) || box.clip(eye, eye.add(player.getLookAngle().scale(range))).isPresent();
		if (on && player.getAttackStrengthScale(0.5F) >= 0.95F) {
			AutoBuilder.LOG.info("FIGHT {} at {} health {}", foe.getType().getDescription().getString(), foe.blockPosition().toShortString(), player.getHealth());
			Hand.attack(player, foe);
		}
		return true;
	}

	private boolean eating;
	private long eatStart, nextMeal;
	private int hungry;

	/** Eats when hungry and nothing else is going on. */
	private boolean eat() {
		if (eating) {
			if ((player.isUsingItem() || tick - eatStart < 4) && tick - eatStart < 100) {
				// Without the key held the game would stop eating at once.
				mc.options.keyUse.setDown(player.isUsingItem());
				return true;
			}
			stopEating();
			// Whatever stops it, building goes on in between.
			if (player.getFoodData().getFoodLevel() <= hungry) nextMeal = tick + 200;
			lastProgress = tick;
			nextAction = tick + 4;
			return true;
		}
		int food = player.getFoodData().getFoodLevel();
		if (stock.creative() || tick < nextMeal || food > 14 && !(food < 18 && player.getHealth() < player.getMaxHealth() - 2)) return false;
		if (!player.onGround() || mining != null || !path.isEmpty() || turning != null || tick < nextAction) return false;
		Item meal = stock.food(false);
		if (meal == null) {
			meal = stock.food(true);
			if (meal == null || food > 10 || phase == Phase.DIG) return false;
			restock.begin(meal);
			return true;
		}
		if (!stock.hold(meal)) return false;
		eating = true;
		eatStart = tick;
		hungry = food;
		Placer.useItem(mc, new float[] {player.getYRot(), player.getXRot()});
		mc.options.keyUse.setDown(player.isUsingItem());
		return true;
	}

	private void stopEating() {
		if (!eating) return;
		eating = false;
		mc.options.keyUse.setDown(false);
		if (mc.player != null && mc.player.isUsingItem()) Hand.releaseUsingItem(mc.player);
	}

	// ---- for the digger ----

	void digDone(BlockPos stand) {
		dug = true;
		home = stand;
		scaffolds.removeIf(k -> !digger.inRoom(BlockPos.of(k), 0));
		for (BlockPos p : digger.leftovers()) scaffolds.add(p.asLong());
		// The torches from digging go in the end, but for those beside the build.
		for (BlockPos p : BlockPos.betweenClosed(plan.min, plan.max)) if (level.getBlockState(p).getBlock() instanceof net.minecraft.world.level.block.TorchBlock) scaffolds.add(p.asLong());
		failed.clear();
		attempts.clear();
		dropped.clear();
		round = 0;
		beginPhase(Phase.BLOCKS);
		recountNeeds();
	}

	void waitTicks(int n) {
		nextAction = Math.max(nextAction, tick + n);
	}

	private double owed;

	/** Ticks until the next block. Speeds that do not divide 20 ticks come out right on average. */
	private int delay() {
		owed += Tempo.gap(cfg);
		int whole = (int) owed;
		owed -= whole;
		return whole;
	}

	int roundTrip() {
		return ping();
	}

	private boolean aiming;
	private Vec3 lastAt;
	private int aimTicks;

	/** Always on servers: a click from where the player does not look gets refused there. */
	private boolean looking() {
		return !mc.hasSingleplayerServer() || cfg.lookAtBlocks && cfg.followCamera;
	}

	private boolean looksFirst() {
		return looking() && phase != Phase.DIG;
	}

	/** With "Look at every block": turns there and is false until the view has arrived. */
	boolean aimed(float yaw, float pitch) {
		if (!looksFirst() || !player.onGround() && !player.isInWater()) return true;
		camera.exact = new float[] {yaw, pitch};
		if (angleTo(yaw, pitch) < 5 || ++aimTicks > 25) {
			aimTicks = 0;
			return true;
		}
		prof("a:look");
		aiming = true;
		return false;
	}

	private double angleTo(float yaw, float pitch) {
		return Math.toDegrees(Math.acos(Mth.clamp(Vec3.directionFromRotation(pitch, yaw).dot(player.getLookAngle()), -1, 1)));
	}

	void turnTo(float yaw, float pitch) {
		camera.exact = new float[] {yaw, pitch};
		if (!cfg.followCamera) {
			player.setYRot(yaw);
			player.setXRot(pitch);
		}
	}

	/** A block that stays: against lava and water, or for a hole in the floor. */
	boolean plug(BlockPos pos) {
		if (inBody(pos) || !level.getBlockState(pos).canBeReplaced() || !placeScaffold(pos)) return false;
		scaffolds.remove(pos.asLong());
		lastProgress = tick;
		waitTicks(delay());
		return true;
	}

	void expectFall() {
		plannedFall = true;
		guard = false;
	}

	/** The way down through solid ground, as straight as it gets. */
	boolean tunnel(BlockPos aim, Predicate<BlockPos> goal) {
		PathFinder finder = new PathFinder(level, this, stock.scaffoldCount(needed), 3, null);
		finder.eager = 6;
		BlockPos start = feetCell();
		List<PathFinder.Step> found = finder.find(start, aim, 0, goal, 30000);
		if (found != null) startPath(found, start, false);
		return found != null;
	}

	boolean walkToReach(BlockPos t) {
		return walk(t, 3.5, reaches(t, 4), 8000, 3);
	}

	boolean collect() {
		return fetchDrop(i -> true, 40, 2);
	}

	boolean inPlan(BlockPos p) {
		return net.minecraft.world.level.levelgen.structure.BoundingBox.fromCorners(plan.min, plan.max).isInside(p);
	}

	boolean placeTorch(BlockPos pos) {
		if (stock.loose(Items.TORCH) == 0 || !level.getBlockState(pos).isAir() || !stock.hold(Items.TORCH)) return false;
		Placer.Click click = Placer.find(player, player.getMainHandItem(), pos, Blocks.TORCH.defaultBlockState(), false);
		if (click == null || !Placer.perform(mc, click)) return false;
		if (phase != Phase.DIG && inPlan(pos)) scaffolds.add(pos.asLong());
		lastProgress = tick;
		waitTicks(4);
		return true;
	}

	@Override
	public boolean tunnels() {
		return phase == Phase.DIG;
	}

	private boolean recycling, thrifty;
	private long recycleAgain;
	private final LongOpenHashSet recycleTried = new LongOpenHashSet();

	/** Takes old scaffolding down again when hardly any blocks for new scaffolding are left. */
	private boolean recycle() {
		if (stock.creative() || scaffolds.isEmpty() || tick < recycleAgain) return false;
		int left = stock.scaffoldCount(needed);
		// Spare ones in a shulker box are quicker to get.
		if (!recycling && (left >= 12 || stock.scaffoldItem(needed, true) != null)) return false;
		if (!recycling) recycleTried.clear();
		recycling = left < 48;
		if (!recycling) return false;
		Item item = stock.scaffoldItem(needed, false);
		// Never build to get one block back.
		thrifty = true;
		boolean fetching = fetchDrop(i -> i == item || i == Items.DIRT, 8, 3);
		thrifty = false;
		if (fetching) return true;
		BlockPos best = null;
		double bestDist = Double.MAX_VALUE;
		for (long k : scaffolds) {
			BlockPos p = BlockPos.of(k);
			if (recycleTried.contains(k) || level.getBlockState(p).canBeReplaced() || level.getBlockState(p).getBlock() instanceof net.minecraft.world.level.block.TorchBlock) continue;
			double d = player.position().distanceTo(Vec3.atCenterOf(p)) - p.getY();
			if (d < bestDist) {
				bestDist = d;
				best = p;
			}
		}
		if (best == null) {
			thrifty = true;
			fetching = fetchDrop(i -> i == item || i == Items.DIRT, 32, 3);
			thrifty = false;
			if (fetching) return true;
			recycling = false;
			recycleAgain = tick + 1200;
			return false;
		}
		// One search per tick.
		recycleTried.add(best.asLong());
		takeDown(new Work(best, Kind.BREAK, null, Blocks.AIR.defaultBlockState()), player.blockInteractionRange() - 0.8, true);
		return true;
	}

	/** Walks to a wanted item lying around so it gets picked up. */
	private boolean fetchDrop(Predicate<Item> wanted, double range, int tries) {
		if (stock.creative()) return false;
		boolean packed = stock.freeSlots() == 0;
		net.minecraft.world.entity.item.ItemEntity best = null;
		for (var e : level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, player.getBoundingBox().inflate(range))) {
			// Not out of the room again for what fell into a cave.
			if (phase == Phase.DIG && (!digger.inRoom(e.blockPosition(), 0) || dump != null && e.blockPosition().distManhattan(dump) < 6)) continue;
			if (wanted.test(e.getItem().getItem()) && (!packed || stock.canMerge(e.getItem())) && dropTries.getOrDefault(e.getId(), 0) < tries && (best == null || e.distanceToSqr(player) < best.distanceToSqr(player))) best = e;
		}
		if (best == null) return false;
		dropTries.merge(best.getId(), 1, Integer::sum);
		BlockPos at = best.blockPosition();
		// Not down into a shaft for something that is not even short.
		if (missingNow.isEmpty() && at.getY() < feetCell().getY() - 1 && indoors(at)) return false;
		// Give it a moment: a fresh drop cannot be picked up at once.
		nextAction = tick + 10;
		walk(at, 0, c -> c.getY() == at.getY() && Math.max(Math.abs(c.getX() - at.getX()), Math.abs(c.getZ() - at.getZ())) <= 1, 8000, PLACE_COST);
		return true;
	}

	private void finish() {
		recountNeeds();
		int left = total - done;
		int unfilled = cfg.fillContainers ? plan.contents.size() - filled.size() : 0;
		int unlocked = plan.crafterSlots.size() - craftersDone.size();
		boolean complete = left == 0 && unfilled == 0 && unlocked == 0 && (!cfg.cleanScaffold || scaffolds.isEmpty());
		String text = complete ? "Finished: all " + total + " blocks are right" + (kept.isEmpty() ? "" : ", " + kept.size() + " scaffolds kept inside") : "Incomplete: " + done + " of " + total + " blocks are right";
		if (!scaffolds.isEmpty() && cfg.cleanScaffold) text += ", " + scaffolds.size() + " scaffold left, one at " + BlockPos.of(scaffolds.iterator().nextLong()).toShortString();
		if (left > 0 && !stock.creative() && stock.scaffoldCount(needed) < 4) text += ", out of scaffolding blocks: carry more dirt";
		if (unfilled > 0) text += ", " + unfilled + " containers unconfirmed";
		if (unlocked > 0) text += ", " + unlocked + " crafters unconfirmed";
		if (dirty != null) text += ", but a helper item is stuck in the container at " + dirty.toShortString();
		for (int y = plan.min.getY(); y <= lastLayer; y++) {
			for (long k : layers.getOrDefault(y, new LongArrayList())) {
				BlockPos p = BlockPos.of(k);
				BlockState t = plan.targets.get(k);
				if (!loaded(p) && seenDone.contains(k)) continue;
				if (!t.isAir() && !States.isAutomatic(t) && !machineMoved(p) && !States.done(level, p, level.getBlockState(p), t, false)) failed.add(k);
			}
		}
		if (complete) learnPace();
		else {
			for (long k : plan.crafterSlots.keySet()) if (!craftersDone.contains(k)) failed.add(k);
			if (cfg.fillContainers) for (long k : plan.contents.keySet()) if (!filled.contains(k)) failed.add(k);
			failed.addAll(scaffolds);
		}
		halt(complete ? Status.DONE : Status.PAUSED, text);
	}

	// ---- choosing work ----

	public BlockState targetAt(BlockPos pos) {
		return plan.targets.get(pos.asLong());
	}

	private Work refresh(Work w) {
		if (w.kind == Kind.SCOOP) {
			BlockState now = level.getBlockState(w.pos);
			if ((!now.is(w.want.getBlock()) && !(w.want.is(Blocks.WATER) && now.is(Blocks.BUBBLE_COLUMN))) || !now.getFluidState().isSource()) return null;
			BlockState target = targetAt(w.pos);
			return target == null || target.isAir() || renews(w.pos) ? w : null;
		}
		if (w.kind == Kind.BREAK && scaffolds.contains(w.pos.asLong())) return w;
		BlockState t = targetAt(w.pos);
		return t == null ? null : workAt(w.pos, t);
	}

	private Work workAt(BlockPos pos, BlockState target) {
		long key = pos.asLong();
		if (failed.contains(key) || deferred.contains(key)) return null;
		// Wait for the server, but no longer than until something changes.
		if (busy.get(key) > tick && busyState.get(key) == level.getBlockState(pos)) return null;
		BlockState now = level.getBlockState(pos);
		if (tanking != null && !tanking.cells.contains(key)) return null;
		boolean blocks = phase == Phase.BLOCKS || phase == Phase.START;
		if (!loaded(pos)) {
			boolean mine = States.isFluidTarget(target) ? phase == (target.is(Blocks.LAVA) ? Phase.LAVA : Phase.WATER) : blocks && !target.isAir() && !States.isAutomatic(target);
			return mine && !seenDone.contains(key) ? new Work(pos, Kind.APPROACH, null, target) : null;
		}
		if (target.isAir()) {
			boolean clear = blocks && cfg.clearArea && !now.isAir() && !(now.getBlock() instanceof LiquidBlock) && !scaffolds.contains(key) && !kept.contains(key);
			return clear && mayMine(pos, now) ? new Work(pos, Kind.BREAK, null, target) : null;
		}
		if (phase == Phase.WATER && now.is(Blocks.ICE) && sourceIce.contains(key)) {
			return new Work(pos, Kind.BREAK, null, target);
		}
		if (phase == Phase.SWEEP) return tainted.contains(key) ? new Work(pos, Kind.SWEEP, null, target) : null;
		if (machineMoved(pos)) return null;
		if (phase == Phase.FILL) {
			if (!plan.contents.containsKey(key) || fillLayer != null && layerOf(pos, target) != fillLayer) return null;
			if (plan.crafterSlots.containsKey(key) && !craftersDone.contains(key)) return null;
			return States.placedRight(level, pos, now, target, false) ? fillWork(pos, target) : null;
		}
		if (States.isAutomatic(target)) {
			boolean other = blocks && !target.is(Blocks.PISTON_HEAD) && !target.is(Blocks.MOVING_PISTON) && !target.is(Blocks.STRUCTURE_VOID)
				&& !(target.getBlock() instanceof LiquidBlock) && !now.canBeReplaced() && !States.sameBlock(now.getBlock(), target.getBlock());
			return other && mayMine(pos, now) ? new Work(pos, Kind.BREAK, null, target) : null;
		}
		if (States.isFluidTarget(target)) {
			if (phase == Phase.BLOCKS && earlyLava.contains(key) && now.canBeReplaced() && !States.placedRight(level, pos, now, target, false)) {
				boolean ready = true;
				for (BlockPos q : pond(pos)) ready &= basinStands(q);
				if (ready) return with(pos, Kind.FLUID, States.itemsFor(target), target);
				postponed = true;
				return null;
			}
			if (phase != (target.is(Blocks.LAVA) ? Phase.LAVA : Phase.WATER) || States.placedRight(level, pos, now, target, false)) return null;
			if (!now.canBeReplaced()) return mayMine(pos, now) ? new Work(pos, Kind.BREAK, null, target) : null;
			if (tanks.contains(key) && formsAlone(pos)) return null;
			return target.is(Blocks.LAVA) ? with(pos, Kind.FLUID, States.itemsFor(target), target) : waterSource(pos, target);
		}
		if (Rails.isRail(target) && blocks) {
			if (Rails.isRail(now) && now.getBlock() == target.getBlock()) {
				if (railsMove(pos) || !rails().isWrong(pos)) return null;
				return attempts.get(key) < 6 && mayMine(pos, now) ? new Work(pos, Kind.BREAK, null, target) : null;
			}
			if (now.canBeReplaced() && target.canSurvive(level, pos) && round < MAX_ROUNDS * 4 - 2) {
				if (railsMove(pos)) return null;
				if (round < 6 && !rails().isNext(pos) || !rails().fits(pos, target)) {
					postponed = true;
					return null;
				}
			}
		}
		if (States.done(level, pos, now, target, false)) {
			boolean crafter = blocks && plan.crafterSlots.containsKey(key) && !craftersDone.contains(key);
			return crafter ? new Work(pos, Kind.CRAFTER, null, target) : null;
		}
		if (phase == Phase.WATER && States.needsWaterlogging(now, target) && States.placedRight(level, pos, now, target, false)) {
			return with(pos, Kind.FLUID, List.of(Items.WATER_BUCKET), target);
		}
		boolean lid = heldOpen(key);
		if (lid || !wetDone && States.growsInWater(target)) {
			if (phase != (lid && lavaLids.contains(key) ? Phase.LAVA : Phase.WATER)) return null;
			if (lid && !mayClose(key)) return null;
			blocks = true;
		}
		// Filled on a later look: it goes on right away too, not after a new climb from the ground.
		if (phase == Phase.WATER && lids.containsKey(key) && !lavaLids.contains(key) && mayClose(key)) blocks = true;
		if (!blocks) return null;
		if (tanks.contains(key) && States.growsInWater(target) && now.getFluidState().isSource() && isWet(pos.below()) && States.growsInWater(targetAt(pos.below())) && !level.getBlockState(pos.below()).is(Blocks.KELP) && !level.getBlockState(pos.below()).is(Blocks.KELP_PLANT)) return null;
		if (States.growsInWater(target) && now.canBeReplaced() && !(now.getFluidState().is(net.minecraft.tags.FluidTags.WATER) && now.getFluidState().isFull())) {
			// A source above the column can fill every planting position in one pour.
			if (tanks.contains(key) && formsAlone(pos)) return null;
			if (phase == Phase.WATER && tanking == null && (target.is(Blocks.KELP) || target.is(Blocks.KELP_PLANT))) {
				for (int dy = 1; dy <= 12; dy++) {
					BlockPos top = pos.above(dy);
					BlockState t = targetAt(top);
					if (t == null || !t.getFluidState().is(net.minecraft.tags.FluidTags.WATER)) break;
					if (t.is(Blocks.WATER) && t.getFluidState().isSource()) {
						if (!deferred.contains(top.asLong()) && !level.getFluidState(top).isSource() && level.getBlockState(top).canBeReplaced()) {
							return workAt(top, t);
						}
						break;
					}
				}
			}
			return waterSource(pos, target);
		}
		if (!started && isStarter(pos, target)) {
			starters = true;
			return null;
		}
		// Opened from the wrong side. Closing it and opening it from the other side turns it round.
		if (flipped(now, target)) return new Work(pos, Kind.CLICK, null, target);
		if (States.placedRight(level, pos, now, target, false)) return States.needsClick(now, target) ? new Work(pos, Kind.CLICK, null, target) : null;

		BlockState first = States.firstStage(target);
		if (first != target && (now.getBlock() == first.getBlock() || first.is(Blocks.DIRT) && now.is(Blocks.GRASS_BLOCK))) {
			if (target.getBlock() instanceof FlowerPotBlock pot) return with(pos, Kind.USE, List.of(pot.getPotted().asItem()), target);
			if (!level.getBlockState(pos.above()).isAir()) return null;
			Item tool = tool(target.is(Blocks.FARMLAND));
			return with(pos, Kind.USE, List.of(tool), target);
		}
		if (now.canBeReplaced() || States.isPartial(level, pos, now, target)) {
			if (target.getBlock() instanceof FallingBlock && FallingBlock.isFree(level.getBlockState(pos.below()))) return null;
			// Dust placed on temporary dirt pops off into the hoppers when its support is replaced.
			if (target.is(Blocks.REDSTONE_WIRE) && isScaffold(pos.below()) && !isBuilt(pos.below())) {
				postponed = true;
				return null;
			}
			if (held(key)) {
				postponed = true;
				return null;
			}
			if (notYet(pos, target)) return null;
			// Until its water arrives, no viewing angle can make sugar cane survive.
			if (first.is(Blocks.SUGAR_CANE) && !first.canSurvive(level, pos)) return null;
			if (round < 3 && !first.canSurvive(level, pos)) {
				// What it stands on is not there yet.
				postponed = true;
				return null;
			}
			List<Item> items = States.itemsFor(target);
			return items.isEmpty() ? null : with(pos, Kind.PLACE, items, target);
		}
		return mayMine(pos, now) ? new Work(pos, Kind.BREAK, null, target) : null;
	}

	/** Redstone that would go off if it were placed now. Tried again in the next round, explosives only without power. */
	private boolean notYet(BlockPos pos, BlockState target) {
		// A powered piston is often held still by what gets built in front of it, so it waits for all of that.
		boolean piston = target.getBlock() instanceof net.minecraft.world.level.block.piston.PistonBaseBlock;
		boolean late = piston || target.getBlock() instanceof ObserverBlock;
		boolean wait = round == 0 || late && round < 3 || target.is(Blocks.TNT);
		if (!wait) return false;
		boolean no = States.wouldFire(level, pos, target) || machine && isPower(target) && feeds(pos);
		if (target.getBlock() instanceof ObserverBlock) {
			// What it watches comes first, or placing that would trigger it.
			BlockPos seen = pos.relative(target.getValue(ObserverBlock.FACING));
			BlockState t = targetAt(seen);
			// Unless that stands on the observer itself.
			no = t != null && !t.isAir() && !lookingUp(pos, target) && !(target.getValue(ObserverBlock.FACING) == Direction.UP && !t.isCollisionShapeFullBlock(level, seen)) && !failed.contains(seen.asLong()) && !States.placedRight(level, seen, level.getBlockState(seen), t, false);
		}
		if (target.is(Blocks.REDSTONE_BLOCK)) {
			// A piston powered through the block above it stays still as long as nothing next to it changes. So the piston goes first and its power last.
			for (Direction d : Direction.values()) {
				BlockPos under = pos.relative(d).below();
				BlockState t = d == Direction.DOWN ? null : targetAt(under);
				if (t != null && t.getBlock() instanceof net.minecraft.world.level.block.piston.PistonBaseBlock && !t.getValue(net.minecraft.world.level.block.piston.PistonBaseBlock.EXTENDED) && under.distManhattan(pos) > 1
					&& !failed.contains(under.asLong()) && !States.sameBlock(level.getBlockState(under).getBlock(), t.getBlock()) && !States.wouldFire(level, under, t)) no = true;
			}
		}
		if (no && (round == 0 || late)) postponed = true;
		return no;
	}

	private static boolean flipped(BlockState now, BlockState want) {
		return now.getBlock() instanceof FenceGateBlock && now.getBlock() == want.getBlock() && now.getValue(FenceGateBlock.FACING) == want.getValue(FenceGateBlock.FACING).getOpposite();
	}

	/** A gate opens away from the player, and turns round for that. */
	private boolean clickable(Work w, Vec3 eye) {
		// Opening the trapdoor underfoot would end in a fall.
		if (w.kind == Kind.CLICK && supports(w.pos) && eye.equals(player.getEyePosition())) return false;
		BlockState now = level.getBlockState(w.pos);
		if (w.kind != Kind.CLICK || !(now.getBlock() instanceof FenceGateBlock) || now.getBlock() != w.want.getBlock() || now.getValue(FenceGateBlock.OPEN)) return true;
		var hit = Placer.visible(player, eye, w.pos);
		if (hit == null) return false;
		Direction facing = Direction.fromYRot(Placer.lookAt(eye, hit.getLocation())[0]), want = w.want.getValue(FenceGateBlock.FACING);
		return flipped(now, w.want) ? facing == want : facing != want.getOpposite();
	}

	private Item tool(boolean hoe) {
		for (Item i : stock.loose.keySet()) if (i.getDefaultInstance().is(hoe ? ItemTags.HOES : ItemTags.SHOVELS)) return i;
		return hoe ? Items.STONE_HOE : Items.STONE_SHOVEL;
	}

	private Work with(BlockPos pos, Kind kind, List<Item> items, BlockState want) {
		for (Item i : items) if (stock.has(i)) return new Work(pos, kind, i, want);
		if (!items.isEmpty()) missingNow.merge(items.getFirst(), 1, Integer::sum);
		return null;
	}

	private boolean mayMine(BlockPos pos, BlockState now) {
		if (scaffolds.contains(pos.asLong()) || kept.contains(pos.asLong())) return true;
		if (phase == Phase.DIG) return digger.mayMine(pos, now);
		if (now.getDestroySpeed(level, pos) < 0 || now.is(Blocks.PISTON_HEAD) || now.is(Blocks.MOVING_PISTON)) return false;
		// Never empty somebody's chest: only containers placed by the builder may go.
		return cfg.replaceWrong && (!now.hasBlockEntity() || placed.contains(pos.asLong()));
	}

	boolean cheapToGet(Work w) {
		return w.item == null || stock.creative() || stock.loose(w.item) > 0;
	}

	private record Near(Work work, double score) {}

	private List<Work> pickInReach() {
		List<Work> here = pickInReach(0);
		return here.isEmpty() && phase == Phase.BLOCKS && reviews == 0 && AHEAD > 0 ? pickInReach(AHEAD) : here;
	}

	/** How many layers up it may build from where it stands, so it comes by less often. */
	private static final int AHEAD = 0;

	/** Nothing is left to do close to this cell in the layers below it. */
	/** A roof over a tank waits until that is full: no bucket gets in after it. */
	private boolean roofsTank(BlockPos p) {
		long under = p.below().asLong();
		return !wetDone && tanks.contains(under) && unfilledAt(under);
	}

	private boolean doneBelow(BlockPos p) {
		if (roofsTank(p)) return false;
		for (int y = layer; y < p.getY(); y++) {
			for (int x = p.getX() - 2; x <= p.getX() + 2; x++) {
				for (int z = p.getZ() - 2; z <= p.getZ() + 2; z++) {
					BlockState t = plan.targets.get(BlockPos.asLong(x, y, z));
					if (t != null && workAt(new BlockPos(x, y, z), t) != null) return false;
				}
			}
		}
		return true;
	}

	/** What needs little turning comes first when the view goes to every block. */
	private double turn(Vec3 eye, BlockPos p) {
		float[] to = Placer.lookAt(eye, Vec3.atCenterOf(p));
		return angleTo(to[0], to[1]) / 9;
	}

	private List<Work> pickInReach(int ahead) {
		Vec3 eye = player.getEyePosition();
		int feet = Mth.floor(player.getY() + 0.2);
		List<Near> found = new ArrayList<>();
		int r = Mth.ceil(player.blockInteractionRange());
		BlockPos c = BlockPos.containing(eye);
		Item held = player.getMainHandItem().getItem();
		for (int y = c.getY() - r; y <= c.getY() + r; y++) {
			if (y > layer + 1 + ahead || y > feet + (ahead > 0 ? 2 : 3) && (ahead > 0 || !lowOk)) break;
			if (ahead > 0 && y <= layer) continue;
			for (int x = c.getX() - r; x <= c.getX() + r; x++) {
				for (int z = c.getZ() - r; z <= c.getZ() + r; z++) {
					BlockState t = plan.targets.get(BlockPos.asLong(x, y, z));
					if (t == null) continue;
					BlockPos p = new BlockPos(x, y, z);
					if (layerOf(p, t) > layer + ahead) continue;
					if (hushed.get(p.asLong()) > tick) continue;
					Work w = workAt(p, t);
					if (w == null || w.kind == Kind.APPROACH || !inReach(w, 0.1)) continue;
					if (ahead > 0 && !doneBelow(p) || paver != null && (onTheWay || paver.needs(p))) continue;
					if ((onTheWay || ahead > 0) && (w.kind != Kind.PLACE || !cheapToGet(w) || inBody(p) || onRoute(p))) continue;
					found.add(new Near(w, y * 100 + (w.item != null && w.item == held ? 0 : 20) + (cheapToGet(w) ? 0 : 10000) + eye.distanceTo(Vec3.atCenterOf(p)) + (looksFirst() ? turn(eye, p) : 0) - (lavaLids.contains(p.asLong()) ? 5000 : 0)));
				}
			}
		}
		found.sort(java.util.Comparator.comparingDouble(Near::score));
		return found.stream().map(Near::work).toList();
	}

	/** The cells of this layer that are nearest and still to be done, the best one first. */
	private List<Work> nearby = List.of();

	private Work nearestInLayer() {
		return nearestOf(layers.get(layer));
	}

	private Work nearestOf(LongArrayList cells) {
		List<Near> found = new ArrayList<>();
		nearby = List.of();
		if (cells == null) return null;
		Vec3 at = player.position();
		soon.clear();
		for (int i = 0; i < cells.size(); i++) {
			long k = cells.getLong(i);
			BlockPos p = BlockPos.of(k);
			Work w = workAt(p, plan.targets.get(k));
			if (w == null) continue;
			if (w.item != null) soon.add(w.item);
			found.add(new Near(w, at.distanceTo(Vec3.atCenterOf(p)) + (cheapToGet(w) ? 0 : 1000) - (lavaLids.contains(k) ? 100 : 0)));
		}
		if (found.isEmpty()) return null;
		found.sort(java.util.Comparator.comparingDouble(Near::score));
		// Those that need a trip to a shulker box only count when nothing else is left.
		double limit = found.getFirst().score + 500;
		nearby = found.stream().limit(16).filter(n -> n.score < limit && n.work.kind != Kind.APPROACH).map(Near::work).toList();
		return found.getFirst().work;
	}

	private boolean inReach(Work w, double margin) {
		Vec3 eye = player.getEyePosition();
		if (w.kind == Kind.FLUID) return safePour(feetCell(), w) && Placer.aimBucket(player, eye, w.pos, w.item == Items.WATER_BUCKET) != null && !inBody(w.pos);
		if (w.kind == Kind.SCOOP) return Placer.aimScoop(player, eye, w.pos) != null;
		if (distance(eye, w.pos) > player.blockInteractionRange() - margin) return false;
		if (w.kind == Kind.PLACE && head(w) != null && inBody(head(w))) return false;
		if (w.kind == Kind.PLACE) return !inBody(w.pos) || w.want.getCollisionShape(level, w.pos).isEmpty() || canPillarInto(w);
		return !(w.kind == Kind.BREAK && supports(w.pos)) && Placer.sees(player, eye, w.pos) && clickable(w, eye);
	}

	/** Where the other half of a bed goes, or null. The game puts it there even when someone stands in it. */
	private static BlockPos head(Work w) {
		return w.want != null && w.want.getBlock() instanceof net.minecraft.world.level.block.BedBlock ? w.pos.relative(net.minecraft.world.level.block.BedBlock.getConnectedDirection(w.want)) : null;
	}

	private boolean inBody(BlockPos p) {
		return player.getBoundingBox().intersects(new AABB(p));
	}

	/** Placing it would leave the builder in a hole with no way out. */
	private boolean shutsIn(BlockPos p) {
		BlockPos c = feetCell();
		int dy = p.getY() - c.getY();
		if (round > 1 || dy < 0 || dy > 2 || Math.abs(p.getX() - c.getX()) + Math.abs(p.getZ() - c.getZ()) > 1) return false;
		return !canLeave(c, p) && canLeave(c, null);
	}

	private boolean canLeave(BlockPos c, BlockPos put) {
		PathFinder f = new PathFinder(level, this, stock.scaffoldCount(needed), 3, null);
		if (put != null) f.with(put);
		gentle = true;
		boolean out = f.find(c, c, 0, q -> q.distManhattan(c) >= 4, 300) != null || f.gaveUp;
		gentle = false;
		return out;
	}

	/** The player stands on this block. */
	private boolean supports(BlockPos p) {
		return player.getBoundingBox().move(0, -0.6, 0).intersects(new AABB(p)) && p.getY() < player.getY() - 0.05;
	}

	private static double flatDistance(BlockPos a, BlockPos b) {
		return Math.hypot(a.getX() - b.getX(), a.getZ() - b.getZ());
	}

	static double distance(Vec3 eye, BlockPos p) {
		return Math.sqrt(new AABB(p).distanceToSqr(eye));
	}

	// ---- walking ----

	/** The cell the player stands in, also when the middle of the body is over a ledge. */
	BlockPos feetCell() {
		BlockPos c = BlockPos.containing(player.getX(), player.getY() + 0.2, player.getZ());
		if (!Double.isNaN(PathFinder.standHeight(level, c))) return c;
		BlockPos best = c;
		double bestDist = 0.81;
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				BlockPos n = c.offset(dx, 0, dz);
				double d = Math.max(Math.abs(player.getX() - n.getX() - 0.5), Math.abs(player.getZ() - n.getZ() - 0.5));
				if (d < bestDist && !Double.isNaN(PathFinder.standHeight(level, n))) {
					bestDist = d;
					best = n;
				}
			}
		}
		return best;
	}

	private Vec3 eyeAt(BlockPos cell) {
		double h = PathFinder.standHeight(level, cell);
		return new Vec3(cell.getX() + 0.5, (Double.isNaN(h) ? cell.getY() : h) + player.getEyeHeight(net.minecraft.world.entity.Pose.STANDING), cell.getZ() + 0.5);
	}

	/** Avoid standing in the path of a column while pouring its source. */
	private boolean safePour(BlockPos feet, Work w) {
		if (w.item == Items.LAVA_BUCKET) {
			if (earlyLava.contains(w.pos.asLong()) && !basinStands(w.pos)) return false;
			return !feet.equals(w.pos) && !feet.above().equals(w.pos) && !feet.below().equals(w.pos)
				&& (feet.getY() > w.pos.getY() || Math.max(Math.abs(feet.getX() - w.pos.getX()), Math.abs(feet.getZ() - w.pos.getZ())) >= 2);
		}
		if (w.item != Items.WATER_BUCKET) return true;
		if (pourPositions.getOrDefault(w.pos.asLong(), Set.of()).contains(feet)) return false;
		if (feet.getY() > w.pos.getY()) return true;
		for (BlockPos cell : List.of(feet, feet.above())) {
			BlockState t = targetAt(cell);
			if (t != null && t.getFluidState().is(net.minecraft.tags.FluidTags.WATER)) return false;
		}
		return true;
	}

	// Down-facing rods and boxes need a temporary ceiling when the design has none.
	private boolean ceilingSupport(BlockPos p, Direction access) {
		BlockPos cap = p.above();
		if (isTarget(cap) || !level.getBlockState(cap).isAir()) return false;
		// Build the column from floor height, then step into the recess to click its underside.
		for (Direction side : new Direction[] {access.getClockWise(), access.getCounterClockWise(), access.getOpposite()}) {
			BlockPos from = p.relative(side);
			if (isTarget(from) || isTarget(from.above()) || !level.getBlockState(from).isAir()
					|| !level.getBlockState(from.below()).isCollisionShapeFullBlock(level, from.below())) continue;
			if (!feetCell().equals(from)) {
				if (walk(from, 0, from::equals, 1500, PLACE_COST)) return true;
				continue;
			}
			if (!player.onGround() || !centred(from, 0.15)) {
				moveTo = Vec3.atBottomCenterOf(from);
				return true;
			}
			if (placeScaffold(cap)) return true;
			for (Direction d : Direction.Plane.HORIZONTAL) {
				if (d == side || d == access) continue;
				BlockPos base = p.relative(d);
				if (isTarget(base) || isTarget(base.above()) || !level.getBlockState(base.above()).isAir()) continue;
				if (placeScaffold(base.above())) return true;
				if (level.getBlockState(base).isAir() && placeScaffold(base)) return true;
			}
			return false;
		}
		return false;
	}

	/** Water cells the roof was climbed for in this round. */
	private final LongOpenHashSet climbed = new LongOpenHashSet();

	private boolean goTo(Work w) {
		if (w.kind == Kind.APPROACH) {
			// Too far to be loaded: walk about one chunk closer and look again.
			double left = Math.max(0, flatDistance(feetCell(), w.pos) - 16);
			if (!walk(w.pos, left, c -> flatDistance(c, w.pos) <= left, 15000, PLACE_COST)) return false;
			goal = w;
			return true;
		}
		if (w.kind == Kind.PLACE && canPillarInto(w)) {
			startPath(List.of(new PathFinder.Step(w.pos.above(), PathFinder.Move.PILLAR, w.pos, List.of())), null, lowOk);
			return true;
		}
		// During the cleanup there may be no room for a box up here. It gets more on the ground.
		if (!stock.creative() && stock.scaffoldCount(needed) < 12 && phase != Phase.CLEAN && phase != Phase.CLEAN_LAVA) {
			Item more = stock.scaffoldItem(needed, true);
			if (more != null) {
				restock.begin(more);
				return true;
			}
		}
		BlockPos t = w.pos;
		double range = player.blockInteractionRange() - 0.25;
		Predicate<BlockPos> can = switch (w.kind) {
			case FLUID -> c -> !blind.contains(c.asLong() * 31 + t.asLong()) && safePour(c, w) && c.getY() >= t.getY() - (w.item == Items.WATER_BUCKET ? 1 : 0) && !c.equals(t)
				&& (!w.want.is(Blocks.LAVA) || Math.max(Math.abs(c.getX() - t.getX()), Math.abs(c.getZ() - t.getZ())) >= 2)
				&& Placer.aimBucket(player, eyeAt(c), t, w.item == Items.WATER_BUCKET) != null;
			case SCOOP -> c -> !blind.contains(c.asLong() * 31 + t.asLong()) && !c.equals(t) && c.distSqr(t) < 49 && Placer.aimScoop(player, eyeAt(c), t) != null;
			default -> c -> canFrom(w, c, range);
		};
		if (w.kind == Kind.PLACE && !lowAccess.isEmpty() && t.getY() == plan.min.getY() + 1) {
			for (Direction d : Direction.Plane.HORIZONTAL) {
				BlockPos recess = t.relative(d).below();
				if (!t.equals(lowAccess.get(recess.asLong())) || !level.getBlockState(recess).isAir()) continue;
				if (ceilingTries.get(t.asLong()) >= 12) {
					failed.add(t.asLong());
					return false;
				}
				if (w.want.getOptionalValue(BlockStateProperties.FACING).orElse(null) == Direction.DOWN
						&& !isTarget(t.above()) && level.getBlockState(t.above()).isAir()) {
					ceilingTries.addTo(t.asLong(), 1);
					if (!ceilingSupport(t, d)) return false;
					nextAction = tick + delay();
					return true;
				}
				if (!feetCell().equals(recess)) {
					if (walk(recess, 0, recess::equals, 4000, PLACE_COST)) return true;
					continue;
				}
				if (!centred(recess, 0.12) || !player.onGround()) {
					moveTo = Vec3.atBottomCenterOf(recess);
					return true;
				}
				ceilingTries.addTo(t.asLong(), 1);
				return clicks(w, player.getEyePosition()) && perform(w, true);
			}
		}
		// From above or at most one below first: then the builder never walls itself in. Any other cell that can be done sooner will do.
		// Holes dug while cleaning up are closed from wherever is nearest, best from below, where the builder can get away.
		// A pillar costs far more per block than walking. Search vertically first on a tall return trip.
		if (t.getY() - feetCell().getY() > 12 && w.kind == Kind.PLACE && stock.scaffoldCount(needed) > 0) {
			PathFinder up = new PathFinder(level, this, stock.scaffoldCount(needed), PLACE_COST, null);
			up.eager = 4;
			up.vertical = true;
			BlockPos start = feetCell();
			List<PathFinder.Step> ascent = up.find(start, t, range, can, 1800);
			if (ascent != null) {
				startPath(ascent, start, false);
				arriveFor(w, true);
				return true;
			}
		}
		if (reviews > 0 && w.kind == Kind.PLACE) {
			if (walk(t, range, c -> c.getY() < t.getY() && can.test(c), 3000, PLACE_COST)) {
				arriveFor(w, true);
				return true;
			}
		}
		if (w.kind != Kind.FLUID && w.kind != Kind.SCOOP) {
			BlockPos start = feetCell();
			List<PathFinder.Step> way = new PathFinder(level, this, stock.scaffoldCount(needed), PLACE_COST, null).findBest(start, t, range, c -> {
				double gain = 0;
				for (Work o : nearby) if (c.getY() >= o.pos.getY() - 3 && o.pos.distSqr(c) <= (range + 3) * (range + 3)) gain += workFrom(o, c, range);
				return gain;
			}, 8000);
			if (way != null) {
				BlockPos end = way.isEmpty() ? start : way.getLast().cell();
				Work first = null;
				double most = 0;
				for (Work o : nearby) {
					double gain = end.getY() >= o.pos.getY() - 3 ? workFrom(o, end, range) : 0;
					if (gain > most) {
						most = gain;
						first = o;
					}
				}
				if (first != null) {
					startPath(way, start, false);
					arriveFor(first, false);
					return true;
				}
			}
		} else if (w.kind == Kind.SCOOP) {
			if (!walk(t, range, can, 6000, PLACE_COST)) return false;
			arriveFor(w, false);
			return true;
		} else if (walk(t, range, c -> c.distSqr(t) < 49 && can.test(c), lids.isEmpty() || tanking != null ? 10000 : 40000, PLACE_COST)) {
			arriveFor(w, false);
			return true;
		}
		// From the ground the broad search can spend its entire budget below an exposed bank.
		// Aim directly above it so the height estimate includes the climb back from the supply box.
		if (w.kind == Kind.FILL && nearby.contains(w)) {
			if (fillLayer == null || t.getY() <= feetCell().getY() || !PathFinder.isPassable(level, t.above())) return false;
			BlockPos start = feetCell();
			PathFinder up = new PathFinder(level, this, stock.scaffoldCount(needed), PLACE_COST, null);
			up.vertical = true;
			up.eager = 4;
			List<PathFinder.Step> route = up.find(start, t.above(), 0, can, 3000);
			if (route == null) return false;
			startPath(route, start, false);
			arriveFor(w, true);
			return true;
		}
		if (w.kind == Kind.FLUID && tanking == null && climbed.add(t.asLong())) {
			// The way in may lead over the roof, too far round for a search from the ground.
			PathFinder up = new PathFinder(level, this, stock.scaffoldCount(needed), PLACE_COST, null);
			up.vertical = true;
			up.eager = 4;
			BlockPos start = feetCell(), roof = new BlockPos(t.getX(), lastLayer + 1, t.getZ());
			List<PathFinder.Step> route = up.find(start, roof, 0, c -> c.getY() >= roof.getY() && flatDistance(c, t) <= 8, 8000);
			if (route != null && !route.isEmpty()) {
				startPath(route, start, false);
				return true;
			}
		}
		if (w.kind == Kind.FLUID) AutoBuilder.LOG.info("NOPOUR {} from {} scaffolding {}", t.toShortString(), feetCell().toShortString(), stock.scaffoldCount(needed));
		if (w.kind != Kind.FLUID && walk(t, range, can, reviews == 0 && (round < 2 || feetCell().distSqr(t) < 1024) ? 8000 : 40000, PLACE_COST)) {
			arriveFor(w, true);
			return true;
		}
		// Nothing to click on yet: go near and give it some support first.
		if (w.kind == Kind.PLACE && walk(t, range, c -> !c.equals(t) && !c.above().equals(t) && c.getY() >= t.getY() && distance(eyeAt(c), t) <= range - 0.5, 4000, PLACE_COST)) {
			arriveFor(w, false);
			return true;
		}
		if (stock.scaffoldCount(needed) == 0) message = "Tip: carry some spare dirt or cobblestone for scaffolding";
		return false;
	}

	/** How much doing this from that cell is worth: leaning out for it takes some of the gain away. */
	private double workFrom(Work w, BlockPos c, double range) {
		if (!canFrom(w, c, range)) return 0;
		return w.kind != Kind.PLACE || clicks(w, eyeAt(c)) ? 4 : 3;
	}

	private final LongOpenHashSet blind = new LongOpenHashSet();

	private boolean canFrom(Work w, BlockPos c, double range) {
		BlockPos t = w.pos;
		if (blind.contains(c.asLong() * 31 + t.asLong()) || w.kind == Kind.BREAK && covers(c, t)) return false;
		return !c.equals(t) && !c.equals(head(w)) && !c.above().equals(t) && !((w.kind == Kind.BREAK || w.kind == Kind.CLICK) && c.below().equals(t)) && distance(eyeAt(c), t) <= range
			&& (w.kind == Kind.PLACE ? clicks(w, eyeAt(c)) || leanSpot(w, c) != null : Placer.sees(player, eyeAt(c), t) && clickable(w, eyeAt(c)));
	}

	private void arriveFor(Work w, boolean low) {
		goal = w;
		goalLow = low;
		BlockPos end = path.isEmpty() ? feetCell() : path.getLast().cell();
		if (w.kind == Kind.PLACE && !clicks(w, eyeAt(end))) lean = leanSpot(w, end);
	}

	/** With the eyes there, some click places exactly this block. */
	private boolean clicks(Work w, Vec3 eye) {
		return Placer.canClick(player, eye, w.pos) && Placer.find(player, eye, w.item.getDefaultInstance(), w.pos, States.firstStage(w.want), false) != null;
	}

	/** Where to crouch over the edge of this cell to be able to place it, or null. */
	private Vec3 leanSpot(Work w, BlockPos c) {
		if (leans(w, c)) return edge(c, w.pos);
		// From the edge the sides of what is below come into view.
		if (w.pos.getY() >= c.getY() || Math.abs(PathFinder.standHeight(level, c) - c.getY()) > 0.01) return null;
		for (Direction d : Direction.Plane.HORIZONTAL) {
			BlockPos n = c.relative(d);
			if (n.equals(w.pos.above()) || !level.getBlockState(n).isAir() || !level.getBlockState(n.above()).isAir() || !Double.isNaN(PathFinder.standHeight(level, n))) continue;
			Vec3 spot = edge(c, n), eye = spot.add(0, eyeAt(c).y - c.getY() - 0.35, 0);
			if (distance(eye, w.pos) <= player.blockInteractionRange() - 0.5 && clicks(w, eye)) return spot;
		}
		return null;
	}

	private boolean leans(Work w, BlockPos c) {
		if (!canLean(c, w.pos)) return false;
		Vec3 eye = edge(c, w.pos).add(0, eyeAt(c).y - c.getY() - 0.35, 0);
		if (clicks(w, eye)) return true;
		// The way there may still have to put that block underfoot.
		return level.getBlockState(c.below()).canBeReplaced() && Placer.wouldHelp(player, eye, w.item.getDefaultInstance(), w.pos,
			Direction.getApproximateNearest(c.getX() - w.pos.getX(), 0, c.getZ() - w.pos.getZ()), States.firstStage(w.want));
	}

	/** From this cell the block goes against the side of the one underfoot, by sneaking out over the edge. */
	private boolean canLean(BlockPos c, BlockPos t) {
		// On a chest the feet are a little lower, so leaning out puts them into the cell to be filled.
		return !(PathFinder.standHeight(level, c) < c.getY()) && c.getY() == t.getY() + 1 && Math.abs(c.getX() - t.getX()) + Math.abs(c.getZ() - t.getZ()) == 1 && PathFinder.isPassable(level, t.above()) && PathFinder.isPassable(level, t.above(2));
	}

	private static Vec3 edge(BlockPos from, BlockPos to) {
		return Vec3.atBottomCenterOf(from).add(0.62 * Integer.signum(to.getX() - from.getX()), 0, 0.62 * Integer.signum(to.getZ() - from.getZ()));
	}

	boolean walkToRestock(Predicate<BlockPos> goal) {
		// Prefer a dry walk. A failed bridge must not lock restocking onto the same ledge.
		BlockPos start = feetCell();
		List<PathFinder.Step> route = new PathFinder(level, this, 0, PLACE_COST, null).find(start, start, 0, goal, 1500);
		if (route == null) return walk(start, 0, goal, 8000, PLACE_COST);
		startPath(route, start, false);
		return true;
	}

	boolean walk(BlockPos aim, double range, Predicate<BlockPos> goal, int limit, double placeCost) {
		BlockPos start = feetCell();
		PathFinder finder = new PathFinder(level, this, thrifty ? 0 : stock.scaffoldCount(needed), placeCost, null);
		long t0 = System.nanoTime();
		List<PathFinder.Step> found = finder.find(start, aim, range, goal, limit);
		if (found == null && finder.gaveUp) {
			finder = new PathFinder(level, this, thrifty ? 0 : stock.scaffoldCount(needed), placeCost, null);
			finder.eager = 6;
			found = finder.find(start, aim, range, goal, limit);
		}
		if (System.nanoTime() - t0 > 60_000_000L) AutoBuilder.LOG.info("SLOW {} ms limit {} aim {} found {} phase {}", (System.nanoTime() - t0) / 1000000, limit, aim.toShortString(), found != null, phase);
		if (found == null) return false;
		startPath(found, start, false);
		return true;
	}

	private void startPath(List<PathFinder.Step> steps, BlockPos start, boolean low) {
		List<PathFinder.Step> all = new ArrayList<>();
		// Stand in the middle of the own cell first where that matters: before anything but plain walking.
		BlockPos s = start == null ? feetCell() : start;
		boolean stroll = !steps.isEmpty() && plainWalk(steps.getFirst());
		if (!stroll && !Double.isNaN(PathFinder.standHeight(level, s))) all.add(new PathFinder.Step(s, PathFinder.Move.WALK, null, List.of()));
		all.addAll(steps);
		path = all;
		step = 0;
		stepTicks = 0;
		standing = s;
		goal = null;
		deepest = 4;
		lean = null;
		leanTicks = 0;
		goalLow = low;
		gathering = false;
	}

	/** On the way down for good: everything that is no longer needed goes along, not only what the cleanup itself has built. */
	private boolean gathering;

	private BlockPos leftBehind() {
		LongOpenHashSet need = new LongOpenHashSet();
		for (int i = step; i < path.size(); i++) {
			need.add(path.get(i).cell().below().asLong());
			// The next landing can be attached to the side of an older pillar.
			// Keep its click face until that step has actually been placed.
			BlockPos landing = path.get(i).place();
			if (landing != null && level.getBlockState(landing).canBeReplaced()) {
				for (Direction d : Direction.values()) if (d != Direction.UP) need.add(landing.relative(d).asLong());
			}
			for (BlockPos b : path.get(i).breaks()) need.add(b.asLong());
		}
		need.add(standing.below().asLong());
		Vec3 eye = player.getEyePosition();
		BlockPos best = null;
		for (long k : scaffolds) {
			BlockPos p = BlockPos.of(k);
			if (need.contains(k) || !gathering && !span.contains(k) || distance(eye, p) > player.blockInteractionRange() - 0.3 || supports(p) || scaffoldWork(p) == null || !Placer.sees(player, eye, p)) continue;
			if (best == null || p.getY() > best.getY()) best = p;
		}
		return best;
	}

	void clearPath() {
		path = List.of();
		step = 0;
		goal = null;
		lean = null;
	}

	boolean walking() {
		return !path.isEmpty() || mining != null;
	}

	/** One tick of walking. Used by restocking too. */
	void follow() {
		if (mining != null) {
			mine(mining);
			return;
		}
		if (step >= path.size()) {
			path = List.of();
			walkFails = 0;
			return;
		}
		PathFinder.Step s = path.get(step);
		if (++stepTicks > 80) {
			dropPath();
			return;
		}
		boolean ground = player.onGround();
		if ((phase == Phase.CLEAN || phase == Phase.CLEAN_LAVA) && ground && stepTicks == 1 && centred(standing, 0.3)) {
			BlockPos behind = leftBehind();
			if (behind != null) {
				stepTicks = 0;
				mine(behind);
				return;
			}
		}
		if (ground && plainWalk(s)) {
			// Head straight for the furthest cell with open ground all the way, instead of turning at every cell.
			for (int j = Math.min(path.size() - 1, step + 14); j > step; j--) {
				boolean plain = true;
				for (int i = step + 1; i <= j; i++) plain &= plainWalk(path.get(i));
				if (!plain || !openLine(path.get(j).cell())) continue;
				step = j;
				stepTicks = 0;
				s = path.get(j);
				break;
			}
			standing = feetCell();
		}
		if (ground && player.position().distanceToSqr(Vec3.atBottomCenterOf(standing)) > 9 && player.position().distanceToSqr(Vec3.atBottomCenterOf(s.cell())) > 9) {
			dropPath();
			return;
		}

		BlockPos next = null;
		boolean blocked = false;
		for (BlockPos b : s.breaks()) {
			if (PathFinder.isPassable(level, b)) continue;
			blocked = true;
			if (next == null && Placer.sees(player, player.getEyePosition(), b)) next = b;
		}
		if (blocked) {
			moveTo = Vec3.atBottomCenterOf(standing);
			if (!ground) return;
			// Stay on the adjoining slab while mining so the dropped item is picked up before descending.
			if (s.move() == PathFinder.Move.DIG_DOWN && next != null && next.equals(standing) && cleaning()
					&& level.getBlockState(next).hasProperty(BlockStateProperties.SLAB_TYPE) && mayBreak(next, level.getBlockState(next))) {
				for (Direction d : Direction.Plane.HORIZONTAL) {
					BlockPos beside = standing.relative(d);
					if (Math.abs(PathFinder.standHeight(level, beside) - player.getY()) > 0.02
							|| !Double.isFinite(PathFinder.standHeight(level, beside)) || !PathFinder.isPassable(level, beside.above())) continue;
					moveTo = Vec3.atBottomCenterOf(standing).relative(d, 0.44);
					sneak = true;
					if (flat(moveTo) < 0.05) {
						mine(next);
						if (mining != null) slabEdge = moveTo;
					}
					return;
				}
			}
			if (!centred(standing, 0.2)) return;
			if (next == null && phase == Phase.DIG) next = plantInFront(s.breaks());
			if (next == null || !mayBreak(next, level.getBlockState(next))) {
				dropPath();
				return;
			}
			if (s.move() == PathFinder.Move.DIG_DOWN) plannedFall = true;
			stepTicks = 0;
			mine(next);
			return;
		}

		if (s.move() == PathFinder.Move.BRIDGE && ground && standing.equals(feetCell()) && Double.isNaN(PathFinder.standHeight(level, standing)) && level.getBlockState(standing.below()).canBeReplaced()) {
			// On the rim of a block with nothing below the middle: a foothold first, there is nothing to bridge from.
			moveTo = edge(standing, s.cell());
			sneak = true;
			if (tick < nextAction) return;
			if (!buildAt(standing.below())) stepTicks += 10;
			nextAction = tick + delay();
			return;
		}

		if (s.place() != null && (PathFinder.isPassable(level, s.place()) || level.getBlockState(s.place()).canBeReplaced())) {
			moveTo = Vec3.atBottomCenterOf(standing);
			if (s.move() == PathFinder.Move.PILLAR) {
				if (player.isInWater() ? centred(standing, 0.25) : ground && centred(standing, 0.15)) jump = true;
				if (looksFirst()) {
					// Look down first, there is no time for it in the air.
					camera.exact = new float[] {player.getYRot(), 85};
					jump &= player.getXRot() > 60;
				}
				if (player.getY() >= s.place().getY() + 1) buildAt(s.place());
			} else if (s.move() == PathFinder.Move.BRIDGE && !cfg.airPlace && flat(edge(standing, s.cell())) > 0.06) {
				moveTo = edge(standing, s.cell());
				sneak = overEdge();
			} else if (ground && tick >= nextAction && (s.move() == PathFinder.Move.BRIDGE || centred(standing, 0.2))) {
				if (s.move() == PathFinder.Move.BRIDGE && !cfg.airPlace) {
					moveTo = edge(standing, s.cell());
					sneak = true;
				}
				if (!buildAt(s.place())) stepTicks += 20;
				nextAction = tick + delay();
			}
			return;
		}

		double height = PathFinder.standHeight(level, s.cell());
		if (Double.isNaN(height) && ground && !feetCell().equals(s.cell())) {
			dropPath();
			return;
		}
		if (s.move() == PathFinder.Move.LEAP) {
			guard = false;
			Direction d = Direction.getApproximateNearest(s.cell().getX() - standing.getX(), 0, s.cell().getZ() - standing.getZ());
			double out = (player.getX() - standing.getX() - 0.5) * d.getStepX() + (player.getZ() - standing.getZ() - 0.5) * d.getStepZ();
			if (ground && out > 0.25 && out < 0.9) jump = true;
		}
		moveTo = Vec3.atBottomCenterOf(s.cell());
		double dx = player.getX() - moveTo.x, dz = player.getZ() - moveTo.z;
		double flat = Math.sqrt(dx * dx + dz * dz);
		if (s.move() == PathFinder.Move.DROP || s.move() == PathFinder.Move.DIG_DOWN || s.move() == PathFinder.Move.BRIDGE && s.cell().getY() < standing.getY()) {
			guard = false;
			plannedFall = true;
		} else if (ground && (s.move() == PathFinder.Move.JUMP && height - player.getY() > 0.6 && flat < 1.4
				// Stuck inside a low block that came up around the feet.
				|| s.move() == PathFinder.Move.WALK && height - player.getY() > 0.3 && flat < 0.3)) {
			jump = true;
		}
		// Swim up and out.
		if (player.isInWater() && s.cell().getY() + 0.3 > player.getY()) jump = true;
		boolean last = step + 1 >= path.size();
		boolean precise = last || !plainWalk(path.get(step + 1));
		if (plainWalk(s) && ground) {
			fast = flat > 2.5;
			if (!precise) moveTo = moveTo.add(-dx / Math.max(flat, 0.01), 0, -dz / Math.max(flat, 0.01));
			if (!restock.active() && buildOnTheWay()) return;
		}
		if (ground && flat < (!precise ? 0.5 : last && goal != null && goal.kind != Kind.BREAK ? 0.3 : 0.15) && Math.abs(player.getY() - (Double.isNaN(height) ? player.getY() : height)) < 0.3) {
			standing = s.cell();
			step++;
			stepTicks = 0;
			if (step >= path.size()) {
				path = List.of();
				walkFails = 0;
			}
		}
	}

	private static boolean plainWalk(PathFinder.Step s) {
		return s.move() == PathFinder.Move.WALK && s.place() == null && s.breaks().isEmpty();
	}

	/** Places what comes into reach while walking past. True when the walk itself has become pointless. */
	private boolean buildOnTheWay() {
		Work now = goal == null ? null : refresh(goal);
		if (goal != null && now == null) {
			clearPath();
			return true;
		}
		if (tick < nextAction || status != Status.RUNNING || phase != Phase.BLOCKS) return false;
		onTheWay = true;
		try {
			// No need to walk all the way to where it can be clicked for sure.
			if (now != null && now.kind == Kind.PLACE && !inBody(now.pos) && inReach(now, 0) && cheapToGet(now)
				&& !Placer.needsSteadyLook(States.firstStage(now.want)) && clicks(now, player.getEyePosition()) && perform(now, false)) return false;
			tryNear();
		} finally {
			onTheWay = false;
		}
		return false;
	}

	/** A block here would stand in the way of the rest of the walk. */
	private boolean onRoute(BlockPos p) {
		int feet = Mth.floor(player.getY() + 0.2);
		if (moveTo != null && p.getY() >= feet && p.getY() <= feet + 1) {
			Vec3 at = player.position();
			int n = Mth.ceil(at.distanceTo(moveTo) * 4) + 1;
			for (int i = 0; i <= n; i++) {
				Vec3 v = at.lerp(moveTo, (double) i / n);
				if (Math.abs(v.x - p.getX() - 0.5) < 0.85 && Math.abs(v.z - p.getZ() - 0.5) < 0.85) return true;
			}
		}
		BlockPos before = standing;
		for (int i = step; i < path.size(); i++) {
			BlockPos c = path.get(i).cell();
			boolean column = p.getX() == c.getX() && p.getZ() == c.getZ();
			// The two cells beside a diagonal step.
			boolean corner = c.distManhattan(before) == 2 && c.getY() == before.getY()
				&& (p.getX() == c.getX() && p.getZ() == before.getZ() || p.getX() == before.getX() && p.getZ() == c.getZ());
			if ((column || corner) && p.getY() >= c.getY() && p.getY() <= Math.max(c.getY(), before.getY()) + 2) return true;
			// Leaping over it.
			if (c.distManhattan(before) == 2 && c.getY() == before.getY() && p.getX() * 2 == c.getX() + before.getX() && p.getZ() * 2 == c.getZ() + before.getZ()
				&& p.getY() >= c.getY() && p.getY() <= c.getY() + 2) return true;
			before = c;
		}
		return false;
	}

	/** Level, safe ground under the whole body all the way from here to the cell. */
	private boolean openLine(BlockPos to) {
		Vec3 from = player.position(), end = Vec3.atBottomCenterOf(to);
		double y = player.getY();
		int n = Mth.ceil(Math.hypot(end.x - from.x, end.z - from.z) * 4) + 1;
		LongOpenHashSet good = new LongOpenHashSet();
		for (int i = 0; i <= n; i++) {
			double x = Mth.lerp((double) i / n, from.x, end.x), z = Mth.lerp((double) i / n, from.z, end.z);
			for (int k = 0; k < 4; k++) {
				BlockPos c = BlockPos.containing(x + ((k & 1) == 0 ? -0.38 : 0.38), y + 0.2, z + ((k & 2) == 0 ? -0.38 : 0.38));
				if (good.contains(c.asLong())) continue;
				double h = PathFinder.standHeight(level, c);
				if (Double.isNaN(h) || Math.abs(h - y) > 0.1 || PathFinder.danger(level, c) > 0) return false;
				good.add(c.asLong());
			}
		}
		return true;
	}

	/** The way is no longer right. The goal is chosen anew from where the player is. */
	private void dropPath() {
		if (step < path.size() && path.get(step).move() == PathFinder.Move.DIG_DOWN) {
			blockedDig.put(path.get(step).breaks().getFirst().asLong(), tick + 200);
		}
		if (goal != null) {
			long k = goal.pos.asLong();
			if (attempts.addTo(k, 1) >= 5) deferred.add(k);
		}
		clearPath();
	}

	private boolean centred(BlockPos cell, double tolerance) {
		return Math.abs(player.getX() - cell.getX() - 0.5) < tolerance && Math.abs(player.getZ() - cell.getZ() - 0.5) < tolerance;
	}

	private Vec3 stuckAt = Vec3.ZERO;
	private int stuckTicks;

	/** Held on an edge by a sliver of the body, with a wall ahead and sneaking against the fall: steps down on purpose where that is safe. */
	private boolean stepOff() {
		if (moveTo == null || !player.onGround() || player.position().distanceToSqr(stuckAt) > 1.0E-6) {
			// Let the drop itself finish.
			if (stuckTicks > 20 && !player.onGround()) return true;
			stuckAt = player.position();
			stuckTicks = 0;
			return false;
		}
		if (flat(moveTo) < 0.3 || ++stuckTicks <= 20) return false;
		BlockPos c = BlockPos.containing(player.getX(), player.getY() + 0.2, player.getZ());
		BlockState in = level.getBlockState(c);
		if (in.getBlock() instanceof FenceGateBlock && !in.getValue(FenceGateBlock.OPEN)) {
			// Shut in beside a gate. It gets closed again in the end.
			AutoBuilder.LOG.info("GATE {} opened {}", c, Placer.interact(mc, c));
			stuckTicks = 0;
			return false;
		}
		for (int i = 0; i <= 3; i++, c = c.below()) {
			if (!PathFinder.isPassable(level, c)) return false;
			if (!Double.isNaN(PathFinder.standHeight(level, c))) return i > 0 && PathFinder.danger(level, c) == 0;
		}
		return false;
	}

	/** Magma only burns those who do not tread carefully. */
	private boolean overMagma() {
		AABB b = player.getBoundingBox().inflate(0.4, 0, 0.4);
		int y = Mth.floor(player.getY() - 0.3);
		for (int down = 0; down <= (player.onGround() ? 0 : 3); down++) {
			for (int x = Mth.floor(b.minX); x <= Mth.floor(b.maxX); x++) for (int z = Mth.floor(b.minZ); z <= Mth.floor(b.maxZ); z++) {
				if (level.getBlockState(new BlockPos(x, y - down, z)).is(Blocks.MAGMA_BLOCK)) return true;
			}
		}
		return false;
	}

	private void steer() {
		double dx = 0, dz = 0;
		boolean leaps = leaping != null || step < path.size() && path.get(step).move() == PathFinder.Move.LEAP;
		if (!leaps && overMagma()) {
			sneak = true;
			fast = false;
		}
		boolean off = stepOff();
		if (off) {
			if (stuckTicks == 21) AutoBuilder.LOG.info("STEPOFF {}", player.position());
			if (stuckTicks > 60) stuckTicks = 0;
			moveTo = Vec3.atBottomCenterOf(player.blockPosition());
			guard = sneak = jump = false;
			plannedFall = true;
		}
		Vec3 aim = moveTo;
		if (aim == null && player.onGround()) {
			BlockPos c = feetCell();
			if (!Double.isNaN(PathFinder.standHeight(level, c))) aim = Vec3.atBottomCenterOf(c);
		} else if (aim == null) {
			aim = Vec3.atBottomCenterOf(standing);
			if (aim.distanceToSqr(player.position()) > 16) aim = null;
		}
		if (aim != null) {
			// Input that makes the player come to rest exactly on the spot: distance left minus what the current speed still covers.
			// Water slows more, and a current pushes all the time.
			boolean wet = player.isInWater();
			double friction = wet ? 0.8 : player.onGround() ? level.getBlockState(player.getOnPos()).getBlock().getFriction() * 0.91 : 0.91;
			Vec3 v = player.getDeltaMovement();
			double reach = wet ? 0.1 : sneak ? 0.07 : 0.216;
			dx = (aim.x - player.getX() - v.x / (1 - friction)) / reach;
			dz = (aim.z - player.getZ() - v.z / (1 - friction)) / reach;
			double len = Math.sqrt(dx * dx + dz * dz);
			if (len > 1) {
				dx /= len;
				dz /= len;
			}
		}
		boolean moving = moveTo != null && Math.hypot(dx, dz) > 0.5;
		float yaw = moving ? (float) Math.toDegrees(Math.atan2(dz, dx)) - 90 : Float.NaN;
		idle = moving || look != null ? 0 : idle + 1;
		if (look == null) {
			Vec3 eye = player.getEyePosition();
			if (goal != null && path.size() - step <= 4 && (moveTo == null || flat(moveTo) < 2.5) && inPlainSight(eye, Vec3.atCenterOf(goal.pos))) look = Vec3.atCenterOf(goal.pos);
			else if (moving) yaw = towardsBend(yaw);
			else if (idle > 6) {
				if (idle % 20 == 7) openYaw = openSide(eye);
				yaw = openYaw;
			}
		}
		camera.aim(look, yaw);
		if (!fast && player.isSprinting()) player.setSprinting(false);
		if (guard && player.onGround()) {
			// Hold sneak like a player would before the body leaves the ground altogether.
			Vec3 v = player.getDeltaMovement();
			sneak |= level.noCollision(player, player.getBoundingBox().move(v.x * 2, -0.7, v.z * 2));
		}
		input.set(dx, dz, jump, fast && !sneak, sneak);
	}

	private int idle;
	private float openYaw;

	private boolean inPlainSight(Vec3 eye, Vec3 spot) {
		if (eye.distanceTo(spot) > 6) return false;
		var hit = level.clip(new net.minecraft.world.level.ClipContext(eye, spot, net.minecraft.world.level.ClipContext.Block.OUTLINE, net.minecraft.world.level.ClipContext.Fluid.NONE, player));
		return hit.getType() == net.minecraft.world.phys.HitResult.Type.MISS || hit.getLocation().distanceTo(spot) < 1;
	}

	/** The walking direction, turned a little to where the path goes on, so the view does not face the wall at every corner. */
	private float towardsBend(float yaw) {
		if (step + 1 >= path.size()) return yaw;
		Vec3 far = Vec3.atBottomCenterOf(path.get(Math.min(path.size() - 1, step + 4)).cell());
		double x = far.x - player.getX(), z = far.z - player.getZ();
		if (x * x + z * z < 1) return yaw;
		return yaw + Mth.clamp(Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(z, x)) - 90 - yaw), -35, 35);
	}

	/** The way to face while waiting: as it is when nothing is close in front, else the nearest side that is open. */
	private float openSide(Vec3 eye) {
		float best = player.getYRot();
		double most = 0;
		for (int turn : new int[] {0, 45, -45, 90, -90, 135, -135, 180}) {
			float yaw = player.getYRot() + turn;
			Vec3 to = eye.add(Vec3.directionFromRotation(10, yaw).scale(5));
			double free = level.clip(new net.minecraft.world.level.ClipContext(eye, to, net.minecraft.world.level.ClipContext.Block.OUTLINE, net.minecraft.world.level.ClipContext.Fluid.NONE, player)).getLocation().distanceTo(eye);
			if (free > 3) return yaw;
			if (free > most) {
				most = free;
				best = yaw;
			}
		}
		return best;
	}

	/** Once per drawn frame. */
	public void frame() {
		if (isRunning() && (cfg.followCamera || looking()) && mc.player != null && !mc.isPaused()) camera.frame(mc.player, tick + mc.getDeltaTracker().getGameTimeDeltaPartialTick(true));
		else camera.rest();
	}

	void moveTowards(Vec3 spot) {
		moveTo = spot;
	}

	// ---- doing work ----

	/** It walked here for this block in vain. Try it from somewhere else, and put it off when that does not help either. */


	private void noUse(long key) {
		boolean other = blind.add(feetCell().asLong() * 31 + key) | blind.add(standing.asLong() * 31 + key);
		if (!other || attempts.addTo(~key, 1) >= 4) deferred.add(key);
	}

	/** The same for a click on a block that is there. */
	boolean aimedAt(BlockPos pos) {
		var hit = Placer.visible(player, player.getEyePosition(), pos);
		if (hit == null) return true;
		float[] to = Placer.lookAt(player.getEyePosition(), hit.getLocation());
		return aimed(to[0], to[1]);
	}

	/** False when there is nothing to click on from here. */
	private static final int STEADY = 4;

	/** Helper blocks taken out just before the build covered them. Once each: the block above may need it to be placed at all. */
	private final LongOpenHashSet uncovered = new LongOpenHashSet();

	private boolean perform(Work w, boolean wasGoal) {
		long key = w.pos.asLong();
		if (w.kind == Kind.BREAK) {
			mine(w.pos);
			return true;
		}
		if (w.kind == Kind.PLACE && inBody(w.pos) && canPillarInto(w)) {
			goTo(w);
			return true;
		}
		if (w.kind == Kind.PLACE && !wasGoal && !player.getMainHandItem().is(w.item)
			&& Placer.find(player, w.item.getDefaultInstance(), w.pos, States.firstStage(w.want), cfg.airPlace) == null) {
			// Not worth changing the item for.
			hushed.put(key, tick + 40);
			return false;
		}
		if (w.item != null && !cheapToGet(w)) {
			fetched = w;
			restock.begin(w.item, w.kind == Kind.FILL ? w.pos : null);
			prof("a:restock");
			return true;
		}
		Item lid = w.kind == Kind.FLUID ? lidToFetch(key) : null;
		if (lid != null) {
			// With the lid in hand the water has no time to run out.
			restock.begin(lid);
			prof("a:restock");
			return true;
		}
		Vec3 looked = look;
		look = Vec3.atCenterOf(w.pos);
		if (w.item != null && !stock.hold(w.item)) {
			prof("a:hold");
			return true;
		}
		BlockState before = level.getBlockState(w.pos);
		int limit = 5;
		int wait = 4;
		boolean acted = true;
		if (w.kind != Kind.PLACE && w.kind != Kind.FLUID && w.kind != Kind.SCOOP && !aimedAt(w.pos)) return true;
		switch (w.kind) {
			case PLACE -> {
				BlockState want = States.firstStage(w.want);
				Placer.Click click = Placer.find(player, player.getMainHandItem(), w.pos, want, cfg.airPlace);
				if (click == null) {
					if (wasGoal && attempts.addTo(key, 1) < 6 && addSupport(w.pos, want)) {
						nextAction = tick + delay();
						if (aiming) attempts.addTo(key, -1);
						return true;
					}
					// Nothing happens there, so no glance at it either.
					look = looked;
					prof("noclick " + wasGoal);

					if (!wasGoal) hushed.put(key, tick + 20);
					else noUse(key);
					return false;
				}
				// A helper block right under it would be walled in, and getting it out again later means breaking into the build.
				BlockPos under = w.pos.below();
				if (cfg.cleanScaffold && phase == Phase.BLOCKS && scaffolds.contains(under.asLong()) && indoors(under) && !supports(under)
						&& distance(player.getEyePosition(), under) <= player.blockInteractionRange() - 0.2 && Placer.sees(player, player.getEyePosition(), under)
						&& uncovered.add(under.asLong())) {
					look = looked;
					mine(under);
					return true;
				}
				if (want.isCollisionShapeFullBlock(level, w.pos) || want.hasBlockEntity()) {
					if (shutsIn(w.pos)) {
						look = looked;
						if (wasGoal) noUse(key);
						else hushed.put(key, tick + 20);
						return false;
					}
				}
				if (Placer.needsSteadyLook(want)) {
					if (turningAt == null || !w.pos.equals(turningPos)) {
						turningPos = w.pos;
						turningAt = player.position();
						turnTicks = steady = 0;
					}
					steady = Placer.worksNow(player, player.getMainHandItem(), click, w.pos, want) ? steady + 1 : 0;
					// A server that is a little behind would still place by the old look. In single player the real head can be asked.
					var server = mc.getSingleplayerServer();
					var there = server == null ? null : server.getPlayerList().getPlayer(player.getUUID());
					boolean ready = steady >= (there == null || looking() ? STEADY : 3) && (there == null || Placer.worksNow(player, player.getMainHandItem(), click, w.pos, want, there.getYHeadRot()));
					if (!ready && ++turnTicks < 40) {
						prof("a:turn");
						turning = w;
						turningGoal = wasGoal;
						camera.exact = new float[] {click.yaw(), click.pitch()};
						if (!cfg.followCamera) {
							player.setYRot(click.yaw());
							player.setXRot(click.pitch());
						}
						moveTo = turningAt;
						sneak = overEdge();
						return true;
					}
					turningAt = null;
					if (steady > 0) click = new Placer.Click(click.hit(), player.getYRot(), player.getXRot(), click.sneak());
				} else if (!aimed(click.yaw(), click.pitch())) {
					return true;
				} else if (looksFirst() && Placer.worksNow(player, player.getMainHandItem(), click, w.pos, want)) {
					click = new Placer.Click(click.hit(), player.getYRot(), player.getXRot(), click.sneak());
				}
				limit += States.itemCount(w.want);
				lastPut = w.pos + " " + want;
				if (!Placer.perform(mc, click)) {
					hushed.put(key, tick + 10);
					if (attempts.addTo(key, 1) >= limit) failed.add(key);
					return false;
				}
				look = click.hit().getLocation();
				if (want.is(Blocks.ICE) && targetAt(w.pos) != null && States.isWet(targetAt(w.pos))) {
					sourceIce.add(key);
					icePlaced++;
				} else placedCheck.put(key, tick + ping() + 6L);
				if (Rails.isRail(want)) railAt.put(key, tick + ping() + 2L);
				placed.add(key);
				scaffolds.remove(key);
				for (Direction d : Direction.values()) {
					BlockPos beside = w.pos.relative(d);
					// It waited for this block. Go back for it now, before it gets walled in.
					if (deferred.remove(beside.asLong()) && targetAt(beside) != null) layer = Math.min(layer, layerOf(beside, targetAt(beside)));
					hushed.remove(w.pos.relative(d).asLong());
				}
			}
			case CLICK -> {
				limit = 60;
				wait = 40;
				// With both hands empty a trapdoor still responds while crouching on magma.
				// A head in the hand would be put on top of a note block instead of tuning it.
				if (level.getBlockState(w.pos).getBlock() instanceof net.minecraft.world.level.block.NoteBlock && !stock.holdNoHead()) return false;
				if (overMagma() && !stock.emptyHands()) return false;
				acted = Placer.interact(mc, w.pos);
			}
			case USE -> {
				wait = 20;
				Placer.interact(mc, w.pos);
			}
			case FLUID, SCOOP -> {
				if (w.kind == Kind.SCOOP) limit = 1000;
				if (w.kind == Kind.FLUID && !safePour(feetCell(), w)) return false;
				if (w.kind == Kind.FLUID && attempts.get(key) >= 2 && attempts.get(key) < 6) {
					// Re-approach from another position instead of emptying buckets into the same obstruction.
					noUse(key);
					deferred.add(key);
					attempts.put(key, 0);
					return true;
				}
				// Bucket use is raycast again by the server. Let a landing or a step settle first.
				if (player.onGround() && !player.isInWater() && player.getDeltaMovement().horizontalDistanceSqr() > 0.0025) {
					nextAction = tick + 2;
					return true;
				}
				float[] aim = w.kind == Kind.FLUID ? Placer.aimBucket(player, player.getEyePosition(), w.pos, w.item == Items.WATER_BUCKET)
					: Placer.aimScoop(player, player.getEyePosition(), w.pos);
				if (aim == null) {
					deferred.add(key);
					return true;
				}
				if (!aimed(aim[0], aim[1])) return true;
				if (w.kind == Kind.FLUID) {
					if (Turns.patient) AutoBuilder.LOG.info("POUR {} {} left {} empty {} from {} before {}", w.pos.toShortString(), w.item, stock.total(w.item), stock.total(Items.BUCKET), feetCell(), before);
					if (w.item == Items.WATER_BUCKET) pourPositions.computeIfAbsent(key, k -> new HashSet<>()).add(feetCell());
				}
				if (Turns.patient && w.kind == Kind.SCOOP) AutoBuilder.LOG.info("SCOOP {} left {} empty {} free {} from {} before {}", w.pos.toShortString(), stock.total(Items.WATER_BUCKET), stock.total(Items.BUCKET), stock.freeSlots(), feetCell(), before);
				if (w.kind == Kind.SCOOP && !stock.roomForBucket() && !Restock.overHopper(level, feetCell(), 2)) stock.dropSurplus(needed);
				Placer.useItem(mc, aim);
				wait = 8;
				AutoBuilder.LOG.debug("USED hand {} now {} there {}", w.item, player.getMainHandItem(), level.getBlockState(w.pos));
			}
			case CRAFTER, FILL, SWEEP -> {
				open(w);
				limit = 12;
				wait = 40;
				acted = false;
			}
			default -> {}
		}
		busy.put(key, tick + wait + ping());
		// The ice is an intermediate state. As soon as it appears the next action is to break it.
		boolean waitForChange = w.kind == Kind.CLICK || w.kind == Kind.USE || w.kind == Kind.PLACE && sourceIce.contains(key);
		busyState.put(key, waitForChange ? before : level.getBlockState(w.pos));
		nextAction = tick + (w.kind == Kind.PLACE ? delay() : w.kind == Kind.FLUID || w.kind == Kind.SCOOP ? Math.max(2, delay()) : 4);
		prof("a:" + w.kind);
		if (acted) progress();
		if (w.kind == Kind.FLUID && States.growsInWater(w.want) && level.getFluidState(w.pos).isSource()) attempts.remove(key);
		if (attempts.addTo(key, 1) < limit) return true;
		if (w.kind == Kind.SWEEP) {
			tainted.remove(key);
		} else {
			failed.add(key);
		}
		return true;
	}

	/** Sets a helper block next to a cell that has nothing to click on. It is removed again with the other scaffolding. */
	private boolean addSupport(BlockPos pos, BlockState want) {
		ItemStack stack = player.getMainHandItem().copy();
		List<BlockPos> spots = new ArrayList<>();
		for (Direction d : new Direction[] {Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST, Direction.UP}) {
			BlockPos h = pos.relative(d);
			if (level.getBlockState(h).canBeReplaced() && !inBody(h) && Placer.wouldHelp(player, player.getEyePosition(), stack, pos, d, want)) spots.add(h);
		}
		spots.sort(java.util.Comparator.comparing(this::isTarget));
		for (BlockPos h : spots) if (placeScaffold(h)) return true;
		for (BlockPos h : spots) {
			for (Direction d : Direction.values()) {
				BlockPos more = h.relative(d);
				if (!more.equals(pos) && !isTarget(more) && !inBody(more) && level.getBlockState(more).canBeReplaced() && placeScaffold(more)) return true;
			}
		}
		return false;
	}

	private void progress() {
		progressThisRound = true;
		lastProgress = tick;
		if (status == Status.WAITING) status = Status.RUNNING;
		if (!stopWanted) message = "";
	}

	/** Grass or a flower that hides the ground behind it from the crosshair. */
	private BlockPos plantInFront(List<BlockPos> breaks) {
		Vec3 eye = player.getEyePosition();
		for (BlockPos b : breaks) {
			if (PathFinder.isPassable(level, b)) continue;
			var hit = level.clip(new net.minecraft.world.level.ClipContext(eye, Vec3.atCenterOf(b), net.minecraft.world.level.ClipContext.Block.OUTLINE, net.minecraft.world.level.ClipContext.Fluid.NONE, player));
			BlockPos p = hit.getBlockPos();
			if (hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK && !p.equals(b) && PathFinder.isPassable(level, p)) return p;
		}
		return null;
	}

	/** Ticks the game still waits after a broken block. They only pass while the attack key is held. */
	private int attackRest;
	private Vec3 slabEdge;
	private long pickupUntil;
	private int hits;

	/** Breaks a block over several ticks; {@link #mining} stays set until it is gone. */
	void mine(BlockPos pos) {
		if (attackRest > 0) attackRest--;
		BlockState s = level.getBlockState(pos);
		net.minecraft.world.phys.BlockHitResult hit = s.isAir() ? null : Placer.visible(player, player.getEyePosition(), pos);
		look = hit == null ? Vec3.atCenterOf(pos) : hit.getLocation();
		if (moveTo == null && !standing.equals(BlockPos.ZERO) && centred(standing, 0.6)) moveTo = Vec3.atBottomCenterOf(standing);
		if (!pos.equals(mining)) {
			boolean digs = phase == Phase.DIG;
			boolean melt = s.is(Blocks.ICE) && sourceIce.contains(pos.asLong());
			if (!s.isAir() && !(s.getBlock() instanceof LiquidBlock) && !(digs && digger.isCentre(pos) && stock.holdArea())
				&& !stock.holdToolFor(s, digs && digger.harmless(pos), melt)) {
				if (!stock.settling()) halt(Status.PAUSED, melt ? "Free a slot or bring a tool without Silk Touch" : "Bring a usable single-block tool");
				return;
			}
			mining = pos;
			mineTicks = 0;
			hits = 0;
			if (Turns.patient && !scaffolds.contains(pos.asLong())) AutoBuilder.LOG.info("BREAK {} {} want {} phase {} kind {}", pos, s, targetAt(pos), phase, path.isEmpty() ? "work" : "path");
			if (digs && s.requiresCorrectToolForDrops() && !stock.creative() && !player.getMainHandItem().isCorrectToolForDrops(s)) {
				halt(Status.PAUSED, "Paused: no usable pickaxe left. Repair yours or bring another one, then start again");
				return;
			}
		}
		boolean gone = s.isAir() || s.getBlock() instanceof LiquidBlock;
		if (gone || ++mineTicks > 800 || hit == null) {
			Hand.stopDestroyBlock();
			mining = null;
			if (gone) {
				if (sourceIce.contains(pos.asLong()) && s.getFluidState().isSource()) attempts.remove(pos.asLong());
				if (Rails.isRail(targetAt(pos))) railAt.put(pos.asLong(), tick + ping() + 2L);
				attackRest = hits > 1 ? 5 : 0;
				// A removal opens sight lines locally. Retry distant failures on the next pass.
				if (scaffolds.size() % 16 == 0) cleanTried.clear();
				else cleanTried.removeIf(k -> BlockPos.of(k).distSqr(pos) <= 25);
				tidied.clear();
				span.remove(pos.asLong());
				if (scaffolds.remove(pos.asLong())) minedCheck.put(pos.asLong(), tick + ping() + 6L);
				else if (!restock.collectingBox(pos)) {
					if (!sourceIce.remove(pos.asLong()) && targetAt(pos) != null && phase != Phase.DIG) dropped.addAll(States.itemsFor(targetAt(pos)));
					if (path.isEmpty()) {
						if (attempts.addTo(pos.asLong(), 1) >= 8) failed.add(pos.asLong());
					} else if (shortcuts.addTo(pos.asLong(), 1) >= 2) {
						// Broken as a way through often enough: from now on walk around it.
						blockedDig.put(pos.asLong(), Long.MAX_VALUE);
					}
				}
				long key = pos.asLong();
				placed.remove(key);
				kept.remove(key);
				craftersDone.remove(key);
				filled.remove(key);
				lacking.remove(key);
				given.remove(key);
				if (!restock.collectingBox(pos)) progress();
			} else if (attempts.addTo(pos.asLong(), 1) >= 3) {
				if (scaffolds.contains(pos.asLong())) deferred.add(pos.asLong());
				else failed.add(pos.asLong());
			}
			return;
		}
		// Hit it only once the crosshair is on it, like by hand.
		if (cfg.followCamera && mineTicks < 15 && !Placer.facing(player, pos)) {
			if (attackRest > 0) Hand.continueDestroyBlock(pos, hit.getDirection());
			return;
		}
		hits++;
		if (Hand.continueDestroyBlock(pos, hit.getDirection())) player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
	}

	/** Puts the schematic's own block here when it is a plain full one, else scaffolding. */
	private boolean buildAt(BlockPos pos) {
		Item real = phase == Phase.DIG ? null : realBlock(pos);
		if (real != null && !stock.hold(real) && stock.settling()) return true;
		if (real != null && player.getMainHandItem().is(real)) {
			Placer.Click click = Placer.find(player, player.getMainHandItem(), pos, targetAt(pos), cfg.airPlace);
			if (click != null && !aimed(click.yaw(), click.pitch())) return true;
			if (click != null && Placer.perform(mc, click)) {
				placed.add(pos.asLong());
				progress();
				return true;
			}
		}
		return placeScaffold(pos);
	}

	private boolean placeScaffold(BlockPos pos) {
		if (hopperBelow(pos)) return false;
		Item item = isBuilt(pos) ? null : stock.scaffoldItem(needed, false);
		if (item == null) return false;
		if (!stock.hold(item)) return stock.settling();
		look = Vec3.atCenterOf(pos);
		ItemStack stack = player.getMainHandItem();
		Block block = Block.byItem(item);
		Placer.Click click = Placer.find(player, stack, pos, block.defaultBlockState(), cfg.airPlace);
		if (click != null && !aimed(click.yaw(), click.pitch())) return true;
		if (click == null || !Placer.perform(mc, click)) return false;
		BlockState t = targetAt(pos);
		if (t == null || !States.done(level, pos, block.defaultBlockState(), t, false)) {
			if (cfg.statueMode && !isTarget(pos) && indoors(pos)) kept.add(pos.asLong());
			else {
				scaffolds.add(pos.asLong());
				if (phase == Phase.CLEAN || phase == Phase.CLEAN_LAVA) span.add(pos.asLong());
			}
			scaffoldsPlaced++;
			if (Turns.patient) AutoBuilder.LOG.info("SCAF {} phase {} layer {} for {} {} move {}", pos.toShortString(), phase, layer, goal == null ? null : goal.kind, goal == null ? null : goal.pos.toShortString(), step < path.size() ? path.get(step).move() : null);
		}
		return true;
	}

	/** The item to place the schematic's block at once while walking, or null when scaffolding has to do. */
	private Item realBlock(BlockPos pos) {
		BlockState t = targetAt(pos);
		if (t == null || t.isAir() || heldOpen(pos.asLong()) || States.isAutomatic(t) || States.firstStage(t) != t || t.getBlock() instanceof FallingBlock || held(pos.asLong()) || roofsTank(pos) || t.hasBlockEntity() || delay(pos, t) > 0
			|| !t.isCollisionShapeFullBlock(level, pos) || PathFinder.isHazard(t) || Placer.needsSteadyLook(t)) return null;
		for (Item i : States.itemsFor(t)) if (stock.creative() || stock.loose(i) > 0) return i;
		return null;
	}

	private boolean canPillarInto(Work w) {
		return player.onGround() && feetCell().equals(w.pos) && realBlock(w.pos) != null && PathFinder.isPassable(level, w.pos.above(2))
			&& Math.abs(player.getY() - w.pos.getY()) < 0.05;
	}

	// ---- scaffolding removal ----

	private Work scaffoldWork(BlockPos p) {
		long k = p.asLong();
		if (!scaffolds.contains(k) || deferred.contains(k)) return null;
		BlockState now = level.getBlockState(p);
		if (now.isAir() || now.getBlock() instanceof LiquidBlock) return null;
		return new Work(p, Kind.BREAK, null, Blocks.AIR.defaultBlockState());
	}

	private boolean checkedDescent;

	private void nextScaffold() {
		// Get off a high roof while its access bridge is still intact. Keep the route's
		// supports until the player has passed them and collect the others on the way.
		if (!checkedDescent && player.onGround() && !scaffolds.isEmpty() && stock.loose(Items.WATER_BUCKET) == 0
			&& feetCell().getY() > ground() + 3) {
			checkedDescent = true;
			gentle = true;
			boolean down = walk(home, 0, this::isHome, 8000, 3);
			gentle = false;
			if (down) {
				if (Turns.patient) AutoBuilder.LOG.info("DESCENT {}", path);
				gathering = true;
				return;
			}
		}
		scaffolds.removeIf(k -> level.getBlockState(BlockPos.of(k)).canBeReplaced());
		Work best = null;
		double bestScore = Double.MAX_VALUE;
		boolean open = false;
		for (long k : scaffolds) {
			Work w = scaffoldWork(BlockPos.of(k));
			if (w == null) continue;
			open = true;
			if (cleanTried.contains(k)) continue;
			// Clear the current perch before walking across the build for one higher block.
			double score = -w.pos.getY() * 2 + player.position().distanceTo(Vec3.atCenterOf(w.pos));
			if (!supports(w.pos) && distance(player.getEyePosition(), w.pos) <= player.blockInteractionRange() - 0.8
				&& Placer.sees(player, player.getEyePosition(), w.pos)) score -= 20;
			// The bridges made for this stay until everything they lead to is gone.
			if (span.contains(k)) score += 1000;
			if (score < bestScore) {
				bestScore = score;
				best = w;
			}
		}
		if (!open) {
			if (phase == Phase.CLEAN) {
				beginPhase(Phase.LAVA);
				return;
			}
			// Everything was handled once. Look over the whole build again before calling it finished.
			beginPhase(Phase.BLOCKS);
			round = 1;
			if (reviews == 0 && !failed.isEmpty()) {
				// What did not work while the build was in the way gets one more chance.
				AutoBuilder.LOG.info("RETRY {}", failed.longStream().mapToObj(k -> BlockPos.of(k).toShortString()).toList());
				for (long k : failed) {
					attempts.remove(k);
					attempts.remove(~k);
				}
				failed.clear();
			}
			boolean more = false;
			for (layer = plan.min.getY(); layer <= lastLayer && !more; layer++) more = nearestInLayer() != null;
			layer = plan.min.getY();
			for (long k : lids.keySet()) more |= !lavaLids.contains(k) && heldOpen(k);
			if (!more && cfg.fillContainers && !skipMissing && filled.size() < plan.contents.size()) more = true;
			if (!more && (skipMissing || missingNow.isEmpty()) || ++reviews >= 4) {
				reviews = 0;
				wrapUp();
			}
			return;
		}
		double range = player.blockInteractionRange() - 0.2;
		if (best != null) {
			// One search per tick.
			if (span.contains(best.pos.asLong()) && bridgeAcross(range, false)) return;
			cleanTried.add(best.pos.asLong());
			takeDown(best, range, true);
			return;
		}
		if (bridgeAcross(range, true)) return;
		if (!isHome(feetCell()) && homeTries++ < 4) {
			// Only the way down itself is left. Going down it takes the pillars along.
			cleanTried.clear();
			gentle = true;
			List<PathFinder.Step> way = new PathFinder(level, this, 0, 3, null).find(feetCell(), home, 0, this::isHome, 8000);
			gentle = false;
			if (way != null && overBridge) {
				// Only back over the bridge first, to take it up from there.
				overBridge = false;
				int n = 0;
				while (n < way.size() && way.get(n).cell().getY() >= feetCell().getY() - 1 && way.get(n).move() != PathFinder.Move.DIG_DOWN) n++;
				if (n > 1 && n < way.size()) {
					way = way.subList(0, n);
					homeTries = 0;
				}
			}
			if (way != null) startPath(way, feetCell(), false);
			if (way != null || walk(home, 0, this::isHome, 8000, 3)) gathering = true;
			else if (!leapDown() && !hop()) {
				homeTries = 4;
				AutoBuilder.LOG.info("NOWAY home from {} with {} blocks, {} water", feetCell(), stock.scaffoldCount(needed), stock.loose(Items.WATER_BUCKET));
			}
			return;
		}
		// From the ground: climb up to what is left, but not for ever.
		if (!stock.creative() && stock.scaffoldCount(needed) < 24 && isHome(feetCell()) && stock.scaffoldItem(needed, true) != null) {
			restock.begin(stock.scaffoldItem(needed, true));
			return;
		}
		// The highest first: one climb then reaches everything below it on the way down.
		for (long k : scaffolds.longStream().boxed().sorted(java.util.Comparator.comparingDouble(k -> player.position().distanceTo(Vec3.atCenterOf(BlockPos.of(k))) - 100.0 * BlockPos.of(k).getY())).toList()) {
			Work w = scaffoldWork(BlockPos.of(k));
			if (w == null) continue;
			deferred.add(k);
			if (cleanTrips++ < 12 && walk(w.pos, range, reaches(w.pos, range), 20000, 6)) {
				goal = w;
				homeTries = 0;
				cleanTried.clear();
				bridged.clear();
				bridgeDone.clear();
			}
			return;
		}
	}

	/** Looked at for a bridge from here, bridged to before, and the helper blocks placed during the cleanup itself. */
	private final LongOpenHashSet bridged = new LongOpenHashSet(), bridgeDone = new LongOpenHashSet(), span = new LongOpenHashSet();
	private boolean overBridge;

	/** Bridges from up here to scaffolding that hangs in the air, instead of going down and building a new tower to it. One search per call. */
	private boolean bridgeAcross(double range, boolean last) {
		int feet = feetCell().getY();
		if (feet <= ground()) return false;
		BlockPos best = null;
		double bestDist = 24;
		for (long k : scaffolds) {
			BlockPos p = BlockPos.of(k);
			// Helper blocks come second, and are only worth a short bridge.
			boolean helper = span.contains(k);
			if (bridged.contains(k) || p.getY() < feet - 4 || p.getY() <= ground() + 4 || scaffoldWork(p) == null) continue;
			BlockPos under = p.below();
			while (scaffolds.contains(under.asLong())) under = under.below();
			// A pillar on solid ground has to be climbed anyway to dig it down.
			if (!level.getBlockState(under).canBeReplaced()) continue;
			double d = player.position().distanceTo(Vec3.atCenterOf(p)) + (helper ? 12 : 0);
			if (d < bestDist) {
				bestDist = d;
				best = p;
			}
		}
		if (best == null) return false;
		bridged.add(best.asLong());
		BlockPos start = feetCell(), t = best;
		int near = 0;
		for (long k : scaffolds) if (BlockPos.of(k).distManhattan(t) <= 5) near++;
		// A bridge may take as many blocks as the tower from the ground that it saves.
		int fair = Math.min(span.contains(t.asLong()) ? 3 : 10, Math.max(near, t.getY() - ground() - 4));
		// The last ones are for the way down.
		int most = Math.min(fair, stock.scaffoldCount(needed) - 4);
		if (most <= 0) return true;
		List<PathFinder.Step> way = new PathFinder(level, this, most, 3, null).find(start, t, range, reaches(t, range), 6000);
		if (way == null) return true;
		long places = way.stream().filter(s -> s.place() != null).count();
		// What needs no bridge is taken down in the usual order, as long as there is something else to do.
		if (places == 0 && !last) return true;
		if (places > fair) return true;
		// Only ways that can be walked back: nothing broken, no drop too high to jump up again.
		int y = feet;
		for (PathFinder.Step s : way) {
			if (!s.breaks().isEmpty() || s.cell().getY() < y - 1) return true;
			y = s.cell().getY();
		}
		startPath(way, start, false);
		if (places == 0) goal = new Work(t, Kind.BREAK, null, Blocks.AIR.defaultBlockState());
		else {
			// Over there everything is looked at anew, and the next bridge starts from its end.
			bridgeDone.add(t.asLong());
			bridged.clear();
			bridged.addAll(bridgeDone);
			cleanTried.clear();
			overBridge = true;
			AutoBuilder.LOG.info("BRIDGE of {} to {} from {}", places, t, start);
		}
		return true;
	}

	/** Goes to a scaffold and mines it, without placing anything, and with {@code keepWay} only if that does not cut off the way back down. */
	/** Only when it takes no more steps than this and stays up here. */
	private int close;

	private boolean takeDown(Work w, double range, boolean keepWay) {
		BlockPos t = w.pos, start = feetCell();
		gentle = true;
		List<PathFinder.Step> way = new PathFinder(level, this, 0, 3, null).find(start, t, range, reaches(t, range), 4000);
		BlockPos end = way == null ? null : way.isEmpty() ? start : way.getLast().cell();
		if (close > 0 && way != null && (way.size() > close || end.getY() < Math.min(layer, start.getY()))) {
			gentle = false;
			return false;
		}
		// Before giving up the height, everything a short bridge leads to. Afterwards it would take a new tower.
		if (way != null && keepWay && end.getY() < start.getY()) {
			gentle = false;
			if (bridgeAcross(range, false)) {
				cleanTried.remove(t.asLong());
				return true;
			}
			gentle = true;
		}
		// Where there is no way back down as it is, this block does not matter for it.
		boolean safe = way != null;
		if (safe && keepWay && new PathFinder(level, this, 0, 3, t).find(end, home, 0, this::isHome, 12000) == null) {
			PathFinder now = new PathFinder(level, this, 0, 3, null);
			// Only when there is no way back from here either, and never further down: out of a pit there is not even a leap. A search that ended at its limit proves nothing, so the block stays for now.
			safe = end.getY() >= start.getY() && now.find(start, home, 0, this::isHome, 12000) == null && !now.gaveUp;
		}
		gentle = false;
		if (!safe) return false;
		startPath(way, start, false);
		goal = w;
		return true;
	}

	/** The schematic has blocks above it and on all four sides, so it may end up in a closed room. */
	private boolean indoors(BlockPos p) {
		for (Direction d : Direction.values()) {
			if (d == Direction.DOWN) continue;
			boolean wall = false;
			for (BlockPos q = p.relative(d); !wall && inPlan(q); q = q.relative(d)) wall = isTarget(q);
			if (!wall) return false;
		}
		return true;
	}

	private final Set<Integer> wayKept = new HashSet<>();

	/**
	 * Climbing on the blocks of the build itself leaves no way back. As soon as a layer is done that is too high to get down from, it
	 * goes down while that is still a small step. On the way up again it needs a pillar, and that one stays until the end.
	 */
	private boolean keepWayDown() {
		if (phase != Phase.BLOCKS || !cfg.cleanScaffold || !player.onGround() || stock.loose(Items.WATER_BUCKET) > 0 || feetCell().getY() < ground() + 4) return false;
		if (!tankTried.contains(layer)) {
			// The water for the row just walled in is up here too.
			tankLayer = layer;
			if (nextRow() != null) return false;
		}
		if (!wayKept.add(layer)) return false;
		// Only descend by a route that is safe now. Never execute a 4- or 5-block drop.
		BlockPos at = feetCell();
		if (layer < lastLayer - 1 || !isTarget(at.below())) return false;
		gentle = true;
		List<PathFinder.Step> way = new PathFinder(level, this, 0, 3, null).find(at, home, 0, this::isHome, 2500);
		gentle = false;
		if (way == null || way.isEmpty() || way.stream().noneMatch(s -> isScaffold(s.cell().below()))) return false;
		startPath(way, at, false);
		return true;
	}

	/** Takes down scaffolding below the layer just finished, before the build closes around it. Every block gets one try, the rest waits for the end. */
	private boolean tidy() {
		if (phase != Phase.BLOCKS || !cfg.cleanScaffold) return false;
		boolean room = false;
		BlockPos best = null;
		double bestDist = Double.MAX_VALUE;
		for (long k : scaffolds) {
			BlockPos p = BlockPos.of(k);
			if (p.getY() > layer || tidied.contains(k) || level.getBlockState(p).canBeReplaced()) continue;
			boolean in = indoors(p);
			// Torches keep monsters away until the end.
			if (!in && (level.getBlockState(p).getBlock() instanceof net.minecraft.world.level.block.TorchBlock || p.getY() >= layer || p.getY() < layer - 3)) continue;
			double d = player.position().distanceTo(Vec3.atCenterOf(p));
			if (d < bestDist) {
				bestDist = d;
				best = p;
				room = in;
			}
		}
		if (best == null) return false;
		tidied.add(best.asLong());
		close = room ? 0 : 10;
		takeDown(new Work(best, Kind.BREAK, null, Blocks.AIR.defaultBlockState()), player.blockInteractionRange() - 0.8, true);
		close = 0;
		return true;
	}

	/** Standing there takes a new block under the feet, right in the line of sight. */
	private boolean covers(BlockPos c, BlockPos t) {
		return c.getX() == t.getX() && c.getZ() == t.getZ() && c.getY() > t.getY() + 1 && level.getBlockState(c.below()).canBeReplaced() && level.getFluidState(c).isEmpty();
	}

	private Predicate<BlockPos> reaches(BlockPos t, double range) {
		return c -> !covers(c, t) && !blind.contains(c.asLong() * 31 + t.asLong()) && !c.equals(t) && !c.above().equals(t) && !c.below().equals(t) && distance(eyeAt(c), t) <= range && Placer.sees(player, eyeAt(c), t);
	}

	private boolean isHome(BlockPos c) {
		return !scaffolds.contains(c.below().asLong()) && (c.distManhattan(home) <= 2 || c.getY() <= ground());
	}

	/** Where the feet are down on the ground. The lowest layer may be let into it, a platform for one. */
	private int ground() {
		int y = plan.min.getY();
		return home.getY() == y + 1 ? y + 1 : y;
	}

	/** How far it may fall on purpose right now. */
	private double deepest = 4;

	/** Nothing leads down and there is no water: a fall that costs a heart or so beats staying up here for good. */
	private boolean hop() {
		int spare = (int) Math.min(3, player.getHealth() - 13);
		if (stock.creative() || spare < 1 || !player.onGround()) return false;
		BlockPos start = feetCell();
		PathFinder finder = new PathFinder(level, this, stock.scaffoldCount(needed), 3, null);
		finder.fall += spare;
		List<PathFinder.Step> way = finder.find(start, home, 0, this::isHome, 12000);
		if (way == null || way.isEmpty()) return false;
		AutoBuilder.LOG.info("HOP from {} down to {}", start.toShortString(), way.getLast().cell().toShortString());
		startPath(way, start, false);
		deepest = 4 + spare;
		return true;
	}

	/** Up on the build with blocks left that only work from the ground, and no way down. */
	private boolean stranded() {
		if (!player.onGround() || isHome(feetCell()) || feetCell().getY() < ground() + 4 || stock.loose(Items.WATER_BUCKET) > 0) return false;
		PathFinder finder = new PathFinder(level, this, stock.scaffoldCount(needed), 3, null);
		return finder.find(feetCell(), home, 0, this::isHome, 8000) == null && !finder.gaveUp;
	}

	private int reviews;

	// ---- buckets ----

	/** Refills an empty bucket from a nearby source that is not part of the schematic. */
	private boolean scoop() {
		if (stock.loose(Items.BUCKET) == 0 || tick < noScoop) return false;
		// Without a free slot the full bucket would fall out of the inventory.
		if (stock.freeSlots() == 0 && stock.loose(Items.BUCKET) > 1 && stock.loose(Items.WATER_BUCKET) > 0) return false;
		Block fluid = phase == Phase.LAVA ? Blocks.LAVA : Blocks.WATER;
		BlockPos best = null;
		double bestDist = Double.MAX_VALUE;
		BlockPos c = player.blockPosition();
		// A reachable source wins even if a nearer one is behind glass or flowing water.
		for (BlockPos p : BlockPos.betweenClosed(c.offset(-5, -5, -5), c.offset(5, 6, 5))) {
			BlockState s = level.getBlockState(p);
			if (s.getBlock() != fluid && !(fluid == Blocks.WATER && s.is(Blocks.BUBBLE_COLUMN)) || !s.getFluidState().isSource() || deferred.contains(p.asLong()) || busy.get(p.asLong()) > tick) continue;
			BlockState t = targetAt(p);
			if (t != null && !t.isAir() && !renews(p)) continue;
			if (p.distSqr(c) < bestDist && Placer.aimScoop(player, player.getEyePosition(), p) != null) {
				best = p.immutable();
				bestDist = p.distSqr(c);
			}
		}
		if (best != null) {
			scoopFails = 0;
			filling = true;
			if (tanking == null) layer = plan.min.getY();
			goal = new Work(best, Kind.SCOOP, Items.BUCKET, fluid.defaultBlockState());
			return true;
		}
		for (BlockPos p : BlockPos.betweenClosed(c.offset(-32, -12, -32), c.offset(32, 12, 32))) {
			BlockState s = level.getBlockState(p);
			if (s.getBlock() != fluid && !(fluid == Blocks.WATER && s.is(Blocks.BUBBLE_COLUMN)) || !s.getFluidState().isSource() || deferred.contains(p.asLong()) || busy.get(p.asLong()) > tick) continue;
			BlockState t = targetAt(p);
			if (t != null && !t.isAir() && !renews(p)) continue;
			double d = p.distSqr(c);
			if (d < bestDist && open(p)) {
				bestDist = d;
				best = p.immutable();
			}
		}
		if (best == null && fluid == Blocks.WATER && tanking != null && tanking.below != null) {
			// Down on the ground the water of the row below is too far away to notice.
			for (long k : tanking.below.cells) {
				BlockPos p = BlockPos.of(k);
				if (level.getFluidState(p).isSource() && renews(p) && open(p) && !deferred.contains(k) && busy.get(k) <= tick && p.distSqr(c) < bestDist) {
					bestDist = p.distSqr(c);
					best = p;
				}
			}
		}
		if (best == null && fluid == Blocks.WATER) {
			for (long k : well) if (level.getFluidState(BlockPos.of(k)).isSource() && renews(BlockPos.of(k)) && !deferred.contains(k)) best = BlockPos.of(k);
		}
		if (best == null) {
			noScoop = tick + 20;
			return false;
		}
		Work w = new Work(best, Kind.SCOOP, Items.BUCKET, fluid.defaultBlockState());
		if (tanking == null) layer = plan.min.getY();
		if (goTo(w)) {
			scoopFails = 0;
		} else {
			deferred.add(best.asLong());
			// Every failed search takes long, and a pool has hundreds of sources.
			if (++scoopFails >= 6) {
				scoopFails = 0;
				noScoop = tick + 200;
			}
		}
		filling = true;
		return true;
	}

	/** Water deep in a tank cannot be clicked, only what borders on air. */
	private boolean open(BlockPos p) {
		for (Direction d : Direction.values()) {
			BlockPos n = p.relative(d);
			if (!level.getFluidState(n).isSource() && PathFinder.isPassable(level, n)) return true;
		}
		return false;
	}

	private boolean filling;
	private int scoopFails;
	private long noScoop;

	/** Water that comes back by itself after a bucket is taken out. */
	private boolean renews(BlockPos p) {
		if (phase == Phase.LAVA) return false;
		int n = 0;
		for (Direction d : Direction.Plane.HORIZONTAL) {
			BlockState s = level.getBlockState(p.relative(d));
			if (s.getFluidState().is(net.minecraft.tags.FluidTags.WATER) && s.getFluidState().isSource()) n++;
		}
		BlockState under = level.getBlockState(p.below());
		return n >= 2 && (under.isSolid() || under.getFluidState().is(net.minecraft.tags.FluidTags.WATER) && under.getFluidState().isSource());
	}

	// ---- crafters ----

	private BlockPos opened;
	private long openedUntil;
	private int menuTicks, strayTicks;
	/** When the player last pressed the use key. */
	private long usedAt = -1000;
	private boolean slotsSet;
	private final Set<Integer> slotsDone = new HashSet<>();
	/** How much was put into each slot of each container. A hopper passes it on, and would swallow everything otherwise. */
	private final Map<Long, Map<Integer, Integer>> given = new HashMap<>();
	/** Containers that have all they can get, and what was still missing in the others. */
	private final LongOpenHashSet filled = new LongOpenHashSet();
	private final Map<Long, Set<Item>> lacking = new HashMap<>();

	private long lastTransfer = -1000;

	/** The next item to bring to a container, or null when there is nothing left to do for it. */
	private Work fillWork(BlockPos pos, BlockState target) {
		long key = pos.asLong();
		Map<Integer, Schematic.Stack> want = plan.contents.get(key);
		if (want == null || filled.contains(key)) return null;
		// Fill the destination first so feeding hoppers cannot change slots during the transfer.
		if (isHopper(pos)) {
			BlockPos out = pos.relative(target.getValue(net.minecraft.world.level.block.HopperBlock.FACING));
			if (!isHopper(out) && plan.contents.containsKey(out.asLong()) && !filled.contains(out.asLong()) && round < 8) {
				postponed = true;
				return null;
			}
		}
		Set<Item> items = lacking.get(key);
		if (items == null) {
			items = new java.util.LinkedHashSet<>();
			for (Schematic.Stack s : want.values()) items.add(s.item());
		}
		for (Item i : items) if (stock.creative() || stock.loose(i) > 0) return new Work(pos, Kind.FILL, i, target);
		for (Item i : items) if (stock.has(i)) return new Work(pos, Kind.FILL, i, target);
		// An existing container can already have its contents. Inspect it once before requesting more.
		if (!lacking.containsKey(key)) return new Work(pos, Kind.FILL, null, target);
		for (Item i : items) missingNow.merge(i, 1, Integer::sum);
		return null;
	}

	/** Keep a supply box beside the player while filling reachable containers. Never walk away from it. */
	enum Supply { SERVING, REOPEN, COLLECT }

	Supply serveNearby(Item item) {
		if (player.containerMenu != player.inventoryMenu) {
			if (opened == null || stopWanted) {
				Hand.close(player);
				opened = null;
				return Supply.COLLECT;
			}
			menu();
			return Supply.SERVING;
		}
		if (opened != null && menuTicks == 0 && tick < openedUntil) return Supply.SERVING;
		opened = null;
		if (stopWanted || !fills() || !player.onGround()) return Supply.COLLECT;
		if (tick < nextAction) return Supply.SERVING;
		if (stock.loose(item) == 0) {
			// The parked box is outside the inventory and may hold the very last stack.
			for (long k : layers.getOrDefault(layer, new LongArrayList())) {
				if (filled.contains(k) || failed.contains(k) || deferred.contains(k) || !plan.contents.containsKey(k)) continue;
				if (lacking.containsKey(k) ? !lacking.get(k).contains(item) : plan.contents.get(k).values().stream().noneMatch(s -> s.item() == item)) continue;
				BlockPos p = BlockPos.of(k);
				if (isBuilt(p) && inReach(new Work(p, Kind.FILL, item, targetAt(p)), 0.1)) return Supply.REOPEN;
			}
			return Supply.COLLECT;
		}
		for (Work w : pickInReach()) {
			if (w.kind != Kind.FILL || !plan.contents.get(w.pos.asLong()).values().stream().anyMatch(s -> s.item() == item)) continue;
			Set<Item> need = lacking.get(w.pos.asLong());
			if (need != null && !need.contains(item)) continue;
			if (w.item != item) continue;
			perform(w, false);
			return Supply.SERVING;
		}
		return Supply.COLLECT;
	}

	private void open(Work w) {
		Placer.interact(mc, w.pos);
		opened = w.pos;
		openedUntil = tick + 40 + ping();
		lastTransfer = -1000;
		menuTicks = 0;
		slotsSet = false;
		slotsDone.clear();
	}

	private void menu() {
		if (opened == null) {
			// One the player opened is left alone. A second answer to a click of the builder is closed.
			if (strayTicks < 0 || strayTicks == 0 && tick - usedAt < 40 + ping()) strayTicks = -1;
			else if (++strayTicks > 100) Hand.close(player);
			return;
		}
		if (++menuTicks < (mc.hasSingleplayerServer() ? 2 : 3)) return;
		lastProgress = tick;
		AbstractContainerMenu menu = player.containerMenu;
		long key = opened.asLong();
		if (!slotsSet) {
			slotsSet = true;
			int[] off = plan.crafterSlots.get(key);
			if (off != null && menu instanceof CrafterMenu crafter) {
				for (int i = 0; i < 9; i++) {
					boolean disable = false;
					for (int o : off) disable |= o == i;
					if (crafter.isSlotDisabled(i) != disable) Hand.handleSlotStateChanged(i, menu.containerId, !disable);
				}
			}
			return;
		}
		if (phase == Phase.SWEEP) {
			if (menuTicks < 200 && sweepStep(menu)) return;
			tainted.remove(key);
			progress();
		} else if (phase != Phase.FILL) {
			// Done only once the server shows every slot as wanted. If it does not, the crafter is opened again.
			int[] off = plan.crafterSlots.get(key);
			boolean right = off != null && menu instanceof CrafterMenu;
			for (int i = 0; right && i < 9; i++) {
				int slot = i;
				right = ((CrafterMenu) menu).isSlotDisabled(i) == java.util.Arrays.stream(off).anyMatch(o -> o == slot);
			}
			if (!right && menuTicks < 20 + ping()) return;
			if (right) {
				craftersDone.add(key);
				attempts.remove(key);
				busy.remove(key);
				progress();
			}
		}
		if (phase == Phase.FILL && menuTicks < 400) {
			int budget = mc.hasSingleplayerServer() ? 8 : 1;
			for (int i = 0; i < budget && fillStep(menu, plan.contents.getOrDefault(key, Map.of())); i++) {
				lastTransfer = tick;
				if (i + 1 == budget) return;
			}
			if (tick - lastTransfer <= (mc.hasSingleplayerServer() ? 2 : 3) + ping()) {
				if (!isHopper(opened)) slotsDone.clear();
				return;
			}
		}
		if (phase == Phase.FILL) {
			Set<Item> left = new java.util.LinkedHashSet<>();
			plan.contents.getOrDefault(key, Map.of()).forEach((slot, s) -> {
				if (!slotsDone.contains(slot)) left.add(s.item());
			});
			lacking.put(key, left);
			// The menu has acknowledged this open. A partly stocked dispenser still needs
			// work on this layer, even if fewer than 40 ticks have passed since the click.
			busy.remove(key);
			if (left.isEmpty()) filled.add(key);
			if (left.isEmpty() || lastTransfer >= tick - menuTicks + 1) {
				attempts.remove(key);
				failed.remove(key);
				progress();
			}
		}
		if (Turns.patient) AutoBuilder.LOG.info("CLOSE {} {} after {} left {} done {} carried {}", opened, level.getBlockState(opened).getBlock(), menuTicks, lacking.get(key), slotsDone, menu.getCarried());
		opened = null;
		Hand.close(player);
	}

	/** A few clicks of moving items into the open container. False when nothing more can be done with what is carried loose. */
	private boolean fillStep(AbstractContainerMenu menu, Map<Integer, Schematic.Stack> want) {
		// The right half of a double chest is the upper part of its menu.
		BlockState s = level.getBlockState(opened);
		int base = s.getBlock() instanceof ChestBlock && s.getValue(ChestBlock.TYPE) == ChestType.LEFT ? 27 : 0;
		ItemStack carried = menu.getCarried();
		for (Map.Entry<Integer, Schematic.Stack> e : want.entrySet()) {
			if (slotsDone.contains(e.getKey())) continue;
			int slot = base + e.getKey();
			Schematic.Stack w = e.getValue();
			if (slot < 0 || slot >= menu.slots.size() || menu.getSlot(slot).container == player.getInventory()) continue;
			ItemStack have = menu.getSlot(slot).getItem();
			Map<Integer, Integer> gave = given.computeIfAbsent(opened.asLong(), k -> new HashMap<>());
			int need = w.count() - (isHopper(opened) ? Math.max(have.getCount(), gave.getOrDefault(e.getKey(), 0)) : have.getCount());
			if (!have.isEmpty() && !have.is(w.item()) && carried.isEmpty() && placed.contains(opened.asLong()) && stock.freeSlots() > 0) {
				// Something that fell in while building.
				Hand.handleContainerInput(menu.containerId, slot, 0, ContainerInput.QUICK_MOVE, player);
				return true;
			}
			if (!have.isEmpty() && !have.is(w.item())) continue;
			if (need <= 0) {
				slotsDone.add(e.getKey());
				continue;
			}
			if (!carried.isEmpty()) {
				if (!carried.is(w.item())) continue;
				int before = carried.getCount();
				if (before <= need) click(menu, slot, 0);
				else for (int i = 0; i < Math.min(need, 8); i++) click(menu, slot, 1);
				gave.merge(e.getKey(), before - menu.getCarried().getCount(), Integer::sum);
				if (menu.getSlot(slot).getItem().getCount() >= w.count()) slotsDone.add(e.getKey());
				return true;
			}
			for (int i = 0; i < menu.slots.size(); i++) {
				if (menu.getSlot(i).container != player.getInventory() || !menu.getSlot(i).getItem().is(w.item())) continue;
				click(menu, i, 0);
				return true;
			}
		}
		if (carried.isEmpty()) return false;
		// Put the rest of the stack back.
		for (int pass = 0; pass < 2; pass++) {
			for (int i = 0; i < menu.slots.size(); i++) {
				ItemStack in = menu.getSlot(i).getItem();
				if (menu.getSlot(i).container != player.getInventory()) continue;
				if (pass == 0 ? !in.is(carried.getItem()) || in.getCount() + carried.getCount() > in.getMaxStackSize() : !in.isEmpty()) continue;
				click(menu, i, 0);
				return true;
			}
		}
		return false;
	}

	/** Takes out one stack that the schematic has in no container at all. */
	private boolean sweepStep(AbstractContainerMenu menu) {
		if (stock.freeSlots() == 0) return false;
		for (int i = 0; i < menu.slots.size(); i++) {
			ItemStack in = menu.getSlot(i).getItem();
			// The last slot of a crafter only shows what it would make.
			if (in.isEmpty() || menu.getSlot(i).container == player.getInventory() || menu instanceof CrafterMenu && i == 45) continue;
			if (plan.contents.values().stream().anyMatch(m -> m.values().stream().anyMatch(s -> in.is(s.item())))) continue;
			Hand.handleContainerInput(menu.containerId, i, 0, ContainerInput.QUICK_MOVE, player);
			return true;
		}
		return false;
	}

	private void click(AbstractContainerMenu menu, int slot, int button) {
		Hand.handleContainerInput(menu.containerId, slot, button, ContainerInput.PICKUP, player);
	}

	// ---- counting ----

	/** Counts finished blocks and the items still needed. */
	public void recountNeeds() {
		if (plan == null || level == null) return;
		Map<Item, Integer> need = new HashMap<>();
		int all = 0, ok = 0;
		for (Long2ObjectMap.Entry<BlockState> e : plan.targets.long2ObjectEntrySet()) {
			BlockState t = e.getValue();
			if (t.isAir() || States.isAutomatic(t) || well.contains(e.getLongKey())) continue;
			all++;
			BlockPos p = BlockPos.of(e.getLongKey());
			BlockState now = level.getBlockState(p);
			if (loaded(p) ? machineMoved(p) || States.done(level, p, now, t, true) : seenDone.contains(e.getLongKey())) {
				seenDone.add(e.getLongKey());
				ok++;
				continue;
			}
			seenDone.remove(e.getLongKey());
			if (States.wantsWater(t) && !now.getFluidState().isSourceOfType(net.minecraft.world.level.material.Fluids.WATER)
				&& !(now.is(Blocks.ICE) && sourceIce.contains(p.asLong()))) {
				boolean ice = cfg.useIce && States.isWet(t) && canMelt(p, true);
				need.merge(ice ? Items.ICE : Items.WATER_BUCKET, 1, Integer::sum);
			}
			if (States.isFluidTarget(t)) {
				if (!States.wantsWater(t)) need.merge(Items.LAVA_BUCKET, 1, Integer::sum);
				continue;
			}
			boolean stageOne = now.getBlock() == States.firstStage(t).getBlock();
			if (t.getBlock() instanceof FlowerPotBlock pot && pot.getPotted() != Blocks.AIR) need.merge(pot.getPotted().asItem(), 1, Integer::sum);
			List<Item> items = States.itemsFor(t);
			if (!items.isEmpty() && !(stageOne && States.itemCount(t) == 1)) need.merge(items.getFirst(), States.itemCount(t), Integer::sum);
		}
		// A pool of the schematic refills the buckets, so a few of them do for any amount of water.
		if (pool) need.computeIfPresent(Items.WATER_BUCKET, (i, n) -> Math.min(n, 8));
		loadUnits = loadLeft = 0;
		if (cfg.fillContainers) {
			plan.contents.forEach((k, stacks) -> {
				long weight = 1 + 3L * stacks.size();
				loadUnits += weight;
				if (filled.contains(k)) return;
				loadLeft += weight;
			Map<Integer, Integer> sent = given.getOrDefault(k, Map.of());
			stacks.forEach((slot, s) -> {
				int left = s.count() - sent.getOrDefault(slot, 0);
				if (left > 0) need.merge(s.item(), left, Integer::sum);
			});
			});
		}
		needed = need;
		total = all;
		done = ok;
	}

	/** Whole stacks go into containers then, so every free slot saves a trip to the box. */
	boolean fills() {
		return phase == Phase.FILL;
	}

	Set<Item> soon() {
		return soon;
	}

	// ---- PathFinder.World ----

	@Override
	public boolean mayDigThrough(BlockPos pos) {
		BlockState s = level.getBlockState(pos);
		// The last look over the build only fills holes. Digging again would leave a new one.
		return phase != Phase.FILL && !gentle && reviews < 2 && (phase == Phase.CLEAN || phase == Phase.CLEAN_LAVA || isScaffold(pos.below())) && isTarget(pos) && !mustStay(pos, s) && mayMine(pos, s);
	}

	@Override
	public double finishedCost() {
		return phase == Phase.CLEAN || phase == Phase.CLEAN_LAVA ? 10 : 250;
	}

	@Override
	public boolean isScaffold(BlockPos pos) {
		return scaffolds.contains(pos.asLong());
	}

	@Override
	public boolean isBuilt(BlockPos pos) {
		BlockState t = targetAt(pos);
		return t != null && !t.isAir() && !(t.getBlock() instanceof LiquidBlock) && States.sameBlock(level.getBlockState(pos).getBlock(), t.getBlock());
	}

	@Override
	public boolean isTarget(BlockPos pos) {
		BlockState t = targetAt(pos);
		return t != null && !t.isAir();
	}

	@Override
	public boolean isInTheWay(BlockPos pos) {
		return isTarget(pos) && realBlock(pos) == null;
	}

	@Override
	public boolean cleaning() {
		return phase == Phase.CLEAN || phase == Phase.CLEAN_LAVA;
	}

	@Override
	public boolean canAirPlace() {
		return cfg.airPlace;
	}

	@Override
	public boolean mayBreak(BlockPos pos, BlockState state) {
		if (blockedDig.get(pos.asLong()) > tick || phase == Phase.FILL && isBuilt(pos)) return false;
		return scaffolds.contains(pos.asLong()) || !gentle && !(isTarget(pos) && mustStay(pos, state)) && mayMine(pos, state);
	}

	/** Part of the build that cannot simply be put back: it is lost when broken, has something in it, or keeps a fluid in. */
	private boolean mustStay(BlockPos pos, BlockState state) {
		if (PathFinder.losesItself(state) || state.hasBlockEntity()) return true;
		if (PathFinder.dropsOther(state) && !stock.creative()) {
			Item item = state.getBlock().asItem();
			if (stock.total(item) <= needed.getOrDefault(item, 0)) return true;
		}
		for (Direction d : Direction.values()) {
			// Its observer would go off.
			BlockState eye = level.getBlockState(pos.relative(d));
			if (eye.getBlock() instanceof ObserverBlock && eye.getValue(ObserverBlock.FACING) == d.getOpposite()) return true;
			// Vines, torches, dust and the like would come off with it.
			BlockPos p = pos.relative(d);
			BlockState t = targetAt(p), now = level.getBlockState(p);
			if (t != null && !now.isAir() && now.getBlock() == t.getBlock() && now.getFluidState().isEmpty() && !now.isCollisionShapeFullBlock(level, p)
				&& !now.canSurvive(States.without(level, pos), p)) return true;
		}
		for (BlockPos p : BlockPos.betweenClosed(pos.offset(-1, -1, -1), pos.offset(1, 1, 1))) {
			BlockState t = targetAt(p);
			if (phase != Phase.BLOCKS && t != null && !t.getFluidState().isEmpty() || !level.getFluidState(p).isEmpty()) return true;
		}
		return false;
	}
}
