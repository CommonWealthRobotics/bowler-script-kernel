package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import com.neuronrobotics.bowlerkernel.Bezier3d.BezierEditor;
import com.neuronrobotics.bowlerstudio.physics.TransformFactory;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Transform;
import eu.mihosoft.vrl.v3d.Vector3d;
import eu.mihosoft.vrl.v3d.loft.BezierLoftPreviewSnapshot;

/** Generation context only; edited control vectors always belong to the live source. */
public final class BezierLoftPoseSnapshot implements Serializable {
	private static final long serialVersionUID = 1L;
	final String firstObject, secondObject;
	final Transform firstContact, secondContact;
	final Vector3d start, end;
	final List<Integer> indices;
	private final List<BezierLoftPreviewSnapshot> previews = new ArrayList<>();
	private final List<String> names = new ArrayList<>();
	private final List<Boolean> holes = new ArrayList<>();

	BezierLoftPoseSnapshot(BezierLoftOperation operation, BezierLoftCollection.Result prepared) {
		firstObject = operation.getObject1();
		secondObject = operation.getObject2();
		firstContact = TransformFactory.nrToCSG(operation.getContact1());
		secondContact = TransformFactory.nrToCSG(operation.getContact2());
		BezierEditor curve = operation.getEditor().get();
		start = curve.getStartPoint().clone();
		end = curve.getEndPoint().clone();
		indices = Collections.unmodifiableList(new ArrayList<>(prepared.indices));
		for (int i = 0; i < prepared.prepared.size(); i++) {
			previews.add(new BezierLoftPreviewSnapshot(prepared.prepared.get(i)));
			names.add(prepared.meshes.get(i).getName());
			holes.add(prepared.meshes.get(i).isHole());
		}
	}

	List<String> outputNames() {
		return Collections.unmodifiableList(names);
	}

	List<CSG> preview(BezierEditor curve, Vector3d control1, Vector3d control2,
			Map<String, Transform> displayTransforms) {
		List<CSG> result = new ArrayList<>();
		for (int i = 0; i < previews.size(); i++)
			for (CSG slice : previews.get(i).preview(curve.getStartPoint(), control1, control2, curve.getEndPoint())) {
				slice.setIsHole(holes.get(i));
				result.add(slice.transformed(displayTransforms.getOrDefault(names.get(i), new Transform())));
			}
		return Collections.unmodifiableList(result);
	}
}
