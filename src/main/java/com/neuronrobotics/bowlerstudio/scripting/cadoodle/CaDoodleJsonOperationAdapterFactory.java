package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import com.google.gson.*;
import com.google.gson.reflect.TypeToken;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.AddRobotController;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.AddRobotLimb;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.MakeRobot;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.ModifyLimb;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.SetRobotFiducial;

import eu.mihosoft.vrl.v3d.Vector3d;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

public class CaDoodleJsonOperationAdapterFactory implements TypeAdapterFactory {
	private final Map<String, Class<? extends CaDoodleOperation>> typeRegistry = new HashMap<>();
	private final Map<Class<? extends CaDoodleOperation>, String> classRegistry = new HashMap<>();

	public CaDoodleJsonOperationAdapterFactory() {
		registerType("AddFromFile", AddFromFile.class);
		registerType("AddFromScript", AddFromScript.class);
		registerType("ConvertToBlender", ConvertToBlender.class);
		registerType("ConvertToFreeCAD", ConvertToFreeCAD.class);
		registerType("ConvertToscad", ConvertToOpenSCAD.class);
		registerType("ConvertTogroovy", ConvertToBowlerScript.class);
		registerType("AddRobotController", AddRobotController.class);
		registerType("AddRobotLimb", AddRobotLimb.class);
		registerType("CalibrationStand",
				com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.CalibrationStand.class);
		registerType("SetRobotFiducial", SetRobotFiducial.class);
		registerType("Align", Align.class);
		registerType("Allign", Align.class);// Legacy spelling mistake
		registerType("Delete", Delete.class);
		registerType("BreakUp", BreakUp.class);
		registerType("BezierLoft", BezierLoftOperation.class);
		registerType("ExtrudeSurface", ExtrudeSurface.class);
		registerType("Fillet", FilletChamfer.class);
		registerType("Group", Group.class);
		registerType("Hide", Hide.class);
		registerType("LinearDistribution", LinearDistribution.class);
		registerType("Lock", Lock.class);
		registerType("MakeRobot", MakeRobot.class);
		registerType("Mirror", Mirror.class);
		registerType("ModelNotes", ModelNotes.class);
		registerType("ModifyLimb", ModifyLimb.class);
		registerType("MoveCenter", MoveCenter.class);
		registerType("Paste", Paste.class);
		registerType("RadialDistribution", RadialDistribution.class);
		registerType("Resize", Resize.class);
		registerType("SetMaterial", SetMaterial.class);
		registerType("SetUserDefinedName", SetUserDefinedName.class);
		registerType("Show", Show.class);
		registerType("ToHole", ToHole.class);
		registerType("ToSolid", ToSolid.class);
		registerType("UnGroup", UnGroup.class);
		registerType("UnLock", UnLock.class);
		registerType("Sweep", Sweep.class);
		registerType("Simplify", Simplify.class);
		registerType("WireMeshView", WireMeshView.class);
		registerType("Xor", Xor.class);
	}

	private void registerType(String typeName, Class<? extends CaDoodleOperation> clazz) {
		typeRegistry.put(typeName, clazz);
		classRegistry.put(clazz, typeName);
	}

	@Override
	public <T> TypeAdapter<T> create(Gson gson, TypeToken<T> type) {
		if (type.getRawType() == Vector3d.class) {
			@SuppressWarnings("unchecked")
			TypeAdapter<T> adapter = (TypeAdapter<T>) new TypeAdapter<Vector3d>() {
				@Override
				public void write(JsonWriter out, Vector3d v) throws IOException {
					out.beginObject();
					out.name("x").value(v.x);
					out.name("y").value(v.y);
					out.name("z").value(v.z);
					out.endObject();
				}

				@Override
				public Vector3d read(JsonReader in) throws IOException {
					Vector3d v = new Vector3d(0, 0, 0);
					in.beginObject();
					while (in.hasNext()) {
						switch (in.nextName()) {
							case "x" :
								v.x = in.nextDouble();
								break;
							case "y" :
								v.y = in.nextDouble();
								break;
							case "z" :
								v.z = in.nextDouble();
								break;
							default :
								in.skipValue();
						}
					}
					in.endObject();
					return v;
				}
			}.nullSafe();
			return adapter;
		}

		if (!CaDoodleOperation.class.isAssignableFrom(type.getRawType())) {
			return null;
		}

		final TypeAdapter<JsonElement> jsonElementAdapter = gson.getAdapter(JsonElement.class);

		return new TypeAdapter<T>() {
			@Override
			public void write(JsonWriter out, T value) throws IOException {
				JsonObject jsonObject = new JsonObject();
				String typeName = classRegistry.get(value.getClass());
				if (typeName == null) {
					throw new JsonParseException("Unknown class: " + value.getClass());
				}
				jsonObject.addProperty("type", typeName);
				@SuppressWarnings("unchecked")
				TypeAdapter<T> delegateAdapter = (TypeAdapter<T>) gson.getDelegateAdapter(
						CaDoodleJsonOperationAdapterFactory.this, TypeToken.get((Class<T>) value.getClass()));
				JsonElement dataElement = delegateAdapter.toJsonTree(value);
				jsonObject.add("data", dataElement);
				jsonElementAdapter.write(out, jsonObject);
			}

			@Override
			public T read(JsonReader in) throws IOException {
				JsonObject jsonObject = jsonElementAdapter.read(in).getAsJsonObject();
				JsonElement typeElement = jsonObject.get("type");
				JsonElement dataElement = jsonObject.get("data");
				String typeName = typeElement.getAsString();
				Class<? extends CaDoodleOperation> clazz = typeRegistry.get(typeName);
				if (clazz == null) {
					throw new JsonParseException("Unknown type: " + typeName);
				}
				TypeAdapter<? extends CaDoodleOperation> delegateAdapter = gson
						.getDelegateAdapter(CaDoodleJsonOperationAdapterFactory.this, TypeToken.get(clazz));
				// com.neuronrobotics.sdk.common.Log.error("JSON Parsing " + typeName);
				return (T) delegateAdapter.fromJsonTree(dataElement);
			}
		}.nullSafe();
	}

}
