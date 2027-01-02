package com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import com.google.gson.annotations.Expose;
import com.neuronrobotics.bowlerstudio.creature.MobileBaseBuilder;
import com.neuronrobotics.bowlerstudio.physics.TransformFactory;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleOperation;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.ICadoodleOperationUndo;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.VitaminLocation;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

import eu.mihosoft.vrl.v3d.CSG;

/** Redefines the kinematics center without moving the robot's geometry or limbs. */
public class SetRobotFiducial extends CaDoodleOperation implements ICadoodleOperationUndo {
	@Expose
	private String robotName = "";
	@Expose
	private TransformNR location = new TransformNR();
	@Expose
	private boolean locationIsWorld = true;
	@Expose
	private boolean initialized = false;
	@Expose
	private TransformNR rootBefore = new TransformNR();
	@Expose
	private Map<String, TransformNR> limbsBefore = new LinkedHashMap<>();
	@Expose
	private Map<String, TransformNR> limbsAfter = new LinkedHashMap<>();
	@Expose
	private Map<String, TransformNR> vitaminsBefore = new LinkedHashMap<>();
	@Expose
	private Map<String, TransformNR> vitaminsAfter = new LinkedHashMap<>();
	private boolean undo;

	public SetRobotFiducial setRobotName(String name) {
		if (initialized)
			throw new IllegalStateException("The robot identity is already committed");
		robotName = Objects.requireNonNull(name, "robot name");
		return this;
	}

	public String getRobotName() {
		return robotName;
	}

	/** Accepts a world pose; committed placement is serialized relative to F. */
	public SetRobotFiducial setLocation(TransformNR worldPose) {
		if (initialized)
			throw new IllegalStateException("Create a new operation to relocate the center again");
		location = Objects.requireNonNull(worldPose, "world pose").copy();
		locationIsWorld = true;
		return this;
	}

	public TransformNR getLocation() {
		return location.copy();
	}

	@Override
	public String getType() {
		return "SetRobotFiducial";
	}

	@Override
	public List<String> getNamesAddedInThisOperation() {
		return Collections.emptyList();
	}

	private MobileBaseBuilder builder() {
		MobileBaseBuilder builder = getRobots().get(robotName);
		if (builder == null)
			throw new IllegalStateException("Missing robot builder: " + robotName);
		return builder;
	}

	@Override
	public List<CSG> process(List<CSG> incoming) {
		if (RobotFiducialEdit.creatorIsAuthoritative(this))
			return incoming;
		MobileBaseBuilder builder = builder();
		MobileBase base = builder.getMobileBase();
		if (!initialized) {
			rootBefore = base.getRobotToFiducialTransform().copy();
			if (locationIsWorld) {
				location = base.getFiducialToGlobalTransform().inverse().times(location);
				locationIsWorld = false;
			}
			TransformNR compensation = location.inverse().times(rootBefore);
			for (DHParameterKinematics limb : base.getAllDHChains()) {
				String name = limb.getScriptingName();
				TransformNR local = limb.getRobotToFiducialTransform().copy();
				limbsBefore.put(name, local);
				limbsAfter.put(name, compensation.times(local));
			}
			List<VitaminLocation> vitamins = new ArrayList<>(builder.getRootControllerVitamins());
			vitamins.addAll(base.getVitamins());
			for (VitaminLocation vitamin : vitamins) {
				TransformNR local = vitamin.getLocation().copy();
				vitaminsBefore.put(vitamin.getName(), local);
				vitaminsAfter.put(vitamin.getName(), compensation.times(local));
			}
			initialized = true;
		}
		TransformNR compensation = location.inverse().times(rootBefore);
		List<CSG> result = new ArrayList<>(incoming.size());
		for (CSG source : incoming) {
			if (RobotFiducialGeometry.belongsTo(source, robotName)) {
				source.setManipulator(RobotBodyTransforms.root(base));
				result.add(source);
				continue;
			}
			if (!RobotBodyTransforms.owns(base, source)) {
				result.add(source);
				continue;
			}
			CSG copy = source.transformed(TransformFactory.nrToCSG(compensation));
			copy.syncProperties(getDb(), source).setName(source.getName()).setColor(source.getColor())
					.setRegenerate(source.getRegenerate());
			copy.setManipulator(RobotBodyTransforms.root(base));
			result.add(copy);
		}
		builder.addFiducial(this);
		redo();
		return result;
	}

	Optional<TransformNR> rootBeforeSnapshot() {
		return initialized ? Optional.of(rootBefore.copy()) : Optional.empty();
	}

	public boolean isUndo() {
		return undo;
	}

	/** Restore the history flag without moving the model. */
	public void restoreUndoState(boolean undone) {
		undo = undone;
	}

	/** Absolute snapshots make rebuilds independent of current limb identities and prior replay. */
	public void applySnapshot(MobileBase base, boolean before) {
		if (RobotFiducialEdit.creatorIsAuthoritative(this))
			return;
		if (!initialized)
			throw new IllegalStateException("The center has not been committed");
		Map<String, TransformNR> limbs = before ? limbsBefore : limbsAfter;
		for (Map.Entry<String, TransformNR> entry : limbs.entrySet()) {
			DHParameterKinematics limb = base.getLimbByName(entry.getKey());
			if (limb != null)
				limb.setRobotToFiducialTransform(entry.getValue().copy());
		}
		Map<String, TransformNR> vitamins = before ? vitaminsBefore : vitaminsAfter;
		for (VitaminLocation vitamin : base.getVitamins()) {
			TransformNR local = vitamins.get(vitamin.getName());
			if (local != null)
				vitamin.setLocation(local.copy());
		}
		RobotBodyTransforms.setRootFrame(base, before ? rootBefore : location);
	}

	@Override
	public void undo() {
		undo = true;
		if (RobotFiducialEdit.creatorIsAuthoritative(this))
			return;
		applySnapshot(builder().getMobileBase(), true);
	}

	@Override
	public void redo() {
		undo = false;
		if (RobotFiducialEdit.creatorIsAuthoritative(this))
			return;
		applySnapshot(builder().getMobileBase(), false);
	}

	@Override
	public void pruneCleanup() {
		builder().removeFiducial(this);
	}
}
