package com.neuronrobotics.bowlerstudio.creature;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.concurrent.Callable;

/** Recognizes the exact legacy default; replacement scripts come from the URL resolver. */
final class DefaultControllerScriptMigration {
	private static final String LEGACY_SHA256 = "99602318f61dee0b2b1f47783075576c5f86978624b5688bbaea12ba30573a0d";

	private DefaultControllerScriptMigration() {
	}

	static void upgrade(Path script, Callable<File> defaultSource) throws Exception {
		byte[] current = Files.readAllBytes(script);
		if (!LEGACY_SHA256.equals(checksum(current)))
			return;
		File source = defaultSource.call();
		if (source == null || !source.isFile())
			throw new IOException("The default controller script is not a file: " + source);
		byte[] replacement = Files.readAllBytes(source.toPath());
		if (Arrays.equals(current, replacement))
			return;
		Path temporary = Files.createTempFile(script.getParent(), ".controller-upgrade-", ".groovy");
		try {
			Files.write(temporary, replacement);
			if (!Arrays.equals(current, Files.readAllBytes(script)))
				return;
			try {
				Files.move(temporary, script, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} catch (AtomicMoveNotSupportedException unavailable) {
				Files.move(temporary, script, StandardCopyOption.REPLACE_EXISTING);
			}
		} finally {
			Files.deleteIfExists(temporary);
		}
	}

	private static String checksum(byte[] source) throws Exception {
		byte[] digest = MessageDigest.getInstance("SHA-256").digest(source);
		StringBuilder text = new StringBuilder(64);
		for (byte value : digest) {
			text.append(Character.forDigit((value >>> 4) & 15, 16));
			text.append(Character.forDigit(value & 15, 16));
		}
		return text.toString();
	}
}
