package com.lanmedia.server;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.RandomAccessFile;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicBoolean;

final class FtpSession implements Runnable {

    private static final int IO_BUFFER_SIZE = 64 * 1024;

    private final FtpServer server;
    private final Socket controlSocket;
    private final AtomicBoolean closed = new AtomicBoolean(false);

    private InputStream rawControlIn;
    private BufferedReader reader;
    private BufferedWriter writer;

    private volatile ServerSocket pasvServerSocket;
    private volatile Socket activeDataSocket;

    private boolean authenticated = false;
    private String cwd = "/";
    private long restOffset = 0L;

    FtpSession(FtpServer server, Socket controlSocket) {
        this.server = server;
        this.controlSocket = controlSocket;
    }

    @Override
    public void run() {
        try {
            rawControlIn = controlSocket.getInputStream();
            reader = new BufferedReader(new InputStreamReader(rawControlIn, StandardCharsets.UTF_8));
            writer = new BufferedWriter(new OutputStreamWriter(controlSocket.getOutputStream(), StandardCharsets.UTF_8));

            send("220 LAN Media Server FTP ready (read-only)");

            String line;
            while (!closed.get() && (line = reader.readLine()) != null) {
                line = stripTelnetPrefix(line).trim();
                if (line.isEmpty()) {
                    continue;
                }
                int space = line.indexOf(' ');
                String cmd = (space == -1 ? line : line.substring(0, space)).toUpperCase(Locale.US);
                String arg = (space == -1) ? "" : line.substring(space + 1).trim();

                if (!handleCommand(cmd, arg)) {
                    break;
                }
            }
        } catch (IOException ignored) {
            // Client disconnected or server stopped
        } finally {
            forceClose();
            server.onSessionClosed(this);
        }
    }

    void forceClose() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        closeDataChannel();
        FtpServer.closeQuietly(controlSocket);
    }

    private boolean handleCommand(String cmd, String arg) throws IOException {
        switch (cmd) {
            case "USER":
                authenticated = false;
                send("331 Anonymous login ok, send password (or empty)");
                return true;

            case "PASS":
                authenticated = true;
                send("230 Login successful (read-only)");
                return true;

            case "SYST":
                send("215 UNIX Type: L8");
                return true;

            case "FEAT":
                sendRaw("211-Features:\r\n"
                        + " UTF8\r\n"
                        + " SIZE\r\n"
                        + " MDTM\r\n"
                        + " REST STREAM\r\n"
                        + " MLST type*;size*;modify*;perm*;\r\n"
                        + " MLSD\r\n"
                        + " PASV\r\n"
                        + "211 End\r\n");
                return true;

            case "OPTS":
                if (arg.toUpperCase(Locale.US).startsWith("UTF8")) {
                    send("200 UTF8 mode enabled");
                } else {
                    send("501 Unsupported OPTS argument");
                }
                return true;

            case "NOOP":
                send("200 OK");
                return true;

            case "QUIT":
                send("221 Goodbye");
                return false;

            case "ABOR":
                closeDataChannel();
                send("226 ABOR command successful");
                return true;

            default:
                break;
        }

        if (!authenticated) {
            send("530 Please login with USER and PASS");
            return true;
        }

        switch (cmd) {
            case "TYPE":
                if (arg.equalsIgnoreCase("I") || arg.equalsIgnoreCase("A") || arg.equalsIgnoreCase("A N")) {
                    send("200 Type set to " + arg.toUpperCase(Locale.US));
                } else {
                    send("504 Unsupported TYPE");
                }
                return true;

            case "PWD":
            case "XPWD":
                send("257 \"" + escapeQuotes(cwd) + "\" is current directory");
                return true;

            case "CWD":
                handleCwd(arg);
                return true;

            case "CDUP":
            case "XCUP":
                handleCwd("..");
                return true;

            case "PASV":
                handlePasv();
                return true;

            case "EPSV":
                send("502 EPSV not implemented, use PASV");
                return true;

            case "REST":
                handleRest(arg);
                return true;

            case "SIZE":
                handleSize(arg);
                return true;

            case "MDTM":
                handleMdtm(arg);
                return true;

            case "MLST":
                handleMlst(arg);
                return true;

            case "LIST":
                handleDirectoryTransfer(arg, ListingMode.UNIX_LIST);
                return true;

            case "MLSD":
                handleDirectoryTransfer(arg, ListingMode.MLSD);
                return true;

            case "NLST":
                handleDirectoryTransfer(arg, ListingMode.NLST);
                return true;

            case "RETR":
                handleRetr(arg);
                return true;

            case "DELE":
            case "STOR":
            case "APPE":
            case "MKD":
            case "RMD":
            case "RNFR":
            case "RNTO":
                send("550 Read-only server");
                return true;

            default:
                send("502 Command not implemented: " + cmd);
                return true;
        }
    }

    private void handleCwd(String arg) throws IOException {
        VirtualFileSystem vfs = server.getVfs();
        String targetPath = vfs.normalizePath(cwd, arg);
        VirtualFileSystem.Entry entry = vfs.resolve(targetPath);
        if (entry != null && entry.isDirectory) {
            cwd = entry.virtualPath;
            send("250 Directory changed to \"" + escapeQuotes(cwd) + "\"");
        } else {
            send("550 Failed to change directory");
        }
    }

    private void handlePasv() throws IOException {
        closeDataChannel();
        InetAddress localAddr = controlSocket.getLocalAddress();
        if (!(localAddr instanceof Inet4Address)) {
            send("425 Passive mode requires IPv4 control connection");
            return;
        }
        try {
            ServerSocket pasv = server.openPassiveSocket(localAddr);
            pasvServerSocket = pasv;
            byte[] ip = localAddr.getAddress();
            int port = pasv.getLocalPort();
            String reply = String.format(
                    Locale.US,
                    "227 Entering Passive Mode (%d,%d,%d,%d,%d,%d)",
                    ip[0] & 0xFF, ip[1] & 0xFF, ip[2] & 0xFF, ip[3] & 0xFF,
                    (port >> 8) & 0xFF, port & 0xFF
            );
            send(reply);
        } catch (IOException e) {
            send("425 Can't open passive connection");
        }
    }

    private void handleRest(String arg) throws IOException {
        try {
            long offset = Long.parseLong(arg);
            if (offset < 0) {
                send("501 Invalid REST offset");
                return;
            }
            restOffset = offset;
            send("350 Restarting at " + offset);
        } catch (NumberFormatException e) {
            send("501 Invalid REST offset");
        }
    }

    private void handleSize(String arg) throws IOException {
        VirtualFileSystem vfs = server.getVfs();
        FtpServer.FtpFilter filter = server.getFilter();
        String targetPath = vfs.normalizePath(cwd, arg);
        VirtualFileSystem.Entry entry = vfs.resolve(targetPath);
        if (entry == null || entry.isDirectory) {
            send("550 File not found or is a directory");
            return;
        }
        if (!filter.matchesFile(entry.displayName)) {
            send("550 File not found");
            return;
        }
        send("213 " + entry.size);
    }

    private void handleMdtm(String arg) throws IOException {
        VirtualFileSystem vfs = server.getVfs();
        FtpServer.FtpFilter filter = server.getFilter();
        String targetPath = vfs.normalizePath(cwd, arg);
        VirtualFileSystem.Entry entry = vfs.resolve(targetPath);
        if (entry == null || (!entry.isDirectory && !filter.matchesFile(entry.displayName))) {
            send("550 File not found");
            return;
        }
        send("213 " + formatUtcTimestamp(entry.lastModified));
    }

    private void handleMlst(String arg) throws IOException {
        VirtualFileSystem vfs = server.getVfs();
        FtpServer.FtpFilter filter = server.getFilter();
        String targetPath = vfs.normalizePath(cwd, arg);
        VirtualFileSystem.Entry entry = vfs.resolve(targetPath);
        if (entry == null) {
            send("550 Path not found");
            return;
        }
        if (!entry.isDirectory && !filter.matchesFile(entry.displayName)) {
            send("550 File not found");
            return;
        }
        String factLine = formatMlsxEntry(entry, entry.virtualPath);
        sendRaw("250-Listing " + entry.virtualPath + "\r\n " + factLine + "\r\n250 End\r\n");
    }

    private enum ListingMode {
        UNIX_LIST,
        MLSD,
        NLST
    }

    private void handleDirectoryTransfer(String rawArg, ListingMode mode) throws IOException {
        VirtualFileSystem vfs = server.getVfs();
        FtpServer.FtpFilter filter = server.getFilter();
        String cleanArg = stripListFlags(rawArg);
        String targetPath = vfs.normalizePath(cwd, cleanArg);
        VirtualFileSystem.Entry target = vfs.resolve(targetPath);
        if (target == null) {
            closeDataChannel();
            send("550 Path not found");
            return;
        }

        List<VirtualFileSystem.Entry> entries;
        if (target.isDirectory) {
            entries = vfs.listChildren(target.virtualPath);
            if (entries == null) {
                closeDataChannel();
                send("550 Failed to list directory");
                return;
            }
            entries = filter.filterEntries(entries, "/".equals(target.virtualPath));
        } else {
            if (!filter.matchesFile(target.displayName)) {
                closeDataChannel();
                send("550 File not found");
                return;
            }
            entries = java.util.Collections.singletonList(target);
        }

        Socket dataSocket = acceptDataConnection();
        if (dataSocket == null) {
            send("425 Use PASV first");
            return;
        }

        send("150 Opening data connection for directory listing");
        try (OutputStream out = dataSocket.getOutputStream()) {
            StringBuilder payload = new StringBuilder();
            for (VirtualFileSystem.Entry item : entries) {
                if (mode == ListingMode.UNIX_LIST) {
                    payload.append(formatUnixListLine(item)).append("\r\n");
                } else if (mode == ListingMode.MLSD) {
                    payload.append(formatMlsxEntry(item, item.displayName)).append("\r\n");
                } else {
                    payload.append(item.displayName).append("\r\n");
                }
            }
            out.write(payload.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();
            send("226 Transfer complete");
        } catch (IOException e) {
            if (!closed.get()) {
                send("426 Connection closed; transfer aborted");
            }
        } finally {
            closeDataChannel();
        }
    }

    private void handleRetr(String arg) throws IOException {
        long startOffset = restOffset;
        restOffset = 0L;

        VirtualFileSystem vfs = server.getVfs();
        FtpServer.FtpFilter filter = server.getFilter();
        String targetPath = vfs.normalizePath(cwd, arg);
        VirtualFileSystem.Entry entry = vfs.resolve(targetPath);
        if (entry == null || entry.isDirectory || entry.realFile == null
                || !filter.matchesFile(entry.displayName)) {
            closeDataChannel();
            send("550 File not found");
            return;
        }

        Socket dataSocket = acceptDataConnection();
        if (dataSocket == null) {
            send("425 Use PASV first");
            return;
        }

        send("150 Opening binary data connection for " + entry.displayName + " (" + entry.size + " bytes)");
        boolean abortedByClient = false;

        try (RandomAccessFile raf = new RandomAccessFile(entry.realFile, "r");
             OutputStream out = dataSocket.getOutputStream()) {
            if (startOffset > 0 && startOffset <= raf.length()) {
                raf.seek(startOffset);
            }
            byte[] buffer = new byte[IO_BUFFER_SIZE];
            int read;
            while (!closed.get() && (read = raf.read(buffer)) != -1) {
                if (checkForPendingAbort()) {
                    abortedByClient = true;
                    break;
                }
                out.write(buffer, 0, read);
            }
            out.flush();
        } catch (IOException e) {
            if (!closed.get()) {
                closeDataChannel();
                send("426 Connection closed; transfer aborted");
                return;
            }
            return;
        } finally {
            closeDataChannel();
        }

        if (closed.get()) {
            return;
        }
        if (abortedByClient) {
            send("426 Connection closed; transfer aborted");
            send("226 ABOR command successful");
        } else {
            send("226 Transfer complete");
        }
    }

    private boolean checkForPendingAbort() {
        try {
            if (rawControlIn != null && rawControlIn.available() > 0 && reader.ready()) {
                String pending = reader.readLine();
                if (pending != null && stripTelnetPrefix(pending).trim().toUpperCase(Locale.US).startsWith("ABOR")) {
                    return true;
                }
            }
        } catch (IOException ignored) {
            return false;
        }
        return false;
    }

    private Socket acceptDataConnection() {
        ServerSocket pasv = pasvServerSocket;
        if (pasv == null || pasv.isClosed()) {
            return null;
        }
        try {
            Socket data = pasv.accept();
            data.setSoTimeout(60_000);
            activeDataSocket = data;
            return data;
        } catch (IOException e) {
            closeDataChannel();
            return null;
        } finally {
            FtpServer.closeQuietly(pasv);
            pasvServerSocket = null;
        }
    }

    private void closeDataChannel() {
        FtpServer.closeQuietly(activeDataSocket);
        activeDataSocket = null;
        FtpServer.closeQuietly(pasvServerSocket);
        pasvServerSocket = null;
    }

    private void send(String line) throws IOException {
        sendRaw(line + "\r\n");
    }

    private void sendRaw(String raw) throws IOException {
        writer.write(raw);
        writer.flush();
    }

    private static String stripListFlags(String arg) {
        if (arg == null || arg.isEmpty()) {
            return "";
        }
        String trimmed = arg.trim();
        while (trimmed.startsWith("-")) {
            int space = trimmed.indexOf(' ');
            if (space == -1) {
                return "";
            }
            trimmed = trimmed.substring(space + 1).trim();
        }
        return trimmed;
    }

    private static String formatUnixListLine(VirtualFileSystem.Entry entry) {
        String perms = entry.isDirectory ? "dr-xr-xr-x" : "-r--r--r--";
        SimpleDateFormat sdf = new SimpleDateFormat("MMM dd HH:mm", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
        String dateStr = sdf.format(new Date(entry.lastModified));
        return String.format(
                Locale.US,
                "%s 1 ftp ftp %12d %s %s",
                perms,
                entry.size,
                dateStr,
                entry.displayName
        );
    }

    private static String formatMlsxEntry(VirtualFileSystem.Entry entry, String name) {
        String modify = formatUtcTimestamp(entry.lastModified);
        if (entry.isDirectory) {
            return "type=dir;modify=" + modify + ";perm=el; " + name;
        }
        return "type=file;size=" + entry.size + ";modify=" + modify + ";perm=r; " + name;
    }

    private static String formatUtcTimestamp(long millis) {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyyMMddHHmmss", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
        return sdf.format(new Date(millis));
    }

    private static String escapeQuotes(String value) {
        return value.replace("\"", "\"\"");
    }

    private static String stripTelnetPrefix(String s) {
        int i = 0;
        while (i < s.length() && s.charAt(i) >= 0xF0) {
            i++;
        }
        return (i == 0) ? s : s.substring(i);
    }
}
