package com.lanmedia.server;

import android.webkit.MimeTypeMap;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public final class WebDavServer {

    private static final int STREAM_BUFFER_SIZE = 64 * 1024;
    private static final int MAX_HEADER_BYTES = 32 * 1024;
    private static final int MAX_PROPFIND_BODY_BYTES = 64 * 1024;
    private static final int SOCKET_TIMEOUT_MS = 30_000;
    private static final int CORE_WORKER_THREADS = 4;
    private static final int MAX_WORKER_THREADS = 32;
    private static final int WORKER_QUEUE_CAPACITY = 64;

    private static final String SERVER_HEADER = "LanMediaServer/2.0";
    private static final String ALLOW_METHODS = "OPTIONS, PROPFIND, HEAD, GET";
    private static final char[] HEX_DIGITS = "0123456789ABCDEF".toCharArray();

    private static final ThreadLocal<SimpleDateFormat> HTTP_DATE_FORMAT =
            ThreadLocal.withInitial(() -> {
                SimpleDateFormat sdf = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
                sdf.setTimeZone(TimeZone.getTimeZone("GMT"));
                return sdf;
            });

    private static final Map<String, String> EXTRA_MIME_TYPES = new HashMap<>();

    static {
        EXTRA_MIME_TYPES.put("srt", "text/srt");
        EXTRA_MIME_TYPES.put("vtt", "text/vtt");
        EXTRA_MIME_TYPES.put("ass", "text/plain; charset=utf-8");
        EXTRA_MIME_TYPES.put("ssa", "text/plain; charset=utf-8");
        EXTRA_MIME_TYPES.put("sub", "text/plain; charset=utf-8");
        EXTRA_MIME_TYPES.put("idx", "text/plain; charset=utf-8");
        EXTRA_MIME_TYPES.put("lrc", "text/plain; charset=utf-8");
        EXTRA_MIME_TYPES.put("txt", "text/plain; charset=utf-8");
        EXTRA_MIME_TYPES.put("log", "text/plain; charset=utf-8");
        EXTRA_MIME_TYPES.put("md", "text/plain; charset=utf-8");
        EXTRA_MIME_TYPES.put("json", "application/json; charset=utf-8");
        EXTRA_MIME_TYPES.put("xml", "application/xml; charset=utf-8");
        EXTRA_MIME_TYPES.put("html", "text/html; charset=utf-8");
        EXTRA_MIME_TYPES.put("htm", "text/html; charset=utf-8");
        EXTRA_MIME_TYPES.put("gif", "image/gif");
        EXTRA_MIME_TYPES.put("bmp", "image/bmp");
        EXTRA_MIME_TYPES.put("heic", "image/heic");
        EXTRA_MIME_TYPES.put("heif", "image/heif");
        EXTRA_MIME_TYPES.put("avif", "image/avif");
        EXTRA_MIME_TYPES.put("svg", "image/svg+xml");
        EXTRA_MIME_TYPES.put("wmv", "video/x-ms-wmv");
        EXTRA_MIME_TYPES.put("3gp", "video/3gpp");
        EXTRA_MIME_TYPES.put("mpg", "video/mpeg");
        EXTRA_MIME_TYPES.put("mpeg", "video/mpeg");
        EXTRA_MIME_TYPES.put("wma", "audio/x-ms-wma");
        EXTRA_MIME_TYPES.put("alac", "audio/alac");
        EXTRA_MIME_TYPES.put("aiff", "audio/aiff");
        EXTRA_MIME_TYPES.put("pdf", "application/pdf");
    }

    private final int port;
    private final String serverName;
    private final AtomicReference<VirtualFileSystem> vfsRef;
    private final AtomicReference<VirtualFileSystem.ContentFilter> filterRef;
    private volatile Runnable activityCallback;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger activeStreams = new AtomicInteger(0);
    private final Set<Socket> activeSockets = ConcurrentHashMap.newKeySet();

    private volatile ServerSocket serverSocket;
    private ExecutorService acceptExecutor;
    private ThreadPoolExecutor clientExecutor;

    public WebDavServer(
            int port,
            String serverName,
            VirtualFileSystem vfs,
            VirtualFileSystem.ContentFilter filter,
            Runnable activityCallback
    ) {
        this.port = port;
        this.serverName = (serverName == null || serverName.trim().isEmpty())
                ? ServerConfig.DEFAULT_SERVER_NAME
                : serverName.trim();
        this.vfsRef = new AtomicReference<>(vfs);
        this.filterRef = new AtomicReference<>(filter != null ? filter : VirtualFileSystem.ContentFilter.ALLOW_ALL);
        this.activityCallback = activityCallback;
    }

    public void updateVfs(VirtualFileSystem newVfs) {
        if (newVfs != null) {
            vfsRef.set(newVfs);
        }
    }

    public void updateFilter(VirtualFileSystem.ContentFilter newFilter) {
        filterRef.set(newFilter != null ? newFilter : VirtualFileSystem.ContentFilter.ALLOW_ALL);
    }

    public void setActivityCallback(Runnable activityCallback) {
        this.activityCallback = activityCallback;
    }

    public int getActiveStreamCount() {
        return activeStreams.get();
    }

    public boolean isRunning() {
        return running.get();
    }

    public int getPort() {
        return port;
    }

    public void start() throws IOException {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        try {
            ServerSocket ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(InetAddress.getByName("0.0.0.0"), port), 64);
            this.serverSocket = ss;

            this.acceptExecutor = Executors.newSingleThreadExecutor();
            ThreadPoolExecutor pool = new ThreadPoolExecutor(
                    CORE_WORKER_THREADS,
                    MAX_WORKER_THREADS,
                    60L,
                    TimeUnit.SECONDS,
                    new LinkedBlockingQueue<>(WORKER_QUEUE_CAPACITY)
            );
            pool.allowCoreThreadTimeOut(true);
            this.clientExecutor = pool;

            acceptExecutor.execute(this::acceptLoop);
        } catch (IOException e) {
            running.set(false);
            closeQuietly(serverSocket);
            serverSocket = null;
            throw e;
        }
    }

    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        closeQuietly(serverSocket);
        serverSocket = null;

        for (Socket socket : activeSockets) {
            closeQuietly(socket);
        }
        activeSockets.clear();

        if (acceptExecutor != null) {
            acceptExecutor.shutdownNow();
            acceptExecutor = null;
        }
        if (clientExecutor != null) {
            clientExecutor.shutdownNow();
            clientExecutor = null;
        }
    }

    private void notifyActivity() {
        Runnable cb = this.activityCallback;
        if (cb != null && running.get()) {
            cb.run();
        }
    }

    private void acceptLoop() {
        while (running.get()) {
            try {
                ServerSocket ss = this.serverSocket;
                if (ss == null || ss.isClosed()) {
                    break;
                }
                Socket client = ss.accept();
                if (!running.get()) {
                    closeQuietly(client);
                    break;
                }
                client.setTcpNoDelay(true);
                client.setSoTimeout(SOCKET_TIMEOUT_MS);
                activeSockets.add(client);
                ThreadPoolExecutor pool = this.clientExecutor;
                if (pool == null || pool.isShutdown()) {
                    activeSockets.remove(client);
                    closeQuietly(client);
                    break;
                }
                try {
                    pool.execute(() -> handleClient(client));
                } catch (RejectedExecutionException rejected) {
                    activeSockets.remove(client);
                    closeQuietly(client);
                }
            } catch (IOException e) {
                if (!running.get()) {
                    break;
                }
            }
        }
    }

    private void handleClient(Socket socket) {
        try {
            InputStream in = new BufferedInputStream(socket.getInputStream(), 8192);
            OutputStream out = socket.getOutputStream();

            while (running.get() && !socket.isClosed()) {
                String requestLine = readRequestLine(in);
                if (requestLine == null) {
                    break;
                }

                String[] parts = requestLine.split("\\s+");
                if (parts.length < 2) {
                    sendSimpleText(out, 400, "Bad Request", "Bad Request", false, false);
                    break;
                }

                String method = parts[0].trim().toUpperCase(Locale.US);
                String rawTarget = parts[1].trim();
                String version = (parts.length >= 3) ? parts[2].trim().toUpperCase(Locale.US) : "HTTP/1.0";

                Map<String, String> headers = new HashMap<>();
                int headerBytes = requestLine.length();
                boolean headersTooLarge = false;
                boolean unexpectedEof = false;

                while (true) {
                    String line = readAsciiLine(in, MAX_HEADER_BYTES - headerBytes);
                    if (line == null) {
                        unexpectedEof = true;
                        break;
                    }
                    headerBytes += line.length() + 2;
                    if (line.isEmpty()) {
                        break;
                    }
                    int colon = line.indexOf(':');
                    if (colon > 0) {
                        String key = line.substring(0, colon).trim().toLowerCase(Locale.US);
                        String val = line.substring(colon + 1).trim();
                        headers.put(key, val);
                    }
                    if (headerBytes > MAX_HEADER_BYTES) {
                        headersTooLarge = true;
                        break;
                    }
                }

                if (unexpectedEof) {
                    break;
                }
                if (headersTooLarge) {
                    sendSimpleText(out, 431, "Request Header Fields Too Large", "Headers too large", false, false);
                    break;
                }

                boolean keepAlive = shouldKeepAlive(version, headers);
                boolean keepOpen = dispatchRequest(method, rawTarget, headers, in, out, keepAlive);
                if (!keepOpen || !keepAlive) {
                    break;
                }
            }
        } catch (IOException ignored) {
            // Routine client disconnect, timeout, EOFException, SocketException, or broken pipe.
        } finally {
            activeSockets.remove(socket);
            closeQuietly(socket);
        }
    }

    private boolean dispatchRequest(
            String method,
            String rawTarget,
            Map<String, String> headers,
            InputStream in,
            OutputStream out,
            boolean keepAlive
    ) throws IOException {
        if ("OPTIONS".equals(method)) {
            notifyActivity();
            sendOptions(out, keepAlive);
            return keepAlive;
        }

        if ("PROPFIND".equals(method)) {
            DrainStatus drainStatus = drainBoundedBody(in, out, headers, MAX_PROPFIND_BODY_BYTES);
            if (drainStatus == DrainStatus.TOO_LARGE) {
                sendSimpleText(out, 413, "Payload Too Large", "Request body too large", false, false);
                return false;
            }
            if (drainStatus == DrainStatus.INVALID) {
                sendSimpleText(out, 400, "Bad Request", "Bad Request", false, false);
                return false;
            }
            if (drainStatus == DrainStatus.EOF) {
                return false;
            }
            notifyActivity();
            handlePropfind(rawTarget, headers, out, keepAlive);
            return keepAlive;
        }

        if ("HEAD".equals(method) || "GET".equals(method)) {
            notifyActivity();
            return handleGetOrHead(rawTarget, headers, out, "HEAD".equals(method), keepAlive);
        }

        sendMethodNotAllowed(out);
        return false;
    }

    private void sendOptions(OutputStream out, boolean keepAlive) throws IOException {
        String hdr = "HTTP/1.1 200 OK\r\n"
                + "Server: " + SERVER_HEADER + "\r\n"
                + "DAV: 1\r\n"
                + "MS-Author-Via: DAV\r\n"
                + "Allow: " + ALLOW_METHODS + "\r\n"
                + "Accept-Ranges: bytes\r\n"
                + "Content-Length: 0\r\n"
                + "Connection: " + (keepAlive ? "keep-alive" : "close") + "\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private void handlePropfind(
            String rawTarget,
            Map<String, String> headers,
            OutputStream out,
            boolean keepAlive
    ) throws IOException {
        int depth = parseDepth(headers.get("depth"));
        if (depth == -2) {
            String errXml = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                    + "<D:error xmlns:D=\"DAV:\"><D:propfind-finite-depth/></D:error>";
            sendXmlResponse(out, 403, "Forbidden", errXml, false, keepAlive);
            return;
        }
        if (depth == -1) {
            sendSimpleText(out, 400, "Bad Request", "Invalid Depth header", false, keepAlive);
            return;
        }

        PathResolution resolved = resolveRequestPath(rawTarget);
        if (resolved.errorCode != 0) {
            sendStatusError(out, resolved.errorCode, false, keepAlive);
            return;
        }

        VirtualFileSystem vfs = vfsRef.get();
        VirtualFileSystem.ContentFilter filter = filterRef.get();
        VirtualFileSystem.Entry target = resolved.entry;
        boolean isRoot = "/".equals(target.virtualPath);

        if (!isRoot) {
            if (!target.isDirectory && !filter.matchesFile(target.displayName)) {
                sendSimpleText(out, 404, "Not Found", "Not Found", false, keepAlive);
                return;
            }
            if (target.isDirectory && !filter.isAllowAll() && !filter.hasMatchingFile(target.realFile)) {
                sendSimpleText(out, 404, "Not Found", "Not Found", false, keepAlive);
                return;
            }
        }

        StringBuilder xml = new StringBuilder(1024);
        xml.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n");
        xml.append("<D:multistatus xmlns:D=\"DAV:\">\n");
        appendPropfindResponse(xml, target, isRoot ? serverName : target.displayName);

        if (target.isDirectory && depth == 1) {
            List<VirtualFileSystem.Entry> children = vfs.listChildren(target.virtualPath);
            if (children != null) {
                children = filter.filterEntries(children, isRoot);
                for (VirtualFileSystem.Entry child : children) {
                    appendPropfindResponse(xml, child, child.displayName);
                }
            }
        }

        xml.append("</D:multistatus>\n");
        sendXmlResponse(out, 207, "Multi-Status", xml.toString(), true, keepAlive);
    }

    private void appendPropfindResponse(
            StringBuilder xml,
            VirtualFileSystem.Entry entry,
            String displayName
    ) {
        String href = DlnaHttpServer.escapeXml(encodeHref(entry.virtualPath, entry.isDirectory));
        String escapedName = DlnaHttpServer.escapeXml(displayName);
        String lastModified = formatHttpDate(entry.lastModified);

        xml.append("  <D:response>\n");
        xml.append("    <D:href>").append(href).append("</D:href>\n");
        xml.append("    <D:propstat>\n");
        xml.append("      <D:prop>\n");
        xml.append("        <D:displayname>").append(escapedName).append("</D:displayname>\n");
        if (entry.isDirectory) {
            xml.append("        <D:resourcetype><D:collection/></D:resourcetype>\n");
        } else {
            xml.append("        <D:resourcetype/>\n");
        }
        xml.append("        <D:getlastmodified>").append(lastModified).append("</D:getlastmodified>\n");
        if (!entry.isDirectory) {
            String mimeType = resolveMimeType(entry.displayName);
            String etag = buildEtag(entry.size, entry.lastModified);
            xml.append("        <D:getcontentlength>").append(entry.size).append("</D:getcontentlength>\n");
            xml.append("        <D:getcontenttype>").append(DlnaHttpServer.escapeXml(mimeType)).append("</D:getcontenttype>\n");
            xml.append("        <D:getetag>").append(DlnaHttpServer.escapeXml(etag)).append("</D:getetag>\n");
        }
        xml.append("      </D:prop>\n");
        xml.append("      <D:status>HTTP/1.1 200 OK</D:status>\n");
        xml.append("    </D:propstat>\n");
        xml.append("  </D:response>\n");
    }

    private boolean handleGetOrHead(
            String rawTarget,
            Map<String, String> headers,
            OutputStream out,
            boolean isHead,
            boolean keepAlive
    ) throws IOException {
        PathResolution resolved = resolveRequestPath(rawTarget);
        if (resolved.errorCode != 0) {
            sendStatusError(out, resolved.errorCode, isHead, keepAlive);
            return keepAlive;
        }

        VirtualFileSystem vfs = vfsRef.get();
        VirtualFileSystem.ContentFilter filter = filterRef.get();
        VirtualFileSystem.Entry entry = resolved.entry;
        boolean isRoot = "/".equals(entry.virtualPath);

        if (entry.isDirectory) {
            if (!isRoot && !filter.isAllowAll() && !filter.hasMatchingFile(entry.realFile)) {
                sendSimpleText(out, 404, "Not Found", "Not Found", isHead, keepAlive);
                return keepAlive;
            }
            serveDirectoryIndex(vfs, filter, entry, isRoot, out, isHead, keepAlive);
            return keepAlive;
        }

        if (!filter.matchesFile(entry.displayName)
                || entry.realFile == null
                || !entry.realFile.exists()
                || !entry.realFile.isFile()
                || !entry.realFile.canRead()) {
            sendSimpleText(out, 404, "Not Found", "Not Found", isHead, keepAlive);
            return keepAlive;
        }

        return serveFile(entry.realFile, entry.displayName, headers.get("range"), out, isHead, keepAlive);
    }

    private void serveDirectoryIndex(
            VirtualFileSystem vfs,
            VirtualFileSystem.ContentFilter filter,
            VirtualFileSystem.Entry dirEntry,
            boolean isRoot,
            OutputStream out,
            boolean isHead,
            boolean keepAlive
    ) throws IOException {
        List<VirtualFileSystem.Entry> children = vfs.listChildren(dirEntry.virtualPath);
        if (children == null) {
            sendSimpleText(out, 404, "Not Found", "Not Found", isHead, keepAlive);
            return;
        }
        children = filter.filterEntries(children, isRoot);

        String titlePath = isRoot ? "/" : (dirEntry.virtualPath + "/");
        String escapedTitle = DlnaHttpServer.escapeXml(titlePath);

        StringBuilder html = new StringBuilder(1024);
        html.append("<!DOCTYPE html>\n<html>\n<head>\n<meta charset=\"utf-8\">\n<title>Index of ")
                .append(escapedTitle)
                .append("</title>\n</head>\n<body>\n<h1>Index of ")
                .append(escapedTitle)
                .append("</h1>\n<ul>\n");

        if (!isRoot) {
            String parentPath = parentVirtualPath(dirEntry.virtualPath);
            String parentHref = DlnaHttpServer.escapeXml(encodeHref(parentPath, true));
            html.append("<li><a href=\"").append(parentHref).append("\">../</a></li>\n");
        }

        for (VirtualFileSystem.Entry child : children) {
            String href = DlnaHttpServer.escapeXml(encodeHref(child.virtualPath, child.isDirectory));
            String label = DlnaHttpServer.escapeXml(child.displayName + (child.isDirectory ? "/" : ""));
            html.append("<li><a href=\"").append(href).append("\">").append(label).append("</a>");
            if (!child.isDirectory) {
                html.append(" (").append(child.size).append(" bytes)");
            }
            html.append("</li>\n");
        }

        html.append("</ul>\n</body>\n</html>\n");
        byte[] bytes = html.toString().getBytes(StandardCharsets.UTF_8);

        String hdr = "HTTP/1.1 200 OK\r\n"
                + "Server: " + SERVER_HEADER + "\r\n"
                + "Content-Type: text/html; charset=utf-8\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Last-Modified: " + formatHttpDate(dirEntry.lastModified) + "\r\n"
                + "Accept-Ranges: bytes\r\n"
                + "Connection: " + (keepAlive ? "keep-alive" : "close") + "\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        if (!isHead) {
            out.write(bytes);
        }
        out.flush();
    }

    private boolean serveFile(
            File file,
            String fileName,
            String rangeHeader,
            OutputStream out,
            boolean isHead,
            boolean keepAlive
    ) throws IOException {
        long fileLength = file.length();
        long lastModified = file.lastModified();
        long start = 0L;
        long end = fileLength > 0L ? (fileLength - 1L) : 0L;
        boolean isPartial = false;

        if (rangeHeader != null && !rangeHeader.trim().isEmpty()) {
            long[] parsed = parseByteRange(rangeHeader.trim(), fileLength);
            if (parsed == null) {
                String hdr = "HTTP/1.1 416 Range Not Satisfiable\r\n"
                        + "Server: " + SERVER_HEADER + "\r\n"
                        + "Content-Range: bytes */" + fileLength + "\r\n"
                        + "Accept-Ranges: bytes\r\n"
                        + "Content-Length: 0\r\n"
                        + "Connection: " + (keepAlive ? "keep-alive" : "close") + "\r\n\r\n";
                out.write(hdr.getBytes(StandardCharsets.US_ASCII));
                out.flush();
                return keepAlive;
            }
            start = parsed[0];
            end = parsed[1];
            isPartial = true;
        }

        long contentLength = (fileLength == 0L) ? 0L : (end - start + 1L);
        String contentType = resolveMimeType(fileName);
        String etag = buildEtag(fileLength, lastModified);
        String lastModStr = formatHttpDate(lastModified);

        StringBuilder hdr = new StringBuilder(384);
        if (isPartial) {
            hdr.append("HTTP/1.1 206 Partial Content\r\n");
            hdr.append("Content-Range: bytes ").append(start).append('-').append(end)
                    .append('/').append(fileLength).append("\r\n");
        } else {
            hdr.append("HTTP/1.1 200 OK\r\n");
        }
        hdr.append("Server: ").append(SERVER_HEADER).append("\r\n");
        hdr.append("Content-Type: ").append(contentType).append("\r\n");
        hdr.append("Content-Length: ").append(contentLength).append("\r\n");
        hdr.append("Last-Modified: ").append(lastModStr).append("\r\n");
        hdr.append("ETag: ").append(etag).append("\r\n");
        hdr.append("Accept-Ranges: bytes\r\n");
        hdr.append("Connection: ").append(keepAlive ? "keep-alive" : "close").append("\r\n\r\n");

        out.write(hdr.toString().getBytes(StandardCharsets.US_ASCII));
        out.flush();

        if (isHead || contentLength <= 0L) {
            return keepAlive;
        }

        activeStreams.incrementAndGet();
        notifyActivity();
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            raf.seek(start);
            byte[] buffer = new byte[STREAM_BUFFER_SIZE];
            long remaining = contentLength;
            while (remaining > 0L && running.get()) {
                int toRead = (int) Math.min((long) buffer.length, remaining);
                int read = raf.read(buffer, 0, toRead);
                if (read == -1) {
                    // File shrank mid-stream; framing no longer matches Content-Length.
                    return false;
                }
                out.write(buffer, 0, read);
                remaining -= read;
            }
            out.flush();
            return remaining == 0L && keepAlive;
        } finally {
            activeStreams.decrementAndGet();
            notifyActivity();
        }
    }

    private void sendMethodNotAllowed(OutputStream out) throws IOException {
        byte[] body = "Method Not Allowed".getBytes(StandardCharsets.UTF_8);
        String hdr = "HTTP/1.1 405 Method Not Allowed\r\n"
                + "Server: " + SERVER_HEADER + "\r\n"
                + "Allow: " + ALLOW_METHODS + "\r\n"
                + "Content-Type: text/plain; charset=utf-8\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

    private void sendXmlResponse(
            OutputStream out,
            int statusCode,
            String reason,
            String xmlBody,
            boolean includeDavHeader,
            boolean keepAlive
    ) throws IOException {
        byte[] bytes = xmlBody.getBytes(StandardCharsets.UTF_8);
        StringBuilder hdr = new StringBuilder(256);
        hdr.append("HTTP/1.1 ").append(statusCode).append(' ').append(reason).append("\r\n");
        hdr.append("Server: ").append(SERVER_HEADER).append("\r\n");
        if (includeDavHeader) {
            hdr.append("DAV: 1\r\n");
        }
        hdr.append("Content-Type: application/xml; charset=utf-8\r\n");
        hdr.append("Content-Length: ").append(bytes.length).append("\r\n");
        hdr.append("Connection: ").append(keepAlive ? "keep-alive" : "close").append("\r\n\r\n");
        out.write(hdr.toString().getBytes(StandardCharsets.US_ASCII));
        out.write(bytes);
        out.flush();
    }

    private void sendStatusError(OutputStream out, int statusCode, boolean isHead, boolean keepAlive)
            throws IOException {
        if (statusCode == 400) {
            sendSimpleText(out, 400, "Bad Request", "Bad Request", isHead, keepAlive);
        } else if (statusCode == 403) {
            sendSimpleText(out, 403, "Forbidden", "Forbidden", isHead, keepAlive);
        } else {
            sendSimpleText(out, 404, "Not Found", "Not Found", isHead, keepAlive);
        }
    }

    private void sendSimpleText(
            OutputStream out,
            int statusCode,
            String reason,
            String body,
            boolean isHead,
            boolean keepAlive
    ) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String hdr = "HTTP/1.1 " + statusCode + " " + reason + "\r\n"
                + "Server: " + SERVER_HEADER + "\r\n"
                + "Content-Type: text/plain; charset=utf-8\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Connection: " + (keepAlive ? "keep-alive" : "close") + "\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        if (!isHead) {
            out.write(bytes);
        }
        out.flush();
    }

    private static final class PathResolution {
        final int errorCode;
        final VirtualFileSystem.Entry entry;

        PathResolution(int errorCode, VirtualFileSystem.Entry entry) {
            this.errorCode = errorCode;
            this.entry = entry;
        }
    }

    private PathResolution resolveRequestPath(String rawTarget) {
        if (rawTarget == null || rawTarget.isEmpty()) {
            return new PathResolution(400, null);
        }
        String path = stripQuery(rawTarget);
        int schemeIdx = path.indexOf("://");
        if (schemeIdx > 0 && !path.startsWith("/")) {
            int slashAfterAuthority = path.indexOf('/', schemeIdx + 3);
            path = (slashAfterAuthority >= 0) ? path.substring(slashAfterAuthority) : "/";
        }

        if (path.indexOf('\0') >= 0 || path.toLowerCase(Locale.US).contains("%00")) {
            return new PathResolution(403, null);
        }
        if (!path.startsWith("/")) {
            return new PathResolution(400, null);
        }

        String[] rawSegments = path.split("/");
        List<String> decodedSegments = new ArrayList<>(rawSegments.length);
        for (String rawSeg : rawSegments) {
            if (rawSeg.isEmpty()) {
                continue;
            }
            String decoded;
            try {
                decoded = percentDecodeUtf8Once(rawSeg);
            } catch (IllegalArgumentException e) {
                return new PathResolution(400, null);
            }
            if (decoded.indexOf('\0') >= 0 || decoded.indexOf('/') >= 0 || decoded.indexOf('\\') >= 0) {
                return new PathResolution(403, null);
            }
            if ("..".equals(decoded)) {
                return new PathResolution(403, null);
            }
            if (".".equals(decoded)) {
                continue;
            }
            decodedSegments.add(decoded);
        }

        String virtualPath;
        if (decodedSegments.isEmpty()) {
            virtualPath = "/";
        } else {
            StringBuilder sb = new StringBuilder();
            for (String seg : decodedSegments) {
                sb.append('/').append(seg);
            }
            virtualPath = sb.toString();
        }

        VirtualFileSystem vfs = vfsRef.get();
        VirtualFileSystem.Entry entry = vfs.resolve(virtualPath);
        if (entry == null) {
            return new PathResolution(404, null);
        }
        return new PathResolution(0, entry);
    }

    private static String percentDecodeUtf8Once(String rawSegment) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(rawSegment.length());
        int len = rawSegment.length();
        for (int i = 0; i < len; i++) {
            char ch = rawSegment.charAt(i);
            if (ch == '%') {
                if (i + 2 >= len) {
                    throw new IllegalArgumentException("Incomplete percent encoding");
                }
                int hi = Character.digit(rawSegment.charAt(i + 1), 16);
                int lo = Character.digit(rawSegment.charAt(i + 2), 16);
                if (hi < 0 || lo < 0) {
                    throw new IllegalArgumentException("Invalid percent encoding");
                }
                out.write((hi << 4) | lo);
                i += 2;
            } else if (ch < 0x80) {
                out.write(ch);
            } else {
                byte[] utf8 = String.valueOf(ch).getBytes(StandardCharsets.UTF_8);
                out.write(utf8, 0, utf8.length);
            }
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String encodeHref(String virtualPath, boolean isDirectory) {
        if (virtualPath == null || virtualPath.isEmpty() || "/".equals(virtualPath)) {
            return "/";
        }
        String trimmed = virtualPath.startsWith("/") ? virtualPath.substring(1) : virtualPath;
        if (trimmed.isEmpty()) {
            return "/";
        }
        String[] segments = trimmed.split("/");
        StringBuilder sb = new StringBuilder(virtualPath.length() + 16);
        for (String seg : segments) {
            if (seg.isEmpty()) {
                continue;
            }
            sb.append('/').append(percentEncodeSegment(seg));
        }
        if (sb.length() == 0) {
            return "/";
        }
        if (isDirectory) {
            sb.append('/');
        }
        return sb.toString();
    }

    private static String percentEncodeSegment(String segment) {
        byte[] bytes = segment.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            int c = b & 0xFF;
            if ((c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == '.' || c == '~') {
                sb.append((char) c);
            } else {
                sb.append('%');
                sb.append(HEX_DIGITS[(c >>> 4) & 0x0F]);
                sb.append(HEX_DIGITS[c & 0x0F]);
            }
        }
        return sb.toString();
    }

    private static String resolveMimeType(String fileName) {
        DlnaCatalog.MediaSpec spec = DlnaCatalog.classifyFile(fileName);
        if (spec != null && spec.mimeType != null && !spec.mimeType.isEmpty()) {
            return spec.mimeType;
        }
        if (fileName != null) {
            int dot = fileName.lastIndexOf('.');
            if (dot >= 0 && dot < fileName.length() - 1) {
                String ext = fileName.substring(dot + 1).toLowerCase(Locale.US);
                String extra = EXTRA_MIME_TYPES.get(ext);
                if (extra != null) {
                    return extra;
                }
                MimeTypeMap map = MimeTypeMap.getSingleton();
                if (map != null) {
                    String mime = map.getMimeTypeFromExtension(ext);
                    if (mime != null && !mime.isEmpty()) {
                        return mime;
                    }
                }
            }
        }
        return "application/octet-stream";
    }

    private static String buildEtag(long size, long lastModified) {
        return "\"" + size + "-" + lastModified + "\"";
    }

    private static String formatHttpDate(long millis) {
        SimpleDateFormat sdf = HTTP_DATE_FORMAT.get();
        if (sdf == null) {
            sdf = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
            sdf.setTimeZone(TimeZone.getTimeZone("GMT"));
        }
        return sdf.format(new Date(millis));
    }

    private static long[] parseByteRange(String rangeHeader, long fileLength) {
        if (fileLength <= 0L) {
            return null;
        }
        if (!rangeHeader.toLowerCase(Locale.US).startsWith("bytes=")) {
            return null;
        }
        String spec = rangeHeader.substring("bytes=".length()).trim();
        if (spec.isEmpty() || spec.indexOf(',') >= 0) {
            return null;
        }
        int dash = spec.indexOf('-');
        if (dash < 0) {
            return null;
        }
        String startStr = spec.substring(0, dash).trim();
        String endStr = spec.substring(dash + 1).trim();

        try {
            long start;
            long end;
            if (startStr.isEmpty()) {
                if (endStr.isEmpty()) {
                    return null;
                }
                long suffix = Long.parseLong(endStr);
                if (suffix <= 0L) {
                    return null;
                }
                start = Math.max(0L, fileLength - suffix);
                end = fileLength - 1L;
            } else {
                start = Long.parseLong(startStr);
                if (start < 0L || start >= fileLength) {
                    return null;
                }
                if (endStr.isEmpty()) {
                    end = fileLength - 1L;
                } else {
                    end = Long.parseLong(endStr);
                    if (end >= fileLength) {
                        end = fileLength - 1L;
                    }
                }
                if (end < start) {
                    return null;
                }
            }
            return new long[]{start, end};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int parseDepth(String depthHeader) {
        if (depthHeader == null || depthHeader.trim().isEmpty()) {
            return 1;
        }
        String normalized = depthHeader.trim().toLowerCase(Locale.US);
        if ("0".equals(normalized)) {
            return 0;
        }
        if ("1".equals(normalized)) {
            return 1;
        }
        if ("infinity".equals(normalized)) {
            return -2;
        }
        return -1;
    }

    private enum DrainStatus {
        OK,
        TOO_LARGE,
        INVALID,
        EOF
    }

    private static DrainStatus drainBoundedBody(
            InputStream in,
            OutputStream out,
            Map<String, String> headers,
            int maxBytes
    ) throws IOException {
        String transferEncoding = headers.get("transfer-encoding");
        if (transferEncoding != null && transferEncoding.toLowerCase(Locale.US).contains("chunked")) {
            sendContinueIfExpected(out, headers);
            return drainChunkedBody(in, maxBytes);
        }

        String clStr = headers.get("content-length");
        if (clStr == null || clStr.trim().isEmpty()) {
            return DrainStatus.OK;
        }
        long contentLength;
        try {
            contentLength = Long.parseLong(clStr.trim());
        } catch (NumberFormatException e) {
            return DrainStatus.INVALID;
        }
        if (contentLength < 0L) {
            return DrainStatus.INVALID;
        }
        if (contentLength > maxBytes) {
            return DrainStatus.TOO_LARGE;
        }
        if (contentLength == 0L) {
            return DrainStatus.OK;
        }

        sendContinueIfExpected(out, headers);
        byte[] discard = new byte[Math.min((int) contentLength, 8192)];
        long remaining = contentLength;
        while (remaining > 0L) {
            int toRead = (int) Math.min((long) discard.length, remaining);
            int read = in.read(discard, 0, toRead);
            if (read == -1) {
                return DrainStatus.EOF;
            }
            remaining -= read;
        }
        return DrainStatus.OK;
    }

    private static DrainStatus drainChunkedBody(InputStream in, int maxBytes) throws IOException {
        long total = 0L;
        byte[] discard = new byte[8192];
        while (true) {
            String sizeLine = readAsciiLine(in, 256);
            if (sizeLine == null) {
                return DrainStatus.EOF;
            }
            int semi = sizeLine.indexOf(';');
            if (semi >= 0) {
                sizeLine = sizeLine.substring(0, semi);
            }
            int chunkSize;
            try {
                chunkSize = Integer.parseInt(sizeLine.trim(), 16);
            } catch (NumberFormatException e) {
                return DrainStatus.INVALID;
            }
            if (chunkSize < 0) {
                return DrainStatus.INVALID;
            }
            if (chunkSize == 0) {
                while (true) {
                    String trailer = readAsciiLine(in, 256);
                    if (trailer == null) {
                        return DrainStatus.EOF;
                    }
                    if (trailer.isEmpty()) {
                        break;
                    }
                }
                return DrainStatus.OK;
            }
            if (total + chunkSize > maxBytes) {
                return DrainStatus.TOO_LARGE;
            }
            int remaining = chunkSize;
            while (remaining > 0) {
                int read = in.read(discard, 0, Math.min(discard.length, remaining));
                if (read == -1) {
                    return DrainStatus.EOF;
                }
                remaining -= read;
            }
            total += chunkSize;
            String crlf = readAsciiLine(in, 16);
            if (crlf == null) {
                return DrainStatus.EOF;
            }
        }
    }

    private static void sendContinueIfExpected(OutputStream out, Map<String, String> headers)
            throws IOException {
        String expect = headers.get("expect");
        if (expect != null && expect.equalsIgnoreCase("100-continue")) {
            out.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            out.flush();
        }
    }

    private static boolean shouldKeepAlive(String version, Map<String, String> headers) {
        String conn = headers.get("connection");
        String lowerConn = (conn != null) ? conn.toLowerCase(Locale.US) : "";
        if (lowerConn.contains("close")) {
            return false;
        }
        if ("HTTP/1.1".equals(version)) {
            return true;
        }
        return lowerConn.contains("keep-alive");
    }

    private static String readRequestLine(InputStream in) throws IOException {
        for (int i = 0; i < 4; i++) {
            String line = readAsciiLine(in, MAX_HEADER_BYTES);
            if (line == null) {
                return null;
            }
            if (!line.isEmpty()) {
                return line;
            }
        }
        return null;
    }

    private static String readAsciiLine(InputStream in, int maxLen) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream(128);
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                line.write(b);
                if (line.size() > maxLen) {
                    throw new IOException("Line too long");
                }
            }
        }
        if (b == -1 && line.size() == 0) {
            return null;
        }
        return line.toString(StandardCharsets.US_ASCII.name());
    }

    private static String stripQuery(String rawTarget) {
        int q = rawTarget.indexOf('?');
        return (q >= 0) ? rawTarget.substring(0, q) : rawTarget;
    }

    private static String parentVirtualPath(String normPath) {
        if (normPath == null || "/".equals(normPath)) {
            return "/";
        }
        int lastSlash = normPath.lastIndexOf('/');
        if (lastSlash <= 0) {
            return "/";
        }
        return normPath.substring(0, lastSlash);
    }

    private static void closeQuietly(ServerSocket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static void closeQuietly(Socket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }
}
