package org.eclipse.xterm4eclipse;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.e4.ui.model.application.MApplication;
import org.eclipse.e4.ui.model.application.ui.MElementContainer;
import org.eclipse.e4.ui.model.application.ui.MUIElement;
import org.eclipse.e4.ui.model.application.ui.advanced.MPerspective;
import org.eclipse.e4.ui.model.application.ui.advanced.MPlaceholder;
import org.eclipse.e4.ui.model.application.ui.basic.MPart;
import org.eclipse.e4.ui.model.application.ui.basic.MWindow;
import org.eclipse.ui.IStartup;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchListener;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PlatformUI;

/**
 * The workbench keeps the terminals that the user closed in its model, and saves them with it: one
 * part per terminal ever opened, which it loads again at each start. They are removed at the start
 * and at the end of Eclipse. Isolated so that the view still loads without the Eclipse 4 model
 * bundles.
 */
public class ClosedTerminals implements IStartup {

	private static final String PREFIX = XtermView.ID + ':';

	@Override
	public void earlyStartup() {
		IWorkbench workbench = PlatformUI.getWorkbench();
		workbench.getDisplay().asyncExec(() -> {
			try {
				MApplication application = workbench.getService(MApplication.class);
				if (application == null) {
					return;
				}
				Set<String> known = remove(application);
				Set<String> screens = XtermView.savedScreenIds();
				screens.removeAll(known);
				deleteScreens(screens);
				workbench.addWorkbenchListener(new IWorkbenchListener() {
					@Override
					public boolean preShutdown(IWorkbench closing, boolean forced) {
						try {
							remove(application);
						} catch (RuntimeException e) {
							XtermPlugin.log("Could not remove the closed terminals", e); //$NON-NLS-1$
						}
						return true;
					}

					@Override
					public void postShutdown(IWorkbench closing) {
						// Nothing more.
					}
				});
			} catch (RuntimeException | LinkageError e) {
				// No model of the workbench: nothing to clean.
				XtermPlugin.log("Could not remove the closed terminals", e); //$NON-NLS-1$
			}
		});
	}

	/** @return the secondary ids of the terminals that are open somewhere in the workbench, in any window or perspective */
	static Set<String> shownIds(IWorkbenchPage page) {
		MApplication application = page.getWorkbenchWindow().getWorkbench().getService(MApplication.class);
		Set<String> ids = new HashSet<>();
		if (application != null) {
			terminals(application).forEach((id, elements) -> {
				if (shown(elements)) {
					ids.add(id);
				}
			});
		}
		return ids;
	}

	/**
	 * Removes from the model the terminals that are closed everywhere, not those still open in
	 * another window or perspective.
	 *
	 * @return the secondary ids of the terminals left in the model
	 */
	static Set<String> remove(MApplication application) {
		Set<String> left = new HashSet<>();
		terminals(application).forEach((id, elements) -> {
			if (shown(elements)) {
				left.add(id);
				return;
			}
			for (Found found : elements) {
				MElementContainer<MUIElement> parent = found.element().getParent();
				if (parent != null && parent.getSelectedElement() == found.element()) {
					parent.setSelectedElement(null);
				}
				found.owner().remove(found.element());
			}
		});
		return left;
	}

	/** An element of the model and the list that holds it: the children of its parent, or the shared elements of a window. */
	private record Found(MUIElement element, List<?> owner) {
	}

	/** The elements of each terminal with a secondary id, by id. */
	private static Map<String, List<Found>> terminals(MApplication application) {
		Map<String, List<Found>> result = new LinkedHashMap<>();
		collect(application.getChildren(), result);
		return result;
	}

	private static void collect(List<? extends MUIElement> elements, Map<String, List<Found>> result) {
		for (MUIElement element : elements) {
			String id = element.getElementId();
			if (id != null && id.startsWith(PREFIX) && (element instanceof MPart || element instanceof MPlaceholder)) {
				result.computeIfAbsent(id.substring(PREFIX.length()), key -> new ArrayList<>()).add(new Found(element, elements));
			}
			if (element instanceof MElementContainer<?> container) {
				collect(container.getChildren(), result);
			}
			if (element instanceof MWindow window) {
				collect(window.getSharedElements(), result);
				collect(window.getWindows(), result);
			}
			if (element instanceof MPerspective perspective) {
				collect(perspective.getWindows(), result);
			}
		}
	}

	/**
	 * A view is shown through its placeholders, in the perspectives that have it; its part, shared by
	 * the window, is not rendered by itself.
	 */
	private static boolean shown(List<Found> elements) {
		for (Found found : elements) {
			MUIElement element = found.element();
			boolean shared = element instanceof MPart && element.getParent() == null;
			if (element.getWidget() != null || !shared && element.isToBeRendered()) {
				return true;
			}
		}
		return false;
	}

	/** Deletes the screens saved for terminals that the workbench no longer has. */
	private static void deleteScreens(Set<String> ids) {
		if (ids.isEmpty()) {
			return;
		}
		Thread thread = new Thread(() -> {
			for (String id : ids) {
				try {
					Files.deleteIfExists(XtermPlugin.stateDirectory().resolve(id + ".screen")); //$NON-NLS-1$
				} catch (IOException | RuntimeException e) {
					// Tried again at the next start.
				}
			}
		}, "Xterm screens of closed terminals"); //$NON-NLS-1$
		thread.setDaemon(true);
		thread.start();
	}
}
