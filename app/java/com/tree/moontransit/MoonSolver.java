package com.tree.moontransit;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

/** 按经度实时求月球上/下中天时刻及相对中点时段。数据表 assets/moon_ra.bin 与经度无关。 */
public class MoonSolver {
    public static final LocalDate DATA_START = LocalDate.of(2020, 1, 1);
    public static final LocalDate DATA_END = LocalDate.of(2050, 12, 30); // 需留出下一天
    public static final double MISSING = Double.NaN;

    private static final ZoneId BJT = ZoneId.of("Asia/Shanghai");
    private static final String MAGIC = "MRT2";
    private static final int HEADER = 40;

    private final long startEpochSec;
    private final int stepSec;
    private final double[] g;      // 解缠后的 GAST - 月球视赤经（小时），连续
    private final long queryStartMs;
    private final long queryEndMs;

    /** 每条记录：下标 0..2 = 下中天/同符开始/同符结束；3..5 = 上中天/反符开始/反符结束。epoch 秒。 */
    public static class Result {
        public final double[] v = new double[6];
        public Result() { for (int i = 0; i < 6; i++) v[i] = MISSING; }
    }

    public MoonSolver(Context ctx) throws Exception {
        byte[] bytes;
        try (InputStream in = ctx.getAssets().open("moon_ra.bin")) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            bytes = bos.toByteArray();
        }
        if (bytes.length < HEADER) throw new Exception("数据表损坏：头部不完整");
        String magic = new String(bytes, 0, 4, StandardCharsets.US_ASCII);
        if (!MAGIC.equals(magic)) throw new Exception("数据表版本不符：" + magic);
        ByteBuffer head = ByteBuffer.wrap(bytes, 0, HEADER).order(ByteOrder.BIG_ENDIAN);
        if (head.getInt(4) != 2) throw new Exception("数据表版本不符");
        startEpochSec = head.getLong(8);
        stepSec = head.getInt(16);
        int count = head.getInt(20);
        if (stepSec <= 0 || count < 4 || bytes.length < HEADER + (long) count * 8)
            throw new Exception("数据表损坏");
        g = new double[count];
        ByteBuffer bb = ByteBuffer.wrap(bytes, HEADER, count * 8).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < count; i++) g[i] = bb.getDouble();
        queryStartMs = (startEpochSec + 3L * stepSec) * 1000L;
        queryEndMs = (startEpochSec + (long) (count - 3) * stepSec) * 1000L;
    }

    /** 4 点三次插值（等距牛顿形式），t 为 UTC epoch 秒。 */
    private double interp(long tSec) {
        double x = (tSec - startEpochSec) / (double) stepSec;
        int i = (int) Math.floor(x);
        double f = x - i;
        if (i < 1) { i = 1; f = 0; }
        if (i > g.length - 3) { i = g.length - 3; f = 1; }
        double p0 = g[i - 1], p1 = g[i], p2 = g[i + 1], p3 = g[i + 2];
        double d1 = p2 - p0;
        double d2 = p2 - 2 * p1 + p0;
        double d3 = p3 - 3 * p2 + 3 * p1 - p0;
        // 三次牛顿前向差分：p1 + f*(Δp1 + f*(Δ²p1/2 + ...)) 用等距 4 点拉格朗日等价式
        return p1 + f * (d1 / 2 + f * (d2 / 2 + f * (d3 / 6 - d2 / 2)));
    }

    /** 到目标时角的带符号距离（小时），upper=false 下中天(H=12) 过零；upper=true 上中天(H=0) 过零。 */
    private double signedDistance(long tSec, double lon, boolean upper) {
        double h = (interp(tSec) + lon / 15.0) % 24.0;
        if (h < 0) h += 24.0;   // h ∈ [0,24)
        if (upper) {
            double s = h + 12.0;
            if (s >= 24.0) s -= 24.0;
            return s - 12.0;
        }
        return h - 12.0;
    }

    /** 在北京时间 day 这一日内求中天，返回 UTC epoch 秒；无事件返回 NaN。 */
    public double transit(LocalDate day, double lon, boolean upper) {
        long a = day.atStartOfDay(ZoneOffset.UTC).toEpochSecond() - 8 * 3600; // 北京时间 00:00 = UTC 前一日 16:00
        long b = a + 24 * 3600;
        if (a * 1000L < queryStartMs || b * 1000L > queryEndMs) return MISSING;
        int steps = 1440; // 1 分钟粗扫
        double[] xs = new double[steps + 1];
        for (int i = 0; i <= steps; i++) xs[i] = signedDistance(a + (b - a) * i / steps, lon, upper);
        for (int i = 0; i < steps; i++) {
            double va = xs[i], vb = xs[i + 1];
            if (va == 0.0) return a + (b - a) * i / steps;
            if (va * vb < 0 && Math.abs(va) < 1.0 && Math.abs(vb) < 1.0) {
                long lo = a + (b - a) * i / steps;
                long hi = a + (b - a) * (i + 1) / steps;
                double flo = va;
                for (int k = 0; k < 45 && hi - lo > 0; k++) {
                    long mid = lo + (hi - lo) / 2;
                    double fm = signedDistance(mid, lon, upper);
                    if ((fm > 0) == (flo > 0)) { lo = mid; flo = fm; }
                    else hi = mid;
                }
                return (lo + hi) / 2.0;
            }
        }
        return MISSING;
    }

    /** 窗口内求中天（给相邻事件定位），秒。 */
    private double transitBetween(long a, long b, double lon, boolean upper) {
        if (b <= a) return MISSING;
        int steps = Math.max(16, (int) ((b - a) / 600)); // 10 分钟
        double prev = signedDistance(a, lon, upper);
        for (int i = 1; i <= steps; i++) {
            long t = a + (b - a) * i / steps;
            double cur = signedDistance(t, lon, upper);
            if (prev * cur < 0 && Math.abs(prev) < 1.0 && Math.abs(cur) < 1.0) {
                long lo = a + (b - a) * (i - 1) / steps, hi = t;
                double flo = prev;
                for (int k = 0; k < 45 && hi - lo > 0; k++) {
                    long mid = lo + (hi - lo) / 2;
                    double fm = signedDistance(mid, lon, upper);
                    if ((fm > 0) == (flo > 0)) { lo = mid; flo = fm; }
                    else hi = mid;
                }
                return (lo + hi) / 2.0;
            }
            prev = cur;
        }
        return MISSING;
    }

    /** 钟面时刻（北京时间小时，[0,24)）——按秒对齐，避开浮点误差。 */
    private static double clockHours(long epochSec) {
        ZonedDateTime z = Instant.ofEpochSecond(epochSec).atZone(BJT);
        return z.getHour() + z.getMinute() / 60.0 + z.getSecond() / 3600.0;
    }

    private static double forwardGap(long fromSec, long toSec) {
        double d = clockHours(toSec) - clockHours(fromSec);
        if (d < 0) d += 24.0;
        return d;
    }

    /** 查询一天的两类中天与相对中点时段。 */
    public Result query(LocalDate day, double lon) {
        Result out = new Result();
        fillGroup(out, 0, day, lon, false);
        fillGroup(out, 3, day, lon, true);
        return out;
    }

    private void fillGroup(Result out, int base, LocalDate day, double lon, boolean upper) {
        double t0 = transit(day, lon, upper);
        if (Double.isNaN(t0)) return;
        long t0s = (long) Math.round(t0);
        // 太阴日 ~24.8h：同类中天落在 ±18~30 小时窗口，各恰好一次
        double prev = transitBetween(t0s - 30 * 3600L, t0s - 18 * 3600L, lon, upper);
        double next = transitBetween(t0s + 18 * 3600L, t0s + 30 * 3600L, lon, upper);
        out.v[base] = t0;
        double halfPrev = Double.isNaN(prev) ? 0.01 / 2 : forwardGap((long) Math.round(prev), t0s) / 2.0;
        double halfNext = Double.isNaN(next) ? 0.01 / 2 : forwardGap(t0s, (long) Math.round(next)) / 2.0;
        out.v[base + 1] = t0 - halfPrev * 3600.0;
        out.v[base + 2] = t0 + halfNext * 3600.0;
    }
}
