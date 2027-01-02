package com.neuronrobotics.bowlerstudio.scripting;

import java.io.IOException;
import java.util.List;

@FunctionalInterface
public interface PackageInstallerCommand {
	int run(List<String> command) throws IOException, InterruptedException;

	static PackageInstallerCommand system() {
		return command -> {
			Process process = new ProcessBuilder(command).inheritIO().start();
			try {
				return process.waitFor();
			} catch (InterruptedException interrupted) {
				process.destroy();
				throw interrupted;
			}
		};
	}

	static void runChecked(PackageInstallerCommand runner, List<String> command, String description)
			throws IOException, InterruptedException {
		int exitCode;
		try {
			exitCode = runner.run(command);
		} catch (IOException failure) {
			throw new IOException(description + "; could not run " + command.get(0), failure);
		}
		if (exitCode != 0) {
			throw new IOException(description + "; exit code " + exitCode);
		}
	}
}
