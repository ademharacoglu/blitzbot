package dev.adem.autobuilder;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.CrafterBlock;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/** A schematic put at a place in the world. */
public class Plan {
	public final Schematic schematic;
	/** World position of the lowest corner, or of the schematic origin when it comes from Litematica. */
	public BlockPos anchor;
	public Rotation rotation = Rotation.NONE;
	public Mirror mirror = Mirror.NONE;
	private final boolean anchorIsOrigin;

	public final Long2ObjectMap<BlockState> targets = new Long2ObjectOpenHashMap<>();
	public final Long2ObjectMap<int[]> crafterSlots = new Long2ObjectOpenHashMap<>();
	public final Long2ObjectMap<java.util.Map<Integer, Schematic.Stack>> contents = new Long2ObjectOpenHashMap<>();
	/** Everything that gets built, the platform included. */
	public BlockPos min = BlockPos.ZERO, max = BlockPos.ZERO;
	/** The lowest corner of the schematic itself. */
	public BlockPos base = BlockPos.ZERO;
	private BlockPos top = BlockPos.ZERO;
	/** Follows a placement in Litematica. */
	final boolean tracked;

	public Plan(Schematic schematic, BlockPos anchor, Rotation rotation, Mirror mirror, boolean anchorIsOrigin) {
		this.schematic = schematic;
		this.anchor = anchor;
		this.rotation = rotation;
		this.mirror = mirror;
		this.anchorIsOrigin = tracked = anchorIsOrigin;
		rebuild();
	}

	private static final int SIDE = 20;
	private final int[] relief = new int[SIDE * SIDE];

	/** Top view using the highest solid block in each pixel, cached on move or rotation. */
	void preview(net.minecraft.client.gui.GuiGraphicsExtractor g, int x, int y) {
		Flat.box(g, x, y, 24, 24, Flat.DARK);
		for (int i = 0; i < relief.length; i++) {
			if (relief[i] == 0) continue;
			int part = 60 + relief[i] * 40 / 255, colour = Overlay.ACCENT;
			int shade = 0xFF000000 | (colour >> 16 & 255) * part * part / 10000 << 16 | (colour >> 8 & 255) * part * part / 10000 << 8 | (colour & 255) * part * part / 10000;
			int px = x + 2 + i % SIDE, py = y + 2 + i / SIDE;
			int end = i;
			while (end % SIDE < SIDE - 1 && relief[end + 1] == relief[i]) end++;
			g.fill(px, py, px + end - i + 1, py + 1, shade);
			i = end;
		}
	}

	public void rebuild() {
		int x0 = Integer.MAX_VALUE, y0 = x0, z0 = x0, x1 = Integer.MIN_VALUE, y1 = x1, z1 = x1;
		for (long key : schematic.blocks.keySet()) {
			BlockPos p = Schematic.transform(BlockPos.of(key), mirror, rotation);
			x0 = Math.min(x0, p.getX()); y0 = Math.min(y0, p.getY()); z0 = Math.min(z0, p.getZ());
			x1 = Math.max(x1, p.getX()); y1 = Math.max(y1, p.getY()); z1 = Math.max(z1, p.getZ());
		}
		BlockPos offset = anchorIsOrigin ? anchor : anchor.offset(-x0, -y0, -z0);
		min = offset.offset(x0, y0, z0);
		max = offset.offset(x1, y1, z1);
		java.util.Arrays.fill(relief, 0);
		int scale = Math.max(x1 - x0, z1 - z0) + 1;
		targets.clear();
		crafterSlots.clear();
		contents.clear();
		for (Long2ObjectMap.Entry<BlockState> e : schematic.blocks.long2ObjectEntrySet()) {
			BlockPos p = Schematic.transform(BlockPos.of(e.getLongKey()), mirror, rotation).offset(offset);
			targets.put(p.asLong(), e.getValue().mirror(mirror).rotate(rotation));
			if (!e.getValue().isAir()) {
				int x = 2 * (p.getX() - min.getX()) + scale - (x1 - x0 + 1);
				int z = 2 * (p.getZ() - min.getZ()) + scale - (z1 - z0 + 1);
				int left = x * SIDE / (2 * scale), top = z * SIDE / (2 * scale);
				int right = Math.max(left + 1, (x + 2) * SIDE / (2 * scale));
				int bottom = Math.max(top + 1, (z + 2) * SIDE / (2 * scale));
				for (int j = top; j < bottom; j++) for (int i = left; i < right; i++) {
					int index = i + SIDE * j;
					relief[index] = Math.max(relief[index], p.getY() - min.getY() + 1);
				}
			}
		}
		for (int i = 0; i < relief.length; i++) {
			int h = relief[i];
			if (h > 0) relief[i] = Math.max(1, h * 255 / (y1 - y0 + 1));
		}
		base = min;
		top = max;
		addPlatform();
		for (Long2ObjectMap.Entry<int[]> e : schematic.crafterSlots.long2ObjectEntrySet()) {
			crafterSlots.put(Schematic.transform(BlockPos.of(e.getLongKey()), mirror, rotation).offset(offset).asLong(), e.getValue());
		}
		for (var e : schematic.contents.long2ObjectEntrySet()) {
			long key = Schematic.transform(BlockPos.of(e.getLongKey()), mirror, rotation).offset(offset).asLong();
			if (holdsItems(targets.get(key))) contents.put(key, e.getValue());
		}
		int solid = 0, flat = 0;
		for (Long2ObjectMap.Entry<BlockState> e : targets.long2ObjectEntrySet()) {
			if (e.getValue().isAir()) continue;
			solid++;
			if (!full(e.getValue())) continue;
			BlockPos p = BlockPos.of(e.getLongKey());
			int next = 0;
			for (var d : net.minecraft.core.Direction.Plane.HORIZONTAL) if (full(target(p.relative(d)))) next++;
			if (next >= 3) flat++;
		}
		open = solid == 0 ? 0 : flat / (double) solid;
	}

	/** The share of blocks that lie in wide layers of full blocks. Those take little more than a tick each. */
	double open;

	private static boolean full(BlockState s) {
		return s != null && s.isCollisionShapeFullBlock(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
	}

	/** A floor of one block right below the build. */
	private void addPlatform() {
		Config c = AutoBuilder.CONFIG;
		if (c == null || !c.platform) return;
		BlockState floor = platformBlock(c).defaultBlockState();
		int m = c.platformMargin, y = base.getY() - 1;
		min = new BlockPos(base.getX() - m, y, base.getZ() - m);
		max = top.offset(m, 0, m);
		for (int x = min.getX(); x <= max.getX(); x++) for (int z = min.getZ(); z <= max.getZ(); z++) targets.put(BlockPos.asLong(x, y, z), floor);
	}

	static net.minecraft.world.level.block.Block platformBlock(Config c) {
		var id = net.minecraft.resources.Identifier.tryParse(c.platformBlock);
		var b = id == null ? null : net.minecraft.core.registries.BuiltInRegistries.BLOCK.getValue(id);
		return b == null || !makesFloor(b) ? net.minecraft.world.level.block.Blocks.SMOOTH_STONE : b;
	}

	/** Plain full blocks that stay where they are put. */
	static boolean makesFloor(net.minecraft.world.level.block.Block b) {
		BlockState s = b.defaultBlockState();
		return b.asItem() instanceof net.minecraft.world.item.BlockItem && !s.hasBlockEntity() && !(b instanceof net.minecraft.world.level.block.FallingBlock)
			&& !(b instanceof net.minecraft.world.level.block.LeavesBlock) && !(b instanceof net.minecraft.world.level.block.TntBlock) && !s.isSignalSource()
			&& s.isCollisionShapeFullBlock(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
	}

	private static boolean holdsItems(BlockState s) {
		return s != null && (s.getBlock() instanceof ChestBlock || s.getBlock() instanceof BarrelBlock || s.getBlock() instanceof HopperBlock
			|| s.getBlock() instanceof DispenserBlock || s.getBlock() instanceof CrafterBlock);
	}

	public BlockState target(BlockPos pos) {
		return targets.get(pos.asLong());
	}

	public AABB box() {
		return new AABB(min.getX(), min.getY(), min.getZ(), max.getX() + 1, max.getY() + 1, max.getZ() + 1);
	}

	public String sizeText() {
		return (top.getX() - base.getX() + 1) + " x " + (top.getY() - base.getY() + 1) + " x " + (top.getZ() - base.getZ() + 1);
	}
}
