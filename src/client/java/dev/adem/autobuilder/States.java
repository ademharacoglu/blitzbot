package dev.adem.autobuilder;

import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BubbleColumnBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.ComparatorBlock;
import net.minecraft.world.level.block.DaylightDetectorBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.FlowerPotBlock;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.NoteBlock;
import net.minecraft.world.level.block.RepeaterBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.ObserverBlock;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.RedstoneTorchBlock;
import net.minecraft.world.level.block.TntBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.material.Fluids;

/** Rules for comparing a block in the world with the block the schematic wants. */
public final class States {
	private States() {}

	/** Properties the player decides while placing. Everything else is worked out by the game (fence arms, power, stair corners). */
	private static final Set<String> PLACED = Set.of("facing", "axis", "half", "type", "face", "rotation", "hinge",
		"attachment", "hanging", "vertical_direction", "orientation", "part");
	/** Properties raised by clicking again with the same item. */
	private static final Set<String> COUNTED = Set.of("candles", "pickles", "eggs", "layers", "flower_amount", "segment_amount");

	private static final List<Set<Block>> SAME = List.of(
		Set.of(Blocks.DIRT, Blocks.GRASS_BLOCK),
		Set.of(Blocks.KELP, Blocks.KELP_PLANT),
		Set.of(Blocks.TWISTING_VINES, Blocks.TWISTING_VINES_PLANT),
		Set.of(Blocks.WEEPING_VINES, Blocks.WEEPING_VINES_PLANT),
		Set.of(Blocks.CAVE_VINES, Blocks.CAVE_VINES_PLANT),
		Set.of(Blocks.BAMBOO, Blocks.BAMBOO_SAPLING));

	/** True for cells the builder never places itself: air, flowing fluid, and the second half of two-block things. */
	public static boolean isAutomatic(BlockState t) {
		if (t.isAir() || t.is(Blocks.PISTON_HEAD) || t.is(Blocks.MOVING_PISTON) || t.is(Blocks.STRUCTURE_VOID)) return true;
		if (t.getBlock() instanceof LiquidBlock) return !t.getFluidState().isSource();
		if (t.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)) return t.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER;
		return t.getBlock() instanceof BedBlock && t.getValue(BedBlock.PART) == BedPart.HEAD;
	}

	public static boolean isFluidTarget(BlockState t) {
		return t.getBlock() instanceof LiquidBlock || t.getBlock() instanceof BubbleColumnBlock;
	}

	/** Kelp and seagrass: they can only be planted once their cell is full of water. */
	public static boolean growsInWater(BlockState t) {
		return !isFluidTarget(t) && !t.hasProperty(BlockStateProperties.WATERLOGGED) && t.getFluidState().is(net.minecraft.tags.FluidTags.WATER);
	}

	public static boolean isWet(BlockState t) {
		return growsInWater(t) || isFluidTarget(t) && !t.is(Blocks.LAVA) && !isAutomatic(t);
	}

	public static boolean wantsWater(BlockState t) {
		return isFluidTarget(t) || growsInWater(t) ? !t.is(Blocks.LAVA)
			: t.hasProperty(BlockStateProperties.WATERLOGGED) && t.getValue(BlockStateProperties.WATERLOGGED);
	}

	public static boolean sameBlock(Block a, Block b) {
		if (a == b) return true;
		for (Set<Block> group : SAME) if (group.contains(a) && group.contains(b)) return true;
		return false;
	}

	/** The solid part is right: block, direction and counts. Waterlogging and click settings are checked apart. */
	public static boolean placedRight(Level level, BlockPos pos, BlockState now, BlockState want, boolean finalCheck) {
		if (isFluidTarget(want)) {
			if (!want.getFluidState().isSource()) return now.getFluidState().equals(want.getFluidState());
			return now.getFluidState().isSourceOfType(want.is(Blocks.LAVA) ? Fluids.LAVA : Fluids.WATER);
		}
		if (!sameBlock(now.getBlock(), want.getBlock())) return false;
		if (isMultiface(want)) return facesMissing(now, want) == 0;
		for (Property<?> p : want.getProperties()) {
			if (COUNTED.contains(p.getName())) {
				if (now.hasProperty(p) && !now.getValue(p).equals(want.getValue(p))) return false;
			} else if (!placedPropertyOk(level, pos, now, want, p)) return false;
		}
		return !finalCheck || !(want.getBlock() instanceof BaseRailBlock) || railShape(now) == railShape(want);
	}

	/** True when placing gave a state that is right, or a step on the way to it (first half of a double slab, first candle). */
	public static boolean acceptable(Level level, BlockPos pos, BlockState before, BlockState result, BlockState want) {
		if (!sameBlock(result.getBlock(), want.getBlock())) return false;
		if (isMultiface(want)) {
			int had = sameBlock(before.getBlock(), want.getBlock()) ? facesMissing(before, want) : Integer.MAX_VALUE;
			return facesMissing(want, result) == 0 && facesMissing(result, want) < had;
		}
		for (Property<?> p : want.getProperties()) {
			if (COUNTED.contains(p.getName())) {
				if (number(result, p) > number(want, p)) return false;
			} else if (isDoubleSlab(want, p)) {
				if (before.is(want.getBlock()) && !isDoubleSlab(result, p)) return false;
			} else if (!placedPropertyOk(level, pos, result, want, p)) return false;
		}
		if (want.getBlock() instanceof BaseRailBlock) {
			RailShape shape = railShape(want);
			if (shape == RailShape.NORTH_SOUTH || shape == RailShape.EAST_WEST) {
				RailShape got = railShape(result);
				return got == shape || got != RailShape.NORTH_SOUTH && got != RailShape.EAST_WEST;
			}
		}
		return true;
	}

	/** The world already holds the same block, only with too few layers/candles/faces, so more can be added. */
	public static boolean isPartial(Level level, BlockPos pos, BlockState now, BlockState want) {
		if (now.getBlock() != want.getBlock()) return false;
		if (isMultiface(want)) return facesMissing(want, now) == 0 && facesMissing(now, want) > 0;
		boolean less = false;
		for (Property<?> p : want.getProperties()) {
			if (COUNTED.contains(p.getName())) {
				int d = number(want, p) - number(now, p);
				if (d < 0) return false;
				less |= d > 0;
			} else if (isDoubleSlab(want, p)) {
				less |= !isDoubleSlab(now, p);
			} else if (!placedPropertyOk(level, pos, now, want, p)) return false;
		}
		return less;
	}

	private static boolean isDoubleSlab(BlockState s, Property<?> p) {
		return p == BlockStateProperties.SLAB_TYPE && s.getValue(BlockStateProperties.SLAB_TYPE) == SlabType.DOUBLE;
	}

	private static boolean placedPropertyOk(Level level, BlockPos pos, BlockState now, BlockState want, Property<?> p) {
		if (!PLACED.contains(p.getName()) || !now.hasProperty(p) || now.getValue(p).equals(want.getValue(p))) return true;
		if (want.getBlock() instanceof ChestBlock && p == BlockStateProperties.CHEST_TYPE) {
			// The first half of a double chest is single until its partner exists.
			if (now.getValue(ChestBlock.TYPE) != ChestType.SINGLE) return false;
			BlockState partner = level.getBlockState(pos.relative(ChestBlock.getConnectedDirection(want)));
			return partner.getBlock() != want.getBlock();
		}
		// Single or double wall mount depends on the neighbours.
		return want.getBlock() instanceof BellBlock && p == BlockStateProperties.BELL_ATTACHMENT
			&& now.getValue(p).toString().endsWith("wall") && want.getValue(p).toString().endsWith("wall");
	}

	/**
	 * How many layers later than its surroundings a block is placed, so a half-built circuit has nothing to fire:
	 * first the wiring, then what feeds it, then what moves or reacts, and explosives last.
	 */
	public static int delay(BlockState want) {
		Block b = want.getBlock();
		if (b instanceof TntBlock) return 3;
		if (b instanceof PistonBaseBlock || b instanceof ObserverBlock) return 2;
		if (b == Blocks.REDSTONE_BLOCK || b instanceof RedstoneTorchBlock || b instanceof LeverBlock && want.getValue(LeverBlock.POWERED)) return 1;
		return 0;
	}

	/** Placing it at this moment would set something off. */
	public static boolean wouldFire(Level level, BlockPos pos, BlockState want) {
		if (want.getBlock() instanceof TntBlock) return level.hasNeighborSignal(pos);
		// Pistons also react to power next to the block above them. One that cannot push what is in front of it stays still.
		return want.getBlock() instanceof PistonBaseBlock && !want.getValue(PistonBaseBlock.EXTENDED) && (level.hasNeighborSignal(pos) || level.hasNeighborSignal(pos.above()))
			&& new net.minecraft.world.level.block.piston.PistonStructureResolver(level, pos, want.getValue(PistonBaseBlock.FACING), true).resolve();
	}

	/** 0 = a lone dot, 4 = a cross, for redstone dust. */
	private static int arms(BlockState s) {
		int n = 0;
		for (var p : RedstoneWireBlock.PROPERTY_BY_DIRECTION.values()) if (s.getValue(p).isConnected()) n++;
		return n;
	}

	/** The block is right but still needs an empty click, for example a repeater delay. */
	public static boolean needsClick(BlockState now, BlockState want) {
		if (now.getBlock() != want.getBlock()) return false;
		Block b = want.getBlock();
		if (b instanceof RepeaterBlock) return differs(now, want, RepeaterBlock.DELAY);
		if (b instanceof ComparatorBlock) return differs(now, want, ComparatorBlock.MODE);
		if (b instanceof RedstoneWireBlock) return arms(now) == 4 && arms(want) == 0 || arms(now) == 0 && arms(want) == 4;
		if (b instanceof NoteBlock) return differs(now, want, NoteBlock.NOTE);
		if (b instanceof LeverBlock) return differs(now, want, LeverBlock.POWERED);
		if (b instanceof DaylightDetectorBlock) return differs(now, want, DaylightDetectorBlock.INVERTED);
		boolean opens = b instanceof FenceGateBlock || b instanceof DoorBlock && b != Blocks.IRON_DOOR || b instanceof TrapDoorBlock && b != Blocks.IRON_TRAPDOOR;
		return opens && !want.getValue(BlockStateProperties.POWERED) && !now.getValue(BlockStateProperties.POWERED) && differs(now, want, BlockStateProperties.OPEN);
	}

	private static boolean differs(BlockState a, BlockState b, Property<?> p) {
		return !a.getValue(p).equals(b.getValue(p));
	}

	public static boolean needsWaterlogging(BlockState now, BlockState want) {
		return !isFluidTarget(want) && wantsWater(want) && sameBlock(now.getBlock(), want.getBlock())
			&& now.hasProperty(BlockStateProperties.WATERLOGGED) && !now.getValue(BlockStateProperties.WATERLOGGED);
	}

	public static boolean done(Level level, BlockPos pos, BlockState now, BlockState want, boolean finalCheck) {
		if (want.isAir()) return now.isAir() || now.getBlock() instanceof LiquidBlock;
		return placedRight(level, pos, now, want, finalCheck) && !needsClick(now, want) && !needsWaterlogging(now, want);
	}

	/** Block that has to be placed first when the wanted one is made in the world with a tool or a second item. */
	public static BlockState firstStage(BlockState want) {
		if (want.is(Blocks.FARMLAND) || want.is(Blocks.DIRT_PATH)) return Blocks.DIRT.defaultBlockState();
		if (want.getBlock() instanceof FlowerPotBlock pot && pot.getPotted() != Blocks.AIR) return Blocks.FLOWER_POT.defaultBlockState();
		return want;
	}

	/** Items that can place this state, best first. Empty when it cannot be placed by a player. */
	public static List<Item> itemsFor(BlockState want) {
		if (want.is(Blocks.LAVA)) return List.of(Items.LAVA_BUCKET);
		if (isFluidTarget(want)) return List.of(Items.WATER_BUCKET);
		if (want.is(Blocks.GRASS_BLOCK)) return List.of(Items.GRASS_BLOCK, Items.DIRT);
		if (want.is(Blocks.KELP_PLANT)) return List.of(Items.KELP);
		if (want.is(Blocks.TWISTING_VINES_PLANT)) return List.of(Items.TWISTING_VINES);
		if (want.is(Blocks.WEEPING_VINES_PLANT)) return List.of(Items.WEEPING_VINES);
		if (want.is(Blocks.CAVE_VINES_PLANT)) return List.of(Items.GLOW_BERRIES);
		if (want.is(Blocks.BAMBOO_SAPLING)) return List.of(Items.BAMBOO);
		if (want.is(Blocks.LILY_PAD)) return List.of();
		Item item = firstStage(want).getBlock().asItem();
		return item == Items.AIR ? List.of() : List.of(item);
	}

	/** How many of the item this one state uses. */
	public static int itemCount(BlockState want) {
		if (want.hasProperty(BlockStateProperties.SLAB_TYPE)) return want.getValue(BlockStateProperties.SLAB_TYPE) == SlabType.DOUBLE ? 2 : 1;
		if (isMultiface(want)) return Math.max(1, faces(want));
		for (Property<?> p : want.getProperties()) if (COUNTED.contains(p.getName())) return number(want, p);
		return 1;
	}

	private static boolean isMultiface(BlockState s) {
		return s.getBlock() instanceof MultifaceBlock || s.getBlock() instanceof VineBlock;
	}

	private static boolean hasFace(BlockState s, Direction d) {
		for (Property<?> p : s.getProperties()) if (p.getName().equals(d.getSerializedName())) return s.getValue(p).equals(Boolean.TRUE);
		return false;
	}

	private static int faces(BlockState s) {
		int n = 0;
		for (Direction d : Direction.values()) if (hasFace(s, d)) n++;
		return n;
	}

	/** Faces that {@code want} has and {@code now} lacks. */
	private static int facesMissing(BlockState now, BlockState want) {
		int n = 0;
		for (Direction d : Direction.values()) if (hasFace(want, d) && !hasFace(now, d)) n++;
		return n;
	}

	private static int number(BlockState s, Property<?> p) {
		return s.hasProperty(p) && s.getValue(p) instanceof Integer i ? i : 0;
	}

	private static RailShape railShape(BlockState s) {
		return s.getBlock() instanceof BaseRailBlock rail ? s.getValue(rail.getShapeProperty()) : null;
	}

	/** Held by the block above it. */
	static boolean hangs(BlockState t) {
		return t.getOptionalValue(BlockStateProperties.HANGING).orElse(false)
			|| t.getOptionalValue(BlockStateProperties.ATTACH_FACE).filter(f -> f == net.minecraft.world.level.block.state.properties.AttachFace.CEILING).isPresent()
			|| t.getOptionalValue(BlockStateProperties.BELL_ATTACHMENT).filter(f -> f == net.minecraft.world.level.block.state.properties.BellAttachType.CEILING).isPresent()
			|| t.getOptionalValue(BlockStateProperties.VERTICAL_DIRECTION).filter(d -> d == Direction.DOWN).isPresent()
			|| t.getBlock() instanceof net.minecraft.world.level.block.AmethystClusterBlock && t.getValue(BlockStateProperties.FACING) == Direction.DOWN
			|| t.getBlock() instanceof net.minecraft.world.level.block.CeilingHangingSignBlock
			|| t.is(Blocks.HANGING_ROOTS) || t.is(Blocks.SPORE_BLOSSOM) || t.is(Blocks.PALE_HANGING_MOSS)
			|| t.is(Blocks.WEEPING_VINES) || t.is(Blocks.WEEPING_VINES_PLANT) || t.is(Blocks.CAVE_VINES) || t.is(Blocks.CAVE_VINES_PLANT);
	}

	/** The world as it would be with that block gone. */
	static net.minecraft.world.level.LevelReader without(net.minecraft.world.level.Level level, BlockPos gone) {
		BlockPos hole = gone.immutable();
		return (net.minecraft.world.level.LevelReader) java.lang.reflect.Proxy.newProxyInstance(States.class.getClassLoader(), new Class<?>[] {net.minecraft.world.level.LevelReader.class}, (self, m, args) -> {
			if (args != null && args.length == 1 && hole.equals(args[0])) {
				if (m.getName().equals("getBlockState")) return Blocks.AIR.defaultBlockState();
				if (m.getName().equals("getFluidState")) return Blocks.AIR.defaultBlockState().getFluidState();
			}
			try {
				return m.invoke(level, args);
			} catch (java.lang.reflect.InvocationTargetException e) {
				throw e.getCause();
			}
		});
	}
}
