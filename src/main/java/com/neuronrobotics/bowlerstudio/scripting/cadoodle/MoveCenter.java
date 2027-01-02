package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.CalibrationStandRefresh;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.RobotBodyTransforms;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.bowlerstudio.creature.MobileBaseBuilder;

import com.google.gson.annotations.Expose;
import com.neuronrobotics.bowlerstudio.physics.TransformFactory;
import com.neuronrobotics.sdk.addons.kinematics.math.RotationNR;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.PropertyStorage;
import eu.mihosoft.vrl.v3d.Transform;

public class MoveCenter extends CaDoodleOperation implements ICadoodleOperationUndo {
	@Expose(serialize = true, deserialize = true)
	private TransformNR location = null;
	@Expose(serialize = true, deserialize = true)
	private List<String> names = new ArrayList<String>();
	@Expose(serialize = true, deserialize = true)
	protected String name = null;
	@Expose(serialize = true, deserialize = true)
	private TransformNR workplane;
	@Expose(serialize = true, deserialize = true)
	private boolean dropMode = false;
	@Expose(serialize = true, deserialize = true)
	private boolean movesRobotBase;
	@Expose(serialize = true, deserialize = true)
	private Map<String, TransformNR> robotBefore = new LinkedHashMap<String, TransformNR>();
	@Expose(serialize = true, deserialize = true)
	private Map<String, TransformNR> robotAfter = new LinkedHashMap<String, TransformNR>();

	private void restore(Map<String, TransformNR> poses) {
		for (Map.Entry<String, TransformNR> entry : poses.entrySet()) {
			MobileBaseBuilder builder = getRobots().get(entry.getKey());
			if (builder != null)
				RobotBodyTransforms.setPose(builder.getMobileBase(), entry.getValue());
		}
	}

	@Override
	public void undo() {
		restore(robotBefore);
	}

	@Override
	public void redo() {
		restore(robotAfter);
	}

	/** Robot pose targets recorded by this operation; excludes geometry-only movement. */
	public Set<String> getMovedRobotNames() {
		return Collections.unmodifiableSet(new LinkedHashSet<>(robotAfter.keySet()));
	}

	@Override
	public void pruneCleanup() {
		// Pruned future operations have already been undone; do not overwrite later poses.
	}


	public String getName() {
		if (name == null) {
			name = (RandomStringFactory.generateRandomString());
		}
		return name;
	}

	@Override
	public String getType() {
		return "Move Center";
	}

	public static void set(String name, CSG c, TransformNR tf) {
		set(name, c, TransformFactory.nrToCSG(tf));
	}

	public static void set(String name, CSG c, Transform tf) {
		if (tf == null)
			throw new NullPointerException();
		if (name == null)
			throw new NullPointerException();
		if (c == null)
			throw new NullPointerException();
		PropertyStorage storage = c.getStorage();
		Optional<Object> o = storage.getValue("TFSet");
		ArrayList<String> tfs = null;
		if (!o.isPresent()) {
			tfs = new ArrayList<String>();
			storage.set("TFSet", tfs);
		} else {
			tfs = (ArrayList<String>) o.get();
		}
		boolean contains = false;
		for (String s : tfs) {
			if (s.contentEquals(name)) {
				contains = true;
				break;
			}
		}
		storage.set(name, tf);
		if (!contains)
			tfs.add(name);
	}

	public static Transform getTotalOffset(CSG c) {
		Transform nrToCSG = new Transform();
		PropertyStorage storage = c.getStorage();
		Optional<Object> o = storage.getValue("TFSet");
		if (o.isPresent()) {
			Transform start = new Transform();
			ArrayList<String> tfs = (ArrayList<String>) o.get();
			for (String s : tfs) {
				try {
					Transform transTmp = new Transform().apply((Transform) storage.getValue(s).get());
					start = transTmp.apply(start);
				} catch (Exception ex) {
					com.neuronrobotics.sdk.common.Log.error(ex);;
				}
			}
			nrToCSG = start;
		}
		return nrToCSG;
	}

	@Override
	public List<CSG> process(List<CSG> ic) {
		ArrayList<CSG> back = new ArrayList<CSG>();
		back.addAll(ic);

		if (location == null && !isDropMode())
			return back;
		if (isDropMode() && robotAfter.isEmpty()) {
			location = null;
			double targetDown = 0;
			for (String name : names) {
				for (CSG incoming : ic) {
					if (!name.contentEquals(incoming.getName()))
						continue;
					if (location != null)
						continue;
					Transform t = TransformFactory.nrToCSG(workplane);
					double downMove = -incoming
							.transformed(TransformFactory
									.nrToCSG(RobotBodyTransforms.worldFromLocal(getCaDoodleFile(), incoming)))
							.transformed(t.inverse()).getMinZ();
					if (downMove < 0 && downMove < targetDown)
						targetDown = downMove;
					if (downMove > 0 && downMove > targetDown)
						targetDown = downMove;
				}
			}
			location = workplane.times(new TransformNR(0, 0, targetDown)).times(workplane.inverse());
		}
		final Map<String, MobileBase> bases = movesRobotBase
				? RobotBodyTransforms.selectedBases(getCaDoodleFile(), names, ic)
				: java.util.Collections.emptyMap();
		for (Map.Entry<String, MobileBase> entry : bases.entrySet()) {
			String robot = entry.getKey();
			if (!robotAfter.containsKey(robot)) {
				TransformNR before = entry.getValue().getFiducialToGlobalTransform().copy();
				robotBefore.put(robot, before);
				robotAfter.put(robot, location.times(before));
			}
		}
		redo();
		CaDoodleFile.applyToAllConstituantElements(false, names, back, new ICadoodleRecursiveEvent() {
			@Override
			public ArrayList<CSG> process(CSG incoming, int depth) {

				for (MobileBase base : bases.values()) {
					if (RobotBodyTransforms.owns(base, incoming)) {
						ArrayList<CSG> unchanged = new ArrayList<CSG>();
						unchanged.add(incoming);
						return unchanged;
					}
				}
				Transform nrToCSG2 = TransformFactory.nrToCSG(location);
				if (!movesRobotBase && incoming.getMobileBaseName().isPresent()) {
					MobileBaseBuilder owner = getRobots().get(incoming.getMobileBaseName().get());
					if (owner != null && RobotBodyTransforms.owns(owner.getMobileBase(), incoming)) {
						TransformNR frame = RobotBodyTransforms.worldFromRoot(owner.getMobileBase());
						nrToCSG2 = TransformFactory.nrToCSG(frame.inverse().times(location).times(frame));
					}
				}
				if (incoming.isMotionLock()) {
					nrToCSG2 = new Transform();
				}
				CSG tmpToAdd = incoming.transformed(nrToCSG2)
						.syncProperties(getCaDoodleFile().getCsgDBinstance(), incoming).setName(incoming.getName())
						.setID(incoming);
				BezierLoftTransform.accumulate(incoming, tmpToAdd, nrToCSG2);
				ArrayList<CSG> b = new ArrayList<>();
				b.add(tmpToAdd);
				set(getName(), tmpToAdd, location);
				return b;
			}
		}, 1);

		return CalibrationStandRefresh.afterBaseMove(getCaDoodleFile(), this, back);
	}

	public boolean isWorkplaneNotOrigin(TransformNR w) {

		double epsilon = 0.00001;

		// Check for any translation
		double abst = Math.abs(w.getX());
		double abs2t = Math.abs(w.getY());
		double abs3t = Math.abs(w.getZ());

		if ((abst > epsilon) || (abs2t > epsilon) || (abs3t > epsilon))
			return true;

		// Check for any rotation
		RotationNR r = w.getRotation();

		double abs = Math.abs(r.getRotationAzimuthDegrees());
		double abs2 = Math.abs(r.getRotationElevationDegrees());
		double abs3 = Math.abs(r.getRotationTiltDegrees());

		return ((abs > epsilon) || (abs2 > epsilon) || (abs3 > epsilon));
	}

	public TransformNR getLocation() {
		return location;
	}

	public MoveCenter setLocation(TransformNR location) throws InvalidLocationMove {

		// if (isWorkplaneNotOrigin(location))
		this.location = location;
		// else
		// throw new InvalidLocationMove();

		return this;
	}

	public List<String> getNamesAddedInThisOperation() {
		return names;
	}

	public MoveCenter setNames(List<String> names, CaDoodleFile f) {

		for (String s : names) {
			boolean found = false;
			for (CSG c : f.getCurrentState()) {
				if (c.getName().contentEquals(s))
					found = true;
			}
			if (!found)
				throw new RuntimeException("Set a name that does not exist!!");
		}
		this.names = names;
		movesRobotBase = true;
		return this;
	}

	/** Move only selected geometry; call after setNames to override body promotion. */
	public MoveCenter setGeometryOnly() {
		movesRobotBase = false;
		return this;
	}

	public MoveCenter setDropMode(TransformNR workplane) {
		this.workplane = workplane;
		dropMode = true;
		return this;
	}

	public boolean isDropMode() {
		return dropMode;
	}

}
