package com.neuronrobotics.bowlerstudio.creature.firmware;

import com.google.gson.annotations.Expose;

/** A named firmware project within a Git repository. */
public final class FirmwareDirectory {
	public enum Scope {
		SHARED, CONTROLLER
	}

	@Expose
	private String name;
	@Expose
	private String git;
	@Expose
	private String directory;
	@Expose
	private Scope scope = Scope.CONTROLLER;

	private FirmwareDirectory() {
	}

	public FirmwareDirectory(String name, String git, String directory) {
		this(name, git, directory, Scope.CONTROLLER);
	}

	public FirmwareDirectory(String name, String git, String directory, Scope scope) {
		this.name = name;
		this.git = git;
		this.directory = directory;
		this.scope = scope;
	}

	public String getName() {
		return name;
	}

	public String getGit() {
		return git;
	}

	public String getDirectory() {
		return directory;
	}

	public Scope getScope() {
		return scope;
	}
}
