package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

import com.neuronrobotics.manifold3d.NonManifoldShapeError;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.ColinearPointsException;

/** Editable Bowler script with live source geometry in a companion 3MF. */
public class ConvertToBowlerScript extends ConvertToFileOperation {
	@Override
	protected String getOutputDisplayName() {
		return "Bowler Script model";
	}

	@Override
	public String getExtension() {
		return "groovy";
	}

	@Override
	public ConvertToBowlerScript setNames(List<String> names) {
		super.setNames(new ArrayList<String>(new LinkedHashSet<String>(names)));
		return this;
	}

	@Override
	public List<CSG> process(List<CSG> incoming) {
		// Normalize deserialized selections too; duplicate names must not duplicate geometry
		setNames(getNames());
		for (CSG shape : incoming) {
			if (getNames().contains(shape.getName()))
				return super.process(incoming);
		}
		// No source geometry; never import a stale script or create a placeholder
		return new ArrayList<CSG>(incoming);
	}

	@Override
	protected void refreshLiveFiles(List<CSG> selected) throws IOException {
		File threeMF = newThreeMFFile();
		try {
			CSG.toThreeMF(selected, true, threeMF.toPath());
		} catch (ColinearPointsException | NonManifoldShapeError e) {
			throw new IOException("Failed to export the shapes to " + threeMF, e);
		}
		if (!threeMF.exists())
			throw new IOException("Failed to export the shapes to " + threeMF);
	}

	@Override
	protected void writeFile(File target, List<CSG> selected) throws IOException {
		String script = "import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleFile\n"
				+ "import eu.mihosoft.vrl.v3d.CSG\n" + "import javafx.scene.paint.Color\n" + "\n"
				+ "CaDoodleFile project = args[1].cadoodleFile\n"
				+ "File projectDirectory = project.getSelf().getAbsoluteFile().getParentFile()\n"
				+ "File source = new File(projectDirectory, args[0] + '.3mf')\n"
				+ "List<CSG> shapes = CSG.fromThreeMF(source.toPath())\n" + "ArrayList<CSG> back = []\n"
				+ "for(int i=0;i<shapes.size();i++) {\n" + "	CSG part=shapes.get(i)\n"
				+ "	// Do Something with the part and set it back\n" + "	back.add(part)\n" + "}\n" + "\n"
				+ "return back";
		Files.write(target.toPath(), script.getBytes(StandardCharsets.UTF_8));
	}

	private File newThreeMFFile() {
		File directory = getCaDoodleFile().getSelf().getAbsoluteFile().getParentFile();
		return new File(directory, getName() + ".3mf");
	}
}
