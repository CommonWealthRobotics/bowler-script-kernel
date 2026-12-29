package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import eu.mihosoft.vrl.v3d.CSG;

/** Removes hardware mass overrides from printed geometry derived from a vitamin. */
public final class PrintedPartPhysicalMetadata {
	private PrintedPartPhysicalMetadata() {
	}

	/** Retains material selection and infill; mass and center follow the printed geometry. */
	public static void clearInheritedMass(CSG part) {
		part.getStorage().delete("massKg");
		part.getStorage().delete("massCentroid");
		part.getStorage().delete("materialDensity");
	}
}
