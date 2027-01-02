package com.neuronrobotics.bowlerstudio.scripting;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Objects;

public final class MacPackageExtractor {
	private final PackageInstallerCommand runner;

	public MacPackageExtractor() {
		this(PackageInstallerCommand.system());
	}

	public MacPackageExtractor(PackageInstallerCommand runner) {
		this.runner = Objects.requireNonNull(runner, "runner");
	}

	public void extract(Path archive, Path destination) throws IOException, InterruptedException {
		Path source = archive.toAbsolutePath();
		Path target = destination.toAbsolutePath();
		if (!Files.isRegularFile(source) || !Files.isReadable(source)) {
			throw new IOException("macOS package must be a readable file: " + source);
		}
		if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
			throw new IOException("macOS package extraction destination must not exist: " + target);
		}
		Files.createDirectories(target.getParent());
		PackageInstallerCommand.runChecked(runner,
				Arrays.asList("pkgutil", "--expand-full", source.toString(), target.toString()),
				"macOS package extraction failed; pkgutil with --expand-full support is required");
	}
}
