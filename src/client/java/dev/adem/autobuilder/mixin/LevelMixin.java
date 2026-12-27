package dev.adem.autobuilder.mixin;

import dev.adem.autobuilder.Planner;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Lets the planner ask the game what would happen in a half-built world that does not exist yet. */
@Mixin(Level.class)
public class LevelMixin {
	@Inject(method = "getBlockState", at = @At("HEAD"), cancellable = true)
	private void autobuilder$planned(BlockPos pos, CallbackInfoReturnable<BlockState> cir) {
		if (Planner.looking != (Object) this) return;
		BlockState s = Planner.planned(pos);
		if (s != null) cir.setReturnValue(s);
	}

	@Inject(method = "getFluidState", at = @At("HEAD"), cancellable = true)
	private void autobuilder$plannedFluid(BlockPos pos, CallbackInfoReturnable<FluidState> cir) {
		if (Planner.looking != (Object) this) return;
		BlockState s = Planner.planned(pos);
		if (s != null) cir.setReturnValue(s.getFluidState());
	}
}
