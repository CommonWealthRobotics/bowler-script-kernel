package com.neuronrobotics.bowlerstudio.creature;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.nio.file.WatchEvent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.api.errors.InvalidRemoteException;
import org.eclipse.jgit.api.errors.TransportException;

import com.neuronrobotics.bowlerstudio.BowlerKernel;
import com.neuronrobotics.bowlerstudio.physics.TransformFactory;
import com.neuronrobotics.bowlerstudio.printbed.PrintBedManager;
import com.neuronrobotics.bowlerstudio.scripting.DownloadManager;
import com.neuronrobotics.bowlerstudio.scripting.ScriptingEngine;
import com.neuronrobotics.bowlerstudio.util.FileChangeWatcher;
import com.neuronrobotics.bowlerstudio.util.IFileChangeListener;
import com.neuronrobotics.bowlerstudio.vitamins.VitaminBomManager;
import com.neuronrobotics.bowlerstudio.vitamins.Vitamins;
import com.neuronrobotics.sdk.addons.kinematics.AbstractKinematicsNR;
import com.neuronrobotics.sdk.addons.kinematics.AbstractLink;
import com.neuronrobotics.sdk.addons.kinematics.DHLink;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.ILinkConfigurationChangeListener;
import com.neuronrobotics.sdk.addons.kinematics.ILinkListener;
import com.neuronrobotics.sdk.addons.kinematics.IOnMobileBaseRenderChange;
import com.neuronrobotics.sdk.addons.kinematics.IRegistrationListenerNR;
import com.neuronrobotics.sdk.addons.kinematics.IVitaminHolder;
import com.neuronrobotics.sdk.addons.kinematics.LinkConfiguration;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.VitaminLocation;
import com.neuronrobotics.sdk.addons.kinematics.math.RotationNR;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;
import com.neuronrobotics.sdk.common.BowlerAbstractDevice;
import com.neuronrobotics.sdk.common.IDeviceConnectionEventListener;
import com.neuronrobotics.sdk.common.Log;
import com.neuronrobotics.sdk.pid.PIDLimitEvent;
import com.neuronrobotics.sdk.util.ThreadUtil;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Transform;
import eu.mihosoft.vrl.v3d.Vector3d;
import eu.mihosoft.vrl.v3d.parametrics.CSGDatabase;
import eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance;
import javafx.beans.property.*;
import javafx.scene.transform.Affine;
import javafx.application.Platform;

public class MobileBaseCadManager implements Runnable {

	// static
	private static HashMap<MobileBase, MobileBaseCadManager> cadmap = new HashMap<>();
	// static
	// private Object cadForBodyEngine;
	private MobileBase base;
	private ArrayList<MobileBaseCadManager> slaves = new ArrayList<MobileBaseCadManager>();
	// private File cadScript;

	// private HashMap<DHParameterKinematics, Object> dhCadGen = new HashMap<>();
	private HashMap<DHParameterKinematics, ArrayList<CSG>> DHtoCadMap = new HashMap<>();
	private HashMap<LinkConfiguration, ArrayList<CSG>> LinktoCadMap = new HashMap<>();
	private HashMap<MobileBase, ArrayList<CSG>> BasetoCadMap = new HashMap<>();
	private final IdentityHashMap<MobileBase, CSG> fiducials = new IdentityHashMap<>();
	private HashMap<VitaminLocation, CSG> vitaminCad = new HashMap<>();
	private HashMap<VitaminLocation, CSG> vitaminDisplay = new HashMap<>();
	private HashMap<VitaminLocation, Affine> vitaminLocation = new HashMap<>();

	private boolean cadGenerating = false;
	private boolean showingStl = false;
	private ArrayList<CSG> allCad = new ArrayList<>();

	private boolean bail = false;
	private IMobileBaseUI ui = null;
	private static ICadGenerator cadEngineConfiguration = null;
	private boolean configMode = false;
	private volatile boolean autoRegen = true;
	private DoubleProperty pi = new SimpleDoubleProperty(0);
	private MobileBaseCadManager master;
	// private boolean rendering = false;
	private Thread renderWrangler = null;
	private HashMap<String, Object> cadScriptCache = new HashMap<>();
	private static ArrayList<Runnable> toRun = new ArrayList<Runnable>();
	private ArrayList<IRenderSynchronizationEvent> rendersync = new ArrayList<>();
	private boolean forceChage = true;
	private CSGDatabaseInstance db;
	private String[] configDisplayData = new String[]{
			"https://github.com/CommonWealthRobotics/DHParametersCadDisplay.git", "dhcad.groovy"};;

	/** Returns the manager-owned, root-local marker and registers it as a body part. */
	public CSG getFiducial(CSGDatabaseInstance db) {
		return getFiducial(db, getMobileBase());
	}

	protected CSG createFiducialPin(CSGDatabaseInstance db) throws Exception {
		return Vitamins.get(db, "ElecFreakPin", "RoundRound");
	}

	public synchronized CSG getFiducial(CSGDatabaseInstance db, MobileBase body) {
		Affine root;
		synchronized (body) {
			if (body.getRootListener() == null) {
				Affine created = new Affine();
				TransformFactory.nrToAffine(body.forwardOffset(new TransformNR()), created);
				body.setRootListener(created);
			}
			root = (Affine) body.getRootListener();
		}
		CSG marker = fiducials.get(body);
		if (marker == null) {
			try {
				marker = RobotFiducialVisualizer.create(createFiducialPin(db), body, root);
			} catch (Exception error) {
				throw new IllegalStateException("Unable to create robot fiducial for " + body.getScriptingName(),
						error);
			}
			fiducials.put(body, marker);
		}
		marker.setManipulator(root);
		markDisplayOnly(marker);
		addUnique(BasetoCadMap.computeIfAbsent(body, key -> new ArrayList<>()), marker);
		addUnique(allCad, marker);
		return marker;
	}

	/** Ensures one manager-owned marker per body identity in the requested subtree. */
	public List<CSG> getFiducials(CSGDatabaseInstance db, MobileBase root) {
		ArrayList<CSG> result = new ArrayList<>();
		collectFiducials(db, root, new IdentityHashMap<>(), result);
		return result;
	}

	private void collectFiducials(CSGDatabaseInstance db, MobileBase body, IdentityHashMap<MobileBase, Boolean> visited,
			List<CSG> result) {
		if (visited.put(body, Boolean.TRUE) != null)
			return;
		result.add(getFiducial(db, body));
		for (DHParameterKinematics limb : body.getAllDHChains())
			for (int i = 0; i < limb.getNumberOfLinks(); i++) {
				MobileBase follower = limb.getDhLink(i).getSlaveMobileBase();
				if (follower != null)
					collectFiducials(db, follower, visited, result);
			}
	}

	private static void addUnique(ArrayList<CSG> parts, CSG part) {
		if (!parts.contains(part))
			parts.add(part);
	}

	public CSG getVitamin(CSGDatabaseInstance db, VitaminLocation vitamin) throws Exception {
		return getVitamin(db, vitamin, new Affine(), null);
	}

	public ArrayList<CSG> getVitamins(CSGDatabaseInstance db, IVitaminHolder link, Affine manipulator) {
		ArrayList<VitaminLocation> vitamins = link.getVitamins();
		return toVitaminCad(db, vitamins, manipulator, null);
	}

	public ArrayList<CSG> getOriginVitamins(CSGDatabaseInstance db, IVitaminHolder link, Affine manipulator,
			TransformNR offset) {
		ArrayList<VitaminLocation> vitamins = link.getOriginVitamins();
		return toVitaminCad(db, vitamins, manipulator, offset);
	}

	public ArrayList<CSG> getDefaultVitamins(CSGDatabaseInstance db, IVitaminHolder link, Affine manipulator) {
		ArrayList<VitaminLocation> vitamins = link.getDefaultVitamins();
		return toVitaminCad(db, vitamins, manipulator, null);
	}

	public ArrayList<CSG> getPreviousLinkVitamins(CSGDatabaseInstance db, IVitaminHolder link, Affine manipulator) {
		ArrayList<VitaminLocation> vitamins = link.getPreviousLinkVitamins();
		return toVitaminCad(db, vitamins, manipulator, null);
	}

	private ArrayList<CSG> toVitaminCad(CSGDatabaseInstance db, ArrayList<VitaminLocation> vitamins, Affine manipulator,
			TransformNR offset) {
		ArrayList<CSG> parts = new ArrayList<CSG>();
		for (VitaminLocation vi : vitamins) {
			CSG vitamin;
			try {
				vitamin = getVitamin(db, vi, manipulator, offset);
				parts.add(vitamin);
			} catch (Exception e) {
				// Auto-generated catch block
				com.neuronrobotics.sdk.common.Log.error(e);
			}
		}
		return parts;
	}

	public ArrayList<CSG> getVitamins(CSGDatabaseInstance db, AbstractLink link) {
		LinkConfiguration conf = link.getLinkConfiguration();
		return getVitamins(db, conf, (Affine) link.getGlobalPositionListener());
	}

	public ArrayList<CSG> getVitamins(CSGDatabaseInstance db, AbstractLink link, Affine manipulator) {
		LinkConfiguration conf = link.getLinkConfiguration();
		return getVitamins(db, conf, manipulator);
	}

	public ArrayList<CSG> getVitamins(CSGDatabaseInstance db, MobileBase base) {
		Affine rootListener = (Affine) base.getRootListener();
		return getVitamins(db, base, rootListener);
	}

	public CSG getVitamin(CSGDatabaseInstance instance, VitaminLocation vitamin, Affine manipulator,
			TransformNR offset) {
		CSG origin;
		synchronized (vitaminCad) {
			origin = vitaminCad.get(vitamin);
			if (origin == null) {
				try {
					origin = vitaminMakeCSG(instance, vitamin);
				} catch (Exception e) {
					com.neuronrobotics.sdk.common.Log.error(e);
					return null;
				}
				vitaminCad.put(vitamin, origin);
			}
		}
		// Cache source geometry only; placement follows the current local pose on every request;
		CSG placed = origin.transformed(TransformFactory.nrToCSG(vitamin.getLocation().copy()));
		if (offset != null)
			placed = placed.transformed(TransformFactory.nrToCSG(offset));
		placed.setIsWireFrame(true);
		placed.syncProperties(instance, origin);
		placed.setManipulator(manipulator);
		return placed;
	}

	public static CSG vitaminMakeCSG(CSGDatabaseInstance instance, VitaminLocation vitamin) throws Exception {
		if (vitamin.isScript()) {
			Object o = ScriptingEngine.gitScriptRun(instance, vitamin.getType(), vitamin.getSize());
			ArrayList<CSG> flat = new ArrayList<CSG>();
			Vitamins.flatten(flat, o);
			return CSG.unionAll(flat);
		} else
			return Vitamins.get(instance, vitamin.getType(), vitamin.getSize());
	}

	public CSG getVitaminDisplay(CSGDatabaseInstance instance, VitaminLocation vitamin, Affine manipulator,
			TransformNR offset) {
		if (!vitaminDisplay.containsKey(vitamin)) {
			CSG starting;
			Affine offsetDisplay = new Affine();
			try {
				CSG source = vitaminMakeCSG(instance, vitamin);
				if (source == null)
					return null;
				// Isolate geometry and storage before attaching display-only properties and transforms;
				starting = source.clone().syncProperties(instance, source);
				if (source.hasManufacturing())
					starting.setManufacturing(source.getManufacturing());
				if (offset != null) {
					BowlerKernel.runLater(() -> {
						TransformFactory.nrToAffine(offset, offsetDisplay);
					});
				}
			} catch (Exception e) {
				// Auto-generated catch block
				com.neuronrobotics.sdk.common.Log.error(e);
				return null;
			}
			starting.setManipulator(manipulator);
			Affine frameOffset = new Affine();
			Affine cameraFrame = new Affine();
			setFrames(vitamin, frameOffset, cameraFrame);
			vitaminLocation.put(vitamin, cameraFrame);
			vitamin.addChangeListener(() -> {
				setFrames(vitamin, frameOffset, cameraFrame);
			});

			starting.getMesh().getTransforms().add(offsetDisplay);
			starting.getMesh().getTransforms().add(cameraFrame);
			starting.getMesh().getTransforms().add(frameOffset);
			vitaminDisplay.put(vitamin, markDisplayOnly(starting));
		}
		return markDisplayOnly(vitaminDisplay.get(vitamin));
	}

	private static CSG markDisplayOnly(CSG part) {
		if (part != null)
			part.getStorage().set("no-physics", true);
		return part;
	}

	private static ArrayList<CSG> markDisplayOnly(ArrayList<CSG> parts) {
		if (parts != null)
			for (CSG part : parts)
				markDisplayOnly(part);
		return parts;
	}

	static ICadGenerator displayOnlyGenerator(ICadGenerator generator) {
		return new ICadGenerator() {
			@Override
			public ArrayList<CSG> generateBody(MobileBase base) {
				return markDisplayOnly(generator.generateBody(base));
			}

			@Override
			public ArrayList<CSG> generateCad(DHParameterKinematics dh, int linkIndex) {
				return markDisplayOnly(generator.generateCad(dh, linkIndex));
			}
		};
	}

	private void setFrames(VitaminLocation vitamin, Affine frameOffset, Affine cameraFrame) {
		BowlerKernel.runLater(() -> {
			TransformNR translationComponent = vitamin.getLocation().copy().setRotation(new RotationNR());
			TransformNR rotationComponent = new TransformNR().setRotation(vitamin.getLocation().getRotation());
			TransformFactory.nrToAffine(translationComponent, cameraFrame);
			TransformFactory.nrToAffine(rotationComponent, frameOffset);
		});
	}

	public Affine getVitaminAffine(VitaminLocation vitamin) {
		Affine a = vitaminLocation.get(vitamin);
		if (a != null)
			return a;
		throw new RuntimeException("Affine not present! " + vitamin.getName());
	}

	public ArrayList<CSG> getOriginVitaminsDisplay(CSGDatabaseInstance db, IVitaminHolder link, Affine manipulator,
			TransformNR offset) {
		ArrayList<VitaminLocation> vitamins = link.getOriginVitamins();
		return vitaminsToDisplay(db, vitamins, manipulator, offset);
	}

	public ArrayList<CSG> getDefaultVitaminsDisplay(CSGDatabaseInstance db, IVitaminHolder link, Affine manipulator) {
		ArrayList<VitaminLocation> vitamins = link.getDefaultVitamins();
		return vitaminsToDisplay(db, vitamins, manipulator);
	}

	public ArrayList<CSG> getPreviousLinkVitaminsDisplay(CSGDatabaseInstance db, IVitaminHolder link,
			Affine manipulator) {
		ArrayList<VitaminLocation> vitamins = link.getPreviousLinkVitamins();
		return vitaminsToDisplay(db, vitamins, manipulator);
	}

	public ArrayList<CSG> getVitaminsDisplay(CSGDatabaseInstance db, IVitaminHolder link, Affine manipulator) {

		return vitaminsToDisplay(db, link.getVitamins(), manipulator);
	}

	public ArrayList<CSG> vitaminsToDisplay(CSGDatabaseInstance db, ArrayList<VitaminLocation> l, Affine manipulator) {
		return vitaminsToDisplay(db, l, manipulator, null);
	}

	public ArrayList<CSG> vitaminsToDisplay(CSGDatabaseInstance db, ArrayList<VitaminLocation> l, Affine manipulator,
			TransformNR offset) {
		ArrayList<CSG> parts = new ArrayList<CSG>();
		for (VitaminLocation vi : l) {
			CSG vitamin;
			try {
				vitamin = getVitaminDisplay(db, vi, manipulator, offset);
				parts.add(vitamin);
			} catch (Exception e) {
				// Auto-generated catch block
				com.neuronrobotics.sdk.common.Log.error(e);
			}
		}
		return parts;
	}

	public ArrayList<CSG> getVitaminsDisplay(CSGDatabaseInstance db, AbstractLink link) {
		LinkConfiguration conf = link.getLinkConfiguration();
		return getVitaminsDisplay(db, conf, (Affine) link.getGlobalPositionListener());
	}

	public ArrayList<CSG> getVitaminsDisplay(CSGDatabaseInstance db, AbstractLink link, Affine manipulator) {
		LinkConfiguration conf = link.getLinkConfiguration();
		return getVitaminsDisplay(db, conf, manipulator);
	}

	public ArrayList<CSG> getVitaminsDisplay(CSGDatabaseInstance db, MobileBase base) {
		Affine rootListener = (Affine) base.getRootListener();
		return getVitaminsDisplay(db, base, rootListener);
	}

	public void render() {
		run();
		forceChage = true;
		while (forceChage)
			ThreadUtil.wait(1);
	}

	public void addIRenderSynchronizationEvent(IRenderSynchronizationEvent ev) {
		if (rendersync.contains(ev))
			return;
		rendersync.add(ev);
	}

	public void removeIRenderSynchronizationEvent(IRenderSynchronizationEvent ev) {
		if (rendersync.contains(ev))
			rendersync.remove(ev);
	}

	private void fireIRenderSynchronizationEvent() {
		for (int i = 0; i < rendersync.size(); i++)
			try {
				rendersync.get(i).event(this);
			} catch (Exception e) {

			}
	}

	/**
	 * get the progress of the cad in an integer percent
	 *
	 * @return percent completion of CAD
	 */
	public int getCADProgressPercent() {
		return (int) (Math.round(getProcesIndictor().get() * 100));
	}

	public boolean isCADFinished() {
		return getCADProgressPercent() == 100;
	}

	public Vector3d computeHighestPoint() {
		render();
		MobileBase cat = base;
		MobileBaseCadManager cadMan = MobileBaseCadManager.get(db, cat);
		Vector3d highest = null;
		Affine l = (Affine) cat.getRootListener();
		TransformNR tmp = TransformFactory.affineToNr(l);
		Transform baseloc = TransformFactory.nrToCSG(tmp);
		for (CSG c : cadMan.getBasetoCadMap().get(cat)) {

			CSG moved = c.transformed(baseloc);
			double z = moved.getMaxZ();
			double y = moved.getMaxY();
			double x = moved.getMaxX();
			Vector3d high = new Vector3d(x, y, z);

			if (highest == null)
				highest = high;
			if (high.x > highest.x)
				highest.x = high.x;
			if (high.y > highest.y)
				highest.y = high.y;
			if (high.z > highest.z)
				highest.z = high.z;
		}
		for (DHParameterKinematics k : cat.getAllDHChains()) {
			for (int i = 0; i < k.getNumberOfLinks(); i++) {
				DHLink dhLink = k.getChain().getLinks().get(i);
				Affine a = (Affine) dhLink.getListener();
				TransformNR tmpl = TransformFactory.affineToNr(a);
				Transform t = TransformFactory.nrToCSG(tmpl);
				LinkConfiguration conf = k.getLinkConfiguration(i);
				for (CSG c : cadMan.getLinktoCadMap().get(conf)) {
					CSG moved = c.transformed(t);
					double z = moved.getMaxZ();
					double y = moved.getMaxY();
					double x = moved.getMaxX();
					Vector3d high = new Vector3d(x, y, z);

					if (highest == null)
						highest = high;
					if (high.x > highest.x)
						highest.x = high.x;
					if (high.y > highest.y)
						highest.y = high.y;
					if (high.z > highest.z)
						highest.z = high.z;
				}
			}
		}
		return highest;
	}

	public Vector3d computeLowestPoint() {
		render();
		MobileBase cat = base;
		MobileBaseCadManager cadMan = MobileBaseCadManager.get(db, cat);
		Vector3d lowest = null;
		Affine l = (Affine) cat.getRootListener();
		TransformNR tmp = TransformFactory.affineToNr(l);
		Transform baseloc = TransformFactory.nrToCSG(tmp);
		for (CSG c : cadMan.getBasetoCadMap().get(cat)) {

			CSG moved = c.transformed(baseloc);
			double z = moved.getMinZ();
			double y = moved.getMinY();
			double x = moved.getMinX();
			Vector3d low = new Vector3d(x, y, z);

			if (lowest == null)
				lowest = low;
			if (low.x < lowest.x)
				lowest.x = low.x;
			if (low.y < lowest.y)
				lowest.y = low.y;
			if (low.z < lowest.z)
				lowest.z = low.z;
		}
		for (DHParameterKinematics k : cat.getAllDHChains()) {
			for (int i = 0; i < k.getNumberOfLinks(); i++) {
				DHLink dhLink = k.getChain().getLinks().get(i);
				Affine a = (Affine) dhLink.getListener();
				TransformNR tmpl = TransformFactory.affineToNr(a);
				Transform t = TransformFactory.nrToCSG(tmpl);
				LinkConfiguration conf = k.getLinkConfiguration(i);
				for (CSG c : cadMan.getLinktoCadMap().get(conf)) {
					CSG moved = c.transformed(t);
					double z = moved.getMinZ();
					double y = moved.getMinY();
					double x = moved.getMinX();
					Vector3d low = new Vector3d(x, y, z);

					if (lowest == null)
						lowest = low;
					if (low.x < lowest.x)
						lowest.x = low.x;
					if (low.y < lowest.y)
						lowest.y = low.y;
					if (low.z < lowest.z)
						lowest.z = low.z;
				}
			}
		}
		return lowest;
	}

	public void clear() {
		// Cad generator
		cadScriptCache.clear();
		// clear the csgs from the list
		for (DHParameterKinematics key : DHtoCadMap.keySet()) {
			ArrayList<CSG> arrayList = DHtoCadMap.get(key);
			if (arrayList != null)
				arrayList.clear();
		}
		DHtoCadMap.clear();
		// celat csg from link conf list
		for (LinkConfiguration key : LinktoCadMap.keySet()) {
			ArrayList<CSG> arrayList = LinktoCadMap.get(key);
			if (arrayList != null)
				arrayList.clear();
		}
		LinktoCadMap.clear();
		for (MobileBase key : BasetoCadMap.keySet()) {
			ArrayList<CSG> arrayList = BasetoCadMap.get(key);
			if (arrayList != null)
				arrayList.clear();
		}
		BasetoCadMap.clear();
		if (allCad != null)
			allCad.clear();
		Vitamins.clear();
		for (MobileBaseCadManager m : slaves) {
			m.clear();
		}
		synchronized (vitaminCad) {
			vitaminCad.clear();
		}
		vitaminDisplay.clear();
	}

	private static class IMobileBaseUIlocal implements IMobileBaseUI {

		public ArrayList<CSG> list = new ArrayList<>();

		@Override
		public void highlightException(File fileEngineRunByName, Throwable ex) {
			// com.neuronrobotics.sdk.common.Log.error(new Exception("Caught here:"));
			com.neuronrobotics.sdk.common.Log.error(ex);;
		}

		@Override
		public void setAllCSG(Collection<CSG> toAdd, File source) {
			// Auto-generated method stub
			// Auto-generated method stub
			list.clear();
			list.addAll(toAdd);
		}

		@Override
		public void addCSG(Collection<CSG> toAdd, File source) {
			// Auto-generated method stub
			list.addAll(toAdd);

		}

		@Override
		public Set<CSG> getVisibleCSGs() {
			// Auto-generated method stub
			return new HashSet<CSG>(list);
		}

		@Override
		public void setSelectedCsg(Collection<CSG> selectedCsg) {
			// Auto-generated method stub

		}

		@Override
		public void setSelected(Affine rootListener) {
			// Auto-generated method stub

		}
	};

	public static void runLater(Runnable r) {
		if (r == null)
			throw new NullPointerException();
		toRun.add(r);
	}

	// This is the rendering event
	public void run() {
		// rendering = true;
		// String name = base.getScriptingName();
		if (renderWrangler == null) {
			renderWrangler = new Thread() {
				HashMap<DHParameterKinematics, double[]> jointPoses = new HashMap<>();
				HashMap<Affine, TransformNR> tmp = new HashMap<>();
				boolean rendering = false;
				boolean changed = false;

				IOnMobileBaseRenderChange l = new IOnMobileBaseRenderChange() {
					@Override
					public void onIOnMobileBaseRenderChange() {
						synchronized (jointPoses) {
							loadJointPose(base, jointPoses);
							changed = true;
						}

					}
				};
				IRegistrationListenerNR r = new IRegistrationListenerNR() {
					@Override
					public void onFiducialToGlobalUpdate(AbstractKinematicsNR source, TransformNR regestration) {
						l.onIOnMobileBaseRenderChange();
					}

					@Override
					public void onBaseToFiducialUpdate(AbstractKinematicsNR source, TransformNR regestration) {
						l.onIOnMobileBaseRenderChange();
					}
				};
				ILinkConfigurationChangeListener confL = new ILinkConfigurationChangeListener() {
					@Override
					public void event(LinkConfiguration newConf) {
						l.onIOnMobileBaseRenderChange();
					}

				};

				@Override
				public void run() {
					base.addIOnMobileBaseRenderChange(l);
					// base.addIHardwareSyncPulseReciver(() -> {
					// base.removeIOnMobileBaseRenderChange(l);
					// l.onIOnMobileBaseRenderChange();
					// });
					base.addRegistrationListener(r);
					for (DHParameterKinematics kin : base.getAllDHChains()) {
						kin.addRegistrationListener(r);
					}
					// render on any configuration change
					addConfL(base, confL);
					setName("MobileBaseCadManager Render Thread for " + base.getScriptingName());
					while (base.isAvailable()) {
						try {
							do {
								Thread.sleep(5);
								if (forceChage) {
									forceChage = false;
									l.onIOnMobileBaseRenderChange();
								}
							} while (rendering || changed == false);
						} catch (InterruptedException e) {
							getUi().highlightException(null, e);
							break;
						}
						try {
							// DecimalFormat df = new DecimalFormat("000.00");
							// for(DHParameterKinematics kin:jointPoses.keySet().stream()
							// .sorted((o1, o2) -> {
							// return o1.getScriptingName().compareTo(o2.getScriptingName());
							// })
							// .collect(Collectors.toList())) {
							// double[] joints = jointPoses.get(kin);
							// System.err.print("\n"+kin.getScriptingName()+" \t[ ");
							// for(int i=0;i<kin.getNumberOfLinks();i++) {
							// System.err.print(" "+df.format(joints[i])+"\t");
							//
							// }
							// System.err.print("]");
							// }
							// System.err.print("\n\n");
							rendering = true;

							HashMap<DHParameterKinematics, double[]> jointPosesTmp;
							synchronized (jointPoses) {
								jointPosesTmp = jointPoses;
								jointPoses = new HashMap<>();
							}
							changed = false;
							updateMobileBase(base, base.getFiducialToGlobalTransform(), tmp, jointPosesTmp);
							jointPosesTmp.clear();
							jointPosesTmp = null;

							Affine[] iterator = tmp.keySet().stream().toArray(size -> new Affine[size]);
							TransformNR[] vals = tmp.values().stream().toArray(size -> new TransformNR[size]);
							tmp.clear();
							if (iterator.length > 0) {
								BowlerKernel.runLater(() -> {
									try {
										for (int i = 0; i < iterator.length; i++) {
											Affine af = iterator[i];
											TransformFactory.nrToAffine(vals[i], af);
										}
									} catch (Throwable t) {
										com.neuronrobotics.sdk.common.Log.error(t);
									}
									rendering = false;
									fireIRenderSynchronizationEvent();
								});
								Thread.sleep(32);

							} else {
								rendering = false;
							}

							if (toRun.size() > 0) {
								ArrayList<Runnable> t = toRun;
								toRun = new ArrayList<Runnable>();
								Platform.runLater(() -> {
									try {
										for (int i = 0; i < t.size(); i++) {
											Runnable runnable = t.get(i);
											if (runnable != null)
												runnable.run();
										}
										t.clear();
									} catch (Throwable tr) {
										com.neuronrobotics.sdk.common.Log.error(tr);
									}
								});
								Thread.sleep(32);
							}
						} catch (Throwable t) {
							// rendering not available
							com.neuronrobotics.sdk.common.Log
									.error("Exception for render engine " + base.getScriptingName());
							com.neuronrobotics.sdk.common.Log.error(t);
							try {
								Thread.sleep(100);
							} catch (InterruptedException e) {
								break;
							}
						}

					}
					renderWrangler = null;
				}

				private void addConfL(MobileBase base, ILinkConfigurationChangeListener confL2) {
					if (base == null)
						return;
					for (DHParameterKinematics k : base.getAllDHChains()) {
						for (int i = 0; i < k.getNumberOfLinks(); i++) {
							k.getAbstractLink(i).addChangeListener(confL2);
							addConfL(k.getSlaveMobileBase(i), confL2);
						}
					}
				}

			};
			renderWrangler.start();
		}

	}

	private void loadJointPose(MobileBase base, HashMap<DHParameterKinematics, double[]> jointPoses) {
		for (DHParameterKinematics k : base.getAllDHChains()) {
			// ParallelGroup p = base.getParallelGroup(k);
			// if(p==null) {
			jointPoses.put(k, k.getCurrentJointSpaceVector());
			// }else
			// jointPoses.put(k, p.getCurrentJointSpaceVector(k));
			for (int i = 0; i < k.getNumberOfLinks(); i++) {
				MobileBase mb = k.getSlaveMobileBase(i);
				if (mb != null) {
					loadJointPose(mb, jointPoses);
				}
			}
		}
	}

	private void updateMobileBase(MobileBase b, TransformNR baseLoc, HashMap<Affine, TransformNR> map2,
			HashMap<DHParameterKinematics, double[]> jointPoses) {
		TransformNR back = updateBase(b, baseLoc, map2);
		for (DHParameterKinematics k : b.getAllDHChains()) {
			updateLimb(k, back, map2, jointPoses);
		}

	}

	private void updateLimb(DHParameterKinematics k, TransformNR baseLoc, HashMap<Affine, TransformNR> map2,
			HashMap<DHParameterKinematics, double[]> jointPoses) {
		TransformNR worldFromLimb = baseLoc.times(k.getRobotToFiducialTransform());
		ArrayList<TransformNR> ll = k.getChain().getChainInFrame(jointPoses.get(k), worldFromLimb);

		for (int i = 0; i < ll.size(); i++) {
			int index = i;
			Affine a;
			DHLink dhLink = k.getChain().getLinks().get(index);
			if (dhLink.getListener() == null) {
				dhLink.setListener(new Affine());
			}
			try {
				a = (Affine) dhLink.getListener();
			} catch (java.lang.ClassCastException ex) {
				a = new Affine();
				dhLink.setListener(a);
			}
			AbstractLink abstractLink = k.getAbstractLink(i);
			if (abstractLink.getGlobalPositionListener() == null) {
				abstractLink.setGlobalPositionListener(a);
			}

			Affine af = a;
			TransformNR nr = ll.get(index);
			if (nr != null && af != null)
				map2.put(af, nr);
			MobileBase slv = k.getSlaveMobileBase(i);
			if (slv != null) {
				// slv.setRootListener(af);
				updateMobileBase(slv, nr, map2, jointPoses);
			}
		}
	}

	private TransformNR updateBase(MobileBase base, TransformNR baseLoc, HashMap<Affine, TransformNR> map2) {
		if (base == null)
			return null;
		TransformNR forwardOffset = baseLoc.times(base.getRobotToFiducialTransform());
		synchronized (base) {
			if (base.getRootListener() == null)
				base.setRootListener(new Affine());
			map2.put((Affine) base.getRootListener(), forwardOffset);
		}
		for (DHParameterKinematics k : base.getAllDHChains()) {
			if (k.getRootListener() == null) {
				k.setRootListener(new Affine());
			}
			TransformNR fo = forwardOffset.times(k.getRobotToFiducialTransform());
			if (fo != null)
				map2.put((Affine) k.getRootListener(), fo);
		}
		return forwardOffset;
	}

	protected MobileBaseCadManager(CSGDatabaseInstance csgDatabaseInstance, MobileBase base, IMobileBaseUI myUI) {
		this.base = base;
		this.db = csgDatabaseInstance;
		this.setUi(myUI);
		setMobileBase(csgDatabaseInstance, base);
	}

	private Object scriptFromFileInfo(CSGDatabaseInstance db, String name, String[] args, Runnable runner)
			throws Throwable {
		String key = args[0] + ":" + args[1];
		try {
			File f = ScriptingEngine.fileFromGit(args[0], args[1]);
			if (cadScriptCache.get(key) == null) {
				build(db, key, f);
				// Timeline-managed CAD invalidates and reloads scripts during its own replay
				if (!getAutoRegen())
					return cadScriptCache.get(key);
				FileChangeWatcher watcher = FileChangeWatcher.watch(f);
				Exception ex = new Exception("CAD script declared here and regenerated");
				IFileChangeListener l = new IFileChangeListener() {

					@Override
					public void onFileChange(File fileThatChanged, WatchEvent event) {
						if (cadGenerating || !getAutoRegen())
							return;
						try {
							com.neuronrobotics.sdk.common.Log.error("Clearing the compiled CAD script for " + key);
							cadScriptCache.remove(key);
							try {
								build(db, key, f);
							} catch (Throwable e) {
								// Auto-generated catch block
								com.neuronrobotics.sdk.common.Log.error(e);
							}
							// com.neuronrobotics.sdk.common.Log.error(ex);;
							runner.run();
						} catch (Exception e) {
							getUi().highlightException(f, e);
						}
					}

					@Override
					public void onFileDelete(File fileThatIsDeleted) {
						cadScriptCache.remove(key);
					}
				};
				watcher.addIFileChangeListener(l);
				base.addConnectionEventListener(new IDeviceConnectionEventListener() {

					@Override
					public void onDisconnect(BowlerAbstractDevice source) {
						watcher.removeIFileChangeListener(l);
					}

					@Override
					public void onConnect(BowlerAbstractDevice source) {
						// Auto-generated method stub

					}
				});
			}
			return cadScriptCache.get(key);
		} catch (GitAPIException | IOException e) {
			// Auto-generated catch block
			com.neuronrobotics.sdk.common.Log.error(e);
		}
		throw new RuntimeException("File Missing!");

	}

	private void build(CSGDatabaseInstance db, String key, File f) throws Throwable {
		try {
			com.neuronrobotics.sdk.common.Log
					.error("Building the compiled CAD script for " + key + " " + base + " " + base.getScriptingName());
			cadScriptCache.put(key, ScriptingEngine.inlineFileScriptRun(db, f, null));
		} catch (Throwable e) {
			getUi().highlightException(f, e);
			throw e;
		}
	}

	private void closeScriptFromFileInfo(String[] args) {
		String key = args[0] + ":" + args[1];
		cadScriptCache.remove(key);
		try {
			File f = ScriptingEngine.fileFromGit(args[0], args[1]);
			FileChangeWatcher.close(f);

		} catch (InvalidRemoteException e) {
			// Auto-generated catch block
			com.neuronrobotics.sdk.common.Log.error(e);
		} catch (TransportException e) {
			// Auto-generated catch block
			com.neuronrobotics.sdk.common.Log.error(e);
		} catch (GitAPIException e) {
			// Auto-generated catch block
			com.neuronrobotics.sdk.common.Log.error(e);
		} catch (IOException e) {
			// Auto-generated catch block
			com.neuronrobotics.sdk.common.Log.error(e);
		}

	}

	protected IgenerateBody getIgenerateBody(CSGDatabaseInstance csgDatabaseInstance, MobileBase b) throws Throwable {
		if (isConfigMode())
			return getConfigurationDisplay(csgDatabaseInstance);
		Object cadForBodyEngine = scriptFromFileInfo(getDb(), b.getScriptingName(), b.getGitCadEngine(), () -> {
			run();
			generateCad(csgDatabaseInstance);
		});
		if (IgenerateBody.class.isInstance(cadForBodyEngine)) {
			return (IgenerateBody) cadForBodyEngine;
		}
		return null;
	}

	protected IgenerateCad getIgenerateCad(CSGDatabaseInstance csgDatabaseInstance, DHParameterKinematics dh)
			throws Throwable {
		if (isConfigMode())
			return getConfigurationDisplay(csgDatabaseInstance);
		Object cadForBodyEngine = scriptFromFileInfo(getDb(), dh.getScriptingName(), dh.getGitCadEngine(), () -> {
			run();
			generateCad(csgDatabaseInstance);
		});
		if (IgenerateCad.class.isInstance(cadForBodyEngine)) {
			return (IgenerateCad) cadForBodyEngine;
		}
		return null;
	}

	public IgenerateBed getIgenerateBed() throws Throwable {
		Object cadForBodyEngine = scriptFromFileInfo(getDb(), base.getScriptingName(), base.getGitCadEngine(), () -> {
			run();
		});
		if (IgenerateBed.class.isInstance(cadForBodyEngine)) {
			return (IgenerateBed) cadForBodyEngine;
		}
		return null;
	}

	protected ICadGenerator getConfigurationDisplay(CSGDatabaseInstance csgDatabaseInstance) throws Throwable {
		if (cadEngineConfiguration == null) {

			Object cadForBodyEngine = scriptFromFileInfo(getDb(), "ConfigDisplay", configDisplayData, () -> {
				cadEngineConfiguration = null;
				try {
					getConfigurationDisplay(csgDatabaseInstance);
				} catch (Throwable e) {
					// Auto-generated catch block
					com.neuronrobotics.sdk.common.Log.error(e);
				}
				MobileBaseCadManager mobileBaseCadManager = null;
				try {
					for (MobileBase manager : cadmap.keySet()) {
						mobileBaseCadManager = cadmap.get(manager);
						if (mobileBaseCadManager.autoRegen)
							if (mobileBaseCadManager.isConfigMode())
								mobileBaseCadManager.generateCad(csgDatabaseInstance);
					}
				} catch (Exception e) {
					if (mobileBaseCadManager != null)
						mobileBaseCadManager.getUi().highlightException(null, e);
				}

			});
			if (ICadGenerator.class.isInstance(cadForBodyEngine))
				cadEngineConfiguration = displayOnlyGenerator((ICadGenerator) cadForBodyEngine);
		}
		return cadEngineConfiguration;
	}

	private CSGDatabaseInstance getDb() {
		return db;
	}

	public ArrayList<CSG> generateBody(CSGDatabaseInstance csgDatabaseInstance) {
		return generateBody(csgDatabaseInstance, getMobileBase(), true);
	}

	public ArrayList<CSG> generateBody(CSGDatabaseInstance csgDatabaseInstance, MobileBase base, boolean clear) {
		if (!base.isAvailable())
			throw new RuntimeException("Device " + base.getScriptingName() + " is not connected, can not generate cad");

		setProgress(0);
		if (clear)
			allCad.clear();
		ArrayList<CSG> bodyParts = BasetoCadMap.computeIfAbsent(base, key -> new ArrayList<>());
		if (!showingStl) {
			allCad.removeAll(bodyParts);
			bodyParts.clear();
			try {
				if (!bail) {
					ArrayList<CSG> generated = null;
					try {
						IgenerateBody generator = getIgenerateBody(csgDatabaseInstance, base);
						if (generator != null)
							generated = generator.generateBody(base);
					} catch (Throwable error) {
						getUi().highlightException(null, error);
					}
					if (generated == null || generated.isEmpty())
						generated = markDisplayOnly(getConfigurationDisplay(csgDatabaseInstance).generateBody(base));
					if (generated != null && base.isAvailable())
						for (CSG part : generated)
							addUnique(bodyParts, part);
				}
			} catch (Throwable error) {
				getUi().highlightException(getCadScriptFromMobileBase(base), error);
			}
		}
		getFiducial(csgDatabaseInstance, base);
		for (CSG part : bodyParts)
			addUnique(allCad, part);
		setProgress(0.35);
		if (clear)
			getUi().setAllCSG(bodyParts, getCadScriptFromMobileBase(base));
		else
			getUi().addCSG(bodyParts, getCadScriptFromMobileBase(base));

		setProgress(0.4);
		for (DHParameterKinematics limb : base.getAllDHChains()) {
			ArrayList<CSG> limbParts = DHtoCadMap.computeIfAbsent(limb, key -> new ArrayList<>());
			if (!showingStl && base.isAvailable()) {
				limbParts = generateLimbCad(csgDatabaseInstance, limb);
			}
			for (CSG part : limbParts) {
				addUnique(allCad, part);
				getUi().addCsg(part, getCadScriptFromLimnb(limb));
			}
			if (showingStl)
				for (int i = 0; i < limb.getNumberOfLinks(); i++) {
					MobileBase follower = limb.getDhLink(i).getSlaveMobileBase();
					if (follower != null)
						generateBody(csgDatabaseInstance, follower, false);
				}
		}
		ArrayList<CSG> result = new ArrayList<>();
		collectBodyTree(base, result, true);
		for (MobileBaseCadManager follower : slaves)
			for (CSG part : follower.generateBody(csgDatabaseInstance, follower.base, true)) {
				addUnique(allCad, part);
				addUnique(result, part);
			}
		if (clear)
			showingStl = false;
		return result;
	}

	private void collectBodyTree(MobileBase body, ArrayList<CSG> result, boolean includeFiducials) {
		for (CSG part : BasetoCadMap.getOrDefault(body, new ArrayList<>())) {
			if (!includeFiducials && part == fiducials.get(body))
				continue;
			addUnique(result, part);
			addUnique(allCad, part);
		}
		for (DHParameterKinematics limb : body.getAllDHChains()) {
			for (CSG part : DHtoCadMap.getOrDefault(limb, new ArrayList<>())) {
				addUnique(result, part);
				addUnique(allCad, part);
			}
			for (int i = 0; i < limb.getNumberOfLinks(); i++) {
				MobileBase follower = limb.getDhLink(i).getSlaveMobileBase();
				if (follower != null)
					collectBodyTree(follower, result, includeFiducials);
			}
		}
	}

	public File getCadScriptFromLimnb(DHParameterKinematics l) {
		try {
			return ScriptingEngine.fileFromGit(l.getGitCadEngine()[0], l.getGitCadEngine()[1]);
		} catch (Exception e) {
			// Auto-generated catch block
			com.neuronrobotics.sdk.common.Log.error(e);
		}
		return null;
	}

	public File getCadScriptFromMobileBase(MobileBase device) {
		try {
			return ScriptingEngine.fileFromGit(device.getGitCadEngine()[0], device.getGitCadEngine()[1]);
		} catch (Exception e) {
			// Auto-generated catch block
			com.neuronrobotics.sdk.common.Log.error(e);
		}
		return null;
	}

	private void set(MobileBase base, int limb, int link) {
		ArrayList<DHParameterKinematics> limbs = base.getAllDHChains();
		int numLimbs = limbs.size();
		if (limb >= numLimbs) {
			limb = numLimbs - 1;
		}
		DHParameterKinematics dh = limbs.get(limb);
		double partsTotal = numLimbs * dh.getNumberOfLinks();
		double progress = ((double) ((limb * dh.getNumberOfLinks()) + link)) / partsTotal;
		// com.neuronrobotics.sdk.common.Log.error("Cad progress " + progress + " limb "
		// + limb + " link " +
		// link + " total parts " + partsTotal);
		setProgress(0.333 + (2 * (progress / 3)));
	}

	public LinkConfiguration getLinkConfiguration(CSG cad) {
		LinkConfiguration conf = null;
		for (LinkConfiguration c : LinktoCadMap.keySet()) {
			for (CSG cadTest : LinktoCadMap.get(c)) {
				if (cadTest == cad) {
					conf = c;
				}
			}
		}
		return conf;
	}

	public ArrayList<File> generateStls(MobileBase base, File baseDirForFiles, boolean kinematic) throws Exception {
		File dir = new File(baseDirForFiles.getAbsolutePath() + "/" + base.getScriptingName());
		if (!dir.exists())
			dir.mkdirs();
		IgenerateBed bed = null;
		String baseURL = base.getGitSelfSource()[0];
		File baseWorkspaceFile = ScriptingEngine.getRepositoryCloneDirectory(baseURL);
		bed = getPrintBed(dir, bed, baseWorkspaceFile);
		if (bed == null || kinematic) {
			return _generateStls(base, dir, kinematic);
		}

		com.neuronrobotics.sdk.common.Log.error("Found arrangeBed API in CAD engine");
		List<CSG> totalAssembly = bed.arrangeBed(base);
		getUi().setAllCSG(totalAssembly, getCadScriptFromMobileBase(base));

		return new CadFileExporter(getUi()).generateManufacturingParts(totalAssembly, dir);
	}

	public IgenerateBed getPrintBed(File baseDirForFiles, IgenerateBed bed, File baseWorkspaceFile) throws IOException {
		File bomCSV = new File(baseWorkspaceFile.getAbsolutePath() + "/" + VitaminBomManager.getManufacturingBomCsv());
		if (bomCSV.exists()) {

			File file = new File(baseDirForFiles.getAbsolutePath() + "/bom.csv");
			if (file.exists())
				file.delete();
			Files.copy(bomCSV.toPath(), file.toPath());
		}
		File bom = new File(baseWorkspaceFile.getAbsolutePath() + "/" + VitaminBomManager.getManufacturingBomJson());
		if (bom.exists()) {
			File file = new File(baseDirForFiles.getAbsolutePath() + "/bom.json");
			if (file.exists())
				file.delete();
			Files.copy(bom.toPath(), file.toPath());
		}
		try {
			bed = getIgenerateBed();
		} catch (Throwable T) {
			throw new RuntimeException(T.getMessage());
		}
		if (bed == null) {
			File printArrangment = new File(baseWorkspaceFile.getAbsolutePath() + "/" + PrintBedManager.file);
			if (printArrangment.exists()) {
				bed = new UserManagedPrintBed(printArrangment, this);
			}
		}
		return bed;
	}

	public ArrayList<File> _generateStls(MobileBase base, File baseDirForFiles, boolean kinematic) throws IOException {
		ArrayList<File> allCadStl = new ArrayList<>();
		ArrayList<DHParameterKinematics> limbs = base.getAllDHChains();
		double numLimbs = limbs.size();
		int i;
		// Start by generating the legs using the DH link based generator
		ArrayList<CSG> totalAssembly = new ArrayList<>();
		double offset = 0;
		for (i = 0; i < limbs.size(); i += 1) {

			double progress = (1.0 - ((numLimbs - i) / numLimbs)) / 2;
			setProgress(progress);

			DHParameterKinematics l = limbs.get(i);
			ArrayList<CSG> parts = getDHtoCadMap().get(l);
			for (int j = 0; j < parts.size(); j++) {
				CSG csg = parts.get(j);
				String name = csg.getName();
				try {
					CSG tmp;
					if (!kinematic)
						csg = csg.prepForManufacturing();
					if (csg != null) {
						if (!kinematic) {
							tmp = csg.toXMax().toYMax();
						} else {
							tmp = csg;
						}
						if (totalAssembly.size() > 0 && !kinematic)
							totalAssembly.add(tmp.movey(.5 + totalAssembly.get(totalAssembly.size() - 1).getMaxY()
									+ Math.abs(csg.getMinY())));
						else
							totalAssembly.add(tmp);
						LinkConfiguration conf = null;
						try {
							conf = getLinkConfiguration(parts.get(j));
						} catch (Throwable t) {
							Log.error(t);
						}
						if (conf != null) {
							String linkNum = conf.getLinkIndex() + "_Link_";

							File dir = new File(baseDirForFiles.getAbsolutePath() + "/" + base.getScriptingName() + "/"
									+ l.getScriptingName());
							if (!dir.exists())
								dir.mkdirs();

							File stl = new File(dir.getAbsolutePath() + "/" + linkNum + name + "_limb_" + i + "_Part_"
									+ j + ".stl");
							com.neuronrobotics.sdk.common.Log
									.error("Writing STL for " + name + " to " + stl.getAbsolutePath());
							boolean manifold = CSG.isPreventNonManifoldTriangles();
							// CSG.setPreventNonManifoldTriangles(false);
							tmp.toStl(Paths.get(stl.getAbsolutePath()));
							CSG.setPreventNonManifoldTriangles(manifold);
							allCadStl.add(stl);
							// totalAssembly.add(tmp);
							getUi().setAllCSG(totalAssembly, getCadScriptFromMobileBase(base));
							set(base, i, j);
						} else {
							//							com.neuronrobotics.sdk.common.Log
							//									.error("ERROR " + parts.get(j).getName() + " has no link associated ");
						}
					}
				} catch (Exception ex) {
					getUi().highlightException(getCadScriptFromMobileBase(base), ex);
				}
				// legAssembly.setManufactuing(new PrepForManufacturing() {
				// public CSG prep(CSG arg0) {
				// return null;
				// }
				// });
			}
			// offset =
			// -2-((legAssembly.get(legAssembly.size()-1).getMaxX()+legAssembly.get(legAssembly.size()-1).getMinX())*i);
			// legAssembly=legAssembly.movex(offset);

		}

		int link = 0;
		ArrayList<CSG> arrayList = new ArrayList<CSG>(getBasetoCadMap().get(base));
		for (int j = 0; j < arrayList.size(); j++) {
			CSG csg = arrayList.get(j);
			String name = csg.getName();
			try {
				if (!kinematic)
					csg = csg.prepForManufacturing();
				if (csg != null) {
					if (!kinematic) {
						csg = csg.toYMin().movex(-2 - csg.getMaxX() + offset);
					}
					File dir = new File(baseDirForFiles.getAbsolutePath() + "/" + base.getScriptingName() + "/");
					if (!dir.exists())
						dir.mkdirs();
					File stl = new File(dir.getAbsolutePath() + "/" + name + "_Body_part_" + link + ".stl");
					csg.toStl(Paths.get(stl.getAbsolutePath()));
					allCadStl.add(stl);
					totalAssembly.add(csg);
					getUi().setAllCSG(totalAssembly, getCadScriptFromMobileBase(base));
					link++;
				}
			} catch (Exception ex) {
				getUi().highlightException(getCadScriptFromMobileBase(base), ex);
			}
		}
		// ui.setCsg(BasetoCadMap.get(base),getCadScript());
		// for(CSG c: DHtoCadMap.get(base.getAllDHChains().get(0))){
		// ui.addCsg(c,getCadScript());
		// }
		showingStl = true;
		setProgress(1);
		return allCadStl;
	}

	public MobileBase getMobileBase() {
		return base;
	}

	public void setMobileBase(CSGDatabaseInstance csgDatabaseInstance, MobileBase b) {
		if (csgDatabaseInstance == null)
			throw new RuntimeException("DB can not be null");
		for (MobileBase mb : cadmap.keySet()) {
			if (mb == b)
				throw new RuntimeException("Can not duplicat mobile base");
			for (DHParameterKinematics dh : mb.getAllDHChains()) {
				for (int i = 0; i < dh.getNumberOfLinks(); i++) {
					if (dh.getSlaveMobileBase(i) == b)
						throw new RuntimeException("Can not duplicat mobile base!!");
				}
			}
		}
		this.base = b;
		db = csgDatabaseInstance;
		cadmap.put(base, this);
		MobileBaseLoader.get(db, base);// load the dependant scripts
		base.updatePositions();
		base.setRenderWrangler(this);
		for (DHParameterKinematics k : base.getAllDHChains()) {
			k.setRenderWrangler(this);
		}
		base.setConfigurationUpdate(() -> {
			generateCad(csgDatabaseInstance);
		});
		run();
		// new Exception("Adding the mysteryListener
		// "+b.getScriptingName()).printStackTrace();

		base.addConnectionEventListener(new IDeviceConnectionEventListener() {

			@Override
			public void onDisconnect(BowlerAbstractDevice arg0) {
				if (arg0 != base) {
					com.neuronrobotics.sdk.common.Log.error(
							new Exception("This listener called from the wrong device!! " + arg0.getScriptingName()));
					return;
				}
				base.setRenderWrangler(null);
				for (DHParameterKinematics k : base.getAllDHChains()) {
					k.setRenderWrangler(null);
				}
				bail = true;
				clear();
				cadmap.remove(base);
				slaves.clear();
				master = null;
			}

			@Override
			public void onConnect(BowlerAbstractDevice arg0) {
				// Auto-generated method stub

			}
		});
	}

	/**
	 * This function iterates through the links generating them
	 *
	 * @param dh
	 * @return
	 */
	public ArrayList<CSG> generateCad(CSGDatabaseInstance csgDatabaseInstance, DHParameterKinematics dh) {
		ArrayList<CSG> result = new ArrayList<>(generateLimbCad(csgDatabaseInstance, dh));
		for (int i = 0; i < dh.getNumberOfLinks(); i++) {
			MobileBase follower = dh.getDhLink(i).getSlaveMobileBase();
			if (follower != null)
				collectBodyTree(follower, result, false);
		}
		return result;
	}

	private ArrayList<CSG> generateLimbCad(CSGDatabaseInstance csgDatabaseInstance, DHParameterKinematics dh) {
		ArrayList<CSG> previous = DHtoCadMap.get(dh);
		if (previous != null)
			allCad.removeAll(previous);
		ArrayList<CSG> dhLinks = new ArrayList<>();

		try {
			IgenerateCad generatorToUse = getConfigurationDisplay(csgDatabaseInstance);
			Object object = getIgenerateCad(csgDatabaseInstance, dh);
			if (object != null && !isConfigMode()) {
				if (IgenerateCad.class.isInstance(object))
					generatorToUse = (IgenerateCad) object;
			}
			int j = 0;
			for (DHParameterKinematics dhtest : getMobileBase().getAllDHChains()) {
				if (dhtest == dh)
					break;
				j++;
			}
			for (int i = 0; i < dh.getNumberOfLinks(); i++) {
				set(base, (int) j, (int) i);

				if (!bail) {
					ArrayList<CSG> newcad = null;
					try {
						newcad = generatorToUse.generateCad(dh, i);
					} catch (Throwable t) {
						if (isConfigMode()) {
							Log.error("Failed on script " + configDisplayData[0] + ":" + configDisplayData[1]);
						} else
							Log.error("Failed on script " + dh.getGitCadEngine()[0] + ":" + dh.getGitCadEngine()[1]);
						Log.error(t);
						getUi().highlightException(getCadScriptFromLimnb(dh), t);
					}
					if (newcad == null) {
						newcad = new ArrayList<CSG>();
					}
					if (newcad.size() == 0) {
						newcad = markDisplayOnly(getConfigurationDisplay(csgDatabaseInstance).generateCad(dh, i));
					}
					getUi().addCSG(newcad, getCadScriptFromLimnb(dh));
					LinkConfiguration configuration = dh.getLinkConfiguration(i);
					if (getLinktoCadMap().get(configuration) == null) {
						getLinktoCadMap().put(configuration, new ArrayList<>());
					} else
						getLinktoCadMap().get(configuration).clear();
					for (CSG c : newcad) {
						dhLinks.add(c);
						getLinktoCadMap().get(configuration).add(c);// add to
																	// the
																	// regestration
																	// storage
					}
					AbstractLink link = dh.getFactory().getLink(configuration);
					link.addLinkListener(new ILinkListener() {

						@Override
						public void onLinkPositionUpdate(AbstractLink arg0, double arg1) {
							// Auto-generated method stub

						}

						@Override
						public void onLinkLimit(AbstractLink arg0, PIDLimitEvent arg1) {
							if (getAutoRegen())
								selectCsgByLimb(base, dh);

						}
					});
					DHLink dhl = dh.getDhLink(i);
					if (dhl.getSlaveMobileBase() != null) {
						generateBody(csgDatabaseInstance, dhl.getSlaveMobileBase(), false);
					}
					// ArrayList<CSG> generateBody(MobileBase base)
				}
			}

		} catch (Throwable e) {
			com.neuronrobotics.sdk.common.Log.error(e);
			getUi().highlightException(getCadScriptFromLimnb(dh), e);
		}
		DHtoCadMap.put(dh, dhLinks);
		for (CSG part : dhLinks)
			addUnique(allCad, part);
		return dhLinks;
	}

	public void selectCsgByMobileBase(MobileBase base) {
		try {

			ArrayList<CSG> csg = MobileBaseCadManager.get(db, base).getBasetoCadMap().get(base);
			getUi().setSelectedCsg(csg);
		} catch (Exception ex) {
			// getUi().highlightException(null, ex);
			com.neuronrobotics.sdk.common.Log.error("Base not loaded yet");
		}

	}

	public void selectCsgByLimb(MobileBase base, DHParameterKinematics limb) {
		try {

			// ArrayList<CSG> limCad =
			// MobileBaseCadManager.get(base).getDHtoCadMap().get(limb);
			// getUi().setSelectedCsg(limCad);
			getUi().setSelected((Affine) limb.getRootListener());
		} catch (Exception ex) {
			// getUi().highlightException(null, ex);
			com.neuronrobotics.sdk.common.Log.error("Limb not loaded yet");
		}
	}

	public void selectCsgByLink(MobileBase base, LinkConfiguration limb) {
		try {

			ArrayList<CSG> limCad = MobileBaseCadManager.get(db, base).getLinktoCadMap().get(limb);
			getUi().setSelectedCsg(limCad);
		} catch (Exception ex) {
			com.neuronrobotics.sdk.common.Log.error("Limb not loaded yet");
		}
	}

	public void generateCad(CSGDatabaseInstance csgDatabaseInstance) {
		generateCadWithEnd(csgDatabaseInstance, (Runnable) null);
	}

	public void generateCadWithEnd(CSGDatabaseInstance csgDatabaseInstance, Runnable done) {
		if (cadGenerating || !getAutoRegen())
			return;
		cadGenerating = true;
		// new RuntimeException().printStackTrace();
		// new Exception().printStackTrace();
		new Thread() {
			@Override
			public void run() {
				// Thread.currentThread().setUncaughtExceptionHandler(new
				// IssueReportingExceptionHandler());

				System.out.print("\r\nGenerating CAD...\r\n");
				setName("MobileBaseCadManager Generating cad Thread ");
				// new Exception().printStackTrace();
				if (master != null) {
					for (int i = 0; i < allCad.size(); i++)
						master.allCad.remove(allCad.get(i));
				}
				MobileBase device = base;
				MobileBaseCadManager.get(db, base).clear();

				try {
					setAllCad(generateBody(csgDatabaseInstance, device, true));
				} catch (Exception e) {

					getUi().highlightException(getCadScriptFromMobileBase(device), e);
				}

				if (master != null) {
					for (int i = 0; i < allCad.size(); i++)
						master.allCad.add(allCad.get(i));
					getUi().setCsg(master, getCadScriptFromMobileBase(device));
				} else
					getUi().setCsg(MobileBaseCadManager.get(db, base), getCadScriptFromMobileBase(device));
				cadGenerating = false;
				System.out.print("\r\nDone Generating CAD! num parts: " + allCad.size() + "\r\n");
				try {
					Thread.sleep(100);
				} catch (InterruptedException e) {
					// Auto-generated catch block
					com.neuronrobotics.sdk.common.Log.error(e);
				}
				setProgress(1);
				if (done != null) {
					try {
						done.run();
					} catch (Throwable t) {
						com.neuronrobotics.sdk.common.Log.error(t);
					}
				}
				System.gc();
			}
		}.start();
	}

	private void setProgress(double val) {
		if (cadGenerating == false) {
			val = 1;
		}
		getProcesIndictor().set(val);
	}

	public void onTabClosing() {

	}

	public void setGitCadEngine(String gitsId, String file, DHParameterKinematics dh)
			throws InvalidRemoteException, TransportException, GitAPIException, IOException {
		closeScriptFromFileInfo(dh.getGitCadEngine());
		dh.setGitCadEngine(new String[]{gitsId, file});
	}

	public void setGitCadEngine(String gitsId, String file, MobileBase device)
			throws InvalidRemoteException, TransportException, GitAPIException, IOException {
		closeScriptFromFileInfo(device.getGitCadEngine());
		device.setGitCadEngine(new String[]{gitsId, file});
	}

	public ArrayList<CSG> getAllCad() {
		return allCad;
	}

	public void setAllCad(ArrayList<CSG> allCad) {
		// for (CSG part : allCad)
		// for (String p : part.getParameters()) {
		// CSGDatabase.addParameterListener(p, (arg0, arg1) -> {
		// // generateCad(); //TODO Undo this after debugging
		// });
		// }

		if (this.allCad != null && this.allCad != allCad)
			this.allCad.clear();
		this.allCad = allCad;
	}

	public static boolean exists(MobileBase device) {
		return cadmap.get(device) != null;
	}

	/** Returns an existing manager, including a follower's owning manager; never loads scripts or CAD. */
	public static Optional<MobileBaseCadManager> getExisting(MobileBase device) {
		MobileBaseCadManager manager = cadmap.get(device);
		if (manager != null)
			return Optional.of(manager);
		for (MobileBase base : cadmap.keySet()) {
			for (DHParameterKinematics chain : base.getAllDHChains()) {
				for (int i = 0; i < chain.getNumberOfLinks(); i++) {
					if (chain.getDhLink(i).getSlaveMobileBase() == device)
						return Optional.of(cadmap.get(base));
				}
			}
		}
		return Optional.empty();
	}

	public static MobileBaseCadManager get(CSGDatabaseInstance csgDatabaseInstance, MobileBase device,
			IMobileBaseUI ui) {
		if (!exists(device)) {
			// new RuntimeException("No Mobile Base Cad Manager UI
			// specified").printStackTrace();
			MobileBaseCadManager mbcm = new MobileBaseCadManager(csgDatabaseInstance, device, ui);

		}
		MobileBaseCadManager mobileBaseCadManager = cadmap.get(device);
		if (!IMobileBaseUIlocal.class.isInstance(ui) && IMobileBaseUIlocal.class
				.isInstance(((ReportingMobileBaseUI) mobileBaseCadManager.getUi()).delegate()))
			mobileBaseCadManager.setUi(ui);

		return mobileBaseCadManager;
	}

	public static MobileBaseCadManager get(CSGDatabaseInstance db, MobileBase device) {
		if (db == null)
			throw new RuntimeException("Db can not be null");
		Optional<MobileBaseCadManager> existing = getExisting(device);
		if (existing.isPresent())
			return existing.get();
		IMobileBaseUIlocal ui2 = new IMobileBaseUIlocal();
		device.addConnectionEventListener(new IDeviceConnectionEventListener() {

			@Override
			public void onDisconnect(BowlerAbstractDevice source) {
				// Auto-generated method stub
				ui2.list.clear();

			}

			@Override
			public void onConnect(BowlerAbstractDevice source) {
				// Auto-generated method stub

			}
		});

		return get(db, device, ui2);
	}

	public static HashMap<LinkConfiguration, ArrayList<CSG>> getSimplecad(CSGDatabaseInstance db, MobileBase device) {
		return get(db, device).LinktoCadMap;
	}

	private ArrayList<CSG> localGetBaseCad(MobileBase device) {

		return BasetoCadMap.get(device);
	}

	public static ArrayList<CSG> getBaseCad(CSGDatabaseInstance db, MobileBase device) {
		return get(db, device).localGetBaseCad(device);
	}

	public DoubleProperty getProcesIndictor() {
		return pi;
	}

	public void setProcesIndictor(DoubleProperty pi) {
		this.pi = pi;
	}

	public HashMap<MobileBase, ArrayList<CSG>> getBasetoCadMap() {
		return BasetoCadMap;
	}

	public void setBasetoCadMap(HashMap<MobileBase, ArrayList<CSG>> basetoCadMap) {
		BasetoCadMap = basetoCadMap;
	}

	public HashMap<DHParameterKinematics, ArrayList<CSG>> getDHtoCadMap() {
		return DHtoCadMap;
	}

	public void setDHtoCadMap(HashMap<DHParameterKinematics, ArrayList<CSG>> dHtoCadMap) {
		DHtoCadMap = dHtoCadMap;
	}

	public HashMap<LinkConfiguration, ArrayList<CSG>> getLinktoCadMap() {
		return LinktoCadMap;
	}

	public void setLinktoCadMap(HashMap<LinkConfiguration, ArrayList<CSG>> linktoCadMap) {
		LinktoCadMap = linktoCadMap;
	}

	public boolean getAutoRegen() {
		return autoRegen;
	}

	public void setAutoRegen(boolean autoRegen) {
		this.autoRegen = autoRegen;
		for (MobileBaseCadManager m : slaves) {
			m.setAutoRegen(autoRegen);
		}
	}

	public IMobileBaseUI getUi() {
		return ui;
	}

	public void setUi(IMobileBaseUI ui) {
		this.ui = new ReportingMobileBaseUI(
				ui instanceof ReportingMobileBaseUI ? ((ReportingMobileBaseUI) ui).delegate() : ui, () -> db);
	}

	public void setConfigurationViewerMode(boolean b) {
		if (configMode == b)
			return;
		com.neuronrobotics.sdk.common.Log.debug("Setting config mode " + b);
		setConfigMode(b);
		for (MobileBaseCadManager m : slaves) {
			m.setConfigurationViewerMode(b);
		}
	}

	public void invalidateModelCache() {
		// Auto-generated method stub

	}

	/**
	 * @return the configMode
	 */
	public boolean isConfigMode() {
		return configMode;
	}

	/**
	 * @param configMode the configMode to set
	 */
	public void setConfigMode(boolean configMode) {
		this.configMode = configMode;
	}

	public boolean isCADstarted() {
		// Auto-generated method stub
		return cadGenerating;
	}

	public static MobileBaseCadManager get(CSGDatabaseInstance db, IVitaminHolder holder) {
		if (MobileBase.class.isInstance(holder))
			return get(db, (MobileBase) holder);
		return searchForCadManager(holder);
	}

	public static MobileBaseCadManager searchForCadManager(IVitaminHolder holder) {
		Set<MobileBase> keySet = cadmap.keySet();
		for (MobileBase b : keySet) {
			MobileBaseCadManager m = checkforBase(holder, b);
			if (m != null)
				return m;
		}
		return null;
	}

	private static MobileBaseCadManager checkforBase(IVitaminHolder holder, MobileBase b) {
		if (b == holder)
			return cadmap.get(b);
		for (DHParameterKinematics k : b.getAllDHChains()) {
			for (int i = 0; i < k.getNumberOfLinks(); i++) {
				AbstractLink abstractLink = k.getAbstractLink(i);
				if (abstractLink == holder || k.getLinkConfiguration(i) == holder) {
					return searchForCadManager(b);
				}
				MobileBase follower = k.getFollowerMobileBase(abstractLink);
				if (follower != null) {
					MobileBaseCadManager m = checkforBase(holder, follower);
					if (m != null)
						return m;
				}
			}
		}
		return null;
	}

	public static CSGDatabaseInstance getCSGDatabase(MobileBase base) {
		try {
			File f = ScriptingEngine.fileFromGit(base.getGitSelfSource());
			File dir = f.getParentFile();
			File db = new File(dir.getAbsolutePath() + DownloadManager.delim() + "CSGDatabase.json");
			if (db.exists())
				return new CSGDatabaseInstance(db);
		} catch (Exception e) {
			Log.error(e);
		}

		return CSGDatabase.getInstance();
	}

}
