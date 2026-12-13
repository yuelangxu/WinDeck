#include <jni.h>
#include <sys/epoll.h>
#include <sys/poll.h>
#include <sys/socket.h>
#include <sys/types.h>
#include <sys/eventfd.h>
#include <sys/un.h>
#include <unistd.h>
#include <string.h>
#include <errno.h>
#include <stdatomic.h>
#include <android/log.h>

#define MAX_EVENTS 10
#define MAX_FDS 32

/* Preserve this public symbol for ABI compatibility. Never use it for I/O.
 * Each listener needs its own batch even while a callback is running. */
struct epoll_event events[MAX_EVENTS];

static _Atomic(jmethodID) g_handleNewConnection;
static _Atomic(jmethodID) g_handleExistingConnection;
static _Atomic(jmethodID) g_addAncillaryFd;

static jmethodID resolveID(JNIEnv *env, jobject obj, _Atomic(jmethodID) *slot, const char *name) {
    jmethodID id = atomic_load_explicit(slot, memory_order_acquire);
    if (id) return id;
    jclass cls = (*env)->GetObjectClass(env, obj);
    if (!cls) return NULL;
    id = (*env)->GetMethodID(env, cls, name, "(I)V");
    (*env)->DeleteLocalRef(env, cls);
    if (id) atomic_store_explicit(slot, id, memory_order_release);
    return id;
}

/* Resuming a suspended app may interrupt a wait. The stop event is a
 * separate fd, so retry EINTR only. Do not retry an invalid/closed epoll. */
static int waitReady(int epollFd, struct epoll_event *ready, int limit) {
    int n = epoll_wait(epollFd, ready, limit, -1);
    if (n == -1 && errno == EINTR) {
        static atomic_uint reported;
        if (atomic_fetch_add_explicit(&reported, 1, memory_order_relaxed) < 2)
            __android_log_print(ANDROID_LOG_DEBUG, "DeskIO", "Interrupted wait, keeping listener");
        n = TEMP_FAILURE_RETRY(epoll_wait(epollFd, ready, limit, -1));
    }
    return n;
}

JNIEXPORT jint JNICALL
Java_com_winlator_cmod_xconnector_XConnectorEpoll_createAFUnixSocket(JNIEnv *env, jobject obj,
                                                                jstring path) {
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC | SOCK_NONBLOCK, 0);
    if (fd < 0) return -1;

    struct sockaddr_un serverAddr;
    memset(&serverAddr, 0, sizeof(serverAddr));
    serverAddr.sun_family = AF_LOCAL;

    const char *pathPtr = (*env)->GetStringUTFChars(env, path, 0);

    if (!pathPtr) goto error;
    size_t size = strlen(pathPtr);
    if (!size || size >= sizeof(serverAddr.sun_path)) {
        (*env)->ReleaseStringUTFChars(env, path, pathPtr);
        goto error;
    }
    memcpy(serverAddr.sun_path, pathPtr, size + 1);
    const socklen_t addrLength = sizeof(sa_family_t) + size;
    (*env)->ReleaseStringUTFChars(env, path, pathPtr);

    unlink(serverAddr.sun_path);
    if (bind(fd, (struct sockaddr*) &serverAddr, addrLength) < 0) goto error;
    if (listen(fd, MAX_EVENTS) < 0) goto error;

    return fd;
    error:
    close(fd);
    return -1;
}

JNIEXPORT jint JNICALL
Java_com_winlator_cmod_xconnector_XConnectorEpoll_createEpollFd(JNIEnv *env, jobject obj) {
    return epoll_create1(EPOLL_CLOEXEC);
}

JNIEXPORT void JNICALL
Java_com_winlator_cmod_xconnector_XConnectorEpoll_closeFd(JNIEnv *env, jobject obj, jint fd) {
    close(fd);
}

JNIEXPORT jboolean JNICALL
Java_com_winlator_cmod_xconnector_XConnectorEpoll_doEpollIndefinitely(JNIEnv *env, jobject obj,
                                                                 jint epollFd, jint serverFd,
                                                                 jboolean addClientToEpoll) {
    jmethodID connected = resolveID(env, obj, &g_handleNewConnection, "handleNewConnection");
    if (!connected) return JNI_FALSE;
    jmethodID readable = resolveID(env, obj, &g_handleExistingConnection, "handleExistingConnection");
    if (!readable) return JNI_FALSE;

    struct epoll_event ready[MAX_EVENTS];
    int numFds = waitReady(epollFd, ready, MAX_EVENTS);
    for (int i = 0; i < numFds; i++) {
        int fd = ready[i].data.fd;
        if (fd == serverFd) {
            int clientFd = TEMP_FAILURE_RETRY(accept4(serverFd, NULL, NULL, SOCK_CLOEXEC));
            if (clientFd < 0) continue;
            struct epoll_event event = {.events = EPOLLIN, .data.fd = clientFd};
            if (addClientToEpoll && epoll_ctl(epollFd, EPOLL_CTL_ADD, clientFd, &event) < 0) {
                close(clientFd);
                continue;
            }
            (*env)->CallVoidMethod(env, obj, connected, clientFd);
        }
        else if (ready[i].events & (EPOLLIN | EPOLLERR | EPOLLHUP)) {
            (*env)->CallVoidMethod(env, obj, readable, fd);
        }
        if ((*env)->ExceptionCheck(env)) return JNI_FALSE;
    }
    return numFds >= 0;
}

JNIEXPORT jboolean JNICALL
Java_com_winlator_cmod_xconnector_XConnectorEpoll_addFdToEpoll(JNIEnv *env, jobject obj,
                                                          jint epollFd,
                                                          jint fd) {
    struct epoll_event event = {.events = EPOLLIN, .data.fd = fd};
    if (epoll_ctl(epollFd, EPOLL_CTL_ADD, fd, &event) < 0) return JNI_FALSE;
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_winlator_cmod_xconnector_XConnectorEpoll_removeFdFromEpoll(JNIEnv *env, jobject obj,
                                                               jint epollFd, jint fd) {
    epoll_ctl(epollFd, EPOLL_CTL_DEL, fd, NULL);
}

JNIEXPORT jint JNICALL
Java_com_winlator_cmod_xconnector_ClientSocket_read(JNIEnv *env, jobject obj, jint fd, jobject data,
                                               jint offset, jint length) {
    char *dataAddr = (*env)->GetDirectBufferAddress(env, data);
    return TEMP_FAILURE_RETRY(read(fd, dataAddr + offset, length));
}

JNIEXPORT jint JNICALL
Java_com_winlator_cmod_xconnector_ClientSocket_write(JNIEnv *env, jobject obj, jint fd, jobject data,
                                                jint length) {
    char *dataAddr = (*env)->GetDirectBufferAddress(env, data);
    return TEMP_FAILURE_RETRY(write(fd, dataAddr, length));
}

JNIEXPORT jint JNICALL
Java_com_winlator_cmod_xconnector_XConnectorEpoll_createEventFd(JNIEnv *env, jobject obj) {
    return eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
}

JNIEXPORT jint JNICALL
Java_com_winlator_cmod_xconnector_ClientSocket_recvAncillaryMsg(JNIEnv *env, jobject obj, jint clientFd, jobject data,
                                                           jint offset, jint length) {
    char *dataAddr = (*env)->GetDirectBufferAddress(env, data);

    struct iovec iovmsg = {.iov_base = dataAddr + offset, .iov_len = length};
    struct {
        struct cmsghdr align;
        int fds[MAX_FDS];
    } ctrlmsg;

    struct msghdr msg = {
        .msg_name = NULL,
        .msg_namelen = 0,
        .msg_iov = &iovmsg,
        .msg_iovlen = 1,
        .msg_control = &ctrlmsg,
        .msg_controllen = sizeof(struct cmsghdr) + MAX_FDS * sizeof(int)
    };

    int size = TEMP_FAILURE_RETRY(recvmsg(clientFd, &msg, MSG_CMSG_CLOEXEC));

    if (size >= 0) {
        struct cmsghdr *cmsg;
        for (cmsg = CMSG_FIRSTHDR(&msg); cmsg; cmsg = CMSG_NXTHDR(&msg, cmsg)) {
            if (cmsg->cmsg_level == SOL_SOCKET && cmsg->cmsg_type == SCM_RIGHTS) {
                int numFds = (cmsg->cmsg_len - CMSG_LEN(0)) / sizeof(int);
                if (numFds > 0) {
                    jmethodID addFd = resolveID(env, obj, &g_addAncillaryFd, "addAncillaryFd");
                    for (int i = 0; i < numFds; i++) {
                        int ancillaryFd = ((int*)CMSG_DATA(cmsg))[i];
                        if (addFd && !(*env)->ExceptionCheck(env))
                            (*env)->CallVoidMethod(env, obj, addFd, ancillaryFd);
                        else close(ancillaryFd);
                    }
                }
            }
        }
    }
    return size;
}

JNIEXPORT jint JNICALL
Java_com_winlator_cmod_xconnector_ClientSocket_sendAncillaryMsg(JNIEnv *env, jobject obj, jint clientFd,
                                                            jobject data, jint length, jint ancillaryFd) {
    char *dataAddr = (*env)->GetDirectBufferAddress(env, data);

    struct iovec iovmsg = {.iov_base = dataAddr, .iov_len = length};
    struct {
        struct cmsghdr align;
        int fds[1];
    } ctrlmsg;

    struct msghdr msg = {
        .msg_name = NULL,
        .msg_namelen = 0,
        .msg_iov = &iovmsg,
        .msg_iovlen = 1,
        .msg_flags = 0,
        .msg_control = &ctrlmsg,
        .msg_controllen = sizeof(struct cmsghdr) + sizeof(int)
    };

    struct cmsghdr *cmsg = CMSG_FIRSTHDR(&msg);
    cmsg->cmsg_level = SOL_SOCKET;
    cmsg->cmsg_type = SCM_RIGHTS;
    cmsg->cmsg_len = msg.msg_controllen;
    ((int*)CMSG_DATA(cmsg))[0] = ancillaryFd;

    return TEMP_FAILURE_RETRY(sendmsg(clientFd, &msg, MSG_NOSIGNAL));
}

JNIEXPORT jboolean JNICALL
Java_com_winlator_cmod_xconnector_XConnectorEpoll_waitForSocketRead(JNIEnv *env, jobject obj, jint clientFd, jint shutdownFd) {
    struct pollfd pfds[2];
    pfds[0].fd = clientFd;
    pfds[0].events = POLLIN;

    pfds[1].fd = shutdownFd;
    pfds[1].events = POLLIN;

    int res = TEMP_FAILURE_RETRY(poll(pfds, 2, -1));
    if (res < 0 || pfds[1].revents || (pfds[0].revents & POLLNVAL)) return JNI_FALSE;

    if (pfds[0].revents & (POLLIN | POLLERR | POLLHUP)) {
        jmethodID readable = resolveID(env, obj, &g_handleExistingConnection, "handleExistingConnection");
        if (!readable) return JNI_FALSE;
        (*env)->CallVoidMethod(env, obj, readable, clientFd);
        if ((*env)->ExceptionCheck(env)) return JNI_FALSE;
    }
    return JNI_TRUE;
}

JNIEXPORT jintArray JNICALL
Java_com_winlator_cmod_xconnector_XConnectorEpoll_pollEpollEvents(JNIEnv *env, jobject obj,
                                                             jint epollFd, jint maxEvents) {
    if (maxEvents < 1 || maxEvents > 1024) return NULL;
    struct epoll_event ready[maxEvents];
    int numFds = waitReady(epollFd, ready, maxEvents);

    if (numFds < 0) return NULL;

    jintArray result = (*env)->NewIntArray(env, numFds);
    if (result == NULL) return NULL;

    jint *r = (*env)->GetIntArrayElements(env, result, 0);

    if (!r) return NULL;
    for (int i = 0; i < numFds; i++) {
        r[i] = ready[i].data.fd; // Store file descriptor
    }

    (*env)->ReleaseIntArrayElements(env, result, r, 0);
    return result;
}
