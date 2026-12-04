package org.eclipse.xterm4eclipse.claude;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.IMenuManager;
import org.eclipse.jface.dialogs.IInputValidator;
import org.eclipse.jface.dialogs.InputDialog;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StackLayout;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IPartListener2;
import org.eclipse.ui.IWorkbenchPartReference;
import org.eclipse.ui.part.ViewPart;
import org.eclipse.xterm4eclipse.claude.DesktopGeometry.Box;

/**
 * EXPERIMENTAL: the window of Claude Desktop, an Electron application, inside Eclipse, on Windows.
 * The view opens in a window of its own, maximized on the screen of Eclipse, finds the main window
 * of Claude Desktop (or starts it) and makes it its child, see {@link DesktopEmbedding} for the risks.
 * The window is given back as it was when the view closes.
 */
public class DesktopView extends ViewPart {

	public static final String ID = "org.eclipse.xterm4eclipse.claude.desktop"; //$NON-NLS-1$
	static final String TITLE = "Claude Desktop"; //$NON-NLS-1$

	/** How often the view checks that the window is still there, and where the view is. */
	static final int TICK_MILLIS = 250;
	/** How long the view waits for the window of Claude Desktop once it started it. */
	static final long LAUNCH_MILLIS = 60_000;
	/** How long the view waits for Claude Desktop to take back its window when it closes. */
	static final long RESTORE_MILLIS = 3000;
	/** The application of the MSIX package of Claude Desktop, started through the shell of Windows. */
	static final String MSIX_APPLICATION = "shell:AppsFolder\\Claude_pzs8sxrjxfjjc!Claude"; //$NON-NLS-1$

	/** Finds the main window of Claude Desktop, on a thread of its own; a test may change it. */
	static Supplier<Optional<DesktopWindow>> finder = () -> DesktopWindow.choose(Win32.topWindows());

	/** Starts a program; a test may change it. */
	interface Launcher {
		void start(List<String> command) throws IOException;
	}

	static Launcher launcher = command -> new ProcessBuilder(command).start();

	/** Whether the view can work here; a test may change it. */
	static boolean supported = Win32.WINDOWS;

	Display display;
	private Composite stack;
	private StackLayout layout;
	/** Where the window of Claude Desktop goes. */
	Composite host;
	private Composite message;
	Label status;
	Button launch;
	Button attach;
	/** The window of Claude Desktop, while the view has it. */
	DesktopEmbedding embedding;
	/** Whether a search for the window runs. */
	private boolean searching;
	/** Until when the view looks again for the window: Claude Desktop was started. */
	private long waitingUntil;
	private boolean updateScheduled;
	private boolean disposed;

	/** Any widget that moves, is resized, shown or hidden may move the view: a check is scheduled. */
	private final Listener moves = event -> scheduleUpdate();

	private final IPartListener2 partListener = new IPartListener2() {
		@Override
		public void partActivated(IWorkbenchPartReference ref) {
			if (ref.getPart(false) == DesktopView.this && embedding != null) {
				embedding.activate();
			}
		}

		@Override
		public void partVisible(IWorkbenchPartReference ref) {
			scheduleUpdate();
		}

		@Override
		public void partHidden(IWorkbenchPartReference ref) {
			scheduleUpdate();
		}
	};

	@Override
	public void createPartControl(Composite parent) {
		display = parent.getDisplay();
		setPartName(TITLE);
		parent.setLayout(new FillLayout());
		stack = new Composite(parent, SWT.NONE);
		layout = new StackLayout();
		stack.setLayout(layout);
		host = new Composite(stack, SWT.NONE);
		host.addListener(SWT.MouseDown, event -> {
			if (embedding != null) {
				embedding.activate();
			}
		});
		// Before its native window is destroyed, with its children.
		host.addListener(SWT.Dispose, event -> release());
		message = new Composite(stack, SWT.NONE);
		message.setLayout(new GridLayout(2, false));
		status = new Label(message, SWT.WRAP);
		status.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 2, 1));
		launch = new Button(message, SWT.PUSH);
		launch.setText("&Launch Claude Desktop"); //$NON-NLS-1$
		launch.addListener(SWT.Selection, event -> launch());
		attach = new Button(message, SWT.PUSH);
		attach.setText("&Attach Claude Desktop"); //$NON-NLS-1$
		attach.addListener(SWT.Selection, event -> search());
		if (!supported) {
			show("Claude Desktop can only be shown in Eclipse on Windows.", false); //$NON-NLS-1$
			return;
		}
		createActions();
		show("Looking for Claude Desktop...", false); //$NON-NLS-1$
		for (int type : new int[] {SWT.Move, SWT.Resize, SWT.Show, SWT.Hide, SWT.Iconify, SWT.Deiconify}) {
			display.addFilter(type, moves);
		}
		getSite().getPage().addPartListener(partListener);
		// Once the part is in its window: the model of the workbench is not changed while it shows it.
		display.asyncExec(() -> {
			if (!disposed) {
				detach();
				search();
				display.timerExec(TICK_MILLIS, this::tick);
			}
		});
	}

	private void createActions() {
		IMenuManager menu = getViewSite().getActionBars().getMenuManager();
		menu.add(new Action("&Attach Claude Desktop") { //$NON-NLS-1$
			@Override
			public void run() {
				search();
			}
		});
		menu.add(new Action("&Release Claude Desktop") { //$NON-NLS-1$
			@Override
			public void run() {
				release();
				show("Claude Desktop is back in its own window.", true); //$NON-NLS-1$
			}
		});
		menu.add(new Action("&Launch Claude Desktop") { //$NON-NLS-1$
			@Override
			public void run() {
				launch();
			}
		});
		menu.add(new Action("Launch &Command...") { //$NON-NLS-1$
			@Override
			public void run() {
				IInputValidator any = text -> null;
				InputDialog dialog = new InputDialog(host.getShell(), "Launch Claude Desktop", //$NON-NLS-1$
						"Program of Claude Desktop, or empty for the one that is installed:", //$NON-NLS-1$
						ChatPlugin.preference(ChatPlugin.PREF_DESKTOP_PROGRAM), any);
				if (dialog.open() == Window.OK) {
					ChatPlugin.preferences().setValue(ChatPlugin.PREF_DESKTOP_PROGRAM, dialog.getValue().trim());
				}
			}
		});
	}

	/**
	 * Opens the view in a window of its own, maximized on the screen of Eclipse: at each opening, not
	 * when Eclipse restores it already detached.
	 */
	void detach() {
		Shell shell = host.getShell();
		Rectangle screen = shell.getMonitor().getClientArea();
		try {
			if (!DesktopDetacher.detach(getSite(), screen, TITLE)) {
				return;
			}
		} catch (LinkageError | RuntimeException e) {
			ChatPlugin.log("Could not open Claude Desktop in a window of its own", e); //$NON-NLS-1$
			return;
		}
		Shell detached = host.getShell();
		if (detached != shell) {
			detached.setText(TITLE);
			detached.setMaximized(true);
			if (!detached.getMaximized()) {
				detached.setBounds(screen);
			}
		}
	}

	/** Shows a message instead of Claude Desktop. */
	private void show(String text, boolean buttons) {
		status.setText(text);
		launch.setVisible(buttons);
		attach.setVisible(buttons);
		layout.topControl = message;
		stack.layout(true, true);
	}

	/** Looks for the window of Claude Desktop, away from the UI thread, and takes it if it is there. */
	void search() {
		if (searching || embedding != null || disposed) {
			return;
		}
		searching = true;
		Thread search = new Thread(() -> {
			Optional<DesktopWindow> found;
			try {
				found = finder.get();
			} catch (RuntimeException | LinkageError e) {
				ChatPlugin.log("Could not look for Claude Desktop", e); //$NON-NLS-1$
				found = Optional.empty();
			}
			Optional<DesktopWindow> window = found;
			ChatPlugin.later(display, () -> {
				searching = false;
				if (disposed || embedding != null) {
					return;
				}
				if (window.isPresent()) {
					embed(window.get());
				} else if (System.currentTimeMillis() < waitingUntil) {
					show("Waiting for the window of Claude Desktop...", false); //$NON-NLS-1$
					display.timerExec(1000, this::search);
				} else {
					show("Claude Desktop is not running.", true); //$NON-NLS-1$
				}
			});
		}, "Claude Desktop search"); //$NON-NLS-1$
		search.setDaemon(true);
		search.start();
	}

	private void embed(DesktopWindow window) {
		waitingUntil = 0;
		DesktopEmbedding embedding = new DesktopEmbedding(window.hwnd(), window.pid());
		this.embedding = embedding;
		layout.topControl = host;
		stack.layout(true, true);
		embedding.attach(handle(host), () -> ChatPlugin.later(display, () -> {
			if (this.embedding == embedding) {
				this.embedding = null;
				if (!disposed) {
					show("Could not show Claude Desktop here: see the Error Log.", true); //$NON-NLS-1$
				}
			}
		}));
		scheduleUpdate();
	}

	/** Starts Claude Desktop, and waits for its window. */
	void launch() {
		List<String> command = launchCommand(ChatPlugin.preference(ChatPlugin.PREF_DESKTOP_PROGRAM), System.getenv("LOCALAPPDATA")); //$NON-NLS-1$
		try {
			launcher.start(command);
		} catch (IOException e) {
			ChatPlugin.log("Could not start Claude Desktop with " + command, e); //$NON-NLS-1$
			show("Could not start Claude Desktop: " + e.getMessage(), true); //$NON-NLS-1$
			return;
		}
		waitingUntil = System.currentTimeMillis() + LAUNCH_MILLIS;
		show("Starting Claude Desktop...", false); //$NON-NLS-1$
		search();
	}

	/**
	 * How to start Claude Desktop: the program of the preferences, else the one that its installer puts
	 * in {@code %LOCALAPPDATA%\AnthropicClaude}, else the application of its MSIX package, through the
	 * shell of Windows (the program of a package cannot be started directly).
	 */
	static List<String> launchCommand(String configured, String localAppData) {
		String program = configured == null ? "" : configured.trim(); //$NON-NLS-1$
		if (program.isEmpty() && localAppData != null) {
			File installed = new File(localAppData, "AnthropicClaude\\claude.exe"); //$NON-NLS-1$
			if (installed.isFile()) {
				program = installed.getPath();
			}
		}
		if (program.isEmpty()) {
			program = MSIX_APPLICATION;
		}
		return program.startsWith("shell:") ? List.of("explorer.exe", program) : List.of(program); //$NON-NLS-1$ //$NON-NLS-2$
	}

	private void scheduleUpdate() {
		if (!updateScheduled && !disposed && embedding != null) {
			updateScheduled = true;
			display.asyncExec(() -> {
				updateScheduled = false;
				update();
			});
		}
	}

	/** Regularly: the window may be gone, and not every move of the view is told. */
	private void tick() {
		if (disposed) {
			return;
		}
		if (embedding != null && !embedding.isAlive()) {
			embedding.restore(RESTORE_MILLIS);
			embedding = null;
			show("Claude Desktop was closed or restarted.", true); //$NON-NLS-1$
		}
		update();
		display.timerExec(TICK_MILLIS, this::tick);
	}

	/** Puts the window of Claude Desktop where the view is, or hides it with the view. */
	void update() {
		if (disposed || embedding == null || host.isDisposed()) {
			return;
		}
		embedding.follow(DesktopGeometry.target(area(), host.isVisible() && !host.getShell().getMinimized()));
	}

	/** The client area of the view, in pixels. */
	private Box area() {
		long handle = handle(host);
		Box area = handle == 0 ? null : Win32.clientArea(handle, false);
		if (area != null) {
			return area;
		}
		// Windows did not tell: from the points of SWT.
		Rectangle points = host.getClientArea();
		return DesktopGeometry.toPixels(new Box(0, 0, points.width, points.height), host.getMonitor().getZoom());
	}

	/** The native window of a control: a public field of SWT on Windows, not in its API. */
	static long handle(Control control) {
		try {
			return Control.class.getField("handle").getLong(control); //$NON-NLS-1$
		} catch (ReflectiveOperationException | RuntimeException e) {
			return 0;
		}
	}

	/** Gives the window back to Claude Desktop. */
	private void release() {
		DesktopEmbedding embedded = embedding;
		embedding = null;
		if (embedded != null) {
			embedded.restore(RESTORE_MILLIS);
		}
	}

	boolean isMessageShown() {
		return layout.topControl == message;
	}

	@Override
	public void setFocus() {
		(layout.topControl == host ? host : message).setFocus();
	}

	@Override
	public void dispose() {
		disposed = true;
		release();
		if (display != null) {
			for (int type : new int[] {SWT.Move, SWT.Resize, SWT.Show, SWT.Hide, SWT.Iconify, SWT.Deiconify}) {
				display.removeFilter(type, moves);
			}
		}
		if (supported) {
			getSite().getPage().removePartListener(partListener);
		}
		super.dispose();
	}
}
