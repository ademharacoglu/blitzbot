package dev.adem.autobuilder;

import java.util.concurrent.Semaphore;

/**
 * Lets the builder think on a thread of its own, in strict turns with the game: only one of the two runs at a time. A long
 * search for a way may let the game go on meanwhile, so it never freezes. Whatever touches the game goes back to its thread.
 */
public final class Turns {
	private static final class Cancelled extends Error {
		Cancelled() {
			super("cancelled", null, false, false);
		}
	}

	/** Longest the game waits for a thought. */
	private static final long PATIENCE = 6_000_000;
	/** For tests, which run faster than real time: always wait, or a search would cost hundreds of ticks. */
	public static boolean patient;

	private static final Semaphore bot = new Semaphore(0), game = new Semaphore(0);
	private static Thread thread;
	private static volatile Runnable body, ask;
	private static volatile Throwable error;
	private static volatile boolean busy, apart, back, cancelled;
	private static long until;

	private Turns() {}

	/** On the game's thread. Starts this or goes on with what is still running. False while that is not finished. */
	static boolean step(Runnable next) {
		if (thread == null) {
			thread = new Thread(Turns::loop, "Builder");
			thread.setDaemon(true);
			thread.start();
		}
		until = System.nanoTime() + PATIENCE;
		if (!busy) {
			body = next;
			busy = true;
			bot.release();
		} else if (!back && !cancelled) {
			// Still searching beside the game.
			return false;
		} else {
			apart = back = false;
			bot.release();
		}
		serve();
		if (busy) return false;
		Throwable e = error;
		error = null;
		if (e instanceof RuntimeException r) throw r;
		if (e instanceof Error r) throw r;
		return true;
	}

	private static void serve() {
		while (true) {
			game.acquireUninterruptibly();
			Runnable job = ask;
			if (job == null) return;
			ask = null;
			try {
				job.run();
			} catch (Throwable t) {
				error = t;
			}
			bot.release();
		}
	}

	private static void loop() {
		while (true) {
			bot.acquireUninterruptibly();
			Throwable failure = null;
			try {
				body.run();
			} catch (Cancelled e) {
				// Nobody waits for it any more.
			} catch (Throwable t) {
				failure = t;
			}
			if (apart) {
				// Ended while the game went on. Without waiting for its turn both would run at once from here on.
				back = true;
				bot.acquireUninterruptibly();
				if (cancelled) failure = null;
			}
			error = failure;
			busy = false;
			game.release();
		}
	}

	static boolean searching() {
		return busy;
	}

	/** Gives up on a search that runs beside the game. Called before the plan or the state changes. */
	static void cancel() {
		if (!busy || Thread.currentThread() == thread) return;
		cancelled = true;
		while (!back) Thread.onSpinWait();
		apart = back = false;
		bot.release();
		serve();
		cancelled = false;
		error = null;
	}

	/** Called again and again during a search. After a while the game goes on without waiting for it. */
	static void breathe() {
		if (Thread.currentThread() != thread) return;
		if (cancelled) {
			rejoin();
			throw new Cancelled();
		}
		if (patient || apart || System.nanoTime() < until) return;
		apart = true;
		game.release();
	}

	/** After a search: waits for its turn, so that the rest is not done while the game runs. */
	static void rejoin() {
		if (!apart || Thread.currentThread() != thread) return;
		back = true;
		bot.acquireUninterruptibly();
		if (cancelled) throw new Cancelled();
	}

	/** A search that the game does not have to wait for. {@code clear} is for a second try. */
	static <T> T beside(java.util.function.Supplier<T> search, Runnable clear) {
		try {
			T out = search.get();
			rejoin();
			return out;
		} catch (RuntimeException e) {
			// The game changed something right while it was read. Once more, with the game waiting.
			if (!isApart()) throw e;
			rejoin();
			AutoBuilder.LOG.debug("Search disturbed", e);
			clear.run();
			return search.get();
		}
	}

	static boolean isApart() {
		return apart && Thread.currentThread() == thread;
	}

	/** Does this on the game's thread and waits for it. */
	static void onGame(Runnable job) {
		if (Thread.currentThread() != thread) {
			job.run();
			return;
		}
		ask = job;
		game.release();
		bot.acquireUninterruptibly();
		Throwable e = error;
		error = null;
		if (e instanceof RuntimeException r) throw r;
		if (e instanceof Error r) throw r;
	}
}
