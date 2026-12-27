package dev.adem.autobuilder.test;

import dev.adem.autobuilder.AutoBuilder;
import dev.adem.autobuilder.Bot;
import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.schematic.LitematicaSchematic;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacement;
import java.nio.file.Path;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Rotation;

/** Makes, moves and locks a placement in the real Litematica. Needs its jar and malilib in the mods folder of the test game. */
final class TrackTest {
	private TrackTest() {}

	static void run(ClientGameTestContext ctx, TestServerContext w) {
		Path file = Path.of(System.getenv("AB_SCHEMATICS")).resolve(System.getenv().getOrDefault("AB_FILE", "tnt.litematic"));
		BlockPos at = new BlockPos(40, -60, 10);
		w.runCommand("tp @a 36.5 -60 8.5 -90 20");
		ctx.waitTicks(40);
		SchematicPlacement p = ctx.computeOnClient(mc -> {
			AutoBuilder.setEnabled(mc, true);
			LitematicaSchematic s = LitematicaSchematic.createFromFile(file.getParent(), file.getFileName().toString());
			SchematicPlacement made = SchematicPlacement.createFor(s, at, "tracked", true, true);
			DataManager.getSchematicPlacementManager().addSchematicPlacement(made, false);
			DataManager.getSchematicPlacementManager().setSelectedSchematicPlacement(made);
			return made;
		});
		expect(ctx, "made in Litematica", at, Rotation.NONE);
		BlockPos to = at.offset(3, 2, -4);
		ctx.runOnClient(mc -> p.setOrigin(to, s -> {}));
		expect(ctx, "moved in Litematica", to, Rotation.NONE);
		ctx.runOnClient(mc -> p.setRotation(Rotation.CLOCKWISE_90, null));
		expect(ctx, "turned in Litematica", to, Rotation.CLOCKWISE_90);
		ctx.getInput().pressKey(AutoBuilder.menuKey);
		ctx.waitTicks(3);
		ctx.clickScreenButton("Up");
		expect(ctx, "moved in the menu", to.above(), Rotation.CLOCKWISE_90);
		ctx.clickScreenButton("Rotate");
		expect(ctx, "turned in the menu", to.above(), Rotation.CLOCKWISE_180);
		ctx.takeScreenshot("track");
		for (int i = 0; i < 3; i++) ctx.clickScreenButton("Down");
		BlockPos down = to.below(2);
		expect(ctx, "back on the ground", down, Rotation.CLOCKWISE_180);
		ctx.clickScreenButton("Platform");
		expect(ctx, "raised for the platform", down.above(), Rotation.CLOCKWISE_180);
		ctx.clickScreenButton("Platform");
		expect(ctx, "lowered again", down, Rotation.CLOCKWISE_180);
		ctx.runOnClient(mc -> p.toggleLocked());
		ctx.clickScreenButton("Up");
		expect(ctx, "locked", down, Rotation.CLOCKWISE_180);
		ctx.takeScreenshot("track-locked");
		ctx.setScreen(() -> null);
		ctx.waitTicks(2);
		ctx.runOnClient(mc -> {
			p.toggleLocked();
			p.setOrigin(at, s -> {});
			AutoBuilder.BOT.start();
		});
		ctx.waitTicks(20);
		AutoBuilder.LOG.info("RESULT PASS track");
		ctx.runOnClient(mc -> {
			AutoBuilder.BOT.stop();
			DataManager.getSchematicPlacementManager().removeSchematicPlacement(p);
		});
		ctx.waitTicks(20);
	}

	private static void expect(ClientGameTestContext ctx, String what, BlockPos at, Rotation turned) {
		String got = "";
		for (int i = 0; i < 60; i++) {
			ctx.waitTicks(2);
			got = ctx.computeOnClient(mc -> {
				var plan = AutoBuilder.BOT.plan();
				var all = DataManager.getSchematicPlacementManager().getAllSchematicsPlacements();
				return plan == null || all.isEmpty() ? "nothing" : plan.anchor.toShortString() + " " + plan.rotation + " | " + all.getFirst().getOrigin().toShortString() + " " + all.getFirst().getRotation();
			});
			if (got.equals(at.toShortString() + " " + turned + " | " + at.toShortString() + " " + turned)) {
				AutoBuilder.LOG.info("RESULT track ok: {} after {} ticks", what, 2 * i + 2);
				return;
			}
		}
		throw new AssertionError("track: " + what + ": wanted " + at.toShortString() + " " + turned + ", got " + got);
	}
}
