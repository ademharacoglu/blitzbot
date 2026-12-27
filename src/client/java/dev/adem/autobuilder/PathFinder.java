package dev.adem.autobuilder;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.PriorityQueue;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BasePressurePlateBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * A* over the cells a player can stand in. Besides walking and jumping it can bridge, pillar up, dig down its own
 * scaffolding and, as a last resort, break through a wall. It never plans a fall over three blocks or a step into a hazard.
 */
public class PathFinder {
	public enum Move { START, WALK, JUMP, DROP, BRIDGE, PILLAR, DIG_DOWN, LEAP }

	/** One step: end standing in {@code cell} after breaking {@code breaks} and placing scaffolding at {@code place}. */
	public record Step(BlockPos cell, Move move, BlockPos place, List<BlockPos> breaks) {}

	public interface World {
		boolean isScaffold(BlockPos pos);
		boolean hopperBelow(BlockPos pos);

		/** The schematic has a block here. */
		boolean isTarget(BlockPos pos);

		/** The schematic's block is here already. Some of them, like glow lichen, give way to any other block. */
		boolean isBuilt(BlockPos pos);

		/** Scaffolding here would have to be swapped for a schematic block later. */
		boolean isInTheWay(BlockPos pos);

		/** A finished block that may be dug through to get down again. It is put back afterwards. */
		boolean mayDigThrough(BlockPos pos);

		/** What breaking a finished block costs in steps walked, on top of the time to mine it. */
		double finishedCost();

		boolean canAirPlace();

		default boolean cleaning() { return false; }

		/** Digging down to a new room: solid ground is as good as air, only slower. */
		default boolean tunnels() {
			return false;
		}

		boolean mayBreak(BlockPos pos, BlockState state);
	}

	private static final class Node {
		final BlockPos cell;
		Node parent;
		Move move;
		BlockPos place;
		List<BlockPos> breaks = List.of();
		double g = Double.MAX_VALUE;
		int placed;
		boolean closed;
		double danger = -1;

		Node(BlockPos cell) {
			this.cell = cell;
		}
	}

	/** Queue entries are immutable, so a node that gets cheaper is simply queued again. */
	private record Entry(Node node, double f) implements Comparable<Entry> {
		@Override
		public int compareTo(Entry o) {
			return Double.compare(f, o.f);
		}
	}

	/** The world during one search. Every cell is looked at dozens of times, so states are remembered. */
	private static final class View implements net.minecraft.world.level.BlockGetter {
		private final Level level;
		private final Long2ObjectOpenHashMap<BlockState> seen = new Long2ObjectOpenHashMap<>();

		View(Level level, BlockPos gone) {
			this.level = level;
			if (gone != null) seen.put(gone.asLong(), Blocks.AIR.defaultBlockState());
		}

		@Override
		public BlockState getBlockState(BlockPos pos) {
			long k = pos.asLong();
			BlockState s = seen.get(k);
			if (s == null) seen.put(k, s = level.getBlockState(pos));
			return s;
		}

		@Override
		public net.minecraft.world.level.material.FluidState getFluidState(BlockPos pos) {
			return getBlockState(pos).getFluidState();
		}

		@Override
		public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(BlockPos pos) {
			return level.getBlockEntity(pos);
		}

		@Override
		public int getHeight() {
			return level.getHeight();
		}

		@Override
		public int getMinY() {
			return level.getMinY();
		}
	}

	private double stand(BlockPos cell) {
		return heights.computeIfAbsent(cell.asLong(), k -> standHeight(level, cell));
	}

	/** Deepest step down. More than three costs health. */
	private static final int MAX_DROP = 3;
	/** The deepest step off an edge. More than MAX_DROP hurts. */
	int fall = MAX_DROP;
	private final Level real;
	private final View level;
	private final it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap heights = new it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap();
	private final World world;
	private final int scaffolds;
	private final double placeCost;
	private final Long2ObjectOpenHashMap<Node> nodes = new Long2ObjectOpenHashMap<>();
	private final PriorityQueue<Entry> open = new PriorityQueue<>();
	private BlockPos aim;
	private double aimRange;
	/** Higher finds long climbs with fewer cells looked at, but not always the cheapest way. */
	double eager = 1.2;
	boolean vertical;
	/** The last search ended at its limit, not because there is no way. */
	boolean gaveUp;

	/** {@code gone} is a block to imagine away, or null. */
	public PathFinder(Level level, World world, int scaffolds, double placeCost, BlockPos gone) {
		this.real = level;
		this.level = new View(level, gone);
		this.world = world;
		this.scaffolds = scaffolds;
		this.placeCost = placeCost;
	}

	/** Imagines a full block there. */
	PathFinder with(BlockPos put) {
		level.seen.put(put.asLong(), Blocks.STONE.defaultBlockState());
		return this;
	}

	private List<Step> beside(java.util.function.Supplier<List<Step>> search) {
		return Turns.beside(search, () -> {
			nodes.clear();
			open.clear();
			heights.clear();
		});
	}

	/** Cheapest path to any cell accepted by {@code goal}, or null. {@code aim} only guides the search. */
	public List<Step> find(BlockPos start, BlockPos aim, double aimRange, Predicate<BlockPos> goal, int limit) {
		return beside(() -> search(start, aim, aimRange, goal, limit));
	}

	private List<Step> search(BlockPos start, BlockPos aim, double aimRange, Predicate<BlockPos> goal, int limit) {
		this.aim = aim;
		this.aimRange = aimRange;
		Node first = new Node(start);
		first.g = 0;
		first.move = Move.START;
		nodes.put(start.asLong(), first);
		open.add(new Entry(first, estimate(start)));
		int visited = 0;
		while (!open.isEmpty() && visited < limit) {
			Turns.breathe();
			Node n = open.poll().node;
			if (n.closed) continue;
			n.closed = true;
			visited++;
			if (goal.test(n.cell)) return trace(n);
			expand(n);
		}
		gaveUp = !open.isEmpty();
		return null;
	}

	/**
	 * Path to the cell where the most gets done for the time it takes, or null. Looks a little further than the first
	 * cell that is any good. {@code gain} is the ticks' worth of work a cell offers, 0 for none.
	 */
	public List<Step> findBest(BlockPos start, BlockPos aim, double aimRange, java.util.function.ToDoubleFunction<BlockPos> gain, int limit) {
		return beside(() -> searchBest(start, aim, aimRange, gain, limit));
	}

	private List<Step> searchBest(BlockPos start, BlockPos aim, double aimRange, java.util.function.ToDoubleFunction<BlockPos> gain, int limit) {
		this.aim = aim;
		this.aimRange = aimRange;
		Node first = new Node(start);
		first.g = 0;
		first.move = Move.START;
		nodes.put(start.asLong(), first);
		open.add(new Entry(first, estimate(start)));
		Node best = null;
		double bestRate = 0, until = Double.MAX_VALUE;
		int visited = 0, good = 0;
		while (!open.isEmpty() && visited < limit && good < 40) {
			Turns.breathe();
			Node n = open.poll().node;
			if (n.closed) continue;
			if (n.g > until) break;
			n.closed = true;
			visited++;
			double w = gain.applyAsDouble(n.cell);
			if (w > 0) {
				if (good++ == 0) until = n.g + 2;
				double rate = w / (n.g * 4 + 6 + w);
				if (rate > bestRate) {
					bestRate = rate;
					best = n;
				}
			}
			expand(n);
		}
		if (best != null) return trace(best);
		gaveUp = !open.isEmpty();
		return null;
	}

	private static List<Step> trace(Node n) {
		List<Step> out = new ArrayList<>();
		for (; n.parent != null; n = n.parent) out.add(new Step(n.cell, n.move, n.place, n.breaks));
		Collections.reverse(out);
		return out;
	}

	private double estimate(BlockPos p) {
		double climb = Math.max(0, aim.getY() - p.getY() - aimRange - 1);
		return Math.max(0, Math.sqrt(p.distSqr(aim)) - aimRange) * eager
			+ (vertical && scaffolds > 0 ? climb * placeCost : 0);
	}

	private void add(Node from, BlockPos cell, Move move, BlockPos place, List<BlockPos> breaks, double cost) {
		// Honey cuts jump height below the rise needed to mount a block or pillar.
		if ((move == Move.JUMP || move == Move.LEAP || move == Move.PILLAR)
				&& level.getBlockState(from.cell.below()).is(Blocks.HONEY_BLOCK)) return;
		int placed = from.placed + (place == null ? 0 : 1);
		if (placed > scaffolds || cell.getY() <= level.getMinY() || cell.getY() + 2 >= level.getMaxY()) return;
		Node n = nodes.computeIfAbsent(cell.asLong(), k -> new Node(cell));
		if (n.closed) return;
		// A block of the schematic itself is no extra work.
		if (place != null) cost += world.isInTheWay(place) ? placeCost + 6 : world.isTarget(place) ? Math.min(2, placeCost) : placeCost;
		for (BlockPos b : breaks) cost += breakCost(b);
		double g = from.g + cost;
		if (g >= n.g) return;
		if (n.danger < 0) n.danger = danger(level, cell);
		g += n.danger;
		if (g >= n.g) return;
		n.g = g;
		n.parent = from;
		n.move = move;
		n.place = place;
		n.breaks = breaks;
		n.placed = placed;
		open.add(new Entry(n, g + estimate(cell)));
	}

	private double breakCost(BlockPos pos) {
		if (world.isScaffold(pos)) return 4;
		if (world.tunnels() && !world.isTarget(pos)) return 2 + level.getBlockState(pos).getDestroySpeed(level, pos) * 0.3;
		return (world.isTarget(pos) ? world.finishedCost() : 15) + level.getBlockState(pos).getDestroySpeed(level, pos) * 8;
	}

	private void expand(Node n) {
		BlockPos c = n.cell;
		boolean onNewScaffold = n.move == Move.BRIDGE || n.move == Move.PILLAR;
		double height = onNewScaffold ? c.getY() : stand(c);
		if (Double.isNaN(height)) height = c.getY();
		boolean flat = height - c.getY() < 0.05;
		// A chest is a little lower and narrower than a full block, so the reach over its edge is too short to build from.
		// A repeater, a carpet or a slab lies on a full block, and that one is in sight from the edge.
		double rise = height - c.getY();
		boolean full = rise > -0.07 && (rise < 0.05 || rise < 0.6 && isFloor(c.below()));
		boolean hung = rise > 0.4 && rise < 0.6 && !full && isPassable(level, c.above(2));

		for (Direction d : Direction.Plane.HORIZONTAL) {
			BlockPos side = c.relative(d);
			List<BlockPos> breaks = clear(side, side.above());
			if (breaks != null) {
				double h = stand(side);
				if (!Double.isNaN(h) && breaks.isEmpty()) {
					// On a bed or slab the head is higher than two blocks, so a low doorway beside it is too low.
					if (Math.max(h, height) > c.getY() + 0.2 && !(isPassable(level, c.above(2)) && isPassable(level, side.above(2)))) continue;
					if (h - height <= 0.6) add(n, side, Move.WALK, null, breaks, 1);
					else if (h - height <= 1.2 && isPassable(level, c.above(2))) add(n, side, Move.JUMP, null, breaks, 2);
				} else if (isFloor(side.below())) {
					add(n, side, Move.WALK, null, breaks, 1);
				} else {
					if (breaks.isEmpty()) {
						addDrop(n, side, height);
						if (flat && full && !onNewScaffold) addLeap(n, d);
						// From a slab in the air: a block against its side, half a step up.
						if (hung && canHoldScaffold(side) && isPassable(level, side.above(2))) add(n, side.above(), Move.BRIDGE, side, breaks, 2);
					}
					if (full && canHoldScaffold(side.below())) {
						add(n, side, Move.BRIDGE, side.below(), breaks, 1);
						// Stairs down along a wall: the block one lower, held by whatever is beside or below it.
						BlockPos low = side.below(2);
						if (isPassable(level, side.below()) && canHoldScaffold(low) && hasHold(low)) add(n, side.below(), Move.BRIDGE, low, breaks, 2);
					}
				}
			}
			// Stairs down through solid ground.
			if (world.tunnels() && flat && isFloor(side.below(2))) {
				List<BlockPos> stairs = clear(side.below(), side, side.above());
				if (stairs != null && !stairs.isEmpty()) add(n, side.below(), Move.DROP, null, stairs, 2);
			}
			// Step up one block.
			BlockPos up = side.above();
			double uh = stand(up);
			if (!Double.isNaN(uh) ? uh - height <= 1.2 : isFloor(side) && flat) {
				List<BlockPos> upBreaks = clear(up, up.above(), c.above(2));
				if (upBreaks != null) add(n, up, Move.JUMP, null, upBreaks, 2);
			}
		}

		for (int dx = -1; dx <= 1; dx += 2) {
			for (int dz = -1; dz <= 1; dz += 2) {
				BlockPos to = c.offset(dx, 0, dz), a = c.offset(dx, 0, 0), b = c.offset(0, 0, dz);
				double h = stand(to);
				if (Double.isNaN(h) || Math.abs(h - height) > 0.1) continue;
				// Cut a corner only when both sides are open and have ground, so there is no ledge or lava beside the line.
				if (isOpenGround(to) && isOpenGround(a) && isOpenGround(b)) add(n, to, Move.WALK, null, List.of(), 1.41);
			}
		}

		// Swimming does not lift the feet a full block out of the water.
		if (flat && canHoldScaffold(c) && level.getFluidState(c).getOwnHeight() < 0.4) {
			List<BlockPos> breaks = clear(c.above(2));
			if (breaks != null) add(n, c.above(), Move.PILLAR, c, breaks, 2.5);
		}

		if (!onNewScaffold && rise > 0.05 && world.mayDigThrough(c) && world.mayBreak(c, level.getBlockState(c))) {
			// Down through the slab it stands on, and through the pillar under it.
			boolean pillar = world.isScaffold(c.below());
			if (pillar && isFloor(c.below(2))) add(n, c.below(), Move.DIG_DOWN, null, List.of(c, c.below()), 3);
			for (int drop = 1; !pillar && drop <= MAX_DROP && isPassable(level, c.below(drop)); drop++) {
				if (Double.isNaN(stand(c.below(drop)))) continue;
				add(n, c.below(drop), Move.DIG_DOWN, null, List.of(c), 1.5 + drop);
				break;
			}
		}
		if (!onNewScaffold && (world.isScaffold(c.below()) || world.mayDigThrough(c.below())) && world.mayBreak(c.below(), level.getBlockState(c.below()))) {
			for (int drop = 1; drop <= MAX_DROP; drop++) {
				BlockPos land = c.below(drop);
				if (drop == 1 ? isFloor(land.below()) : !Double.isNaN(stand(land))) {
					add(n, land, Move.DIG_DOWN, null, List.of(c.below()), 1.5 + drop);
					break;
				}
				if (drop > 1 && !isPassable(level, land)) break;
			}
		}
	}

	/** Over a gap of one block, where a miss would only be a short drop. */
	private void addLeap(Node n, Direction d) {
		// Sneaking over magma leaves no speed for it.
		if (level.getBlockState(n.cell.below()).is(Blocks.MAGMA_BLOCK)) return;
		BlockPos c = n.cell, gap = c.relative(d), to = c.relative(d, 2);
		if (!(Math.abs(stand(to) - c.getY()) < 0.05) || !isOpenGround(to)) return;
		if (!isPassable(level, c.above(2)) || !isPassable(level, gap.above(2)) || !isPassable(level, to.above(2))) return;
		for (int drop = 1; drop <= MAX_DROP; drop++) {
			if (!Double.isNaN(stand(gap.below(drop)))) {
				if (danger(level, gap.below(drop)) == 0) add(n, to, Move.LEAP, null, List.of(), 2.4);
				return;
			}
			if (!isPassable(level, gap.below(drop))) return;
		}
	}

	private void addDrop(Node n, BlockPos side, double height) {
		for (int drop = 1; drop <= fall; drop++) {
			BlockPos land = side.below(drop);
			double h = stand(land);
			if (!Double.isNaN(h)) {
				if (height - h <= fall + 0.1) add(n, land, Move.DROP, null, List.of(), (drop > MAX_DROP ? 20 : 1.5) + drop);
				return;
			}
			if (!isPassable(level, land)) return;
			// Nothing to land on: hang a block two below and step down onto it. This makes a safe staircase off a tower.
			if (drop == 2 && n.placed < scaffolds && canHoldScaffold(land.below())) {
				if (world.canAirPlace()) add(n, land, Move.DROP, land.below(), List.of(), 4);
				else if (world.cleaning() && Math.abs(height - n.cell.getY()) < 0.05 && hasHold(land.below()))
					add(n, land, Move.BRIDGE, land.below(), List.of(), 4);
			}
		}
	}

	private boolean isOpenGround(BlockPos p) {
		return isPassable(level, p) && isPassable(level, p.above()) && !Double.isNaN(stand(p));
	}

	/** Blocks to break so that all cells are open, or null when that is not possible. */
	private List<BlockPos> clear(BlockPos... cells) {
		List<BlockPos> out = new ArrayList<>(0);
		for (BlockPos p : cells) {
			if (isPassable(level, p)) continue;
			// A carpet or slab in the lowest cell is something to stand on.
			if (p == cells[0] && !Double.isNaN(stand(p))) continue;
			BlockState s = level.getBlockState(p);
			if (isHazard(s) || !s.getFluidState().isEmpty() || !world.mayBreak(p, s) || touchesFluid(p)) return null;
			// Sand above would drop into the way.
			if (level.getBlockState(p.above()).getBlock() instanceof FallingBlock) return null;
			out.add(p);
		}
		return out;
	}

	private boolean touchesFluid(BlockPos p) {
		for (Direction d : Direction.values()) if (d != Direction.DOWN && !level.getFluidState(p.relative(d)).isEmpty()) return true;
		return false;
	}

	private boolean hasHold(BlockPos p) {
		for (Direction d : Direction.values()) {
			if (d == Direction.UP) continue;
			// Chests and hoppers are not full blocks but can be clicked on while sneaking.
			BlockState s = level.getBlockState(p.relative(d));
			if (s.isCollisionShapeFullBlock(level, p.relative(d)) || s.hasBlockEntity()
					&& !s.canBeReplaced() && !s.getCollisionShape(level, p.relative(d)).isEmpty()) return true;
		}
		return false;
	}

	private boolean canHoldScaffold(BlockPos p) {
		return !world.hopperBelow(p)
			&& level.getBlockState(p).canBeReplaced() && !world.isBuilt(p) && real.getChunkSource().hasChunk(p.getX() >> 4, p.getZ() >> 4) && !level.isOutsideBuildHeight(p);
	}

	private boolean isFloor(BlockPos p) {
		BlockState s = level.getBlockState(p);
		return (!isHazard(s) || s.is(Blocks.MAGMA_BLOCK)) && top(s.getCollisionShape(level, p)) == 1.0;
	}

	/** Extra cost for cells beside lava, fire and the like, so a detour is preferred. */
	static double danger(net.minecraft.world.level.BlockGetter level, BlockPos cell) {
		double extra = 0;
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				for (int dy = -1; dy <= 2; dy++) {
					BlockState s = level.getBlockState(cell.offset(dx, dy, dz));
					if (s.isAir()) continue;
					if (s.getFluidState().is(FluidTags.LAVA)) extra += dy == -1 ? 3 : 15;
					else if (dy >= 0 && isHazard(s) && !s.is(Blocks.MAGMA_BLOCK)) extra += 4;
				}
			}
		}
		if (level.getBlockState(cell.below()).is(Blocks.MAGMA_BLOCK)) extra += 2;
		if (level.getBlockState(cell).getBlock() instanceof BasePressurePlateBlock) extra += 20;
		return extra;
	}

	/** Height of the ground under the middle of the cell when a player can stand there, else NaN. */
	public static double standHeight(net.minecraft.world.level.BlockGetter level, BlockPos cell) {
		BlockState in = level.getBlockState(cell);
		if (isHazard(in) || !in.getFluidState().isEmpty() || !isPassable(level, cell.above())) return Double.NaN;
		VoxelShape shape = in.getCollisionShape(level, cell);
		if (!shape.isEmpty()) {
			double t = shape.max(Direction.Axis.Y);
			if (t > 0.6 || top(shape) != t) return Double.NaN;
			return t > 0.2 && !isPassable(level, cell.above(2)) ? Double.NaN : cell.getY() + t;
		}
		BlockPos under = cell.below();
		BlockState below = level.getBlockState(under);
		// Magma does nothing to those who sneak over it.
		if (isHazard(below) && !below.is(Blocks.MAGMA_BLOCK)) return Double.NaN;
		double t = top(below.getCollisionShape(level, under));
		return t < 0.87 || t > 1.0 ? Double.NaN : under.getY() + t;
	}

	/** Highest surface well under the player's feet when standing in the middle, or 0. A post or wall torch does not count. */
	private static double top(VoxelShape shape) {
		if (shape.isEmpty()) return 0;
		double[] best = {0};
		shape.forAllBoxes((x0, y0, z0, x1, y1, z1) -> {
			boolean wideX = Math.min(x1, 0.8) - Math.max(x0, 0.2) >= 0.29, wideZ = Math.min(z1, 0.8) - Math.max(z0, 0.2) >= 0.29;
			if (wideX && wideZ) best[0] = Math.max(best[0], y1);
		});
		return best[0];
	}

	public static boolean isPassable(net.minecraft.world.level.BlockGetter level, BlockPos pos) {
		BlockState s = level.getBlockState(pos);
		if (s.isAir()) return true;
		return s.getFluidState().isEmpty() && !isHazard(s) && s.getCollisionShape(level, pos).isEmpty();
	}

	public static boolean isHazard(BlockState s) {
		if (s.isAir()) return false;
		Block b = s.getBlock();
		return s.getFluidState().is(FluidTags.LAVA) || s.is(BlockTags.FIRE) || s.is(BlockTags.CAMPFIRES) || b == Blocks.MAGMA_BLOCK || b == Blocks.CACTUS
			|| b == Blocks.SWEET_BERRY_BUSH || b == Blocks.WITHER_ROSE || b == Blocks.POWDER_SNOW || b == Blocks.COBWEB || b == Blocks.POINTED_DRIPSTONE
			|| b == Blocks.NETHER_PORTAL || b == Blocks.END_PORTAL || b == Blocks.LAVA_CAULDRON || b == Blocks.TRIPWIRE;
	}

	/** Drops another block than itself. */
	static boolean dropsOther(BlockState s) {
		return s.is(Blocks.STONE) || s.is(Blocks.DEEPSLATE) || s.is(Blocks.GRASS_BLOCK) || s.is(Blocks.PODZOL) || s.is(Blocks.MYCELIUM) || s.is(BlockTags.NYLIUM)
			|| s.is(Blocks.CLAY) || s.is(Blocks.MELON) || s.is(Blocks.GRAVEL) || s.is(Blocks.SNOW_BLOCK);
	}

	/** Glass and similar blocks drop nothing, so breaking them loses material. */
	public static boolean losesItself(BlockState s) {
		return s.is(Blocks.GLOWSTONE) || s.is(Blocks.SEA_LANTERN) || s.is(Blocks.BOOKSHELF) || s.is(Blocks.CHISELED_BOOKSHELF) || s.getSoundType() == SoundType.GLASS || s.is(BlockTags.ICE) || s.is(BlockTags.LEAVES);
	}
}
