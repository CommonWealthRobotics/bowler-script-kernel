package com.neuronrobotics.bowlerstudio.creature;

import java.util.Arrays;
import java.util.List;

import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.RobotFiducialGeometry;
import com.neuronrobotics.bowlerstudio.vitamins.Vitamins;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance;
import javafx.scene.transform.Affine;

/** Root-local fiducial geometry shared by document holes and placement previews. */
public final class RobotFiducialVisualizer {
	private RobotFiducialVisualizer() {
	}

	public static List<CSG> preview(CSGDatabaseInstance db) throws Exception {
		return arrange(Vitamins.get(db, "ElecFreakPin", "RoundRound"));
	}

	public static List<CSG> arrange(CSG pin) {
		CSG centered = pin.movex(-(pin.getMinX() + pin.getMaxX()) / 2).movey(-(pin.getMinY() + pin.getMaxY()) / 2)
				.movez(-(pin.getMinZ() + pin.getMaxZ()) / 2);
		return Arrays.asList(centered, centered.movex(8), centered.movey(8));
	}

	public static CSG createDocumentHole(CSGDatabaseInstance db, String name, String robotName, Affine root)
			throws Exception {
		return RobotFiducialGeometry.capture(preview(db)).createHole(name, robotName).setManipulator(root)
				.setIsMotionLock(true).setIsAlwaysShow(false).setNoScale(true).setIsLock(false);
	}
}
