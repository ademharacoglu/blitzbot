package dev.adem.autobuilder;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.TorchBlock;
import net.minecraft.world.level.block.VegetationBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Digs an open room for the build, deep down. It goes down on stairs, starts under the ceiling and takes out band after
 * band, three blocks high. Everything is cut into cubes of 3x3x3 and every cube into three slices of 3x3, so one swing of
 * a 3x3 pickaxe takes a whole slice and never a block too many. A normal pickaxe does the same slices block by block.
 */
final class Digger {
	/** Ten below the top of the deepslate. */
	static final int CEILING = -10;
	/** Bedrock begins at -60. */
	private static final int LOWEST = -58;
	/** Room to walk around the build and over it. */
	private static final int SIDE = 2, ABOVE = 3;

	private enum Stage { DOWN, CUBES, REST, WALLS, FLOOR, ITEMS }

	/** {@code from} is the direction it is dug in, or null for the first one. */
	private record Cube(BlockPos low, Direction from) {}

	private final Bot bot;
	private final Minecraft mc;
	private final boolean wide;
	private final BlockPos min, max;
	private final List<Cube> cubes = new ArrayList<>();
	private final int perBand;
	private Stage stage = Stage.DOWN;
	private int cube, slice, tries, fails;
	private BlockPos centre;
	private boolean swung, dumping;
	private long itemsUntil, tick;
	private final Map<BlockPos, Integer> attempts = new HashMap<>();

	private static int up3(int n) {
		return (n + 2) / 3 * 3;
	}

	private static int height(Plan p) {
		return up3(p.max.getY() - p.min.getY() + 1 + ABOVE);
	}

	/** Moves the plan down to where the room goes. The same place every time, so a build can go on later. */
	static boolean lower(Plan p) {
		if (p.max.getY() + ABOVE <= CEILING) return false;
		int floor = Math.max(LOWEST, CEILING - height(p) + 1);
		if (floor == p.min.getY()) return false;
		p.anchor = p.anchor.above(floor - p.min.getY());
		return true;
	}

	Digger(Bot bot, Minecraft mc, Plan plan, boolean wide) {
		this.bot = bot;
		this.mc = mc;
		this.wide = wide;
		int sx = plan.max.getX() - plan.min.getX() + 1 + 2 * SIDE, sz = plan.max.getZ() - plan.min.getZ() + 1 + 2 * SIDE;
		// Block by block the room needs to be no bigger than it is. The last cubes reach back into those before them.
		int wx = wide ? up3(sx) : sx, wz = wide ? up3(sz) : sz, nx = up3(sx) / 3, nz = up3(sz) / 3, ny = height(plan) / 3;
		min = plan.min.offset(-SIDE, 0, -SIDE);
		max = min.offset(wx - 1, ny * 3 - 1, wz - 1);
		perBand = nx * nz;
		for (int b = 0; b < ny; b++) {
			List<BlockPos> band = new ArrayList<>();
			for (int k = 0; k < nz; k++) for (int i = 0; i < nx; i++) band.add(min.offset(Math.min((k % 2 == 0 ? i : nx - 1 - i) * 3, wx - 3), (ny - 1 - b) * 3, Math.min(k * 3, wz - 3)));
			// The way back, so each band starts right under the end of the one above.
			if (b % 2 == 1) Collections.reverse(band);
			for (int i = 0; i < band.size(); i++) {
				BlockPos p = band.get(i);
				Direction from = b == 0 && i == 0 ? null : Direction.DOWN;
				if (i > 0) from = Direction.getApproximateNearest(p.getX() - band.get(i - 1).getX(), 0, p.getZ() - band.get(i - 1).getZ());
				cubes.add(new Cube(p, from));
			}
		}
	}

	String activity() {
		return stage == Stage.DOWN ? "Digging down to the room" : stage == Stage.ITEMS ? "Clearing up what was dug out" : "Digging the room, " + cube * 100 / cubes.size() + "%";
	}

	@Override
	public String toString() {
		return stage + " cube " + cube + "/" + cubes.size() + " slice " + slice + " tries " + tries + " room " + min.toShortString() + " to " + max.toShortString();
	}

	private Level level() {
		return mc.level;
	}

	boolean inRoom(BlockPos p, int more) {
		return p.getX() >= min.getX() - more && p.getX() <= max.getX() + more && p.getY() >= min.getY() - more && p.getY() <= max.getY() + more
			&& p.getZ() >= min.getZ() - more && p.getZ() <= max.getZ() + more;
	}

	/** A block of the schematic that is there already. */
	private boolean isBuilt(BlockPos p) {
		BlockState t = bot.targetAt(p);
		return t != null && !t.isAir() && States.sameBlock(level().getBlockState(p).getBlock(), t.getBlock());
	}

	/** Anything in the room but containers. On the way there only natural ground, never somebody's house. */
	boolean mayMine(BlockPos p, BlockState s) {
		if (s.getDestroySpeed(level(), p) < 0 || s.hasBlockEntity() && !s.is(Blocks.SPAWNER) || isBuilt(p)) return false;
		return inRoom(p, 0) || s.is(BlockTags.BASE_STONE_OVERWORLD) || s.is(BlockTags.DIRT) || s.is(BlockTags.SAND) || s.is(BlockTags.TERRACOTTA) || s.is(BlockTags.SNOW)
			|| s.is(BlockTags.LEAVES) || s.is(Blocks.GRASS_BLOCK) || s.is(Blocks.GRAVEL) || s.is(Blocks.CLAY) || s.is(Blocks.CALCITE) || s.is(Blocks.SMOOTH_BASALT)
			|| s.canBeReplaced() || s.getBlock() instanceof VegetationBlock && !(s.getBlock() instanceof CropBlock) || s.is(Blocks.DRIPSTONE_BLOCK) || s.is(Blocks.SANDSTONE) || s.is(Blocks.RED_SANDSTONE) || s.is(Blocks.MOSS_BLOCK) || s.is(Blocks.SCULK)
			|| BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath().endsWith("_ore");
	}

	private boolean isFluid(BlockPos p) {
		return !level().getFluidState(p).isEmpty();
	}

	private boolean toDig(BlockPos p) {
		BlockState s = level().getBlockState(p);
		return !s.isAir() && !(s.getBlock() instanceof LiquidBlock) && !(s.getBlock() instanceof TorchBlock) && !bot.failed.contains(p.asLong()) && mayMine(p, s);
	}

	/** The block to hit with the 3x3 pickaxe. */
	boolean isCentre(BlockPos p) {
		return p.equals(centre);
	}

	/** Breaking everything around this block as well does no damage. */
	boolean harmless(BlockPos p) {
		for (BlockPos n : BlockPos.betweenClosed(p.offset(-2, -2, -2), p.offset(2, 2, 2))) {
			if (isFluid(n)) return false;
			if (Math.max(Math.max(Math.abs(n.getX() - p.getX()), Math.abs(n.getY() - p.getY())), Math.abs(n.getZ() - p.getZ())) <= 1 && isBuilt(n)) return false;
		}
		return true;
	}

	/** One decision. Called when the player stands still with nothing else to do. */
	void tick(long now) {
		tick = now;
		if (centre != null) {
			// The other eight go when the server says so.
			centre = null;
			bot.waitTicks(4 + bot.roundTrip());
			return;
		}
		if (plugFluids() || stage != Stage.DOWN && plugHoles() || throwJunk()) return;
		switch (stage) {
			case DOWN -> goDown();
			case CUBES -> digCube();
			case REST -> digRest();
			case WALLS -> closeWalls();
			case FLOOR -> closeFloor();
			case ITEMS -> clearUp();
		}
	}

	boolean goingDown() {
		return stage == Stage.DOWN;
	}

	private void goDown() {
		BlockPos t = cubes.getFirst().low.offset(1, 0, 1), at = bot.feetCell();
		if (inRoom(at, 0)) {
			stage = Stage.CUBES;
			return;
		}
		int y = Math.max(t.getY(), at.getY() - 10);
		int leg = y - t.getY() < 4 ? t.getY() : y;
		boolean found = leg == t.getY() ? bot.tunnel(t, c -> c.equals(t))
			: bot.tunnel(new BlockPos(t.getX(), leg, t.getZ()), c -> c.getY() <= leg && Math.abs(c.getX() - t.getX()) + Math.abs(c.getZ() - t.getZ()) < 40);
		if (found) fails = 0;
		else if (++fails > 3) bot.halt(Bot.Status.PAUSED, "Paused: found no safe way down here. Start again from another spot");
		else bot.waitTicks(20);
	}

	private List<BlockPos> cells(Cube c, int n) {
		List<BlockPos> out = new ArrayList<>();
		for (BlockPos p : BlockPos.betweenClosed(c.low, c.low.offset(2, 2, 2))) {
			if (c.from != null) {
				Direction.Axis a = c.from.getAxis();
				if (p.get(a) - c.low.get(a) != (c.from.getAxisDirection() == Direction.AxisDirection.POSITIVE ? n : 2 - n)) continue;
			}
			if (toDig(p)) out.add(p.immutable());
		}
		return out;
	}

	private void nextSlice() {
		tries = 0;
		swung = false;
		if (cubes.get(cube).from != null && ++slice < 3) return;
		slice = 0;
		light();
		if (++cube % perBand == 0) stage = Stage.REST;
	}

	private void digCube() {
		Cube c = cubes.get(cube);
		List<BlockPos> cells = cells(c, slice);
		if (cells.isEmpty() || tries > 40) {
			nextSlice();
			return;
		}
		BlockPos middle = c.low.offset(1, 1, 1), stand;
		if (c.from == null) {
			stand = middle.below();
		} else if (c.from == Direction.DOWN) {
			// Down through the floor it stands on, but only onto something solid.
			middle = middle.above(1 - slice);
			boolean through = cells.contains(middle);
			stand = through ? middle.above() : middle;
			BlockState under = level().getBlockState(middle.below());
			if (through && (!under.isCollisionShapeFullBlock(level(), middle.below()) || PathFinder.isHazard(under))) {
				nextSlice();
				return;
			}
		} else {
			middle = middle.relative(c.from, slice - 1);
			stand = middle.below().relative(c.from, -2);
		}
		if (!bot.feetCell().equals(stand)) {
			// What cannot be reached now is left for the end of the band.
			BlockPos to = stand;
			tries += 10;
			if (!bot.walk(to, 0, p -> p.equals(to), 4000, 3)) nextSlice();
			return;
		}
		if (wide && c.from != null && !swung && cells.size() > 1 && cells.contains(middle) && bot.stock.hasArea() && harmless(middle)) {
			swung = true;
			centre = middle;
			dig(middle);
			return;
		}
		BlockPos best = c.from == Direction.DOWN && cells.contains(middle) ? middle : nearestSeen(cells);
		if (best == null) nextSlice();
		else dig(best);
	}

	private void dig(BlockPos p) {
		tries++;
		if (p.equals(bot.feetCell().below())) bot.expectFall();
		bot.mine(p);
	}

	private BlockPos nearestSeen(List<BlockPos> cells) {
		Vec3 eye = mc.player.getEyePosition();
		double range = mc.player.blockInteractionRange() - 0.3;
		BlockPos under = bot.feetCell().below();
		Vec3 view = mc.player.getViewVector(1);
		// What needs the least turning comes first.
		cells.sort(Comparator.comparingDouble(p -> -Vec3.atCenterOf(p).subtract(eye).normalize().dot(view)));
		for (BlockPos p : cells) {
			if (Bot.distance(eye, p) > range) continue;
			if (!p.equals(under) && Placer.sees(mc.player, eye, p)) return p;
		}
		return null;
	}

	/** Floor of the band that was dug last. */
	private int bandLow() {
		return min.getY() + (cubes.size() - cube) / perBand * 3;
	}

	/** What fell down, was out of reach or hidden behind lava. */
	private void digRest() {
		int low = bandLow();
		List<BlockPos> cells = new ArrayList<>(), wet = new ArrayList<>();
		for (BlockPos p : BlockPos.betweenClosed(min.getX(), low, min.getZ(), max.getX(), low + 2, max.getZ())) {
			if (toDig(p)) cells.add(p.immutable());
			else if (isFluid(p) && level().getBlockState(p).canBeReplaced() && attempts.getOrDefault(p, 0) < 3) wet.add(p.immutable());
		}
		if (cells.isEmpty() && wet.isEmpty()) {
			attempts.clear();
			stage = Stage.WALLS;
			return;
		}
		BlockPos seen = nearestSeen(cells);
		if (seen != null) {
			dig(seen);
			return;
		}
		cells.addAll(wet);
		Vec3 eye = mc.player.getEyePosition();
		BlockPos p = Collections.min(cells, Comparator.comparingDouble(q -> Vec3.atCenterOf(q).distanceToSqr(eye) + 400 * attempts.getOrDefault(q, 0)));
		int times = attempts.merge(p, 1, Integer::sum);
		boolean way = bot.walkToReach(p);
		if (isFluid(p) || times < 3 || way && times < 5) return;
		AutoBuilder.LOG.info("NODIG {} {} way {} from {}", p.toShortString(), level().getBlockState(p), way, bot.feetCell().toShortString());
		bot.failed.add(p.asLong());
	}

	/** Puts a block into the nearest lava or water that can be seen, sources first, before it gets any further. */
	private boolean plugFluids() {
		BlockPos at = bot.feetCell();
		Vec3 eye = mc.player.getEyePosition();
		List<BlockPos> wet = new ArrayList<>();
		for (BlockPos p : BlockPos.betweenClosed(at.offset(-4, -3, -4), at.offset(4, 6, 4))) {
			if (isFluid(p) && inRoom(p, 1) && level().getBlockState(p).canBeReplaced() && Vec3.atCenterOf(p).distanceTo(eye) <= 4.6) wet.add(p.immutable());
		}
		wet.sort(Comparator.comparingDouble(p -> Vec3.atCenterOf(p).distanceToSqr(eye) + (level().getFluidState(p).isSource() ? 0 : 100)));
		for (int i = 0; i < Math.min(6, wet.size()); i++) if (bot.plug(wet.get(i))) return true;
		return false;
	}

	/** Turns around and throws the stone back to where the work is done, before the inventory is full. */
	private boolean throwJunk() {
		if (stage == Stage.ITEMS || stage == Stage.DOWN || !dumping && bot.stock.freeSlots() > 3) return false;
		if (!bot.stock.hasJunk(bot.needed)) return dumping = false;
		Direction open = null;
		// Against a wall close by it would all be picked up again.
		int most = 3;
		for (Direction d : Direction.Plane.HORIZONTAL) {
			int n = 0;
			while (n < 8 && PathFinder.isPassable(level(), bot.feetCell().relative(d, n + 1)) && PathFinder.isPassable(level(), bot.feetCell().above().relative(d, n + 1))) n++;
			if (n > most) {
				most = n;
				open = d;
			}
		}
		if (open == null) return dumping = false;
		return dumping = throwTowards(open.toYRot());
	}

	/** One stack a tick once it looks that way. */
	private boolean throwTowards(float yaw) {
		bot.turnTo(yaw, 10);
		if (Math.abs(Mth.wrapDegrees(mc.player.getYRot() - yaw)) <= 12) bot.stock.dropJunk(bot.needed);
		return true;
	}

	/** Monsters spawn in the dark, so torches go down along the way when there are any. */
	private void light() {
		BlockPos p = bot.feetCell();
		if (level().getBrightness(LightLayer.BLOCK, p) > 3) return;
		for (Direction d : Direction.Plane.HORIZONTAL) {
			BlockState t = bot.targetAt(p.relative(d));
			if ((t == null || t.isAir()) && bot.placeTorch(p.relative(d))) return;
		}
	}

	/** What could not be dug, and bridges from digging. They go like scaffolding, or they would sit in the way of the build. */
	List<BlockPos> leftovers() {
		return BlockPos.betweenClosedStream(min, max).map(BlockPos::immutable).filter(p -> {
			BlockState s = level().getBlockState(p);
			return !s.canBeReplaced() && !(s.getBlock() instanceof TorchBlock) && !(s.getBlock() instanceof LiquidBlock) && mayMine(p, s);
		}).toList();
	}

	private long lightAgain;
	private final java.util.Set<BlockPos> lit = new java.util.HashSet<>();

	/** While the build goes up, torches follow into the dark spots of the room where monsters could spawn. */
	boolean lightRoom(long now) {
		if (now < lightAgain || bot.stock.loose(net.minecraft.world.item.Items.TORCH) == 0) return false;
		BlockPos at = bot.feetCell(), spot = null;
		for (BlockPos p : BlockPos.betweenClosed(min, max)) {
			if (spot != null && p.distManhattan(at) >= spot.distManhattan(at) || lit.contains(p) || !dark(p)) continue;
			spot = p.immutable();
		}
		if (spot == null) {
			lightAgain = now + 200;
			return false;
		}
		// Not where a block of the build goes, and beside it when it can be.
		BlockPos dark = spot;
		BlockPos to = BlockPos.betweenClosedStream(spot.offset(-3, -2, -3), spot.offset(3, 2, 3)).map(BlockPos::immutable).filter(p -> inRoom(p, 0) && level().getBlockState(p).isAir() && (bot.targetAt(p) == null || bot.targetAt(p).isAir())
			&& level().getBlockState(p.below()).isFaceSturdy(level(), p.below(), Direction.UP))
			.min(Comparator.comparingInt(p -> p.distManhattan(dark) + (bot.inPlan(p) ? 4 : 0))).orElse(null);
		if (to == null || bot.placeTorch(to)) {
			lit.add(dark);
			return to != null;
		}
		if (attempts.merge(dark, 1, Integer::sum) > 3 || !bot.walkToReach(to)) lit.add(dark);
		return true;
	}

	private boolean dark(BlockPos p) {
		BlockState under = level().getBlockState(p.below());
		return level().getBlockState(p).isAir() && level().getBrightness(LightLayer.BLOCK, p) == 0 && !level().getBlockState(p.above()).isCollisionShapeFullBlock(level(), p.above())
			&& under.isValidSpawn(level(), p.below(), net.minecraft.world.entity.EntityTypes.ZOMBIE);
	}

	/** Monsters walk in where the room cuts into a cave, and down the stairs behind the player. */
	private void closeWalls() {
		int low = bandLow();
		if (closeHoles(min.offset(-1, low - min.getY(), -1), new BlockPos(max.getX() + 1, low + (cube == perBand ? 3 : 2), max.getZ() + 1))) return;
		attempts.clear();
		stage = cube >= cubes.size() ? Stage.FLOOR : Stage.CUBES;
	}

	private boolean onSide(BlockPos p) {
		int out = 0;
		for (Direction.Axis a : Direction.Axis.values()) if (p.get(a) < min.get(a) || p.get(a) > max.get(a)) out++;
		return out == 1 && inRoom(p, 1);
	}

	/** Openings to a cave go shut as soon as they are in reach. */
	private boolean plugHoles() {
		BlockPos at = bot.feetCell();
		if (!inRoom(at, 0)) return false;
		for (BlockPos p : BlockPos.betweenClosed(at.offset(-4, 0, -4), at.offset(4, 4, 4))) {
			if (onSide(p) && level().getBlockState(p).canBeReplaced() && attempts.getOrDefault(p, 0) < 3 && Vec3.atCenterOf(p).distanceTo(mc.player.getEyePosition()) <= 4.4 && bot.plug(p.immutable())) return true;
		}
		return false;
	}

	/** Shuts the nearest hole in the room's outer side. False when there is none left. */
	private boolean closeHoles(BlockPos from, BlockPos to) {
		Vec3 eye = mc.player.getEyePosition();
		BlockPos best = null;
		for (BlockPos p : BlockPos.betweenClosed(from, to)) {
			if (!onSide(p) || !level().getBlockState(p).canBeReplaced() || attempts.getOrDefault(p, 0) >= 3) continue;
			// A wide opening closes from its rim inwards: in the middle there is nothing to click on yet.
			if (!java.util.Arrays.stream(Direction.values()).anyMatch(d -> !level().getBlockState(p.relative(d)).canBeReplaced())) continue;
			if (best == null || Vec3.atCenterOf(p).distanceToSqr(eye) < Vec3.atCenterOf(best).distanceToSqr(eye)) best = p.immutable();
		}
		if (best == null || bot.stock.scaffoldCount(bot.needed) == 0) return false;
		if (bot.plug(best)) return true;
		attempts.merge(best, 1, Integer::sum);
		BlockPos t = best;
		bot.walk(t, 3, c -> inRoom(c, 0) && !c.below().equals(t) && c.distManhattan(t) <= 3, 8000, 3);
		return true;
	}

	private void closeFloor() {
		if (!closeHoles(min.below(), new BlockPos(max.getX(), min.getY() - 1, max.getZ()))) {
			tries = 0;
			stage = Stage.ITEMS;
			itemsUntil = tick + 1500;
			bot.dump = min;
		}
	}

	/** Hoppers of the build would swallow what lies about. It goes into a corner, where nothing gets built. */
	private void clearUp() {
		// Far enough from the corner not to pick everything up again.
		BlockPos corner = min.offset(3, 0, 3);
		if (!dumping && bot.stock.freeSlots() > 2 && tick < itemsUntil && bot.collect()) return;
		if (bot.stock.hasJunk(bot.needed)) {
			if (!bot.feetCell().equals(corner) && tries++ < 20 && bot.walk(corner, 0, c -> c.equals(corner), 20000, 3)) return;
			dumping = throwTowards(135);
			return;
		}
		if (dumping) {
			dumping = false;
			tries = 0;
			return;
		}
		bot.digDone(bot.feetCell());
	}
}
