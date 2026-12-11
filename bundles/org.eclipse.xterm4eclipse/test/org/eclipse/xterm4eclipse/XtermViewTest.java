package org.eclipse.xterm4eclipse;

import static org.eclipse.xterm4eclipse.TestWorkbench.FOLDER;
import static org.eclipse.xterm4eclipse.TestWorkbench.M1;
import static org.eclipse.xterm4eclipse.TestWorkbench.OTHER_FOLDER;
import static org.eclipse.xterm4eclipse.TestWorkbench.await;
import static org.eclipse.xterm4eclipse.TestWorkbench.bashScript;
import static org.eclipse.xterm4eclipse.TestWorkbench.pump;
import static org.eclipse.xterm4eclipse.TestWorkbench.screen;
import static org.eclipse.xterm4eclipse.TestWorkbench.shellPath;
import static org.eclipse.xterm4eclipse.TestWorkbench.text;
import static org.eclipse.xterm4eclipse.TestWorkbench.type;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.Command;
import org.eclipse.core.commands.CommandManager;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ParameterizedCommand;
import org.eclipse.core.expressions.EvaluationContext;
import org.eclipse.core.expressions.IEvaluationContext;
import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.jface.action.ActionContributionItem;
import org.eclipse.jface.action.IAction;
import org.eclipse.e4.ui.model.application.ui.basic.MBasicFactory;
import org.eclipse.e4.ui.model.application.ui.basic.MPart;
import org.eclipse.e4.ui.workbench.IPresentationEngine;
import org.eclipse.jface.action.IMenuCreator;
import org.eclipse.jface.text.TextSelection;
import org.eclipse.jface.bindings.Binding;
import org.eclipse.jface.bindings.keys.KeyBinding;
import org.eclipse.jface.bindings.keys.KeySequence;
import org.eclipse.jface.text.Document;
import org.eclipse.jface.text.TextSelection;
import org.eclipse.core.runtime.IPath;
import org.eclipse.jface.util.LocalSelectionTransfer;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.StructuredSelection;
import org.eclipse.swt.SWT;
import org.eclipse.swt.browser.Browser;
import org.eclipse.swt.dnd.Clipboard;
import org.eclipse.swt.dnd.DND;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.dnd.Transfer;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IEditorDescriptor;
import org.eclipse.ui.ISelectionService;
import org.eclipse.ui.IURIEditorInput;
import org.eclipse.ui.ISources;
import org.eclipse.ui.IViewReference;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.IWorkbenchPartConstants;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.XMLMemento;
import org.eclipse.ui.services.IEvaluationService;
import org.eclipse.ui.services.IServiceLocator;
import org.eclipse.ui.texteditor.IDocumentProvider;
import org.eclipse.ui.texteditor.ITextEditor;
import org.eclipse.xterm4eclipse.workbench.Terminals;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Drives the real view: SWT browser, xterm.js and a shell in a PTY; only the workbench is faked. */
class XtermViewTest {

	private static final String SHELL = TestWorkbench.SHELL;

	private TestWorkbench workbench;
	private final List<Image> titleImages = new ArrayList<>();

	@BeforeEach
	void setUp() {
		workbench = new TestWorkbench();
		ShellProfiles.setDefaultCommandLine(SHELL);
	}

	@AfterEach
	void tearDown() {
		workbench.close();
		XtermPreferencePageTest.resetPreferences();
	}

	private XtermView open(XtermView view) throws Exception {
		view.addPropertyListener((source, property) -> {
			if (property == IWorkbenchPartConstants.PROP_TITLE) {
				try {
					titleImages.add(view.getTitleImage());
				} catch (RuntimeException e) {
					// No image set yet: the default one needs a running workbench.
				}
			}
		});
		workbench.open(view, null, null);
		await("shell prompt", () -> screen(view).contains("$"));
		// The icon of the shell, set when the view is created: the tests follow the changes.
		titleImages.clear();
		return view;
	}

	private XtermView open() throws Exception {
		return open(new XtermView());
	}

	private static void run(XtermView view, String command, String expected) {
		type(view, command + "\r");
		try {
			await("output of " + command, () -> screen(view).contains(expected));
		} catch (AssertionError e) {
			throw new AssertionError(e.getMessage() + ", expected " + expected + " on the screen:\n" + screen(view), e);
		}
	}

	@Test
	void typedCommandsRunInTheShell() throws Exception {
		XtermView view = open();
		assertEquals("bash", view.getPartName());
		run(view, "echo re$((40+2))sult-é", "re42sult-é");
		run(view, "echo $TERM_PROGRAM", "xterm4eclipse");
		view.browser.execute("javaBinary('echo binary-$((1+1))\\r')");
		await("binary input", () -> screen(view).contains("binary-2"));
		view.setFocus();
	}

	/**
	 * With Edge, creating a BrowserFunction waits in the UI thread for WebView2: one for all the java*
	 * functions, else opening a terminal froze the workbench for more than a second.
	 */
	@Test
	void thePageCallsJavaThroughASingleBrowserFunction() throws Exception {
		XtermView view = open();
		assertEquals(1, browserFunctions(view.browser).size());
		assertEquals("function", view.browser.evaluate("return typeof javaCall"));
		// each java* function that the page calls is defined
		Set<String> called = new TreeSet<>();
		Matcher matcher = Pattern.compile("\\b(java[A-Z]\\w*)\\(").matcher(XtermPlugin.resource("web/terminal.js"));
		while (matcher.find()) {
			called.add(matcher.group(1));
		}
		assertTrue(called.size() > 10, "java* functions called by the page: " + called);
		for (String name : called) {
			assertEquals("function", view.browser.evaluate("return typeof " + name), name);
		}
		assertNull(view.browser.evaluate("return javaCall('javaNoSuchFunction', 1)"));
		assertNull(view.browser.evaluate("return javaCall()"));
	}

	/**
	 * With Edge, a BrowserFunction created before WebView2 has started waits for it in the UI thread, a
	 * second or more when a terminal opens: it is created once the page is loaded.
	 */
	@Test
	void theBrowserFunctionIsCreatedOnceThePageIsLoaded() throws Exception {
		int[] created = { -1 };
		XtermView view = open(new XtermView() {
			@Override
			public void createPartControl(Composite parent) {
				super.createPartControl(parent);
				created[0] = browserFunctions(browser).size();
			}
		});

		assertEquals(0, created[0], "no BrowserFunction when the view is created");
		assertEquals(1, browserFunctions(view.browser).size());
		run(view, "echo after-$((2+3))", "after-5");
	}

	/**
	 * The browser takes its time to load the page, and a login shell such as Git Bash to print its first
	 * prompt: the shell starts while the page loads, at the size of the last terminal, and its output
	 * waits for the page.
	 */
	@Test
	void shellStartsWhileThePageLoads() throws Exception {
		// A first terminal tells the size of the next one.
		open();
		int[] early = new int[1];
		XtermView view = open(new XtermView() {
			@Override
			public void createPartControl(Composite parent) {
				super.createPartControl(parent);
				early[0] = shellsStarted();
			}
		});

		assertEquals(1, early[0], "shell started when the view is created");
		// The prompt, printed before the page could show it, is on the screen: open waits for it.
		run(view, "echo kept-$((40+2))", "kept-42");
		assertEquals(1, view.shellsStarted(), "the shell started early is the one of the page");
	}

	/** The output of a shell started at another size than the page is laid out for that size: a new shell replaces it. */
	@Test
	void shellStartedAtAnotherSizeThanThePageStartsAgain() throws Exception {
		XtermView.lastCols = 20;
		XtermView.lastRows = 5;
		int[] early = new int[1];
		XtermView view = open(new XtermView() {
			@Override
			public void createPartControl(Composite parent) {
				super.createPartControl(parent);
				early[0] = shellsStarted();
			}
		});

		assertEquals(1, early[0], "shell started when the view is created");
		assertEquals(2, view.shellsStarted(), "started again at the size of the page");
		Object rows = view.browser.evaluate("return document.querySelector('.xterm-rows').children.length");
		assertNotEquals(5, ((Number) rows).intValue());
		run(view, "echo rows=$(stty size | cut -d' ' -f1)", "rows=" + ((Number) rows).intValue());
	}

	/** A program may draw its screen at once or ask the terminal what it can do: only the page answers. */
	@Test
	void programsThatAreNotShellsWaitForThePage() throws Exception {
		ShellProfiles.setDefaultCommandLine("cat");
		XtermView.lastCols = 80;
		XtermView.lastRows = 24;
		boolean[] started = { true };
		XtermView view = new XtermView() {
			@Override
			public void createPartControl(Composite parent) {
				super.createPartControl(parent);
				started[0] = shellsStarted() > 0;
			}
		};
		workbench.open(view, null, null);

		assertFalse(started[0], "not started before the page is loaded");
		await("program started by the page", () -> view.shellsStarted() == 1);
		type(view, "echoed-by-cat\r");
		await("output", () -> screen(view).contains("echoed-by-cat\r\nechoed-by-cat") || screen(view).split("echoed-by-cat", -1).length > 2);
	}

	/** Without the size of a terminal to go by, the shell waits for the page. */
	@Test
	void firstShellWaitsForThePageWhenNoSizeIsKnown() throws Exception {
		XtermView.lastCols = 0;
		XtermView.lastRows = 0;
		boolean[] started = { true };
		XtermView view = open(new XtermView() {
			@Override
			public void createPartControl(Composite parent) {
				super.createPartControl(parent);
				started[0] = shellsStarted() > 0;
			}
		});

		assertFalse(started[0], "not started before the page is loaded");
		run(view, "echo after-$((2+3))", "after-5");
		assertTrue(XtermView.lastCols > 0 && XtermView.lastRows > 0, "size kept for the next terminal");
	}

	/** The BrowserFunctions of the browser, kept by SWT. */
	private static Map<?, ?> browserFunctions(Browser browser) {
		try {
			Field webBrowserField = Browser.class.getDeclaredField("webBrowser");
			webBrowserField.setAccessible(true);
			Object webBrowser = webBrowserField.get(browser);
			Field functionsField = Class.forName("org.eclipse.swt.browser.WebBrowser").getDeclaredField("functions");
			functionsField.setAccessible(true);
			return (Map<?, ?>) functionsField.get(webBrowser);
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
	}

	@Test
	void browserStaysHiddenUntilTheTerminalIsDrawn() throws Exception {
		// Far beyond the test timeout: only the page itself can reveal the browser.
		int timeout = XtermView.revealTimeoutMillis;
		XtermView.revealTimeoutMillis = 60000;
		try {
			XtermView view = new XtermView();
			workbench.activePart = view;
			workbench.open(view, null, null);
			assertFalse(view.browser.getVisible(), "no white page while loading");
			// Out of the view as well: SWT shows a hidden WebView2 again when it is resized.
			view.browser.getParent().setSize(400, 300);
			view.browser.getParent().layout(true);
			Rectangle area = view.browser.getParent().getClientArea();
			assertFalse(view.browser.getBounds().intersects(area), "out of the view: " + view.browser.getBounds());
			assertEquals(area.width, view.browser.getBounds().width, "the columns of the view");
			await("terminal revealed", () -> view.browser.getVisible());
			assertEquals(area, view.browser.getBounds(), "fills the view");
			assertNotEquals("", String.valueOf(view.browser.evaluate("return document.body.style.backgroundColor")),
					"themed before being shown");
			await("shell prompt", () -> screen(view).contains("$"));
		} finally {
			XtermView.revealTimeoutMillis = timeout;
		}
	}

	@Test
	void browserIsRevealedAnywayWhenThePageStaysSilent() throws Exception {
		int timeout = XtermView.revealTimeoutMillis;
		XtermView.revealTimeoutMillis = 0;
		try {
			XtermView view = new XtermView();
			workbench.open(view, null, null);
			// The deadline reveals it, whether the page has said it is ready or not.
			await("revealed by the deadline", () -> view.browser.getVisible(), 1000);
			await("shell prompt", () -> screen(view).contains("$"));
		} finally {
			XtermView.revealTimeoutMillis = timeout;
		}
	}

	@Test
	void shellFollowsTheSizeOfTheView() throws Exception {
		XtermView view = open();
		type(view, "stty size\r");
		await("size", () -> screen(view).matches("(?s).*\\n\\d+ \\d+\\s.*"));
		workbench.shells.get(0).setSize(1000, 600);
		pump(800);
		Object columns = view.browser.evaluate("return document.querySelector('.xterm-rows > div').parentElement.children.length");
		String expected = "rows=" + ((Number) columns).intValue();
		// Git Bash may lose a key typed while it takes a resize of the pseudo console of Windows: the
		// line is cleared (Ctrl+U) and typed again until the command runs.
		for (int attempt = 0; attempt < 3 && !screen(view).contains("\n" + expected); attempt++) {
			type(view, "\u0015echo rows=$(stty size | cut -d' ' -f1)\r");
			try {
				await("output", () -> screen(view).contains("\n" + expected), 5000);
			} catch (AssertionError e) {
				// Typed again.
			}
		}
		assertTrue(screen(view).contains("\n" + expected), screen(view));
	}

	@Test
	void shellStartsInTheSelectedProject() throws Exception {
		IProject project = new Fake().on("getLocation", args -> org.eclipse.core.runtime.Path.fromOSString(FOLDER.getPath()))
				.as(IProject.class);
		workbench.selection = new StructuredSelection(new Fake().on("getProject", args -> project).as(IResource.class));
		XtermView view = open();
		run(view, "echo in=$PWD", "in=" + shellPath(FOLDER));
	}

	@Test
	void tellsTheOtherPlugInsWhereTheShellIs() throws Exception {
		IProject project = new Fake().on("getLocation", args -> org.eclipse.core.runtime.Path.fromOSString(FOLDER.getPath()))
				.as(IProject.class);
		workbench.selection = new StructuredSelection(new Fake().on("getProject", args -> project).as(IResource.class));
		XtermView view = open();
		assertEquals(FOLDER.getCanonicalFile(), Terminals.directoryOf(view).getCanonicalFile(), "where it started");
		type(view, "cd " + shellPath(OTHER_FOLDER) + "\r");
		await("cd", () -> {
			try {
				return OTHER_FOLDER.getCanonicalFile().equals(Terminals.directoryOf(view).getCanonicalFile());
			} catch (java.io.IOException e) {
				return false;
			}
		});
		assertNull(Terminals.directoryOf(new Fake().as(IWorkbenchPart.class)), "not a terminal");
	}

	@Test
	void shellStartsInTheProjectOfTheActiveEditor() throws Exception {
		IProject project = new Fake().on("getLocation", args -> org.eclipse.core.runtime.Path.fromOSString(FOLDER.getPath()))
				.as(IProject.class);
		IResource file = new Fake().on("getProject", args -> project).as(IResource.class);
		IEditorInput input = new Fake().on("getAdapter", args -> args[0] == IResource.class ? file : null)
				.as(IEditorInput.class);
		workbench.page.on("getActiveEditor", args -> new Fake().on("getEditorInput", a -> input).as(IEditorPart.class));
		// The selection of an editor is its text, not a resource.
		workbench.selection = new TextSelection(0, 0);
		XtermView view = open();
		run(view, "echo in=$PWD", "in=" + shellPath(FOLDER));
	}

	@Test
	void shellStartsInTheFolderOfAnEditedFileOutsideOfTheWorkspace() throws Exception {
		IURIEditorInput input = new Fake().on("getURI", args -> new File(OTHER_FOLDER, "no-such-file.txt").toURI())
				.as(IURIEditorInput.class);
		workbench.page.on("getActiveEditor", args -> new Fake().on("getEditorInput", a -> input).as(IEditorPart.class));
		XtermView view = open();
		run(view, "echo in=$PWD", "in=" + shellPath(OTHER_FOLDER));

		assertEquals(OTHER_FOLDER, XtermView.directoryOf(input));
		assertNull(XtermView.directoryOf(new Fake().on("getURI", args -> java.net.URI.create("http://example.org/a.txt"))
				.as(IURIEditorInput.class)));
		assertNull(XtermView.directoryOf(new Fake().on("getURI", args -> java.net.URI.create("file://server/a.txt"))
				.as(IURIEditorInput.class)));
		assertNull(XtermView.directoryOf(new Fake().as(IURIEditorInput.class)));
	}

	@Test
	void showInXtermFromAnEditorOpensTheFolderOfItsFile() throws Exception {
		List<XtermView> opened = new ArrayList<>();
		workbench.page.on("showView", args -> {
			try {
				XtermView view = new XtermView();
				workbench.open(view, (String) args[1], null);
				opened.add(view);
			} catch (Exception e) {
				throw new AssertionError(e);
			}
			return null;
		});
		IURIEditorInput input = new Fake().on("getURI", args -> new File(FOLDER, "file.txt").toURI())
				.as(IURIEditorInput.class);
		IEvaluationContext state = new Fake().on("getVariable", args -> ISources.ACTIVE_MENU_SELECTION_NAME.equals(args[0])
				? new TextSelection(0, 0)
				: ISources.ACTIVE_EDITOR_INPUT_NAME.equals(args[0]) ? input : null).as(IEvaluationContext.class);
		IEvaluationService evaluation = new Fake().on("getCurrentState", args -> state).as(IEvaluationService.class);
		IWorkbenchWindow window = new Fake().on("getActivePage", args -> workbench.page.as(IWorkbenchPage.class)).as(IWorkbenchWindow.class);
		ShowInXtermMenu contribution = new ShowInXtermMenu();
		contribution.initialize(new Fake()
				.on("getService", args -> args[0] == IEvaluationService.class ? evaluation : window)
				.as(IServiceLocator.class));
		Menu menu = new Menu(new Shell(TestWorkbench.DISPLAY));
		contribution.fill(menu, 0);
		int bash = bashIndex(ShellProfiles.detect());
		menu.getItem(bash).notifyListeners(SWT.Selection, new Event());
		assertEquals(1, opened.size());
		await("shell prompt", () -> screen(opened.get(0)).contains("$"));
		run(opened.get(0), "echo editor-in=$PWD", "editor-in=" + shellPath(FOLDER));
		menu.getShell().dispose();
	}

	@Test
	void selectionWithoutResourceStartsInTheHomeDirectory() throws Exception {
		workbench.selection = new StructuredSelection("not a resource");
		XtermView view = open();
		run(view, "echo in=$PWD", "in=" + shellPath(new File(System.getProperty("user.home")).getCanonicalFile()));
	}

	@Test
	void exitClosesTheView() throws Exception {
		XtermView view = open();
		type(view, "exit\r");
		await("view closed", () -> workbench.page.count("hideView") == 1);
	}

	/** It may end before its start is over: the view still closes. */
	@Test
	void programThatEndsAtOnceClosesTheView() throws Exception {
		ShellProfiles.setDefaultCommandLine(bashScript("exit 0"));
		workbench.open(new XtermView(), null, null);
		await("view closed", () -> workbench.page.count("hideView") == 1);
	}

	@Test
	void shellThatFailsImmediatelyKeepsTheViewOpenWithItsError() throws Exception {
		ShellProfiles.setDefaultCommandLine(bashScript("echo broken; exit 3"));
		XtermView view = new XtermView();
		workbench.open(view, null, null);
		await("exit message", () -> screen(view).contains("Process exited with code 3"));
		assertTrue(screen(view).contains("broken"));
		assertEquals(0, workbench.page.count("hideView"));
		// Typing does nothing in a terminal that has ended, except Enter, which starts it again.
		type(view, "ignored");

		// Without a live shell the directory announced through OSC 7 is the one remembered.
		// evaluate, not execute: the Edge of Windows runs a script later.
		view.browser.evaluate("javaDirectory('file://" + OTHER_FOLDER.toURI().getPath()
				+ "'); javaDirectory('/does/not/exist'); javaDirectory('')");
		XMLMemento memento = XMLMemento.createWriteRoot("view");
		view.saveState(memento);
		assertEquals(OTHER_FOLDER.getPath(), memento.getString("directory"));
	}

	@Test
	void programThatFailsKeepsItsViewAndStartsAgainOnEnter() throws Exception {
		// Like Claude Code ending with an error after a while: its message must stay readable.
		ShellProfiles.setDefaultCommandLine(bashScript("sleep 2.5; echo crashed-$$; exit 4"));
		XtermView view = new XtermView();
		workbench.open(view, null, null);
		await("exit message", () -> screen(view).contains("Process exited with code 4. Press Enter to restart it."));
		assertTrue(screen(view).contains("crashed-"));
		pump(300);
		assertEquals(0, workbench.page.count("hideView"));
		type(view, "x");
		pump(200);
		assertFalse(screen(view).contains("[Restarted]"), "only Enter starts it again");
		type(view, "\r");
		await("started again", () -> text(view).contains("[Restarted]"));
		await("ended again", () -> text(view).split("Process exited with code 4", -1).length == 3);
	}

	@Test
	void shellLeftWithTheErrorCodeOfItsLastCommandClosesTheView() throws Exception {
		XtermView view = open();
		pump(2100);
		type(view, "false; exit\r");
		await("view closed", () -> workbench.page.count("hideView") == 1);

		assertTrue(XtermView.keepsViewOpen(1, 500, "/bin/bash"), "failed at once");
		assertFalse(XtermView.keepsViewOpen(1, 5000, "/bin/bash"), "a shell left by the user");
		assertFalse(XtermView.keepsViewOpen(0, 5000, "/bin/zsh -l -i -c claude"), "a program that ended well");
		assertTrue(XtermView.keepsViewOpen(1, 5000, "/bin/zsh -l -i -c claude"), "a program that failed");
	}

	@Test
	void closingAViewWhileACommandRunsLeavesNoDirtyPartToSaveAtExit() throws Exception {
		MPart part = MBasicFactory.INSTANCE.createPart();
		workbench.nextPart = part;
		XtermView view = open();
		type(view, "sleep 30\r");
		await("running", view::isDirty);
		part.setDirty(true);

		view.dispose();
		workbench.views.clear();

		assertFalse(part.isDirty());
	}

	@Test
	void restartStartsAFreshShellInTheSameDirectory() throws Exception {
		boolean[] confirm = {false};
		int[] asked = {0};
		XtermView view = open(new XtermView() {
			@Override
			boolean confirmRestart() {
				asked[0]++;
				return confirm[0];
			}
		});
		run(view, "cd '" + shellPath(FOLDER) + "' && X=set && echo ready", "ready\n");
		// On Windows the command is over at the next prompt, a moment after its output.
		await("back at the prompt", () -> !view.isDirty());
		menuAction("Restart").run();
		await("restarted", () -> text(view).contains("[Restarted]"));
		await("new prompt", () -> text(view).substring(text(view).indexOf("[Restarted]")).contains("$"));
		run(view, "echo x=$X in $PWD", "x= in " + shellPath(FOLDER));
		assertEquals(0, asked[0], "nothing ran: no question");

		// A command runs: the user is asked first.
		type(view, "sleep 30\r");
		await("running", view::isDirty);
		view.restart();
		assertEquals(1, asked[0]);
		assertTrue(view.isDirty(), "kept");
		confirm[0] = true;
		view.restart();
		assertEquals(2, asked[0]);
		await("restarted again", () -> text(view).split("\\[Restarted\\]", -1).length == 3);
		assertFalse(view.isDirty());
	}

	/**
	 * Real keys, posted to the display: the WebKitGTK of SWT kept Escape from the page. Posting keys
	 * needs X11 (macOS asks for a permission); the other browsers give Escape to the page.
	 */
	@Test
	@org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.LINUX)
	void escapeTabAndEnterOfTheKeyboardGoToTheProgram() throws Exception {
		XtermView view = open();
		type(view, "cat -v\r");
		await("program running", view::isDirty);
		workbench.shells.get(0).forceActive();
		view.browser.setFocus();
		pump(500);
		// Real keys of the keyboard, through SWT: not events made up in the page.
		for (int key : new int[] {SWT.ESC, SWT.TAB}) {
			pressKey(key, 0);
		}
		pressKey(SWT.TAB, SWT.SHIFT);
		pressKey(SWT.CR, 0);
		// cat -v shows Escape as ^[ and Shift+Tab as ^[[Z, the tab between them as spaces.
		await("keys received", () -> screen(view).matches("(?s).*\\^\\[ +\\^\\[\\[Z.*"));

		// Escape closes the find bar, and then only that.
		pressKey(SWT.CR, 0);
		pump(500);
		int escapes = screen(view).split("\\^\\[", -1).length;
		view.browser.evaluate("xtermFind(); return true;");
		await("find bar", () -> Boolean.TRUE.equals(view.browser.evaluate("return document.getElementById('find').classList.contains('open')")));
		pressKey(SWT.ESC, 0);
		await("find bar closed", () -> Boolean.FALSE.equals(view.browser.evaluate("return document.getElementById('find').classList.contains('open')")));
		pressKey(SWT.CR, 0);
		pump(500);
		assertEquals(escapes, screen(view).split("\\^\\[", -1).length, "no Escape for the program");
		type(view, "\u0003");
	}

	/** The keys of the keyboard, through SWT and the browser, reach a program as in an xterm. */
	@Test
	@org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.LINUX)
	void keysOfTheKeyboardReachTheProgramAsInAnXterm() throws Exception {
		XtermView view = open();
		// Raw: every key as it comes, Ctrl+C or Ctrl+Z included.
		type(view, "stty raw -echo; timeout 20 cat -v; stty sane\r");
		await("program running", view::isDirty);
		workbench.shells.get(0).forceActive();
		view.browser.setFocus();
		pump(500);
		int[][] keys = {{SWT.ARROW_UP, 0}, {SWT.ARROW_LEFT, SWT.CTRL}, {SWT.HOME, 0}, {SWT.END, 0}, {SWT.PAGE_UP, 0},
				{SWT.PAGE_DOWN, 0}, {SWT.DEL, 0}, {SWT.BS, 0}, {SWT.F1, 0}, {SWT.F5, 0}, {SWT.INSERT, 0}, {'x', SWT.ALT},
				{'c', SWT.CTRL}, {'z', SWT.CTRL}, {'r', SWT.CTRL}, {'l', SWT.CTRL}, {'d', SWT.CTRL}, {SWT.ESC, 0}};
		for (int[] key : keys) {
			pressKey(key[0], key[1]);
		}
		await("keys received", () -> screen(view).contains(
				"^[[A^[[1;5D^[[H^[[F^[[5~^[[6~^[[3~^?^[OP^[[15~^[[2~^[x^C^Z^R^L^D^["));
	}

	private static void pressKey(int key, int modifier) {
		Display display = TestWorkbench.DISPLAY;
		if (modifier != 0) {
			post(display, SWT.KeyDown, modifier, 0);
		}
		int character = key == SWT.TAB ? '\t' : key == SWT.CR ? '\r' : key == SWT.ESC ? 27 : key == SWT.BS ? 8
				: key == SWT.DEL ? 127 : key < 0x10000 && key >= ' ' ? key : 0;
		post(display, SWT.KeyDown, key, character);
		post(display, SWT.KeyUp, key, character);
		if (modifier != 0) {
			post(display, SWT.KeyUp, modifier, 0);
		}
		pump(100);
	}

	private static void post(Display display, int type, int keyCode, int character) {
		Event event = new Event();
		event.type = type;
		event.keyCode = keyCode;
		event.character = (char) character;
		assertTrue(display.post(event), "key posted");
	}

	@Test
	void unknownShellIsReportedInTheTerminal() throws Exception {
		ShellProfiles.setDefaultCommandLine("/nonexistent/xterm-shell");
		XtermView view = new XtermView();
		workbench.open(view, null, null);
		await("error message", () -> screen(view).contains("Could not start the shell"));
		assertTrue(screen(view).contains("Press Enter to try again."));
		type(view, "\r");
		await("tried again", () -> text(view).split("Could not start the shell", -1).length == 3);
		assertEquals("xterm-shell", view.getPartName());
	}

	@Test
	void bellMarksTheTabUntilTheUserComesBack() throws Exception {
		XtermView view = open();
		run(view, "printf '\\a'; echo rang", "rang");
		await("done icon", () -> titleImages.size() == 1);
		Image done = titleImages.get(0);
		assertEquals(1, workbench.progress.count("warnOfContentChange"), "inactive tab is highlighted");
		assertEquals(0, workbench.page.count("activate"), "focus is not stolen by default");

		type(view, " ");
		await("idle icon after typing", () -> titleImages.size() == 2);
		Image idle = titleImages.get(1);
		assertNotSame(done, idle);

		// Desktop notification sequence, as sent by Claude Code; a progress report is not one.
		workbench.activePart = view;
		run(view, "printf '\\033]9;4;1;50\\007'; echo progress", "progress");
		pump(300);
		assertEquals(2, titleImages.size());
		run(view, "printf '\\033]9;finished\\007'; printf '\\033]777;notify;a;b\\007'; echo notified", "notified");
		await("done icon again", () -> titleImages.size() >= 3);
		assertSame(done, titleImages.get(2));
		assertEquals(1, workbench.progress.count("warnOfContentChange"), "active tab needs no highlight");

		workbench.partListeners.get(0).partActivated(workbench.reference(view));
		assertSame(idle, titleImages.get(titleImages.size() - 1));
	}

	@Test
	void progressOfAProgramShowsTheTabAsBusy() throws Exception {
		XtermView view = open();
		run(view, "printf '\\033]9;4;1;20\\007'; echo p1", "p1\n");
		await("busy", () -> workbench.progress.count("incrementBusy") == 1);
		run(view, "printf '\\033]9;4;1;60\\007\\033]9;4;3\\007\\033]9;4;4;60\\007'; echo p2", "p2\n");
		pump(300);
		assertEquals(1, workbench.progress.count("incrementBusy"), "still the same progress");
		run(view, "printf '\\033]9;4;0;0\\007'; echo p3", "p3\n");
		await("done", () -> workbench.progress.count("decrementBusy") == 1);
		run(view, "printf '\\033]9;4;2;50\\007\\033]9;4;x\\007'; echo p4", "p4\n");
		pump(300);
		assertEquals(1, workbench.progress.count("incrementBusy"), "an error or a wrong state is no progress");
		assertEquals(0, workbench.progress.count("warnOfContentChange"), "progress is not a notification");

		// A program that ends, or a terminal that closes, stops showing progress.
		run(view, "printf '\\033]9;4;3\\007'; echo p5", "p5\n");
		await("busy again", () -> workbench.progress.count("incrementBusy") == 2);
		type(view, "exit\r");
		await("done at the end", () -> workbench.progress.count("decrementBusy") == 2);
	}

	@Test
	void finishedCommandTakesTheFocusWhenTheUserAskedForIt() throws Exception {
		XtermPlugin.preferences().setValue(XtermPlugin.PREF_FOCUS_ON_FINISH, true);
		XtermView view = open();
		run(view, "printf '\\a'; echo rang", "rang");
		await("view activated", () -> workbench.page.count("activate") == 1);
		assertEquals(0, workbench.progress.count("warnOfContentChange"));

		// Already in front: nothing to activate.
		workbench.activePart = view;
		run(view, "printf '\\a'; echo again", "again");
		pump(300);
		assertEquals(1, workbench.page.count("activate"));
	}

	@Test
	void programThatKeepsRunningTakesTheFocusWhenItsWorkGoesQuiet() throws Exception {
		// Like Claude Code answering a prompt: output flows for a few seconds, then the program waits.
		XtermPlugin.preferences().setValue(XtermPlugin.PREF_FOCUS_ON_FINISH, true);
		XtermView view = open();
		type(view, "sh -c 'for i in $(seq 45); do printf .; sleep 0.1; done; echo quiet; sleep 30'\r");
		await("work in progress", () -> screen(view).contains("....."));
		assertEquals(0, workbench.page.count("activate"));
		// The user switches to another view shortly before the end: the terminal reports the loss of
		// focus to the program, which is not typing.
		pump(2800);
		type(view, "\u001b[O");
		await("view activated once quiet", () -> workbench.page.count("activate") == 1);
		assertTrue(screen(view).contains("quiet"), "not before the output stopped");
		assertNotSame(titleImages.get(0), titleImages.get(titleImages.size() - 1), "done icon after the running one");

		// Coming back to a program that still runs shows it as running again.
		workbench.partListeners.get(0).partActivated(workbench.reference(view));
		assertSame(titleImages.get(0), titleImages.get(titleImages.size() - 1));
		type(view, "\u0003");
	}

	@Test
	void shortOutputAndTypingAreNotMistakenForFinishedWork() throws Exception {
		XtermPlugin.preferences().setValue(XtermPlugin.PREF_FOCUS_ON_FINISH, true);
		XtermView view = open();
		// A program that prints briefly, then echoes what the user types for a few seconds.
		type(view, "sh -c 'echo started; sleep 8'\r");
		await("started", () -> screen(view).contains("started\n"));
		for (int i = 0; i < 25; i++) {
			type(view, "x");
			pump(150);
		}
		pump(2500);
		assertEquals(0, workbench.page.count("activate"), "neither the short output nor the echo is work");
		await("end of the command", () -> workbench.page.count("activate") == 1);
	}

	@Test
	void historyIsNotRestoredWhenTheUserDisabledIt() throws Exception {
		XtermView view = open();
		run(view, "echo marker-$((6*7))", "marker-42");
		XMLMemento memento = XMLMemento.createWriteRoot("view");
		workbench.closing = true;
		view.saveState(memento);
		Path saved = XtermPlugin.stateDirectory().resolve("main.screen");
		assertTrue(Files.isRegularFile(saved));

		// Disabled after a screen was saved: it is neither shown again nor kept on disk.
		XtermPlugin.preferences().setValue(XtermPlugin.PREF_RESTORE_HISTORY, false);
		XtermView restored = new XtermView();
		workbench.open(restored, null, memento);
		await("shell prompt", () -> screen(restored).contains("$"));
		pump(300);
		assertFalse(screen(restored).contains("marker-42"));
		assertFalse(screen(restored).contains("History restored"));
		restored.saveState(XMLMemento.createWriteRoot("view"));
		assertFalse(Files.exists(saved));
		assertEquals(SHELL, memento.getString("shell"), "shell and directory are still restored");
	}

	@Test
	void endOfALongCommandIsSignalled() throws Exception {
		XtermView view = open();
		type(view, "sleep 2\r");
		await("running then done icons", () -> titleImages.size() >= 2);
		assertNotSame(titleImages.get(0), titleImages.get(1));
		assertEquals(1, workbench.progress.count("warnOfContentChange"));
	}

	@Test
	void eclipseKeyBindingsAreSuspendedWhileTheTerminalIsActive() throws Exception {
		XtermView view = open();
		workbench.partListeners.get(0).partActivated(workbench.reference(null));
		workbench.partListeners.get(0).partDeactivated(workbench.reference(null));
		assertEquals(0, workbench.bindings.count("setKeyFilterEnabled"));

		workbench.partListeners.get(0).partActivated(workbench.reference(view));
		workbench.partListeners.get(0).partActivated(workbench.reference(view));
		assertEquals(1, workbench.bindings.count("setKeyFilterEnabled"));
		workbench.partListeners.get(0).partDeactivated(workbench.reference(view));
		assertEquals(2, workbench.bindings.count("setKeyFilterEnabled"));

		// Closing the active terminal gives the key bindings back.
		workbench.partListeners.get(0).partActivated(workbench.reference(view));
		view.dispose();
		workbench.views.clear();
		assertEquals(4, workbench.bindings.count("setKeyFilterEnabled"));
		assertTrue(workbench.partListeners.isEmpty());
		assertTrue(workbench.themeListeners.isEmpty());
	}

	@Test
	void tabShowsTheIconOfTheShellWithABadgeForItsActivity() throws Exception {
		XtermView view = open();
		Image idle = view.getTitleImage();
		// bash, or Git Bash on Windows.
		String icon = ShellProfiles.iconOf(SHELL);
		assertImage(XtermPlugin.image(icon), idle, true);
		type(view, "sleep 2\r");
		await("running badge", () -> view.getTitleImage() != idle);
		Image running = view.getTitleImage();
		assertImage(idle, running, false);
		assertEquals(idle.getBounds(), running.getBounds(), "same size, the badge is drawn over the icon");
		await("done badge", () -> view.getTitleImage() != running);
		assertImage(running, view.getTitleImage(), false);

		// The model of the tab has the icon of the shell too: the one shown before the part is created,
		// after a restart, and kept in the layout of the workbench.
		MPart tab = workbench.parts.get(0);
		await("icon in the model of the tab", () -> ("platform:/plugin/org.eclipse.xterm4eclipse/" + icon).equals(tab.getIconURI()));
		assertSame(view.getTitleImage(), tab.getTransientData().get(IPresentationEngine.OVERRIDE_ICON_IMAGE_KEY));

		// Other programs show their own icon, for example PowerShell; one that is not known, the icon
		// of a shell, unless an extension knows it.
		assertEquals("icons/shells/shell.png", ShellProfiles.iconOf("/bin/zsh -l -i -c claude"));
		assertEquals("icons/shells/powershell.png", ShellProfiles.iconOf("\"C:\\Program Files\\PowerShell\\7\\pwsh.exe\""));
		assertEquals("icons/shells/gitbash.png", ShellProfiles.iconOf("\"C:\\Program Files\\Git\\bin\\bash.exe\" --login -i"));
		assertEquals("icons/shells/gitbash.png", ShellProfiles.iconOf("C:/Git/usr/bin/bash.exe"));
		assertEquals("icons/shells/bash.png", ShellProfiles.iconOf("/usr/bin/bash -l"));
		assertEquals("icons/shells/shell.png", ShellProfiles.iconOf("/usr/bin/nu"));
		assertEquals("icons/shells/shell.png", ShellProfiles.iconOf(""));
	}

	private static void assertImage(Image expected, Image actual, boolean same) {
		ImageData a = expected.getImageData();
		ImageData b = actual.getImageData();
		boolean equal = a.width == b.width && a.height == b.height && java.util.Arrays.equals(a.data, b.data);
		assertEquals(same, equal, same ? "same picture" : "different pictures");
	}

	@Test
	void titleSetByTheShellNamesTheTab() throws Exception {
		XtermView view = open();
		run(view, "printf '\\033]0;my title\\007'; echo ok1", "ok1");
		await("title", () -> view.getPartName().equals("my title"));
		assertEquals("my title", view.getTitleToolTip());
		String longTitle = "a-very-long-title-that-does-not-fit-in-a-tab-0123456789";
		run(view, "printf '\\033]0;" + longTitle + "\\007'; echo ok2", "ok2");
		await("long title", () -> view.getPartName().startsWith("\u2026"));
		assertEquals(31, view.getPartName().length());
		assertTrue(longTitle.endsWith(view.getPartName().substring(1)));
	}

	@Test
	void renamedTerminalKeepsItsNameAcrossTitlesAndRestarts() throws Exception {
		String[] answer = {null};
		XtermView view = open(new XtermView() {
			@Override
			String askName(String current) {
				assertEquals("bash", current);
				return answer[0];
			}
		});
		IAction rename = menuAction("Rename");
		rename.run();
		assertEquals("bash", view.getPartName(), "cancelled");
		answer[0] = "  build server ";
		rename.run();
		assertEquals("build server", view.getPartName());

		// The titles of the programs only go to the tool tip now.
		run(view, "printf '\\033]0;program title\\007'; echo ok", "ok\n");
		await("tool tip", () -> "program title".equals(view.getTitleToolTip()));
		assertEquals("build server", view.getPartName());

		XMLMemento memento = XMLMemento.createWriteRoot("view");
		view.saveState(memento);
		assertEquals("build server", memento.getString("name"));
		workbench.closing = true;
		XtermView restored = new XtermView();
		workbench.open(restored, "second", memento);
		assertEquals("build server", restored.getPartName());

		// An empty name gives the automatic one back.
		view.rename(" ");
		assertEquals("bash", view.getPartName());
		XMLMemento cleared = XMLMemento.createWriteRoot("view");
		view.saveState(cleared);
		assertNull(cleared.getString("name"));
	}

	@Test
	void shellsGetTheEnvironmentVariablesOfThePreferences() throws Exception {
		XtermPlugin.preferences().setValue(XtermPlugin.PREF_ENVIRONMENT, "XTERM_TEST=from-${HOME}\n-XTERM_ABSENT");
		XtermView view = open();
		run(view, "echo \"$XTERM_TEST\"", "from-" + System.getenv("HOME") + "\n");
	}

	@Test
	void appearanceFollowsThePreferences() throws Exception {
		XtermView view = open();
		String defaults = options(view);
		assertTrue(defaults.contains("\"scrollback\":10000"), defaults);
		assertTrue(defaults.contains("\"cursorStyle\":\"block\""), defaults);
		assertTrue(defaults.contains("\"cursorBlink\":true"), defaults);
		assertTrue(defaults.contains("\"macOptionIsMeta\":false"), defaults);

		// Changed while the terminal is open: applied at once.
		XtermPlugin.preferences().setValue(XtermPlugin.PREF_FONT_FAMILY, "Fira Code");
		XtermPlugin.preferences().setValue(XtermPlugin.PREF_FONT_SIZE, 15);
		XtermPlugin.preferences().setValue(XtermPlugin.PREF_SCROLLBACK, 50);
		XtermPlugin.preferences().setValue(XtermPlugin.PREF_CURSOR_STYLE, "underline");
		XtermPlugin.preferences().setValue(XtermPlugin.PREF_CURSOR_BLINK, false);
		XtermPlugin.preferences().setValue(XtermPlugin.PREF_MAC_OPTION_IS_META, true);
		await("applied", () -> options(view).contains("\"cursorStyle\":\"underline\""));
		String changed = options(view);
		assertTrue(changed.contains("\"fontFamily\":\"'Fira Code', 'DejaVu Sans Mono', monospace\""), changed);
		assertTrue(changed.contains("\"fontSize\":20"), changed);
		assertTrue(changed.contains("\"scrollback\":50"), changed);
		assertTrue(changed.contains("\"cursorBlink\":false"), changed);
		assertTrue(changed.contains("\"macOptionIsMeta\":true"), changed);

		// A value that is not one of the choices, or out of range, falls back to a safe one.
		XtermPlugin.preferences().setValue(XtermPlugin.PREF_CURSOR_STYLE, "x\"});alert(1);//");
		XtermPlugin.preferences().setValue(XtermPlugin.PREF_SCROLLBACK, -5);
		await("fallback", () -> options(view).contains("\"cursorStyle\":\"block\""));
		assertTrue(options(view).contains("\"scrollback\":0"));
		XtermPlugin.preferences().setValue(XtermPlugin.PREF_FONT_SIZE, 500);
		await("size bounded", () -> options(view).contains("\"fontSize\":96"));
		XtermPlugin.preferences().setValue(XtermPlugin.PREF_FONT_SIZE, 15);
		await("size back", () -> options(view).contains("\"fontSize\":20"));
		// A font name cannot break out of its string, in JavaScript or in CSS.
		XtermPlugin.preferences().setValue(XtermPlugin.PREF_FONT_FAMILY, "Evil'\"});alert(1);//</script>");
		await("font cleaned", () -> options(view).contains("'Evilalert1script'"));
		assertEquals("\"a\\\"b\\\\c\\u000a\\u003c\\u2028\"", XtermView.jsonString("a\"b\\c\n<\u2028"));
		assertEquals("'DejaVu Sans Mono', monospace", XtermView.cssFontFamily("'\"\\"));

		// Ctrl+mouse wheel zooms this terminal, and the zoom stays when the settings change.
		zoom(view, true, -100);
		await("zoomed in", () -> options(view).contains("\"fontSize\":21"));
		zoom(view, true, 100);
		zoom(view, true, 100);
		await("zoomed out", () -> options(view).contains("\"fontSize\":19"));
		zoom(view, false, -100);
		pump(200);
		assertTrue(options(view).contains("\"fontSize\":19"), "a wheel without Ctrl scrolls");
		XtermPlugin.preferences().setValue(XtermPlugin.PREF_FONT_SIZE, 30);
		await("zoom kept", () -> options(view).contains("\"fontSize\":39"));
		for (int i = 0; i < 80; i++) {
			zoom(view, true, -100);
		}
		await("at most 100", () -> options(view).contains("\"fontSize\":100"));
	}

	private static String options(XtermView view) {
		return String.valueOf(view.browser.evaluate("return xtermOptions()"));
	}

	/** A wheel turn, with Ctrl (Command on macOS) or not. */
	private static void zoom(XtermView view, boolean ctrl, int deltaY) {
		view.browser.execute("document.querySelector('.xterm-screen').dispatchEvent(new WheelEvent('wheel', "
				+ "{deltaY: " + deltaY + ", " + TestWorkbench.M1_KEY + ": " + ctrl + ", bubbles: true, cancelable: true}))");
	}

	@Test
	void colorsFollowTheEclipseTheme() throws Exception {
		XtermView view = open();
		Shell parent = workbench.shells.get(0);
		Color darkBackground = new Color(30, 31, 32);
		Color lightText = new Color(220, 221, 222);
		parent.setBackground(darkBackground);
		parent.setForeground(lightText);
		workbench.themeListeners.get(0).propertyChange(null);
		await("dark background", () -> css(view, "document.body.style.backgroundColor").equals("rgb(30, 31, 32)"));
		assertEquals("#dcddde", view.browser.evaluate("return window.xtermTheme().foreground"));
		assertEquals("#f14c4c", view.browser.evaluate("return window.xtermTheme().brightRed"), "dark palette");

		// A light theme leaves views grey: the terminal uses the color of text areas instead, and an
		// unreadable foreground is ignored.
		parent.setBackground(new Color(240, 240, 240));
		parent.setForeground(new Color(238, 238, 238));
		workbench.themeListeners.get(0).propertyChange(null);
		RGB list = TestWorkbench.DISPLAY.getSystemColor(SWT.COLOR_LIST_BACKGROUND).getRGB();
		String expected = "rgb(" + list.red + ", " + list.green + ", " + list.blue + ")";
		await("list background", () -> css(view, "document.body.style.backgroundColor").equals(expected));
	}

	private static String css(XtermView view, String expression) {
		return String.valueOf(view.browser.evaluate("return " + expression));
	}

	@Test
	void copyAndPasteGoThroughTheSystemClipboard() throws Exception {
		Clipboard clipboard = new Clipboard(TestWorkbench.DISPLAY);
		Object previous = clipboard.getContents(TextTransfer.getInstance());
		try {
			XtermView view = open();
			view.browser.evaluate("javaCopy(''); javaCopy('copied-by-test')");
			assertEquals("copied-by-test", clipboard.getContents(TextTransfer.getInstance()));
			assertEquals("copied-by-test", view.browser.evaluate("return javaPaste()"));

			// Right click pastes, unless the program tracks the mouse and handles the click itself.
			String rightClick = "document.querySelector('#terminal').dispatchEvent(new MouseEvent('contextmenu', "
					+ "{bubbles: true, cancelable: true, button: 2, shiftKey: %s}))";
			type(view, "echo ");
			view.browser.execute(String.format(rightClick, false));
			type(view, "\r");
			await("pasted once", () -> screen(view).contains("\ncopied-by-test\n"));
			type(view, "printf '\\033[?1000h'; echo tracking\r");
			await("mouse tracking", () -> screen(view).contains("\ntracking"));
			type(view, "echo [");
			view.browser.execute(String.format(rightClick, false));
			pump(200);
			view.browser.execute(String.format(rightClick, true));
			type(view, "]\r");
			await("pasted once with Shift", () -> screen(view).contains("\n[copied-by-test]\n"));
		} finally {
			if (previous != null) {
				clipboard.setContents(new Object[] {previous}, new Transfer[] {TextTransfer.getInstance()});
			} else {
				clipboard.clearContents();
			}
			clipboard.dispose();
		}
	}

	@Test
	void programsSetTheClipboardButCannotReadIt() throws Exception {
		Clipboard clipboard = new Clipboard(TestWorkbench.DISPLAY);
		Object previous = clipboard.getContents(TextTransfer.getInstance());
		try {
			clipboard.setContents(new Object[] {"untouched"}, new Transfer[] {TextTransfer.getInstance()});
			XtermView view = open();
			// OSC 52 with "héllo" in UTF-8 and base64, as Claude Code copies when it tracks the mouse.
			run(view, "printf '\\033]52;c;aMOpbGxv\\007'; echo set-$((1+1))", "set-2");
			await("set by the program", () -> "héllo".equals(clipboard.getContents(TextTransfer.getInstance())));

			// Reading is refused; an empty text or one that is not base64 is ignored.
			run(view, "printf '\\033]52;c;?\\007\\033]52;c;\\007\\033]52;c;not*base64\\007'; echo kept-$((1+2))", "kept-3");
			pump(500);
			assertEquals("héllo", clipboard.getContents(TextTransfer.getInstance()));

			// Turned off by the user.
			XtermPlugin.preferences().setValue(XtermPlugin.PREF_ALLOW_CLIPBOARD_WRITE, false);
			pump(500);
			run(view, "printf '\\033]52;c;b2Zm\\007'; echo off-$((1+3))", "off-4");
			pump(500);
			assertEquals("héllo", clipboard.getContents(TextTransfer.getInstance()));
		} finally {
			if (previous != null) {
				clipboard.setContents(new Object[] {previous}, new Transfer[] {TextTransfer.getInstance()});
			} else {
				clipboard.clearContents();
			}
			clipboard.dispose();
		}
	}

	@Test
	void pasteOfSeveralLinesIsConfirmedWhenTheShellWouldRunThem() throws Exception {
		Clipboard clipboard = new Clipboard(TestWorkbench.DISPLAY);
		Object previous = clipboard.getContents(TextTransfer.getInstance());
		try {
			int[] answer = {XtermView.CANCEL_PASTE};
			List<String> asked = new ArrayList<>();
			XtermView view = open(new XtermView() {
				@Override
				int askPaste(String text) {
					asked.add(text);
					return answer[0];
				}
			});
			// A shell without bracketed paste, like cmd.exe or dash: each line runs at once.
			run(view, "bind 'set enable-bracketed-paste off'; echo off", "off\n");
			clipboard.setContents(new Object[] {"echo first-$((1+1))\necho second-$((1+2))\n"},
					new Transfer[] {TextTransfer.getInstance()});

			pasteKeys(view);
			await("asked", () -> asked.size() == 1);
			assertEquals("echo first-$((1+1))\necho second-$((1+2))\n", asked.get(0));
			pump(500);
			assertFalse(screen(view).contains("first-2"), "cancelled: nothing pasted");

			answer[0] = XtermView.PASTE;
			pasteKeys(view);
			await("both lines run", () -> screen(view).contains("\nfirst-2\n") && screen(view).contains("\nsecond-3\n"));

			answer[0] = XtermView.PASTE_AS_ONE_LINE;
			pasteKeys(view);
			await("pasted on one line", () -> screen(view).contains("echo first-$((1+1)) echo second-$((1+2))"));
			type(view, "\r");
			await("one line", () -> screen(view).contains("\nfirst-2 echo second-3\n"));
			assertEquals(3, asked.size());

			// One line, or a line with its line break: no question.
			clipboard.setContents(new Object[] {"echo single-$((2+2))\n"}, new Transfer[] {TextTransfer.getInstance()});
			pasteKeys(view);
			await("single line", () -> screen(view).contains("\nsingle-4\n"));
			assertEquals(3, asked.size());

			// With bracketed paste the shell waits for Enter: no question either.
			clipboard.setContents(new Object[] {"echo a-$((1+4))\necho b-$((1+5))"}, new Transfer[] {TextTransfer.getInstance()});
			run(view, "bind 'set enable-bracketed-paste on'; echo on", "on\n");
			pasteKeys(view);
			await("block pasted", () -> screen(view).contains("echo b-$((1+5))"));
			type(view, "\r");
			await("pasted as a block", () -> screen(view).contains("\nb-6\n"));
			assertEquals(3, asked.size());

			// Turned off by the user.
			run(view, "bind 'set enable-bracketed-paste off'; echo off-again", "off-again\n");
			XtermPlugin.preferences().setValue(XtermPlugin.PREF_WARN_MULTI_LINE_PASTE, false);
			pump(500);
			clipboard.setContents(new Object[] {"echo c-$((1+6))\necho d-$((1+7))\n"}, new Transfer[] {TextTransfer.getInstance()});
			pasteKeys(view);
			await("pasted without question", () -> screen(view).contains("\nd-8\n"));
			assertEquals(3, asked.size());

			assertEquals("a b c", XtermView.oneLine("a\r\nb\nc\r\n"));
			assertEquals("a", XtermView.oneLine("a"));
		} finally {
			if (previous != null) {
				clipboard.setContents(new Object[] {previous}, new Transfer[] {TextTransfer.getInstance()});
			} else {
				clipboard.clearContents();
			}
			clipboard.dispose();
		}
	}

	private static void pasteKeys(XtermView view) {
		view.browser.execute("document.querySelector('.xterm-helper-textarea').dispatchEvent(new KeyboardEvent('keydown', "
				+ "{key: 'V', code: 'KeyV', ctrlKey: true, shiftKey: true, bubbles: true, cancelable: true}))");
	}

	@Test
	void selectionIsThePrimarySelectionAndTheMiddleButtonPastesIt() throws Exception {
		Clipboard clipboard = new Clipboard(TestWorkbench.DISPLAY);
		Object previous = clipboard.getContents(TextTransfer.getInstance());
		try {
			clipboard.setContents(new Object[] {"untouched"}, new Transfer[] {TextTransfer.getInstance()});
			XtermView view = open();
			run(view, "clear; echo select-me", "select-me\n");
			menuAction("Select All").run();
			if (TestWorkbench.LINUX) {
				await("primary selection", () -> String.valueOf(clipboard.getContents(TextTransfer.getInstance(),
						DND.SELECTION_CLIPBOARD)).contains("select-me"));
			} else {
				pump(500);
			}
			assertEquals("untouched", clipboard.getContents(TextTransfer.getInstance()), "the clipboard only on request");

			// Copy on select, when the user asked for it.
			XtermPlugin.preferences().setValue(XtermPlugin.PREF_COPY_ON_SELECT, true);
			view.browser.execute("xtermSelectAll()");
			await("clipboard", () -> String.valueOf(clipboard.getContents(TextTransfer.getInstance())).contains("select-me"));

			if (!TestWorkbench.LINUX) {
				// No primary selection on Windows and macOS: the middle button pastes nothing.
				clipboard.setContents(new Object[] {"echo clipboard-$((1+1))"}, new Transfer[] {TextTransfer.getInstance()});
				middleClick(view);
				pump(500);
				assertFalse(screen(view).contains("echo clipboard"));
				return;
			}
			// The middle button pastes the primary selection.
			clipboard.setContents(new Object[] {"echo primary-$((1+1))"}, new Transfer[] {TextTransfer.getInstance()},
					DND.SELECTION_CLIPBOARD);
			middleClick(view);
			await("pasted", () -> screen(view).contains("echo primary-$((1+1))"));
			type(view, "\r");
			await("run", () -> screen(view).contains("\nprimary-2\n"));

			// Not when the program tracks the mouse: the click is for it.
			run(view, "printf '\\033[?1000h'; echo tracking", "\ntracking\n");
			middleClick(view);
			pump(500);
			assertEquals(1, screen(view).split("echo primary", -1).length - 1);
		} finally {
			if (previous != null) {
				clipboard.setContents(new Object[] {previous}, new Transfer[] {TextTransfer.getInstance()});
			} else {
				clipboard.clearContents();
			}
			clipboard.dispose();
		}
	}

	private static void middleClick(XtermView view) {
		view.browser.execute("document.querySelector('#terminal').dispatchEvent(new MouseEvent('mouseup', "
				+ "{bubbles: true, cancelable: true, button: 1}))");
	}

	@Test
	void pasteOfTheBrowserItselfGoesThroughTheSameChecks() throws Exception {
		XtermView view = open();
		// As the browser would send it for a paste of its own: the hostile text must not run.
		view.browser.execute("var data = new DataTransfer(); data.setData('text/plain', 'echo safe\\u001b[201~echo HACK$((1+1))\\r');"
				+ "document.querySelector('.xterm-helper-textarea').dispatchEvent(new ClipboardEvent('paste', "
				+ "{clipboardData: data, bubbles: true, cancelable: true}))");
		pump(1000);
		assertFalse(screen(view).contains("HACK2"), "nothing runs before Enter");
		await("pasted", () -> screen(view).contains("echo safe[201~echo HACK"));
		type(view, "\r");
		await("one command", () -> screen(view).contains("safe[201~echo HACK2"));
	}

	@Test
	void pastedTextCannotEscapeTheBracketedPaste() throws Exception {
		Clipboard clipboard = new Clipboard(TestWorkbench.DISPLAY);
		Object previous = clipboard.getContents(TextTransfer.getInstance());
		try {
			XtermView view = open();
			// A text copied from a hostile page: it ends the bracketed paste and runs a second command.
			clipboard.setContents(new Object[] {"echo safe\u001b[201~echo HACK$((1+1))\r"},
					new Transfer[] {TextTransfer.getInstance()});
			view.browser.execute("document.querySelector('.xterm-helper-textarea').dispatchEvent(new KeyboardEvent('keydown', "
					+ "{key: 'V', code: 'KeyV', ctrlKey: true, shiftKey: true, bubbles: true, cancelable: true}))");
			pump(1000);
			assertFalse(screen(view).contains("HACK2"), "nothing runs before the user presses Enter");
			type(view, "\r");
			await("one command", () -> screen(view).contains("safe[201~echo HACK2"));

			// Dropped and sent texts go through the same filter; tab and line breaks are kept.
			assertEquals("a\tb\nc\rd[0m", view.browser.evaluate(
					"return xtermSanitize('a\\tb\\nc\\rd\\u001b[0m\\u0007\\u0000\\u009b\\u007f')"));
			type(view, "echo ");
			drop(view, null, "drop\\u001b[201~ped");
			type(view, "\r");
			await("dropped text", () -> screen(view).contains("drop[201~ped\n"));
		} finally {
			if (previous != null) {
				clipboard.setContents(new Object[] {previous}, new Transfer[] {TextTransfer.getInstance()});
			} else {
				clipboard.clearContents();
			}
			clipboard.dispose();
		}
	}

	@Test
	void restartOfEclipseBringsBackScreenShellAndDirectory() throws Exception {
		XtermView view = open();
		run(view, "cd '" + shellPath(FOLDER) + "' && echo marker-$((6*7))", "marker-42");
		XMLMemento memento = XMLMemento.createWriteRoot("view");
		// Eclipse shuts down: it saves the screen as it is now, and the screen must survive the
		// disposal of the view.
		workbench.closing = true;
		view.saveState(memento);
		assertEquals(SHELL, memento.getString("shell"));
		assertEquals(FOLDER.getPath(), memento.getString("directory"));
		Path saved = XtermPlugin.stateDirectory().resolve("main.screen");
		assertTrue(Files.isRegularFile(saved));
		view.dispose();
		workbench.views.clear();
		assertTrue(Files.isRegularFile(saved));
		workbench.closing = false;

		// Eclipse starts again, even with another default shell.
		ShellProfiles.setDefaultCommandLine("/bin/sh");
		XtermView restored = new XtermView();
		workbench.open(restored, null, memento);
		await("restored screen", () -> text(restored).contains("History restored"));
		assertTrue(text(restored).contains("marker-42"));
		assertEquals("bash", restored.getPartName());
		run(restored, "echo back-in=$PWD", "back-in=" + shellPath(FOLDER));

		// Closed by the user: nothing to restore next time.
		restored.dispose();
		workbench.views.clear();
		await("screen deleted", () -> !Files.exists(saved));
	}

	/** Eclipse saves the state of the views periodically, on its UI thread: the screen sent by the page is written apart. */
	@Test
	void periodicSaveWritesTheLastScreenOfThePage() throws Exception {
		XtermView.snapshotMillis = 200;
		try {
			XtermView view = open();
			run(view, "echo periodic-$((6*7))", "periodic-42");
			Path saved = XtermPlugin.stateDirectory().resolve("main.screen");
			Files.deleteIfExists(saved);
			await("screen written", () -> {
				view.saveState(XMLMemento.createWriteRoot("view"));
				pump(100);
				try {
					return Files.isRegularFile(saved) && Files.readString(saved).contains("periodic-42");
				} catch (java.io.IOException e) {
					return false;
				}
			});
		} finally {
			XtermView.snapshotMillis = 2000;
		}
	}

	@Test
	void restoredScreenOfAFullScreenProgramIsNotOverwritten() throws Exception {
		XtermView view = open();
		// A program such as Claude Code leaves the cursor above its last lines.
		type(view, "clear; printf 'first-line\\nprompt-line\\nfooter-line\\033[2A'; sleep 30\r");
		await("drawn", () -> screen(view).startsWith("first-line") && screen(view).contains("\nprompt-line\nfooter-line"));
		XMLMemento memento = XMLMemento.createWriteRoot("view");
		workbench.closing = true;
		view.saveState(memento);
		type(view, "\u0003");
		XtermView restored = new XtermView();
		workbench.open(restored, null, memento);
		await("restored", () -> text(restored).contains("History restored"));
		String screen = text(restored);
		assertTrue(screen.indexOf("footer-line") < screen.indexOf("History restored"), screen);
		assertTrue(screen.contains("prompt-line\nfooter-line\n"), screen);

		assertEquals("a\u001b[0m", XtermView.endOfContent("a\u001b[2A\u001b[6D\u001b[0m"));
		assertEquals("a\u001b[1;2m", XtermView.endOfContent("a\u001b[1B\u001b[28D\u001b[1;2m"));
		assertEquals("a\u001b[2Ab", XtermView.endOfContent("a\u001b[2Ab"), "only at the end");
		assertEquals("plain", XtermView.endOfContent("plain"));
	}

	@Test
	void savingBeforeTheViewIsCreatedOnlyRecordsTheShell() throws Exception {
		XtermView view = new XtermView();
		XMLMemento memento = XMLMemento.createWriteRoot("view");
		memento.putString("shell", "/bin/sh");
		memento.putString("directory", "/does/not/exist");
		view.init(workbench.site("second:id"), memento);
		XMLMemento saved = XMLMemento.createWriteRoot("view");
		view.saveState(saved);
		assertEquals("/bin/sh", saved.getString("shell"));
		assertNull(saved.getString("directory"));
	}

	@Test
	void newTerminalMenuOffersTheDetectedShells() throws Exception {
		List<XtermView> opened = new ArrayList<>();
		workbench.page.on("showView", args -> {
			assertEquals(XtermView.ID, args[0]);
			try {
				XtermView view = new XtermView();
				workbench.open(view, (String) args[1], null);
				opened.add(view);
			} catch (Exception e) {
				throw new AssertionError(e);
			}
			return null;
		});
		String[] custom = {null};
		XtermView view = open(new XtermView() {
			@Override
			String askCustomShell(String current) {
				return custom[0];
			}
		});
		IAction newTerminal = ((ActionContributionItem) workbench.toolBar.getItems()[0]).getAction();
		IMenuCreator creator = newTerminal.getMenuCreator();
		List<ShellProfiles.Profile> profiles = ShellProfiles.detect();
		ShellProfiles.Profile first = profiles.get(0);

		// One entry per shell: choosing it opens a terminal running that shell.
		Menu menu = creator.getMenu(workbench.shells.get(0));
		assertEquals(profiles.size() + 2, menu.getItemCount());
		assertEquals(first.name(), menu.getItem(0).getText());
		assertSame(XtermPlugin.image(first.icon()), menu.getItem(0).getImage());
		menu.getItem(0).notifyListeners(SWT.Selection, new Event());
		assertEquals(1, opened.size());
		assertEquals(ShellProfiles.displayName(first.commandLine()), opened.get(0).getPartName());

		// The button itself uses the default shell.
		newTerminal.run();
		assertEquals(2, opened.size());
		assertEquals("bash", opened.get(1).getPartName());

		// The sub menu chooses the default shell.
		Menu defaults = menu.getItem(profiles.size() + 1).getMenu();
		MenuItem customItem = defaults.getItem(profiles.size());
		assertEquals("Custom: " + SHELL, customItem.getText());
		assertTrue(customItem.getSelection());
		MenuItem firstDefault = defaults.getItem(0);
		firstDefault.notifyListeners(SWT.Selection, new Event());
		assertEquals(SHELL, ShellProfiles.defaultCommandLine(), "deselected radio items are ignored");
		firstDefault.setSelection(true);
		firstDefault.notifyListeners(SWT.Selection, new Event());
		assertEquals(first.commandLine(), ShellProfiles.defaultCommandLine());

		menu = creator.getMenu(workbench.shells.get(0));
		assertEquals(first.name() + " (default)", menu.getItem(0).getText());
		defaults = menu.getItem(profiles.size() + 1).getMenu();
		customItem = defaults.getItem(profiles.size());
		assertEquals("Custom\u2026", customItem.getText());
		customItem.notifyListeners(SWT.Selection, new Event());
		customItem.setSelection(true);
		customItem.notifyListeners(SWT.Selection, new Event());
		assertEquals(first.commandLine(), ShellProfiles.defaultCommandLine(), "cancelled dialog changes nothing");
		custom[0] = "/bin/sh -e";
		customItem.notifyListeners(SWT.Selection, new Event());
		assertEquals("/bin/sh -e", ShellProfiles.defaultCommandLine());

		assertNull(creator.getMenu(menu));
		creator.dispose();
		assertTrue(menu.isDisposed());
		assertNotEquals(view, opened.get(0));
	}

	@Test
	void toolbarCommandOpensATerminalWithTheDefaultShell() throws Exception {
		List<Object[]> shown = new ArrayList<>();
		workbench.page.on("showView", args -> {
			shown.add(args);
			return null;
		});
		IWorkbenchWindow window = new Fake().on("getActivePage", args -> workbench.page.as(IWorkbenchPage.class))
				.as(IWorkbenchWindow.class);
		EvaluationContext context = new EvaluationContext(null, new Object());
		context.addVariable(ISources.ACTIVE_WORKBENCH_WINDOW_NAME, window);
		ExecutionEvent event = new ExecutionEvent(null, Map.of(), null, context);
		OpenTerminalHandler handler = new OpenTerminalHandler();

		// First terminal: the plain view. Next ones: copies with their own identifier.
		handler.execute(event);
		assertEquals(XtermView.ID, shown.get(0)[0]);
		assertNull(shown.get(0)[1]);
		workbench.page.on("findViewReference", args -> new Fake().as(IViewReference.class));
		handler.execute(event);
		assertTrue(((String) shown.get(1)[1]).startsWith("t"));

		workbench.page.on("showView", args -> {
			throw new IllegalStateException(new PartInitException("no more views"));
		});
		assertThrows(IllegalStateException.class, () -> handler.execute(event));

		// No page in the window (workbench starting or closing): nothing to do.
		IWorkbenchWindow empty = new Fake().as(IWorkbenchWindow.class);
		context.addVariable(ISources.ACTIVE_WORKBENCH_WINDOW_NAME, empty);
		assertNull(handler.execute(event));
		assertEquals(2, shown.size());
	}

	@Test
	void showInXtermOpensEachShellInTheDirectoryOfTheSelection() throws Exception {
		List<XtermView> opened = new ArrayList<>();
		workbench.page.on("showView", args -> {
			try {
				XtermView view = new XtermView();
				workbench.open(view, (String) args[1], null);
				opened.add(view);
			} catch (Exception e) {
				throw new AssertionError(e);
			}
			return null;
		});
		// A file is selected: the terminal opens in the folder that holds it.
		IContainer folder = new Fake().on("getLocation", args -> org.eclipse.core.runtime.Path.fromOSString(OTHER_FOLDER.getPath()))
				.as(IContainer.class);
		IFile file = new Fake().on("getParent", args -> folder).as(IFile.class);
		ISelection[] selection = {new StructuredSelection(file)};
		IWorkbenchWindow window = new Fake().on("getActivePage", args -> workbench.page.as(IWorkbenchPage.class))
				.on("getSelectionService",
						args -> new Fake().on("getSelection", a -> selection[0]).as(ISelectionService.class))
				.as(IWorkbenchWindow.class);
		ShowInXtermMenu contribution = new ShowInXtermMenu();
		contribution.initialize(new Fake().on("getService", args -> window).as(IServiceLocator.class));

		Menu menu = new Menu(workbench.shells.isEmpty() ? new Shell(TestWorkbench.DISPLAY) : workbench.shells.get(0));
		contribution.fill(menu, 0);
		List<ShellProfiles.Profile> profiles = ShellProfiles.detect();
		assertEquals(profiles.stream().map(ShellProfiles.Profile::name).toList(),
				List.of(menu.getItems()).stream().map(MenuItem::getText).toList());

		int bash = bashIndex(profiles);
		assertSame(XtermPlugin.image(profiles.get(bash).icon()), menu.getItem(bash).getImage(), "icon of the shell");
		menu.getItem(bash).notifyListeners(SWT.Selection, new Event());
		assertEquals(1, opened.size());
		assertEquals("bash", opened.get(0).getPartName());
		await("shell prompt", () -> screen(opened.get(0)).contains("$"));
		run(opened.get(0), "echo in=$PWD", "in=" + shellPath(OTHER_FOLDER));

		// A folder is selected: the terminal opens in it.
		selection[0] = new StructuredSelection(folder);
		assertEquals(OTHER_FOLDER, XtermView.directoryOf(folder));
		assertNull(XtermView.directoryOf("not a resource"));
		assertNull(XtermView.directoryOf(new Fake().on("getParent", args -> new Fake().as(IContainer.class)).as(IFile.class)));

		// The selection may change while the menu is shown: the one the menu was opened on counts.
		menu.dispose();
		menu = new Menu(workbench.shells.get(0));
		contribution.fill(menu, 0);
		selection[0] = new StructuredSelection();
		menu.getItem(bash).notifyListeners(SWT.Selection, new Event());
		assertEquals(2, opened.size());
		await("shell prompt", () -> screen(opened.get(1)).contains("$"));
		run(opened.get(1), "echo second-in=$PWD", "second-in=" + shellPath(OTHER_FOLDER));

		// A context menu tells which element it was opened on, whatever the active part selects.
		IEvaluationContext state = new Fake()
				.on("getVariable", args -> ISources.ACTIVE_MENU_SELECTION_NAME.equals(args[0])
						? new StructuredSelection(new Fake().on("getLocation",
								a -> org.eclipse.core.runtime.Path.fromOSString(FOLDER.getPath())).as(IContainer.class))
						: null)
				.as(IEvaluationContext.class);
		IEvaluationService evaluation = new Fake().on("getCurrentState", args -> state).as(IEvaluationService.class);
		ShowInXtermMenu fromMenu = new ShowInXtermMenu();
		fromMenu.initialize(new Fake()
				.on("getService", args -> args[0] == IEvaluationService.class ? evaluation : window)
				.as(IServiceLocator.class));
		menu.dispose();
		menu = new Menu(workbench.shells.get(0));
		fromMenu.fill(menu, 0);
		menu.getItem(bash).notifyListeners(SWT.Selection, new Event());
		assertEquals(3, opened.size());
		await("shell prompt", () -> screen(opened.get(2)).contains("$"));
		run(opened.get(2), "echo menu-in=$PWD", "menu-in=" + shellPath(FOLDER));

		// Nothing usable selected, or no page: no directory is forced, nothing breaks.
		menu.dispose();
		menu = new Menu(workbench.shells.get(0));
		contribution.fill(menu, 0);
		menu.getItem(bash).notifyListeners(SWT.Selection, new Event());
		assertEquals(4, opened.size());
		workbench.page.on("showView", args -> {
			throw new IllegalStateException(new PartInitException("no more views"));
		});
		assertThrows(IllegalStateException.class, () -> XtermView.open(workbench.page.as(IWorkbenchPage.class), SHELL));
		ShowInXtermMenu detached = new ShowInXtermMenu();
		detached.initialize(new Fake().as(IServiceLocator.class));
		detached.fill(menu, 0);
		menu.getItem(0).notifyListeners(SWT.Selection, new Event());
		menu.dispose();
	}

	@Test
	void clearActionEmptiesTheScreen() throws Exception {
		XtermView view = open();
		run(view, "echo to-be-cleared", "to-be-cleared\n");
		((ActionContributionItem) workbench.toolBar.getItems()[1]).getAction().run();
		await("cleared", () -> !screen(view).contains("to-be-cleared"));
	}

	@Test
	void chosenEclipseShortcutsRunTheirCommandInsteadOfGoingToTheShell() throws Exception {
		CommandManager commands = new CommandManager();
		Command quickAccess = commands.getCommand("quickAccess");
		quickAccess.setHandler(new AbstractHandler() {
			@Override
			public Object execute(ExecutionEvent event) {
				return null;
			}
		});
		ParameterizedCommand command = new ParameterizedCommand(quickAccess, null);
		List<Object> executed = new ArrayList<>();
		List<String> looked = new ArrayList<>();
		workbench.bindings.on("getPerfectMatch", args -> {
			looked.add(args[0].toString());
			return args[0].toString().equals(M1 + "+3") ? new KeyBinding((KeySequence) args[0], command,
					"scheme", "context", null, null, null, Binding.SYSTEM) : null;
		});
		workbench.handlers.on("executeCommand", args -> executed.add(args[0]));
		XtermView view = open();

		// Ctrl+3 (Command+3 on macOS) is bound: Eclipse runs Quick Access and the shell does not see the key.
		type(view, "echo [");
		key(view, "Digit3", "3", true, false);
		await("command run", () -> executed.size() == 1);
		assertSame(command, executed.get(0));
		// Ctrl+Shift+R is in the list but not bound, Ctrl+Shift+Y is not in the list: both for the shell.
		key(view, "KeyR", "R", true, true);
		key(view, "KeyY", "Y", true, true);
		type(view, "]\r");
		await("line run", () -> screen(view).contains("\n[]\n"));
		assertEquals(List.of(M1 + "+3", M1 + "+SHIFT+R"), looked);

		// The list follows the preference.
		XtermPlugin.preferences().setValue(XtermPlugin.PREF_ECLIPSE_SHORTCUTS, M1 + "+SHIFT+Y");
		await("new list", () -> {
			key(view, "KeyY", "Y", true, true);
			return looked.size() > 2;
		});
		assertEquals(M1 + "+SHIFT+Y", looked.get(looked.size() - 1));
		assertFalse(view.runEclipseShortcut("not a key+++"));
		assertFalse(view.runEclipseShortcut(null));
	}

	@Test
	void anEclipseShortcutBoundToSeveralCommandsRunsTheOnlyOneThatCanRun() throws Exception {
		IEvaluationContext state = new EvaluationContext(null, new Object());
		CommandManager commands = new CommandManager();
		boolean[] symbolsEnabled = {false};
		ParameterizedCommand openType = command(commands, "org.eclipse.jdt.ui.navigate.open.type", state, () -> true);
		ParameterizedCommand symbols = command(commands, "org.eclipse.lsp4e.symbolInWorkspace", state,
				() -> symbolsEnabled[0]);
		ParameterizedCommand unhandled = new ParameterizedCommand(commands.getCommand("unhandled"), null);
		ParameterizedCommand failing = command(commands, "failing", state, () -> {
			throw new IllegalStateException("handler failed");
		});
		KeySequence ctrlShiftT = KeySequence.getInstance(M1 + "+SHIFT+T");
		List<Binding> conflicts = new ArrayList<>(List.of(binding(ctrlShiftT, unhandled), binding(ctrlShiftT, failing),
				binding(ctrlShiftT, symbols), binding(ctrlShiftT, openType),
				binding(ctrlShiftT, new ParameterizedCommand(openType.getCommand(), null))));
		List<Object> executed = new ArrayList<>();
		workbench.bindings.on("getConflictsFor", args -> args[0].equals(ctrlShiftT) ? conflicts : null);
		workbench.handlers.on("getCurrentState", args -> state);
		workbench.handlers.on("executeCommand", args -> executed.add(args[0]));
		XtermView view = open();

		key(view, "KeyT", "T", true, true);
		await("command run", () -> executed.size() == 1);
		assertSame(openType, executed.get(0));

		symbolsEnabled[0] = true;
		assertFalse(view.runEclipseShortcut(M1 + "+SHIFT+T"));
		conflicts.removeIf(binding -> binding.getParameterizedCommand().equals(openType));
		assertTrue(view.runEclipseShortcut(M1 + "+SHIFT+T"));
		await("other command run", () -> executed.size() == 2);
		assertSame(symbols, executed.get(1));
		symbolsEnabled[0] = false;
		assertFalse(view.runEclipseShortcut(M1 + "+SHIFT+T"));
		assertFalse(view.runEclipseShortcut(M1 + "+SHIFT+R"));
	}

	private static ParameterizedCommand command(CommandManager commands, String id, IEvaluationContext state,
			BooleanSupplier enabled) {
		Command command = commands.getCommand(id);
		command.setHandler(new AbstractHandler() {
			@Override
			public void setEnabled(Object evaluationContext) {
				setBaseEnabled(evaluationContext == state && enabled.getAsBoolean());
			}

			@Override
			public Object execute(ExecutionEvent event) {
				return null;
			}
		});
		return new ParameterizedCommand(command, null);
	}

	private static Binding binding(KeySequence sequence, ParameterizedCommand command) {
		return new KeyBinding(sequence, command, "scheme", "context", null, null, null, Binding.SYSTEM);
	}

	/** A key pressed with M1 (Ctrl, Command on macOS) or not. */
	private static void key(XtermView view, String code, String key, boolean m1, boolean shift) {
		view.browser.execute("document.querySelector('.xterm-helper-textarea').dispatchEvent(new KeyboardEvent('keydown', "
				+ "{key: '" + key + "', code: '" + code + "', " + TestWorkbench.M1_KEY + ": " + m1 + ", shiftKey: " + shift
				+ ", bubbles: true, cancelable: true}))");
	}

	@Test
	void eclipseShortcutsAreNamedLikeInThePage() {
		assertEquals(List.of(M1 + "+3", M1 + "+SHIFT+F7", "ALT+" + M1 + "+SHIFT+X", "CTRL+PAGE_UP", "F11"),
				EclipseShortcuts.parse("M1+3, , M1+M2+F7, M1+M2+M3+X, CTRL+PAGE_UP, F11, CTRL+X CTRL+S, bad+++, CTRL+"));
		assertEquals("[\"CTRL+3\",\"a\\\"b\\\\\"]", EclipseShortcuts.toJson(List.of("CTRL+3", "a\"b\\")));
		assertNull(EclipseShortcuts.sequence("bad+++"));
	}

	@Test
	void selectedTextRunsInTheLastActiveTerminal() throws Exception {
		List<XtermView> opened = new ArrayList<>();
		workbench.page.on("showView", args -> {
			try {
				XtermView view = new XtermView();
				workbench.open(view, (String) args[1], null);
				opened.add(view);
			} catch (Exception e) {
				throw new AssertionError(e);
			}
			return null;
		});
		IWorkbenchPage page = workbench.workbenchPage;

		// No terminal yet: one is opened and runs the text once its shell is ready.
		XtermView.run(page, "echo first-$((1+1))\n\n");
		assertEquals(1, opened.size());
		await("run in a new terminal", () -> screen(opened.get(0)).contains("first-2\n"));

		// A terminal was active: the text runs there, as one block even on several lines.
		XtermView view = open();
		workbench.partListeners.get(workbench.partListeners.size() - 1).partActivated(workbench.reference(view));
		XtermView.run(page, "echo second-é\necho third");
		await("run in the active terminal", () -> screen(view).contains("second-é\nthird\n"));
		assertEquals(1, opened.size());
		assertEquals(1, workbench.page.count("bringToTop"));

		// Through the command, from the selection of an editor.
		IWorkbenchWindow window = new Fake().on("getActivePage", args -> page).as(IWorkbenchWindow.class);
		EvaluationContext context = new EvaluationContext(null, new Object());
		context.addVariable(ISources.ACTIVE_WORKBENCH_WINDOW_NAME, window);
		Document document = new Document("echo line-one\necho line-$((1+1))\n");
		context.addVariable(ISources.ACTIVE_CURRENT_SELECTION_NAME, new TextSelection(document, 15, 0));
		ITextEditor editor = new Fake()
				.on("getDocumentProvider", args -> new Fake().on("getDocument", a -> document).as(IDocumentProvider.class))
				.as(ITextEditor.class);
		context.addVariable(ISources.ACTIVE_PART_NAME, editor);
		new RunSelectionHandler().execute(new ExecutionEvent(null, Map.of(), null, context));
		await("line of the cursor run", () -> screen(view).contains("\nline-2\n"));

		// Nothing to run: no text selection, a blank line, a part that is not a text editor.
		assertNull(RunSelectionHandler.textToRun(new StructuredSelection("x"), editor));
		assertEquals("echo line-one", RunSelectionHandler.textToRun(new TextSelection(document, 0, 13), null));
		assertNull(RunSelectionHandler.textToRun(new TextSelection(document, 0, 0), null));
		assertNull(RunSelectionHandler.textToRun(new TextSelection(document, 500, 0), editor));
		assertNull(RunSelectionHandler.textToRun(new TextSelection(document, 0, 0), new Fake().as(ITextEditor.class)));
		context.addVariable(ISources.ACTIVE_CURRENT_SELECTION_NAME, new TextSelection(document, document.getLength(), 0));
		assertNull(new RunSelectionHandler().execute(new ExecutionEvent(null, Map.of(), null, context)));

		// Closed: the next text goes to a new terminal again.
		view.dispose();
		workbench.views.remove(view);
		XtermView.run(page, "echo fourth");
		assertEquals(2, opened.size());
		workbench.page.on("showView", args -> {
			throw new IllegalStateException(new PartInitException("no more views"));
		});
		context.addVariable(ISources.ACTIVE_CURRENT_SELECTION_NAME, new TextSelection(document, 0, 4));
		assertThrows(IllegalStateException.class,
				() -> new RunSelectionHandler().execute(new ExecutionEvent(null, Map.of(), null, context)));
	}

	@Test
	void ctrlClickOnAFilePathOpensItAtItsLine() throws Exception {
		Path directory = Files.createTempDirectory("xterm-links");
		Files.writeString(directory.resolve("notes.txt"), "one\ntwo\nthree\n");
		List<String> opened = new ArrayList<>();
		XtermView view = open(new XtermView() {
			@Override
			void openFile(File file, int line, int column) {
				opened.add(file.getName() + "@" + line + ":" + column);
			}
		});
		run(view, "cd '" + shellPath(directory.toFile().getCanonicalFile()) + "' && echo \"notes.txt:2:3: warning\"; echo \"missing.txt:1 notes.txt(3,1)\"",
				"notes.txt(3,1)");

		// Only the files that exist, relative to the directory the shell is in, become links.
		awaitLink(view, "notes.txt:2:3");
		click(view, "notes.txt:2:3", true);
		await("file opened", () -> opened.size() == 1);
		assertEquals("notes.txt@2:3", opened.get(0));
		click(view, "missing.txt", true);
		click(view, "notes.txt:2:3", false);
		awaitLink(view, "notes.txt(3,1)");
		click(view, "notes.txt(3,1)", true);
		await("second file opened", () -> opened.size() == 2);
		assertEquals("notes.txt@3:1", opened.get(1));
		deleteTree(directory);
	}

	@Test
	void ctrlClickOnABangCommandRunsIt() throws Exception {
		XtermView view = open();
		run(view, "printf '\\n  ! expr 1234 + 4321\\n\\n! [rejected] main\\n\\n! expr 7 + 1\\ncut here\\n\\n'", "cut here");

		awaitLink(view, "! expr 1234");
		assertFalse(hasLink(view, "! [rejected]"), "not a command");
		assertFalse(hasLink(view, "! expr 7"), "a command that goes on in the next line");
		click(view, "! expr 1234", false);
		pump(500);
		assertFalse(screen(view).contains("5555"), "a click without Ctrl runs nothing");
		click(view, "! expr 1234", true);
		await("command run", () -> screen(view).contains("5555"));
	}

	@Test
	void ctrlClickOnAWrappedBangCommandRunsAllOfIt() throws Exception {
		XtermView view = open();
		String padding = "x".repeat(300);
		run(view, "printf '\\n! echo %s; expr 5000 + 1234\\n\\n' " + padding, "+ 1234");

		awaitLink(view, "! echo xxx");
		click(view, "! echo xxx", true);
		await("whole command run", () -> screen(view).contains("6234"));
	}

	private static boolean hasLink(XtermView view, String text) {
		view.browser.execute(position(text)
				+ "screen.dispatchEvent(new MouseEvent('mousemove', {clientX: x, clientY: y, bubbles: true}));");
		pump(500);
		return Boolean.TRUE.equals(view.browser.evaluate("return document.querySelector('.xterm-cursor-pointer') !== null"));
	}

	@Test
	void ctrlClickOnAFileToCreateOpensItEmpty() throws Exception {
		// A path of the home directory: the temporary directory of macOS and Windows is too long for a
		// line of the terminal, and a link does not span two lines.
		String name = ".xterm-link-" + System.nanoTime();
		File missing = new File(System.getProperty("user.home"), name);
		List<String> opened = new ArrayList<>();
		XtermView view = open(new XtermView() {
			@Override
			void openFile(File file, int line, int column) {
				opened.add(file.getName() + "@" + line + ":" + column);
			}
		});
		run(view, "echo \"put it in ~/" + name + " now\"", "now");

		awaitLink(view, "~/" + name);
		click(view, "~/" + name, true);
		await("file opened", () -> opened.size() == 1);
		assertEquals(name + "@0:0", opened.get(0));
		assertFalse(missing.exists(), "opening it does not create it");
	}

	@Test
	void ctrlClickOnAFolderOpensItInTheFileManager() throws Exception {
		Path directory = Files.createTempDirectory("xterm-folders");
		Files.createDirectories(directory.resolve("build/reports"));
		Files.writeString(directory.resolve("notes.txt"), "");
		List<String> opened = new ArrayList<>();
		XtermView view = open(new XtermView() {
			@Override
			void openFile(File file, int line, int column) {
				opened.add("file " + file.getName());
			}

			@Override
			void openFolder(File folder) {
				opened.add("folder " + folder.getName());
			}
		});
		run(view, "cd '" + shellPath(directory.toFile().getCanonicalFile()) + "' && echo \"see build/reports/, then notes.txt\"",
				"then notes.txt");

		awaitLink(view, "build/reports/");
		click(view, "build/reports/", true);
		await("folder opened", () -> opened.size() == 1);
		assertEquals("folder reports", opened.get(0));
		click(view, "notes.txt", true);
		await("file opened", () -> opened.size() == 2);
		assertEquals("file notes.txt", opened.get(1), "a file still opens in an editor");
		deleteTree(directory);
	}

	@Test
	void ctrlRightClickOnAFileOpensItsFolder() throws Exception {
		Path directory = Files.createTempDirectory("xterm-folders");
		Files.createDirectories(directory.resolve("src"));
		Files.writeString(directory.resolve("src/notes.txt"), "");
		List<String> opened = new ArrayList<>();
		XtermView view = open(new XtermView() {
			@Override
			void openFile(File file, int line, int column) {
				opened.add("file " + file.getName());
			}

			@Override
			void openFolder(File folder) {
				opened.add("folder " + folder.getName());
			}
		});
		view.browser.execute("window.javaPaste = function () { window.pastedByTest = true; return ''; };");
		run(view, "cd '" + shellPath(directory.toFile().getCanonicalFile()) + "' && echo \"see src/notes.txt here\"",
				"txt here");

		awaitLink(view, "src/notes.txt");
		rightClick(view, "src/notes.txt", true);
		await("folder opened", () -> opened.size() == 1);
		assertEquals("folder src", opened.get(0), "the folder of the file opens, not the file");
		pump(300);
		assertEquals(1, opened.size());
		assertEquals(null, view.browser.evaluate("return window.pastedByTest === undefined ? null : 'pasted'"),
				"Ctrl+right click on a link does not paste");
		deleteTree(directory);
	}

	@Test
	void foldersAreFoundInTheOutput() throws Exception {
		File directory = Files.createTempDirectory("xterm-folders").toFile().getCanonicalFile();
		File reports = new File(directory, "build/reports");
		Files.createDirectories(reports.toPath());
		Files.writeString(new File(directory, "build/out.txt").toPath(), "");
		assertEquals(reports, XtermView.resolveFolder("build/reports", directory));
		assertEquals(reports, XtermView.resolveFolder("build/reports/", directory));
		assertEquals(reports, XtermView.resolveFolder(reports.getPath() + File.separator, null), "absolute");
		assertEquals(directory, XtermView.resolveFolder("build/..", directory));
		assertNull(XtermView.resolveFolder("build/out.txt", directory), "a file is not a folder");
		assertNull(XtermView.resolveFolder("build/missing/", directory));
		assertNull(XtermView.resolveFolder("build", null), "relative, without the directory of the shell");
		assertNull(XtermView.resolveFolder("/", directory), "the root is a word of the output");
		assertNull(XtermView.resolveFolder("\\", directory), "not the directory of the shell on Windows either");
		assertNull(XtermView.resolveFolder(" ", directory));
		assertNull(XtermView.resolveFolder(null, directory));
		// from the root of the Git repository, as git prints them
		File shellDirectory = new File(directory, "build/reports");
		assertNull(XtermView.resolveFolder("build/reports", shellDirectory), "no repository");
		Files.createDirectories(new File(directory, ".git").toPath());
		assertEquals(reports, XtermView.resolveFolder("build/reports", shellDirectory));
		String home = System.getProperty("user.home");
		System.setProperty("user.home", directory.getPath());
		try {
			assertEquals(reports, XtermView.resolveFolder("~/build/reports", null));
			assertEquals(directory, XtermView.resolveFolder("~", null));
		} finally {
			System.setProperty("user.home", home);
		}
		deleteTree(directory.toPath());
	}

	/**
	 * Moves the mouse over the text until it is shown as a link: finding the directory of the shell
	 * takes a while on macOS.
	 */
	private static void awaitLink(XtermView view, String text) {
		await("link on " + text, () -> {
			view.browser.execute(position(text)
					+ "screen.dispatchEvent(new MouseEvent('mousemove', {clientX: x, clientY: y, bubbles: true}));");
			pump(100);
			return Boolean.TRUE.equals(view.browser.evaluate("return document.querySelector('.xterm-cursor-pointer') !== null"));
		});
	}

	/** Moves the mouse over the first occurrence of the text on the screen, then clicks it. */
	private static void click(XtermView view, String text, boolean ctrl) {
		click(view, text, ctrl, 0, "click"); //$NON-NLS-1$
	}

	/** Moves the mouse over the first occurrence of the text on the screen, then right clicks it. */
	private static void rightClick(XtermView view, String text, boolean ctrl) {
		click(view, text, ctrl, 2, "contextmenu"); //$NON-NLS-1$
	}

	private static void click(XtermView view, String text, boolean ctrl, int button, String clickEvent) {
		String position = position(text);
		view.browser.execute(position
				+ "screen.dispatchEvent(new MouseEvent('mousemove', {clientX: x, clientY: y, bubbles: true}));");
		pump(300);
		view.browser.execute(position + "['mousedown', 'mouseup', '" + clickEvent + "'].forEach(function (type) {"
				+ "screen.dispatchEvent(new MouseEvent(type, {clientX: x, clientY: y, bubbles: true, cancelable: true, button: "
				+ button + ", ctrlKey: " + ctrl + "})); });");
		pump(300);
	}

	/** A script that sets x and y to the middle of the first character of the text on the screen. */
	private static String position(String text) {
		return "var rows = document.querySelectorAll('.xterm-rows > div'); var target = null;"
				+ "for (var i = rows.length - 1; i >= 0 && !target; i--) {"
				+ "  var walker = document.createTreeWalker(rows[i], NodeFilter.SHOW_TEXT); var node;"
				+ "  while ((node = walker.nextNode()) && !target) {"
				+ "    var index = node.textContent.indexOf('" + text + "');"
				+ "    if (index >= 0 && !/[$]/.test(rows[i].textContent)) {"
				+ "      var range = document.createRange(); range.setStart(node, index); range.setEnd(node, index + 1);"
				+ "      target = range.getBoundingClientRect(); } } }"
				+ "var x = target.left + target.width / 2; var y = target.top + target.height / 2;"
				+ "var screen = document.querySelector('.xterm-screen');";
	}

	private static void deleteTree(Path directory) throws Exception {
		try (var files = Files.walk(directory)) {
			for (Path file : files.sorted(java.util.Comparator.reverseOrder()).toList()) {
				Files.delete(file);
			}
		}
	}

	@Test
	void filePathsAreFoundInTheOutput() throws Exception {
		XtermView view = open();
		assertEquals("[{\"start\":0,\"end\":22,\"text\":\"src/main/Foo.java:12:5\",\"path\":\"src/main/Foo.java\",\"line\":12,\"column\":5}]",
				candidates(view, "src/main/Foo.java:12:5: error: x"));
		assertEquals("[{\"start\":8,\"end\":17,\"text\":\"/tmp/a.py\",\"path\":\"/tmp/a.py\",\"line\":7,\"column\":0}]",
				candidates(view, "  File \\\"/tmp/a.py\\\", line 7, in <module>"));
		assertEquals("[{\"start\":0,\"end\":16,\"text\":\"Program.cs(12,5)\",\"path\":\"Program.cs\",\"line\":12,\"column\":5}]",
				candidates(view, "Program.cs(12,5): error CS1002"));
		assertEquals("[]", candidates(view, "see https://example.org/a.js, version 1.2.3 or Makefile"));

		File directory = Files.createTempDirectory("xterm-files").toFile().getCanonicalFile();
		File env = new File(directory, "bin/env");
		Files.createDirectories(env.getParentFile().toPath());
		Files.writeString(env.toPath(), "");
		assertEquals(env, XtermView.resolveFile(env.getPath(), null));
		assertEquals(env, XtermView.resolveFile("bin/env", directory));
		assertEquals(env, XtermView.resolveFile("../" + directory.getName() + "/bin/env", directory));
		assertNull(XtermView.resolveFile("bin", directory), "a directory is not a file");
		assertNull(XtermView.resolveFile("bin/env", null));
		assertNull(XtermView.resolveFile("no/such/file.txt", directory));
		// a path of Git is relative to the root of the repository, the shell is in a directory of it
		File inRepository = new File(directory, "ecore/app/Main.java");
		Files.createDirectories(inRepository.getParentFile().toPath());
		Files.writeString(inRepository.toPath(), "");
		File shellDirectory = new File(directory, "ecore/sub");
		Files.createDirectories(shellDirectory.toPath());
		assertNull(XtermView.resolveFile("ecore/app/Main.java", shellDirectory), "no repository");
		Files.createDirectories(new File(directory, ".git").toPath());
		assertEquals(inRepository, XtermView.resolveFile("ecore/app/Main.java", shellDirectory));
		assertNull(XtermView.resolveFile("ecore/app/Other.java", shellDirectory));
		assertEquals(env, XtermView.resolveFile("bin/env", shellDirectory), "from the root of the repository");
		// only the root of the repository, not the directories between: a file of that name in one of them
		File shadow = new File(directory, "ecore/ecore/app/Main.java");
		Files.createDirectories(shadow.getParentFile().toPath());
		Files.writeString(shadow.toPath(), "");
		assertEquals(inRepository, XtermView.resolveFile("ecore/app/Main.java", shellDirectory));
		// not outside the repository, nor from the root itself
		assertNull(XtermView.resolveFile("ecore/app/Main.java", directory.getParentFile()));
		assertNull(XtermView.resolveFile("../ecore/app/Main.java", new File(directory, "ecore/ecore/x")));
		assertNull(XtermView.resolveFile("ecore/app/Other.java", directory));
		// a name that only starts with two dots, and a worktree or a submodule, whose .git is a file
		File dotted = new File(directory, "..dir/Main.java");
		Files.createDirectories(dotted.getParentFile().toPath());
		Files.writeString(dotted.toPath(), "");
		assertEquals(dotted, XtermView.resolveFile("..dir/Main.java", shellDirectory));
		Files.delete(new File(directory, ".git").toPath());
		Files.writeString(new File(directory, ".git").toPath(), "gitdir: elsewhere");
		assertEquals(inRepository, XtermView.resolveFile("ecore/app/Main.java", shellDirectory));
		assertNull(XtermView.resolveFile(" ", directory));
		assertNull(XtermView.resolveFile(null, directory));
		assertNull(XtermView.resolveFile("~/no/such/file.txt", directory));
		// a file that does not exist yet, in a directory that does: the editor opens it empty
		File missing = new File(directory, "bin/.netrc");
		assertEquals(missing, XtermView.resolveFile(missing.getPath(), null));
		assertNull(XtermView.resolveFile("bin/.netrc", directory), "only an absolute path or one of the home directory");
		assertNull(XtermView.resolveFile(new File(directory, "nodir/.netrc").getPath(), null));
		assertNull(XtermView.resolveFile(new File(directory, "bin").getPath(), null), "a directory is not a file");
		assertNull(XtermView.resolveFile("/help", null), "a word of the output, in the root");
		// a word of the output that is no path on this system: a NUL character anywhere, * on Windows (a regular
		// expression printed by grep; elsewhere, only a file that does not exist)
		assertNull(XtermView.resolveFile("a\0b", directory));
		assertNull(XtermView.resolveFile(new File(directory, "a\0b").getPath(), null));
		assertNull(XtermView.resolveFile("^\\s*#", directory));
		assertNull(XtermView.resolveFolder("a\0b", directory));
		Path dangling = Files.createSymbolicLink(new File(directory, "bin/dangling").toPath(), new File(directory, "bin/target").toPath());
		assertNull(XtermView.resolveFile(dangling.toString(), null), "a link to nothing");
		String home = System.getProperty("user.home");
		System.setProperty("user.home", directory.getPath());
		try {
			assertEquals(new File(directory, ".netrc"), XtermView.resolveFile("~/.netrc", null));
		} finally {
			System.setProperty("user.home", home);
		}
		// The page gets the answer later: a path on a network drive may take seconds.
		view.browser.evaluate("xtermResolveFilesLater(['nothing.txt'], function (files) { window.resolvedOne = JSON.stringify(files); });"
				+ "xtermResolveFilesLater([], function (files) { window.resolvedNone = JSON.stringify(files); }); return null");
		await("answers", () -> view.browser.evaluate("return window.resolvedNone || null") != null
				&& view.browser.evaluate("return window.resolvedOne || null") != null);
		assertEquals("[null]", String.valueOf(view.browser.evaluate("return window.resolvedOne")));
		assertEquals("[]", String.valueOf(view.browser.evaluate("return window.resolvedNone")));
		deleteTree(directory.toPath());
	}

	@Test
	void pathsShortenedByClaudeCodeAreFound() throws Exception {
		File directory = Files.createTempDirectory("xterm-elided").toFile().getCanonicalFile();
		try {
			File main = new File(directory, "app/src/main/java/p/Main.java");
			Files.createDirectories(main.getParentFile().toPath());
			Files.writeString(main.toPath(), "");
			assertNull(XtermView.resolveFile("app/\u2026/Main.java", directory), "not a plain path");
			assertEquals(main, XtermView.resolveElided("app/\u2026/Main.java", directory));
			assertEquals(main, XtermView.resolveElided("app/\u2026/java/p/Main.java", directory));
			assertEquals(main, XtermView.resolveElided("app\\\u2026\\p\\Main.java", directory));
			assertEquals(main, XtermView.resolveElided("\u2026/p/Main.java", directory));
			assertEquals(main, XtermView.resolveElided(directory.getPath() + "/app/\u2026/p/Main.java", directory));
			assertNull(XtermView.resolveElided(directory.getPath() + "/app/\u2026/p/Main.java", new File(directory, "app/src")),
					"only in the directory of the shell or its repository");
			assertNull(XtermView.resolveElided("app/\u2026/q/Main.java", directory));
			assertNull(XtermView.resolveElided("app/\u2026/Missing.java", directory));
			assertNull(XtermView.resolveElided("app/src/\u2026/main/java/p/Main.java", directory), "\u2026 stands for at least one directory");
			assertNull(XtermView.resolveElided("app/\u2026", directory));
			assertNull(XtermView.resolveElided("app/\u2026/\u2026/Main.java", directory));
			assertNull(XtermView.resolveElided("app/\u2026/../p/Main.java", directory));
			assertNull(XtermView.resolveElided("nowhere/\u2026/Main.java", directory));
			assertNull(XtermView.resolveElided("app/\u2026/Main.java", null));
			assertNull(XtermView.resolveElided("/\u2026/p/Main.java", directory), "not the whole disk");

			File first = new File(directory, "lib/x/a/Twice.java");
			File second = new File(directory, "lib/x/b/Twice.java");
			Files.createDirectories(first.getParentFile().toPath());
			Files.createDirectories(second.getParentFile().toPath());
			Files.writeString(first.toPath(), "");
			Files.writeString(second.toPath(), "");
			assertNull(XtermView.resolveElided("lib/\u2026/Twice.java", directory), "two files match");
			assertEquals(second, XtermView.resolveElided("lib/\u2026/b/Twice.java", directory));

			File hidden = new File(directory, ".cache/x/Hidden.java");
			Files.createDirectories(hidden.getParentFile().toPath());
			Files.writeString(hidden.toPath(), "");
			assertNull(XtermView.resolveElided("\u2026/x/Hidden.java", directory), "hidden folders are not searched");
			File workflow = new File(directory, "repo/.github/workflows/ci.yml");
			Files.createDirectories(workflow.getParentFile().toPath());
			Files.writeString(workflow.toPath(), "");
			assertEquals(workflow, XtermView.resolveElided("\u2026/.github/workflows/ci.yml", directory), "unless the path names them");

			File resource = new File(directory, "mod/src/main/resources/app.properties");
			File copy = new File(directory, "mod/target/classes/app.properties");
			Files.createDirectories(resource.getParentFile().toPath());
			Files.createDirectories(copy.getParentFile().toPath());
			Files.writeString(resource.toPath(), "");
			Files.writeString(copy.toPath(), "");
			assertNull(XtermView.resolveElided("\u2026/app.properties", directory), "an output folder only next to a build file");
			Files.writeString(new File(directory, "mod/pom.xml").toPath(), "");
			assertEquals(resource, XtermView.resolveElided("mod/\u2026/app.properties", directory), "not the copy in the output folder");
			assertEquals(copy, XtermView.resolveElided("\u2026/target/classes/app.properties", directory));
			File task = new File(directory, "mod/src/main/java/org/x/build/Task.java");
			Files.createDirectories(task.getParentFile().toPath());
			Files.writeString(task.toPath(), "");
			assertEquals(task, XtermView.resolveElided("mod/\u2026/Task.java", directory), "a package named build");

			File dotted = new File(directory, "notes\u2026/todo.txt");
			Files.createDirectories(dotted.getParentFile().toPath());
			Files.writeString(dotted.toPath(), "");
			assertEquals(dotted, XtermView.resolveFile("notes\u2026/todo.txt", directory), "a name with \u2026 in it");

			File linked = new File(directory, "links/sub/Linked.java");
			Files.createDirectories(linked.getParentFile().toPath());
			boolean links;
			try {
				Files.createSymbolicLink(linked.toPath(), main.toPath());
				links = true;
			} catch (UnsupportedOperationException | FileSystemException e) {
				if (!System.getProperty("os.name").startsWith("Windows")) {
					throw e;
				}
				links = false;
			}
			if (links) {
				assertEquals(main, XtermView.resolveElided("links/\u2026/Linked.java", directory), "a link to a file");
				File outside = Files.createTempFile("xterm-outside", ".java").toFile();
				try {
					Files.createSymbolicLink(new File(directory, "links/sub/Outside.java").toPath(), outside.toPath());
					assertNull(XtermView.resolveElided("links/\u2026/Outside.java", directory), "not a link out of the folder");
				} finally {
					Files.delete(outside.toPath());
				}
			}

			String home = System.getProperty("user.home");
			System.setProperty("user.home", directory.getPath());
			try {
				assertNull(XtermView.resolveElided("~/\u2026/p/Main.java", directory), "nor the whole home directory");
				assertNull(XtermView.resolveElided("\u2026/java/p/Main.java", directory), "not from the home directory");
			} finally {
				System.setProperty("user.home", home);
			}

			List<String> opened = new ArrayList<>();
			XtermView view = open(new XtermView() {
				@Override
				void openFile(File file, int line, int column) {
					opened.add(file.getPath());
				}
			});
			assertEquals("[{\"start\":7,\"end\":24,\"text\":\"app\\\\\u2026\\\\p\\\\Main.java\",\"path\":\"app\\\\\u2026\\\\p\\\\Main.java\",\"line\":0,\"column\":0}]",
					candidates(view, "Update(app\\\\\u2026\\\\p\\\\Main.java)"));
			run(view, "cd '" + shellPath(directory) + "' && printf 'Update(app/\\342\\200\\246/p/Main.java)\\n'", "Update(app/\u2026/p/Main.java)");
			awaitLink(view, "app/\u2026/p/Main.java");
			click(view, "app/\u2026/p/Main.java", true);
			await("file opened", () -> opened.size() == 1);
			assertEquals(main.getPath(), opened.get(0));
		} finally {
			deleteTree(directory.toPath());
		}
	}

	private static String candidates(XtermView view, String line) {
		return String.valueOf(view.browser.evaluate("return JSON.stringify(xtermFileLinkCandidates(\"" + line + "\"))"));
	}

	@Test
	void shiftEnterRunsTheCommandAtThePromptAndIsAltEnterForPrograms() throws Exception {
		XtermView view = open();
		type(view, "echo shift-$((2*3))");
		shiftEnter(view);
		await("command run by Shift+Enter", () -> screen(view).contains("shift-6\n"));

		// A program in the foreground receives ESC CR, as Claude Code expects for a new line. On Windows
		// the pseudo console turns it into Alt+Enter for the native programs, such as Claude Code on
		// Node, which read it back as ESC CR: the programs of Git Bash do not.
		if (TestWorkbench.WINDOWS) {
			// Node takes a while to start on Windows: a key typed before it reads in raw mode is lost.
			await("shell back at the prompt", () -> screen(view).matches("(?s).*shift-6\\n.*\\$.*"));
			type(view, "node -e 'process.stdin.setRawMode(true); process.stdin.once(\"data\", function (d) {"
					+ " console.log(\"got\" + JSON.stringify(String(d))); process.exit(); }); console.log(\"re\" + \"ady\")'\r");
			await("program ready", () -> screen(view).contains("\nready"), 60000);
			shiftEnter(view);
			await("Alt+Enter received", () -> screen(view).contains("got\"\\u001b\\r\""));
		} else {
			type(view, "cat -v\r");
			await("program running", view::isDirty);
			shiftEnter(view);
			type(view, "\r");
			await("Alt+Enter received", () -> screen(view).contains("^["));
			type(view, "\u0003");
		}

		// The program ends after it printed: the shell is at its prompt once it is back
		await("shell back at the prompt", () -> !view.isDirty());

		// A view running a program of its own always sends it ESC CR.
		XtermView program = new XtermView();
		ShellProfiles.setDefaultCommandLine(SHELL + " -c \"cat -v\"");
		workbench.open(program, "program", null);
		assertEquals("\u001b\r", program.shiftEnterSequence());
		assertEquals("\r", view.shiftEnterSequence());
	}

	private static void shiftEnter(XtermView view) {
		view.browser.execute("document.querySelector('.xterm-helper-textarea').dispatchEvent(new KeyboardEvent('keydown', "
				+ "{key: 'Enter', code: 'Enter', shiftKey: true, bubbles: true, cancelable: true}))");
	}

	@Test
	void findBarHighlightsTheMatches() throws Exception {
		XtermView view = open();
		run(view, "echo nee''dle-1 nee''dle-2 NEE''DLE-3", "needle-1");
		menuAction("Find").run();
		await("find bar", () -> Boolean.TRUE.equals(view.browser.evaluate("return document.getElementById('find').classList.contains('open')")));
		find(view, "needle");
		await("matches counted", () -> findCount(view).equals("1 of 3") || findCount(view).equals("3 of 3"));
		String first = findCount(view);
		view.browser.execute("document.getElementById('find-input').dispatchEvent(new KeyboardEvent('keydown', {key: 'Enter', bubbles: true}))");
		await("next match", () -> !findCount(view).equals(first));

		view.browser.execute("document.getElementById('find-case').click()");
		await("case sensitive", () -> findCount(view).endsWith("of 2"));
		find(view, "nomatch");
		await("no match", () -> findCount(view).equals("No results"));
		view.browser.execute("document.getElementById('find-regex').click()");
		find(view, "NEE[D]LE-[0-9]");
		await("regular expression", () -> findCount(view).equals("1 of 1"));
		find(view, "(");
		await("invalid regular expression", () -> findCount(view).equals("No results"));
		find(view, "");
		await("empty search", () -> findCount(view).isEmpty());

		// Escape closes the bar and gives the keyboard back to the terminal.
		view.browser.execute("document.getElementById('find-input').dispatchEvent(new KeyboardEvent('keydown', {key: 'Escape', bubbles: true}))");
		assertEquals(Boolean.FALSE, view.browser.evaluate("return document.getElementById('find').classList.contains('open')"));
		run(view, "echo still-typing", "still-typing\n");

		// Ctrl+Shift+F in the terminal opens it again, it is not sent to the shell.
		view.browser.execute("document.querySelector('.xterm-helper-textarea').dispatchEvent(new KeyboardEvent('keydown', "
				+ "{key: 'F', code: 'KeyF', ctrlKey: true, shiftKey: true, bubbles: true, cancelable: true}))");
		assertEquals(Boolean.TRUE, view.browser.evaluate("return document.getElementById('find').classList.contains('open')"));
		view.browser.execute("document.getElementById('find-close').click()");
		assertEquals(Boolean.FALSE, view.browser.evaluate("return document.getElementById('find').classList.contains('open')"));
	}

	/** The action of the view menu whose label starts with the text. */
	private IAction menuAction(String label) {
		for (var item : workbench.viewMenu.getItems()) {
			if (item instanceof ActionContributionItem action && action.getAction().getText().startsWith(label)) {
				return action.getAction();
			}
		}
		throw new AssertionError("No " + label + " in the view menu");
	}

	private static void find(XtermView view, String text) {
		view.browser.execute("var input = document.getElementById('find-input'); input.value = '" + text
				+ "'; input.dispatchEvent(new Event('input'))");
	}

	private static String findCount(XtermView view) {
		return String.valueOf(view.browser.evaluate("return document.getElementById('find-count').textContent"));
	}

	@Test
	void theTerminalPageCannotBeReplacedByAnotherPage() throws Exception {
		XtermView view = open();
		// Another page would get the java* functions, among them the keyboard of the shell.
		view.browser.execute("window.location.href = 'file:///etc/'");
		view.browser.execute("window.open('http://example.org/')");
		pump(1000);
		assertEquals(Boolean.TRUE, view.browser.evaluate("return typeof window.xtermWrite === 'function'"));
		run(view, "echo still-$((1+2))", "still-3");

		assertTrue(view.isOwnPage("about:blank"));
		assertFalse(view.isOwnPage(null));
		assertFalse(view.isOwnPage("http://example.org/"));
		assertFalse(view.isOwnPage("file:///etc/passwd"));
		assertFalse(view.isOwnPage("not a uri"));
		String page = String.valueOf(view.browser.evaluate("return location.href"));
		assertTrue(view.isOwnPage(page), page);
		assertFalse(view.isOwnPage(page + "?other"));
	}

	@Test
	void onlyWebLinksAreOpenedAndNoFileIsEverRun() {
		assertTrue(XtermView.isWebLink("https://example.org/a?b=c"));
		assertTrue(XtermView.isWebLink("HTTP://example.org"));
		assertFalse(XtermView.isWebLink("file:///usr/bin/xterm"));
		assertFalse(XtermView.isWebLink("javascript:alert(1)"));
		assertFalse(XtermView.isWebLink("smb://server/share"));
		assertFalse(XtermView.isWebLink("http:/no-host"));
		assertFalse(XtermView.isWebLink("/usr/bin/xterm"));
		assertFalse(XtermView.isWebLink("http://bad host/"));
		assertFalse(XtermView.isWebLink(null));
		assertEquals("&lt;b&gt;a&amp;b&lt;/b&gt;", XtermView.escapeHtml("<b>a&b</b>"));

		// A file whose default editor is a program of the system opens in the text editor.
		assertEquals(FileOpener.TEXT_EDITOR, FileOpener.editorId(null));
		assertEquals(FileOpener.TEXT_EDITOR,
				FileOpener.editorId(new Fake().on("isOpenExternal", args -> true).as(IEditorDescriptor.class)));
		assertEquals(FileOpener.TEXT_EDITOR,
				FileOpener.editorId(new Fake().on("isOpenInPlace", args -> true).as(IEditorDescriptor.class)));
		assertEquals("org.eclipse.jdt.ui.CompilationUnitEditor", FileOpener.editorId(
				new Fake().on("getId", args -> "org.eclipse.jdt.ui.CompilationUnitEditor").as(IEditorDescriptor.class)));
	}

	@Test
	void directoriesAnnouncedByTheShellAreParsed() {
		assertEquals(new File("/home/me/my project"), XtermView.parseDirectory("file://host/home/me/my%20project"));
		assertEquals(new File("C:/Users/me"), XtermView.parseDirectory("file:///C:/Users/me"));
		assertEquals(new File("C:\\Users\\me"), XtermView.parseDirectory(" C:\\Users\\me "));
		assertNull(XtermView.parseDirectory("file://host/bad path"));
		assertNull(XtermView.parseDirectory("file://host"));
		assertNull(XtermView.parseDirectory(" "));
		assertNull(XtermView.parseDirectory(null));
	}

	/** Drops data on the terminal as the browser does when the user releases a drag over it. */
	private static void drop(XtermView view, String uris, String text) {
		view.browser.execute("var data = new DataTransfer();" //
				+ (uris == null ? "" : "data.setData('text/uri-list', '" + uris + "');") //
				+ (text == null ? "" : "data.setData('text/plain', '" + text + "');") //
				+ "document.querySelector('.xterm').dispatchEvent(new DragEvent('drop', "
				+ "{dataTransfer: data, bubbles: true, cancelable: true}));");
	}

	@Test
	void droppedFilesAreTypedAsQuotedPaths() throws Exception {
		XtermView view = open();
		type(view, "printf '<%s>' ");
		drop(view, "# comment\\r\\nfile:///tmp/my%20dir/it%27s\\r\\nfile:///usr/share\\r\\nhttp://example.org/", null);
		type(view, "\r");
		await("dropped paths", () -> screen(view).contains("</tmp/my dir/it's></usr/share>"));

		// Resources dragged from an Eclipse view: the browser does not know their path.
		IResource resource = new Fake().on("getLocation", args -> IPath.fromOSString("/usr/lib")).as(IResource.class);
		LocalSelectionTransfer.getTransfer().setSelection(new StructuredSelection(new Object[] {resource, new File("/etc"), "other"}));
		try {
			type(view, "printf '[%s]' ");
			drop(view, "", "ignored");
			type(view, "\r");
			await("dragged resources", () -> screen(view).contains("[/usr/lib][/etc]"));
		} finally {
			LocalSelectionTransfer.getTransfer().setSelection(null);
		}

		// Plain text, from an editor for instance.
		type(view, "echo ");
		drop(view, null, "dropped-text");
		type(view, "\r");
		await("dropped text", () -> screen(view).contains("dropped-text\n"));
	}

	@Test
	void pathsAndTitlesOfTheShellsOfWindowsAreUnderstood() {
		// Directories announced by the bash of Git for Windows, MSYS2 or Cygwin.
		String gitBash = "\"C:\\Program Files\\Git\\usr\\bin\\bash.exe\" --login -i";
		assertEquals("C:\\Users\\me", XtermView.windowsPath("/c/Users/me", gitBash));
		assertEquals("D:\\a b", XtermView.windowsPath("/cygdrive/d/a b", null));
		assertEquals("C:\\", XtermView.windowsPath("/c", gitBash));
		assertEquals("C:\\Users", XtermView.windowsPath("\\c\\Users", null), "as a File of Windows gives it");
		assertEquals("C:\\Program Files\\Git\\usr\\share", XtermView.windowsPath("/usr/share", gitBash));
		assertEquals("C:\\Git\\etc", XtermView.windowsPath("/etc", "C:/Git/bin/bash.exe"));
		assertEquals("/usr/share", XtermView.windowsPath("/usr/share", "cmd.exe"), "not a bash of Windows");
		assertEquals("C:\\Users\\me", XtermView.windowsPath("C:\\Users\\me", gitBash));
		assertEquals("\\\\server\\share", XtermView.windowsPath("\\\\server\\share", gitBash));

		// The pseudo console of Windows names the window after the program: not a title.
		assertTrue(XtermView.isProgramPath("C:\\Program Files\\Git\\usr\\bin\\bash.exe", gitBash));
		assertTrue(XtermView.isProgramPath("C:\\WINDOWS\\System32\\WindowsPowerShell\\v1.0\\powershell.exe",
				"powershell.exe -NoLogo"));
		assertTrue(XtermView.isProgramPath("C:\\Windows\\system32\\cmd.exe ", "cmd.exe /c claude.cmd"));
		assertTrue(XtermView.isProgramPath("Administrator: C:\\Program Files\\PowerShell\\7\\pwsh.exe", "pwsh.exe"),
				"elevated");
		assertTrue(XtermView.isProgramPath("Administrateur : C:\\Windows\\system32\\cmd.exe", "cmd.exe"));
		assertFalse(XtermView.isProgramPath("Build: C:\\work\\app.exe", "cmd.exe"), "another program");
		assertFalse(XtermView.isProgramPath("bash.exe", "bash.exe"), "not a path");
		assertFalse(XtermView.isProgramPath("MINGW64:/c/Users/me", gitBash));
		assertFalse(XtermView.isProgramPath("/usr/bin/vim", "/bin/bash"));
		assertFalse(XtermView.isProgramPath("C:\\x\\bash.exe - vim", gitBash));
		assertFalse(XtermView.isProgramPath("/bin/bash", ""));
	}

	@Test
	void droppedPathsAreQuotedForTheShell() {
		assertEquals("/usr/share '/tmp/a b' ", XtermView.quotePaths(List.of("/usr/share", "/tmp/a b"), "/bin/bash"));
		assertEquals("'it'\\''s' ", XtermView.quotePaths(List.of("it's"), "zsh -l"));
		assertEquals("C:/Users/me/a.txt 'C:/Program Files/x' ",
				XtermView.quotePaths(List.of("C:\\Users\\me\\a.txt", "C:\\Program Files\\x"), "\"C:\\Git\\bin\\bash.exe\" --login -i"));
		assertEquals("C:\\Users\\me \"C:\\Program Files\\x\" \"a&b\" ",
				XtermView.quotePaths(List.of("C:\\Users\\me", "C:\\Program Files\\x", "a&b"), "cmd.exe"));
		assertEquals("C:\\Users\\me 'C:\\My Files\\it''s' ",
				XtermView.quotePaths(List.of("C:\\Users\\me", "C:\\My Files\\it's"), "powershell.exe -NoLogo"));
		assertEquals("'a b' ", XtermView.quotePaths(List.of("a b"), "pwsh"));
		assertEquals("x ", XtermView.quotePaths(List.of("x"), null));
		assertEquals("/mnt/c/Users/me/a.txt '/mnt/d/My Files/it'\\''s' /home/me / ",
				XtermView.quotePaths(List.of("C:\\Users\\me\\a.txt", "d:\\My Files\\it's", "\\\\wsl$\\Ubuntu\\home\\me",
						"\\\\wsl.localhost\\Ubuntu"), "C:\\Windows\\System32\\wsl.exe -d Ubuntu"));
		assertEquals("/mnt/c/ ", XtermView.quotePaths(List.of("C:\\"), "wsl"));
		assertEquals("'//server/share/a b' ", XtermView.quotePaths(List.of("\\\\server\\share\\a b"), "wsl.exe"));
		assertEquals(List.of(new File("C:/Users/me").getPath()), XtermView.droppedPaths("file:/C:/Users/me"));
		assertEquals(List.of(new File("//server/share/x").getPath()), XtermView.droppedPaths("file://server/share/x"));
		assertEquals(List.of(new File("/tmp").getPath()), XtermView.droppedPaths("file://localhost/tmp"));
		assertEquals(List.of(), XtermView.droppedPaths("file:bad path\nfile:"));
		assertEquals(List.of(), XtermView.droppedPaths(null));
	}

	@Test
	void closingAskForConfirmationWhileACommandRuns() throws Exception {
		List<Boolean> answers = new ArrayList<>(List.of(false, true));
		int[] asked = {0};
		List<Integer> properties = new ArrayList<>();
		XtermView view = open(new XtermView() {
			@Override
			boolean confirmClose() {
				asked[0]++;
				return answers.remove(0);
			}
		});
		view.addPropertyListener((source, property) -> properties.add(property));
		assertFalse(view.isDirty());
		assertTrue(view.isSaveOnCloseNeeded());
		assertFalse(view.isSaveAsAllowed());
		assertEquals(XtermView.NO, view.promptToSaveOnClose(), "nothing runs: closed without asking");
		assertEquals(0, asked[0]);

		type(view, "sleep 30\r");
		await("dirty while the command runs", () -> properties.contains(IWorkbenchPartConstants.PROP_DIRTY));
		assertTrue(view.isDirty());
		assertEquals(XtermView.CANCEL, view.promptToSaveOnClose(), "the user keeps the terminal");
		assertEquals(XtermView.NO, view.promptToSaveOnClose(), "the user closes it anyway");
		assertEquals(2, asked[0]);
		assertFalse(view.isDirty(), "the user said so: not modified, so not in the list of the resources to save");
		assertEquals(XtermView.NO, view.promptToSaveOnClose(), "not asked twice");
		assertEquals(2, asked[0]);
		// Back in the terminal, which still runs the command: closing it is asked again.
		view.setFocus();
		assertTrue(view.isDirty());
		view.doSave(null);
		view.doSaveAs();
		assertTrue(view.isDirty(), "saving does not stop the command");

		properties.clear();
		type(view, "\u0003");
		await("clean once the command is over", () -> properties.contains(IWorkbenchPartConstants.PROP_DIRTY));
		assertFalse(view.isDirty());
		assertEquals(XtermView.NO, view.promptToSaveOnClose());
		assertEquals(2, asked[0]);
	}

	@Test
	void stateOfAnEarlierSessionDoesNotOverrideTheChosenDirectory() throws Exception {
		XMLMemento memento = XMLMemento.createWriteRoot("view");
		memento.putString("shell", "/bin/sh");
		memento.putString("directory", "/usr");
		List<XtermView> opened = new ArrayList<>();
		workbench.page.on("showView", args -> {
			try {
				XtermView view = new XtermView();
				workbench.open(view, (String) args[1], memento);
				opened.add(view);
			} catch (Exception e) {
				throw new AssertionError(e);
			}
			return null;
		});
		XtermView.open(workbench.page.as(IWorkbenchPage.class), SHELL, OTHER_FOLDER);
		XtermView view = opened.get(0);
		assertEquals("bash", view.getPartName());
		await("shell prompt", () -> screen(view).contains("$"));
		run(view, "echo chosen=$PWD", "chosen=" + shellPath(OTHER_FOLDER));
	}

	/** The first bash of the shell menu: bash on Linux and macOS, Git Bash on Windows. */
	private static int bashIndex(List<ShellProfiles.Profile> profiles) {
		for (int i = 0; i < profiles.size(); i++) {
			if (profiles.get(i).name().toLowerCase().contains("bash")) {
				return i;
			}
		}
		throw new AssertionError("no bash in " + profiles);
	}
}
