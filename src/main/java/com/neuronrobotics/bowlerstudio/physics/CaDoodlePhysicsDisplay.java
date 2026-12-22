package com.neuronrobotics.bowlerstudio.physics;

import java.util.IdentityHashMap;
import java.util.Map;

import eu.mihosoft.vrl.v3d.CSG;
import javafx.scene.shape.MeshView;
import javafx.scene.transform.Affine;

/** Binds free-body poses to a renderer; both methods run on the JavaFX thread. */
public interface CaDoodlePhysicsDisplay {
	void bind(CSG part, Affine pose);

	void clear();

	static CaDoodlePhysicsDisplay cachedMeshes() {
		return new CachedMeshPhysicsDisplay();
	}
}

final class CachedMeshPhysicsDisplay implements CaDoodlePhysicsDisplay {
	private final Map<MeshView, Affine> frames = new IdentityHashMap<>();

	@Override
	public void bind(CSG part, Affine pose) {
		MeshView mesh = part.getMesh();
		Affine previous = frames.put(mesh, pose);
		if (previous != null && previous != pose)
			mesh.getTransforms().remove(previous);
		if (!mesh.getTransforms().contains(pose))
			mesh.getTransforms().add(0, pose);
	}

	@Override
	public void clear() {
		for (Map.Entry<MeshView, Affine> entry : frames.entrySet())
			entry.getKey().getTransforms().remove(entry.getValue());
		frames.clear();
	}
}
