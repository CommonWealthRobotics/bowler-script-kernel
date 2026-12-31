package com.neuronrobotics.bowlerstudio.creature.cache;

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.common.Log;
import eu.mihosoft.vrl.v3d.CSG;
import javafx.scene.paint.Color;
import javafx.scene.transform.Affine;

/** Local geometry snapshots; executable properties and assembly steps belong to the script hook. */
public final class KinematicsCadCache {
	private static final Gson JSON = new Gson();
	private final Path root;

	public KinematicsCadCache(Path workspace) {
		root = workspace.toAbsolutePath().normalize().resolve("KinematicsCache");
	}

	/** Capture before generation; reuse this entry even when generation changes the limb XML. */
	public Entry entry(File script, String limbXml, int linkIndex) throws IOException {
		String name = script.getName();
		if (name.isEmpty() || name.equals(".") || name.equals(".."))
			throw new IOException("Invalid script filename");
		return new Entry(root.resolve(name).resolve(hash(Files.readAllBytes(script.toPath())))
				.resolve(hash(limbXml.getBytes(StandardCharsets.UTF_8))), linkIndex);
	}

	public static final class Entry {
		private final Path directory;
		private final int linkIndex;
		private Entry(Path directory, int linkIndex) {
			this.directory = directory;
			this.linkIndex = linkIndex;
		}

		private Path manifest() {
			return directory.resolve("link-" + linkIndex + ".json");
		}
	}

	public Optional<Map<File, CSG>> load(File script, DHParameterKinematics limb, int linkIndex, MobileBase base) {
		try {
			return load(entry(script, limb.getXml(), linkIndex), limb, base);
		} catch (Exception e) {
			Log.error("Cannot read kinematics cache");
			Log.error(e);
			return Optional.empty();
		}
	}

	public void store(File script, DHParameterKinematics limb, int linkIndex, MobileBase base, List<CSG> parts)
			throws IOException {
		store(entry(script, limb.getXml(), linkIndex), limb, base, parts);
	}

	public Optional<Map<File, CSG>> load(Entry entry, DHParameterKinematics limb, MobileBase base) {
		if (!Files.exists(entry.manifest())) {
			Log.debug("Kinematics cache miss: " + entry.manifest());
			return Optional.empty();
		}
		try (Reader reader = Files.newBufferedReader(entry.manifest(), StandardCharsets.UTF_8)) {
			Manifest manifest = JSON.fromJson(reader, Manifest.class);
			require(manifest != null && manifest.version == 1 && manifest.linkIndex == entry.linkIndex
					&& manifest.parts != null, "Invalid manifest");
			if (!Objects.equals(manifest.limbName, limb.getScriptingName()))
				return Optional.empty();
			Map<String, Affine> frames = frames(limb, base);
			Map<File, CSG> result = new LinkedHashMap<>();
			for (Part part : manifest.parts) {
				require(part != null && part.file != null && part.file.matches("[A-Za-z0-9_.-]+\\.3mf")
						&& part.hash != null && part.frame != null && part.properties != null, "Invalid part metadata");
				Path file = entry.directory.resolve(part.file);
				require(hash(Files.readAllBytes(file)).equals(part.hash), "Geometry checksum mismatch");
				List<CSG> geometry = importGeometry(file);
				require(geometry.size() == 1, "Expected one geometry object");
				CSG csg = geometry.get(0);
				for (Map.Entry<String, Property> p : part.properties.entrySet())
					csg.getStorage().set(p.getKey(), p.getValue().decode());
				csg.setName(part.name);
				require(part.rgba != null && part.rgba.length == 4, "Missing RGBA");
				csg.setColor(new Color(part.rgba[0], part.rgba[1], part.rgba[2], part.rgba[3]));
				if (!part.frame.equals("none")) {
					require(frames.containsKey(part.frame), "Unavailable frame: " + part.frame);
					csg.setManipulator(frames.get(part.frame));
				}
				require(result.put(file.toFile(), csg) == null, "Duplicate geometry filename");
			}
			Log.debug("Kinematics cache hit: " + entry.manifest() + "; objects=" + result.size());
			return Optional.of(result);
		} catch (Exception e) {
			Log.error("Cannot read kinematics cache " + entry.manifest());
			Log.error(e);
			return Optional.empty();
		}
	}

	public void store(Entry entry, DHParameterKinematics limb, MobileBase base, List<CSG> parts) throws IOException {
		List<Path> created = new ArrayList<>();
		boolean committed = false;
		try {
			Files.createDirectories(entry.directory);
			Map<String, Affine> frames = frames(limb, base);
			Manifest manifest = new Manifest();
			manifest.version = 1;
			manifest.linkIndex = entry.linkIndex;
			manifest.limbName = limb.getScriptingName();
			manifest.parts = new ArrayList<>();
			String generation = UUID.randomUUID().toString();
			for (int i = 0; i < parts.size(); i++) {
				CSG csg = parts.get(i);
				Part part = new Part();
				part.name = csg.getName();
				Object explicit = csg.getStorage().getValue("kinematics-cache-name").orElse("");
				String label = explicit instanceof String && !((String) explicit).isEmpty()
						? (String) explicit
						: part.name;
				part.file = "link-" + entry.linkIndex + "-" + i + "-" + safe(label) + "-" + generation + ".3mf";
				part.frame = "none";
				if (csg.hasManipulator()) {
					Affine frame = csg.getManipulator();
					part.frame = frames.entrySet().stream().filter(f -> f.getValue() == frame).map(Map.Entry::getKey)
							.findFirst()
							.orElseThrow(() -> new IOException("Unsupported manipulator for " + csg.getName()));
				}
				Color color = csg.getColor();
				part.rgba = new double[]{color.getRed(), color.getGreen(), color.getBlue(), color.getOpacity()};
				part.properties = new LinkedHashMap<>();
				for (String key : csg.getStorage().getKeys()) {
					Object value = csg.getStorage().getValue(key).orElse(null);
					Optional<Property> property = Property.encode(value);
					if (property.isPresent())
						part.properties.put(key, property.get());
				}
				// Fresh geometry has no manufacturing callback, assembly transform or live manipulator.
				CSG export = new CSG(csg.getVertices().clone(), csg.getTriangles().clone(), color).setName("part");
				Path staging = Files.createTempFile(entry.directory, ".geometry-", ".tmp");
				created.add(staging);
				CSG.toThreeMF(Collections.singletonList(export), false, staging);
				part.hash = hash(Files.readAllBytes(staging));
				Path destination = entry.directory.resolve(part.file);
				Files.move(staging, destination, StandardCopyOption.ATOMIC_MOVE);
				created.add(destination);
				manifest.parts.add(part);
			}
			Path staging = Files.createTempFile(entry.directory, ".manifest-", ".tmp");
			created.add(staging);
			try (Writer writer = Files.newBufferedWriter(staging, StandardCharsets.UTF_8)) {
				JSON.toJson(manifest, writer);
			}
			// Generation-specific files keep the previous manifest valid until this single commit;
			Files.move(staging, entry.manifest(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			committed = true;
			Log.debug("Kinematics cache stored: " + entry.manifest() + "; objects=" + parts.size());
		} catch (Throwable e) {
			throw io(e);
		} finally {
			if (!committed)
				for (Path file : created) {
					try {
						Files.deleteIfExists(file);
					} catch (IOException e) {
						Log.error("Cannot remove incomplete cache file " + file);
						Log.error(e);
					}
				}
		}
	}

	private static List<CSG> importGeometry(Path file) throws IOException {
		try {
			return CSG.fromThreeMF(file);
		} catch (Throwable e) {
			throw io(e);
		}
	}

	private static IOException io(Throwable e) {
		if (e instanceof VirtualMachineError)
			throw (VirtualMachineError) e;
		if (e instanceof ThreadDeath)
			throw (ThreadDeath) e;
		if (e instanceof LinkageError)
			throw (LinkageError) e;
		return e instanceof IOException ? (IOException) e : new IOException("Kinematics cache failure", e);
	}

	private static String safe(String name) {
		String safe = name == null ? "part" : name.replaceAll("[^A-Za-z0-9_-]", "_");
		return safe.substring(0, Math.min(64, safe.length()));
	}

	private static void require(boolean condition, String message) throws IOException {
		if (!condition)
			throw new IOException(message);
	}

	private static String hash(byte[] bytes) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
			StringBuilder hex = new StringBuilder();
			for (byte b : digest)
				hex.append(String.format(Locale.ROOT, "%02x", b & 255));
			return hex.toString();
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	private static Map<String, Affine> frames(DHParameterKinematics limb, MobileBase base) {
		Map<String, Affine> frames = new LinkedHashMap<>();
		limbFrames(frames, "target", limb);
		baseFrames(frames, "base", base, Collections.newSetFromMap(new IdentityHashMap<MobileBase, Boolean>()));
		return frames;
	}

	private static void frame(Map<String, Affine> frames, String path, Object listener) {
		if (listener instanceof Affine)
			frames.put(path, (Affine) listener);
	}

	private static void limbFrames(Map<String, Affine> frames, String path, DHParameterKinematics limb) {
		frame(frames, path + "/root", limb.getRootListener());
		for (int i = 0; i < limb.getNumberOfLinks(); i++)
			frame(frames, path + "/link/" + i, limb.getDhLink(i).getListener());
	}

	private static void baseFrames(Map<String, Affine> frames, String path, MobileBase base, Set<MobileBase> visited) {
		if (!visited.add(base))
			return;
		frame(frames, path + "/root", base.getRootListener());
		List<DHParameterKinematics> limbs = base.getAllDHChains();
		for (int i = 0; i < limbs.size(); i++) {
			DHParameterKinematics limb = limbs.get(i);
			String limbPath = path + "/limb/" + i;
			limbFrames(frames, limbPath, limb);
			for (int j = 0; j < limb.getNumberOfLinks(); j++) {
				MobileBase follower = limb.getDhLink(j).getSlaveMobileBase();
				if (follower != null)
					baseFrames(frames, limbPath + "/follower/" + j, follower, visited);
			}
		}
	}

	private static final class Manifest {
		int version;
		int linkIndex;
		String limbName;
		List<Part> parts;
	}
	private static final class Part {
		String file, hash, name, frame;
		double[] rgba;
		Map<String, Property> properties;
	}
	private static final class Property {
		String type;
		JsonElement value;
		private static final Map<String, Class<?>> TYPES = new LinkedHashMap<>();
		static {
			for (Class<?> c : Arrays.asList(String.class, Boolean.class, Byte.class, Short.class, Integer.class,
					Long.class, Float.class, Double.class, Character.class))
				TYPES.put(c.getSimpleName(), c);
		}
		static Optional<Property> encode(Object value) {
			if (value == null)
				return Optional.empty();
			Property p = new Property();
			if (TYPES.containsValue(value.getClass()))
				p.type = value.getClass().getSimpleName();
			else if (value instanceof Collection && ((Collection<?>) value).stream().allMatch(v -> v instanceof String))
				p.type = value instanceof Set ? "StringSet" : "StringList";
			else
				return Optional.empty();
			if (value instanceof Double && !Double.isFinite((Double) value)
					|| value instanceof Float && !Float.isFinite((Float) value))
				return Optional.empty();
			p.value = JSON.toJsonTree(value);
			return Optional.of(p);
		}

		Object decode() throws IOException {
			require(type != null && value != null && !value.isJsonNull(), "Invalid property");
			if (type.equals("StringSet") || type.equals("StringList")) {
				require(value.isJsonArray(), "Invalid string collection");
				Collection<String> strings = type.equals("StringSet") ? new LinkedHashSet<>() : new ArrayList<>();
				for (JsonElement element : value.getAsJsonArray()) {
					require(element.isJsonPrimitive() && element.getAsJsonPrimitive().isString(),
							"Invalid string item");
					strings.add(element.getAsString());
				}
				return strings;
			}
			require(TYPES.containsKey(type) && value.isJsonPrimitive(), "Unsupported property type");
			return JSON.fromJson(value, TYPES.get(type));
		}
	}
}
