package dev.adem.autobuilder;

import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacement;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacementManager;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;

/** Reads and moves the selected placement of Litematica, when that mod is installed. */
public final class LitematicaBridge {
	private LitematicaBridge() {}

	public static boolean installed() {
		return FabricLoader.getInstance().isModLoaded("litematica");
	}

	/** The folder Litematica itself uses, also when another one is set in its options. Without Litematica: schematics in the game folder. */
	public static Path schematicsFolder() {
		if (installed()) {
			try {
				return Impl.folder();
			} catch (LinkageError e) {
				AutoBuilder.LOG.warn("This Litematica version does not tell its schematic folder", e);
			}
		}
		return Minecraft.getInstance().gameDirectory.toPath().resolve("schematics");
	}

	/** Where Litematica shows a schematic. Reading the file from here on needs no game thread. */
	record Spot(Path file, long changed, BlockPos origin, Rotation rotation, Mirror mirror) {
		Plan load(HolderGetter<Block> blocks) throws IOException {
			return new Plan(read(this, blocks), origin, rotation, mirror, true);
		}
	}

	/** The file read last. Moving a placement around does not read it again. */
	private static Path lastFile;
	private static long lastChanged;
	private static Schematic last;

	private static synchronized Schematic read(Spot s, HolderGetter<Block> blocks) throws IOException {
		if (last == null || !s.file.equals(lastFile) || s.changed != lastChanged) {
			last = Schematic.load(s.file, blocks);
			lastFile = s.file;
			lastChanged = s.changed;
		}
		return last;
	}

	static synchronized void forget() {
		last = null;
	}

	public static Plan selectedPlacement(HolderGetter<Block> blocks) throws IOException {
		return installed() ? spot().load(blocks) : null;
	}

	static Spot spot() throws IOException {
		return Impl.spot();
	}

	/** Tells placements apart: which schematic, where and how it is turned. Null when none is placed. */
	static String placement() {
		if (!installed()) return null;
		try {
			SchematicPlacement p = Impl.selected();
			return p == null ? null : p.getName() + "\n" + p.getSchematicFile() + p.getOrigin() + p.getRotation() + p.getMirror() + p.isRegionPlacementModified();
		} catch (LinkageError e) {
			return null;
		}
	}

	/** Puts the placement in Litematica where the plan is now. Returns what is in the way of that, or null. */
	static String push(Plan plan) {
		try {
			return Impl.push(plan);
		} catch (LinkageError e) {
			return "This Litematica version cannot be moved from here";
		}
	}

	private static final class Impl {
		static SchematicPlacement selected() {
			SchematicPlacementManager manager = DataManager.getSchematicPlacementManager();
			SchematicPlacement p = manager.getSelectedSchematicPlacement();
			return p == null && !manager.getAllSchematicsPlacements().isEmpty() ? manager.getAllSchematicsPlacements().getFirst() : p;
		}

		static Path folder() {
			return DataManager.getSchematicsBaseDirectory();
		}

		static Spot spot() throws IOException {
			SchematicPlacement p = selected();
			if (p == null) throw new IOException("Litematica has no placement. Load a schematic there first.");
			if (p.getSchematicFile() == null) throw new IOException("Save that Litematica schematic to a file first.");
			if (p.isRegionPlacementModified()) throw new IOException("Single regions of this placement were moved. Reset them in Litematica first.");
			return new Spot(p.getSchematicFile(), Files.getLastModifiedTime(p.getSchematicFile()).toMillis(), p.getOrigin(), p.getRotation(), p.getMirror());
		}

		static String push(Plan plan) {
			SchematicPlacement p = selected();
			if (p == null) return "The placement in Litematica is gone";
			if (p.isLocked()) return "Locked in Litematica. Unlock it there first.";
			// The messages are only for locked ones.
			if (p.getRotation() != plan.rotation) p.setRotation(plan.rotation, null);
			if (p.getMirror() != plan.mirror) p.setMirror(plan.mirror, null);
			if (!p.getOrigin().equals(plan.anchor)) p.setOrigin(plan.anchor, s -> {});
			return null;
		}
	}
}
