package com.neuronrobotics.bowlerstudio.creature.firmware;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

/** Exact file-integrity history for source-owned firmware templates. */
public final class FirmwareTemplateHistory {
	private final Path project;
	private final Map<String, Set<String>> hashes;

	private FirmwareTemplateHistory(Path project, Map<String, Set<String>> hashes) {
		this.project = project;
		this.hashes = hashes;
	}

	public static FirmwareTemplateHistory load(Path templateProjectDirectory) throws IOException {
		Path project = templateProjectDirectory.toAbsolutePath().normalize();
		requirePath(project, true);
		project = project.toRealPath();
		if (project.getParent() == null)
			throw new IOException("Firmware template must have a parent directory: " + project);
		Path history = project.getParent().resolve("template-history.json");
		try {
			requirePath(history, false);
		} catch (NoSuchFileException missing) {
			return new FirmwareTemplateHistory(project, Collections.emptyMap());
		}
		Map<String, Set<String>> hashes = new HashMap<>();
		try (JsonReader reader = new JsonReader(Files.newBufferedReader(history, StandardCharsets.UTF_8))) {
			reader.setLenient(false);
			reader.beginObject();
			while (reader.hasNext()) {
				String key = reader.nextName();
				validateKey(key);
				if (hashes.containsKey(key))
					throw new IOException("Duplicate firmware history key: " + key);
				Set<String> values = new HashSet<>();
				reader.beginArray();
				while (reader.hasNext()) {
					if (reader.peek() != JsonToken.STRING)
						throw new IOException("Firmware history digest must be a string: " + key);
					String digest = reader.nextString();
					if (!digest.matches("[0-9a-fA-F]{64}"))
						throw new IOException("Firmware history digest must be SHA-256 hex: " + key);
					values.add(digest.toLowerCase(Locale.ROOT));
				}
				reader.endArray();
				hashes.put(key, values);
			}
			reader.endObject();
			if (reader.peek() != JsonToken.END_DOCUMENT)
				throw new IOException("Unexpected content after firmware history map");
		} catch (IOException | IllegalStateException invalid) {
			throw new IOException("Invalid firmware template history: " + history + ": " + invalid.getMessage(),
					invalid);
		}
		return new FirmwareTemplateHistory(project, hashes);
	}

	public boolean mayReplace(Path sourceFile, Path existingDestination) throws IOException {
		Path source = sourceFile.toAbsolutePath().normalize();
		requirePath(source, false);
		source = source.toRealPath();
		if (!source.startsWith(project) || source.equals(project))
			throw new IOException("Firmware source is outside template project: " + source);
		Path destination = existingDestination.toAbsolutePath().normalize();
		requirePath(destination, false);
		StringBuilder key = new StringBuilder(project.getFileName().toString());
		for (Path component : project.relativize(source))
			key.append('/').append(component.toString());
		Set<String> known = hashes.get(key.toString());
		return known != null && known.contains(sha256(destination));
	}

	private static void validateKey(String key) throws IOException {
		if (key.indexOf('/') < 0 || key.indexOf('\\') >= 0 || key.indexOf(':') >= 0 || key.indexOf('\0') >= 0)
			throw new IOException("Firmware history key must be a portable project-relative path: " + key);
		for (String component : key.split("/", -1))
			if (component.isEmpty() || component.equals(".") || component.equals(".."))
				throw new IOException("Invalid firmware history path: " + key);
	}

	private static void requirePath(Path path, boolean directory) throws IOException {
		BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class,
				LinkOption.NOFOLLOW_LINKS);
		if (directory ? !attributes.isDirectory() : !attributes.isRegularFile())
			throw new IOException("Firmware path must be a " + (directory ? "directory" : "regular file")
					+ ", not a symbolic link: " + path);
	}

	private static String sha256(Path path) throws IOException {
		MessageDigest digest;
		try {
			digest = MessageDigest.getInstance("SHA-256");
		} catch (NoSuchAlgorithmException unavailable) {
			throw new IllegalStateException("SHA-256 is required by the Java runtime", unavailable);
		}
		try (InputStream input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
			byte[] buffer = new byte[8192];
			int count;
			while ((count = input.read(buffer)) != -1)
				digest.update(buffer, 0, count);
		}
		StringBuilder hex = new StringBuilder(64);
		for (byte value : digest.digest()) {
			hex.append(Character.forDigit((value & 0xff) >>> 4, 16));
			hex.append(Character.forDigit(value & 0xf, 16));
		}
		return hex.toString();
	}
}
