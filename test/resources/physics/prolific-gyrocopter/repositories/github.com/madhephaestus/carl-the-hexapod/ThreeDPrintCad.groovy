import com.neuronrobotics.bowlerstudio.creature.ICadGenerator
import com.neuronrobotics.bowlerstudio.creature.MobileBaseCadManager
import com.neuronrobotics.bowlerstudio.physics.TransformFactory
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.PrintedPartPhysicalMetadata
import com.neuronrobotics.bowlerstudio.vitamins.Vitamins
import com.neuronrobotics.sdk.addons.kinematics.DHLink
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics
import com.neuronrobotics.sdk.addons.kinematics.VitaminFrame
import com.neuronrobotics.sdk.addons.kinematics.VitaminLocation
import com.neuronrobotics.sdk.addons.kinematics.MobileBase
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR

import eu.mihosoft.vrl.v3d.CSG
import eu.mihosoft.vrl.v3d.Cube
import eu.mihosoft.vrl.v3d.Cylinder
import eu.mihosoft.vrl.v3d.Sphere
import eu.mihosoft.vrl.v3d.Vector3d
import eu.mihosoft.vrl.v3d.Transform
import eu.mihosoft.vrl.v3d.Plane
import eu.mihosoft.vrl.v3d.Polygon
import eu.mihosoft.vrl.v3d.ext.org.poly2tri.PolygonUtil
import com.neuronrobotics.manifold3d.CSGManifold3d
import com.neuronrobotics.sdk.common.Log
import javafx.scene.transform.Affine
import javafx.scene.paint.Color
import javax.vecmath.Matrix4d


class SliceProfileExtrusion {
	CSG requireGeometry(CSG shape) {
		if (shape == null || shape.getTriCount() == 0)
			throw new IllegalStateException("Slice extrusion returned no geometry")
		return shape
	}

	CSG build(List profiles, double length, CSGManifold3d backend,
			Closure extrude = { profile, depth -> extrudeProfile(profile, depth) },
			Closure combine = { a, b, subtract, engine -> subtract ? engine.difference(a, b) : engine.union(a, b) }) {
		if (profiles == null || profiles.isEmpty())
			throw new IllegalArgumentException("Cannot extrude an empty slice")
		if (!Double.isFinite(length) || length <= 0)
			throw new IllegalArgumentException("Slice extrusion depth must be finite and positive")
		def rings = profiles.collect { profile ->
			def points = profile.getPoints()
			double area = 0
			for (int j = 0; j < points.size(); j++) {
				def a = points[j]
				def b = points[(j + 1) % points.size()]
				area += a.x * b.y - b.x * a.y
			}
			if (points.size() < 3 || !Double.isFinite(area) || area == 0)
				throw new IllegalArgumentException("Invalid slice contour")
			[area: area, profile: area > 0 ? profile : profile.flipped()]
		}.sort { a, b -> Math.abs(b.area) <=> Math.abs(a.area) }
		if (rings[0].area < 0)
			throw new IllegalArgumentException("Slice has no enclosing exterior contour")
		CSG channel = requireGeometry(extrude(rings[0].profile, length))
		// Enclosing contours precede holes and nested islands;
		for (int i = 1; i < rings.size(); i++) {
			CSG solid = requireGeometry(extrude(rings[i].profile, length))
			channel = requireGeometry(combine(channel, solid, rings[i].area < 0, backend))
		}
		return channel
	}

	CSG extrudeProfile(Polygon profile, double length) {
		// Build caps and sides explicitly; propagate triangulation errors instead of returning a placeholder cube;
		Transform rise = new Transform().movez(length)
		def faces = []
		for (Polygon triangle : PolygonUtil.triangulatePolygon(profile)) {
			faces.add(triangle.flipped())
			faces.add(triangle.transformed(rise))
		}
		def bottom = profile.getPoints()
		def top = profile.transformed(rise).getPoints()
		for (int i = 0; i < bottom.size(); i++) {
			int next = (i + 1) % bottom.size()
			faces.add(Polygon.fromPoints([bottom[next], top[i], bottom[i]]))
			faces.add(Polygon.fromPoints([bottom[next], top[next], top[i]]))
		}
		return requireGeometry(new CSG(faces))
	}
}

class ServoInsertionCutter {
	final SliceProfileExtrusion profileExtrusion = new SliceProfileExtrusion()
	ArrayList<CSG> build(CSG servo, Closure flangeEdge, Closure slice = { solid, plane, backend -> backend.sliceAtZero(solid, plane, 0d) },
			Closure extrude = { profile, length -> profileExtrusion.extrudeProfile(profile, length) },
			Closure combine = { a, b, subtract, backend -> subtract ? backend.difference(a, b) : backend.union(a, b) }) {
		String stage = "mounting flange endpoint"
		try {
			double length = flangeEdge()
			if (!Double.isFinite(length) || length <= 0)
				throw new IllegalArgumentException("Servo mounting flange endpoint must be finite and positive: " + length)
			// This library maps local +Z to world +X with rotY(-90);
			Transform plane = new Transform().rotY(-90)
			stage = "YZ slice at X=0"
			def backend = new CSGManifold3d()
			def profiles = slice(servo, plane, backend)
			if (profiles == null || profiles.isEmpty())
				throw new IllegalArgumentException("Empty servo slice: YZ plane at X=0 produced no contours")
			stage = "slice contour extrusion"
			CSG channel = profileExtrusion.build(profiles, length, backend, extrude, combine)
			stage = "channel placement"
			channel = requireGeometry(channel.transformed(plane))
			stage = "subtract servo from extrusion"
			CSG clearance = requireGeometry(combine(channel, servo, true, backend))
			Log.debug("Servo insertion cutter: " + profiles.size() + " YZ contours at X=0; +X extrusion=" + length
				+ "; servo triangles=" + servo.getTriCount() + "; channel triangles=" + channel.getTriCount()
				+ "; clearance triangles=" + clearance.getTriCount() + "; returning two separate objects")
			return [servo, clearance]
		} catch (VirtualMachineError | ThreadDeath fatal) {
			throw fatal
		} catch (Throwable error) {
			reportFailure("Servo insertion cutter failed during " + stage + "; retaining servo-only hole geometry", error)
			return [servo]
		}
	}

	double mountingFlangeEdge(Map dimensions) {
		double thin = dimensions.servoThinDimentionThickness
		double thick = dimensions.servoThickDimentionThickness
		double flange = dimensions.flangeLongDimention
		if (![thin, thick, flange].every { Double.isFinite(it) && it > 0 } || flange < thick)
			throw new IllegalArgumentException("Invalid servo body or mounting flange dimensions: " + [thin, thick, flange])
		// Match servoFactory's shaft origin; rotz(90) maps its +Y flange edge to +X;
		return thin / 2 + (flange - thick) / 2
	}

	void reportFailure(String message, Throwable error) {
		int previousLevel = Log.getMinimumPrintLevel()
		Log.enableErrorPrint()
		Log.setMinimumPrintLevel(Math.min(previousLevel, Log.getMinimumPrintLevel()))
		Log.error(message)
		Log.error(error)
	}

	private CSG requireGeometry(CSG solid) {
		if (solid == null || solid.getTriCount() == 0)
			throw new IllegalStateException("Geometry operation returned no polygons")
		return solid
	}


}

class NamedVitaminPair {
	List<VitaminLocation> update(def holder, VitaminFrame frame, String screwType, String screwSize,
			String prefix, List<Map> targets) {
		if (targets.size() != 2 || targets.collect { it.name }.toSet().size() != 2
				|| !targets.every { it.name.startsWith(prefix) })
			throw new IllegalArgumentException("Vitamin pair requires two distinct owned names")
		List<VitaminLocation> result = []
		boolean wasPaused = holder.isPauseEvents()
		holder.setPauseEvents(true)
		try {
			for (def target : targets) {
				VitaminLocation screw = holder.getVitamins().find { it.getName() == target.name }
				if (screw == null) {
					screw = new VitaminLocation(false, target.name, screwType, screwSize, target.pose)
					screw.setFrame(frame)
					holder.addVitamin(screw)
				} else {
					if (screw.getType() != screwType) screw.setType(screwType)
					if (screw.getSize() != screwSize) screw.setSize(screwSize)
					if (screw.isScript()) screw.setScript(false)
					if (screw.getFrame() != frame) screw.setFrame(frame)
					if (screw.getLocation().getXml() != target.pose.getXml()) screw.setLocation(target.pose)
				}
				result.add(screw)
			}
			// Remove this pair's previous index-based names after limb reordering;
			for (def stale : holder.getVitamins().findAll { existing -> existing.getName().startsWith(prefix) && !targets.any { target -> target.name == existing.getName() } })
				holder.removeVitamin(stale)
		} finally {
			holder.setPauseEvents(wasPaused)
		}
		return result
	}
}

class ServoMountingScrews {
	final NamedVitaminPair vitaminPair = new NamedVitaminPair()
	double dimension(Map configuration, String name) {
		if (!(configuration[name] instanceof Number))
			throw new IllegalArgumentException("Missing numeric vitamin configuration: " + name)
		double value = configuration[name].doubleValue()
		if (!Double.isFinite(value) || value <= 0)
			throw new IllegalArgumentException("Invalid vitamin configuration " + name + "=" + value)
		return value
	}

	List<VitaminLocation> update(def holder, VitaminLocation servo, String limbName, int limbIndex, int linkNumber,
			double servoRotation, String screwType, String screwSize, Map servoDimensions, Map screwDimensions,
			double flangeEdge, double sideClearance, double axisZOffset, double headFaceOffset) {
		if (limbIndex < 0 || linkNumber < 0)
			throw new IllegalArgumentException("Screw naming requires the owning limb index and link number")
		if (![sideClearance, axisZOffset, headFaceOffset].every { Double.isFinite(it) } || sideClearance < 0)
			throw new IllegalArgumentException("Invalid mounting screw placement offsets")
		double headDiameter = dimension(screwDimensions, "headDiameter")
		double headHeight = dimension(screwDimensions, "headHeight")
		double halfSpacing = (dimension(servoDimensions, "servoThinDimentionThickness") + headDiameter) / 2 + sideClearance
		double z = -dimension(servoDimensions, "flangeThickness") / 2 + axisZOffset
		String prefix = "servoMount/" + limbName + "/link-" + linkNumber + "/" + servo.getName() + "/"
		def desired = [-1, 1].collect { side ->
			String name = prefix + "limb-" + limbIndex + (side < 0 ? "/minusY" : "/plusY")
			// Screw shaft points along local -Z; head top is at +headHeight;
			Transform local = new Transform().rotY(-90)
				.move(flangeEdge - headHeight + headFaceOffset, side * halfSpacing, z)
				.rotz(servoRotation - 90)
			Transform pose = TransformFactory.nrToCSG(servo.getLocation()).apply(local)
			[name: name, pose: TransformFactory.csgToNR(pose)]
		}
		List<VitaminLocation> result = vitaminPair.update(holder, servo.getFrame(), screwType, screwSize, prefix, desired)
		Log.debug("Servo mounting screws: " + result.collect { it.getName() } + "; " + screwType + " " + screwSize
			+ "; head face X=" + (flangeEdge + headFaceOffset) + "; Y=+/-" + halfSpacing + "; Z=" + z)
		return result
	}
}

class HornHolderScrews {
	final ServoMountingScrews dimensions
	final NamedVitaminPair vitaminPair = new NamedVitaminPair()

	HornHolderScrews(ServoMountingScrews dimensions) {
		this.dimensions = dimensions
	}

	List<VitaminLocation> update(def holder, VitaminLocation horn, String limbName, int limbIndex, int linkNumber,
			String screwType, String screwSize, Map screwDimensions, double holderRadius, double holderHeight,
			double tipInset, double angleDegrees, Vector3d towardBar, TransformNR hornPose = horn.getLocation()) {
		if (limbIndex < 0 || linkNumber < 0)
			throw new IllegalArgumentException("Horn screw naming requires limb and link indices")
		if (![holderRadius, holderHeight, tipInset, angleDegrees, towardBar.x, towardBar.y, towardBar.z].every { Double.isFinite(it) }
				|| holderRadius <= 0 || holderHeight <= 0 || tipInset < 0 || tipInset >= holderRadius || Math.abs(angleDegrees) >= 90)
			throw new IllegalArgumentException("Invalid horn mounting screw dimensions or angle")
		if (Math.hypot(towardBar.x, towardBar.y) == 0)
			throw new IllegalArgumentException("Cannot aim horn screws when the bar is on the horn axis")
		double boltLength = dimensions.dimension(screwDimensions, "boltLength")
		double tipRadius = holderRadius - tipInset
		double centerZ = holderHeight / 2
		double azimuth = Math.atan2(towardBar.y, towardBar.x)
		String prefix = "hornMount/" + limbName + "/link-" + linkNumber + "/" + horn.getName() + "/"
		def desired = [-1, 1].collect { side ->
			double angle = azimuth + side * Math.toRadians(angleDegrees)
			// Screw tip is at local -boltLength; position it tipInset inside the cylindrical rim;
			Transform local = new Transform().rotY(-90).move(tipRadius + boltLength, 0, centerZ)
				.rotz(-Math.toDegrees(angle))
			Transform pose = TransformFactory.nrToCSG(hornPose).apply(local)
			[name: prefix + "limb-" + limbIndex + (side < 0 ? "/minusAngle" : "/plusAngle"),
			 pose: TransformFactory.csgToNR(pose)]
		}
		// The holder applies the horn pose and inverse DH step in the current-link frame;
		def result = vitaminPair.update(holder, VitaminFrame.LinkOrigin, screwType, screwSize, prefix, desired)
		Log.debug("Horn mounting screws: " + result.collect { it.getName() } + "; " + screwType + " " + screwSize
			+ "; toward-bar degrees=" + Math.toDegrees(azimuth) + "; spread=+/-" + angleDegrees
			+ "; tip inset=" + tipInset + "; tip radius=" + tipRadius + "; holder-local Z=" + centerZ)
		return result
	}
}

class ServoLidFit {
	final SliceProfileExtrusion profileExtrusion = new SliceProfileExtrusion()

	CSG build(CSG uncutLid, double outset,
			Closure slice = { solid, plane, offset, backend -> backend.sliceAtZero(solid, plane, offset) }) {
		return build(uncutLid, outset, uncutLid.getMaxX() - uncutLid.getMinX(), slice)
	}

	CSG build(CSG uncutLid, double outset, double depth,
			Closure slice = { solid, plane, offset, backend -> backend.sliceAtZero(solid, plane, offset) }) {
		if (!Double.isFinite(outset) || outset < 0)
			throw new IllegalArgumentException("Lid fit outset must be finite and nonnegative")
		double bottom = uncutLid.getMinX()
		double top = uncutLid.getMaxX()
		double sourceDepth = top - bottom
		if (!Double.isFinite(sourceDepth) || sourceDepth <= 0)
			throw new IllegalArgumentException("Lid slice source requires a finite positive depth")
		if (!Double.isFinite(depth) || depth <= 0)
			throw new IllegalArgumentException("Lid fit requires a finite positive depth")
		// Sample inside the cap by the kernel's plane tolerance; re-anchor the profile at the exact bottom;
		double sampleX = bottom + Math.min(Plane.getEPSILON(), sourceDepth / 2)
		if (!(sampleX > bottom && sampleX < top))
			throw new IllegalArgumentException("No representable interior plane for lid fit slice")
		Transform plane = new Transform().rotY(-90).movex(bottom)
		Transform samplePlane = new Transform().rotY(-90).movex(sampleX)
		def backend = new CSGManifold3d()
		def profiles = slice(uncutLid, samplePlane, outset, backend)
		if (profiles == null || profiles.isEmpty())
			throw new IllegalArgumentException("Empty lid fit slice: YZ plane at bottom X=" + bottom)
		CSG fit = profileExtrusion.requireGeometry(profileExtrusion.build(profiles, depth, backend).transformed(plane))
		Log.debug("Servo lid fit extents: blank Y=[" + uncutLid.getMinY() + "," + uncutLid.getMaxY()
			+ "]; blank Z=[" + uncutLid.getMinZ() + "," + uncutLid.getMaxZ()
			+ "]; fit Y=[" + fit.getMinY() + "," + fit.getMaxY() + "]; fit Z=[" + fit.getMinZ() + "," + fit.getMaxZ() + "]")
		fit.setIsHole(true)
		fit.getStorage().set("servo-lid-fit", true)
		Log.debug("Servo lid fit: bottom X=" + bottom + "; +X depth=" + depth + "; outset=" + outset
			+ "; contours=" + profiles.size() + "; triangles=" + fit.getTriCount() + "; internal hole")
		return fit
	}
}

class ChamferedBoxGeometry {
	CSG build(double width, double depth, double height, double chamfer) {
		if (![width, depth, height].every { Double.isFinite(it) && it > 0 }
				|| !Double.isFinite(chamfer) || chamfer < 0 || 2 * chamfer >= Math.min(width, Math.min(depth, height)))
			throw new IllegalArgumentException("Invalid chamfered box dimensions or chamfer")
		if (chamfer == 0) return new Cube(width, depth, height).toCSG()
		CSG box = new CSGManifold3d().hull(
			new Cube(width - 2 * chamfer, depth, height - 2 * chamfer).toCSG(),
			new Cube(width, depth - 2 * chamfer, height - 2 * chamfer).toCSG(),
			new Cube(width - 2 * chamfer, depth - 2 * chamfer, height).toCSG())
		if (box == null || box.getTriCount() == 0)
			throw new IllegalStateException("Chamfered box returned no geometry")
		return box
	}
}

class HornHolderBar {
	final ChamferedBoxGeometry boxGeometry = new ChamferedBoxGeometry()

	Map recipe(double side, double offsetX, double height, double holderTop, double chamfer, double thetaRadians,
			TransformNR hornPose, TransformNR inverseDh, Affine holderFrame, Color color) {
		if (!Double.isFinite(offsetX) || !Double.isFinite(height) || height <= 0 || !Double.isFinite(holderTop) || !Double.isFinite(thetaRadians))
			throw new IllegalArgumentException("Invalid horn-holder bar offset or height")
		if (holderFrame == null)
			throw new IllegalArgumentException("Link bar requires the horn-holder manipulator")
		CSG source = boxGeometry.build(3, side, height, chamfer).toZMax().movez(holderTop)
		// Keep the original ordinal axes separate from the final placement;
		Transform pose = TransformFactory.nrToCSG(inverseDh).apply(TransformFactory.nrToCSG(hornPose))
			.apply(new Transform().rotZ(-Math.toDegrees(thetaRadians))).apply(new Transform().movex(offsetX))
		CSG bar = source.transformed(pose)
		bar.setManipulator(holderFrame)
		bar.setColor(color)
		bar.setIsHole(false)
		bar.setIsWireFrame(false)
		bar.setManufacturing({ CSG incoming -> incoming })
		bar.getStorage().set("servo-link-bar", true)
		return [source: source, pose: pose, frame: holderFrame, solid: bar]
	}

	CSG build(double side, double offsetX, double height, double holderTop, double chamfer, double thetaRadians,
			TransformNR hornPose, TransformNR inverseDh, Affine holderFrame, Color color) {
		return recipe(side, offsetX, height, holderTop, chamfer, thetaRadians, hornPose, inverseDh, holderFrame, color).solid
	}
}

class ScrewAccessPath {
	void validate(Map screw, int faces) {
		for (String key : ["headDiameter", "headHeight", "boltLength"])
			if (!(screw[key] instanceof Number) || !Double.isFinite(screw[key].doubleValue()) || screw[key] <= 0)
				throw new IllegalArgumentException("Invalid screw path dimension: " + key)
		if (faces < 3) throw new IllegalArgumentException("Screw path requires at least three sides")
	}

	CSG build(Map screw, int faces) {
		validate(screw, faces)
		double length = screw.boltLength + screw.headHeight
		CSG path = new Cylinder(screw.headDiameter / 2, screw.headDiameter / 2, length, faces).toCSG()
			.toZMin().movez(screw.headHeight)
		path.setIsHole(true)
		path.getStorage().set("screw-access-path", true)
		return path
	}
}

class SupportPinGeometry {
	CSG build(double radius, double height, double chamfer, int faces) {
		if (![radius, height].every { Double.isFinite(it) && it > 0 } || !Double.isFinite(chamfer)
				|| chamfer < 0 || chamfer >= radius || chamfer >= height || faces < 3)
			throw new IllegalArgumentException("Invalid support pin profile dimensions")
		if (chamfer == 0) return new Cylinder(radius, radius, height, faces).toCSG().toZMin()
		CSG lower = new Cylinder(radius - chamfer, radius, chamfer, faces).toCSG().toZMin()
		CSG upper = new Cylinder(radius, radius, height - chamfer, faces).toCSG().toZMin().movez(chamfer)
		return new CSGManifold3d().union(lower, upper)
	}
}

class PinSideBracket {
	final SupportPinGeometry pinGeometry = new SupportPinGeometry()
	final ChamferedBoxGeometry boxGeometry = new ChamferedBoxGeometry()

	CSG requireGeometry(CSG shape, String stage) {
		if (shape == null || shape.getTriCount() == 0)
			throw new IllegalStateException("Pin-side bracket " + stage + " returned no geometry")
		return shape
	}

	Map build(Map bar, Transform pinPose, double radius, double height, double margin, double fitOutset,
			double length, double width, double chamfer, int faces) {
		if (bar.frame == null || ![radius, height, length, width].every { Double.isFinite(it) && it > 0 }
				|| ![margin, fitOutset].every { Double.isFinite(it) && it >= 0 })
			throw new IllegalArgumentException("Pin-side bracket requires a frame, positive dimensions and nonnegative radial allowances")
		CSG source = bar.source
		Vector3d center = new Vector3d((source.getMinX()+source.getMaxX())/2,
			(source.getMinY()+source.getMaxY())/2, (source.getMinZ()+source.getMaxZ())/2)
		Vector3d toward = pinPose.inverse().apply(bar.pose).transform(center)
		if (Math.hypot(toward.x, toward.y) == 0)
			throw new IllegalArgumentException("Cannot align pin bracket to a bar on the pin axis")
		double angle = Math.atan2(toward.y, toward.x)
		double bracketHeight = height - 2 * fitOutset
		if (bracketHeight <= 0)
			throw new IllegalArgumentException("Axial pin clearance leaves no bracket height")
		CSG outer = pinGeometry.build(radius + margin, bracketHeight, chamfer, faces).transformed(pinPose)
		CSG rectangle = boxGeometry.build(length, width, bracketHeight, chamfer).toZMin().movex(length / 2)
			.rotz(-Math.toDegrees(angle)).transformed(pinPose)
		CSG keepaway = pinGeometry.build(radius + fitOutset, height, chamfer, faces).transformed(pinPose)
			.setManipulator(bar.frame).setIsHole(true)
		keepaway.getStorage().set("support-pin-clearance", true)
		def backend = new CSGManifold3d()
		CSG bracket = requireGeometry(backend.difference(backend.union(outer, rectangle), keepaway), "pin keepaway subtraction")
		bracket.setManipulator(bar.frame)
		bracket.setIsHole(false)
		// Cut only the new bearing/brace; the existing support pin must survive later grouping;
		CSG combined = requireGeometry(backend.union(bar.solid, bracket), "bar union")
		for (CSG cutter : bar.getOrDefault("cutouts", []))
			combined = requireGeometry(backend.difference(combined, cutter), "existing horn clearance subtraction")
		combined.setColor(bar.solid.getColor())
		combined.setManipulator(bar.frame)
		combined.setIsHole(false)
		combined.setIsWireFrame(false)
		combined.setManufacturing({ CSG incoming -> incoming })
		combined.getStorage().set("servo-link-bar", true)
		combined.getStorage().set("pin-side-bracket", true)
		if (bar.solid.getStorage().getValue("horn-bar-brace").orElse(false)) combined.getStorage().set("horn-bar-brace", true)
		Log.debug("Pin-side bracket: radius=" + radius + "; keepaway radius=" + (radius + fitOutset)
			+ "; outer radius=" + (radius + margin) + "; pin height=" + height + "; bracket height=" + bracketHeight
			+ "; outer face flush; inner axial gap=" + (2 * fitOutset) + "; rectangle=[" + length + "," + width + "," + bracketHeight
			+ "]; toward-bar degrees=" + Math.toDegrees(angle) + "; pre-cut before bar union; triangles=" + combined.getTriCount())
		return [solid: combined, bracket: bracket, keepaway: keepaway]
	}
}

class HornBarBrace {
	final ChamferedBoxGeometry boxGeometry = new ChamferedBoxGeometry()
	final ScrewAccessPath accessPaths = new ScrewAccessPath()

	CSG requireGeometry(CSG shape, String stage) {
		if (shape == null || shape.getTriCount() == 0)
			throw new IllegalStateException("Horn bar bracket " + stage + " returned no geometry")
		return shape
	}

	CSG screwLug(Map screw, double allowance, int faces, double chamfer) {
		accessPaths.validate(screw, faces)
		if (!Double.isFinite(allowance) || allowance < 0)
			throw new IllegalArgumentException("Invalid screw lug diameter allowance")
		double radius = (screw.headDiameter + allowance) / 2
		double length = screw.boltLength + screw.headHeight
		return requireGeometry(collar(radius, length, chamfer, faces)
			.movez(screw.headHeight - length).transformed(screw.pose), "screw lug")
	}

	CSG collar(double radius, double height, double chamfer, int faces) {
		if (![radius, height].every { Double.isFinite(it) && it > 0 }
				|| !Double.isFinite(chamfer) || chamfer < 0 || chamfer >= radius || 2 * chamfer >= height || faces < 3)
			throw new IllegalArgumentException("Invalid chamfered horn collar dimensions")
		if (chamfer == 0) return new Cylinder(radius, radius, height, faces).toCSG().toZMin()
		return requireGeometry(new CSGManifold3d().hull(
			new Cylinder(radius - chamfer, radius - chamfer, height, faces).toCSG().toZMin(),
			new Cylinder(radius, radius, height - 2 * chamfer, faces).toCSG().toZMin().movez(chamfer)), "collar")
	}

	Map build(Map bar, Transform holderPose, List screws, double length, double width, double height,
			double holderRadius, double holderMargin, double fitOutset, double diameterAllowance, double chamfer, int faces) {
		if (screws.size() != 2 || bar.frame == null)
			throw new IllegalArgumentException("Horn bracket requires two screws and a bar frame")
		if (![length, width, height, holderRadius].every { Double.isFinite(it) && it > 0 }
				|| ![holderMargin, fitOutset].every { Double.isFinite(it) && it >= 0 })
			throw new IllegalArgumentException("Invalid horn bracket dimensions")
		CSG source = bar.source
		Vector3d center = new Vector3d((source.getMinX()+source.getMaxX())/2,
			(source.getMinY()+source.getMaxY())/2, (source.getMinZ()+source.getMaxZ())/2)
		Vector3d toward = holderPose.inverse().apply(bar.pose).transform(center)
		if (Math.hypot(toward.x, toward.y) == 0)
			throw new IllegalArgumentException("Cannot orient brace toward a bar on the holder axis")
		double angle = Math.atan2(toward.y, toward.x)
		double axialInset = 2 * fitOutset
		double bracketHeight = height - axialInset
		if (bracketHeight <= 0)
			throw new IllegalArgumentException("Axial horn clearance leaves no bracket height")
		CSG rectangle = boxGeometry.build(length, width, bracketHeight, chamfer).toZMin().movez(axialInset).movex(length / 2)
			.rotz(-Math.toDegrees(angle)).transformed(holderPose)
		CSG ringBlank = collar(holderRadius + holderMargin, bracketHeight, chamfer, faces).movez(axialInset).transformed(holderPose)
		List<CSG> lugs = screws.collect { screwLug(it, diameterAllowance, faces, chamfer) }
		CSG lugHull = requireGeometry(new CSGManifold3d().hull(lugs as CSG[]), "chamfered screw lug hull")
		List<CSG> positive = [bar.solid, rectangle, ringBlank, lugHull]
		CSG clearance = new Cylinder(holderRadius + fitOutset, holderRadius + fitOutset, height, faces).toCSG()
			.toZMin().transformed(holderPose).setManipulator(bar.frame).setIsHole(true)
		clearance.getStorage().set("horn-holder-clearance", true)
		List<CSG> cutouts = [clearance]
		for (def screw : screws) {
			cutouts.add(screw.solid)
			CSG path = accessPaths.build(screw, faces).transformed(screw.pose).setManipulator(bar.frame).setIsHole(true)
			path.getStorage().set("screw-access-path", true)
			cutouts.add(path)
		}
		def backend = new CSGManifold3d()
		CSG assembly = requireGeometry(backend.batchUnion(positive as CSG[]), "positive union")
		for (CSG cutter : cutouts)
			assembly = requireGeometry(backend.difference(assembly, cutter), "clearance subtraction")
		assembly.setColor(bar.solid.getColor())
		assembly.setManipulator(bar.frame)
		assembly.setIsHole(false)
		assembly.setIsWireFrame(false)
		assembly.setManufacturing({ CSG incoming -> incoming })
		assembly.getStorage().set("servo-link-bar", true)
		assembly.getStorage().set("horn-bar-brace", true)
		Log.debug("Horn bar bracket: rectangle=[" + length + "," + width + "," + bracketHeight + "]; holder height=" + height
			+ "; outer/top flush Z=" + height + "; inner axial gap=" + axialInset + "; collar radius="
			+ (holderRadius + holderMargin) + "; clearance radius=" + (holderRadius + fitOutset)
			+ "; lug diameters=" + screws.collect { it.headDiameter + diameterAllowance }
			+ "; lug/path lengths=" + screws.collect { it.boltLength + it.headHeight }
			+ "; lug hull=true; lug chamfer=" + chamfer + "; screw paths=2; toward-bar degrees=" + Math.toDegrees(angle) + "; triangles=" + assembly.getTriCount())
		return [solid: assembly, cutouts: cutouts]
	}
}

class ServoSupportBlock {
	final ChamferedBoxGeometry boxGeometry = new ChamferedBoxGeometry()
	final ServoMountingScrews dimensions

	ServoSupportBlock(ServoMountingScrews dimensions) {
		this.dimensions = dimensions
	}

	CSG build(Map configuration, double clearance, double chamfer, double flangeEdge) {
		if (!Double.isFinite(clearance) || clearance < 0 || !Double.isFinite(chamfer) || chamfer < 0 || !Double.isFinite(flangeEdge))
			throw new IllegalArgumentException("Invalid support block clearance, chamfer or flange edge")
		double width = dimensions.dimension(configuration, "servoThinDimentionThickness") + 2 * clearance
		double depth = dimensions.dimension(configuration, "flangeLongDimention") - chamfer
		double front = flangeEdge - chamfer
		double height = dimensions.dimension(configuration, "servoShaftSideHeight") + clearance
		double top = dimensions.dimension(configuration, "bottomOfFlangeToTopOfBody") - dimensions.dimension(configuration, "flangeThickness")
		CSG block = boxGeometry.build(width, depth, height, chamfer)
		block = block.toZMax().movez(top).movey(front - depth / 2)
		Log.debug("Servo support block: native XYZ dimensions=[" + width + "," + depth + "," + height
			+ "]; top Z=" + top + "; center X=0; front Y=" + front + "; flange end Y=" + flangeEdge + "; chamfer=" + chamfer)
		return block
	}
}

class ServoScrewSupport {
	CSG requireGeometry(CSG shape, String stage) {
		if (shape == null || shape.getTriCount() == 0)
			throw new IllegalStateException("Servo screw support " + stage + " returned no geometry")
		return shape
	}

	CSG parabolicCap(double radius, double height, int faces, int profileSteps) {
		if (!Double.isFinite(radius) || radius <= 0 || !Double.isFinite(height) || height <= 0 || faces < 3 || profileSteps < 2)
			throw new IllegalArgumentException("Invalid parabolic cap dimensions or resolution")
		List<Vector3d> points = [new Vector3d(0, 0, -height)]
		for (int step = 1; step <= profileSteps; step++) {
			double fraction = step / (double) profileSteps
			double r = radius * fraction
			// Revolve z = height * ((r/radius)^2 - 1); base at Z=0 and tip toward -Z;
			double z = height * (fraction * fraction - 1)
			for (int side = 0; side < faces; side++) {
				double angle = 2 * Math.PI * side / faces
				points.add(new Vector3d(r * Math.cos(angle), r * Math.sin(angle), z))
			}
		}
		return requireGeometry(new CSGManifold3d().hull(points), "parabolic cap")
	}

	CSG build(CSG servo, List screws, double lidThickness, double diameterAllowance, int faces,
			double coneHeightRadiusRatio, int profileSteps, List<CSG> blocks = [], double opacity = 1, List<CSG> lidKeepaways = []) {
		if (screws.size() != 2 || !Double.isFinite(lidThickness) || lidThickness <= 0
				|| !Double.isFinite(diameterAllowance) || diameterAllowance <= 0
				|| !Double.isFinite(coneHeightRadiusRatio) || coneHeightRadiusRatio <= 0 || faces < 3 || profileSteps < 2)
			throw new IllegalArgumentException("Invalid servo screw support dimensions")
		if (!Double.isFinite(opacity) || opacity < 0 || opacity > 1)
			throw new IllegalArgumentException("Support opacity must be between 0 and 1")
		List<CSG> pieces = []
		def cylinderLengths = []
		def coneHeights = []
		for (def screw : screws) {
			double radius = (screw.headDiameter + diameterAllowance) / 2
			double cylinderLength = screw.boltLength - lidThickness
			if (!Double.isFinite(cylinderLength) || cylinderLength <= 0)
				throw new IllegalArgumentException("Screw boltLength must exceed lid thickness: " + screw.boltLength + " <= " + lidThickness)
			double coneHeight = radius * coneHeightRadiusRatio
			double lidBottom = screw.headHeight - lidThickness
			CSG cylinder = new Cylinder(radius, radius, cylinderLength, faces).toCSG().toZMax().movez(lidBottom)
			CSG cap = parabolicCap(radius, coneHeight, faces, profileSteps).movez(lidBottom - cylinderLength)
			pieces.add(requireGeometry(cylinder.transformed(screw.pose), "cylinder placement"))
			pieces.add(requireGeometry(cap.transformed(screw.pose), "cap placement"))
			cylinderLengths.add(cylinderLength)
			coneHeights.add(coneHeight)
		}
		def backend = new CSGManifold3d()
		CSG support = requireGeometry(backend.hull(pieces as CSG[]), "combined hull")
		for (CSG block : blocks)
			support = requireGeometry(backend.union(support, block), "support block union")
		support = requireGeometry(backend.difference(support, servo), "servo subtraction")
		for (def screw : screws)
			support = requireGeometry(backend.difference(support, screw.solid), "screw subtraction")
		for (CSG keepaway : lidKeepaways)
			support = requireGeometry(backend.difference(support, keepaway), "lid keepaway subtraction")
		support.setColor(Color.color(Color.PURPLE.getRed(), Color.PURPLE.getGreen(), Color.PURPLE.getBlue(), opacity))
		support.setIsHole(false)
		support.getStorage().set("servo-screw-support", true)
		Log.debug("Servo screw support: cylinder lengths=" + cylinderLengths + "; cone heights=" + coneHeights
			+ "; blocks=" + blocks.size() + "; lid keepaways subtracted=" + lidKeepaways.size() + "; opacity=" + opacity + "; triangles=" + support.getTriCount() + "; purple solid; servo and two screws subtracted")
		return support
	}
}

class ServoLidChamfer {
	List<Vector3d> outline(Polygon profile) {
		List<Vector3d> points = new ArrayList<>(profile.getPoints())
		boolean changed = true
		while (changed && points.size() > 3) {
			changed = false
			for (int i = 0; i < points.size(); i++) {
				def a = points[(i + points.size() - 1) % points.size()]
				def b = points[i]
				def c = points[(i + 1) % points.size()]
				double dx = c.x - a.x
				double dy = c.y - a.y
				double span = Math.hypot(dx, dy)
				if (span == 0) continue
				double distance = Math.abs(dx * (b.y - a.y) - dy * (b.x - a.x)) / span
				double projection = (b.x - a.x) * dx + (b.y - a.y) * dy
				// Remove redundant triangulation vertices within the kernel's plane tolerance;
				if (distance <= Plane.getEPSILON() && projection >= 0 && projection <= span * span) {
					points.remove(i)
					changed = true
					break
				}
			}
		}
		return points
	}

	CSG build(CSG lid, double length, int faces) {
		if (!Double.isFinite(length) || length < 0 || faces < 3)
			throw new IllegalArgumentException("Invalid lid chamfer length or resolution")
		if (length == 0) return lid
		double top = lid.getMaxX()
		double depth = top - lid.getMinX()
		if (length >= depth)
			throw new IllegalArgumentException("Lid chamfer must be smaller than lid depth: " + length + " >= " + depth)
		def backend = new CSGManifold3d()
		Transform plane = new Transform().rotY(-90).movex(top)
		double sampleX = top - Math.min(Plane.getEPSILON(), depth / 2)
		if (!(sampleX < top && sampleX > lid.getMinX()))
			throw new IllegalArgumentException("No interior plane for lid chamfer profile")
		def profiles = backend.sliceAtZero(lid, new Transform().rotY(-90).movex(sampleX), 0d)
		List<CSG> cutters = []
		int outerContours = 0
		for (def profile : profiles) {
			def points = outline(profile)
			double area = 0
			for (int i = 0; i < points.size(); i++) {
				def a = points[i]
				def b = points[(i + 1) % points.size()]
				area += a.x * b.y - b.x * a.y
			}
			if (area <= 0) continue
			outerContours++
			for (int i = 0; i < points.size(); i++) {
				def a = points[i]
				def b = points[(i + 1) % points.size()]
				def previous = points[(i + points.size() - 1) % points.size()]
				double dx = b.x - a.x
				double dy = b.y - a.y
				double edgeLength = Math.hypot(dx, dy)
				if (edgeLength == 0)
					throw new IllegalArgumentException("Zero-length lid chamfer contour edge")
				double nx = -dy / edgeLength
				double ny = dx / edgeLength
				// A triangular prism removes equal inset and depth along each outer edge;
				List<Vector3d> wedge = [new Vector3d(a.x, a.y, -length), new Vector3d(b.x, b.y, -length),
					new Vector3d(a.x, a.y, 0), new Vector3d(b.x, b.y, 0),
					new Vector3d(a.x + nx * length, a.y + ny * length, 0),
					new Vector3d(b.x + nx * length, b.y + ny * length, 0)]
				CSG edgeCutter = backend.hull(wedge).transformed(plane)
				if (edgeCutter.getTriCount() == 0)
					throw new IllegalStateException("Empty chamfer edge wedge: " + wedge)
				cutters.add(edgeCutter)
				double turn = (a.x - previous.x) * dy - (a.y - previous.y) * dx
				if (turn < 0) {
					// Conical cutters close the round join at concave corners;
					List<Vector3d> corner = [new Vector3d(a.x, a.y, -length)]
					for (int side = 0; side < faces; side++) {
						double angle = 2 * Math.PI * side / faces
						corner.add(new Vector3d(a.x + length * Math.cos(angle), a.y + length * Math.sin(angle), 0))
					}
					cutters.add(backend.hull(corner).transformed(plane))
				}
			}
		}
		if (cutters.isEmpty())
			throw new IllegalArgumentException("Empty exterior profile for lid top chamfer")
		CSG cutter = backend.batchUnion(cutters as CSG[])
		CSG result = backend.difference(lid, cutter)
		if (result == null || result.getTriCount() == 0)
			throw new IllegalStateException("Lid top chamfer returned no geometry")
		Log.debug("Servo lid chamfer: top X=" + top + "; length=" + length + "; angle=45; exterior contours="
			+ outerContours + "; triangles=" + result.getTriCount())
		return result
	}
}

class ServoLid {
	final ServoLidChamfer chamferBuilder = new ServoLidChamfer()
	final ServoScrewSupport supportBuilder = new ServoScrewSupport()
	final ServoLidFit fitBuilder = new ServoLidFit()
	final ServoInsertionCutter diagnostics

	ServoLid(ServoInsertionCutter diagnostics) {
		this.diagnostics = diagnostics
	}

	CSG requireGeometry(CSG shape, String stage) {
		if (shape == null || shape.getTriCount() == 0)
			throw new IllegalStateException("Servo lid " + stage + " returned no geometry")
		return shape
	}

	List<CSG> build(CSG servo, CSG extrusion, double length, List screws, double diameterAllowance, int faces, double fitOutset, double supportConeHeightRadiusRatio = 1, int supportConeProfileSteps = 16, double chamfer = 0, List<CSG> supportBlocks = [], double supportOpacity = 1, Closure depthForFit = { blank -> blank.getMaxX() - blank.getMinX() }) {
		if (screws.size() != 2)
			throw new IllegalArgumentException("Servo lid requires exactly two registered mounting screws")
		if (!Double.isFinite(length) || length <= 0 || !Double.isFinite(diameterAllowance) || diameterAllowance <= 0 || faces < 3)
			throw new IllegalArgumentException("Invalid servo lid cylinder dimensions")
		def cylinders = screws.collect { screw ->
			double radius = (screw.headDiameter + diameterAllowance) / 2
			// The cylinder ends at the screw's head-top plane and extends toward its tip;
			requireGeometry(new Cylinder(radius, radius, length, faces).toCSG().toZMax()
				.movez(screw.headHeight).transformed(screw.pose), "cylinder")
		}
		def backend = new CSGManifold3d()
		CSG bridge = requireGeometry(backend.hull(cylinders as CSG[]), "cylinder hull")
		CSG lid = requireGeometry(backend.union(bridge, extrusion.clone()), "extrusion union")
		List<CSG> fitParts = []
		try {
			CSG extrusionHull = requireGeometry(backend.hull(extrusion.clone()), "fit extrusion hull")
			double fitBottom = bridge.getMinX()
			double stemShift = fitBottom - extrusionHull.getMinX()
			CSG alignedExtrusionHull = requireGeometry(extrusionHull.movex(stemShift), "fit extrusion alignment")
			Log.debug("Servo lid fit alignment: cylinder bottom X=" + fitBottom + "; extrusion shift X=" + stemShift
				+ "; aligned extrusion bottom X=" + alignedExtrusionHull.getMinX())
			CSG fitBlank = requireGeometry(backend.union(bridge, alignedExtrusionHull), "fit blank union")
			Log.debug("Servo lid fit blank: cylinder hull union extrusion hull; triangles=" + fitBlank.getTriCount())
			fitParts.add(fitBuilder.build(fitBlank, fitOutset, depthForFit(fitBlank)))
		} catch (VirtualMachineError | ThreadDeath fatal) {
			throw fatal
		} catch (Throwable error) {
			diagnostics.reportFailure("Failed to create lid fit hole; retaining servo and red lid", error)
		}
		try {
			lid = requireGeometry(chamferBuilder.build(lid, chamfer, faces), "top chamfer")
		} catch (VirtualMachineError | ThreadDeath fatal) {
			throw fatal
		} catch (Throwable error) {
			diagnostics.reportFailure("Failed to chamfer lid top; retaining unchamfered lid", error)
		}
		lid = requireGeometry(backend.difference(lid, servo), "servo subtraction")
		for (def screw : screws)
			lid = requireGeometry(backend.difference(lid, screw.solid), "screw subtraction")
		lid.setIsHole(false)
		lid.setColor(Color.RED)
		lid.getStorage().set("servo-lid", true)
		Log.debug("Servo lid: cylinder diameter=" + (screws[0].headDiameter + diameterAllowance)
			+ "; thickness=" + length + "; triangles=" + lid.getTriCount() + "; red solid; servo and two screws subtracted")
		List<CSG> supportParts = []
		try {
			supportParts.add(supportBuilder.build(servo, screws, length, diameterAllowance, faces,
				supportConeHeightRadiusRatio, supportConeProfileSteps, supportBlocks, supportOpacity, fitParts))
		} catch (VirtualMachineError | ThreadDeath fatal) {
			throw fatal
		} catch (Throwable error) {
			diagnostics.reportFailure("Failed to create screw support; retaining servo, lid and fit hole", error)
		}
		return [lid] + fitParts + supportParts
	}
}

class ServoBodyPinGroup {
	CSG inBodyFrame(CSG body, CSG part) {
		if (!body.hasManipulator() || !part.hasManipulator())
			throw new IllegalArgumentException("Grouped geometry must have manipulators")
		if (body.getManipulator().is(part.getManipulator())) return part
		Transform pose = TransformFactory.affineToCSG(body.getManipulator()).inverse()
			.apply(TransformFactory.affineToCSG(part.getManipulator()))
		return part.transformed(pose)
	}

	CSG build(CSG body, CSG pin, def db, List<CSG> cutouts = [],
			Closure combine = { a, b -> new CSGManifold3d().union(a, b) }) {
		CSG grouped = combine(body, inBodyFrame(body, pin))
		for (CSG cutter : cutouts)
			grouped = new CSGManifold3d().difference(grouped, inBodyFrame(body, cutter))
		if (grouped == null || grouped.getTriCount() == 0)
			throw new IllegalStateException("Body and support pin union returned no geometry")
		grouped.syncProperties(db, body)
		grouped.setManipulator(body.getManipulator())
		grouped.setColor(body.getColor())
		grouped.setIsHole(false)
		grouped.setIsWireFrame(false)
		grouped.setManufacturing({ CSG incoming -> incoming })
		grouped.getStorage().set("servo-screw-support", true)
		grouped.getStorage().set("servo-body-with-pin", true)
		return grouped
	}
}

class OrdinalFaceLoft {
	final ServoLidChamfer contourTools = new ServoLidChamfer()
	final List<Map> axes = [
		[name: "+X", axis: 0, sign: 1, u: [0d,1d,0d], v: [0d,0d,1d]],
		[name: "-X", axis: 0, sign: -1, u: [0d,1d,0d], v: [0d,0d,-1d]],
		[name: "+Y", axis: 1, sign: 1, u: [0d,0d,1d], v: [1d,0d,0d]],
		[name: "-Y", axis: 1, sign: -1, u: [0d,0d,1d], v: [-1d,0d,0d]],
		[name: "+Z", axis: 2, sign: 1, u: [1d,0d,0d], v: [0d,1d,0d]],
		[name: "-Z", axis: 2, sign: -1, u: [1d,0d,0d], v: [0d,-1d,0d]]]

	Transform inFrame(Map located, Affine destination) {
		if (located.frame == null || destination == null)
			throw new IllegalArgumentException("Loft endpoints require explicit manipulators")
		if (located.frame.is(destination)) return located.pose.copy()
		return TransformFactory.affineToCSG(destination).inverse()
			.apply(TransformFactory.affineToCSG(located.frame)).apply(located.pose)
	}

	Vector3d center(Map located, Affine destination) {
		CSG shape = located.source
		return inFrame(located, destination).transform(new Vector3d(
			(shape.getMinX()+shape.getMaxX())/2, (shape.getMinY()+shape.getMaxY())/2, (shape.getMinZ()+shape.getMaxZ())/2))
	}

	Map ordinal(Map located, String name, Affine destination) {
		def axis = axes.find { it.name == name }
		if (axis == null) throw new IllegalArgumentException("Unknown face ordinal: " + name)
		CSG shape = located.source
		def low = [shape.getMinX(), shape.getMinY(), shape.getMinZ()]
		def high = [shape.getMaxX(), shape.getMaxY(), shape.getMaxZ()]
		def midpoint = (0..2).collect { (low[it] + high[it]) / 2 }
		midpoint[axis.axis] = axis.sign > 0 ? high[axis.axis] : low[axis.axis]
		Vector3d point = new Vector3d(midpoint[0], midpoint[1], midpoint[2])
		Vector3d u = new Vector3d(axis.u[0],axis.u[1],axis.u[2])
		Vector3d v = new Vector3d(axis.v[0],axis.v[1],axis.v[2])
		Vector3d normal = u.cross(v)
		Transform pose = inFrame(located, destination)
		Vector3d placedPoint = pose.transform(point.clone())
		Vector3d placedU = pose.transform(point.plus(u)).minus(placedPoint)
		Vector3d placedV = pose.transform(point.plus(v)).minus(placedPoint)
		return [name: name, point: point, u: u, v: v, normal: normal, pose: pose,
			placedPoint: placedPoint, placedNormal: placedU.cross(placedV).normalized(),
			thickness: high[axis.axis] - low[axis.axis]]
	}

	Map facing(Map located, Vector3d target, Affine destination) {
		if (![target.x, target.y, target.z].every { Double.isFinite(it) })
			throw new IllegalArgumentException("Loft target must be finite")
		def scored = axes.collect { axis ->
			def face = ordinal(located, axis.name, destination)
			Vector3d direction = target.minus(face.placedPoint)
			if (direction.magnitude() <= Plane.getEPSILON())
				throw new IllegalArgumentException("Loft target coincides with face " + axis.name)
			face.score = face.placedNormal.dot(direction.normalized())
			if (!Double.isFinite(face.score)) throw new IllegalArgumentException("Invalid placed normal for face " + axis.name)
			return face
		}
		Map selected = scored.max { it.score }
		if (selected.score <= 0)
			throw new IllegalArgumentException("No ordinal face points toward the loft target")
		Log.debug("Ordinal loft face: selected=" + selected.name + "; scores=" + scored.collectEntries { [(it.name): it.score] })
		return selected
	}

	Transform plane(Map face, Vector3d point) {
		Vector3d u = face.u, v = face.v, n = face.normal
		return new Transform(new Matrix4d([u.x,v.x,n.x,point.x, u.y,v.y,n.y,point.y,
			u.z,v.z,n.z,point.z, 0d,0d,0d,1d] as double[]))
	}

	Polygon slice(Map located, Map face) {
		double inset = Math.min(Plane.getEPSILON(), face.thickness / 2)
		if (!Double.isFinite(inset) || inset <= 0)
			throw new IllegalArgumentException("Invalid loft face thickness")
		Vector3d samplePoint = face.point.minus(face.normal.times(inset))
		def profiles = new CSGManifold3d().sliceAtZero(located.source, plane(face, samplePoint), 0d)
		if (profiles == null || profiles.size() != 1)
			throw new IllegalArgumentException("Expected one contour on ordinal face " + face.name + "; got " + (profiles == null ? "null" : profiles.size()))
		Polygon profile = Polygon.fromPoints(contourTools.outline(profiles[0]))
		// Sample inside the original face, then return the section to its actual surface;
		Polygon placed = profile.transformed(face.pose.copy().apply(plane(face, face.point)))
		Log.debug("Ordinal loft slice: face=" + face.name + "; vertices=" + placed.getPoints().size() + "; normal=" + face.placedNormal)
		return placed
	}

	CSG loft(Polygon first, Polygon second) {
		// Load at the operation boundary so older runtimes retain their original parts on failure;
		Class api = getClass().getClassLoader().loadClass("eu.mihosoft.vrl.v3d.loft.Loft")
		Class modes = getClass().getClassLoader().loadClass('eu.mihosoft.vrl.v3d.loft.Loft$Mode')
		def mode = modes.getEnumConstants().find { it.name() == "OPTIMIZED" }
		if (mode == null) throw new IllegalStateException("Direct profile loft mode is unavailable")
		CSG bridge = api.polygons(first, second, mode)
		if (bridge == null || bridge.getTriCount() == 0)
			throw new IllegalStateException("Face loft returned no geometry")
		Log.debug("Direct two-profile loft: mode=OPTIMIZED; intermediate sections=0; triangles=" + bridge.getTriCount())
		return bridge
	}

	CSG join(CSG destination, Map bar, Polygon first, Polygon second, def db, List<CSG> cutouts = []) {
		def backend = new CSGManifold3d()
		CSG bridge = loft(first, second)
		CSG barInFrame = bar.solid
		if (!bar.frame.is(destination.getManipulator()))
			barInFrame = bar.solid.transformed(TransformFactory.affineToCSG(destination.getManipulator()).inverse()
				.apply(TransformFactory.affineToCSG(bar.frame)))
		CSG joined = backend.batchUnion(destination, barInFrame, bridge)
		List<CSG> allCutouts = new ArrayList<>(cutouts)
		allCutouts.addAll(bar.getOrDefault("cutouts", []))
		for (CSG cutter : allCutouts) {
			Transform pose = destination.getManipulator().is(cutter.getManipulator()) ? new Transform()
				: TransformFactory.affineToCSG(destination.getManipulator()).inverse().apply(TransformFactory.affineToCSG(cutter.getManipulator()))
			joined = backend.difference(joined, cutter.transformed(pose))
		}
		if (joined == null || joined.getTriCount() == 0)
			throw new IllegalStateException("Loft assembly returned no geometry")
		joined.syncProperties(db, destination)
		joined.setManipulator(destination.getManipulator())
		joined.setColor(destination.getColor())
		joined.setIsHole(false)
		joined.setIsWireFrame(false)
		joined.setManufacturing({ CSG incoming -> incoming })
		for (String key : ["servo-screw-support", "servo-body-with-pin", "servo-foot"])
			if (destination.getStorage().getValue(key).orElse(false)) joined.getStorage().set(key, true)
		def owner = destination.getStorage().getValue("servo-vitamin-owner")
		if (owner.isPresent()) joined.getStorage().set("servo-vitamin-owner", owner.get())
		joined.getStorage().set("servo-loft-assembly", true)
		if (bar.solid.getStorage().getValue("horn-bar-brace").orElse(false)) joined.getStorage().set("horn-bar-brace", true)
		if (bar.solid.getStorage().getValue("pin-side-bracket").orElse(false)) joined.getStorage().set("pin-side-bracket", true)
		Log.debug("Ordinal face loft assembly: bridge triangles=" + bridge.getTriCount() + "; final cutouts=" + allCutouts.size() + "; grouped triangles=" + joined.getTriCount())
		return joined
	}
}

class myCadGen implements ICadGenerator{
	String linkServoVitaminType = "hobbyServo"
	String linkServoVitaminSize = "mg92b"
	String linkShaftVitaminType = "hobbyServoHorn"
	String linkShaftVitaminSize = "standardMicro2"


	final ServoInsertionCutter servoCutter = new ServoInsertionCutter()
	final ServoMountingScrews servoMountingScrews = new ServoMountingScrews()
	final HornHolderScrews hornHolderScrews = new HornHolderScrews(servoMountingScrews)
	final HornBarBrace hornBarBrace = new HornBarBrace()
	final SupportPinGeometry supportPinGeometry = new SupportPinGeometry()
	final PinSideBracket pinSideBracket = new PinSideBracket()
	final ScrewAccessPath screwAccessPath = new ScrewAccessPath()
	double hornScrewAngleDegrees = 23
	double hornScrewTipInset = 4
	final ServoSupportBlock supportBlock = new ServoSupportBlock(servoMountingScrews)
	double supportOpacity = 0.5
	final ServoLid servoLid = new ServoLid(servoCutter)
	final ServoBodyPinGroup bodyPinGroup = new ServoBodyPinGroup()
	final HornHolderBar linkBarBuilder = new HornHolderBar()
	final OrdinalFaceLoft faceLoft = new OrdinalFaceLoft()
	double footPinLength = 15
	double footPinRadius = 5
	double footRadius = 7.5
	double linkBarSize = 10
	double linkBarOffsetX = 19
	double lastLinkBarRotationDegrees = 35
	double lidFitOutset = 0.1
	double supportConeHeightRadiusRatio = 1.0
	int supportConeProfileSteps = 16
	double lidCylinderDiameterAllowance = 0.2
	String mountingScrewVitaminType = "chamferedScrew"
	String mountingScrewVitaminSize = "Num4_HalfInch_12"
	String mountingScrewDiameterOffsetParameter = "printerOffset"
	double mountingScrewSideClearance = 1.0
	double mountingScrewAxisZOffset = 0
	double mountingScrewHeadFaceOffset = 0
	double chamfer = 1
	final double SERVOhORNCIRCLERad = 12
	final double SERVOhORNCIRCLERHeight = 9
	final double SupportPinDistanceFromBottom = 2
	final double SupportPinDiameter = 10
	final double SupportPinHeight = 5
	final int NumberOfFaces = 64
	CSG mountKeepaway = new Cylinder(SERVOhORNCIRCLERad-2,SERVOhORNCIRCLERad-2, SERVOhORNCIRCLERHeight,NumberOfFaces).toCSG().toZMin()
	
	eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance csgdb;
	public myCadGen(eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance db) {
		csgdb=db;
	}
	private ArrayList<CSG> placedVitamins(def vitamins, Affine manipulator, TransformNR offset = new TransformNR(), boolean wireFrame = true, double servoRotation = 90, Map mountingScrewPairs = [:],
			Closure barHeightFor = { vitamin -> linkBarHeight(Vitamins.getConfiguration(vitamin.getType(), vitamin.getSize())) }) {
		ArrayList<CSG> placedParts = []
		Map screwOwners = [:]
		mountingScrewPairs.each { owner, screws -> screws.each { screw -> screwOwners[screw.getName()] = owner } }
		// Bake poses into geometry; CaDoodle creates fresh meshes without mesh-only offsets;
		for (def vitamin : vitamins.findAll { wireFrame || it.getType() != "hobbyServo" }) {
			try {
				CSG origin = MobileBaseCadManager.vitaminMakeCSG(csgdb, vitamin)
				boolean isServo = vitamin.getType() == "hobbyServo"
				def parts = isServo ? servoCutter.build(origin.rotz(90), {
					servoCutter.mountingFlangeEdge(Vitamins.getConfiguration(vitamin.getType(), vitamin.getSize()))
				}) : [origin]
				if (isServo && parts.size() == 2) {
					try {
						def lidParts = buildServoLid(vitamin, servoRotation, parts[0], parts[1], mountingScrewPairs.get(vitamin.getName(), []), { -> barHeightFor(vitamin) })
						parts = [parts[0]] + lidParts
					} catch (VirtualMachineError | ThreadDeath fatal) {
						throw fatal
					} catch (Throwable error) {
						servoCutter.reportFailure("Failed to build servo lid; retaining servo hole geometry", error)
						parts = [parts[0]]
					}
				}
				for (int partIndex = 0; partIndex < parts.size(); partIndex++) {
					CSG part = parts[partIndex]
					boolean isLid = part.getStorage().getValue("servo-lid").orElse(false)
					boolean isFitHole = part.getStorage().getValue("servo-lid-fit").orElse(false)
					boolean isSupport = part.getStorage().getValue("servo-screw-support").orElse(false)
					appendGeometry(placedParts, "vitamin " + vitamin.getType()) {
						CSG local = isServo ? part.rotz(servoRotation-90) : part
						CSG placed = local.transformed(TransformFactory.nrToCSG(vitamin.getLocation()))
							.transformed(TransformFactory.nrToCSG(offset))
						placed.syncProperties(csgdb, origin)
						if (isLid || isSupport)
							PrintedPartPhysicalMetadata.clearInheritedMass(placed)
						if (isServo)
							placed.setIsHole(!(isLid || isSupport))
						if (isLid) {
							placed.setColor(Color.RED)
							placed.getStorage().set("servo-lid", true)
							placed.setManufacturing({ CSG incoming -> incoming })
						}
						if (isFitHole) {
							placed.getStorage().set("servo-lid-fit", true)
							placed.getStorage().set("servo-vitamin-owner", vitamin.getName())
							placed.setManufacturing({ CSG incoming -> incoming })
						}
						if (isSupport) {
							placed.setColor(part.getColor())
							placed.getStorage().set("servo-screw-support", true)
							placed.getStorage().set("servo-vitamin-owner", vitamin.getName())
							placed.setManufacturing({ CSG incoming -> incoming })
						}
						if (isServo && partIndex == 0) {
							placed.getStorage().set("servo-cutout", true)
							placed.getStorage().set("servo-vitamin-owner", vitamin.getName())
						}
						if (wireFrame && screwOwners.containsKey(vitamin.getName())) {
							placed.getStorage().set("servo-screw-cutout", true)
							placed.getStorage().set("servo-vitamin-owner", screwOwners[vitamin.getName()])
						}
						placed.setIsWireFrame(isServo ? false : wireFrame)
						placed.setManipulator(manipulator)
						return placed
					}
				}
				if (wireFrame && screwOwners.containsKey(vitamin.getName())) {
					appendGeometry(placedParts, "screw access path " + vitamin.getName()) {
						Map dimensions = screwGeometryDimensions(vitamin, origin)
						CSG path = screwAccessPath.build(dimensions, NumberOfFaces)
							.transformed(TransformFactory.nrToCSG(vitamin.getLocation()))
							.transformed(TransformFactory.nrToCSG(offset))
						path.setManipulator(manipulator)
						path.setIsHole(true)
						path.getStorage().set("screw-access-path", true)
						path.getStorage().set("servo-vitamin-owner", screwOwners[vitamin.getName()])
						Log.debug("Screw access path: " + vitamin.getName() + "; diameter=" + dimensions.headDiameter
							+ "; length=" + (dimensions.boltLength + dimensions.headHeight) + "; outward from head; internal cutter")
						return path
					}
				}
			} catch (VirtualMachineError | ThreadDeath fatal) {
				throw fatal
			} catch (Throwable error) {
				servoCutter.reportFailure("Failed to load vitamin " + vitamin.getType() + "; retaining previously generated geometry", error)
			}
		}
		return placedParts
	}
	double screwHeadDiameter(Map dimensions, CSG screw) {
		double nominal = servoMountingScrews.dimension(dimensions, "headDiameter")
		double offset = 0
		if (screw.getParameters(csgdb).contains(mountingScrewDiameterOffsetParameter)) {
			def parameter = csgdb.get(mountingScrewDiameterOffsetParameter)
			if (parameter == null)
				throw new IllegalArgumentException("Missing screw vitamin parameter " + mountingScrewDiameterOffsetParameter)
			offset = parameter.getMM()
			if (!Double.isFinite(offset) || offset < 0)
				throw new IllegalArgumentException("Invalid screw vitamin diameter offset: " + offset)
		}
		Log.debug("Servo lid screw head: configuration diameter=" + nominal + "; " + mountingScrewDiameterOffsetParameter
			+ "=" + offset + "; effective diameter=" + (nominal + offset) + "; cylinder diameter=" + (nominal + offset + lidCylinderDiameterAllowance))
		return nominal + offset
	}

	private Map screwGeometryDimensions(VitaminLocation vitamin, CSG model) {
		Map dimensions = Vitamins.getConfiguration(vitamin.getType(), vitamin.getSize())
		return [headDiameter: screwHeadDiameter(dimensions, model),
			headHeight: servoMountingScrews.dimension(dimensions, "headHeight"),
			boltLength: servoMountingScrews.dimension(dimensions, "boltLength")]
	}

	private List<CSG> buildServoLid(def vitamin, double servoRotation, CSG servo, CSG extrusion, List<VitaminLocation> screws, Closure barHeight) {
		if (screws.size() != 2)
			throw new IllegalArgumentException("No complete mounting screw pair for " + vitamin.getName())
		Transform toSliceFrame = new Transform().rotZ(90 - servoRotation)
			.apply(TransformFactory.nrToCSG(vitamin.getLocation()).inverse())
		def screwGeometry = screws.collect { screw ->
			Map dimensions = Vitamins.getConfiguration(screw.getType(), screw.getSize())
			Transform pose = toSliceFrame.copy().apply(TransformFactory.nrToCSG(screw.getLocation()))
			CSG screwModel = MobileBaseCadManager.vitaminMakeCSG(csgdb, screw)
			[headDiameter: screwHeadDiameter(dimensions, screwModel),
			 headHeight: servoMountingScrews.dimension(dimensions, "headHeight"),
			 boltLength: servoMountingScrews.dimension(dimensions, "boltLength"), pose: pose,
			 solid: screwModel.transformed(pose)]
		}
		Map servoDimensions = Vitamins.getConfiguration(vitamin.getType(), vitamin.getSize())
		double flangeLength = servoMountingScrews.dimension(servoDimensions, "flangeLongDimention")
		double bodyLength = servoMountingScrews.dimension(servoDimensions, "servoThickDimentionThickness")
		double cylinderHeight = (flangeLength - bodyLength) / 2
		List<CSG> supportBlocks = []
		try {
			supportBlocks.add(supportBlock.build(servoDimensions, SupportPinDistanceFromBottom, chamfer,
				servoCutter.mountingFlangeEdge(servoDimensions)).rotz(90))
		} catch (VirtualMachineError | ThreadDeath fatal) {
			throw fatal
		} catch (Throwable error) {
			servoCutter.reportFailure("Failed to build servo support block; retaining cones, lid and fit hole", error)
		}
		return servoLid.build(servo, extrusion, cylinderHeight, screwGeometry, lidCylinderDiameterAllowance, NumberOfFaces, lidFitOutset,
			supportConeHeightRadiusRatio, supportConeProfileSteps, chamfer, supportBlocks, supportOpacity, { blank -> barHeight() })
	}

	private ArrayList<CSG> outputParts(ArrayList<CSG> parts) {
		ArrayList<CSG> output = parts.findAll { !it.getStorage().getValue("servo-lid-fit").orElse(false)
			&& !it.getStorage().getValue("screw-access-path").orElse(false) }
		Log.debug("Servo CAD output: omitted " + parts.count { it.getStorage().getValue("servo-lid-fit").orElse(false) }
			+ " lid keepaways and " + parts.count { it.getStorage().getValue("screw-access-path").orElse(false) }
			+ " screw paths; returning " + output.size() + " objects")
		return output
	}

	private boolean isServoGeneratedPart(CSG part) {
		return part.getStorage().getValue("servo-lid").orElse(false)
			|| part.getStorage().getValue("servo-lid-fit").orElse(false)
			|| part.getStorage().getValue("servo-screw-support").orElse(false)
	}

	private void appendGeometry(ArrayList<CSG> back, String stage, Closure generate) {
		try {
			CSG shape = generate()
			if (shape == null || shape.getTriCount() == 0)
				throw new IllegalStateException(stage + " returned no geometry")
			back.add(shape)
		} catch (VirtualMachineError | ThreadDeath fatal) {
			throw fatal
		} catch (Throwable error) {
			servoCutter.reportFailure("Failed to generate " + stage + "; retaining previously generated geometry", error)
		}
	}
	private CSG hornMount(def hornVitamin, TransformNR offset, Affine manipulator) {
		CSG horn = MobileBaseCadManager.vitaminMakeCSG(csgdb, hornVitamin)
		CSG mount = new Cylinder(SERVOhORNCIRCLERad,SERVOhORNCIRCLERad, SERVOhORNCIRCLERHeight,NumberOfFaces).toCSG().toZMin()
			.difference(horn.intersect(mountKeepaway))
			.transformed(TransformFactory.nrToCSG(hornVitamin.getLocation()))
			.transformed(TransformFactory.nrToCSG(offset))
		mount.setManipulator(manipulator)
		return mount
	}
	private void appendBodyWithPin(ArrayList<CSG> parts, String owner, double halfHeight, Affine manipulator) {
		ArrayList<CSG> pins = []
		appendGeometry(pins, "support pin") { supportPin(halfHeight, manipulator) }
		if (pins.isEmpty()) return
		CSG pin = pins[0]
		try {
			def bodies = parts.findAll { part ->
				part.getStorage().getValue("servo-screw-support").orElse(false)
					&& part.getStorage().getValue("servo-vitamin-owner").filter { it == owner }.isPresent()
			}
			if (bodies.size() != 1)
				throw new IllegalStateException("Expected one body for servo " + owner + ", found " + bodies.size())
			CSG body = bodies[0]
			def cutouts = assemblyCutters(parts, owner)
			CSG grouped = bodyPinGroup.build(body, pin, csgdb, cutouts)
			grouped.getStorage().set("servo-vitamin-owner", owner)
			parts.set(parts.indexOf(body), grouped)
			Log.debug("Servo body/support pin: " + owner + "; triangles=" + grouped.getTriCount() + "; one solid in body frame")
		} catch (VirtualMachineError | ThreadDeath fatal) {
			throw fatal
		} catch (Throwable error) {
			servoCutter.reportFailure("Failed to group body and support pin; retaining separate geometry", error)
			parts.add(pin)
		}
	}

	private CSG supportPin(double servoHalfHeight, Affine manipulator) {
		double radius = SupportPinDiameter / 2
		double gapRadius = (SupportPinDiameter + 5) / 2

		CSG pin = supportPinGeometry.build(radius, SupportPinHeight, chamfer, NumberOfFaces)
			.union(new Cylinder(gapRadius, gapRadius, SupportPinDistanceFromBottom, NumberOfFaces).toCSG().toZMin().movez(SupportPinHeight))
			.movez(-servoHalfHeight-SupportPinDistanceFromBottom-SupportPinHeight)
		pin.setManipulator(manipulator)
		return pin
	}
	private Map footRecipe(Affine manipulator) {
		if (![footPinLength, footPinRadius, footRadius].every { Double.isFinite(it) && it > 0 })
			throw new IllegalArgumentException("Foot and pin dimensions must be finite and positive")
		CSG pin = new Cylinder(footPinRadius, footPinRadius, footPinLength, NumberOfFaces).toCSG().toZMin()
		Transform pose = new Transform().rotY(90)
		CSG foot = new CSGManifold3d().union(new Sphere(footRadius).toCSG(), pin.transformed(pose))
		foot.setManipulator(manipulator)
		foot.getStorage().set("servo-foot", true)
		Log.debug("Servo foot pin: length=" + footPinLength + "; radius=" + footPinRadius + "; original +Z cap points along foot-local -X")
		return [source: pin, pose: pose, frame: manipulator, solid: foot]
	}

	private double linkBarHeight(Map dimensions) {
		return (servoMountingScrews.dimension(dimensions, "servoShaftSideHeight")
			+ SupportPinDistanceFromBottom + SupportPinHeight + SERVOhORNCIRCLERHeight)
	}

	private List<CSG> assemblyCutters(List<CSG> parts, String owner) {
		def cutters = parts.findAll { part ->
			part.getStorage().getValue("servo-vitamin-owner").filter { value -> value == owner }.isPresent()
				&& (part.getStorage().getValue("servo-lid-fit").orElse(false)
					|| part.getStorage().getValue("servo-cutout").orElse(false)
					|| part.getStorage().getValue("servo-screw-cutout").orElse(false)
					|| part.getStorage().getValue("screw-access-path").orElse(false))
		}
		Log.debug("Servo assembly cutouts: owner=" + owner + "; lid=" + cutters.count { it.getStorage().getValue("servo-lid-fit").orElse(false) }
			+ "; servo=" + cutters.count { it.getStorage().getValue("servo-cutout").orElse(false) }
			+ "; screws=" + cutters.count { it.getStorage().getValue("servo-screw-cutout").orElse(false) }
			+ "; paths=" + cutters.count { it.getStorage().getValue("screw-access-path").orElse(false) })
		return cutters
	}

	private double barRotation(DHParameterKinematics limb, int index) {
		double theta = limb.getChain().getLinks().get(index).getTheta()
		double adjustment = index == limb.getNumberOfLinks() - 1 ? lastLinkBarRotationDegrees : 0
		return theta - Math.toRadians(adjustment)
	}

	private Map barRecipe(DHParameterKinematics limb, int index) {
		def configuration = limb.getLinkConfiguration(index)
		Map dimensions = Vitamins.getConfiguration(configuration.getElectroMechanicalType(), configuration.getElectroMechanicalSize())
		double halfHeight = servoMountingScrews.dimension(dimensions, "servoShaftSideHeight") / 2
		double height = linkBarHeight(dimensions)
		TransformNR hornPose = configuration.getShaftVitamin().getLocation().copy()
		hornPose.setZ(halfHeight)
		Map bar = linkBarBuilder.recipe(linkBarSize, linkBarOffsetX, height, SERVOhORNCIRCLERHeight, chamfer,
			barRotation(limb, index), hornPose, limb.getDHStep(index).inverse(), limb.getListener(index),
			Color.color(Color.PURPLE.getRed(), Color.PURPLE.getGreen(), Color.PURPLE.getBlue(), supportOpacity))
		bar.solid.getStorage().set("servo-vitamin-owner", configuration.getElectroMechanicalVitamin().getName())
		try {
			def pairs = registerHornMountingScrews(limb, index)
			def hornScrews = pairs.get(configuration.getShaftVitamin().getName(), [])
			if (hornScrews.size() != 2) throw new IllegalStateException("Missing horn screw pair for bar bracket")
			Transform inverseDh = TransformFactory.nrToCSG(limb.getDHStep(index).inverse())
			Transform holderPose = inverseDh.copy().apply(TransformFactory.nrToCSG(hornPose))
			def screws = hornScrews.collect { vitamin ->
				CSG model = MobileBaseCadManager.vitaminMakeCSG(csgdb, vitamin)
				Map screw = screwGeometryDimensions(vitamin, model)
				screw.pose = inverseDh.copy().apply(TransformFactory.nrToCSG(vitamin.getLocation()))
				screw.solid = model.transformed(screw.pose).setManipulator(bar.frame).setIsHole(true)
				return screw
			}
			Map bracket = hornBarBrace.build(bar, holderPose, screws, Math.abs(linkBarOffsetX), linkBarSize, SERVOhORNCIRCLERHeight,
				SERVOhORNCIRCLERad, SupportPinDistanceFromBottom, lidFitOutset, lidCylinderDiameterAllowance, chamfer, NumberOfFaces)
			bracket.solid.getStorage().set("servo-vitamin-owner", configuration.getElectroMechanicalVitamin().getName())
			bar.solid = bracket.solid
			bar.cutouts = bracket.cutouts
		} catch (VirtualMachineError | ThreadDeath fatal) {
			throw fatal
		} catch (Throwable error) {
			servoCutter.reportFailure("Failed to build horn bracket for link " + index + "; retaining plain bar", error)
		}
		try {
			Affine pinFrame = index == 0 ? limb.getRootListener() : limb.getListener(index - 1)
			if (pinFrame == null) throw new IllegalArgumentException("Support pin has no previous-link frame")
			double bottom = -halfHeight - SupportPinDistanceFromBottom - SupportPinHeight
			Transform pinPose = TransformFactory.affineToCSG(bar.frame).inverse()
				.apply(TransformFactory.affineToCSG(pinFrame)).apply(new Transform().movez(bottom))
			Map bracket = pinSideBracket.build(bar, pinPose, SupportPinDiameter / 2, SupportPinHeight,
				SupportPinDistanceFromBottom, lidFitOutset, Math.abs(linkBarOffsetX), linkBarSize, chamfer, NumberOfFaces)
			bracket.solid.getStorage().set("servo-vitamin-owner", configuration.getElectroMechanicalVitamin().getName())
			bar.solid = bracket.solid
			bar.pinBracket = bracket.bracket
			bar.pinKeepaway = bracket.keepaway
		} catch (VirtualMachineError | ThreadDeath fatal) {
			throw fatal
		} catch (Throwable error) {
			servoCutter.reportFailure("Failed to build pin-side bracket for link " + index + "; retaining existing bar geometry", error)
		}
		return bar
	}

	private Map boxRecipe(DHParameterKinematics limb, int index, CSG body) {
		def vitamin = limb.getLinkConfiguration(index).getElectroMechanicalVitamin()
		Map dimensions = Vitamins.getConfiguration(vitamin.getType(), vitamin.getSize())
		CSG source = supportBlock.build(dimensions, SupportPinDistanceFromBottom, chamfer, servoCutter.mountingFlangeEdge(dimensions))
		Transform prefix = vitamin.getFrame() == VitaminFrame.LinkOrigin
			? TransformFactory.nrToCSG(limb.getDHStep(index).inverse()) : new Transform()
		Transform pose = prefix.apply(TransformFactory.nrToCSG(vitamin.getLocation()))
			.apply(new Transform().rotZ(index == 1 ? 180 : 90))
		return [source: source, pose: pose, frame: body.getManipulator(), solid: body]
	}

	private void connectPreviousBar(ArrayList<CSG> parts, DHParameterKinematics limb, int index) {
		if (index == 0) return
		List<Map> bars = []
		try {
			Map bar = barRecipe(limb, index - 1)
			bars.add(bar)
			String owner = limb.getLinkConfiguration(index).getElectroMechanicalVitamin().getName()
			def bodies = parts.findAll { it.getStorage().getValue("servo-screw-support").orElse(false)
				&& it.getStorage().getValue("servo-vitamin-owner").filter { value -> value == owner }.isPresent() }
			if (bodies.size() != 1) throw new IllegalStateException("Expected one body for preceding-bar loft, got " + bodies.size())
			CSG body = bodies[0]
			Map box = boxRecipe(limb, index, body)
			Affine frame = body.getManipulator()
			Map barFace = faceLoft.facing(bar, faceLoft.center(box, frame), frame)
			Map boxFace = faceLoft.facing(box, faceLoft.center(bar, frame), frame)
			def cutouts = assemblyCutters(parts, owner)
			CSG joined = faceLoft.join(body, bar, faceLoft.slice(bar, barFace), faceLoft.slice(box, boxFace), csgdb, cutouts)
			joined.getStorage().set("servo-body-bar-loft", true)
			parts.set(parts.indexOf(body), joined)
			Log.debug("Servo body loft: link=" + index + "; preceding bar=" + (index-1) + "; bar face=" + barFace.name
				+ "; box face=" + boxFace.name + "; previous-link frame; one grouped part")
		} catch (VirtualMachineError | ThreadDeath fatal) {
			throw fatal
		} catch (Throwable error) {
			servoCutter.reportFailure("Failed body/preceding-bar loft for link " + index + "; retaining body and bar separately", error)
			for (Map bar : bars) parts.add(bar.solid)
		}
	}

	private void connectFoot(ArrayList<CSG> parts, DHParameterKinematics limb, int index) {
		Map endpoints = [:]
		for (def endpoint : [[name: "foot", build: { footRecipe(limb.getListener(index)) }],
				[name: "bar", build: { barRecipe(limb, index) }]]) {
			try {
				endpoints[endpoint.name] = endpoint.build()
			} catch (VirtualMachineError | ThreadDeath fatal) {
				throw fatal
			} catch (Throwable error) {
				servoCutter.reportFailure("Failed to build final-link " + endpoint.name + "; retaining other endpoint geometry", error)
			}
		}
		if (endpoints.size() != 2) {
			parts.addAll(endpoints.values().collect { it.solid })
			return
		}
		try {
			Map bar = endpoints.bar
			Map foot = endpoints.foot
			Affine frame = foot.frame
			Map barFace = faceLoft.ordinal(bar, "+X", frame)
			Map pinFace = faceLoft.ordinal(foot, "+Z", frame)
			CSG joined = faceLoft.join(foot.solid, bar, faceLoft.slice(bar, barFace), faceLoft.slice(foot, pinFace), csgdb)
			joined.getStorage().set("servo-foot-bar-loft", true)
			parts.add(joined)
			Log.debug("Servo foot loft: link=" + index + "; bar face=" + barFace.name + "; pin face=+Z; pin length=" + footPinLength
				+ "; current-link frame; one grouped part")
		} catch (VirtualMachineError | ThreadDeath fatal) {
			throw fatal
		} catch (Throwable error) {
			servoCutter.reportFailure("Failed final bar/foot loft; retaining bar and foot separately", error)
			parts.addAll(endpoints.values().collect { it.solid })
		}
	}

	private Map registerHornMountingScrews(DHParameterKinematics limb, int linkNumber) {
		Map pairs = [:]
		try {
			def configuration = limb.getLinkConfiguration(linkNumber)
			def manager = MobileBaseCadManager.get(csgdb, configuration)
			if (manager == null)
				throw new IllegalStateException("Cannot name horn screws without the owning CAD manager for " + limb.getScriptingName())
			int limbIndex = manager.getMobileBase().getAllDHChains().indexOf(limb)
			VitaminLocation horn = configuration.getShaftVitamin()
			Map servoDimensions = Vitamins.getConfiguration(configuration.getElectroMechanicalType(), configuration.getElectroMechanicalSize())
			TransformNR hornPose = horn.getLocation().copy()
			hornPose.setZ(servoMountingScrews.dimension(servoDimensions, "servoShaftSideHeight") / 2)
			Map screwDimensions = Vitamins.getConfiguration(mountingScrewVitaminType, mountingScrewVitaminSize)
			Vector3d towardBar = new Transform().rotZ(-Math.toDegrees(barRotation(limb, linkNumber)))
				.transform(new Vector3d(linkBarOffsetX, 0, 0))
			pairs[horn.getName()] = hornHolderScrews.update(configuration, horn, limb.getScriptingName(), limbIndex, linkNumber,
				mountingScrewVitaminType, mountingScrewVitaminSize, screwDimensions, SERVOhORNCIRCLERad, SERVOhORNCIRCLERHeight,
				hornScrewTipInset, hornScrewAngleDegrees, towardBar, hornPose)
		} catch (VirtualMachineError | ThreadDeath fatal) {
			throw fatal
		} catch (Throwable error) {
			servoCutter.reportFailure("Failed to register horn mounting screws; retaining existing link geometry", error)
		}
		return pairs
	}

	private Map registerServoMountingScrews(DHParameterKinematics limb, int linkNumber, double servoRotation) {
		Map pairs = [:]
		try {
			def configuration = limb.getLinkConfiguration(linkNumber)
			def servos = configuration.getVitamins().findAll { it.getType() == "hobbyServo" }
			if (servos.isEmpty()) return pairs
			def manager = MobileBaseCadManager.get(csgdb, configuration)
			if (manager == null)
				throw new IllegalStateException("Cannot name mounting screws without the owning CAD manager for " + limb.getScriptingName())
			int limbIndex = manager.getMobileBase().getAllDHChains().indexOf(limb)
			Map screwDimensions = Vitamins.getConfiguration(mountingScrewVitaminType, mountingScrewVitaminSize)
			for (VitaminLocation servo : servos) {
				Map servoDimensions = Vitamins.getConfiguration(servo.getType(), servo.getSize())
				pairs[servo.getName()] = servoMountingScrews.update(configuration, servo, limb.getScriptingName(), limbIndex, linkNumber,
					servoRotation, mountingScrewVitaminType, mountingScrewVitaminSize, servoDimensions, screwDimensions,
					servoCutter.mountingFlangeEdge(servoDimensions), mountingScrewSideClearance,
					mountingScrewAxisZOffset, mountingScrewHeadFaceOffset)
			}
		} catch (VirtualMachineError | ThreadDeath fatal) {
			throw fatal
		} catch (Throwable error) {
			servoCutter.reportFailure("Failed to register servo mounting screws; retaining servo geometry", error)
		}
		return pairs
	}

	private void configureLimbVitamins(DHParameterKinematics limb) {
		for (int index = 0; index < limb.getNumberOfLinks(); index++) {
			def configuration = limb.getLinkConfiguration(index)
			boolean wasPaused = configuration.isPauseEvents()
			configuration.setPauseEvents(true)
			try {
				boolean changed = false
				def targets = [
					[name: "electroMechanical", vitamin: configuration.getElectroMechanicalVitamin(),
					 type: linkServoVitaminType, size: linkServoVitaminSize, frame: VitaminFrame.previousLinkTip],
					[name: "shaft", vitamin: configuration.getShaftVitamin(),
					 type: linkShaftVitaminType, size: linkShaftVitaminSize, frame: VitaminFrame.LinkOrigin]]
				for (def target : targets) {
					VitaminLocation vitamin = target.vitamin
					if (vitamin == null) {
						vitamin = new VitaminLocation(false, target.name, target.type, target.size, new TransformNR())
						vitamin.setFrame(target.frame)
						configuration.addVitamin(vitamin)
						changed = true
					} else {
						if (vitamin.getType() != target.type) { vitamin.setType(target.type); changed = true }
						if (vitamin.getSize() != target.size) { vitamin.setSize(target.size); changed = true }
						if (vitamin.isScript()) { vitamin.setScript(false); changed = true }
					}
				}
				if (changed)
					Log.debug("Link vitamin selection: limb=" + limb.getScriptingName() + "; link=" + index
						+ "; electroMechanical=" + linkServoVitaminType + "/" + linkServoVitaminSize
						+ "; shaft=" + linkShaftVitaminType + "/" + linkShaftVitaminSize)
			} catch (VirtualMachineError | ThreadDeath fatal) {
				throw fatal
			} catch (Throwable error) {
				servoCutter.reportFailure("Failed to configure vitamins for link " + index, error)
			} finally {
				configuration.setPauseEvents(wasPaused)
			}
		}
	}

	@Override
	public ArrayList<CSG> generateCad(DHParameterKinematics d, int i) {
		configureLimbVitamins(d)
		def conf = d.getLinkConfiguration(i)
		double servoRotation = i == 1 ? 180 : 90
		def servo = Vitamins.getConfiguration(conf.getElectroMechanicalType(), conf.getElectroMechanicalSize())
		double halfHeight = servo.servoShaftSideHeight / 2
		conf.getElectroMechanicalVitamin().getLocation().setZ(
			halfHeight - servo.bottomOfFlangeToTopOfBody + servo.flangeThickness)
		conf.getShaftVitamin().getLocation().setZ(halfHeight)
		Map mountingScrewPairs = registerServoMountingScrews(d, i, servoRotation)
		mountingScrewPairs.putAll(registerHornMountingScrews(d, i))
		Closure connectedBarHeight = { vitamin ->
			def barConfiguration = d.getLinkConfiguration(i == 0 ? 0 : i - 1)
			linkBarHeight(Vitamins.getConfiguration(barConfiguration.getElectroMechanicalType(), barConfiguration.getElectroMechanicalSize()))
		}
		TransformNR offset = d.getDHStep(i).inverse();
		
		ArrayList<CSG> back =[]

		Affine lastLinkAffine = i==0? d.getRootListener() :d.getListener(i-1);
		Affine manipulator = d.getListener(i);
		
		back.addAll(placedVitamins(d.getAbstractLink(i).getOriginVitamins(),
				manipulator,offset,false,servoRotation,mountingScrewPairs,connectedBarHeight));
		back.addAll(placedVitamins(d.getAbstractLink(i).getDefaultVitamins(),
				manipulator,new TransformNR(),false,servoRotation,mountingScrewPairs,connectedBarHeight));
		back.addAll(placedVitamins(d.getAbstractLink(i).getPreviousLinkVitamins(),
				lastLinkAffine,new TransformNR(),false,servoRotation,mountingScrewPairs,connectedBarHeight));
		for(CSG c:back) {
			c.getStorage().set("no-physics",true)
		}
		back.addAll(placedVitamins(d.getAbstractLink(i).getOriginVitamins(),
				manipulator,offset,true,servoRotation,mountingScrewPairs,connectedBarHeight));
		back.addAll(placedVitamins(d.getAbstractLink(i).getDefaultVitamins(),
				manipulator,new TransformNR(),true,servoRotation,mountingScrewPairs,connectedBarHeight));
		back.addAll(placedVitamins(d.getAbstractLink(i).getPreviousLinkVitamins(),
				lastLinkAffine,new TransformNR(),true,servoRotation,mountingScrewPairs,connectedBarHeight));
		for(CSG c:back) {
			if( c!=null && !isServoGeneratedPart(c)) {
				c.setManufacturing({return null})
				c.setIsHole(true);
			}
		}
		appendGeometry(back, "horn mount") { hornMount(conf.getShaftVitamin(), offset, manipulator) }
		appendBodyWithPin(back, conf.getElectroMechanicalVitamin().getName(), halfHeight, lastLinkAffine)
		connectPreviousBar(back, d, i)
		if (i == d.getNumberOfLinks() - 1)
			connectFoot(back, d, i)

		return outputParts(back);
	}

	@Override
	public ArrayList<CSG> generateBody(MobileBase b) {
		for (DHParameterKinematics limb : b.getAllDHChains()) configureLimbVitamins(limb)
		ArrayList<CSG> back =[]
		back.addAll(placedVitamins(b.getVitamins(),b.getRootListener(),new TransformNR(),false));
		for(CSG c:back) {
			c.getStorage().set("no-physics",true)
		}
		back.addAll(placedVitamins(b.getVitamins(),b.getRootListener()));
		for(CSG c:back) {
			if (!isServoGeneratedPart(c))
				c.setManufacturing({return null})
		}
		for(DHParameterKinematics kin:b.getAllDHChains()) {
			CSG limbRoot =new Cube(1).toCSG()
			limbRoot.setManipulator(kin.getRootListener())
			back.add(limbRoot)

		}
		return outputParts(back);
	}
	
	
}

return new myCadGen(csgdb)


