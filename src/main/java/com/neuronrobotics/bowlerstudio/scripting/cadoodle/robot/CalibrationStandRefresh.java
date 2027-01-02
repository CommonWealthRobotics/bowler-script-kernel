package com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.neuronrobotics.bowlerkernel.Bezier3d.BezierEditor;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleFile;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleOperation;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.MoveCenter;

import eu.mihosoft.vrl.v3d.CSG;

/** Refreshes derived jig geometry without adding history entries or modifying prior snapshots. */
public final class CalibrationStandRefresh {
	private CalibrationStandRefresh() {
	}

	public static List<CSG> afterModification(CaDoodleFile file, ModifyLimb modification, List<CSG> state) {
		if (state.isEmpty()
				|| file.getOperations().stream().noneMatch(operation -> operation instanceof CalibrationStand))
			return state;
		Set<String> robots = new HashSet<>();
		robots.add(modification.getBuilderName());
		return refresh(file, state, executionIndex(file, modification), robots, false);
	}

	public static List<CSG> afterBaseMove(CaDoodleFile file, MoveCenter movement, List<CSG> state) {
		Set<String> robots = movement.getMovedRobotNames();
		if (robots.isEmpty() || state.isEmpty()
				|| file.getOperations().stream().noneMatch(operation -> operation instanceof CalibrationStand))
			return state;
		return refresh(file, state, executionIndex(file, movement), robots, false);
	}

	private static int executionIndex(CaDoodleFile file, CaDoodleOperation operation) {
		return file.getExecutingOperationIndex(operation).orElseGet(() -> {
			int registered = file.getOperations().indexOf(operation);
			return registered >= 0 ? registered : file.getCurrentIndex();
		});
	}

	public static List<CSG> afterHistoryChange(CaDoodleFile file, Collection<CaDoodleOperation> crossed,
			List<CSG> state) {
		Set<String> robots = new HashSet<>();
		for (CaDoodleOperation operation : crossed)
			if (operation instanceof ModifyLimb)
				robots.add(((ModifyLimb) operation).getBuilderName());
			else if (operation instanceof CalibrationStand)
				robots.add(((CalibrationStand) operation).getRobotName());
			else if (operation instanceof MoveCenter)
				robots.addAll(((MoveCenter) operation).getMovedRobotNames());
		return BezierEditor.withoutPersistence(() -> refresh(file, state, file.getCurrentIndex(), robots, true));
	}

	/** Frozen snapshots and restored cursors also need their live curve editors in the effective frame. */
	public static List<CSG> atCurrentPose(CaDoodleFile file, List<CSG> state) {
		Set<String> robots = new HashSet<>();
		List<CaDoodleOperation> operations = file.getOperations();
		for (int i = 0; i < file.getCurrentIndex() && i < operations.size(); i++)
			if (operations.get(i) instanceof CalibrationStand)
				robots.add(((CalibrationStand) operations.get(i)).getRobotName());
		return BezierEditor.withoutPersistence(() -> refresh(file, state, file.getCurrentIndex(), robots, true));
	}

	private static List<CSG> refresh(CaDoodleFile file, List<CSG> state, int end, Set<String> robots, boolean cached) {
		List<CSG> result = state;
		if (robots.isEmpty() || state.isEmpty())
			return result;
		List<CaDoodleOperation> operations = file.getOperations();
		for (int i = 0; i < end && i < operations.size(); i++) {
			CaDoodleOperation operation = operations.get(i);
			if (!(operation instanceof CalibrationStand))
				continue;
			CalibrationStand stand = (CalibrationStand) operation;
			if (!robots.contains(stand.getRobotName()) || !file.getRobots().containsKey(stand.getRobotName()))
				continue;
			stand.setCaDoodleFile(file);
			List<CSG> previous = result;
			if (cached) {
				restoreCached(stand, result);
				continue;
			}
			result = replaceOutputs(stand, result);
			if (result != previous)
				for (String name : stand.getOwnedOutputNames())
					file.getBoundsCache().remove(name);
		}
		return result;
	}

	private static void restoreCached(CalibrationStand stand, List<CSG> incoming) {
		Set<String> owned = stand.getOwnedOutputNames();
		List<CSG> outputs = new ArrayList<>();
		for (CSG shape : incoming) {
			if (!owned.contains(shape.getName()))
				continue;
			outputs.add(shape);
			Optional<CalibrationStandSnapshot> snapshot = shape.getStorage()
					.getValue(CalibrationStandSnapshot.STORAGE_KEY);
			if (snapshot.isPresent() && snapshot.get().belongsTo(stand)) {
				stand.restoreSnapshot(snapshot.get());
				return;
			}
		}
		if (outputs.isEmpty())
			return;
		// Legacy snapshots acquire context once; keep their cached geometry and deletion intent intact;
		List<CSG> regenerated = replaceOutputs(stand, incoming);
		for (CSG shape : regenerated) {
			Optional<CalibrationStandSnapshot> snapshot = shape.getStorage()
					.getValue(CalibrationStandSnapshot.STORAGE_KEY);
			if (snapshot.isPresent() && snapshot.get().belongsTo(stand)) {
				for (CSG output : outputs)
					output.getStorage().set(CalibrationStandSnapshot.STORAGE_KEY, snapshot.get());
				return;
			}
		}
		throw new IllegalStateException("Cannot recover cached calibration context: " + stand.getName());
	}

	private static List<CSG> replaceOutputs(CalibrationStand stand, List<CSG> incoming) {
		Set<String> owned = stand.getOwnedOutputNames();
		Set<String> presentOutputs = new HashSet<>();
		Optional<Set<String>> previousGeneration = Optional.empty();
		List<CSG> sources = new ArrayList<>();
		for (CSG shape : incoming) {
			if (owned.contains(shape.getName())) {
				presentOutputs.add(shape.getName());
				Optional<List<String>> generated = shape.getStorage().getValue(CalibrationStand.GENERATION_OUTPUTS);
				if (generated.isPresent()) {
					if (!previousGeneration.isPresent())
						previousGeneration = Optional.of(new HashSet<>());
					previousGeneration.get().addAll(generated.get());
				}
			} else {
				sources.add(shape);
			}
		}
		// A deleted jig must not reappear merely because its creator remains in history;
		if (presentOutputs.isEmpty())
			return incoming;
		Set<String> deleted = new HashSet<>(previousGeneration.orElse(owned));
		deleted.removeAll(presentOutputs);
		List<CSG> regenerated = stand.process(sources);
		Set<String> produced = new HashSet<>(stand.getNamesAddedInThisOperation());
		Map<String, CSG> replacements = new LinkedHashMap<>();
		for (CSG shape : regenerated)
			if (produced.contains(shape.getName()))
				replacements.put(shape.getName(), shape);
		List<CSG> result = new ArrayList<>();
		for (CSG original : incoming) {
			if (!owned.contains(original.getName())) {
				result.add(original);
				continue;
			}
			CSG replacement = replacements.remove(original.getName());
			if (replacement != null) {
				replacement.setIsHide(original.isHide()).setIsHole(original.isHole()).setColor(original.getColor());
				if (original.isUserDefinedName())
					replacement.setUserDefinedName(original.getUserDefinedName());
				result.add(replacement);
			}
		}
		// Missing generated parts were deleted; parts omitted by failed generation can recover;
		for (CSG replacement : replacements.values())
			if (!deleted.contains(replacement.getName()))
				result.add(replacement);
		// Retain deletion intent even when a later generation also fails to produce that part;
		Set<String> expected = new HashSet<>(produced);
		expected.addAll(deleted);
		List<String> generation = Collections.unmodifiableList(new ArrayList<>(expected));
		for (CSG shape : result)
			if (produced.contains(shape.getName()))
				shape.getStorage().set(CalibrationStand.GENERATION_OUTPUTS, generation);
		return result;
	}
}
