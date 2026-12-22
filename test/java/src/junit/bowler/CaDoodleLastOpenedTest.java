package junit.bowler;

import static org.junit.Assert.*;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleFile;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.Delete;

public class CaDoodleLastOpenedTest {
	private static final Gson JSON = new GsonBuilder().serializeNulls().create();

	@Rule
	public TemporaryFolder temporary = new TemporaryFolder();

	@Test
	public void newAndLegacyProjectsHaveNoRecordedOpen() throws Exception {
		assertEquals(-1, new CaDoodleFile().getTimeLastOpened());
		File file = temporary.newFile("legacy.doodle");
		write(file, "{\"timeCreated\":123,\"opperations\":[]}");
		byte[] before = Files.readAllBytes(file.toPath());
		assertEquals(-1, CaDoodleFile.fromFile(file, null, false).getTimeLastOpened());
		assertEquals(-1, CaDoodleFile.fromFile(file, null, false).getTimeLastOpened());
		assertArrayEquals(before, Files.readAllBytes(file.toPath()));
	}

	@Test
	public void openingOnlyChangesMemoryAndIsIncludedInNormalSerialization() throws Exception {
		File file = temporary.newFile("new.doodle");
		CaDoodleFile project = CaDoodleFile.fromFile(file, null, false);
		assertEquals(-1, project.getTimeLastOpened());
		long created = project.getTimeCreated();
		project.recordOpened(1000);
		assertEquals(1000, project.getTimeLastOpened());
		assertEquals(0, file.length());
		CaDoodleFile reloaded = CaDoodleFile.fromJsonString(project.toJson(), null, file, false);
		assertEquals(1000, reloaded.getTimeLastOpened());
		assertEquals(created, reloaded.getTimeCreated());
		assertFalse(project.isInitialized());
		assertEquals(1, temporary.getRoot().list().length);
	}

	@Test
	public void repeatedOpensLeaveProjectAndSidecarsUnchanged() throws Exception {
		File file = temporary.newFile("existing.doodle");
		CaDoodleFile fixture = new CaDoodleFile();
		fixture.setTimeCreated(123);
		fixture.getOperations().add(new Delete().setNames(Collections.singletonList("shape")));
		fixture.setCurrentIndex(1);
		JsonObject metadata = JSON.fromJson(fixture.toJson(), JsonObject.class);
		metadata.getAsJsonArray("opperations").get(0).getAsJsonObject().getAsJsonObject("data")
				.add("futureOperationField", JsonNull.INSTANCE);
		metadata.add("future", JSON.fromJson(
				"{\"nullable\":null,\"number\":1234567890123456789,\"timeline\":[1,2,3]}", JsonObject.class));
		write(file, JSON.toJson(metadata));
		byte[] original = Files.readAllBytes(file.toPath());
		List<String> sidecars = Arrays.asList("thumbnail.3mf", "BOM.json", "cache/object.csg", "images/0.png");
		for (String name : sidecars) {
			Path path = temporary.getRoot().toPath().resolve(name);
			Files.createDirectories(path.getParent());
			Files.write(path, name.getBytes(StandardCharsets.UTF_8));
		}
		for (long timestamp : new long[]{1000, 2000}) {
			CaDoodleFile project = CaDoodleFile.fromFile(file, null, false);
			project.recordOpened(timestamp);
			assertEquals(timestamp, project.getTimeLastOpened());
			assertFalse(project.isInitialized());
			assertEquals(123, project.getTimeCreated());
			assertEquals(1, project.getCurrentIndex());
			assertEquals(1, project.getOperations().size());
			assertTrue(project.getOperations().get(0) instanceof Delete);
			assertEquals(Collections.singletonList("shape"),
					((Delete) project.getOperations().get(0)).getNamesAddedInThisOperation());
			assertEquals(-1, CaDoodleFile.fromFile(file, null, false).getTimeLastOpened());
			assertArrayEquals(original, Files.readAllBytes(file.toPath()));
			assertEquals(timestamp,
					JSON.fromJson(project.toJson(), JsonObject.class).get("timeLastOpened").getAsLong());
			for (String name : sidecars)
				assertArrayEquals(name.getBytes(StandardCharsets.UTF_8),
						Files.readAllBytes(temporary.getRoot().toPath().resolve(name)));
		}
		byte[] beforeBrowse = Files.readAllBytes(file.toPath());
		assertEquals(-1, CaDoodleFile.fromFile(file, null, false).getTimeLastOpened());
		assertArrayEquals(beforeBrowse, Files.readAllBytes(file.toPath()));
	}

	@Test
	public void recordingAnOpenDoesNotRequireOrCreateAProjectFile() {
		File file = new File(temporary.getRoot(), "missing.doodle");
		CaDoodleFile project = new CaDoodleFile().setSelf(file);
		for (long timestamp : new long[]{1000, 2000}) {
			project.recordOpened(timestamp);
			assertEquals(timestamp, project.getTimeLastOpened());
			assertFalse(file.exists());
		}
		assertEquals(0, temporary.getRoot().list().length);
	}

	@Test
	public void openingThroughSymbolicLinkLeavesTargetAndLinkUnchanged() throws Exception {
		File target = temporary.newFile("target.doodle");
		write(target, "{\"timeCreated\":123}");
		Path link = temporary.getRoot().toPath().resolve("linked.doodle");
		try {
			Files.createSymbolicLink(link, target.toPath());
		} catch (IOException | UnsupportedOperationException unsupported) {
			org.junit.Assume.assumeNoException(unsupported);
		}
		byte[] original = Files.readAllBytes(target.toPath());
		CaDoodleFile project = CaDoodleFile.fromFile(link.toFile(), null, false);
		project.recordOpened(4000);
		assertEquals(4000, project.getTimeLastOpened());
		assertArrayEquals(original, Files.readAllBytes(target.toPath()));
		assertTrue(Files.isSymbolicLink(link));
		assertEquals(-1, CaDoodleFile.fromFile(target, null, false).getTimeLastOpened());
	}

	private static void write(File file, String json) throws IOException {
		Files.write(file.toPath(), json.getBytes(StandardCharsets.UTF_8));
	}

}
