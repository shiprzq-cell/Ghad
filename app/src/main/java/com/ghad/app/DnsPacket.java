package com.ghad.app;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Minimal DNS-over-UDP parsing and synthetic response building.
 * Only what the local filter needs: read the question name, answer
 * NXDOMAIN for blocked names, and wrap allowed answers back into IPv4.
 */
final class DnsPacket {

    static final int RCODE_NOERROR = 0;
    static final int RCODE_SERVFAIL = 2;
    static final int RCODE_NXDOMAIN = 3;

    /** minTtl() result for a parseable response that carries no answers. */
    static final int TTL_NEGATIVE = -2;

    final byte[] raw;
    final int id;
    final int questionEnd;
    final String qname;
    final int qtype;

    private DnsPacket(byte[] raw, int id, int questionEnd, String qname, int qtype) {
        this.raw = raw;
        this.id = id;
        this.questionEnd = questionEnd;
        this.qname = qname;
        this.qtype = qtype;
    }

    /** Parses a DNS query payload. Returns null for anything we cannot handle. */
    static DnsPacket parse(byte[] data, int len) {
        if (data == null || len < 12) {
            return null;
        }
        int flags = ((data[2] & 0xFF) << 8) | (data[3] & 0xFF);
        if ((flags & 0x8000) != 0) {
            return null; // a response, not a query
        }
        int qdCount = ((data[4] & 0xFF) << 8) | (data[5] & 0xFF);
        if (qdCount < 1) {
            return null;
        }
        NameResult name = readName(data, len, 12);
        if (name == null || name.next + 4 > len) {
            return null;
        }
        String qname = normalize(name.name);
        if (qname == null) {
            return null;
        }
        int id = ((data[0] & 0xFF) << 8) | (data[1] & 0xFF);
        int qtype = ((data[name.next] & 0xFF) << 8) | (data[name.next + 1] & 0xFF);
        int questionEnd = name.next + 4; // qname + qtype + qclass
        byte[] copy = new byte[len];
        System.arraycopy(data, 0, copy, 0, len);
        return new DnsPacket(copy, id, questionEnd, qname, qtype);
    }

    /**
     * Smallest TTL in the answer section of a response, used to decide how
     * long it may be cached.
     *
     * @return TTL in seconds clamped by the caller,
     *         {@link #TTL_NEGATIVE} for a parseable response with no answers
     *         (negative answer), or -1 when the response is not parseable.
     */
    static int minTtl(byte[] d, int len) {
        if (d == null || len < 12) {
            return -1;
        }
        int flags = ((d[2] & 0xFF) << 8) | (d[3] & 0xFF);
        int rcode = flags & 0x0F;
        int qd = ((d[4] & 0xFF) << 8) | (d[5] & 0xFF);
        int an = ((d[6] & 0xFF) << 8) | (d[7] & 0xFF);
        int pos = 12;
        for (int i = 0; i < qd; i++) {
            NameResult nr = readName(d, len, pos);
            if (nr == null || nr.next + 4 > len) {
                return -1;
            }
            pos = nr.next + 4;
        }
        if (an == 0) {
            // No answers: only cache definite negative responses (NXDOMAIN).
            return (rcode == RCODE_NXDOMAIN) ? TTL_NEGATIVE : -1;
        }
        int min = Integer.MAX_VALUE;
        for (int i = 0; i < an; i++) {
            NameResult nr = readName(d, len, pos);
            if (nr == null) {
                return -1;
            }
            pos = nr.next;
            if (pos + 10 > len) {
                return -1;
            }
            int ttl = ((d[pos + 4] & 0xFF) << 24) | ((d[pos + 5] & 0xFF) << 16)
                    | ((d[pos + 6] & 0xFF) << 8) | (d[pos + 7] & 0xFF);
            int rdlen = ((d[pos + 8] & 0xFF) << 8) | (d[pos + 9] & 0xFF);
            if (ttl < min) {
                min = ttl;
            }
            pos += 10 + rdlen;
            if (pos > len) {
                return -1;
            }
        }
        return min == Integer.MAX_VALUE ? -1 : min;
    }

    private static final class NameResult {
        final String name;
        final int next;

        NameResult(String name, int next) {
            this.name = name;
            this.next = next;
        }
    }

    private static NameResult readName(byte[] d, int len, int start) {
        StringBuilder sb = new StringBuilder();
        int pos = start;
        int next = -1;
        int jumps = 0;
        boolean jumped = false;
        boolean terminated = false;
        while (pos < len) {
            int b = d[pos] & 0xFF;
            if (b == 0) {
                pos++;
                if (!jumped) {
                    next = pos;
                }
                terminated = true;
                break;
            }
            if ((b & 0xC0) == 0xC0) {
                if (pos + 1 >= len) {
                    return null;
                }
                int ptr = ((b & 0x3F) << 8) | (d[pos + 1] & 0xFF);
                if (!jumped) {
                    next = pos + 2;
                    jumped = true;
                }
                if (++jumps > 8 || ptr >= len) {
                    return null;
                }
                pos = ptr;
                continue;
            }
            if ((b & 0xC0) != 0 || pos + 1 + b > len) {
                return null;
            }
            if (sb.length() > 0) {
                sb.append('.');
            }
            for (int i = 0; i < b; i++) {
                sb.append((char) d[pos + 1 + i]);
            }
            pos += 1 + b;
            if (!jumped) {
                next = pos;
            }
        }
        if (!terminated || next < 0) {
            return null;
        }
        return new NameResult(sb.toString(), next);
    }

    private static String normalize(String name) {
        if (name == null || name.isEmpty() || name.length() > 253) {
            return null;
        }
        String n = name.toLowerCase(Locale.US);
        if (n.charAt(n.length() - 1) == '.') {
            n = n.substring(0, n.length() - 1);
        }
        if (n.isEmpty()) {
            return null;
        }
        for (int i = 0; i < n.length(); i++) {
            char c = n.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '.' || c == '_';
            if (!ok) {
                return null;
            }
        }
        return n;
    }

    // ------------------------------------------------------------------
    // SafeSearch enforcement (documented network-enforcement CNAME targets)
    // ------------------------------------------------------------------

    private static final Pattern GOOGLE_HOST =
            Pattern.compile("^(www\\.)?google\\.[a-z]{2,3}(\\.[a-z]{2})?$");

    /**
     * When SafeSearch enforcement is on, these hostnames are answered with a
     * CNAME to the provider's documented safe host (resolved normally by the
     * client afterwards), which locks SafeSearch on at the network level:
     *  - Google  -> forcesafesearch.google.com   (Google "SafeSearch VIP")
     *  - Bing    -> strict.bing.com
     *  - DuckDuckGo -> safe.duckduckgo.com (DuckDuckGo docs: mapping to this
     *    host guarantees strict safe search and disables the user's control)
     * Only exact search hosts are rewritten — subdomains like accounts.google.com
     * or googleapis.com are intentionally left alone.
     */
    static String safeSearchTarget(String qname) {
        if (qname == null || qname.isEmpty()) {
            return null;
        }
        if (qname.equals("duckduckgo.com") || qname.equals("www.duckduckgo.com")) {
            return "safe.duckduckgo.com";
        }
        if (qname.equals("bing.com") || qname.equals("www.bing.com")
                || qname.equals("edgeservices.bing.com")) {
            return "strict.bing.com";
        }
        if (GOOGLE_HOST.matcher(qname).matches()) {
            return "forcesafesearch.google.com";
        }
        return null;
    }

    /** NOERROR reply with the question echoed and no records. */
    static byte[] buildEmptyResponse(DnsPacket query) {
        byte[] out = new byte[query.questionEnd];
        System.arraycopy(query.raw, 0, out, 0, query.questionEnd);
        int flags = ((out[2] & 0xFF) << 8) | (out[3] & 0xFF);
        flags |= 0x8000;              // QR
        flags |= 0x0080;              // RA
        flags &= ~0x000F;             // NOERROR
        out[2] = (byte) (flags >> 8);
        out[3] = (byte) flags;
        out[4] = 0;
        out[5] = 1;                   // QDCOUNT
        out[6] = 0;
        out[7] = 0;                   // ANCOUNT = 0
        out[8] = 0;
        out[9] = 0;
        out[10] = 0;
        out[11] = 0;
        return out;
    }

    /**
     * NOERROR reply containing a single CNAME from the queried name to the
     * safe-search host. The client's resolver follows the CNAME and receives
     * the provider's safe addresses from the normal upstream path.
     */
    static byte[] buildCnameResponse(DnsPacket query, String target) {
        byte[] nameBytes = encodeName(target);
        if (nameBytes == null) {
            return buildEmptyResponse(query);
        }
        byte[] out = new byte[query.questionEnd + 12 + nameBytes.length];
        System.arraycopy(query.raw, 0, out, 0, query.questionEnd);
        int flags = ((out[2] & 0xFF) << 8) | (out[3] & 0xFF);
        flags |= 0x8000;              // QR
        flags |= 0x0080;              // RA
        flags &= ~0x000F;             // NOERROR
        out[2] = (byte) (flags >> 8);
        out[3] = (byte) flags;
        out[4] = 0;
        out[5] = 1;                   // QDCOUNT
        out[6] = 0;
        out[7] = 1;                   // ANCOUNT = 1
        out[8] = 0;
        out[9] = 0;
        out[10] = 0;
        out[11] = 0;
        int p = query.questionEnd;
        out[p++] = (byte) 0xC0;       // pointer to question name at offset 12
        out[p++] = 0x0C;
        out[p++] = 0;
        out[p++] = 5;                 // type CNAME
        out[p++] = 0;
        out[p++] = 1;                 // class IN
        out[p++] = 0;
        out[p++] = 0;
        out[p++] = 0;
        out[p++] = 60;                // TTL 60s
        out[p++] = (byte) (nameBytes.length >> 8);
        out[p++] = (byte) nameBytes.length;
        System.arraycopy(nameBytes, 0, out, p, nameBytes.length);
        return out;
    }

    private static byte[] encodeName(String name) {
        if (name == null || name.isEmpty() || name.length() > 253) {
            return null;
        }
        String n = name.toLowerCase(Locale.US);
        if (n.charAt(n.length() - 1) == '.') {
            n = n.substring(0, n.length() - 1);
        }
        StringBuilder sb = new StringBuilder(n.length() + 4);
        for (String label : n.split("\\.")) {
            if (label.isEmpty() || label.length() > 63) {
                return null;
            }
            sb.append((char) label.length());
            sb.append(label);
        }
        sb.append('\0');
        byte[] out = new byte[sb.length()];
        for (int i = 0; i < sb.length(); i++) {
            out[i] = (byte) sb.charAt(i);
        }
        return out;
    }

    /**
     * Builds a reply to the given query: same transaction id and question
     * section, no records, with the requested rcode (NXDOMAIN for blocked names).
     */
    static byte[] buildErrorResponse(DnsPacket query, int rcode) {
        byte[] out = new byte[query.questionEnd];
        System.arraycopy(query.raw, 0, out, 0, query.questionEnd);
        int flags = ((out[2] & 0xFF) << 8) | (out[3] & 0xFF);
        flags |= 0x8000;              // QR: this is a response
        flags |= 0x0080;              // RA: recursion available
        flags = (flags & ~0x000F) | (rcode & 0x0F);
        out[2] = (byte) (flags >> 8);
        out[3] = (byte) flags;
        out[4] = 0;
        out[5] = 1;                   // QDCOUNT = 1
        out[6] = 0;
        out[7] = 0;                   // ANCOUNT
        out[8] = 0;
        out[9] = 0;                   // NSCOUNT
        out[10] = 0;
        out[11] = 0;                   // ARCOUNT (drop any EDNS OPT)
        return out;
    }

    /** A parsed inbound UDP/53 query with the addressing needed to reply. */
    static final class UdpQuery {
        final byte[] srcIp;
        final byte[] dstIp;
        final int srcPort;
        final DnsPacket dns;

        UdpQuery(byte[] srcIp, byte[] dstIp, int srcPort, DnsPacket dns) {
            this.srcIp = srcIp;
            this.dstIp = dstIp;
            this.srcPort = srcPort;
            this.dns = dns;
        }
    }

    /**
     * Extracts a UDP/53 DNS query from an IP packet arriving on the tunnel.
     * Anything else (TCP, fragments, non-DNS UDP) returns null and is dropped:
     * this is what blackholes DoH/DoT attempts to known resolvers.
     */
    static UdpQuery parseUdpQuery(byte[] buf, int len) {
        if (len < 28) {
            return null;
        }
        int version = (buf[0] >>> 4) & 0x0F;
        if (version != 4) {
            // IPv6 is intentionally unanswered: only an IPv4 resolver is
            // advertised through the tunnel, and IPv6 DoH endpoints are routed
            // in and dropped.
            return null;
        }
        int ihl = (buf[0] & 0x0F) * 4;
        if (ihl < 20 || len < ihl + 8) {
            return null;
        }
        if ((buf[9] & 0xFF) != 17) {
            return null; // UDP only
        }
        int frag = ((buf[6] & 0xFF) << 8) | (buf[7] & 0xFF);
        if ((frag & 0x1FFF) != 0) {
            return null; // no fragments
        }
        int total = ((buf[2] & 0xFF) << 8) | (buf[3] & 0xFF);
        if (total > len) {
            total = len;
        }
        if (total < ihl + 8) {
            return null;
        }
        int sport = ((buf[ihl] & 0xFF) << 8) | (buf[ihl + 1] & 0xFF);
        int dport = ((buf[ihl + 2] & 0xFF) << 8) | (buf[ihl + 3] & 0xFF);
        if (dport != 53) {
            return null;
        }
        int udpLen = ((buf[ihl + 4] & 0xFF) << 8) | (buf[ihl + 5] & 0xFF);
        if (udpLen < 8) {
            return null;
        }
        int payloadLen = Math.min(total - ihl, udpLen) - 8;
        if (payloadLen < 12) {
            return null;
        }
        byte[] payload = new byte[payloadLen];
        System.arraycopy(buf, ihl + 8, payload, 0, payloadLen);
        DnsPacket dns = parse(payload, payloadLen);
        if (dns == null) {
            return null;
        }
        byte[] src = new byte[4];
        byte[] dst = new byte[4];
        System.arraycopy(buf, 12, src, 0, 4);
        System.arraycopy(buf, 16, dst, 0, 4);
        return new UdpQuery(src, dst, sport, dns);
    }

    /**
     * Wraps a DNS payload into a fresh IPv4/UDP packet. Source and destination
     * are swapped relative to the query so the app's socket accepts it.
     * The UDP checksum is left at zero, which is legal for IPv4.
     */
    static byte[] wrapIpv4(byte[] payload, byte[] srcIp, byte[] dstIp, int sport, int dport, int ipId) {
        int total = 20 + 8 + payload.length;
        byte[] p = new byte[total];
        // IPv4 header: bytes 0..19
        p[0] = 0x45;
        p[1] = 0x00;
        p[2] = (byte) (total >> 8);
        p[3] = (byte) total;
        p[4] = (byte) (ipId >> 8);
        p[5] = (byte) ipId;
        p[6] = 0x40;
        p[7] = 0x00;                   // don't fragment
        p[8] = 64;                     // TTL
        p[9] = 17;                     // protocol: UDP
        System.arraycopy(srcIp, 0, p, 12, 4);
        System.arraycopy(dstIp, 0, p, 16, 4);
        int csum = ipChecksum(p, 0, 20);
        p[10] = (byte) (csum >> 8);
        p[11] = (byte) csum;
        // UDP header: bytes 20..27
        int udpLen = 8 + payload.length;
        p[20] = (byte) (sport >> 8);
        p[21] = (byte) sport;
        p[22] = (byte) (dport >> 8);
        p[23] = (byte) dport;
        p[24] = (byte) (udpLen >> 8);
        p[25] = (byte) udpLen;
        p[26] = 0;
        p[27] = 0;
        // payload: bytes 28..
        System.arraycopy(payload, 0, p, 28, payload.length);
        // UDP checksum over IPv4 pseudo-header + UDP section (computed last,
        // with the checksum field zero).
        int udpCsum = udpChecksum(srcIp, dstIp, p, 20, udpLen);
        p[26] = (byte) (udpCsum >> 8);
        p[27] = (byte) udpCsum;
        return p;
    }

    private static int udpChecksum(byte[] src, byte[] dst, byte[] b, int off, int len) {
        int sum = 0;
        for (int i = 0; i < 4; i += 2) {
            sum += ((src[i] & 0xFF) << 8) | (src[i + 1] & 0xFF);
        }
        for (int i = 0; i < 4; i += 2) {
            sum += ((dst[i] & 0xFF) << 8) | (dst[i + 1] & 0xFF);
        }
        sum += 17;                      // protocol: UDP
        sum += len;                     // UDP length
        for (int i = 0; i + 1 < len; i += 2) {
            sum += ((b[off + i] & 0xFF) << 8) | (b[off + i + 1] & 0xFF);
        }
        if ((len & 1) != 0) {
            sum += (b[off + len - 1] & 0xFF) << 8;
        }
        while ((sum >>> 16) != 0) {
            sum = (sum & 0xFFFF) + (sum >>> 16);
        }
        int csum = ~sum & 0xFFFF;
        return csum == 0 ? 0xFFFF : csum;
    }

    private static int ipChecksum(byte[] b, int off, int len) {
        int sum = 0;
        for (int i = 0; i + 1 < len; i += 2) {
            sum += ((b[off + i] & 0xFF) << 8) | (b[off + i + 1] & 0xFF);
        }
        if ((len & 1) != 0) {
            sum += (b[off + len - 1] & 0xFF) << 8;
        }
        while ((sum >>> 16) != 0) {
            sum = (sum & 0xFFFF) + (sum >>> 16);
        }
        return ~sum & 0xFFFF;
    }

    private DnsPacket() {
        throw new AssertionError();
    }
}
