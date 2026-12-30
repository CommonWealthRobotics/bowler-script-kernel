package com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot;

import com.google.gson.annotations.Expose;
import com.neuronrobotics.sdk.addons.kinematics.DHLink;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.DhLinkType;

/** Value-only DH geometry; joint targets are represented by offsets at zero. */
final class LimbDhSnapshot {
	@Expose
	private double[][] parameters;

	static LimbDhSnapshot capture(DHParameterKinematics limb, double[] joints) {
		int count = limb.getDhChain().getLinks().size();
		if (joints.length != count)
			throw new IllegalArgumentException("Joint count does not match DH chain");
		LimbDhSnapshot snapshot = new LimbDhSnapshot();
		snapshot.parameters = new double[count][4];
		for (int i = 0; i < count; i++) {
			DHLink link = limb.getDhLink(i);
			double theta = link.getTheta();
			double delta = link.getDelta();
			if (link.getLinkType() == DhLinkType.ROTORY)
				theta += Math.toRadians(joints[i]);
			else if (link.getLinkType() == DhLinkType.PRISMATIC)
				delta += joints[i];
			snapshot.parameters[i] = new double[]{theta, delta, link.getRadius(), link.getAlpha()};
		}
		return snapshot;
	}

	double[] apply(DHParameterKinematics limb) {
		if (limb.getDhChain().getLinks().size() != parameters.length)
			throw new IllegalStateException("Snapshot does not match limb DH chain");
		for (int i = 0; i < parameters.length; i++) {
			DHLink link = limb.getDhLink(i);
			double[] values = parameters[i];
			link.setTheta(values[0]);
			link.setDelta(values[1]);
			link.setRadius(values[2]);
			link.setAlpha(values[3]);
		}
		return new double[parameters.length];
	}
}
