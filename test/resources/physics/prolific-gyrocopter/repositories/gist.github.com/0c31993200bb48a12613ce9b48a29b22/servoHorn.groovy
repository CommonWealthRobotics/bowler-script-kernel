import com.neuronrobotics.bowlerstudio.vitamins.Vitamins;
import javafx.scene.paint.Color;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.HashMap;

import eu.mihosoft.vrl.v3d.CSG
import eu.mihosoft.vrl.v3d.Cube
import eu.mihosoft.vrl.v3d.Cylinder
import eu.mihosoft.vrl.v3d.Sphere
import eu.mihosoft.vrl.v3d.parametrics.*;
import org.apache.commons.io.FileUtils;
import org.apache.commons.io.IOUtils;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

//from https://gist.github.com/madhephaestus/5db8c89ebdd1b51028cb

CSG hornFactory(double horntipRad,
			double hornBaseRad,
			double hornLength,
			double hornThickness,
			int numberofHornArms,
			double printerOffsetMM
){
	horntipRad+=printerOffsetMM/2
	hornBaseRad+=printerOffsetMM/2
	hornLength+=printerOffsetMM/2
	
	double cubicCrossLen =hornLength+hornBaseRad+horntipRad;
	CSG h =  new Cylinder(	hornBaseRad, // Radius at the top
                      		horntipRad, // Radius at the bottom
                      		hornLength, // Height
                      			         (int)30 //resolution
                      			         ).toCSG()
	CSG tip  = new Sphere(horntipRad)
						.toCSG()
						.movez(hornLength)
	CSG base  = new Sphere(hornBaseRad)
						.toCSG()
	CSG cube = new Cube(	0.1,// X dimention
				hornBaseRad*2,// Y dimention
				cubicCrossLen//  Z dimention
				).toCSG()
				.movez(cubicCrossLen/2-hornBaseRad)
				
	CSG horn=h
		.union(tip,base)	
		.intersect(cube)										                     			         
		.roty(90)
		.rotz(90)
		.scalez(hornThickness*10)
	for(int i=1;i<numberofHornArms;i++){
		horn=horn.union(horn.rotz(360/numberofHornArms*i))
	}
	return horn.union(new Cylinder(	hornBaseRad, // Radius at the top
	                      		hornBaseRad, // Radius at the bottom
	                      		hornThickness+0.5, // Height
	                      			         (int)30 //resolution
	                      			         ).toCSG())
	       .roty(180)
	       .toZMin()
		   .setColor(Color.DARKGRAY)
}

CSG getNut(){
	String type= "hobbyServoHorn"
	if(args==null)
		args=["hv6214mg_6"]
	if(args.size()==1 ){
		//println "Database loaded "+database
		StringParameter size = new StringParameter(	csgdb, type+" Default",
										args.get(0),
										Vitamins.listVitaminSizes(type))
		Parameter printerOffset = csgdb.get("printerOffset")
		double printerOffsetMM = printerOffset == null ? 0.5 : printerOffset.getMM()
		// size.setStrValue(args.get(0));
		//println "Database loaded "+database
		HashMap<String,Object> servoConfig = Vitamins.getConfiguration( type,size.getStrValue())
		
		//println type+" "+size.getStrValue()+" Horn config :\n"+servoConfig
		def servoConfigGet = servoConfig.hornTipDiameter
		def servoConfigGet2 = servoConfig.get("hornBaseDiameter")
		def servoConfigGet3 = servoConfig.get("hornLength")
		def servoConfigGet4 = servoConfig.get("hornThickness")
		def servoConfigGet5 = servoConfig.get("numberOfHornArms")
		def parseDouble = Double.parseDouble(servoConfigGet.toString())
		def parseDouble2 = Double.parseDouble(servoConfigGet2.toString())
		def parseDouble3 = Double.parseDouble(servoConfigGet3.toString())
		def parseDouble4 = Double.parseDouble(servoConfigGet4.toString())
		def parseDouble5 = Double.parseDouble(servoConfigGet5.toString())
		CSG horn = hornFactory(parseDouble/2,
						parseDouble2/2,
						parseDouble3,
						parseDouble4,
						(int)parseDouble5,
						printerOffsetMM
	                        )
	          .setParameter(csgdb, size)
			.setRegenerate({getNut()})
		if (printerOffset != null)
			horn.setParameter(csgdb, printerOffset)
		return horn
	}
}

return getNut()