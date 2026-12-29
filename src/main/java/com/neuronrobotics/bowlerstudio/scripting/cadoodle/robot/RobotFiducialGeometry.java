package com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot;

import java.util.List;
import java.util.Objects;

import com.google.gson.annotations.Expose;

import eu.mihosoft.vrl.v3d.CSG;
import javafx.scene.paint.Color;

/** Exact root-local preview mesh; disconnected pins remain one scene object. */
public final class RobotFiducialGeometry {
	public static final String OWNER_KEY = "CaDoodle_RobotFiducial_Owner";
	@Expose
	private double[] vertices = new double[0];
	@Expose
	private long[] triangles = new long[0];

	public static RobotFiducialGeometry capture(List<CSG> markers) {
		Objects.requireNonNull(markers, "marker meshes");
		if (markers.isEmpty())
			throw new IllegalArgumentException("A fiducial requires marker geometry");
		int vertexCount = 0, triangleCount = 0;
		for (CSG marker : markers) {
			Objects.requireNonNull(marker, "marker mesh");
			validate(marker.getVertices(), marker.getTriangles());
			vertexCount = Math.addExact(vertexCount, marker.getVertices().length);
			triangleCount = Math.addExact(triangleCount, marker.getTriangles().length);
		}
		RobotFiducialGeometry shape = new RobotFiducialGeometry();
		shape.vertices = new double[vertexCount];
		shape.triangles = new long[triangleCount];
		int vertexOffset = 0, triangleOffset = 0;
		for (CSG marker : markers) {
			System.arraycopy(marker.getVertices(), 0, shape.vertices, vertexOffset, marker.getVertices().length);
			for (long index : marker.getTriangles())
				shape.triangles[triangleOffset++] = index + vertexOffset / 3;
			vertexOffset += marker.getVertices().length;
		}
		validate(shape.vertices, shape.triangles);
		return shape;
	}

	private static void validate(double[] vertices, long[] triangles) {
		if (vertices == null || triangles == null || vertices.length == 0 || triangles.length == 0
				|| vertices.length % 3 != 0 || triangles.length % 3 != 0)
			throw new IllegalArgumentException("A fiducial requires a nonempty indexed triangle mesh");
		for (double coordinate : vertices)
			if (!Double.isFinite(coordinate))
				throw new IllegalArgumentException("Fiducial coordinates must be finite");
		for (long index : triangles)
			if (index < 0 || index >= vertices.length / 3)
				throw new IllegalArgumentException("Fiducial triangle index is outside the vertex array");
	}

	public CSG createHole(String name, String robotName) {
		validate(vertices, triangles);
		CSG hole = new CSG(vertices.clone(), triangles.clone(), Color.GRAY);
		hole.setName(name).setMobileBaseName(robotName).setIsHole(true).setNoScale(true).setIsAlwaysShow(true);
		hole.getStorage().set(OWNER_KEY, robotName);
		return hole;
	}

	public static boolean belongsTo(CSG shape, String robotName) {
		return shape.getStorage().<String>getValue(OWNER_KEY).map(robotName::equals).orElse(false);
	}
}
