package com.ghad.app;

import java.util.Arrays;

/** Standalone sanity test for the DNS parse/build logic (no Android needed). */
public final class DnsTest {

    private static int failures = 0;

    public static void main(String[] args) {
        testParseQuery();
        testNxdomainRoundTrip();
        testWrapAndReparse();
        testCompressionPointer();
        testRejectJunk();
        testQtypeAndTtl();
        testUdpChecksum();
        if (failures == 0) {
            System.out.println("ALL DNS TESTS PASSED");
        } else {
            System.out.println(failures + " TEST(S) FAILED");
            System.exit(1);
        }
    }

    private static void testQtypeAndTtl() {
        byte[] q = buildQuery("ttl.example.com", 0x5555);
        DnsPacket p = DnsPacket.parse(q, q.length);
        check(p != null && p.qtype == 1, "qtype A parsed");

        // NXDOMAIN (no answers) -> cacheable negative
        byte[] nx = DnsPacket.buildErrorResponse(p, DnsPacket.RCODE_NXDOMAIN);
        check(DnsPacket.minTtl(nx, nx.length) == DnsPacket.TTL_NEGATIVE,
                "negative answer flagged for negative caching");
        // plain query (rcode 0, no answers) -> not cacheable
        check(DnsPacket.minTtl(q, q.length) == -1, "query itself is not cacheable");
        // garbage -> -1
        check(DnsPacket.minTtl(new byte[4], 4) == -1, "garbage -> -1");

        // response with one A answer, TTL 300 -> 300
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        o.write(0x77); o.write(0x88);           // id
        o.write(0x81); o.write(0x80);           // QR|RD|RA, rcode 0
        o.write(0x00); o.write(0x01);           // QDCOUNT
        o.write(0x00); o.write(0x01);           // ANCOUNT
        o.write(0x00); o.write(0x00);           // NSCOUNT
        o.write(0x00); o.write(0x00);           // ARCOUNT
        // question: a.example.com / A / IN
        for (String label : "a.example.com".split("\\.")) {
            o.write(label.length());
            for (byte b : label.getBytes(java.nio.charset.StandardCharsets.US_ASCII)) o.write(b);
        }
        o.write(0);
        o.write(0); o.write(1); o.write(0); o.write(1);
        // answer: pointer to offset 12, A, IN, TTL 300, rdlen 4, 1.2.3.4
        o.write(0xC0); o.write(0x0C);
        o.write(0); o.write(1); o.write(0); o.write(1);
        o.write(0); o.write(0); o.write(1); o.write(44); // TTL 300
        o.write(0); o.write(4);
        o.write(1); o.write(2); o.write(3); o.write(4);
        byte[] resp = o.toByteArray();
        check(DnsPacket.minTtl(resp, resp.length) == 300, "answer TTL extracted (300)");

        // truncated answer -> -1 (do not cache broken data)
        check(DnsPacket.minTtl(resp, resp.length - 3) == -1, "truncated response -> no cache");
    }

    private static void testUdpChecksum() {
        byte[] q = buildQuery("sum.example.org", 0x4242);
        DnsPacket p = DnsPacket.parse(q, q.length);
        byte[] resp = DnsPacket.buildErrorResponse(p, DnsPacket.RCODE_NXDOMAIN);
        byte[] src = new byte[]{(byte) 198, 18, 0, 2};
        byte[] dst = new byte[]{(byte) 198, 18, 0, 1};
        byte[] pkt = DnsPacket.wrapIpv4(resp, src, dst, 53, 55555, 9);
        int udpLen = pkt.length - 20;
        int sum = 0;
        for (int i = 0; i < 4; i += 2) {
            sum += ((src[i] & 0xFF) << 8) | (src[i + 1] & 0xFF);
        }
        for (int i = 0; i < 4; i += 2) {
            sum += ((dst[i] & 0xFF) << 8) | (dst[i + 1] & 0xFF);
        }
        sum += 17;
        sum += udpLen;
        for (int i = 0; i + 1 < udpLen; i += 2) {
            sum += ((pkt[20 + i] & 0xFF) << 8) | (pkt[21 + i] & 0xFF);
        }
        if ((udpLen & 1) != 0) {
            sum += (pkt[20 + udpLen - 1] & 0xFF) << 8;
        }
        while ((sum >>> 16) != 0) {
            sum = (sum & 0xFFFF) + (sum >>> 16);
        }
        check((sum & 0xFFFF) == 0xFFFF, "UDP checksum valid over pseudo-header");
        int csum = ((pkt[26] & 0xFF) << 8) | (pkt[27] & 0xFF);
        check(csum != 0, "UDP checksum field is non-zero");
    }

    private static byte[] buildQuery(String name, int id) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        out.write((id >> 8) & 0xFF);
        out.write(id & 0xFF);
        out.write(0x01); // RD
        out.write(0x00);
        out.write(0x00);
        out.write(0x01); // QDCOUNT=1
        out.write(0x00);
        out.write(0x00); // ANCOUNT=0
        out.write(0x00);
        out.write(0x00); // NSCOUNT=0
        out.write(0x00);
        out.write(0x00); // ARCOUNT=0
        for (String label : name.split("\\.")) {
            out.write(label.length());
            for (byte b : label.getBytes(java.nio.charset.StandardCharsets.US_ASCII)) {
                out.write(b);
            }
        }
        out.write(0);
        out.write(0x00);
        out.write(0x01); // A
        out.write(0x00);
        out.write(0x01); // IN
        return out.toByteArray();
    }

    private static void check(boolean cond, String msg) {
        if (cond) {
            System.out.println("ok   - " + msg);
        } else {
            System.out.println("FAIL - " + msg);
            failures++;
        }
    }

    private static void testParseQuery() {
        byte[] q = buildQuery("www.Example-Site.com", 0x1234);
        DnsPacket p = DnsPacket.parse(q, q.length);
        check(p != null, "query parses");
        check(p != null && p.id == 0x1234, "transaction id preserved");
        check(p != null && "www.example-site.com".equals(p.qname), "qname normalized: "
                + (p == null ? "null" : p.qname));
        check(p != null && p.questionEnd == q.length, "questionEnd covers whole query");
    }

    private static void testNxdomainRoundTrip() {
        byte[] q = buildQuery("bad.example.org", 0xABCD);
        DnsPacket p = DnsPacket.parse(q, q.length);
        byte[] resp = DnsPacket.buildErrorResponse(p, DnsPacket.RCODE_NXDOMAIN);
        int flags = ((resp[2] & 0xFF) << 8) | (resp[3] & 0xFF);
        check((flags & 0x8000) != 0, "QR bit set");
        check((flags & 0x000F) == 3, "rcode = NXDOMAIN");
        check((flags & 0x0080) != 0, "RA bit set");
        check(resp[4] == 0 && resp[5] == 1, "QDCOUNT=1");
        check(resp[6] == 0 && resp[7] == 0 && resp[10] == 0 && resp[11] == 0,
                "ANCOUNT/ARCOUNT zeroed");
        DnsPacket again = DnsPacket.parse(resp, resp.length);
        check(again == null, "synthetic response is not treated as a query (QR set)");
        // question bytes intact
        check(Arrays.equals(Arrays.copyOfRange(resp, 12, resp.length),
                        Arrays.copyOfRange(q, 12, q.length)),
                "question section echoed byte-for-byte");
    }

    private static void testWrapAndReparse() {
        byte[] q = buildQuery("site.example.net", 0x2222);
        DnsPacket p = DnsPacket.parse(q, q.length);
        byte[] resp = DnsPacket.buildErrorResponse(p, DnsPacket.RCODE_NXDOMAIN);
        byte[] src = new byte[]{10, 0, 0, 2};
        byte[] dst = new byte[]{10, 0, 0, 1};
        byte[] pkt = DnsPacket.wrapIpv4(resp, src, dst, 53, 44444, 7);
        check(((pkt[0] >>> 4) & 0xF) == 4, "IPv4 version");
        check((pkt[9] & 0xFF) == 17, "protocol UDP");
        // header checksum validates to zero-sum
        int sum = 0;
        for (int i = 0; i < 20; i += 2) {
            sum += ((pkt[i] & 0xFF) << 8) | (pkt[i + 1] & 0xFF);
        }
        while ((sum >>> 16) != 0) {
            sum = (sum & 0xFFFF) + (sum >>> 16);
        }
        check((sum & 0xFFFF) == 0xFFFF, "IPv4 header checksum valid");
        check(((pkt[12] & 0xFF) == 10) && ((pkt[16] & 0xFF) == 10), "addresses swapped in");
        int sport = ((pkt[20] & 0xFF) << 8) | (pkt[21] & 0xFF);
        int dport = ((pkt[22] & 0xFF) << 8) | (pkt[23] & 0xFF);
        check(sport == 53 && dport == 44444, "ports swapped in (got " + sport + "/" + dport + ")");
        int ulen = ((pkt[24] & 0xFF) << 8) | (pkt[25] & 0xFF);
        check(ulen == 8 + resp.length, "UDP length field correct");
        byte[] payloadBack = Arrays.copyOfRange(pkt, 28, pkt.length);
        check(Arrays.equals(payloadBack, resp), "DNS payload intact after wrapping");
        // a wrapped response (QR=1) must not be treated as a query
        check(DnsPacket.parseUdpQuery(pkt, pkt.length) == null,
                "wrapped response is not parsed as a query");
        // original query path
        byte[] ipQuery = wrapQuery(q, new byte[]{10, 0, 0, 1}, new byte[]{10, 0, 0, 2}, 44444);
        DnsPacket.UdpQuery uq = DnsPacket.parseUdpQuery(ipQuery, ipQuery.length);
        check(uq != null && "site.example.net".equals(uq.dns.qname), "query extracted from IP packet");
        check(uq != null && uq.srcPort == 44444, "source port extracted");
        check(uq != null && (uq.dstIp[0] & 0xFF) == 10 && (uq.dstIp[3] & 0xFF) == 2,
                "destination IP extracted");
    }

    private static byte[] wrapQuery(byte[] dns, byte[] src, byte[] dst, int sport) {
        // reuse wrapIpv4 by building a fake "response direction" then flipping;
        // simpler: construct directly
        int total = 20 + 8 + dns.length;
        byte[] p = new byte[total];
        p[0] = 0x45;
        p[2] = (byte) (total >> 8);
        p[3] = (byte) total;
        p[6] = 0x40;
        p[8] = 64;
        p[9] = 17;
        System.arraycopy(src, 0, p, 12, 4);
        System.arraycopy(dst, 0, p, 16, 4);
        // checksum
        int sum = 0;
        for (int i = 0; i < 20; i += 2) {
            sum += ((p[i] & 0xFF) << 8) | (p[i + 1] & 0xFF);
        }
        while ((sum >>> 16) != 0) {
            sum = (sum & 0xFFFF) + (sum >>> 16);
        }
        int csum = ~sum & 0xFFFF;
        p[10] = (byte) (csum >> 8);
        p[11] = (byte) csum;
        // UDP header at 20..27, payload at 28..
        p[20] = (byte) (sport >> 8);
        p[21] = (byte) sport;
        p[22] = 0;
        p[23] = 53;
        int ulen = 8 + dns.length;
        p[24] = (byte) (ulen >> 8);
        p[25] = (byte) ulen;
        System.arraycopy(dns, 0, p, 28, dns.length);
        return p;
    }

    private static void testCompressionPointer() {
        // proper 12-byte header, QNAME at offset 12 is a pointer to offset 12 (itself)
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        out.write(0x11);
        out.write(0x22);
        out.write(0x01);
        out.write(0x00);
        out.write(0x00);
        out.write(0x01);
        out.write(0x00);
        out.write(0x00);
        out.write(0x00);
        out.write(0x00);
        out.write(0x00);
        out.write(0x00);
        out.write(0xC0);
        out.write(12); // pointer to itself
        out.write(0);
        out.write(1);
        out.write(0);
        out.write(1);
        byte[] raw = out.toByteArray();
        DnsPacket p = DnsPacket.parse(raw, raw.length);
        check(p == null, "self-referential pointer rejected without hanging");

        // proper: pointer to a name stored later in the packet
        java.io.ByteArrayOutputStream o2 = new java.io.ByteArrayOutputStream();
        // full 12-byte header, QDCOUNT=1
        o2.write(0x33); o2.write(0x44); o2.write(0x01); o2.write(0x00);
        o2.write(0x00); o2.write(0x01);
        o2.write(0x00); o2.write(0x00);
        o2.write(0x00); o2.write(0x00);
        o2.write(0x00); o2.write(0x00);
        // QNAME: "alias" (6 bytes at offset 12) then pointer to offset 24
        o2.write(5); o2.write('a'); o2.write('l'); o2.write('i'); o2.write('a'); o2.write('s');
        o2.write(0xC0); o2.write(24);
        // qtype A, class IN at offset 20..23
        o2.write(0); o2.write(1); o2.write(0); o2.write(1);
        // offset 24: target name "real.example"
        int off = o2.size();
        o2.write(4); o2.write('r'); o2.write('e'); o2.write('a'); o2.write('l');
        o2.write(7); o2.write('e'); o2.write('x'); o2.write('a'); o2.write('m'); o2.write('p'); o2.write('l'); o2.write('e');
        o2.write(0);
        byte[] raw2 = o2.toByteArray();
        check(off == 24, "test packet target offset is 24 (got " + off + ")");
        DnsPacket p2 = DnsPacket.parse(raw2, raw2.length);
        check(p2 != null && "alias.real.example".equals(p2.qname),
                "compression pointer resolved: " + (p2 == null ? "null" : p2.qname));
        check(p2 != null && p2.questionEnd == 24, "questionEnd after pointer + type/class");
    }

    private static void testRejectJunk() {
        check(DnsPacket.parse(new byte[3], 3) == null, "short buffer rejected");
        byte[] q = buildQuery("ok.com", 1);
        q[2] |= 0x80; // mark as response
        check(DnsPacket.parse(q, q.length) == null, "responses rejected");
        byte[] q2 = buildQuery("ok.com", 1);
        q2[5] = 0; // QDCOUNT=0
        check(DnsPacket.parse(q2, q2.length) == null, "QDCOUNT=0 rejected");
        byte[] notDns = new byte[64];
        notDns[0] = 0x45;
        notDns[9] = 6; // TCP
        check(DnsPacket.parseUdpQuery(notDns, notDns.length) == null, "TCP dropped");
        notDns[9] = 17;
        notDns[15] = 80; // dport 80
        check(DnsPacket.parseUdpQuery(notDns, notDns.length) == null, "non-53 UDP dropped");
        notDns[0] = 0x60; // IPv6
        check(DnsPacket.parseUdpQuery(notDns, notDns.length) == null, "IPv6 dropped");
    }
}
