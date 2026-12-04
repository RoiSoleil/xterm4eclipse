package org.eclipse.xterm4eclipse.claude;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.e4.ui.model.application.MApplication;
import org.eclipse.e4.ui.model.application.MApplicationFactory;
import org.eclipse.e4.ui.model.application.ui.advanced.MAdvancedFactory;
import org.eclipse.e4.ui.model.application.ui.advanced.MPerspective;
import org.eclipse.e4.ui.model.application.ui.advanced.MPerspectiveStack;
import org.eclipse.e4.ui.model.application.ui.advanced.MPlaceholder;
import org.eclipse.e4.ui.model.application.ui.basic.MBasicFactory;
import org.eclipse.e4.ui.model.application.ui.basic.MPart;
import org.eclipse.e4.ui.model.application.ui.basic.MPartStack;
import org.eclipse.e4.ui.model.application.ui.basic.MStackElement;
import org.eclipse.e4.ui.model.application.ui.basic.MTrimmedWindow;
import org.eclipse.e4.ui.model.application.ui.basic.MWindow;
import org.eclipse.e4.ui.workbench.modeling.EModelService;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.ui.IWorkbenchPartSite;
import org.eclipse.xterm4eclipse.Fake;
import org.junit.jupiter.api.Test;

/** The view opens in a window of its own, in the model of the workbench, once. */
class DesktopDetacherTest {

	private final MApplication application = MApplicationFactory.INSTANCE.createApplication();
	private final MTrimmedWindow main = MBasicFactory.INSTANCE.createTrimmedWindow();
	private final MPerspective perspective = MAdvancedFactory.INSTANCE.createPerspective();
	private final MPartStack stack = MBasicFactory.INSTANCE.createPartStack();
	private final MPart part = MBasicFactory.INSTANCE.createPart();
	private final MPlaceholder placeholder = MAdvancedFactory.INSTANCE.createPlaceholder();
	private final List<String> detached = new ArrayList<>();

	/** A view in a stack of a perspective of the main window, as the workbench shows it. */
	DesktopDetacherTest() {
		application.getChildren().add(main);
		MPerspectiveStack perspectives = MAdvancedFactory.INSTANCE.createPerspectiveStack();
		main.getChildren().add(perspectives);
		perspectives.getChildren().add(perspective);
		perspective.getChildren().add(stack);
		placeholder.setRef(part);
		part.setCurSharedRef(placeholder);
		stack.getChildren().add(placeholder);
	}

	/** Detaches as the workbench does: in a new window of the perspective. */
	private IWorkbenchPartSite site() {
		EModelService models = new Fake().on("detach", args -> {
			detached.add(args[1] + "," + args[2] + " " + args[3] + "x" + args[4]);
			MWindow window = MBasicFactory.INSTANCE.createWindow();
			MPartStack newStack = MBasicFactory.INSTANCE.createPartStack();
			window.getChildren().add(newStack);
			newStack.getChildren().add((MStackElement) args[0]);
			perspective.getWindows().add(window);
			return null;
		}).as(EModelService.class);
		return new Fake().on("getService", args -> args[0] == MPart.class ? part : args[0] == EModelService.class ? models : null)
				.as(IWorkbenchPartSite.class);
	}

	@Test
	void detachesTheViewOnceOnTheScreen() {
		assertFalse(DesktopDetacher.isDetached(placeholder));
		assertSame(main, DesktopDetacher.window(placeholder));
		IWorkbenchPartSite site = site();
		assertTrue(DesktopDetacher.detach(site, new Rectangle(-1920, 0, 1920, 1040), "Claude Desktop"));
		assertEquals(List.of("-1920,0 1920x1040"), detached, "the work area of the screen of Eclipse");
		assertTrue(DesktopDetacher.isDetached(placeholder));
		MWindow window = DesktopDetacher.window(placeholder);
		assertEquals("Claude Desktop", window.getLabel());
		assertTrue(perspective.getWindows().contains(window));
		// Opened again, or restored by Eclipse: it stays where it is.
		assertFalse(DesktopDetacher.detach(site, new Rectangle(0, 0, 100, 100), "Claude Desktop"));
		assertEquals(1, detached.size());
	}

	@Test
	void detachesAPartWithoutPlaceholder() {
		MPart alone = MBasicFactory.INSTANCE.createPart();
		stack.getChildren().add(alone);
		assertSame(alone, DesktopDetacher.element(alone));
		assertSame(placeholder, DesktopDetacher.element(part));
		assertFalse(DesktopDetacher.isDetached(alone));
		assertFalse(DesktopDetacher.isDetached(MBasicFactory.INSTANCE.createPart()), "in no window");
	}

	@Test
	void needsTheModelOfTheWorkbench() {
		IWorkbenchPartSite site = new Fake().as(IWorkbenchPartSite.class);
		assertFalse(DesktopDetacher.detach(site, new Rectangle(0, 0, 100, 100), "Claude Desktop"));
	}
}
