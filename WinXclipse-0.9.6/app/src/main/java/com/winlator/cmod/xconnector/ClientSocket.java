package com.winlator.cmod.xconnector;

import androidx.annotation.Keep;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;

public class ClientSocket {
    public final int fd;
    private final ArrayDeque<Integer> ancillaryFds = new ArrayDeque<>();

    static {
        System.loadLibrary("winlator");
    }

    public ClientSocket(int fd) {
        this.fd = fd;
    }

    public boolean hasAncillaryFds() {
        return !ancillaryFds.isEmpty();
    }

    public int getAncillaryFd() {
        return hasAncillaryFds() ? ancillaryFds.poll() : -1;
    }

    @Keep
    public void addAncillaryFd(int ancillaryFd) {
        ancillaryFds.add(ancillaryFd);
    }

    public int read(ByteBuffer data) throws IOException {
        int position = data.position();
        int bytesRead = read(fd, data, position, data.remaining());
        if (bytesRead > 0) {
            data.position(position + bytesRead);
            return bytesRead;
        }
        else if (bytesRead == 0) {
            return -1;
        }
        else throw new IOException("Failed to read data.");
    }

    public void write(ByteBuffer data) throws IOException {
        int offset = data.position();
        int length = data.remaining();
        if (length == 0) return;
        // JNI writes from the base address of its direct buffer. A short
        // write must continue at the unsent suffix, never at byte zero.
        int n = write(fd, offset == 0 ? data : data.slice(), length);
        if (n <= 0 || n > length) throw new IOException("Failed to write to client socket.");
        data.position(offset + n);
    }

    public int recvAncillaryMsg(ByteBuffer data) throws IOException {
        int position = data.position();
        int bytesRead = recvAncillaryMsg(fd, data, position, data.remaining());
        if (bytesRead > 0) {
            data.position(position + bytesRead);
            return bytesRead;
        }
        else if (bytesRead == 0) {
            return -1;
        }
        else throw new IOException("Failed to receive ancillary messages.");
    }

    public void sendAncillaryMsg(ByteBuffer data, int ancillaryFd) throws IOException {
        int offset = data.position();
        int length = data.remaining();
        if (length == 0) throw new IOException("An fd requires accompanying data.");
        int n = sendAncillaryMsg(fd, offset == 0 ? data : data.slice(), length, ancillaryFd);
        if (n <= 0 || n > length) throw new IOException("Failed to send ancillary message.");
        data.position(offset + n);
    }

    void releasePendingFds() {
        while (!ancillaryFds.isEmpty()) XConnectorEpoll.closeFd(ancillaryFds.removeFirst());
    }

    private native int read(int fd, ByteBuffer data, int offset, int length);

    private native int write(int fd, ByteBuffer data, int length);

    private native int recvAncillaryMsg(int clientFd, ByteBuffer data, int offset, int length);

    private native int sendAncillaryMsg(int clientFd, ByteBuffer data, int length, int ancillaryFd);
}
