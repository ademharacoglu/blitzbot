package dev.adem.autobuilder;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;

/** Minecraft's own sounds for what the builder does. The blocks themselves already sound when they are placed. */
final class Sounds {
	private Sounds() {}

	private static Bot.Status before = Bot.Status.IDLE;
	private static int tenth, top = Integer.MIN_VALUE, filled, quiet;
	private static boolean fetching;

	/** Once per tick: a sound when the state changes, at every tenth of the build, for finished layers, filled containers and new supplies. */
	static void follow(Bot bot) {
		Bot.Status now = bot.status();
		int at = bot.total == 0 ? 0 : (int) (10L * bot.done / bot.total);
		int layer = bot.layerNow(), full = bot.filledContainers();
		boolean fetch = bot.restocking();
		if (quiet > 0) quiet--;
		if (now != before) {
			switch (now) {
				case RUNNING -> {
					if (before == Bot.Status.IDLE || before == Bot.Status.DONE) {
						play(SoundEvents.BEACON_ACTIVATE, 1.4F, 0.5F);
						top = Integer.MIN_VALUE;
					} else play(SoundEvents.NOTE_BLOCK_PLING.value(), 1.2F, 0.5F);
				}
				case WAITING -> play(SoundEvents.NOTE_BLOCK_CHIME.value(), 0.7F, 0.8F);
				case PAUSED -> play(SoundEvents.NOTE_BLOCK_BASS.value(), 0.8F, 0.6F);
				case DONE -> play(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1, 0.6F);
				default -> {}
			}
			before = now;
		} else if (now == Bot.Status.RUNNING) {
			if (at > tenth && at < 10) play(SoundEvents.EXPERIENCE_ORB_PICKUP, 0.8F + at * 0.08F, 0.35F);
			else if (layer > top && top != Integer.MIN_VALUE && quiet == 0) {
				play(SoundEvents.AMETHYST_BLOCK_CHIME, vary(0.9F + Math.floorMod(layer, 5) * 0.12F), 0.7F);
				quiet = 15;
			} else if (full > filled && quiet == 0) {
				play(SoundEvents.DECORATED_POT_INSERT, vary(1.1F), 0.4F);
				quiet = 6;
			} else if (fetching && !fetch) play(SoundEvents.BUNDLE_INSERT, vary(1), 0.6F);
		}
		if (now == Bot.Status.RUNNING) top = Math.max(top, layer);
		filled = full;
		fetching = fetch;
		tenth = at;
	}

	/** Repeated sounds never come twice the same. */
	private static float vary(float pitch) {
		return pitch * (0.96F + (float) Math.random() * 0.08F);
	}

	static void menu(boolean open) {
		play(open ? SoundEvents.SPYGLASS_USE : SoundEvents.SPYGLASS_STOP_USING, 1.1F, 0.6F);
	}

	static void page() {
		play(SoundEvents.BOOK_PAGE_TURN, vary(1.15F), 0.7F);
	}

	static void flip(boolean on) {
		play(on ? SoundEvents.COPPER_BULB_TURN_ON : SoundEvents.COPPER_BULB_TURN_OFF, vary(1), 0.8F);
	}

	static void slide(double at) {
		play(SoundEvents.NOTE_BLOCK_HAT.value(), 0.8F + (float) at, 0.4F);
	}

	static void turn() {
		play(SoundEvents.ITEM_FRAME_ROTATE_ITEM, vary(1), 0.8F);
	}

	static void loaded() {
		play(SoundEvents.UI_CARTOGRAPHY_TABLE_TAKE_RESULT, 1, 0.8F);
	}

	/** A placement from Litematica was taken over. */
	static void tracked() {
		play(SoundEvents.LODESTONE_COMPASS_LOCK, 1.1F, 0.7F);
	}

	static void error() {
		play(SoundEvents.NOTE_BLOCK_DIDGERIDOO.value(), 0.7F, 0.6F);
	}

	static void play(SoundEvent sound, float pitch, float volume) {
		Config c = AutoBuilder.CONFIG;
		if (c.sounds && c.volume > 0) Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(sound, pitch, volume * c.volume / 100));
	}
}
