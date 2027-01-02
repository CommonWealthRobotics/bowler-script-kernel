package com.neuronrobotics.bowlerstudio.creature.firmware;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.google.gson.GsonBuilder;
import com.neuronrobotics.bowlerstudio.creature.ControllerOption;
import com.neuronrobotics.bowlerstudio.creature.MobileBaseBuilder;
import com.neuronrobotics.bowlerstudio.scripting.ScriptingEngine;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleFile;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.AddRobotController;
import com.neuronrobotics.sdk.addons.kinematics.DHLink;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.LinkConfiguration;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

/** Project-local firmware collection; scripts are user-owned, JSON is generated. */
public final class FirmwareExporter {
	private static final int MAX_RADIO_ID_BYTES = (251 - 6 - 40) / 2;
	public static final String CARL_GIT = "https://github.com/madhephaestus/carl-the-hexapod.git";
	public interface TemplateResolver {
		File resolve(String git, String path) throws Exception;
	}
	private final TemplateResolver resolver;

	public FirmwareExporter() {
		this((git, path) -> ScriptingEngine.fileFromGit(git, path));
	}

	public FirmwareExporter(TemplateResolver resolver) {
		if (resolver == null)
			throw new IllegalArgumentException("A template resolver is required");
		this.resolver = resolver;
	}

	public synchronized File export(CaDoodleFile project, MobileBaseBuilder builder) throws Exception {
		if (project == null || builder == null || project.getSelf() == null)
			throw new IllegalArgumentException("A saved project and registered builder are required");
		Map<String, MobileBaseBuilder> registered = new LinkedHashMap<>(project.getRobots());
		List<String> names = new ArrayList<>(registered.keySet());
		Collections.sort(names);
		if (names.size() > 84)
			throw new IllegalArgumentException("Micro:bit radio supports only 84 distinct channels");
		int registrations = 0;
		List<Map<String, Object>> robots = new ArrayList<>();
		for (int i = 0; i < names.size(); i++) {
			String name = component(names.get(i));
			if (registered.get(name) == builder)
				registrations++;
			robots.add(configuration(registered.get(name), name, i));
		}
		if (registrations != 1)
			throw new IllegalArgumentException("Builder must be registered exactly once in this project");
		Path parent = project.getSelf().toPath().toAbsolutePath().getParent();
		if (!Files.isDirectory(parent) || project.getSelf().isDirectory())
			throw new IOException("Project parent directory does not exist");
		Path destination = parent.resolve("Firmware");
		List<DeviceProject> receivers = new ArrayList<>();
		Map<String, Path> templates = new LinkedHashMap<>();
		Set<String> deviceNames = new HashSet<>();
		Optional<Path> transmitterTemplate = Optional.empty();
		for (int i = 0; i < names.size(); i++) {
			String robotName = names.get(i);
			Map<String, Object> config = robots.get(i);
			for (AddRobotController controller : registered.get(robotName).getControllers()) {
				ControllerOption option = controller.getController();
				if (!supported(option))
					throw new IOException("Unsupported micro:bit controller: " + option.getType());
				String git = option.getFirmwareGit();
				String source = option.getFirmwareFile();
				if (present(git) != present(source))
					throw new IOException("Incomplete firmware metadata for " + option.getType());
				if (!present(git)) {
					git = CARL_GIT;
					source = "Firmware";
				}
				String sourceKey = git + "\0" + source;
				Path template = templates.get(sourceKey);
				if (template == null) {
					File resolved = resolver.resolve(git, source);
					if (resolved == null)
						throw new IOException("Firmware template not found: " + git + "/" + source);
					template = resolved.toPath();
					requireProject(template.resolve("Controller"));
					requireProject(template.resolve("Robot"));
					templates.put(sourceKey, template);
				}
				if (!transmitterTemplate.isPresent())
					transmitterTemplate = Optional.of(template.resolve("Controller"));
				String deviceName = robotName + "-" + component(controller.getName()) + "-Robot";
				if (!deviceNames.add(deviceName))
					throw new IllegalArgumentException("Duplicate firmware device directory: " + deviceName);
				List<Map<String, Object>> boardLinks = new ArrayList<>();
				for (Map<String, Object> link : linkConfigurations(config))
					if (controller.getName().equals(link.get("board"))) {
						Map<String, Object> receiverLink = new LinkedHashMap<>(link);
						receiverLink.remove("fiducial_transform");
						boardLinks.add(receiverLink);
					}
				receivers.add(new DeviceProject(template.resolve("Robot"), destination.resolve(deviceName),
						object("schema_version", 1, "robot", robotName, "board", controller.getName(), "radio",
								radio(i), "servo_count", 8, "links", boardLinks)));
			}
		}
		directory(destination);
		if (transmitterTemplate.isPresent()) {
			Path transmitter = destination.resolve("Controller");
			copyMissing(transmitterTemplate.get(), transmitter);
			writeJson(transmitter.resolve("controller.json"), object("schema_version", 1, "robots", robots));
		}
		for (DeviceProject receiver : receivers) {
			copyMissing(receiver.template, receiver.destination);
			writeJson(receiver.destination.resolve("receiver_config.json"), receiver.configuration);
		}
		return destination.toFile();
	}

	private static void requireProject(Path directory) throws IOException {
		if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
				|| !Files.isRegularFile(directory.resolve("main.py"), LinkOption.NOFOLLOW_LINKS))
			throw new IOException("Firmware template must be a self-contained directory with main.py: " + directory);
	}

	private static final class DeviceProject {
		final Path template;
		final Path destination;
		final Map<String, Object> configuration;

		DeviceProject(Path template, Path destination, Map<String, Object> configuration) {
			this.template = template;
			this.destination = destination;
			this.configuration = configuration;
		}
	}

	/** Builds configuration without loading firmware or connecting hardware. */
	public Map<String, Object> configuration(MobileBaseBuilder builder, String id, int channel) {
		if (channel < 0 || channel > 83)
			throw new IllegalArgumentException("Radio channel must be 0..83");
		component(id);
		if (id.getBytes(StandardCharsets.UTF_8).length > MAX_RADIO_ID_BYTES)
			throw new IllegalArgumentException("Radio robot id exceeds " + MAX_RADIO_ID_BYTES + " UTF-8 bytes: " + id);
		MobileBase base = builder.getMobileBase();
		if (!base.getParallelGroupNames().isEmpty())
			throw new IllegalArgumentException("Parallel mechanisms require a firmware solver implementation");
		List<Map<String, Object>> boards = new ArrayList<>();
		Map<String, Integer> capacities = new LinkedHashMap<>();
		Set<String> wukongBoards = new HashSet<>();
		for (AddRobotController controller : builder.getControllers()) {
			String board = component(controller.getName());
			if (board.getBytes(StandardCharsets.UTF_8).length > MAX_RADIO_ID_BYTES)
				throw new IllegalArgumentException(
						"Radio board id exceeds " + MAX_RADIO_ID_BYTES + " UTF-8 bytes: " + board);
			ControllerOption option = controller.getController();
			int count = servoCount(option);
			if (supported(option))
				wukongBoards.add(board);
			if (capacities.put(board, count) != null)
				throw new IllegalArgumentException("Duplicate board " + board);
			boards.add(
					object("id", board, "type", supported(option) ? "wukong" : option.getType(), "servo_count", count));
		}
		List<Map<String, Object>> links = new ArrayList<>();
		List<Map<String, Object>> limbs = new ArrayList<>();
		Set<String> used = new HashSet<>();
		Set<String> limbNames = new HashSet<>();
		for (DHParameterKinematics limb : base.getAllDHChains()) {
			String name = limb.getScriptingName();
			if (!limbNames.add(name))
				throw new IllegalArgumentException("Duplicate limb " + name);
			double[] initialJoints = limb.getCurrentJointSpaceVector();
			if (initialJoints == null || initialJoints.length != limb.getNumberOfLinks())
				throw new IllegalArgumentException("Current joint vector does not match limb " + name);
			initialJoints = initialJoints.clone();
			List<String> linkNames = new ArrayList<>();
			List<Map<String, Object>> dh = new ArrayList<>();
			for (int i = 0; i < limb.getNumberOfLinks(); i++) {
				if (limb.getFollowerMobileBase(i) != null)
					throw new IllegalArgumentException(
							"Follower mobile bases require a firmware solver implementation");
				LinkConfiguration c = limb.getLinkConfiguration(i);
				if (c.isPassive() || !c.getSlaveLinks().isEmpty())
					throw new IllegalArgumentException(
							"Passive and slave actuators require a firmware implementation: " + c.getName());
				String board = c.getDeviceScriptingName();
				Integer capacity = capacities.get(board);
				if (capacity == null)
					throw new IllegalArgumentException("Unknown controller board " + board);
				if (c.getHardwareIndex() < 0 || c.getHardwareIndex() >= (c.isTool() ? 2 : capacity))
					throw new IllegalArgumentException(
							"Board-local channel out of range: " + board + "/" + c.getHardwareIndex());
				if (!used.add(board + "/" + (c.isTool() ? "motor/" : "servo/") + c.getHardwareIndex()))
					throw new IllegalArgumentException("Duplicate board channel");
				if (!Double.isFinite(c.getScale()) || c.getScale() == 0 || !Double.isFinite(c.getStaticOffset())
						|| !Double.isFinite(c.getLowerLimit()) || !Double.isFinite(c.getUpperLimit())
						|| c.getLowerLimit() > c.getUpperLimit())
					throw new IllegalArgumentException("Invalid calibration for " + c.getName());
				if (wukongBoards.contains(board) && (c.getLowerLimit() < (c.isTool() ? -100 : 0)
						|| c.getUpperLimit() > (c.isTool() ? 100 : 180)))
					throw new IllegalArgumentException("Calibration exceeds WuKong hardware range for " + c.getName());
				double current = initialJoints[i];
				double hardwarePosition = current / c.getScale() + c.getStaticOffset();
				if (!Double.isFinite(current) || !Double.isFinite(hardwarePosition)
						|| hardwarePosition < c.getLowerLimit() || hardwarePosition > c.getUpperLimit())
					throw new IllegalArgumentException(
							"Current joint position exceeds calibrated limits for " + c.getName());
				String linkName = name + "/" + i;
				linkNames.add(linkName);
				links.add(object("name", linkName, "source_name", c.getName(), "board", board, "channel",
						c.getHardwareIndex(), "kind", c.isPrismatic() ? "prismatic" : c.isTool() ? "motor" : "revolute",
						"scale", c.getScale(), "offset", c.getStaticOffset(), "lower", c.getLowerLimit(), "upper",
						c.getUpperLimit(), "fiducial_transform", matrix(c.getLinkFiducialTransform())));
				DHLink step = limb.getChain().getLinks().get(i);
				if (!Double.isFinite(step.getTheta()) || !Double.isFinite(step.getAlpha())
						|| !Double.isFinite(step.getD()) || !Double.isFinite(step.getR()))
					throw new IllegalArgumentException("DH parameters must be finite");
				dh.add(object("theta", Math.toDegrees(step.getTheta()), "d", step.getD(), "r", step.getR(), "alpha",
						Math.toDegrees(step.getAlpha())));
			}
			String[] engine = limb.getGitDhEngine();
			boolean defaultDh = engine != null && engine.length >= 2 && CARL_GIT.equals(engine[0])
					&& "DefaultDhSolver.groovy".equals(engine[1]);
			limbs.add(object("name", name, "solver", defaultDh ? "default_dh" : "unsupported", "engine", engine(engine),
					"role",
					base.getLegs().contains(limb)
							? "leg"
							: base.getSteerable().contains(limb)
									? "steerable"
									: base.getDrivable().contains(limb) ? "fixed" : "appendage",
					"links", linkNames, "dh", dh, "initial_joints", initialJoints, "base_transform",
					matrix(limb.getRobotToFiducialTransform()), "fiducial_to_global",
					matrix(limb.getFiducialToGlobalTransform())));
		}
		boolean walkingSupported = supportedWalking(base, builder);
		return object("schema_version", 1, "id", id, "radio", radio(channel), "boards", boards, "links", links, "limbs",
				limbs, "robot_to_fiducial", matrix(base.getRobotToFiducialTransform()), "fiducial_to_global",
				matrix(base.getFiducialToGlobalTransform()), "imu_from_centroid", matrix(base.getIMUFromCentroid()),
				"drive",
				object("type", walkingSupported ? "carl_dynamic_walking" : "unsupported", "reason",
						walkingSupported
								? "Configured Carl walking engine"
								: "Walking engine or topology requires a firmware implementation"),
				"walking", object("supported", walkingSupported, "engine", engine(base.getGitWalkingEngine())));
	}

	private static boolean supportedWalking(MobileBase base, MobileBaseBuilder builder) {
		String[] engine = base.getGitWalkingEngine();
		if (engine == null || engine.length < 2 || !CARL_GIT.equals(engine[0])
				|| !"WalkingDriveEngine.groovy".equals(engine[1]) || base.getLegs().isEmpty()
				|| base.getAllDHChains().size() != base.getLegs().size())
			return false;
		for (AddRobotController controller : builder.getControllers())
			if (!supported(controller.getController()))
				return false;
		for (DHParameterKinematics limb : base.getLegs()) {
			String[] solver = limb.getGitDhEngine();
			if (solver == null || solver.length < 2 || !CARL_GIT.equals(solver[0])
					|| !"DefaultDhSolver.groovy".equals(solver[1]) || limb.getNumberOfLinks() != 3)
				return false;
			List<DHLink> chain = limb.getChain().getLinks();
			double expectedAlpha = chain.get(2).getTheta() < 0 ? Math.PI / 2 : -Math.PI / 2;
			if (Math.abs(chain.get(0).getAlpha() - expectedAlpha) > 1e-8 || Math.abs(chain.get(1).getAlpha()) > 1e-8
					|| Math.abs(chain.get(1).getD()) > 1e-8 || Math.abs(chain.get(2).getD()) > 1e-8
					|| chain.get(1).getR() <= 0 || chain.get(2).getR() <= 0)
				return false;
			for (int i = 0; i < 3; i++) {
				LinkConfiguration link = limb.getLinkConfiguration(i);
				if (link.isPrismatic() || link.isTool() || link.isPassive() || link.getLowerLimit() < 0
						|| link.getUpperLimit() > 180)
					return false;
			}
		}
		return true;
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> linkConfigurations(Map<String, Object> config) {
		return (List<Map<String, Object>>) config.get("links");
	}

	private static Map<String, Object> engine(String[] source) {
		return source != null && source.length >= 2
				? object("git", source[0], "file", source[1])
				: object("status", "unspecified");
	}

	private static Object matrix(TransformNR transform) {
		if (transform == null)
			throw new IllegalArgumentException("A kinematic frame is required");
		double[][] matrix = transform.getMatrixTransform().getArrayCopy();
		for (double[] row : matrix)
			for (double value : row)
				if (!Double.isFinite(value))
					throw new IllegalArgumentException("Kinematic frames must be finite");
		return matrix;
	}

	private static int servoCount(ControllerOption option) {
		return supported(option) ? 8 : option.getProvides() == null ? 0 : option.getProvides().getServoChannels();
	}

	private static boolean supported(ControllerOption option) {
		return "Micro:BIT ElecFreak".equals(option.getType());
	}

	private static boolean present(String value) {
		return value != null && !value.trim().isEmpty();
	}

	private static Map<String, Object> radio(int channel) {
		return object("group", 1, "channel", channel);
	}

	private static Map<String, Object> object(Object... pairs) {
		Map<String, Object> result = new LinkedHashMap<>();
		for (int i = 0; i < pairs.length; i += 2)
			result.put((String) pairs[i], pairs[i + 1]);
		return result;
	}

	private static String component(String name) {
		if (!present(name) || ".".equals(name) || "..".equals(name) || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0
				|| name.indexOf(':') >= 0 || name.indexOf('\0') >= 0)
			throw new IllegalArgumentException("Expected a single filename component: " + name);
		return name;
	}

	private static void directory(Path path) throws IOException {
		if (Files.exists(path, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
			throw new IOException("Not a directory: " + path);
		if (path.getParent() != null && !Files.exists(path.getParent(), LinkOption.NOFOLLOW_LINKS))
			directory(path.getParent());
		Files.createDirectories(path);
	}

	private static void writeJson(Path path, Object value) throws IOException {
		if (Files.exists(path, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
			throw new IOException("Not a regular file: " + path);
		Files.write(path,
				new GsonBuilder().setPrettyPrinting().create().toJson(value).getBytes(StandardCharsets.UTF_8));
	}

	private static void copyMissing(Path source, Path destination) throws IOException {
		FirmwareTemplateHistory history = FirmwareTemplateHistory.load(source);
		directory(destination);
		if (!Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)) {
			copyFile(source, destination.resolve(source.getFileName()), history);
			return;
		}
		Files.walkFileTree(source, new SimpleFileVisitor<Path>() {
			@Override
			public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
				if (dir.getFileName().toString().equals(".git") || dir.getFileName().toString().equals("__pycache__")
						|| dir.getFileName().toString().equals("tests"))
					return FileVisitResult.SKIP_SUBTREE;
				directory(destination.resolve(source.relativize(dir)));
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
				if (!file.getFileName().toString().startsWith("test_")
						&& !file.getFileName().toString().endsWith(".pyc"))
					copyFile(file, destination.resolve(source.relativize(file)), history);
				return FileVisitResult.CONTINUE;
			}
		});
	}

	private static void copyFile(Path source, Path target, FirmwareTemplateHistory history) throws IOException {
		if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS))
			throw new IOException("Template is not a regular file: " + source);
		if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS))
			Files.copy(source, target);
		else if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS))
			throw new IOException("Not a regular file: " + target);
		else if (history.mayReplace(source, target))
			Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
	}
}
