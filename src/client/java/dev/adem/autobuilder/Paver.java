package dev.adem.autobuilder;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.TreeMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.item.Item;
import net.minecraft.world.phys.Vec3;

/**
 * Fills a big flat area in one go: walks up and down on the finished layer below and fills in beside and behind itself, in
 * lanes as wide as the arm is long. So the way is short enough that walking never has to wait and placing never stops.
 */
final class Paver {
	/** Fewer cells than this are done just as fast one by one. */
	private static final int LEAST = 5;
	private static final int WIDEST = 9;
	private static final double STEP = 0.25, EYES = 1.62, SLACK = 0.3;
	/** Blocks to choose from without walking on. */
	private static final int PLENTY = 5;
	/** Only what soon goes out of reach is placed. Anything earlier would hide what lies behind it. */
	private static final int DUE = 5;

	private final Bot bot;
	private final int y;
	/** The route in steps of a quarter block, and for each the last one of its straight. */
	private final double[] xs, zs;
	private final int[] ends;
	/** Per cell the last spot from which it can be placed, and the first at which the route has left it. */
	private final Long2IntOpenHashMap last = new Long2IntOpenHashMap(), free = new Long2IntOpenHashMap();
	/** Cells still to be done; {@code order} has all of them, the most urgent first. */
	private final LongOpenHashSet left = new LongOpenHashSet();
	private final long[] order;
	private final double cost;
	private int head, at, returns, idle, stuck, leftBefore, atBefore;
	private long aimingAt = Long.MIN_VALUE;

	private Paver(Bot bot, int y, LongOpenHashSet cells, List<BlockPos> corners) {
		this.bot = bot;
		this.y = y;
		List<double[]> spots = new ArrayList<>();
		List<Integer> turns = new ArrayList<>();
		BlockPos from = corners.getFirst();
		spots.add(new double[] {from.getX() + 0.5, from.getZ() + 0.5});
		turns.add(0);
		for (BlockPos to : corners.subList(1, corners.size())) {
			int n = (int) (to.distManhattan(from) / STEP);
			for (int i = 1; i <= n; i++) spots.add(new double[] {Mth.lerp((double) i / n, from.getX(), to.getX()) + 0.5, Mth.lerp((double) i / n, from.getZ(), to.getZ()) + 0.5});
			if (n > 0) turns.add(spots.size() - 1);
			from = to;
		}
		int n = spots.size();
		xs = new double[n];
		zs = new double[n];
		ends = new int[n];
		int t = 0;
		int r = Mth.ceil(bot.range());
		for (int i = 0; i < n; i++) {
			xs[i] = spots.get(i)[0];
			zs[i] = spots.get(i)[1];
			while (turns.get(t) < i) t++;
			ends[i] = turns.get(t);
			int cx = Mth.floor(xs[i]), cz = Mth.floor(zs[i]);
			for (int x = cx - r; x <= cx + r; x++) {
				for (int z = cz - r; z <= cz + r; z++) {
					long k = BlockPos.asLong(x, y, z);
					if (!cells.contains(k)) continue;
					if (reaches(bot.range() - SLACK, xs[i], zs[i], x, z)) last.put(k, i);
					if (inWay(xs[i], zs[i], x, z)) free.put(k, i + 1);
				}
			}
		}
		left.addAll(last.keySet());
		order = last.keySet().longStream().boxed().sorted(Comparator.comparingInt(k -> last.get((long) k))).mapToLong(Long::longValue).toArray();
		Vec3 p = bot.player().position();
		// In ticks: the way there, then whichever takes longer, walking or placing.
		cost = Math.hypot(p.x - xs[0], p.z - zs[0]) / 0.25 + Math.max(order.length, n * STEP / 0.2) + 8 * turns.size() + 20 * (cells.size() - order.length);
	}

	/** The top of the block below that cell can be clicked from there. */
	private static boolean reaches(double range, double px, double pz, int x, int z) {
		double dx = Mth.clamp(px, x + 0.2, x + 0.8) - px, dz = Mth.clamp(pz, z + 0.2, z + 0.8) - pz;
		return dx * dx + dz * dz + EYES * EYES <= range * range;
	}

	private static boolean inWay(double px, double pz, int x, int z) {
		return Math.abs(px - x - 0.5) < 0.85 && Math.abs(pz - z - 0.5) < 0.85;
	}

	/** The best way over the nearest big flat area among these cells, or null. */
	static Paver plan(Bot bot, LongArrayList cells) {
		if (cells == null || cells.size() < LEAST) return null;
		TreeMap<Integer, LongOpenHashSet> levels = new TreeMap<>();
		for (int i = 0; i < cells.size(); i++) {
			long k = cells.getLong(i);
			if (bot.paves(k)) levels.computeIfAbsent(BlockPos.getY(k), a -> new LongOpenHashSet()).add(k);
		}
		for (var e : levels.entrySet()) {
			Paver best = null;
			LongOpenHashSet rest = e.getValue();
			while (rest.size() >= LEAST) {
				LongOpenHashSet area = connected(rest);
				if (area.size() < LEAST) continue;
				Paver p = best(bot, e.getKey(), area);
				if (p != null && (best == null || p.cost / p.order.length < best.cost / best.order.length)) best = p;
			}
			if (best != null) return best;
		}
		return null;
	}

	/** Takes one connected area out of these cells. */
	private static LongOpenHashSet connected(LongOpenHashSet rest) {
		LongOpenHashSet area = new LongOpenHashSet();
		LongArrayFIFOQueue open = new LongArrayFIFOQueue();
		LongIterator it = rest.iterator();
		long first = it.nextLong();
		it.remove();
		open.enqueue(first);
		while (!open.isEmpty()) {
			long k = open.dequeueLong();
			area.add(k);
			for (Direction d : Direction.Plane.HORIZONTAL) {
				long n = BlockPos.offset(k, d);
				if (rest.remove(n)) open.enqueue(n);
			}
		}
		return area;
	}

	private static Paver best(Bot bot, int y, LongOpenHashSet area) {
		Paver best = null;
		for (int way = 0; way < 16; way++) {
			Turns.breathe();
			List<BlockPos> route = route(bot, y, area, (way & 1) != 0, (way & 2) != 0, (way & 4) != 0, (way & 8) != 0);
			if (route == null) continue;
			Paver p = new Paver(bot, y, area, route);
			if (best == null || p.cost < best.cost) best = p;
		}
		// Anything narrow, like the top of a wall.
		if ((best == null || best.cost > area.size() * 1.7 + 30) && area.size() <= 500) {
			LongOpenHashSet floor = new LongOpenHashSet();
			for (long k : area) {
				for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
					BlockPos p = new BlockPos(BlockPos.getX(k) + dx, y, BlockPos.getZ(k) + dz);
					if (!floor.contains(p.asLong()) && bot.levelFloor(p, y)) floor.add(p.asLong());
				}
			}
			BlockPos me = bot.player().blockPosition();
			long[] by = floor.longStream().boxed().sorted(Comparator.comparingDouble(k -> me.distSqr(BlockPos.of(k)))).mapToLong(Long::longValue).toArray();
			for (int i = 0; i < Math.min(by.length, 16); i++) {
				List<BlockPos> route = along(bot, area, floor, by[i * by.length / Math.min(by.length, 16)]);
				Paver p = new Paver(bot, y, area, route);
				if (best == null || p.cost < best.cost) best = p;
			}
		}
		return best == null || best.cost > area.size() * 4 + 30 ? null : best;
	}

	/** Corners of a way over this floor that always goes on to where the nearest missing cell comes into reach. */
	private static List<BlockPos> along(Bot bot, LongOpenHashSet area, LongOpenHashSet floor, long start) {
		LongOpenHashSet missing = new LongOpenHashSet(area);
		List<BlockPos> corners = new ArrayList<>(List.of(BlockPos.of(start)));
		Direction going = null;
		for (long now = start; ; ) {
			Turns.breathe();
			reach(bot, now, missing, true);
			if (missing.isEmpty()) return corners;
			Long2LongOpenHashMap from = new Long2LongOpenHashMap();
			LongArrayFIFOQueue open = new LongArrayFIFOQueue();
			from.put(now, now);
			open.enqueue(now);
			long found = Long.MIN_VALUE;
			while (!open.isEmpty() && found == Long.MIN_VALUE) {
				long k = open.dequeueLong();
				if (reach(bot, k, missing, false)) found = k;
				for (Direction d : Direction.Plane.HORIZONTAL) {
					long n = BlockPos.offset(k, d);
					if (floor.contains(n) && !from.containsKey(n)) {
						from.put(n, k);
						open.enqueue(n);
					}
				}
			}
			if (found == Long.MIN_VALUE) return corners;
			LongArrayList way = new LongArrayList();
			for (long k = found; k != now; k = from.get(k)) way.add(k);
			for (int i = way.size() - 1; i >= 0; i--) {
				BlockPos was = corners.getLast(), to = BlockPos.of(way.getLong(i));
				Direction d = Direction.getApproximateNearest(to.getX() - BlockPos.getX(now), 0, to.getZ() - BlockPos.getZ(now));
				if (d == going && corners.size() > 1) corners.removeLast();
				corners.add(to);
				going = d;
				now = to.asLong();
			}
		}
	}

	/** Whether any of these cells can be placed from the middle of that one, or takes out all that can. */
	private static boolean reach(Bot bot, long from, LongOpenHashSet cells, boolean take) {
		int x = BlockPos.getX(from), y = BlockPos.getY(from), z = BlockPos.getZ(from), r = Mth.ceil(bot.range());
		for (int i = x - r; i <= x + r; i++) {
			for (int j = z - r; j <= z + r; j++) {
				long k = BlockPos.asLong(i, y, j);
				if (!cells.contains(k) || !reaches(bot.range() - 2 * SLACK, x + 0.5, z + 0.5, i, j)) continue;
				if (!take) return true;
				cells.remove(k);
			}
		}
		return false;
	}

	/** Corners of a way up and down the lanes, or null when something stands in it. */
	private static List<BlockPos> route(Bot bot, int y, LongOpenHashSet area, boolean alongZ, boolean fromFar, boolean fromEnd, boolean crossLate) {
		int c0 = Integer.MAX_VALUE, c1 = Integer.MIN_VALUE;
		for (long k : area) {
			int c = alongZ ? BlockPos.getX(k) : BlockPos.getZ(k);
			c0 = Math.min(c0, c);
			c1 = Math.max(c1, c);
		}
		int wide = c1 - c0 + 1, lanes = Mth.positiveCeilDiv(wide, WIDEST);
		int[] from = new int[lanes], to = new int[lanes];
		java.util.Arrays.fill(from, Integer.MAX_VALUE);
		java.util.Arrays.fill(to, Integer.MIN_VALUE);
		for (long k : area) {
			int c = alongZ ? BlockPos.getX(k) : BlockPos.getZ(k), a = alongZ ? BlockPos.getZ(k) : BlockPos.getX(k);
			int lane = (c - c0) * lanes / wide;
			from[lane] = Math.min(from[lane], a);
			to[lane] = Math.max(to[lane], a);
		}
		List<BlockPos> corners = new ArrayList<>();
		boolean back = fromEnd;
		for (int i = 0; i < lanes; i++) {
			int lane = fromFar ? lanes - 1 - i : i;
			int lo = c0 + Mth.positiveCeilDiv(lane * wide, lanes), hi = c0 + Mth.positiveCeilDiv((lane + 1) * wide, lanes) - 1;
			int middle = (lo + hi) / 2, half = Math.max(middle - lo, hi - middle);
			// The arm reaches over the ends of the lane too. Not to the last bit, the corners must still be easy to click.
			int in = 0;
			double range = bot.range() - 2 * SLACK, side = Math.max(0, half - 0.3);
			while (in < 3 && side * side + (in + 0.7) * (in + 0.7) + EYES * EYES <= range * range) in++;
			int a0 = from[lane] + in, a1 = to[lane] - in;
			if (a0 > a1) a0 = a1 = (from[lane] + to[lane]) / 2;
			int start = back ? a1 : a0, end = back ? a0 : a1;
			if (!corners.isEmpty()) {
				BlockPos was = corners.getLast();
				int a = alongZ ? was.getZ() : was.getX();
				int c = alongZ ? was.getX() : was.getZ();
				corners.add(cell(alongZ, crossLate ? start : a, crossLate ? c : middle, y));
			}
			corners.add(cell(alongZ, start, middle, y));
			corners.add(cell(alongZ, end, middle, y));
			back = !back;
		}
		BlockPos was = corners.getFirst();
		for (BlockPos c : corners) {
			for (BlockPos p : BlockPos.betweenClosed(was, c)) if (!bot.levelFloor(p, y)) return null;
			was = c;
		}
		return corners;
	}

	private static BlockPos cell(boolean alongZ, int along, int across, int y) {
		return alongZ ? new BlockPos(across, y, along) : new BlockPos(along, y, across);
	}

	/** A block here would stand in the way of the rest of the route. */
	boolean needs(BlockPos p) {
		return (p.getY() == y || p.getY() == y + 1) && free.get(BlockPos.asLong(p.getX(), y, p.getZ())) > at;
	}

	int size() {
		return left.size();
	}

	java.util.Set<Item> items() {
		java.util.Set<Item> all = new java.util.HashSet<>();
		for (long k : left) {
			Bot.Work w = bot.workAt(k);
			if (w != null && w.item() != null) all.add(w.item());
		}
		return all;
	}

	private double away(int i) {
		Vec3 p = bot.player().position();
		return Math.hypot(p.x - xs[i], p.z - zs[i]);
	}

	/** One tick of walking and placing. False when it is finished or cannot go on, and the usual way takes over. */
	boolean tick() {
		var player = bot.player();
		while (at < ends[at] && away(at + 1) <= away(at)) at++;
		if (at == ends[at] && at + 1 < xs.length && away(at) < 0.2) at++;
		while (head < order.length && (!left.contains(order[head]) || last.get(order[head]) < at - 1)) left.remove(order[head++]);
		if (head == order.length) return false;
		if (player.onGround() && (Math.abs(player.getY() - y) > 0.1 || away(at) > 0.75)) {
			// Back from a trip to the box, or not there yet.
			BlockPos to = BlockPos.containing(xs[at], y, zs[at]);
			return ++returns < 200 && bot.walkTo(to);
		}
		if (left.size() == leftBefore && at == atBefore) {
			if (++idle > 10) {
				// Whatever is due here cannot be clicked. The usual way finds another spot for it.
				if (at == xs.length - 1 || ++stuck > 5) return false;
				left.remove(order[head]);
				idle = 0;
			}
		} else {
			idle = 0;
			leftBefore = left.size();
			atBefore = at;
		}

		record Pick(Bot.Work work, double score) {}
		List<Pick> picks = new ArrayList<>();
		Vec3 eye = player.getEyePosition();
		Item held = player.getMainHandItem().getItem();
		int r = Mth.ceil(bot.range()), cx = Mth.floor(eye.x), cz = Mth.floor(eye.z);
		for (int x = cx - r; x <= cx + r; x++) {
			for (int z = cz - r; z <= cz + r; z++) {
				long k = BlockPos.asLong(x, y, z);
				if (!left.contains(k)) continue;
				Bot.Work w = bot.workAt(k);
				if (w == null) {
					left.remove(k);
					continue;
				}
				int until = last.get(k);
				if (until > at + DUE) continue;
				if (free.get(k) > at || bot.hushed(k) || !bot.inReach(w)) {
					// It will not get any better.
					if (until < at) left.remove(k);
					continue;
				}
				picks.add(new Pick(w, until + (w.item() == held ? 0 : 3) + (bot.cheapToGet(w) ? 0 : 10000) + bot.turnTo(eye, w.pos()) - 0.1 * eye.distanceTo(Vec3.atCenterOf(w.pos())) - (k == aimingAt ? 1000 : 0)));
			}
		}
		picks.sort(Comparator.comparingDouble(Pick::score));

		while (head < order.length && !left.contains(order[head])) head++;
		int limit = Math.min(head < order.length ? last.get(order[head]) : ends[at], ends[at]);
		int lead = Mth.clamp(Math.min(limit - at, PLENTY - picks.size()), 0, 8);
		bot.steerTo(new Vec3(xs[at + lead], y, zs[at + lead]), lead > 6 && ends[at] - at > 12);

		// Only what the body stands on is left. That goes in with a jump.
		if (at == xs.length - 1 && picks.isEmpty() && left.longStream().allMatch(k -> free.get(k) > at)) return false;
		aimingAt = Long.MIN_VALUE;
		if (bot.resting()) return true;
		int tries = 0;
		for (Pick p : picks) {
			if (bot.place(p.work)) {
				if (bot.isAiming()) aimingAt = p.work.pos().asLong();
				return true;
			}
			if (++tries >= 4) break;
		}
		return true;
	}
}
