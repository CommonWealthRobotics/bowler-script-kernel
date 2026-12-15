package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

public interface ICadoodleSaveStatusUpdate {
	public void renderSplashFrame(int percent, String message);

	/** Reports failures even when replay continues; callbacks must be idempotent. */
	default void onFailure(Throwable failure) {
	}
}
