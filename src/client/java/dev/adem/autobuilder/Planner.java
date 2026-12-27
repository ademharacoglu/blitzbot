package dev.adem.autobuilder;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;
import java.util.TreeMap;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.ObserverBlock;
import net.minecraft.world.level.block.TntBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.phys.Vec3;

/**
 * Goes through the build layer by layer before the first block is placed. For every block it asks the game whether a player
 * could still click it in when everything else up to that layer stands already. Where that fails, the blocks that wall it in
 * are held back until it is placed.
 */
public final class Planner {
	/** What the planner needs to know from the builder. */
	interface Order {
		int layerOf(BlockPos p, BlockState t);

		boolean isTank(BlockPos p);
	}

	/** The level that shows the planned world right now, or null. Only seen by the thread the planner runs on. */
	public static volatile Level looking;
	private static volatile Thread thinker;
	private static volatile Planner current;
	volatile boolean stop;

	/** Block to what has to be placed before it. */
	final Long2ObjectOpenHashMap<LongArrayList> holds = new Long2ObjectOpenHashMap<>();
	/** Blocks built with another layer than their own. */
	final Long2IntOpenHashMap moved = new Long2IntOpenHashMap();
	/** Block to those left out until it is in. */
	private final Long2ObjectOpenHashMap<LongArrayList> covers = new Long2ObjectOpenHashMap<>();
	/** Blocks that wait for the water behind them. */
	final Long2ObjectOpenHashMap<LongArrayList> lids = new Long2ObjectOpenHashMap<>();
	private final LongOpenHashSet closed;
	/** No way to click these in was found. */
	final LongArrayList hard = new LongArrayList();

	private final Plan plan;
	private final LocalPlayer player;
	private final Level level;
	private final Order order;
	private final boolean digs;
	private final Long2IntOpenHashMap at = new Long2IntOpenHashMap();
	private final List<LongArrayList> steps = new ArrayList<>();
	private final List<Integer> heights = new ArrayList<>();
	private final LongOpenHashSet gone = new LongOpenHashSet();
	private final List<BlockPos> stands = new ArrayList<>();
	private final BlockPos low;
	private final int sx, sy, sz;
	private BitSet open;
	private int stepAt, cellAt, now, checked, total;
	private long spent;

	Planner(Plan plan, LocalPlayer player, Order order, boolean digs, LongOpenHashSet closed) {
		this.closed = closed;
		this.plan = plan;
		this.player = player;
		this.level = player.level();
		this.order = order;
		this.digs = digs;
		low = plan.min.offset(-3, 0, -3);
		sx = plan.max.getX() - plan.min.getX() + 7;
		sy = plan.max.getY() - plan.min.getY() + 7;
		sz = plan.max.getZ() - plan.min.getZ() + 7;
		TreeMap<Integer, LongArrayList> byLayer = new TreeMap<>();
		for (Long2ObjectMap.Entry<BlockState> e : plan.targets.long2ObjectEntrySet()) {
			if (e.getValue().isAir()) continue;
			BlockPos p = BlockPos.of(e.getLongKey());
			int y = order.layerOf(p, e.getValue());
			at.put(e.getLongKey(), y);
			if (States.isAutomatic(e.getValue()) || States.isWet(e.getValue()) || States.isFluidTarget(e.getValue())) continue;
			byLayer.computeIfAbsent(y, k -> new LongArrayList()).add(e.getLongKey());
			total++;
		}
		byLayer.forEach((y, cells) -> {
			heights.add(y);
			steps.add(cells);
		});
		double eye = player.getEyeHeight(net.minecraft.world.entity.Pose.STANDING), range = player.blockInteractionRange() + 0.8;
		for (BlockPos p : BlockPos.betweenClosed(-6, -7, -6, 6, 5, 6)) if (new Vec3(p.getX(), p.getY() + eye - 0.5, p.getZ()).length() < range) stands.add(p.immutable());
		// From above first, that is where the player mostly is.
		stands.sort(Comparator.comparingDouble(p -> p.distSqr(new BlockPos(0, 1, 0)) + (p.getY() < 0 ? 20 : 0)));
	}

	int percent() {
		return total == 0 ? 100 : checked * 100 / total;
	}

	private Thread worker;
	private volatile boolean finished;

	/** True once all is checked. Works on a thread of its own meanwhile, so the game goes on. */
	boolean ready() {
		if (finished) return true;
		if (worker == null || !worker.isAlive()) {
			if (worker != null && ++failures > 3) return finished = true;
			worker = new Thread(() -> {
				synchronized (Planner.class) {
					while (!stop && !finished) finished = work(50_000_000);
				}
			}, "Builder plan");
			worker.setDaemon(true);
			worker.setUncaughtExceptionHandler((t, e) -> AutoBuilder.LOG.warn("Planning went wrong, trying on", e));
			worker.start();
		}
		if (Turns.patient) try {
			worker.join();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		return finished;
	}

	private int failures;

	/** Checks blocks for about this long. True once all are done. */
	boolean work(long nanos) {
		long t0 = System.nanoTime();
		thinker = Thread.currentThread();
		current = this;
		looking = level;
		try {
			while (!stop && stepAt < steps.size()) {
				LongArrayList cells = steps.get(stepAt);
				if (cellAt == 0) {
					now = heights.get(stepAt);
					open = flood();
				}
				while (cellAt < cells.size()) {
					long k = cells.getLong(cellAt++);
					checked++;
					if (at.get(k) == now && !canPlace(k)) freeUp(k);
					if (System.nanoTime() - t0 > nanos) return false;
				}
				cellAt = 0;
				stepAt++;
			}
			return stop || join(t0 + nanos) && pour(t0 + nanos);
		} finally {
			looking = null;
			current = null;
			spent += System.nanoTime() - t0;
		}
	}

	String result() {
		return "checked " + checked + ", held back " + covers.size() + ", joined " + joined + ", no way found " + hard.size() + ", " + spent / 1_000_000 + " ms";
	}

	/** What stands at this spot in the world being looked at, or null for the real block. */
	public static BlockState planned(BlockPos pos) {
		return current == null || Thread.currentThread() != thinker ? null : current.state(pos.asLong());
	}

	private BlockState state(long k) {
		BlockState t = plan.targets.get(k);
		if (t == null || t.isAir()) return t == null && !digs ? null : Blocks.AIR.defaultBlockState();
		if (!stands(k) || States.isWet(t) && !order.isTank(BlockPos.of(k))) return Blocks.AIR.defaultBlockState();
		// Half of a double chest is a single one until the other half comes.
		if (t.getBlock() instanceof ChestBlock && t.getValue(ChestBlock.TYPE) != ChestType.SINGLE && !stands(BlockPos.of(k).relative(ChestBlock.getConnectedDirection(t)).asLong())) return t.setValue(ChestBlock.TYPE, ChestType.SINGLE);
		return t;
	}

	private boolean stands(long k) {
		return at.getOrDefault(k, Integer.MAX_VALUE) <= now && !gone.contains(k);
	}

	private boolean free(BlockPos p) {
		BlockState s = level.getBlockState(p);
		return s.getFluidState().isEmpty() && s.getCollisionShape(level, p).isEmpty() && !order.isTank(p);
	}

	private int index(BlockPos p) {
		int x = p.getX() - low.getX(), y = p.getY() - low.getY(), z = p.getZ() - low.getZ();
		return x < 0 || y < 0 || z < 0 || x >= sx || y >= sy || z >= sz ? -1 : (y * sz + z) * sx + x;
	}

	/** Every spot a player can get to from outside, with dirt to climb on. */
	private BitSet flood() {
		int plane = sx * sz, size = plane * sy;
		BitSet room = new BitSet(size), seen = new BitSet(size);
		IntArrayFIFOQueue next = new IntArrayFIFOQueue();
		// Top down, so the headroom of each cell is already known.
		for (int y = sy - 1; y >= 0 && !stop; y--) for (int z = 0; z < sz; z++) for (int x = 0; x < sx; x++) {
			int i = (y * sz + z) * sx + x;
			if (!free(low.offset(x, y, z))) continue;
			room.set(i);
			if (x == 0 || z == 0 || x == sx - 1 || z == sz - 1 || y == sy - 1) enqueue(i, plane, size, room, seen, next);
		}
		while (!next.isEmpty() && !stop) {
			int i = next.dequeueInt(), x = i % sx, z = i / sx % sz;
			if (x > 0) enqueue(i - 1, plane, size, room, seen, next);
			if (x + 1 < sx) enqueue(i + 1, plane, size, room, seen, next);
			if (z > 0) enqueue(i - sx, plane, size, room, seen, next);
			if (z + 1 < sz) enqueue(i + sx, plane, size, room, seen, next);
			if (i >= plane) enqueue(i - plane, plane, size, room, seen, next);
			if (i < size - plane) enqueue(i + plane, plane, size, room, seen, next);
		}
		return seen;
	}

	private static void enqueue(int i, int plane, int size, BitSet room, BitSet seen, IntArrayFIFOQueue next) {
		if (seen.get(i) || !room.get(i) || i < size - plane && !room.get(i + plane)) return;
		seen.set(i);
		next.enqueue(i);
	}

	private boolean canPlace(long k) {
		BlockPos p = BlockPos.of(k);
		BlockState want = States.firstStage(plan.targets.get(k));
		List<Item> items = States.itemsFor(want);
		if (items.isEmpty()) return false;
		ItemStack stack = items.getFirst().getDefaultInstance();
		boolean added = gone.add(k);
		try {
			for (int pass = 0; pass < 2; pass++) for (BlockPos o : stands) {
				BlockPos c = p.offset(o);
				int i = index(c);
				if (i < 0 || !open.get(i) || c.equals(p) || c.above().equals(p)) continue;
				Vec3 eye = new Vec3(c.getX() + 0.5, c.getY() + player.getEyeHeight(net.minecraft.world.entity.Pose.STANDING), c.getZ() + 0.5);
				if (pass == 0) {
					if (Placer.find(player, eye, stack, p, want, false) != null) return true;
				} else for (Direction d : Direction.values()) {
					// Or with a temporary block beside it to click on.
					if (level.getBlockState(p.relative(d)).canBeReplaced() && Placer.wouldHelp(player, eye, stack, p, d, want)) return true;
				}
			}
			return false;
		} finally {
			if (added) gone.remove(k);
		}
	}

	/** Lines of blocks between this cell and the open, the shortest first. */
	private List<LongArrayList> ways(BlockPos p) {
		List<LongArrayList> ways = new ArrayList<>();
		for (Direction d : Direction.values()) {
			for (int n = 1; n <= 4; n++) {
				LongArrayList line = new LongArrayList(), roof = new LongArrayList();
				for (int i = 1; i <= n; i++) {
					add(line, p.relative(d, i));
					add(roof, i == 1 ? p.relative(d) : p.relative(d).above(i - 1));
				}
				ways.add(line);
				if (d.getAxis().isHorizontal()) ways.add(roof);
			}
		}
		ways.sort(Comparator.comparingInt(LongArrayList::size));
		return ways;
	}

	/** Finds the fewest blocks to leave out until this one is in. */
	private void freeUp(long k) {
		BlockPos p = BlockPos.of(k);
		if (States.itemsFor(plan.targets.get(k)).isEmpty()) {
			hard.add(k);
			return;
		}
		for (LongArrayList way : ways(p)) {
			if (way.isEmpty() || !mayHold(way, k)) continue;
			gone.addAll(way);
			boolean ok = canPlace(k);
			gone.removeAll(way);
			for (int i = 0; ok && i < way.size(); i++) ok = canPlace(way.getLong(i));
			if (!ok) continue;
			for (long c : way) {
				holds.computeIfAbsent(c, x -> new LongArrayList()).add(k);
				if (at.get(c) < now) {
					at.put(c, now);
					moved.put(c, now);
				}
			}
			covers.put(k, way);
			return;
		}
		hard.add(k);
	}

	private List<LongArrayList> groups;
	private int groupAt, joined;

	/** Rows of the same block on top of each other are built in one go, as long as everything around them can still be clicked in. */
	private boolean join(long until) {
		if (!JOIN) return true;
		if (groups == null) {
			groups = new ArrayList<>();
			LongOpenHashSet seen = new LongOpenHashSet();
			for (int i = 0; i < steps.size(); i++) for (long k : steps.get(i)) {
				if (!joins(k) || !seen.add(k)) continue;
				LongArrayList group = new LongArrayList(new long[] {k});
				for (int n = 0; n < group.size(); n++) for (Direction d : Direction.Plane.HORIZONTAL) {
					long q = BlockPos.of(group.getLong(n)).relative(d).asLong();
					if (plan.targets.get(q) != null && plan.targets.get(q).getBlock() == plan.targets.get(k).getBlock() && joins(q) && seen.add(q)) group.add(q);
				}
				groups.add(group);
			}
		}
		while (groupAt < groups.size()) {
			LongArrayList group = groups.get(groupAt++);
			// The row below may have moved down itself.
			if (!group.longStream().allMatch(this::joins)) continue;
			now = BlockPos.getY(group.getLong(0)) - 1;
			for (long k : group) at.put(k, now);
			open = flood();
			LongOpenHashSet near = new LongOpenHashSet(group);
			for (long k : group) for (BlockPos q : BlockPos.betweenClosed(BlockPos.of(k).offset(-2, -2, -2), BlockPos.of(k).offset(2, 0, 2))) {
				BlockState t = plan.targets.get(q.asLong());
				if (t != null && at.get(q.asLong()) == now && !hard.contains(q.asLong()) && !States.isAutomatic(t) && !States.isWet(t) && !States.isFluidTarget(t)) near.add(q.asLong());
			}
			boolean ok = true;
			for (long k : near) {
				LongArrayList c = covers.getOrDefault(k, new LongArrayList());
				gone.addAll(c);
				ok = canPlace(k);
				gone.removeAll(c);
				if (!ok) break;
			}
			for (long k : group) {
				if (ok) {
					moved.put(k, now);
					holds.computeIfAbsent(k, x -> new LongArrayList()).add(BlockPos.of(k).below().asLong());
				} else at.put(k, now + 1);
			}
			if (ok) joined += group.size();
			if (System.nanoTime() > until) return false;
		}
		return true;
	}

	private it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet wet;
	private long[] wetCells;
	private int wetAt;

	/** Water is poured once all blocks stand. What no bucket gets to by then needs an opening. */
	private boolean pour(long until) {
		if (wet == null) {
			wet = new it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet();
			for (Long2ObjectMap.Entry<BlockState> e : plan.targets.long2ObjectEntrySet()) if (States.isWet(e.getValue()) && !order.isTank(BlockPos.of(e.getLongKey()))) wet.add(e.getLongKey());
			now = heights.isEmpty() ? 0 : heights.getLast();
			wetCells = wet.toLongArray();
			gone.addAll(closed);
			open = flood();
		}
		while (wetAt < wetCells.length) {
			long k = wetCells[wetAt++];
			// Between two others it fills by itself.
			if (!(States.isFluidTarget(plan.targets.get(k)) && Direction.Plane.HORIZONTAL.stream().filter(d -> wet.contains(BlockPos.of(k).relative(d).asLong())).count() >= 2) && !canPour(k)) {
				LongArrayList best = null;
				for (LongArrayList way : ways(BlockPos.of(k))) {
					way.removeIf((long c) -> States.isWet(plan.targets.get(c)) || States.isFluidTarget(plan.targets.get(c)));
					if (way.isEmpty() || way.size() > 3 || way.longStream().anyMatch(c -> plan.targets.get(c).hasBlockEntity()) || !mayHold(way, k)) continue;
					gone.addAll(way);
					if (canPour(k)) {
						best = way;
						break;
					}
					gone.removeAll(way);
				}
				if (best == null) hard.add(k);
				else for (long c : best) lids.computeIfAbsent(c, x -> new LongArrayList()).add(k);
			}
			if (System.nanoTime() > until) return false;
		}
		return true;
	}

	private boolean canPour(long k) {
		BlockPos p = BlockPos.of(k);
		for (BlockPos o : stands) {
			BlockPos c = p.offset(o);
			int i = index(c);
			if (i < 0 || !open.get(i) || c.equals(p) || c.getY() < p.getY() - 1) continue;
			if (Placer.aimBucket(player, new Vec3(c.getX() + 0.5, c.getY() + player.getEyeHeight(net.minecraft.world.entity.Pose.STANDING), c.getZ() + 0.5), p, true) != null) return true;
		}
		return false;
	}

	private static final boolean JOIN = false;

	private boolean joins(long k) {
		BlockPos p = BlockPos.of(k);
		BlockState t = plan.targets.get(k), u = plan.targets.get(p.below().asLong());
		if (u == null || u.getBlock() != t.getBlock() || at.get(k) != p.getY() || at.get(p.below().asLong()) != p.getY() - 1 || holds.containsKey(k) || covers.containsKey(k)) return false;
		for (Direction d : Direction.Plane.HORIZONTAL) if (order.isTank(p.relative(d)) || order.isTank(p.below().relative(d))) return false;
		return true;
	}

	private void add(LongArrayList out, BlockPos p) {
		BlockState t = plan.targets.get(p.asLong());
		if (t != null && !t.isAir() && at.get(p.asLong()) <= now) out.add(p.asLong());
	}

	private boolean mayHold(LongArrayList way, long waitsFor) {
		for (long c : way) {
			BlockPos p = BlockPos.of(c);
			BlockState t = plan.targets.get(c);
			if (States.isAutomatic(t) || States.isWet(t) || t.getBlock() instanceof PistonBaseBlock || t.getBlock() instanceof TntBlock || waits(waitsFor, c)) return false;
			for (Direction d : Direction.values()) {
				BlockPos q = p.relative(d);
				if (order.isTank(q)) return false;
				BlockState o = level.getBlockState(q);
				// Putting it back would set off what watches it.
				if (o.getBlock() instanceof ObserverBlock && o.getValue(ObserverBlock.FACING) == d.getOpposite()) return false;
			}
		}
		// Nothing may lose its hold.
		gone.addAll(way);
		try {
			for (long c : way) for (Direction d : Direction.values()) {
				BlockPos q = BlockPos.of(c).relative(d);
				BlockState o = level.getBlockState(q);
				if (o.isAir() || plan.targets.get(q.asLong()) == null) continue;
				if (d == Direction.UP && o.getBlock() instanceof FallingBlock || !o.canSurvive(level, q)) return false;
			}
			return true;
		} finally {
			gone.removeAll(way);
		}
	}

	/** {@code a} is held back until {@code b} is in, directly or through others. */
	private boolean waits(long a, long b) {
		LongArrayList todo = new LongArrayList(new long[] {a});
		LongOpenHashSet seen = new LongOpenHashSet();
		while (!todo.isEmpty()) {
			long k = todo.removeLong(todo.size() - 1);
			if (k == b) return true;
			if (seen.add(k) && holds.containsKey(k)) todo.addAll(holds.get(k));
		}
		return false;
	}
}
