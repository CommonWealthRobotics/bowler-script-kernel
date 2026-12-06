package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import java.util.ArrayList;
import java.util.function.IntConsumer;

import eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance;
import eu.mihosoft.vrl.v3d.parametrics.IParameterChanged;
import eu.mihosoft.vrl.v3d.parametrics.LengthParameter;

/** Integer station count; validate before the parameter API converts to microns. */
final class BezierSliceParameter extends LengthParameter {
	private boolean initialized;
	private final IParameterChanged synchronization;

	BezierSliceParameter(CSGDatabaseInstance db, String key, int fallback, IntConsumer onChange) {
		super(db, key, (double) fallback, options());
		synchronization = (name, parameter) -> {
			int count = validate(parameter.getMM());
			include(count);
			onChange.accept(count);
		};
		db.addParameterListener(key, synchronization);
		initialized = true;
		include((int) getMM());
	}

	private static ArrayList<Double> options() {
		ArrayList<Double> values = new ArrayList<>();
		for (int i = 2; i <= 64; i++)
			values.add((double) i);
		values.add(96.0);
		values.add(128.0);
		values.add(256.0);
		return values;
	}

	static int validate(double value) {
		if (!Double.isFinite(value) || value < 2 || value > Integer.MAX_VALUE || value != Math.rint(value))
			throw new IllegalArgumentException("Slices must be an integer between 2 and " + Integer.MAX_VALUE);
		return (int) value;
	}

	private void include(int value) {
		String option = Double.toString(value);
		if (!getOptions().contains(option))
			getOptions().add(option);
	}

	void detach() {
		getInstance().removeParameterListener(getName(), synchronization);
	}

	@Override
	public void setMM(double value) {
		validate(value);
		super.setMM(value);
	}

	@Override
	public void setValue(Long value) {
		if (value == null || value % 1000 != 0)
			throw new IllegalArgumentException("Slices must be an integer");
		validate(value / 1000.0);
		if (initialized && value.equals(getValue()))
			return;
		super.setValue(value);
	}
}
