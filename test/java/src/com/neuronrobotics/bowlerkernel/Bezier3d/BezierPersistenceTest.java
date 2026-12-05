package com.neuronrobotics.bowlerkernel.Bezier3d;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.File;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import com.google.gson.*;

public class BezierPersistenceTest {
	static File file() throws Exception {
		Path dir = Paths.get("build", "bezier-tests");
		Files.createDirectories(dir);
		return Files.createTempFile(dir, "curve", ".json").toFile();
	}

	@Test
	public void preservesUnknownDataAndReadsLegacyCount() throws Exception {
		File file = file();
		Files.write(file.toPath(),
				"{\"extension\":{\"text\":\"keep\"},\"bezier\":{\"custom\":true,\"number of points\":[7]}}"
						.getBytes(StandardCharsets.UTF_8));
		BezierPersistence data = new BezierPersistence(file);
		assertEquals(7, data.count(3));
		data.put("control one", 1, 2, 3);
		JsonObject saved = new JsonParser().parse(data.snapshot()).getAsJsonObject();
		assertEquals("keep", saved.getAsJsonObject("extension").get("text").getAsString());
		assertTrue(saved.getAsJsonObject("bezier").get("custom").getAsBoolean());
	}

	@Test(expected = IllegalArgumentException.class)
	public void rejectsMalformedProfile() throws Exception {
		File file = file();
		Files.write(file.toPath(), "{\"bezier\":{\"profile first\":[1,2,3,4]}}".getBytes(StandardCharsets.UTF_8));
		new BezierPersistence(file).profile("profile first");
	}

	@Test(expected = IllegalArgumentException.class)
	public void rejectsFractionalCount() throws Exception {
		File file = file();
		Files.write(file.toPath(), "{\"bezier\":{\"number of points\":[2.5]}}".getBytes(StandardCharsets.UTF_8));
		new BezierPersistence(file).count(4);
	}
}
