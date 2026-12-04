package org.eclipse.xterm4eclipse.claude;

import org.eclipse.e4.ui.model.application.MApplication;
import org.eclipse.e4.ui.model.application.ui.MUIElement;
import org.eclipse.e4.ui.model.application.ui.advanced.MPlaceholder;
import org.eclipse.e4.ui.model.application.ui.basic.MPart;
import org.eclipse.e4.ui.model.application.ui.basic.MPartSashContainerElement;
import org.eclipse.e4.ui.model.application.ui.basic.MWindow;
import org.eclipse.e4.ui.workbench.modeling.EModelService;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.ui.IWorkbenchPartSite;

/**
 * Detaches a view into a window of its own, in the model of the Eclipse 4 workbench, as dragging its
 * tab out of Eclipse does. Isolated so that the plug-in still loads without the Eclipse 4 model.
 */
final class DesktopDetacher {

	private DesktopDetacher() {
	}

	/**
	 * Detaches the part of the site, unless it already is, for example when Eclipse restores it.
	 *
	 * @param bounds
	 *            of the new window, in points of SWT
	 * @param title
	 *            of the new window
	 * @return whether the part was detached now
	 */
	static boolean detach(IWorkbenchPartSite site, Rectangle bounds, String title) {
		Object part = site.getService((Class<?>) MPart.class);
		Object models = site.getService((Class<?>) EModelService.class);
		if (!(part instanceof MPart found) || !(models instanceof EModelService service)) {
			return false;
		}
		MUIElement element = element(found);
		if (isDetached(element) || !(element instanceof MPartSashContainerElement detachable)) {
			return false;
		}
		service.detach(detachable, bounds.x, bounds.y, bounds.width, bounds.height);
		MWindow window = window(element);
		if (window != null && isDetached(element)) {
			window.setLabel(title);
		}
		return true;
	}

	/** What stands for the part in its stack: the placeholder of a view, or the part itself. */
	static MUIElement element(MPart part) {
		MPlaceholder reference = part.getCurSharedRef();
		return reference != null ? reference : part;
	}

	/** The window that shows the element, or {@code null}. */
	static MWindow window(MUIElement element) {
		for (MUIElement current = element; current != null; current = current.getParent()) {
			if (current instanceof MWindow window) {
				return window;
			}
		}
		return null;
	}

	/**
	 * Whether the element is in a detached window: one of the windows of a perspective or of a window,
	 * not a top-level window of the application.
	 */
	static boolean isDetached(MUIElement element) {
		MWindow window = window(element);
		return window != null && !((Object) window.getParent() instanceof MApplication);
	}
}
