package com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot;

import java.io.File;
import java.nio.file.NoSuchFileException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.google.gson.annotations.Expose;
import com.neuronrobotics.bowlerstudio.creature.MobileBaseBuilder;
import com.neuronrobotics.bowlerstudio.physics.TransformFactory;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.AbstractAddFrom;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.BezierLoftOperation;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleFile;
import com.neuronrobotics.bowlerstudio.vitamins.Vitamins;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;
import com.neuronrobotics.sdk.common.Log;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Vector3d;
import javafx.scene.paint.Color;

/** Independent supports with a persistent, limb-keyed Bezier source for each connection. */
public class CalibrationStand extends AbstractAddFrom {
	private enum TargetState {
		UNCONFIGURED, SELECTED
	}
	private enum PinState {
		UNLOADED, CAPTURED
	}
	@Expose
	private TargetState targetState = TargetState.UNCONFIGURED;
	@Expose
	private PinState pinState = PinState.UNLOADED;
	@Expose
	private String robotName;
	@Expose
	private Map<String, BezierLoftOperation> connections = new LinkedHashMap<>();
	@Expose
	private Map<String, String> supportNames = new LinkedHashMap<>();
	@Expose
	private List<String> activeConnections = new ArrayList<>();
	@Expose
	private int nextOutputSequence = 1;
	@Expose
	private RobotFiducialGeometry pinGeometry;
	private transient Map<String, String> connectionFailures = new LinkedHashMap<>();

	private static final class Connection {
		final String key;
		final BezierLoftOperation loft;
		final List<CSG> sources;
		final CSG cutter;
		Connection(String key, BezierLoftOperation loft, List<CSG> sources, CSG cutter) {
			this.key = key;
			this.loft = loft;
			this.sources = sources;
			this.cutter = cutter;
		}
	}

	public Map<String, String> getConnectionFailures() {
		return Collections.unmodifiableMap(new LinkedHashMap<>(connectionFailures));
	}

	public CalibrationStand setRobotName(String name) {
		if (Objects.requireNonNull(name, "robot name").trim().isEmpty())
			throw new IllegalArgumentException("Robot name must not be empty");
		robotName = name;
		targetState = TargetState.SELECTED;
		return this;
	}

	public String getRobotName() {
		if (targetState != TargetState.SELECTED)
			throw new IllegalStateException("Select a robot before generating its calibration stand");
		return robotName;
	}

	public List<BezierLoftOperation> getLofts() {
		List<BezierLoftOperation> active = new ArrayList<>();
		for (String key : activeConnections)
			active.add(connections.get(key));
		return Collections.unmodifiableList(active);
	}

	@Override
	public void setCaDoodleFile(CaDoodleFile file) {
		super.setCaDoodleFile(file);
		for (BezierLoftOperation loft : connections.values())
			loft.setCaDoodleFile(file);
	}

	@Override
	public String getType() {
		return "CalibrationStand";
	}

	@Override
	public File getFile() throws NoSuchFileException {
		throw new NoSuchFileException("Calibration stand curves have individual source files");
	}

	@Override
	public List<CSG> process(List<CSG> incoming) {
		MobileBaseBuilder builder = getRobots().get(getRobotName());
		if (builder == null)
			throw new IllegalArgumentException("The calibration stand robot is unavailable: " + robotName);
		List<CSG> physical = new ArrayList<>();
		List<CSG> markers = new ArrayList<>();
		for (CSG shape : incoming) {
			if (RobotFiducialGeometry.belongsTo(shape, robotName))
				markers.add(world(shape));
			else if (!shape.isHole() && shape.getMobileBaseName().filter(robotName::equals).isPresent())
				physical.add(world(shape));
		}
		if (markers.isEmpty())
			throw new IllegalArgumentException("The selected robot has no fiducial display hole");
		na.clear();
		activeConnections.clear();
		connectionFailures.clear();
		List<Connection> pending = new ArrayList<>();
		CSG base = CalibrationStandGeometry.base(physical).setName(getName()).setColor(Color.LIGHTGRAY);
		List<CSG> result = new ArrayList<>(incoming);
		addPart(result, base);
		TransformNR root = RobotBodyTransforms.worldFromRoot(builder.getMobileBase());
		CSG rootHole = markers.size() == 1 ? markers.get(0) : CSG.unionAll(markers);
		CSG localHole = rootHole.transformed(TransformFactory.nrToCSG(root.inverse()));
		CSG localPad = CalibrationStandGeometry.pad(localHole);
		CSG pad = localPad.transformed(TransformFactory.nrToCSG(root));
		pending.add(addSupport(result, base, "base", pad, rootHole,
				root.times(new TransformNR((localPad.getMinX() + localPad.getMaxX()) / 2,
						(localPad.getMinY() + localPad.getMaxY()) / 2, CalibrationStandGeometry.PAD_THICKNESS))));
		for (DHParameterKinematics limb : builder.getMobileBase().getAllDHChains()) {
			CSG pin = pin();
			TransformNR pinCenter = CalibrationStandGeometry.limbFiducial(limb, pin);
			TransformNR tip = pinCenter.times(new TransformNR(0, 0, pin.getMaxZ()));
			CSG cone = CalibrationStandGeometry.cone(pin).transformed(TransformFactory.nrToCSG(tip));
			CSG hole = pin.transformed(TransformFactory.nrToCSG(pinCenter));
			pending.add(addSupport(result, base, "limb:" + limb.getScriptingName(), cone, hole,
					CalibrationStandGeometry.coneBack(tip)));
		}
		for (Connection connection : pending) {
			try {
				generateConnection(result, connection);
			} catch (RuntimeException failure) {
				connectionFailures.put(connection.key, failure.toString());
				Log.error("Calibration stand " + getName() + " retained its supports; connection " + connection.key
						+ " (" + connection.loft.getName() + ") failed");
				Log.error(failure);
			}
		}
		return result;
	}

	private CSG world(CSG shape) {
		return shape
				.transformed(TransformFactory.nrToCSG(RobotBodyTransforms.worldFromLocal(getCaDoodleFile(), shape)));
	}

	private CSG pin() {
		if (pinState == PinState.UNLOADED) {
			try {
				CSG pin = Vitamins.get(getDb(), "ElecFreakPin", "RoundRound");
				pin = pin.movex(-(pin.getMinX() + pin.getMaxX()) / 2).movey(-(pin.getMinY() + pin.getMaxY()) / 2)
						.movez(-(pin.getMinZ() + pin.getMaxZ()) / 2);
				capturePin(pin);
			} catch (Exception failure) {
				throw new IllegalStateException("Cannot load the limb fiducial pin", failure);
			}
		}
		return pinGeometry.createHole("calibration-pin", robotName);
	}

	void capturePin(CSG centeredPin) {
		pinGeometry = RobotFiducialGeometry.capture(Collections.singletonList(centeredPin));
		pinState = PinState.CAPTURED;
	}

	private Connection addSupport(List<CSG> result, CSG base, String key, CSG blank, CSG cutter, TransformNR back) {
		String supportName = supportNames.computeIfAbsent(key, ignored -> nextOutputName());
		CSG support = blank.difference(cutter).setName(supportName).setColor(Color.LIGHTGRAY).setIsHole(false);
		addPart(result, support);
		BezierLoftOperation loft = connections.computeIfAbsent(key,
				ignored -> new BezierLoftOperation(nextOutputName()).setInitialHandleLengthRatio(1)
						.setPreserveControlOffsets(true)
						.setAssemblyMode(BezierLoftOperation.AssemblyMode.UNION_CONVEX_SECTIONS)
						.setHandleExtensionPolicy(BezierLoftOperation.HandleExtensionPolicy.DISABLED));
		loft.setCaDoodleFile(getCaDoodleFile());
		loft.setAssemblyMode(BezierLoftOperation.AssemblyMode.UNION_CONVEX_SECTIONS).setPreserveControlOffsets(true)
				.setHandleExtensionPolicy(BezierLoftOperation.HandleExtensionPolicy.DISABLED);
		Vector3d target = new Vector3d(back.getX(), back.getY(), back.getZ());
		loft.setFirst(base.getName(), CalibrationStandGeometry.closestFace(base, target)).setSecond(supportName, back);
		// Loft the outside profile; preserve pin clearance where the pin extends beyond the support;
		List<CSG> sources = new ArrayList<>();
		sources.add(base);
		sources.add(blank.setName(supportName));
		activeConnections.add(key);
		return new Connection(key, loft, sources, cutter);
	}

	private void generateConnection(List<CSG> result, Connection connection) {
		List<CSG> generated = connection.loft.process(connection.sources);
		List<CSG> cleared = new ArrayList<>();
		for (CSG shape : generated)
			if (connection.loft.getNamesAddedInThisOperation().contains(shape.getName()))
				cleared.add(
						shape.difference(connection.cutter).syncProperties(getDb(), shape).setName(shape.getName()));
		for (CSG shape : cleared)
			addPart(result, shape);
	}

	private void addPart(List<CSG> result, CSG part) {
		part.getStorage().set("no-physics", true);
		result.add(part);
		addNameInThisOperation(part.getName());
	}

	private String nextOutputName() {
		while (true) {
			String candidate = getName() + "_" + nextOutputSequence++;
			if (supportNames.containsValue(candidate))
				continue;
			boolean curveName = false;
			for (BezierLoftOperation curve : connections.values())
				curveName |= curve.getName().equals(candidate);
			if (!curveName)
				return candidate;
		}
	}
}
