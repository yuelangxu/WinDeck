package com.winlator.cmod.xconnector;

import android.util.SparseArray;

import androidx.annotation.Keep;

import java.io.IOException;
import java.nio.ByteBuffer;

public class XConnectorEpoll implements Runnable {
    private final ConnectionHandler connectionHandler;
    private final RequestHandler requestHandler;
    private final int epollFd;
    private final int serverFd;
    private final int shutdownFd;
    private Thread epollThread;
    private volatile boolean running;
    private boolean multithreadedClients = false;
    private boolean canReceiveAncillaryMessages = false;
    private int initialInputBufferCapacity = 4096;
    private int initialOutputBufferCapacity = 4096;
    private final SparseArray<Client> connectedClients = new SparseArray<>();

    static {
        System.loadLibrary("winlator");
    }

    public XConnectorEpoll(UnixSocketConfig socketConfig, ConnectionHandler connectionHandler, RequestHandler requestHandler) {
        this.connectionHandler = connectionHandler;
        this.requestHandler = requestHandler;

        serverFd = createAFUnixSocket(socketConfig.path);
        if (serverFd < 0) {
            throw new RuntimeException("Failed to create an AF_UNIX socket.");
        }

        epollFd = createEpollFd();
        if (epollFd < 0) {
            closeFd(serverFd);
            throw new RuntimeException("Failed to create epoll fd.");
        }

        if (!addFdToEpoll(epollFd, serverFd)) {
            closeFd(serverFd);
            closeFd(epollFd);
            throw new RuntimeException("Failed to add server fd to epoll.");
        }

        shutdownFd = createEventFd();
        if (shutdownFd < 0 || !addFdToEpoll(epollFd, shutdownFd)) {
            closeFd(serverFd);
            if (shutdownFd >= 0) closeFd(shutdownFd);
            closeFd(epollFd);
            throw new RuntimeException("Failed to add shutdown fd to epoll.");
        }

        epollThread = new Thread(this);
    }

    public synchronized void start() {
        if (running || epollThread == null) return;
        running = true;
        epollThread.start();
    }

    public synchronized void stop() {
        if (!running || epollThread == null) return;
        running = false;
        requestShutdown();

        awaitExit(epollThread);
        epollThread = null;
    }

    private static void awaitExit(Thread worker) {
        if (worker == null || worker == Thread.currentThread()) return;
        boolean interrupted = false;
        while (worker.isAlive()) {
            try { worker.join(); }
            catch (InterruptedException e) { interrupted = true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    @Override
    public void run() {
        try {
            while (running && doEpollIndefinitely(epollFd, serverFd, !multithreadedClients)) {}
        } finally {
            running = false;
            shutdown();
        }
    }

    @Keep
    private void handleNewConnection(int fd) {
        if (!running) {
            closeFd(fd);
            return;
        }
        final Client client = new Client(this, new ClientSocket(fd));
        client.connected = true;
        if (multithreadedClients) {
            client.shutdownFd = createEventFd();
            if (client.shutdownFd < 0) {
                closeFd(fd);
                return;
            }
            client.pollThread = new Thread(() -> {
                boolean opened = false;
                try {
                    connectionHandler.handleNewConnection(client);
                    opened = true;
                    while (client.connected && running && waitForSocketRead(fd, client.shutdownFd)) {}
                } finally {
                    finishClient(client, opened);
                }
            });
        }
        // A new worker may read or disconnect immediately. Publish the
        // identity before it can run and let it own final cleanup.
        synchronized (connectedClients) {
            connectedClients.put(fd, client);
            if (client.pollThread != null) client.pollThread.start();
        }
        if (client.pollThread == null) {
            try { connectionHandler.handleNewConnection(client); }
            catch (RuntimeException | Error failure) {
                finishClient(client, false);
                throw failure;
            }
        }
    }

    @Keep
    private void handleExistingConnection(int fd) {
        Client client = getClient(fd);
        if (client == null || !running || !client.connected) return;

        XInputStream inputStream = client.getInputStream();
        try {
            if (inputStream != null) {
                if (inputStream.readMoreData(canReceiveAncillaryMessages) > 0) {
                    int activePosition = 0;
                    while (running && client.connected && requestHandler.handleRequest(client)) activePosition = inputStream.getActivePosition();
                    inputStream.setActivePosition(activePosition);
                }
                else killConnection(client);
            }
            else requestHandler.handleRequest(client);
        }
        catch (IOException e) {
            killConnection(client);
        }
    }

    public SparseArray<Client> getConnectedClients() {
        synchronized (connectedClients) { return connectedClients.clone(); }
    }

    public Client getClient(int fd) {
        synchronized (connectedClients) { return connectedClients.get(fd); }
    }

    public void killConnection(Client client) {
        if (client == null) return;
        if (client.pollThread == null) {
            finishClient(client, true);
            return;
        }
        synchronized (connectedClients) {
            if (connectedClients.get(client.clientSocket.fd) != client) return;
            if (client.connected) {
                client.connected = false;
                if (client.pollThread != Thread.currentThread()) client.requestShutdown();
            }
        }
        // No table lock across a callback or join. The listener may already
        // be handling EOF and racing shutdown on another thread.
        awaitExit(client.pollThread);
    }

    private void finishClient(Client client, boolean opened) {
        int fd = client.clientSocket.fd;
        synchronized (connectedClients) {
            if (client.closing || connectedClients.get(fd) != client) return;
            client.closing = true;
            client.connected = false;
        }
        try {
            if (opened) connectionHandler.handleConnectionShutdown(client);
        } finally {
            client.clientSocket.releasePendingFds();
            synchronized (connectedClients) {
                if (client.pollThread != null) closeFd(client.shutdownFd);
                else removeFdFromEpoll(epollFd, fd);
                connectedClients.remove(fd);
                closeFd(fd);
            }
        }
    }

    private void shutdown() {
        SparseArray<Client> snapshot = getConnectedClients();
        for (int i = snapshot.size() - 1; i >= 0; i--) killConnection(snapshot.valueAt(i));

        removeFdFromEpoll(epollFd, serverFd);
        removeFdFromEpoll(epollFd, shutdownFd);
        closeFd(serverFd);
        closeFd(shutdownFd);
        closeFd(epollFd);
    }

    public int getInitialInputBufferCapacity() {
        return initialInputBufferCapacity;
    }

    public void setInitialInputBufferCapacity(int initialInputBufferCapacity) {
        this.initialInputBufferCapacity = initialInputBufferCapacity;
    }

    public int getInitialOutputBufferCapacity() {
        return initialOutputBufferCapacity;
    }

    public void setInitialOutputBufferCapacity(int initialOutputBufferCapacity) {
        this.initialOutputBufferCapacity = initialOutputBufferCapacity;
    }

    public boolean isMultithreadedClients() {
        return multithreadedClients;
    }

    public void setMultithreadedClients(boolean multithreadedClients) {
        this.multithreadedClients = multithreadedClients;
    }

    public boolean isCanReceiveAncillaryMessages() {
        return canReceiveAncillaryMessages;
    }

    public void setCanReceiveAncillaryMessages(boolean canReceiveAncillaryMessages) {
        this.canReceiveAncillaryMessages = canReceiveAncillaryMessages;
    }

    private void requestShutdown() {
        try {
            ByteBuffer data = ByteBuffer.allocateDirect(8);
            data.asLongBuffer().put(1);
            (new ClientSocket(shutdownFd)).write(data);
        }
        catch (IOException e) {}
    }

    public static native void closeFd(int fd);

    private native int createEpollFd();

    private native int createEventFd();

    private native boolean doEpollIndefinitely(int epollFd, int serverFd, boolean addClientToEpoll);

    private native boolean addFdToEpoll(int epollFd, int fd);

    private native void removeFdFromEpoll(int epollFd, int fd);

    private native boolean waitForSocketRead(int clientFd, int shutdownFd);

    private native int createAFUnixSocket(String path);
}