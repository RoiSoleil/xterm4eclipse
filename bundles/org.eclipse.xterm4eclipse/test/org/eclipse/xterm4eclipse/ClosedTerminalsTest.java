package org.eclipse.xterm4eclipse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;

import org.eclipse.e4.ui.model.application.MApplication;
import org.eclipse.e4.ui.model.application.MApplicationFactory;
import org.eclipse.e4.ui.model.application.ui.advanced.MAdvancedFactory;
import org.eclipse.e4.ui.model.application.ui.advanced.MPerspective;
import org.eclipse.e4.ui.model.application.ui.advanced.MPerspectiveStack;
import org.eclipse.e4.ui.model.application.ui.advanced.MPlaceholder;
import org.eclipse.e4.ui.model.application.ui.basic.MBasicFactory;
import org.eclipse.e4.ui.model.application.ui.basic.MPart;
import org.eclipse.e4.ui.model.application.ui.basic.MPartStack;
import org.eclipse.e4.ui.model.application.ui.basic.MTrimmedWindow;
import org.junit.jupiter.api.Test;

class ClosedTerminalsTest {

	private static MPart sharedPart(MTrimmedWindow window, String secondaryId) {
		MPart part = MBasicFactory.INSTANCE.createPart();
		part.setElementId(XtermView.ID + ':' + secondaryId);
		window.getSharedElements().add(part);
		return part;
	}

	private static MPlaceholder placeholder(MPartStack stack, MPart part, boolean shown) {
		MPlaceholder placeholder = MAdvancedFactory.INSTANCE.createPlaceholder();
		placeholder.setElementId(part.getElementId());
		placeholder.setRef(part);
		placeholder.setToBeRendered(shown);
		stack.getChildren().add(placeholder);
		return placeholder;
	}

	private static MPartStack stackIn(MPerspective perspective) {
		MPartStack stack = MBasicFactory.INSTANCE.createPartStack();
		perspective.getChildren().add(stack);
		return stack;
	}

	@Test
	void terminalsClosedEverywhereLeaveTheModel() {
		MApplication application = MApplicationFactory.INSTANCE.createApplication();
		MTrimmedWindow window = MBasicFactory.INSTANCE.createTrimmedWindow();
		application.getChildren().add(window);
		MPerspectiveStack perspectives = MAdvancedFactory.INSTANCE.createPerspectiveStack();
		window.getChildren().add(perspectives);
		MPerspective java = MAdvancedFactory.INSTANCE.createPerspective();
		MPerspective debug = MAdvancedFactory.INSTANCE.createPerspective();
		perspectives.getChildren().add(java);
		perspectives.getChildren().add(debug);
		MPartStack javaStack = stackIn(java);
		MPartStack debugStack = stackIn(debug);

		MPart open = sharedPart(window, "t1");
		placeholder(javaStack, open, true);
		MPart closed = sharedPart(window, "t2");
		MPlaceholder closedPlaceholder = placeholder(javaStack, closed, true);
		// Selected while it was open: the model refuses to select a hidden element.
		javaStack.setSelectedElement(closedPlaceholder);
		closedPlaceholder.setToBeRendered(false);
		// Closed in this perspective, still open in the other one.
		MPart elsewhere = sharedPart(window, "t3");
		MPlaceholder closedHere = placeholder(javaStack, elsewhere, false);
		placeholder(debugStack, elsewhere, true);
		// Another view, which is not a terminal.
		MPart console = MBasicFactory.INSTANCE.createPart();
		console.setElementId("org.eclipse.ui.console.ConsoleView:t2");
		window.getSharedElements().add(console);

		Set<String> left = ClosedTerminals.remove(application);

		assertEquals(Set.of("t1", "t3"), left);
		assertFalse(window.getSharedElements().contains(closed));
		assertFalse(javaStack.getChildren().contains(closedPlaceholder));
		assertNull(javaStack.getSelectedElement());
		assertTrue(window.getSharedElements().contains(open));
		assertTrue(window.getSharedElements().contains(elsewhere));
		assertTrue(javaStack.getChildren().contains(closedHere), "the terminal is still open in another perspective");
		assertTrue(window.getSharedElements().contains(console));
	}

	@Test
	void newTerminalsTakeTheFirstFreeId() {
		assertEquals("t1", XtermView.firstFreeId(Set.of()));
		assertEquals("t2", XtermView.firstFreeId(Set.of("t1", "t3")));
		assertEquals("t4", XtermView.firstFreeId(Set.of("t1", "t2", "t3", "t1700000000000")));
	}
}
