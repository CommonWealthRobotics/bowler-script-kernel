package com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.neuronrobotics.bowlerstudio.creature.MobileBaseBuilder;
import com.neuronrobotics.bowlerstudio.physics.TransformFactory;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleFile;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.MissingManipulatorException;
import javafx.application.Platform;
import javafx.scene.transform.Affine;

/** Shared root-frame ownership and geometry conversion for robot bodies. */
public final class RobotBodyTransforms {
	private RobotBodyTransforms() {
	}

	public static TransformNR worldFromRoot(MobileBase base) {
		return base.getFiducialToGlobalTransform().times(base.getRobotToFiducialTransform());
	}

	public static Affine root(MobileBase base) {
		synchronized (base) {
			if (base.getRootListener() == null) {
				Affine affine = new Affine();
				TransformFactory.nrToAffine(worldFromRoot(base), affine);
				base.setRootListener(affine);
			}
			return (Affine) base.getRootListener();
		}
	}

	public static TransformNR worldFromLocal(CSG csg) {
		try {
			return csg.hasManipulator() ? TransformFactory.affineToNr(csg.getManipulator()) : new TransformNR();
		} catch (MissingManipulatorException e) {
			throw new IllegalStateException(e);
		}
	}

	public static TransformNR worldFromLocal(CaDoodleFile file, CSG csg) {
		if (csg.getMobileBaseName().isPresent()) {
			MobileBaseBuilder builder = file.getRobots().get(csg.getMobileBaseName().get());
			if (builder != null && owns(builder.getMobileBase(), csg))
				return worldFromRoot(builder.getMobileBase());
		}
		return worldFromLocal(csg);
	}

	public static boolean owns(MobileBase base, CSG csg) {
		if (csg.getLimbName().isPresent() || !csg.hasManipulator())
			return false;
		try {
			return csg.getManipulator() == base.getRootListener();
		} catch (MissingManipulatorException e) {
			throw new IllegalStateException(e);
		}
	}

	public static Map<String, MobileBase> selectedBases(CaDoodleFile file, List<String> names) {
		return selectedBases(file, names, file.getCurrentState());
	}

	public static Map<String, MobileBase> selectedBases(CaDoodleFile file, List<String> names, List<CSG> state) {
		Map<String, MobileBase> selected = new LinkedHashMap<String, MobileBase>();
		for (CSG csg : state) {
			if (!names.contains(csg.getName()) || csg.isLock() || !csg.getMobileBaseName().isPresent())
				continue;
			String name = csg.getMobileBaseName().get();
			MobileBaseBuilder builder = file.getRobots().get(name);
			if (builder != null && owns(builder.getMobileBase(), csg))
				selected.put(name, builder.getMobileBase());
		}
		return selected;
	}

	/** Copy geometry into the root frame without changing its world placement. */
	public static CSG attach(CaDoodleFile file, CSG source, String name, MobileBase base) {
		CSG copy = owns(base, source)
				? source.clone()
				: source.transformed(
						TransformFactory.nrToCSG(worldFromRoot(base).inverse().times(worldFromLocal(file, source))));
		copy.syncProperties(file.getCsgDBinstance(), source).setName(source.getName())
				.setRegenerate(source.getRegenerate());
		copy.setMobileBaseName(name);
		copy.setManipulator(root(base));
		return copy;
	}

	/** Preserve R and update F; never replace the shared root Affine. */
	public static void setPose(MobileBase base, TransformNR fiducialToGlobal) {
		root(base);
		base.stopDrive();
		base.setGlobalToFiducialTransform(fiducialToGlobal.copy());
		TransformNR worldFromBody = worldFromRoot(base);
		for (DHParameterKinematics limb : base.getAllDHChains()) {
			limb.setGlobalToFiducialTransform(worldFromBody.copy());
			limb.setCurrentPoseTarget(limb.calcHome());
		}
		Runnable update = () -> TransformFactory.nrToAffine(worldFromRoot(base), root(base));
		if (Platform.isFxApplicationThread()) {
			update.run();
		} else {
			try {
				Platform.runLater(update);
			} catch (IllegalStateException offline) {
				update.run();
			}
		}
	}
}
