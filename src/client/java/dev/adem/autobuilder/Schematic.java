package dev.adem.autobuilder;

import com.mojang.serialization.Dynamic;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.util.datafix.fixes.References;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;

/** A parsed .litematic file. Positions are relative to the schematic origin, exactly as Litematica stores them. */
public class Schematic {
	public final String name;
	/** Every cell of every region, air included. */
	public final Long2ObjectMap<BlockState> blocks = new Long2ObjectOpenHashMap<>();
	/** Crafter position to its disabled slots. */
	public final Long2ObjectMap<int[]> crafterSlots = new Long2ObjectOpenHashMap<>();
	/** Container position to its stacks per slot. */
	public final Long2ObjectMap<Map<Integer, Stack>> contents = new Long2ObjectOpenHashMap<>();
	public int solidCount;

	public record Stack(Item item, int count) {}

	private Schematic(String name) {
		this.name = name;
	}

	public static Schematic of(String name, Long2ObjectMap<BlockState> blocks) {
		Schematic out = new Schematic(name);
		out.blocks.putAll(blocks);
		for (BlockState s : out.blocks.values()) if (!s.isAir()) out.solidCount++;
		return out;
	}

	public static Schematic load(Path file, HolderGetter<Block> blockLookup) throws IOException {
		CompoundTag root = NbtIo.readCompressed(file, NbtAccounter.uncompressedQuota());
		CompoundTag regions = root.getCompound("Regions").orElseThrow(() -> new IOException("Not a .litematic file (no Regions)"));
		int dataVersion = root.getIntOr("MinecraftDataVersion", 0);
		String fileName = file.getFileName().toString();
		Schematic out = new Schematic(fileName.replaceFirst("(?i)\\.litematic$", ""));
		for (String key : regions.keySet()) out.readRegion(regions.getCompoundOrEmpty(key), dataVersion, blockLookup);
		for (BlockState s : out.blocks.values()) if (!s.isAir()) out.solidCount++;
		if (out.solidCount == 0) throw new IOException("The schematic is empty");
		return out;
	}

	private long decoded;
	private int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
	private int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;

	private static int origin(int start, int span, int bits) throws IOException {
		long end = (long) start + span - Integer.signum(span);
		long bound = 1L << (bits - 1);
		if (span == 0 || Math.min(start, end) < -bound || Math.max(start, end) >= bound)
			throw new IOException("Invalid region size or coordinate outside Minecraft's range");
		return (int) Math.min(start, end);
	}

	private void readRegion(CompoundTag region, int dataVersion, HolderGetter<Block> lookup) throws IOException {
		CompoundTag size = region.getCompoundOrEmpty("Size");
		CompoundTag position = region.getCompoundOrEmpty("Position");
		int sx = size.getIntOr("x", 0), sy = size.getIntOr("y", 0), sz = size.getIntOr("z", 0);
		int ax = Math.abs(sx), ay = Math.abs(sy), az = Math.abs(sz);
		// A negative size means the region extends backwards from its position.
		int ox = origin(position.getIntOr("x", 0), sx, BlockPos.PACKED_HORIZONTAL_LENGTH);
		int oy = origin(position.getIntOr("y", 0), sy, BlockPos.PACKED_Y_LENGTH);
		int oz = origin(position.getIntOr("z", 0), sz, BlockPos.PACKED_HORIZONTAL_LENGTH);
		minX = Math.min(minX, ox); maxX = Math.max(maxX, ox + ax - 1);
		minY = Math.min(minY, oy); maxY = Math.max(maxY, oy + ay - 1);
		minZ = Math.min(minZ, oz); maxZ = Math.max(maxZ, oz + az - 1);
		// Both the per-cell maps and the padded planner grid must fit, even for widely separated regions.
		long heap = Runtime.getRuntime().maxMemory();
		long budget = Math.min(Integer.MAX_VALUE, heap / 256);
		if (ax > (budget - decoded) / ay / az || maxX - minX + 7L > Math.min(Integer.MAX_VALUE, heap / 32) / (maxY - minY + 7L) / (maxZ - minZ + 7L))
			throw new IOException("Schematic is too large for this game. Split it into smaller regions.");
		decoded += (long) ax * ay * az;

		ListTag paletteTag = region.getListOrEmpty("BlockStatePalette");
		BlockState[] palette = new BlockState[paletteTag.size()];
		int current = SharedConstants.getCurrentVersion().dataVersion().version();
		for (int i = 0; i < palette.length; i++) {
			CompoundTag entry = paletteTag.getCompoundOrEmpty(i);
			if (dataVersion > 0 && dataVersion < current) {
				entry = (CompoundTag) DataFixers.getDataFixer()
					.update(References.BLOCK_STATE, new Dynamic<>(NbtOps.INSTANCE, entry), dataVersion, current).getValue();
			}
			// 26.3 reads id/properties. Legacy files without a usable data version
			// can still have Name/Properties after the data-fixer step.
			if (!entry.contains("id") && entry.contains("Name")) {
				entry.putString("id", entry.getStringOr("Name", ""));
				if (!entry.contains("properties") && entry.contains("Properties"))
					entry.put("properties", entry.getCompoundOrEmpty("Properties"));
			}
			palette[i] = NbtUtils.readBlockState(lookup, entry);
			String id = entry.getStringOr("id", "");
			if (palette[i].is(Blocks.AIR) && !id.equals("minecraft:air") && !id.equals("air"))
				throw new IOException("Unknown or missing block in palette at " + i + " (" + id + ")");
		}

		long[] data = region.getLongArray("BlockStates").orElse(new long[0]);
		int bits = Math.max(2, Integer.SIZE - Integer.numberOfLeadingZeros(palette.length - 1));
		long volume = (long) ax * ay * az;
		if (palette.length == 0 || data.length * 64L < volume * bits) throw new IOException("Damaged region data");
		long mask = (1L << bits) - 1;
		long index = 0;
		for (int y = 0; y < ay; y++) {
			for (int z = 0; z < az; z++) {
				for (int x = 0; x < ax; x++, index++) {
					// Litematica packs entries tightly, so one may span two longs.
					long bit = index * bits;
					int word = (int) (bit >>> 6), shift = (int) (bit & 63);
					long value = data[word] >>> shift;
					if (shift + bits > 64) value |= data[word + 1] << (64 - shift);
					int id = (int) (value & mask);
					if (id >= palette.length) throw new IOException("Invalid palette index " + id + " at cell " + index);
					BlockState state = palette[id];
					long key = BlockPos.asLong(ox + x, oy + y, oz + z);
					// Overlapping regions: never let air erase a block.
					if (!state.isAir() || !blocks.containsKey(key)) blocks.put(key, state);
				}
			}
		}

		ListTag tiles = region.getListOrEmpty("TileEntities");
		for (int i = 0; i < tiles.size(); i++) {
			CompoundTag tile = tiles.getCompoundOrEmpty(i);
			int x = tile.getIntOr("x", -1), y = tile.getIntOr("y", -1), z = tile.getIntOr("z", -1);
			if (x < 0 || x >= ax || y < 0 || y >= ay || z < 0 || z >= az) throw new IOException("Container outside its region");
			long key = BlockPos.asLong(ox + x, oy + y, oz + z);
			int[] slots = tile.getIntArray("disabled_slots").orElse(null);
			if (slots != null && slots.length > 0) {
				for (int slot : slots) if (slot < 0 || slot >= 9) throw new IOException("Invalid crafter slot " + slot);
				if (blocks.get(key).is(Blocks.CRAFTER)) crafterSlots.put(key, slots);
			}
			Map<Integer, Stack> stacks = new TreeMap<>();
			ListTag items = tile.getListOrEmpty("Items");
			for (int j = 0; j < items.size(); j++) {
				CompoundTag stack = items.getCompoundOrEmpty(j);
				Identifier id = Identifier.tryParse(stack.getStringOr("id", ""));
				Item item = id == null ? Items.AIR : BuiltInRegistries.ITEM.getValue(id);
				// "Count" is how versions before 1.20.5 wrote it.
				int count = stack.getIntOr("count", stack.getIntOr("Count", 1));
				if (count <= 0) continue;
				int slot = stack.getIntOr("Slot", -1);
				if (slot < 0 || slot > 255 || stacks.containsKey(slot)) throw new IOException("Invalid or duplicate inventory slot " + slot);
				if (item == null || item == Items.AIR) throw new IOException("Unknown item in inventory slot " + slot + " (" + id + ")");
				if (!Stock.isBox(item.getDefaultInstance())) stacks.put(slot, new Stack(item, Math.min(count, item.getDefaultMaxStackSize())));
			}
			if (!stacks.isEmpty()) contents.put(key, stacks);
		}
	}

	/** Mirror first, then rotate: the same order Litematica uses. */
	public static BlockPos transform(BlockPos p, Mirror mirror, Rotation rotation) {
		int x = p.getX(), z = p.getZ();
		if (mirror == Mirror.LEFT_RIGHT) z = -z;
		if (mirror == Mirror.FRONT_BACK) x = -x;
		return switch (rotation) {
			case CLOCKWISE_90 -> new BlockPos(-z, p.getY(), x);
			case CLOCKWISE_180 -> new BlockPos(-x, p.getY(), -z);
			case COUNTERCLOCKWISE_90 -> new BlockPos(z, p.getY(), -x);
			default -> new BlockPos(x, p.getY(), z);
		};
	}
}
