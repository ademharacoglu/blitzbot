package dev.adem.autobuilder;

import dev.adem.autobuilder.mixin.BlockItemInvoker;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.LiquidBlockContainer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Finds the click that gives a wanted block state. It does not know rules per block: it asks the game itself what each
 * possible click (face, spot on the face, look direction, sneaking) would place, and takes the first that is right.
 */
public final class Placer {
	private Placer() {}

	public record Click(BlockHitResult hit, float yaw, float pitch, boolean sneak) {}

	private static final double[][] SPOTS = {{0.5, 0.5}, {0.5, 0.2}, {0.5, 0.8}, {0.2, 0.5}, {0.8, 0.5}, {0.2, 0.2}, {0.8, 0.8}, {0.2, 0.8}, {0.8, 0.2}};
	private static final float[] PITCHES = {0, 89, -89};

	public static Click find(LocalPlayer player, ItemStack stack, BlockPos pos, BlockState want, boolean airPlace) {
		return find(player, player.getEyePosition(), stack, pos, want, airPlace);
	}

	/** The same for a player whose eyes would be somewhere else. */
	static Click find(LocalPlayer player, Vec3 eye, ItemStack stack, BlockPos pos, BlockState want, boolean airPlace) {
		if (!(stack.getItem() instanceof BlockItem item)) return null;
		Level level = player.level();
		BlockState before = level.getBlockState(pos);
		List<BlockHitResult> hits = new ArrayList<>();
		boolean partial = before.getBlock() == want.getBlock();
		if (partial || !before.isAir()) spots(hits, player, eye, pos, null);
		for (Direction side : Direction.values()) {
			BlockPos neighbour = pos.relative(side);
			BlockState ns = level.getBlockState(neighbour);
			if (ns.canBeReplaced() || ns.getShape(level, neighbour).isEmpty()) continue;
			spots(hits, player, eye, neighbour, side.getOpposite());
		}
		if (!partial && airPlace && before.canBeReplaced()) addAirHits(hits, player, pos);

		boolean fineRotation = want.hasProperty(BlockStateProperties.ROTATION_16);
		Eyes probe = Eyes.of(player);
		// First as the player really looks at that spot. Only when no spot gives the wanted direction, look the way it needs.
		for (int pass = 0; pass < 2; pass++) {
			for (BlockHitResult hit : hits) {
				boolean plain = hit.getBlockPos().equals(pos) ? before.canBeReplaced() : isPlain(level, hit.getBlockPos());
				float[] natural = lookAt(eye, hit.getLocation());
				for (int s = 0; s < (plain ? 2 : 1); s++) {
					boolean sneak = s == 0;
					probe.sneak(sneak);
					if (pass == 0) {
						if (gives(probe, item, stack, hit, natural[0], natural[1], level, pos, before, want, false)) return new Click(hit, natural[0], natural[1], sneak);
						continue;
					}
					int yaws = fineRotation ? 16 : 4;
					for (int y = 0; y < yaws; y++) {
						float yaw = Mth.wrapDegrees(y * 360F / yaws);
						for (float pitch : PITCHES) {
							if (gives(probe, item, stack, hit, yaw, pitch, level, pos, before, want, false)) return new Click(hit, yaw, pitch, sneak);
							if (fineRotation) break;
						}
					}
				}
			}
		}
		return null;
	}

	/** So close to the middle of the block that the server may round it to the other half. */
	private static boolean onTheLine(BlockHitResult hit, BlockState want) {
		Vec3 p = hit.getLocation();
		if (want.hasProperty(BlockStateProperties.DOOR_HINGE)) return middle(p.x) && middle(p.z);
		return (want.hasProperty(BlockStateProperties.HALF) || want.hasProperty(BlockStateProperties.SLAB_TYPE)) && hit.getDirection().getAxis().isHorizontal() && middle(p.y);
	}

	private static boolean middle(double v) {
		return Math.abs(Mth.frac(v) - 0.5) < 0.01;
	}

	private static boolean gives(Eyes player, BlockItem item, ItemStack stack, BlockHitResult hit, float yaw, float pitch,
			Level level, BlockPos pos, BlockState before, BlockState want, boolean solid) {
		if (onTheLine(hit, want)) return false;
		player.setYRot(yaw);
		player.setXRot(pitch);
		BlockPlaceContext ctx = solid ? new OnSolid(player, stack, hit) : new BlockPlaceContext(player, InteractionHand.MAIN_HAND, stack, hit);
		if (!ctx.canPlace()) return false;
		ctx = item.updatePlacementContext(ctx);
		if (ctx == null || !ctx.getClickedPos().equals(pos)) return false;
		BlockState result = ((BlockItemInvoker) item).autobuilder$getPlacementState(ctx);
		return result != null && States.acceptable(level, pos, before, result, want);
	}

	/**
	 * These turn towards the player's head, and the server moves the head one tick after the look direction arrives. So the
	 * player has to look the right way for a moment before the click.
	 */
	static boolean needsSteadyLook(BlockState want) {
		return switch (want.getBlock()) {
			case net.minecraft.world.level.block.DispenserBlock b -> true;
			case net.minecraft.world.level.block.ObserverBlock b -> true;
			case net.minecraft.world.level.block.piston.PistonBaseBlock b -> true;
			case net.minecraft.world.level.block.BarrelBlock b -> true;
			case net.minecraft.world.level.block.CrafterBlock b -> true;
			case net.minecraft.world.level.block.CommandBlock b -> true;
			// These hang on the wall the player looks at.
			case net.minecraft.world.level.block.MultifaceBlock b -> true;
			case net.minecraft.world.level.block.VineBlock b -> true;
			case net.minecraft.world.level.block.LadderBlock b -> true;
			case net.minecraft.world.level.block.WallTorchBlock b -> true;
			case net.minecraft.world.level.block.RedstoneWallTorchBlock b -> true;
			case net.minecraft.world.level.block.WallSignBlock b -> true;
			case net.minecraft.world.level.block.TripWireHookBlock b -> true;
			case net.minecraft.world.level.block.CocoaBlock b -> true;
			case net.minecraft.world.level.block.FaceAttachedHorizontalDirectionalBlock b -> true;
			default -> false;
		};
	}

	/** This click also gives the wanted block with the way the player looks right now. */
	static boolean worksNow(LocalPlayer player, ItemStack stack, Click click, BlockPos pos, BlockState want) {
		return worksNow(player, stack, click, pos, want, player.getYRot());
	}

	static boolean worksNow(LocalPlayer player, ItemStack stack, Click click, BlockPos pos, BlockState want, float yaw) {
		if (!(stack.getItem() instanceof BlockItem item)) return false;
		Level level = player.level();
		return gives(Eyes.of(player).sneak(click.sneak()), item, stack, click.hit(), yaw, player.getXRot(), level, pos, level.getBlockState(pos), want, false);
	}

	/** Clicking it without sneaking cannot open or change anything. */
	static boolean isPlain(Level level, BlockPos pos) {
		BlockState s = level.getBlockState(pos);
		return !s.hasBlockEntity() && s.getMenuProvider(level, pos) == null && s.isCollisionShapeFullBlock(level, pos);
	}

	/** A click on a block that is not there yet. */
	private static final class OnSolid extends BlockPlaceContext {
		OnSolid(Eyes player, ItemStack stack, BlockHitResult hit) {
			super(player, InteractionHand.MAIN_HAND, stack, hit);
			replaceClicked = false;
		}
	}

	/** Would a block beside {@code pos}, on its side {@code d}, give something to click on that places it right? */
	static boolean wouldHelp(LocalPlayer player, Vec3 eye, ItemStack stack, BlockPos pos, Direction d, BlockState want) {
		if (!(stack.getItem() instanceof BlockItem item)) return false;
		Level level = player.level();
		BlockPos helper = pos.relative(d);
		Direction face = d.getOpposite();
		Eyes probe = Eyes.of(player).sneak(player.isShiftKeyDown());
		for (double[] s : SPOTS) {
			Vec3 aim = onFace(face, s).add(helper.getX(), helper.getY(), helper.getZ());
			if (!faces(eye, aim, face) || eye.distanceTo(aim) > player.blockInteractionRange()) continue;
			if (level.clip(new ClipContext(eye, aim, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player)).getType() != HitResult.Type.MISS) continue;
			float[] look = lookAt(eye, aim);
			if (gives(probe, item, stack, new BlockHitResult(aim, face, helper, false), look[0], look[1], level, pos, level.getBlockState(pos), want, true)) return true;
		}
		return false;
	}

	private static boolean faces(Vec3 eye, Vec3 onFace, Direction face) {
		return (eye.x - onFace.x) * face.getStepX() + (eye.y - onFace.y) * face.getStepY() + (eye.z - onFace.z) * face.getStepZ() > 0.01;
	}

	/** Every spot of a block the player can really see and reach from {@code eye}: on one face, or on all when {@code only} is null. */
	private static boolean spots(List<BlockHitResult> out, LocalPlayer player, Vec3 eye, BlockPos block, Direction only) {
		Level level = player.level();
		double range = player.blockInteractionRange();
		if (new net.minecraft.world.phys.AABB(block).distanceToSqr(eye) > range * range) return false;
		net.minecraft.world.phys.shapes.VoxelShape shape = level.getBlockState(block).getShape(level, block);
		if (shape.isEmpty()) return false;
		net.minecraft.world.phys.AABB b = shape.bounds();
		boolean any = false;
		for (Direction face : FACES) {
			if (only != null && face != only) continue;
			for (double[] s : SPOTS) {
				Vec3 f = onFace(face, s);
				Vec3 aim = new Vec3(block.getX() + Mth.lerp(f.x, b.minX, b.maxX), block.getY() + Mth.lerp(f.y, b.minY, b.maxY), block.getZ() + Mth.lerp(f.z, b.minZ, b.maxZ));
				if (!faces(eye, aim, face)) break;
				Vec3 way = aim.subtract(eye);
				if (way.length() > range) continue;
				// Hoppers are hollow on top and narrow below, so there the line goes on to the bowl or the spout.
				BlockHitResult hit = level.clip(new ClipContext(eye, aim.add(way.normalize().scale(0.7)), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
				if (hit.getType() != HitResult.Type.BLOCK || !hit.getBlockPos().equals(block) || only != null && hit.getDirection() != only || hit.getLocation().distanceTo(eye) > range) continue;
				if (out == null) return true;
				out.add(hit);
				any = true;
			}
		}
		return any;
	}

	private static final Direction[] FACES = {Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST, Direction.DOWN};

	/** A spot of this block that is in plain sight, or null. */
	static BlockHitResult visible(LocalPlayer player, Vec3 eye, BlockPos pos) {
		List<BlockHitResult> hits = new ArrayList<>();
		return spots(hits, player, eye, pos, null) ? hits.getFirst() : null;
	}

	static boolean sees(LocalPlayer player, Vec3 eye, BlockPos pos) {
		return spots(null, player, eye, pos, null);
	}

	/** Something to click on for placing a block at {@code pos} can be seen from {@code eye}. */
	static boolean canClick(LocalPlayer player, Vec3 eye, BlockPos pos) {
		Level level = player.level();
		if (sees(player, eye, pos)) return true;
		for (Direction side : FACES) {
			BlockPos n = pos.relative(side);
			if (!level.getBlockState(n).canBeReplaced() && spots(null, player, eye, n, side.getOpposite())) return true;
		}
		return false;
	}

	/** The crosshair is on this block. */
	static boolean facing(LocalPlayer player, BlockPos pos) {
		BlockHitResult hit = ray(player, player.getEyePosition(), new float[] {player.getYRot(), player.getXRot()}, ClipContext.Fluid.NONE);
		return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(pos);
	}

	private static void addAirHits(List<BlockHitResult> out, LocalPlayer player, BlockPos block) {
		if (!player.isWithinBlockInteractionRange(block, 0)) return;
		for (Direction face : FACES) for (double[] s : SPOTS) out.add(new BlockHitResult(onFace(face, s).add(block.getX(), block.getY(), block.getZ()), face, block, false));
	}

	private static Vec3 onFace(Direction face, double[] s) {
		double plane = face.getAxisDirection() == Direction.AxisDirection.POSITIVE ? 1 : 0;
		return switch (face.getAxis()) {
			case X -> new Vec3(plane, s[1], s[0]);
			case Y -> new Vec3(s[0], plane, s[1]);
			case Z -> new Vec3(s[0], s[1], plane);
		};
	}

	/** Performs a click. The server gets the exact look direction; the camera itself stays where it is. */
	record Sent(net.minecraft.world.level.block.Block block, long at) {}
	static final java.util.Map<BlockPos, Sent> sent = new java.util.HashMap<>();
	static final java.util.ArrayDeque<String> trail = new java.util.ArrayDeque<>();
	static long count;

	static void note(String what) {
		trail.add(count + " " + what);
		if (trail.size() > 14) trail.poll();
	}

	private static int sureCount, sureSlot;
	private static net.minecraft.world.item.Item sureItem;

	/** How many blocks the hand really holds. While placing fast, every answer of the server shows the count of a few clicks ago. */
	static int sure(LocalPlayer player) {
		ItemStack s = player.getMainHandItem();
		int since = player.tickCount - usedAt;
		boolean old = since < 0 || since > 2 + Stock.ping(player) || sureSlot != player.getInventory().getSelectedSlot() || sureItem != s.getItem();
		return old ? s.getCount() : Math.min(s.getCount(), sureCount);
	}

	public static boolean perform(Minecraft mc, Click click) {
		LocalPlayer player = mc.player;
		int sure = sure(player);
		sureItem = player.getMainHandItem().getItem();
		sureSlot = player.getInventory().getSelectedSlot();
		usedAt = player.tickCount;
		BlockPos at = player.level().getBlockState(click.hit().getBlockPos()).canBeReplaced() ? click.hit().getBlockPos() : click.hit().getBlockPos().relative(click.hit().getDirection());
		net.minecraft.world.level.block.Block held = net.minecraft.world.level.block.Block.byItem(player.getMainHandItem().getItem());
		note("put " + held + " slot " + player.getInventory().getSelectedSlot() + " at " + at.toShortString() + " on " + click.hit().getBlockPos().toShortString() + " menu " + player.containerMenu.containerId);
		if (held != net.minecraft.world.level.block.Blocks.AIR && player.level().getBlockState(at).canBeReplaced()) sent.put(at, new Sent(held, count));
		float oldYaw = player.getYRot(), oldPitch = player.getXRot();
		Input oldKeys = player.input.keyPresses;
		Input keys = withShift(oldKeys, click.sneak());
		player.setYRot(click.yaw());
		player.setXRot(click.pitch());
		player.input.keyPresses = keys;
		player.connection.send(new ServerboundMovePlayerPacket.Rot(click.yaw(), click.pitch(), player.onGround(), player.horizontalCollision));
		player.connection.send(new ServerboundPlayerInputPacket(keys));
		InteractionResult result = Hand.useItemOn(player, InteractionHand.MAIN_HAND, click.hit());
		sureCount = result.consumesAction() && held != net.minecraft.world.level.block.Blocks.AIR && player.level().getBlockState(at).is(held) ? sure - 1 : sure;
		if (result.consumesAction()) player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
		player.input.keyPresses = oldKeys;
		player.connection.send(new ServerboundPlayerInputPacket(player.getLastSentInput()));
		player.setYRot(oldYaw);
		player.setXRot(oldPitch);
		return result.consumesAction();
	}

	/** A click that uses the block itself, such as opening a box or setting a repeater. */
	public static boolean interact(Minecraft mc, BlockPos pos) {
		BlockHitResult hit = visible(mc.player, mc.player.getEyePosition(), pos);
		if (hit == null) return false;
		float[] look = lookAt(mc.player.getEyePosition(), hit.getLocation());
		boolean keepShift = mc.player.isShiftKeyDown() && mc.player.getMainHandItem().isEmpty() && mc.player.getOffhandItem().isEmpty();
		return perform(mc, new Click(hit, look[0], look[1], keepShift));
	}

	/** Look direction from which a bucket would put its fluid into {@code pos}, or null. */
	public static float[] aimBucket(LocalPlayer player, Vec3 eye, BlockPos pos, boolean water) {
		Level level = player.level();
		double range = player.blockInteractionRange();
		if (eye.distanceTo(Vec3.atCenterOf(pos)) > range + 1) return null;
		boolean container = water && level.getBlockState(pos).getBlock() instanceof LiquidBlockContainer c0 && c0.canPlaceLiquid(player, level, pos, level.getBlockState(pos), net.minecraft.world.level.material.Fluids.WATER);
		// Prefer a solid back wall over the thin outline of the plant below the pour.
		if (!container && water) {
			for (Direction side : Direction.values()) {
				BlockPos support = pos.relative(side);
				if (!level.getBlockState(support).isCollisionShapeFullBlock(level, support) || level.getBlockState(support).getBlock() instanceof LiquidBlockContainer) continue;
				float[] look = lookAt(eye, Vec3.atCenterOf(pos).relative(side, 0.5));
				BlockHitResult hit = ray(player, eye, look, ClipContext.Fluid.NONE);
				if (hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(support) && hit.getDirection() == side.getOpposite()) return look;
			}
		}
		for (Direction side : Direction.values()) {
			for (double[] s : SPOTS) {
				Vec3 spot = onFace(side, s);
				// Aim into a waterloggable block itself, otherwise at the neighbour's face seen through the empty cell.
				Vec3 aim = (container ? spot.lerp(new Vec3(0.5, 0.5, 0.5), 0.4) : spot).add(pos.getX(), pos.getY(), pos.getZ());
				float[] look = lookAt(eye, aim);
				BlockHitResult hit = ray(player, eye, look, ClipContext.Fluid.NONE);
				if (hit.getType() != HitResult.Type.BLOCK) continue;
				BlockPos at = hit.getBlockPos();
				if (container) {
					if (at.equals(pos)) return look;
				} else if (at.relative(hit.getDirection()).equals(pos) && !(water && takesWater(level, at))) {
					return look;
				}
			}
		}
		return null;
	}

	/** Water used on this block goes into it, or like with kelp washes it away, instead of filling the cell beside it. */
	private static boolean takesWater(Level level, BlockPos at) {
		BlockState s = level.getBlockState(at);
		return s.getBlock() instanceof LiquidBlockContainer c && (!s.isSolid() || c.canPlaceLiquid(null, level, at, s, net.minecraft.world.level.material.Fluids.WATER));
	}

	/** Look direction from which an empty bucket would pick up the source at {@code pos}, or null. */
	public static float[] aimScoop(LocalPlayer player, Vec3 eye, BlockPos pos) {
		float[] look = lookAt(eye, Vec3.atCenterOf(pos).add(0, 0.3, 0));
		BlockHitResult hit = ray(player, eye, look, ClipContext.Fluid.SOURCE_ONLY);
		return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(pos) ? look : null;
	}

	private static BlockHitResult ray(LocalPlayer player, Vec3 eye, float[] look, ClipContext.Fluid fluid) {
		Vec3 end = eye.add(Vec3.directionFromRotation(look[1], look[0]).scale(player.blockInteractionRange()));
		return player.level().clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, fluid, player));
	}

	/** Tick of the last click with the held item. */
	static int usedAt = -1000;

	public static void useItem(Minecraft mc, float[] look) {
		usedAt = mc.player.tickCount;
		LocalPlayer player = mc.player;
		float oldYaw = player.getYRot(), oldPitch = player.getXRot();
		player.setYRot(look[0]);
		player.setXRot(look[1]);
		if (Hand.useItem(player, InteractionHand.MAIN_HAND).consumesAction()) player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
		player.setYRot(oldYaw);
		player.setXRot(oldPitch);
	}

	public static float[] lookAt(Vec3 from, Vec3 to) {
		Vec3 d = to.subtract(from);
		double flat = Math.sqrt(d.x * d.x + d.z * d.z);
		return new float[] {(float) Mth.wrapDegrees(Math.toDegrees(Math.atan2(d.z, d.x)) - 90), (float) -Math.toDegrees(Math.atan2(d.y, flat))};
	}

	private static Input withShift(Input in, boolean shift) {
		return new Input(in.forward(), in.backward(), in.left(), in.right(), in.jump(), shift, in.sprint());
	}
}
