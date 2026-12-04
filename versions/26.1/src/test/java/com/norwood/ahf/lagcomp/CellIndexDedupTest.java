package com.norwood.ahf.lagcomp;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CellIndexDedupTest {

    private static AABB box(Random r, double spread, double size) {
        double x = r.nextDouble() * spread;
        double y = r.nextDouble() * spread;
        double z = r.nextDouble() * spread;
        return new AABB(x, y, z, x + 0.5 + r.nextDouble() * size, y + 0.5 + r.nextDouble() * size, z + 0.5 + r.nextDouble() * size);
    }

    @Test
    void matchesStampOriginalInContentAndOrder() {
        Random r = new Random(0xA11CE);
        for (int round = 0; round < 300; round++) {
            int n = round % 3 == 0 ? r.nextInt(20) : r.nextInt(600);
            double spread = 16 + r.nextDouble() * 200;
            CellIndex<Integer> now = new CellIndex<>();
            StampCellIndex<Integer> old = new StampCellIndex<>();
            for (int i = 0; i < n; i++) {
                AABB b = box(r, spread, 1 + r.nextDouble() * 20);
                double pad = r.nextBoolean() ? 0.0 : r.nextDouble();
                Integer item = i;
                now.add(item, b, pad);
                old.add(item, b, pad);
            }
            for (int q = 0; q < 40; q++) {
                Vec3 from = new Vec3(r.nextDouble() * spread, r.nextDouble() * spread, r.nextDouble() * spread);
                Vec3 to = new Vec3(r.nextDouble() * spread, r.nextDouble() * spread, r.nextDouble() * spread);
                List<Integer> a = new ArrayList<>(List.of(-1));
                List<Integer> b = new ArrayList<>(List.of(-1));
                now.query(from, to, a);
                old.query(from, to, b);
                assertEquals(b, a);
            }
            now.reset(1);
            old.reset(1);
        }
    }

    @Test
    void interleavedIndexesOnOneThread() {
        Random r = new Random(7);
        CellIndex<Integer> i1 = new CellIndex<>();
        CellIndex<Integer> i2 = new CellIndex<>();
        StampCellIndex<Integer> o1 = new StampCellIndex<>();
        StampCellIndex<Integer> o2 = new StampCellIndex<>();
        for (int i = 0; i < 200; i++) {
            AABB b = box(r, 60, 12);
            i1.add(i, b);
            o1.add(i, b);
            AABB c = box(r, 60, 12);
            i2.add(i, c);
            o2.add(i, c);
        }
        for (int q = 0; q < 500; q++) {
            Vec3 from = new Vec3(r.nextDouble() * 60, r.nextDouble() * 60, r.nextDouble() * 60);
            Vec3 to = new Vec3(r.nextDouble() * 60, r.nextDouble() * 60, r.nextDouble() * 60);
            List<Integer> a = new ArrayList<>();
            List<Integer> b = new ArrayList<>();
            (q % 2 == 0 ? i1 : i2).query(from, to, a);
            (q % 2 == 0 ? o1 : o2).query(from, to, b);
            assertEquals(b, a);
        }
    }

    /** Prints ns/query; no assertions. Index of {@code r} large boxes (each spans several cells) all met by the segment. */
    @Test
    void bench() {
        int[] sizes = {3, 10, 100, 1000, 5000, -500};
        for (int rs0 : sizes) {
            int rs = Math.abs(rs0);
            boolean sparse = rs0 < 0;
            Random rnd = new Random(rs);
            CellIndex<Integer> cur = new CellIndex<>();
            ScanCellIndex<Integer> scan = new ScanCellIndex<>();
            StampCellIndex<Integer> stamp = new StampCellIndex<>();
            for (int i = 0; i < rs; i++) {
                double x = rnd.nextDouble() * (sparse ? 400 : 32);
                double z = rnd.nextDouble() * (sparse ? 400 : 32);
                AABB b = new AABB(x, 0, z, x + 9, 2, z + 9);
                cur.add(i, b);
                scan.add(i, b);
                stamp.add(i, b);
            }
            Vec3 from = new Vec3(-1, 1, 16);
            Vec3 to = sparse ? new Vec3(60, 1, 16) : new Vec3(41, 1, 16);
            List<Object> out = new ArrayList<>(rs * 2);
            int iters = Math.max(20, 4_000_000 / (rs * 4 + 50));
            long[] ns = new long[3];
            int hits = 0;
            for (int rep = 0; rep < 5; rep++) {
                for (int k = 2; k >= 0; k--) {
                    long t0 = System.nanoTime();
                    for (int it = 0; it < iters; it++) {
                        out.clear();
                        if (k == 0) {
                            stamp.query(from, to, out);
                        } else if (k == 1) {
                            scan.query(from, to, out);
                        } else {
                            cur.query(from, to, out);
                        }
                        hits = out.size();
                    }
                    ns[k] = System.nanoTime() - t0;
                    ns[k] /= iters;
                }
            }
            System.out.printf("BENCH r=%d%s hits=%d stamp-orig=%d ns scan=%d ns new=%d ns%n", rs, sparse ? "(sparse)" : "", hits, ns[0], ns[1], ns[2]);
        }
    }
}
