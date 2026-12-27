package com.lanmedia.server;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public final class FtpServer {
    private final int controlPort;
    private final int pasvMinPort;
    private final int pasvMaxPort;
    private final AtomicReference<VirtualFileSystem> vfsRef;
    private volatile Runnable activityCallback;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger pasvCursor = new AtomicInteger(0);
    private final Set<FtpSession> activeSessions = ConcurrentHashMap.newKeySet();

    private volatile ServerSocket controlServerSocket;
    private ExecutorService acceptExecutor;
    private ExecutorService clientExecutor;

    public FtpServer(int controlPort, int pasvMinPort, int pasvMaxPort, VirtualFileSystem vfs) {
        this(controlPort, pasvMinPort, pasvMaxPort, vfs, null);
    }

    public FtpServer(
            int controlPort,
            int pasvMinPort,
            int pasvMaxPort,
            VirtualFileSystem vfs,
            Runnable activityCallback
    ) {
        this.controlPort = controlPort;
        this.pasvMinPort = pasvMinPort;
        this.pasvMaxPort = pasvMaxPort;
        this.vfsRef = new AtomicReference<>(vfs);
        this.activityCallback = activityCallback;
    }

    public void updateVfs(VirtualFileSystem newVfs) {
        if (newVfs != null) {
            vfsRef.set(newVfs);
        }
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
                FtpSession session = new FtpSession(this, client, vfsRef.get());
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
