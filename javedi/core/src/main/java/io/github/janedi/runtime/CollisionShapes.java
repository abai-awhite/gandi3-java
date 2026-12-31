package io.github.janedi.runtime;

import com.badlogic.gdx.utils.JsonValue;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/**
 * Gandi 作者手绘碰撞体（extensionStorage['gandi3.engine']）的几何判定。
 * 对齐 Gandi 参考实现 engine/collision-shapes.js、collision-index.js、collision-narrow.js：
 * 角色按当前造型解析出启用的碰撞形状时，touching sprite / touching mouse 走形状判定；
 * 解析不出几何（没有存档、碰撞体全关、按造型轮廓、多边形坏了）返回 null，由调用方回退像素判定。
 */
final class CollisionShapes {
    private static final int CIRCLE = 0;
    private static final int CAPSULE = 1;
    private static final int POLY = 2;
    private static final int MIN_SEG = 12;
    private static final int MAX_SEG = 32;
    private static final double SAG_TOL = 1;

    private final IdentityHashMap<Sb3Project.Target, Cached> cache = new IdentityHashMap<>();

    /** 形状本地坐标：y 向下、单位与造型一致、原点在角色旋转中心。 */
    static final class Shape {
        final int t;
        double x;
        double y;
        double r;
        double x0;
        double y0;
        double x1;
        double y1;
        double[] pts;

        private Shape(int t) {
            this.t = t;
        }

        static Shape circle(double x, double y, double r) {
            Shape s = new Shape(CIRCLE);
            s.x = x;
            s.y = y;
            s.r = r;
            return s;
        }

        static Shape capsule(double x0, double y0, double x1, double y1, double r) {
            Shape s = new Shape(CAPSULE);
            s.x0 = x0;
            s.y0 = y0;
            s.x1 = x1;
            s.y1 = y1;
            s.r = r;
            return s;
        }

        static Shape poly(double[] pts) {
            Shape s = new Shape(POLY);
            s.pts = pts;
            return s;
        }
    }

    private record Cached(String name, List<Shape> shapes) { }

    /**
     * 两个角色的形状是否相交。任一方没有可用形状时返回 null（调用方回退像素判定）。
     */
    Boolean touching(Sb3Project.Target first, Sb3Project.Target second) {
        List<Shape> leftLocal = localShapes(first);
        if (leftLocal == null) return null;
        List<Shape> rightLocal = localShapes(second);
        if (rightLocal == null) return null;
        List<Shape> left = world(first, leftLocal);
        List<Shape> right = world(second, rightLocal);
        for (Shape a : left) {
            for (Shape b : right) {
                if (shapesTouch(a, b)) return true;
            }
        }
        return false;
    }

    /**
     * 舞台坐标点是否落在角色的任一碰撞形状内。没有可用形状时返回 null。
     */
    Boolean touchingPoint(Sb3Project.Target target, double stageX, double stageY) {
        List<Shape> local = localShapes(target);
        if (local == null) return null;
        if (!Double.isFinite(stageX) || !Double.isFinite(stageY)) return false;
        for (Shape shape : world(target, local)) {
            if (shapeHasPoint(shape, stageX, stageY)) return true;
        }
        return false;
    }

    private List<Shape> localShapes(Sb3Project.Target target) {
        if (target == null || target.isStage || target.engineStore == null || target.costumes.isEmpty()) {
            return null;
        }
        Sb3Project.Costume costume = target.costumes.get(Math.floorMod(target.currentCostume, target.costumes.size()));
        String name = costume.pathName();
        Cached cached = cache.get(target);
        if (cached != null && cached.name().equals(name)) {
            return cached.shapes();
        }
        List<Shape> shapes = parse(target.engineStore, costume);
        cache.put(target, new Cached(name, shapes));
        return shapes;
    }

    /** 克隆删除时注销该目标的碰撞形状缓存。 */
    public void remove(Sb3Project.Target target) {
        cache.remove(target);
    }

    private static List<Shape> parse(JsonValue store, Sb3Project.Costume costume) {
        String folder = costume.folder;
        String objectId = objectIdOf(store.get("marks"), folder);
        List<JsonValue> hulls = new ArrayList<>();
        JsonValue objects = store.get("objects");
        for (String chainId : folderChain(folder)) {
            JsonValue holder = objects != null && objects.isObject() ? objects.get(chainId) : null;
            JsonValue list = hullArrayOf(holder);
            if (list == null || list.size == 0) continue;
            for (JsonValue item : list) hulls.add(item);
        }
        JsonValue row = costumeHullRow(store, costume.pathName());
        if (row != null) {
            for (JsonValue item : row) hulls.add(item);
        }
        if (hulls.isEmpty()) return null;
        List<Shape> out = new ArrayList<>();
        for (JsonValue raw : hulls) {
            if (raw == null || !raw.isObject()) continue;
            JsonValue on = raw.get("on");
            if (on != null && on.isBoolean() && !on.asBoolean()) continue;
            List<Shape> shapes = shapesOfHull(raw);
            if (shapes == null) return null;
            out.addAll(shapes);
        }
        return out.isEmpty() ? null : out;
    }

    private static JsonValue hullArrayOf(JsonValue holder) {
        if (holder == null || !holder.isObject()) return null;
        JsonValue items = holder.get("items");
        if (items == null || !items.isObject()) return null;
        JsonValue hull = items.get("hull");
        return hull != null && hull.isArray() ? hull : null;
    }

    private static JsonValue costumeHullRow(JsonValue store, String name) {
        JsonValue rows = store.get("costumes");
        if (rows == null || !rows.isObject() || name == null) return null;
        // 只认自有属性：名字是用户起的，避免原型链式误命中。
        JsonValue row = null;
        for (JsonValue child = rows.child; child != null; child = child.next) {
            if (name.equals(child.name)) {
                row = child;
                break;
            }
        }
        if (row == null || !row.isObject()) return null;
        return hullArrayOf(row);
    }

    private static String objectIdOf(JsonValue marks, String folder) {
        String best = "";
        if (marks == null || !marks.isArray()) return best;
        for (JsonValue mark : marks) {
            if (mark == null || !mark.isString()) continue;
            String m = mark.asString();
            if (!(folder.equals(m) || folder.startsWith(m + "/"))) continue;
            if (m.length() > best.length()) best = m;
        }
        return best;
    }

    /** 文件夹链：根 "" → "a" → "a/b"。 */
    private static List<String> folderChain(String folder) {
        List<String> chain = new ArrayList<>();
        chain.add("");
        if (folder == null || folder.isEmpty()) return chain;
        StringBuilder at = new StringBuilder();
        for (String part : folder.split("/")) {
            if (part.isEmpty()) continue;
            if (at.length() > 0) at.append('/');
            at.append(part);
            chain.add(at.toString());
        }
        return chain;
    }

    /** 一件碰撞体 → 本地形状表；null = 读不出几何（整只角色回退像素）。 */
    private static List<Shape> shapesOfHull(JsonValue raw) {
        double dx = number(raw, "dx", 0);
        double dy = number(raw, "dy", 0);
        double angle = number(raw, "angle", 0);
        String source = raw.getString("source", "box");
        switch (source) {
            case "circle": {
                double r = Math.abs(number(raw, "radius", 30));
                JsonValue ryValue = raw.get("ry");
                double ry = ryValue == null || ryValue.isNull() ? r : Math.abs(number(raw, "ry", r));
                if (!(r > 0) || !(ry > 0)) return null;
                if (Math.abs(ry - r) < 1e-9) return List.of(Shape.circle(dx, dy, r));
                return List.of(ellipsePoly(dx, dy, r, ry, angle, arcSegments(Math.max(r, ry), 1)));
            }
            case "capsule": {
                double w = Math.abs(number(raw, "width", 60));
                double h = Math.abs(number(raw, "height", 60));
                double r = Math.min(w, h) / 2;
                double half = Math.max(0, Math.max(w, h) / 2 - r);
                double[] along = w >= h ? new double[]{-half, 0, half, 0} : new double[]{0, -half, 0, half};
                double[] p = spin(along, angle);
                return List.of(Shape.capsule(dx + p[0], dy + p[1], dx + p[2], dy + p[3], r));
            }
            case "polygon": {
                JsonValue polygon = raw.get("polygon");
                if (polygon == null || !polygon.isArray() || polygon.size < 3) return null;
                double[] flat = new double[polygon.size * 2];
                int at = 0;
                for (JsonValue point : polygon) {
                    if (point == null || point.isNull()) return null;
                    double x;
                    double y;
                    if (point.isArray()) {
                        if (point.size < 2) return null;
                        x = finite(point.get(0));
                        y = finite(point.get(1));
                    } else if (point.isObject()) {
                        x = finite(point.get("x"));
                        y = finite(point.get("y"));
                    } else {
                        return null;
                    }
                    if (!Double.isFinite(x) || !Double.isFinite(y)) return null;
                    flat[at++] = dx + x;
                    flat[at++] = dy + y;
                }
                if (Math.abs(area2(flat)) < 1e-9) return null;
                if (isConvex(flat)) return List.of(Shape.poly(flat));
                List<double[]> pieces = earClip(flat);
                if (pieces == null) return null;
                List<Shape> out = new ArrayList<>(pieces.size());
                for (double[] piece : pieces) out.add(Shape.poly(piece));
                return out;
            }
            case "costume":
                return null;
            default: {
                double w = number(raw, "width", 60) / 2;
                double h = number(raw, "height", 60) / 2;
                double[] pts = spin(new double[]{-w, -h, w, -h, w, h, -w, h}, angle);
                for (int i = 0; i < pts.length; i += 2) {
                    pts[i] += dx;
                    pts[i + 1] += dy;
                }
                if (Math.abs(area2(pts)) < 1e-9) return null;
                return List.of(Shape.poly(pts));
            }
        }
    }

    private static double number(JsonValue obj, String key, double fallback) {
        JsonValue value = obj.get(key);
        if (value == null || value.isNull()) return fallback;
        if (value.isNumber()) {
            double d = value.asDouble();
            return Double.isFinite(d) ? d : fallback;
        }
        if (value.isString()) {
            try {
                double d = Double.parseDouble(value.asString());
                return Double.isFinite(d) ? d : fallback;
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static double finite(JsonValue value) {
        if (value == null || value.isNull()) return Double.NaN;
        if (value.isNumber()) return value.asDouble();
        if (value.isString()) {
            try {
                return Double.parseDouble(value.asString());
            } catch (NumberFormatException ignored) {
                return Double.NaN;
            }
        }
        return Double.NaN;
    }

    private static double[] spin(double[] source, double degrees) {
        double rad = Math.toRadians(degrees);
        double cos = Math.cos(rad);
        double sin = Math.sin(rad);
        double[] out = new double[source.length];
        for (int i = 0; i < source.length; i += 2) {
            double x = source[i];
            double y = source[i + 1];
            out[i] = x * cos - y * sin;
            out[i + 1] = x * sin + y * cos;
        }
        return out;
    }

    private static int arcSegments(double r, double s) {
        double radius = Math.abs(r) * Math.abs(s);
        if (!(radius > SAG_TOL)) return MIN_SEG;
        double arg = 1 - SAG_TOL / radius;
        if (arg >= 1) return MIN_SEG;
        if (arg < -1) arg = -1;
        double n = Math.ceil(Math.PI / Math.acos(arg));
        if (!Double.isFinite(n)) return MAX_SEG;
        if (n < MIN_SEG) return MIN_SEG;
        return (int) Math.min(MAX_SEG, n);
    }

    private static Shape ellipsePoly(double x, double y, double rx, double ry, double degrees, int segments) {
        int n = Math.max(MIN_SEG, Math.min(MAX_SEG, (int) Math.ceil(segments / 4.0) * 4));
        double rad = Math.toRadians(degrees);
        double cos = Math.cos(rad);
        double sin = Math.sin(rad);
        double[] pts = new double[n * 2];
        for (int i = 0; i < n; i++) {
            double th = i * Math.PI * 2 / n;
            double ax = rx * Math.cos(th);
            double ay = ry * Math.sin(th);
            pts[i * 2] = x + ax * cos - ay * sin;
            pts[i * 2 + 1] = y + ax * sin + ay * cos;
        }
        return Shape.poly(pts);
    }

    private static List<Shape> world(Sb3Project.Target target, List<Shape> local) {
        if (!Float.isFinite(target.x) || !Float.isFinite(target.y)
            || !Float.isFinite(target.direction) || !Float.isFinite(target.size)) {
            return List.of();
        }
        double sx = target.size / 100.0;
        double sy = sx;
        if (sx == 0 || sy == 0) return List.of();
        double direction = target.direction;
        String style = target.rotationStyle;
        double a;
        double b;
        double c;
        double d;
        if (style == null || style.equals("all around")) {
            double rad = Math.toRadians(90 - direction);
            double cs = Math.cos(rad);
            double sn = Math.sin(rad);
            a = sx * cs;
            b = sy * sn;
            c = sx * sn;
            d = -sy * cs;
        } else {
            double flip = "left-right".equals(style) && direction < 0 ? -1 : 1;
            a = sx * flip;
            b = 0;
            c = 0;
            d = -sy;
        }
        double tx = target.x;
        double ty = target.y;
        double radiusScale = Math.abs(sx);
        List<Shape> out = new ArrayList<>(local.size());
        for (Shape s : local) {
            if (s.t == CIRCLE) {
                out.add(Shape.circle(tx + a * s.x + b * s.y, ty + c * s.x + d * s.y, s.r * radiusScale));
            } else if (s.t == CAPSULE) {
                out.add(Shape.capsule(
                    tx + a * s.x0 + b * s.y0, ty + c * s.x0 + d * s.y0,
                    tx + a * s.x1 + b * s.y1, ty + c * s.x1 + d * s.y1,
                    s.r * radiusScale));
            } else {
                double[] src = s.pts;
                double[] dst = new double[src.length];
                for (int i = 0; i < src.length; i += 2) {
                    dst[i] = tx + a * src[i] + b * src[i + 1];
                    dst[i + 1] = ty + c * src[i] + d * src[i + 1];
                }
                out.add(Shape.poly(dst));
            }
        }
        return out;
    }

    /* ------------------------------ 凸分解（与 collision-shapes.js 同一套耳切） ------------------------------ */

    private static double cross3(double ax, double ay, double bx, double by, double cx, double cy) {
        return ((bx - ax) * (cy - ay)) - ((by - ay) * (cx - ax));
    }

    private static double area2(double[] pts) {
        double s = 0;
        int n = pts.length;
        for (int i = 0; i < n; i += 2) {
            int j = (i + 2) % n;
            s += pts[i] * pts[j + 1] - pts[j] * pts[i + 1];
        }
        return s;
    }

    private static boolean isConvex(double[] pts) {
        int n = pts.length / 2;
        if (n < 3) return false;
        int sign = 0;
        for (int i = 0; i < n; i++) {
            int a = i * 2;
            int b = ((i + 1) % n) * 2;
            int c = ((i + 2) % n) * 2;
            double z = cross3(pts[a], pts[a + 1], pts[b], pts[b + 1], pts[c], pts[c + 1]);
            if (Math.abs(z) < 1e-9) continue;
            int s = z > 0 ? 1 : -1;
            if (sign == 0) sign = s;
            else if (sign != s) return false;
        }
        return sign != 0;
    }

    private static List<double[]> earClip(double[] pts) {
        int n = pts.length / 2;
        if (n < 3 || Math.abs(area2(pts)) < 1e-9) return null;
        int[] idx = new int[n];
        for (int i = 0; i < n; i++) idx[i] = i;
        if (area2(pts) < 0) {
            for (int i = 0; i < n / 2; i++) {
                int swap = idx[i];
                idx[i] = idx[n - 1 - i];
                idx[n - 1 - i] = swap;
            }
        }
        List<double[]> out = new ArrayList<>();
        int count = n;
        int guard = n * n + 16;
        while (count > 3 && guard-- > 0) {
            boolean clipped = false;
            for (int i = 0; i < count; i++) {
                int i0 = idx[(i + count - 1) % count];
                int i1 = idx[i];
                int i2 = idx[(i + 1) % count];
                double ax = pts[i0 * 2];
                double ay = pts[i0 * 2 + 1];
                double bx = pts[i1 * 2];
                double by = pts[i1 * 2 + 1];
                double cx = pts[i2 * 2];
                double cy = pts[i2 * 2 + 1];
                if (cross3(ax, ay, bx, by, cx, cy) <= 0) continue;
                boolean ok = true;
                for (int k = 0; k < count && ok; k++) {
                    int m = idx[k];
                    if (m == i0 || m == i1 || m == i2) continue;
                    double px = pts[m * 2];
                    double py = pts[m * 2 + 1];
                    if (cross3(ax, ay, bx, by, px, py) >= 0
                        && cross3(bx, by, cx, cy, px, py) >= 0
                        && cross3(cx, cy, ax, ay, px, py) >= 0) {
                        ok = false;
                    }
                }
                if (!ok) continue;
                out.add(new double[]{ax, ay, bx, by, cx, cy});
                for (int k = i; k < count - 1; k++) idx[k] = idx[k + 1];
                count--;
                clipped = true;
                break;
            }
            if (!clipped) return null;
        }
        if (count != 3) return null;
        out.add(new double[]{
            pts[idx[0] * 2], pts[idx[0] * 2 + 1],
            pts[idx[1] * 2], pts[idx[1] * 2 + 1],
            pts[idx[2] * 2], pts[idx[2] * 2 + 1]
        });
        return out;
    }

    /* ---------------------------------- 窄相（与 collision-narrow.js 对齐） ---------------------------------- */

    static boolean shapesTouch(Shape a, Shape b) {
        if (a.t == CIRCLE) {
            if (b.t == CIRCLE) {
                double dx = a.x - b.x;
                double dy = a.y - b.y;
                double r = a.r + b.r;
                return dx * dx + dy * dy <= r * r;
            }
            if (b.t == CAPSULE) {
                double r = a.r + b.r;
                return pointSegDist2(a.x, a.y, b.x0, b.y0, b.x1, b.y1) <= r * r;
            }
            return pointConvexDist2(b.pts, a.x, a.y) <= a.r * a.r;
        }
        if (a.t == CAPSULE) {
            if (b.t == CIRCLE) {
                double r = a.r + b.r;
                return pointSegDist2(b.x, b.y, a.x0, a.y0, a.x1, a.y1) <= r * r;
            }
            if (b.t == CAPSULE) {
                double r = a.r + b.r;
                return segSegDist2(a.x0, a.y0, a.x1, a.y1, b.x0, b.y0, b.x1, b.y1) <= r * r;
            }
            return segConvexDist2(b.pts, a.x0, a.y0, a.x1, a.y1) <= a.r * a.r;
        }
        if (b.t == CIRCLE) return pointConvexDist2(a.pts, b.x, b.y) <= b.r * b.r;
        if (b.t == CAPSULE) return segConvexDist2(a.pts, b.x0, b.y0, b.x1, b.y1) <= b.r * b.r;
        return convexConvex(a.pts, b.pts);
    }

    static boolean shapeHasPoint(Shape s, double px, double py) {
        if (s.t == CIRCLE) {
            double dx = px - s.x;
            double dy = py - s.y;
            return dx * dx + dy * dy <= s.r * s.r;
        }
        if (s.t == CAPSULE) return pointSegDist2(px, py, s.x0, s.y0, s.x1, s.y1) <= s.r * s.r;
        return pointInConvex(s.pts, px, py);
    }

    private static double pointSegDist2(double px, double py, double ax, double ay, double bx, double by) {
        double dx = bx - ax;
        double dy = by - ay;
        double len2 = dx * dx + dy * dy;
        double t = 0;
        if (len2 > 0) {
            t = ((px - ax) * dx + (py - ay) * dy) / len2;
            if (t < 0) t = 0;
            else if (t > 1) t = 1;
        }
        double qx = ax + t * dx - px;
        double qy = ay + t * dy - py;
        return qx * qx + qy * qy;
    }

    private static double segSegDist2(double ax, double ay, double bx, double by,
                                      double cx, double cy, double dx2, double dy2) {
        double r1x = bx - ax;
        double r1y = by - ay;
        double r2x = dx2 - cx;
        double r2y = dy2 - cy;
        double denom = r1x * r2y - r1y * r2x;
        if (denom != 0) {
            double ex = cx - ax;
            double ey = cy - ay;
            double t = (ex * r2y - ey * r2x) / denom;
            double u = (ex * r1y - ey * r1x) / denom;
            if (t >= 0 && t <= 1 && u >= 0 && u <= 1) return 0;
        }
        double best = pointSegDist2(ax, ay, cx, cy, dx2, dy2);
        double d = pointSegDist2(bx, by, cx, cy, dx2, dy2);
        if (d < best) best = d;
        d = pointSegDist2(cx, cy, ax, ay, bx, by);
        if (d < best) best = d;
        d = pointSegDist2(dx2, dy2, ax, ay, bx, by);
        if (d < best) best = d;
        return best;
    }

    private static boolean pointInConvex(double[] p, double px, double py) {
        int n = p.length;
        boolean pos = false;
        boolean neg = false;
        for (int i = 0; i < n; i += 2) {
            int j = (i + 2) % n;
            double z = (p[j] - p[i]) * (py - p[i + 1]) - (p[j + 1] - p[i + 1]) * (px - p[i]);
            if (z > 0) pos = true;
            else if (z < 0) neg = true;
            if (pos && neg) return false;
        }
        return true;
    }

    private static double pointConvexDist2(double[] p, double px, double py) {
        if (pointInConvex(p, px, py)) return 0;
        int n = p.length;
        double best = Double.POSITIVE_INFINITY;
        for (int i = 0; i < n; i += 2) {
            int j = (i + 2) % n;
            double d = pointSegDist2(px, py, p[i], p[i + 1], p[j], p[j + 1]);
            if (d < best) best = d;
        }
        return best;
    }

    private static boolean convexConvex(double[] a, double[] b) {
        for (int pass = 0; pass < 2; pass++) {
            double[] p = pass == 0 ? a : b;
            int n = p.length;
            for (int i = 0; i < n; i += 2) {
                int j = (i + 2) % n;
                double nx = p[i + 1] - p[j + 1];
                double ny = p[j] - p[i];
                if (nx == 0 && ny == 0) continue;
                double minA = Double.POSITIVE_INFINITY;
                double maxA = Double.NEGATIVE_INFINITY;
                for (int k = 0; k < a.length; k += 2) {
                    double d = a[k] * nx + a[k + 1] * ny;
                    if (d < minA) minA = d;
                    if (d > maxA) maxA = d;
                }
                double minB = Double.POSITIVE_INFINITY;
                double maxB = Double.NEGATIVE_INFINITY;
                for (int k = 0; k < b.length; k += 2) {
                    double d = b[k] * nx + b[k + 1] * ny;
                    if (d < minB) minB = d;
                    if (d > maxB) maxB = d;
                }
                if (maxA < minB || maxB < minA) return false;
            }
        }
        return true;
    }

    private static double segConvexDist2(double[] p, double ax, double ay, double bx, double by) {
        if (pointInConvex(p, ax, ay) || pointInConvex(p, bx, by)) return 0;
        int n = p.length;
        double best = Double.POSITIVE_INFINITY;
        for (int i = 0; i < n; i += 2) {
            int j = (i + 2) % n;
            double d = segSegDist2(ax, ay, bx, by, p[i], p[i + 1], p[j], p[j + 1]);
            if (d == 0) return 0;
            if (d < best) best = d;
        }
        return best;
    }
}
