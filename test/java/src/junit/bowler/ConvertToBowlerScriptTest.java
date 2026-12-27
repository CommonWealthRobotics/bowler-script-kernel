package junit.bowler;

import static org.junit.Assert.*;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.neuronrobotics.bowlerstudio.scripting.GroovyHelper;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleFile;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleJsonOperationAdapterFactory;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleOperation;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.ConvertToBowlerScript;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Cube;
import javafx.scene.paint.Color;

public class ConvertToBowlerScriptTest {
	@Rule
	public TemporaryFolder temporary = new TemporaryFolder();

	private CaDoodleFile project() throws Exception {
		return new CaDoodleFile()
				.setSelf(new File(temporary.newFolder("project with spaces and 'quote'"), "model.doodle"));
	}

	private ConvertToBowlerScript operation(CaDoodleFile project, String... names) {
		ConvertToBowlerScript operation = new ConvertToBowlerScript().setNames(Arrays.asList(names));
		operation.setCaDoodleFile(project);
		return operation;
	}

	private CSG cube(String name, double size, Color color) {
		CSG shape = new Cube(size).toCSG().setName(name).setColor(color);
		shape.setVolume(size * size * size);
		return shape;
	}

	private File companion(ConvertToBowlerScript operation) throws Exception {
		return new File(operation.getFile().getParentFile(), operation.getName() + ".3mf");
	}

	private String script(ConvertToBowlerScript operation) throws Exception {
		return new String(Files.readAllBytes(operation.getFile().toPath()), StandardCharsets.UTF_8);
	}

	private String translatedScript(ConvertToBowlerScript operation, int offset) throws Exception {
		String original = script(operation);
		String edited = original.replace("return back", "return back.collect { it.movex(" + offset + ") }");
		assertFalse("Translation edit must change the generated script", original.equals(edited));
		return edited;
	}

	private void assertShape(CSG shape, double size, Color color) {
		assertEquals(size, shape.getTotalX(), 0.001);
		assertEquals(size, shape.getTotalY(), 0.001);
		assertEquals(size, shape.getTotalZ(), 0.001);
		assertEquals(color, shape.getColor());
	}

	@Test
	public void executesGeneratedScriptAndReplacesOnlySelection() throws Throwable {
		CaDoodleFile project = project();
		ConvertToBowlerScript operation = operation(project, "selected");
		CSG untouched = cube("untouched", 11, Color.BLUE);
		CSG selected = cube("selected", 17, Color.RED);
		List<CSG> incoming = Arrays.asList(untouched, selected);
		List<CSG> result = operation.process(incoming);
		assertEquals(2, result.size());
		assertSame(untouched, result.get(0));
		assertSame(selected, incoming.get(1));
		assertShape(result.get(1), 17, Color.RED);
		assertEquals(operation.getName(), result.get(1).getName());
		assertFalse(selected.getName().equals(result.get(1).getName()));
		assertEquals("Bowler Script model 1", result.get(1).getUserDefinedName());
		assertEquals(project.getSelf().getAbsoluteFile().getParentFile(), operation.getFile().getParentFile());
		assertEquals("groovy", operation.getExtension());

		// Execute independently with the add-file argument contract; no script-location binding
		HashMap<String, Object> config = new HashMap<String, Object>();
		config.put("cadoodleFile", project);
		config.put("doodlefile", project.getSelf());
		ArrayList<Object> args = new ArrayList<Object>(Arrays.asList(operation.getName(), config));
		Object loaded = new GroovyHelper().inlineScriptRun(project.getCsgDBinstance(), operation.getFile(), args);
		assertTrue(loaded instanceof List);
		assertEquals(1, ((List<?>) loaded).size());
		assertShape((CSG) ((List<?>) loaded).get(0), 17, Color.RED);
	}

	@Test
	public void replayRefreshesGeometryAndPreservesExecutableEdits() throws Throwable {
		CaDoodleFile project = project();
		ConvertToBowlerScript operation = operation(project, "selected");
		operation.process(Collections.singletonList(cube("selected", 13, Color.RED)));
		String edited = translatedScript(operation, 31);
		Files.write(operation.getFile().toPath(), edited.getBytes(StandardCharsets.UTF_8));

		List<CSG> result = operation.process(Collections.singletonList(cube("selected", 19, Color.BLUE)));
		assertEquals(edited, script(operation));
		assertEquals(1, result.size());
		assertShape(result.get(0), 19, Color.BLUE);
		assertEquals(31, result.get(0).getCenterX(), 0.001);
		List<CSG> sources = CSG.fromThreeMF(companion(operation).toPath());
		assertEquals(1, sources.size());
		assertShape(sources.get(0), 19, Color.BLUE);
		assertEquals(0, sources.get(0).getCenterX(), 0.001);

		// Per-object regeneration must retain both the document arguments and database
		String editedAgain = edited.replace("movex(31)", "movex(47)");
		assertFalse("Regeneration edit must change the script", edited.equals(editedAgain));
		Files.write(operation.getFile().toPath(), editedAgain.getBytes(StandardCharsets.UTF_8));
		CSG regenerated = result.get(0).regenerate();
		assertShape(regenerated, 19, Color.BLUE);
		assertEquals(47, regenerated.getCenterX(), 0.001);
		assertEquals(result.get(0).getName(), regenerated.getName());
	}

	@Test
	public void parserRoundTripReplaysInRelocatedProject() throws Throwable {
		CaDoodleFile original = project();
		ConvertToBowlerScript operation = operation(original, "selected");
		operation.process(Collections.singletonList(cube("selected", 13, Color.RED)));
		String edited = translatedScript(operation, 23);
		Files.write(operation.getFile().toPath(), edited.getBytes(StandardCharsets.UTF_8));
		Gson gson = new GsonBuilder().excludeFieldsWithoutExposeAnnotation()
				.registerTypeAdapterFactory(new CaDoodleJsonOperationAdapterFactory()).create();
		CaDoodleOperation decoded = gson.fromJson(gson.toJson(operation, CaDoodleOperation.class),
				CaDoodleOperation.class);
		assertTrue(decoded instanceof ConvertToBowlerScript);
		ConvertToBowlerScript restored = (ConvertToBowlerScript) decoded;
		assertEquals(operation.getName(), restored.getName());
		assertEquals(operation.getNames(), restored.getNames());
		assertEquals(operation.getType(), restored.getType());

		CaDoodleFile moved = new CaDoodleFile().setSelf(new File(temporary.newFolder("relocated"), "moved.doodle"));
		restored.setCaDoodleFile(moved);
		Files.copy(operation.getFile().toPath(), restored.getFile().toPath());
		List<CSG> result = restored.process(Collections.singletonList(cube("selected", 29, Color.GREEN)));
		assertEquals(edited, script(restored));
		assertEquals(1, result.size());
		assertShape(result.get(0), 29, Color.GREEN);
		assertEquals(23, result.get(0).getCenterX(), 0.001);
	}

	@Test
	public void duplicatesAndMissingNamesDoNotDuplicateGeometry() throws Throwable {
		ConvertToBowlerScript operation = operation(project(), "selected", "selected", "missing", "second");
		// Public selection lists and deserialization can bypass the setter
		operation.getNames().add("selected");
		CSG untouched = cube("untouched", 11, Color.BLUE);
		List<CSG> result = operation
				.process(Arrays.asList(untouched, cube("selected", 13, Color.RED), cube("second", 17, Color.GREEN)));
		assertEquals(3, result.size());
		assertSame(untouched, result.get(0));
		assertShape(result.get(1), 13, Color.RED);
		assertShape(result.get(2), 17, Color.GREEN);
		assertFalse(result.get(1).getName().equals(result.get(2).getName()));
		assertEquals(2, CSG.fromThreeMF(companion(operation).toPath()).size());
	}

	@Test
	public void emptyAndMissingSelectionsProduceNoFilesOrPlaceholder() throws Exception {
		ConvertToBowlerScript operation = operation(project());
		CSG untouched = cube("untouched", 11, Color.BLUE);
		for (List<String> names : Arrays.asList(Collections.<String>emptyList(), Arrays.asList("missing", "missing"))) {
			operation.setNames(names);
			List<CSG> result = operation.process(Collections.singletonList(untouched));
			assertEquals(1, result.size());
			assertSame(untouched, result.get(0));
			assertFalse(operation.getFile().exists());
			assertFalse(companion(operation).exists());
		}
		assertTrue(operation.process(Collections.<CSG>emptyList()).isEmpty());
	}

	@Test
	public void missingSourcesNeverImportStaleFiles() throws Exception {
		ConvertToBowlerScript operation = operation(project(), "selected");
		operation.process(Collections.singletonList(cube("selected", 13, Color.RED)));
		byte[] geometry = Files.readAllBytes(companion(operation).toPath());
		String script = script(operation);
		for (List<String> names : Arrays.asList(Collections.<String>emptyList(),
				Collections.singletonList("selected"))) {
			operation.setNames(names);
			assertTrue(operation.process(Collections.<CSG>emptyList()).isEmpty());
			assertEquals(script, script(operation));
			assertArrayEquals(geometry, Files.readAllBytes(companion(operation).toPath()));
		}
	}
}
