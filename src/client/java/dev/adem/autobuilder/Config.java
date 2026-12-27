package dev.adem.autobuilder;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;

public class Config {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final Path DIR = FabricLoader.getInstance().getConfigDir(), FILE = DIR.resolve("blitzbot.json");
	/** From before the mod was called Blitzbot. */
	private static final Path OLD = DIR.resolve("autobuilder.json");

	/** At most this many blocks a second, 1 to 100. Above 20 the whole single player world runs faster, see Tempo. */
	public int blocksPerSecond = 20;
	/** Opt in on first use. Multiplayer also requires a fresh opt-in for each connection. */
	public boolean enabled = false;
	/** Click on thin air for floating blocks. The game itself does not allow that by hand, so it is off. */
	public boolean airPlace = false;
	/** Mine blocks that are in the way of a schematic block. */
	public boolean replaceWrong = true;
	/** Also mine blocks where the schematic has air. */
	public boolean clearArea = false;
	/** Put the items from the schematic into hoppers, crafters, chests and so on. */
	public boolean fillContainers = true;
	/** Survival only. Use ordinary ice for sources that can form when the ice is mined. */
	public boolean useIce = false;
	/** Remove the builder's own scaffolding at the end. */
	public boolean cleanScaffold = true;
	/** Scaffolding that is shut in by the build stays there. */
	public boolean statueMode = false;
	/** A floor under the build, laid before it. */
	public boolean platform = false;
	public String platformBlock = "minecraft:smooth_stone";
	/** How far it sticks out on every side. */
	public int platformMargin = 1;
	/** Take over a placement as soon as it is made or moved in Litematica. */
	public boolean followLitematica = true;
	/** Hit monsters that come within reach. Never players, animals or anything with a name. */
	public boolean defend = true;
	/** Turn the camera towards the work. */
	public boolean followCamera = true;
	/** Click only once the view is on the spot, so it can be seen what is being done. Slower. */
	public boolean lookAtBlocks = false;
	public boolean sounds = true;
	/** Ticks per block of the builds so far at full speed, without and with looking at every block. 0 = none finished yet. */
	public double pace, paceLooking;
	/** All boxes around blocks. */
	public boolean showGhosts = true;
	/** Dig a room for the build first, deep down: 0 = off, 1 = block by block, 2 = with a pickaxe that breaks 3x3. */
	public int dig = 0;
	public boolean showPath = true;
	/** The panel with the progress and the keys. */
	public boolean showHud = true;
	/** Only name, progress and messages. */
	public boolean hudCompact = false;
	/** 0 = top left, 1 = top right, 2 = bottom left, 3 = bottom right. */
	public int hudCorner = 0;
	/** Percent. */
	public int hudSize = 100, hudOpacity = 95, volume = 100;
	public boolean menuRight = false;
	public Theme theme = Theme.OCEAN;

	/** Servers for which the player confirmed that automatic building is allowed. */
	public java.util.Set<String> allowedServers = new java.util.TreeSet<>();

	/** Last placement made here, so a build can go on after a restart. */
	public String lastFile = "";
	public int lastX, lastY, lastZ;
	public Rotation lastRotation = Rotation.NONE;
	public Mirror lastMirror = Mirror.NONE;

	public static Config load() {
		try {
			Path file = Files.exists(FILE) ? FILE : OLD;
			if (Files.exists(file)) {
				Config c = GSON.fromJson(Files.readString(file), Config.class);
				if (c != null) {
					c.dig = Math.clamp(c.dig, 0, 2);
					if (c.allowedServers == null) c.allowedServers = new java.util.TreeSet<>();
					if (c.lastFile == null) c.lastFile = "";
					try { Path.of(c.lastFile); } catch (java.nio.file.InvalidPathException e) { c.lastFile = ""; }
					if (c.lastRotation == null) c.lastRotation = Rotation.NONE;
					if (c.lastMirror == null) c.lastMirror = Mirror.NONE;
					if (!Double.isFinite(c.pace) || c.pace < 0) c.pace = 0;
					if (!Double.isFinite(c.paceLooking) || c.paceLooking < 0) c.paceLooking = 0;
					c.blocksPerSecond = Math.clamp(c.blocksPerSecond, 1, Tempo.MOST);
					if (c.platformBlock == null) c.platformBlock = "minecraft:smooth_stone";
					c.platformMargin = Math.clamp(c.platformMargin, 0, 16);
					c.hudCorner = Math.clamp(c.hudCorner, 0, 3);
					c.hudSize = Math.clamp(c.hudSize, 50, 150);
					c.hudOpacity = Math.clamp(c.hudOpacity, 0, 100);
					c.volume = Math.clamp(c.volume, 0, 100);
					if (c.theme == null) c.theme = Theme.OCEAN;
					return c;
				}
			}
		} catch (IOException | RuntimeException e) {
			AutoBuilder.LOG.warn("Could not read {}, using defaults", FILE, e);
		}
		return new Config();
	}

	public void save() {
		try {
			Files.createDirectories(FILE.getParent());
			Files.writeString(FILE, GSON.toJson(this));
		} catch (IOException e) {
			AutoBuilder.LOG.warn("Could not save {}", FILE, e);
		}
	}
}
