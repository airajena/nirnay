package io.github.airajena.nirnay.system;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A piece of network that can be disturbed. Everything between two programs goes through it. With several targets it is
 * also a load balancer, which skips those that do not listen.
 */
final class Link implements AutoCloseable {

    private record Pair(Socket caller, Socket target) {
        void close() {
            closeQuietly(caller);
            closeQuietly(target);
        }
    }

    private final String name;
    private final List<InetSocketAddress> targets;
    private final ServerSocket entrance;
    private final Set<Pair> open = ConcurrentHashMap.newKeySet();
    private volatile long stalledUntil = System.nanoTime();

    Link(String name, List<InetSocketAddress> targets) {
        this.name = name;
        this.targets = List.copyOf(targets);
        try {
            entrance = new ServerSocket(0, 200, InetAddress.getLoopbackAddress());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Thread.ofPlatform().name("link-" + name).daemon().start(this::accept);
    }

    static InetSocketAddress local(int port) {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), port);
    }

    int port() {
        return entrance.getLocalPort();
    }

    /** Breaks every open connection, also in the middle of an answer. New ones work. */
    void cut() {
        open.forEach(Pair::close);
    }

    /** For this long, no byte arrives. Nobody notices more than silence. */
    void stall(Duration time) {
        stalledUntil = System.nanoTime() + time.toNanos();
    }

    private void accept() {
        while (!entrance.isClosed()) {
            try {
                Socket caller = entrance.accept();
                Thread.ofVirtual().start(() -> connect(caller));
            } catch (IOException e) {
                // Closed, or the caller is gone already.
            }
        }
    }

    private void connect(Socket caller) {
        List<InetSocketAddress> inAnyOrder = new ArrayList<>(targets);
        Collections.shuffle(inAnyOrder);
        for (InetSocketAddress address : inAnyOrder) {
            Socket target = new Socket();
            try {
                target.connect(address, 1_000);
                caller.setTcpNoDelay(true);
                target.setTcpNoDelay(true);
            } catch (IOException e) {
                closeQuietly(target);
                continue;
            }
            Pair pair = new Pair(caller, target);
            open.add(pair);
            Thread.ofVirtual().start(() -> copy(pair, caller, target));
            Thread.ofVirtual().start(() -> copy(pair, target, caller));
            return;
        }
        closeQuietly(caller);
    }

    private void copy(Pair pair, Socket from, Socket to) {
        byte[] buffer = new byte[16 * 1024];
        try {
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            for (int length = in.read(buffer); length >= 0; length = in.read(buffer)) {
                for (long wait = stalledUntil - System.nanoTime(); wait > 0; wait = stalledUntil - System.nanoTime()) {
                    Thread.sleep(Duration.ofNanos(wait));
                }
                out.write(buffer, 0, length);
            }
        } catch (IOException e) {
            // Cut, or one side is dead. The other side has to notice, too.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            pair.close();
            open.remove(pair);
        }
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException e) {
            // It is gone, which is all we want.
        }
    }

    @Override
    public String toString() {
        return name;
    }

    @Override
    public void close() {
        try {
            entrance.close();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        cut();
    }
}
