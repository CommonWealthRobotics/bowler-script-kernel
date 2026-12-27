package com.neuronrobotics.bowlerstudio.creature;

import java.io.File;
import java.util.Collection;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import com.neuronrobotics.bowlerstudio.scripting.ScriptErrorReporter;
import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance;
import javafx.scene.transform.Affine;

final class ReportingMobileBaseUI implements IMobileBaseUI {
	private final IMobileBaseUI delegate;
	private final Supplier<CSGDatabaseInstance> database;

	ReportingMobileBaseUI(IMobileBaseUI delegate, Supplier<CSGDatabaseInstance> database) {
		this.delegate = delegate;
		this.database = database;
	}

	IMobileBaseUI delegate() {
		return delegate;
	}

	@Override
	public void highlightException(File source, Throwable failure) {
		ScriptErrorReporter.report(Optional.of(database.get()), Optional.ofNullable(source), failure);
		delegate.highlightException(source, failure);
	}

	@Override
	public void setAllCSG(Collection<CSG> shapes, File source) {
		delegate.setAllCSG(shapes, source);
	}

	@Override
	public void addCSG(Collection<CSG> shapes, File source) {
		delegate.addCSG(shapes, source);
	}

	@Override
	public Set<CSG> getVisibleCSGs() {
		return delegate.getVisibleCSGs();
	}

	@Override
	public void setSelectedCsg(Collection<CSG> shapes) {
		delegate.setSelectedCsg(shapes);
	}

	@Override
	public void setSelected(Affine root) {
		delegate.setSelected(root);
	}

	@Override
	public void selectCsgByFile(File source, int line) {
		delegate.selectCsgByFile(source, line);
	}
}
