package com.neuronrobotics.bowlerstudio.creature.firmware;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.neuronrobotics.bowlerstudio.creature.ControllerOption;
import com.neuronrobotics.bowlerstudio.creature.MobileBaseBuilder;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleFile;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.AddRobotController;

/** Shared firmware naming and ordering for export and display. */
public final class FirmwareProjects {
	private FirmwareProjects() {
	}

	public static List<FirmwareDirectory> directories(ControllerOption option) {
		List<FirmwareDirectory> entries = option.getFirmwareDirectories();
		if (entries == null)
			throw new IllegalArgumentException("Firmware directories must be a list");
		for (FirmwareDirectory entry : entries) {
			if (entry == null || entry.getScope() == null)
				throw new IllegalArgumentException("A firmware directory and scope are required");
			component(entry.getName());
			if (entry.getGit() == null || entry.getGit().trim().isEmpty())
				throw new IllegalArgumentException("A firmware Git repository is required");
			String directory = entry.getDirectory();
			if (directory == null || directory.trim().isEmpty())
				throw new IllegalArgumentException("A repository-relative firmware directory is required");
			if (!".".equals(directory))
				for (String part : directory.split("/", -1))
					component(part);
		}
		return entries;
	}

	public static Map<AddRobotController, Integer> controllerNumbers(CaDoodleFile project) {
		Map<AddRobotController, Integer> numbers = new LinkedHashMap<>();
		int number = 1;
		for (MobileBaseBuilder builder : new TreeMap<>(project.getRobots()).values())
			for (AddRobotController controller : builder.getControllers())
				numbers.put(controller, number++);
		return numbers;
	}

	public static String folderName(FirmwareDirectory firmware, int number, String controllerType) {
		String name = component(firmware.getName());
		if (firmware.getScope() == FirmwareDirectory.Scope.SHARED)
			return name;
		if (firmware.getScope() != FirmwareDirectory.Scope.CONTROLLER || number < 1 || controllerType == null)
			throw new IllegalArgumentException("A firmware scope, controller number and type are required");
		return name + " " + number + " " + component(controllerType.replace(':', '-'));
	}

	private static String component(String value) {
		if (value == null || value.trim().isEmpty() || value.equals(".") || value.equals("..") || value.endsWith(".")
				|| value.endsWith(" "))
			throw new IllegalArgumentException("Expected a filename component: " + value);
		for (int i = 0; i < value.length(); i++)
			if (value.charAt(i) < 32 || "/\\:<>\"|?*".indexOf(value.charAt(i)) >= 0)
				throw new IllegalArgumentException("Expected a filename component: " + value);
		return value;
	}
}
