package io.github.duzzl.mcpcore.http;

import com.google.gson.JsonObject;
import io.github.duzzl.mcpcore.McpDispatcher;
import io.github.duzzl.mcpcore.jsonrpc.JsonRpc;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Loopback-only Streamable HTTP/1.1 endpoint on 127.0.0.1. Responses are always single JSON objects (no SSE), which
 * the transport allows. Uses a bounded socket server with monotonic head and body deadlines so stalled peers cannot
 * pin request handlers or depend on JDK HttpServer static properties.
 */
public final class McpHttpServer {
	private static final int WORKER_THREADS = 8;
	private static final int DEFAULT_MAX_CONNECTIONS = 64;
	private static final Duration DEFAULT_HEAD_TIMEOUT = Duration.ofSeconds(5);
	private static final Duration DEFAULT_BODY_TIMEOUT = Duration.ofSeconds(15);
	private static final Duration DEFAULT_WRITE_TIMEOUT = Duration.ofSeconds(15);
	private static final long MAX_WATCHDOG_PERIOD_MS = 1_000L;
	/** Longest pause before accepting is tried again after an error. */
	private static final long MAX_ACCEPT_PAUSE_MS = 1_000L;
	private static final int MAX_REQUEST_LINE_BYTES = 8 * 1024;
	private static final int MAX_HEADER_BYTES = 64 * 1024;
	private static final int MAX_HEADERS = 100;
	private static final int MAX_CHUNK_LINE_BYTES = 4 * 1024;
	private static final int IO_BUFFER_BYTES = 8 * 1024;
	/**
	 * After an early answer (413 and other refusals sent before the body was read) at most this many body bytes are
	 * read and discarded, so the client can finish sending and then read the answer instead of getting a connection
	 * reset ("broken pipe"). Bounded in time by the body deadline as well.
	 */
	private static final long MAX_DISCARD_BYTES = 256L << 20;
	/** How long the body of a request that was refused for another reason than its size is discarded. */
	private static final Duration REFUSED_DISCARD_TIMEOUT = Duration.ofSeconds(1);
	/** Request bodies held in memory at the same time, all connections together: this, or two of the largest size. */
	private static final long MIN_BUFFERED_BYTES = 32L << 20;
	/** Smaller bodies are not counted, so status and cancel calls never wait for large requests. */
	private static final long UNCOUNTED_BODY_BYTES = 64L << 10;

	/**
	 * What differs between the mods that run a server.
	 *
	 * @param name            mod name for the log and thread names, e.g. "Flashback MCP"
	 * @param port            TCP port on 127.0.0.1, or 0 to pick a free one (tests)
	 * @param allowedOrigins  normalised origins that may call the server
	 * @param maxRequestBytes largest accepted request body
	 * @param configFile      config file named in error messages, e.g. "flashbackmcp.json"
	 * @param splitHint       what to do when a request is too large, one sentence, or "" for none
	 */
	public record Options(String name, int port, List<String> allowedOrigins, int maxRequestBytes, String configFile, String splitHint) {
		public Options {
			allowedOrigins = List.copyOf(allowedOrigins);
		}
	}

	/** Creates the listening socket; replaced in tests to simulate failing accepts. */
	interface SocketFactory {
		ServerSocket create() throws IOException;
	}

	private final Logger logger;
	private final Options options;
	private final McpDispatcher dispatcher;
	private final Duration headTimeout;
	private final Duration bodyTimeout;
	private final Duration writeTimeout;
	private final int maxConnections;
	private final SocketFactory sockets;

	private volatile RequestGuard guard;
	private ServerSocket serverSocket;
	private Thread acceptThread;
	private ExecutorService connectionExecutor;
	private ScheduledExecutorService writeWatchdog;
	private Semaphore connectionSlots;
	private Semaphore dispatchSlots;
	/** One permit per KiB of request body in memory. */
	private Semaphore bodyMemory;
	private final Set<Socket> activeSockets = ConcurrentHashMap.newKeySet();
	private final LogThrottle acceptLog = new LogThrottle(Duration.ofMinutes(1));
	/** At most one "Rejected MCP request" warning per minute: any web page can trigger them. */
	private final LogThrottle rejectionLog = new LogThrottle(Duration.ofMinutes(1));
	private final ConcurrentHashMap<Socket, Long> writeDeadlines = new ConcurrentHashMap<>();
	private volatile boolean running;

	public McpHttpServer(Options options, McpDispatcher dispatcher) {
		this(options, dispatcher, DEFAULT_HEAD_TIMEOUT, DEFAULT_BODY_TIMEOUT, DEFAULT_WRITE_TIMEOUT, DEFAULT_MAX_CONNECTIONS, ServerSocket::new);
	}

	McpHttpServer(Options options, McpDispatcher dispatcher, Duration headTimeout, Duration bodyTimeout, int maxConnections) {
		this(options, dispatcher, headTimeout, bodyTimeout, DEFAULT_WRITE_TIMEOUT, maxConnections, ServerSocket::new);
	}

	McpHttpServer(Options options, McpDispatcher dispatcher, Duration headTimeout, Duration bodyTimeout, Duration writeTimeout,
				  int maxConnections, SocketFactory sockets) {
		this.options = options;
		this.logger = LoggerFactory.getLogger(options.name());
		this.dispatcher = dispatcher;
		this.headTimeout = headTimeout;
		this.bodyTimeout = bodyTimeout;
		this.writeTimeout = writeTimeout;
		this.maxConnections = maxConnections;
		this.sockets = sockets;
	}

	public synchronized void start() throws IOException {
		if (serverSocket != null) {
			throw new IllegalStateException("already started");
		}
		// Always 127.0.0.1; the bind address is deliberately not configurable.
		ServerSocket socket = sockets.create();
		try {
			socket.setReuseAddress(true);
			socket.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), options.port()));
		} catch (IOException | RuntimeException e) {
			try {
				socket.close();
			} catch (IOException ignored) {
			}
			throw e;
		}
		guard = new RequestGuard(socket.getLocalPort(), options.allowedOrigins(), options.maxRequestBytes(), options.configFile(), options.splitHint());
		connectionSlots = new Semaphore(maxConnections);
		dispatchSlots = new Semaphore(WORKER_THREADS);
		bodyMemory = new Semaphore(kibibytes(Math.max(MIN_BUFFERED_BYTES, 2L * options.maxRequestBytes())));
		connectionExecutor = Executors.newThreadPerTaskExecutor(
				Thread.ofVirtual().name(options.name() + " HTTP ", 1).factory());
		long periodMs = Math.max(25L, Math.min(MAX_WATCHDOG_PERIOD_MS, writeTimeout.toMillis() / 4));
		writeWatchdog = Executors.newSingleThreadScheduledExecutor(r -> {
			Thread t = new Thread(r, options.name() + " HTTP Write Watchdog");
			t.setDaemon(true);
			return t;
		});
		writeWatchdog.scheduleAtFixedRate(this::evictExpiredWrites, periodMs, periodMs, TimeUnit.MILLISECONDS);
		serverSocket = socket;
		running = true;
		acceptThread = new Thread(() -> acceptLoop(socket), options.name() + " HTTP Accept");
		acceptThread.setDaemon(true);
		acceptThread.start();
	}

	public synchronized void stop() {
		running = false;
		ServerSocket socket = serverSocket;
		serverSocket = null;
		if (socket != null) {
			try {
				socket.close();
			} catch (IOException ignored) {
			}
		}
		for (Socket active : activeSockets) {
			try {
				active.close();
			} catch (IOException ignored) {
			}
		}
		activeSockets.clear();
		writeDeadlines.clear();
		if (writeWatchdog != null) {
			writeWatchdog.shutdownNow();
			try {
				writeWatchdog.awaitTermination(1, TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			writeWatchdog = null;
		}
		if (connectionExecutor != null) {
			connectionExecutor.shutdownNow();
			try {
				connectionExecutor.awaitTermination(2, TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			connectionExecutor = null;
		}
		if (acceptThread != null) {
			acceptThread.interrupt();
			try {
				acceptThread.join(1000);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			acceptThread = null;
		}
	}

	public synchronized int port() {
		if (serverSocket == null) {
			throw new IllegalStateException("not running");
		}
		return serverSocket.getLocalPort();
	}

	public String endpointUrl() {
		return "http://127.0.0.1:" + port() + RequestGuard.ENDPOINT;
	}

	private void acceptLoop(ServerSocket server) {
		int failures = 0;
		while (running) {
			Socket client;
			try {
				client = server.accept();
				failures = 0;
			} catch (IOException e) {
				if (!running) {
					break;
				}
				if (server.isClosed()) {
					logger.error("The MCP server stopped: its socket was closed unexpectedly. Restart the game to get it back.", e);
					break;
				}
				// Usually temporary, e.g. too many open files: one failed connection must not end the server.
				if (acceptLog.next() >= 0) {
					logger.warn("Could not accept an MCP connection ({}). Trying again.", e.toString());
				}
				try {
					Thread.sleep(Math.min(MAX_ACCEPT_PAUSE_MS, 50L << Math.min(failures++, 5)));
				} catch (InterruptedException interrupted) {
					// Only stop() interrupts this thread; the loop condition ends it.
				}
				continue;
			}
			Semaphore slots = connectionSlots;
			if (slots == null || !slots.tryAcquire()) {
				closeQuietly(client);
				continue;
			}
			activeSockets.add(client);
			try {
				connectionExecutor.execute(() -> handleConnection(client, slots));
			} catch (RuntimeException e) {
				activeSockets.remove(client);
				slots.release();
				closeQuietly(client);
			}
		}
	}

	private static int kibibytes(long bytes) {
		return (int) Math.min(Integer.MAX_VALUE, (bytes + 1023) / 1024);
	}

	/** Permits of {@link #bodyMemory} for a body of this size. */
	private static int bodyPermits(long bytes) {
		return bytes <= UNCOUNTED_BODY_BYTES ? 0 : kibibytes(bytes);
	}

	private void handleConnection(Socket socket, Semaphore slots) {
		OutputStream out = null;
		Semaphore memory = bodyMemory;
		int reserved = 0;
		try {
			socket.setTcpNoDelay(true);
			long headDeadline = System.nanoTime() + headTimeout.toNanos();
			DeadlineInput in = new DeadlineInput(socket, socket.getInputStream(), headDeadline);
			out = new BufferedOutputStream(socket.getOutputStream(), IO_BUFFER_BYTES);

			String requestLine = in.readLine(MAX_REQUEST_LINE_BYTES, 414, "Request line too long");
			if (requestLine == null) {
				return;
			}
			String[] parts = parseRequestLine(requestLine);
			if (parts == null) {
				sendJson(socket, out, 400, null, JsonRpc.error(null, JsonRpc.INVALID_REQUEST, "Bad request line", null));
				return;
			}
			String method = parts[0];
			String rawPath = extractRawPath(parts[1]);
			if (rawPath == null) {
				sendJson(socket, out, 400, null, JsonRpc.error(null, JsonRpc.INVALID_REQUEST, "Invalid request target", null));
				return;
			}

			Map<String, List<String>> headers = new HashMap<>();
			int totalHeaderBytes = 0;
			int headerCount = 0;
			while (true) {
				String line = in.readLine(MAX_HEADER_BYTES - totalHeaderBytes, 431, "Request headers too large");
				if (line == null) {
					return;
				}
				if (line.isEmpty()) {
					break;
				}
				totalHeaderBytes += line.length() + 2;
				headerCount++;
				if (headerCount > MAX_HEADERS || totalHeaderBytes > MAX_HEADER_BYTES) {
					sendJson(socket, out, 431, null, JsonRpc.error(null, JsonRpc.INVALID_REQUEST, "Request headers too large", null));
					return;
				}
				if (line.charAt(0) == ' ' || line.charAt(0) == '\t') {
					sendJson(socket, out, 400, null, JsonRpc.error(null, JsonRpc.INVALID_REQUEST, "Obsolete header folding is not allowed", null));
					return;
				}
				int colon = line.indexOf(':');
				if (colon <= 0 || !isValidHeaderName(line, colon)) {
					sendJson(socket, out, 400, null, JsonRpc.error(null, JsonRpc.INVALID_REQUEST, "Malformed header", null));
					return;
				}
				String name = line.substring(0, colon).toLowerCase(Locale.ROOT);
				String value = trimOws(line.substring(colon + 1));
				headers.computeIfAbsent(name, ignored -> new ArrayList<>(1)).add(value);
			}

			List<String> transferEncodings = headers.get("transfer-encoding");
			List<String> contentLengths = headers.get("content-length");
			boolean chunked = false;
			if (transferEncodings != null && !transferEncodings.isEmpty()) {
				if (contentLengths != null && !contentLengths.isEmpty()) {
					sendJson(socket, out, 400, null, JsonRpc.error(null, JsonRpc.INVALID_REQUEST,
							"Transfer-Encoding and Content-Length cannot both be present", null));
					discardBody(socket, in, -1, REFUSED_DISCARD_TIMEOUT);
					return;
				}
				if (transferEncodings.size() != 1 || !"chunked".equalsIgnoreCase(transferEncodings.getFirst())) {
					sendJson(socket, out, 501, null, JsonRpc.error(null, JsonRpc.INVALID_REQUEST,
							"Unsupported Transfer-Encoding", null));
					discardBody(socket, in, -1, REFUSED_DISCARD_TIMEOUT);
					return;
				}
				chunked = true;
			}

			long contentLength = -1;
			if (contentLengths != null && !contentLengths.isEmpty()) {
				contentLength = parseContentLength(contentLengths);
				if (contentLength == -2) {
					sendJson(socket, out, 400, null, JsonRpc.error(null, JsonRpc.INVALID_REQUEST,
							"Invalid Content-Length header", null));
					discardBody(socket, in, -1, REFUSED_DISCARD_TIMEOUT);
					return;
				}
			}

			Optional<RequestGuard.Rejection> rejection = guard.check(
					method,
					rawPath,
					headers.get("host"),
					headers.get("origin"),
					firstHeader(headers, "content-type"),
					contentLength);
			if (rejection.isPresent()) {
				RequestGuard.Rejection r = rejection.get();
				if (r.status() == 403) {
					long left = rejectionLog.next();
					if (left >= 0) {
						logger.warn("Rejected MCP request from {}: {}{}", socket.getRemoteSocketAddress(), r.message(),
								left > 0 ? " (" + left + " more rejected requests in the last minute were not logged)" : "");
					}
				}
				sendJson(socket, out, r.status(), r.allowHeader(), JsonRpc.error(null, JsonRpc.INVALID_REQUEST, r.message(), null));
				discardBody(socket, in, chunked ? -1 : Math.max(0, contentLength),
						r.status() == 413 ? bodyTimeout : REFUSED_DISCARD_TIMEOUT);
				return;
			}

			// A chunked body does not announce its size, so it counts as the largest allowed one until it has been read.
			int needed = bodyPermits(chunked ? guard.maxBodyBytes() : contentLength);
			if (needed > 0 && !memory.tryAcquire(needed, bodyTimeout.toMillis(), TimeUnit.MILLISECONDS)) {
				sendJson(socket, out, 503, null, JsonRpc.error(null, JsonRpc.INTERNAL_ERROR,
						"The server is busy with other large requests. Try again in a moment.", null));
				discardBody(socket, in, chunked ? -1 : contentLength, REFUSED_DISCARD_TIMEOUT);
				return;
			}
			reserved = needed;

			String expect = firstHeader(headers, "expect");
			if (expect != null && "100-continue".equalsIgnoreCase(expect)) {
				OutputStream continueOut = out;
				withWriteDeadline(socket, () -> {
					continueOut.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
					continueOut.flush();
				});
			}

			// Read the entire request body under its own monotonic deadline before taking a dispatch worker slot.
			in.setDeadline(System.nanoTime() + bodyTimeout.toNanos());
			byte[] body;
			if (chunked) {
				body = readChunked(in, guard.maxBodyBytes());
			} else if (contentLength > 0) {
				body = readExact(in, (int) contentLength);
			} else {
				body = new byte[0];
			}
			if (body == null) {
				sendJson(socket, out, 413, null, JsonRpc.error(null, JsonRpc.INVALID_REQUEST,
						guard.tooLargeMessage(-1), null));
				discardBody(socket, in, -1, bodyTimeout);
				return;
			}
			int used = Math.min(reserved, bodyPermits(body.length));
			memory.release(reserved - used);
			reserved = used;

			String text;
			try {
				text = StandardCharsets.UTF_8.newDecoder()
						.onMalformedInput(CodingErrorAction.REPORT)
						.onUnmappableCharacter(CodingErrorAction.REPORT)
						.decode(ByteBuffer.wrap(body)).toString();
			} catch (CharacterCodingException e) {
				sendJson(socket, out, 400, null, JsonRpc.error(null, JsonRpc.PARSE_ERROR, "Parse error: body is not valid UTF-8", null));
				return;
			}

			// Only fully read, validated requests acquire one of the 8 handler slots.
			Semaphore workers = dispatchSlots;
			workers.acquire();
			McpDispatcher.Response response;
			try {
				response = dispatcher.handle(name -> firstHeader(headers, name.toLowerCase(Locale.ROOT)), text);
			} finally {
				workers.release();
			}
			if (response.body() == null) {
				sendEmpty(socket, out, response.status());
			} else {
				sendJson(socket, out, response.status(), null, response.body());
			}
		} catch (LineTooLongException e) {
			bestEffortJson(socket, out, e.status, e.getMessage());
		} catch (MalformedHttpException e) {
			bestEffortJson(socket, out, 400, e.getMessage());
		} catch (SocketTimeoutException e) {
			logger.debug("MCP connection timed out from {}", socket.getRemoteSocketAddress());
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (IOException e) {
			logger.debug("MCP connection error", e);
		} catch (RuntimeException | StackOverflowError e) {
			logger.error("Unexpected error while handling MCP request", e);
			bestEffortJson(socket, out, 500, "Internal error");
		} finally {
			memory.release(reserved);
			writeDeadlines.remove(socket);
			activeSockets.remove(socket);
			closeQuietly(socket);
			slots.release();
		}
	}

	/**
	 * Called after an answer was sent before the request body was read: closes our sending side (the client sees the
	 * end of the answer) and reads and discards the rest of the body, so the client can finish writing and read the
	 * answer. Closing with unread data would reset the connection and the client would only see a broken pipe.
	 *
	 * @param remaining body bytes still to come, or -1 when unknown (chunked: read until the client closes)
	 * @param timeout   longest time to spend; the connection counts towards the connection limit until then
	 */
	private void discardBody(Socket socket, DeadlineInput in, long remaining, Duration timeout) {
		if (remaining == 0) {
			return;
		}
		try {
			socket.shutdownOutput();
			in.setDeadline(System.nanoTime() + timeout.toNanos());
			long limit = remaining < 0 ? MAX_DISCARD_BYTES : Math.min(remaining, MAX_DISCARD_BYTES);
			byte[] buffer = new byte[IO_BUFFER_BYTES];
			long read = 0;
			while (read < limit) {
				int n = in.read(buffer, 0, (int) Math.min(buffer.length, limit - read));
				if (n < 0) {
					return;
				}
				read += n;
			}
		} catch (IOException ignored) {
			// The answer is already sent; a client that stops sending or times out is simply closed.
		}
	}

	@FunctionalInterface
	private interface IoAction {
		void run() throws IOException;
	}

	int activeWriteDeadlines() {
		return writeDeadlines.size();
	}

	private void withWriteDeadline(Socket socket, IoAction action) throws IOException {
		long deadline = System.nanoTime() + writeTimeout.toNanos();
		writeDeadlines.put(socket, deadline);
		try {
			action.run();
		} finally {
			writeDeadlines.remove(socket, deadline);
		}
	}

	private void evictExpiredWrites() {
		try {
			long now = System.nanoTime();
			for (Map.Entry<Socket, Long> entry : writeDeadlines.entrySet()) {
				long deadline = entry.getValue();
				if (now - deadline >= 0) {
					Socket socket = entry.getKey();
					if (writeDeadlines.remove(socket, deadline)) {
						logger.debug("Closing stalled HTTP response write to {}", socket.getRemoteSocketAddress());
						closeQuietly(socket);
					}
				}
			}
		} catch (Throwable t) {
			// Catch everything so an unexpected error cannot cancel the scheduled watchdog.
			logger.warn("HTTP write watchdog sweep failed", t);
		}
	}

	private void bestEffortJson(Socket socket, OutputStream out, int status, String message) {
		if (out == null) {
			return;
		}
		try {
			int code = status == 500 ? JsonRpc.INTERNAL_ERROR : JsonRpc.INVALID_REQUEST;
			sendJson(socket, out, status, null, JsonRpc.error(null, code, message, null));
		} catch (IOException | RuntimeException ignored) {
		}
	}

	private void sendEmpty(Socket socket, OutputStream out, int status) throws IOException {
		String head = "HTTP/1.1 " + status + " " + reason(status) + "\r\n"
				+ "Cache-Control: no-store\r\n"
				+ "X-Content-Type-Options: nosniff\r\n"
				+ "Content-Length: 0\r\n"
				+ "Connection: close\r\n\r\n";
		withWriteDeadline(socket, () -> {
			out.write(head.getBytes(StandardCharsets.ISO_8859_1));
			out.flush();
		});
	}

	private void sendJson(Socket socket, OutputStream out, int status, String allowHeader, JsonObject body) throws IOException {
		byte[] bytes = JsonRpc.GSON.toJson(body).getBytes(StandardCharsets.UTF_8);
		StringBuilder head = new StringBuilder(160);
		head.append("HTTP/1.1 ").append(status).append(' ').append(reason(status)).append("\r\n");
		head.append("Content-Type: application/json\r\n");
		head.append("Cache-Control: no-store\r\n");
		head.append("X-Content-Type-Options: nosniff\r\n");
		if (allowHeader != null) {
			head.append("Allow: ").append(allowHeader).append("\r\n");
		}
		head.append("Content-Length: ").append(bytes.length).append("\r\n");
		head.append("Connection: close\r\n\r\n");
		withWriteDeadline(socket, () -> {
			out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
			out.write(bytes);
			out.flush();
		});
	}

	private static String reason(int status) {
		return switch (status) {
			case 200 -> "OK";
			case 202 -> "Accepted";
			case 204 -> "No Content";
			case 400 -> "Bad Request";
			case 403 -> "Forbidden";
			case 404 -> "Not Found";
			case 405 -> "Method Not Allowed";
			case 413 -> "Content Too Large";
			case 414 -> "URI Too Long";
			case 415 -> "Unsupported Media Type";
			case 431 -> "Request Header Fields Too Large";
			case 500 -> "Internal Server Error";
			case 501 -> "Not Implemented";
			case 503 -> "Service Unavailable";
			default -> "Status";
		};
	}

	private static String firstHeader(Map<String, List<String>> headers, String lowercaseName) {
		List<String> values = headers.get(lowercaseName);
		return values == null || values.isEmpty() ? null : values.getFirst();
	}

	private static String[] parseRequestLine(String line) {
		int sp1 = line.indexOf(' ');
		if (sp1 <= 0) {
			return null;
		}
		int sp2 = line.indexOf(' ', sp1 + 1);
		if (sp2 <= sp1 + 1 || line.indexOf(' ', sp2 + 1) >= 0) {
			return null;
		}
		String method = line.substring(0, sp1);
		String target = line.substring(sp1 + 1, sp2);
		String version = line.substring(sp2 + 1);
		if (!isValidHeaderName(method, method.length())) {
			return null;
		}
		if (!version.equals("HTTP/1.1") && !version.equals("HTTP/1.0")) {
			return null;
		}
		return new String[]{method, target, version};
	}

	private static String extractRawPath(String rawTarget) {
		if (rawTarget.isEmpty()) {
			return null;
		}
		if (rawTarget.startsWith("/")) {
			int end = rawTarget.length();
			int q = rawTarget.indexOf('?');
			if (q >= 0 && q < end) {
				end = q;
			}
			int hash = rawTarget.indexOf('#');
			if (hash >= 0 && hash < end) {
				end = hash;
			}
			return rawTarget.substring(0, end);
		}
		if (rawTarget.startsWith("http://") || rawTarget.startsWith("https://")) {
			try {
				String path = URI.create(rawTarget).getRawPath();
				return path == null || path.isEmpty() ? "/" : path;
			} catch (IllegalArgumentException e) {
				return null;
			}
		}
		return null;
	}

	private static long parseContentLength(List<String> values) {
		long parsed = -2;
		for (String raw : values) {
			if (raw.isEmpty()) {
				return -2;
			}
			boolean allDigits = true;
			for (int i = 0; i < raw.length(); i++) {
				char c = raw.charAt(i);
				if (c < '0' || c > '9') {
					allDigits = false;
					break;
				}
			}
			if (!allDigits) {
				return -2;
			}
			long value;
			try {
				value = Long.parseLong(raw);
			} catch (NumberFormatException e) {
				value = Long.MAX_VALUE;
			}
			if (parsed == -2) {
				parsed = value;
			} else if (parsed != value) {
				return -2;
			}
		}
		return parsed;
	}

	/**
	 * Reads exactly {@code length} bytes. The buffer grows as bytes arrive: a client that only
	 * announces a large Content-Length does not make the server allocate it.
	 */
	private static byte[] readExact(DeadlineInput in, int length) throws IOException {
		byte[] buf = new byte[Math.min(length, IO_BUFFER_BYTES * 8)];
		int off = 0;
		while (off < length) {
			if (off == buf.length) {
				buf = java.util.Arrays.copyOf(buf, (int) Math.min(length, buf.length * 2L));
			}
			int n = in.read(buf, off, buf.length - off);
			if (n == -1) {
				throw new MalformedHttpException("Truncated request body");
			}
			off += n;
		}
		return buf;
	}

	/** Reads an HTTP/1.1 chunked body up to {@code limit} bytes; returns null if it exceeds {@code limit}. */
	private static byte[] readChunked(DeadlineInput in, long limit) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		long total = 0;
		byte[] buffer = new byte[IO_BUFFER_BYTES];
		while (true) {
			String sizeLine = in.readLine(MAX_CHUNK_LINE_BYTES, 400, "Chunk size line too long");
			if (sizeLine == null) {
				throw new MalformedHttpException("Truncated chunked body");
			}
			int semi = sizeLine.indexOf(';');
			String hex = trimOws(semi >= 0 ? sizeLine.substring(0, semi) : sizeLine);
			if (hex.isEmpty()) {
				throw new MalformedHttpException("Invalid chunk size");
			}
			long chunkSize = parseHexLength(hex);
			if (chunkSize < 0) {
				throw new MalformedHttpException("Invalid chunk size");
			}
			if (chunkSize == 0) {
				int trailerCount = 0;
				int trailerBytes = 0;
				while (true) {
					String trailer = in.readLine(MAX_HEADER_BYTES - trailerBytes, 431, "Request headers too large");
					if (trailer == null) {
						throw new MalformedHttpException("Truncated chunked trailers");
					}
					if (trailer.isEmpty()) {
						return out.toByteArray();
					}
					trailerCount++;
					trailerBytes += trailer.length() + 2;
					if (trailerCount > MAX_HEADERS || trailerBytes > MAX_HEADER_BYTES) {
						throw new LineTooLongException(431, "Request headers too large");
					}
				}
			}
			if (chunkSize > limit - total) {
				return null;
			}
			long remaining = chunkSize;
			while (remaining > 0) {
				int want = (int) Math.min(remaining, buffer.length);
				int read = in.read(buffer, 0, want);
				if (read == -1) {
					throw new MalformedHttpException("Truncated chunk data");
				}
				out.write(buffer, 0, read);
				remaining -= read;
			}
			total += chunkSize;
			String crlf = in.readLine(2, 400, "Malformed chunk terminator");
			if (crlf == null || !crlf.isEmpty()) {
				throw new MalformedHttpException("Malformed chunk terminator");
			}
		}
	}

	private static long parseHexLength(String hex) {
		long value = 0;
		for (int i = 0; i < hex.length(); i++) {
			int d = Character.digit(hex.charAt(i), 16);
			if (d < 0) {
				return -1;
			}
			if (value > (Long.MAX_VALUE - d) >>> 4) {
				return Long.MAX_VALUE;
			}
			value = (value << 4) | d;
		}
		return value;
	}

	private static boolean isValidHeaderName(String s, int len) {
		if (len == 0) {
			return false;
		}
		for (int i = 0; i < len; i++) {
			char c = s.charAt(i);
			boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
					|| "!#$%&'*+-.^_`|~".indexOf(c) >= 0;
			if (!ok) {
				return false;
			}
		}
		return true;
	}

	private static String trimOws(String s) {
		int start = 0;
		int end = s.length();
		while (start < end && (s.charAt(start) == ' ' || s.charAt(start) == '\t')) {
			start++;
		}
		while (end > start && (s.charAt(end - 1) == ' ' || s.charAt(end - 1) == '\t')) {
			end--;
		}
		return s.substring(start, end);
	}

	private static void closeQuietly(Socket socket) {
		try {
			socket.close();
		} catch (IOException ignored) {
		}
	}

	private static final class LineTooLongException extends IOException {
		final int status;

		LineTooLongException(int status, String message) {
			super(message);
			this.status = status;
		}
	}

	private static final class MalformedHttpException extends IOException {
		MalformedHttpException(String message) {
			super(message);
		}
	}

	/**
	 * Buffered socket input that enforces a monotonic wall-clock deadline across every underlying read so a peer
	 * trickling one byte at a time still times out on schedule.
	 */
	private static final class DeadlineInput {
		private final Socket socket;
		private final InputStream in;
		private final byte[] buf = new byte[IO_BUFFER_BYTES];
		private int pos;
		private int limit;
		private long deadlineNanos;

		DeadlineInput(Socket socket, InputStream in, long deadlineNanos) {
			this.socket = socket;
			this.in = in;
			this.deadlineNanos = deadlineNanos;
		}

		void setDeadline(long deadlineNanos) {
			this.deadlineNanos = deadlineNanos;
		}

		private void applyRemainingTimeout() throws IOException {
			long remainingNanos = deadlineNanos - System.nanoTime();
			if (remainingNanos <= 0) {
				throw new SocketTimeoutException("request deadline exceeded");
			}
			long remainingMs = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos));
			try {
				socket.setSoTimeout((int) Math.min(Integer.MAX_VALUE, remainingMs));
			} catch (SocketException e) {
				throw new EOFException("socket closed");
			}
		}

		private int fill() throws IOException {
			applyRemainingTimeout();
			int n = in.read(buf, 0, buf.length);
			if (n > 0) {
				pos = 0;
				limit = n;
			}
			return n;
		}

		int read(byte[] dest, int off, int len) throws IOException {
			if (pos < limit) {
				int copy = Math.min(len, limit - pos);
				System.arraycopy(buf, pos, dest, off, copy);
				pos += copy;
				return copy;
			}
			applyRemainingTimeout();
			return in.read(dest, off, len);
		}

		String readLine(int maxBytes, int overflowStatus, String overflowMessage) throws IOException {
			if (maxBytes < 0) {
				throw new LineTooLongException(overflowStatus, overflowMessage);
			}
			StringBuilder sb = new StringBuilder();
			boolean seenCr = false;
			while (true) {
				if (pos >= limit && fill() == -1) {
					if (sb.isEmpty() && !seenCr) {
						return null;
					}
					throw new MalformedHttpException("Truncated HTTP line without CRLF");
				}
				while (pos < limit) {
					int b = buf[pos++] & 0xFF;
					if (seenCr) {
						if (b == '\n') {
							return sb.toString();
						}
						throw new MalformedHttpException("Bare CR in HTTP header");
					}
					if (b == '\r') {
						seenCr = true;
						continue;
					}
					if (b == '\n') {
						throw new MalformedHttpException("Bare LF in HTTP header");
					}
					if (sb.length() >= maxBytes) {
						throw new LineTooLongException(overflowStatus, overflowMessage);
					}
					sb.append((char) b);
				}
			}
		}
	}
}
