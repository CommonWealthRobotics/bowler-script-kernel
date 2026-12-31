package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import java.util.List;

import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

import eu.mihosoft.vrl.v3d.CSG;
import javafx.scene.image.WritableImage;

public interface ICaDoodleStateUpdate {
	/** Stops operation-sensitive activity before project state changes. */
	public default void onOperationStart(CaDoodleOperation source) {
	}

	public void onUpdate(List<CSG> currentState, CaDoodleOperation source, CaDoodleFile file);

	public void onSaveSuggestion();

	public void onInitializationDone();

	public void onInitializationStart();

	public void onRegenerateDone();

	public void onRegenerateStart(CaDoodleOperation source);

	public void onWorkplaneChange(TransformNR newWP);

	public void onTimelineUpdate(int numberOfNew, WritableImage image);

	/** Thumbnail identity survives insertions and delayed rendering. */
	public default void onTimelineUpdate(int index, WritableImage image, CaDoodleOperation operation,
			CaDoodleFile file) {
		onTimelineUpdate(index, image);
	}
}
