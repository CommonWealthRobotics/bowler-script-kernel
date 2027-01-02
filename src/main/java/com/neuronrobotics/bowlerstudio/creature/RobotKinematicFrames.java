package com.neuronrobotics.bowlerstudio.creature;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.neuronrobotics.bowlerstudio.physics.TransformFactory;
import com.neuronrobotics.sdk.addons.kinematics.AbstractLink;
import com.neuronrobotics.sdk.addons.kinematics.DHLink;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

import javafx.scene.transform.Affine;

/** Live render frames derived from the robot's kinematic model. */
public final class RobotKinematicFrames {
	private RobotKinematicFrames() {
	}

	/** Initialize frame ownership and positions on FX; no CAD generation or script loading. */
	public static void initialize(MobileBase base) {
		Map<Affine, TransformNR> frames = new LinkedHashMap<>();
		collect(base, base.getFiducialToGlobalTransform(), frames, Collections.emptyMap());
		for (Map.Entry<Affine, TransformNR> frame : frames.entrySet())
			TransformFactory.nrToAffine(frame.getValue(), frame.getKey());
	}

	static void collect(MobileBase base, TransformNR parent, Map<Affine, TransformNR> frames,
			Map<DHParameterKinematics, double[]> joints) {
		TransformNR body = parent.times(base.getRobotToFiducialTransform());
		synchronized (base) {
			if (base.getRootListener() == null)
				base.setRootListener(new Affine());
			frames.put((Affine) base.getRootListener(), body);
		}
		for (DHParameterKinematics limb : base.getAllDHChains()) {
			TransformNR origin = body.times(limb.getRobotToFiducialTransform());
			if (limb.getRootListener() == null)
				limb.setRootListener(new Affine());
			frames.put((Affine) limb.getRootListener(), origin);
			double[] position = joints.containsKey(limb) ? joints.get(limb) : limb.getCurrentJointSpaceVector();
			List<TransformNR> links = limb.getChain().getChainInFrame(position, origin);
			for (int i = 0; i < links.size(); i++) {
				DHLink dh = limb.getChain().getLinks().get(i);
				if (!(dh.getListener() instanceof Affine))
					dh.setListener(new Affine());
				Affine frame = (Affine) dh.getListener();
				AbstractLink link = limb.getAbstractLink(i);
				if (link.getGlobalPositionListener() == null)
					link.setGlobalPositionListener(frame);
				TransformNR pose = links.get(i);
				frames.put(frame, pose);
				if (link.getGlobalPositionListener() instanceof Affine)
					frames.put((Affine) link.getGlobalPositionListener(), pose);
				MobileBase follower = limb.getSlaveMobileBase(i);
				if (follower != null)
					collect(follower, pose, frames, joints);
			}
		}
	}
}
