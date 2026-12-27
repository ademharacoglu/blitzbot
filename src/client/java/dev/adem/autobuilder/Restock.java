package dev.adem.autobuilder;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.ShulkerBoxMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/** Sets a shulker box down, takes what is needed, and picks the box up again. */
final class Restock {
	private enum Stage { NONE, FIND, WALK, PLACE, OPEN, TAKE, SERVE, BREAK, PICK }

	private final Bot bot;
	private final Minecraft mc;
	private Stage stage = Stage.NONE;
	private Item item, boxType;
	private BlockPos box, supplyTarget, lastDrop;
	private int lastDrift;
	private int visits;
	int reuses;
	private boolean noRoom;
	/** Where a box could not be put down. */
	private final it.unimi.dsi.fastutil.longs.LongOpenHashSet bad = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
	private int ticks, tries, boxesBefore, clicks, unopened;
	/** Any dry place will do, nothing better is in reach. */
	private boolean anywhere;
	/** Still looking for a place within reach of the container to fill. */
	private boolean closer;

	Restock(Bot bot, Minecraft mc) {
		this.bot = bot;
		this.mc = mc;
	}

	boolean collectingBox(BlockPos p) {
		return (stage == Stage.BREAK || stage == Stage.PICK) && p.equals(box);
	}

	String activity() {
		return switch (stage) {
			case SERVE -> "Filling from nearby box";
			case BREAK, PICK -> "Retrieving shulker";
			case FIND, WALK, PLACE -> "Setting down shulker";
			default -> "Restocking";
		};
	}

	boolean active() {
		return stage != Stage.NONE;
	}

	@Override
	public String toString() {
		return stage + (item == null ? "" : " " + item);
	}

	private final it.unimi.dsi.fastutil.longs.LongOpenHashSet widened = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
	private BlockPos rim;
	private boolean seeksRim;

	void reset() {
		stage = Stage.NONE;
	}

	/** Gives up as long as no shulker box has been put down. */
	void cancel() {
		if (stage == Stage.FIND || stage == Stage.WALK || stage == Stage.PLACE && ticks == 0) reset();
	}

	void begin(Item wanted) {
		begin(wanted, null);
	}

	void begin(Item wanted, BlockPos near) {
		item = wanted;
		supplyTarget = near;
		noRoom = false;
		visits = 0;
		anywhere = false;
		closer = near != null;
		tries = unopened = 0;
		bad.clear();
		widened.clear();
		bot.clearPath();
		bot.recountNeeds();
		go(Stage.FIND);
	}

	private void go(Stage next) {
		stage = next;
		ticks = 0;
		if (next == Stage.PICK) {
			lastDrop = null;
			lastDrift = 0;
		}
	}

	private void fail(String why) {
		bot.halt(Bot.Status.PAUSED, why);
	}

	void tick() {
		ticks++;
		switch (stage) {
			case FIND -> {
				if (!mc.player.onGround()) return;
				if (closer && tries > 2) closer = false;
				if (spot(bot.feetCell()) != null && (!closer || bot.feetCell().distSqr(supplyTarget) <= 16)) {
					go(Stage.PLACE);
				} else if (closer) {
					if (bot.walk(supplyTarget, 4, c -> c.distSqr(supplyTarget) <= 16 && spot(c) != null, 1500, 4)) go(Stage.WALK);
					else closer = false;
				} else if (widen(bot.feetCell())) {
					go(Stage.WALK);
				} else if (bot.walkToRestock(c -> spot(c) != null || edge(c) != null)) {
					go(Stage.WALK);
				} else if (!anywhere) {
					// Better a place with an open side than none at all.
					anywhere = true;
					bad.clear();
				} else {
					fail("Paused: no safe place nearby to put a shulker box down");
				}
			}
			case WALK -> {
				if (bot.walking()) bot.follow();
				else if (++tries > 8) fail("Paused: could not reach a safe place for a shulker box");
				else go(Stage.FIND);
			}
			case PLACE -> {
				if (ticks == 1) {
					box = spot(bot.feetCell());
					boxesBefore = bot.stock.boxCount();
					if (box == null || !bot.stock.holdBoxWith(item)) {
						if (box != null && bot.stock.settling()) {
							ticks = 0;
							return;
						}
						reset();
						return;
					}
					boxType = mc.player.getMainHandItem().getItem();
					Block block = Block.byItem(boxType);
					Placer.Click click = Placer.find(mc.player, mc.player.getMainHandItem(), box, block.defaultBlockState(), AutoBuilder.CONFIG.airPlace);
					if (click != null && !bot.aimed(click.yaw(), click.pitch())) {
						ticks = 0;
						return;
					}
					boolean sent = click != null && Placer.perform(mc, click);
					if (!sent) AutoBuilder.LOG.info("NOBOX at {} from {} click {} below {}", box, mc.player.position(), click, mc.level.getBlockState(box.below()));
				} else if (ticks > (mc.hasSingleplayerServer() ? 2 : 5) + bot.roundTrip()) {
					if (standsThere()) go(Stage.OPEN);
					else if (bad.add(box.asLong()) && ++tries > 16) fail("Paused: could not place the shulker box");
					else go(Stage.FIND);
				}
			}
			case OPEN -> {
				if (mc.player.containerMenu instanceof ShulkerBoxMenu) {
					clicks = 0;
					unopened = 0;
					go(Stage.TAKE);
				} else if (ticks % 40 == 1) {
					if (ticks > 200 || !standsThere()) {
						if (++unopened >= 3) fail("Paused: could not open a shulker box here. Is this area protected?");
						else go(Stage.BREAK);
					}
					else if (!bot.aimedAt(box)) ticks--;
					else Placer.interact(mc, box);
				}
			}
			case TAKE -> {
				if (!(mc.player.containerMenu instanceof ShulkerBoxMenu menu)) {
					go(Stage.BREAK);
				} else if (ticks > 2 + bot.roundTrip() && (mc.hasSingleplayerServer() || ticks % 2 == 0)) {
					int budget = mc.hasSingleplayerServer() ? 6 : 1;
					for (int i = 0; i < budget; i++) {
						if (++clicks <= 60 && bot.stock.takeFromBox(item, bot.needed, bot.soon(), supplyTarget != null)) continue;
						boolean more = false;
						for (int slot = 0; slot < 27; slot++) more |= menu.getSlot(slot).getItem().is(item);
						noRoom = more && bot.stock.loose(item) == 0;
						Hand.close(mc.player);
						go(supplyTarget != null && more && !noRoom && ++visits <= 27 ? Stage.SERVE : Stage.BREAK);
						break;
					}
				}
			}
			case SERVE -> {
				switch (bot.serveNearby(item)) {
					case REOPEN -> {
						reuses++;
						AutoBuilder.LOG.debug("Reusing shulker at {} for {}", box, item);
						go(Stage.OPEN);
					}
					case COLLECT -> go(Stage.BREAK);
					case SERVING -> {}
				}
			}
			case BREAK -> {
				if (ticks < (mc.hasSingleplayerServer() ? 2 : 4)) return;
				if (standsThere()) bot.mine(box);
				else go(Stage.PICK);
				if (ticks > 900) fail("Paused: a shulker box is still standing at " + box.toShortString());
			}
			case PICK -> {
				if (bot.walking()) {
					bot.follow();
				} else if (bot.stock.boxCount() >= boxesBefore) {
					reset();
					if (noRoom) fail("Free an inventory slot for " + item.getDefaultInstance().getHoverName().getString() + " and resume");
				} else if (ticks > 200 && bot.sweepable() && droppedBox() == null) {
					// It fell into a container of the build, which gets searched once something is missing.
					reset();
				} else if (ticks > 600 && (ticks - lastDrift > 160 || ticks > 1200)) {
					ItemEntity drop = droppedBox();
					fail("Paused: please pick up the shulker box near " + (drop == null ? box : drop.blockPosition()).toShortString());
				} else {
					fetch();
				}
			}
			default -> {}
		}
	}

	private boolean standsThere() {
		return mc.level.getBlockState(box).getBlock() instanceof ShulkerBoxBlock b && b.asItem() == boxType;
	}

	private void fetch() {
		if (bot.stock.freeSlots() == 0 && ticks % 50 == 30 && !overHopper(mc.level, bot.feetCell(), 2)) bot.stock.dropSurplus(bot.needed);
		ItemEntity drop = droppedBox();
		if (ticks < 10 && bot.feetCell().distManhattan(box) <= 1 && mc.level.getBlockState(box.below()).isCollisionShapeFullBlock(mc.level, box.below())) {
			bot.moveTowards(net.minecraft.world.phys.Vec3.atBottomCenterOf(box));
			return;
		}
		if (drop == null) return;
		if (ticks % 100 == 99) AutoBuilder.LOG.info("FETCH box {} drop {} feet {} free {}", box, drop.position(), bot.feetCell(), bot.stock.freeSlots());
		BlockPos at = drop.blockPosition();
		if (!at.equals(lastDrop)) {
			lastDrop = at;
			lastDrift = ticks;
		}
		// Wait for a submerged item to rise. Routes into the column become stale before we can walk them.
		if (ticks - lastDrift < 50 && !mc.level.getFluidState(at).isEmpty()
				&& !mc.level.getFluidState(at.above()).isEmpty()) return;
		if (at.equals(bot.feetCell())) bot.moveTowards(drop.position());
		else if (ticks % 20 == 10) bot.walk(at, 0, c -> c.equals(at) || ticks >= 30 && !c.equals(bot.feetCell()) && c.distManhattan(at) == 1, 20000, 3);
	}

	private ItemEntity droppedBox() {
		ItemEntity drop = null;
		for (ItemEntity e : mc.level.getEntitiesOfClass(ItemEntity.class, new AABB(box).inflate(40))) {
			if (e.getItem().is(boxType) && (drop == null || e.distanceToSqr(mc.player) < drop.distanceToSqr(mc.player))) drop = e;
		}
		return drop;
	}

	/** Lays the one floor block that a box spot at the rim of the build lacks. Climbing down for every box takes far longer. */
	private boolean widen(BlockPos cell) {
		BlockPos rim = edge(cell);
		if (rim == null) return false;
		widened.add(rim.asLong());
		return bot.walk(rim, 0, rim::equals, 1500, 4);
	}

	/** The cell outside the build that needs a floor to make a box spot beside {@code cell}. */
	private BlockPos edge(BlockPos cell) {
		if (widened.size() >= 3 || bot.stock.scaffoldCount(bot.needed) < 8) return null;
		rim = null;
		seeksRim = true;
		spot(cell);
		seeksRim = false;
		return rim;
	}

	/** A cell beside the player where a box can open and, once broken, its item stays put. */
	private BlockPos spot(BlockPos cell) {
		Level level = mc.level;
		for (Direction d : Direction.Plane.HORIZONTAL) {
			BlockPos p = cell.relative(d);
			if (bad.contains(p.asLong()) || p.equals(supplyTarget)) continue;
			BlockState s = level.getBlockState(p);
			if (!s.canBeReplaced() || !s.getFluidState().isEmpty() || !level.getBlockState(p.above()).isAir()) continue;
			if (!level.getBlockState(p.below()).isCollisionShapeFullBlock(level, p.below())) continue;
			// On ice the broken box slides off, often to where nobody can follow.
			if (level.getBlockState(p.below()).getBlock().getFriction() > 0.7f) continue;
			// A hopper would swallow the box.
			boolean hopper = false;
			for (BlockPos n : BlockPos.betweenClosed(p.offset(-1, -1, -1), p.offset(1, 0, 1))) hopper |= level.getBlockState(n).getBlock() instanceof net.minecraft.world.level.block.HopperBlock;
			if (hopper) continue;
			int closed = 0;
			boolean safe = true;
			BlockPos gap = null;
			for (Direction side : Direction.Plane.HORIZONTAL) {
				BlockPos n = p.relative(side);
				boolean open = PathFinder.isPassable(level, n);
				if (!open || level.getFluidState(n).isEmpty() && level.getBlockState(n.below()).isCollisionShapeFullBlock(level, n.below())) closed++;
				else if (level.getFluidState(n).isEmpty() && level.getBlockState(n.below()).isAir() && bot.targetAt(n) == null && bot.targetAt(n.below()) == null && !widened.contains(n.asLong())) gap = n;
				for (int dy = -3; dy <= 0; dy++) safe &= !PathFinder.isHazard(level.getBlockState(n.above(dy))) || level.getBlockState(n.above(dy)).is(net.minecraft.world.level.block.Blocks.MAGMA_BLOCK);
			}
			if (seeksRim) {
				if (safe && closed == 3 && gap != null && !overHopper(level, p, closer ? 1 : 2)) rim = gap;
				continue;
			}
			if (safe && (closed == 4 || anywhere) && !overHopper(level, p, closer ? 1 : 2)) return p;
		}
		return null;
	}

	/** The box could roll off here and land in a hopper further down. */
	static boolean overHopper(Level level, BlockPos p, int far) {
		for (int dx = -far; dx <= far; dx++) {
			for (int dz = -far; dz <= far; dz++) {
				BlockPos n = p.offset(dx, 0, dz);
				for (int i = 0; i < 24 && PathFinder.isPassable(level, n); i++) n = n.below();
				if (level.getBlockState(n).getBlock() instanceof net.minecraft.world.level.block.HopperBlock) return true;
				// The downward scan stops at water itself. Checking only the block above misses flowing lanes.
				if (Math.abs(dx) <= 1 && Math.abs(dz) <= 1 && (!level.getFluidState(n.above()).isEmpty()
						|| !level.getFluidState(n).isEmpty() && !level.getBlockState(n).isCollisionShapeFullBlock(level, n))) return true;
			}
		}
		return false;
	}
}
