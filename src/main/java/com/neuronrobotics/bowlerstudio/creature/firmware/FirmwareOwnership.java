package com.neuronrobotics.bowlerstudio.creature.firmware;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Map;

import com.google.gson.GsonBuilder;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

/** Keeps numbered firmware folders bound to their original robot and board. */
final class FirmwareOwnership {
	static final String FILE_NAME = ".cad-firmware-owner.json";
	private final Map<String, String> identity = new LinkedHashMap<>();

	FirmwareOwnership(FirmwareDirectory.Scope scope, String robot, String board) {
		identity.put("scope", scope.name());
		if (scope == FirmwareDirectory.Scope.CONTROLLER) {
			identity.put("robot", robot);
			identity.put("board", board);
		}
	}

	void validate(Path directory) throws IOException {
		for (Path path : new Path[]{directory.getParent(), directory})
			if (Files.exists(path, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
				throw conflict(directory, "Not a directory: " + path);
		Path marker = directory.resolve(FILE_NAME);
		if (!Files.exists(marker, LinkOption.NOFOLLOW_LINKS))
			return;
		if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS))
			throw conflict(directory, "Ownership marker is not a regular file");
		Map<String, String> actual = new LinkedHashMap<>();
		try (JsonReader reader = new JsonReader(
				new StringReader(new String(Files.readAllBytes(marker), StandardCharsets.UTF_8)))) {
			reader.setLenient(false);
			reader.beginObject();
			while (reader.hasNext()) {
				String key = reader.nextName();
				if (reader.peek() != JsonToken.STRING || actual.containsKey(key))
					throw new IOException("Expected unique string-valued ownership fields");
				actual.put(key, reader.nextString());
			}
			reader.endObject();
			if (reader.peek() != JsonToken.END_DOCUMENT)
				throw new IOException("Unexpected content after ownership marker");
		} catch (IOException | IllegalStateException ex) {
			throw new IOException(conflict(directory, "Malformed ownership marker").getMessage(), ex);
		}
		String scope = actual.get("scope");
		if (!("SHARED".equals(scope) && actual.size() == 1) && !("CONTROLLER".equals(scope) && actual.size() == 3
				&& present(actual.get("robot")) && present(actual.get("board"))))
			throw conflict(directory, "Malformed ownership marker");
		if (!identity.equals(actual))
			throw conflict(directory, "Firmware ownership conflict; existing " + actual + ", expected " + identity);
	}

	void write(Path directory) throws IOException {
		validate(directory);
		Files.write(directory.resolve(FILE_NAME),
				new GsonBuilder().setPrettyPrinting().create().toJson(identity).getBytes(StandardCharsets.UTF_8),
				StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
	}

	private static boolean present(String value) {
		return value != null && !value.trim().isEmpty();
	}

	private static IOException conflict(Path directory, String reason) {
		return new IOException(
				reason + ": " + directory + ". Rename or move the conflicting folder before exporting again.");
	}
}
