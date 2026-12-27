package dev.adem.autobuilder.mixin;

import dev.adem.autobuilder.AutoBuilder;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MouseHandler.class)
public class MouseHandlerMixin {
	/** Runs once per frame, exactly where the mouse turns the view. */
	@Inject(method = "handleAccumulatedMovement", at = @At("TAIL"))
	private void autobuilder$camera(CallbackInfo ci) {
		if (AutoBuilder.BOT != null) AutoBuilder.BOT.frame();
	}
}
