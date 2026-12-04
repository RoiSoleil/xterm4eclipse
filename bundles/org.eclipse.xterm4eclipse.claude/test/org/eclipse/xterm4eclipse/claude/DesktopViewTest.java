package org.eclipse.xterm4eclipse.claude;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.e4.ui.model.application.MApplicationFactory;
import org.eclipse.e4.ui.model.application.ui.basic.MBasicFactory;
import org.eclipse.e4.ui.model.application.ui.basic.MPart;
import org.eclipse.e4.ui.model.application.ui.basic.MPartStack;
import org.eclipse.e4.ui.model.application.ui.basic.MTrimmedWindow;
import org.eclipse.e4.ui.model.application.ui.basic.MWindow;
import org.eclipse.e4.ui.workbench.modeling.EModelService;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IActionBars;
import org.eclipse.ui.IPartListener2;
import org.eclipse.ui.IViewSite;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.xterm4eclipse.Fake;
import org.eclipse.xterm4eclipse.TestWorkbench;
import org.eclipse.xterm4eclipse.claude.DesktopGeometry.Box;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The view with a stand-in for Claude Desktop: a window of another thread, with its own display,
 * as the window of another process is. The real window of Claude Desktop is never touched: it is only
 * looked for, read only.
 */
class DesktopViewTest {

	private static final Display DISPLAY = TestWorkbench.DISPLAY;

	/** A top-level window of another thread, which takes the place of the one of Claude Desktop. */
	static final class StandIn implements AutoCloseable {

		private final Thread thread;
		private Display display;
		private Shell shell;
		long hwnd;

		StandIn(int x, int y, int width, int height, boolean visible) throws InterruptedException {
			CountDownLatch open = new CountDownLatch(1);
			thread = new Thread(() -> {
				display = new Display();
				shell = new Shell(display, SWT.SHELL_TRIM);
				shell.setText("Claude");
				shell.setBounds(x, y, width, height);
				shell.open();
				shell.setVisible(visible);
				hwnd = DesktopView.handle(shell);
				open.countDown();
				while (!shell.isDisposed()) {
					if (!display.readAndDispatch()) {
						display.sleep();
					}
				}
				display.dispose();
			}, "Claude Desktop stand-in");
			thread.setDaemon(true);
			thread.start();
			assertTrue(open.await(10, TimeUnit.SECONDS));
		}

		DesktopWindow window() {
			return new DesktopWindow(hwnd, DesktopWindow.ELECTRON_CLASS, "Claude", true, false, false,
					ProcessHandle.current().pid(), "C:\\Program Files\\WindowsApps\\Claude_1_x64__p\\app\\claude.exe");
		}

		/** As the close button of Claude Desktop, which only hides its window. */
		void hide() {
			display.asyncExec(() -> shell.setVisible(false));
			display.wake();
		}

		@Override
		public void close() {
			if (!display.isDisposed()) {
				display.asyncExec(() -> shell.dispose());
				display.wake();
			}
			// A child of the view tells it that it is destroyed, and waits for the UI thread.
			TestWorkbench.await("the stand-in closed", () -> !thread.isAlive());
		}
	}

	@TempDir
	Path temp;
	private final List<DesktopView> views = new ArrayList<>();
	private final List<Shell> shells = new ArrayList<>();
	private final List<StandIn> standIns = new ArrayList<>();
	private final List<IPartListener2> partListeners = new ArrayList<>();
	private final List<List<String>> launched = new ArrayList<>();
	private Supplier<Optional<DesktopWindow>> previousFinder;
	private DesktopView.Launcher previousLauncher;
	private boolean previousSupported;
	/** What the finder finds. */
	private volatile StandIn found;
	/** The model of the workbench, for the tests that detach the view. */
	private Object part;
	private EModelService models;

	@BeforeEach
	void isolate() {
		previousFinder = DesktopView.finder;
		previousLauncher = DesktopView.launcher;
		previousSupported = DesktopView.supported;
		// Never the real Claude Desktop.
		DesktopView.finder = () -> Optional.ofNullable(found).map(StandIn::window);
		DesktopView.launcher = launched::add;
	}

	@AfterEach
	void restore() throws InterruptedException {
		for (DesktopView view : views) {
			view.dispose();
		}
		for (Shell shell : shells) {
			shell.dispose();
		}
		for (StandIn standIn : standIns) {
			standIn.close();
		}
		TestWorkbench.pump(50);
		DesktopView.finder = previousFinder;
		DesktopView.launcher = previousLauncher;
		DesktopView.supported = previousSupported;
		ChatPlugin.preferences().setToDefault(ChatPlugin.PREF_DESKTOP_PROGRAM);
	}

	private StandIn standIn() throws InterruptedException {
		return standIn(true);
	}

	private StandIn standIn(boolean visible) throws InterruptedException {
		StandIn standIn = new StandIn(120, 140, 640, 480, visible);
		standIns.add(standIn);
		return standIn;
	}

	private IViewSite site() {
		IWorkbenchPage page = new Fake().on("addPartListener", args -> partListeners.add((IPartListener2) args[0]))
				.on("removePartListener", args -> partListeners.remove(args[0])).as(IWorkbenchPage.class);
		MenuManager menu = new MenuManager();
		return new Fake().on("getPage", args -> page)
				.on("getActionBars", args -> new Fake().on("getMenuManager", a -> menu).as(IActionBars.class))
				.on("getService", args -> args[0] == MPart.class ? part : args[0] == EModelService.class ? models : null)
				.as(IViewSite.class);
	}

	/** Creates the view the way the workbench does, in a window. */
	private DesktopView create() throws Exception {
		DesktopView view = new DesktopView();
		view.init(site());
		Shell shell = new Shell(DISPLAY);
		shell.setLayout(new FillLayout());
		shell.setBounds(50, 50, 700, 600);
		Composite parent = new Composite(shell, SWT.NONE);
		view.createPartControl(parent);
		shell.open();
		shells.add(shell);
		views.add(view);
		return view;
	}

	private static Box client(DesktopView view) {
		return Win32.clientArea(DesktopView.handle(view.host), false);
	}

	/** Where the window of the stand-in is, in the view. */
	private static Box placed(DesktopView view, StandIn standIn) {
		int[] rect = Win32.windowRect(standIn.hwnd);
		Win32.user32().MapWindowPoints(0, DesktopView.handle(view.host), rect, 2);
		return Box.of(rect);
	}

	private static boolean embedded(DesktopView view, StandIn standIn) {
		return view.embedding != null && view.embedding.isAttached()
				&& Win32.user32().GetAncestor(standIn.hwnd, Win32.GA_PARENT) == DesktopView.handle(view.host);
	}

	private static long style(StandIn standIn) {
		return Win32.user32().GetWindowLongPtrW(standIn.hwnd, Win32.GWL_STYLE);
	}

	@Test
	void showsTheWindowInTheViewAndGivesItBack() throws Exception {
		assumeTrue(Win32.WINDOWS);
		StandIn standIn = standIn();
		found = standIn;
		long style = style(standIn);
		int[] bounds = Win32.windowRect(standIn.hwnd);
		DesktopView view = create();
		TestWorkbench.await("the window in the view", () -> embedded(view, standIn));
		assertTrue((style(standIn) & Win32.WS_CHILD) != 0);
		assertEquals(0, style(standIn) & Win32.WS_CAPTION, "no title bar of its own");
		TestWorkbench.await("the window over the whole view", () -> client(view).equals(placed(view, standIn)));
		Shell shell = view.host.getShell();
		shell.setSize(900, 500);
		TestWorkbench.await("the window resized with the view", () -> client(view).equals(placed(view, standIn)));
		// In pixels: the points of SWT scaled by the zoom of the screen.
		int zoom = view.host.getMonitor().getZoom();
		assertEquals(view.host.getClientArea().width * zoom / 100f, client(view).width(), 1f);
		shell.setMinimized(true);
		TestWorkbench.await("the window hidden", () -> !Win32.user32().IsWindowVisible(standIn.hwnd));
		shell.setMinimized(false);
		TestWorkbench.await("the window shown again", () -> Win32.user32().IsWindowVisible(standIn.hwnd));
		// The user activates the view: Claude Desktop gets the keyboard.
		partListeners.forEach(listener -> listener.partActivated(new Fake().on("getPart", a -> view)
				.as(org.eclipse.ui.IWorkbenchPartReference.class)));
		view.dispose();
		views.remove(view);
		assertNotEquals(DesktopView.handle(view.host), Win32.user32().GetAncestor(standIn.hwnd, Win32.GA_PARENT));
		assertEquals(style, style(standIn), "its styles");
		assertArrayEquals(bounds, Win32.windowRect(standIn.hwnd), "its place and its size");
		assertTrue(Win32.user32().IsWindowVisible(standIn.hwnd));
	}

	@Test
	void showsTheWindowOfTheNotificationAreaAndHidesItAgain() throws Exception {
		assumeTrue(Win32.WINDOWS);
		StandIn standIn = standIn(false);
		found = standIn;
		long style = style(standIn);
		DesktopView view = create();
		TestWorkbench.await("the hidden window shown in the view", () -> embedded(view, standIn)
				&& Win32.user32().IsWindowVisible(standIn.hwnd) && client(view).equals(placed(view, standIn)));
		view.dispose();
		views.remove(view);
		assertFalse(Win32.user32().IsWindowVisible(standIn.hwnd));
		assertEquals(style, style(standIn));
	}

	@Test
	void letsClaudeDesktopCloseToItsNotificationArea() throws Exception {
		assumeTrue(Win32.WINDOWS);
		StandIn standIn = standIn();
		found = standIn;
		DesktopView view = create();
		TestWorkbench.await("the window in the view", () -> embedded(view, standIn));
		TestWorkbench.pump(1200);
		standIn.hide();
		TestWorkbench.await("the window missed", () -> view.isMessageShown() && view.attach.isVisible());
		assertTrue((style(standIn) & Win32.WS_CHILD) == 0, "given back");
	}

	@Test
	void offersToAttachAgainWhenTheWindowIsGone() throws Exception {
		assumeTrue(Win32.WINDOWS);
		StandIn first = standIn();
		found = first;
		DesktopView view = create();
		TestWorkbench.await("the window in the view", () -> embedded(view, first));
		found = null;
		first.close();
		TestWorkbench.await("the window missed", () -> view.isMessageShown() && view.attach.isVisible());
		assertEquals("Claude Desktop was closed or restarted.", view.status.getText());
		StandIn second = standIn();
		found = second;
		view.attach.notifyListeners(SWT.Selection, null);
		TestWorkbench.await("the new window in the view", () -> embedded(view, second));
		// From the menu: back in its own window, then in the view again.
		MenuManager menu = (MenuManager) view.getViewSite().getActionBars().getMenuManager();
		action(menu, "&Release Claude Desktop").run();
		assertTrue(view.isMessageShown());
		assertTrue((style(second) & Win32.WS_CHILD) == 0);
		action(menu, "&Attach Claude Desktop").run();
		TestWorkbench.await("the window in the view again", () -> embedded(view, second));
	}

	private static org.eclipse.jface.action.IAction action(MenuManager menu, String text) {
		for (org.eclipse.jface.action.IContributionItem item : menu.getItems()) {
			if (item instanceof org.eclipse.jface.action.ActionContributionItem contribution
					&& text.equals(contribution.getAction().getText())) {
				return contribution.getAction();
			}
		}
		throw new AssertionError("No action " + text);
	}

	@Test
	void launchesClaudeDesktopAndWaitsForItsWindow() throws Exception {
		// Until the window is found, on every system.
		DesktopView.supported = true;
		DesktopView view = create();
		TestWorkbench.await("Claude Desktop missed", () -> view.launch.isVisible());
		assertEquals("Claude Desktop is not running.", view.status.getText());
		ChatPlugin.preferences().setValue(ChatPlugin.PREF_DESKTOP_PROGRAM, "D:\\Claude\\claude.exe");
		view.launch.notifyListeners(SWT.Selection, null);
		assertEquals(List.of(List.of("D:\\Claude\\claude.exe")), launched);
		assertFalse(view.launch.isVisible(), "waits for the window");
		TestWorkbench.pump(1500);
		assertEquals("Waiting for the window of Claude Desktop...", view.status.getText());
		assumeTrue(Win32.WINDOWS);
		StandIn standIn = standIn();
		found = standIn;
		TestWorkbench.await("the started window in the view", () -> embedded(view, standIn));
	}

	@Test
	void tellsWhenClaudeDesktopCannotStart() throws Exception {
		DesktopView.supported = true;
		DesktopView.launcher = command -> {
			throw new java.io.IOException("not found");
		};
		DesktopView view = create();
		TestWorkbench.await("Claude Desktop missed", () -> view.launch.isVisible());
		view.launch();
		assertEquals("Could not start Claude Desktop: not found", view.status.getText());
		assertTrue(view.launch.isVisible());
	}

	@Test
	void opensDetachedAndMaximizedAndTheWindowFollows() throws Exception {
		assumeTrue(Win32.WINDOWS);
		StandIn standIn = standIn();
		found = standIn;
		MPart modelPart = MBasicFactory.INSTANCE.createPart();
		MPartStack modelStack = MBasicFactory.INSTANCE.createPartStack();
		modelStack.getChildren().add(modelPart);
		MTrimmedWindow main = MBasicFactory.INSTANCE.createTrimmedWindow();
		main.getChildren().add(modelStack);
		MApplicationFactory.INSTANCE.createApplication().getChildren().add(main);
		part = modelPart;
		AtomicReference<Shell> detached = new AtomicReference<>();
		AtomicReference<MWindow> window = new AtomicReference<>();
		List<String> asked = new ArrayList<>();
		models = new Fake().on("detach", args -> {
			asked.add(args[1] + "," + args[2] + " " + args[3] + "x" + args[4]);
			// As the workbench: a window in the model, a shell for it, and the widgets of the part moved in.
			MWindow modelWindow = MBasicFactory.INSTANCE.createWindow();
			MPartStack newStack = MBasicFactory.INSTANCE.createPartStack();
			modelWindow.getChildren().add(newStack);
			newStack.getChildren().add(modelPart);
			window.set(modelWindow);
			Shell shell = new Shell(DISPLAY, SWT.SHELL_TRIM);
			shell.setLayout(new FillLayout());
			shell.setBounds((Integer) args[1], (Integer) args[2], (Integer) args[3], (Integer) args[4]);
			views.get(views.size() - 1).host.getParent().getParent().setParent(shell);
			shell.open();
			shells.add(shell);
			detached.set(shell);
			return null;
		}).as(EModelService.class);
		DesktopView view = create();
		TestWorkbench.await("the view in a window of its own", () -> detached.get() != null);
		Shell shell = detached.get();
		var screen = view.host.getMonitor().getClientArea();
		assertEquals(List.of(screen.x + "," + screen.y + " " + screen.width + "x" + screen.height), asked);
		assertEquals(shell, view.host.getShell());
		assertTrue(shell.getMaximized());
		assertEquals("Claude Desktop", shell.getText());
		assertEquals("Claude Desktop", window.get().getLabel());
		shell.layout(true, true);
		TestWorkbench.await("the window over the maximized view", () -> embedded(view, standIn)
				&& client(view).equals(placed(view, standIn)));
		shell.setMaximized(false);
		shell.setBounds(10, 10, 600, 400);
		shell.layout(true, true);
		TestWorkbench.await("the window resized with the restored view", () -> client(view).equals(placed(view, standIn)));
		assertTrue(client(view).width() < 600);
	}

	@Test
	void isOnlyForWindows() throws Exception {
		DesktopView.supported = false;
		DesktopView view = create();
		assertTrue(view.isMessageShown());
		assertEquals("Claude Desktop can only be shown in Eclipse on Windows.", view.status.getText());
		assertFalse(view.launch.isVisible());
		assertFalse(view.attach.isVisible());
	}

	@Test
	void startsTheInstalledClaudeDesktop() throws Exception {
		assertEquals(List.of("C:\\Claude\\claude.exe"), DesktopView.launchCommand(" C:\\Claude\\claude.exe ", null));
		assertEquals(List.of("explorer.exe", "shell:AppsFolder\\Other!App"), DesktopView.launchCommand("shell:AppsFolder\\Other!App", null));
		assertEquals(List.of("explorer.exe", DesktopView.MSIX_APPLICATION), DesktopView.launchCommand("", temp.toString()));
		assertEquals(List.of("explorer.exe", DesktopView.MSIX_APPLICATION), DesktopView.launchCommand(null, null));
		File installed = temp.resolve("AnthropicClaude\\claude.exe".replace('\\', File.separatorChar)).toFile();
		Files.createDirectories(installed.toPath().getParent());
		Files.writeString(installed.toPath(), "");
		assumeTrue(Win32.WINDOWS, "a path of Windows");
		assertEquals(List.of(installed.getPath()), DesktopView.launchCommand("", temp.toString()));
	}

	/** On this computer, read only: what the view would take, if Claude Desktop runs. */
	@Test
	void findsTheRealClaudeDesktopWithoutTouchingIt() {
		assumeTrue(Win32.WINDOWS);
		assertFalse(Win32.exists(0, 0));
		// A computer without Electron, as a runner of the CI, has no window to list.
		List<DesktopWindow> windows = Win32.topWindows();
		assertTrue(windows.stream().allMatch(window -> DesktopWindow.ELECTRON_CLASS.equals(window.className())));
		Optional<DesktopWindow> desktop = DesktopWindow.choose(windows);
		assumeTrue(desktop.isPresent(), "Claude Desktop does not run here");
		DesktopWindow window = desktop.get();
		System.out.println("Claude Desktop: " + window.title() + " of " + window.executable());
		assertTrue(DesktopWindow.isDesktopProgram(window.executable()) || window.executable() == null, window.executable());
		assertTrue(Win32.exists(window.hwnd(), window.pid()));
	}
}
