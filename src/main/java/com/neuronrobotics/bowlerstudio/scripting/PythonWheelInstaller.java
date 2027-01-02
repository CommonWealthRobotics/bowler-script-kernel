package com.neuronrobotics.bowlerstudio.scripting;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Objects;

public final class PythonWheelInstaller {
	private final PackageInstallerCommand runner;

	public PythonWheelInstaller() {
		this(PackageInstallerCommand.system());
	}

	public PythonWheelInstaller(PackageInstallerCommand runner) {
		this.runner = Objects.requireNonNull(runner, "runner");
	}

	public void install(Path wheel, Path destination) throws IOException, InterruptedException {
		Path source = wheel.toAbsolutePath();
		Path target = destination.toAbsolutePath();
		if (!Files.isRegularFile(source) || !Files.isReadable(source)) {
			throw new IOException("Python wheel must be a readable file: " + source);
		}
		if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
			throw new IOException("Python virtual environment destination must not exist: " + target);
		}
		PackageInstallerCommand.runChecked(runner, Arrays.asList("python3", "-c", "import tkinter"),
				"Python editor requires system python3 with Tk (tkinter); install these prerequisites before retrying");
		Files.createDirectories(target.getParent());
		PackageInstallerCommand.runChecked(runner, Arrays.asList("python3", "-m", "venv", target.toString()),
				"Python virtual environment creation failed; system python3 must support venv and ensurepip");
		PackageInstallerCommand.runChecked(runner,
				Arrays.asList(target.resolve("bin/python").toString(), "-m", "pip", "install", source.toString()),
				"Python wheel installation failed inside the editor virtual environment");
	}
}
