package com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.neuronrobotics.bowlerstudio.scripting.cadoodle.BezierLoftOperation;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.BezierLoftPoseSnapshot;

/** Shared immutable context on every generated output; survives frozen object-stream caches. */
final class CalibrationStandSnapshot implements Serializable {
	private static final long serialVersionUID = 1L;
	static final String STORAGE_KEY = "calibration-stand-pose-snapshot";
	private final String standName, robotName;
	final List<String> activeConnections;
	final List<String> outputNames;
	final Map<String, BezierLoftPoseSnapshot> poses;
	final Map<String, String> failures;

	CalibrationStandSnapshot(CalibrationStand stand, List<String> active, Map<String, BezierLoftOperation> connections,
			Map<String, String> failures) {
		standName = stand.getName();
		robotName = stand.getRobotName();
		activeConnections = Collections.unmodifiableList(new ArrayList<>(active));
		outputNames = Collections.unmodifiableList(new ArrayList<>(stand.getNamesAddedInThisOperation()));
		Map<String, BezierLoftPoseSnapshot> captured = new LinkedHashMap<>();
		for (String key : active)
			if (!failures.containsKey(key))
				connections.get(key).capturePose().ifPresent(pose -> captured.put(key, pose));
		poses = Collections.unmodifiableMap(captured);
		this.failures = Collections.unmodifiableMap(new LinkedHashMap<>(failures));
	}

	boolean belongsTo(CalibrationStand stand) {
		return standName.equals(stand.getName()) && robotName.equals(stand.getRobotName());
	}
}
