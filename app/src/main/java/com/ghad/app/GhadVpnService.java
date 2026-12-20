package com.ghad.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.util.Log;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Local, on-device DNS filter implemented as a VPN service.
 *
 * Design notes (performance):
 *  - Only DNS (UDP/53) travels through the tunnel; regular traffic never
 *    enters it, so battery cost stays low.
 *  - The TUN reader never blocks on the network: allowed queries are handed
 *    to a small worker pool. Each worker owns a short-lived, VPN-protected
 *    socket (no shared socket, no lock contention), with fast failover
 *    across several upstream resolvers and a short timeout.
 *  - Answers are cached briefly (TTL-aware) so repeat lookups are instant.
 *  - Blocked names get an immediate local NXDOMAIN and the verse reminder.
 *  - Known DoH/DoT resolver addresses are routed into the tunnel so
 *    encrypted-DNS bypasses fall back to the filtered resolver.
 */
public final class GhadVpnService extends VpnService {

    public static final String ACTION_START = "com.ghad.app.action.START";
    public static final String ACTION_STOP = "com.ghad.app.action.STOP";

    private static final String TAG = "GhadVpn";
    private static final int NOTIF_ID = 1001;
    private static final String CHANNEL_VPN = "ghad_vpn";
    private static final int DNS_PORT = 53;

    /**
     * Upstream resolvers, in preference order: family-safe first (Cloudflare
     * Family filters malware + adult content), then plain public resolvers as
     * connectivity fallbacks so the internet keeps working even if one path is
     * blocked by the network. The local blocklist still applies either way.
     */
    private static final String[] UPSTREAMS = {"1.1.1.3", "1.0.0.3", "9.9.9.9", "8.8.8.8"};
    private static final int UPSTREAM_TIMEOUT_MS = 1500;
    private static final int UPSTREAM_BACKOFF_MS = 30_000;
    private static final int MAX_ATTEMPTS_PER_QUERY = 2;

    private static final int POOL_SIZE = 4;
    private static final int QUEUE_SIZE = 128;
    private static final int CACHE_MAX = 2048;

    /**
     * Well-known public DNS, DoH and DoT resolver addresses. They are routed
     * into the tunnel so hard-coded resolvers are still filtered (UDP/53 is
     * parsed; everything else to these addresses is dropped, which forces
     * browsers back onto the filtered system resolver).
     */
    private static final String[][] RESOLVER_ROUTES_V4 = {
            {"1.1.1.1", "32"}, {"1.0.0.1", "32"}, {"1.1.1.2", "32"}, {"1.0.0.2", "32"},
            {"8.8.8.8", "32"}, {"8.8.4.4", "32"},
            {"9.9.9.9", "32"}, {"9.9.9.10", "32"}, {"9.9.9.11", "32"},
            {"149.112.112.112", "32"}, {"149.112.111.112", "32"},
            {"94.140.14.14", "32"}, {"94.140.15.15", "32"},
            {"185.228.168.9", "32"}, {"185.228.169.9", "32"},
            {"185.228.168.168", "32"}, {"185.228.169.168", "32"},
            {"76.76.2.0", "24"}, {"76.76.10.0", "24"},
            {"208.67.222.222", "32"}, {"208.67.220.220", "32"},
            {"208.67.222.123", "32"}, {"208.67.220.123", "32"},
            {"64.6.64.6", "32"}, {"64.6.65.6", "32"},
            {"216.146.35.35", "32"}, {"216.146.35.36", "32"},
            {"84.200.68.196", "32"}, {"84.200.70.40", "32"},
            {"77.88.8.8", "32"}, {"77.88.8.1", "32"},
            {"45.90.28.0", "24"}, {"45.90.30.0", "24"},
            {"81.2.69.142", "32"}, {"81.2.69.143", "32"},
            {"195.46.39.39", "32"}, {"195.46.39.40", "32"},
            {"156.154.165.10", "32"}, {"156.154.166.10", "32"},
    };

    private static final String[][] RESOLVER_ROUTES_V6 = {
            {"2606:4700:4700::1111", "128"}, {"2606:4700:4700::1001", "128"},
            {"2606:4700:4700::1112", "128"}, {"2606:4700:4700::1002", "128"},
            {"2001:4860:4860::8888", "128"}, {"2001:4860:4860::8844", "128"},
            {"2620:fe::fe", "128"}, {"2620:fe::9", "128"},
            {"2a10:50c0::ad1:ff", "128"}, {"2a10:50c0::ad2:ff", "128"},
    };

    public interface StateListener {
        void onVpnStateChanged();
    }

    private static volatile boolean active;
    private static volatile StateListener stateListener;
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    public static boolean isActive() {
        return active;
    }

    public static void setStateListener(StateListener listener) {
        stateListener = listener;
    }

    private static void notifyStateChanged() {
        if (active) {
            // If the user is already in Settings when protection turns on
            // (e.g. the schedule started), cover it immediately.
            AppLockService.onProtectionChanged();
        } else {
            LockGate.hide();
        }
        final StateListener l = stateListener;
        if (l != null) {
            MAIN_HANDLER.post(l::onVpnStateChanged);
        }
    }

    private volatile boolean running;
    private volatile boolean starting;
    private ParcelFileDescriptor tun;

    /**
     * Lightweight safety net while the filter runs: once a minute, if the
     * schedule says the window has ended, stop protection. One handler post
     * per minute with an in-memory pref check costs effectively nothing.
     */
    private final Handler schedHandler = new Handler(Looper.getMainLooper());
    private final Runnable schedTick = new Runnable() {
        @Override
        public void run() {
            if (!running) {
                return;
            }
            try {
                if (Prefs.isScheduleEnabled(GhadVpnService.this)
                        && !Schedule.inWindow(GhadVpnService.this)) {
                    Intent i = new Intent(GhadVpnService.this, GhadVpnService.class)
                            .setAction(ACTION_STOP);
                    startService(i);
                    return;
                }
            } catch (Exception ignored) {
            }
            schedHandler.postDelayed(this, 60_000);
        }
    };
    private FileInputStream tunIn;
    private FileOutputStream tunOut;
    private Thread readThread;
    private ExecutorService resolverPool;
    private InetAddress[] upstreamAddrs;
    private final long[] upstreamDownUntil = new long[UPSTREAMS.length];
    private volatile int preferredUpstream;
    private final Object writeLock = new Object();
    private final AtomicInteger ipId = new AtomicInteger();

    /** Short-lived DNS answer cache: key = qname|qtype. */
    private static final class CacheEntry {
        final byte[] payload;
        final long expiresAt;

        CacheEntry(byte[] payload, long expiresAt) {
            this.payload = payload;
            this.expiresAt = expiresAt;
        }
    }

    private final ConcurrentHashMap<String, CacheEntry> cache = new ConcurrentHashMap<>();

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            // startForegroundService callers require a foreground state even
            // when we are about to stop, so flash it briefly.
            startForeground(NOTIF_ID, buildNotification());
            stopVpn(true);
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        startForeground(NOTIF_ID, buildNotification());
        // A penalty lock may have outlived a process restart: re-show it.
        PenaltyGate.restore(this);
        if (!running && !starting) {
            starting = true;
            Thread t = new Thread(() -> {
                try {
                    startVpn();
                } finally {
                    starting = false;
                }
            }, "ghad-vpn-setup");
            t.start();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        // Unexpected teardown: keep the user's choice so boot restore works.
        stopVpn(false);
        super.onDestroy();
    }

    @Override
    public void onRevoke() {
        stopVpn(true);
        stopSelf();
    }

    private void startVpn() {
        try {
            if (VpnService.prepare(this) != null) {
                Log.w(TAG, "VPN consent missing, stopping");
                stopSelf();
                return;
            }
            Blocklist.load(this);

            // Pre-resolve upstream literals (no network needed for IP literals).
            upstreamAddrs = new InetAddress[UPSTREAMS.length];
            for (int i = 0; i < UPSTREAMS.length; i++) {
                upstreamAddrs[i] = InetAddress.getByName(UPSTREAMS[i]);
            }

            Builder b = new Builder();
            b.setSession("Ghad");
            // Interface address 198.18.0.1/16 (benchmark range, avoids common
            // home LANs); the advertised resolver 198.18.0.2 is routed into
            // the tunnel but not assigned locally, so queries physically
            // arrive on the TUN fd for us to inspect.
            b.addAddress("198.18.0.1", 16);
            b.addRoute("198.18.0.0", 16);
            b.addDnsServer("198.18.0.2");
            // IPv6 exists only to blackhole known IPv6 encrypted-DNS endpoints.
            b.addAddress("fd00::1", 128);
            for (String[] r : RESOLVER_ROUTES_V4) {
                b.addRoute(r[0], Integer.parseInt(r[1]));
            }
            for (String[] r : RESOLVER_ROUTES_V6) {
                b.addRoute(r[0], Integer.parseInt(r[1]));
            }
            b.setBlocking(true);

            ParcelFileDescriptor pfd = b.establish();
            if (pfd == null) {
                Log.e(TAG, "establish() returned null");
                stopSelf();
                return;
            }
            tun = pfd;
            tunIn = new FileInputStream(pfd.getFileDescriptor());
            tunOut = new FileOutputStream(pfd.getFileDescriptor());

            // Small bounded worker pool: the TUN reader never waits on a
            // network round trip, and bursts of queries cannot pile up
            // unbounded.
            ThreadFactory factory = new ThreadFactory() {
                private final AtomicInteger n = new AtomicInteger();

                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "ghad-resolver-" + n.incrementAndGet());
                    t.setDaemon(true);
                    return t;
                }
            };
            resolverPool = new ThreadPoolExecutor(
                    POOL_SIZE, POOL_SIZE, 30L, TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(QUEUE_SIZE),
                    factory, new ThreadPoolExecutor.AbortPolicy());

            running = true;
            readThread = new Thread(this::readLoop, "ghad-tun-read");
            readThread.start();

            active = true;
            Prefs.setDesired(this, true);
            notifyStateChanged();
            // Schedule: arm the end of the window; blocklist: refresh weekly.
            Schedule.armNext(this);
            BlocklistUpdater.autoWeeklyIfNeeded(this);
            schedHandler.postDelayed(schedTick, 60_000);
            Log.i(TAG, "filter up, blocklist=" + Blocklist.baseSize()
                    + " domains, upstreams=" + UPSTREAMS.length);
        } catch (Exception e) {
            Log.e(TAG, "failed to start filter", e);
            stopVpn(false);
        }
    }

    private void readLoop() {
        byte[] buf = new byte[32767];
        int consecutiveErrors = 0;
        while (running) {
            int len;
            try {
                len = tunIn.read(buf);
            } catch (IOException e) {
                if (!running) {
                    break;
                }
                if (++consecutiveErrors > 5) {
                    Log.e(TAG, "tun read failing repeatedly, reader exiting", e);
                    break;
                }
                try {
                    Thread.sleep(200);
                } catch (InterruptedException ie) {
                    break;
                }
                continue;
            }
            if (len < 0) {
                break;
            }
            if (len == 0) {
                continue;
            }
            consecutiveErrors = 0;
            try {
                handlePacket(buf, len);
            } catch (Exception e) {
                Log.w(TAG, "packet handling error", e);
            }
        }
        if (running) {
            // Reader died while active: tear down instead of black-holing DNS.
            // The notification clears and the home screen self-heals a restart.
            Log.e(TAG, "tun reader exited unexpectedly, stopping filter");
            MAIN_HANDLER.post(() -> {
                if (running) {
                    stopVpn(false);
                    stopSelf();
                }
            });
        }
    }

    private void handlePacket(byte[] buf, int len) {
        DnsPacket.UdpQuery q = DnsPacket.parseUdpQuery(buf, len);
        if (q == null) {
            return; // not DNS-over-UDP: dropped (DoH/DoT/TCP blackhole)
        }
        if (Blocklist.isBlocked(q.dns.qname)) {
            byte[] resp = DnsPacket.buildErrorResponse(q.dns, DnsPacket.RCODE_NXDOMAIN);
            reply(q, resp);
            VerseGate.onBlocked(this, q.dns.qname);
            return;
        }
        // SafeSearch enforcement: rewrite search hosts to their documented
        // safe variants (answered locally, no network round trip).
        if (Prefs.isSafeSearch(this)) {
            String ssTarget = DnsPacket.safeSearchTarget(q.dns.qname);
            if (ssTarget != null) {
                int t = q.dns.qtype;
                if (t == 1 || t == 28 || t == 5) {          // A / AAAA / CNAME
                    reply(q, DnsPacket.buildCnameResponse(q.dns, ssTarget));
                } else {
                    // Hide HTTPS/SVCB/TXT etc. so browsers cannot recover the
                    // unfiltered addresses through other record types.
                    reply(q, DnsPacket.buildEmptyResponse(q.dns));
                }
                return;
            }
        }
        // Cache hit: answer instantly, without touching the network.
        byte[] cached = cacheGet(q.dns);
        if (cached != null) {
            reply(q, cached);
            return;
        }
        // Hand off to a worker; never block the TUN reader on the network.
        try {
            resolverPool.execute(() -> resolveAndReply(q));
        } catch (RejectedExecutionException e) {
            // Queue full (huge burst): fail fast rather than stall.
            reply(q, DnsPacket.buildErrorResponse(q.dns, DnsPacket.RCODE_SERVFAIL));
        }
    }

    /**
     * Runs on a worker thread. Tries up to two healthy upstreams (1.5 s
     * timeout each) with circuit-breaker backoff, caches the answer, replies.
     */
    private void resolveAndReply(DnsPacket.UdpQuery q) {
        if (!running) {
            return;
        }
        int n = UPSTREAMS.length;
        int start = preferredUpstream;
        long now = SystemClock.elapsedRealtime();
        int attempts = 0;

        for (int k = 0; k < n && attempts < MAX_ATTEMPTS_PER_QUERY; k++) {
            int i = (start + k) % n;
            if (upstreamDownUntil[i] > now) {
                continue;
            }
            attempts++;
            if (tryUpstream(i, q)) {
                return;
            }
        }
        // Everything in backoff (e.g. network just came back): one direct try.
        if (attempts == 0 && tryUpstream(start % n, q)) {
            return;
        }
        if (running) {
            reply(q, DnsPacket.buildErrorResponse(q.dns, DnsPacket.RCODE_SERVFAIL));
        }
    }

    private boolean tryUpstream(int index, DnsPacket.UdpQuery q) {
        DatagramSocket s = null;
        try {
            s = new DatagramSocket();
            // Critical: our upstream socket must bypass the tunnel, otherwise
            // it would route straight back into the TUN and loop/drop.
            if (!protect(s)) {
                Log.w(TAG, "protect(socket) failed");
                return false;
            }
            s.setSoTimeout(UPSTREAM_TIMEOUT_MS);
            DatagramPacket out = new DatagramPacket(
                    q.dns.raw, q.dns.raw.length, upstreamAddrs[index], DNS_PORT);
            s.send(out);

            byte[] buf = new byte[4096];
            DatagramPacket in = new DatagramPacket(buf, buf.length);
            s.receive(in);
            int len = in.getLength();
            if (len < 12) {
                return false;
            }
            int respId = ((buf[0] & 0xFF) << 8) | (buf[1] & 0xFF);
            if (respId != q.dns.id) {
                return false; // unsolicited/mismatched; try next upstream
            }
            byte[] payload = Arrays.copyOf(buf, len);
            preferredUpstream = index;
            upstreamDownUntil[index] = 0;
            cachePut(q.dns, payload);
            reply(q, payload);
            return true;
        } catch (SocketTimeoutException e) {
            upstreamDownUntil[index] = SystemClock.elapsedRealtime() + UPSTREAM_BACKOFF_MS;
            return false;
        } catch (IOException e) {
            upstreamDownUntil[index] = SystemClock.elapsedRealtime() + UPSTREAM_BACKOFF_MS;
            return false;
        } finally {
            if (s != null) {
                try {
                    s.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    /** Writes a DNS payload back into the tunnel as the reply to this query. */
    private void reply(DnsPacket.UdpQuery q, byte[] payload) {
        if (!running) {
            return;
        }
        byte[] pkt = DnsPacket.wrapIpv4(payload, q.dstIp, q.srcIp, DNS_PORT, q.srcPort,
                ipId.incrementAndGet());
        synchronized (writeLock) {
            FileOutputStream out = tunOut;
            if (out == null) {
                return;
            }
            try {
                out.write(pkt);
                out.flush();
            } catch (IOException e) {
                Log.w(TAG, "tun write failed", e);
            }
        }
    }

    // ---------------------------------------------------------------------
    // Answer cache (TTL-aware, short, bounded)
    // ---------------------------------------------------------------------

    private byte[] cacheGet(DnsPacket query) {
        String key = query.qname + '|' + query.qtype;
        CacheEntry e = cache.get(key);
        if (e == null) {
            return null;
        }
        if (e.expiresAt <= SystemClock.elapsedRealtime()) {
            cache.remove(key, e);
            return null;
        }
        byte[] out = e.payload.clone();
        // Patch the transaction id to match this query; the question section
        // is identical (qname is normalized, qtype matched).
        out[0] = (byte) (query.id >> 8);
        out[1] = (byte) query.id;
        return out;
    }

    private void cachePut(DnsPacket query, byte[] payload) {
        int ttl = DnsPacket.minTtl(payload, payload.length);
        long lifeMs;
        if (ttl == DnsPacket.TTL_NEGATIVE) {
            lifeMs = 30_000L; // negative answers (e.g. family-filtered names)
        } else if (ttl < 0) {
            return; // unparseable: do not cache
        } else {
            lifeMs = Math.min(Math.max(ttl, 5), 60) * 1000L;
        }
        if (cache.size() >= CACHE_MAX) {
            long now = SystemClock.elapsedRealtime();
            cache.entrySet().removeIf(en -> en.getValue().expiresAt <= now);
            if (cache.size() >= CACHE_MAX) {
                cache.clear();
            }
        }
        cache.put(query.qname + '|' + query.qtype,
                new CacheEntry(payload, SystemClock.elapsedRealtime() + lifeMs));
    }

    // ---------------------------------------------------------------------

    private void stopVpn(boolean clearDesired) {
        boolean wasActive = active;
        running = false;
        active = false;
        if (clearDesired) {
            Prefs.setDesired(this, false);
        }
        cache.clear();
        schedHandler.removeCallbacks(schedTick);
        if (resolverPool != null) {
            resolverPool.shutdownNow();
            resolverPool = null;
        }
        try {
            if (tunIn != null) {
                tunIn.close();
            }
        } catch (IOException ignored) {
        }
        synchronized (writeLock) {
            if (tunOut != null) {
                try {
                    tunOut.close();
                } catch (IOException ignored) {
                }
            }
            tunOut = null;
        }
        if (tun != null) {
            try {
                tun.close();
            } catch (IOException ignored) {
            }
        }
        tunIn = null;
        tun = null;
        if (readThread != null) {
            readThread.interrupt();
            readThread = null;
        }
        if (wasActive) {
            notifyStateChanged();
        }
    }

    private Notification buildNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_VPN, getString(R.string.notif_channel_vpn), NotificationManager.IMPORTANCE_LOW);
            channel.setShowBadge(false);
            nm.createNotificationChannel(channel);
        }
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL_VPN)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(getString(R.string.notif_vpn_text))
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }
}
