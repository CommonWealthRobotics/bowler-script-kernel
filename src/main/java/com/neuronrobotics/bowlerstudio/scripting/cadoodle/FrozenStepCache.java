package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import java.io.File;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.neuronrobotics.sdk.common.Log;

import eu.mihosoft.vrl.v3d.CSG;

/** Publishes geometry, robot XML, and frame/builder JSON as one frozen checkpoint. */
final class FrozenStepCache {
	private static final String MAPPING_FILE = "robot-frames.json";
	private static final String OWNER_FILE = "cache-name.txt";

	private static final class Envelope implements Serializable {
		private static final long serialVersionUID = 1L;
		final int version;
		final int boundary;
		final String directory;
		final List<CSG> objects;

		Envelope(int boundary, String directory, List<CSG> objects) {
			this.version = 1;
			this.boundary = boundary;
			this.directory = directory;
			this.objects = new ArrayList<>(objects);
		}
	}

	static void write(File cache, int boundary, List<CSG> objects, FrozenRobotSnapshot snapshot) throws IOException {
		Path parent = cache.toPath().toAbsolutePath().getParent();
		Files.createDirectories(parent);
		Path directory = parent.resolve(prefix(boundary) + UUID.randomUUID());
		Files.createDirectory(directory);
		Optional<Path> temporary = Optional.empty();
		boolean published = false;
		try {
			Files.write(directory.resolve(OWNER_FILE), cache.getName().getBytes(StandardCharsets.UTF_8));
			for (Map.Entry<String, String> entry : snapshot.robotXml().entrySet())
				Files.write(directory.resolve(entry.getKey()), entry.getValue().getBytes(StandardCharsets.UTF_8));
			Files.write(directory.resolve(MAPPING_FILE), snapshot.mappingJson().getBytes(StandardCharsets.UTF_8));
			temporary = Optional.of(Files.createTempFile(parent, "frozen-", ".tmp"));
			try (ObjectOutputStream output = new ObjectOutputStream(Files.newOutputStream(temporary.get()))) {
				output.writeObject(new Envelope(boundary, directory.getFileName().toString(), objects));
			}
			try {
				Files.move(temporary.get(), cache.toPath(), StandardCopyOption.ATOMIC_MOVE,
						StandardCopyOption.REPLACE_EXISTING);
			} catch (AtomicMoveNotSupportedException unsupported) {
				Files.move(temporary.get(), cache.toPath(), StandardCopyOption.REPLACE_EXISTING);
			}
			published = true;
		} finally {
			if (temporary.isPresent())
				Files.deleteIfExists(temporary.get());
			if (!published)
				deleteDirectory(directory);
		}
		try {
			removeGenerations(parent, boundary, cache.getName(), Optional.of(directory));
		} catch (IOException cleanupFailure) {
			Log.error(cleanupFailure);
		}
	}

	static Loaded read(File cache, int boundary) throws IOException, ClassNotFoundException {
		Object saved;
		try (ObjectInputStream input = new ObjectInputStream(Files.newInputStream(cache.toPath()))) {
			saved = input.readObject();
		}
		if (saved instanceof List<?>)
			return new Loaded(objects((List<?>) saved), Optional.empty());
		if (!(saved instanceof Envelope))
			throw new IOException("Unknown frozen checkpoint format");
		Envelope envelope = (Envelope) saved;
		if (envelope.version != 1 || envelope.boundary != boundary || !isGeneration(envelope.directory, boundary))
			throw new IOException("Invalid frozen checkpoint reference");
		Path directory = cache.toPath().toAbsolutePath().getParent().resolve(envelope.directory);
		if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS))
			throw new IOException("Missing frozen robot snapshot directory: " + directory);
		if (!cache.getName().equals(readText(directory.resolve(OWNER_FILE))))
			throw new IOException("Frozen snapshot belongs to another cache");
		String mapping = readText(directory.resolve(MAPPING_FILE));
		Map<String, String> xml = new LinkedHashMap<>();
		for (String name : FrozenRobotSnapshot.xmlFiles(mapping))
			xml.put(name, readText(directory.resolve(name)));
		return new Loaded(objects(envelope.objects), Optional.of(new FrozenRobotSnapshot(mapping, xml)));
	}

	static void delete(File cache, int boundary) throws IOException {
		Files.deleteIfExists(cache.toPath());
		removeGenerations(cache.toPath().toAbsolutePath().getParent(), boundary, cache.getName(), Optional.empty());
	}

	private static String readText(Path path) throws IOException {
		if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
			throw new IOException("Missing frozen snapshot file: " + path);
		return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
	}

	private static List<CSG> objects(List<?> saved) throws IOException {
		if (saved == null)
			throw new IOException("Missing frozen objects");
		List<CSG> objects = new ArrayList<>();
		for (Object object : saved) {
			if (!(object instanceof CSG))
				throw new IOException("Frozen checkpoint contains a non-CSG object");
			objects.add((CSG) object);
		}
		return objects;
	}

	private static String prefix(int boundary) {
		return "frozen-" + boundary + "-";
	}

	private static boolean isGeneration(String name, int boundary) {
		if (name == null || !name.startsWith(prefix(boundary)))
			return false;
		String suffix = name.substring(prefix(boundary).length());
		try {
			return UUID.fromString(suffix).toString().equals(suffix);
		} catch (IllegalArgumentException invalid) {
			return false;
		}
	}

	private static void removeGenerations(Path parent, int boundary, String cacheName, Optional<Path> keep)
			throws IOException {
		if (!Files.isDirectory(parent))
			return;
		try (DirectoryStream<Path> directories = Files.newDirectoryStream(parent, prefix(boundary) + "*")) {
			for (Path path : directories) {
				if (isGeneration(path.getFileName().toString(), boundary) && !keep.filter(path::equals).isPresent()
						&& Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
						&& Files.isRegularFile(path.resolve(OWNER_FILE), LinkOption.NOFOLLOW_LINKS)
						&& cacheName.equals(readText(path.resolve(OWNER_FILE))))
					deleteDirectory(path);
			}
		}
	}

	private static void deleteDirectory(Path directory) throws IOException {
		Files.walkFileTree(directory, new SimpleFileVisitor<Path>() {
			@Override
			public FileVisitResult visitFile(Path path, BasicFileAttributes attributes) throws IOException {
				Files.delete(path);
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult postVisitDirectory(Path path, IOException failure) throws IOException {
				if (failure != null)
					throw failure;
				Files.delete(path);
				return FileVisitResult.CONTINUE;
			}
		});
	}

	static final class Loaded {
		final List<CSG> objects;
		final Optional<FrozenRobotSnapshot> snapshot;

		Loaded(List<CSG> objects, Optional<FrozenRobotSnapshot> snapshot) {
			this.objects = objects;
			this.snapshot = snapshot;
		}
	}

	private FrozenStepCache() {
	}
}
