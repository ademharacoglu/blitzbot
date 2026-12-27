package dev.adem.autobuilder;

import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.BlockHitResult;

/** Everything the player does with mouse and hands, always on the game's own thread. */
final class Hand {
	private Hand() {}

	private static MultiPlayerGameMode mode() {
		return Minecraft.getInstance().gameMode;
	}

	private static <T> T get(Supplier<T> what) {
		Object[] out = {null};
		Turns.onGame(() -> out[0] = what.get());
		@SuppressWarnings("unchecked") T t = (T) out[0];
		return t;
	}

	static void handleContainerInput(int menu, int slot, int button, ContainerInput how, Player player) {
		Turns.onGame(() -> mode().handleContainerInput(menu, slot, button, how, player));
	}

	static void handleSlotStateChanged(int slot, int menu, boolean on) {
		Turns.onGame(() -> mode().handleSlotStateChanged(slot, menu, on));
	}

	static void handleCreativeModeItemAdd(ItemStack stack, int slot) {
		Turns.onGame(() -> mode().handleCreativeModeItemAdd(stack, slot));
	}

	static InteractionResult useItemOn(LocalPlayer player, InteractionHand hand, BlockHitResult hit) {
		return get(() -> mode().useItemOn(player, hand, hit));
	}

	static InteractionResult useItem(Player player, InteractionHand hand) {
		return get(() -> mode().useItem(player, hand));
	}

	static void releaseUsingItem(Player player) {
		Turns.onGame(() -> mode().releaseUsingItem(player));
	}

	static boolean continueDestroyBlock(BlockPos pos, Direction side) {
		return get(() -> mode().continueDestroyBlock(pos, side));
	}

	static void attack(LocalPlayer player, net.minecraft.world.entity.Entity e) {
		Turns.onGame(() -> {
			mode().attack(player, e);
			player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), true);
		});
	}

	static void stopDestroyBlock() {
		Turns.onGame(() -> {
			if (mode() != null) mode().stopDestroyBlock();
		});
	}

	static void close(LocalPlayer player) {
		Turns.onGame(player::closeContainer);
	}

	static void screen(Screen s) {
		Turns.onGame(() -> Minecraft.getInstance().gui.setScreen(s));
	}
}
