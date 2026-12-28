package com.neuronrobotics.bowlerstudio.physics;

import java.util.List;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Vector3d;

/**
 * Uniform-density mass properties of a closed, consistently oriented triangle mesh.
 * Cavity boundaries must have opposite winding to exterior boundaries; reversing
 * the entire boundary is supported. Intersections and boundary topology are not
 * repaired or certified. Geometry is in millimeters; inertia is about the center
 * of mass, in world-aligned axes.
 */
public final class MeshMassProperties {
	private final double massKg;
	private final Vector3d center;
	private final double[] inertia;

	private MeshMassProperties(double massKg, Vector3d center, double[] inertia) {
		requirePositive(massKg, "Mass must be finite and positive");
		for (double value : new double[]{center.x, center.y, center.z})
			requireFinite(value, "Center of mass is not finite");
		for (double value : inertia)
			requireFinite(value, "Inertia is not finite");
		for (int i = 0; i < 3; i++)
			requirePositive(inertia[i], "Mesh has degenerate or nonphysical inertia");
		this.massKg = massKg;
		this.center = center.clone();
		this.inertia = inertia.clone();
	}

	/** Explicit massKg metadata overrides density, but not the geometric centroid. */
	public static MeshMassProperties of(CSG geometry, double densityKgPerM3) {
		if (geometry == null)
			throw new IllegalArgumentException("Geometry is required");
		requirePositive(densityKgPerM3, "Density must be finite and positive");
		double[] vertices = geometry.getVertices();
		long[] triangles = geometry.getTriangles();
		validateMesh(vertices, triangles);
		int first = (int) triangles[0] * 3;
		double[] reference = {vertices[first], vertices[first + 1], vertices[first + 2]};
		Sum[] moments = sums(4);
		for (int t = 0; t < triangles.length; t += 3) {
			double[][] p = triangle(vertices, triangles, t, reference, new double[3]);
			double volume = signedVolume(p);
			moments[0].add(volume);
			for (int axis = 0; axis < 3; axis++)
				moments[axis + 1].add(volume * (p[0][axis] + p[1][axis] + p[2][axis]) / 4);
		}
		double volume = moments[0].value();
		requirePositive(Math.abs(volume), "Mesh has zero or nonfinite signed enclosed volume");
		double[] offset = new double[3];
		for (int axis = 0; axis < 3; axis++) {
			offset[axis] = moments[axis + 1].value() / volume;
			requireFinite(offset[axis], "Mesh centroid is not finite");
		}
		// Integrate again around the centroid; avoid subtracting large raw second moments.
		Sum[] second = sums(6);
		int[] rows = {0, 1, 2, 0, 0, 1};
		int[] cols = {0, 1, 2, 1, 2, 2};
		for (int t = 0; t < triangles.length; t += 3) {
			double[][] p = triangle(vertices, triangles, t, reference, offset);
			double v = signedVolume(p);
			for (int k = 0; k < 6; k++) {
				int i = rows[k];
				int j = cols[k];
				double si = p[0][i] + p[1][i] + p[2][i];
				double sj = p[0][j] + p[1][j] + p[2][j];
				// Tetrahedral integral of x_i*x_j = V/20 * (sum_i*sum_j + dot_ij).
				second[k].add(v * (si * sj + p[0][i] * p[0][j] + p[1][i] * p[1][j] + p[2][i] * p[2][j]) / 20);
			}
		}
		double mass = Math.abs(volume) * 1e-9 * densityKgPerM3;
		if (geometry.hasMassSet()) {
			Object explicit = geometry.getStorage().getValue("massKg").get();
			if (!(explicit instanceof Number))
				throw new IllegalArgumentException("massKg metadata must be numeric");
			mass = ((Number) explicit).doubleValue();
		}
		requirePositive(mass, "Mass must be finite and positive");
		double[] covariance = new double[6];
		for (int k = 0; k < 6; k++)
			covariance[k] = second[k].value() / volume * mass * 1e-6;
		for (int k = 0; k < 3; k++)
			requirePositive(covariance[k], "Mesh has degenerate or nonphysical second moments");
		return new MeshMassProperties(mass,
				new Vector3d(reference[0] + offset[0], reference[1] + offset[1], reference[2] + offset[2]),
				new double[]{covariance[1] + covariance[2], covariance[0] + covariance[2],
						covariance[0] + covariance[1], -covariance[3], -covariance[4], -covariance[5]});
	}

	/** Combine disjoint parts, including parts with different effective densities. */
	public static MeshMassProperties combine(List<MeshMassProperties> parts) {
		if (parts == null || parts.isEmpty())
			throw new IllegalArgumentException("At least one mass-properties part is required");
		for (MeshMassProperties part : parts)
			if (part == null)
				throw new IllegalArgumentException("Mass-properties parts must not be null");
		Vector3d reference = parts.get(0).center;
		Sum total = new Sum();
		for (MeshMassProperties part : parts)
			total.add(part.massKg);
		double mass = total.value();
		requirePositive(mass, "Combined mass must be finite and positive");
		Sum[] offsets = sums(3);
		for (MeshMassProperties part : parts) {
			double weight = part.massKg / mass;
			offsets[0].add((part.center.x - reference.x) * weight);
			offsets[1].add((part.center.y - reference.y) * weight);
			offsets[2].add((part.center.z - reference.z) * weight);
		}
		Vector3d center = new Vector3d(reference.x + offsets[0].value(), reference.y + offsets[1].value(),
				reference.z + offsets[2].value());
		Sum[] result = sums(6);
		for (MeshMassProperties part : parts) {
			double x = ((part.center.x - reference.x) - offsets[0].value()) * 1e-3;
			double y = ((part.center.y - reference.y) - offsets[1].value()) * 1e-3;
			double z = ((part.center.z - reference.z) - offsets[2].value()) * 1e-3;
			double[] shift = {y * y + z * z, x * x + z * z, x * x + y * y, -x * y, -x * z, -y * z};
			for (int k = 0; k < 6; k++) {
				result[k].add(part.inertia[k]);
				result[k].add(part.massKg * shift[k]);
			}
		}
		double[] inertia = new double[6];
		for (int k = 0; k < 6; k++)
			inertia[k] = result[k].value();
		return new MeshMassProperties(mass, center, inertia);
	}

	/** Use a measured centroid; retain the uniform-mesh approximation of central inertia. */
	public MeshMassProperties withCenterMillimeters(Vector3d measuredCenter) {
		return new MeshMassProperties(massKg, measuredCenter, inertia);
	}

	public double getMassKg() {
		return massKg;
	}

	public Vector3d getCenterMillimeters() {
		return center.clone();
	}

	/** MuJoCo fullinertia order: xx, yy, zz, xy, xz, yz; off-diagonals are tensor entries. */
	public double[] getInertiaKgMetersSquared() {
		return inertia.clone();
	}

	private static void validateMesh(double[] vertices, long[] triangles) {
		if (vertices == null || triangles == null || vertices.length == 0 || triangles.length == 0)
			throw new IllegalArgumentException("Mesh is empty");
		if (vertices.length % 3 != 0 || triangles.length % 3 != 0)
			throw new IllegalArgumentException("Mesh coordinates and triangle indices must be triples");
		for (double coordinate : vertices)
			requireFinite(coordinate, "Mesh contains nonfinite vertex coordinates");
		for (long index : triangles)
			if (index < 0 || index >= vertices.length / 3)
				throw new IllegalArgumentException("Mesh triangle index is outside the vertex array");
	}

	private static double[][] triangle(double[] vertices, long[] triangles, int t, double[] reference,
			double[] offset) {
		double[][] p = new double[3][3];
		for (int vertex = 0; vertex < 3; vertex++) {
			int index = (int) triangles[t + vertex] * 3;
			for (int axis = 0; axis < 3; axis++)
				p[vertex][axis] = (vertices[index + axis] - reference[axis]) - offset[axis];
		}
		return p;
	}

	private static double signedVolume(double[][] p) {
		return (p[0][0] * (p[1][1] * p[2][2] - p[1][2] * p[2][1]) + p[0][1] * (p[1][2] * p[2][0] - p[1][0] * p[2][2])
				+ p[0][2] * (p[1][0] * p[2][1] - p[1][1] * p[2][0])) / 6;
	}

	private static void requireFinite(double value, String message) {
		if (!Double.isFinite(value))
			throw new IllegalArgumentException(message);
	}

	private static void requirePositive(double value, String message) {
		if (!Double.isFinite(value) || value <= 0)
			throw new IllegalArgumentException(message);
	}

	private static Sum[] sums(int size) {
		Sum[] result = new Sum[size];
		for (int i = 0; i < size; i++)
			result[i] = new Sum();
		return result;
	}

	private static final class Sum {
		private double sum;
		private double correction;

		void add(double value) {
			double next = sum + value;
			correction += Math.abs(sum) >= Math.abs(value) ? (sum - next) + value : (value - next) + sum;
			sum = next;
		}

		double value() {
			return sum + correction;
		}
	}
}
