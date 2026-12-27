package dev.adem.autobuilder;

import net.minecraft.world.level.block.Block;
import net.minecraft.core.registries.Registries;
import net.minecraft.core.HolderGetter;
import net.minecraft.client.Minecraft;
import java.io.IOException;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class AutoBuilder implements ClientModInitializer {
	public static final Logger LOG = LoggerFactory.getLogger("blitzbot");
	public static Config CONFIG;
	public static Bot BOT;
	public static KeyMapping menuKey, toggleKey, pauseKey, boxesKey;

	/** The placement seen in Litematica, and the one the builder took over last. */
	private static String seen, adopted;
	/** How often in a row the placement was the same, and the one that could not be read. */
	private static int still;
	private static String refused, loadingFor;
	private static java.util.concurrent.CompletableFuture<Plan> loading;
	private static int watch;
	/** Errors of late. A single one must not take the game down. */
	private static int faults;
	private static net.minecraft.client.multiplayer.ClientPacketListener enabledConnection;

	public static boolean enabled(Minecraft mc) {
		return CONFIG != null && CONFIG.enabled && (mc.hasSingleplayerServer()
			|| enabledConnection != null && enabledConnection == mc.getConnection());
	}

	public static void setEnabled(Minecraft mc, boolean on) {
		if (!on) {
			BOT.disable();
			seen = adopted = refused = null;
			loading = null;
			watch = 0;
		}
		enabledConnection = on && !mc.hasSingleplayerServer() ? mc.getConnection() : null;
		CONFIG.enabled = on;
		CONFIG.save();
	}

	/** Something was placed or moved in Litematica that the builder has not loaded yet. */
	static boolean placementWaiting() {
		return seen != null && !seen.equals(adopted);
	}

	static String placementName() {
		return seen.substring(0, seen.indexOf('\n'));
	}

	static HolderGetter<Block> blocks(Minecraft mc) {
		return mc.level.registryAccess().lookupOrThrow(Registries.BLOCK);
	}

	/** Loads the placement from Litematica at its spot. */
	static void adopt(Minecraft mc) throws IOException {
		loading = null;
		seen = LitematicaBridge.placement();
		BOT.setPlan(LitematicaBridge.selectedPlacement(blocks(mc)));
		adopted = seen;
	}

	private static boolean free() {
		return BOT.plan() == null || BOT.status() == Bot.Status.IDLE || BOT.status() == Bot.Status.DONE;
	}

	/** The builder goes along with a placement that is made or moved in Litematica. The file is read beside the game. */
	private static void track(Minecraft mc) {
		String now = LitematicaBridge.placement();
		still = java.util.Objects.equals(now, seen) ? still + 1 : 0;
		seen = now;
		if (loading != null) {
			if (!loading.isDone()) return;
			try {
				Plan plan = loading.join();
				if (loadingFor.equals(seen) && placementWaiting() && free()) {
					BOT.setPlan(plan);
					adopted = seen;
					refused = null;
					Sounds.tracked();
				}
			} catch (java.util.concurrent.CompletionException e) {
				LOG.warn("Could not follow the placement in Litematica", e.getCause());
				refused = loadingFor;
				Sounds.error();
			}
			loading = null;
		}
		if (!CONFIG.followLitematica || still < 2 || !placementWaiting() || !free() || seen.equals(refused)) return;
		try {
			LitematicaBridge.Spot spot = LitematicaBridge.spot();
			HolderGetter<Block> blocks = blocks(mc);
			loadingFor = seen;
			loading = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
				try {
					return spot.load(blocks);
				} catch (IOException e) {
					throw new java.util.concurrent.CompletionException(e);
				}
			});
		} catch (IOException e) {
			// Opening the menu tells what is wrong with it.
			refused = seen;
			Sounds.error();
		}
	}

	/** The builder's own move, turn or mirror of a placement from Litematica also happens there. Returns what is in the way, or null. */
	static String push(Plan plan) {
		if (!plan.tracked || adopted == null || placementWaiting()) return null;
		String no = LitematicaBridge.push(plan);
		seen = adopted = LitematicaBridge.placement();
		return no;
	}

	@Override
	public void onInitializeClient() {
		CONFIG = Config.load();
		CONFIG.theme.apply();
		BOT = new Bot();
		KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("blitzbot", "main"));
		menuKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.blitzbot.menu", InputConstants.Type.KEYBOARD, InputConstants.KEY_J, category));
		toggleKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.blitzbot.toggle", InputConstants.Type.KEYBOARD, InputConstants.KEY_SEMICOLON, category));
		pauseKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.blitzbot.pause", InputConstants.Type.KEYBOARD, InputConstants.KEY_U, category));
		boxesKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.blitzbot.boxes", InputConstants.Type.KEYBOARD, InputConstants.KEY_H, category));
		// Key mappings are silent while a screen is open, and the builder opens crafters and shulker boxes all the time.
		ScreenEvents.AFTER_INIT.register((mc, screen, w, h) -> {
			if (screen instanceof AbstractContainerScreen<?>) ScreenKeyboardEvents.afterKeyPress(screen).register((s, event) -> {
				if (BOT.isRunning() && pauseKey.matches(event)) BOT.stop();
			});
		});
		ClientTickEvents.START_CLIENT_TICK.register(mc -> {
			if (mc.player == null || mc.level == null) {
				enabledConnection = null;
				seen = adopted = refused = null;
				loading = null;
				watch = 0;
				LitematicaBridge.forget();
				BOT.disconnect();
				Tempo.follow(mc, false);
				return;
			}
			if (!enabled(mc)) {
				BOT.disable();
				Tempo.follow(mc, false);
				// Only the settings shortcut remains active. Discard queued clicks before re-enabling.
				while (toggleKey.consumeClick() || pauseKey.consumeClick() || boxesKey.consumeClick()) {}
				while (menuKey.consumeClick()) mc.gui.setScreen(new BuilderScreen());
				return;
			}
			try {
				BOT.tick();
				if (faults > 0 && mc.player.tickCount % 200 == 0) faults--;
			} catch (RuntimeException e) {
				// The world can change under a search that runs beside the game. The next tick just tries again.
				LOG.error("The builder stumbled", e);
				if (++faults >= 5 && BOT.isRunning()) {
					faults = 0;
					BOT.halt(Bot.Status.PAUSED, "Paused: something went wrong, details are in the log");
				}
			}
			Tempo.follow(mc, BOT.status() == Bot.Status.RUNNING);
			Sounds.follow(BOT);
			if (watch++ % 5 == 0) track(mc);
			while (menuKey.consumeClick()) mc.gui.setScreen(new BuilderScreen());
			while (toggleKey.consumeClick()) {
				if (placementWaiting() && free()) {
					try {
						adopt(mc);
					} catch (IOException | RuntimeException e) {
						// The menu tries again and tells what is wrong with it.
						mc.gui.setScreen(new BuilderScreen());
						continue;
					}
				}
				if (!BOT.isRunning() && BOT.plan() != null && Servers.mustAsk(mc)) Servers.ask(mc, BOT::toggle);
				else BOT.toggle();
			}
			while (pauseKey.consumeClick()) BOT.pause();
			while (boxesKey.consumeClick()) {
				CONFIG.showGhosts = !CONFIG.showGhosts;
				Sounds.play(net.minecraft.sounds.SoundEvents.UI_LOOM_SELECT_PATTERN, CONFIG.showGhosts ? 1.2F : 0.9F, 0.6F);
				CONFIG.save();
			}
			Overlay.drawWorld(mc, BOT);
		});
		HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("blitzbot", "status"), (graphics, delta) -> {
			if (enabled(Minecraft.getInstance())) Overlay.drawHud(graphics, BOT);
		});
	}
}
