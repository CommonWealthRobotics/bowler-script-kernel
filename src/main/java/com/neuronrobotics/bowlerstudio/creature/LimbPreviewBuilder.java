package com.neuronrobotics.bowlerstudio.creature;

import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.AddRobotLimb;

import eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance;

/** Catalog geometry retains template channels instead of allocating robot controller channels. */
final class LimbPreviewBuilder extends MobileBaseBuilder {
	LimbPreviewBuilder(CSGDatabaseInstance db, String directory, String name) {
		super(db, directory, name);
	}

	@Override
	public void addLimb(AddRobotLimb operation, boolean forceLoad) {
		super.addLimb(operation, true);
	}

	@Override
	protected boolean requiresActuatorAllocation() {
		return false;
	}
}
