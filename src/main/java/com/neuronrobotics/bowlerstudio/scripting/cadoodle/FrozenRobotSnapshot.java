package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import javafx.application.Platform;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.annotations.Expose;
import com.neuronrobotics.bowlerstudio.creature.MobileBaseBuilder;
import com.neuronrobotics.bowlerstudio.creature.MobileBaseBuilderSnapshot;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.MakeRobot;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;

import eu.mihosoft.vrl.v3d.CSG;

/** Immutable robot checkpoint captured alongside an operation's geometry. */
final class FrozenRobotSnapshot {
	private static final Gson JSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting()
			.excludeFieldsWithoutExposeAnnotation()
			.registerTypeAdapterFactory(new CaDoodleJsonOperationAdapterFactory()).create();
	private final String mapping;
	private final Map<String, String> xml;

	private static final class Mapping {
		@Expose
		Integer version;
		@Expose
		Integer boundary;
		@Expose
		List<Robot> robots;
		@Expose
		List<Creator> creators;
		@Expose
		FrozenRobotFrames objectFrames;
	}

	private static final class Robot {
		@Expose
		String name;
		@Expose
		String xmlFile;
		@Expose
		MobileBaseBuilderSnapshot builder;
	}

	private static final class Creator {
		@Expose
		Integer index;
		@Expose
		JsonElement operation;
		@Expose
		List<String> outputNames;
	}

	FrozenRobotSnapshot(String mapping, Map<String, String> xml) {
		this.mapping = mapping;
		this.xml = Collections.unmodifiableMap(new LinkedHashMap<>(xml));
	}

	static FrozenRobotSnapshot capture(CaDoodleFile file, List<CSG> objects, int boundary) {
		require(boundary > 0 && boundary <= file.getOperations().size(), "Invalid frozen boundary");
		Mapping mapping = new Mapping();
		mapping.version = 1;
		mapping.boundary = boundary;
		mapping.robots = new ArrayList<>();
		mapping.creators = new ArrayList<>();
		Map<String, MobileBase> bases = new LinkedHashMap<>();
		Map<String, String> xml = new LinkedHashMap<>();
		List<String> names = new ArrayList<>(file.getRobots().keySet());
		Collections.sort(names);
		for (String name : names) {
			boolean hasCreator = false;
			boolean createdBeforeBoundary = false;
			for (int i = 0; i < file.getOperations().size(); i++) {
				CaDoodleOperation operation = file.getOperations().get(i);
				if (operation instanceof MakeRobot && name.equals(((MakeRobot) operation).getName())) {
					hasCreator = true;
					createdBeforeBoundary |= i < boundary;
				}
			}
			if (hasCreator && !createdBeforeBoundary)
				continue;
			MobileBaseBuilder builder = file.getRobots().get(name);
			require(builder != null && builder.getMobileBase() != null, "Missing robot builder: " + name);
			Robot robot = new Robot();
			robot.name = name;
			robot.xmlFile = "robot-" + mapping.robots.size() + ".xml";
			robot.builder = MobileBaseBuilderSnapshot.capture(builder, file, boundary);
			mapping.robots.add(robot);
			MobileBase base = builder.getMobileBase();
			bases.put(name, base);
		}
		for (int i = 0; i < boundary; i++) {
			CaDoodleOperation operation = file.getOperations().get(i);
			if (operation instanceof MakeRobot && bases.containsKey(((MakeRobot) operation).getName())) {
				Creator creator = new Creator();
				creator.index = i;
				creator.operation = JSON.toJsonTree(operation, CaDoodleOperation.class);
				creator.outputNames = new ArrayList<>(operation.getNamesAddedInThisOperation());
				mapping.creators.add(creator);
			}
		}
		mapping.objectFrames = FrozenRobotFrames.capture(bases, objects);
		for (Robot robot : mapping.robots) {
			String serialized = bases.get(robot.name).getSnapshotXml();
			require(serialized != null && !serialized.isEmpty(), "Missing robot XML: " + robot.name);
			xml.put(robot.xmlFile, serialized);
		}
		return new FrozenRobotSnapshot(JSON.toJson(mapping), xml);
	}

	FrozenRobotSnapshot forObjects(List<CSG> objects) {
		Mapping data = readMapping(mapping);
		data.objectFrames.retainObjects(objects);
		return new FrozenRobotSnapshot(JSON.toJson(data), xml);
	}

	private List<CSG> frozenGeometry(List<CSG> objects, eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance database) {
		return readMapping(mapping).objectFrames.frozenGeometry(objects, database);
	}

	String mappingJson() {
		return mapping;
	}

	Map<String, String> robotXml() {
		return xml;
	}

	static List<String> xmlFiles(String json) {
		Mapping mapping = readMapping(json);
		List<String> result = new ArrayList<>();
		for (Robot robot : mapping.robots) {
			require(robot != null && robot.xmlFile != null && robot.xmlFile.matches("robot-[0-9]+\\.xml"),
					"Invalid frozen robot XML filename");
			require(!result.contains(robot.xmlFile), "Duplicate robot XML filename");
			result.add(robot.xmlFile);
		}
		return result;
	}

	Restored prepare(CaDoodleFile file, List<CSG> objects, int boundary) {
		Mapping data = readMapping(mapping);
		require(data.boundary == boundary && boundary <= file.getOperations().size(), "Frozen boundary mismatch");
		require(xml.keySet().equals(new java.util.LinkedHashSet<>(xmlFiles(mapping))), "Robot XML set mismatch");
		Map<String, MobileBase> bases = new LinkedHashMap<>();
		HashMap<String, MobileBaseBuilder> builders = new HashMap<>();
		Map<Integer, CaDoodleOperation> replacements = new LinkedHashMap<>();
		for (Robot robot : data.robots) {
			require(robot.name != null && !robot.name.isEmpty() && !bases.containsKey(robot.name),
					"Invalid or duplicate frozen robot name");
			require(robot.builder != null && robot.builder.getBoundary() == boundary, "Builder boundary mismatch");
			MobileBase base = MobileBase
					.fromXmlSnapshot(new ByteArrayInputStream(xml.get(robot.xmlFile).getBytes(StandardCharsets.UTF_8)));
			MobileBaseBuilderSnapshot.Restored restored = robot.builder.restore(file, base);
			for (Map.Entry<Integer, CaDoodleOperation> entry : restored.getTimelineOperations().entrySet()) {
				require(!replacements.containsKey(entry.getKey()), "Builder operation belongs to multiple robots");
				replacements.put(entry.getKey(), entry.getValue());
			}
			bases.put(robot.name, base);
			builders.put(robot.name, restored.getBuilder());
		}
		for (Creator creator : data.creators) {
			require(creator != null && creator.index != null && creator.index >= 0 && creator.index < boundary
					&& creator.operation != null, "Invalid frozen robot creator");
			CaDoodleOperation parsed = JSON.fromJson(creator.operation, CaDoodleOperation.class);
			CaDoodleOperation original = file.getOperations().get(creator.index);
			require(parsed instanceof MakeRobot && original instanceof MakeRobot
					&& ((MakeRobot) parsed).getName().equals(((MakeRobot) original).getName()),
					"Frozen creator does not match timeline");
			require(builders.containsKey(((MakeRobot) parsed).getName()) && !replacements.containsKey(creator.index),
					"Frozen creator has no unique builder");
			MakeRobot make = (MakeRobot) parsed;
			make.setCaDoodleFile(file);
			require(creator.outputNames != null, "Missing creator output names");
			for (String name : creator.outputNames) {
				require(name != null && !name.isEmpty(), "Invalid creator output name");
				make.addNameInThisOperation(name);
			}
			make.restoreBuilder(builders.get(make.getName()));
			replacements.put(creator.index, make);
		}
		for (int i = 0; i < boundary; i++) {
			CaDoodleOperation operation = file.getOperations().get(i);
			if (operation instanceof MakeRobot && builders.containsKey(((MakeRobot) operation).getName()))
				require(replacements.containsKey(i), "Missing frozen creator binding");
		}
		return new Restored(file, objects, boundary, bases, builders, replacements, data.objectFrames);
	}

	private static Mapping readMapping(String json) {
		Mapping result = JSON.fromJson(json, Mapping.class);
		require(result != null && Integer.valueOf(1).equals(result.version) && result.boundary != null
				&& result.boundary > 0 && result.robots != null && result.creators != null
				&& result.objectFrames != null, "Invalid frozen robot mapping");
		return result;
	}

	private static void require(boolean condition, String message) {
		if (!condition)
			throw new IllegalArgumentException(message);
	}

	static final class Restored {
		private final CaDoodleFile file;
		private final List<CSG> objects;
		private final int boundary;
		private final Map<String, MobileBase> bases;
		private final HashMap<String, MobileBaseBuilder> builders;
		private final Map<Integer, CaDoodleOperation> replacements;
		private final FrozenRobotFrames frames;

		Restored(CaDoodleFile file, List<CSG> objects, int boundary, Map<String, MobileBase> bases,
				HashMap<String, MobileBaseBuilder> builders, Map<Integer, CaDoodleOperation> replacements,
				FrozenRobotFrames frames) {
			this.file = file;
			this.objects = objects;
			this.boundary = boundary;
			this.bases = bases;
			this.builders = builders;
			this.replacements = replacements;
			this.frames = frames;
		}

		void install() {
			Runnable restoreFrames = frames.prepare(bases, objects);
			for (MobileBaseBuilder previous : file.getRobots().values()) {
				if (previous.getMobileBase().isAvailable())
					previous.getMobileBase().disconnect();
			}
			onSceneThread(() -> {
				restoreFrames.run();
				for (Map.Entry<Integer, CaDoodleOperation> entry : replacements.entrySet())
					file.getOperations().set(entry.getKey(), entry.getValue());
				for (int i = 0; i < boundary; i++)
					file.getOperations().get(i).setCaDoodleFile(file);
				file.setRobots(builders);
			});
		}

	}

	private static void onSceneThread(Runnable action) {
		if (Platform.isFxApplicationThread()) {
			action.run();
			return;
		}
		FutureTask<Void> update = new FutureTask<>(action, null);
		try {
			Platform.runLater(update);
		} catch (IllegalStateException noToolkit) {
			update.run();
		}
		boolean interrupted = false;
		try {
			for (;;) {
				try {
					update.get();
					return;
				} catch (InterruptedException interruption) {
					interrupted = true;
				} catch (ExecutionException failure) {
					Throwable cause = failure.getCause();
					if (cause instanceof RuntimeException)
						throw (RuntimeException) cause;
					if (cause instanceof Error)
						throw (Error) cause;
					throw new IllegalStateException("Cannot install frozen robot frames", cause);
				}
			}
		} finally {
			if (interrupted)
				Thread.currentThread().interrupt();
		}
	}

	/** Snapshot failures affect freezing, rather than failing an otherwise valid modeling operation. */
	static final class Capture {
		private final Optional<FrozenRobotSnapshot> snapshot;
		private final Optional<RuntimeException> failure;
		private final List<CSG> objects;

		private Capture(FrozenRobotSnapshot snapshot, List<CSG> objects) {
			this.snapshot = Optional.of(snapshot);
			failure = Optional.empty();
			this.objects = Collections.unmodifiableList(new ArrayList<>(objects));
		}

		private Capture(RuntimeException failure, List<CSG> objects) {
			snapshot = Optional.empty();
			this.failure = Optional.of(failure);
			this.objects = Collections.unmodifiableList(new ArrayList<>(objects));
		}

		List<CSG> objects() {
			return objects;
		}

		static Capture at(CaDoodleFile file, List<CSG> objects, int boundary) {
			try {
				FrozenRobotSnapshot snapshot = FrozenRobotSnapshot.capture(file, objects, boundary);
				return new Capture(snapshot, snapshot.frozenGeometry(objects, file.getCsgDBinstance()));
			} catch (RuntimeException failure) {
				return new Capture(failure, objects);
			}
		}

		static Capture loaded(FrozenRobotSnapshot snapshot, List<CSG> objects) {
			return new Capture(snapshot, objects);
		}

		Capture forObjects(List<CSG> objects, eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance database) {
			if (failure.isPresent())
				return new Capture(failure.get(), objects);
			try {
				FrozenRobotSnapshot updated = snapshot.get().forObjects(objects);
				return new Capture(updated, updated.frozenGeometry(objects, database));
			} catch (RuntimeException failure) {
				return new Capture(failure, objects);
			}
		}

		FrozenRobotSnapshot requireSnapshot() {
			if (failure.isPresent())
				throw new IllegalStateException("Cannot freeze this step because its robot snapshot failed",
						failure.get());
			return snapshot.get();
		}
	}
}
