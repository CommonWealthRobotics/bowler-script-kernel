package com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot;

import java.io.File;
import java.nio.file.NoSuchFileException;
import java.util.ArrayList;
import java.util.List;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;

import com.neuronrobotics.bowlerstudio.physics.TransformFactory;

import com.google.gson.annotations.Expose;
import com.neuronrobotics.bowlerstudio.creature.MobileBaseBuilder;
import com.neuronrobotics.bowlerstudio.creature.RobotFiducialVisualizer;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.AbstractAddFrom;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleOperation;
import eu.mihosoft.vrl.v3d.CSG;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleFile;

public class MakeRobot extends AbstractAddFrom {
	@Expose(serialize = true, deserialize = true)
	private List<String> assignedAsBase = new ArrayList<String>();
	@Expose(serialize = true, deserialize = true)
	private TransformNR initialPose;
	@Expose
	private TransformNR initialRootFrame;
	@Expose
	private TransformNR fiducialLocation;
	// Builder is runtime state;
	MobileBaseBuilder builder;

	@Override
	public String getType() {
		return "MakeRobot";
	}

	@Override
	public List<CSG> process(List<CSG> incoming) {
		nameIndex = 0;
		na.clear();
		ArrayList<CSG> result = new ArrayList<CSG>(incoming);
		try {
			MobileBase base = getBuilder().getMobileBase();
			captureInitialFrames(base);
			Map<CSG, TransformNR> worldFrames = new IdentityHashMap<>();
			for (CSG source : incoming)
				worldFrames.put(source, RobotBodyTransforms.worldFromLocal(getCaDoodleFile(), source).copy());
			Map<CSG, CSG> replacements = new IdentityHashMap<>();
			TransformNR desiredRoot = hasFiducialLocation() ? fiducialLocation : initialRootFrame;
			RobotFiducialEdit.rebaseLive(getBuilder(), desiredRoot);
			RobotBodyTransforms.setRootFrame(base, desiredRoot);
			RobotBodyTransforms.setPose(base, initialPose);
			getBuilder().build(getDb());
			// Legacy builders replay root snapshots; attachment belongs to the creation frame;
			RobotBodyTransforms.setRootFrame(base, desiredRoot);
			CaDoodleFile.applyToAllConstituantElements(false, assignedAsBase, result, (c, depth) -> {
				ArrayList<CSG> attached = new ArrayList<CSG>();
				CSG copy = c.transformed(TransformFactory
						.nrToCSG(RobotBodyTransforms.worldFromRoot(base).inverse().times(worldFrames.get(c))));
				copy.syncProperties(getDb(), c).setName(c.getName()).setRegenerate(c.getRegenerate());
				copy.setMobileBaseName(getName());
				copy.setManipulator(RobotBodyTransforms.root(base));
				replacements.put(c, copy);
				attached.add(copy);
				return attached;
			}, 1);
			result.clear();
			for (CSG source : incoming)
				result.add(replacements.containsKey(source) ? replacements.get(source) : source);
			CSG marker = Objects.requireNonNull(createFiducial(getName(), base), "fiducial");
			marker.setName(getOrderedName());
			result.add(marker);
		} catch (Exception e) {
			na.clear();
			throw new IllegalStateException("Unable to create robot " + getName(), e);
		}
		return result;
	}


	public void setFiducialLocation(TransformNR localR) {
		TransformNR next = Objects.requireNonNull(localR, "fiducial location").copy();
		if (getCaDoodleFile() != null) {
			captureInitialFrames(getBuilder().getMobileBase());
			RobotFiducialEdit.rebaseDefinitions(this, hasFiducialLocation() ? fiducialLocation : initialRootFrame,
					next);
		}
		fiducialLocation = next;
	}

	public boolean hasFiducialLocation() {
		return fiducialLocation != null;
	}

	public TransformNR getFiducialLocation() {
		if (!hasFiducialLocation())
			throw new IllegalStateException("No explicit fiducial location");
		return fiducialLocation.copy();
	}

	private void captureInitialFrames(MobileBase base) {
		if (initialPose == null)
			initialPose = base.getFiducialToGlobalTransform().copy();
		if (initialRootFrame == null)
			initialRootFrame = recoverInitialRootFrame(base);
	}

	private TransformNR recoverInitialRootFrame(MobileBase base) {
		// Legacy projects may have already saved the relocated root to builder XML;
		for (CaDoodleOperation operation : getCaDoodleFile().getOperations()) {
			if (operation instanceof SetRobotFiducial) {
				SetRobotFiducial fiducial = (SetRobotFiducial) operation;
				if (getName().equals(fiducial.getRobotName()))
					return fiducial.rootBeforeSnapshot().orElseGet(() -> base.getRobotToFiducialTransform().copy());
			}
		}
		return base.getRobotToFiducialTransform().copy();
	}

	protected CSG createFiducial(String name, MobileBase base) throws Exception {
		return RobotFiducialVisualizer.createDocumentHole(getDb(), name, getName(), RobotBodyTransforms.root(base));
	}

	@Override
	public File getFile() throws NoSuchFileException {
		try {
			return getBuilder().getFile();
		} catch (Exception e) {
			throw new NoSuchFileException(getName());
		}
	}

	public List<String> getNames() {
		return assignedAsBase;
	}

	public void setNames(List<String> assignedAsBase) {
		if (assignedAsBase.size() == 0)
			throw new RuntimeException("Can not create a robot without specifying a base");
		this.assignedAsBase = assignedAsBase;
	}

	/** Binds a prepared frozen builder without creating or rebuilding robot state. */
	public void restoreBuilder(MobileBaseBuilder builder) {
		this.builder = Objects.requireNonNull(builder, "builder");
	}

	/**
	 * @return the builder
	 */
	public MobileBaseBuilder getBuilder() {
		if (builder == null) {
			String strValue = getCaDoodleFile().getSelf().getAbsolutePath();
			File parentFile = new File(strValue).getParentFile();
			String source = parentFile.getAbsolutePath();
			builder = new MobileBaseBuilder(getDb(), source, getName() + "-mobilbase.xml");
		}
		return builder;
	}

}
