package dev.adem.autobuilder.test;

import dev.adem.autobuilder.Schematic;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/** Small builds, each with one thing that is hard to get right. */
final class Bench {
	private static final String[] H = {"north", "east", "south", "west"};
	private static final int[][] STEP = {{0, -1}, {1, 0}, {0, 1}, {-1, 0}};
	static final Map<String, Consumer<Bench>> FIRST = new LinkedHashMap<>(), SECOND = new LinkedHashMap<>();

	final Long2ObjectMap<BlockState> cells = new Long2ObjectOpenHashMap<>();
	final Long2ObjectMap<int[]> locks = new Long2ObjectOpenHashMap<>();
	final Long2ObjectMap<Map<Integer, Schematic.Stack>> contents = new Long2ObjectOpenHashMap<>();

	static Bench make(String name) {
		Bench b = new Bench();
		(FIRST.containsKey(name) ? FIRST : SECOND).get(name).accept(b);
		return b;
	}

	private void room(int x, int y, int z) {
		fill(0, 0, 0, x - 1, y - 1, z - 1, "air");
	}

	private void put(int x, int y, int z, String block) {
		cells.put(BlockPos.asLong(x, y, z), Samples.state("minecraft:" + block));
	}

	private void fill(int x0, int y0, int z0, int x1, int y1, int z1, String block) {
		BlockState s = Samples.state("minecraft:" + block);
		for (int x = x0; x <= x1; x++) for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) cells.put(BlockPos.asLong(x, y, z), s);
	}

	private void items(int x, int y, int z, int slot, Item item, int n) {
		contents.computeIfAbsent(BlockPos.asLong(x, y, z), k -> new java.util.TreeMap<>()).put(slot, new Schematic.Stack(item, n));
	}

	private void crafter(int x, int y, int z, String way, int... off) {
		put(x, y, z, "crafter[orientation=" + way + "]");
		locks.put(BlockPos.asLong(x, y, z), off);
	}

	static {
		FIRST.put("ceiling", b -> {
			b.room(12, 4, 5);
			b.fill(0, 0, 0, 11, 0, 4, "stone");
			b.put(1, 1, 2, "end_rod[facing=down]");
			b.put(4, 1, 2, "lightning_rod[facing=down]");
			b.put(7, 1, 2, "shulker_box[facing=down]");
			b.put(10, 2, 2, "smooth_stone");
			b.put(10, 1, 2, "stone_button[face=ceiling,facing=west]");
		});
		FIRST.put("ice", b -> {
			b.room(5, 3, 5);
			b.fill(0, 0, 0, 4, 1, 4, "stone");
			b.fill(1, 1, 1, 3, 1, 3, "water");
		});
		FIRST.put("depot", b -> {
			b.room(3, 2, 1);
			for (int x = 0; x < 3; x++) {
				b.put(x, 0, 0, "barrel[facing=up]");
				for (int slot = 0; slot < 9; slot++) b.items(x, 0, 0, slot, net.minecraft.world.item.Items.BONE_MEAL, 64);
			}
		});
		// Observers in every direction, packed into a cube with no gaps.
		FIRST.put("observers", b -> {
			b.room(6, 6, 6);
			b.fill(1, 0, 1, 4, 0, 4, "smooth_stone");
			String[] d = {"north", "up", "east", "south", "down", "west"};
			for (int y = 0; y < 3; y++) for (int x = 0; x < 3; x++) for (int z = 0; z < 3; z++) b.put(x + 1, y + 1, z + 1, "observer[facing=" + d[(x + 2 * y + 4 * z) % 6] + "]");
		});
		// A chest, a furnace, a barrel and a comparator walled in on every side.
		FIRST.put("sealed", b -> {
			b.room(7, 7, 7);
			b.fill(0, 0, 0, 6, 6, 6, "stone_bricks");
			b.put(3, 3, 3, "chest[facing=north]");
			b.put(2, 3, 3, "furnace[facing=west]");
			b.put(4, 3, 3, "barrel[facing=down]");
			b.put(3, 3, 4, "comparator[facing=north]");
			b.put(3, 2, 3, "hopper[facing=south]");
			b.put(3, 4, 3, "air");
			b.put(3, 5, 3, "redstone_lamp");
		});
		// A snake of hoppers that feed each other, with chests around that must stay single.
		FIRST.put("hoppers", b -> {
			b.room(8, 8, 8);
			b.fill(1, 0, 1, 6, 0, 6, "smooth_stone");
			b.put(1, 1, 1, "chest[facing=south]");
			b.put(1, 2, 1, "hopper[facing=down]");
			for (int x = 2; x <= 5; x++) b.put(x, 2, 1, "hopper[facing=west]");
			for (int z = 2; z <= 5; z++) b.put(5, 2, z, "hopper[facing=north]");
			b.put(5, 3, 5, "hopper[facing=down]");
			for (int x = 2; x <= 4; x++) b.put(x, 3, 5, "hopper[facing=east]");
			b.put(2, 4, 5, "hopper[facing=down]");
			for (int z = 2; z <= 4; z++) b.put(2, 4, z, "hopper[facing=south]");
			b.put(2, 5, 2, "chest[facing=north]");
			b.put(1, 5, 2, "chest[facing=north]");
			b.put(3, 5, 2, "chest[facing=west]");
			for (int z = 2; z <= 5; z++) b.put(3, 1, z, "hopper[facing=down]");
		});
		// The frame of a flush 3x3 piston door.
		FIRST.put("door", b -> {
			b.room(9, 7, 5);
			b.fill(0, 0, 1, 8, 0, 3, "polished_andesite");
			b.fill(0, 6, 1, 8, 6, 3, "polished_andesite");
			for (int y = 1; y < 6; y++) {
				b.put(0, y, 1, "polished_andesite");
				b.put(8, y, 1, "polished_andesite");
			}
			for (int y = 1; y <= 3; y++) {
				b.put(1, y, 2, "sticky_piston[facing=east]");
				b.put(2, y, 2, "stone_bricks");
				b.put(7, y, 2, "sticky_piston[facing=west]");
				b.put(6, y, 2, "stone_bricks");
				b.put(0, y, 2, "observer[facing=west]");
				b.put(8, y, 2, "observer[facing=east]");
			}
			for (int x = 3; x <= 5; x++) {
				b.put(x, 5, 2, "sticky_piston[facing=down]");
				b.put(x, 4, 2, "slime_block");
			}
			b.fill(1, 5, 3, 7, 5, 3, "stone");
			b.put(1, 5, 2, "stone");
			b.put(7, 5, 2, "stone");
			b.put(2, 4, 3, "stone");
			b.put(2, 4, 4, "lever[face=wall,facing=south]");
			for (int x = 3; x <= 5; x++) b.put(x, 5, 4, "stone_button[face=wall,facing=south]");
		});
		// Four slices of an item sorter with filters in the hoppers.
		FIRST.put("sorter", b -> {
			b.room(6, 7, 7);
			b.fill(1, 0, 0, 4, 0, 6, "smooth_stone");
			for (int x = 1; x <= 4; x++) {
				b.put(x, 5, 2, "hopper[facing=" + (x == 1 ? "down" : "west") + "]");
				b.put(x, 4, 2, "hopper[facing=south]");
				b.put(x, 4, 3, "comparator[facing=north]");
				b.put(x, 3, 3, "stone");
				b.put(x, 3, 4, "stone");
				b.put(x, 4, 4, "redstone_wire");
				b.put(x, 3, 2, "hopper[facing=down]");
				b.put(x, 2, 2, "hopper[facing=down]");
				b.put(x, 2, 3, "repeater[facing=south]");
				b.put(x, 1, 3, "stone");
				b.put(x, 2, 4, "redstone_wire");
				b.put(x, 1, 4, "stone");
				b.put(x, 1, 1, "smooth_stone");
				b.items(x, 4, 2, 0, List.of(net.minecraft.world.item.Items.GOLD_INGOT, net.minecraft.world.item.Items.BONE, net.minecraft.world.item.Items.SNOWBALL, net.minecraft.world.item.Items.STRING).get(x - 1), 18);
			}
			b.put(1, 1, 2, "chest[facing=north,type=left]");
			b.put(2, 1, 2, "chest[facing=north,type=right]");
			b.put(3, 1, 2, "chest[facing=north,type=left]");
			b.put(4, 1, 2, "chest[facing=north,type=right]");
			b.fill(1, 1, 1, 4, 1, 1, "air");
		});
		// A water lift: a glass shaft with sources all the way up, one block wide.
		FIRST.put("lift", b -> {
			b.room(5, 11, 5);
			b.fill(1, 0, 1, 3, 9, 3, "glass");
			b.put(2, 0, 2, "soul_sand");
			b.fill(2, 1, 2, 2, 9, 2, "water");
			for (int d = 0; d < 4; d++) b.put(2 + STEP[d][0] * 2, 5 + d % 2, 2 + STEP[d][1] * 2, "wall_torch[facing=" + H[d] + "]");
		});
		// Lava over dripstone over cauldrons.
		FIRST.put("lava", b -> {
			b.room(7, 7, 7);
			b.fill(1, 0, 1, 5, 0, 5, "stone");
			for (int[] c : new int[][] {{1, 1}, {1, 5}, {5, 1}, {5, 5}}) b.fill(c[0], 1, c[1], c[0], 4, c[1], "cobblestone_wall");
			b.fill(1, 4, 1, 5, 4, 5, "stone");
			b.fill(1, 5, 1, 5, 5, 5, "stone_bricks");
			for (int[] c : new int[][] {{2, 2}, {2, 4}, {4, 2}, {4, 4}}) {
				b.put(c[0], 5, c[1], "lava");
				b.put(c[0], 3, c[1], "pointed_dripstone[vertical_direction=down,thickness=tip]");
				b.put(c[0], 1, c[1], "cauldron");
			}
		});
		// Rails with curves, slopes and powered pieces.
		FIRST.put("rails", b -> {
			b.room(9, 6, 9);
			b.fill(1, 0, 1, 7, 0, 7, "stone");
			b.put(1, 1, 1, "rail[shape=south_east]");
			b.put(7, 1, 1, "rail[shape=south_west]");
			b.put(1, 1, 7, "rail[shape=north_east]");
			b.put(7, 1, 7, "rail[shape=north_west]");
			b.fill(2, 1, 1, 6, 1, 1, "powered_rail[shape=east_west]");
			b.put(4, 1, 1, "detector_rail[shape=east_west]");
			b.put(3, 1, 7, "stone");
			b.fill(4, 1, 7, 4, 2, 7, "stone");
			b.put(5, 1, 7, "stone");
			b.put(2, 1, 7, "rail[shape=ascending_east]");
			b.put(3, 2, 7, "rail[shape=ascending_east]");
			b.put(4, 3, 7, "powered_rail[shape=east_west]");
			b.put(5, 2, 7, "rail[shape=ascending_west]");
			b.put(6, 1, 7, "rail[shape=ascending_west]");
			for (int z = 2; z <= 6; z++) {
				b.put(1, 1, z, "rail[shape=north_south]");
				b.put(7, 1, z, "activator_rail[shape=north_south]");
			}
		});
		// Stairs and slabs upside down, wider with every layer, all in the air.
		FIRST.put("funnel", b -> {
			b.room(11, 7, 11);
			b.fill(5, 0, 5, 5, 1, 5, "quartz_pillar[axis=y]");
			for (int r = 1; r <= 4; r++) {
				int y = r + 1;
				for (int i = -r; i <= r; i++) {
					b.put(5 + i, y, 5 - r, "quartz_stairs[facing=south,half=top]");
					b.put(5 + i, y, 5 + r, "quartz_stairs[facing=north,half=top]");
					if (Math.abs(i) < r) {
						b.put(5 - r, y, 5 + i, "quartz_stairs[facing=east,half=top]");
						b.put(5 + r, y, 5 + i, "quartz_stairs[facing=west,half=top]");
					}
				}
			}
			for (int i = 0; i < 11; i++) {
				b.put(i, 6, 0, "quartz_slab[type=top]");
				b.put(i, 6, 10, "quartz_slab[type=top]");
				b.put(0, 6, i, "quartz_slab[type=top]");
				b.put(10, 6, i, "quartz_slab[type=top]");
			}
		});
		// Loose blocks that hang in the air at different heights.
		FIRST.put("islands", b -> {
			b.room(12, 11, 12);
			int[][] at = {{1, 3, 1}, {8, 5, 2}, {3, 7, 8}, {9, 9, 9}, {5, 10, 4}};
			String[] top = {"lantern", "redstone_torch", "stone_button[face=floor]", "potted_cactus", "candle[candles=3]"};
			for (int i = 0; i < at.length; i++) {
				int x = at[i][0], y = at[i][1], z = at[i][2];
				b.put(x, y, z, "purpur_pillar[axis=" + "xyz".charAt(i % 3) + "]");
				b.put(x + 1, y, z, "end_stone_brick_stairs[facing=" + H[i % 4] + ",half=top]");
				b.put(x, y, z + 1, "observer[facing=" + H[(i + 1) % 4] + "]");
				if (y < 10) b.put(x, y + 1, z, top[i]);
				b.put(x, y - 1, z, "iron_chain[axis=y]");
				b.put(x, y - 2, z, "lantern[hanging=true]");
			}
		});
		// Trapdoors winding up a pole.
		FIRST.put("spiral", b -> {
			b.room(5, 14, 5);
			for (int y = 0; y < 13; y++) {
				b.put(2, y, 2, y % 2 == 0 ? "stripped_oak_log[axis=y]" : "copper_block");
				for (int k = 0; k < 2; k++) {
					int d = (y + 2 * k) % 4;
					b.put(2 + STEP[d][0], y, 2 + STEP[d][1], "spruce_trapdoor[facing=" + H[d] + ",half=" + (y % 3 == 0 ? "top" : "bottom") + ",open=" + (y % 2 == 0) + "]");
				}
			}
		});
		// Blocks of two halves and chests side by side that must not join up.
		FIRST.put("pairs", b -> {
			b.room(12, 4, 10);
			b.fill(0, 0, 0, 11, 0, 9, "grass_block");
			for (int x = 1; x <= 4; x++) b.put(x, 1, 1, "chest[facing=south]");
			b.put(5, 1, 1, "chest[facing=south,type=right]");
			b.put(6, 1, 1, "chest[facing=south,type=left]");
			b.put(7, 1, 1, "trapped_chest[facing=south]");
			b.put(8, 1, 1, "trapped_chest[facing=south]");
			b.put(9, 1, 1, "chest[facing=west,type=left]");
			b.put(9, 1, 2, "chest[facing=west,type=right]");
			for (int i = 0; i < 4; i++) {
				b.put(1 + i, 1, 4, "iron_door[facing=south,half=lower,hinge=" + (i % 2 == 0 ? "right" : "left") + "]");
				b.put(1 + i, 2, 4, "iron_door[facing=south,half=upper,hinge=" + (i % 2 == 0 ? "right" : "left") + "]");
				b.put(6 + i, 1, 5, "blue_bed[facing=north,part=foot]");
				b.put(6 + i, 1, 4, "blue_bed[facing=north,part=head]");
				b.put(1 + i, 1, 7, i % 2 == 0 ? "sunflower[half=lower]" : "lilac[half=lower]");
				b.put(1 + i, 2, 7, i % 2 == 0 ? "sunflower[half=upper]" : "lilac[half=upper]");
				b.put(6 + i, 1, 8, "oak_door[facing=" + H[i] + ",half=lower,hinge=left,open=true]");
				b.put(6 + i, 2, 8, "oak_door[facing=" + H[i] + ",half=upper,hinge=left,open=true]");
			}
		});
		// Crafters back to back in every direction, with locked slots.
		FIRST.put("crafters", b -> {
			b.room(6, 6, 6);
			b.fill(1, 0, 1, 4, 0, 4, "smooth_stone");
			String[] o = {"down_east", "down_north", "down_south", "down_west", "up_east", "up_north", "up_south", "up_west", "west_up", "east_up", "north_up", "south_up"};
			for (int i = 0; i < 12; i++) {
				int x = 1 + i % 2 * 2 + i / 2 % 2, y = 1 + i / 8, z = 1 + i / 4 % 2 * 2;
				b.crafter(x, y + (i / 4 % 2), z, o[i], i % 9, (i * 2 + 1) % 9, (i + 4) % 9);
			}
			b.fill(1, 1, 3, 4, 1, 3, "smooth_stone");
		});
		// All that can hold water, in a small basin and out of it.
		FIRST.put("wet", b -> {
			b.room(8, 5, 6);
			b.fill(0, 0, 0, 7, 1, 5, "prismarine_bricks");
			b.fill(1, 1, 1, 6, 1, 4, "water");
			b.put(1, 1, 1, "prismarine_stairs[facing=north,half=bottom,waterlogged=true]");
			b.put(2, 1, 1, "prismarine_slab[type=bottom,waterlogged=true]");
			b.put(3, 1, 1, "prismarine_wall[waterlogged=true]");
			b.put(4, 1, 1, "oak_fence[waterlogged=true]");
			b.put(5, 1, 1, "iron_bars[waterlogged=true]");
			b.put(6, 1, 1, "chest[facing=south,waterlogged=true]");
			b.put(1, 1, 4, "sea_pickle[pickles=4,waterlogged=true]");
			b.put(2, 1, 4, "iron_chain[axis=y,waterlogged=true]");
			b.put(3, 1, 4, "lantern[waterlogged=true]");
			b.put(4, 1, 4, "ladder[facing=north,waterlogged=true]");
			b.put(5, 1, 4, "oak_trapdoor[facing=north,half=top,waterlogged=true]");
			b.put(6, 1, 4, "conduit[waterlogged=true]");
			b.put(0, 2, 0, "oak_slab[type=top,waterlogged=false]");
			b.put(7, 2, 5, "oak_fence[waterlogged=false]");
		});
		// Everything on the walls of a shaft one block wide.
		FIRST.put("shaft", b -> {
			b.room(5, 11, 6);
			b.fill(1, 0, 1, 3, 9, 4, "deepslate_bricks");
			b.fill(2, 1, 2, 2, 9, 3, "air");
			for (int y = 1; y <= 8; y++) b.put(2, y, 2, "ladder[facing=south]");
			b.put(2, 2, 3, "wall_torch[facing=north]");
			b.put(2, 4, 3, "lever[face=wall,facing=north]");
			b.put(2, 6, 3, "oak_wall_sign[facing=north]");
			b.put(2, 8, 3, "stone_button[face=wall,facing=north]");
			b.put(2, 9, 2, "iron_trapdoor[facing=south,half=top]");
			b.put(2, 9, 3, "iron_trapdoor[facing=north,half=top]");
		});
		// Redstone dust up and down over glass and slabs, repeaters with every delay between.
		FIRST.put("dust", b -> {
			b.room(10, 7, 6);
			for (int x = 0; x < 9; x++) {
				int h = x < 5 ? x : 8 - x;
				b.put(x, h, 1, x % 2 == 0 ? "stone" : "smooth_stone_slab[type=top]");
				b.put(x, h + 1, 1, "redstone_wire");
				b.put(x, 0, 4, "smooth_stone");
				b.put(x, 1, 4, x % 2 == 0 ? "redstone_wire" : "repeater[facing=west,delay=" + (x / 2 + 1) + "]");
			}
			b.put(4, 3, 4, "redstone_lamp");
			b.put(4, 4, 4, "comparator[facing=north,mode=subtract]");
			b.put(4, 3, 3, "target");
			b.put(4, 4, 3, "redstone_wire");
			b.put(4, 3, 5, "redstone_wall_torch[facing=south,lit=true]");
			b.put(4, 2, 4, "note_block[note=17]");
		});
		// Blocks that fall, held up by things that hardly hold.
		FIRST.put("falling", b -> {
			b.room(8, 8, 6);
			b.fill(0, 0, 0, 7, 0, 5, "sandstone");
			for (int x = 1; x <= 6; x++) {
				b.put(x, 1, 1, "sandstone_wall");
				b.put(x, 2, 1, "sandstone_slab[type=bottom]");
				b.put(x, 3, 1, x % 2 == 0 ? "sand" : "red_concrete_powder");
				b.put(x, 4, 1, "gravel");
				b.put(x, 5, 1, x % 2 == 0 ? "anvil[facing=north]" : "sand");
			}
			b.put(3, 1, 4, "gravel");
			b.put(3, 2, 4, "torch");
			b.put(4, 1, 4, "sand");
			b.put(4, 2, 4, "cactus");
			b.put(5, 1, 4, "red_sand");
			b.put(5, 2, 4, "dead_bush");
			b.fill(0, 1, 3, 0, 4, 3, "scaffolding[distance=0]");
		});
		// Sugar cane with pistons and observers behind it, water under the front, carrots and wheat.
		FIRST.put("field", b -> {
			b.room(9, 6, 8);
			b.fill(0, 0, 0, 8, 1, 7, "mud_bricks");
			b.fill(1, 1, 3, 7, 1, 3, "water");
			b.fill(1, 1, 2, 7, 1, 2, "sand");
			for (int x = 1; x <= 7; x++) {
				b.put(x, 2, 2, "sugar_cane");
				b.put(x, 3, 1, "piston[facing=south]");
				b.put(x, 2, 1, "mud_bricks");
				b.put(x, 4, 1, "observer[facing=south]");
				b.put(x, 4, 0, "redstone_wire");
				b.put(x, 3, 0, "mud_bricks");
				b.put(x, 1, 4, "farmland[moisture=0]");
				b.put(x, 2, 4, x % 2 == 0 ? "wheat" : "carrots");
				b.put(x, 1, 6, "sand");
				if (x % 2 == 0) b.put(x, 2, 6, "cactus");
			}
		});
		// A ceiling full of things that hang.
		FIRST.put("hanging", b -> {
			b.room(9, 8, 9);
			for (int[] c : new int[][] {{0, 0}, {8, 0}, {0, 8}, {8, 8}}) b.fill(c[0], 0, c[1], c[0], 5, c[1], "dark_oak_fence");
			b.fill(0, 6, 0, 8, 6, 8, "dark_oak_planks");
			String[] hang = {"lantern[hanging=true]", "iron_chain[axis=y]", "bell[attachment=ceiling,facing=east]", "amethyst_cluster[facing=down]", "lever[face=ceiling,facing=west]", "stone_button[face=ceiling,facing=north]",
				"end_rod[facing=down]", "hanging_roots", "spore_blossom", "oak_hanging_sign[rotation=0,attached=false]", "grindstone[face=ceiling,facing=south]", "weeping_vines", "observer[facing=down]", "dispenser[facing=down]", "cherry_trapdoor[facing=west,half=top]", "pointed_dripstone[vertical_direction=down,thickness=tip]"};
			for (int i = 0; i < 16; i++) b.put(1 + i % 4 * 2, 5, 1 + i / 4 * 2, hang[i]);
			b.fill(1, 4, 3, 1, 4, 3, "air");
		});
		// Walls one block apart with a lid, and something at the end of every aisle.
		FIRST.put("maze", b -> {
			b.room(9, 4, 9);
			b.fill(0, 0, 0, 8, 3, 8, "blackstone");
			for (int x = 1; x <= 7; x += 2) b.fill(x, 1, 1, x, 2, 7, "air");
			for (int x = 2; x <= 6; x += 2) b.fill(x, 1, x % 4 == 2 ? 7 : 1, x, 2, x % 4 == 2 ? 7 : 1, "air");
			b.put(1, 1, 1, "ender_chest[facing=south]");
			b.put(1, 2, 1, "wall_torch[facing=south]");
			b.put(7, 1, 1, "blast_furnace[facing=south]");
			b.put(7, 2, 1, "wall_torch[facing=south]");
			b.put(4, 1, 1, "air");
			b.put(3, 1, 4, "red_carpet");
			b.put(5, 1, 4, "red_carpet");
			b.put(8, 1, 1, "air");
			b.put(8, 2, 1, "air");
			b.put(7, 1, 7, "stone_pressure_plate");
		});

		// ---- parts of real farms ----

		// Crafters in rows on a wall, with hoppers behind them that hang in the air.
		SECOND.put("rows", b -> {
			b.room(11, 9, 7);
			b.fill(0, 0, 0, 10, 0, 6, "smooth_stone");
			b.fill(1, 1, 3, 9, 4, 3, "stone_bricks");
			for (int y = 5; y <= 6; y++) for (int x = 1; x <= 9; x++) {
				b.crafter(x, y, 3, "north_up", x % 9);
				b.put(x, y, 4, "hopper[facing=north]");
			}
		});
		// One solid block, and a floor over a floor.
		SECOND.put("cube", b -> b.fill(0, 0, 0, 15, 11, 15, "tnt"));
		SECOND.put("floor", b -> {
			b.fill(0, 0, 0, 23, 0, 23, "stone");
			b.fill(0, 1, 0, 23, 1, 23, "oak_planks");
		});
		// Snow golems: dispensers drop pumpkins on snow, trapdoors hold the golems, lava on signs kills them over hoppers.
		SECOND.put("snowgolem", b -> {
			b.room(11, 11, 9);
			b.fill(0, 0, 0, 10, 0, 8, "smooth_stone");
			b.put(0, 1, 4, "chest[facing=west]");
			for (int x = 1; x <= 9; x++) b.put(x, 1, 4, "hopper[facing=west]");
			b.fill(1, 1, 3, 9, 3, 3, "packed_ice");
			b.fill(1, 1, 5, 9, 3, 5, "glass");
			for (int x = 1; x <= 9; x += 2) b.put(x, 2, 4, "oak_wall_sign[facing=south]");
			for (int x = 2; x <= 8; x += 2) b.put(x, 2, 4, "spruce_trapdoor[facing=south,half=top,open=true]");
			for (int x = 1; x <= 9; x += 2) b.put(x, 3, 4, "lava");
			for (int x = 2; x <= 8; x += 2) b.put(x, 3, 4, "smooth_stone");
			for (int x = 2; x <= 8; x += 3) {
				b.put(x, 4, 4, "snow_block");
				b.put(x, 5, 4, "snow_block");
				b.put(x, 7, 4, "dispenser[facing=down]");
				b.items(x, 7, 4, 0, net.minecraft.world.item.Items.CARVED_PUMPKIN, 16);
				b.put(x, 5, 3, "sticky_piston[facing=south]");
				b.put(x, 4, 3, "sticky_piston[facing=south]");
				b.put(x, 5, 5, "spruce_trapdoor[facing=south,half=bottom,open=true]");
				b.put(x, 4, 5, "spruce_trapdoor[facing=south,half=bottom,open=true]");
				b.put(x, 8, 4, "redstone_wire");
				b.put(x, 7, 3, "redstone_lamp");
			}
			b.put(0, 3, 4, "smooth_stone");
			b.put(10, 3, 4, "smooth_stone");
			for (int x = 1; x <= 9; x++) if (x % 3 != 2) {
				b.put(x, 7, 4, "smooth_stone");
				b.put(x, 8, 4, x % 3 == 0 ? "repeater[facing=west]" : "redstone_wire");
			}
			b.put(10, 7, 4, "smooth_stone");
			b.put(10, 8, 4, "lever[face=floor,facing=east]");
			b.put(9, 9, 6, "air");
		});
		// Iron: a floor of water that runs to a pit, lava on signs over hoppers, villagers in glass with beds.
		SECOND.put("irongolem", b -> {
			b.room(12, 11, 12);
			b.fill(1, 4, 1, 10, 4, 10, "stone_bricks");
			b.fill(0, 5, 0, 11, 6, 11, "stone_bricks");
			b.fill(1, 5, 1, 10, 6, 10, "air");
			b.fill(5, 4, 5, 6, 4, 6, "air");
			b.fill(1, 5, 1, 1, 5, 10, "water");
			b.fill(10, 5, 1, 10, 5, 10, "water");
			b.fill(4, 0, 4, 7, 3, 7, "cobblestone");
			b.fill(5, 0, 5, 6, 3, 6, "air");
			b.fill(5, 0, 5, 6, 0, 6, "stone");
			b.put(5, 1, 5, "hopper[facing=south]");
			b.put(6, 1, 5, "hopper[facing=west]");
			b.put(6, 1, 6, "hopper[facing=west]");
			b.put(5, 1, 6, "hopper[facing=south]");
			b.put(5, 1, 7, "barrel[facing=south]");
			b.fill(5, 0, 8, 5, 0, 8, "stone");
			for (int z = 5; z <= 6; z++) {
				b.put(5, 3, z, "oak_wall_sign[facing=east]");
				b.put(6, 3, z, "oak_wall_sign[facing=west]");
			}
			b.fill(5, 2, 5, 6, 2, 6, "lava");
			b.fill(2, 8, 2, 6, 8, 5, "oak_planks");
			b.fill(2, 9, 2, 6, 9, 5, "glass");
			b.fill(3, 9, 3, 5, 9, 4, "air");
			for (int x = 3; x <= 5; x++) {
				b.put(x, 9, 4, "white_bed[facing=north,part=foot]");
				b.put(x, 9, 3, "white_bed[facing=north,part=head]");
			}
			b.put(4, 7, 4, "oak_fence");
			b.fill(4, 7, 5, 4, 7, 5, "oak_planks");
		});
		// Creepers: two dark floors under trapdoors, dispensers with water that flush them.
		SECOND.put("creeper", b -> {
			b.room(10, 10, 10);
			for (int f = 0; f < 2; f++) {
				int y = 1 + f * 4;
				b.fill(0, y, 0, 9, y + 3, 9, "deepslate_bricks");
				b.fill(1, y + 1, 1, 8, y + 2, 8, "air");
				b.fill(4, y, 4, 5, y, 5, "air");
				for (int x = 1; x <= 8; x++) for (int z = 1; z <= 8; z++) b.put(x, y + 2, z, "dark_oak_trapdoor[facing=" + H[(x + z) % 4] + ",half=top]");
				for (int d = 0; d < 4; d++) b.put(d == 1 ? 9 : d == 3 ? 0 : 4, y + 1, d == 2 ? 9 : d == 0 ? 0 : 4, "dispenser[facing=" + H[(d + 2) % 4] + "]");
				for (int d = 0; d < 4; d++) b.items(d == 1 ? 9 : d == 3 ? 0 : 4, y + 1, d == 2 ? 9 : d == 0 ? 0 : 4, 0, net.minecraft.world.item.Items.WATER_BUCKET, 1);
				b.put(2, y + 1, 2, "white_carpet");
				b.put(7, y + 1, 7, "white_carpet");
			}
		});
		// Sugar cane: rows with pistons and observers back to back, a hopper line with rails under the soil.
		SECOND.put("cane", b -> {
			b.room(10, 8, 9);
			b.fill(0, 0, 0, 9, 0, 8, "smooth_stone");
			b.fill(0, 1, 0, 9, 1, 8, "smooth_stone");
			for (int s = -1; s <= 1; s += 2) for (int x = 1; x <= 8; x++) {
				b.put(x, 1, 4 + s, "hopper[facing=west]");
				b.put(x, 2, 4 + s, "rail[shape=east_west]");
				b.put(x, 3, 4 + s, "dirt");
				b.put(x, 4, 4 + s, "sugar_cane");
				b.put(x, 3, 4 + 2 * s, "smooth_stone");
				b.put(x, 5, 4 + 2 * s, "piston[facing=" + (s < 0 ? "south" : "north") + "]");
				b.put(x, 4, 4 + 2 * s, "smooth_stone");
				b.put(x, 6, 4 + 2 * s, "observer[facing=" + (s < 0 ? "south" : "north") + "]");
				b.put(x, 5, 4 + 3 * s, "smooth_stone");
				b.put(x, 6, 4 + 3 * s, "redstone_wire");
			}
			b.fill(0, 3, 4, 9, 3, 4, "smooth_stone");
			b.fill(1, 3, 4, 8, 3, 4, "water");
			b.fill(0, 2, 4, 9, 2, 4, "smooth_stone");
			b.fill(0, 3, 3, 0, 3, 5, "glass");
			b.fill(9, 3, 3, 9, 3, 5, "glass");
			b.put(0, 1, 3, "barrel[facing=up]");
			b.put(0, 1, 5, "barrel[facing=up]");
		});
		// Kelp: columns of water between glass, pistons half way up, a smoker line below.
		SECOND.put("kelp", b -> {
			b.room(9, 11, 6);
			b.fill(0, 0, 0, 8, 2, 5, "stone");
			b.fill(0, 3, 1, 8, 9, 3, "glass");
			for (int x = 1; x <= 7; x += 2) {
				b.put(x, 2, 2, "dirt");
				b.fill(x, 3, 2, x, 9, 2, "water");
				b.fill(x, 3, 2, x, 5, 2, "kelp_plant");
				b.put(x, 6, 2, "kelp[age=25]");
				b.put(x, 4, 1, "piston[facing=south]");
				b.put(x, 4, 0, "redstone_wire");
				b.put(x, 3, 0, "stone");
				b.put(x, 1, 3, "smoker[facing=south]");
				b.put(x, 2, 3, "hopper[facing=down]");
				b.put(x, 1, 4, "air");
				b.put(x, 0, 3, "hopper[facing=south]");
				b.put(x, 0, 4, "barrel[facing=south]");
				b.put(x, 0, 5, "air");
				b.put(x, 1, 5, "air");
				b.put(x, 2, 4, "air");
				b.put(x, 2, 5, "air");
			}
		});
		// Melons and pumpkins: stems, observers that watch them, pistons and note blocks.
		SECOND.put("melon", b -> {
			b.room(10, 7, 8);
			b.fill(0, 0, 0, 9, 1, 7, "stone_bricks");
			for (int x = 1; x <= 8; x++) {
				b.put(x, 1, 3, "farmland[moisture=0]");
				b.put(x, 2, 3, x % 2 == 0 ? "melon_stem" : "pumpkin_stem");
				b.put(x, 1, 2, "dirt");
				b.put(x, 3, 2, "piston[facing=down]");
				b.put(x, 4, 2, "redstone_wire");
				b.put(x, 4, 3, "observer[facing=down]");
				b.put(x, 3, 3, "glass");
				b.put(x, 5, 3, "note_block");
				b.put(x, 2, 1, "stone_bricks");
				b.put(x, 0, 2, "hopper[facing=west]");
			}
			b.fill(1, 1, 5, 8, 1, 5, "water");
			b.fill(1, 2, 5, 8, 2, 5, "birch_slab[type=top]");
			b.put(0, 0, 2, "chest[facing=west]");
		});
		// Cactus: towers of sand with a cactus and a fence at every level.
		SECOND.put("cactus", b -> {
			b.room(9, 13, 9);
			b.fill(0, 0, 0, 8, 1, 8, "terracotta");
			b.fill(1, 1, 1, 7, 1, 7, "water");
			for (int x = 2; x <= 6; x += 4) for (int z = 2; z <= 6; z += 4) {
				b.fill(x, 1, z, x, 2, z, "terracotta");
				for (int f = 0; f < 3; f++) {
					int y = 3 + 3 * f;
					b.put(x, y - 1, z, "terracotta");
					b.put(x, y, z, "sand");
					b.put(x, y + 1, z, "cactus");
				}
			}
			for (int f = 0; f < 3; f++) for (int x = 2; x <= 6; x += 4) {
				b.fill(x, 5 + 3 * f, 3, x, 5 + 3 * f, 5, "oak_fence");
				if (f < 2) b.put(x, 5 + 3 * f, 2, "terracotta");
				if (f < 2) b.put(x, 5 + 3 * f, 6, "terracotta");
			}
			b.fill(3, 5, 4, 5, 5, 4, "oak_fence");
			b.fill(4, 1, 4, 4, 4, 4, "terracotta");
		});
		// Wool: a cell for each colour with grass, an observer below it and a dispenser with shears.
		SECOND.put("wool", b -> {
			b.room(11, 7, 7);
			String[] c = {"red", "lime", "blue", "yellow", "black"};
			b.fill(0, 0, 0, 10, 2, 6, "smooth_quartz");
			for (int i = 0; i < 5; i++) {
				int x = 1 + 2 * i;
				b.put(x, 2, 3, "grass_block");
				b.put(x, 1, 3, "observer[facing=up]");
				b.put(x, 0, 3, "smooth_quartz");
				b.put(x, 1, 4, "redstone_wire");
				b.put(x, 0, 4, "smooth_quartz");
				b.put(x, 2, 4, "air");
				b.put(x, 1, 5, "air");
				b.fill(x, 2, 5, x, 2, 6, "air");
				b.fill(x, 1, 6, x, 1, 6, "air");
				b.fill(x, 3, 2, x, 4, 2, c[i] + "_stained_glass");
				b.put(x, 3, 4, "dispenser[facing=north]");
				b.items(x, 3, 4, 0, net.minecraft.world.item.Items.SHEARS, 1);
				b.put(x, 4, 4, "glass");
				b.put(x, 5, 3, c[i] + "_wool");
			}
			for (int x = 0; x <= 10; x += 2) b.fill(x, 3, 3, x, 4, 3, "glass");
		});
		// Honey: hives with campfires below, comparators at the back and dispensers in front.
		SECOND.put("honey", b -> {
			b.room(9, 8, 8);
			b.fill(0, 0, 0, 8, 0, 7, "honeycomb_block");
			for (int x = 1; x <= 7; x += 2) {
				b.put(x, 1, 3, "campfire[facing=north,lit=true]");
				b.put(x, 2, 3, "orange_carpet");
				b.put(x, 3, 3, "bee_nest[facing=north]");
				b.put(x, 3, 4, "comparator[facing=north]");
				b.put(x, 2, 4, "honeycomb_block");
				b.put(x, 2, 5, "honeycomb_block");
				b.put(x, 3, 5, "redstone_wire");
				b.put(x, 4, 3, "moss_block");
				b.put(x, 5, 3, "flowering_azalea");
				b.put(x, 3, 1, "dispenser[facing=south]");
				b.items(x, 3, 1, 0, net.minecraft.world.item.Items.GLASS_BOTTLE, 32);
				b.put(x, 2, 1, "honeycomb_block");
				b.put(x, 1, 1, "barrel[facing=up]");
			}
			b.fill(0, 1, 2, 0, 5, 2, "glass_pane");
			b.fill(8, 1, 2, 8, 5, 2, "glass_pane");
			b.fill(0, 6, 1, 8, 6, 5, "glass");
		});
		// A super smelter: three hopper lines over and under two rows of furnaces, rails on top.
		SECOND.put("smelter", b -> {
			b.room(11, 8, 8);
			b.fill(0, 0, 0, 10, 0, 7, "polished_andesite");
			for (int s = 0; s < 2; s++) for (int x = 1; x <= 9; x++) {
				int z = 2 + 3 * s;
				b.put(x, 1, z, "hopper[facing=west]");
				b.put(x, 2, z, (x % 3 == 0 ? "blast_furnace" : "furnace") + "[facing=" + (s == 0 ? "north" : "south") + "]");
				b.put(x, 3, z, "hopper[facing=down]");
				b.put(x, 4, z, "smooth_stone");
				b.put(x, 5, z, x % 4 == 1 ? "powered_rail[shape=east_west]" : "rail[shape=east_west]");
				b.put(x, 2, z + (s == 0 ? 1 : -1), "hopper[facing=" + (s == 0 ? "north" : "south") + "]");
				b.put(x, 3, z + (s == 0 ? 1 : -1), "rail[shape=" + (x == 1 ? (s == 0 ? "south" : "north") + "_east" : x == 9 ? (s == 0 ? "south" : "north") + "_west" : "east_west") + "]");
			}
			b.put(0, 1, 2, "chest[facing=north]");
			b.put(0, 1, 5, "chest[facing=south]");
			b.fill(0, 4, 2, 0, 4, 2, "polished_andesite");
			b.fill(10, 4, 5, 10, 4, 5, "polished_andesite");
		});
		// Nether wart on four terraces of soul sand with hoppers in the steps.
		SECOND.put("wart", b -> {
			b.room(9, 9, 11);
			for (int f = 0; f < 4; f++) {
				b.fill(0, 0, 2 * f + 1, 8, f, 2 * f + 2, "nether_bricks");
				b.fill(0, f + 1, 2 * f + 1, 8, f + 1, 2 * f + 1, "red_nether_bricks");
				for (int x = 1; x <= 7; x++) {
					b.put(x, f + 1, 2 * f + 1, "soul_sand");
					b.put(x, f + 2, 2 * f + 1, "nether_wart");
					b.put(x, f + 1, 2 * f + 2, x == 4 ? "hopper[facing=south]" : "nether_brick_stairs[facing=" + (x < 4 ? "west" : "east") + ",half=bottom]");
				}
				b.put(0, f + 2, 2 * f + 1, "soul_lantern[hanging=false]");
			}
			b.fill(0, 0, 9, 8, 5, 9, "nether_bricks");
		});
		// Chickens: hens over a hopper, a dispenser with eggs, lava over a slab that only the grown ones reach.
		SECOND.put("chicken", b -> {
			b.room(9, 8, 6);
			b.fill(0, 0, 0, 8, 0, 5, "bricks");
			for (int x = 1; x <= 7; x += 2) {
				b.put(x, 1, 1, "chest[facing=north]");
				b.put(x, 1, 2, "hopper[facing=north]");
				b.put(x, 2, 2, "brick_slab[type=bottom]");
				b.fill(x, 2, 1, x, 3, 1, "glass");
				b.put(x, 3, 2, "lava");
				b.fill(x - 1, 1, 2, x - 1, 3, 2, "bricks");
				b.fill(x + 1, 1, 2, x + 1, 3, 2, "bricks");
				b.put(x, 2, 3, "dispenser[facing=north]");
				b.put(x, 3, 3, "hopper[facing=down]");
				b.put(x, 1, 3, "bricks");
				b.put(x, 2, 4, "comparator[facing=north]");
				b.put(x, 1, 4, "bricks");
				b.fill(x, 4, 2, x, 5, 2, "glass");
				b.fill(x, 4, 4, x, 5, 4, "glass");
				b.fill(x - 1, 4, 3, x - 1, 5, 3, "glass");
				b.fill(x + 1, 4, 3, x + 1, 5, 3, "glass");
				b.put(x, 4, 3, "air");
				b.put(x, 6, 3, "oak_trapdoor[facing=north,half=bottom]");
			}
		});
		// Gold: a floor of magma ringed with trapdoors, a turtle egg on sand behind bars.
		SECOND.put("gold", b -> {
			b.room(11, 9, 11);
			b.fill(5, 0, 5, 5, 3, 5, "obsidian");
			b.fill(1, 4, 1, 9, 4, 9, "magma_block");
			for (int i = 1; i <= 9; i++) {
				b.put(i, 4, 0, "crimson_trapdoor[facing=north,half=top,open=true]");
				b.put(i, 4, 10, "crimson_trapdoor[facing=south,half=top,open=true]");
				b.put(0, 4, i, "crimson_trapdoor[facing=west,half=top,open=true]");
				b.put(10, 4, i, "crimson_trapdoor[facing=east,half=top,open=true]");
			}
			b.put(5, 4, 5, "sand");
			b.put(5, 5, 5, "turtle_egg[eggs=1]");
			for (int[] d : STEP) {
				b.put(5 + d[0], 5, 5 + d[1], "iron_bars");
				b.put(5 + d[0], 6, 5 + d[1], "iron_bars");
			}
			b.put(5, 6, 5, "glass");
		});
		// Guardians: soul sand columns that lift, magma that pulls down, sponge and kelp between.
		SECOND.put("guardian", b -> {
			b.room(9, 10, 7);
			b.fill(0, 0, 0, 8, 7, 6, "prismarine_bricks");
			b.fill(1, 1, 1, 7, 7, 5, "air");
			b.fill(1, 0, 1, 7, 0, 5, "dark_prismarine");
			for (int x = 1; x <= 7; x += 3) {
				b.fill(x - 1, 1, 2, x + 1, 6, 4, "glass");
				b.put(x, 0, 3, x == 4 ? "magma_block" : "soul_sand");
				b.fill(x, 1, 3, x, 6, 3, "water");
			}
			b.fill(1, 7, 2, 7, 7, 2, "sponge");
			b.fill(1, 7, 4, 7, 7, 4, "sea_lantern");
		});
		// Lava from dripstone: three floors of cauldrons with a comparator on each.
		SECOND.put("dripstone", b -> {
			b.room(8, 14, 6);
			for (int f = 0; f < 3; f++) {
				int y = 4 * f;
				b.fill(0, y, 0, 7, y, 5, "tuff_bricks");
				for (int x = 1; x <= 6; x += 2) {
					b.put(x, y + 1, 2, "cauldron");
					b.put(x, y + 1, 3, "comparator[facing=north]");
					b.put(x, y + 1, 4, "redstone_wire");
					b.put(x, y + 3, 2, "pointed_dripstone[vertical_direction=down,thickness=tip]");
				}
				b.fill(0, y + 1, 0, 0, y + 3, 0, "tuff_brick_wall");
				b.fill(7, y + 1, 5, 7, y + 3, 5, "tuff_brick_wall");
			}
			b.fill(0, 12, 0, 7, 12, 5, "tuff_bricks");
			b.fill(0, 13, 1, 7, 13, 3, "tuff_bricks");
			for (int x = 1; x <= 6; x += 2) b.put(x, 13, 2, "lava");
		});
		// Crafting line: hoppers into crafters into crafters, droppers below, comparators behind.
		SECOND.put("autocraft", b -> {
			b.room(10, 9, 7);
			b.fill(0, 0, 0, 9, 0, 6, "polished_deepslate");
			for (int i = 0; i < 4; i++) {
				int x = 1 + 2 * i;
				b.put(x, 1, 2, "barrel[facing=up]");
				b.put(x, 2, 2, "hopper[facing=down]");
				b.crafter(x, 3, 2, "down_north", 1, 3, 5, 7);
				b.put(x, 4, 2, "hopper[facing=down]");
				b.crafter(x, 5, 2, "down_south", 0, 1 + i, 8);
				b.put(x, 6, 2, "hopper[facing=down]");
				b.put(x, 7, 2, "chest[facing=north]");
				b.put(x, 3, 3, "comparator[facing=north]");
				b.put(x, 2, 3, "polished_deepslate");
				b.put(x, 3, 4, "redstone_wire");
				b.put(x, 2, 4, "polished_deepslate");
				b.put(x, 5, 3, "comparator[facing=north,mode=subtract]");
				b.put(x, 4, 3, "polished_deepslate");
				b.put(x, 4, 4, "polished_deepslate");
				b.put(x, 5, 4, "repeater[facing=north,delay=" + (i + 1) + "]");
				b.put(x + 1, 3, 2, "redstone_lamp");
				b.put(x + 1, 5, 2, "copper_bulb");
			}
		});
		// Moss and bone meal: composters in a ring of hoppers, dispensers down onto moss.
		SECOND.put("moss", b -> {
			b.room(9, 8, 9);
			b.fill(1, 0, 1, 7, 0, 7, "smooth_basalt");
			b.fill(2, 1, 2, 6, 1, 6, "moss_block");
			b.put(4, 1, 4, "dispenser[facing=up]");
			b.items(4, 1, 4, 0, net.minecraft.world.item.Items.BONE_MEAL, 64);
			b.put(4, 0, 4, "observer[facing=up]");
			for (int[] d : STEP) {
				int x = 4 + 3 * d[0], z = 4 + 3 * d[1];
				b.put(x, 1, z, "barrel[facing=up]");
				b.put(x, 2, z, "hopper[facing=down]");
				b.put(x, 3, z, "composter");
				b.put(x, 4, z, "hopper[facing=down]");
				b.put(x, 5, z, "decorated_pot[facing=north]");
			}
			b.put(2, 2, 2, "moss_carpet");
			b.put(6, 2, 6, "azalea");
			b.put(2, 2, 6, "flowering_azalea");
			b.fill(1, 6, 1, 7, 6, 7, "tinted_glass");
			b.fill(1, 1, 1, 1, 5, 1, "smooth_basalt");
			b.fill(7, 1, 7, 7, 5, 7, "smooth_basalt");
		});
		// A storage hall: double chests over hoppers, item frames left out, shulker boxes and a dropper elevator.
		SECOND.put("storage", b -> {
			b.room(11, 9, 6);
			b.fill(0, 0, 0, 10, 0, 5, "calcite");
			b.fill(0, 1, 0, 10, 7, 0, "calcite");
			for (int y = 1; y <= 5; y += 2) for (int x = 1; x <= 8; x += 2) {
				b.put(x, y + 1, 1, "chest[facing=south,type=right]");
				b.put(x + 1, y + 1, 1, "chest[facing=south,type=left]");
				b.put(x, y, 1, "hopper[facing=" + (y == 1 ? "west" : "down") + "]");
				b.put(x + 1, y, 1, "hopper[facing=west]");
			}
			b.put(0, 1, 1, "barrel[facing=south]");
			for (int y = 1; y <= 6; y++) b.put(10, y, 1, "dropper[facing=up]");
			b.put(10, 7, 1, "hopper[facing=west]");
			b.fill(1, 7, 1, 9, 7, 1, "hopper[facing=west]");
			for (int y = 1; y <= 6; y++) b.put(10, y, 2, y % 2 == 0 ? "observer[facing=up]" : "observer[facing=down]");
			b.put(0, 7, 1, "calcite");
		});
		// Wither roses and skeletons: a tower of roses on soul sand with a fall in the middle and a killing floor.
		SECOND.put("wither", b -> {
			b.room(9, 11, 9);
			b.fill(3, 0, 3, 5, 0, 5, "nether_bricks");
			b.put(4, 1, 4, "hopper[facing=west]");
			b.put(3, 1, 4, "chest[facing=west]");
			b.fill(3, 1, 3, 5, 5, 3, "nether_bricks");
			b.fill(3, 1, 5, 5, 5, 5, "nether_bricks");
			b.fill(5, 1, 4, 5, 5, 4, "nether_bricks");
			b.fill(3, 3, 4, 3, 5, 4, "nether_bricks");
			b.put(3, 2, 4, "nether_brick_slab[type=top]");
			b.fill(1, 6, 1, 7, 6, 7, "soul_sand");
			b.put(4, 6, 4, "air");
			for (int x = 1; x <= 7; x++) for (int z = 1; z <= 7; z++) {
				if (x == 1 || z == 1 || x == 7 || z == 7) b.put(x, 7, z, "nether_brick_wall");
				else if (Math.abs(x - 4) + Math.abs(z - 4) > 1) b.put(x, 7, z, "wither_rose");
			}
			b.fill(1, 10, 1, 7, 10, 7, "nether_brick_slab[type=bottom]");
			for (int[] c : new int[][] {{1, 1}, {1, 7}, {7, 1}, {7, 7}}) b.fill(c[0], 8, c[1], c[0], 9, c[1], "nether_brick_wall");
		});
		// Two flying machines of slime and honey over a tunnel bore's bed, nothing below them.
		SECOND.put("flyer", b -> {
			b.room(12, 10, 9);
			for (int m = 0; m < 2; m++) {
				int z = 2 + 4 * m, y = 5 + 2 * m;
				String g = m == 0 ? "slime_block" : "honey_block";
				b.put(3, y, z, "observer[facing=west]");
				b.put(4, y, z, "sticky_piston[facing=west]");
				b.fill(5, y, z, 6, y, z, g);
				b.put(7, y, z, "piston[facing=east]");
				b.put(8, y, z, g);
				b.put(6, y + 1, z, g);
				b.put(6, y + 2, z, "tnt");
				b.put(5, y, z + 1, g);
				b.put(4, y, z + 1, "observer[facing=east]");
				b.put(8, y - 1, z, "iron_trapdoor[facing=west,half=top]");
			}
			b.fill(1, 0, 1, 10, 0, 7, "obsidian");
		});
	}
}
