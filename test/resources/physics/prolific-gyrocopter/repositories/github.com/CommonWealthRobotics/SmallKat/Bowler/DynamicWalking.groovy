import java.time.Duration;
import java.util.ArrayList;

import javafx.application.Platform;

import org.reactfx.util.FxTimer;

import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.math.RotationNR;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;
import com.neuronrobotics.sdk.util.ThreadUtil;
import com.neuronrobotics.sdk.addons.kinematics.IDriveEngine;
import com.neuronrobotics.sdk.common.Log;
import Jama.Matrix;
import com.neuronrobotics.sdk.addons.kinematics.imu.*

abstract class WalkingControllerDevice extends com.neuronrobotics.sdk.common.NonBowlerDevice implements IDriveEngine {
	protected final Object lifecycleLock = new Object()
	@Override boolean connectDeviceImp() { true }
	@Override ArrayList<String> getNamespacesImp() { new ArrayList<String>() }
	@Override void close() { disconnect() }
	@Override void disconnect() {
		synchronized(lifecycleLock) { super.disconnect() }
	}
}

enum WalkingState {
    Rising,ToHome,ToNewTarget,Falling
}

if(args==null){
double stepOverHeight=10;
	long stepOverTime=20*5*3;// Servo loop times number of points times Nyquest doubeling
	Double zLock=-3;
	Closure calcHome = { DHParameterKinematics leg -> 
			TransformNR h=leg.calcHome() 
	 		TransformNR  legRoot= leg.getRobotToFiducialTransform()
			TransformNR tr = leg.forwardOffset(new TransformNR())
			tr.setZ(zLock)
			//Bambi-on-ice the legs a bit
			if(legRoot.getY()>0){
				//tr.translateY(-5)
			}else{
				//tr.translateY(5)
			}
			
			return tr;
	
	}
	boolean usePhysicsToMove = true;
	long stepCycleTime =5000
	long walkingTimeout =stepCycleTime*2
	int numStepCycleGroups = 2
	double standardHeadTailAngle = -20
	double staticPanOffset = 10
	double coriolisGain = 1
	boolean headStable = false
	double maxBodyDisplacementPerStep = 30
	double minBodyDisplacementPerStep = 20
	args =  [stepOverHeight,
	stepOverTime,
	zLock,
	calcHome,
	usePhysicsToMove,
	stepCycleTime,
	numStepCycleGroups,
	standardHeadTailAngle,
	staticPanOffset,
	coriolisGain,
	headStable,
	maxBodyDisplacementPerStep,
	minBodyDisplacementPerStep,
	walkingTimeout]
}
Log.enableSystemPrint(true)
return new WalkingControllerDevice (){
	boolean driving = false
	IMUUpdateListener ownedImuListener
	Object imuSession = new Object()

	@Override void disconnectDeviceImp() {
		Thread worker
		synchronized(this) {
			driving = false
			imuSession = new Object()
			worker = stepResetter
			if(source != null && ownedImuListener != null) {
				source.getImu().removehardwareListeners(ownedImuListener)
				source.getImu().removevirtualListeners(ownedImuListener)
			}
		}
		if(worker != null && worker != Thread.currentThread()) {
			worker.interrupt()
			boolean interrupted = false
			while(worker.isAlive()) {
				try { worker.join() } catch(InterruptedException ignored) { interrupted = true }
			}
			if(interrupted) Thread.currentThread().interrupt()
		}
		synchronized(this) {
			stepResetter = null
			ownedImuListener = null
			source = null
			legs.clear()
			topologyLegs.clear()
			cycleGroups.clear()
			cycleStartPoint.clear()
			previousGLobalState = null
			target = null
			cachedNewPose = null
			cachedSeconds = 0
			global = null
			rot = null
			newPose = new TransformNR()
			numlegs = 0
			threadDone = true
		}
	}

	boolean resetting=false;
	double stepOverHeight=(double)args.get(0);
	long stepOverTime=(long)args.get(1);
	private Double zLock=(Double)args.get(2);
	// Optional per-leg ground heights use the same global frame as calcHome;
	private Closure groundHeight = args.size()>14 ? (Closure)args.get(14) : { DHParameterKinematics leg -> zLock }
	Closure calcHome =(Closure)args.get(3);
	boolean usePhysics=(args.size()>4?((boolean)args.get(4)):false);
	long stepCycleTime=args.get(5)
	long stepCycleTimeMax=args.get(5)
	long timeOfCycleStart= System.currentTimeMillis();
	int stepCycyleActiveIndex =0
	int numStepCycleGroups = args.get(6)
	double standardHeadTailAngle =args.get(7)
	double staticPanOffset = args.get(8)
	double coriolisGain=args.get(9)
	boolean headStable =args.get(10)
	double maxBodyDisplacementPerStep= args.get(11)
	double minBodyDisplacementPerStep =args.get(12)
	long walkingTimeout =args.get(13)


	ArrayList<DHParameterKinematics> legs = [];
	ArrayList<DHParameterKinematics> topologyLegs = [];
	HashMap<Integer,ArrayList<DHParameterKinematics> > cycleGroups=new HashMap<>();
	HashMap<DHParameterKinematics,double[] > cycleStartPoint=new HashMap<>();
	TransformNR previousGLobalState;
	TransformNR target;
	TransformNR cachedNewPose;
	double cachedSeconds;
	RotationNR rot;
	int resettingindex=0;
	private long reset = System.currentTimeMillis();

	Thread stepResetter=null;
	boolean threadDone=false
	WalkingState walkingState= WalkingState.Rising
	MobileBase source
	TransformNR newPose =new TransformNR()
	long miliseconds
	boolean timout = false
	long loopTimingMS =5
	long timeOfLastLoop = System.currentTimeMillis()
	long timeOfLastIMUPrint = System.currentTimeMillis()
	int numlegs
	double gaitIntermediatePercentage
	TransformNR global
	int coriolisIndex = 0
	double coriolisDivisions = 36.0
	double coriolisDivisionsScale = 360.0/coriolisDivisions
	double coriolisTimeBase =10
	long coriolisTimeLast=0
	double startAngle = 0
	public void resetStepTimer(){
		reset = System.currentTimeMillis();
	}
	synchronized def getUpLegs(){
		selectActiveGroup(stepCycyleActiveIndex)
		if(null!=cycleGroups.get(stepCycyleActiveIndex))
			return cycleGroups.get(stepCycyleActiveIndex)
		return []
	}
	synchronized def getDownLegs(){
		def vals= legs.collect{
				if(!getUpLegs().contains(it))
					return it
			}
		vals.removeAll([null])
		return vals
	}
	synchronized void updateDynamics(IMUUpdate update){
		if(!driving || stepResetter==null||reset+walkingTimeout < System.currentTimeMillis())
			return

		long incrementTime = (System.currentTimeMillis()-timeOfLastIMUPrint)
		double velocity=0
		if(	Math.abs(update.getxAcceleration())>0 ||
			Math.abs(update.getxAcceleration())>0 ||
			Math.abs(update.getxAcceleration())>0
		)
			velocity=update.getRotyAcceleration()
		else
			velocity=0
		if (velocity>10)
			velocity=10
		if (velocity<-10)
			velocity=-10
		if(incrementTime>10){
			timeOfLastIMUPrint= System.currentTimeMillis()
			if(velocity>0){

				print "\r\nDynmics IMU state \n"
				for(def state :[update]){
					print " x = "+update.getxAcceleration()
					print "  y = "+update.getyAcceleration()
					print " z = "+update.getzAcceleration()
					print " rx = "+update.getRotxAcceleration()
					print " ry = "+update.getRotyAcceleration()
					print " rz = "+update.getRotzAcceleration()+"\r\n"
				}

			}
			long timeSince=	(System.currentTimeMillis()-timeOfCycleStart)
			double gaitTimeRemaining = (double) (System.currentTimeMillis()-timeOfCycleStart)
			double gaitPercentage = gaitTimeRemaining/(double)(stepCycleTime)
			double sinPanOffset = Math.sin(gaitPercentage*Math.PI)*staticPanOffset

			double standardHeadTailPan = (stepResetter==null)?0:(stepCycyleActiveIndex%2==0?sinPanOffset:-sinPanOffset)
			double bobingPercent = Math.cos(gaitPercentage*Math.PI-Math.PI/2)*standardHeadTailAngle/2+standardHeadTailAngle/2
			for(def d:source.getAllDHChains()){
				String limbName = d.getScriptingName()
				double sinCop = Math.sin(Math.toRadians(coriolisIndex*coriolisDivisionsScale))
				double cosCop = Math.cos(Math.toRadians(coriolisIndex*coriolisDivisionsScale))

				double computedTilt = bobingPercent+(velocity*sinCop*coriolisGain)
				double computedPan = standardHeadTailPan+(velocity*cosCop*coriolisGain)
				long coriolisincrementTime = (System.currentTimeMillis()-coriolisTimeLast)
				double coriolisTimeDivisionIncrement = (coriolisTimeBase/coriolisDivisions)
				//println coriolisIndex+" Time division = "+coriolisTimeDivisionIncrement+" elapsed = "+coriolisincrementTime
				if(coriolisTimeDivisionIncrement<coriolisincrementTime){
					coriolisTimeLast=System.currentTimeMillis()
					if(velocity>0){
						coriolisIndex++;
						coriolisIndex=(coriolisIndex>=coriolisDivisions?0:coriolisIndex)
					}else{
						coriolisIndex--;
						coriolisIndex=(coriolisIndex<0?coriolisDivisions-1:coriolisIndex)
					}
				}
				try{
					if(limbName.contentEquals("Tail")){
						d.setDesiredJointAxisValue(0,// link index
									computedTilt, //target angle
									0) // 2 seconds
						d.setDesiredJointAxisValue(1,// link index
									computedPan, //target angle
									0) // 2 seconds
					}
					if(limbName.contentEquals("Head")){
						if(!headStable){
							d.setDesiredJointAxisValue(0,// link index
										computedTilt, //target angle
										0) // 2 seconds
							d.setDesiredJointAxisValue(1,// link index
										computedPan, //target angle
										0) // 2 seconds
						}else{
							d.setDesiredJointAxisValue(0,// link index
										standardHeadTailAngle, //target angle
										0) // 2 seconds
							d.setDesiredJointAxisValue(1,// link index
										0, //target angle
										0) // 2 seconds
						}
					}
					//Thread.sleep(5)
				}catch(Exception e){
					//BowlerStudio.printStackTrace(e)
				}
			}

		}

	}
	void pose(def newAbsolutePose){
		source.setGlobalToFiducialTransform(newAbsolutePose)
		for(def leg:legs){
			def pose =compute(leg,1,new TransformNR())
			if(leg.checkTaskSpaceTransform(pose))
				leg.setDesiredTaskSpaceTransform(pose, 0);
		}
	}
	void sit(double sitAngle){
		return
	//if(!source.getScriptingName().contains("Kat"))
	//	return
		double incremnt = 0.05
		for(double i=0;i<1;i+=incremnt){
			double angle =  sitAngle*i+(startAngle*(1-i))
			//println "Sitting to "+angle +" from "+startAngle
			def newTF =new TransformNR(0,
						  0,
						  0,
						  new RotationNR(0,
								  0,
								angle
						  )
				      );
			pose(newTF)
			for(def d:source.getAllDHChains()){

				String limbName = d.getScriptingName()
				try{
					if(limbName.contentEquals("Tail")){
						d.setDesiredJointAxisValue(0,// link index
									standardHeadTailAngle+angle/3, //target angle
									0) // 2 seconds
						d.setDesiredJointAxisValue(1,// link index
									0, //target angle
									0) // 2 seconds

					}
					if(limbName.contentEquals("Head")){
						d.setDesiredJointAxisValue(0,// link index
									standardHeadTailAngle-angle/3, //target angle
									0) // 2 seconds
						d.setDesiredJointAxisValue(1,// link index
									0, //target angle
									0) // 2 seconds

					}
					Thread.sleep((long)(stepCycleTime*incremnt/source.getAllDHChains().size()))
					//d.setDesiredTaskSpaceTransform(d.getCurrentTaskSpaceTransform(),  0);

				}catch(Exception e){
					//BowlerStudio.printStackTrace(e)
				}
			}

		}

		startAngle=sitAngle
	}
	private synchronized void walkLoop(){
		if(!driving || !Thread.currentThread().is(stepResetter))
			return
		long incrementTime = (System.currentTimeMillis()-reset)
				if(incrementTime>miliseconds){
					timout = true
				}else
					timout = false

		long time = System.currentTimeMillis()-timeOfLastLoop
		if(time>loopTimingMS){
			//print "\r\nWalk cycle loop time "+(System.currentTimeMillis()-timeOfLastLoop) +" "
			timeOfLastLoop=System.currentTimeMillis()
			walkingCycle()
			//print " Walk cycle took "+(System.currentTimeMillis()-timeOfLastLoop)
		}
		if(reset+walkingTimeout< System.currentTimeMillis()){
			threadDone=true;
			//if(!source.getScriptingName().contains("Kat")){
				println "FIRING reset from reset thread"
				resetting=true;
				long tmp= reset;
				for(def d:source.getAllDHChains()){
					String limbName = d.getScriptingName()
					try{
						if(limbName.contentEquals("Tail")){
							d.setDesiredJointAxisValue(0,// link index
										standardHeadTailAngle, //target angle
										0) // 2 seconds
							d.setDesiredJointAxisValue(1,// link index
										0, //target angle
										0) // 2 seconds
						}
						if(limbName.contentEquals("Head")){
							d.setDesiredJointAxisValue(0,// link index
										standardHeadTailAngle, //target angle
										0) // 2 seconds
							d.setDesiredJointAxisValue(1,// link index
										0, //target angle
										0) // 2 seconds
						}
						coriolisIndex=0;
					}catch(Exception e){
						BowlerStudio.printStackTrace(e)
					}
				}
				for(int i=0;i<numlegs;i++){
					StepHome(legs.get(i))
				}
				
				resettingindex=numlegs;
				resetting=false;
				return
			//}
			sit(-10);

		}
	}
	public synchronized void walkingCycle(){
		buildCycleGroups()

		//println "Cycle = "+miliseconds+" "+incrementTime

		def upLegs = getUpLegs()
		def downLegs =getDownLegs()
		//println upLegs
		//println downLegs
		for (def leg :upLegs){
			if(leg!=null)
				upStateMachine(leg)

		}
		double gaitTimeRemaining = (double) (System.currentTimeMillis()-timeOfCycleStart)
		double gaitPercentage = gaitTimeRemaining/(double)(stepCycleTime)
		if(!timout){
			double timeRemaining =(double) (System.currentTimeMillis()-reset)
			//double percentage =timeRemaining/ (double)(miliseconds)
			//println "Walk Percent = "+percentage+" of " +miliseconds
			for (def leg :downLegs){
				if(leg!=null)
					downMove( leg, gaitPercentage)
			}
		}


	}
	private void downMove(def leg,double percentage){
		//println "Down Moving to "+percentage
		def pose =compute(leg,percentage,newPose)
		if(leg.checkTaskSpaceTransform(pose))
			leg.setDesiredTaskSpaceTransform(pose, 0);
	}
	private void upStateMachine(def leg){
		def debugFlag =false

		if(leg.getScriptingName().equals("BackRight")){
			debugFlag=true;
		}
		//println "Up Moving to "+percentage
		double gaitTimeRemaining = (double) (System.currentTimeMillis()-timeOfCycleStart)
		double gaitPercentage = gaitTimeRemaining/(double)(stepCycleTime)
		def tf =dynamicHome( leg)
		def NewTmpPose = timout?new TransformNR():newPose.inverse()
		def myPose=timout?new TransformNR():newPose

		switch(walkingState){
		case WalkingState.Rising:
			gaitIntermediatePercentage=gaitPercentage*4.0
			if(gaitIntermediatePercentage>1)
				gaitIntermediatePercentage=1
			//gaitIntermediatePercentage=1
			tf = compute(leg,gaitIntermediatePercentage,myPose)
			tf.setZ(groundHeight(leg)+(stepOverHeight*gaitIntermediatePercentage));
			if(leg.getScriptingName().equals("BackRight")){
				//println tf
			}
			if(gaitPercentage>0.25) {
				walkingState= WalkingState.ToHome
				//println "\n\n\nto Home "
				getUpLegs().each{
					tf = compute(it,gaitIntermediatePercentage,myPose)
					tf.setZ(groundHeight(it)+(stepOverHeight*gaitIntermediatePercentage));
					if(it.getScriptingName().equals("BackRight")){
						//println tf
					}
					if(it.checkTaskSpaceTransform(tf))
				 		cycleStartPoint.put(it,calcForward(it,tf))
				 	else
				 		cycleStartPoint.put(it,it.getCurrentJointSpaceVector())
				}
				//computeUpdatePose()
			}else
				break;
		case WalkingState.ToHome:
			gaitIntermediatePercentage=(gaitPercentage-0.25)*4.0
			if(gaitIntermediatePercentage>1)
				gaitIntermediatePercentage=1
			def current = compute(leg,0,myPose)

			def dyHome = dynamicHome( leg)
			//if(gaitIntermediatePercentage<0.9){
				double xinc=(dyHome.getX()-current.getX())*(1-gaitIntermediatePercentage);
				double yinc=(dyHome.getY()-current.getY())*(1-gaitIntermediatePercentage);

				dyHome.translateX(-xinc);
				dyHome.translateY(-yinc);
			//}

			tf=dyHome
			tf.setZ(groundHeight(leg)+(stepOverHeight));
			if(gaitPercentage>0.5) {
				//println "To new target " +gaitIntermediatePercentage
				walkingState= WalkingState.ToNewTarget
				getUpLegs().each{
					tf=dynamicHome( it)
					tf.setZ(groundHeight(it)+(stepOverHeight));
					if(it.getScriptingName().equals("BackRight")){
						//println tf
					}
					try{
						if(it.checkTaskSpaceTransform(tf))
					 		cycleStartPoint.put(it,calcForward(it,tf))
					 	else
					 		cycleStartPoint.put(it,it.getCurrentJointSpaceVector())
			 		}catch(Exception ex){
						System.err.println(it.getName()+" cant achive "+tf );
						cycleStartPoint.put(it,it.getCurrentJointSpaceVector())
					}
				}
				//computeUpdatePose()
			}else
				break;
		case WalkingState.ToNewTarget:
			gaitIntermediatePercentage=(gaitPercentage-0.5)*4.0
			if(gaitIntermediatePercentage>1)
				gaitIntermediatePercentage=1
			double localPercent = gaitIntermediatePercentage*((double)numStepCycleGroups)
			//localPercent=((double)numStepCycleGroups-1)
			tf = compute(leg,localPercent,NewTmpPose)
			tf.setZ(groundHeight(leg)+(stepOverHeight));
			if(gaitPercentage>0.75) {
				walkingState= WalkingState.Falling
				//println "Falling " +gaitIntermediatePercentage
				getUpLegs().each{
					tf = compute(it,localPercent,NewTmpPose)
					tf.setZ(groundHeight(it)+(stepOverHeight));
					try{
						if(it.getScriptingName().equals("BackRight")){
						//println tf
					}
						if(it.checkTaskSpaceTransform(tf))
					 		cycleStartPoint.put(it,calcForward(it,tf))
					 	else
					 		cycleStartPoint.put(it,it.getCurrentJointSpaceVector())
					}catch(Exception ex){
						System.err.println(it.getName()+" cant achive "+tf );
						cycleStartPoint.put(it,it.getCurrentJointSpaceVector())
					}
				}
				//computeUpdatePose()

			}
			break;
		case WalkingState.Falling:
			gaitIntermediatePercentage=(gaitPercentage-0.75)*4.0
			if(gaitIntermediatePercentage>1)
				gaitIntermediatePercentage=1
			tf = compute(leg,gaitIntermediatePercentage,myPose)
			tf.setZ(groundHeight(leg)+stepOverHeight-(stepOverHeight*gaitIntermediatePercentage));
			//tf.setZ(zLock+stepOverHeight);
			if(gaitPercentage>=1) {
				//tf = dynamicHome( leg)
				walkingState=WalkingState.Rising
				//println "Rising Walk cycle loop time "+(System.currentTimeMillis()-timeOfCycleStart) +" "
				getUpLegs().each{
					tf = compute(it,gaitIntermediatePercentage,myPose)
					tf.setZ(groundHeight(it)+stepOverHeight-(stepOverHeight*gaitIntermediatePercentage));
					if(it.getScriptingName().equals("BackRight")){
						//println tf
					}
					if(it.checkTaskSpaceTransform(tf))
				 		cycleStartPoint.put(it,calcForward(it,tf))
				 	else
				 		cycleStartPoint.put(it,it.getCurrentJointSpaceVector())
				}
				getDownLegs().each{
					//def pose =compute(it,1,newPose)
					//if(it.checkTaskSpaceTransform(pose))
				 	//	cycleStartPoint.put(it,calcForward(it,pose))
				 	//else
				 		cycleStartPoint.put(it,it.getCurrentJointSpaceVector())
				}
				timeOfCycleStart=System.currentTimeMillis()
				selectActiveGroup((stepCycyleActiveIndex + 1) % numStepCycleGroups)
				long start = System.currentTimeMillis()

				computeUpdatePose()
				//println "Compute new pose took : "+(System.currentTimeMillis()-start)
			}
			break;
		}
		//println "Gait Percent = "+gaitIntermediatePercentage

		if(leg.checkTaskSpaceTransform(tf))
			leg.setDesiredTaskSpaceTransform(tf, 0);
		else{
			if(leg.getScriptingName().contains("BackRight")){
			//Log.enableErrorPrint()
			println leg.getScriptingName()+" failed in state "+ walkingState+" "+tf
			}

		}
	}
	private void computeUpdatePose(){
		if (cachedNewPose==null)
			return

		TransformNR n=cachedNewPose;
		double sec=cachedSeconds
		cachedNewPose=null

		//n=new TransformNR()
		//stepCycleTime=Math.round(sec*1000)
		buildCycleGroups();
		global= source.getFiducialToGlobalTransform();
		if(global==null){
			global=new TransformNR()

		}
		global=new TransformNR(global.getX(),
		  global.getY(),
		  global.getZ(),
		  new RotationNR(Math.toDegrees(n.getRotation().getRotationTilt()),
				  Math.toDegrees(global.getRotation().getRotationAzimuth()),
				 Math.toDegrees( n.getRotation().getRotationElevation())));
		source.setGlobalToFiducialTransform(global)
		n=new TransformNR(n.getX(),
		  n.getY(),
		  n.getZ(),
		  new RotationNR(0,
				  Math.toDegrees(n.getRotation().getRotationAzimuth()),
				  0));
		double percentOfPose=1
		double BodyDisplacement = Math.sqrt(Math.pow(n.getX(),2)+Math.pow(n.getY(),2))/1000
		double speedCalc = BodyDisplacement/sec
		double rotCalc = Math.toDegrees(n.getRotation().getRotationAzimuth())/sec
		stepCycleTime=Math.round(sec*percentOfPose*1000.0)
		if(stepCycleTime<stepOverTime){
			percentOfPose = ((double)stepOverTime)/((double)stepCycleTime)
		}
		try{
			newPose=scaleTransform(n,percentOfPose)
			stepCycleTime=Math.round(sec*percentOfPose*1000.0)
			//println "\n\nTarget at down target displacement = "+BodyDisplacement+" Absolute Velocity "+speedCalc+"m/s and  Z degrees per second= "+rotCalc+" cycle time = "+stepCycleTime

			double cycleMinimumDisplacement = minBodyDisplacementPerStep/Math.max(1, numStepCycleGroups-1)
			while(!newPosePossible(	newPose) &&
				percentOfPose>0.05 &&
				stepCycleTime<stepOverTime){
				percentOfPose-=0.1
				newPose=scaleTransform(n,percentOfPose)
				stepCycleTime=Math.round(sec*percentOfPose*1000.0)
				//println "Speeding up gait to meet speed "+stepCycleTime
			}
			while(newPosePossible(	newPose) &&
				stepCycleTime<stepOverTime){
				percentOfPose+=0.1
				newPose=scaleTransform(n,percentOfPose)
				stepCycleTime=Math.round(sec*percentOfPose*1000.0)
				//println "Speeding up gait to meet speed "+stepCycleTime
			}
			while(getMaximumDisplacement(newPose)< cycleMinimumDisplacement&&
				stepCycleTime<stepCycleTimeMax&&
				newPosePossible(	newPose)
				){
				percentOfPose+=0.75
				stepCycleTime=Math.round(sec*percentOfPose*1000.0)
				newPose=scaleTransform(n,percentOfPose)
				//println "Slowing down up gait to meet speed "+stepCycleTime
			}
			while(!newPosePossible(	newPose) &&
				percentOfPose>0.01 ){
				percentOfPose-=0.1
				newPose=scaleTransform(n,percentOfPose)
				stepCycleTime=stepOverTime
				//println "Speeding up gait to meet speed "+stepCycleTime
			}
		}catch(Exception ex){
			newPose=new TransformNR()
		}

		if(!newPosePossible(	newPose)){
			Log.enableErrorPrint()
			println "\n\n\n\n!!!\nPose not possible\n "+newPose+"\n!!!!\n\n"
			newPose=new TransformNR()
		}

		miliseconds = Math.round(sec*percentOfPose*990)
		BodyDisplacement = Math.sqrt(Math.pow(newPose.getX(),2)+Math.pow(newPose.getY(),2))
		speedCalc = BodyDisplacement/((double)stepCycleTime)
		rotCalc = Math.toDegrees(newPose.getRotation().getRotationAzimuth())/((double)stepCycleTime)*1000.0
		//println  String.format("Actual displacement = %.2f Moving at down target Absolute Velocity %.2f m/s and  Z degrees per second= %.2f cycle time = %d", BodyDisplacement,speedCalc,rotCalc,stepCycleTime);

	}

	private def getLegCurrentPose(def leg){
		double[] joints = cycleStartPoint.get(leg)
		TransformNR armOffset = leg.forwardKinematics(joints)
		return leg.forwardOffset(armOffset);//leg.getCurrentTaskSpaceTransform();
	}
	private TransformNR compute(def leg,double percentage,def bodyMotion){
		def vals = getDisplacementIncrement(leg,bodyMotion)
		TransformNR footStarting=vals[2]
		//apply the increment to the feet
		//println "Feet increments x = "+xinc+" y = "+yinc
		footStarting.translateX(vals[0]*percentage);
		footStarting.translateY(vals[1]*percentage);
		footStarting.setZ(groundHeight(leg));
		return footStarting
	}
	private boolean newPosePossible(def newPose){
		for(def leg:legs){
			def ok=true
			def linkLocation = calcForward( leg , dynamicHome( leg))
			def linkLocationOld = cycleStartPoint.get(leg)
			double maxDownPercent = 	(numStepCycleGroups-1)
			cycleStartPoint.put(leg, linkLocation)
			def pose =compute(leg,maxDownPercent,newPose)
			if(! leg.checkTaskSpaceTransform(pose))
				ok= false//one of the legs cant reach this pose
			pose.setZ(groundHeight(leg)+(stepOverHeight));
			if(! leg.checkTaskSpaceTransform(pose))
				ok= false//one of the legs cant reach this step over pose
			pose =compute(leg,maxDownPercent,newPose.inverse())
			if(! leg.checkTaskSpaceTransform(pose))
				ok= false//one of the legs cant reach this pose
			pose.setZ(groundHeight(leg)+(stepOverHeight));
			if(! leg.checkTaskSpaceTransform(pose))
				ok= false//one of the legs cant reach this step over pose
			cycleStartPoint.put(leg, linkLocationOld)
			if(!ok)
				return false
		}
		return true;
	}
	/**
	 * Calc Inverse kinematics of a limb .
	 *
	 * @param jointSpaceVect the joint space vect
	 * @return the transform nr
	 */
	public double[] calcForward(DHParameterKinematics leg ,TransformNR transformTarget){
		try{
			def joints= leg.inverseKinematics(leg.inverseOffset(transformTarget));
			return joints
		}catch(Exception ex){
			System.err.println(leg.getName()+" cant achive "+transformTarget );
			return leg.getCurrentJointSpaceVector();
		}
	}
	boolean check(DHParameterKinematics leg,TransformNR newPose){
		TransformNR stepup = newPose.copy();
		stepup.setZ(stepOverHeight + groundHeight(leg) );
		if(!leg.checkTaskSpaceTransform(newPose)){
			return false
		}
		if(!leg.checkTaskSpaceTransform(stepup)){
			return false
		}
		return true
	}
	def dynamicHome(def leg){
		//TODO apply dynamics to home location
		return calcHome(leg).copy()
	}
	private void StepHome(def leg){
		try{
			def home = dynamicHome(leg)
			TransformNR up = home.copy()
			up.setZ(stepOverHeight + groundHeight(leg) )
			TransformNR down = home.copy()
			down.setZ( groundHeight(leg) )
			try {
				// lift leg above home
				//println "lift leg  "+up
				leg.setDesiredTaskSpaceTransform(up, 0);
			} catch (Exception e) {
				//println "Failed to reach "+up
				BowlerStudio.printStackTrace(e);
			}
			ThreadUtil.wait((int)stepOverTime);
			try {
				//step to new target
				//println "step leg down "+down

				leg.setDesiredTaskSpaceTransform(down, 0);
				//set new target for the coordinated motion step at the end
			} catch (Exception e) {
				//println "Failed to reach "+down
				BowlerStudio.printStackTrace(e);
			}
			ThreadUtil.wait((int)stepOverTime);

			cycleStartPoint.put(leg,leg.getCurrentJointSpaceVector())

		}catch(Exception e){
			BowlerStudio.printStackTrace(e)
		}
	}
	private void selectActiveGroup(int start){
		for(int offset=0;offset<numStepCycleGroups;offset++){
			int index = (start + offset) % numStepCycleGroups
			if(cycleGroups.get(index)){
				stepCycyleActiveIndex=index
				return
			}
		}
		stepCycyleActiveIndex=0
	}
	private TransformNR limbMountInFiducial(DHParameterKinematics limb){
		return source.getRobotToFiducialTransform().times(limb.getRobotToFiducialTransform())
	}
	private synchronized void buildCycleGroups(){
		if(source==null)
			return
		if(numStepCycleGroups<1)
			throw new IllegalArgumentException("At least one gait group is required")
		def currentLegs = new ArrayList<DHParameterKinematics>(source.getLegs())
		def groups = new HashMap<Integer,ArrayList<DHParameterKinematics>>()
		for(int i=0;i<numStepCycleGroups;i++)
			groups.put(i, new ArrayList<DHParameterKinematics>())
		boolean diagonal = numStepCycleGroups==2 && currentLegs.size()!=2 &&
			((int)(currentLegs.size()/2))%2==0
		double centerX = 0, centerY = 0
		if(diagonal){
			def limbs = source.getAllDHChains()
			for(DHParameterKinematics limb : limbs){
				TransformNR root = limbMountInFiducial(limb)
				centerX += root.getX()
				centerY += root.getY()
			}
			if(!limbs.isEmpty()){
				centerX /= limbs.size()
				centerY /= limbs.size()
			}
		}
		currentLegs.eachWithIndex { leg, index ->
			int group = index % numStepCycleGroups
			if(diagonal){
				TransformNR root = limbMountInFiducial(leg)
				group = (root.getX()>=centerX)==(root.getY()>=centerY) ? 0 : 1
			}
			groups.get(group).add(leg)
		}
		boolean unchanged = topologyLegs.size()==currentLegs.size() &&
			cycleGroups.size()==groups.size()
		if(unchanged){
			unchanged = currentLegs.indices.every { topologyLegs[it].is(currentLegs[it]) } &&
				groups.every { index, members ->
					def previous = cycleGroups.get(index)
					previous!=null && previous.size()==members.size() &&
						members.indices.every { previous[it].is(members[it]) }
				}
		}
		if(unchanged)
			return
		def starts = new HashMap<DHParameterKinematics,double[]>()
		currentLegs.each { starts.put(it, it.getCurrentJointSpaceVector()) }
		legs=currentLegs
		topologyLegs=new ArrayList<DHParameterKinematics>(currentLegs)
		numlegs=currentLegs.size()
		cycleGroups=groups
		cycleStartPoint=starts
		walkingState=WalkingState.Rising
		timeOfCycleStart=System.currentTimeMillis()
		selectActiveGroup(0)
	}
	private synchronized void initializeWalking(){
		buildCycleGroups()
		legs.each{
			cycleStartPoint.put(it,calcForward(it,it.getCurrentPoseTarget()))
		}
		computeUpdatePose()
		sit(0)
		threadDone=false
		walkingState=WalkingState.Rising
		selectActiveGroup(0)
		timeOfCycleStart=System.currentTimeMillis()
	}
	TransformNR scaleTransform(TransformNR incoming, double scale){
		return new TransformNR(incoming.getX()*scale,
			  incoming.getY()*scale,
			  incoming.getZ()*scale,
			  new RotationNR(Math.toDegrees(incoming.getRotation().getRotationTilt())*scale,
					  Math.toDegrees(incoming.getRotation().getRotationAzimuth())*scale,
					  Math.toDegrees(incoming.getRotation().getRotationElevation())*scale));
	}
	double getMaximumDisplacement(TransformNR bodyMotion){
		double max=0;
		for(def leg:legs){
			def disp =getDisplacement( leg, bodyMotion)
			if(Math.abs(disp)>max){
				max=Math.abs(disp)
			}
		}
		return max
	}
	double getDisplacement(def leg,TransformNR bodyMotion){
		def vals = getDisplacementIncrement(leg,bodyMotion)

		return Math.sqrt(Math.pow(vals[0],2)+Math.pow(vals[1],2))
	}
	def getDisplacementIncrement(def leg,TransformNR bodyMotion){
		double[] joints = cycleStartPoint.get(leg)
		TransformNR armOffset = leg.forwardKinematics(joints)
		TransformNR footStarting = leg.forwardOffset(armOffset);//leg.getCurrentTaskSpaceTransform();
		def myglobal=global.times(bodyMotion);// new global pose
		Matrix btt = limbMountInFiducial(leg).getMatrixTransform();
		Matrix ftb = myglobal.getMatrixTransform();// our new target
		Matrix current = armOffset.getMatrixTransform();
		Matrix mForward = ftb.times(btt).times(current);
		TransformNR inc =new TransformNR( mForward);
		inc.setZ(zLock);
		double xinc=(footStarting.getX()-inc.getX());
		double yinc=(footStarting.getY()-inc.getY());
		return [xinc,yinc,footStarting]
	}
	@Override
	public void DriveArc(MobileBase source, TransformNR newPose, double seconds) {
		DriveArcLocal( source,  newPose,  seconds,true);
	}
	@Override
	public void DriveVelocityStraight(MobileBase source, double cmPerSecond) {
		// TODO Auto-generated method stub

	}
	@Override
	public void DriveVelocityArc(MobileBase source, double degreesPerSecond,
			double cmRadius) {
		// TODO Auto-generated method stub

	}
	public void DriveArcLocal(MobileBase s, TransformNR n, double sec, boolean retry) {
		synchronized(lifecycleLock) {
			if(s == null) throw new IllegalArgumentException("A mobile base is required")
			if(source != null && !source.is(s)) disconnect()
			synchronized(this) {
				if(source == null) {
					source = s
					def session = imuSession
					ownedImuListener = { update ->
						synchronized(this) {
							if(session.is(imuSession)) updateDynamics(update)
						}
					} as IMUUpdateListener
					source.getImu().addhardwareListeners(ownedImuListener)
					source.getImu().addvirtualListeners(ownedImuListener)
				}
				driving = true
				buildCycleGroups()
				cachedNewPose = n
				cachedSeconds = sec
				resetStepTimer()
				if(!isAvailable())
					com.neuronrobotics.sdk.common.DeviceManager.addConnection(this, "walking-controller-" + s.getScriptingName())
				if(stepResetter == null) {
					Thread worker
					worker = new Thread({
						try {
							synchronized(this) {
								if(!driving || !worker.is(stepResetter)) return
								initializeWalking()
							}
							while(true) {
								Thread.sleep(1)
								synchronized(this) {
									if(!driving || threadDone || !worker.is(stepResetter) || !source.isAvailable()) return
									walkLoop()
								}
							}
						} catch(InterruptedException stopped) {
							Thread.currentThread().interrupt()
						} finally {
							synchronized(this) {
								if(worker.is(stepResetter)) stepResetter = null
							}
						}
					} as Runnable, "Walking controller " + s.getScriptingName())
					stepResetter = worker
					worker.start()
				}
			}
		}
	}

}
