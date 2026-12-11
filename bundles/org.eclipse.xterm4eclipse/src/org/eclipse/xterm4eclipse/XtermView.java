package org.eclipse.xterm4eclipse;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.commands.Command;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.core.commands.ParameterizedCommand;
import org.eclipse.core.commands.common.CommandException;
import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.Adapters;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.e4.ui.model.application.ui.basic.MPart;
import org.eclipse.e4.ui.workbench.IPresentationEngine;
import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.IAction;
import org.eclipse.jface.action.IMenuCreator;
import org.eclipse.jface.action.IMenuManager;
import org.eclipse.jface.action.IToolBarManager;
import org.eclipse.jface.bindings.Binding;
import org.eclipse.jface.bindings.keys.KeySequence;
import org.eclipse.jface.util.IPropertyChangeListener;
import org.eclipse.jface.util.LocalSelectionTransfer;
import org.eclipse.jface.dialogs.InputDialog;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.jface.resource.JFaceResources;
import org.eclipse.jface.viewers.DecorationOverlayIcon;
import org.eclipse.jface.viewers.IDecoration;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.SWTError;
import org.eclipse.swt.SWTException;
import org.eclipse.swt.browser.Browser;
import org.eclipse.swt.browser.BrowserFunction;
import org.eclipse.swt.browser.LocationListener;
import org.eclipse.swt.browser.ProgressListener;
import org.eclipse.swt.dnd.Clipboard;
import org.eclipse.swt.dnd.DND;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.dnd.Transfer;
import org.eclipse.swt.events.TraverseEvent;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.program.Program;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Layout;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IPartListener2;
import org.eclipse.ui.IMemento;
import org.eclipse.ui.ISharedImages;
import org.eclipse.ui.ISaveablePart2;
import org.eclipse.ui.IURIEditorInput;
import org.eclipse.ui.IViewSite;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchPartConstants;
import org.eclipse.ui.IWorkbenchPartReference;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.handlers.IHandlerService;
import org.eclipse.ui.keys.IBindingService;
import org.eclipse.ui.part.ViewPart;
import org.eclipse.ui.progress.IWorkbenchSiteProgressService;
import org.eclipse.xterm4eclipse.spi.Terminal;
import org.eclipse.xterm4eclipse.spi.TerminalCompanion;
import org.eclipse.xterm4eclipse.workbench.MoveToEditorAreaAction;

/**
 * A terminal view rendered by xterm.js (the terminal emulator used by VS Code) inside an SWT
 * browser, connected to a local shell through a pseudo terminal.
 */
public class XtermView extends ViewPart implements PtySession.Listener, ISaveablePart2 {

	public static final String ID = "org.eclipse.xterm4eclipse.view"; //$NON-NLS-1$

	private static final int MAX_PENDING_BYTES = 1024 * 1024;
	private static final int MAX_TITLE_LENGTH = 30;
	private static final String OS_NAME = System.getProperty("os.name", "").toLowerCase(); //$NON-NLS-1$ //$NON-NLS-2$
	private static final boolean IS_WINDOWS = OS_NAME.contains("win"); //$NON-NLS-1$
	private static final boolean IS_MAC = OS_NAME.contains("mac"); //$NON-NLS-1$
	private static final long FAILED_START_MILLIS = 2000;
	private static final String FOCUS_IN = "\u001b[I"; //$NON-NLS-1$
	private static final String FOCUS_OUT = "\u001b[O"; //$NON-NLS-1$
	/** Output within this delay after a key press is its echo. */
	private static final long ECHO_MILLIS = 1000;
	/** A command must run at least this long to show as running, and its end to be signalled. */
	private static final long RUNNING_MILLIS = 500;
	/** Output must flow at least this long to count as work whose end is worth signalling. */
	private static final long WORK_MILLIS = 2000;
	/** Silence after which the work of a foreground program is considered finished. */
	private static final long QUIET_MILLIS = 1500;
	private static final String MEMENTO_SHELL = "shell"; //$NON-NLS-1$
	private static final String MEMENTO_DIRECTORY = "directory"; //$NON-NLS-1$
	private static final String MEMENTO_NAME = "name"; //$NON-NLS-1$
	private static final String MEMENTO_COLUMNS = "columns"; //$NON-NLS-1$
	private static final String MEMENTO_ROWS = "rows"; //$NON-NLS-1$
	/** The values of the view itself in its memento: the others are those of the extensions. */
	private static final Set<String> MEMENTO_KEYS = Set.of(MEMENTO_SHELL, MEMENTO_DIRECTORY, MEMENTO_NAME,
			MEMENTO_COLUMNS, MEMENTO_ROWS);

	/** How long the browser may stay hidden while its page loads: the first WebView2 takes seconds. */
	static int revealTimeoutMillis = 5000;

	/** Shell requested by the "New Terminal" menu for the view that is about to be created. */
	private static String nextCommandLine;
	/** Directory requested by "Show in Xterm" for the view that is about to be created. */
	private static File nextDirectory;
	/** Text that "Run Selected Text in Terminal" sends to the view that is about to be created. */
	private static String nextInput;
	/** Name and saved screen of a terminal of an earlier version that comes back as a view. */
	private static String nextName;
	private static byte[] nextHistory;
	/** The terminal the user worked in last, where "Run Selected Text in Terminal" runs the text. */
	private static XtermView lastActive;

	Browser browser;
	/** The java* functions of the page, by name, called through a single BrowserFunction, see {@link #registerJavaCall()} */
	private final Map<String, JsFunction> functions = new LinkedHashMap<>();
	/** The script that defines the java* functions in the page, see {@link #registerJavaCall()} */
	private String javaFunctionsScript;
	/** The single BrowserFunction of the page, created once the page is loaded, see {@link #registerJavaCall()} */
	private BrowserFunction javaCall;
	private Display display;
	private Clipboard clipboard;
	private volatile PtySession session;
	/**
	 * Counts the starts and stops of the shell: a shell whose start ends after another start, or after
	 * the view is closed, is ended at once.
	 */
	private volatile int sessionGeneration;
	private final Object sessionLock = new Object();
	/** What the user typed while the shell starts, sent to it once started; {@code null} when no shell is starting. */
	private List<Input> startingInput;

	private record Input(String data, boolean binary) {
	}

	/** Creating a pseudo console blocks for up to seconds (ConPTY, an antivirus): never on the UI thread. */
	private static final ExecutorService SHELL_STARTS = Executors.newCachedThreadPool(runnable -> {
		Thread thread = new Thread(runnable, "Xterm shell start"); //$NON-NLS-1$
		thread.setDaemon(true);
		return thread;
	});
	/** The last screen sent by the page, which the workbench saves without waiting for the browser. */
	private volatile String lastSnapshot;
	/** The screen last written to the content file, on the thread of {@link #SCREEN_WRITES} only. */
	private String writtenSnapshot;
	/** The silence after an output before the page sends the screen, 0 for never. */
	static int snapshotMillis = 2000;
	/** The workbench saves the state of the views periodically, on the UI thread: the disk waits here. */
	private static final ExecutorService SCREEN_WRITES = Executors.newSingleThreadExecutor(runnable -> {
		Thread thread = new Thread(runnable, "Xterm screen saver"); //$NON-NLS-1$
		thread.setDaemon(true);
		return thread;
	});

	/** What the tab icon tells about the shell. */
	private enum Activity {
		/** The shell waits at its prompt. */
		IDLE(null),
		/** A command runs in the foreground. */
		RUNNING("icons/ovr-running.png"), //$NON-NLS-1$
		/** A command has finished, or a program asked for attention, and the user has not looked yet. */
		DONE("icons/ovr-done.png"); //$NON-NLS-1$

		/** The badge drawn over the icon of the shell, {@code null} for none. */
		final String overlay;

		Activity(String overlay) {
			this.overlay = overlay;
		}
	}

	private final Image[] activityImages = new Image[Activity.values().length];
	private Activity activity = Activity.IDLE;
	private ScheduledExecutorService activityPoller;
	private volatile boolean lastBusy;
	/** When the poller saw the current command start, or 0. */
	private volatile long busySince;
	/** The current command has run for {@link #RUNNING_MILLIS} at least. */
	private volatile boolean longRunning;

	/**
	 * A program that stays in the foreground, such as Claude Code, never "finishes": the end of its
	 * work shows as output that flows for a while (spinner, progress) and then stops. The output that
	 * closely follows a key press is the echo of the typing, not work.
	 */
	private final Object outputActivity = new Object();
	private long lastInputMillis;
	private long lastOutputMillis;
	/** Start of the current stretch of continuous output, 0 if there is none. */
	private long workStartMillis;
	private String commandLine;
	/** Name given by the user, which the titles set by the programs no longer replace. */
	private String customName;
	/** The page of the terminal, the only one the browser may show. */
	private File pageFile;
	private long sessionStart;
	/** The shell or program has ended and the view stays open: Enter starts it again. */
	private volatile boolean ended;
	/** Screen content saved before the last Eclipse shutdown, replayed once when the view opens. */
	private byte[] restoredContent;
	private File workingDirectory;
	/** Opened by the user, not restored by Eclipse: an extension may ask something before its program starts. */
	private boolean openedByUser;
	/** What the extensions keep with the terminal, for example the conversation of a coding agent. */
	private final Map<String, String> extensionState = new LinkedHashMap<>();
	/** What the extension that knows the program of the terminal does in it, if there is one. */
	private TerminalCompanion companion;
	private boolean companionLooked;
	/** The next start of the program is its return: after a restart of Eclipse, or after it failed. */
	private boolean resumeProgram;
	/** An extension has shown a message since the program was asked to start. */
	private boolean printedBeforeStart;
	/** Directory announced by the shell itself through an escape sequence, if it does so. */
	private File reportedDirectory;
	/** Text to run once the shell has started. */
	private String pendingInput;
	/** Moves the view to the editor area, or back to the views. */
	private MoveToEditorAreaAction moveAction;
	/** The user said to close the view although a command runs in it: it is not modified any more. */
	private volatile boolean closeConfirmed;
	private int cols = 80;
	private int rows = 24;
	/** The size of the last terminal that was laid out: the guess for a new one whose page is not loaded yet. */
	static int lastCols;
	static int lastRows;
	/** The size this view had when Eclipse was closed. */
	private int savedCols;
	private int savedRows;
	/** The page can show the output: until then it waits in {@link #pending}. */
	private volatile boolean pageReady;
	/** The shell was started while the page was loading, see {@link #startEarly()}. */
	private boolean startedEarly;
	private int shellsStarted;
	/** The size of the shell started early. */
	private int earlyCols;
	private int earlyRows;
	/** The page has told its size. */
	private boolean laidOut;
	private boolean keyFilterDisabled;

	private final ByteArrayOutputStream pending = new ByteArrayOutputStream();
	private boolean flushScheduled;

	private final IPropertyChangeListener themeListener = event -> {
		if (!display.isDisposed()) {
			// Let the CSS engine restyle the widgets first.
			display.asyncExec(this::applyTheme);
		}
	};

	private final IPartListener2 partListener = new IPartListener2() {
		@Override
		public void partActivated(IWorkbenchPartReference ref) {
			if (ref.getPart(false) == XtermView.this) {
				lastActive = XtermView.this;
				setKeyFilterEnabled(false);
				clearDone();
				// The user may also have dragged the view to or from the editor area.
				if (moveAction != null) {
					moveAction.update();
				}
			}
		}

		@Override
		public void partDeactivated(IWorkbenchPartReference ref) {
			if (ref.getPart(false) == XtermView.this) {
				setKeyFilterEnabled(true);
			}
		}
	};

	@Override
	public void init(IViewSite site, IMemento memento) throws PartInitException {
		super.init(site, memento);
		if (site.getSecondaryId() != null) {
			OPEN_IDS.add(site.getSecondaryId());
		}
		// Opened by the user: the state that Eclipse may still hold for this view from an earlier
		// session must not override the shell and directory just chosen.
		boolean requested = nextCommandLine != null;
		pendingInput = nextInput;
		nextInput = null;
		openedByUser = requested;
		if (requested) {
			commandLine = nextCommandLine;
			nextCommandLine = null;
			workingDirectory = nextDirectory;
			nextDirectory = null;
			customName = nextName;
			nextName = null;
			restoredContent = nextHistory;
			nextHistory = null;
		} else if (memento != null && memento.getString(MEMENTO_SHELL) != null) {
			commandLine = memento.getString(MEMENTO_SHELL);
		} else {
			commandLine = ShellProfiles.defaultCommandLine();
		}
		if (memento != null && !requested) {
			customName = memento.getString(MEMENTO_NAME);
			// What the extensions kept, which they check: it may go into a command line.
			for (String key : memento.getAttributeKeys()) {
				String value = memento.getString(key);
				if (!MEMENTO_KEYS.contains(key) && value != null) {
					extensionState.put(key, value);
				}
			}
			resumeProgram = true;
			Integer columns = memento.getInteger(MEMENTO_COLUMNS);
			Integer lines = memento.getInteger(MEMENTO_ROWS);
			if (columns != null && lines != null && columns > 0 && lines > 0) {
				savedCols = columns;
				savedRows = lines;
			}
			String directory = memento.getString(MEMENTO_DIRECTORY);
			if (directory != null && new File(directory).isDirectory()) {
				workingDirectory = new File(directory);
			}
			try {
				Path file = contentFile();
				if (XtermPlugin.isEnabled(XtermPlugin.PREF_RESTORE_HISTORY) && Files.isReadable(file)) {
					restoredContent = Files.readAllBytes(file);
				}
			} catch (IOException | RuntimeException e) {
				XtermPlugin.log("Could not restore the terminal content", e); //$NON-NLS-1$
			}
		}
	}

	@Override
	public void saveState(IMemento memento) {
		memento.putString(MEMENTO_SHELL, commandLine);
		if (laidOut) {
			memento.putInteger(MEMENTO_COLUMNS, cols);
			memento.putInteger(MEMENTO_ROWS, rows);
		}
		if (customName != null) {
			memento.putString(MEMENTO_NAME, customName);
		}
		extensionState.forEach(memento::putString);
		File directory = session != null ? session.currentDirectory() : null;
		if (directory == null) {
			directory = reportedDirectory != null ? reportedDirectory : workingDirectory;
		}
		if (directory != null) {
			memento.putString(MEMENTO_DIRECTORY, directory.getAbsolutePath());
		}
		if (browser == null || browser.isDisposed()) {
			return;
		}
		boolean closing = workbench().isClosing();
		if (!XtermPlugin.isEnabled(XtermPlugin.PREF_RESTORE_HISTORY)) {
			lastSnapshot = null;
			saveScreen(contentFile(), null, closing);
			return;
		}
		String text = lastSnapshot;
		if (closing) {
			// The last save: the screen may have changed since the page sent it.
			try {
				Object content = browser.evaluate("return window.xtermSerialize ? xtermSerialize() : ''"); //$NON-NLS-1$
				if (content instanceof String current && !current.isEmpty()) {
					text = current;
				}
			} catch (SWTException e) {
				XtermPlugin.log("Could not save the terminal content", e); //$NON-NLS-1$
			}
		}
		if (text == STALE_SCREEN) {
			// No screen of the new shell yet: better none than that of the previous one.
			saveScreen(contentFile(), null, closing);
		} else if (text != null) {
			saveScreen(contentFile(), text, closing);
		}
	}

	/** The value of {@link #lastSnapshot} once its shell has ended, compared by identity. */
	private static final String STALE_SCREEN = new String();

	/**
	 * Writes the screen to the file, or deletes the file for {@code null}, away from the UI thread.
	 *
	 * @param wait
	 *            until it is done: Eclipse is closing, and the thread does not keep it running
	 */
	private void saveScreen(Path file, String text, boolean wait) {
		Future<?> done = SCREEN_WRITES.submit(() -> {
			try {
				if (text == null) {
					Files.deleteIfExists(file);
					writtenSnapshot = null;
				} else if (text == writtenSnapshot && Files.isRegularFile(file)) {
					// The same string: the page has sent nothing new since.
				} else {
					Files.createDirectories(file.getParent());
					Files.writeString(file, text, StandardCharsets.UTF_8);
					writtenSnapshot = text;
				}
			} catch (IOException | RuntimeException e) {
				XtermPlugin.log("Could not save the terminal content", e); //$NON-NLS-1$
			}
		});
		if (wait) {
			try {
				done.get(10, TimeUnit.SECONDS);
			} catch (java.util.concurrent.ExecutionException | TimeoutException e) {
				XtermPlugin.log("Could not save the terminal content", e); //$NON-NLS-1$
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
	}

	/** The file holding the saved screen of this view, one per view instance. */
	private Path contentFile() {
		String secondaryId = getViewSite().getSecondaryId();
		String name = secondaryId == null ? "main" : secondaryId.replaceAll("[^A-Za-z0-9_-]", "_"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		return XtermPlugin.stateDirectory().resolve(name + SCREEN_SUFFIX);
	}

	@Override
	public void createPartControl(Composite parent) {
		display = parent.getDisplay();
		setPartName(customName != null ? customName : ShellProfiles.displayName(commandLine));
		clipboard = new Clipboard(display);
		if (workingDirectory == null) {
			workingDirectory = resolveWorkingDirectory();
		}

		// On Windows the default can still be Internet Explorer, which cannot run xterm.js.
		browser = new Browser(parent, IS_WINDOWS ? SWT.EDGE : SWT.NONE);
		// A browser is white until its page is drawn: keep it hidden behind the themed background of
		// the view until the terminal is ready, with a deadline in case the page never says so.
		browser.setVisible(false);
		// Hidden is not enough on Windows: SWT shows the WebView2 of a hidden browser again each time it
		// is resized, white until the page is drawn. So it also stays out of the view, at its full size
		// for the terminal to have its columns and rows.
		parent.setLayout(new BrowserLayout());
		display.timerExec(revealTimeoutMillis, this::reveal);
		registerFunctions();
		javaFunctionsScript = javaFunctions();
		// The java* functions give the page the keyboard of the shell: no other page may ever be
		// loaded in this browser, nor open a window of its own.
		browser.addLocationListener(LocationListener.changingAdapter(event -> {
			event.doit = isOwnPage(event.location);
			if (!event.doit) {
				XtermPlugin.log("Blocked a navigation of the terminal to " + event.location, null); //$NON-NLS-1$
			}
		}));
		browser.addOpenWindowListener(event -> event.required = true);
		browser.addTraverseListener(XtermView::keepKeysOfTheTerminal);
		if ("gtk".equals(SWT.getPlatform())) { //$NON-NLS-1$
			// The WebKitGTK of SWT keeps Escape from the page, it only tells the SWT listeners: Escape
			// did not reach Claude Code or vim.
			browser.addListener(SWT.KeyDown, event -> {
				if (event.keyCode == SWT.ESC && (event.stateMask & SWT.MODIFIER_MASK) == 0) {
					browser.execute("xtermEscape()"); //$NON-NLS-1$
				}
			});
		}
		// The java* functions are defined in the page once it is loaded, just before xtermInit: the page
		// waits for us.
		browser.addProgressListener(ProgressListener.completedAdapter(event -> {
			if (javaCall == null) {
				registerJavaCall();
			}
			if (!startedEarly) {
				// A page loaded again starts a new shell, and cannot show anything before.
				pageReady = false;
			}
			browser.execute(javaFunctionsScript + "xtermInit(" + config() + ")"); //$NON-NLS-1$ //$NON-NLS-2$
		}));
		boolean pageLoading = false;
		try {
			// One file per plug-in version, shared by all the terminals.
			Path page = WebPage.materialize(
					XtermPlugin.stateDirectory().resolve("terminal-" + XtermPlugin.version() + ".html"), //$NON-NLS-1$ //$NON-NLS-2$
					name -> XtermPlugin.resource("web/" + name)); //$NON-NLS-1$
			pageFile = page.toFile().getAbsoluteFile();
			browser.setUrl(page.toUri().toString());
			pageLoading = true;
		} catch (IOException e) {
			XtermPlugin.log("Could not load the xterm.js resources", e); //$NON-NLS-1$
			browser.setText("<pre>Could not load the xterm.js resources: " + escapeHtml(e.toString()) + "</pre>"); //$NON-NLS-1$ //$NON-NLS-2$
		}

		createActions();
		// The tab shows the icon of the shell or program (bash, PowerShell, a coding agent...), with a
		// badge for what it does.
		ImageDescriptor shellIcon = ShellProfiles.icon(commandLine).descriptor();
		for (Activity value : Activity.values()) {
			ImageDescriptor icon = value.overlay == null ? shellIcon
					: new DecorationOverlayIcon(shellIcon,
							ImageDescriptor.createFromFile(XtermView.class, '/' + value.overlay), IDecoration.BOTTOM_RIGHT);
			activityImages[value.ordinal()] = icon.createImage();
		}
		setTitleImage(activityImages[activity.ordinal()]);
		// After the workbench has set up the tab, which gives it the icon of the part declaration.
		display.asyncExec(this::showTabIcon);
		activityPoller = Executors.newSingleThreadScheduledExecutor(runnable -> {
			Thread thread = new Thread(runnable, "Xterm activity poller"); //$NON-NLS-1$
			thread.setDaemon(true);
			return thread;
		});
		activityPoller.scheduleWithFixedDelay(this::pollActivity, 1000, 400, TimeUnit.MILLISECONDS);
		getSite().getPage().addPartListener(partListener);
		workbench().getThemeManager().addPropertyChangeListener(themeListener);
		JFaceResources.getFontRegistry().addListener(themeListener);
		XtermPlugin.preferences().addPropertyChangeListener(themeListener);
		if (pageLoading) {
			startEarly();
		}
	}

	private void registerFunctions() {
		function("javaReady", args -> { //$NON-NLS-1$
			// Not from within the call: revealing runs a script, which would deadlock WebKitGTK.
			display.asyncExec(this::reveal);
			return null;
		});
		function("javaStart", args -> { //$NON-NLS-1$
			updateSize(args);
			pageReady = true;
			boolean early = startedEarly;
			startedEarly = false;
			if (early && cols == earlyCols && rows == earlyRows) {
				// The shell is already running, at the size of the page: show what it has printed so
				// far. Not from within the call: it runs a script in the page.
				display.asyncExec(this::flush);
			} else {
				// Also for a shell started early at another size than the one of the page: what it
				// has printed is laid out for that size, a new one replaces it.
				startSession();
			}
			// Else it waits for the shell, which a question of the user delays.
			if (pendingInput != null && shellStarted()) {
				String text = pendingInput;
				pendingInput = null;
				// Not from within the call: it runs a script in the page.
				display.asyncExec(() -> send(text));
			}
			return null;
		});
		function("javaResize", args -> { //$NON-NLS-1$
			updateSize(args);
			if (session != null) {
				session.resize(cols, rows);
			}
			return null;
		});
		function("javaInput", args -> { //$NON-NLS-1$
			input((String) args[0], false);
			return null;
		});
		function("javaBinary", args -> { //$NON-NLS-1$
			input((String) args[0], true);
			return null;
		});
		function("javaShortcut", args -> runEclipseShortcut((String) args[0])); //$NON-NLS-1$
		function("javaShiftEnter", args -> { //$NON-NLS-1$
			input(shiftEnterSequence(), false);
			return null;
		});
		function("javaConfirmPaste", args -> { //$NON-NLS-1$
			String text = args.length > 0 && args[0] instanceof String value ? value : null;
			if (text != null) {
				// Not from within the call: a dialog runs the event loop.
				display.asyncExec(() -> confirmPaste(text));
			}
			return null;
		});
		function("javaProgress", args -> { //$NON-NLS-1$
			int state = args.length > 0 && args[0] instanceof Number number ? number.intValue() : 0;
			// Not from within the call: the workbench updates the tab.
			display.asyncExec(() -> showProgress(state));
			return null;
		});
		function("javaCopy", args -> { //$NON-NLS-1$
			String text = (String) args[0];
			if (text != null && !text.isEmpty()) {
				try {
					clipboard.setContents(new Object[] {text}, new Transfer[] {TextTransfer.getInstance()});
				} catch (SWTError e) {
					// The clipboard is held by another application: nothing is copied.
				}
			}
			return null;
		});
		function("javaPaste", args -> { //$NON-NLS-1$
			Object text = clipboard.getContents(TextTransfer.getInstance());
			return text instanceof String ? text : ""; //$NON-NLS-1$
		});
		function("javaPastePrimary", args -> { //$NON-NLS-1$
			Object text = clipboard.getContents(TextTransfer.getInstance(), DND.SELECTION_CLIPBOARD);
			return text instanceof String ? text : ""; //$NON-NLS-1$
		});
		function("javaSelected", args -> { //$NON-NLS-1$
			String text = args.length > 0 && args[0] instanceof String value ? value : ""; //$NON-NLS-1$
			if (!text.isEmpty()) {
				if (!IS_WINDOWS && !IS_MAC) {
					clipboard.setContents(new Object[] {text}, new Transfer[] {TextTransfer.getInstance()},
							DND.SELECTION_CLIPBOARD);
				}
				if (XtermPlugin.isEnabled(XtermPlugin.PREF_COPY_ON_SELECT)) {
					clipboard.setContents(new Object[] {text}, new Transfer[] {TextTransfer.getInstance()});
				}
			}
			return null;
		});
		function("javaDrop", args -> { //$NON-NLS-1$
			List<String> paths = droppedPaths((String) args[0]);
			if (paths.isEmpty()) {
				// Text dragged from an editor, or files the browser does not give the path of.
				Object text = args.length > 1 ? args[1] : null;
				return text instanceof String ? text : ""; //$NON-NLS-1$
			}
			return quotePaths(paths, commandLine);
		});
		function("javaAttention", args -> { //$NON-NLS-1$
			signalDone();
			return null;
		});
		function("javaDirectory", args -> { //$NON-NLS-1$
			File directory = parseDirectory((String) args[0]);
			if (directory != null && IS_WINDOWS) {
				directory = new File(windowsPath(directory.getPath(), commandLine));
			}
			if (directory != null && directory.isDirectory()) {
				reportedDirectory = directory;
			}
			return null;
		});
		function("javaOpenLink", args -> { //$NON-NLS-1$
			String link = args.length > 0 && args[0] instanceof String text ? text : null;
			if (isWebLink(link)) {
				Program.launch(link);
			}
			return null;
		});
		function("javaSnapshot", args -> { //$NON-NLS-1$
			if (args.length > 0 && args[0] instanceof String text && !text.isEmpty()
					&& XtermPlugin.isEnabled(XtermPlugin.PREF_RESTORE_HISTORY)) {
				lastSnapshot = text;
			}
			return null;
		});
		// A path on a network drive may take seconds to resolve: the answer comes later, through a script.
		function("javaResolveFiles", args -> { //$NON-NLS-1$
			String id = args.length > 0 && args[0] instanceof String text ? text : null;
			Object[] candidates = args.length > 1 && args[1] instanceof Object[] array ? array : new Object[0];
			if (id == null) {
				return null;
			}
			PtySession current = session;
			File known = knownDirectory();
			Browser target = browser;
			int generation = FILE_GENERATION.incrementAndGet();
			FILE_RESOLUTIONS.execute(() -> {
				String[] result = new String[candidates.length];
				try {
					// Only the line hovered last: those before wait no more behind a blocked network drive.
					BooleanSupplier stale = () -> generation != FILE_GENERATION.get();
					File directory = candidates.length == 0 || stale.getAsBoolean() ? null : shellDirectory(current, known);
					for (int i = 0; i < candidates.length && !stale.getAsBoolean(); i++) {
						String text = candidates[i] instanceof String string ? string : null;
						File file = resolveFile(text, directory);
						File folder = file == null ? resolveFolder(text, directory) : null;
						// A folder ends with a separator, which no file does: the page opens it in the file manager.
						result[i] = file != null ? file.getPath() : folder != null ? folder.getPath() + File.separator : null;
					}
				} catch (RuntimeException e) {
					XtermPlugin.log("Could not look for " + Arrays.toString(candidates), e); //$NON-NLS-1$
				} finally {
					answerPaths(target, id, result);
				}
			});
			return null;
		});
		function("javaResolveElided", args -> { //$NON-NLS-1$
			String id = args.length > 0 && args[0] instanceof String text ? text : null;
			Object[] paths = args.length > 1 && args[1] instanceof Object[] array ? array : new Object[0];
			if (id == null) {
				return null;
			}
			PtySession current = session;
			File known = knownDirectory();
			Browser target = browser;
			int generation = ELIDED_GENERATION.incrementAndGet();
			ELIDED_SEARCHES.execute(() -> {
				String[] files = new String[paths.length];
				try {
					File directory = shellDirectory(current, known);
					long deadline = System.nanoTime() + ELIDED_REQUEST_TIME;
					BooleanSupplier cancelled = () -> generation != ELIDED_GENERATION.get() || System.nanoTime() > deadline;
					for (int i = 0; i < paths.length && !cancelled.getAsBoolean(); i++) {
						File file = paths[i] instanceof String text ? resolveElided(text, directory, cancelled) : null;
						files[i] = file == null ? null : file.getPath();
					}
				} catch (RuntimeException e) {
					XtermPlugin.log("Could not look for " + Arrays.toString(paths), e); //$NON-NLS-1$
				} finally {
					answerPaths(target, id, files);
				}
			});
			return null;
		});
		function("javaOpenFolder", args -> { //$NON-NLS-1$
			File folder = new File((String) args[0]);
			// Not from within the call: the file manager may take a while to start.
			display.asyncExec(() -> openFolder(folder));
			return null;
		});
		function("javaOpenFile", args -> { //$NON-NLS-1$
			File file = new File((String) args[0]);
			int line = args.length > 1 && args[1] instanceof Number number ? number.intValue() : 0;
			int column = args.length > 2 && args[2] instanceof Number number ? number.intValue() : 0;
			// Not from within the call: opening an editor runs the event loop.
			display.asyncExec(() -> openFile(file, line, column));
			return null;
		});
		function("javaTitle", args -> { //$NON-NLS-1$
			String title = (String) args[0];
			if (title != null && !title.isBlank() && !isProgramPath(title, commandLine)) {
				setTitleToolTip(title);
				if (customName != null) {
					return null;
				}
				setPartName(title.length() > MAX_TITLE_LENGTH
						? "…" + title.substring(title.length() - MAX_TITLE_LENGTH) //$NON-NLS-1$
						: title);
			}
			return null;
		});
	}

	/**
	 * Runs the Eclipse command bound to a key stroke that the user wants Eclipse to handle even in the
	 * terminal.
	 *
	 * @param name
	 *            the key stroke, as named by {@link EclipseShortcuts}
	 * @return {@code true} if a command takes the key, {@code false} to send it to the shell
	 */
	boolean runEclipseShortcut(String name) {
		KeySequence sequence = name == null ? null : EclipseShortcuts.sequence(name);
		IBindingService bindings = workbench().getService(IBindingService.class);
		ParameterizedCommand command = sequence == null || bindings == null ? null : boundCommand(bindings, sequence);
		if (command == null || !command.getCommand().isHandled()) {
			return false;
		}
		// Not from within the call: the command may open a dialog, or run scripts in this browser.
		display.asyncExec(() -> {
			IHandlerService handlers = workbench().getService(IHandlerService.class);
			if (handlers == null) {
				return;
			}
			try {
				handlers.executeCommand(command, null);
			} catch (ExecutionException e) {
				XtermPlugin.log("Could not run " + command.getId(), e); //$NON-NLS-1$
			} catch (CommandException e) {
				// Disabled or no longer handled: like the key in an editor, nothing happens.
			}
		});
		return true;
	}

	private ParameterizedCommand boundCommand(IBindingService bindings, KeySequence sequence) {
		Binding binding = bindings.getPerfectMatch(sequence);
		if (binding != null) {
			return binding.getParameterizedCommand();
		}
		Collection<?> conflicts = bindings.getConflictsFor(sequence);
		IHandlerService handlers = workbench().getService(IHandlerService.class);
		if (conflicts == null || handlers == null) {
			return null;
		}
		List<ParameterizedCommand> runnable = conflicts.stream()
				.map(conflict -> conflict instanceof Binding candidate ? candidate.getParameterizedCommand() : null)
				.distinct().filter(command -> command != null && canRun(command.getCommand(), handlers)).toList();
		return runnable.size() == 1 ? runnable.get(0) : null;
	}

	private static boolean canRun(Command command, IHandlerService handlers) {
		try {
			command.setEnabled(handlers.getCurrentState());
			return command.isEnabled();
		} catch (RuntimeException e) {
			XtermPlugin.log("Could not tell whether " + command.getId() + " can run", e); //$NON-NLS-1$ //$NON-NLS-2$
			return false;
		}
	}

	/**
	 * @return where the shell is now, as far as it is known: the directory of its process where the
	 *         system tells it (Linux, macOS), else the one that the shell announced, else the one it
	 *         started in
	 */
	public File currentDirectory() {
		return shellDirectory(session, knownDirectory());
	}

	/** @return the directory that the shell announced, else the one it started in */
	private File knownDirectory() {
		return reportedDirectory != null ? reportedDirectory : workingDirectory;
	}

	/** May run away from the UI thread: the system may take a while to tell (lsof on macOS). */
	private static File shellDirectory(PtySession current, File known) {
		File directory = current != null ? current.currentDirectory() : null;
		return directory != null ? directory : known;
	}

	/**
	 * @param path
	 *            a path printed in the terminal, absolute, relative to the directory of the shell, to
	 *            the root of its Git repository or to the home directory ({@code ~/...})
	 * @return the file, or {@code null} if there is no such file. An absolute path, or one of the home
	 *         directory, is also a file that does not exist yet when its directory exists, is not the root
	 *         and can be written ({@code ~/.netrc}): the editor opens it empty.
	 */
	static File resolveFile(String path, File directory) {
		if (path == null || path.isBlank()) {
			return null;
		}
		String name = path;
		if (name.startsWith("~/") || name.startsWith("~\\")) { //$NON-NLS-1$ //$NON-NLS-2$
			name = System.getProperty("user.home") + name.substring(1); //$NON-NLS-1$
		}
		File file = new File(name);
		boolean absolute = file.isAbsolute();
		if (!absolute) {
			if (directory == null) {
				return null;
			}
			file = new File(directory, name);
			if (!file.isFile()) {
				File inRepository = inEnclosingRepository(name, directory);
				file = inRepository != null ? inRepository : file;
			}
		}
		boolean link;
		try {
			link = Files.isSymbolicLink(file.toPath());
			file = file.getCanonicalFile();
		} catch (InvalidPathException | IOException e) {
			// a word of the output that is no path here: ^\s*# on Windows, where * is not allowed in a name
			return null;
		}
		if (file.isFile()) {
			return file;
		}
		// Not a dangling link, nor a word of the output such as /help, whose directory is the root.
		File parent = file.getParentFile();
		return absolute && !link && !file.exists() && parent != null && parent.getParentFile() != null && parent.isDirectory()
				&& parent.canWrite() ? file : null;
	}

	private static final String ELLIPSIS = "\u2026"; //$NON-NLS-1$

	private static final int ELIDED_SEARCH_LIMIT = 200_000;

	private static final long ELIDED_SEARCH_TIME = TimeUnit.SECONDS.toNanos(2);

	private static final long ELIDED_REQUEST_TIME = TimeUnit.SECONDS.toNanos(6);

	private static final long ELIDED_LIFETIME = TimeUnit.SECONDS.toNanos(10);

	private static final long ELIDED_MISS_LIFETIME = TimeUnit.SECONDS.toNanos(5);

	private static final long ELIDED_GIVEN_UP_LIFETIME = TimeUnit.SECONDS.toNanos(30);

	private static final int COMPLETE = 0;

	private static final int GIVEN_UP = 1;

	private static final int CANCELLED = 2;

	private static final AtomicInteger ELIDED_GENERATION = new AtomicInteger();

	/** Gives the page the paths it asked for, see javaResolveFiles and javaResolveElided. */
	private void answerPaths(Browser target, String id, String[] files) {
		StringBuilder script = new StringBuilder("window.xtermPathsResolved && xtermPathsResolved(").append(jsonString(id)).append(",["); //$NON-NLS-1$
		for (int i = 0; i < files.length; i++) {
			script.append(i == 0 ? "" : ",").append(files[i] == null ? "null" : jsonString(files[i])); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		}
		script.append("])"); //$NON-NLS-1$
		if (display.isDisposed()) {
			return;
		}
		try {
			display.asyncExec(() -> {
				if (!target.isDisposed()) {
					target.execute(script.toString());
				}
			});
		} catch (SWTException e) {
			XtermPlugin.log("Could not answer the page", e); //$NON-NLS-1$
		}
	}

	private static final ExecutorService ELIDED_SEARCHES = Executors.newSingleThreadExecutor(runnable -> {
		Thread thread = new Thread(runnable, "Xterm elided paths"); //$NON-NLS-1$
		thread.setDaemon(true);
		return thread;
	});

	private static final AtomicInteger FILE_GENERATION = new AtomicInteger();

	/** Apart from the searches of the elided paths, which take seconds. */
	private static final ExecutorService FILE_RESOLUTIONS = Executors.newSingleThreadExecutor(runnable -> {
		Thread thread = new Thread(runnable, "Xterm file paths"); //$NON-NLS-1$
		thread.setDaemon(true);
		return thread;
	});

	/** Finding the editor of a file reads it, the workspace may be on a network drive. */
	private static final ExecutorService FILE_OPENINGS = Executors.newSingleThreadExecutor(runnable -> {
		Thread thread = new Thread(runnable, "Xterm file opener"); //$NON-NLS-1$
		thread.setDaemon(true);
		return thread;
	});

	private static final Set<String> PROJECT_FILES = Set.of("pom.xml", "build.gradle", "build.gradle.kts", ".project"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

	private static final Set<String> OUTPUT_FOLDERS = Set.of("target", "bin", "build", "out"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

	private static final boolean CASE_INSENSITIVE = System.getProperty("os.name", "").startsWith("Windows") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			|| System.getProperty("os.name", "").startsWith("Mac"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

	private record ElidedMatch(File file, long time, long lifetime) {
	}

	private static final Map<String, ElidedMatch> ELIDED_MATCHES = new LinkedHashMap<>(16, 0.75f, true) {
		private static final long serialVersionUID = 1L;

		@Override
		protected boolean removeEldestEntry(Map.Entry<String, ElidedMatch> eldest) {
			return size() > 64;
		}
	};

	static File resolveElided(String path, File directory) {
		return resolveElided(path, directory, () -> false);
	}

	private static File resolveElided(String path, File directory, BooleanSupplier cancelled) {
		if (directory == null) {
			return null;
		}
		String[] segments = path.split("[/\\\\]", -1); //$NON-NLS-1$
		int elision = -1;
		for (int i = 0; i < segments.length; i++) {
			if (segments[i].equals(ELLIPSIS)) {
				if (elision >= 0) {
					return null;
				}
				elision = i;
			}
		}
		if (elision < 0 || elision == segments.length - 1) {
			return null;
		}
		String[] suffix = Arrays.copyOfRange(segments, elision + 1, segments.length);
		for (String segment : suffix) {
			if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) { //$NON-NLS-1$ //$NON-NLS-2$
				return null;
			}
		}
		String prefix = elision == 0 ? "" : String.join("/", Arrays.copyOfRange(segments, 0, elision)) + '/'; //$NON-NLS-1$ //$NON-NLS-2$
		File base = prefix.isEmpty() ? directory : resolveFolder(prefix, directory);
		if (base == null) {
			return null;
		}
		try {
			base = base.getCanonicalFile();
		} catch (IOException e) {
			return null;
		}
		Path allowed;
		try {
			Path home = new File(System.getProperty("user.home")).getCanonicalFile().toPath(); //$NON-NLS-1$
			Path shell = directory.getCanonicalFile().toPath();
			File repository = repositoryRoot(directory.getCanonicalFile());
			if (repository != null && home.startsWith(repository.toPath())) {
				repository = null;
			}
			Path from = base.toPath();
			allowed = repository != null && from.startsWith(repository.toPath()) ? repository.toPath() : shell;
			if (base.getParentFile() == null || home.startsWith(from) || !from.startsWith(allowed)) {
				return null;
			}
		} catch (IOException | InvalidPathException e) {
			return null;
		}
		String key = allowed + "\0" + base.getPath() + '\0' + String.join("/", suffix); //$NON-NLS-1$ //$NON-NLS-2$
		synchronized (ELIDED_MATCHES) {
			ElidedMatch known = ELIDED_MATCHES.get(key);
			if (known != null && System.nanoTime() - known.time() < known.lifetime()
					&& (known.file() == null || known.file().isFile())) {
				return known.file();
			}
		}
		int[] outcome = { CANCELLED };
		File file = findElided(base.toPath(), suffix, allowed, System.nanoTime() + ELIDED_SEARCH_TIME, cancelled, outcome);
		if (outcome[0] != CANCELLED) {
			long lifetime = file != null ? ELIDED_LIFETIME : outcome[0] == GIVEN_UP ? ELIDED_GIVEN_UP_LIFETIME : ELIDED_MISS_LIFETIME;
			synchronized (ELIDED_MATCHES) {
				ELIDED_MATCHES.put(key, new ElidedMatch(file, System.nanoTime(), lifetime));
			}
		}
		return file;
	}

	private static File findElided(Path root, String[] suffix, Path allowed, long deadline, BooleanSupplier cancelled, int[] outcome) {
		String name = suffix[suffix.length - 1];
		Set<File> found = new LinkedHashSet<>();
		int[] visited = { 0 };
		boolean[] stopped = { false };
		outcome[0] = COMPLETE;
		try {
			Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
				private FileVisitResult count() {
					if (cancelled.getAsBoolean()) {
						outcome[0] = CANCELLED;
					} else if (++visited[0] > ELIDED_SEARCH_LIMIT || System.nanoTime() > deadline) {
						outcome[0] = GIVEN_UP;
					}
					if (outcome[0] != COMPLETE) {
						stopped[0] = true;
						return FileVisitResult.TERMINATE;
					}
					return FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
					if (count() == FileVisitResult.TERMINATE) {
						return FileVisitResult.TERMINATE;
					}
					Path dirName = dir.getFileName();
					if (dir.equals(root) || dirName == null) {
						return FileVisitResult.CONTINUE;
					}
					String folder = dirName.toString();
					boolean skipped = folder.startsWith(".") || sameName(folder, "node_modules") || outputFolder(dir); //$NON-NLS-1$ //$NON-NLS-2$
					return skipped && !contains(suffix, folder) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
					if (count() == FileVisitResult.TERMINATE) {
						return FileVisitResult.TERMINATE;
					}
					if (sameName(file.getFileName().toString(), name) && endsWith(root.relativize(file), suffix)
							&& (attrs.isRegularFile() || attrs.isSymbolicLink() && Files.isRegularFile(file))) {
						try {
							// getCanonicalFile may not follow a link on Windows, depending on the version of Java.
							File canonical = attrs.isSymbolicLink() ? file.toRealPath().toFile() : file.toFile().getCanonicalFile();
							if (canonical.toPath().startsWith(allowed)) {
								found.add(canonical);
							}
						} catch (IOException e) {
							return FileVisitResult.CONTINUE;
						}
					}
					return found.size() > 1 ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult visitFileFailed(Path file, IOException exc) {
					return FileVisitResult.CONTINUE;
				}
			});
		} catch (IOException e) {
			return null;
		}
		return stopped[0] || found.size() != 1 ? null : found.iterator().next();
	}

	private static File repositoryRoot(File directory) {
		File root = directory;
		while (root != null && !new File(root, ".git").exists()) { //$NON-NLS-1$
			root = root.getParentFile();
		}
		return root;
	}

	private static boolean outputFolder(Path dir) {
		String folder = dir.getFileName().toString();
		if (OUTPUT_FOLDERS.stream().noneMatch(name -> sameName(name, folder))) {
			return false;
		}
		Path project = dir.getParent();
		return project != null && PROJECT_FILES.stream().anyMatch(name -> Files.exists(project.resolve(name)));
	}

	private static boolean contains(String[] names, String name) {
		for (String candidate : names) {
			if (sameName(candidate, name)) {
				return true;
			}
		}
		return false;
	}

	private static boolean sameName(String a, String b) {
		return CASE_INSENSITIVE ? a.equalsIgnoreCase(b) : a.equals(b);
	}

	private static boolean endsWith(Path relative, String[] suffix) {
		int count = relative.getNameCount();
		if (count <= suffix.length) {
			return false;
		}
		for (int i = 0; i < suffix.length; i++) {
			if (!sameName(relative.getName(count - suffix.length + i).toString(), suffix[i])) {
				return false;
			}
		}
		return true;
	}

	/**
	 * @param path
	 *            a path printed in the terminal, absolute, relative to the directory of the shell, to
	 *            the root of its Git repository or to the home directory ({@code ~/...})
	 * @return the folder, or {@code null} if there is no such folder, or it is the root of a disk
	 */
	static File resolveFolder(String path, File directory) {
		// Only separators: the root, a word of the output (/) more often than a folder to open; on
		// Windows it is not absolute, and would be the directory of the shell.
		if (path == null || path.replaceAll("[\\\\/]", "").isBlank()) { //$NON-NLS-1$ //$NON-NLS-2$
			return null;
		}
		String name = path;
		if (name.equals("~") || name.startsWith("~/") || name.startsWith("~\\")) { //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			name = System.getProperty("user.home") + name.substring(1); //$NON-NLS-1$
		}
		File folder = new File(name);
		if (!folder.isAbsolute()) {
			if (directory == null) {
				return null;
			}
			folder = new File(directory, name);
			if (!folder.isDirectory()) {
				File inRepository = inEnclosingRepository(name, directory);
				folder = inRepository != null ? inRepository : folder;
			}
		}
		try {
			folder = folder.getCanonicalFile();
		} catch (IOException e) {
			return null;
		}
		return folder.isDirectory() && folder.getParentFile() != null ? folder : null;
	}

	/**
	 * Git prints the paths relative to the root of the repository, whatever the directory of the
	 * shell in it ({@code create mode 100644 app/src/Main.java}).
	 *
	 * @return the file at the given path from the root of the Git repository of the given directory, or {@code null} if there is none
	 */
	private static File inEnclosingRepository(String path, File directory) {
		for (String segment : path.split("[/\\\\]")) { //$NON-NLS-1$
			if (segment.equals("..")) { //$NON-NLS-1$
				return null;
			}
		}
		File shell = directory.getAbsoluteFile();
		File root = shell;
		// .git is a file in a worktree or a submodule
		while (root != null && !new File(root, ".git").exists()) { //$NON-NLS-1$
			root = root.getParentFile();
		}
		if (root == null || root.equals(shell)) {
			return null;
		}
		File file = new File(root, path);
		return file.exists() ? file : null;
	}

	/**
	 * Opens a file the user clicked in the terminal in an Eclipse editor, at the given line and
	 * column (1-based, 0 if unknown).
	 */
	void openFile(File file, int line, int column) {
		IWorkbenchPage page = getSite().getPage();
		FILE_OPENINGS.execute(() -> {
			FileOpener.Opening opening;
			try {
				opening = FileOpener.locate(file);
			} catch (PartInitException | RuntimeException e) {
				XtermPlugin.log("Could not open " + file, e); //$NON-NLS-1$
				return;
			} catch (LinkageError e) {
				// No IDE bundles: nothing to open the file with. It is never handed to the system, which
				// could run it.
				XtermPlugin.log("Cannot open " + file + " without the Eclipse IDE", e); //$NON-NLS-1$ //$NON-NLS-2$
				return;
			}
			if (display.isDisposed()) {
				return;
			}
			try {
				display.asyncExec(() -> {
					if (browser.isDisposed()) {
						return;
					}
					try {
						opening.open(page, line, column);
					} catch (PartInitException | RuntimeException | LinkageError e) {
						XtermPlugin.log("Could not open " + file, e); //$NON-NLS-1$
					}
				});
			} catch (SWTException e) {
				// Eclipse is closing.
			}
		});
	}

	/**
	 * Opens a folder the user clicked in the terminal in the file manager of the system: the Explorer
	 * of Windows, the Finder, the file manager of the desktop on Linux.
	 */
	void openFolder(File folder) {
		if (!folder.isDirectory()) {
			return;
		}
		try {
			if (IS_MAC) {
				// A folder with an extension may be a package, such as an .app, which open would run: it is
				// shown in its folder instead.
				new ProcessBuilder("open", folder.getName().contains(".") ? "-R" : "--", folder.getPath()).start(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			} else {
				Program.launch(folder.getPath());
			}
		} catch (IOException | RuntimeException e) {
			XtermPlugin.log("Could not open the folder " + folder, e); //$NON-NLS-1$
		}
	}

	/**
	 * Shift+Enter inserts a newline in Claude Code and similar programs, which read it as Alt+Enter
	 * (ESC CR). A shell at its prompt only rings the bell for that: there it runs the command, like
	 * Enter.
	 */
	String shiftEnterSequence() {
		// As the poller last saw it: asking the system is too slow for the UI thread.
		boolean atPrompt = ShellProfiles.isShell(commandLine) && (session == null || !lastBusy);
		return atPrompt ? "\r" : "\u001b\r"; //$NON-NLS-1$ //$NON-NLS-2$
	}

	/**
	 * @return {@code true} for the page of the terminal, or the empty page the browser starts with
	 */
	boolean isOwnPage(String location) {
		if (location == null || location.equals("about:blank")) { //$NON-NLS-1$
			return location != null;
		}
		try {
			URI uri = new URI(location);
			return pageFile != null && "file".equalsIgnoreCase(uri.getScheme()) && uri.getQuery() == null //$NON-NLS-1$
					&& new File(uri.getPath()).getAbsoluteFile().equals(pageFile);
		} catch (URISyntaxException | IllegalArgumentException e) {
			return false;
		}
	}

	/**
	 * @return {@code true} for the http and https URLs that the web links of the terminal may open in
	 *         the browser of the system; never a local file or a program
	 */
	static boolean isWebLink(String link) {
		if (link == null) {
			return false;
		}
		try {
			URI uri = new URI(link);
			String scheme = uri.getScheme();
			return ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) //$NON-NLS-1$ //$NON-NLS-2$
					&& uri.getHost() != null && !uri.getHost().isEmpty();
		} catch (URISyntaxException e) {
			return false;
		}
	}

	static String escapeHtml(String text) {
		return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
	}

	private interface JsFunction {
		Object call(Object[] args);
	}

	private void function(String name, JsFunction body) {
		functions.put(name, body);
	}

	/**
	 * Gives the page its java* functions through a single BrowserFunction: with Edge, creating one
	 * waits in the UI thread for WebView2 to install its script, a round trip of tens of milliseconds
	 * each, which froze the workbench for more than a second when a terminal opened.
	 * <p>
	 * It is created once the page is loaded: with Edge, a BrowserFunction created before waits in the
	 * UI thread for WebView2 to start, a second or more. It is defined in the loaded page, before
	 * xtermInit, and in the pages loaded later.
	 * </p>
	 */
	private void registerJavaCall() {
		javaCall = new BrowserFunction(browser, "javaCall") { //$NON-NLS-1$
			@Override
			public Object function(Object[] arguments) {
				String name = arguments.length > 0 && arguments[0] instanceof String string ? string : null;
				JsFunction body = name == null ? null : functions.get(name);
				if (body == null) {
					// the name comes from the page: not all of it
					String shown = name == null || name.length() <= 64 ? name : name.substring(0, 64) + '\u2026';
					XtermPlugin.log("No Java function " + shown + " for the terminal page", null); //$NON-NLS-1$ //$NON-NLS-2$
					return null;
				}
				try {
					return body.call(Arrays.copyOfRange(arguments, 1, arguments.length));
				} catch (RuntimeException e) {
					XtermPlugin.log("Error in " + name, e); //$NON-NLS-1$
					return null;
				}
			}
		};
	}

	/** The script that defines each java* function of the page as a call of javaCall. */
	private String javaFunctions() {
		StringBuilder names = new StringBuilder();
		for (String name : functions.keySet()) {
			names.append(names.isEmpty() ? "" : ",").append('\'').append(name).append('\''); //$NON-NLS-1$ //$NON-NLS-2$
		}
		return "[" + names + "].forEach(function (name) { window[name] = function () {" //$NON-NLS-1$ //$NON-NLS-2$
				+ " return javaCall.apply(null, [name].concat(Array.prototype.slice.call(arguments))); }; });"; //$NON-NLS-1$
	}

	private void createActions() {
		ISharedImages images = workbench().getSharedImages();
		IToolBarManager toolBar = getViewSite().getActionBars().getToolBarManager();

		Action newTerminal = new Action("New Terminal", IAction.AS_DROP_DOWN_MENU) { //$NON-NLS-1$
			@Override
			public void run() {
				openTerminal(ShellProfiles.defaultCommandLine());
			}
		};
		newTerminal.setToolTipText("New Terminal (use the arrow to choose a shell)"); //$NON-NLS-1$
		newTerminal.setImageDescriptor(ImageDescriptor.createFromFile(XtermView.class, "/icons/xterm.png"));
		newTerminal.setMenuCreator(new ShellMenu());
		toolBar.add(newTerminal);

		Action clear = new Action("Clear") { //$NON-NLS-1$
			@Override
			public void run() {
				browser.execute("xtermClear()"); //$NON-NLS-1$
				setFocus();
			}
		};
		clear.setImageDescriptor(images.getImageDescriptor(ISharedImages.IMG_ETOOL_CLEAR));
		toolBar.add(clear);

		Action rename = new Action("Rename\u2026") { //$NON-NLS-1$
			@Override
			public void run() {
				String name = askName(getPartName());
				if (name != null) {
					rename(name);
				}
			}
		};
		getViewSite().getActionBars().getMenuManager().add(rename);

		Action selectAll = new Action("Select All") { //$NON-NLS-1$
			@Override
			public void run() {
				browser.execute("window.xtermSelectAll && xtermSelectAll()"); //$NON-NLS-1$
				setFocus();
			}
		};
		getViewSite().getActionBars().getMenuManager().add(selectAll);

		Action restartAction = new Action("Restart") { //$NON-NLS-1$
			@Override
			public void run() {
				restart();
				setFocus();
			}
		};
		restartAction.setToolTipText("Start the shell again, in the directory it is in"); //$NON-NLS-1$
		getViewSite().getActionBars().getMenuManager().add(restartAction);

		moveAction = new MoveToEditorAreaAction(this, ID, "terminal"); //$NON-NLS-1$
		toolBar.add(moveAction);

		IMenuManager viewMenu = getViewSite().getActionBars().getMenuManager();
		Action find = new Action("Find\u2026\t" + (IS_MAC ? "\u2318F" : "Ctrl+Shift+F")) { //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			@Override
			public void run() {
				setFocus();
				browser.execute("window.xtermFind && xtermFind()"); //$NON-NLS-1$
			}
		};
		viewMenu.add(find);
	}

	/** @return {@code true} if the view is in the editor area of the window */
	boolean isInEditorArea() {
		return moveAction != null && moveAction.isInEditorArea();
	}

	/**
	 * Moves this view, as it is (same shell, same screen), to the editor area, like dragging its tab
	 * there.
	 */
	void moveToEditorArea() {
		if (moveAction != null) {
			moveAction.moveToEditorArea();
		}
	}

	/** Moves this view back among the views, where it came from if that place still exists. */
	void moveToViews() {
		if (moveAction != null) {
			moveAction.moveToViews();
		}
	}

	private void openTerminal(String shellCommandLine) {
		try {
			open(getSite().getPage(), shellCommandLine);
		} catch (PartInitException e) {
			XtermPlugin.log("Could not open a new terminal", e); //$NON-NLS-1$
		}
	}

	/** Opens one more terminal in the page, running the given shell. */
	static void open(IWorkbenchPage page, String shellCommandLine) throws PartInitException {
		open(page, shellCommandLine, null);
	}

	/**
	 * Opens one more terminal in the page.
	 *
	 * @param directory
	 *            where the shell starts, or {@code null} for the project of the selection
	 */
	public static void open(IWorkbenchPage page, String shellCommandLine, File directory) throws PartInitException {
		open(page, shellCommandLine, directory, null, null);
	}

	/**
	 * Opens one more terminal in the page.
	 *
	 * @param name
	 *            the name the user gave to the terminal, or {@code null}
	 * @param history
	 *            the screen to show again, or {@code null}
	 * @return the new terminal, or {@code null} if the page made something else of it
	 */
	static XtermView open(IWorkbenchPage page, String shellCommandLine, File directory, String name, byte[] history)
			throws PartInitException {
		nextCommandLine = shellCommandLine;
		nextDirectory = directory != null && directory.isDirectory() ? directory : null;
		nextName = name;
		nextHistory = history;
		try {
			// The first terminal is the plain view, the next ones are numbered copies of it.
			String secondaryId = page.findViewReference(ID) == null ? null : nextSecondaryId(page);
			return page.showView(ID, secondaryId, IWorkbenchPage.VIEW_ACTIVATE) instanceof XtermView view ? view : null;
		} finally {
			nextCommandLine = null;
			nextDirectory = null;
			nextName = null;
			nextHistory = null;
		}
	}

	/**
	 * Runs a command line in the terminal the user worked in last, or in a new terminal if there is
	 * none in the page.
	 */
	static void run(IWorkbenchPage page, String text) throws PartInitException {
		XtermView target = lastActive;
		if (target != null && target.getSite().getPage() == page && target.browser != null
				&& !target.browser.isDisposed()) {
			page.bringToTop(target);
			target.send(text);
			return;
		}
		nextInput = text;
		try {
			open(page, ShellProfiles.defaultCommandLine());
		} finally {
			nextInput = null;
		}
	}

	/** Types the text in the terminal as a paste, then Enter to run it. */
	void send(String text) {
		if (browser.isDisposed()) {
			return;
		}
		String command = text.replaceAll("[\\r\\n]+$", ""); //$NON-NLS-1$ //$NON-NLS-2$
		browser.execute("xtermRun('" //$NON-NLS-1$
				+ Base64.getEncoder().encodeToString(command.getBytes(StandardCharsets.UTF_8)) + "')"); //$NON-NLS-1$
	}

	/**
	 * The smallest id that no terminal has: the workbench keeps a part in its model for each id, and
	 * restores it, closed, at each start. The id of a closed terminal is free again.
	 */
	private static String nextSecondaryId(IWorkbenchPage page) {
		Set<String> used = new HashSet<>(OPEN_IDS);
		try {
			used.addAll(ClosedTerminals.shownIds(page));
		} catch (LinkageError | RuntimeException e) {
			// Not in an Eclipse 4 workbench: the open views and their screens tell.
		}
		used.addAll(savedScreenIds());
		return firstFreeId(used);
	}

	/** @return the first of t1, t2... that is not used */
	static String firstFreeId(Set<String> used) {
		for (int number = 1;; number++) {
			String id = SECONDARY_ID_PREFIX + number;
			if (!used.contains(id)) {
				return id;
			}
		}
	}

	static final String SECONDARY_ID_PREFIX = "t"; //$NON-NLS-1$
	private static final Pattern SECONDARY_ID = Pattern.compile(SECONDARY_ID_PREFIX + "\\d+"); //$NON-NLS-1$

	/** @return the ids of the terminals whose screen is saved: the workbench may restore them */
	static Set<String> savedScreenIds() {
		Set<String> ids = new HashSet<>();
		try (var files = Files.list(XtermPlugin.stateDirectory())) {
			files.map(file -> file.getFileName().toString()).filter(name -> name.endsWith(SCREEN_SUFFIX))
					.map(name -> name.substring(0, name.length() - SCREEN_SUFFIX.length()))
					.filter(id -> SECONDARY_ID.matcher(id).matches()).forEach(ids::add);
		} catch (IOException | RuntimeException e) {
			// No state yet.
		}
		return ids;
	}

	private static final String SCREEN_SUFFIX = ".screen"; //$NON-NLS-1$

	/** The secondary ids of the views that exist in this run, which the model may not know yet. */
	private static final Set<String> OPEN_IDS = new HashSet<>();

	/**
	 * @return the directory of a selected resource (the folder holding it for a file), or
	 *         {@code null} if the element is not a resource
	 */
	static File directoryOf(Object element) {
		try {
			File directory = WorkspaceLocations.directory(element);
			if (directory != null) {
				return directory;
			}
		} catch (LinkageError e) {
			// org.eclipse.core.resources is optional.
		}
		// An editor on a file outside of the workspace.
		File file = uriFile(element);
		return file == null ? null : file.getParentFile();
	}

	/** @return the local file of an editor input on a file outside of the workspace, or {@code null} */
	private static File uriFile(Object element) {
		try {
			return EditorFiles.file(element);
		} catch (LinkageError e) {
			// org.eclipse.ui.ide is optional.
			return null;
		}
	}

	/** Isolated so that the view still loads when org.eclipse.ui.ide is absent. */
	private static final class EditorFiles {
		static File file(Object element) {
			if (element instanceof IURIEditorInput input && input.getURI() != null
					&& "file".equalsIgnoreCase(input.getURI().getScheme())) { //$NON-NLS-1$
				try {
					return new File(input.getURI());
				} catch (IllegalArgumentException e) {
					return null;
				}
			}
			return null;
		}
	}

	/**
	 * The drop down of the "New Terminal" button: one entry per detected shell, and a sub menu to
	 * choose the shell used by default.
	 */
	private final class ShellMenu implements IMenuCreator {
		private Menu menu;

		@Override
		public Menu getMenu(Control parent) {
			dispose();
			menu = new Menu(parent);
			String defaultCommandLine = ShellProfiles.defaultCommandLine();
			var profiles = ShellProfiles.detect();
			for (ShellProfiles.Profile profile : profiles) {
				MenuItem item = new MenuItem(menu, SWT.PUSH);
				item.setText(profile.commandLine().equals(defaultCommandLine) ? profile.name() + " (default)" //$NON-NLS-1$
						: profile.name());
				item.setImage(XtermPlugin.image(profile.terminalIcon()));
				item.addListener(SWT.Selection, event -> openTerminal(profile.commandLine()));
			}
			new MenuItem(menu, SWT.SEPARATOR);
			MenuItem defaultItem = new MenuItem(menu, SWT.CASCADE);
			defaultItem.setText("Select Default Shell"); //$NON-NLS-1$
			Menu defaultMenu = new Menu(menu);
			defaultItem.setMenu(defaultMenu);
			boolean known = false;
			for (ShellProfiles.Profile profile : profiles) {
				MenuItem item = new MenuItem(defaultMenu, SWT.RADIO);
				item.setText(profile.name());
				boolean selected = profile.commandLine().equals(defaultCommandLine);
				item.setSelection(selected);
				known |= selected;
				item.addListener(SWT.Selection, event -> {
					if (item.getSelection()) {
						ShellProfiles.setDefaultCommandLine(profile.commandLine());
					}
				});
			}
			MenuItem custom = new MenuItem(defaultMenu, SWT.RADIO);
			custom.setText(known ? "Custom\u2026" : "Custom: " + defaultCommandLine); //$NON-NLS-1$ //$NON-NLS-2$
			custom.setSelection(!known);
			custom.addListener(SWT.Selection, event -> {
				if (custom.getSelection()) {
					String chosen = askCustomShell(defaultCommandLine);
					if (chosen != null) {
						ShellProfiles.setDefaultCommandLine(chosen);
					}
				}
			});
			return menu;
		}

		@Override
		public Menu getMenu(Menu parent) {
			return null;
		}

		@Override
		public void dispose() {
			if (menu != null) {
				menu.dispose();
				menu = null;
			}
		}
	}

	/**
	 * Gives the terminal a name of the user's choice, kept after a restart of Eclipse.
	 *
	 * @param name
	 *            the new name, or an empty one to name the terminal after its program again
	 */
	void rename(String name) {
		String trimmed = name.trim();
		customName = trimmed.isEmpty() ? null : trimmed;
		setPartName(customName != null ? customName : ShellProfiles.displayName(commandLine));
	}

	/**
	 * Asks the user for a new name for the terminal.
	 *
	 * @return the name, empty to go back to the automatic name, or {@code null} if the user cancelled
	 */
	String askName(String current) {
		InputDialog dialog = new InputDialog(getSite().getShell(), "Rename Terminal", //$NON-NLS-1$
				"Name of the terminal (empty: the title set by the program):", current, null); //$NON-NLS-1$
		return dialog.open() == Window.OK ? dialog.getValue() : null;
	}

	/**
	 * Asks the user for the command line of a shell that is not in the list.
	 *
	 * @return the command line, or {@code null} if the user cancelled
	 */
	String askCustomShell(String current) {
		InputDialog dialog = new InputDialog(getSite().getShell(), "Default Shell", //$NON-NLS-1$
				"Command line of the shell (quote paths containing spaces):", current, //$NON-NLS-1$
				value -> ShellProfiles.parse(value).length == 0 ? "Enter a command" : null); //$NON-NLS-1$
		return dialog.open() == Window.OK ? dialog.getValue() : null;
	}

	/**
	 * Runs on the poller thread: detects when a foreground command starts or ends, and when a program
	 * that keeps running goes quiet after having worked.
	 */
	private void pollActivity() {
		try {
			PtySession current = session;
			boolean busy = current != null && current.isBusy();
			boolean wentQuiet = false;
			synchronized (outputActivity) {
				if (workStartMillis != 0 && System.currentTimeMillis() - lastOutputMillis >= QUIET_MILLIS) {
					wentQuiet = busy && lastBusy && lastOutputMillis - workStartMillis >= WORK_MILLIS;
					workStartMillis = 0;
				}
			}
			if (display.isDisposed()) {
				return;
			}
			long now = System.currentTimeMillis();
			if (!busy) {
				busySince = 0;
			} else if (busySince == 0) {
				busySince = now;
			}
			// A command shows as running, and its end is signalled, once it has run for a while: not
			// for every quick command that a poll happens to see.
			boolean running = busy && now - busySince >= RUNNING_MILLIS;
			boolean busyChanged = busy != lastBusy;
			boolean runningChanged = running != longRunning;
			lastBusy = busy;
			longRunning = running;
			if (busyChanged || runningChanged) {
				display.asyncExec(() -> {
					if (browser.isDisposed()) {
						return;
					}
					// A running command makes the view "dirty", so that closing it asks first.
					if (busyChanged) {
						// Another command begins: what the user said of closing the one before is over. Not
						// when the command ends, which closing it may be the cause of.
						if (busy && lastBusy) {
							closeConfirmed = false;
						}
						firePropertyChange(IWorkbenchPartConstants.PROP_DIRTY);
					}
					if (runningChanged && running) {
						setActivity(Activity.RUNNING);
					} else if (runningChanged && activity == Activity.RUNNING) {
						signalDone();
					}
				});
			} else if (wentQuiet) {
				display.asyncExec(() -> {
					if (!browser.isDisposed()) {
						signalDone();
					}
				});
			}
		} catch (RuntimeException e) {
			// Keep polling: an exception would cancel the schedule.
		}
	}

	/**
	 * @return {@code true} while a command runs in the foreground: closing the view would kill it,
	 *         unless the user already said to close it anyway
	 */
	@Override
	public boolean isDirty() {
		// As the poller last saw it, which also tells the workbench of each change: the commands Save
		// and Save All ask it at each update, on the UI thread.
		return !closeConfirmed && session != null && lastBusy;
	}

	@Override
	public boolean isSaveOnCloseNeeded() {
		return true;
	}

	@Override
	public int promptToSaveOnClose() {
		if (!isDirty()) {
			return NO;
		}
		if (!confirmClose()) {
			return CANCEL;
		}
		// The user said so: no other question (the list of the resources to save, on exit) about it.
		closeConfirmed = true;
		firePropertyChange(IWorkbenchPartConstants.PROP_DIRTY);
		return NO;
	}

	/** Asks the user whether to close the view and kill the command that runs in it. */
	boolean confirmClose() {
		return MessageDialog.openQuestion(getSite().getShell(), "Close Terminal", //$NON-NLS-1$
				"A command is still running in '" + getPartName() //$NON-NLS-1$
						+ "'. Closing the terminal will terminate it.\n\nClose anyway?"); //$NON-NLS-1$
	}

	@Override
	public void doSave(IProgressMonitor monitor) {
		// Nothing to save: the view is only "dirty" to confirm its closing.
	}

	@Override
	public void doSaveAs() {
		// Not allowed.
	}

	@Override
	public boolean isSaveAsAllowed() {
		return false;
	}

	/** The user has seen the mark: back to the icon that tells what the shell is doing. */
	private void clearDone() {
		if (activity == Activity.DONE) {
			setActivity(longRunning ? Activity.RUNNING : Activity.IDLE);
		}
	}

	/**
	 * Marks the tab so that the user sees that a command has finished, or brings the view to the
	 * front if the user asked for it. The mark stays until the view is activated or the user types
	 * in it.
	 */
	private void signalDone() {
		setActivity(Activity.DONE);
		if (getSite().getPage().getActivePart() != this) {
			if (XtermPlugin.isEnabled(XtermPlugin.PREF_FOCUS_ON_FINISH)) {
				// Activating the view also clears the mark, see the part listener.
				getSite().getPage().activate(this);
				return;
			}
			IWorkbenchSiteProgressService progress = getSite().getService(IWorkbenchSiteProgressService.class);
			if (progress != null) {
				progress.warnOfContentChange();
			}
		}
	}

	private void setActivity(Activity newActivity) {
		if (browser == null || browser.isDisposed() || activity == newActivity) {
			return;
		}
		activity = newActivity;
		setTitleImage(activityImages[newActivity.ordinal()]);
		showTabIcon();
	}

	/**
	 * Gives the tab of the part (view or editor) the icon of the shell in the model of the workbench:
	 * the icon it shows before the part is created (a tab in the background after a restart), keeps in
	 * the layout, and falls back to; and the current image, whatever the order in which the workbench
	 * sets up its parts.
	 */
	private void showTabIcon() {
		if (browser == null || browser.isDisposed()) {
			return;
		}
		try {
			TabIcons.show(getSite(), ShellProfiles.icon(commandLine).uri(), activityImages[activity.ordinal()]);
		} catch (LinkageError | RuntimeException e) {
			// Not in an Eclipse 4 workbench: the title image is all there is.
		}
	}

	/** Isolated so that the view still loads without the Eclipse 4 model bundles. */
	private static final class TabIcons {
		static void show(org.eclipse.ui.IWorkbenchPartSite site, String iconUri, Image image) {
			Object service = site.getService((Class<?>) MPart.class);
			if (!(service instanceof MPart part)) {
				return;
			}
			if (!iconUri.equals(part.getIconURI())) {
				part.setIconURI(iconUri);
			}
			if (image != null && !image.isDisposed()) {
				part.getTransientData().put(IPresentationEngine.OVERRIDE_ICON_IMAGE_KEY, image);
			}
		}

		static void clearDirty(org.eclipse.ui.IWorkbenchPartSite site) {
			if (site.getService((Class<?>) MPart.class) instanceof MPart part) {
				part.setDirty(false);
				// The image is disposed with the view, the part may serve again for a new terminal.
				part.getTransientData().remove(IPresentationEngine.OVERRIDE_ICON_IMAGE_KEY);
			}
		}
	}

	/**
	 * @param value
	 *            a path, or a {@code file://host/path} URL as sent by OSC 7
	 */
	static File parseDirectory(String value) {
		if (value == null || value.isBlank()) {
			return null;
		}
		String path = value.trim();
		if (path.startsWith("file://")) { //$NON-NLS-1$
			try {
				path = new URI(path).getPath();
			} catch (URISyntaxException e) {
				return null;
			}
			// file:///C:/Users/me gives /C:/Users/me
			if (path != null && path.matches("/[A-Za-z]:.*")) { //$NON-NLS-1$
				path = path.substring(1);
			}
		}
		return path == null || path.isEmpty() ? null : new File(path);
	}

	private static final Pattern MSYS_DRIVE = Pattern.compile("[\\\\/](?:cygdrive[\\\\/])?([A-Za-z])([\\\\/].*)?"); //$NON-NLS-1$

	/**
	 * A path announced by the bash of Git for Windows, MSYS2 or Cygwin, as Windows names it:
	 * /c/Users/me and /cygdrive/c/Users/me are C:\Users\me, and /usr is in the installation of the
	 * shell.
	 *
	 * @return the path, unchanged when it is not such a path
	 */
	static String windowsPath(String path, String commandLine) {
		Matcher drive = MSYS_DRIVE.matcher(path);
		if (drive.matches()) {
			String rest = drive.group(2) == null ? "\\" : drive.group(2).replace('/', '\\'); //$NON-NLS-1$
			return Character.toUpperCase(drive.group(1).charAt(0)) + ":" + rest; //$NON-NLS-1$
		}
		if (path.matches("[\\\\/][^\\\\/].*")) { //$NON-NLS-1$
			String root = msysRoot(commandLine);
			if (root != null) {
				return root + path.replace('/', '\\');
			}
		}
		return path;
	}

	/** The installation of a bash of Windows: C:\Program Files\Git for its usr\bin\bash.exe. */
	private static String msysRoot(String commandLine) {
		String[] arguments = ShellProfiles.parse(commandLine == null ? "" : commandLine); //$NON-NLS-1$
		// Not File: the paths of Windows, on any system.
		String[] parts = arguments.length == 0 ? new String[0] : arguments[0].split("[\\\\/]"); //$NON-NLS-1$
		int bin = parts.length - 2;
		if (bin < 1 || !parts[bin].equalsIgnoreCase("bin")) { //$NON-NLS-1$
			return null;
		}
		int end = bin > 1 && parts[bin - 1].equalsIgnoreCase("usr") ? bin - 1 : bin; //$NON-NLS-1$
		return String.join("\\", java.util.Arrays.copyOf(parts, end)); //$NON-NLS-1$
	}

	/**
	 * @return {@code true} if the title is the path of the program the terminal runs: the pseudo
	 *         console of Windows names its window so, which the tab already says better
	 */
	static boolean isProgramPath(String title, String commandLine) {
		String[] arguments = ShellProfiles.parse(commandLine == null ? "" : commandLine); //$NON-NLS-1$
		// The title of an elevated program starts with "Administrator: ", in the language of Windows.
		String path = title.strip().replaceFirst("^[^\\\\/:]{1,40}?\\s?:\\s+(?=([A-Za-z]:)?[\\\\/])", ""); //$NON-NLS-1$ //$NON-NLS-2$
		if (arguments.length == 0 || !path.matches("([A-Za-z]:)?[\\\\/].*")) { //$NON-NLS-1$
			return false;
		}
		String program = fileName(arguments[0]);
		String name = fileName(path);
		return name.equalsIgnoreCase(program) || name.equalsIgnoreCase(program + ".exe"); //$NON-NLS-1$
	}

	private static String fileName(String path) {
		return path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1);
	}

	/**
	 * The files dropped on the terminal: the {@code file:} URLs of the drag data when the browser
	 * gives them, otherwise the resources dragged from an Eclipse view such as the Project Explorer.
	 *
	 * @param uriList
	 *            the {@code text/uri-list} of the drop, may be {@code null}
	 */
	static List<String> droppedPaths(String uriList) {
		List<String> paths = new ArrayList<>();
		if (uriList != null) {
			for (String line : uriList.split("\\r?\\n")) { //$NON-NLS-1$
				line = line.trim();
				if (line.startsWith("file:")) { //$NON-NLS-1$
					File file = parseFileUri(line);
					if (file != null) {
						paths.add(file.getPath());
					}
				}
			}
		}
		if (paths.isEmpty() && LocalSelectionTransfer.getTransfer()
				.getSelection() instanceof IStructuredSelection selection) {
			for (Object element : selection) {
				File file = fileOf(element);
				if (file != null) {
					paths.add(file.getPath());
				}
			}
		}
		return paths;
	}

	private static File parseFileUri(String uri) {
		try {
			// file:/C:/Users/me, file:///home/me, file://server/share
			URI parsed = new URI(uri);
			if (parsed.getAuthority() != null && !parsed.getAuthority().isEmpty()
					&& !"localhost".equalsIgnoreCase(parsed.getAuthority())) { //$NON-NLS-1$
				return new File("//" + parsed.getAuthority() + parsed.getPath()); //$NON-NLS-1$
			}
			String path = parsed.getPath();
			if (path == null || path.isEmpty()) {
				return null;
			}
			return new File(path.matches("/[A-Za-z]:.*") ? path.substring(1) : path); //$NON-NLS-1$
		} catch (URISyntaxException e) {
			return null;
		}
	}

	private static File fileOf(Object element) {
		if (element instanceof File file) {
			return file;
		}
		try {
			return WorkspaceLocations.file(element);
		} catch (LinkageError e) {
			// org.eclipse.core.resources is optional.
			return null;
		}
	}

	/**
	 * The paths as the shell expects them on its command line: quoted when needed, separated and
	 * followed by a space so that the user can go on typing.
	 */
	static String quotePaths(List<String> paths, String shellCommandLine) {
		String shell = ShellProfiles.displayName(shellCommandLine == null ? "" : shellCommandLine).toLowerCase(); //$NON-NLS-1$
		StringBuilder result = new StringBuilder();
		for (String path : paths) {
			result.append(quotePath(path, shell)).append(' ');
		}
		return result.toString();
	}

	private static final Pattern WINDOWS_DRIVE = Pattern.compile("([A-Za-z]):[\\\\/](.*)"); //$NON-NLS-1$
	/** \\wsl$\Ubuntu\... or \\wsl.localhost\Ubuntu\...: the files of a WSL distribution. */
	private static final Pattern WSL_SHARE = Pattern.compile("(?i)[\\\\/]{2}wsl(?:\\$|\\.localhost)[\\\\/][^\\\\/]+(.*)"); //$NON-NLS-1$

	/**
	 * A Windows path as seen from WSL: C:\Users\me is /mnt/c/Users/me, and a file of the Linux
	 * system itself, \\wsl$\Ubuntu\home\me (or \\wsl.localhost\...), is /home/me.
	 */
	static String wslPath(String path) {
		Matcher drive = WINDOWS_DRIVE.matcher(path);
		if (drive.matches()) {
			return "/mnt/" + Character.toLowerCase(drive.group(1).charAt(0)) + '/' + drive.group(2).replace('\\', '/'); //$NON-NLS-1$
		}
		Matcher linux = WSL_SHARE.matcher(path);
		if (linux.matches()) {
			String rest = linux.group(1).replace('\\', '/');
			return rest.isEmpty() ? "/" : rest; //$NON-NLS-1$
		}
		return path.replace('\\', '/');
	}

	private static String quotePath(String path, String shell) {
		switch (shell) {
		case "cmd": //$NON-NLS-1$
			return path.matches("[^\\s&()\\[\\]{}^=;!'+,`~%]*") ? path : '"' + path + '"'; //$NON-NLS-1$
		case "powershell", "pwsh": //$NON-NLS-1$ //$NON-NLS-2$
			return path.matches("[\\w\\\\/:.\\-]*") ? path : "'" + path.replace("'", "''") + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
		case "wsl": //$NON-NLS-1$
			return quotePath(wslPath(path), "bash"); //$NON-NLS-1$
		default:
			// Git Bash and Cygwin understand C:/Users/me, not C:\Users\me.
			if (IS_WINDOWS || path.matches("[A-Za-z]:\\\\.*")) { //$NON-NLS-1$
				path = path.replace('\\', '/');
			}
			return path.matches("[\\w/:.,@%+=\\-]*") ? path : "'" + path.replace("'", "'\\''") + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
		}
	}

	private void reveal() {
		if (browser.isDisposed() || browser.getVisible()) {
			return;
		}
		browser.setVisible(true);
		browser.getParent().layout(true);
		if (getSite().getPage().getActivePart() == this) {
			setFocus();
		}
	}

	/** The browser fills the view once revealed; until then it is beside it, where nothing shows. */
	private final class BrowserLayout extends Layout {
		@Override
		protected Point computeSize(Composite composite, int wHint, int hHint, boolean flushCache) {
			return new Point(wHint == SWT.DEFAULT ? 64 : wHint, hHint == SWT.DEFAULT ? 64 : hHint);
		}

		@Override
		protected void layout(Composite composite, boolean flushCache) {
			Rectangle area = composite.getClientArea();
			if (!browser.isDisposed()) {
				browser.setBounds(browser.getVisible() ? area
						: new Rectangle(area.x + area.width, area.y, area.width, area.height));
			}
		}
	}

	private IWorkbench workbench() {
		return getSite().getWorkbenchWindow().getWorkbench();
	}

	private String config() {
		FontData font = JFaceResources.getTextFont().getFontData()[0];
		// The font of the terminal, or else the text font of Eclipse.
		String chosenFamily = XtermPlugin.preference(XtermPlugin.PREF_FONT_FAMILY).trim();
		String family = cssFontFamily(chosenFamily.isEmpty() ? font.getName() : chosenFamily);
		// Font heights are in points, CSS wants pixels (96 dpi reference).
		int chosenSize = Math.min(MAX_FONT_SIZE, XtermPlugin.preferences().getInt(XtermPlugin.PREF_FONT_SIZE));
		int size = Math.max(8, Math.round((chosenSize > 0 ? chosenSize : font.getHeight()) * 96f / 72f));
		// Use the colors the Eclipse theme gave to the view, so that the terminal looks like its
		// neighbours whatever the theme is.
		RGB background = browser.getParent().getBackground().getRGB();
		RGB foreground = browser.getParent().getForeground().getRGB();
		boolean dark = luminance(background) < 0.5;
		if (!dark) {
			// Light themes leave the view grey, text areas such as the Console are drawn on this one.
			background = display.getSystemColor(SWT.COLOR_LIST_BACKGROUND).getRGB();
			foreground = display.getSystemColor(SWT.COLOR_LIST_FOREGROUND).getRGB();
			dark = luminance(background) < 0.5;
		}
		String cursorStyle = XtermPlugin.preference(XtermPlugin.PREF_CURSOR_STYLE);
		if (!CURSOR_STYLES.contains(cursorStyle)) {
			cursorStyle = "block"; //$NON-NLS-1$
		}
		int scrollback = Math.max(0, Math.min(MAX_SCROLLBACK, XtermPlugin.preferences().getInt(XtermPlugin.PREF_SCROLLBACK)));
		StringBuilder json = new StringBuilder("{\"fontFamily\":").append(jsonString(family)) //$NON-NLS-1$
				.append(",\"fontSize\":").append(size).append(",\"dark\":").append(dark) //$NON-NLS-1$ //$NON-NLS-2$
				.append(",\"scrollback\":").append(scrollback) //$NON-NLS-1$
				.append(",\"cursorStyle\":\"").append(cursorStyle).append('"') //$NON-NLS-1$
				.append(",\"cursorBlink\":").append(XtermPlugin.isEnabled(XtermPlugin.PREF_CURSOR_BLINK)) //$NON-NLS-1$
				.append(",\"macOptionIsMeta\":").append(XtermPlugin.isEnabled(XtermPlugin.PREF_MAC_OPTION_IS_META)) //$NON-NLS-1$
				.append(",\"os\":\"").append(IS_WINDOWS ? "windows" : IS_MAC ? "mac" : "linux").append('"') //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
				.append(",\"background\":\"").append(hex(background)).append('"') //$NON-NLS-1$
				.append(",\"warnMultiLinePaste\":").append(XtermPlugin.isEnabled(XtermPlugin.PREF_WARN_MULTI_LINE_PASTE)) //$NON-NLS-1$
				.append(",\"allowClipboardWrite\":").append(XtermPlugin.isEnabled(XtermPlugin.PREF_ALLOW_CLIPBOARD_WRITE)) //$NON-NLS-1$
				.append(",\"snapshotMillis\":").append(XtermPlugin.isEnabled(XtermPlugin.PREF_RESTORE_HISTORY) ? snapshotMillis : 0) //$NON-NLS-1$
				.append(",\"shortcuts\":").append(EclipseShortcuts.toJson( //$NON-NLS-1$
						EclipseShortcuts.parse(XtermPlugin.preference(XtermPlugin.PREF_ECLIPSE_SHORTCUTS))));
		// A theme may leave the foreground unstyled: only use it when it is readable.
		if (Math.abs(luminance(foreground) - luminance(background)) > 0.4) {
			json.append(",\"foreground\":\"").append(hex(foreground)).append('"'); //$NON-NLS-1$
		}
		return json.append('}').toString();
	}

	static final java.util.Set<String> CURSOR_STYLES = java.util.Set.of("block", "underline", "bar"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
	static final int MAX_SCROLLBACK = 1_000_000;
	static final int MAX_FONT_SIZE = 72;

	/** The CSS font list for a font name, with fallbacks; the name keeps only what a font name holds. */
	static String cssFontFamily(String name) {
		String clean = name.replaceAll("[^\\p{L}\\p{N} ._+-]", "").trim(); //$NON-NLS-1$ //$NON-NLS-2$
		return (clean.isEmpty() ? "" : "'" + clean + "', ") + "'DejaVu Sans Mono', monospace"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
	}

	/** A JSON (and JavaScript) string literal for the text. */
	static String jsonString(String text) {
		StringBuilder result = new StringBuilder("\""); //$NON-NLS-1$
		for (char c : text.toCharArray()) {
			if (c == '"' || c == '\\') {
				result.append('\\').append(c);
			} else if (c < 0x20 || c == 0x2028 || c == 0x2029 || c == '<' || c == '>') {
				result.append(String.format("\\u%04x", (int) c)); //$NON-NLS-1$
			} else {
				result.append(c);
			}
		}
		return result.append('"').toString();
	}

	private static double luminance(RGB rgb) {
		return (0.2126 * rgb.red + 0.7152 * rgb.green + 0.0722 * rgb.blue) / 255;
	}

	private static String hex(RGB rgb) {
		return String.format("#%02x%02x%02x", rgb.red, rgb.green, rgb.blue); //$NON-NLS-1$
	}

	/**
	 * Pushes the current Eclipse colors, font and settings to the terminal, after a theme, font or
	 * preference change.
	 */
	private void applyTheme() {
		if (browser != null && !browser.isDisposed()) {
			browser.execute("window.xtermSetTheme && xtermSetTheme(" + config() + ")"); //$NON-NLS-1$ //$NON-NLS-2$
		}
	}

	/** @return how many times the shell or program of the terminal has been started */
	int shellsStarted() {
		return shellsStarted;
	}

	private void updateSize(Object[] args) {
		int newCols = ((Number) args[0]).intValue();
		int newRows = ((Number) args[1]).intValue();
		if (newCols > 0 && newRows > 0) {
			cols = newCols;
			rows = newRows;
			lastCols = newCols;
			lastRows = newRows;
			laidOut = true;
		}
	}

	/**
	 * Starts the shell without waiting for the page: a browser takes its time to load it, and so does a
	 * login shell to print its first prompt (seconds for Git Bash). Both now happen at the same time,
	 * and the output waits for the page.
	 * <p>
	 * The size of the terminal is only known by the page: the shell starts at the size this view had
	 * before the restart of Eclipse, or else of the last terminal laid out. If the page turns out to
	 * have another size, the shell is started again, as if it had waited.
	 */
	private void startEarly() {
		int guessedCols = savedCols > 0 ? savedCols : lastCols;
		int guessedRows = savedRows > 0 ? savedRows : lastRows;
		if (guessedCols <= 0 || guessedRows <= 0 || !ShellProfiles.startsAtAPrompt(commandLine)) {
			return;
		}
		if (restoredContent != null) {
			// The restored screen is put above the new shell by the number of rows of the page.
			return;
		}
		if (companion() != null) {
			// The program of an extension: it may ask the user something first, or draw at once.
			return;
		}
		cols = guessedCols;
		rows = guessedRows;
		earlyCols = guessedCols;
		earlyRows = guessedRows;
		startedEarly = true;
		startSession();
	}

	/** Cursor movements (CUU, CUD, CUF, CUB) at the end of a screen, before its last colors. */
	private static final Pattern TRAILING_CURSOR_MOVES = Pattern
			.compile("(?:\u001b\\[\\d*[ABCD])+((?:\u001b\\[[0-9;]*m)*)$"); //$NON-NLS-1$

	/**
	 * A saved screen ends by putting the cursor back where the program left it, often above its last
	 * lines (a prompt in a full screen program). Shown again, it must leave the cursor after the last
	 * line instead: what follows (the restore notice, the new shell) would otherwise overwrite it.
	 */
	static String endOfContent(String screen) {
		return TRAILING_CURSOR_MOVES.matcher(screen).replaceFirst("$1"); //$NON-NLS-1$
	}

	private void startSession() {
		stopSession();
		synchronized (pending) {
			pending.reset();
			pending.notifyAll();
		}
		if (restoredContent != null) {
			append(null, endOfContent(new String(restoredContent, StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8));
			append(null, "\r\n\u001b[2m[History restored]\u001b[0m\r\n".getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
			keepAboveTheNewShell();
			restoredContent = null;
		}
		sessionStart = System.currentTimeMillis();
		startNewSession();
	}

	private void startNewSession() {
		boolean opened = openedByUser;
		openedByUser = false;
		TerminalCompanion current = companion();
		if (opened && current != null) {
			printedBeforeStart = false;
			try {
				if (current.beforeStart(this::startAfterTheExtension)) {
					return;
				}
			} catch (RuntimeException | LinkageError e) {
				TerminalExtensions.failed(current, e);
			}
		}
		startProcess();
	}

	/** Starts the program that an extension has held back, for example to ask the user something. */
	private void startAfterTheExtension() {
		if (browser == null || browser.isDisposed() || shellStarted()) {
			return;
		}
		if (printedBeforeStart) {
			keepAboveTheNewShell();
		}
		startProcess();
		if (pendingInput != null && shellStarted()) {
			String text = pendingInput;
			pendingInput = null;
			send(text);
		}
	}

	/** @return what an extension does in this terminal, or {@code null} if none knows its program */
	private TerminalCompanion companion() {
		if (!companionLooked) {
			companionLooked = true;
			companion = TerminalExtensions.accompany(terminal);
		}
		return companion;
	}

	/** The terminal, as the extensions see it. */
	private final Terminal terminal = new Terminal() {
		@Override
		public String commandLine() {
			return commandLine;
		}

		@Override
		public File directory() {
			return workingDirectory;
		}

		@Override
		public String state(String key) {
			return extensionState.get(key);
		}

		@Override
		public void setState(String key, String value) {
			if (MEMENTO_KEYS.contains(key)) {
				throw new IllegalArgumentException(key);
			}
			if (value == null) {
				extensionState.remove(key);
			} else {
				extensionState.put(key, value);
			}
		}

		@Override
		public void print(String message) {
			show("\u001b[2m[", message); //$NON-NLS-1$
		}

		@Override
		public void printError(String message) {
			show("\u001b[31m[", message); //$NON-NLS-1$
		}

		private void show(String style, String message) {
			if (!isDisposed()) {
				printedBeforeStart = true;
				append(null, (style + oneLine(message).strip() + "]\u001b[0m\r\n").getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
			}
		}

		@Override
		public org.eclipse.swt.widgets.Shell shell() {
			return getSite().getShell();
		}

		@Override
		public String[] environment() {
			return PtySession.with(PtySession.environment(ShellProfiles.parse(commandLine)),
					TerminalExtensions.environment());
		}

		@Override
		public boolean isDisposed() {
			return browser == null || browser.isDisposed();
		}
	};

	private void startProcess() {
		String[] arguments = ShellProfiles.parse(commandLine);
		Map<String, String> variables = TerminalExtensions.environment();
		TerminalCompanion current = companion();
		if (current != null) {
			try {
				// For example a coding agent that goes on with the conversation of this terminal.
				String[] changed = current.arguments(arguments.clone(), resumeProgram);
				Map<String, String> added = current.environment();
				if (changed != null && changed.length > 0) {
					arguments = changed;
				}
				if (added != null) {
					variables.putAll(added);
				}
			} catch (RuntimeException | LinkageError e) {
				TerminalExtensions.failed(current, e);
			}
		}
		resumeProgram = false;
		shellsStarted++;
		String[] command = arguments;
		File directory = workingDirectory;
		int startCols = cols;
		int startRows = rows;
		int generation;
		synchronized (sessionLock) {
			generation = ++sessionGeneration;
		}
		startingInput = new ArrayList<>();
		SHELL_STARTS.execute(() -> start(generation, command, directory, startCols, startRows, variables));
	}

	/** @return {@code true} once the shell is started or starting */
	private boolean shellStarted() {
		return session != null || startingInput != null;
	}

	/** Away from the UI thread: creating the pseudo console of Windows takes up to seconds. */
	private void start(int generation, String[] command, File directory, int startCols, int startRows,
			Map<String, String> variables) {
		PtySession created = null;
		Throwable failure = null;
		try {
			created = new PtySession(command, directory, startCols, startRows, listener(generation), variables);
		} catch (IOException | RuntimeException | LinkageError e) {
			failure = e;
		}
		synchronized (sessionLock) {
			if (generation != sessionGeneration) {
				// Started again or closed meanwhile: no shell may stay behind.
				if (created != null) {
					created.dispose();
				}
				return;
			}
			session = created;
		}
		PtySession started = created;
		Throwable error = failure;
		if (!display.isDisposed()) {
			try {
				display.asyncExec(() -> started(generation, started, startCols, startRows, error));
			} catch (SWTException e) {
				// Eclipse is closing: dispose() ends the shell.
			}
		}
	}

	/** Back on the UI thread once the shell is started, or could not be. */
	private void started(int generation, PtySession started, int startCols, int startRows, Throwable failure) {
		if (generation != sessionGeneration) {
			return;
		}
		List<Input> typed = startingInput;
		startingInput = null;
		if (started == null) {
			ended = true;
			XtermPlugin.log("Could not start the shell", failure); //$NON-NLS-1$
			append(null, ("\r\n\u001b[31mCould not start the shell: " + failure //$NON-NLS-1$
					+ "\u001b[0m\r\n\u001b[2m[Press Enter to try again.]\u001b[0m\r\n").getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
			return;
		}
		if (cols != startCols || rows != startRows) {
			started.resize(cols, rows);
		}
		if (typed != null) {
			typed.forEach(input -> toShell(input.data(), input.binary()));
		}
	}

	/** Passes on the output and the end of this start of the shell only, not of one replaced since. */
	private PtySession.Listener listener(int generation) {
		return new PtySession.Listener() {
			@Override
			public void output(PtySession source, byte[] data, int length) {
				if (generation == sessionGeneration) {
					XtermView.this.output(source, data, length);
				}
			}

			@Override
			public void exited(PtySession source, int exitCode) {
				if (generation == sessionGeneration) {
					XtermView.this.exited(exitCode, generation);
				}
			}
		};
	}

	/** Ends the shell, or the start of one. */
	private void stopSession() {
		PtySession current;
		synchronized (sessionLock) {
			sessionGeneration++;
			current = session;
			session = null;
		}
		startingInput = null;
		if (lastSnapshot != null) {
			// The screen of the shell that ends: not to be restored as that of the next one.
			lastSnapshot = STALE_SCREEN;
		}
		if (current != null) {
			current.dispose();
		}
	}

	private void input(String data, boolean binary) {
		if (data == null || data.isEmpty()) {
			return;
		}
		// Focus reports are sent by the terminal itself when the user switches to another view: they
		// are not typing, and must not hide that the program is still working.
		boolean focusReport = data.equals(FOCUS_IN) || data.equals(FOCUS_OUT);
		if (!focusReport) {
			clearDone();
			synchronized (outputActivity) {
				lastInputMillis = System.currentTimeMillis();
			}
		}
		if (startingInput != null) {
			// The shell gets it once started.
			if (!focusReport) {
				startingInput.add(new Input(data, binary));
			}
			return;
		}
		toShell(data, binary);
	}

	private void toShell(String data, boolean binary) {
		byte[] bytes = data.getBytes(binary ? StandardCharsets.ISO_8859_1 : StandardCharsets.UTF_8);
		if (session == null || !session.isAlive()) {
			if (ended && data.indexOf('\r') >= 0) {
				restart();
			}
			return;
		}
		if (companion != null && data.indexOf('\r') >= 0) {
			try {
				companion.lineEntered();
			} catch (RuntimeException | LinkageError e) {
				TerminalExtensions.failed(companion, e);
			}
		}
		session.write(bytes);
	}

	@Override
	public void output(PtySession source, byte[] data, int length) {
		synchronized (outputActivity) {
			long now = System.currentTimeMillis();
			if (now - lastInputMillis < ECHO_MILLIS) {
				workStartMillis = 0;
			} else if (workStartMillis == 0) {
				workStartMillis = now;
			}
			lastOutputMillis = now;
		}
		synchronized (pending) {
			// Back pressure: do not read faster than the browser can render.
			while (pending.size() > MAX_PENDING_BYTES && source.isAlive()) {
				try {
					pending.wait(1000);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					return;
				}
			}
		}
		byte[] copy = new byte[length];
		System.arraycopy(data, 0, copy, 0, length);
		append(source, copy);
	}

	@Override
	public void exited(PtySession source, int exitCode) {
		if (source == session) {
			exited(exitCode, sessionGeneration);
		}
	}

	/**
	 * @param generation
	 *            of the start of the shell that ended: compared instead of the session, which a shell
	 *            that ends at once may not have become yet
	 */
	private void exited(int exitCode, int generation) {
		// A program that ends does not report progress any more.
		if (!display.isDisposed()) {
			display.asyncExec(() -> {
				showProgress(0);
				if (companion != null && generation == sessionGeneration) {
					try {
						companion.exited(exitCode);
					} catch (RuntimeException | LinkageError e) {
						TerminalExtensions.failed(companion, e);
					}
				}
			});
		}
		if (keepsViewOpen(exitCode, System.currentTimeMillis() - sessionStart, commandLine)) {
			ended = true;
			append(null, ("\r\n\u001b[2m[Process exited with code " + exitCode //$NON-NLS-1$
					+ ". Press Enter to restart it.]\u001b[0m\r\n").getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
		} else if (!display.isDisposed()) {
			display.asyncExec(() -> {
				if (!browser.isDisposed() && generation == sessionGeneration && !workbench().isClosing()) {
					getSite().getPage().hideView(this);
				}
			});
		}
	}

	/**
	 * Whether the view stays open when its shell or program ends, so that its last output can be read
	 * and it can be started again: when it fails at once (it could not start properly), or when a
	 * program of its own (Claude Code...) fails. A shell that the user leaves, even with the error code
	 * of its last command ({@code false; exit}), closes the view like in VS Code.
	 */
	static boolean keepsViewOpen(int exitCode, long millisRunning, String commandLine) {
		return exitCode != 0 && (millisRunning < FAILED_START_MILLIS || !ShellProfiles.isShell(commandLine));
	}

	/**
	 * Starts the shell or program of the view again, in the directory it was in, after asking if a
	 * command still runs.
	 */
	void restart() {
		if (browser == null || browser.isDisposed()) {
			return;
		}
		PtySession current = session;
		if (current != null && current.isAlive() && lastBusy && !confirmRestart()) {
			return;
		}
		File directory = currentDirectory();
		if (directory != null && directory.isDirectory()) {
			workingDirectory = directory;
		}
		// A program that ended with an error comes back, for example to its conversation; restarted
		// by the user, it starts anew.
		if (ended) {
			resumeProgram = true;
		} else if (companion != null) {
			try {
				companion.renewed();
			} catch (RuntimeException | LinkageError e) {
				TerminalExtensions.failed(companion, e);
			}
		}
		append(null, "\r\n\u001b[2m[Restarted]\u001b[0m\r\n".getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
		keepAboveTheNewShell();
		ended = false;
		lastBusy = false;
		busySince = 0;
		longRunning = false;
		showProgress(0);
		sessionStart = System.currentTimeMillis();
		stopSession();
		startNewSession();
		firePropertyChange(IWorkbenchPartConstants.PROP_DIRTY);
		setActivity(Activity.IDLE);
	}

	/**
	 * Windows: the pseudo console clears the screen when the shell starts. What the screen shows
	 * (the restored history, the end of the previous shell) goes up into the scrollback first,
	 * where the user finds it.
	 */
	private void keepAboveTheNewShell() {
		if (IS_WINDOWS) {
			append(null, "\r\n".repeat(Math.max(rows, 1)).getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
		}
	}

	/**
	 * Escape, Enter, Tab and Shift+Tab are keys of the shell and of its programs (Escape in Claude
	 * Code or vim, Shift+Tab to change the mode of Claude Code), not moves of the focus: SWT would
	 * take Escape for itself. Ctrl+PageUp / PageDown stay with Eclipse, to go to the next editor.
	 */
	static void keepKeysOfTheTerminal(TraverseEvent event) {
		switch (event.detail) {
		case SWT.TRAVERSE_ESCAPE, SWT.TRAVERSE_RETURN, SWT.TRAVERSE_TAB_NEXT, SWT.TRAVERSE_TAB_PREVIOUS:
			event.doit = false;
			break;
		default:
			break;
		}
	}

	/** Whether the tab shows that a program reports progress (OSC 9;4). */
	private boolean progressShown;

	/**
	 * Shows the tab as busy while a program reports progress, as Windows Terminal shows it on its tab.
	 *
	 * @param state
	 *            of OSC 9;4: 1 progress, 3 indeterminate, 4 paused show it; 0 (done) and 2 (error)
	 *            end it
	 */
	void showProgress(int state) {
		boolean busy = state == 1 || state == 3 || state == 4;
		if (busy == progressShown || browser == null || browser.isDisposed()) {
			return;
		}
		IWorkbenchSiteProgressService progress = getSite().getService(IWorkbenchSiteProgressService.class);
		if (progress == null) {
			return;
		}
		progressShown = busy;
		if (busy) {
			progress.incrementBusy();
		} else {
			progress.decrementBusy();
		}
	}

	/** Answers of {@link #askPaste}. */
	static final int PASTE = 0;
	static final int PASTE_AS_ONE_LINE = 1;
	static final int CANCEL_PASTE = 2;

	/**
	 * Pastes a text of several lines once the user has confirmed it: the shell, without bracketed
	 * paste, runs each line as soon as it gets it.
	 */
	private void confirmPaste(String text) {
		if (browser.isDisposed()) {
			return;
		}
		int choice = askPaste(text);
		if (choice == PASTE || choice == PASTE_AS_ONE_LINE) {
			String pasted = choice == PASTE_AS_ONE_LINE ? oneLine(text) : text;
			browser.execute("xtermPasteConfirmed('" //$NON-NLS-1$
					+ Base64.getEncoder().encodeToString(pasted.getBytes(StandardCharsets.UTF_8)) + "')"); //$NON-NLS-1$
		}
		setFocus();
	}

	/** The lines of the text joined by spaces, without the line break at its end. */
	static String oneLine(String text) {
		return text.replaceAll("(\\r\\n|\\r|\\n)+$", "").replaceAll("\\r\\n|\\r|\\n", " "); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
	}

	/**
	 * Asks the user how to paste a text of several lines.
	 *
	 * @return {@link #PASTE}, {@link #PASTE_AS_ONE_LINE} or {@link #CANCEL_PASTE}
	 */
	int askPaste(String text) {
		long lines = text.lines().count();
		MessageDialog dialog = new MessageDialog(getSite().getShell(), "Paste " + lines + " Lines", null, //$NON-NLS-1$ //$NON-NLS-2$
				"The text has " + lines + " lines. The shell will run each of them as soon as it is pasted.\n\n" //$NON-NLS-1$ //$NON-NLS-2$
						+ "(This warning can be turned off in Preferences > Xterm Terminal.)", //$NON-NLS-1$
				MessageDialog.WARNING, CANCEL_PASTE, "&Paste", "Paste as &One Line", "&Cancel"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		int choice = dialog.open();
		return choice < 0 ? CANCEL_PASTE : choice;
	}

	/** Asks the user whether to restart the terminal and terminate the command that runs in it. */
	boolean confirmRestart() {
		return MessageDialog.openQuestion(getSite().getShell(), "Restart Terminal", //$NON-NLS-1$
				"A command is still running in '" + getPartName() //$NON-NLS-1$
						+ "'. Restarting the terminal will terminate it.\n\nRestart anyway?"); //$NON-NLS-1$
	}

	/**
	 * Queues bytes for the browser. Can be called from any thread.
	 *
	 * @param source
	 *            the session that produced the data, or {@code null} for messages from the view
	 */
	private void append(PtySession source, byte[] data) {
		// Drop late output of a session that is being disposed.
		if (source != null && !source.isAlive()) {
			return;
		}
		synchronized (pending) {
			pending.write(data, 0, data.length);
			if (!pageReady) {
				// Shown once the page is there, see javaStart.
				return;
			}
			if (flushScheduled) {
				return;
			}
			flushScheduled = true;
		}
		if (display.isDisposed()) {
			return;
		}
		display.asyncExec(this::flush);
	}

	private void flush() {
		byte[] data;
		synchronized (pending) {
			flushScheduled = false;
			if (!pageReady) {
				// Kept for the page, see javaStart.
				return;
			}
			data = pending.toByteArray();
			pending.reset();
			pending.notifyAll();
		}
		if (browser.isDisposed() || data.length == 0) {
			return;
		}
		browser.execute("xtermWrite('" + Base64.getEncoder().encodeToString(data) + "')"); //$NON-NLS-1$ //$NON-NLS-2$
	}

	/**
	 * While the terminal is active, Eclipse key bindings must not swallow keys such as Ctrl+E or
	 * Ctrl+Shift+V: they belong to the shell.
	 */
	private void setKeyFilterEnabled(boolean enabled) {
		if (keyFilterDisabled == !enabled) {
			return;
		}
		IBindingService bindings = workbench().getService(IBindingService.class);
		if (bindings != null) {
			bindings.setKeyFilterEnabled(enabled);
			keyFilterDisabled = !enabled;
		}
	}

	/**
	 * Where a new terminal starts: the project of the selected resource, or else of the file of the
	 * active editor (a file outside of the workspace: its folder), or else the home directory.
	 */
	private File resolveWorkingDirectory() {
		IWorkbenchPage page = getSite().getPage();
		ISelection selection = page.getSelection();
		List<Object> candidates = new ArrayList<>();
		if (selection instanceof IStructuredSelection structured && !structured.isEmpty()) {
			candidates.add(structured.getFirstElement());
		}
		IEditorPart editor = page.getActiveEditor();
		if (editor != null && editor.getEditorInput() != null) {
			candidates.add(editor.getEditorInput());
		}
		for (Object candidate : candidates) {
			File directory = null;
			try {
				directory = WorkspaceLocations.projectDirectory(candidate);
			} catch (LinkageError e) {
				// org.eclipse.core.resources is optional.
			}
			File file = directory == null ? uriFile(candidate) : null;
			if (file != null) {
				directory = file.getParentFile();
			}
			if (directory != null && directory.isDirectory()) {
				return directory;
			}
		}
		return new File(System.getProperty("user.home")); //$NON-NLS-1$
	}

	/** Isolated so that the view still loads when org.eclipse.core.resources is absent. */
	private static final class WorkspaceLocations {
		static File projectDirectory(Object element) {
			IResource resource = Adapters.adapt(element, IResource.class);
			if (resource == null) {
				return null;
			}
			IPath location = resource.getProject().getLocation();
			return location == null ? null : location.toFile();
		}

		static File file(Object element) {
			IResource resource = Adapters.adapt(element, IResource.class);
			IPath location = resource == null ? null : resource.getLocation();
			return location == null ? null : location.toFile();
		}

		static File directory(Object element) {
			IResource resource = Adapters.adapt(element, IResource.class);
			if (resource == null) {
				return null;
			}
			IPath location = (resource instanceof IContainer ? resource : resource.getParent()).getLocation();
			return location == null ? null : location.toFile();
		}
	}

	@Override
	public void setFocus() {
		// The user is back in the terminal: closing it is a decision to take again.
		closeConfirmed = false;
		if (browser != null && !browser.isDisposed()) {
			// The page gives the keyboard to the terminal when it receives the focus: running a script
			// here would block the UI until the browser answers.
			browser.setFocus();
		}
	}

	@Override
	public void dispose() {
		showProgress(0);
		getSite().getPage().removePartListener(partListener);
		if (lastActive == this) {
			lastActive = null;
		}
		workbench().getThemeManager().removePropertyChangeListener(themeListener);
		JFaceResources.getFontRegistry().removeListener(themeListener);
		XtermPlugin.preferences().removePropertyChangeListener(themeListener);
		setKeyFilterEnabled(true);
		stopSession();
		String secondaryId = getViewSite().getSecondaryId();
		if (secondaryId != null) {
			OPEN_IDS.remove(secondaryId);
		}
		try {
			TabIcons.clearDirty(getSite());
		} catch (LinkageError | RuntimeException e) {
		}
		if (companion != null) {
			try {
				companion.dispose();
			} catch (RuntimeException | LinkageError e) {
				TerminalExtensions.failed(companion, e);
			}
		}
		if (clipboard != null) {
			clipboard.dispose();
		}
		if (activityPoller != null) {
			activityPoller.shutdownNow();
		}
		for (Image image : activityImages) {
			if (image != null) {
				image.dispose();
			}
		}
		if (!workbench().isClosing()) {
			// The view was closed by the user: there is nothing to restore next time. After the
			// screen being written, if it is.
			try {
				saveScreen(contentFile(), null, false);
			} catch (RuntimeException e) {
				// A stale file is harmless, it is only read when Eclipse restores the view.
			}
		}
		super.dispose();
	}
}
