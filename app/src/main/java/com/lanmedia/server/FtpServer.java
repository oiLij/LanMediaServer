package com.lanmedia.server;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public final class FtpServer {
    public static final class FtpFilter {
        public static final FtpFilter ALLOW_ALL = new FtpFilter(true, true, true, true);

        private static final Set<String> VIDEO_AND_SUBTITLE_EXTENSIONS = new HashSet<>(Arrays.asList(
                ".mp4", ".mkv", ".avi", ".mov", ".webm", ".m4v", ".ts", ".m2ts",
                ".flv", ".wmv", ".3gp", ".mpg", ".mpeg",
                ".srt", ".vtt", ".ass", ".ssa", ".sub", ".idx"
        ));

        private static final Set<String> MUSIC_AND_LYRICS_EXTENSIONS = new HashSet<>(Arrays.asList(
                ".mp3", ".flac", ".wav", ".aac", ".m4a", ".ogg", ".opus",
                ".wma", ".alac", ".aiff",
                ".lrc"
        ));

        private static final Set<String> PICTURE_EXTENSIONS = new HashSet<>(Arrays.asList(
                ".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".heic", ".heif", ".avif"
        ));

        public final boolean showVideos;
        public final boolean showMusic;
        public final boolean showPictures;
        public final boolean showOther;
        private final boolean allowAll;

        public FtpFilter(boolean showVideos, boolean showMusic, boolean showPictures, boolean showOther) {
            this.showVideos = showVideos;
            this.showMusic = showMusic;
            this.showPictures = showPictures;
            this.showOther = showOther;
            this.allowAll = showVideos && showMusic && showPictures && showOther;
        }

        public boolean isAllowAll() {
            return allowAll;
        }

        public boolean matchesFile(String fileName) {
            if (allowAll) {
                return true;
            }
            if (fileName == null || fileName.isEmpty() || fileName.startsWith(".")) {
                return false;
            }
            String ext = extractExtension(fileName);
            if (VIDEO_AND_SUBTITLE_EXTENSIONS.contains(ext)) {
                return showVideos;
            }
            if (MUSIC_AND_LYRICS_EXTENSIONS.contains(ext)) {
                return showMusic;
            }
            if (PICTURE_EXTENSIONS.contains(ext)) {
                return showPictures;
            }
            return showOther;
        }

        public List<VirtualFileSystem.Entry> filterEntries(
                List<VirtualFileSystem.Entry> entries,
                boolean isRootListing
        ) {
            if (allowAll || entries == null || entries.isEmpty()) {
                return entries;
            }
            List<VirtualFileSystem.Entry> filtered = new ArrayList<>(entries.size());
            for (VirtualFileSystem.Entry entry : entries) {
                if (entry.isDirectory) {
                    if (!isRootListing && entry.displayName.startsWith(".")) {
                        continue;
                    }
                    if (hasMatchingFile(entry.realFile)) {
                        filtered.add(entry);
                    }
                } else if (matchesFile(entry.displayName)) {
                    filtered.add(entry);
                }
            }
            return filtered;
        }

        public boolean hasMatchingFile(File dir) {
            if (allowAll) {
                return true;
            }
            if (dir == null || !dir.isDirectory() || !dir.canRead()) {
                return false;
            }
            Deque<File> stack = new ArrayDeque<>();
            Set<String> visited = new HashSet<>();
            stack.push(dir);
            while (!stack.isEmpty()) {
                File current = stack.pop();
                String canonical;
                try {
                    canonical = current.getCanonicalPath();
                } catch (IOException e) {
                    continue;
                }
                if (!visited.add(canonical)) {
                    continue;
                }
                File[] children = current.listFiles();
                if (children == null) {
                    continue;
                }
                for (File child : children) {
                    String name = child.getName();
                    if (name.startsWith(".")) {
                        continue;
                    }
                    if (child.isFile()) {
                        if (child.canRead() && matchesFile(name)) {
                            return true;
                        }
                    } else if (child.isDirectory() && child.canRead()) {
                        stack.push(child);
                    }
                }
            }
            return false;
        }

        private static String extractExtension(String name) {
            int dot = name.lastIndexOf('.');
            if (dot <= 0 || dot == name.length() - 1) {
                return "";
            }
            return name.substring(dot).toLowerCase(Locale.US);
        }
    }

    private final int controlPort;
    private final int pasvMinPort;
    private final int pasvMaxPort;
    private final AtomicReference<VirtualFileSystem> vfsRef;
    private final AtomicReference<FtpFilter> filterRef;
    private volatile Runnable activityCallback;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger pasvCursor = new AtomicInteger(0);
    private final Set<FtpSession> activeSessions = ConcurrentHashMap.newKeySet();

    private volatile ServerSocket controlServerSocket;
    private ExecutorService acceptExecutor;
    private ExecutorService clientExecutor;

    public FtpServer(int controlPort, int pasvMinPort, int pasvMaxPort, VirtualFileSystem vfs) {
        this(controlPort, pasvMinPort, pasvMaxPort, vfs, FtpFilter.ALLOW_ALL, null);
    }

    public FtpServer(
            int controlPort,
            int pasvMinPort,
            int pasvMaxPort,
            VirtualFileSystem vfs,
            Runnable activityCallback
    ) {
        this(controlPort, pasvMinPort, pasvMaxPort, vfs, FtpFilter.ALLOW_ALL, activityCallback);
    }

    public FtpServer(
            int controlPort,
            int pasvMinPort,
            int pasvMaxPort,
            VirtualFileSystem vfs,
            FtpFilter filter,
            Runnable activityCallback
    ) {
        this.controlPort = controlPort;
        this.pasvMinPort = pasvMinPort;
        this.pasvMaxPort = pasvMaxPort;
        this.vfsRef = new AtomicReference<>(vfs);
        this.filterRef = new AtomicReference<>(filter != null ? filter : FtpFilter.ALLOW_ALL);
        this.activityCallback = activityCallback;
    }

    public void updateVfs(VirtualFileSystem newVfs) {
        if (newVfs != null) {
            vfsRef.set(newVfs);
        }
    }

    public void updateFilter(FtpFilter newFilter) {
        filterRef.set(newFilter != null ? newFilter : FtpFilter.ALLOW_ALL);
    }

    VirtualFileSystem getVfs() {
        return vfsRef.get();
    }

    public FtpFilter getFilter() {
        return filterRef.get();
    }

    public void setActivityCallback(Runnable activityCallback) {
        this.activityCallback = activityCallback;
    }

    public int getActiveSessionCount() {
        return activeSessions.size();
    }

    public void start() throws IOException {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        try {
            ServerSocket serverSocket = new ServerSocket();
            serverSocket.setReuseAddress(true);
            serverSocket.bind(new InetSocketAddress(InetAddress.getByName("0.0.0.0"), controlPort), 32);
            this.controlServerSocket = serverSocket;

            this.acceptExecutor = Executors.newSingleThreadExecutor();
            this.clientExecutor = Executors.newCachedThreadPool();

            acceptExecutor.execute(this::acceptLoop);
        } catch (IOException e) {
            running.set(false);
            closeQuietly(controlServerSocket);
            controlServerSocket = null;
            throw e;
        }
    }

    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        closeQuietly(controlServerSocket);
        controlServerSocket = null;

        for (FtpSession session : activeSessions) {
            session.forceClose();
        }
        activeSessions.clear();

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

    ServerSocket openPassiveSocket(InetAddress bindAddress) throws IOException {
        int range = (pasvMaxPort - pasvMinPort) + 1;
        int startOffset = Math.floorMod(pasvCursor.getAndIncrement(), range);
        IOException lastError = null;

        for (int i = 0; i < range; i++) {
            int port = pasvMinPort + ((startOffset + i) % range);
            ServerSocket pasvSocket = null;
            try {
                pasvSocket = new ServerSocket();
                pasvSocket.setReuseAddress(true);
                pasvSocket.setSoTimeout(30_000);
                pasvSocket.bind(new InetSocketAddress(bindAddress, port), 1);
                return pasvSocket;
            } catch (IOException e) {
                lastError = e;
                closeQuietly(pasvSocket);
            }
        }
        throw (lastError != null) ? lastError : new IOException("No passive port available");
    }

    void onSessionClosed(FtpSession session) {
        if (activeSessions.remove(session)) {
            notifyActivity();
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
                ServerSocket server = this.controlServerSocket;
                if (server == null || server.isClosed()) {
                    break;
                }
                Socket client = server.accept();
                if (!running.get()) {
                    closeQuietly(client);
                    break;
                }
                client.setTcpNoDelay(true);
                client.setSoTimeout(300_000);
                FtpSession session = new FtpSession(this, client);
                activeSessions.add(session);
                notifyActivity();
                clientExecutor.execute(session);
            } catch (IOException e) {
                if (!running.get()) {
                    break;
                }
            }
        }
    }

    static void closeQuietly(ServerSocket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    static void closeQuietly(Socket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }
}
