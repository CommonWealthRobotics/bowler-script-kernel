package com.neuronrobotics.bowlerkernel.Bezier3d;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import eu.mihosoft.vrl.v3d.Polygon;
import eu.mihosoft.vrl.v3d.Vector3d;
import eu.mihosoft.vrl.v3d.Vertex;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** JSON document retaining extension fields owned by other clients. */
final class BezierPersistence {
	private final JsonObject root;
	private final JsonObject bezier;
	BezierPersistence(File file) {
		try {
			root = file.exists()
					? new JsonParser().parse(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8))
							.getAsJsonObject()
					: new JsonObject();
			if (!root.has("bezier"))
				root.add("bezier", new JsonObject());
			bezier = root.getAsJsonObject("bezier");
		} catch (Exception e) {
			throw new IllegalArgumentException("Invalid Bezier document: " + file, e);
		}
	}

	boolean has(String key) {
		return bezier.has(key);
	}

	double[] read(String key, int count) {
		JsonArray a = bezier.getAsJsonArray(key);
		if (a == null || a.size() != count)
			throw new IllegalArgumentException("Invalid " + key);
		double[] result = new double[count];
		for (int i = 0; i < count; i++) {
			if (!a.get(i).isJsonPrimitive() || !a.get(i).getAsJsonPrimitive().isNumber())
				throw new IllegalArgumentException("Invalid " + key);
			result[i] = a.get(i).getAsDouble();
			if (!Double.isFinite(result[i]))
				throw new IllegalArgumentException("Nonfinite " + key);
		}
		return result;
	}

	int count(int fallback) {
		double value = has("number of points") ? read("number of points", 1)[0] : fallback;
		if (value < 2 || value > Integer.MAX_VALUE || value != Math.rint(value))
			throw new IllegalArgumentException("Section count must be an integer >= 2");
		return (int) value;
	}

	Polygon profile(String key) {
		JsonArray a = bezier.getAsJsonArray(key);
		if (a == null || a.size() < 9 || a.size() % 3 != 0)
			throw new IllegalArgumentException("Invalid " + key);
		double[] xyz = read(key, a.size());
		List<Vector3d> points = new ArrayList<>();
		for (int i = 0; i < xyz.length; i += 3)
			points.add(new Vector3d(xyz[i], xyz[i + 1], xyz[i + 2]));
		try {
			return Polygon.fromPoints(points);
		} catch (Exception e) {
			throw new IllegalArgumentException("Invalid " + key, e);
		}
	}

	void put(String key, double... values) {
		JsonArray a = new JsonArray();
		for (double value : values)
			a.add(value);
		bezier.add(key, a);
	}

	void profile(String key, Polygon polygon) {
		JsonArray a = new JsonArray();
		for (Vertex v : polygon.getVertices()) {
			a.add(v.pos.x);
			a.add(v.pos.y);
			a.add(v.pos.z);
		}
		bezier.add(key, a);
	}

	void remove(String key) {
		bezier.remove(key);
	}

	String snapshot() {
		return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root);
	}
}
