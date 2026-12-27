package dev.adem.autobuilder;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;

/**
 * Works out how rails bend before one is placed, the way the game's own RailState does it. A rail joins any neighbour with a
 * loose end, so parallel tracks only come out straight when they are laid in the right order.
 */
final class Rails {
	final Level level;
	private final Function<BlockPos, BlockState> plan;
	/** Shapes in the trial, over those in the world. */
	private final Map<BlockPos, RailShape> trial = new HashMap<>();

	Rails(Level level, Function<BlockPos, BlockState> plan) {
		this.level = level;
		this.plan = plan;
	}

	static boolean isRail(BlockState s) {
		return s != null && s.getBlock() instanceof BaseRailBlock;
	}

	private static RailShape shape(BlockState s) {
		return s.getValue(((BaseRailBlock) s.getBlock()).getShapeProperty());
	}

	/** Laid here now it comes out as planned, or will once the rails still missing are there, and bends no other. */
	boolean fits(BlockPos pos, BlockState want) {
		RailShape w = shape(want);
		boolean straight = w == RailShape.NORTH_SOUTH || w == RailShape.EAST_WEST;
		for (RailShape first : straight ? new RailShape[] {w} : new RailShape[] {RailShape.NORTH_SOUTH, RailShape.EAST_WEST}) {
			trial.clear();
			lay(pos, ((BaseRailBlock) want.getBlock()).isStraight(), first);
			for (BlockPos p : List.copyOf(trial.keySet())) if (bent(p, true)) return false;
		}
		return true;
	}

	/** It has the wrong shape, and what is still missing will not change that. */
	boolean isWrong(BlockPos pos) {
		trial.clear();
		return bent(pos, false);
	}

	private boolean bent(BlockPos pos, boolean fresh) {
		BlockState t = plan.apply(pos);
		if (!isRail(t)) return false;
		RailShape want = shape(t), now = at(pos);
		if (now == want) return false;
		// Bent before this trial already: not its fault.
		if (fresh && trial.size() > 1 && isRail(level.getBlockState(pos)) && shape(level.getBlockState(pos)) == now) return false;
		List<Direction> wanted = ends(want);
		for (Direction d : joined(pos)) if (!wanted.contains(d)) return true;
		for (Direction d : wanted) if (find(pos.relative(d)) == null && planned(pos.relative(d))) return false;
		return true;
	}

	private boolean planned(BlockPos p) {
		return isRail(plan.apply(p)) || isRail(plan.apply(p.above())) || isRail(plan.apply(p.below()));
	}

	private RailShape at(BlockPos p) {
		RailShape s = trial.get(p);
		if (s != null) return s;
		BlockState b = level.getBlockState(p);
		return isRail(b) ? shape(b) : null;
	}

	/** The rail there, or one step up or down. */
	private BlockPos find(BlockPos p) {
		return at(p) != null ? p : at(p.above()) != null ? p.above() : at(p.below()) != null ? p.below() : null;
	}

	/** For tracks that run side by side: the rail each one is laid after. Joined to that one, it does not turn to the other track. */
	private final Map<BlockPos, BlockPos> after = new HashMap<>();
	private final Set<BlockPos> sorted = new HashSet<>();

	/** The rail before it on its track lies already, or its track has no other beside it. */
	boolean isNext(BlockPos pos) {
		if (!sorted.contains(pos)) sort(pos.immutable());
		BlockPos p = after.get(pos);
		return p == null || isRail(level.getBlockState(p));
	}

	/** The rails this one leads to in the plan. */
	private List<BlockPos> links(BlockPos p) {
		List<BlockPos> out = new ArrayList<>();
		for (Direction d : ends(shape(plan.apply(p)))) {
			BlockPos n = p.relative(d);
			for (BlockPos q : List.of(n, n.above(), n.below())) {
				if (!isRail(plan.apply(q))) continue;
				if (ends(shape(plan.apply(q))).contains(d.getOpposite())) out.add(q);
				break;
			}
		}
		return out;
	}

	/** How many rails beside it belong to somewhere else. */
	private int strangers(BlockPos p) {
		List<BlockPos> own = links(p);
		int n = 0;
		for (Direction d : Direction.Plane.HORIZONTAL) for (int y = -1; y <= 1; y++) {
			BlockPos q = p.relative(d).above(y);
			if (isRail(plan.apply(q)) && !own.contains(q)) n++;
		}
		return n;
	}

	private void sort(BlockPos from) {
		List<BlockPos> track = new ArrayList<>(List.of(from));
		Set<BlockPos> seen = new HashSet<>(track);
		for (int i = 0; i < track.size(); i++) for (BlockPos q : links(track.get(i))) if (seen.add(q)) track.add(q);
		sorted.addAll(seen);
		boolean crowded = false, open = false;
		for (BlockPos p : track) {
			crowded |= strangers(p) > 0;
			open |= links(p).size() < 2;
		}
		if (!crowded) return;
		BlockPos start = null;
		for (BlockPos p : track) if ((!open || links(p).size() < 2) && (start == null || strangers(p) < strangers(start))) start = p;
		Set<BlockPos> done = new HashSet<>(Set.of(start));
		for (BlockPos p = start; p != null; ) {
			BlockPos next = null;
			for (BlockPos q : links(p)) if (next == null && !done.contains(q)) next = q;
			if (next != null) {
				done.add(next);
				after.put(next, p);
			}
			p = next;
		}
	}

	private static List<Direction> ends(RailShape s) {
		return switch (s) {
			case NORTH_SOUTH, ASCENDING_NORTH, ASCENDING_SOUTH -> List.of(Direction.NORTH, Direction.SOUTH);
			case EAST_WEST, ASCENDING_EAST, ASCENDING_WEST -> List.of(Direction.WEST, Direction.EAST);
			case SOUTH_EAST -> List.of(Direction.EAST, Direction.SOUTH);
			case SOUTH_WEST -> List.of(Direction.WEST, Direction.SOUTH);
			case NORTH_WEST -> List.of(Direction.WEST, Direction.NORTH);
			case NORTH_EAST -> List.of(Direction.EAST, Direction.NORTH);
		};
	}

	/** The sides on which this rail and the next both lead to each other. */
	private List<Direction> joined(BlockPos p) {
		List<Direction> out = new ArrayList<>();
		for (Direction d : ends(at(p))) {
			BlockPos n = find(p.relative(d));
			if (n != null && ends(at(n)).contains(d.getOpposite())) out.add(d);
		}
		return out;
	}

	/** The rail on that side has an end free for one here. */
	private boolean takes(BlockPos pos, Direction d) {
		BlockPos n = find(pos.relative(d));
		if (n == null) return false;
		List<Direction> j = joined(n);
		return j.contains(d.getOpposite()) || j.size() != 2;
	}

	private boolean rail(BlockPos p) {
		return at(p) != null;
	}

	private RailShape slope(BlockPos pos, RailShape s) {
		if (s == RailShape.NORTH_SOUTH) {
			if (rail(pos.south().above())) return RailShape.ASCENDING_SOUTH;
			if (rail(pos.north().above())) return RailShape.ASCENDING_NORTH;
		} else if (s == RailShape.EAST_WEST) {
			if (rail(pos.west().above())) return RailShape.ASCENDING_WEST;
			if (rail(pos.east().above())) return RailShape.ASCENDING_EAST;
		}
		return s;
	}

	private void lay(BlockPos pos, boolean straight, RailShape first) {
		boolean n = takes(pos, Direction.NORTH), s = takes(pos, Direction.SOUTH), w = takes(pos, Direction.WEST), e = takes(pos, Direction.EAST);
		boolean ns = n || s, we = w || e;
		RailShape shape = ns && !we ? RailShape.NORTH_SOUTH : we && !ns ? RailShape.EAST_WEST : null;
		if (shape == null && ns && we) {
			shape = first;
			if (!straight) {
				boolean both = n && s || w && e;
				// Three ways meet: power decides which bend it takes.
				boolean power = both && level.hasNeighborSignal(pos);
				if (power) shape = n && w ? RailShape.NORTH_WEST : n && e ? RailShape.NORTH_EAST : s && w ? RailShape.SOUTH_WEST : RailShape.SOUTH_EAST;
				else shape = s && e ? RailShape.SOUTH_EAST : s && w ? RailShape.SOUTH_WEST : n && e ? RailShape.NORTH_EAST : RailShape.NORTH_WEST;
			}
		}
		if (shape == null) shape = first;
		else shape = slope(pos, shape);
		trial.put(pos, shape);
		for (Direction d : ends(shape)) {
			BlockPos o = find(pos.relative(d));
			if (o == null) continue;
			List<Direction> j = joined(o);
			Direction back = d.getOpposite();
			if (!j.contains(back) && j.size() == 2) continue;
			trial.put(o, joinTo(o, j, back));
		}
	}

	private RailShape joinTo(BlockPos p, List<Direction> has, Direction more) {
		boolean n = has.contains(Direction.NORTH) || more == Direction.NORTH, s = has.contains(Direction.SOUTH) || more == Direction.SOUTH;
		boolean w = has.contains(Direction.WEST) || more == Direction.WEST, e = has.contains(Direction.EAST) || more == Direction.EAST;
		RailShape shape = w || e ? RailShape.EAST_WEST : RailShape.NORTH_SOUTH;
		BlockState b = level.getBlockState(p);
		if (!(isRail(b) && ((BaseRailBlock) b.getBlock()).isStraight())) {
			if (s && e && !n && !w) shape = RailShape.SOUTH_EAST;
			if (s && w && !n && !e) shape = RailShape.SOUTH_WEST;
			if (n && w && !s && !e) shape = RailShape.NORTH_WEST;
			if (n && e && !s && !w) shape = RailShape.NORTH_EAST;
		}
		return slope(p, shape);
	}
}
