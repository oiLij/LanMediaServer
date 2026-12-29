package com.lanmedia.server;

import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.io.StringReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class DlnaHttpServer {

    private static final int STREAM_BUFFER_SIZE = 64 * 1024;
    private static final int MAX_HEADER_BYTES = 32 * 1024;
    private static final int MAX_BODY_BYTES = 1024 * 1024;
    private static final int SOCKET_TIMEOUT_MS = 60_000;

    private static final String SERVER_HEADER = "Android/1.0 UPnP/1.0 LanMediaServer/1.0";
    private static final String CONTENT_FEATURES_VIDEO =
            "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000";

    private static final String CDS_SERVICE_TYPE = "urn:schemas-upnp-org:service:ContentDirectory:1";
    private static final String CMS_SERVICE_TYPE = "urn:schemas-upnp-org:service:ConnectionManager:1";

    private static final String CDS_SCPD_XML =
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                    + "<scpd xmlns=\"urn:schemas-upnp-org:service-1-0\">\n"
                    + "  <specVersion><major>1</major><minor>0</minor></specVersion>\n"
                    + "  <actionList>\n"
                    + "    <action>\n"
                    + "      <name>Browse</name>\n"
                    + "      <argumentList>\n"
                    + "        <argument><name>ObjectID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_ObjectID</relatedStateVariable></argument>\n"
                    + "        <argument><name>BrowseFlag</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_BrowseFlag</relatedStateVariable></argument>\n"
                    + "        <argument><name>Filter</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_Filter</relatedStateVariable></argument>\n"
                    + "        <argument><name>StartingIndex</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_Index</relatedStateVariable></argument>\n"
                    + "        <argument><name>RequestedCount</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_Count</relatedStateVariable></argument>\n"
                    + "        <argument><name>SortCriteria</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_SortCriteria</relatedStateVariable></argument>\n"
                    + "        <argument><name>Result</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_Result</relatedStateVariable></argument>\n"
                    + "        <argument><name>NumberReturned</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_Count</relatedStateVariable></argument>\n"
                    + "        <argument><name>TotalMatches</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_Count</relatedStateVariable></argument>\n"
                    + "        <argument><name>UpdateID</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_UpdateID</relatedStateVariable></argument>\n"
                    + "      </argumentList>\n"
                    + "    </action>\n"
                    + "    <action>\n"
                    + "      <name>GetSearchCapabilities</name>\n"
                    + "      <argumentList>\n"
                    + "        <argument><name>SearchCaps</name><direction>out</direction><relatedStateVariable>SearchCapabilities</relatedStateVariable></argument>\n"
                    + "      </argumentList>\n"
                    + "    </action>\n"
                    + "    <action>\n"
                    + "      <name>GetSortCapabilities</name>\n"
                    + "      <argumentList>\n"
                    + "        <argument><name>SortCaps</name><direction>out</direction><relatedStateVariable>SortCapabilities</relatedStateVariable></argument>\n"
                    + "      </argumentList>\n"
                    + "    </action>\n"
                    + "    <action>\n"
                    + "      <name>GetSystemUpdateID</name>\n"
                    + "      <argumentList>\n"
                    + "        <argument><name>Id</name><direction>out</direction><relatedStateVariable>SystemUpdateID</relatedStateVariable></argument>\n"
                    + "      </argumentList>\n"
                    + "    </action>\n"
                    + "  </actionList>\n"
                    + "  <serviceStateTable>\n"
                    + "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_ObjectID</name><dataType>string</dataType></stateVariable>\n"
                    + "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_Result</name><dataType>string</dataType></stateVariable>\n"
                    + "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_BrowseFlag</name><dataType>string</dataType><allowedValueList><allowedValue>BrowseMetadata</allowedValue><allowedValue>BrowseDirectChildren</allowedValue></allowedValueList></stateVariable>\n"
                    + "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_Filter</name><dataType>string</dataType></stateVariable>\n"
                    + "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_SortCriteria</name><dataType>string</dataType></stateVariable>\n"
                    + "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_Index</name><dataType>ui4</dataType></stateVariable>\n"
                    + "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_Count</name><dataType>ui4</dataType></stateVariable>\n"
                    + "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_UpdateID</name><dataType>ui4</dataType></stateVariable>\n"
                    + "    <stateVariable sendEvents=\"no\"><name>SearchCapabilities</name><dataType>string</dataType></stateVariable>\n"
                    + "    <stateVariable sendEvents=\"no\"><name>SortCapabilities</name><dataType>string</dataType></stateVariable>\n"
                    + "    <stateVariable sendEvents=\"yes\"><name>SystemUpdateID</name><dataType>ui4</dataType></stateVariable>\n"
                    + "  </serviceStateTable>\n"
                    + "</scpd>\n";

    private static final String CMS_SCPD_XML =
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                    + "<scpd xmlns=\"urn:schemas-upnp-org:service-1-0\">\n"
                    + "  <specVersion><major>1</major><minor>0</minor></specVersion>\n"
                    + "  <actionList>\n"
                    + "    <action>\n"
                    + "      <name>GetProtocolInfo</name>\n"
                    + "      <argumentList>\n"
                    + "        <argument><name>Source</name><direction>out</direction><relatedStateVariable>SourceProtocolInfo</relatedStateVariable></argument>\n"
                    + "        <argument><name>Sink</name><direction>out</direction><relatedStateVariable>SinkProtocolInfo</relatedStateVariable></argument>\n"
                    + "      </argumentList>\n"
                    + "    </action>\n"
                    + "    <action>\n"
                    + "      <name>GetCurrentConnectionIDs</name>\n"
                    + "      <argumentList>\n"
                    + "        <argument><name>ConnectionIDs</name><direction>out</direction><relatedStateVariable>CurrentConnectionIDs</relatedStateVariable></argument>\n"
                    + "      </argumentList>\n"
                    + "    </action>\n"
                    + "    <action>\n"
                    + "      <name>GetCurrentConnectionInfo</name>\n"
                    + "      <argumentList>\n"
                    + "        <argument><name>ConnectionID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_ConnectionID</relatedStateVariable></argument>\n"
                    + "        <argument><name>RcsID</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_RcsID</relatedStateVariable></argument>\n"
                    + "        <argument><name>AVTransportID</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_AVTransportID</relatedStateVariable></argument>\n"
                    + "        <argument><name>ProtocolInfo</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_ProtocolInfo</relatedStateVariable></argument>\n"
                    + "        <argument><name>PeerConnectionManager</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_ConnectionManager</relatedStateVariable></argument>\n"
                    + "        <argument><name>PeerConnectionID</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_ConnectionID</relatedStateVariable></argument>\n"
                    + "        <argument><name>Direction</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_Direction</relatedStateVariable></argument>\n"
                    + "        <argument><name>Status</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_ConnectionStatus</relatedStateVariable></argument>\n"
                    + "      </argumentList>\n"
                    + "    </action>\n"
                    + "  </actionList>\n"
                    + "  <serviceStateTable>\n"
                    + "    <stateVariable sendEvents=\"yes\"><name>SourceProtocolInfo</name><dataType>string</dataType></stateVariable>\n"
                    + "    <stateVariable sendEvents=\"yes\"><name>SinkProtocolInfo</name><dataType>string</dataType></stateVariable>\n"
                    + "    <stateVariable sendEvents=\"yes\"><name>CurrentConnectionIDs</name><dataType>string</dataType></stateVariable>\n"
                    + "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_ConnectionStatus</name><dataType>string</dataType><allowedValueList><allowedValue>OK</allowedValue><allowedValue>ContentFormatMismatch</allowedValue><allowedValue>InsufficientBandwidth</allowedValue><allowedValue>UnreliableChannel</allowedValue><allowedValue>Unknown</allowedValue></allowedValueList></stateVariable>\n"
                    + "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_ConnectionManager</name><dataType>string</dataType></stateVariable>\n"
                    + "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_Direction</name><dataType>string</dataType><allowedValueList><allowedValue>Input</allowedValue><allowedValue>Output</allowedValue></allowedValueList></stateVariable>\n"
                    + "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_ProtocolInfo</name><dataType>string</dataType></stateVariable>\n"
                    + "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_ConnectionID</name><dataType>i4</dataType></stateVariable>\n"
                    + "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_AVTransportID</name><dataType>i4</dataType></stateVariable>\n"
                    + "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_RcsID</name><dataType>i4</dataType></stateVariable>\n"
                    + "  </serviceStateTable>\n"
                    + "</scpd>\n";

    private final int port;
    private final String serverName;
    private final String udn;
    private final DlnaCatalog catalog;
    private final String sourceProtocolInfo;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger activeStreams = new AtomicInteger(0);
    private final Set<Socket> activeSockets = ConcurrentHashMap.newKeySet();
    private volatile Runnable activityCallback;

    private volatile ServerSocket serverSocket;
    private ExecutorService acceptExecutor;
    private ExecutorService clientExecutor;

    public DlnaHttpServer(
            int port,
            String serverName,
            String udn,
            VirtualFileSystem vfs,
            boolean showVideos,
            boolean showMusic,
            boolean showPictures,
            boolean showFolders
    ) {
        this(port, serverName, udn, new DlnaCatalog(vfs, showVideos, showMusic, showPictures, showFolders), null);
    }

    public DlnaHttpServer(
            int port,
            String serverName,
            String udn,
            VirtualFileSystem vfs,
            boolean showVideos,
            boolean showMusic,
            boolean showPictures,
            boolean showFolders,
            Runnable activityCallback
    ) {
        this(port, serverName, udn, new DlnaCatalog(vfs, showVideos, showMusic, showPictures, showFolders), activityCallback);
    }

    public DlnaHttpServer(int port, String serverName, String udn, DlnaCatalog catalog) {
        this(port, serverName, udn, catalog, null);
    }

    public DlnaHttpServer(
            int port,
            String serverName,
            String udn,
            DlnaCatalog catalog,
            Runnable activityCallback
    ) {
        this.port = port;
        this.serverName = (serverName == null || serverName.trim().isEmpty())
                ? ServerConfig.DEFAULT_SERVER_NAME
                : serverName.trim();
        this.udn = normalizeUdn(udn);
        this.catalog = catalog;
        this.activityCallback = activityCallback;
        this.sourceProtocolInfo = buildSourceProtocolInfo();
    }

    public void updateVfs(VirtualFileSystem newVfs) {
        catalog.updateVfs(newVfs);
    }

    public void setActivityCallback(Runnable activityCallback) {
        this.activityCallback = activityCallback;
    }

    public int getActiveStreamCount() {
        return activeStreams.get();
    }

    private void notifyActivity() {
        Runnable cb = this.activityCallback;
        if (cb != null && running.get()) {
            cb.run();
        }
    }

    public void start() throws IOException {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        try {
            ServerSocket ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(InetAddress.getByName("0.0.0.0"), port), 32);
            this.serverSocket = ss;

            this.acceptExecutor = Executors.newSingleThreadExecutor();
            this.clientExecutor = Executors.newCachedThreadPool();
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

    public boolean isRunning() {
        return running.get();
    }

    public int getPort() {
        return port;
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
                clientExecutor.execute(() -> handleClient(client));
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

            String requestLine = readAsciiLine(in, MAX_HEADER_BYTES);
            if (requestLine == null || requestLine.isEmpty()) {
                return;
            }

            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                sendSimpleText(out, 400, "Bad Request", "Bad Request", false);
                return;
            }

            String method = parts[0].trim().toUpperCase(Locale.US);
            String rawTarget = parts[1].trim();
            String path = stripQuery(rawTarget);

            Map<String, String> headers = new HashMap<>();
            int headerBytes = requestLine.length();
            while (true) {
                String line = readAsciiLine(in, MAX_HEADER_BYTES - headerBytes);
                if (line == null) {
                    return;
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
                    sendSimpleText(out, 431, "Request Header Fields Too Large", "Headers too large", false);
                    return;
                }
            }

            boolean isHead = "HEAD".equals(method);
            String baseUrl = resolveBaseUrl(headers, socket);
            notifyActivity();

            if ("GET".equals(method) || isHead) {
                handleGetOrHead(path, headers, out, isHead, baseUrl);
            } else if ("POST".equals(method)) {
                String expect = headers.get("expect");
                if (expect != null && expect.equalsIgnoreCase("100-continue")) {
                    out.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                }
                byte[] body = readRequestBody(in, headers);
                if (body == null) {
                    sendSimpleText(out, 413, "Payload Too Large", "Request body too large", false);
                    return;
                }
                handlePost(path, headers, body, out, baseUrl);
            } else {
                sendSimpleText(out, 405, "Method Not Allowed", "Method Not Allowed", isHead);
            }
        } catch (IOException ignored) {
            // Client disconnected or server stopped.
        } finally {
            activeSockets.remove(socket);
            closeQuietly(socket);
        }
    }

    private void handleGetOrHead(
            String path,
            Map<String, String> headers,
            OutputStream out,
            boolean isHead,
            String baseUrl
    ) throws IOException {
        if ("/device.xml".equals(path)) {
            sendXml(out, buildDeviceXml(), isHead);
            return;
        }
        if ("/cds.xml".equals(path)) {
            sendXml(out, CDS_SCPD_XML, isHead);
            return;
        }
        if ("/cms.xml".equals(path)) {
            sendXml(out, CMS_SCPD_XML, isHead);
            return;
        }
        if (path.startsWith("/media/")) {
            String id = extractIdSegment(path.substring("/media/".length()));
            serveMedia(id, headers, out, isHead, baseUrl);
            return;
        }
        if (path.startsWith("/sub/")) {
            String id = extractIdSegment(path.substring("/sub/".length()));
            serveSubtitle(id, headers, out, isHead);
            return;
        }
        sendSimpleText(out, 404, "Not Found", "Not Found", isHead);
    }

    private void handlePost(
            String path,
            Map<String, String> headers,
            byte[] body,
            OutputStream out,
            String baseUrl
    ) throws IOException {
        String xmlBody = new String(body, StandardCharsets.UTF_8);
        SoapRequest soap = parseSoapRequest(headers.get("soapaction"), xmlBody);

        if ("/control/cds".equals(path)) {
            handleCdsControl(soap, out, baseUrl);
            return;
        }
        if ("/control/cms".equals(path)) {
            handleCmsControl(soap, out);
            return;
        }
        sendSimpleText(out, 404, "Not Found", "Not Found", false);
    }

    private void handleCdsControl(SoapRequest soap, OutputStream out, String baseUrl) throws IOException {
        String action = soap.action;
        if ("Browse".equals(action)) {
            String objectId = soap.get("ObjectID", DlnaCatalog.ROOT_ID);
            if (objectId == null || objectId.isEmpty()) {
                objectId = DlnaCatalog.ROOT_ID;
            }
            String browseFlag = soap.get("BrowseFlag", "BrowseDirectChildren");
            int startingIndex = parseNonNegativeInt(soap.get("StartingIndex", "0"), 0);
            int requestedCount = parseNonNegativeInt(soap.get("RequestedCount", "0"), 0);

            String didl;
            int numberReturned;
            int totalMatches;

            if ("BrowseMetadata".equals(browseFlag)) {
                DlnaCatalog.CatalogItem item = catalog.resolve(objectId, serverName);
                if (item == null) {
                    sendSoapFault(out, 701, "No such object");
                    return;
                }
                StringBuilder sb = new StringBuilder(512);
                openDidl(sb);
                appendDidlItem(sb, item, baseUrl);
                closeDidl(sb);
                didl = sb.toString();
                numberReturned = 1;
                totalMatches = 1;
            } else {
                List<DlnaCatalog.CatalogItem> children = catalog.listChildren(objectId);
                if (children == null) {
                    sendSoapFault(out, 701, "No such object");
                    return;
                }
                totalMatches = children.size();
                int start = Math.min(startingIndex, totalMatches);
                int end = (requestedCount <= 0)
                        ? totalMatches
                        : (int) Math.min((long) totalMatches, (long) start + (long) requestedCount);
                numberReturned = Math.max(0, end - start);

                StringBuilder sb = new StringBuilder(256 + numberReturned * 320);
                openDidl(sb);
                for (int i = start; i < end; i++) {
                    appendDidlItem(sb, children.get(i), baseUrl);
                }
                closeDidl(sb);
                didl = sb.toString();
            }

            String responseInner = "<u:BrowseResponse xmlns:u=\"" + CDS_SERVICE_TYPE + "\">"
                    + "<Result>" + escapeXml(didl) + "</Result>"
                    + "<NumberReturned>" + numberReturned + "</NumberReturned>"
                    + "<TotalMatches>" + totalMatches + "</TotalMatches>"
                    + "<UpdateID>" + catalog.getSystemUpdateId() + "</UpdateID>"
                    + "</u:BrowseResponse>";
            sendSoapResponse(out, responseInner);
            return;
        }

        if ("GetSearchCapabilities".equals(action)) {
            sendSoapResponse(out,
                    "<u:GetSearchCapabilitiesResponse xmlns:u=\"" + CDS_SERVICE_TYPE + "\">"
                            + "<SearchCaps></SearchCaps>"
                            + "</u:GetSearchCapabilitiesResponse>");
            return;
        }

        if ("GetSortCapabilities".equals(action)) {
            sendSoapResponse(out,
                    "<u:GetSortCapabilitiesResponse xmlns:u=\"" + CDS_SERVICE_TYPE + "\">"
                            + "<SortCaps></SortCaps>"
                            + "</u:GetSortCapabilitiesResponse>");
            return;
        }

        if ("GetSystemUpdateID".equals(action)) {
            sendSoapResponse(out,
                    "<u:GetSystemUpdateIDResponse xmlns:u=\"" + CDS_SERVICE_TYPE + "\">"
                            + "<Id>" + catalog.getSystemUpdateId() + "</Id>"
                            + "</u:GetSystemUpdateIDResponse>");
            return;
        }

        sendSoapFault(out, 401, "Invalid Action");
    }

    private void handleCmsControl(SoapRequest soap, OutputStream out) throws IOException {
        String action = soap.action;
        if ("GetProtocolInfo".equals(action)) {
            sendSoapResponse(out,
                    "<u:GetProtocolInfoResponse xmlns:u=\"" + CMS_SERVICE_TYPE + "\">"
                            + "<Source>" + escapeXml(sourceProtocolInfo) + "</Source>"
                            + "<Sink></Sink>"
                            + "</u:GetProtocolInfoResponse>");
            return;
        }

        if ("GetCurrentConnectionIDs".equals(action)) {
            sendSoapResponse(out,
                    "<u:GetCurrentConnectionIDsResponse xmlns:u=\"" + CMS_SERVICE_TYPE + "\">"
                            + "<ConnectionIDs>0</ConnectionIDs>"
                            + "</u:GetCurrentConnectionIDsResponse>");
            return;
        }

        if ("GetCurrentConnectionInfo".equals(action)) {
            sendSoapResponse(out,
                    "<u:GetCurrentConnectionInfoResponse xmlns:u=\"" + CMS_SERVICE_TYPE + "\">"
                            + "<RcsID>-1</RcsID>"
                            + "<AVTransportID>-1</AVTransportID>"
                            + "<ProtocolInfo></ProtocolInfo>"
                            + "<PeerConnectionManager></PeerConnectionManager>"
                            + "<PeerConnectionID>-1</PeerConnectionID>"
                            + "<Direction>Output</Direction>"
                            + "<Status>OK</Status>"
                            + "</u:GetCurrentConnectionInfoResponse>");
            return;
        }

        sendSoapFault(out, 401, "Invalid Action");
    }

    private void serveMedia(
            String id,
            Map<String, String> headers,
            OutputStream out,
            boolean isHead,
            String baseUrl
    ) throws IOException {
        if (id == null || id.isEmpty()) {
            sendSimpleText(out, 404, "Not Found", "Not Found", isHead);
            return;
        }
        DlnaCatalog.CatalogItem item = catalog.resolve(id, serverName);
        if (item == null || item.isContainer || item.entry == null || item.entry.realFile == null) {
            sendSimpleText(out, 404, "Not Found", "Not Found", isHead);
            return;
        }
        File file = item.entry.realFile;
        if (!file.exists() || !file.isFile() || !file.canRead()) {
            sendSimpleText(out, 404, "Not Found", "Not Found", isHead);
            return;
        }

        String captionHeader = null;
        if (item.subtitle != null && "srt".equals(item.subtitle.extension)) {
            captionHeader = baseUrl + "/sub/" + item.id;
        }

        streamFileWithRange(
                file,
                item.mimeType,
                "Streaming",
                CONTENT_FEATURES_VIDEO,
                captionHeader,
                headers.get("range"),
                out,
                isHead,
                true
        );
    }

    private void serveSubtitle(
            String id,
            Map<String, String> headers,
            OutputStream out,
            boolean isHead
    ) throws IOException {
        if (id == null || id.isEmpty()) {
            sendSimpleText(out, 404, "Not Found", "Not Found", isHead);
            return;
        }
        DlnaCatalog.SubtitleInfo sub = catalog.resolveSubtitle(id);
        if (sub == null || sub.entry == null || sub.entry.realFile == null) {
            sendSimpleText(out, 404, "Not Found", "Not Found", isHead);
            return;
        }
        File file = sub.entry.realFile;
        if (!file.exists() || !file.isFile() || !file.canRead()) {
            sendSimpleText(out, 404, "Not Found", "Not Found", isHead);
            return;
        }

        streamFileWithRange(
                file,
                sub.mimeType + "; charset=utf-8",
                "Interactive",
                null,
                null,
                headers.get("range"),
                out,
                isHead,
                false
        );
    }

    private void streamFileWithRange(
            File file,
            String contentType,
            String transferMode,
            String contentFeatures,
            String captionInfoUrl,
            String rangeHeader,
            OutputStream out,
            boolean isHead,
            boolean trackStream
    ) throws IOException {
        long fileLength = file.length();
        long start = 0L;
        long end = fileLength > 0 ? (fileLength - 1) : 0L;
        boolean isPartial = false;

        if (rangeHeader != null && rangeHeader.toLowerCase(Locale.US).startsWith("bytes=")) {
            long[] parsed = parseByteRange(rangeHeader, fileLength);
            if (parsed == null) {
                String hdr = "HTTP/1.1 416 Range Not Satisfiable\r\n"
                        + "Server: " + SERVER_HEADER + "\r\n"
                        + "Content-Range: bytes */" + fileLength + "\r\n"
                        + "Content-Length: 0\r\n"
                        + "Connection: close\r\n\r\n";
                out.write(hdr.getBytes(StandardCharsets.US_ASCII));
                out.flush();
                return;
            }
            start = parsed[0];
            end = parsed[1];
            isPartial = true;
        }

        long contentLength = fileLength == 0 ? 0L : (end - start + 1);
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
        hdr.append("Accept-Ranges: bytes\r\n");
        if (transferMode != null) {
            hdr.append("transferMode.dlna.org: ").append(transferMode).append("\r\n");
        }
        if (contentFeatures != null) {
            hdr.append("contentFeatures.dlna.org: ").append(contentFeatures).append("\r\n");
        }
        if (captionInfoUrl != null) {
            hdr.append("CaptionInfo.sec: ").append(captionInfoUrl).append("\r\n");
        }
        hdr.append("Connection: close\r\n\r\n");

        out.write(hdr.toString().getBytes(StandardCharsets.US_ASCII));
        out.flush();

        if (isHead || contentLength <= 0L) {
            return;
        }

        if (trackStream) {
            activeStreams.incrementAndGet();
            notifyActivity();
        }
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            raf.seek(start);
            byte[] buffer = new byte[STREAM_BUFFER_SIZE];
            long remaining = contentLength;
            while (remaining > 0L && running.get()) {
                int toRead = (int) Math.min(buffer.length, remaining);
                int read = raf.read(buffer, 0, toRead);
                if (read == -1) {
                    break;
                }
                out.write(buffer, 0, read);
                remaining -= read;
            }
            out.flush();
        } finally {
            if (trackStream) {
                activeStreams.decrementAndGet();
                notifyActivity();
            }
        }
    }

    private long[] parseByteRange(String rangeHeader, long fileLength) {
        if (fileLength <= 0L) {
            return null;
        }
        String spec = rangeHeader.substring("bytes=".length()).trim();
        int comma = spec.indexOf(',');
        if (comma >= 0) {
            spec = spec.substring(0, comma).trim();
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
                end = fileLength - 1;
            } else {
                start = Long.parseLong(startStr);
                if (start < 0L || start >= fileLength) {
                    return null;
                }
                if (endStr.isEmpty()) {
                    end = fileLength - 1;
                } else {
                    end = Long.parseLong(endStr);
                    if (end >= fileLength) {
                        end = fileLength - 1;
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

    private String buildDeviceXml() {
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<root xmlns=\"urn:schemas-upnp-org:device-1-0\" xmlns:dlna=\"urn:schemas-dlna-org:device-1-0\">\n"
                + "  <specVersion><major>1</major><minor>0</minor></specVersion>\n"
                + "  <device>\n"
                + "    <deviceType>urn:schemas-upnp-org:device:MediaServer:1</deviceType>\n"
                + "    <friendlyName>" + escapeXml(serverName) + "</friendlyName>\n"
                + "    <manufacturer>LAN Media Server</manufacturer>\n"
                + "    <modelDescription>Android LAN Media DLNA Server</modelDescription>\n"
                + "    <modelName>LAN Media Server</modelName>\n"
                + "    <modelNumber>1.0</modelNumber>\n"
                + "    <UDN>" + escapeXml(udn) + "</UDN>\n"
                + "    <dlna:X_DLNADOC>DMS-1.50</dlna:X_DLNADOC>\n"
                + "    <serviceList>\n"
                + "      <service>\n"
                + "        <serviceType>" + CDS_SERVICE_TYPE + "</serviceType>\n"
                + "        <serviceId>urn:upnp-org:serviceId:ContentDirectory</serviceId>\n"
                + "        <SCPDURL>/cds.xml</SCPDURL>\n"
                + "        <controlURL>/control/cds</controlURL>\n"
                + "        <eventSubURL>/event/cds</eventSubURL>\n"
                + "      </service>\n"
                + "      <service>\n"
                + "        <serviceType>" + CMS_SERVICE_TYPE + "</serviceType>\n"
                + "        <serviceId>urn:upnp-org:serviceId:ConnectionManager</serviceId>\n"
                + "        <SCPDURL>/cms.xml</SCPDURL>\n"
                + "        <controlURL>/control/cms</controlURL>\n"
                + "        <eventSubURL>/event/cms</eventSubURL>\n"
                + "      </service>\n"
                + "    </serviceList>\n"
                + "  </device>\n"
                + "</root>\n";
    }

    private static void openDidl(StringBuilder sb) {
        sb.append("<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" ")
                .append("xmlns:dc=\"http://purl.org/dc/elements/1.1/\" ")
                .append("xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" ")
                .append("xmlns:sec=\"http://www.sec.co.kr/\">");
    }

    private static void closeDidl(StringBuilder sb) {
        sb.append("</DIDL-Lite>");
    }

    private static void appendDidlItem(StringBuilder sb, DlnaCatalog.CatalogItem item, String baseUrl) {
        if (item.isContainer) {
            sb.append("<container id=\"").append(escapeXml(item.id))
                    .append("\" parentID=\"").append(escapeXml(item.parentId))
                    .append("\" restricted=\"1\" searchable=\"0\">")
                    .append("<dc:title>").append(escapeXml(item.title)).append("</dc:title>")
                    .append("<upnp:class>").append(item.upnpClass).append("</upnp:class>")
                    .append("</container>");
            return;
        }

        long size = (item.entry != null) ? item.entry.size : 0L;
        String mediaUrl = baseUrl + "/media/" + item.id;
        String protocolInfo = "http-get:*:" + item.mimeType + ":" + CONTENT_FEATURES_VIDEO;

        sb.append("<item id=\"").append(escapeXml(item.id))
                .append("\" parentID=\"").append(escapeXml(item.parentId))
                .append("\" restricted=\"1\">")
                .append("<dc:title>").append(escapeXml(item.title)).append("</dc:title>")
                .append("<upnp:class>").append(item.upnpClass).append("</upnp:class>")
                .append("<res protocolInfo=\"").append(escapeXml(protocolInfo))
                .append("\" size=\"").append(size).append("\">")
                .append(escapeXml(mediaUrl)).append("</res>");

        if (item.subtitle != null) {
            String subUrl = baseUrl + "/sub/" + item.id;
            String subProtocolInfo = "http-get:*:" + item.subtitle.mimeType + ":*";
            sb.append("<res protocolInfo=\"").append(escapeXml(subProtocolInfo)).append("\">")
                    .append(escapeXml(subUrl)).append("</res>");
            sb.append("<sec:CaptionInfoEx sec:type=\"").append(escapeXml(item.subtitle.extension)).append("\">")
                    .append(escapeXml(subUrl)).append("</sec:CaptionInfoEx>");
        }

        sb.append("</item>");
    }

    private void sendXml(OutputStream out, String xml, boolean isHead) throws IOException {
        byte[] bytes = xml.getBytes(StandardCharsets.UTF_8);
        String hdr = "HTTP/1.1 200 OK\r\n"
                + "Server: " + SERVER_HEADER + "\r\n"
                + "Content-Type: text/xml; charset=\"utf-8\"\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        if (!isHead) {
            out.write(bytes);
        }
        out.flush();
    }

    private void sendSoapResponse(OutputStream out, String bodyInnerXml) throws IOException {
        String envelope = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
                + "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">"
                + "<s:Body>" + bodyInnerXml + "</s:Body>"
                + "</s:Envelope>";
        byte[] bytes = envelope.getBytes(StandardCharsets.UTF_8);
        String hdr = "HTTP/1.1 200 OK\r\n"
                + "Server: " + SERVER_HEADER + "\r\n"
                + "EXT: \r\n"
                + "Content-Type: text/xml; charset=\"utf-8\"\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        out.write(bytes);
        out.flush();
    }

    private void sendSoapFault(OutputStream out, int errorCode, String errorDesc) throws IOException {
        String envelope = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
                + "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">"
                + "<s:Body>"
                + "<s:Fault>"
                + "<faultcode>s:Client</faultcode>"
                + "<faultstring>UPnPError</faultstring>"
                + "<detail>"
                + "<UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\">"
                + "<errorCode>" + errorCode + "</errorCode>"
                + "<errorDescription>" + escapeXml(errorDesc) + "</errorDescription>"
                + "</UPnPError>"
                + "</detail>"
                + "</s:Fault>"
                + "</s:Body>"
                + "</s:Envelope>";
        byte[] bytes = envelope.getBytes(StandardCharsets.UTF_8);
        String hdr = "HTTP/1.1 500 Internal Server Error\r\n"
                + "Server: " + SERVER_HEADER + "\r\n"
                + "EXT: \r\n"
                + "Content-Type: text/xml; charset=\"utf-8\"\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        out.write(bytes);
        out.flush();
    }

    private void sendSimpleText(
            OutputStream out,
            int statusCode,
            String reason,
            String body,
            boolean isHead
    ) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String hdr = "HTTP/1.1 " + statusCode + " " + reason + "\r\n"
                + "Server: " + SERVER_HEADER + "\r\n"
                + "Content-Type: text/plain; charset=utf-8\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        if (!isHead) {
            out.write(bytes);
        }
        out.flush();
    }

    private static final class SoapRequest {
        final String action;
        final Map<String, String> args;

        SoapRequest(String action, Map<String, String> args) {
            this.action = action;
            this.args = args;
        }

        String get(String key, String defaultValue) {
            String value = args.get(key);
            return (value != null) ? value : defaultValue;
        }
    }

    private SoapRequest parseSoapRequest(String soapActionHeader, String xmlBody) {
        String action = null;
        if (soapActionHeader != null && !soapActionHeader.isEmpty()) {
            String cleaned = soapActionHeader.trim();
            if (cleaned.startsWith("\"") && cleaned.endsWith("\"") && cleaned.length() >= 2) {
                cleaned = cleaned.substring(1, cleaned.length() - 1);
            }
            int hash = cleaned.lastIndexOf('#');
            if (hash >= 0 && hash < cleaned.length() - 1) {
                action = cleaned.substring(hash + 1).trim();
            }
        }

        Map<String, String> args = new HashMap<>();
        try {
            XmlPullParser parser = Xml.newPullParser();
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
            parser.setInput(new StringReader(xmlBody));

            boolean inBody = false;
            int actionDepth = -1;
            int event = parser.getEventType();
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    String name = parser.getName();
                    int depth = parser.getDepth();
                    if ("Body".equals(name)) {
                        inBody = true;
                    } else if (inBody && actionDepth == -1) {
                        actionDepth = depth;
                        if (action == null || action.isEmpty()) {
                            action = name;
                        }
                    } else if (inBody && depth == actionDepth + 1) {
                        String text = parser.nextText();
                        args.put(name, text != null ? text.trim() : "");
                    }
                } else if (event == XmlPullParser.END_TAG) {
                    String name = parser.getName();
                    if ("Body".equals(name)) {
                        inBody = false;
                        actionDepth = -1;
                    }
                }
                event = parser.next();
            }
        } catch (Exception ignored) {
            return new SoapRequest(action == null ? "" : action, Collections.emptyMap());
        }
        return new SoapRequest(action == null ? "" : action, args);
    }

    private String resolveBaseUrl(Map<String, String> headers, Socket socket) {
        String host = headers.get("host");
        if (host != null) {
            host = host.trim();
            if (!host.isEmpty()) {
                return "http://" + host;
            }
        }
        InetAddress localAddr = socket.getLocalAddress();
        String ip = (localAddr != null) ? localAddr.getHostAddress() : "127.0.0.1";
        if (ip != null && ip.startsWith("::ffff:")) {
            ip = ip.substring("::ffff:".length());
        }
        return "http://" + ip + ":" + port;
    }

    private static byte[] readRequestBody(InputStream in, Map<String, String> headers) throws IOException {
        String transferEncoding = headers.get("transfer-encoding");
        if (transferEncoding != null && transferEncoding.toLowerCase(Locale.US).contains("chunked")) {
            return readChunkedBody(in);
        }

        String clStr = headers.get("content-length");
        if (clStr == null || clStr.trim().isEmpty()) {
            return new byte[0];
        }
        int contentLength;
        try {
            contentLength = Integer.parseInt(clStr.trim());
        } catch (NumberFormatException e) {
            return new byte[0];
        }
        if (contentLength <= 0) {
            return new byte[0];
        }
        if (contentLength > MAX_BODY_BYTES) {
            return null;
        }
        byte[] data = new byte[contentLength];
        int offset = 0;
        while (offset < contentLength) {
            int read = in.read(data, offset, contentLength - offset);
            if (read == -1) {
                break;
            }
            offset += read;
        }
        if (offset == contentLength) {
            return data;
        }
        byte[] trimmed = new byte[offset];
        System.arraycopy(data, 0, trimmed, 0, offset);
        return trimmed;
    }

    private static byte[] readChunkedBody(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (true) {
            String sizeLine = readAsciiLine(in, 256);
            if (sizeLine == null) {
                break;
            }
            int semi = sizeLine.indexOf(';');
            if (semi >= 0) {
                sizeLine = sizeLine.substring(0, semi);
            }
            int chunkSize;
            try {
                chunkSize = Integer.parseInt(sizeLine.trim(), 16);
            } catch (NumberFormatException e) {
                break;
            }
            if (chunkSize <= 0) {
                // Consume trailing CRLF/headers
                while (true) {
                    String trailer = readAsciiLine(in, 256);
                    if (trailer == null || trailer.isEmpty()) {
                        break;
                    }
                }
                break;
            }
            if (out.size() + chunkSize > MAX_BODY_BYTES) {
                return null;
            }
            byte[] buf = new byte[Math.min(chunkSize, 8192)];
            int remaining = chunkSize;
            while (remaining > 0) {
                int read = in.read(buf, 0, Math.min(buf.length, remaining));
                if (read == -1) {
                    break;
                }
                out.write(buf, 0, read);
                remaining -= read;
            }
            // Consume CRLF after chunk data
            readAsciiLine(in, 16);
        }
        return out.toByteArray();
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
        if (q >= 0) {
            return rawTarget.substring(0, q);
        }
        return rawTarget;
    }

    private static String extractIdSegment(String rest) {
        int slash = rest.indexOf('/');
        return (slash >= 0) ? rest.substring(0, slash) : rest;
    }

    private static int parseNonNegativeInt(String value, int fallback) {
        try {
            long parsed = Long.parseLong(value.trim());
            if (parsed <= 0L) {
                return 0;
            }
            return (parsed > Integer.MAX_VALUE) ? Integer.MAX_VALUE : (int) parsed;
        } catch (Exception e) {
            return fallback;
        }
    }

    private static String normalizeUdn(String udn) {
        if (udn == null || udn.trim().isEmpty()) {
            return "uuid:00000000-0000-0000-0000-000000000000";
        }
        String trimmed = udn.trim();
        return trimmed.startsWith("uuid:") ? trimmed : ("uuid:" + trimmed);
    }

    private static String buildSourceProtocolInfo() {
        List<String> mimes = DlnaCatalog.getSupportedMimeTypes();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < mimes.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append("http-get:*:").append(mimes.get(i)).append(":*");
        }
        return sb.toString();
    }

    static String escapeXml(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(input.length() + 16);
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            switch (c) {
                case '&':
                    sb.append("&amp;");
                    break;
                case '<':
                    sb.append("&lt;");
                    break;
                case '>':
                    sb.append("&gt;");
                    break;
                case '"':
                    sb.append("&quot;");
                    break;
                case '\'':
                    sb.append("&apos;");
                    break;
                default:
                    sb.append(c);
                    break;
            }
        }
        return sb.toString();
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
