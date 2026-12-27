package dev.adem.autobuilder.test;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/** Structures for the playtests. */
final class Samples {
	private Samples() {}

	static BlockState state(String text) {
		try {
			return BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, text, false).blockState();
		} catch (Exception e) {
			throw new RuntimeException(text, e);
		}
	}

	private static final String[] H = {"north", "east", "south", "west"};
	private static final String[] D6 = {"north", "east", "south", "west", "up", "down"};

	/** Nearly every kind of block with a direction, in every direction, on a stone floor. */
	static Long2ObjectMap<BlockState> zoo() {
		List<String> floor = new ArrayList<>();
		for (String f : H) {
			for (String half : new String[] {"top", "bottom"}) {
				floor.add("oak_stairs[facing=" + f + ",half=" + half + "]");
				floor.add("oak_trapdoor[facing=" + f + ",half=" + half + ",open=" + half.equals("top") + "]");
			}
			for (int d = 1; d <= 4; d++) floor.add("repeater[facing=" + f + ",delay=" + d + "]");
			for (String m : new String[] {"compare", "subtract"}) floor.add("comparator[facing=" + f + ",mode=" + m + "]");
			for (String b : new String[] {"chest", "furnace", "anvil", "magenta_glazed_terracotta", "lectern", "loom", "stonecutter", "campfire", "carved_pumpkin", "ender_chest", "beehive", "end_portal_frame", "decorated_pot", "chiseled_bookshelf"})
				if (!b.equals("end_portal_frame")) floor.add(b + "[facing=" + f + "]");
			floor.add("oak_fence_gate[facing=" + f + ",open=" + (f.equals("north") || f.equals("east")) + "]");
			for (String face : new String[] {"floor", "ceiling", "wall"}) {
				floor.add("lever[face=" + face + ",facing=" + f + "]");
				floor.add("stone_button[face=" + face + ",facing=" + f + "]");
				floor.add("grindstone[face=" + face + ",facing=" + f + "]");
			}
			for (String b : new String[] {"wall_torch", "ladder", "oak_wall_sign", "red_wall_banner", "tripwire_hook", "skeleton_wall_skull", "redstone_wall_torch", "tube_coral_wall_fan[waterlogged=false,facing=X]"})
				floor.add(b.contains("X") ? b.replace("X", f).replace("tube", "dead_tube") : b + "[facing=" + f + "]");
			floor.add("bell[attachment=floor,facing=" + f + "]");
			floor.add("bell[attachment=single_wall,facing=" + f + "]");
			floor.add("hopper[facing=" + f + "]");
			for (String o : new String[] {"up", "down"}) floor.add("crafter[orientation=" + o + "_" + f + "]");
			floor.add("crafter[orientation=" + f + "_up]");
			for (String h : new String[] {"left", "right"}) floor.add("oak_door[facing=" + f + ",half=lower,hinge=" + h + ",open=" + h.equals("left") + "]");
			floor.add("red_bed[facing=" + f + ",part=foot]");
		}
		for (String f : D6) {
			for (String b : new String[] {"piston", "sticky_piston", "observer", "dispenser", "dropper", "barrel", "end_rod", "lightning_rod", "amethyst_cluster", "shulker_box"}) floor.add(b + "[facing=" + f + "]");
		}
		for (String a : new String[] {"x", "y", "z"}) for (String b : new String[] {"oak_log", "quartz_pillar", "iron_chain", "hay_block"}) floor.add(b + "[axis=" + a + "]");
		for (int r = 0; r < 16; r += 3) for (String b : new String[] {"oak_sign", "white_banner", "skeleton_skull"}) floor.add(b + "[rotation=" + r + "]");
		for (int i = 1; i <= 4; i++) {
			floor.add("candle[candles=" + i + "]");
			floor.add("sea_pickle[pickles=" + i + ",waterlogged=false]");
			floor.add("snow[layers=" + i * 2 + "]");
		}
		for (String t : new String[] {"top", "bottom", "double"}) floor.add("stone_slab[type=" + t + "]");
		for (int n = 0; n < 25; n += 8) floor.add("note_block[note=" + n + ",instrument=basedrum]");
		floor.addAll(List.of("lantern[hanging=true]", "lantern[hanging=false]", "potted_poppy", "flower_pot", "daylight_detector[inverted=true]", "daylight_detector", "hopper[facing=down]",
			"dirt_path", "farmland", "redstone_torch", "torch", "white_carpet", "stone_pressure_plate", "brewing_stand", "enchanting_table", "cauldron", "glass", "sand", "iron_trapdoor[facing=east,half=top]",
			"cobweb", "target", "tnt", "scaffolding", "honey_block", "composter", "beacon", "oak_slab[type=bottom,waterlogged=true]", "iron_bars[waterlogged=true]"));

		Long2ObjectMap<BlockState> out = new Long2ObjectOpenHashMap<>();
		int side = (int) Math.ceil(Math.sqrt(floor.size())), pitch = 3;
		for (int x = 0; x < side * pitch; x++) for (int z = 0; z < side * pitch; z++) for (int y = 0; y < 4; y++) out.put(BlockPos.asLong(x, y, z), y == 0 ? Blocks.STONE.defaultBlockState() : Blocks.AIR.defaultBlockState());
		BlockState stone = Blocks.SMOOTH_STONE.defaultBlockState();
		for (int i = 0; i < floor.size(); i++) {
			String text = floor.get(i);
			BlockState s = state("minecraft:" + text);
			BlockPos p = new BlockPos((i % side) * pitch + 1, 1, (i / side) * pitch + 1);
			boolean wall = text.contains("wall") || text.startsWith("ladder") || text.startsWith("tripwire_hook");
			String facing = text.contains("facing=") ? text.replaceAll(".*[\\[,]facing=(\\w+).*", "$1") : "";
			if (wall && !text.contains("bell")) out.put(p.relative(Direction.byName(facing).getOpposite()).asLong(), stone);
			if (text.contains("single_wall")) out.put(p.relative(Direction.byName(facing)).asLong(), stone);
			if (text.startsWith("amethyst")) out.put(p.relative(Direction.byName(facing).getOpposite()).asLong(), stone);
			if (text.contains("ceiling") || text.contains("hanging=true")) out.put(p.above().asLong(), stone);
			if (text.startsWith("oak_door")) out.put(p.above().asLong(), state("minecraft:" + text.replace("lower", "upper")));
			if (text.startsWith("red_bed")) out.put(p.relative(Direction.byName(facing)).asLong(), state("minecraft:" + text.replace("foot", "head")));
			out.put(p.asLong(), s);
		}
		return out;
	}

	/** A house with corner logs, stair roof, windows, door, double chest, vines, rails and a pool. */
	static Long2ObjectMap<BlockState> house() {
		Long2ObjectMap<BlockState> out = new Long2ObjectOpenHashMap<>();
		for (int x = 0; x < 11; x++) for (int z = 0; z < 9; z++) for (int y = 0; y < 10; y++) out.put(BlockPos.asLong(x, y, z), Blocks.AIR.defaultBlockState());
		for (int x = 1; x < 10; x++) {
			for (int z = 1; z < 8; z++) {
				put(out, x, 0, z, "oak_planks");
				boolean ex = x == 1 || x == 9, ez = z == 1 || z == 7;
				for (int y = 1; y < 5; y++) {
					if (ex && ez) put(out, x, y, z, "oak_log[axis=y]");
					else if (ex || ez) put(out, x, y, z, y == 2 && (x + z) % 3 == 0 ? "glass_pane" : "cobblestone");
				}
			}
		}
		for (int x = 0; x < 11; x++) {
			for (int i = 0; i < 4; i++) {
				put(out, x, 5 + i, i, "spruce_stairs[facing=south,half=bottom]");
				put(out, x, 5 + i, 8 - i, "spruce_stairs[facing=north,half=bottom]");
				if (x == 1 || x == 9) for (int z = i + 1; z < 8 - i; z++) put(out, x, 5 + i, z, "oak_planks");
			}
			put(out, x, 9, 4, "spruce_slab[type=bottom]");
			put(out, x, 8, 4, "spruce_planks");
		}
		put(out, 5, 1, 1, "oak_door[facing=south,half=lower,hinge=left]");
		put(out, 5, 2, 1, "oak_door[facing=south,half=upper,hinge=left]");
		put(out, 5, 3, 1, "cobblestone");
		put(out, 3, 1, 6, "chest[facing=north,type=right]");
		put(out, 4, 1, 6, "chest[facing=north,type=left]");
		put(out, 6, 1, 6, "crafting_table");
		put(out, 7, 1, 6, "furnace[facing=north]");
		put(out, 5, 4, 4, "lantern[hanging=true]");
		put(out, 5, 5, 4, "oak_planks");
		put(out, 2, 1, 2, "white_bed[facing=south,part=foot]");
		put(out, 2, 1, 3, "white_bed[facing=south,part=head]");
		put(out, 8, 1, 3, "rail[shape=north_south]");
		put(out, 8, 1, 4, "rail[shape=north_south]");
		put(out, 8, 1, 5, "rail[shape=north_west]");
		put(out, 7, 1, 5, "rail[shape=east_west]");
		put(out, 0, 3, 4, "vine[east=true]");
		put(out, 0, 2, 4, "vine[east=true]");
		put(out, 10, 3, 4, "wall_torch[facing=east]");
		return out;
	}

	/** A thin tower with an overhanging deck, water and lava basins on top and a hanging chain. */
	static Long2ObjectMap<BlockState> tower() {
		Long2ObjectMap<BlockState> out = new Long2ObjectOpenHashMap<>();
		for (int x = 0; x < 9; x++) for (int z = 0; z < 9; z++) for (int y = 0; y < 22; y++) out.put(BlockPos.asLong(x, y, z), Blocks.AIR.defaultBlockState());
		for (int y = 0; y < 18; y++) put(out, 4, y, 4, y % 3 == 0 ? "oak_fence" : "stone_bricks");
		for (int x = 0; x < 9; x++) for (int z = 0; z < 9; z++) put(out, x, 18, z, "polished_andesite");
		for (int x = 0; x < 9; x++) for (int z = 0; z < 9; z++) if (x == 0 || z == 0 || x == 8 || z == 8) put(out, x, 19, z, "stone_brick_wall");
		for (int y = 14; y < 18; y++) put(out, 1, y, 1, "iron_chain[axis=y]");
		put(out, 1, 13, 1, "lantern[hanging=true]");
		for (int ox : new int[] {1, 5}) {
			for (int x = ox; x < ox + 3; x++) for (int z = 3; z < 6; z++) put(out, x, 19, z, x == ox + 1 && z == 4 ? ox == 1 ? "water" : "lava" : "smooth_stone");
		}
		return out;
	}

	private static void put(Long2ObjectMap<BlockState> out, int x, int y, int z, String text) {
		out.put(BlockPos.asLong(x, y, z), state("minecraft:" + text));
	}
}
